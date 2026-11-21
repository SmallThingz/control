use serde_json::{Map, Value, json};
use sha2::{Digest, Sha256};
use std::{
    collections::HashMap,
    time::{Duration, SystemTime, UNIX_EPOCH},
};

const WINDOW_SECONDS: u64 = 300;
const CAPACITY: usize = 2048;
type Hash = [u8; 32];

pub struct Submissions {
    scope: String,
    clock: RequestClock,
    replies: HashMap<Hash, Cached>,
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
}

struct Cached {
    fingerprint: Hash,
    expires_at: u64,
    reply: Value,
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
        self.replies.retain(|_, cached| cached.expires_at > now);
        let key = Sha256::digest(key).into();
        let fingerprint = fingerprint(tool, args);
        if let Some(cached) = self.replies.get(&key) {
            if cached.fingerprint != fingerprint {
                return Err("Request key was used with different arguments or tool");
            }
            return Ok(Admission::Replay(cached.reply.clone()));
        }
        if self.replies.len() >= CAPACITY {
            return Err("Phone pairing has reached its request key capacity");
        }
        Ok(Admission::New(Ticket {
            key,
            fingerprint,
            expires_at,
        }))
    }

    pub fn remember(&mut self, ticket: Ticket, reply: &Value) {
        self.replies.insert(
            ticket.key,
            Cached {
                fingerprint: ticket.fingerprint,
                expires_at: ticket.expires_at,
                reply: reply.clone(),
            },
        );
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
    use std::sync::atomic::{AtomicU64, Ordering};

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
    fn a_full_cache_keeps_unexpired_replies_and_expired_keys_cannot_be_reused() {
        let mut cache = Submissions::new("scope".into());
        let args = Map::new();
        let issued_at = 1_700_000_000;
        let expires_at = issued_at + WINDOW_SECONDS;
        let key = |index| format!("scope.{issued_at}.{index:064x}");
        for index in 0..CAPACITY {
            let Admission::New(ticket) = cache
                .check_at(issued_at, &key(index), "exec", &args)
                .unwrap()
            else {
                panic!("expected new submission");
            };
            cache.remember(ticket, &json!({"index": index}));
        }
        assert!(
            cache
                .check_at(expires_at - 1, &key(CAPACITY), "exec", &args)
                .is_err()
        );
        assert!(
            matches!(cache.check_at(expires_at - 1, &key(0), "exec", &args), Ok(Admission::Replay(reply)) if reply == json!({"index": 0}))
        );
        let fresh_key = format!("scope.{expires_at}.{:064x}", CAPACITY);
        assert!(matches!(
            cache.check_at(expires_at, &fresh_key, "exec", &args),
            Ok(Admission::New(_))
        ));
        assert!(cache.replies.is_empty());
        assert!(cache.check_at(expires_at, &key(0), "exec", &args).is_err());
    }
}
