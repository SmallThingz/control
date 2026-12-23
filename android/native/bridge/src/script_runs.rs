//! A phone pairing owns the registry; workers hold only their individual run.
//! Registry calls are synchronous under the hub lock. Workers never take that lock here.
use rmcp::model::{CallToolResult, JsonObject};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{
    collections::{HashMap, VecDeque, hash_map::Entry},
    io::{self, Write},
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
    },
    time::{Duration, Instant},
};
use tokio::sync::Notify;
use tokio_util::sync::CancellationToken;

const MAX_RUNS: usize = 16;
const RETENTION: Duration = Duration::from_secs(300);
const MAX_CHUNK: usize = 16_384;
const DEFAULT_PAGE: usize = 8192;
const MAX_INPUT_BYTES: usize = 64 * 1024;
const MAX_CHUNKS: usize = 32;
const REPLAY_WINDOW: usize = 32;
const MAX_OUTPUT: usize = 64 * 1024;
const MAX_ANSWER: usize = 128 * 1024;
const MAX_SAFE_INTEGER: u64 = (1 << 53) - 1;
const UNKNOWN: &str = "Unknown js run for this pairing and owner";

#[derive(Default)]
pub(crate) struct ScriptRuns {
    entries: HashMap<String, ([u8; 32], Arc<ScriptRun>)>,
}

impl ScriptRuns {
    pub(crate) fn create(&mut self, scope: &str) -> Result<(String, Arc<ScriptRun>), String> {
        if scope.is_empty() {
            return Err("js run requires an owning scope".into());
        }
        self.prune();
        if self.entries.len() >= MAX_RUNS {
            return Err("js pairing has 16 runs; reap a terminal run or wait for expiry".into());
        }
        loop {
            let mut bytes = [0; 32];
            getrandom::fill(&mut bytes).map_err(|_| "Cannot generate js run key")?;
            let mut key = String::with_capacity(67);
            key.push_str("js-");
            for byte in bytes {
                use std::fmt::Write;
                write!(key, "{byte:02x}").expect("writing to String");
            }
            if let Entry::Vacant(slot) = self.entries.entry(key.clone()) {
                let run = Arc::new(ScriptRun::default());
                slot.insert((Sha256::digest(scope.as_bytes()).into(), run.clone()));
                return Ok((key, run));
            }
        }
    }

    pub(crate) fn prune(&mut self) {
        self.prune_at(Instant::now());
    }

    fn prune_at(&mut self, now: Instant) {
        self.entries.retain(|_, (_, run)| {
            let expired = run
                .state
                .lock()
                .unwrap()
                .terminal
                .as_ref()
                .is_some_and(|end| now.saturating_duration_since(end.at) >= RETENTION);
            if expired {
                run.cancel.cancel();
            }
            !expired
        });
    }

    pub(crate) fn interact(&mut self, scope: &str, args: &JsonObject) -> Result<Value, String> {
        self.prune();
        let key = args.get("run").and_then(Value::as_str).ok_or(UNKNOWN)?;
        let owner: [u8; 32] = Sha256::digest(scope.as_bytes()).into();
        let (_, run) = self
            .entries
            .get(key)
            .filter(|(expected, _)| !scope.is_empty() && expected == &owner)
            .ok_or(UNKNOWN)?;
        let op = args
            .get("op")
            .and_then(Value::as_str)
            .ok_or("js interact requires op")?;
        let allowed: &[&str] = match op {
            "read" => &["cursor", "limit"],
            "write" => &["seq", "text"],
            "eof" => &["seq"],
            "stop" | "reap" => &[],
            _ => return Err("js interact op must be read, write, eof, stop or reap".into()),
        };
        if args
            .keys()
            .any(|k| k != "run" && k != "op" && !allowed.contains(&k.as_str()))
        {
            return Err(format!("Unexpected argument for js {op}"));
        }
        match op {
            "read" => {
                let cursor = unsigned(args, "cursor", Some(0))?;
                let limit = unsigned(args, "limit", Some(DEFAULT_PAGE as u64))?;
                if !(4..=MAX_CHUNK as u64).contains(&limit) {
                    return Err("js read limit must be 4 to 16384 UTF-8 bytes".into());
                }
                run.page(key, cursor, limit as usize)
            }
            "write" | "eof" => {
                let seq = unsigned(args, "seq", None)?;
                let text = if op == "write" {
                    Some(
                        args.get("text")
                            .and_then(Value::as_str)
                            .filter(|s| (1..=MAX_CHUNK).contains(&s.len()))
                            .ok_or("js write text must be 1 to 16384 UTF-8 bytes")?,
                    )
                } else {
                    None
                };
                run.input(key, seq, text)
            }
            "stop" => {
                {
                    let state = run.state.lock().unwrap();
                    if state.terminal.is_none() {
                        run.cancel.cancel();
                    }
                }
                Ok(json!({"run":key, "status":run.status()}))
            }
            "reap" => {
                if run.state.lock().unwrap().terminal.is_none() {
                    return Err("js run is live; wait for worker completion before reap".into());
                }
                self.entries.remove(key);
                Ok(json!({"run":key,"status":"reaped"}))
            }
            _ => unreachable!(),
        }
    }
}

impl Drop for ScriptRuns {
    fn drop(&mut self) {
        for (_, run) in self.entries.values() {
            run.cancel.cancel();
        }
    }
}

fn unsigned(args: &JsonObject, key: &str, default: Option<u64>) -> Result<u64, String> {
    match args.get(key) {
        Some(v) => v.as_u64().filter(|n| *n <= MAX_SAFE_INTEGER),
        None => default,
    }
    .ok_or_else(|| format!("js {key} must be a non-negative safe integer"))
}

struct Terminal {
    at: Instant,
    status: &'static str,
    answer: Value,
    is_error: bool,
}

#[derive(Default)]
struct State {
    output: String,
    queue: VecDeque<String>,
    queued_bytes: usize,
    eof: bool,
    next_seq: u64,
    // Indexed relative to next_seq. None identifies EOF; a digest identifies a write.
    recent: VecDeque<Option<[u8; 32]>>,
    terminal: Option<Terminal>,
}

impl State {
    fn end(&mut self, terminal: Terminal) {
        self.queue.clear();
        self.queued_bytes = 0;
        self.terminal = Some(terminal);
    }
}

#[derive(Default)]
pub(crate) struct ScriptRun {
    state: Mutex<State>,
    cancel: CancellationToken,
    input_changed: Notify,
    reading: AtomicBool,
}

impl ScriptRun {
    pub(crate) fn cancel_token(&self) -> CancellationToken {
        self.cancel.clone()
    }

    pub(crate) fn cancelled(&self) -> bool {
        self.cancel.is_cancelled()
    }

    pub(crate) async fn wait_cancelled(&self) {
        self.cancel.cancelled().await
    }

    pub(crate) fn status(&self) -> &'static str {
        self.status_locked(&self.state.lock().unwrap())
    }

    fn status_locked(&self, state: &State) -> &'static str {
        if let Some(end) = &state.terminal {
            end.status
        } else if self.cancelled() {
            "stopping"
        } else if self.reading.load(Ordering::Acquire) && state.queue.is_empty() && !state.eof {
            "waiting"
        } else {
            "running"
        }
    }

    pub(crate) fn log(&self, text: &str) -> Result<(), String> {
        let mut state = self.state.lock().unwrap();
        if self.cancelled() || state.terminal.is_some() {
            return Err("js run output is closed".into());
        }
        if text.len() > MAX_OUTPUT - state.output.len() {
            return Err("js log exceeds 65536 UTF-8 bytes".into());
        }
        state.output.push_str(text);
        Ok(())
    }

    fn page(&self, key: &str, cursor: u64, limit: usize) -> Result<Value, String> {
        let state = self.state.lock().unwrap();
        let output = &state.output;
        let start = usize::try_from(cursor)
            .ok()
            .filter(|n| output.is_char_boundary(*n))
            .ok_or("js read cursor must be a UTF-8 boundary within output; use 0 or next_cursor")?;
        let mut end = (start + limit).min(output.len());
        while !output.is_char_boundary(end) {
            end -= 1;
        }
        let mut page = json!({"run":key, "status":self.status_locked(&state), "cursor":start,
            "next_cursor":end, "text":&output[start..end], "output_closed":state.terminal.is_some()});
        if let Some(terminal) = &state.terminal {
            page["answer"] = terminal.answer.clone();
            page["is_error"] = json!(terminal.is_error);
        }
        Ok(page)
    }

    fn input(&self, key: &str, seq: u64, text: Option<&str>) -> Result<Value, String> {
        let signature: Option<[u8; 32]> = text.map(|s| Sha256::digest(s.as_bytes()).into());
        let mut state = self.state.lock().unwrap();
        let next = state.next_seq;
        if seq < next {
            let offset = next - 1 - seq;
            if offset >= state.recent.len() as u64 {
                return Err(format!(
                    "js input seq {seq} is outside the replay window; next_seq is {next}"
                ));
            }
            if state.recent[state.recent.len() - 1 - offset as usize] != signature {
                return Err(format!(
                    "js input seq {seq} already accepted different input; next_seq is {next}"
                ));
            }
        } else {
            if seq != next {
                return Err(format!("js input expected seq {next}, received {seq}"));
            }
            if state.terminal.is_some() || self.cancelled() || state.eof {
                return Err(format!("js stdin is closed; next_seq is {next}"));
            }
            if next == MAX_SAFE_INTEGER {
                return Err("js input sequence exhausted".into());
            }
            if let Some(text) = text {
                if state.queue.len() >= MAX_CHUNKS
                    || text.len() > MAX_INPUT_BYTES - state.queued_bytes
                {
                    return Err(format!(
                        "js stdin queue full; wait for the script to read and retry seq {next}"
                    ));
                }
                state.queue.push_back(text.to_owned());
                state.queued_bytes += text.len();
            } else {
                state.eof = true;
            }
            if state.recent.len() == REPLAY_WINDOW {
                state.recent.pop_front();
            }
            state.recent.push_back(signature);
            state.next_seq += 1;
            self.input_changed.notify_one();
        }
        Ok(
            json!({"run":key, "status":self.status_locked(&state), "seq":seq, "next_seq":state.next_seq}),
        )
    }

    pub(crate) async fn read_input(&self, deadline: Instant) -> Result<Option<String>, String> {
        struct Reading<'a>(&'a AtomicBool);
        impl Drop for Reading<'_> {
            fn drop(&mut self) {
                self.0.store(false, Ordering::Release);
            }
        }
        if self.reading.swap(true, Ordering::AcqRel) {
            return Err("js stdin already has a waiting reader".into());
        }
        let _reading = Reading(&self.reading);
        loop {
            {
                let mut state = self.state.lock().unwrap();
                if self.cancelled() || state.terminal.is_some() {
                    return Err("js run stopped or finished".into());
                }
                if Instant::now() >= deadline {
                    return Err("js stdin deadline exceeded".into());
                }
                if let Some(text) = state.queue.pop_front() {
                    state.queued_bytes -= text.len();
                    return Ok(Some(text));
                }
                if state.eof {
                    return Ok(None);
                }
            }
            // notify_one retains a permit between checking the queue and registering this wait.
            tokio::select! {
                biased;
                _ = self.wait_cancelled() => return Err("js run stopped or disconnected".into()),
                _ = tokio::time::sleep_until(deadline.into()) => return Err("js stdin deadline exceeded".into()),
                _ = self.input_changed.notified() => (),
            }
        }
    }

    pub(crate) fn finish(&self, answer: CallToolResult) {
        let mut is_error = answer.is_error == Some(true);
        let answer = match answer.structured_content {
            Some(value) if serde_json::to_writer(AnswerBudget(MAX_ANSWER), &value).is_ok() => value,
            Some(_) => {
                is_error = true;
                json!({"error":"js terminal answer exceeds 131072 JSON bytes"})
            }
            None => {
                is_error = true;
                json!({"error":"js worker returned no structured answer"})
            }
        };
        let mut state = self.state.lock().unwrap();
        if state.terminal.is_none() {
            let at = Instant::now();
            let status = if self.cancelled() {
                "stopped"
            } else if is_error {
                "failed"
            } else {
                "completed"
            };
            state.end(Terminal {
                at,
                status,
                answer,
                is_error,
            });
            self.input_changed.notify_one();
        }
    }
}

struct AnswerBudget(usize);
impl Write for AnswerBudget {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        self.0 = self
            .0
            .checked_sub(bytes.len())
            .ok_or_else(|| io::Error::other("answer too large"))?;
        Ok(bytes.len())
    }
    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn op(
        runs: &mut ScriptRuns,
        key: &str,
        owner: &str,
        mut fields: Value,
    ) -> Result<Value, String> {
        fields["run"] = json!(key);
        runs.interact(owner, fields.as_object().unwrap())
    }

    fn read(runs: &mut ScriptRuns, key: &str) -> Value {
        op(runs, key, "a", json!({"op":"read"})).unwrap()
    }

    #[test]
    fn handles_require_the_pairing_and_owner_for_every_operation() {
        let mut a = ScriptRuns::default();
        let (id, run) = a.create("a").unwrap();
        assert_eq!(id.len(), 67);
        assert!(
            id.strip_prefix("js-")
                .unwrap()
                .bytes()
                .all(|c| c.is_ascii_digit() || matches!(c, b'a'..=b'f'))
        );
        let (other_id, _) = a.create("a").unwrap();
        assert_ne!(id, other_id);
        assert!(a.create("").is_err());
        let mut other_pairing = ScriptRuns::default();
        for fields in [
            json!({"op":"read"}),
            json!({"op":"write","seq":0,"text":"x"}),
            json!({"op":"eof","seq":0}),
            json!({"op":"stop"}),
            json!({"op":"reap"}),
        ] {
            assert_eq!(op(&mut a, &id, "b", fields.clone()).unwrap_err(), UNKNOWN);
            assert_eq!(
                op(&mut other_pairing, &id, "a", fields).unwrap_err(),
                UNKNOWN
            );
        }
        assert_eq!(run.status(), "running");
        assert!(!run.cancelled());
        for fields in [
            json!({"op":"read","seq":0}),
            json!({"op":"read","cursor":null}),
            json!({"op":"read","limit":3}),
            json!({"op":"read","limit":16385}),
            json!({"op":"write","seq":0,"text":""}),
            json!({"op":"write","seq":0,"text":5}),
            json!({"op":"write","seq":-1,"text":"x"}),
            json!({"op":"write","text":"x"}),
            json!({"op":"write","seq":0,"text":"é".repeat(8193)}),
            json!({"op":"eof","text":"x"}),
            json!({"op":"stop","scope":"a"}),
            json!({"op":"reap","force":true}),
            json!({"op":"delete"}),
        ] {
            assert!(op(&mut a, &id, "a", fields.clone()).is_err(), "{fields}");
        }
        assert_eq!(
            op(&mut a, &id, "a", json!({"op":"write","seq":0,"text":"ok"})).unwrap()["next_seq"],
            1
        );
    }

    #[test]
    fn byte_pages_are_repeatable_and_terminal_answers_are_explicit() {
        let mut runs = ScriptRuns::default();
        let (id, run) = runs.create("a").unwrap();
        run.log("ab🌵").unwrap();
        let first = json!({"op":"read","limit":4});
        let page = op(&mut runs, &id, "a", first.clone()).unwrap();
        assert_eq!(
            page,
            json!({"run":id,"status":"running","cursor":0,"next_cursor":2,
            "text":"ab","output_closed":false})
        );
        assert!(op(&mut runs, &id, "a", json!({"op":"read","cursor":3})).is_err());
        assert!(op(&mut runs, &id, "a", json!({"op":"read","cursor":7})).is_err());
        run.log("é").unwrap();
        assert_eq!(op(&mut runs, &id, "a", first).unwrap(), page);
        let value = json!({"result":null,"calls":2,"advisory":"kept"});
        run.finish(CallToolResult::structured(value.clone()));
        let page = op(
            &mut runs,
            &id,
            "a",
            json!({"op":"read","cursor":2,"limit":4}),
        )
        .unwrap();
        assert_eq!(
            page,
            json!({"run":id,"status":"completed","cursor":2,"next_cursor":6,"text":"🌵",
            "output_closed":true,"answer":value,"is_error":false})
        );
        assert_eq!(
            op(&mut runs, &id, "a", json!({"op":"read","cursor":6})).unwrap()["text"],
            "é"
        );
        assert_eq!(
            op(&mut runs, &id, "a", json!({"op":"read","cursor":8})).unwrap()["next_cursor"],
            8
        );
        run.finish(CallToolResult::structured_error(json!({"error":"late"})));
        assert!(run.log("after").is_err());
        assert_eq!(read(&mut runs, &id)["answer"], value);
        assert_eq!(
            op(&mut runs, &id, "a", json!({"op":"reap"})).unwrap()["status"],
            "reaped"
        );
        assert_eq!(
            op(&mut runs, &id, "a", json!({"op":"read"})).unwrap_err(),
            UNKNOWN
        );
    }

    #[tokio::test]
    async fn input_is_framed_ordered_and_retryable_through_eof() {
        let mut runs = ScriptRuns::default();
        let (id, run) = runs.create("a").unwrap();
        let deadline = Instant::now() + Duration::from_secs(10);
        let write = json!({"op":"write","seq":0,"text":"first\nsecond"});
        let ack = op(&mut runs, &id, "a", write.clone()).unwrap();
        assert_eq!(ack["seq"], 0);
        assert_eq!(ack["next_seq"], 1);
        for fields in [
            json!({"op":"eof","seq":0}),
            json!({"op":"write","seq":0,"text":"other"}),
            json!({"op":"eof","seq":2}),
        ] {
            assert!(op(&mut runs, &id, "a", fields).unwrap_err().contains('1'));
        }
        let eof = json!({"op":"eof","seq":2});
        op(
            &mut runs,
            &id,
            "a",
            json!({"op":"write","seq":1,"text":"third"}),
        )
        .unwrap();
        op(&mut runs, &id, "a", eof.clone()).unwrap();
        assert_eq!(
            op(&mut runs, &id, "a", write.clone()).unwrap()["next_seq"],
            3
        );
        assert_eq!(
            run.read_input(deadline).await.unwrap().as_deref(),
            Some("first\nsecond")
        );
        assert_eq!(
            run.read_input(deadline).await.unwrap().as_deref(),
            Some("third")
        );
        assert_eq!(run.read_input(deadline).await.unwrap(), None);
        assert_eq!(run.read_input(deadline).await.unwrap(), None);
        assert!(
            op(
                &mut runs,
                &id,
                "a",
                json!({"op":"write","seq":3,"text":"late"})
            )
            .is_err()
        );
        run.finish(CallToolResult::structured(
            json!({"result":"done","calls":0}),
        ));
        for retry in [write, eof] {
            assert_eq!(op(&mut runs, &id, "a", retry).unwrap()["next_seq"], 3);
        }
    }

    #[tokio::test]
    async fn input_quota_can_be_retried_without_advancing_sequence() {
        let mut runs = ScriptRuns::default();
        let (id, run) = runs.create("a").unwrap();
        let deadline = Instant::now() + Duration::from_secs(5);
        let chunk = "📦".repeat(MAX_CHUNK / 4);
        for seq in 0..4 {
            op(
                &mut runs,
                &id,
                "a",
                json!({"op":"write","seq":seq,"text":chunk}),
            )
            .unwrap();
        }
        let blocked = json!({"op":"write","seq":4,"text":"x"});
        assert!(
            op(&mut runs, &id, "a", blocked.clone())
                .unwrap_err()
                .contains("retry seq 4")
        );
        assert_eq!(run.read_input(deadline).await.unwrap().unwrap(), chunk);
        op(&mut runs, &id, "a", blocked).unwrap();
        // Three full chunks and the retried chunk are still queued.
        for seq in 5..33 {
            op(
                &mut runs,
                &id,
                "a",
                json!({"op":"write","seq":seq,"text":"x"}),
            )
            .unwrap();
        }
        assert!(
            op(
                &mut runs,
                &id,
                "a",
                json!({"op":"write","seq":33,"text":"x"})
            )
            .unwrap_err()
            .contains("queue full")
        );
        assert!(
            op(
                &mut runs,
                &id,
                "a",
                json!({"op":"write","seq":0,"text":chunk})
            )
            .unwrap_err()
            .contains("replay window")
        );
        assert_eq!(
            op(
                &mut runs,
                &id,
                "a",
                json!({"op":"write","seq":1,"text":chunk})
            )
            .unwrap()["next_seq"],
            33
        );
        // EOF seals the queue even when every data slot is occupied.
        op(&mut runs, &id, "a", json!({"op":"eof","seq":33})).unwrap();
        for _ in 0..3 {
            assert_eq!(run.read_input(deadline).await.unwrap().unwrap(), chunk);
        }
        for _ in 0..29 {
            assert_eq!(run.read_input(deadline).await.unwrap().unwrap(), "x");
        }
        assert_eq!(run.read_input(deadline).await.unwrap(), None);
    }

    #[tokio::test]
    async fn waiting_reads_wake_for_input_stop_and_pairing_drop() {
        let mut runs = ScriptRuns::default();
        let (id, run) = runs.create("a").unwrap();
        let deadline = Instant::now() + Duration::from_secs(60);
        let mut reader = Box::pin(run.read_input(deadline));
        tokio::select! { biased; _ = &mut reader => panic!("premature input"), _ = std::future::ready(()) => () }
        assert_eq!(run.status(), "waiting");
        assert!(run.read_input(deadline).await.is_err());
        run.log("prompt").unwrap();
        assert_eq!(read(&mut runs, &id)["text"], "prompt");
        drop(reader);
        assert_eq!(run.status(), "running");
        let mut reader = Box::pin(run.read_input(deadline));
        tokio::select! { biased; _ = &mut reader => panic!("premature input"), _ = std::future::ready(()) => () }
        op(
            &mut runs,
            &id,
            "a",
            json!({"op":"write","seq":0,"text":"reply"}),
        )
        .unwrap();
        assert_eq!(reader.await.unwrap().as_deref(), Some("reply"));
        let mut reader = Box::pin(run.read_input(deadline));
        tokio::select! { biased; _ = &mut reader => panic!("premature input"), _ = std::future::ready(()) => () }
        let token = run.cancel_token();
        let child = token.child_token();
        assert_eq!(
            op(&mut runs, &id, "a", json!({"op":"stop"})).unwrap()["status"],
            "stopping"
        );
        run.wait_cancelled().await;
        assert!(child.is_cancelled());
        assert!(reader.await.is_err());
        assert_eq!(
            op(&mut runs, &id, "a", json!({"op":"stop"})).unwrap()["status"],
            "stopping"
        );
        runs.prune_at(Instant::now() + RETENTION);
        assert!(op(&mut runs, &id, "a", json!({"op":"reap"})).is_err());
        let page = read(&mut runs, &id);
        assert_eq!(page["status"], "stopping");
        assert_eq!(page["output_closed"], false);
        assert!(page.get("answer").is_none());
        let diagnostics = json!({"error":"js cancelled","calls":3,"trace":["mode"]});
        run.finish(CallToolResult::structured_error(diagnostics.clone()));
        let page = read(&mut runs, &id);
        assert_eq!(page["status"], "stopped");
        assert_eq!(page["output_closed"], true);
        assert_eq!(page["answer"], diagnostics);
        assert_eq!(page["is_error"], true);
        op(&mut runs, &id, "a", json!({"op":"reap"})).unwrap();

        let (_, active) = runs.create("a").unwrap();
        let child = active.cancel_token().child_token();
        let mut reader = Box::pin(active.read_input(deadline));
        tokio::select! { biased; _ = &mut reader => panic!("premature input"), _ = std::future::ready(()) => () }
        drop(runs);
        assert!(child.is_cancelled());
        assert!(reader.await.is_err());
        assert!(active.log("orphaned").is_err());
    }

    #[tokio::test(start_paused = true)]
    async fn stdin_deadline_clears_waiting_without_consuming_future_input() {
        let mut runs = ScriptRuns::default();
        let (id, run) = runs.create("a").unwrap();
        assert!(
            run.read_input(Instant::now() + Duration::from_secs(1))
                .await
                .unwrap_err()
                .contains("deadline")
        );
        assert_eq!(run.status(), "running");
        op(
            &mut runs,
            &id,
            "a",
            json!({"op":"write","seq":0,"text":"later"}),
        )
        .unwrap();
        assert_eq!(
            run.read_input(Instant::now() + Duration::from_secs(5))
                .await
                .unwrap()
                .as_deref(),
            Some("later")
        );
    }

    #[test]
    fn racing_finish_and_stop_preserve_the_worker_answer() {
        let mut runs = ScriptRuns::default();
        let (id, run) = runs.create("a").unwrap();
        let barrier = std::sync::Barrier::new(2);
        let answer = json!({"result":42,"calls":3});
        std::thread::scope(|threads| {
            threads.spawn(|| {
                barrier.wait();
                run.finish(CallToolResult::structured(answer.clone()));
            });
            barrier.wait();
            let status = op(&mut runs, &id, "a", json!({"op":"stop"})).unwrap();
            assert!(matches!(
                status["status"].as_str(),
                Some("stopping" | "stopped" | "completed")
            ));
        });
        let page = read(&mut runs, &id);
        let expected = if run.cancelled() {
            "stopped"
        } else {
            "completed"
        };
        assert_eq!(page["status"], expected);
        assert_eq!(page["answer"], answer);
        assert_eq!(page["is_error"], false);
        assert_eq!(
            op(&mut runs, &id, "a", json!({"op":"stop"})).unwrap()["status"],
            expected
        );
        op(&mut runs, &id, "a", json!({"op":"reap"})).unwrap();
    }

    #[test]
    fn capacity_counts_live_stopping_and_retained_runs_then_expires_only_terminal() {
        let mut runs = ScriptRuns::default();
        let (completed, done) = runs.create("a").unwrap();
        let (pending, stopping) = runs.create("a").unwrap();
        op(&mut runs, &pending, "a", json!({"op":"stop"})).unwrap();
        for _ in 2..MAX_RUNS {
            runs.create("other").unwrap();
        }
        done.finish(CallToolResult::structured(json!({"result":"ok","calls":0})));
        let at = done.state.lock().unwrap().terminal.as_ref().unwrap().at;
        runs.prune_at(at + RETENTION - Duration::from_nanos(1));
        assert!(runs.create("a").is_err());
        assert_eq!(read(&mut runs, &completed)["status"], "completed");
        runs.prune_at(at + RETENTION);
        assert!(done.cancelled());
        assert_eq!(
            op(&mut runs, &completed, "a", json!({"op":"read"})).unwrap_err(),
            UNKNOWN
        );
        assert_eq!(read(&mut runs, &pending)["status"], "stopping");
        assert_eq!(stopping.status(), "stopping");
        runs.create("a").unwrap();
        assert!(runs.create("a").is_err());
    }

    #[test]
    fn rejects_overflow_without_partial_logs_or_partial_answers() {
        let mut runs = ScriptRuns::default();
        let (id, run) = runs.create("a").unwrap();
        run.log(&"x".repeat(MAX_OUTPUT - 2)).unwrap();
        assert!(run.log("123").is_err());
        run.log("é").unwrap();
        assert!(run.log("!").is_err());
        let page = op(
            &mut runs,
            &id,
            "a",
            json!({"op":"read","cursor":MAX_OUTPUT-2}),
        )
        .unwrap();
        assert_eq!(page["text"], "é");
        assert_eq!(page["next_cursor"], MAX_OUTPUT);
        run.finish(CallToolResult::structured(json!(
            "x".repeat(MAX_ANSWER - 2)
        )));
        assert_eq!(
            read(&mut runs, &id)["answer"].as_str().unwrap().len(),
            MAX_ANSWER - 2
        );
        let (id, run) = runs.create("a").unwrap();
        run.finish(CallToolResult::structured(json!(
            "x".repeat(MAX_ANSWER - 1)
        )));
        let failed = read(&mut runs, &id);
        assert_eq!(failed["status"], "failed");
        assert_eq!(failed["is_error"], true);
        assert!(
            failed["answer"]["error"]
                .as_str()
                .unwrap()
                .contains("131072")
        );
    }
}
