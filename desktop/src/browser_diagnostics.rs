//! Bounded metadata only. Diagnostic observations never change request outcomes.
use serde_json::{Value, json};
use std::{
    collections::VecDeque,
    time::{Duration, Instant},
};

pub(super) const PROTOCOL: &str = "request_phases_v1";
const LIMIT: usize = 32;
const TTL: Duration = Duration::from_secs(600);
const PHASES: &[&str] = &[
    "received",
    "queued",
    "executing",
    "checking_target",
    "activity_setup",
    "attaching_debugger",
    "debugger_ready",
    "page_dispatch",
    "inventory_query",
    "inventory_identity",
    "activity_cleanup",
    "response_ready",
];

struct Entry {
    id: String,
    action: &'static str,
    generation: String,
    token: String,
    correlated: bool,
    started: Instant,
    native: Vec<(&'static str, u64)>,
    extension: Vec<(&'static str, u64)>,
    terminal: Option<&'static str>,
    reply: Option<(&'static str, u64, bool)>,
    wait_deadline: Option<Instant>,
    wait_closed: bool,
}
#[derive(Default)]
pub(super) struct Diagnostics {
    entries: VecDeque<Entry>,
}
fn elapsed(started: Instant) -> u64 {
    started.elapsed().as_millis().min(u64::MAX as u128) as u64
}
fn action_name(name: &str) -> &'static str {
    const NAMES: &[&str] = &[
        "bridge_status",
        "list_tabs",
        "download_status",
        "open_tab",
        "open_script_manager",
        "snapshot",
        "screenshot",
        "evaluate_script",
        "navigate",
        "click",
        "click_at",
        "move",
        "move_at",
        "fill",
        "select_option",
        "drag",
        "press_key",
        "scroll",
        "focus_tab",
        "close_tab",
        "reload",
        "release_tab",
        "upload_files",
        "private_fill",
        "private_capture",
        "private_import",
        "private_export",
        "autofill",
    ];
    NAMES
        .iter()
        .copied()
        .find(|value| *value == name)
        .unwrap_or("other")
}
impl Diagnostics {
    fn prune(&mut self) {
        self.entries.retain(|entry| entry.started.elapsed() < TTL);
    }
    pub(super) fn begin(
        &mut self,
        id: &str,
        name: &str,
        generation: &str,
        correlated: bool,
    ) -> Result<String, String> {
        let mut bytes = [0u8; 16];
        getrandom::getrandom(&mut bytes)
            .map_err(|_| "Request diagnostic identity unavailable".to_owned())?;
        let token = bytes
            .iter()
            .map(|byte| format!("{byte:02x}"))
            .collect::<String>();
        self.prune();
        self.entries.push_back(Entry {
            id: id.into(),
            action: action_name(name),
            generation: generation.into(),
            token: token.clone(),
            correlated,
            started: Instant::now(),
            native: vec![("admitted", 0)],
            extension: Vec::new(),
            terminal: None,
            reply: None,
            wait_deadline: None,
            wait_closed: false,
        });
        while self.entries.len() > LIMIT {
            self.entries.pop_front();
        }
        Ok(token)
    }
    pub(super) fn native(&mut self, token: &str, stage: &'static str) {
        self.prune();
        if let Some(entry) = self.entries.iter_mut().find(|entry| entry.token == token) {
            if entry.native.len() < 10 && !entry.native.iter().any(|(name, _)| *name == stage) {
                entry.native.push((stage, elapsed(entry.started)));
            }
        }
    }
    pub(super) fn finish(&mut self, token: &str, terminal: &'static str) {
        self.prune();
        if let Some(entry) = self.entries.iter_mut().find(|entry| entry.token == token) {
            entry.terminal = Some(terminal);
        }
    }
    pub(super) fn wait_started(&mut self, token: &str, timeout: Duration) {
        self.prune();
        if let Some(entry) = self.entries.iter_mut().find(|entry| entry.token == token) {
            entry.wait_deadline = Some(Instant::now() + timeout);
        }
    }
    pub(super) fn wait_closed(&mut self, token: &str) {
        self.prune();
        if let Some(entry) = self.entries.iter_mut().find(|entry| entry.token == token) {
            entry.wait_closed = true;
        }
    }
    fn matching(&mut self, message: &Value) -> Option<&mut Entry> {
        self.prune();
        let id = message.get("request_id")?.as_str()?;
        let token = message.get("diagnostic_token")?.as_str()?;
        let generation = message.get("generation")?.as_str()?;
        self.entries.iter_mut().find(|entry| {
            entry.correlated
                && entry.id == id
                && entry.token == token
                && entry.generation == generation
        })
    }
    pub(super) fn phase(&mut self, message: &Value) {
        let Some(phase) = message
            .get("diagnostic_phase")
            .and_then(Value::as_str)
            .and_then(|phase| PHASES.iter().copied().find(|known| *known == phase))
        else {
            return;
        };
        if let Some(entry) = self.matching(message) {
            if !entry.extension.iter().any(|(name, _)| *name == phase) {
                entry.extension.push((phase, elapsed(entry.started)));
            }
        }
    }
    pub(super) fn reply(&mut self, message: &Value) {
        if let Some(entry) = self.matching(message) {
            if entry.reply.is_none() {
                let kind = if message.get("error").is_some() {
                    "error"
                } else if message.get("result").is_some() {
                    "result"
                } else {
                    "malformed"
                };
                let late = entry.wait_closed
                    || entry
                        .wait_deadline
                        .is_some_and(|deadline| Instant::now() >= deadline);
                entry.reply = Some((kind, elapsed(entry.started), late));
            }
        }
    }
    pub(super) fn view(&mut self, id: &str) -> Option<Value> {
        self.prune();
        let entry = self.entries.iter().rev().find(|entry| entry.id == id)?;
        let events = |items: &[(&str, u64)]| {
            items
                .iter()
                .map(|(phase, ms)| json!({"phase":phase,"elapsed_ms":ms}))
                .collect::<Vec<_>>()
        };
        Some(
            json!({"protocol":PROTOCOL,"request_id":entry.id,"action":entry.action,"generation":entry.generation,
            "correlated_extension":entry.correlated,"retention":"process_local_32_requests_600_seconds_from_admission",
            "age_ms":elapsed(entry.started),"native":events(&entry.native),"extension":events(&entry.extension),
            "native_terminal":entry.terminal,"reply":entry.reply.map(|(kind, ms, late)| json!({"kind":kind,"elapsed_ms":ms,
                "late":late,"payload_retained":false})),
            "outcome_unchanged":true,"replay_authorized":false}),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn diagnostics_expire_without_resurrection_and_are_bounded() {
        let mut store = Diagnostics::default();
        let first = store.begin("first", "snapshot", "g", true).unwrap();
        for i in 0..LIMIT {
            store
                .begin(&format!("id{i}"), "snapshot", "g", true)
                .unwrap();
        }
        store.phase(&json!({"request_id":"first","generation":"g","diagnostic_token":first,"diagnostic_phase":"received"}));
        assert!(store.view("first").is_none());
        assert_eq!(store.entries.len(), LIMIT);
        let token = store.begin("expired", "snapshot", "g", true).unwrap();
        store.entries.back_mut().unwrap().started = Instant::now() - TTL - Duration::from_secs(1);
        store.reply(&json!({"request_id":"expired","generation":"g","diagnostic_token":token,"result":"SECRET"}));
        assert!(store.view("expired").is_none());
    }
    #[test]
    fn reused_read_id_has_fresh_token_and_old_ack_cannot_contaminate_latest() {
        let mut store = Diagnostics::default();
        let old = store.begin("same", "snapshot", "g", true).unwrap();
        let new = store.begin("same", "snapshot", "g", true).unwrap();
        assert_ne!(old, new);
        store.reply(
            &json!({"request_id":"same","generation":"g","diagnostic_token":old,"result":"SECRET"}),
        );
        assert!(store.view("same").unwrap()["reply"].is_null());
        store.phase(&json!({"request_id":"same","generation":"other","diagnostic_token":new,"diagnostic_phase":"received"}));
        assert_eq!(store.view("same").unwrap()["extension"], json!([]));
    }
    #[test]
    fn diagnostic_metadata_is_fixed_deduplicated_and_does_not_extend_expiry() {
        let mut store = Diagnostics::default();
        let token = store.begin("safe-id", "SECRET ACTION", "g", true).unwrap();
        let started = store.entries[0].started;
        for phase in ["received", "received", "SECRET PHASE"] {
            store.phase(&json!({"request_id":"safe-id","generation":"g","diagnostic_token":token,"diagnostic_phase":phase,"arguments":{"password":"SECRET"}}));
        }
        assert_eq!(store.entries[0].started, started);
        let view = store.view("safe-id").unwrap();
        assert_eq!(view["action"], "other");
        assert_eq!(view["extension"].as_array().unwrap().len(), 1);
        assert!(!view.to_string().contains("SECRET"));
        assert!(!view.to_string().contains(&token));
    }
    #[test]
    fn timely_reply_is_not_late_when_native_durability_fails() {
        let mut store = Diagnostics::default();
        let token = store.begin("timely", "click", "g", true).unwrap();
        store.wait_started(&token, Duration::from_secs(1));
        store.reply(
            &json!({"request_id":"timely","generation":"g","diagnostic_token":token,"result":{}}),
        );
        store.wait_closed(&token);
        store.finish(&token, "outcome_unknown");
        assert_eq!(store.view("timely").unwrap()["reply"]["late"], false);
    }
}
