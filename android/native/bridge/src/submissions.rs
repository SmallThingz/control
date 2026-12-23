use serde_json::{Map, Value, json};
use sha2::{Digest, Sha256};
use std::{
    collections::{HashMap, HashSet, hash_map::Entry},
    sync::{Arc, Mutex},
    time::{Duration, SystemTime, UNIX_EPOCH},
};

const WINDOW_SECONDS: u64 = 300;
// Separate from Hub jobs: fresh keys can coalesce onto one existing job. Bound
// both completed replies and in-flight tickets, before dispatch/coalescing.
// Replies are stored as compact JSON bytes; charge an additional 256 bytes per
// entry for hashes, map slots and reservation metadata (not a total RSS budget).
const KEY_LIMIT: usize = 8192;
const CACHE_BYTES: usize = 8 * 1024 * 1024;
const ENTRY_BYTES: usize = 256;
// Successful submission replies contain only IDs/status/proofs/handles, not job
// results. Reserve the entire 32 KiB phone envelope, well above these replies,
// so remembering accepted work can never encounter a second capacity gate.
const REPLY_BYTES: usize = 32 * 1024;
const CONTROL_KEYS: usize = 256;
const CONTROL_BYTES: usize = 512 * 1024;
const CAPACITY_ERROR: &str = "Request key recovery capacity reached; retry after pending submissions finish or earlier keys expire";
type Hash = [u8; 32];

pub struct Submissions {
    scope: String,
    clock: RequestClock,
    replies: HashMap<Hash, Cached>,
    usage: Arc<Mutex<Usage>>,
    next_expiry: Option<u64>,
}

#[derive(Default)]
struct Usage {
    keys: usize,
    bytes: usize,
    pending: HashSet<Hash>,
}

// Tools holds the Hub lock through check -> dispatch -> remember. A ticket owns
// its reservation independently so the dispatch error path (`?`) releases it
// without changes to the caller, including a rejected coalescing request.
struct Reservation {
    usage: Arc<Mutex<Usage>>,
    pending: Option<Hash>,
    bytes: usize,
}

impl Reservation {
    fn acquire(usage: &Arc<Mutex<Usage>>, key: Hash, control: bool) -> Result<Self, &'static str> {
        let mut used = usage.lock().unwrap();
        if used.pending.contains(&key) {
            return Err("Request key submission is still pending");
        }
        let keys = KEY_LIMIT - if control { 0 } else { CONTROL_KEYS };
        let bytes = CACHE_BYTES - if control { 0 } else { CONTROL_BYTES };
        let reserved = ENTRY_BYTES + REPLY_BYTES;
        if used.keys >= keys || reserved > bytes.saturating_sub(used.bytes) {
            return Err(CAPACITY_ERROR);
        }
        used.keys += 1;
        used.bytes += reserved;
        used.pending.insert(key);
        Ok(Self {
            usage: Arc::clone(usage),
            pending: Some(key),
            bytes: reserved,
        })
    }

    fn commit(&mut self, reply_bytes: usize) {
        // A change to the submission protocol must reserve its largest possible
        // reply before dispatch, never discard an accepted reply after the fact.
        assert!(
            reply_bytes <= REPLY_BYTES,
            "submission reply exceeds reserved protocol envelope"
        );
        let mut used = self.usage.lock().unwrap();
        let charged = ENTRY_BYTES + reply_bytes;
        used.bytes -= self.bytes - charged;
        self.bytes = charged;
        if let Some(key) = self.pending.take() {
            used.pending.remove(&key);
        }
    }
}

impl Drop for Reservation {
    fn drop(&mut self) {
        let mut used = self.usage.lock().unwrap();
        used.keys -= 1;
        used.bytes -= self.bytes;
        if let Some(key) = self.pending.take() {
            used.pending.remove(&key);
        }
    }
}

struct RequestClock {
    boot_at_pairing: Option<Duration>,
    unix_at_pairing: Duration,
    boot_now: fn() -> Option<Duration>,
}

impl RequestClock {
    fn new(boot_now: fn() -> Option<Duration>, unix_at_pairing: Duration) -> Self {
        Self {
            boot_at_pairing: boot_now(),
            unix_at_pairing,
            boot_now,
        }
    }

    fn time(&self) -> Option<u64> {
        // Anchor Unix time once so later wall-clock adjustments cannot revive a key.
        Some(
            self.unix_at_pairing
                .saturating_add(self.elapsed()?)
                .as_secs(),
        )
    }

    fn elapsed(&self) -> Option<Duration> {
        (self.boot_now)()?.checked_sub(self.boot_at_pairing?)
    }
}

#[cfg(any(target_os = "android", target_os = "linux"))]
fn boot_time() -> Option<Duration> {
    let mut time = libc::timespec {
        tv_sec: 0,
        tv_nsec: 0,
    };
    // BOOTTIME advances during suspend, unlike the usual monotonic clock.
    if unsafe { libc::clock_gettime(libc::CLOCK_BOOTTIME, &mut time) } != 0 {
        return None;
    }
    Some(Duration::new(
        time.tv_sec.try_into().ok()?,
        time.tv_nsec.try_into().ok()?,
    ))
}

#[cfg(not(any(target_os = "android", target_os = "linux")))]
fn boot_time() -> Option<Duration> {
    use std::{sync::OnceLock, time::Instant};
    static STARTED: OnceLock<Instant> = OnceLock::new();
    Some(STARTED.get_or_init(Instant::now).elapsed())
}

pub enum Admission {
    Replay(Value),
    New(Ticket),
}

pub struct Ticket {
    key: Hash,
    fingerprint: Hash,
    expires_at: u64,
    reservation: Reservation,
}

struct Cached {
    fingerprint: Hash,
    expires_at: u64,
    reply: Box<[u8]>,
    _reservation: Reservation,
}

impl Submissions {
    pub fn new(scope: String) -> Self {
        Self::with_clock(scope, boot_time)
    }

    pub(super) fn with_clock(scope: String, boot_now: fn() -> Option<Duration>) -> Self {
        Self {
            scope,
            clock: RequestClock::new(
                boot_now,
                SystemTime::now()
                    .duration_since(UNIX_EPOCH)
                    .unwrap_or_default(),
            ),
            replies: HashMap::new(),
            usage: Arc::default(),
            next_expiry: None,
        }
    }

    pub fn scope(&self) -> &str {
        &self.scope
    }

    pub fn time(&self) -> Option<u64> {
        self.clock.time()
    }

    pub(super) fn pairing_elapsed(&self) -> Option<Duration> {
        self.clock.elapsed()
    }

    pub(super) fn prune_expired(&mut self) {
        // Expiry uses our anchored Unix clock, not Hub's elapsed pairing duration.
        if let Some(now) = self.time() {
            self.prune_expired_at(now);
        }
    }

    fn prune_expired_at(&mut self, now: u64) {
        // Completed replies only: in-flight tickets own their reservations separately.
        // next_expiry keeps ordinary polls O(1) until a completed reply is due.
        if self.next_expiry.is_some_and(|expiry| expiry <= now) {
            self.replies.retain(|_, cached| cached.expires_at > now);
            self.next_expiry = self.replies.values().map(|cached| cached.expires_at).min();
            if self.replies.is_empty() {
                self.replies = HashMap::new();
            }
        }
    }

    pub fn check(
        &mut self,
        key: &str,
        tool: &str,
        args: &Map<String, Value>,
    ) -> Result<Admission, &'static str> {
        let now = self.time().ok_or("Request key clock is unavailable")?;
        self.check_at(now, key, tool, args)
    }

    fn check_at(
        &mut self,
        now: u64,
        key: &str,
        tool: &str,
        args: &Map<String, Value>,
    ) -> Result<Admission, &'static str> {
        let (scope, tail) = key.split_once('.').ok_or("Invalid request key")?;
        let (issued, nonce) = tail.split_once('.').ok_or("Invalid request key")?;
        if !crate::valid_token(nonce)
            || issued.is_empty()
            || issued.len() > 20
            || !issued.bytes().all(|byte| byte.is_ascii_digit())
        {
            return Err("Invalid request key");
        }
        if scope != self.scope {
            return Err("Request key belongs to another phone pairing");
        }
        let issued_at: u64 = issued.parse().map_err(|_| "Invalid request key time")?;
        let expires_at = issued_at
            .checked_add(WINDOW_SECONDS)
            .ok_or("Invalid request key time")?;
        if issued_at > now || expires_at <= now {
            return Err("Request key has expired or is from the future");
        }
        self.prune_expired_at(now);
        let key = Sha256::digest(key).into();
        let fingerprint = fingerprint(tool, args);
        if let Some(cached) = self.replies.get(&key) {
            if cached.fingerprint != fingerprint {
                return Err("Request key was used with different arguments or tool");
            }
            return Ok(Admission::Replay(
                serde_json::from_slice(&cached.reply).expect("cached submission JSON"),
            ));
        }
        let control = tool == "interact"
            && matches!(
                args.get("op").and_then(Value::as_str),
                Some("read" | "stop")
            );
        let reservation = Reservation::acquire(&self.usage, key, control)?;
        Ok(Admission::New(Ticket {
            key,
            fingerprint,
            expires_at,
            reservation,
        }))
    }

    pub fn remember(&mut self, mut ticket: Ticket, reply: &Value) {
        // A ticket cannot cross a replaced pairing or overwrite an earlier
        // accepted reply. Normal callers serialize this entire transaction.
        if !Arc::ptr_eq(&self.usage, &ticket.reservation.usage) {
            return;
        }
        if let Entry::Vacant(entry) = self.replies.entry(ticket.key) {
            let reply = serde_json::to_vec(reply)
                .expect("submission JSON")
                .into_boxed_slice();
            ticket.reservation.commit(reply.len());
            self.next_expiry = Some(
                self.next_expiry
                    .map_or(ticket.expires_at, |expiry| expiry.min(ticket.expires_at)),
            );
            entry.insert(Cached {
                fingerprint: ticket.fingerprint,
                expires_at: ticket.expires_at,
                reply,
                _reservation: ticket.reservation,
            });
        }
    }
}

fn fingerprint(tool: &str, args: &Map<String, Value>) -> Hash {
    let ordered = order_fields(Value::Object(args.clone()));
    let encoded = serde_json::to_vec(&json!([tool, ordered])).expect("JSON value must serialize");
    Sha256::digest(encoded).into()
}

fn order_fields(value: Value) -> Value {
    match value {
        Value::Object(map) => {
            let mut fields: Vec<_> = map.into_iter().collect();
            fields.sort_unstable_by(|(left, _), (right, _)| left.cmp(right));
            Value::Object(
                fields
                    .into_iter()
                    .map(|(name, value)| (name, order_fields(value)))
                    .collect(),
            )
        }
        Value::Array(items) => Value::Array(items.into_iter().map(order_fields).collect()),
        value => value,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        mcp_provider::ProviderRequest,
        process::{ProcessAction, ProcessInput, ProcessStart},
        state::{AppControlAdmission, Continuations, Hub},
    };
    use std::sync::atomic::{AtomicU64, Ordering};

    mod idle_prune;

    fn key(scope: &str, issued_at: u64, nonce: usize) -> String {
        format!("{scope}.{issued_at}.{nonce:064x}")
    }

    fn usage(cache: &Submissions) -> (usize, usize, usize) {
        let usage = cache.usage.lock().unwrap();
        (usage.keys, usage.bytes, usage.pending.len())
    }

    fn ticket(
        cache: &mut Submissions,
        now: u64,
        key: &str,
        tool: &str,
        args: &Map<String, Value>,
    ) -> Ticket {
        match cache.check_at(now, key, tool, args).unwrap() {
            Admission::New(ticket) => ticket,
            Admission::Replay(_) => panic!("expected new submission"),
        }
    }

    // Same check -> dispatch -> remember transaction as Tools::submit, with a
    // fixed request-key clock and real Hub operations (no phone or launcher).
    fn submit(
        hub: &mut Hub,
        now: u64,
        key: &str,
        tool: &str,
        args: &Map<String, Value>,
        dispatch: impl FnOnce(&mut Hub) -> Result<Value, &'static str>,
    ) -> Result<Value, &'static str> {
        let ticket = match hub.submissions()?.check_at(now, key, tool, args)? {
            Admission::Replay(reply) => return Ok(reply),
            Admission::New(ticket) => ticket,
        };
        let reply = dispatch(hub)?;
        hub.submissions()?.remember(ticket, &reply);
        Ok(reply)
    }

    fn enable(hub: &mut Hub) -> Result<Value, &'static str> {
        hub.submit_provider(
            "owner",
            ProviderRequest::RequestEnable {
                provider: "dev.fixture/Service".into(),
            },
            Continuations {
                receipt: true,
                ..Default::default()
            },
        )
    }

    #[test]
    fn stalled_coalescing_flood_preserves_receipts_and_control_headroom() {
        let mut hub = Hub::default();
        hub.connect(
            vec!["android".into()],
            AppControlAdmission::Unadmitted,
            vec!["android".into()],
            0,
        )
        .unwrap();
        // Hub sweeps and explicit check_at calls must share the synthetic epoch.
        // Keep pairing elapsed time fixed; check_at below drives receipt expiry.
        hub.submissions().unwrap().clock =
            RequestClock::new(|| Some(Duration::ZERO), Duration::from_secs(100));
        let scope = hub.submissions().unwrap().scope().to_owned();
        let args = json!({"op":"request_enable", "provider":"dev.fixture/Service"})
            .as_object()
            .unwrap()
            .clone();
        let first_key = key(&scope, 100, 0);
        let first = submit(&mut hub, 100, &first_key, "apps", &args, enable).unwrap();
        assert!(first["receipt_proof"].as_str().is_some());
        // No poll or claim: thousands of fresh keys reuse a single accepted job.
        for nonce in 1..KEY_LIMIT - CONTROL_KEYS {
            let reply = submit(
                &mut hub,
                100,
                &key(&scope, 100, nonce),
                "apps",
                &args,
                enable,
            )
            .unwrap();
            assert_eq!(reply, first);
        }
        let before = usage(hub.submissions().unwrap());
        assert_eq!(before.0, KEY_LIMIT - CONTROL_KEYS);
        assert_eq!(before.2, 0);
        assert_eq!(
            submit(
                &mut hub,
                100,
                &key(&scope, 100, KEY_LIMIT),
                "apps",
                &args,
                |_| { panic!("capacity rejection must precede even job coalescing") }
            ),
            Err(CAPACITY_ERROR)
        );
        assert_eq!(usage(hub.submissions().unwrap()), before);
        // A lost acknowledgement recovers the exact proof without dispatching.
        assert_eq!(
            submit(&mut hub, 100, &first_key, "apps", &args, |_| {
                panic!("a replay must not dispatch")
            })
            .unwrap(),
            first
        );
        assert_eq!(
            submit(&mut hub, 100, &first_key, "exec", &args, |_| panic!(
                "mismatch must not dispatch"
            )),
            Err("Request key was used with different arguments or tool")
        );
        assert_eq!(enable(&mut hub).unwrap(), first); // Existing-job reuse still works.

        let started = hub
            .submit_process(
                "owner",
                "android",
                ProcessAction::Start(ProcessStart {
                    command: serde_json::from_value(json!({
                        "executable":"/system/bin/true", "argv":[], "cwd":"/"
                    }))
                    .unwrap(),
                    yield_ms: 0,
                    limit: 64,
                    agent: None,
                }),
                Continuations::default(),
                None,
            )
            .unwrap();
        let run = started["run"].as_str().unwrap().to_owned();
        let read_args = json!({"run":run, "op":"read", "cursor":0})
            .as_object()
            .unwrap()
            .clone();
        let read = |hub: &mut Hub| {
            hub.interact(
                "owner",
                &run,
                ProcessInput::Read {
                    cursor: 0,
                    limit: None,
                },
                Continuations::default(),
            )
        };
        // Reads can still reuse the startup job while ordinary keys are full.
        for nonce in 0..CONTROL_KEYS {
            let reply = submit(
                &mut hub,
                101,
                &key(&scope, 101, nonce),
                "interact",
                &read_args,
                read,
            )
            .unwrap();
            assert_eq!(reply["id"], started["id"]);
            assert_eq!(reply["outcome"], "queued");
        }
        let full = usage(hub.submissions().unwrap());
        assert_eq!(full.0, KEY_LIMIT);
        let stop_args = json!({"run":run, "op":"stop"}).as_object().unwrap().clone();
        assert_eq!(
            submit(
                &mut hub,
                101,
                &key(&scope, 101, KEY_LIMIT),
                "interact",
                &stop_args,
                |_| { panic!("full-cache stop must not cancel the existing startup job") }
            ),
            Err(CAPACITY_ERROR)
        );
        assert_eq!(usage(hub.submissions().unwrap()), full);
        assert_eq!(read(&mut hub).unwrap()["outcome"], "queued");
        assert_eq!(
            submit(&mut hub, 399, &first_key, "apps", &args, |_| {
                panic!("full-cache replay must not dispatch")
            })
            .unwrap(),
            first
        );

        // Expiry releases only the older receipts; accepted reads keep their
        // original expiry even after replay. Stop can now cancel the same run.
        let stop_key = key(&scope, 400, 0);
        let stopped = submit(&mut hub, 400, &stop_key, "interact", &stop_args, |hub| {
            hub.interact("owner", &run, ProcessInput::Stop, Continuations::default())
        })
        .unwrap();
        assert_eq!(stopped["id"], started["id"]);
        assert_eq!(stopped["outcome"], "cancelled");
        assert_eq!(usage(hub.submissions().unwrap()).0, CONTROL_KEYS + 1);
        let old_read = submit(
            &mut hub,
            400,
            &key(&scope, 101, 0),
            "interact",
            &read_args,
            |_| panic!("an accepted read must replay even after stop"),
        )
        .unwrap();
        assert_eq!(old_read["outcome"], "queued");
        // No-ack stop replay works after the run has been removed and after all
        // earlier receipts expire; there is no second stop or unknown-run error.
        assert_eq!(
            submit(&mut hub, 401, &stop_key, "interact", &stop_args, |_| {
                panic!("accepted stop must not execute twice")
            })
            .unwrap(),
            stopped
        );
        assert_eq!(
            usage(hub.submissions().unwrap()),
            (
                1,
                ENTRY_BYTES + serde_json::to_vec(&stopped).unwrap().len(),
                0
            )
        );
    }

    #[test]
    fn byte_flood_replays_without_eviction_and_recovers_all_charges_at_expiry() {
        let mut cache = Submissions::new("scope".into());
        let args = Map::new();
        let reply = Value::String("x".repeat(REPLY_BYTES - 2));
        assert_eq!(serde_json::to_vec(&reply).unwrap().len(), REPLY_BYTES);
        let charged = ENTRY_BYTES + REPLY_BYTES;
        let ordinary = (CACHE_BYTES - CONTROL_BYTES) / charged;
        for nonce in 0..ordinary {
            let ticket = ticket(&mut cache, 100, &key("scope", 100, nonce), "exec", &args);
            cache.remember(ticket, &reply);
        }
        let before = usage(&cache);
        assert_eq!(before, (ordinary, ordinary * charged, 0));
        assert!(ordinary < KEY_LIMIT - CONTROL_KEYS);
        assert!(matches!(
            cache.check_at(100, &key("scope", 100, ordinary), "exec", &args),
            Err(CAPACITY_ERROR)
        ));
        assert_eq!(usage(&cache), before);
        // An op field on another tool cannot borrow the read/stop reserve.
        let control_args = json!({"op":"stop"}).as_object().unwrap().clone();
        assert!(matches!(
            cache.check_at(100, &key("scope", 100, ordinary), "apps", &control_args),
            Err(CAPACITY_ERROR)
        ));
        let absolute = CACHE_BYTES / charged;
        for nonce in ordinary..absolute {
            let ticket = ticket(
                &mut cache,
                100,
                &key("scope", 100, nonce),
                "interact",
                &control_args,
            );
            cache.remember(ticket, &reply);
        }
        assert!(absolute > ordinary);
        let full = usage(&cache);
        assert_eq!(full, (absolute, absolute * charged, 0));
        assert!(matches!(
            cache.check_at(100, &key("scope", 100, absolute), "interact", &control_args),
            Err(CAPACITY_ERROR)
        ));
        assert!(
            matches!(cache.check_at(399, &key("scope", 100, 0), "exec", &args), Ok(Admission::Replay(value)) if value == reply)
        );
        assert_eq!(usage(&cache), full);
        assert_eq!(cache.replies.len(), absolute);
        let recovered = ticket(&mut cache, 400, &key("scope", 400, 0), "exec", &args);
        assert!(cache.replies.is_empty());
        assert_eq!(usage(&cache), (1, charged, 1));
        drop(recovered);
        assert_eq!(usage(&cache), (0, 0, 0));
    }

    #[test]
    fn stalled_dispatch_tickets_are_bounded_and_drops_release_admission() {
        let mut cache = Submissions::new("scope".into());
        let args = Map::new();
        let charged = ENTRY_BYTES + REPLY_BYTES;
        let limit = (CACHE_BYTES - CONTROL_BYTES) / charged;
        let mut pending = Vec::new();
        for nonce in 0..limit {
            pending.push(ticket(
                &mut cache,
                100,
                &key("scope", 100, nonce),
                "exec",
                &args,
            ));
        }
        assert!(cache.replies.is_empty());
        let full = usage(&cache);
        assert_eq!(full, (limit, limit * charged, limit));
        assert!(matches!(
            cache.check_at(100, &key("scope", 100, limit), "exec", &args),
            Err(CAPACITY_ERROR)
        ));
        assert!(matches!(
            cache.check_at(100, &key("scope", 100, 0), "exec", &args),
            Err("Request key submission is still pending")
        ));
        assert_eq!(usage(&cache), full);
        drop(pending.pop());
        let replacement = ticket(&mut cache, 100, &key("scope", 100, limit), "exec", &args);
        assert_eq!(usage(&cache), full);
        cache.remember(replacement, &json!({"id":"accepted"}));
        drop(pending);
        assert_eq!(
            usage(&cache),
            (1, ENTRY_BYTES + b"{\"id\":\"accepted\"}".len(), 0)
        );
        // The original failed dispatch did not consume its key.
        drop(ticket(
            &mut cache,
            100,
            &key("scope", 100, 0),
            "exec",
            &args,
        ));
        assert_eq!(usage(&cache).0, 1);
    }

    #[test]
    fn dispatch_errors_refund_reservation_and_allow_same_key_retry() {
        let mut hub = Hub::default();
        hub.connect(
            vec!["android".into()],
            AppControlAdmission::Unadmitted,
            vec![],
            0,
        )
        .unwrap();
        let scope = hub.submissions().unwrap().scope().to_owned();
        let args = Map::new();
        let key = key(&scope, 100, 0);
        assert_eq!(
            submit(&mut hub, 100, &key, "apps", &args, |_| Err(
                "dispatch rejected"
            )),
            Err("dispatch rejected")
        );
        assert_eq!(usage(hub.submissions().unwrap()), (0, 0, 0));
        let accepted = submit(&mut hub, 100, &key, "apps", &args, enable).unwrap();
        assert_eq!(
            submit(&mut hub, 100, &key, "apps", &args, |_| panic!(
                "replay dispatched"
            ))
            .unwrap(),
            accepted
        );
        assert_eq!(usage(hub.submissions().unwrap()).0, 1);
    }

    #[test]
    fn pairing_replacement_and_cache_drop_release_their_own_reservations() {
        let mut old = Submissions::new("old".into());
        let args = Map::new();
        let pending = ticket(&mut old, 100, &key("old", 100, 0), "exec", &args);
        let accepted = ticket(&mut old, 100, &key("old", 100, 1), "exec", &args);
        old.remember(accepted, &json!({"id":"old"}));
        let old_usage = Arc::clone(&old.usage);
        drop(old);
        assert_eq!(old_usage.lock().unwrap().keys, 1); // Only pending ticket survives.
        let mut new = Submissions::new("new".into());
        new.remember(pending, &json!({"id":"wrong pairing"}));
        assert!(new.replies.is_empty());
        assert_eq!(usage(&new), (0, 0, 0));
        let released = old_usage.lock().unwrap();
        assert_eq!(
            (released.keys, released.bytes, released.pending.len()),
            (0, 0, 0)
        );
    }

    #[test]
    fn elapsed_suspend_time_expires_a_retained_key() {
        static BOOT_SECONDS: AtomicU64 = AtomicU64::new(42);
        let clock = RequestClock::new(
            || Some(Duration::from_secs(BOOT_SECONDS.load(Ordering::Relaxed))),
            Duration::from_secs(1_700_000_000),
        );
        let mut cache = Submissions {
            scope: "scope".into(),
            clock,
            replies: HashMap::new(),
            usage: Arc::default(),
            next_expiry: None,
        };
        let issued = cache.time().unwrap();
        let key = format!("scope.{issued}.{:064x}", 1);
        let args = Map::new();
        let Admission::New(ticket) = cache.check(&key, "exec", &args).unwrap() else {
            panic!("expected new submission");
        };
        cache.remember(ticket, &json!({"id": "original"}));
        BOOT_SECONDS.fetch_add(301, Ordering::Relaxed);
        assert_eq!(cache.time(), Some(issued + 301));
        assert!(matches!(
            cache.check(&key, "exec", &args),
            Err("Request key has expired or is from the future")
        ));
    }

    #[test]
    fn unexpired_keys_replay_after_more_than_two_thousand_submissions() {
        let sample_count = 2049;
        let mut cache = Submissions::new("scope".into());
        let args = Map::new();
        let issued_at = 1_700_000_000;
        let expires_at = issued_at + WINDOW_SECONDS;
        let key = |index| format!("scope.{issued_at}.{index:064x}");
        for index in 0..sample_count {
            let Admission::New(ticket) = cache
                .check_at(issued_at, &key(index), "exec", &args)
                .unwrap()
            else {
                panic!("expected new submission");
            };
            cache.remember(ticket, &json!({"index": index}));
        }
        assert!(matches!(
            cache.check_at(expires_at - 1, &key(sample_count), "exec", &args),
            Ok(Admission::New(_))
        ));
        assert!(
            matches!(cache.check_at(expires_at - 1, &key(0), "exec", &args), Ok(Admission::Replay(reply)) if reply == json!({"index": 0}))
        );
        let fresh_key = format!("scope.{expires_at}.{:064x}", sample_count);
        assert!(matches!(
            cache.check_at(expires_at, &fresh_key, "exec", &args),
            Ok(Admission::New(_))
        ));
        assert!(cache.replies.is_empty());
        assert!(cache.check_at(expires_at, &key(0), "exec", &args).is_err());
    }
}
