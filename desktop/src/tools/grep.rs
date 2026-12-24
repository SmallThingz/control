use std::collections::VecDeque;
use std::io::BufRead;

use async_trait::async_trait;
use regex::{Regex, RegexBuilder};
use serde_json::{Value, json};

use crate::exec_sessions::SessionState;
use crate::ignore_rules::{build_ignore, to_rel_posix};
use crate::output_budget::{
    approx_bytes_for_tokens, entry_budget, tool_output_token_budget, truncate_text,
};
use crate::safe_path::resolve_safe_path;
use crate::tool::{Tool, arg_bool, arg_str, arg_u64};
use crate::types::{AppConfig, ToolResult};

pub struct Grep;

const DEFAULT_MAX_RESULTS: usize = 500;
const MAX_CONTEXT_LINES: usize = 20;
const MAX_RENDERED_LINE_BYTES: usize = 4_096;
const OUTPUT_NOTICE_RESERVE_BYTES: usize = 256;

/// File extensions treated as binary and never searched.
const BINARY_EXTENSIONS: &[&str] = &[
    ".png", ".jpg", ".jpeg", ".gif", ".bmp", ".ico", ".svg", ".woff", ".woff2", ".ttf", ".eot",
    ".zip", ".tar", ".gz", ".br", ".7z", ".exe", ".dll", ".so", ".dylib", ".pdf", ".doc", ".docx",
    ".mp3", ".mp4", ".avi", ".mov", ".wasm", ".o", ".a", ".lib",
];

#[async_trait]
impl Tool for Grep {
    fn annotations(&self) -> Option<rmcp::model::ToolAnnotations> {
        Some(crate::tool::read_only_annotations())
    }

    fn name(&self) -> &'static str {
        "grep"
    }

    fn description(&self) -> String {
        "Search files by regex; return bounded path/line matches, respecting ignores.".into()
    }

    fn input_schema(&self) -> Value {
        json!({
            "type": "object",
            "properties": {
                "pattern": { "type": "string", "description": "Regex pattern to search for" },
                "path": { "type": "string", "description": "Absolute or relative directory to search. Default: current working directory" },
                "include": { "type": "string", "description": "Only search files matching this glob (e.g. *.ts)" },
                "context": { "type": "number", "minimum": 0, "description": format!("Number of context lines before and after each match. Capped at {MAX_CONTEXT_LINES}.") },
                "ignoreCase": { "type": "boolean", "description": "Case-insensitive search. Default: false" },
                "maxResults": { "type": "number", "minimum": 1, "description": format!("Max number of matching lines to return. Defaults to {DEFAULT_MAX_RESULTS} and cannot exceed the configured output.maxEntries limit.") },
                "filesOnly": { "type": "boolean", "description": "Only return file paths that contain matches, not the matching lines" }
            },
            "required": ["pattern"]
        })
    }

    fn output_schema(&self) -> Option<Value> {
        Some(json!({
            "type": "object",
            "properties": {
                "content": { "type": "string", "description": "Grep results as 'file:line:match' lines with optional context, or file paths if filesOnly is true" }
            }
        }))
    }

    async fn call(&self, args: Value, config: &AppConfig, _session: &SessionState) -> ToolResult {
        let config = config.clone();
        super::blocking::run(move |cancel| {
            let config = &config;
            // An empty `path` is falsy in the TS and falls back to the work dir.
            let search_path = match arg_str(&args, "path").filter(|p| !p.is_empty()) {
                Some(p) => match resolve_safe_path(p, &config.work_dir, false) {
                    Ok(p) => p,
                    Err(e) => return ToolResult::error(e),
                },
                None => config.work_dir.clone(),
            };

            let requested_context = arg_u64(&args, "context")
                .map(|value| usize::try_from(value).unwrap_or(usize::MAX))
                .unwrap_or(0);
            let context_lines = requested_context.min(MAX_CONTEXT_LINES);
            let context_clamped = requested_context > context_lines;
            let include_pattern = arg_str(&args, "include");
            let ignore_case = arg_bool(&args, "ignoreCase");
            let requested_max_results = arg_u64(&args, "maxResults");
            if requested_max_results == Some(0) {
                return ToolResult::error("maxResults must be positive");
            }
            let configured_max_results = entry_budget(config);
            let requested_max_results = requested_max_results
                .map(|value| usize::try_from(value).unwrap_or(usize::MAX))
                .unwrap_or(DEFAULT_MAX_RESULTS);
            let max_results = if configured_max_results == 0 {
                requested_max_results
            } else {
                requested_max_results.min(configured_max_results)
            };
            let max_results_clamped = requested_max_results > max_results;
            let files_only = arg_bool(&args, "filesOnly");

            let pattern = arg_str(&args, "pattern").unwrap_or("");
            let regex: Regex = match RegexBuilder::new(pattern)
                .case_insensitive(ignore_case)
                .build()
            {
                Ok(r) => r,
                Err(_) => return ToolResult::error(format!("Invalid regex: {pattern}")),
            };

            // include of the form "*.ext" is honoured as an extension filter, as in
            // the TS collectFiles.
            let ext_match: Option<String> = include_pattern
                .filter(|g| g.starts_with("*."))
                .map(|g| g[1..].to_string());

            let matcher = build_ignore(config);
            let files = walkdir::WalkDir::new(&search_path)
                .into_iter()
                .filter_entry(|entry| {
                    !entry.file_type().is_dir()
                        || !matcher.should_prune(&entry.file_name().to_string_lossy(), entry.path())
                });

            let output_tokens = tool_output_token_budget(config);
            let output_bytes = approx_bytes_for_tokens(output_tokens);
            let mut results =
                OutputCollector::new(output_bytes.saturating_sub(OUTPUT_NOTICE_RESERVE_BYTES));
            let mut match_count = 0usize;
            let mut match_limit_reached = false;
            let mut output_limit_reached = false;
            let mut line_content_truncated = false;

            'files: for entry in files.filter_map(Result::ok) {
                if cancel.is_cancelled() {
                    return ToolResult::error("Filesystem operation cancelled");
                }
                let file_path = entry.path();
                if !file_path.is_file() || matcher.is_ignored(file_path, false) {
                    continue;
                }
                let name = entry.file_name().to_string_lossy();
                let ext = name.rfind('.').map(|index| &name[index..]).unwrap_or("");
                if BINARY_EXTENSIONS.contains(&ext)
                    || ext_match.as_deref().is_some_and(|expected| ext != expected)
                {
                    continue;
                }
                let file = match std::fs::File::open(file_path) {
                    Ok(file) => file,
                    Err(_) => continue,
                };
                let mut reader = std::io::BufReader::new(file);
                let rel_path = to_rel_posix(file_path, &config.work_dir)
                    .unwrap_or_else(|| file_path.to_string_lossy().replace('\\', "/"));
                // Keep only rendered preceding context, not the whole file or
                // every match index. Stop reading as soon as the result is full.
                let mut before: VecDeque<(usize, String, bool)> = VecDeque::new();
                let mut last_emitted: Option<usize> = None;
                let mut after_until: Option<usize> = None;
                let mut bytes = Vec::new();
                let mut terminated = true;
                let mut index = 0usize;
                loop {
                    if cancel.is_cancelled() {
                        return ToolResult::error("Filesystem operation cancelled");
                    }
                    bytes.clear();
                    let size = match reader.read_until(b'\n', &mut bytes) {
                        Ok(size) => size,
                        Err(_) => break,
                    };
                    if size == 0 && !terminated {
                        break;
                    }
                    terminated = bytes.last() == Some(&b'\n');
                    if terminated {
                        bytes.pop();
                    }
                    let line = String::from_utf8_lossy(&bytes);
                    let matched = regex.find(&line);
                    let mut accepted = false;
                    if matched.is_some() && !match_limit_reached {
                        match_count += 1;
                        if match_count > max_results {
                            match_limit_reached = true;
                        } else {
                            accepted = true;
                        }
                    }
                    if files_only && accepted {
                        if !results.push_line(&rel_path) {
                            output_limit_reached = true;
                            break 'files;
                        }
                        break;
                    }
                    if !files_only && accepted {
                        for (previous, rendered, truncated) in before.drain(..) {
                            if last_emitted.is_some_and(|last| previous <= last) {
                                continue;
                            }
                            if last_emitted.is_some_and(|last| previous > last + 1)
                                && !results.push_line("--")
                            {
                                output_limit_reached = true;
                                break 'files;
                            }
                            line_content_truncated |= truncated;
                            if !results.push_line(&rendered) {
                                output_limit_reached = true;
                                break 'files;
                            }
                            last_emitted = Some(previous);
                        }
                        after_until = Some(index.saturating_add(context_lines));
                    }
                    if !files_only && after_until.is_some_and(|end| index <= end) {
                        if context_lines > 0
                            && last_emitted.is_some_and(|last| index > last + 1)
                            && !results.push_line("--")
                        {
                            output_limit_reached = true;
                            break 'files;
                        }
                        let (rendered, truncated) = render_result_line(
                            &rel_path,
                            index + 1,
                            if matched.is_some() { ":" } else { "-" },
                            &line,
                            matched,
                            results.remaining_line_bytes().min(MAX_RENDERED_LINE_BYTES),
                        );
                        line_content_truncated |= truncated;
                        if !results.push_line(&rendered) {
                            output_limit_reached = true;
                            break 'files;
                        }
                        last_emitted = Some(index);
                    } else if !files_only && context_lines > 0 {
                        let (rendered, truncated) = render_result_line(
                            &rel_path,
                            index + 1,
                            "-",
                            &line,
                            None,
                            MAX_RENDERED_LINE_BYTES,
                        );
                        if before.len() == context_lines {
                            before.pop_front();
                        }
                        before.push_back((index, rendered, truncated));
                    }
                    if match_limit_reached && after_until.is_none_or(|end| index >= end) {
                        break 'files;
                    }
                    if size == 0 || !terminated {
                        break;
                    }
                    index += 1;
                }
            }

            if results.is_empty() && match_count == 0 {
                return ToolResult::text("No matches found.");
            }

            let mut reasons = Vec::new();
            if match_limit_reached {
                reasons.push(format!("stopped at {max_results} matches"));
            }
            if output_limit_reached {
                reasons.push(format!(
                    "stopped at the configured {output_tokens}-token model-output limit"
                ));
            }
            if context_clamped {
                reasons.push(format!("context capped at {MAX_CONTEXT_LINES} lines"));
            }
            if line_content_truncated {
                reasons.push("long result lines were elided".to_string());
            }
            if match_limit_reached && max_results_clamped {
                reasons.push(format!("maxResults capped at {max_results}"));
            }

            let mut output = results.finish();
            if !reasons.is_empty() {
                if !output.is_empty() {
                    output.push_str("\n\n");
                }
                output.push_str(&format!("(truncated: {})", reasons.join("; ")));
            }
            let bounded = truncate_text(&output, output_tokens);
            ToolResult::text(bounded.text)
                .with_truncation(!reasons.is_empty() || results.truncated || bounded.truncated)
        })
        .await
    }
}

struct OutputCollector {
    text: String,
    max_bytes: usize,
    truncated: bool,
}

impl OutputCollector {
    fn new(max_bytes: usize) -> Self {
        Self {
            text: String::new(),
            max_bytes,
            truncated: false,
        }
    }

    fn push_line(&mut self, line: &str) -> bool {
        let separator = usize::from(!self.text.is_empty());
        if self
            .text
            .len()
            .saturating_add(separator)
            .saturating_add(line.len())
            > self.max_bytes
        {
            self.truncated = true;
            return false;
        }
        if separator > 0 {
            self.text.push('\n');
        }
        self.text.push_str(line);
        true
    }

    fn remaining_line_bytes(&self) -> usize {
        let separator = usize::from(!self.text.is_empty());
        self.max_bytes
            .saturating_sub(self.text.len().saturating_add(separator))
    }

    fn is_empty(&self) -> bool {
        self.text.is_empty()
    }

    fn finish(&self) -> String {
        self.text.clone()
    }
}

fn render_result_line(
    path: &str,
    line_number: usize,
    marker: &str,
    line: &str,
    matched_range: Option<regex::Match<'_>>,
    max_bytes: usize,
) -> (String, bool) {
    let prefix = format!("{path}:{line_number}{marker}");
    if prefix.len() >= max_bytes {
        return bounded_line(&prefix, None, max_bytes);
    }
    let available = max_bytes.saturating_sub(prefix.len());
    let snippet = bounded_line(
        line,
        matched_range.map(|matched| (matched.start(), matched.end())),
        available,
    );
    (format!("{prefix}{}", snippet.0), snippet.1)
}

fn bounded_line(line: &str, focus: Option<(usize, usize)>, max_bytes: usize) -> (String, bool) {
    if line.len() <= max_bytes {
        return (line.to_string(), false);
    }
    if max_bytes <= 8 {
        return (
            line[..floor_char_boundary(line, max_bytes)].to_string(),
            true,
        );
    }

    let content_bytes = max_bytes - 8;
    let (focus_start, focus_end) = focus.unwrap_or((0, 0));
    let focus_len = focus_end.saturating_sub(focus_start);
    let (mut start, mut end) = if focus_len >= content_bytes {
        (
            focus_start,
            focus_start.saturating_add(content_bytes).min(line.len()),
        )
    } else {
        let surrounding = content_bytes - focus_len;
        let before = surrounding / 2;
        let mut start = focus_start.saturating_sub(before);
        let mut end = focus_end.saturating_add(surrounding - (focus_start - start));
        if end > line.len() {
            let shift = end - line.len();
            start = start.saturating_sub(shift);
            end = line.len();
        }
        (start, end)
    };

    start = floor_char_boundary(line, start);
    end = floor_char_boundary(line, end.max(start));
    let mut snippet = String::with_capacity(max_bytes);
    if start > 0 {
        snippet.push_str("... ");
    }
    snippet.push_str(&line[start..end]);
    if end < line.len() {
        snippet.push_str(" ...");
    }
    (snippet, true)
}

fn floor_char_boundary(text: &str, index: usize) -> usize {
    if index >= text.len() {
        return text.len();
    }
    let mut index = index;
    while index > 0 && !text.is_char_boundary(index) {
        index -= 1;
    }
    index
}
