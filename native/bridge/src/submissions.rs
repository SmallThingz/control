use serde_json::{Map, Value, json};
use sha2::{Digest, Sha256};
use std::{
    collections::HashMap,
    time::{Instant, SystemTime, UNIX_EPOCH},
};

const WINDOW_SECONDS: u64 = 300;
const CAPACITY: usize = 2048;
type Hash = [u8; 32];

pub struct Submissions {
    scope: String,
    opened: Instant,
    opened_at: u64,
    replies: HashMap<Hash, Cached>,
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
        Self {
            scope,
            opened: Instant::now(),
            opened_at: SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap_or_default()
                .as_secs(),
            replies: HashMap::new(),
        }
    }

    pub fn scope(&self) -> &str {
        &self.scope
    }

    pub fn time(&self) -> u64 {
        self.opened_at
            .saturating_add(self.opened.elapsed().as_secs())
    }

    pub fn check(
        &mut self,
        key: &str,
        tool: &str,
        args: &Map<String, Value>,
    ) -> Result<Admission, &'static str> {
        self.check_at(self.time(), key, tool, args)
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
