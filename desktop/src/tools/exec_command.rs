use async_trait::async_trait;
use serde_json::{Value, json};

use crate::exec_sessions::{
    DEFAULT_MAX_OUTPUT_TOKENS, EXEC_DEFAULT_YIELD_MS, EXEC_MAX_YIELD_MS, EXEC_MIN_YIELD_MS,
    SessionState, ShellType, UnifiedExecOutput, clamp, generate_chunk_id, resolve_shell,
    shell_type_of, start_exec_session, truncate_output,
};
use crate::output_budget::resolve_requested_output_tokens;
use crate::safe_path::resolve_safe_path;
use crate::tool::{Tool, arg_str, arg_u64};
use crate::types::{AppConfig, ToolAuditMetadata, ToolResult};

/// The output schema shared by `exec_command` and `write_stdin`.
pub fn unified_exec_output_schema() -> Value {
    json!({
        "type": "object",
        "properties": {
            "chunk_id": { "type": "string", "description": "Chunk identifier included when the response reports one." },
            "wall_time_seconds": { "type": "number", "description": "Elapsed wall time spent waiting for output in seconds." },
            "exit_code": { "type": "number", "description": "Process exit code when the command finished during this call." },
            "session_id": { "type": "number", "description": "Session identifier to pass to interact when the process is still running." },
            "original_token_count": { "type": "number", "description": "Approximate token count before output truncation." },
            "output": { "type": "string", "description": "Command output text, possibly truncated." }
        },
        "required": ["wall_time_seconds", "output"],
        "additionalProperties": false
    })
}

pub fn render_unified_exec_output(result: &UnifiedExecOutput) -> String {
    serde_json::to_string_pretty(result).unwrap_or_else(|_| "{}".to_string())
}

const BASE_DESCRIPTION: &str = "Run a shell command without PTY. Stdin is closed by default. Set keep_stdin_open to send input with interact. Check exit_code, or use session_id with interact to wait.";

const WINDOWS_SHELL_GUIDANCE: &str = "Windows: use -LiteralPath, verify recursive targets, and hide background helpers with Start-Process -WindowStyle Hidden.";

pub fn exec_command_description() -> String {
    if cfg!(windows) {
        format!("{BASE_DESCRIPTION}\n\n{WINDOWS_SHELL_GUIDANCE}")
    } else {
        BASE_DESCRIPTION.to_string()
    }
}

fn syntax_hint(shell: ShellType) -> &'static str {
    match shell {
        ShellType::PowerShell => "Use PowerShell cmdlets and $env:NAME syntax.",
        ShellType::Cmd => "Use cmd.exe syntax: dir, %VAR%, copy.",
        ShellType::Posix => "Use POSIX shell syntax.",
    }
}

/// Names the shell that will actually run, saving the model a `context`
/// call and a wrong first guess.
pub fn describe_exec_command(config: &AppConfig) -> String {
    let parts = resolve_shell(config.exec.default_shell.as_deref());
    let bin = &parts[0];
    let shell = shell_type_of(bin);
    format!(
        "{}\n\nShell: {} ({}). {}",
        exec_command_description(),
        bin,
        shell.as_str(),
        syntax_hint(shell)
    )
}

pub struct ExecCommand;

#[async_trait]
impl Tool for ExecCommand {
    fn name(&self) -> &'static str {
        "exec"
    }

    fn description(&self) -> String {
        exec_command_description()
    }

    fn describe(&self, config: &AppConfig) -> String {
        describe_exec_command(config)
    }

    fn input_schema(&self) -> Value {
        json!({
            "type": "object",
            "properties": {
                "cmd": { "type": "string", "description": "Shell command to execute." },
                "workdir": { "type": "string", "description": "Absolute or current-directory-relative working directory. Defaults to the conversation directory." },
                "tty": { "type": "boolean", "description": "Unsupported by this bridge — commands always run with plain pipes. Passing true returns an error." },
                "keep_stdin_open": { "type": "boolean", "description": "Keep stdin open for input from interact. Defaults to false." },
                "yield_time_ms": { "type": "number", "description": format!("Wait before yielding output. Defaults to {EXEC_DEFAULT_YIELD_MS} ms; effective range is {EXEC_MIN_YIELD_MS}-{EXEC_MAX_YIELD_MS} ms.") },
                "max_output_tokens": { "type": "number", "description": format!("Output token budget. Defaults to {DEFAULT_MAX_OUTPUT_TOKENS} tokens; larger requests override the default; the middle of output beyond the requested budget is elided.") },
                "shell": { "type": "string", "description": "Shell binary to launch. Defaults to the platform shell." }
            },
            "required": ["cmd"],
            "additionalProperties": false
        })
    }

    fn output_schema(&self) -> Option<Value> {
        Some(unified_exec_output_schema())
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
        let cmd = arg_str(&args, "cmd").unwrap_or("");
        if cmd.trim().is_empty() {
            return ToolResult::error("cmd must be a non-empty string");
        }
        if args.get("tty").and_then(|v| v.as_bool()) == Some(true) {
            return ToolResult::error(
                "tty is not supported by this bridge; commands run with plain pipes. Omit tty or pass false.",
            );
        }

        let yield_ms = clamp(
            arg_u64(&args, "yield_time_ms").unwrap_or(EXEC_DEFAULT_YIELD_MS),
            EXEC_MIN_YIELD_MS,
            EXEC_MAX_YIELD_MS,
        );
        // Codex floors the initial exec_command yield at 10s on Windows, where
        // process startup and pipe buffering make a short first window routinely
        // return before any output has surfaced.
        #[cfg(windows)]
        let yield_ms = yield_ms.max(EXEC_DEFAULT_YIELD_MS);
        let max_output_tokens =
            resolve_requested_output_tokens(config, arg_u64(&args, "max_output_tokens"));

        let cwd = match resolve_safe_path(
            arg_str(&args, "workdir").unwrap_or(""),
            &config.work_dir,
            true,
        ) {
            Ok(p) => p,
            Err(e) => return ToolResult::error(e),
        };

        crate::logging::record_directory(&cwd);

        let started = std::time::Instant::now();
        let keep_stdin_open = args.get("keep_stdin_open").and_then(Value::as_bool) == Some(true);
        let exec_session = match start_exec_session(
            session,
            config,
            cmd,
            &cwd,
            arg_str(&args, "shell"),
            keep_stdin_open,
        ) {
            Ok(s) => s,
            Err(e) => return ToolResult::error(e),
        };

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
            session.remove_exec_session(exec_session.id);
        } else {
            result.session_id = Some(exec_session.id);
        }

        let structured = serde_json::to_value(&result).unwrap_or(Value::Null);
        ToolResult {
            content: vec![crate::types::ToolContent::Text(render_unified_exec_output(
                &result,
            ))],
            // The process ran successfully through the tool. Its exit status remains
            // explicit in the receipt and is independently journaled by the waiter.
            is_error: false,
            structured_content: Some(structured),
            meta: None,
            audit: ToolAuditMetadata {
                truncated: Some(buffer_truncated || truncated),
                original_output_tokens: truncated.then_some(original_token_count),
                exec_session_id: Some(exec_session.id),
                process_id: exec_session.pid,
                resident: Some(!exited),
            },
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::default_config;
    use crate::output_budget::approx_token_count;
    use serde_json::json;

    fn large_output_command() -> &'static str {
        if cfg!(windows) {
            "[Console]::Out.Write('x' * 4000)"
        } else {
            "head -c 4000 /dev/zero | tr '\\0' x"
        }
    }

    #[tokio::test]
    #[cfg(unix)]
    async fn process_failures_preserve_status_and_output_without_tool_error() {
        let root = tempfile::tempdir().unwrap();
        let config = default_config(root.path().to_path_buf());
        let session = SessionState::new();
        for code in [0, 1, 2, 7, 127] {
            let result = ExecCommand.call(
                json!({"cmd":format!("printf stdout; printf stderr >&2; exit {code}"), "yield_time_ms":1000}),
                &config, &session).await;
            assert!(!result.is_error);
            let value = result.structured_content.unwrap();
            assert_eq!(value["exit_code"], code);
            let output = value["output"].as_str().unwrap();
            assert!(output.contains("stdout") && output.contains("stderr"));
        }
        for args in [
            json!({}),
            json!({"cmd":":", "tty":true}),
            json!({"cmd":":", "shell":"/nonexistent/codex-exec-shell"}),
        ] {
            assert!(ExecCommand.call(args, &config, &session).await.is_error);
        }
    }

    #[tokio::test]
    async fn completed_command_reports_process_audit_metadata() {
        let root = tempfile::tempdir().unwrap();
        let config = default_config(root.path().to_path_buf());
        let session = SessionState::new();

        let result = ExecCommand
            .call(
                json!({ "cmd": "echo audit", "yield_time_ms": 1000 }),
                &config,
                &session,
            )
            .await;

        assert!(!result.is_error, "{}", result.joined_text());
        assert_eq!(result.audit.truncated, Some(false));
        assert_eq!(result.audit.resident, Some(false));
        assert!(result.audit.exec_session_id.is_some());
        assert!(result.audit.process_id.is_some());
    }

    #[tokio::test]
    async fn requested_output_budget_overrides_the_default() {
        let root = tempfile::tempdir().unwrap();
        let mut config = default_config(root.path().to_path_buf());
        config.output.max_tool_output_tokens = Some(20);
        let session = SessionState::new();

        let result = ExecCommand
            .call(
                json!({
                    "cmd": large_output_command(),
                    "yield_time_ms": 3000,
                    "max_output_tokens": 70000
                }),
                &config,
                &session,
            )
            .await;

        assert!(!result.is_error, "{}", result.joined_text());
        let output = result
            .structured_content
            .as_ref()
            .and_then(|value| value.get("output"))
            .and_then(Value::as_str)
            .unwrap();
        assert!(approx_token_count(output) > 20);
        assert!(!output.contains("output truncated"));
        assert_eq!(result.audit.truncated, Some(false));
        assert_eq!(result.audit.original_output_tokens, None);
    }
}
