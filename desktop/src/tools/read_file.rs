use async_trait::async_trait;
use serde_json::{Value, json};

use crate::exec_sessions::SessionState;
use crate::output_budget::{FileBudget, FileWindow, file_budget, window_file_lines};
use crate::safe_path::resolve_safe_path;
use crate::tool::{Tool, arg_f64, arg_str};
use crate::types::{AppConfig, ToolResult};

pub struct ReadFile;

#[async_trait]
impl Tool for ReadFile {
    fn annotations(&self) -> Option<rmcp::model::ToolAnnotations> {
        Some(crate::tool::read_only_annotations())
    }

    fn name(&self) -> &'static str {
        "read"
    }

    fn description(&self) -> String {
        "Read numbered text lines. Use offset/limit to page; paths may be cwd-relative.".into()
    }

    fn input_schema(&self) -> Value {
        json!({
            "type": "object",
            "properties": {
                "path": { "type": "string", "description": "Absolute file path or path relative to the current working directory" },
                "offset": { "type": "number", "description": "Start reading from this line (0-based). Default: 0" },
                "limit": { "type": "number", "description": "Maximum number of lines to return. Capped by the server's own line and byte budget." }
            },
            "required": ["path"]
        })
    }

    fn output_schema(&self) -> Option<Value> {
        Some(json!({
            "type": "object",
            "properties": {
                "content": { "type": "string", "description": "File content with line numbers prefixed (e.g. '1\\tline text')" }
            }
        }))
    }

    async fn call(&self, args: Value, config: &AppConfig, _session: &SessionState) -> ToolResult {
        let config = config.clone();
        super::blocking::run(move |cancel| {
            let config = &config;
            let Some(path) = arg_str(&args, "path") else {
                return ToolResult::error("path must be a string");
            };

            let file_path = match resolve_safe_path(path, &config.work_dir, false) {
                Ok(p) => p,
                Err(e) => return ToolResult::error(e),
            };

            if !file_path.is_file() {
                return ToolResult::error(format!("File not found: {path}"));
            }

            let file = match std::fs::File::open(&file_path) {
                Ok(file) => file,
                Err(e) => return ToolResult::error(e.to_string()),
            };
            // `offset`/`limit` accept any JSON number: truncated toward zero, and a
            // negative value floors to zero, matching the TS `Math.trunc` / clamp.
            let offset = arg_f64(&args, "offset")
                .map(|f| f.trunc())
                .filter(|f| *f >= 0.0)
                .map(|f| f as usize)
                .unwrap_or(0);
            let limit =
                arg_f64(&args, "limit").map(|f| if f <= 0.0 { 0 } else { f.trunc() as usize });
            let window = match read_window(file, offset, limit, file_budget(config), &cancel) {
                Ok(window) => window,
                Err(error) => return ToolResult::error(error.to_string()),
            };
            let truncated = window.notice.is_some();

            let numbered = window
                .lines
                .iter()
                .enumerate()
                .map(|(i, line)| format!("{}\t{}", window.start + i + 1, line))
                .collect::<Vec<_>>()
                .join("\n");

            let body = match window.notice {
                Some(notice) => format!("{numbered}\n\n{notice}"),
                None => numbered,
            };
            ToolResult::text(body).with_truncation(truncated)
        })
        .await
    }
}

// Count the full file for the existing pagination receipt, but retain only the
// requested window. Even a huge single line uses bounded memory.
fn read_window(
    mut reader: impl std::io::Read,
    offset: usize,
    limit: Option<usize>,
    budget: FileBudget,
    cancel: &tokio_util::sync::CancellationToken,
) -> std::io::Result<FileWindow> {
    let limit = limit.unwrap_or(budget.max_lines).min(budget.max_lines);
    let mut buffer = [0_u8; 64 * 1024];
    let mut line = Vec::new();
    let mut selected = Vec::new();
    let mut selected_bytes = 0_usize;
    let mut line_number = 0_usize;
    loop {
        if cancel.is_cancelled() {
            return Err(std::io::Error::new(
                std::io::ErrorKind::Interrupted,
                "Filesystem operation cancelled",
            ));
        }
        let count = match reader.read(&mut buffer) {
            Ok(count) => count,
            Err(error) if error.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(error) => return Err(error),
        };
        for part in buffer[..count].split_inclusive(|byte| *byte == b'\n') {
            let newline = part.last() == Some(&b'\n');
            let content = if newline {
                &part[..part.len() - 1]
            } else {
                part
            };
            if line_number >= offset && selected.len() < limit && selected_bytes <= budget.max_bytes
            {
                let keep = content.len().min(
                    budget
                        .max_bytes
                        .saturating_add(4)
                        .saturating_sub(line.len()),
                );
                line.extend_from_slice(&content[..keep]);
            }
            if newline {
                if line_number >= offset
                    && selected.len() < limit
                    && selected_bytes <= budget.max_bytes
                {
                    let text = String::from_utf8_lossy(&line).into_owned();
                    selected_bytes = selected_bytes.saturating_add(text.len().saturating_add(1));
                    selected.push(text);
                }
                line.clear();
                line_number += 1;
            }
        }
        if count == 0 {
            break;
        }
    }
    // split('\n') includes an empty final line, including for an empty file.
    if line_number >= offset && selected.len() < limit && selected_bytes <= budget.max_bytes {
        let text = String::from_utf8_lossy(&line).into_owned();
        selected_bytes = selected_bytes.saturating_add(text.len().saturating_add(1));
        selected.push(text);
    }
    let total = line_number + 1;
    let refs: Vec<&str> = selected.iter().map(String::as_str).collect();
    let mut window = window_file_lines(&refs, 0, Some(limit), budget);
    window.start = offset.min(total);
    window.total = total;
    let end = window.start + window.lines.len();
    let cut_on_bytes = selected_bytes > budget.max_bytes;
    window.notice = if window.start == 0 && end == total && !cut_on_bytes {
        None
    } else {
        let reason = if cut_on_bytes {
            ", cut at the byte budget"
        } else {
            ""
        };
        let more = if end < total {
            format!(" — call again with offset={end} for the rest")
        } else {
            String::new()
        };
        Some(format!(
            "(showing lines {}-{} of {total}{reason}{more})",
            window.start + 1,
            end
        ))
    };
    Ok(window)
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio_util::sync::CancellationToken;

    #[test]
    fn streaming_windows_match_whole_file_windows() {
        for bytes in [
            b"".as_slice(),
            b"a\nb\n",
            b"\xff\nabc\ndef",
            "aé\n界\nlast".as_bytes(),
        ] {
            let text = String::from_utf8_lossy(bytes);
            let lines: Vec<_> = text.split('\n').collect();
            for offset in 0..6 {
                for limit in [None, Some(0), Some(1), Some(20)] {
                    for max_bytes in [0, 1, 3, 8, 100] {
                        let budget = FileBudget {
                            max_lines: 3,
                            max_bytes,
                        };
                        let actual =
                            read_window(bytes, offset, limit, budget, &CancellationToken::new())
                                .unwrap();
                        let expected = window_file_lines(&lines, offset, limit, budget);
                        assert_eq!(actual.lines, expected.lines);
                        assert_eq!(actual.notice, expected.notice);
                        assert_eq!(actual.start, expected.start);
                        assert_eq!(actual.total, expected.total);
                    }
                }
            }
        }
    }

    #[test]
    fn streaming_huge_line_and_cancellation() {
        let budget = FileBudget {
            max_lines: 10,
            max_bytes: 32,
        };
        let source = std::io::Read::take(std::io::repeat(b'x'), 8 * 1024 * 1024);
        let window = read_window(source, 0, None, budget, &CancellationToken::new()).unwrap();
        assert_eq!(window.lines, vec!["x".repeat(32)]);
        assert_eq!(window.total, 1);
        assert!(window.notice.unwrap().contains("byte budget"));
        let cancel = CancellationToken::new();
        cancel.cancel();
        assert_eq!(
            read_window(b"text".as_slice(), 0, None, budget, &cancel)
                .unwrap_err()
                .kind(),
            std::io::ErrorKind::Interrupted
        );
    }

    #[test]
    fn streaming_read_retries_interrupted_reads() {
        struct InterruptOnce<R> {
            reader: R,
            interrupted: bool,
        }
        impl<R: std::io::Read> std::io::Read for InterruptOnce<R> {
            fn read(&mut self, buffer: &mut [u8]) -> std::io::Result<usize> {
                if !self.interrupted {
                    self.interrupted = true;
                    return Err(std::io::ErrorKind::Interrupted.into());
                }
                self.reader.read(buffer)
            }
        }
        let source = InterruptOnce {
            reader: b"a\nb".as_slice(),
            interrupted: false,
        };
        let window = read_window(
            source,
            0,
            None,
            FileBudget {
                max_lines: 10,
                max_bytes: 32,
            },
            &CancellationToken::new(),
        )
        .unwrap();
        assert_eq!(window.lines, vec!["a", "b"]);
        assert_eq!(window.total, 2);
    }
}
