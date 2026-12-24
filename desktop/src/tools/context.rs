use async_trait::async_trait;
use serde_json::{Value, json};

use crate::environment::describe_environment;
use crate::exec_sessions::SessionState;
use crate::instructions::build_instructions_with_doc;
use crate::output_budget::{approx_bytes_for_tokens, tool_output_token_budget};
use crate::project_doc::{load_project_doc, project_doc_paths};
use crate::tool::Tool;
use crate::types::{AppConfig, ToolResult};

pub struct Context;

#[async_trait]
impl Tool for Context {
    fn annotations(&self) -> Option<rmcp::model::ToolAnnotations> {
        Some(crate::tool::read_only_annotations())
    }

    fn name(&self) -> &'static str {
        "context"
    }

    fn description(&self) -> String {
        "Read environment, instructions and saved state. Start with {}; follow next_offset to null. Refresh after cd.".into()
    }

    fn input_schema(&self) -> Value {
        json!({
            "type": "object",
            "properties": {
                "offset": {"type": "integer", "minimum": 0, "description": "UTF-8 byte offset; use next_offset from the previous page. Default: 0."},
                "limit": {"type": "integer", "minimum": 1, "description": "Maximum content bytes; capped by the output budget. Default: 16000."}
            },
            "additionalProperties": false
        })
    }

    fn output_schema(&self) -> Option<Value> {
        let environment = json!({
            "type": "object",
            "properties": {
                "os": { "type": "string", "description": "Friendly OS name: Windows, macOS, Linux." },
                "platform": { "type": "string", "description": "Node platform identifier, e.g. win32, darwin, linux." },
                "arch": { "type": "string", "description": "CPU architecture, e.g. x64, arm64." },
                "cwd": { "type": "string", "description": "Absolute path of the work directory all tools operate on." },
                "path_separator": { "type": "string", "description": "Native path separator on this host." },
                "shell": {
                    "type": "object",
                    "description": "The shell exec launches when a call names none.",
                    "properties": {
                        "bin": { "type": "string", "description": "Shell binary path." },
                        "type": { "type": "string", "enum": ["posix", "powershell", "cmd"], "description": "Syntax family the shell expects." },
                        "argv_prefix": { "type": "array", "items": { "type": "string" }, "description": "Arguments placed before the command string." }
                    },
                    "required": ["bin", "type", "argv_prefix"],
                    "additionalProperties": false
                }
            },
            "required": ["os", "platform", "arch", "cwd", "path_separator", "shell"],
            "additionalProperties": false
        });
        Some(json!({
            "type": "object",
            "properties": {
                "content": {"type": "string", "description": "This page of the operating brief. Read every page before acting."},
                "environment": environment,
                "next_offset": {"type": ["integer", "null"], "description": "Next UTF-8 byte offset, or null when the brief is complete."},
                "notice": {"type": "string", "description": "Continuation and source-file reading instructions."},
                "files": {
                    "type": "array",
                    "description": "All project instruction sources in reading order. Read files marked truncated in full with read.",
                    "items": {
                        "type": "object",
                        "properties": {"path": {"type": "string"}, "truncated": {"type": "boolean"}},
                        "required": ["path", "truncated"],
                        "additionalProperties": false
                    }
                }
            },
            "required": ["content", "environment", "files", "next_offset", "notice"],
            "additionalProperties": false
        }))
    }

    async fn call(&self, args: Value, config: &AppConfig, _session: &SessionState) -> ToolResult {
        let config = config.clone();
        super::blocking::run(move |_cancel| {
            let config = &config;
            let empty = serde_json::Map::new();
            let args = if args.is_null() {
                Some(&empty)
            } else {
                args.as_object()
            };
            let Some(args) = args else {
                return ToolResult::error("context expects an object; use {} for the first page");
            };
            if args.keys().any(|key| key != "offset" && key != "limit") {
                return ToolResult::error(
                    "context accepts only offset and limit; use {} for the first page",
                );
            }
            let parse = |name: &str, default: usize| -> Result<usize, String> {
                match args.get(name) {
                    None => Ok(default),
                    Some(value) => value
                        .as_u64()
                        .and_then(|value| usize::try_from(value).ok())
                        .ok_or_else(|| format!("{name} must be a nonnegative integer")),
                }
            };
            let offset = match parse("offset", 0) {
                Ok(value) => value,
                Err(error) => return ToolResult::error(error),
            };
            let limit = match parse("limit", 16_000) {
                Ok(0) => return ToolResult::error("limit must be greater than zero"),
                Ok(value) => value,
                Err(error) => return ToolResult::error(error),
            };
            let doc = load_project_doc(config);
            let content = build_instructions_with_doc(config, doc.as_ref());
            // The loader's byte cap can omit whole later files. List those too so
            // deeper, overriding instructions remain reachable through read.
            let files: Vec<Value> = if config.project_doc.max_bytes == Some(0) {
                Vec::new()
            } else {
                project_doc_paths(config)
                    .into_iter()
                    .map(|path| {
                        let truncated = doc
                            .as_ref()
                            .and_then(|doc| doc.entries.iter().find(|entry| entry.path == path))
                            .is_none_or(|entry| entry.truncated);
                        json!({"path": path.to_string_lossy(), "truncated": truncated})
                    })
                    .collect()
            };
            context_page(
                &content,
                json!(describe_environment(config)),
                files,
                offset,
                limit,
                approx_bytes_for_tokens(tool_output_token_budget(config)),
            )
        })
        .await
    }
}

fn context_page(
    content: &str,
    environment: Value,
    files: Vec<Value>,
    offset: usize,
    limit: usize,
    budget: usize,
) -> ToolResult {
    if offset > content.len() || !content.is_char_boundary(offset) {
        return ToolResult::error(
            "offset must be a UTF-8 boundary within the brief; restart with {} if the directory or saved state changed",
        );
    }
    let source_truncated = files.iter().any(|file| file["truncated"] == true);
    let mut notice = "Read every context page before acting. Use next_offset as offset; restart with {} after cd or saved-state changes.".to_string();
    if source_truncated {
        notice.push_str(" Files marked truncated are incomplete or omitted from this brief: read each in full with read(path, offset, limit), in the listed order, before acting.");
    }
    let mut structured = json!({
        "content": "", "environment": environment, "files": files,
        "next_offset": offset, "notice": notice,
    });
    // Check serialized JSON, not raw content length: escapes and metadata also
    // consume the connector-wide budget. UTF-8 boundaries never lose a byte.
    let mut low = 0;
    let mut high = limit.min(content.len() - offset);
    let mut best = None;
    while low <= high {
        let candidate = low + (high - low) / 2;
        let mut end = offset + candidate;
        while !content.is_char_boundary(end) {
            end -= 1;
        }
        structured["content"] = Value::String(content[offset..end].to_string());
        structured["next_offset"] = if end < content.len() {
            json!(end)
        } else {
            Value::Null
        };
        let text = serde_json::to_string(&structured).expect("context response is JSON");
        if text.len() <= budget {
            best = Some((end, text, structured.clone()));
            low = candidate + 1;
        } else if candidate == 0 {
            break;
        } else {
            high = candidate - 1;
        }
    }
    match best {
        Some((end, text, structured)) if end > offset || offset == content.len() => {
            ToolResult::text(text)
                .with_structured(structured)
                .with_truncation(end < content.len() || source_truncated)
        }
        _ => ToolResult::error(
            "Context metadata and the next character do not fit the requested limit or configured output budget. Increase limit or output.maxToolOutputTokens; no instructions were returned.",
        ),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::output_budget::enforce_tool_result_budget;

    #[test]
    fn pages_preserve_large_escaped_unicode_brief_and_metadata() {
        let original = "rule \"quoted\"\t😀\n".repeat(5_000);
        let environment = json!({"cwd": "/project", "exec": {"mode": "allowlist"}});
        let files = vec![json!({"path": "/project/AGENTS.md", "truncated": true})];
        let mut offset = 0;
        let mut recovered = String::new();
        loop {
            let mut result = context_page(
                &original,
                environment.clone(),
                files.clone(),
                offset,
                16_000,
                4_000,
            );
            assert!(!result.is_error, "{}", result.joined_text());
            let outcome = enforce_tool_result_budget(&mut result, 1_000);
            assert!(!outcome.structured_content_truncated);
            assert!(!outcome.text_truncated);
            let value = result.structured_content.unwrap();
            assert_eq!(value["environment"], environment);
            assert_eq!(value["files"], json!(files));
            assert!(
                value["notice"]
                    .as_str()
                    .unwrap()
                    .contains("read each in full")
            );
            recovered.push_str(value["content"].as_str().unwrap());
            let Some(next) = value["next_offset"].as_u64() else {
                break;
            };
            assert!(next as usize > offset);
            offset = next as usize;
        }
        assert_eq!(recovered, original);
    }

    #[tokio::test]
    async fn empty_call_pages_and_lists_instruction_files_beyond_loader_cap() {
        let dir = tempfile::tempdir().unwrap();
        std::fs::create_dir(dir.path().join(".git")).unwrap();
        std::fs::create_dir(dir.path().join("child")).unwrap();
        std::fs::write(dir.path().join("AGENTS.md"), "outer rule\n".repeat(5_000)).unwrap();
        let child_doc = dir.path().join("child/AGENTS.md");
        std::fs::write(&child_doc, "inner overriding rule").unwrap();
        let mut config = crate::config::default_config(dir.path().join("child"));
        config.memory.enabled = Some(false);
        config.skills.enabled = Some(false);
        let session = SessionState::new();
        let result = Context.call(json!({}), &config, &session).await;
        let omitted = Context.call(Value::Null, &config, &session).await;
        assert!(!result.is_error, "{}", result.joined_text());
        assert_eq!(result.structured_content, omitted.structured_content);
        let value = result.structured_content.unwrap();
        assert!(value["next_offset"].is_number());
        assert_eq!(
            value["files"][1]["path"],
            child_doc.to_string_lossy().as_ref()
        );
        assert_eq!(value["files"][1]["truncated"], true);
        let expected = build_instructions_with_doc(&config, load_project_doc(&config).as_ref());
        let mut recovered = value["content"].as_str().unwrap().to_string();
        let mut next = value["next_offset"].clone();
        while !next.is_null() {
            let result = Context
                .call(json!({"offset": next}), &config, &session)
                .await;
            assert!(!result.is_error, "{}", result.joined_text());
            let value = result.structured_content.unwrap();
            recovered.push_str(value["content"].as_str().unwrap());
            next = value["next_offset"].clone();
        }
        assert_eq!(recovered, expected);
    }

    #[test]
    fn invalid_offset_and_tiny_budget_have_actionable_errors() {
        for (offset, limit, budget) in [(1, 10, 4_000), (9, 10, 4_000), (0, 1, 4_000), (0, 10, 1)] {
            let result = context_page("😀", json!({}), vec![], offset, limit, budget);
            assert!(result.is_error);
        }
    }
}
