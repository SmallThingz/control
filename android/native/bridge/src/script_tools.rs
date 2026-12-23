//! QuickJS host bindings for catalog queries and their own receipts.
use crate::{mcp_provider::ProviderRequest, script_engine, script_runs::ScriptRun, tools::Phone};
use rmcp::{
    ServerHandler,
    model::{CallToolRequestParams, CallToolResponse, CallToolResult, JsonObject},
    service::{RequestContext, RoleServer},
};
use serde::Serialize;
use serde_json::{Value, json};
use std::{
    collections::HashMap,
    io::{self, Write},
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, AtomicUsize, Ordering},
    },
    time::{Duration, Instant},
};
use tokio::{runtime::Handle, sync::Semaphore};

const TOTAL_BYTES: usize = 4 * 1024 * 1024;
const TOTAL_EXCEEDED: &str = "js aggregate tool data exceeds 4 MiB";
const POLL: Duration = Duration::from_millis(250);
static WORKERS: Semaphore = Semaphore::const_new(2);
type Context = RequestContext<RoleServer>;

#[derive(Clone)]
pub(crate) struct ScriptOwner {
    pub(crate) pairing: String,
    pub(crate) scope: String,
    pub(crate) family: [u8; 32],
}

/// Avoid copying transient store contents, history pages or private receipts into call history.
#[derive(Clone, Default)]
pub(crate) struct PrivateScriptData(Arc<AtomicBool>);

impl PrivateScriptData {
    pub(crate) fn used(&self) -> bool {
        self.0.load(Ordering::Relaxed)
    }
}

/// Count wire bytes without allocating a serialized copy of a large attachment.
fn size(value: &impl Serialize) -> Result<usize, String> {
    struct Counter(usize);
    impl Write for Counter {
        fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
            if bytes.len() > script_engine::MAX_BYTES - self.0 {
                return Err(io::Error::other("js JSON exceeds 65536 bytes"));
            }
            self.0 += bytes.len();
            Ok(bytes.len())
        }
        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }
    let mut count = Counter(0);
    serde_json::to_writer(&mut count, value).map_err(|e| e.to_string())?;
    Ok(count.0)
}

fn only(args: &JsonObject, fields: &[&str]) -> bool {
    args.keys().all(|key| fields.contains(&key.as_str()))
}

enum Query {
    File(&'static str),
    Mode,
    Catalog { submits: bool },
    Module,
    Receipt { wait: bool },
}

impl Query {
    fn absolute_file(args: &JsonObject) -> bool {
        args.get("path").and_then(Value::as_str).is_some_and(|p| p.starts_with('/'))
            && !args.contains_key("mode") && !args.contains_key("ctx")
            && !args.contains_key("receipt_continuation")
    }

    fn parse(name: &str, args: &JsonObject) -> Result<Self, String> {
        match name {
            "js" => Err("recursive js calls are not allowed".into()),
            "mode" if args.is_empty() => Ok(Self::Mode),
            "mcp_get" => {
                if !only(args, &["name", "mode", "show_tools"])
                    || args.get("name").is_some_and(|v| !v.is_string())
                    || args.get("show_tools").is_some_and(|v| !v.is_boolean())
                {
                    return Err("invalid js catalog arguments".into());
                }
                if let Some(mode) = args.get("mode") {
                    if args.contains_key("name")
                        || !matches!(mode.as_str(), Some("active" | "inactive"))
                        || mode == "inactive" && args.get("show_tools") == Some(&Value::Bool(true))
                    {
                        return Err("invalid js catalog mode".into());
                    }
                }
                Ok(Self::Catalog {
                    submits: args.contains_key("mode"),
                })
            }
            "read" | "write" | "patch" if Self::absolute_file(args) => Ok(Self::File(match name {
                "read" => "read", "write" => "write", _ => "patch",
            })),
            "mcp" if only(args, &["source", "tool", "arguments"])
                && args.get("source").and_then(Value::as_str) == Some("files")
                && args.get("tool").and_then(Value::as_str) == Some("delete")
                && args.get("arguments").and_then(Value::as_object).is_some_and(Self::absolute_file)
                => Ok(Self::Module),
            "mcp" if only(args, &["source", "tool", "arguments"])
                && args.get("source").and_then(Value::as_str) == Some("ui")
                && args.get("tool").and_then(Value::as_str).is_some_and(control_core::is_browser_route)
                && args.get("arguments").is_some_and(Value::is_object) => Ok(Self::Module),
            "mcp" => {
                if !only(args, &["source", "tool", "arguments"])
                    || args.get("source").and_then(Value::as_str) != Some("apps")
                {
                    return Err("js permits read-only apps catalog calls only".into());
                }
                let params = match args.get("arguments") {
                    Some(Value::Object(params)) => params.clone(),
                    None => JsonObject::new(),
                    _ => return Err("apps catalog arguments must be an object".into()),
                };
                let tool = args.get("tool").and_then(Value::as_str);
                match tool {
                    Some("providers" | "discover") if params.is_empty() => (),
                    Some("tools")
                        if only(&params, &["provider", "route_ref", "cursor"])
                            && params.get("cursor").is_none_or(Value::is_string) =>
                    {
                        let mut body = params;
                        body.insert("op".into(), json!("tools"));
                        if !serde_json::from_value::<ProviderRequest>(Value::Object(body))
                            .is_ok_and(|r| r.valid())
                        {
                            return Err("invalid apps/tools arguments".into());
                        }
                    }
                    _ => return Err("unsupported js apps tool or catalog arguments".into()),
                }
                Ok(Self::Module)
            }
            "job"
                if only(args, &["id", "receipt_proof", "op"])
                    && args.get("op").is_none_or(|op| op == "get") =>
            {
                Ok(Self::Receipt { wait: false })
            }
            "$wait" => Ok(Self::Receipt { wait: true }),
            _ => Err("unsupported js tool or arguments".into()),
        }
    }
}

// Only a plain, single text block is unwrapped. Keep attachments, annotations
// and structured content together in the MCP result.
fn tool_value(result: CallToolResult) -> Result<Value, String> {
    if result.is_error == Some(true) {
        let message = result
            .content
            .first()
            .and_then(|b| b.as_text())
            .map(|b| b.text.chars().take(512).collect())
            .unwrap_or_else(|| "Control tool failed".into());
        return Err(message);
    }
    if result.meta.is_none()
        && result.structured_content.is_none()
        && let [block] = result.content.as_slice()
        && let Some(text) = block.as_text()
        && text.annotations.is_none()
        && text.meta.is_none()
    {
        if text.text.len() > script_engine::MAX_BYTES {
            return Err("js tool reply exceeds 65536 bytes".into());
        }
        return Ok(
            serde_json::from_str(&text.text).unwrap_or_else(|_| Value::String(text.text.clone()))
        );
    }
    size(&result)?;
    serde_json::to_value(result).map_err(|e| e.to_string())
}

// Catalog submissions and job/get place the authoritative receipt in their first text block.
// Additional tool-owned blocks are still returned to the script.
fn receipt_body(value: &Value) -> Option<std::borrow::Cow<'_, Value>> {
    if value.get("id").is_some() {
        return Some(std::borrow::Cow::Borrowed(value));
    }
    let text = value.get("content")?.as_array()?.first()?;
    if text.get("type")? != "text" {
        return None;
    }
    serde_json::from_str(text.get("text")?.as_str()?)
        .ok()
        .map(std::borrow::Cow::Owned)
}

#[derive(Default)]
struct Receipts(HashMap<String, (String, Value)>);

impl Receipts {
    fn remember(&mut self, value: &Value) -> Result<(), String> {
        let receipt = receipt_body(value).ok_or("missing discovery receipt")?;
        let id = receipt["id"]
            .as_str()
            .ok_or("missing discovery receipt id")?;
        let proof = receipt["receipt_proof"]
            .as_str()
            .ok_or("missing discovery receipt proof")?;
        self.0.insert(id.into(), (proof.into(), value.clone()));
        Ok(())
    }

    fn get_args(&self, input: &Value, wait: bool) -> Result<JsonObject, String> {
        let invalid = "job requires a discovery receipt issued by this js invocation";
        let receipt = receipt_body(input).ok_or(invalid)?;
        let id = receipt["id"].as_str().ok_or(invalid)?;
        let (proof, issued) = self.0.get(id).ok_or(invalid)?;
        if receipt["receipt_proof"].as_str() != Some(proof) {
            return Err(invalid.into());
        }
        // wait accepts the exact original (possibly multi-block) reply, or just its id/proof.
        if wait
            && issued != input
            && !input
                .as_object()
                .is_some_and(|a| only(a, &["id", "receipt_proof"]))
        {
            return Err("invalid js wait receipt".into());
        }
        Ok(JsonObject::from_iter([
            ("id".into(), json!(id)),
            ("receipt_proof".into(), json!(proof)),
            ("op".into(), json!("get")),
        ]))
    }
}

struct Adapter {
    phone: Phone,
    context: Context,
    deadline: Instant,
    receipts: Receipts,
    remaining: usize,
    exhausted: Arc<AtomicBool>,
    ttl_capped: Arc<AtomicBool>,
    calls: Arc<AtomicUsize>,
    report: Arc<Mutex<ScriptReport>>,
    interactive: Option<Arc<ScriptRun>>,
}

#[derive(Default, Serialize)]
struct ExecutionCount {
    tool: &'static str,
    started: usize,
    completed: usize,
    failed: usize,
}

#[derive(Default)]
struct ScriptReport {
    output: String,
    executed: Vec<ExecutionCount>,
}

impl ScriptReport {
    fn start(&mut self, tool: &'static str) -> usize {
        let index = self
            .executed
            .iter()
            .position(|entry| entry.tool == tool)
            .unwrap_or_else(|| {
                self.executed.push(ExecutionCount {
                    tool,
                    ..Default::default()
                });
                self.executed.len() - 1
            });
        self.executed[index].started += 1;
        index
    }

    fn finish(&mut self, index: usize, success: bool) {
        let entry = &mut self.executed[index];
        if success {
            entry.completed += 1;
        } else {
            entry.failed += 1;
        }
    }

    fn log(&mut self, line: &str) -> Result<(), String> {
        if self.output.len() + line.len() + 1 > script_engine::MAX_BYTES {
            return Err("console.log output exceeds 64 KiB; log a smaller selection".into());
        }
        self.output.push_str(line);
        self.output.push('\n');
        Ok(())
    }
}

impl Adapter {
    fn charge(&mut self, bytes: usize) -> Result<(), String> {
        if bytes > self.remaining {
            self.remaining = 0;
            self.exhausted.store(true, Ordering::Release);
            return Err(TOTAL_EXCEEDED.into());
        }
        self.remaining -= bytes;
        Ok(())
    }

    fn admitted(&self) -> Result<(), String> {
        if self.context.ct.is_cancelled() {
            return Err("js cancelled".into());
        }
        if Instant::now() >= self.deadline {
            return Err("js deadline exceeded".into());
        }
        self.phone.check_gate().map_err(|e| e.message.to_string())
    }

    async fn read(&mut self, name: &'static str, args: JsonObject) -> Result<Value, String> {
        self.admitted()?;
        let label = if name == "mcp" {
            match args.get("tool").and_then(Value::as_str) {
                Some("providers") => "apps.providers",
                Some("discover") => "apps.discover",
                Some("tools") => "apps.tools",
                _ => name,
            }
        } else {
            name
        };
        let mut attempt = None;
        let params = CallToolRequestParams::new(name).with_arguments(args);
        let context = self.context.clone();
        let response = tokio::select! {
            biased;
            _ = context.ct.cancelled() => return Err("js cancelled".into()),
            _ = tokio::time::sleep_until(self.deadline.into()) => return Err("js deadline exceeded".into()),
            res = async {
                attempt = Some(self.report.lock().unwrap().start(label));
                self.calls.fetch_add(1, Ordering::Relaxed);
                Box::pin(self.phone.call_tool(params, context.clone())).await
            } => res.map_err(|e| e.message.to_string())?,
        };
        let CallToolResponse::Complete(result) = response else {
            return Err("Control tool requires a separate interaction".into());
        };
        self.report
            .lock()
            .unwrap()
            .finish(attempt.unwrap(), result.is_error != Some(true));
        self.admitted()?;
        let value = tool_value(result)?;
        self.charge(size(&value)?)?;
        Ok(value)
    }

    async fn dispatch(&mut self, name: &str, input: Value) -> Result<Value, String> {
        self.admitted()?;
        if (name != "mcp_get" || input.get("mode").is_some())
            && let Some(marker) = self.context.extensions.get::<PrivateScriptData>()
        {
            marker.0.store(true, Ordering::Relaxed);
        }
        self.charge(name.len() + size(&input)?)?;
        let result = match name {
            "$log" => {
                let line = input["text"].as_str().ok_or("console.log requires text")?;
                if let Some(run) = &self.interactive {
                    run.log(&format!("{line}\n"))
                } else {
                    self.report.lock().unwrap().log(line)
                }
                .map(|()| Value::Null)
            }
            "$stdin" => {
                if let Some(run) = &self.interactive {
                    let input = tokio::select! {
                        biased;
                        _ = self.context.ct.cancelled() => Err("js cancelled".into()),
                        input = run.read_input(self.deadline) => input,
                    };
                    input.and_then(|chunk| {
                        self.admitted()?;
                        let value = chunk.map(Value::String).unwrap_or(Value::Null);
                        self.charge(size(&value)?)?;
                        Ok(value)
                    })
                } else {
                    Err("stdin.read() needs an async script. Start js with async:true, then use interact write or eof.".into())
                }
            }
            "$save" | "$load" | "$remove" | "$history" | "$historyGet" | "$historyInvite" | "$historyJoin" | "$historyLeave" => {
                let label = match name {
                    "$save" => "state.save",
                    "$load" => "state.load",
                    "$remove" => "state.remove",
                    "$historyGet" => "state.history.get",
                    "$historyInvite" => "state.history.invite",
                    "$historyJoin" => "state.history.join",
                    "$historyLeave" => "state.history.leave",
                    _ => "state.history",
                };
                let attempt = self.report.lock().unwrap().start(label);
                let result = self.script_state(name, input);
                self.report.lock().unwrap().finish(attempt, result.is_ok());
                result.and_then(|value| {
                    self.charge(size(&value)?)?;
                    Ok(value)
                })
            }
            _ => self.query(name, input).await,
        };
        if let Err(message) = &result {
            self.charge(message.len())?;
        }
        result
    }

    fn script_state(&self, operation: &str, mut input: Value) -> Result<Value, String> {
        let owner = self
            .context
            .extensions
            .get::<ScriptOwner>()
            .ok_or("js state requires a connected phone and an authenticated agent session")?;
        let mut hub = self.phone.hub.lock().unwrap();
        self.admitted()?;
        let (store, history) = hub.script_data(&owner.pairing).ok_or("js pairing ended")?;
        match operation {
            "$historyGet" => {
                let id = input["id"].as_str().ok_or("Pass the id from a history entry")?;
                let include_subagents = input.get("includeSubagents").and_then(Value::as_bool) == Some(true);
                return Ok(history.get(&owner.scope, id, include_subagents).unwrap_or(Value::Null));
            }
            "$historyInvite" => {
                let label = input["label"].as_str().ok_or("state.history.invite requires a label")?;
                return history.invite(&owner.scope, &owner.family, label).map(Value::String);
            }
            "$historyJoin" => {
                let invite = input["invite"].as_str().ok_or("Pass the parent's invitation to state.history.join")?;
                history.join(&owner.scope, &owner.family, invite)?;
                return Ok(Value::Null);
            }
            "$historyLeave" => return Ok(Value::Bool(history.leave(&owner.scope))),
            _ => {}
        }
        if operation == "$history" {
            let limit = input["limit"]
                .as_u64()
                .filter(|n| (1..=50).contains(n))
                .ok_or("history limit must be 1 to 50")?;
            let before = input["before"].as_str();
            return if input.get("includeSubagents").and_then(Value::as_bool) == Some(true) {
                history.page_with_subagents(&owner.scope, limit as usize, before)
            } else {
                history.page(&owner.scope, limit as usize, before)
            }.map_err(str::to_owned);
        }
        let key = input
            .get_mut("key")
            .map(Value::take)
            .ok_or("missing store key")?;
        let key = key.as_str().ok_or("store key must be a string")?;
        match operation {
            "$save" => {
                let ttl = input["ttl"].as_u64().ok_or("invalid store TTL")?;
                let value = input.get_mut("value").ok_or("missing store value")?.take();
                store
                    .set(&owner.scope, key, value, Some(ttl))
                    .map_err(|e| e.to_string())?;
                if input["capped"] == true || ttl > 86_400 {
                    self.ttl_capped.store(true, Ordering::Relaxed);
                }
                Ok(Value::Null)
            }
            "$load" => store
                .get(&owner.scope, key)
                .map(|v| Value::Array(v.into_iter().collect()))
                .map_err(|e| e.to_string()),
            "$remove" => store
                .remove(&owner.scope, key)
                .map(Value::Bool)
                .map_err(|e| e.to_string()),
            _ => unreachable!(),
        }
    }

    async fn query(&mut self, name: &str, input: Value) -> Result<Value, String> {
        let args = input
            .as_object()
            .ok_or("js tool arguments must be an object")?;
        let query = Query::parse(name, args)?;
        let (name, submits) = match query {
            Query::File(name) => (name, true),
            Query::Mode => ("mode", false),
            Query::Catalog { submits } => ("mcp_get", submits),
            Query::Module => ("mcp", args.get("tool").and_then(Value::as_str) != Some("browsers")),
            Query::Receipt { wait } => {
                let args = self.receipts.get_args(&input, wait)?;
                loop {
                    if wait {
                        self.charge("job".len() + size(&args)?)?;
                    }
                    let value = self.read("job", args.clone()).await?;
                    if !wait {
                        return Ok(value);
                    }
                    let body = receipt_body(&value).ok_or("invalid job receipt")?;
                    let pending = match body["outcome"].as_str() {
                        Some(
                            "queued"
                            | "claimed"
                            | "awaiting_approval"
                            | "awaiting_provider_consent",
                        ) => true,
                        Some(_) => false,
                        None => return Err("missing job outcome".into()),
                    };
                    if !pending {
                        return Ok(value);
                    }
                    tokio::select! {
                        biased;
                        _ = self.context.ct.cancelled() => return Err("js cancelled".into()),
                        _ = tokio::time::sleep_until((Instant::now() + POLL).min(self.deadline).into()) => (),
                    }
                }
            }
        };
        let value = self.read(name, args.clone()).await?;
        if submits {
            self.receipts.remember(&value)?;
        }
        Ok(value)
    }
}

fn failure(message: impl Into<String>, calls: usize) -> CallToolResult {
    CallToolResult::structured_error(json!({"error":message.into(), "calls":calls}))
}

pub(crate) async fn run(
    phone: Phone,
    mut args: JsonObject,
    mut context: Context,
) -> CallToolResult {
    let Some(Value::String(code)) = args.remove("code") else {
        return failure(
            "js requires a string code argument, for example: console.log(1 + 2)",
            0,
        );
    };
    let background = match args.remove("async") {
        None => false,
        Some(Value::Bool(value)) => value,
        _ => return failure("async must be true or false", 0),
    };
    if !args.is_empty() {
        return failure(
            "js accepts code and optional async. Put values inside code or use state.load(key).",
            0,
        );
    }
    if code.len() > script_engine::MAX_BYTES {
        return failure("js code exceeds 65536 bytes", 0);
    }
    let Ok(permit) = WORKERS.try_acquire() else {
        return failure("js workers are busy", 0);
    };
    if background {
        let Some(owner) = context.extensions.get::<ScriptOwner>() else {
            return failure(
                "Async js needs a connected phone and an authenticated agent session",
                0,
            );
        };
        let registration = {
            let mut hub = phone.hub.lock().unwrap();
            hub.sweep();
            hub.script_runs(&owner.pairing)
                .ok_or_else(|| "The phone pairing for this script ended".to_string())
                .and_then(|runs| runs.create(&owner.scope))
        };
        let (id, run) = match registration {
            Ok(registered) => registered,
            Err(error) => return failure(error, 0),
        };
        // A normal HTTP response ends the submission request. The paired registry now owns
        // cancellation and the result, including while the client is between polls.
        context.ct = run.cancel_token().child_token();
        tokio::spawn(async move {
            let answer = execute(phone, code, context, permit, Some(run.clone())).await;
            run.finish(answer);
        });
        return CallToolResult::structured(json!({"run":id,"status":"running"}));
    }
    context.ct = context.ct.child_token();
    execute(phone, code, context, permit, None).await
}

#[derive(Clone)]
pub(crate) struct BrowserOnly;

async fn execute(
    phone: Phone,
    code: String,
    context: Context,
    permit: tokio::sync::SemaphorePermit<'static>,
    interactive: Option<Arc<ScriptRun>>,
) -> CallToolResult {
    let deadline = Instant::now() + script_engine::MAX_DURATION;
    let _cancel_on_drop = context.ct.clone().drop_guard();
    let cancel = context.ct.clone();
    let request_cancel = cancel.clone();
    let gate = phone.clone();
    let handle = Handle::current();
    let calls = Arc::new(AtomicUsize::new(0));
    let exhausted = Arc::new(AtomicBool::new(false));
    let ttl_capped = Arc::new(AtomicBool::new(false));
    let report = Arc::new(Mutex::new(ScriptReport::default()));
    let browser_only = context.extensions.get::<BrowserOnly>().is_some();
    let mut adapter = Adapter {
        phone,
        context,
        deadline,
        receipts: Receipts::default(),
        remaining: TOTAL_BYTES,
        exhausted: exhausted.clone(),
        ttl_capped: ttl_capped.clone(),
        calls: calls.clone(),
        report: report.clone(),
        interactive,
    };
    let mut worker = tokio::task::spawn_blocking(move || {
        let _permit = permit;
        let budget_stop = exhausted.clone();
        let result = script_engine::run_with_mode(
            browser_only,
            &code,
            deadline,
            move || {
                cancel.is_cancelled()
                    || budget_stop.load(Ordering::Acquire)
                    || gate.check_gate().is_err()
            },
            move |name, args| handle.block_on(adapter.dispatch(name, args)),
        );
        if exhausted.load(Ordering::Acquire) {
            Err(TOTAL_EXCEEDED.into())
        } else {
            result
        }
    });
    let result = tokio::select! {
        biased;
        _ = request_cancel.cancelled() => Err("js cancelled"),
        _ = tokio::time::sleep_until(deadline.into()) => Err("js deadline exceeded"),
        done = &mut worker => Ok(done),
    };
    let terminal = match result {
        Ok(Ok(value)) => value,
        Ok(Err(_)) => Err("js worker stopped".to_owned()),
        Err(reason) => {
            request_cancel.cancel();
            worker.abort();
            // abort() cannot interrupt a started blocking task. The VM and its tool/IO
            // waits observe cancellation; drain the worker before publishing a terminal result.
            let _ = worker.await;
            Err(reason.to_owned())
        }
    };
    let n = calls.load(Ordering::Relaxed);
    let failed = terminal.is_err();
    let mut payload = match terminal {
        Ok(value) => json!({"result":value,"calls":n}),
        Err(error) => json!({"error":error,"calls":n}),
    };
    let report = report.lock().unwrap();
    if !report.output.is_empty() {
        payload["output"] = json!(report.output);
    }
    if failed && !report.executed.is_empty() {
        payload["executed"] = json!(report.executed);
    }
    let capped = ttl_capped.load(Ordering::Relaxed);
    if capped {
        payload["advisory"] = json!(script_engine::SNAPSHOT_TTL_ADVISORY);
    }
    let mut answer = if failed {
        CallToolResult::structured_error(payload)
    } else {
        CallToolResult::structured(payload)
    };
    if capped {
        answer.content.push(rmcp::model::ContentBlock::text(
            script_engine::SNAPSHOT_TTL_ADVISORY,
        ));
    }
    answer
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        app_tools::AppTools,
        state::{AppControlAdmission, Hub},
    };
    use rmcp::{
        model::{ContentBlock, RequestId},
        service::serve_directly,
        transport::OneshotTransport,
    };
    use std::sync::Mutex;

    #[test]
    fn raw_names_and_options_are_checked_before_dispatch() {
        for (name, args) in [
            ("js", json!({})),
            ("function", json!({})),
            ("exec", json!({})),
            ("mode", json!({"source":"apps"})),
            ("job", json!({"op":"cancel"})),
            ("mcp_get", json!({"name":"apps","mode":"active"})),
            ("mcp_get", json!({"mode":"inactive","show_tools":true})),
            (
                "mcp_get",
                json!({"mode":"active","request_key":"unrelated"}),
            ),
            ("mcp", json!({"source":"ui","tool":"tools"})),
            ("mcp", json!({"source":"apps","tool":"batch"})),
            ("mcp", json!({"source":"apps","tool":"call","arguments":{}})),
            ("mcp", json!({"source":"apps","tool":"providers","file":{}})),
            (
                "mcp",
                json!({"source":"apps","tool":"discover","arguments":{"op":"call"}}),
            ),
            (
                "mcp",
                json!({"source":"apps","tool":"tools","arguments":{"provider":"x/y","route_ref":"a".repeat(32),"cancel_continuation":true}}),
            ),
        ] {
            assert!(
                Query::parse(name, args.as_object().unwrap()).is_err(),
                "{name}: {args}"
            );
        }
        for (name, args) in [
            ("mcp_get", json!({"name":"apps/call","show_tools":true})),
            ("mcp_get", json!({"mode":"active","show_tools":true})),
            ("mcp_get", json!({"mode":"inactive"})),
            ("mcp", json!({"source":"apps","tool":"discover"})),
            (
                "mcp",
                json!({"source":"apps","tool":"tools","arguments":{"provider":"x/y","route_ref":"a".repeat(32),"cursor":"next"}}),
            ),
        ] {
            assert!(
                Query::parse(name, args.as_object().unwrap()).is_ok(),
                "{name}: {args}"
            );
        }
    }

    #[test]
    fn receipts_are_isolated_by_eval_and_proof_and_wait_rejects_forged_fields() {
        let mut own = Receipts::default();
        let issued = json!({"id":"a","receipt_proof":"private","outcome":"queued"});
        own.remember(&issued).unwrap();
        for args in [
            json!({"id":"a"}),
            json!({"id":"b","receipt_proof":"private"}),
            json!({"id":"a","receipt_proof":"other"}),
        ] {
            assert!(own.get_args(&args, true).is_err());
            assert!(own.get_args(&args, false).is_err());
        }
        assert!(Receipts::default().get_args(&issued, true).is_err());
        let mut forged = issued.clone();
        forged["extra"] = json!("x");
        assert!(own.get_args(&forged, true).is_err());
        assert_eq!(own.get_args(&issued, true).unwrap()["op"], "get");
    }

    #[test]
    fn result_conversion_preserves_attachments_and_checks_wire_limits() {
        let complete = CallToolResult::success(vec![
            ContentBlock::text("{\"id\":5}"),
            ContentBlock::image("AA==", "image/png"),
        ]);
        assert_eq!(
            tool_value(complete.clone()).unwrap(),
            serde_json::to_value(complete).unwrap()
        );
        let huge = CallToolResult::success(vec![
            ContentBlock::text("small"),
            ContentBlock::text("x".repeat(script_engine::MAX_BYTES)),
        ]);
        assert!(tool_value(huge).is_err());
        assert_eq!(
            size(&json!("a".repeat(script_engine::MAX_BYTES - 2))).unwrap(),
            script_engine::MAX_BYTES
        );
    }

    #[tokio::test(flavor = "current_thread")]
    async fn same_eval_catalog_job_and_wait_keep_current_thread_free_and_inbox_at_outer_boundary() {
        let hub = Arc::new(Mutex::new(Hub::default()));
        hub.lock()
            .unwrap()
            .connect(
                vec!["android".into()],
                AppControlAdmission::Enabled,
                vec![],
                0,
            )
            .unwrap();
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(dir.path().join("topics.sqlite3"), []).unwrap();
        let inbox = Arc::new(AtomicUsize::new(0));
        let reads = inbox.clone();
        let app = AppTools::open(
            dir.path().into(),
            Some(Arc::new(move |_, args| {
                assert_eq!(args["action"], "inbox");
                reads.fetch_add(1, Ordering::Relaxed);
                Ok(json!({"batch_id":"batch","messages":[{"text":"outer-only-topic"}]}))
            })),
        )
        .unwrap();
        let phone = Phone::new(hub.clone(), Some(Arc::new(app)));
        let notification =
            serde_json::from_value(json!({"jsonrpc":"2.0","method":"notifications/initialized"}))
                .unwrap();
        let (transport, _rx) = OneshotTransport::<RoleServer>::new(notification);
        let service = serve_directly(phone.clone(), transport, None);
        let mut context = Context::new(RequestId::Number(1), service.peer().clone());
        context.meta =
            serde_json::from_value(json!({"openai/session":"script-test-actor"})).unwrap();
        let report =
            json!({"mcp_result":{"op":"providers","status":"ok","value":{"providers":[]}}});
        let simulate_phone = async {
            loop {
                let req = hub.lock().unwrap().poll()["request"].clone();
                if let Some(id) = req["id"].as_str() {
                    assert_eq!(req["provider_request"]["op"], "providers");
                    tokio::time::sleep(Duration::from_millis(100)).await;
                    let mut hub = hub.lock().unwrap();
                    hub.claim(id).unwrap();
                    hub.finish(
                        id,
                        "completed",
                        Some(serde_json::from_value(report.clone()).unwrap()),
                        None,
                    )
                    .unwrap();
                    return;
                }
                tokio::time::sleep(Duration::from_millis(5)).await;
            }
        };
        let script = r#"
            if (typeof input !== 'undefined') throw Error('unexpected input binding');
            for (let i=0; i<36; ++i) {
                const mode = await tools.mode();
                if (!mode.connected || !mode.openai_session_present || mode.content) throw Error('wrong mode or actor');
            }
            const receipt = await tools.apps.providers();
            const reading = await tools.call('job',{id:receipt.id, receipt_proof:receipt.receipt_proof});
            if (reading.id !== receipt.id) throw Error('invalid first read');
            return (await tools.wait(receipt)).mcp_result;
        "#;
        let req = CallToolRequestParams::new("js")
            .with_arguments(JsonObject::from_iter([("code".into(), json!(script))]));
        let scenario =
            async { tokio::join!(simulate_phone, phone.call_tool(req, context.clone())).1 };
        let response = tokio::time::timeout(Duration::from_secs(8), scenario)
            .await
            .unwrap()
            .unwrap();
        let CallToolResponse::Complete(result) = response else {
            panic!("unexpected response")
        };
        assert_eq!(result.is_error, Some(false), "{result:?}");
        let value = result.structured_content.unwrap();
        assert_eq!(value["result"], report["mcp_result"]);
        assert!(value["calls"].as_u64().unwrap() >= 39);
        assert_eq!(inbox.load(Ordering::Relaxed), 1);
        assert_eq!(result.content.len(), 2);
        assert!(
            result.content[1]
                .as_text()
                .unwrap()
                .text
                .contains("outer-only-topic")
        );

        for (key, extra) in [
            ("input", Value::Null),
            ("input", json!({"x":1})),
            ("other", json!(false)),
        ] {
            let args = JsonObject::from_iter([
                ("code".into(), json!("return await tools.mode();")),
                (key.into(), extra),
            ]);
            let req = CallToolRequestParams::new("js").with_arguments(args);
            let CallToolResponse::Complete(answer) =
                phone.call_tool(req, context.clone()).await.unwrap()
            else {
                unreachable!()
            };
            assert_eq!(answer.is_error, Some(true));
            assert_eq!(
                answer.structured_content.unwrap(),
                json!({"error":"js accepts code and optional async. Put values inside code or use state.load(key).","calls":0})
            );
        }

        let denied = CallToolRequestParams::new("js").with_arguments(JsonObject::from_iter([(
            "code".into(),
            json!("return await tools.call('js',{});"),
        )]));
        let CallToolResponse::Complete(answer) =
            phone.call_tool(denied, context.clone()).await.unwrap()
        else {
            unreachable!()
        };
        assert_eq!(answer.is_error, Some(true));
        assert_eq!(answer.structured_content.unwrap()["calls"], 0);

        // Even a denied private read charges its diagnostic before JS can catch it.
        let input = json!({"key":"missing"});
        let mut adapter = Adapter {
            phone: phone.clone(),
            context: context.clone(),
            deadline: Instant::now() + script_engine::MAX_DURATION,
            receipts: Receipts::default(),
            remaining: "$load".len() + size(&input).unwrap(),
            report: Default::default(),
            interactive: None,
            exhausted: Default::default(),
            ttl_capped: Default::default(),
            calls: Default::default(),
        };
        assert_eq!(
            adapter.dispatch("$load", input).await.unwrap_err(),
            TOTAL_EXCEEDED
        );
        assert!(adapter.exhausted.load(Ordering::Relaxed));

        // Catching a validation exception inside JS cannot reset the total budget.
        let code = "const x = 'x'.repeat(64000); for(let i=0; i<100; ++i) { try { await tools.call('blocked',{x}); } catch {} }";
        let exhausted = run(
            phone.clone(),
            JsonObject::from_iter([("code".into(), json!(code))]),
            context.clone(),
        )
        .await;
        assert_eq!(
            exhausted.structured_content.unwrap(),
            json!({"error":TOTAL_EXCEEDED, "calls":0})
        );

        let cancel_wait = async {
            loop {
                if !hub.lock().unwrap().poll()["request"].is_null() {
                    context.ct.cancel();
                    break;
                }
                tokio::time::sleep(Duration::from_millis(5)).await;
            }
        };
        let waiting = CallToolRequestParams::new("js").with_arguments(JsonObject::from_iter([(
            "code".into(),
            json!("return await tools.wait(await tools.apps.providers());"),
        )]));
        let scenario =
            async { tokio::join!(cancel_wait, phone.call_tool(waiting, context.clone())).1 };
        let response = tokio::time::timeout(Duration::from_secs(2), scenario)
            .await
            .unwrap()
            .unwrap();
        let CallToolResponse::Complete(answer) = response else {
            unreachable!()
        };
        assert_eq!(answer.is_error, Some(true));
        assert!(
            answer.structured_content.unwrap()["error"]
                .as_str()
                .unwrap()
                .contains("cancel")
        );
    }
}
