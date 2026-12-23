//! One history per live pairing. The Hub lock serializes recording and reads.
use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use rmcp::model::{CallToolResult, JsonObject};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{
    collections::{HashMap, VecDeque},
    io::{self, Write},
    sync::Arc,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

const DEFAULT_LIMIT: usize = 4096;
const MIN_LIMIT: usize = 256;
const MAX_LIMIT: usize = 65536;
const BODY_BYTES: usize = 8 * 1024;
const PAYLOAD_BYTES: usize = 2 * 1024 * 1024;
const PAGE_BYTES: usize = 64 * 1024;
const NAME_BYTES: usize = 128;
const JS_RUN_HANDLE_BYTES: usize = 3 + 64;
const INVALID_CURSOR: &str = "Invalid or expired history cursor";

const INVITE_PREFIX: &str = "hist-invite-";
const INVITE_TTL: Duration = Duration::from_secs(15 * 60);
const MAX_LABEL_BYTES: usize = 64;
const MAX_INVITES: usize = 64;
const MAX_PARENT_INVITES: usize = 8;
const MAX_LINKS: usize = 128;
const MAX_CHILDREN: usize = 16;
const MERGED_CURSOR_PREFIX: &str = "m.";
const INVALID_INVITE: &str = "Invalid or expired history invite";
type Scope = [u8; 32];

struct Invite {
    parent: Scope,
    family: [u8; 32],
    label: Box<str>,
    expires: Instant,
    wall_expires: SystemTime,
}

impl Invite {
    fn live(&self, now: Instant, wall: SystemTime) -> bool {
        // Android's monotonic clock can pause during suspend; the wall deadline
        // covers sleep and the monotonic deadline covers wall clock rollback.
        now < self.expires && wall < self.wall_expires
    }
}

struct Share {
    parent: Scope,
    label: Box<str>,
    // Allocation identity distinguishes each acceptance, even across pairings.
    // A queued capture or retained row keeps its old identity from being reused.
    generation: Arc<()>,
}

enum Body {
    EmptyObject,
    Json { bytes: Box<[u8]>, partial: bool },
    Omitted(&'static str),
}

impl Body {
    fn object(object: JsonObject, partial: bool) -> Self {
        if object.is_empty() {
            return if partial {
                Self::Omitted("private")
            } else {
                Self::EmptyObject
            };
        }
        match bounded_json(&Value::Object(object)) {
            Some(bytes) => Self::Json { bytes, partial },
            None => Self::Omitted("too_large"),
        }
    }

    fn bytes(&self) -> usize {
        match self {
            Self::Json { bytes, .. } => bytes.len(),
            _ => 0,
        }
    }

    fn evict(&mut self) {
        if matches!(self, Self::Json { .. }) {
            *self = Self::Omitted("evicted");
        }
    }

    fn render(&self, entry: &mut Value, field: &str) {
        let omission = match self {
            Self::Json { bytes, partial } => {
                entry[field] = serde_json::from_slice(bytes).expect("stored history JSON");
                partial.then_some("private_fields")
            }
            Self::EmptyObject => {
                entry[field] = json!({});
                None
            }
            Self::Omitted(reason) => Some(*reason),
        };
        if let Some(reason) = omission {
            entry[format!("{field}_omitted")] = json!(reason);
        }
    }
}

// The dispatcher can consume its arguments immediately after capture.
pub(crate) struct HistoryCapture {
    name: Box<str>,
    truncated: bool,
    arguments: Body,
    reply: ReplyKind,
    share: Option<Arc<()>>,
}

enum ReplyKind {
    Tool,
    StaticCatalog,
    // An interact read can carry arbitrary stdin-derived output and a terminal JS answer.
    ScriptInteraction,
}

struct Entry {
    owner: [u8; 32],
    // Independent random IDs for the owner and the one admitted parent.
    ids: [u8; 32],
    timestamp_ms: u64,
    success: bool,
    call: HistoryCapture,
    result: Body,
}

impl Entry {
    fn payload_bytes(&self) -> usize {
        self.call.arguments.bytes() + self.result.bytes()
    }

    fn render(&self, id: &str) -> Value {
        let mut row = json!({
            "id": id,
            "name": self.call.name,
            "timestamp_ms": self.timestamp_ms,
            "success": self.success,
        });
        if self.call.truncated {
            row["name_truncated"] = json!(true);
        }
        self.call.arguments.render(&mut row, "arguments");
        self.result.render(&mut row, "result");
        row
    }
}

pub(crate) struct ScriptHistory {
    entries: VecDeque<Entry>,
    invites: HashMap<[u8; 32], Invite>,
    links: HashMap<Scope, Share>,
    limit: usize,
    payload_bytes: usize,
    // All payloads before this offset have already been reclaimed.
    first_payload: usize,
}

impl Default for ScriptHistory {
    fn default() -> Self {
        Self {
            entries: VecDeque::new(),
            invites: HashMap::new(),
            links: HashMap::new(),
            limit: DEFAULT_LIMIT,
            payload_bytes: 0,
            first_payload: 0,
        }
    }
}

impl ScriptHistory {
    pub(crate) fn invite(
        &mut self,
        parent_scope: &str,
        family: &[u8; 32],
        label: &str,
    ) -> Result<String, String> {
        if parent_scope.is_empty()
            || label.len() > MAX_LABEL_BYTES
            || label.trim().is_empty()
            || label.chars().any(char::is_control)
            || label.contains(INVITE_PREFIX)
            || contains_run_handle(label.as_bytes())
        {
            return Err("History invite requires an owner and a label of 1 to 64 UTF-8 bytes without control characters or handles".into());
        }
        let now = Instant::now();
        let wall = SystemTime::now();
        self.invites.retain(|_, invite| invite.live(now, wall));
        let parent = owner(parent_scope);
        if self.invites.len() >= MAX_INVITES
            || self.invites.values().filter(|i| i.parent == parent).count() >= MAX_PARENT_INVITES
        {
            return Err("History invitation capacity reached".into());
        }
        let mut bytes = [0; 32];
        getrandom::fill(&mut bytes).map_err(|_| "Cannot generate history invite")?;
        let token = format!("{INVITE_PREFIX}{}", URL_SAFE_NO_PAD.encode(bytes));
        let digest: [u8; 32] = Sha256::digest(token.as_bytes()).into();
        let std::collections::hash_map::Entry::Vacant(slot) = self.invites.entry(digest) else {
            return Err("Cannot generate history invite".into());
        };
        slot.insert(Invite {
            parent,
            family: *family,
            label: label.trim().into(),
            expires: now + INVITE_TTL,
            wall_expires: wall + INVITE_TTL,
        });
        Ok(token)
    }

    pub(crate) fn join(
        &mut self,
        child_scope: &str,
        family: &[u8; 32],
        invite: &str,
    ) -> Result<(), String> {
        if child_scope.is_empty()
            || !invite.starts_with(INVITE_PREFIX)
            || invite.len() != INVITE_PREFIX.len() + 43
        {
            return Err(INVALID_INVITE.into());
        }
        let digest: [u8; 32] = Sha256::digest(invite.as_bytes()).into();
        let child = owner(child_scope);
        let offered = self.invites.get(&digest).ok_or(INVALID_INVITE)?;
        if !offered.live(Instant::now(), SystemTime::now()) {
            self.invites.remove(&digest);
            return Err(INVALID_INVITE.into());
        }
        if &offered.family != family || child == offered.parent || self.links.contains_key(&child) {
            return Err(INVALID_INVITE.into());
        }
        // One parent per child. Following this bounded chain checks for cycles;
        // it is never used to grant read access to descendants.
        let mut ancestor = offered.parent;
        while let Some(link) = self.links.get(&ancestor) {
            ancestor = link.parent;
            if ancestor == child {
                return Err(INVALID_INVITE.into());
            }
        }
        if self.links.len() >= MAX_LINKS
            || self
                .links
                .values()
                .filter(|s| s.parent == offered.parent)
                .count()
                >= MAX_CHILDREN
        {
            return Err("History sharing capacity reached".into());
        }
        let offered = self
            .invites
            .remove(&digest)
            .expect("checked invite under hub lock");
        self.links.insert(
            child,
            Share {
                parent: offered.parent,
                label: offered.label,
                generation: Arc::new(()),
            },
        );
        Ok(())
    }

    pub(crate) fn leave(&mut self, child_scope: &str) -> bool {
        !child_scope.is_empty() && self.links.remove(&owner(child_scope)).is_some()
    }

    /// Bind at call admission under the pairing's Hub lock, before dispatch.
    pub(crate) fn bind_share(&self, scope: &str, capture: &mut HistoryCapture) {
        capture.share = if self.links.is_empty() {
            None
        } else {
            self.links
                .get(&owner(scope))
                .map(|link| Arc::clone(&link.generation))
        };
    }

    pub(crate) fn set_limit(&mut self, limit: usize) {
        self.limit = limit.clamp(MIN_LIMIT, MAX_LIMIT);
        while self.entries.len() > self.limit {
            self.pop_oldest();
        }
        if self.entries.capacity() > self.limit {
            self.entries.shrink_to(self.limit);
        }
    }

    pub(crate) fn capture(name: &str, args: &JsonObject) -> HistoryCapture {
        let mut end = name.len().min(NAME_BYTES);
        while !name.is_char_boundary(end) {
            end -= 1;
        }
        HistoryCapture {
            // The requested method may itself be a misplaced run key, even on rejection.
            name: if name[..end].contains(INVITE_PREFIX)
                || contains_run_handle(
                    &name.as_bytes()[..name.len().min(end + JS_RUN_HANDLE_BYTES - 1)],
                ) {
                "[private tool name]".into()
            } else {
                name[..end].into()
            },
            truncated: end < name.len(),
            reply: match name {
                "mcp_get" if !args.contains_key("mode") => ReplyKind::StaticCatalog,
                "interact"
                    if args
                        .get("run")
                        .and_then(Value::as_str)
                        .is_some_and(|run| run.starts_with("js-")) =>
                {
                    ReplyKind::ScriptInteraction
                }
                _ => ReplyKind::Tool,
            },
            arguments: public_arguments(name, args),
            share: None,
        }
    }

    /// Record the tool's own result before attaching the service topic inbox.
    pub(crate) fn record(
        &mut self,
        scope: &str,
        mut capture: HistoryCapture,
        result: &CallToolResult,
        private_js: bool,
    ) {
        if scope.is_empty() {
            return;
        }
        let success = result.is_error != Some(true);
        // Never retain script source or derived values from a private helper or
        // protected callback, even if the script returned an unlabelled scalar.
        let is_js = capture.name.as_ref() == "js";
        let private_script =
            is_js && (private_js || matches!(capture.arguments, Body::Omitted("private")));
        let result = if success && !private_script {
            public_result(&capture, result)
        } else {
            Body::Omitted("private")
        };
        if private_script
            || (is_js && success && matches!(result, Body::Omitted("private")))
            || (!success && !matches!(capture.arguments, Body::EmptyObject))
        {
            capture.arguments = Body::Omitted("private");
        }
        let owner = owner(scope);
        if let Some(mark) = &capture.share
            && !self
                .links
                .get(&owner)
                .is_some_and(|link| Arc::ptr_eq(mark, &link.generation))
        {
            capture.share = None;
        }
        let mut ids = [0; 32];
        getrandom::fill(&mut ids).expect("OS random source unavailable");
        let entry = Entry {
            owner,
            ids,
            timestamp_ms: SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap_or_default()
                .as_millis() as u64,
            success,
            call: capture,
            result,
        };
        if self.entries.len() == self.limit {
            self.pop_oldest();
        }
        self.payload_bytes += entry.payload_bytes();
        self.entries.push_back(entry);
        while self.payload_bytes > PAYLOAD_BYTES {
            let oldest = &mut self.entries[self.first_payload];
            self.payload_bytes -= oldest.payload_bytes();
            oldest.call.arguments.evict();
            oldest.result.evict();
            self.first_payload += 1;
        }
    }

    fn pop_oldest(&mut self) {
        let removed = self.entries.pop_front().expect("nonempty history");
        self.payload_bytes -= removed.payload_bytes();
        self.first_payload = self.first_payload.saturating_sub(1);
    }

    pub(crate) fn page(
        &self,
        scope: &str,
        limit: usize,
        before: Option<&str>,
    ) -> Result<Value, &'static str> {
        self.read_page(scope, limit, before, false)
    }

    pub(crate) fn page_with_subagents(
        &self,
        owner: &str,
        limit: usize,
        before: Option<&str>,
    ) -> Result<Value, &'static str> {
        self.read_page(owner, limit, before, true)
    }

    pub(crate) fn get(&self, scope: &str, id: &str, include_subagents: bool) -> Option<Value> {
        if scope.is_empty() {
            return None;
        }
        let id = decode_row_id(id)?;
        let viewer = owner(scope);
        // Probe fixed-size IDs first; even a missing lookup never hashes every
        // child in the ring or materializes unrelated argument/result bodies.
        self.entries
            .iter()
            .rev()
            .filter(|entry| entry.ids[..16] == id || (include_subagents && entry.ids[16..] == id))
            .filter_map(|entry| self.visible_row(&viewer, include_subagents, entry))
            .find(|row| row.id == id.as_slice())
            .map(|row| row.render(include_subagents))
    }

    fn visible_row<'a>(
        &'a self,
        viewer: &Scope,
        merged: bool,
        entry: &'a Entry,
    ) -> Option<VisibleRow<'a>> {
        if &entry.owner == viewer {
            return Some(VisibleRow {
                entry,
                id: &entry.ids[..16],
                label: None,
            });
        }
        if !merged {
            return None;
        }
        let mark = entry.call.share.as_ref()?;
        let link = self.links.get(&entry.owner)?;
        if &link.parent != viewer || !Arc::ptr_eq(mark, &link.generation) {
            return None;
        }
        Some(VisibleRow {
            entry,
            id: &entry.ids[16..],
            label: Some(&link.label),
        })
    }

    fn read_page(
        &self,
        scope: &str,
        limit: usize,
        before: Option<&str>,
        merged: bool,
    ) -> Result<Value, &'static str> {
        if scope.is_empty() {
            return Err("History requires an owning scope");
        }
        if !(1..=50).contains(&limit) {
            return Err("History limit must be between 1 and 50");
        }
        let prefix = if merged { MERGED_CURSOR_PREFIX } else { "" };
        let viewer = owner(scope);
        let mut visible = self
            .entries
            .iter()
            .rev()
            .filter_map(|entry| self.visible_row(&viewer, merged, entry));
        if let Some(before) = before {
            let id = before
                .strip_prefix(prefix)
                .and_then(decode_row_id)
                .ok_or(INVALID_CURSOR)?;
            if !visible.any(|row| row.id == id.as_slice()) {
                return Err(INVALID_CURSOR);
            }
        }
        let mut rows = Vec::new();
        let mut last = None;
        let mut size =
            br#"{"entries":[],"next_cursor":"1234567890123456789012"}"#.len() + prefix.len();
        for row in visible {
            if rows.len() == limit {
                return Ok(json!({"entries":rows, "next_cursor":last}));
            }
            let rendered = row.render(merged);
            size += serde_json::to_vec(&rendered)
                .expect("history row JSON")
                .len()
                + usize::from(!rows.is_empty());
            if size > PAGE_BYTES {
                return Ok(json!({"entries":rows, "next_cursor":last}));
            }
            last = Some(format!(
                "{prefix}{}",
                rendered["id"].as_str().expect("row id")
            ));
            rows.push(rendered);
        }
        Ok(json!({"entries":rows, "next_cursor":null}))
    }
}

struct VisibleRow<'a> {
    entry: &'a Entry,
    id: &'a [u8],
    label: Option<&'a str>,
}

impl VisibleRow<'_> {
    fn render(&self, merged: bool) -> Value {
        let mut row = self.entry.render(&URL_SAFE_NO_PAD.encode(self.id));
        if merged {
            if let Some(label) = self.label {
                row["source"] = json!("subagent");
                row["subagent"] = json!(label);
            } else {
                row["source"] = json!("self");
            }
        }
        row
    }
}

fn decode_row_id(id: &str) -> Option<[u8; 16]> {
    if id.len() != 22 {
        return None;
    }
    let mut bytes = [0; 16];
    let written = URL_SAFE_NO_PAD.decode_slice(id, &mut bytes).ok()?;
    (written == bytes.len()).then_some(bytes)
}

fn owner(scope: &str) -> [u8; 32] {
    Sha256::digest(scope.as_bytes()).into()
}

fn selector(value: &Value) -> bool {
    value.as_str().is_some_and(|s| {
        !s.is_empty()
            && s.len() <= NAME_BYTES
            && !s.contains(INVITE_PREFIX)
            && s.bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"_-/.".contains(&b))
    })
}

// Select by protocol field and type. Never copy arbitrary keys, free text,
// executable arguments, paths, URLs, or provider inputs. Ordinary scripts
// have a separate bounded capture and completion-time privacy decision.
fn public_arguments(name: &str, args: &JsonObject) -> Body {
    if name == "js" {
        let Some(code) = args.get("code").and_then(Value::as_str) else {
            return Body::Omitted("private");
        };
        // A detached run can outlive the privacy marker sampled at launch.
        // Admit only synchronous arguments, including an explicit async:false.
        let sync_args = args.len() == 1
            || (args.len() == 2 && args.get("async").and_then(Value::as_bool) == Some(false));
        if !sync_args
            || code.len() > PAGE_BYTES
            || private_text(code)
            || mentions_private_helper(code)
        {
            return Body::Omitted("private");
        }
        return encoded(args);
    }
    let mut out = JsonObject::new();
    let keys: &[&str] = match name {
        "mcp_get" => &["name", "mode", "show_tools"],
        "mcp" => &["source", "tool"],
        "cd" | "read" | "context" | "write" | "patch" | "exec" => {
            &["mode", "offset", "limit", "yield_ms"]
        }
        "job" | "interact" => &["op", "limit"],
        "skills" => &["offset", "limit"],
        _ => &[],
    };
    for &key in keys {
        let Some(v) = args.get(key) else { continue };
        let safe = match key {
            "name" | "source" | "tool" => selector(v),
            "show_tools" => v.is_boolean(),
            "mode" => matches!(
                v.as_str(),
                Some("active" | "inactive" | "android" | "termux" | "root")
            ),
            "op" => matches!(
                v.as_str(),
                Some("get" | "cancel" | "read" | "write" | "eof" | "stop" | "reap")
            ),
            _ => v.is_u64(),
        };
        if safe {
            out.insert(key.into(), v.clone());
        }
    }
    let partial = out.len() != args.len();
    Body::object(out, partial)
}

fn public_result(call: &HistoryCapture, result: &CallToolResult) -> Body {
    if matches!(call.reply, ReplyKind::ScriptInteraction) {
        return Body::Omitted("private");
    }
    let name = call.name.as_ref();
    if !matches!(
        name,
        "mode"
            | "mcp_get"
            | "js"
            | "mcp"
            | "cd"
            | "context"
            | "exec"
            | "interact"
            | "read"
            | "write"
            | "patch"
            | "job"
    ) {
        return Body::Omitted("private");
    }

    // Only the authoritative structured result or first text block is eligible.
    // Ignore display copies, subsequent blocks (including inbox), and attachments.
    let parsed;
    let value = if let Some(value) = &result.structured_content {
        value
    } else {
        // A JS transcript, trace or diagnostic is never the authoritative JSON return.
        if name == "js" {
            return Body::Omitted("private");
        }
        let Some(text) = result.content.first().and_then(|b| b.as_text()) else {
            return Body::Omitted("private");
        };
        if text.text.len() > BODY_BYTES {
            return Body::Omitted("too_large");
        }
        let Ok(v) = serde_json::from_str::<Value>(&text.text) else {
            return Body::Omitted("private");
        };
        parsed = v;
        &parsed
    };
    let Some(object) = value.as_object() else {
        return Body::Omitted("private");
    };
    if name == "js" {
        // The sync success envelope contains only these two fields. Logged output,
        // execution traces, advisories and async launch receipts are private.
        if object.len() != 2 || !value["calls"].is_u64() || !object.contains_key("result") {
            return Body::Omitted("private");
        }
        let mut remaining = BODY_BYTES;
        if let Err(reason) = inspect_value(value, 0, &mut remaining, true) {
            return Body::Omitted(reason);
        }
        return encoded(value);
    }
    if matches!(call.reply, ReplyKind::StaticCatalog) {
        return public_catalog(value);
    }
    let keys: &[&str] = match name {
        "mode" => &[
            "connected",
            "allowed_modes",
            "process_modes",
            "user_requests_supported",
            "app_control",
            "openai_session_present",
            "command_admission",
        ],
        _ => &["outcome"],
    };
    let mut out = JsonObject::new();
    for &key in keys {
        let Some(v) = object.get(key) else { continue };
        let safe = match key {
            "outcome" => matches!(
                v.as_str(),
                Some(
                    "queued"
                        | "claimed"
                        | "completed"
                        | "failed"
                        | "cancelled"
                        | "expired"
                        | "unknown"
                        | "awaiting_approval"
                        | "awaiting_provider_consent"
                )
            ),
            "command_admission" => matches!(
                v.as_str(),
                Some(
                    "ready_foreground"
                        | "ready_background"
                        | "user_locked"
                        | "screen_locked"
                        | "background_unavailable"
                        | "presentation_unavailable"
                )
            ),
            "allowed_modes" | "process_modes" => v.as_array().is_some_and(|modes| {
                modes.len() <= 3
                    && modes
                        .iter()
                        .all(|m| matches!(m.as_str(), Some("android" | "termux" | "root")))
            }),
            _ => v.is_boolean(),
        };
        if safe {
            out.insert(key.into(), v.clone());
        }
    }
    let partial = out.len() != object.len();
    Body::object(out, partial)
}

// Only local, successful static mcp_get replies reach this path. Project the
// published names and descriptions; never retain arbitrary nested JSON.
fn public_catalog(value: &Value) -> Body {
    fn project(value: &Value, depth: usize, partial: &mut bool) -> Value {
        let mut out = JsonObject::new();
        if let Some(fields) = value.as_object() {
            for (key, v) in fields {
                let item = match key.as_str() {
                    "source" | "name" if selector(v) => v.clone(),
                    "description"
                        if v.as_str().is_some_and(|text| !text.contains(INVITE_PREFIX)) =>
                    {
                        v.clone()
                    }
                    "tool" if depth < 2 && v.is_object() => project(v, depth + 1, partial),
                    "sources" | "tools" if depth < 2 && v.is_array() => Value::Array(
                        v.as_array()
                            .unwrap()
                            .iter()
                            .map(|v| project(v, depth + 1, partial))
                            .collect(),
                    ),
                    _ => {
                        *partial = true;
                        continue;
                    }
                };
                out.insert(key.clone(), item);
            }
        } else {
            *partial = true;
        }
        Value::Object(out)
    }

    // Bound even a structured catalog before cloning strings or vectors.
    let mut remaining = BODY_BYTES;
    if let Err(reason) = inspect_value(value, 0, &mut remaining, false) {
        return Body::Omitted(reason);
    }
    let mut partial = false;
    let Value::Object(fields) = project(value, 0, &mut partial) else {
        unreachable!()
    };
    Body::object(fields, partial)
}

// The dispatcher marks private data flow even when scripts transform it. Also
// recognize typed secrets in literal inputs, nested results and text envelopes.
fn private_key(key: &str) -> bool {
    let key = key.to_ascii_lowercase().replace(['_', '-'], "");
    matches!(
        key.as_str(),
        "ctx"
            | "run"
            | "session"
            | "sessionid"
            | "runhandle"
            | "stdin"
            | "stdout"
            | "stderr"
            | "privatedata"
            | "privateinput"
            | "requestscope"
            | "requesttime"
            | "requestkey"
            | "routeref"
            | "privatekey"
            | "apikey"
            | "downloadurl"
            | "fileid"
            | "authorization"
            | "auth"
            | "bearer"
            | "cookie"
            | "setcookie"
    ) || [
        "token",
        "proof",
        "secret",
        "password",
        "passwd",
        "credential",
        "credentials",
    ]
    .iter()
    .any(|suffix| key.ends_with(suffix))
}

// Argument validation and JS exceptions can precede the host callback. Keep
// literal helper inputs private in these cases as well as on marked invocations.
fn mentions_private_helper(code: &str) -> bool {
    let identifier = |c: char| c.is_ascii_alphanumeric() || c == '_' || c == '$';
    // Catch bracket notation, destructuring and aliases too. Omit literals
    // passed to a private helper even if validation throws inside QuickJS and
    // the script catches it before the host sees a callback.
    let mut console = false;
    let mut log = false;
    let mut state = false;
    let mut state_member = false;
    for word in code.split(|c| !identifier(c)) {
        match word {
            "console" => console = true,
            "log" => log = true,
            "stdin" => return true,
            "state" => state = true,
            "save" | "load" | "remove" | "history" => state_member = true,
            _ => {}
        }
    }
    if (state && state_member) || (console && log) {
        return true;
    }
    code.match_indices(['(', '.', '[', '?'])
        .any(|(offset, access)| {
            let prefix = code[..offset].trim_end();
            let target = prefix.rsplit(|c| !identifier(c)).next();
            match target {
                // Computed property names need not contain the helper's spelling.
                Some("state" | "console") => matches!(access, "[" | "?"),
                // Legacy bare state helpers.
                Some("save" | "load" | "remove" | "history") => matches!(access, "(" | "."),
                _ => false,
            }
        })
}

fn contains_run_handle(bytes: &[u8]) -> bool {
    bytes
        .windows(JS_RUN_HANDLE_BYTES)
        .any(|w| w.starts_with(b"js-") && w[3..].iter().all(u8::is_ascii_hexdigit))
}

fn private_text(text: &str) -> bool {
    // A copied JS run handle remains a capability without its original field name.
    if text.contains(INVITE_PREFIX) || contains_run_handle(text.as_bytes()) {
        return true;
    }
    let lower = text.to_ascii_lowercase();
    if [
        "topic inbox (pending acknowledgement)",
        "-----begin private key",
        "-----begin rsa private",
        "bearer ",
    ]
    .iter()
    .any(|marker| lower.contains(marker))
    {
        return true;
    }
    text.split(|c: char| !(c.is_ascii_alphanumeric() || c == '_' || c == '-'))
        .filter(|word| !word.is_empty())
        .any(|word| {
            private_key(word)
                || ["sk-", "ghp_", "github_pat_", "xoxb-", "xoxp-"]
                    .iter()
                    .any(|prefix| word.starts_with(prefix))
        })
}

// Check depth before recursive serialization and bound the work on large structured
// values. The writer separately charges exact JSON escaping and punctuation.
fn inspect_value(
    value: &Value,
    depth: usize,
    remaining: &mut usize,
    private: bool,
) -> Result<(), &'static str> {
    if depth > 64 {
        return Err("too_deep");
    }
    let charge = |remaining: &mut usize, bytes: usize| -> Result<(), &'static str> {
        *remaining = remaining.checked_sub(bytes).ok_or("too_large")?;
        Ok(())
    };
    charge(remaining, 1)?;
    match value {
        Value::Object(fields) => {
            if private {
                let receipt = fields.contains_key("id") && fields.contains_key("outcome");
                let transcript = fields.contains_key("calls")
                    && (fields.contains_key("output") || fields.contains_key("executed"));
                let stream_page =
                    fields.contains_key("output_closed") && fields.contains_key("next_cursor");
                if receipt || transcript || stream_page {
                    return Err("private");
                }
            }
            for (k, v) in fields {
                charge(remaining, k.len())?;
                if private && (private_key(k) || private_text(k)) {
                    return Err("private");
                }
                inspect_value(v, depth + 1, remaining, private)?;
            }
        }
        Value::Array(items) => {
            for item in items {
                inspect_value(item, depth + 1, remaining, private)?;
            }
        }
        Value::String(text) => {
            charge(remaining, text.len())?;
            if private {
                if private_text(text) {
                    return Err("private");
                }
                if text.trim_start().starts_with(['{', '['])
                    && let Ok(inner) = serde_json::from_str::<Value>(text)
                {
                    // The outer string has already paid for these bytes.
                    let mut inner_budget = text.len();
                    inspect_value(&inner, depth + 1, &mut inner_budget, true)?;
                }
            }
        }
        _ => {}
    }
    Ok(())
}

fn encoded(value: &impl serde::Serialize) -> Body {
    match bounded_json(value) {
        Some(bytes) => Body::Json {
            bytes,
            partial: false,
        },
        None => Body::Omitted("too_large"),
    }
}

fn bounded_json(value: &impl serde::Serialize) -> Option<Box<[u8]>> {
    struct Buffer(Vec<u8>);
    impl Write for Buffer {
        fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
            if bytes.len() > BODY_BYTES - self.0.len() {
                return Err(io::Error::other("history body too large"));
            }
            self.0.extend_from_slice(bytes);
            Ok(bytes.len())
        }
        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }
    let mut buf = Buffer(Vec::new());
    serde_json::to_writer(&mut buf, value).ok()?;
    Some(buf.0.into_boxed_slice())
}

#[cfg(test)]
mod tests {
    use super::*;
    use rmcp::model::ContentBlock;

    fn capture(name: &str, args: Value) -> HistoryCapture {
        ScriptHistory::capture(name, args.as_object().unwrap())
    }

    fn script(h: &mut ScriptHistory, owner: &str, code: &str, value: Value, private: bool) {
        let reply = CallToolResult::structured(json!({"result":value, "calls":0}));
        h.record(owner, capture("js", json!({"code":code})), &reply, private);
    }

    fn latest(h: &ScriptHistory, owner: &str) -> Value {
        h.page(owner, 1, None).unwrap()["entries"][0].take()
    }

    #[test]
    fn ordinary_code_and_return_survive_while_private_invocations_drop_both_bodies() {
        let mut h = ScriptHistory::default();
        script(&mut h, "a", "return [2,3]", json!([2, 3]), false);
        let row = latest(&h, "a");
        assert_eq!(row["name"], "js");
        assert_eq!(row["arguments"], json!({"code":"return [2,3]"}));
        assert_eq!(row["result"], json!({"result":[2,3],"calls":0}));
        assert_eq!(row["success"], true);
        assert!(row["timestamp_ms"].as_u64().unwrap() > 0);
        for (source, result, flagged) in [
            ("save('k','private-body'); return true", json!(true), true),
            ("return load('k')", json!("private-body"), true),
            ("save ('k','private-body',0)", json!(null), false),
            ("return remove('k')", json!(true), true),
            (
                "return history()",
                json!({"entries":["private-body"]}),
                true,
            ),
            ("return await lookup()", json!("private-body"), true),
            (
                "return {apiKey:'private-body'}",
                json!("private-body"),
                false,
            ),
            (
                "return answer",
                json!([{"headers":{"Authorization":"private-body"}}]),
                false,
            ),
            (
                "return answer",
                json!({"id":"private-body","outcome":"completed"}),
                false,
            ),
            (
                "return answer",
                json!({"content":[{"text":"{\"receipt_proof\":\"private-body\"}"}]}),
                false,
            ),
            (
                "return answer",
                json!("Topic inbox (pending acknowledgement): private-body"),
                false,
            ),
        ] {
            script(&mut h, "a", source, result, flagged);
            let row = latest(&h, "a");
            assert!(row.get("arguments").is_none() && row.get("result").is_none());
            assert_eq!(row["arguments_omitted"], "private");
            assert_eq!(row["result_omitted"], "private");
            assert!(!row.to_string().contains("private-body"));
        }
        let failed = CallToolResult::error(vec![ContentBlock::text("private failure")]);
        h.record("a", capture("js", json!({"code":"throw 1"})), &failed, true);
        let row = latest(&h, "a");
        assert_eq!(row["success"], false);
        assert_eq!(row["arguments_omitted"], "private");
        assert_eq!(row["result_omitted"], "private");
    }

    fn assert_private_js(row: &Value) {
        assert_eq!(row["name"], "js");
        assert_eq!(row["arguments_omitted"], "private");
        assert_eq!(row["result_omitted"], "private");
        assert!(row.get("arguments").is_none() && row.get("result").is_none());
    }

    #[test]
    fn explicit_sync_retains_ordinary_json_but_detached_launch_never_retains_bodies() {
        let mut h = ScriptHistory::default();
        let code = "return {state:'ready', value:Math.log(1)}";
        let args = json!({"code":code,"async":false});
        let value = json!({"result":{"state":"ready","value":0},"calls":0});
        h.record(
            "a",
            capture("js", args.clone()),
            &CallToolResult::structured(value.clone()),
            false,
        );
        let row = latest(&h, "a");
        assert_eq!(row["arguments"], args);
        assert_eq!(row["result"], value);

        let handle = format!("js-{}", "a".repeat(64));
        let launch = CallToolResult::structured(json!({"run":handle,"status":"running"}));
        for reply in [launch, CallToolResult::structured(value)] {
            // The detached worker might not have touched its private-data marker yet.
            h.record(
                "a",
                capture("js", json!({"code":code,"async":true})),
                &reply,
                false,
            );
            assert_private_js(&latest(&h, "a"));
        }
    }

    #[test]
    fn state_io_and_error_diagnostics_do_not_become_readable_script_history() {
        let mut h = ScriptHistory::default();
        for code in [
            "const {save:put}=state; try { put('x','amber fern',0) } catch {}",
            "return state['history'](1)",
            "try { state['sa'+'ve']('k','amber fern',0) } catch {}",
            "const {log:write}=console; write('amber fern')",
            "const input = stdin; return await input['read']()",
        ] {
            script(&mut h, "a", code, json!("amber fern"), false);
            assert_private_js(&latest(&h, "a"));
        }
        let args = json!({"code":"return 17"});
        for reply in [
            CallToolResult::structured(json!({"result":17,"calls":0,"output":"amber fern\n"})),
            CallToolResult::structured_error(json!({"error":"line 1: amber fern","calls":1,
                "executed":[{"tool":"state.load","started":1,"failed":1}],"output":"amber fern"})),
            CallToolResult::success(vec![ContentBlock::text(
                r#"{"result":"amber fern","calls":0}"#,
            )]),
        ] {
            h.record("a", capture("js", args.clone()), &reply, false);
            assert_private_js(&latest(&h, "a"));
        }
        // The runtime marker also protects a transformed result with no identifying fields.
        script(&mut h, "a", "return await getValue()", json!(23), true);
        assert_private_js(&latest(&h, "a"));
    }

    #[test]
    fn interact_writes_reads_and_terminal_answers_retain_only_public_operation_fields() {
        let mut h = ScriptHistory::default();
        let run = format!("js-{}", "a".repeat(64));
        for (args, reply) in [
            (
                json!({"run":run,"op":"write","seq":0,"text":"amber fern"}),
                json!({"run":run,"next_seq":1}),
            ),
            (
                json!({"run":run,"op":"read","cursor":0}),
                json!({"run":run,"status":"waiting","text":"amber fern","next_cursor":10}),
            ),
            (
                json!({"run":run,"op":"read","cursor":10}),
                json!({"run":run,"status":"completed","text":"amber fern",
                "output_closed":true,"answer":{"result":["amber fern"],"calls":1},"is_error":false}),
            ),
            (
                json!({"run":run,"op":"read"}),
                json!({"status":"failed","output_closed":true,
                "answer":{"error":"amber fern","executed":[{"tool":"state.load"}]},"is_error":true}),
            ),
            (
                json!({"run":run,"op":"eof","seq":1}),
                json!({"run":run,"next_seq":2}),
            ),
            (
                json!({"run":run,"op":"stop"}),
                json!({"run":run,"status":"stopped"}),
            ),
            (
                json!({"run":run,"op":"reap"}),
                json!({"run":run,"status":"reaped"}),
            ),
        ] {
            let op = args["op"].clone();
            h.record(
                "a",
                capture("interact", args),
                &CallToolResult::structured(reply),
                false,
            );
            let row = latest(&h, "a");
            assert_eq!(row["arguments"], json!({"op":op}));
            assert_eq!(row["result_omitted"], "private");
            assert!(row.get("result").is_none());
            assert!(!row.to_string().contains(&run) && !row.to_string().contains("amber fern"));
        }
    }

    #[test]
    fn copied_run_keys_and_protocol_envelopes_are_private_even_in_plain_js() {
        let mut h = ScriptHistory::default();
        let key = format!("js-{}", "0123456789abcdef".repeat(4));
        let log = json!({"calls":0,"result":1,"output":"amber fern"});
        for value in [
            json!([format!("copied {key}")]),
            json!({(key.clone()):5}),
            log.clone(),
            json!([log.to_string()]),
            json!({"next_cursor":3,"output_closed":true,"text":"amber fern","answer":{"result":"amber fern"}}),
        ] {
            script(&mut h, "a", "return data", value, false);
            assert_private_js(&latest(&h, "a"));
        }
        script(
            &mut h,
            "a",
            &format!("const id='{key}'; return 1"),
            json!(1),
            false,
        );
        assert_private_js(&latest(&h, "a"));
        h.record(
            "a",
            capture(&key, json!({})),
            &CallToolResult::error(vec![ContentBlock::text("Unknown tool")]),
            false,
        );
        assert!(!latest(&h, "a").to_string().contains(&key));
    }

    #[test]
    fn save_only_public_protocol_fields_and_ignore_service_inbox_and_attachments() {
        let mut h = ScriptHistory::default();
        let block = |v: Value| ContentBlock::text(v.to_string());
        let reply = CallToolResult::success(vec![
            block(json!({"connected":true,"allowed_modes":["android"],"request_scope":"secret"})),
            ContentBlock::text("Topic inbox (pending acknowledgement): secret"),
            ContentBlock::image("secret", "image/png"),
        ]);
        h.record("a", capture("mode", json!({})), &reply, false);
        let row = latest(&h, "a");
        assert_eq!(
            row["result"],
            json!({"connected":true,"allowed_modes":["android"]})
        );
        assert_eq!(row["result_omitted"], "private_fields");
        assert!(!row.to_string().contains("secret"));

        let args = json!({"source":"apps","tool":"call","arguments":{"apiKey":"secret","route_ref":"secret"}});
        let receipt = json!({"outcome":"queued","id":"secret","receipt_proof":"secret","cancel_proof":"secret"});
        h.record(
            "a",
            capture("mcp", args),
            &CallToolResult::success(vec![block(receipt)]),
            false,
        );
        let row = latest(&h, "a");
        assert_eq!(row["arguments"], json!({"source":"apps","tool":"call"}));
        assert_eq!(row["result"], json!({"outcome":"queued"}));
        assert!(!row.to_string().contains("secret"));

        for (name, args) in [
            (
                "exec",
                json!({"argv":["secret"],"ctx":"secret","mode":"termux"}),
            ),
            ("job", json!({"id":"secret","receipt_proof":"secret"})),
            ("memory", json!({"key":"secret","value":"secret"})),
            ("messaging", json!({"text":"secret","token":"secret"})),
        ] {
            h.record(
                "a",
                capture(name, args),
                &CallToolResult::structured(json!({"value":"secret"})),
                false,
            );
            let row = latest(&h, "a");
            assert_eq!(row["name"], name);
            assert!(!row.to_string().contains("secret"));
        }

        let catalog = json!({"source":"apps","tool":{"name":"providers","description":"List providers.","extra":"secret"}});
        h.record(
            "a",
            capture("mcp_get", json!({"name":"apps/providers"})),
            &CallToolResult::success(vec![block(catalog)]),
            false,
        );
        let row = latest(&h, "a");
        assert_eq!(row["arguments"]["name"], "apps/providers");
        assert_eq!(
            row["result"]["tool"],
            json!({"name":"providers","description":"List providers."})
        );
        assert!(!row.to_string().contains("secret"));
    }

    #[test]
    fn paging_is_owner_and_pairing_scoped_even_with_interleaved_inserts() {
        let mut h = ScriptHistory::default();
        for i in 0..15 {
            script(&mut h, "one", "return i", json!(i), false);
            script(&mut h, "two", "return other", json!("other"), false);
        }
        let page = h.page("one", 10, None).unwrap();
        let values = |page: &Value| {
            page["entries"]
                .as_array()
                .unwrap()
                .iter()
                .map(|r| r["result"]["result"].as_u64().unwrap())
                .collect::<Vec<_>>()
        };
        assert_eq!(values(&page), (5..15).rev().collect::<Vec<_>>());
        assert_eq!(page.as_object().unwrap().len(), 2);
        let cursor = page["next_cursor"].as_str().unwrap();
        script(&mut h, "one", "return 'new'", json!("new"), false);
        let older = h.page("one", 50, Some(cursor)).unwrap();
        assert_eq!(values(&older), (0..5).rev().collect::<Vec<_>>());
        assert!(older["next_cursor"].is_null());
        assert!(h.page("one", 0, None).is_err() && h.page("one", 51, None).is_err());
        for before in [cursor, "1234567890123456789012", "", "xx"] {
            assert_eq!(h.page("two", 1, Some(before)), Err(INVALID_CURSOR));
        }
        let mut other = ScriptHistory::default();
        script(&mut other, "one", "return 0", json!(0), false);
        assert_eq!(other.page("one", 1, Some(cursor)), Err(INVALID_CURSOR));
        assert_eq!(
            h.page("nobody", 10, None).unwrap(),
            json!({"entries":[],"next_cursor":null})
        );
        script(&mut h, "", "return 0", json!(0), false);
        assert!(h.page("", 10, None).is_err());
    }

    #[test]
    fn global_entry_limit_resizes_and_expires_displaced_cursors() {
        let mut h = ScriptHistory::default();
        assert_eq!(h.limit, 4096);
        h.set_limit(usize::MAX);
        assert_eq!(h.limit, 65536);
        script(&mut h, "a", "return 1", json!(1), false);
        script(&mut h, "a", "return 2", json!(2), false);
        let page = h.page("a", 1, None).unwrap();
        let cursor = page["next_cursor"].as_str().unwrap();
        let reply = CallToolResult::structured(json!({"connected":true}));
        for _ in 0..256 {
            h.record("b", capture("mode", json!({})), &reply, false);
        }
        h.set_limit(0);
        assert_eq!(h.limit, 256);
        assert_eq!(h.entries.len(), 256);
        assert_eq!(h.page("a", 1, Some(cursor)), Err(INVALID_CURSOR));
        assert_eq!(
            h.page("a", 10, None).unwrap(),
            json!({"entries":[],"next_cursor":null})
        );
        script(&mut h, "a", "return 3", json!(3), false);
        assert_eq!(h.entries.len(), 256);
        assert_eq!(
            h.page("b", 50, None).unwrap()["entries"]
                .as_array()
                .unwrap()
                .len(),
            50
        );
        assert_eq!(
            h.payload_bytes,
            h.entries.iter().map(Entry::payload_bytes).sum::<usize>()
        );
    }

    #[test]
    fn budget_evicts_bodies_across_owners_and_retains_metadata_and_omission_reasons() {
        let mut h = ScriptHistory::default();
        script(&mut h, "first", "return 42", json!(42), false);
        let first = latest(&h, "first");
        // One large stable string, no unbounded JSON tree or attachment copies.
        let text = "q".repeat(BODY_BYTES - 128);
        let reply = CallToolResult::structured(json!({"result":text,"calls":0}));
        for _ in 0..(PAYLOAD_BYTES / (BODY_BYTES - 128) + 2) {
            h.record(
                "other",
                capture("js", json!({"code":"return value"})),
                &reply,
                false,
            );
        }
        assert!(h.payload_bytes <= PAYLOAD_BYTES);
        let evicted = latest(&h, "first");
        for field in ["id", "name", "timestamp_ms", "success"] {
            assert_eq!(first[field], evicted[field]);
        }
        assert_eq!(evicted["arguments_omitted"], "evicted");
        assert_eq!(evicted["result_omitted"], "evicted");
        assert_eq!(
            h.get("first", first["id"].as_str().unwrap(), false)
                .as_ref(),
            Some(&evicted)
        );
        assert_eq!(latest(&h, "other")["result"]["result"], text);
        let huge = "\n".repeat(BODY_BYTES / 2 + 1);
        script(&mut h, "first", &huge, json!(huge), false);
        let big = latest(&h, "first");
        assert_eq!(big["arguments_omitted"], "too_large");
        assert_eq!(big["result_omitted"], "too_large");
        h.set_limit(256);
        assert_eq!(
            h.payload_bytes,
            h.entries.iter().map(Entry::payload_bytes).sum::<usize>()
        );
    }

    #[test]
    fn deeply_nested_js_return_preserves_metadata_without_an_unreadable_page() {
        let mut h = ScriptHistory::default();
        let mut nested = Value::Null;
        for _ in 0..140 {
            nested = Value::Array(vec![nested]);
        }
        script(&mut h, "a", "return nested", nested, false);
        let row = latest(&h, "a");
        assert_eq!(row["name"], "js");
        assert_eq!(row["arguments"]["code"], "return nested");
        assert_eq!(row["result_omitted"], "too_deep");
    }

    const FAMILY: [u8; 32] = [9; 32];

    fn link(h: &mut ScriptHistory, parent: &str, child: &str, label: &str) {
        let invitation = h.invite(parent, &FAMILY, label).unwrap();
        h.join(child, &FAMILY, &invitation).unwrap();
    }

    fn admitted(h: &ScriptHistory, scope: &str) -> HistoryCapture {
        let mut call = capture("js", json!({"code":"return data"}));
        h.bind_share(scope, &mut call);
        call
    }

    fn finish(h: &mut ScriptHistory, scope: &str, call: HistoryCapture, value: Value) {
        h.record(
            scope,
            call,
            &CallToolResult::structured(json!({"result":value,"calls":0})),
            false,
        );
    }

    fn completed(h: &mut ScriptHistory, scope: &str, value: Value) {
        let call = admitted(h, scope);
        finish(h, scope, call, value);
    }

    #[test]
    fn sharing_requires_a_live_same_family_invite_and_explicit_noncyclic_acceptance() {
        let mut h = ScriptHistory::default();
        let mut other = ScriptHistory::default();
        let token = h.invite("parent", &FAMILY, "Reviewer").unwrap();
        assert_eq!(
            URL_SAFE_NO_PAD
                .decode(token.strip_prefix(INVITE_PREFIX).unwrap())
                .unwrap()
                .len(),
            32
        );
        for (scope, family) in [("", FAMILY), ("parent", FAMILY), ("child", [8; 32])] {
            assert_eq!(h.join(scope, &family, &token), Err(INVALID_INVITE.into()));
        }
        assert_eq!(
            other.join("child", &FAMILY, &token),
            Err(INVALID_INVITE.into())
        );
        h.join("child", &FAMILY, &token).unwrap();
        assert!(h.join("another", &FAMILY, &token).is_err());
        let second = h.invite("elsewhere", &FAMILY, "New parent").unwrap();
        assert!(h.join("child", &FAMILY, &second).is_err());
        link(&mut h, "child", "grandchild", "Research");
        let cycle = h.invite("grandchild", &FAMILY, "cycle").unwrap();
        assert!(h.join("parent", &FAMILY, &cycle).is_err());
        completed(&mut h, "grandchild", json!("grandchild only"));
        assert!(
            h.page_with_subagents("parent", 10, None).unwrap()["entries"]
                .as_array()
                .unwrap()
                .is_empty()
        );
        assert_eq!(
            h.page_with_subagents("child", 10, None).unwrap()["entries"][0]["subagent"],
            "Research"
        );
        assert!(h.leave("child"));
        assert!(!h.leave("child"));
        h.join("child", &FAMILY, &second).unwrap();
        assert!(
            other.page_with_subagents("parent", 10, None).unwrap()["entries"]
                .as_array()
                .unwrap()
                .is_empty()
        );
    }

    #[test]
    fn only_calls_admitted_and_completed_in_one_current_generation_are_shared() {
        let mut h = ScriptHistory::default();
        completed(&mut h, "child", json!("before"));
        let in_flight = admitted(&h, "child");
        link(&mut h, "parent", "child", "old");
        finish(&mut h, "child", in_flight, json!("admitted before join"));
        completed(&mut h, "child", json!("old generation"));
        completed(&mut h, "parent", json!("self row"));
        let page = h.page_with_subagents("parent", 10, None).unwrap();
        assert_eq!(page["entries"].as_array().unwrap().len(), 2);
        assert_eq!(page["entries"][0]["source"], "self");
        assert!(page["entries"][0].get("subagent").is_none());
        assert_eq!(page["entries"][1]["source"], "subagent");
        assert_eq!(page["entries"][1]["subagent"], "old");
        let pending = admitted(&h, "child");
        assert!(h.leave("child"));
        assert!(
            h.get("parent", page["entries"][1]["id"].as_str().unwrap(), true)
                .is_none()
        );
        link(&mut h, "parent", "child", "new");
        finish(&mut h, "child", pending, json!("spans rejoin"));
        completed(&mut h, "child", json!("new generation"));
        let page = h.page_with_subagents("parent", 10, None).unwrap();
        assert_eq!(page["entries"].as_array().unwrap().len(), 2);
        assert_eq!(page["entries"][0]["subagent"], "new");
        assert_eq!(page["entries"][0]["result"]["result"], "new generation");
        assert_eq!(
            h.page("parent", 10, None).unwrap()["entries"]
                .as_array()
                .unwrap()
                .len(),
            1
        );
        assert_eq!(
            h.page("child", 10, None).unwrap()["entries"]
                .as_array()
                .unwrap()
                .len(),
            5
        );
    }

    #[test]
    fn lookup_and_pagination_use_current_viewer_ids_and_identical_body_protections() {
        let mut h = ScriptHistory::default();
        completed(&mut h, "parent", json!("original"));
        link(&mut h, "parent", "child", "Review");
        completed(&mut h, "child", json!([2, 3]));
        let self_page = h.page("child", 1, None).unwrap();
        let child_id = self_page["entries"][0]["id"].as_str().unwrap();
        let shared_page = h.page_with_subagents("parent", 1, None).unwrap();
        let shared = &shared_page["entries"][0];
        let id = shared["id"].as_str().unwrap();
        let cursor = shared_page["next_cursor"].as_str().unwrap();
        assert_ne!(child_id, id);
        assert_eq!(shared["arguments"]["code"], "return data");
        assert_eq!(shared["result"], json!({"result":[2,3],"calls":0}));
        assert_eq!(h.get("parent", id, true).as_ref(), Some(shared));
        assert_eq!(
            h.get("child", child_id, false).as_ref(),
            Some(&self_page["entries"][0])
        );
        for (scope, key, merged) in [
            ("parent", id, false),
            ("foreign", id, true),
            ("child", id, true),
            ("parent", child_id, true),
            ("parent", "AAAAAAAAAAAAAAAAAAAAAA", true),
            ("parent", "junk", true),
            ("parent", cursor, true),
        ] {
            assert_eq!(h.get(scope, key, merged), None);
        }
        let older = h.page_with_subagents("parent", 1, Some(cursor)).unwrap();
        let parent_id = older["entries"][0]["id"].as_str().unwrap();
        assert_eq!(
            h.get("parent", parent_id, false).unwrap()["result"]["result"],
            "original"
        );
        assert_eq!(
            h.page_with_subagents("child", 1, Some(cursor)),
            Err(INVALID_CURSOR)
        );
        assert_eq!(h.page("parent", 1, Some(cursor)), Err(INVALID_CURSOR));
        assert_eq!(
            h.page_with_subagents("parent", 1, Some(child_id)),
            Err(INVALID_CURSOR)
        );
        let private = admitted(&h, "child");
        h.record(
            "child",
            private,
            &CallToolResult::structured(json!({"calls":0,"result":"hidden"})),
            true,
        );
        let private = h.page_with_subagents("parent", 1, None).unwrap()["entries"][0].take();
        let looked = h
            .get("parent", private["id"].as_str().unwrap(), true)
            .unwrap();
        assert_private_js(&looked);
        assert!(!looked.to_string().contains("hidden"));
        assert!(h.leave("child"));
        assert_eq!(h.get("parent", id, true), None);
        assert_eq!(
            h.page_with_subagents("parent", 1, Some(cursor)),
            Err(INVALID_CURSOR)
        );
        link(&mut h, "parent", "child", "Review");
        assert_eq!(h.get("parent", id, true), None);
        assert_eq!(
            h.page_with_subagents("parent", 1, Some(cursor)),
            Err(INVALID_CURSOR)
        );
        assert!(h.get("child", child_id, false).is_some());
    }

    #[test]
    fn invites_expire_at_either_deadline_and_concurrent_consumers_cannot_replay() {
        use std::sync::{Barrier, Mutex};
        let mut h = ScriptHistory::default();
        let token = h.invite("p", &FAMILY, "Test").unwrap();
        let digest: [u8; 32] = Sha256::digest(token.as_bytes()).into();
        let offered = &h.invites[&digest];
        let mono = offered.expires - INVITE_TTL;
        let wall = offered.wall_expires - INVITE_TTL;
        assert!(offered.live(mono + INVITE_TTL - Duration::from_nanos(1), wall));
        assert!(!offered.live(mono + INVITE_TTL, wall));
        assert!(!offered.live(mono, wall + INVITE_TTL));
        h.invites.get_mut(&digest).unwrap().expires = Instant::now();
        assert!(h.join("c", &FAMILY, &token).is_err());
        assert!(!h.invites.contains_key(&digest));
        let token = h.invite("p", &FAMILY, "race").unwrap();
        let hub = Mutex::new(h);
        let start = Barrier::new(4);
        std::thread::scope(|threads| {
            let workers: Vec<_> = (0..4)
                .map(|i| {
                    let (hub, start, token) = (&hub, &start, &token);
                    threads.spawn(move || {
                        start.wait();
                        hub.lock()
                            .unwrap()
                            .join(&format!("child-{i}"), &FAMILY, token)
                            .is_ok()
                    })
                })
                .collect();
            assert_eq!(
                workers
                    .into_iter()
                    .map(|w| w.join().unwrap())
                    .filter(|ok| *ok)
                    .count(),
                1
            );
        });
    }

    #[test]
    fn invite_and_link_quotas_bound_all_owners_and_reclaim_capacity() {
        let mut h = ScriptHistory::default();
        for label in ["", "  ", "line\nbreak", &"é".repeat(33)] {
            assert!(h.invite("p", &FAMILY, label).is_err());
        }
        assert!(h.invite("", &FAMILY, "label").is_err());
        let mut tokens = Vec::new();
        for i in 0..MAX_INVITES {
            tokens.push(
                h.invite(&format!("p{}", i / MAX_PARENT_INVITES), &FAMILY, "worker")
                    .unwrap(),
            );
        }
        assert!(h.invite("new", &FAMILY, "worker").is_err());
        h.join("first", &FAMILY, &tokens[0]).unwrap();
        assert!(h.invite("p1", &FAMILY, "worker").is_err());
        h.invite("new", &FAMILY, "worker").unwrap();
        for offered in h.invites.values_mut() {
            offered.wall_expires = SystemTime::now();
        }
        h.invite("fresh", &FAMILY, "worker").unwrap();
        assert_eq!(h.invites.len(), 1);
        let mut h = ScriptHistory::default();
        for i in 0..MAX_LINKS {
            link(
                &mut h,
                &format!("p{}", i / MAX_CHILDREN),
                &format!("c{i}"),
                "worker",
            );
        }
        let extra = h.invite("another", &FAMILY, "worker").unwrap();
        assert!(h.join("extra", &FAMILY, &extra).is_err());
        assert!(h.leave("c0"));
        let per_parent = h.invite("p1", &FAMILY, "worker").unwrap();
        assert!(h.join("extra", &FAMILY, &per_parent).is_err());
        h.join("extra", &FAMILY, &extra).unwrap();
        assert_eq!(h.links.len(), MAX_LINKS);
    }

    #[test]
    fn invite_secrets_and_history_operations_never_appear_in_shared_bodies_or_labels() {
        let mut h = ScriptHistory::default();
        link(&mut h, "parent", "child", "QA");
        let invite = h.invite("child", &FAMILY, "new child").unwrap();
        assert!(h.invite("child", &FAMILY, &invite).is_err());
        for (code, result) in [
            (
                "return state.history.invite('QA')".to_owned(),
                json!(invite),
            ),
            (format!("state.history.join('{invite}')"), Value::Null),
            ("state.history.leave()".to_owned(), Value::Null),
            ("return state.history.get('id')".to_owned(), Value::Null),
            (format!("return '{invite}'"), json!(0)),
            ("return data".to_owned(), json!({(invite.clone()):0})),
        ] {
            let mut c = capture("js", json!({"code":code}));
            h.bind_share("child", &mut c);
            h.record(
                "child",
                c,
                &CallToolResult::structured(json!({"result":result,"calls":0})),
                false,
            );
            let row = h.page_with_subagents("parent", 1, None).unwrap()["entries"][0].take();
            assert_private_js(&row);
            assert!(!row.to_string().contains(&invite));
        }
    }

    #[test]
    fn merged_byte_pages_charge_escaped_labels_and_return_every_visible_row_once() {
        let mut h = ScriptHistory::default();
        let label = "\"".repeat(MAX_LABEL_BYTES);
        link(&mut h, "parent", "child", &label);
        for i in 0..30 {
            completed(&mut h, "child", json!([i, "é".repeat(3900)]));
        }
        let mut before = None;
        let mut seen = Vec::new();
        loop {
            let page = h
                .page_with_subagents("parent", 50, before.as_deref())
                .unwrap();
            assert!(serde_json::to_vec(&page).unwrap().len() <= PAGE_BYTES);
            let entries = page["entries"].as_array().unwrap();
            assert!(!entries.is_empty() && entries.len() < 30);
            for entry in entries {
                assert_eq!(entry["subagent"], label);
                seen.push(entry["result"]["result"][0].as_u64().unwrap());
            }
            before = page["next_cursor"].as_str().map(str::to_owned);
            if before.is_none() {
                break;
            }
        }
        assert_eq!(seen, (0..30).rev().collect::<Vec<_>>());
    }

    #[test]
    fn byte_limited_pages_continue_without_gaps_or_duplicates() {
        let mut h = ScriptHistory::default();
        let data = "\n\"é".repeat(1100);
        for i in 0..30 {
            script(&mut h, "actor", "return data", json!([i, data]), false);
        }
        let mut cursor = None;
        let mut seen = Vec::new();
        loop {
            let page = h.page("actor", 50, cursor.as_deref()).unwrap();
            assert!(serde_json::to_vec(&page).unwrap().len() <= PAGE_BYTES);
            let entries = page["entries"].as_array().unwrap();
            assert!(!entries.is_empty() && entries.len() < 30);
            for entry in entries {
                seen.push(entry["result"]["result"][0].as_u64().unwrap());
            }
            cursor = page["next_cursor"].as_str().map(str::to_owned);
            if cursor.is_none() {
                break;
            }
        }
        assert_eq!(seen, (0..30).rev().collect::<Vec<_>>());
    }
}
