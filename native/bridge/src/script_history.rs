//! One history per live pairing. The Hub lock serializes recording and reads.
use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use rmcp::model::{CallToolResult, JsonObject};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{
    collections::VecDeque,
    io::{self, Write},
    time::{SystemTime, UNIX_EPOCH},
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
}

enum ReplyKind {
    Tool,
    StaticCatalog,
    // An interact read can carry arbitrary stdin-derived output and a terminal JS answer.
    ScriptInteraction,
}

struct Entry {
    owner: [u8; 32],
    cursor: [u8; 16],
    timestamp_ms: u64,
    success: bool,
    call: HistoryCapture,
    result: Body,
}

impl Entry {
    fn payload_bytes(&self) -> usize {
        self.call.arguments.bytes() + self.result.bytes()
    }

    fn render(&self) -> Value {
        let mut row = json!({
            "id": URL_SAFE_NO_PAD.encode(self.cursor),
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
    limit: usize,
    payload_bytes: usize,
    // All payloads before this offset have already been reclaimed.
    first_payload: usize,
}

impl Default for ScriptHistory {
    fn default() -> Self {
        Self {
            entries: VecDeque::new(),
            limit: DEFAULT_LIMIT,
            payload_bytes: 0,
            first_payload: 0,
        }
    }
}

impl ScriptHistory {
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
            name: if contains_run_handle(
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
        let mut cursor = [0; 16];
        getrandom::fill(&mut cursor).expect("OS random source unavailable");
        let entry = Entry {
            owner: owner(scope),
            cursor,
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
        if scope.is_empty() {
            return Err("History requires an owning scope");
        }
        if !(1..=50).contains(&limit) {
            return Err("History limit must be between 1 and 50");
        }
        let owner = owner(scope);
        let mut owned = self
            .entries
            .iter()
            .rev()
            .filter(|entry| entry.owner == owner);
        if let Some(before) = before {
            // Exactly 16 bytes, unpadded. Neither position nor global activity is encoded.
            if before.len() != 22 {
                return Err(INVALID_CURSOR);
            }
            let bytes = URL_SAFE_NO_PAD.decode(before).map_err(|_| INVALID_CURSOR)?;
            if !owned.any(|entry| entry.cursor.as_slice() == bytes.as_slice()) {
                return Err(INVALID_CURSOR);
            }
        }
        let mut rows = Vec::new();
        let mut last = None;
        // Reserve the complete envelope with a 22-character cursor; null is shorter.
        let mut size = br#"{"entries":[],"next_cursor":"1234567890123456789012"}"#.len();
        for entry in owned {
            if rows.len() == limit {
                return Ok(json!({"entries":rows, "next_cursor":last}));
            }
            let row = entry.render();
            let row_bytes = serde_json::to_vec(&row).expect("history row JSON").len();
            size += row_bytes + usize::from(!rows.is_empty());
            if size > PAGE_BYTES {
                // The individual body and name limits guarantee the first row fits.
                return Ok(json!({"entries":rows, "next_cursor":last}));
            }
            last = Some(URL_SAFE_NO_PAD.encode(entry.cursor));
            rows.push(row);
        }
        Ok(json!({"entries":rows, "next_cursor":null}))
    }
}

fn owner(scope: &str) -> [u8; 32] {
    Sha256::digest(scope.as_bytes()).into()
}

fn selector(value: &Value) -> bool {
    value.as_str().is_some_and(|s| {
        !s.is_empty()
            && s.len() <= NAME_BYTES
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
                    "description" if v.is_string() => v.clone(),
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
    if contains_run_handle(text.as_bytes()) {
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
