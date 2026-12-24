use async_trait::async_trait;
use serde_json::{Value, json};

use crate::exec_sessions::{
    DEFAULT_MAX_OUTPUT_TOKENS, EXEC_MAX_YIELD_MS, STDIN_POLL_DEFAULT_YIELD_MS,
    STDIN_POLL_MAX_YIELD_MS, STDIN_WRITE_DEFAULT_YIELD_MS, SessionState, UnifiedExecOutput, clamp,
    generate_chunk_id, truncate_output,
};
use crate::output_budget::resolve_requested_output_tokens;
use crate::tool::{Tool, arg_str, arg_u64};
use crate::tools::exec_command::{render_unified_exec_output, unified_exec_output_schema};
use crate::types::{AppConfig, ToolAuditMetadata, ToolContent, ToolResult};

pub struct WriteStdin;

#[async_trait]
impl Tool for WriteStdin {
    fn name(&self) -> &'static str {
        "interact"
    }

    fn description(&self) -> String {
        "Send input to an exec session started with keep_stdin_open, send EOF with close_stdin, or wait with empty chars (up to 300000 ms). Use session_id and check output and exit_code. For async js pass run and op (read, write, eof, stop, reap). Read from next_cursor, write text or EOF with seq starting at 0, and reap after reading the terminal answer.".into()
    }

    fn input_schema(&self) -> Value {
        json!({
            "type": "object",
            "properties": {
                "run":{"type":"string","pattern":"^js-[a-f0-9]{64}$"},
                "op":{"type":"string","enum":["read","write","eof","stop","reap"]},
                "seq":{"type":"integer","minimum":0},
                "text":{"type":"string"},
                "cursor":{"type":"integer","minimum":0},
                "limit":{"type":"integer","minimum":4,"maximum":16384},
                "session_id": { "type": "number", "description": "Identifier of the running exec session, as returned by exec." },
                "chars": { "type": "string", "description": "Bytes to write to stdin. A lone Ctrl-C interrupts the process. Omit to poll or close stdin." },
                "close_stdin": { "type": "boolean", "description": "Close stdin to send EOF. Omit chars or leave it empty." },
                "yield_time_ms": { "type": "number", "description": format!("Wait before yielding output. Input, interrupt and close_stdin default to {STDIN_WRITE_DEFAULT_YIELD_MS} ms and cap at {EXEC_MAX_YIELD_MS} ms. Polls use {STDIN_POLL_DEFAULT_YIELD_MS}-{STDIN_POLL_MAX_YIELD_MS} ms.") },
                "max_output_tokens": { "type": "number", "description": format!("Output token budget. Defaults to {DEFAULT_MAX_OUTPUT_TOKENS} tokens; larger requests override the default; the middle of output beyond the requested budget is elided.") }
            },
            "oneOf":[{"required":["session_id"]},{"required":["run","op"]}],
            "additionalProperties": false
        })
    }

    fn output_schema(&self) -> Option<Value> {
        Some(json!({"type":"object","anyOf":[unified_exec_output_schema(),{"type":"object","required":["run"]}]}))
    }

    // Existing processes remain usable even when the default cwd disappears.
    fn requires_project_root(&self) -> bool {
        false
    }

    fn uses_exec_session_state(&self) -> bool {
        true
    }

    fn manages_model_output_budget(&self) -> bool {
        true
    }

    fn may_modify_project(&self) -> bool {
        true
    }

    async fn call(&self, args: Value, config: &AppConfig, session: &SessionState) -> ToolResult {
        let Some(session_id) = arg_u64(&args, "session_id") else {
            return ToolResult::error("session_id must be a number");
        };

        let exec_session = session.exec_session(session_id);
        let Some(exec_session) = exec_session else {
            let live: Vec<String> = session
                .exec_session_ids()
                .into_iter()
                .map(|k| k.to_string())
                .collect();
            let suffix = if live.is_empty() {
                "There are no live sessions.".to_string()
            } else {
                format!("Live sessions: {}", live.join(", "))
            };
            return ToolResult::error(format!("No such exec session: {session_id}. {suffix}"));
        };

        crate::logging::record_directory(&exec_session.cwd);
        let chars = arg_str(&args, "chars").unwrap_or("");
        let close_stdin = args.get("close_stdin").and_then(Value::as_bool) == Some(true);
        if close_stdin && !chars.is_empty() {
            return ToolResult::error("close_stdin requires empty chars");
        }
        let is_poll = chars.is_empty() && !close_stdin;
        let yield_ms = if is_poll {
            clamp(
                arg_u64(&args, "yield_time_ms").unwrap_or(STDIN_POLL_DEFAULT_YIELD_MS),
                STDIN_POLL_DEFAULT_YIELD_MS,
                STDIN_POLL_MAX_YIELD_MS,
            )
        } else {
            clamp(
                arg_u64(&args, "yield_time_ms").unwrap_or(STDIN_WRITE_DEFAULT_YIELD_MS),
                1,
                EXEC_MAX_YIELD_MS,
            )
        };
        let max_output_tokens =
            resolve_requested_output_tokens(config, arg_u64(&args, "max_output_tokens"));

        let started = std::time::Instant::now();

        // A lone ETX (Ctrl-C) is an interrupt request, matching Codex's unified
        // exec: rather than writing the raw 0x03 byte into the pipe, signal the
        // process so a runaway or blocking command can be stopped.
        let is_interrupt = chars == "\u{0003}";

        if close_stdin {
            exec_session.close_stdin().await;
        } else if !is_poll {
            if let Some(code) = exec_session.exit_code() {
                return ToolResult::error(format!(
                    "Session {session_id} has already exited with code {code}; cannot write to stdin."
                ));
            }
            if is_interrupt {
                exec_session.interrupt();
            } else if let Err(e) = exec_session.write_stdin(chars).await {
                return ToolResult::error(e.to_string());
            }
        }

        let (output, exited, buffer_truncated) =
            exec_session.yield_output_with_metadata(yield_ms).await;
        let (text, original_token_count, truncated) = truncate_output(&output, max_output_tokens);

        let mut result = UnifiedExecOutput {
            chunk_id: Some(generate_chunk_id()),
            wall_time_seconds: started.elapsed().as_secs_f64(),
            output: text,
            original_token_count: Some(original_token_count),
            ..Default::default()
        };

        if exited {
            let code = exec_session.exit_code();
            result.exit_code = code;
            session.remove_exec_session(session_id);
        } else {
            result.session_id = Some(session_id);
        }

        let structured = serde_json::to_value(&result).unwrap_or(Value::Null);
        ToolResult {
            content: vec![ToolContent::Text(render_unified_exec_output(&result))],
            is_error: false,
            structured_content: Some(structured),
            meta: None,
            audit: ToolAuditMetadata {
                truncated: Some(buffer_truncated || truncated),
                original_output_tokens: truncated.then_some(original_token_count),
                exec_session_id: Some(session_id),
                process_id: exec_session.pid,
                resident: Some(!exited),
            },
        }
    }
}
