//! Pairing-owned, in-memory script data. The caller serializes operations with the Hub lock.
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::{
    collections::HashMap,
    fmt, io,
    time::{Duration, Instant},
};

const DEFAULT_TTL: u64 = 900;
const MAX_TTL: u64 = 86_400;
const MAX_KEY_BYTES: usize = 128;
const MAX_VALUE_BYTES: usize = 64 * 1024;
const MAX_KEYS: usize = 128;
const MAX_SCOPE_BYTES: usize = 256 * 1024;
const MAX_SCOPES: usize = 128;
const MAX_STORE_BYTES: usize = 1024 * 1024;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum StoreError {
    InvalidScope,
    InvalidKey,
    InvalidTtl,
    InvalidValue,
    ValueTooLarge,
    ScopeFull,
    StoreFull,
}

impl fmt::Display for StoreError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(match self {
            Self::InvalidScope => "script storage requires a scope",
            Self::InvalidKey => "store key must be 1 to 128 UTF-8 bytes",
            Self::InvalidTtl => "store TTL must be a positive integer number of seconds",
            Self::InvalidValue => "store value must be readable JSON",
            Self::ValueTooLarge => "store value exceeds 64 KiB of JSON",
            Self::ScopeFull => "script storage scope quota exceeded",
            Self::StoreFull => "script storage pairing quota exceeded",
        })
    }
}

impl std::error::Error for StoreError {}

struct Entry {
    json: Box<[u8]>,
    expires: Instant,
}

#[derive(Default)]
struct Scope {
    entries: HashMap<Box<str>, Entry>,
    // Key UTF-8 bytes plus compact JSON bytes.
    bytes: usize,
}

#[derive(Default)]
pub(crate) struct ScriptStore {
    // Hash caller-supplied scope names to keep the namespace overhead bounded.
    scopes: HashMap<[u8; 32], Scope>,
    next_expiry: Option<Instant>,
}

impl ScriptStore {
    pub(crate) fn new() -> Self {
        Self::default()
    }

    pub(crate) fn get(&mut self, scope: &str, key: &str) -> Result<Option<Value>, StoreError> {
        self.get_at(scope, key, Instant::now())
    }

    /// Returns true only when this call removes a live entry in the caller's scope.
    pub(crate) fn remove(&mut self, scope: &str, key: &str) -> Result<bool, StoreError> {
        self.remove_at(scope, key, Instant::now())
    }

    pub(crate) fn set(
        &mut self,
        scope: &str,
        key: &str,
        value: Value,
        ttl_seconds: Option<u64>,
    ) -> Result<(), StoreError> {
        self.set_at(scope, key, value, ttl_seconds, Instant::now())
    }

    fn get_at(
        &mut self,
        scope: &str,
        key: &str,
        now: Instant,
    ) -> Result<Option<Value>, StoreError> {
        self.prune(now);
        let id = scope_id(scope, key)?;
        self.scopes
            .get(&id)
            .and_then(|s| s.entries.get(key))
            .map(|e| serde_json::from_slice(&e.json).map_err(|_| StoreError::InvalidValue))
            .transpose()
    }

    fn set_at(
        &mut self,
        scope: &str,
        key: &str,
        value: Value,
        ttl_seconds: Option<u64>,
        now: Instant,
    ) -> Result<(), StoreError> {
        self.prune(now);
        let id = scope_id(scope, key)?;
        let ttl = ttl_seconds.unwrap_or(DEFAULT_TTL).min(MAX_TTL);
        if ttl == 0 {
            return Err(StoreError::InvalidTtl);
        }
        let json = encode(&value)?;
        let added = key.len() + json.len();
        let scope = self.scopes.get(&id);
        let old = scope.and_then(|s| s.entries.get(key));
        let removed = old.map_or(0, |e| key.len() + e.json.len());
        let scope_bytes = scope.map_or(0, |s| s.bytes) - removed + added;
        if scope_bytes > MAX_SCOPE_BYTES
            || (old.is_none() && scope.is_some_and(|s| s.entries.len() == MAX_KEYS))
        {
            return Err(StoreError::ScopeFull);
        }
        let total_bytes: usize = self.scopes.values().map(|s| s.bytes).sum();
        if total_bytes - removed + added > MAX_STORE_BYTES
            || (scope.is_none() && self.scopes.len() == MAX_SCOPES)
        {
            return Err(StoreError::StoreFull);
        }
        let expires = now + Duration::from_secs(ttl);
        let scope = self.scopes.entry(id).or_default();
        scope.entries.insert(key.into(), Entry { json, expires });
        scope.bytes = scope_bytes;
        self.next_expiry = Some(self.next_expiry.map_or(expires, |prior| prior.min(expires)));
        Ok(())
    }

    fn remove_at(&mut self, scope: &str, key: &str, now: Instant) -> Result<bool, StoreError> {
        self.prune(now);
        let id = scope_id(scope, key)?;
        let Some(scope) = self.scopes.get_mut(&id) else {
            return Ok(false);
        };
        let Some(entry) = scope.entries.remove(key) else {
            return Ok(false);
        };
        scope.bytes -= key.len() + entry.json.len();
        if scope.entries.is_empty() {
            self.scopes.remove(&id);
            if self.scopes.is_empty() {
                self.next_expiry = None;
            }
        }
        Ok(true)
    }

    pub(crate) fn prune(&mut self, now: Instant) {
        if self.next_expiry.is_none_or(|first| first > now) {
            return;
        }
        let mut next: Option<Instant> = None;
        self.scopes.retain(|_, scope| {
            scope.entries.retain(|key, entry| {
                if entry.expires <= now {
                    scope.bytes -= key.len() + entry.json.len();
                    return false;
                }
                next = Some(next.map_or(entry.expires, |prior| prior.min(entry.expires)));
                true
            });
            !scope.entries.is_empty()
        });
        self.next_expiry = next;
    }
}

fn scope_id(scope: &str, key: &str) -> Result<[u8; 32], StoreError> {
    if scope.is_empty() {
        return Err(StoreError::InvalidScope);
    }
    if !(1..=MAX_KEY_BYTES).contains(&key.len()) {
        return Err(StoreError::InvalidKey);
    }
    Ok(Sha256::digest(scope.as_bytes()).into())
}

fn encode(value: &Value) -> Result<Box<[u8]>, StoreError> {
    struct Buffer(Vec<u8>);
    impl io::Write for Buffer {
        fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
            if bytes.len() > MAX_VALUE_BYTES - self.0.len() {
                return Err(io::Error::other("value too large"));
            }
            self.0.extend_from_slice(bytes);
            Ok(bytes.len())
        }

        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }

    let mut buffer = Buffer(Vec::new());
    serde_json::to_writer(&mut buffer, value).map_err(|_| StoreError::ValueTooLarge)?;
    // A Value constructed in Rust can exceed the JSON parser's nesting limit.
    // Only commit bytes that get() can decode.
    serde_json::from_slice::<Value>(&buffer.0).map_err(|_| StoreError::InvalidValue)?;
    Ok(buffer.0.into_boxed_slice())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::sync::{Arc, Barrier, Mutex};

    fn after(start: Instant, seconds: u64) -> Instant {
        start + Duration::from_secs(seconds)
    }

    fn string_of_json_size(bytes: usize) -> Value {
        Value::String("x".repeat(bytes - 2))
    }

    #[test]
    fn remove_distinguishes_stored_null_from_missing_and_respects_scope() {
        let mut store = ScriptStore::new();
        store.set("a", "key", Value::Null, None).unwrap();
        store.set("b", "key", json!(7), None).unwrap();
        assert_eq!(store.remove("", "key"), Err(StoreError::InvalidScope));
        assert_eq!(store.remove("a", ""), Err(StoreError::InvalidKey));
        assert_eq!(store.remove("unseen", "key"), Ok(false));
        assert_eq!(store.remove("a", "key"), Ok(true));
        assert_eq!(store.remove("a", "key"), Ok(false));
        assert_eq!(store.get("a", "key"), Ok(None));
        assert_eq!(store.get("b", "key"), Ok(Some(json!(7))));
        assert_eq!(store.scopes.len(), 1);
        assert_eq!(store.remove("b", "key"), Ok(true));
        assert!(store.scopes.is_empty());
        assert_eq!(store.next_expiry, None);
    }

    #[test]
    fn remove_and_idle_sweep_apply_the_same_expiry_boundary() {
        let mut store = ScriptStore::new();
        let start = Instant::now();
        for (scope, ttl) in [("first", 1), ("also_first", 1), ("later", 2)] {
            store
                .set_at(scope, "k", Value::Null, Some(ttl), start)
                .unwrap();
        }
        store.prune(after(start, 1) - Duration::from_nanos(1));
        assert_eq!(store.scopes.len(), 3);
        assert_eq!(store.remove_at("first", "k", after(start, 1)), Ok(false));
        assert_eq!(store.scopes.len(), 1);
        assert_eq!(
            store.get_at("later", "k", after(start, 1)),
            Ok(Some(Value::Null))
        );
        store.prune(after(start, 2));
        assert!(store.scopes.is_empty());
        assert_eq!(store.next_expiry, None);
    }

    #[test]
    fn remove_releases_exact_key_and_json_bytes_to_both_quotas() {
        let mut store = ScriptStore::new();
        let now = Instant::now();
        let value = string_of_json_size(MAX_VALUE_BYTES - 1);
        for scope in ["a", "b", "c", "d"] {
            for key in ["1", "2", "3", "4"] {
                store.set_at(scope, key, value.clone(), None, now).unwrap();
            }
        }
        assert_eq!(store.remove_at("a", "1", now), Ok(true));
        store.set_at("e", "k", value.clone(), None, now).unwrap();
        assert_eq!(
            store.set_at("a", "x", Value::Null, None, now),
            Err(StoreError::StoreFull)
        );
        assert_eq!(store.remove_at("e", "k", now), Ok(true));
        store.set_at("a", "x", value, None, now).unwrap();
        assert_eq!(
            store.set_at("a", "y", Value::Null, None, now),
            Err(StoreError::ScopeFull)
        );
    }

    #[test]
    fn namespaces_and_pairings_are_independent_and_null_is_present() {
        let mut store = ScriptStore::new();
        let mut other_pairing = ScriptStore::new();
        store.set("one", "k", Value::Null, None).unwrap();
        assert_eq!(store.get("one", "k"), Ok(Some(Value::Null)));
        assert_eq!(store.get("two", "k"), Ok(None));
        assert_eq!(other_pairing.get("one", "k"), Ok(None));
        assert_eq!(store.scopes.len(), 1);
        store
            .set("two", "k", json!({"a":[false, null, 42]}), None)
            .unwrap();
        assert_eq!(
            store.get("two", "k"),
            Ok(Some(json!({"a":[false, null, 42]})))
        );
        assert_eq!(store.get("one", "k"), Ok(Some(Value::Null)));
        assert_eq!(
            store.set("", "k", json!(1), None),
            Err(StoreError::InvalidScope)
        );
        assert_eq!(store.get("", "k"), Err(StoreError::InvalidScope));
    }

    #[test]
    fn expiry_is_exact_reads_do_not_extend_it_and_overwrites_reset_it() {
        let mut store = ScriptStore::new();
        let start = Instant::now();
        for (key, ttl) in [
            ("default", None),
            ("max", Some(MAX_TTL)),
            ("short", Some(1)),
        ] {
            store.set_at("s", key, json!(1), ttl, start).unwrap();
        }
        assert_eq!(store.get_at("s", "short", after(start, 1)), Ok(None));
        assert_eq!(
            store.get_at("s", "default", after(start, 899)),
            Ok(Some(json!(1)))
        );
        assert_eq!(store.get_at("s", "default", after(start, 900)), Ok(None));
        assert_eq!(
            store.get_at("s", "max", after(start, MAX_TTL) - Duration::from_nanos(1)),
            Ok(Some(json!(1)))
        );
        assert_eq!(store.get_at("s", "max", after(start, MAX_TTL)), Ok(None));
        assert!(store.scopes.is_empty());

        let start = after(start, MAX_TTL);
        store.set_at("s", "k", json!(1), Some(2), start).unwrap();
        store
            .set_at("s", "k", json!(2), Some(20), after(start, 1))
            .unwrap();
        assert_eq!(store.get_at("s", "k", after(start, 2)), Ok(Some(json!(2))));
        store
            .set_at("s", "k", json!(3), Some(1), after(start, 3))
            .unwrap();
        assert_eq!(
            store.set_at("s", "k", Value::Null, Some(0), after(start, 3)),
            Err(StoreError::InvalidTtl)
        );
        assert_eq!(store.get_at("s", "k", after(start, 3)), Ok(Some(json!(3))));
        assert_eq!(store.get_at("s", "k", after(start, 4)), Ok(None));
    }

    #[test]
    fn oversized_ttls_expire_at_the_cap() {
        let start = Instant::now();
        let expiry = after(start, 86_400);
        for ttl in [86_401, (1u64 << 53) - 1, 1u64 << 53, u64::MAX] {
            let mut store = ScriptStore::new();
            store.set_at("s", "k", json!(1), Some(ttl), start).unwrap();
            assert_eq!(
                store.get_at("s", "k", expiry - Duration::from_nanos(1)),
                Ok(Some(json!(1)))
            );
            assert_eq!(store.get_at("s", "k", expiry), Ok(None));
        }
    }

    #[test]
    fn limits_measure_key_utf8_bytes_and_serialized_json_bytes() {
        let mut store = ScriptStore::new();
        let key = "é".repeat(64);
        let max = string_of_json_size(MAX_VALUE_BYTES);
        store.set("s", &key, max.clone(), None).unwrap();
        for invalid in [String::new(), format!("{key}a")] {
            assert_eq!(
                store.set("s", &invalid, json!(0), None),
                Err(StoreError::InvalidKey)
            );
            assert_eq!(store.get("s", &invalid), Err(StoreError::InvalidKey));
        }
        for invalid in [
            string_of_json_size(MAX_VALUE_BYTES + 1),
            Value::String("\n".repeat(MAX_VALUE_BYTES / 2)),
        ] {
            assert_eq!(
                store.set("s", &key, invalid, None),
                Err(StoreError::ValueTooLarge)
            );
        }
        assert_eq!(store.get("s", &key), Ok(Some(max)));
    }

    #[test]
    fn key_cap_preserves_replacements_and_reuses_expired_slots() {
        let mut store = ScriptStore::new();
        let now = Instant::now();
        for i in 0..MAX_KEYS {
            store
                .set_at(
                    "s",
                    &i.to_string(),
                    json!(i),
                    Some(if i == 0 { 1 } else { 5 }),
                    now,
                )
                .unwrap();
        }
        assert_eq!(
            store.set_at("s", "extra", json!(1), None, now),
            Err(StoreError::ScopeFull)
        );
        store.set_at("s", "1", json!("updated"), None, now).unwrap();
        store
            .set_at("s", "extra", json!(1), None, after(now, 1))
            .unwrap();
        assert_eq!(store.get_at("s", "0", after(now, 1)), Ok(None));
        assert_eq!(
            store.get_at("s", "1", after(now, 1)),
            Ok(Some(json!("updated")))
        );
    }

    #[test]
    fn byte_quotas_charge_keys_and_replacements_atomically_across_scopes() {
        let mut store = ScriptStore::new();
        let now = Instant::now();
        // One byte of key plus 65,535 bytes of JSON per entry.
        let value = string_of_json_size(MAX_VALUE_BYTES - 1);
        for scope in ["a", "b", "c", "d"] {
            for key in ["0", "1", "2", "3"] {
                let ttl = if scope == "a" && key == "0" { 1 } else { 20 };
                store
                    .set_at(scope, key, value.clone(), Some(ttl), now)
                    .unwrap();
            }
        }
        assert_eq!(
            store.set_at("a", "0", string_of_json_size(MAX_VALUE_BYTES), None, now),
            Err(StoreError::ScopeFull)
        );
        assert_eq!(store.get_at("a", "0", now), Ok(Some(value.clone())));
        assert_eq!(
            store.set_at("e", "0", Value::Null, None, now),
            Err(StoreError::StoreFull)
        );
        assert_eq!(store.scopes.len(), 4);

        // Shrinking a value gives that exact space back to the pairing.
        store.set_at("b", "0", Value::Null, None, now).unwrap();
        let free = MAX_VALUE_BYTES - 5; // one-byte key and the four JSON bytes of null
        store
            .set_at("e", "0", string_of_json_size(free - 1), None, now)
            .unwrap();
        assert_eq!(
            store.set_at("b", "0", json!(false), None, now),
            Err(StoreError::StoreFull)
        );
        assert_eq!(store.get_at("b", "0", now), Ok(Some(Value::Null)));

        // Expiry in a different scope makes room without accessing that scope.
        store.set_at("e", "1", value, None, after(now, 1)).unwrap();
        assert_eq!(store.get_at("a", "0", after(now, 1)), Ok(None));
    }

    #[test]
    fn scope_limit_reclaims_empty_scopes_from_unrelated_reads_and_writes() {
        let mut store = ScriptStore::new();
        let now = Instant::now();
        for i in 0..MAX_SCOPES {
            store
                .set_at(
                    &i.to_string(),
                    "k",
                    json!(i),
                    Some(if i == 0 { 1 } else { 2 }),
                    now,
                )
                .unwrap();
        }
        assert_eq!(
            store.set_at("new", "k", Value::Null, None, now),
            Err(StoreError::StoreFull)
        );
        store
            .set_at("new", "k", Value::Null, None, after(now, 1))
            .unwrap();
        assert_eq!(store.scopes.len(), MAX_SCOPES);
        assert_eq!(store.get_at("unseen", "k", after(now, 2)), Ok(None));
        assert_eq!(store.scopes.len(), 1);
        assert_eq!(store.get_at("new", "k", after(now, 901)), Ok(None));
        assert!(store.scopes.is_empty());
        assert_eq!(store.next_expiry, None);
    }

    #[test]
    fn callers_sharing_the_hub_lock_cannot_reserve_the_same_last_slot() {
        let now = Instant::now();
        let mut store = ScriptStore::new();
        for k in 0..MAX_KEYS - 1 {
            store
                .set_at("s", &k.to_string(), Value::Null, None, now)
                .unwrap();
        }
        let hub = Arc::new(Mutex::new(store));
        let start = Arc::new(Barrier::new(8));
        let outcomes = std::thread::scope(|threads| {
            let workers: Vec<_> = (0..8)
                .map(|i| {
                    let hub = Arc::clone(&hub);
                    let start = Arc::clone(&start);
                    threads.spawn(move || {
                        let key = format!("new{i}");
                        start.wait();
                        let result = hub.lock().unwrap().set_at("s", &key, json!(i), None, now);
                        (key, i, result)
                    })
                })
                .collect();
            workers
                .into_iter()
                .map(|worker| worker.join().unwrap())
                .collect::<Vec<_>>()
        });
        let mut store = hub.lock().unwrap();
        assert_eq!(outcomes.iter().filter(|(_, _, r)| r.is_ok()).count(), 1);
        for (key, i, result) in outcomes {
            match result {
                Ok(()) => assert_eq!(store.get_at("s", &key, now), Ok(Some(json!(i)))),
                Err(error) => {
                    assert_eq!(error, StoreError::ScopeFull);
                    assert_eq!(store.get_at("s", &key, now), Ok(None));
                }
            }
        }
    }
}
