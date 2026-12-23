use std::cell::RefCell;
use std::collections::BTreeMap;
use std::fmt;
use std::io::IsTerminal;
use std::path::{Path, PathBuf};
use std::sync::Arc;

use chrono::{DateTime, Local, TimeZone};
use serde_json::Value;
use tracing::field::{Field, Visit};
use tracing::{Event, Level, Metadata, Subscriber};
use tracing_subscriber::filter::{FilterExt, filter_fn};
use tracing_subscriber::fmt::{FmtContext, FormatEvent, FormatFields, format::Writer};
use tracing_subscriber::layer::SubscriberExt;
use tracing_subscriber::registry::LookupSpan;
use tracing_subscriber::util::SubscriberInitExt;
use tracing_subscriber::{EnvFilter, Layer};

use crate::redaction::SecretRedactor;

// Scope follows the request future, never the worker thread: concurrent chats
// and requests resumed on another executor thread keep their own attribution.
tokio::task_local! {
    pub(crate) static ACTIVITY: Activity;
}

pub(crate) struct Activity {
    path: String,
    directory: RefCell<String>,
    path_base: RefCell<PathBuf>,
    conversation: String,
    redactor: Arc<SecretRedactor>,
}

impl Activity {
    pub(crate) fn new(
        tool: &str,
        args: &Value,
        directory: &Path,
        conversation: Option<&str>,
        redactor: &Arc<SecretRedactor>,
    ) -> Self {
        // Never render arbitrary commands, browser form values, URLs, or MCP
        // arguments. Only native file tools have a known path contract.
        let path = match tool {
            "read" | "write" | "image" | "import" | "export" | "cd" => args.get("path"),
            _ => None,
        }
        .and_then(Value::as_str)
        .filter(|path| !path.contains("://"))
        .unwrap_or("");
        Self {
            path: redactor.redact_text(path),
            path_base: RefCell::new(PathBuf::from(
                redactor.redact_text(&directory.to_string_lossy()),
            )),
            directory: RefCell::new(
                redactor.redact_text_preview(
                    &directory
                        .file_name()
                        .unwrap_or(directory.as_os_str())
                        .to_string_lossy(),
                    80,
                ),
            ),
            conversation: conversation.unwrap_or("").chars().take(12).collect(),
            redactor: redactor.clone(),
        }
    }
    fn set_directory(&self, directory: &Path) {
        *self.path_base.borrow_mut() =
            PathBuf::from(self.redactor.redact_text(&directory.to_string_lossy()));
        *self.directory.borrow_mut() = self.redactor.redact_text_preview(
            &directory
                .file_name()
                .unwrap_or(directory.as_os_str())
                .to_string_lossy(),
            80,
        );
    }
}

// Display only: never canonicalize or collapse `..`, which could cross a
// symlink. Keep an absolute/home marker for paths outside the working folder.
fn compact_path(path: &str, directory: &Path, home: Option<&Path>) -> String {
    let original = Path::new(path);
    let display = if original.is_absolute() {
        if let Ok(relative) = original.strip_prefix(directory) {
            if relative.as_os_str().is_empty() {
                ".".into()
            } else {
                relative.to_string_lossy().into_owned()
            }
        } else if let Some(relative) = home.and_then(|home| original.strip_prefix(home).ok()) {
            if relative.as_os_str().is_empty() {
                "~".into()
            } else {
                format!("~/{}", relative.display())
            }
        } else {
            path.to_owned()
        }
    } else {
        path.to_owned()
    };
    const WIDTH: usize = 80;
    if display.chars().count() <= WIDTH {
        return display;
    }
    let marker = if display.starts_with("~/") {
        "~/.../".to_owned()
    } else if original.is_absolute() && !original.starts_with(directory) {
        let root: PathBuf = original
            .components()
            .take_while(|part| {
                matches!(
                    part,
                    std::path::Component::Prefix(_) | std::path::Component::RootDir
                )
            })
            .collect();
        // UNC server/share prefixes can themselves exceed the display budget.
        // Preserve their opening marker but leave room for the filename tail.
        let root: String = root.to_string_lossy().chars().take(24).collect();
        format!("{root}.../")
    } else {
        ".../".to_owned()
    };
    let tail: String = display
        .chars()
        .rev()
        .take(WIDTH - marker.chars().count())
        .collect();
    let tail: String = tail.chars().rev().collect();
    // Prefer complete trailing components when a directory separator fits.
    let tail = tail
        .find(std::path::MAIN_SEPARATOR)
        .filter(|index| *index + 1 < tail.len())
        .map_or(tail.as_str(), |index| &tail[index + 1..]);
    format!("{marker}{tail}")
}

// Called after the tool has already resolved its directory. No second path
// lookup and no effect when a tool is invoked outside a logged MCP request.
pub(crate) fn record_directory(directory: &Path) {
    let _ = ACTIVITY.try_with(|activity| activity.set_directory(directory));
}

pub(crate) fn current_directory() -> Option<PathBuf> {
    ACTIVITY
        .try_with(|activity| activity.path_base.borrow().clone())
        .ok()
}

#[derive(Default)]
struct Fields(BTreeMap<String, String>);

impl Visit for Fields {
    fn record_debug(&mut self, field: &Field, value: &dyn fmt::Debug) {
        self.0.insert(field.name().into(), format!("{value:?}"));
    }
    fn record_str(&mut self, field: &Field, value: &str) {
        self.0.insert(field.name().into(), value.into());
    }
    fn record_u64(&mut self, field: &Field, value: u64) {
        self.0.insert(field.name().into(), value.to_string());
    }
    fn record_bool(&mut self, field: &Field, value: bool) {
        self.0.insert(field.name().into(), value.to_string());
    }
}

impl Fields {
    fn get(&self, name: &str) -> &str {
        self.0.get(name).map(String::as_str).unwrap_or("")
    }
}

// Keep each event one terminal line, including hostile filenames and upstream
// names. Escape terminal controls, line separators, and bidi overrides.
fn single_line(value: &str, max_chars: usize) -> String {
    let mut result = String::new();
    for (index, ch) in value.chars().enumerate() {
        if index == max_chars {
            result.push('…');
            break;
        }
        if ch.is_control() || matches!(ch, '\u{2028}'..='\u{202e}' | '\u{2066}'..='\u{2069}') {
            result.extend(ch.escape_default());
        } else {
            result.push(ch);
        }
    }
    result
}

fn clock_text<T: TimeZone>(time: DateTime<T>) -> String
where
    T::Offset: fmt::Display,
{
    time.format("%H:%M:%S").to_string()
}

/// Startup/subcommand errors also use the timestamp indicator, on stderr.
/// This path is synchronous so errors survive process::exit and logger shutdown.
pub fn print_error(message: impl fmt::Display) {
    let time = clock_text(Local::now());
    if std::io::stderr().is_terminal() {
        eprintln!("\x1b[31m{time}\x1b[0m {message}");
    } else {
        eprintln!("{time} {message}");
    }
}

struct Compact;

fn duration_text(value: &str) -> String {
    let Ok(ms) = value.parse::<u64>() else {
        return "    -".into();
    };
    if ms < 1_000 {
        format!("{ms:>3}ms")
    } else if ms < 10_000 {
        format!("{}.{:02}s", ms / 1_000, ms % 1_000 / 10)
    } else if ms < 60_000 {
        format!("{:>2}.{}s", ms / 1_000, ms % 1_000 / 100)
    } else if ms < 600_000 {
        format!("{}.{:02}m", ms / 60_000, ms % 60_000 / 600)
    } else if ms < 3_600_000 {
        format!("{:>2}.{}m", ms / 60_000, ms % 60_000 / 6_000)
    } else {
        format!("{}.{:02}h", ms / 3_600_000, ms % 3_600_000 / 36_000)
    }
}

fn colors_enabled(
    terminal: bool,
    no_color: Option<&str>,
    force: Option<&str>,
    term: Option<&str>,
) -> bool {
    if no_color.is_some_and(|value| !value.is_empty()) {
        false
    } else if let Some(force) = force.filter(|value| !value.is_empty()) {
        force != "0"
    } else {
        terminal && term != Some("dumb")
    }
}

fn colored(writer: &mut Writer<'_>, color: u8, value: impl fmt::Display) -> fmt::Result {
    if writer.has_ansi_escapes() {
        write!(writer, "\x1b[{color}m{value}\x1b[0m")
    } else {
        write!(writer, "{value}")
    }
}

impl<S, N> FormatEvent<S, N> for Compact
where
    S: Subscriber + for<'a> LookupSpan<'a>,
    N: for<'a> FormatFields<'a> + 'static,
{
    fn format_event(
        &self,
        _context: &FmtContext<'_, S, N>,
        mut writer: Writer<'_>,
        event: &Event<'_>,
    ) -> fmt::Result {
        let mut fields = Fields::default();
        event.record(&mut fields);
        let time = clock_text(Local::now());
        let tool_event = matches!(
            event.metadata().target(),
            "remote_control::tool" | "remote_control::tool_payload"
        );
        if tool_event {
            colored(
                &mut writer,
                if fields.get("status") == "error" {
                    31
                } else {
                    90
                },
                &time,
            )?;
            write!(writer, " ")?;
            colored(
                &mut writer,
                36,
                format_args!("#{}", single_line(fields.get("call_id"), 24)),
            )?;
            ACTIVITY
                .try_with(|activity| -> fmt::Result {
                    if !activity.conversation.is_empty() {
                        write!(writer, " ")?;
                        colored(&mut writer, 35, single_line(&activity.conversation, 12))?;
                    }
                    Ok(())
                })
                .unwrap_or(Ok(()))?;
            write!(writer, " ")?;
            colored(
                &mut writer,
                if fields.get("status") == "error" {
                    31
                } else {
                    90
                },
                duration_text(fields.get("duration_ms")),
            )?;
            ACTIVITY
                .try_with(|activity| -> fmt::Result {
                    let directory = activity.directory.borrow();
                    if !directory.is_empty() {
                        write!(writer, " ")?;
                        colored(&mut writer, 34, single_line(&directory, 80))?;
                    }
                    Ok(())
                })
                .unwrap_or(Ok(()))?;
            write!(writer, " ")?;
            colored(&mut writer, 37, single_line(fields.get("tool"), 80))?;
            ACTIVITY
                .try_with(|activity| -> fmt::Result {
                    if !activity.path.is_empty() {
                        let home = crate::util::home_dir().map(|home| {
                            PathBuf::from(activity.redactor.redact_text(&home.to_string_lossy()))
                        });
                        let path = compact_path(
                            &activity.path,
                            &activity.path_base.borrow(),
                            home.as_deref(),
                        );
                        write!(writer, " {}", single_line(&path, 160))?;
                    }
                    Ok(())
                })
                .unwrap_or(Ok(()))?;
            let mcp = fields.get("mcp_server");
            if !mcp.is_empty() && mcp != "-" {
                write!(writer, " mcp={}", single_line(mcp, 80))?;
                let tool = fields.get("mcp_tool");
                if !tool.is_empty() && tool != "-" {
                    write!(writer, "/{}", single_line(tool, 80))?;
                }
            }
            // Explicitly enabled payload diagnostics remain available, already
            // redacted and bounded by ToolCallLogger. Avoid printing their many
            // internal byte counters unless a preview was truncated/failed.
            if !fields.get("category").is_empty() {
                write!(writer, " {}", single_line(fields.get("category"), 80))?;
            }
            for name in ["request", "response", "argument_summary", "output_summary"] {
                let value = fields.get(name);
                if !value.is_empty() {
                    write!(writer, " {name}:{}", single_line(value, 16384))?;
                }
            }
            for name in [
                "request_truncated",
                "response_truncated",
                "request_serialization_failed",
                "response_serialization_failed",
            ] {
                if fields.get(name) == "true" {
                    write!(writer, " {name}")?;
                }
            }
        } else {
            colored(
                &mut writer,
                if *event.metadata().level() == Level::ERROR {
                    31
                } else {
                    90
                },
                &time,
            )?;
            write!(writer, " {}", single_line(fields.get("message"), 2048))?;
            for (name, value) in &fields.0 {
                if name != "message" && name != "duration_ms" {
                    write!(writer, " {name}:{}", single_line(value, 2048))?;
                }
            }
        }
        let duration = fields.get("duration_ms");
        if !tool_event && !duration.is_empty() {
            write!(writer, " ")?;
            colored(
                &mut writer,
                if *event.metadata().level() == Level::ERROR {
                    31
                } else {
                    90
                },
                duration_text(duration),
            )?;
        }
        writeln!(writer)
    }
}

pub fn default_filter(verbosity: u8) -> &'static str {
    match verbosity {
        0 => "info",
        1 => "remote_control=debug,rmcp=warn",
        _ => "remote_control=trace,rmcp=warn",
    }
}

const LOG_QUEUE_CAPACITY: usize = 256;
const MAX_LOG_RECORD_BYTES: usize = 16 * 1024;

#[derive(Default)]
struct LogState {
    dropped: std::sync::atomic::AtomicUsize,
    stopping: std::sync::atomic::AtomicBool,
}

struct QueuedLogs {
    sender: std::sync::mpsc::SyncSender<Vec<u8>>,
    state: Arc<LogState>,
}

struct LogLine<'a> {
    sink: &'a QueuedLogs,
    bytes: Vec<u8>,
    oversized: bool,
}

impl<'a> tracing_subscriber::fmt::MakeWriter<'a> for QueuedLogs {
    type Writer = LogLine<'a>;

    fn make_writer(&'a self) -> Self::Writer {
        LogLine {
            sink: self,
            bytes: Vec::new(),
            oversized: false,
        }
    }
}

impl std::io::Write for LogLine<'_> {
    fn write(&mut self, bytes: &[u8]) -> std::io::Result<usize> {
        if !self.oversized {
            if bytes.len() > MAX_LOG_RECORD_BYTES.saturating_sub(self.bytes.len()) {
                // Drop the entire record rather than splitting UTF-8 or ANSI.
                self.oversized = true;
                self.bytes.clear();
            } else {
                self.bytes.extend_from_slice(bytes);
            }
        }
        Ok(bytes.len())
    }

    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}

impl Drop for LogLine<'_> {
    fn drop(&mut self) {
        use std::sync::atomic::Ordering;
        if self.sink.state.stopping.load(Ordering::Acquire) {
            return;
        }
        if self.oversized
            || self
                .sink
                .sender
                .try_send(std::mem::take(&mut self.bytes))
                .is_err()
        {
            self.sink.state.dropped.fetch_add(1, Ordering::Relaxed);
        }
    }
}

/// Keeps queued logs alive until shutdown. Finalization has a fixed deadline,
/// even if the terminal or a pipe consumer stops reading.
pub struct LogGuard {
    sender: std::sync::mpsc::SyncSender<Vec<u8>>,
    state: Arc<LogState>,
    done: std::sync::mpsc::Receiver<()>,
    error_guard: Option<Box<LogGuard>>,
}

impl LogGuard {
    pub async fn shutdown(self) {
        let _ = tokio::task::spawn_blocking(move || drop(self)).await;
    }
}

impl Drop for LogGuard {
    fn drop(&mut self) {
        self.state
            .stopping
            .store(true, std::sync::atomic::Ordering::Release);
        // Error output has a separate queue so a stalled terminal cannot block it.
        drop(self.error_guard.take());
        // A full queue already wakes the worker. Empty bytes wake an idle one.
        let _ = self.sender.try_send(Vec::new());
        let _ = self
            .done
            .recv_timeout(std::time::Duration::from_millis(250));
    }
}

fn queued_logs(
    output: impl std::io::Write + Send + 'static,
    capacity: usize,
) -> std::io::Result<(QueuedLogs, LogGuard)> {
    queued_logs_with_format(output, capacity, false)
}

fn queued_logs_with_format(
    mut output: impl std::io::Write + Send + 'static,
    capacity: usize,
    structured: bool,
) -> std::io::Result<(QueuedLogs, LogGuard)> {
    use std::sync::atomic::Ordering;
    let (sender, receiver) = std::sync::mpsc::sync_channel::<Vec<u8>>(capacity);
    let (done_sender, done) = std::sync::mpsc::sync_channel(1);
    let state = Arc::new(LogState::default());
    let worker_state = state.clone();
    std::thread::Builder::new()
        .name("log-output".into())
        .spawn(move || {
            let report_drops = |output: &mut dyn std::io::Write| {
                let count = worker_state.dropped.swap(0, Ordering::Relaxed);
                if count != 0 {
                    let line = if structured {
                        serde_json::json!({"timestamp": chrono::Utc::now().to_rfc3339(), "level": "WARN", "category": "log_records_dropped", "count": count}).to_string() + "\n"
                    } else {
                        format!("{} warn {count} log records dropped (output busy or oversized)\n", clock_text(Local::now()))
                    };
                    if output.write_all(line.as_bytes()).is_err() {
                        worker_state.dropped.fetch_add(count, Ordering::Relaxed);
                    }
                }
            };
            let write_record = |output: &mut dyn std::io::Write, bytes: &[u8]| {
                report_drops(output);
                if !bytes.is_empty() && output.write_all(bytes).is_err() {
                    worker_state.dropped.fetch_add(1, Ordering::Relaxed);
                }
            };
            while let Ok(bytes) = receiver.recv() {
                write_record(&mut output, &bytes);
                if worker_state.stopping.load(Ordering::Acquire) {
                    while let Ok(bytes) = receiver.try_recv() {
                        write_record(&mut output, &bytes);
                    }
                    break;
                }
            }
            report_drops(&mut output);
            let _ = output.flush();
            let _ = done_sender.send(());
        })?;
    Ok((
        QueuedLogs {
            sender: sender.clone(),
            state: state.clone(),
        },
        LogGuard {
            sender,
            state,
            done,
            error_guard: None,
        },
    ))
}

#[cfg(test)]
mod queued_log_tests {
    use super::*;
    use std::io::Write;
    use std::sync::{
        Mutex,
        atomic::{AtomicBool, Ordering},
        mpsc,
    };
    use std::time::Duration;
    use tracing_subscriber::fmt::MakeWriter;

    struct GatedOutput {
        entered: Option<mpsc::SyncSender<()>>,
        release: mpsc::Receiver<()>,
        flushed: mpsc::SyncSender<()>,
        bytes: Arc<Mutex<Vec<u8>>>,
    }

    impl Write for GatedOutput {
        fn write(&mut self, bytes: &[u8]) -> std::io::Result<usize> {
            if let Some(entered) = self.entered.take() {
                let _ = entered.send(());
                self.release
                    .recv_timeout(Duration::from_secs(5))
                    .map_err(std::io::Error::other)?;
            }
            self.bytes.lock().unwrap().extend_from_slice(bytes);
            Ok(bytes.len())
        }

        fn flush(&mut self) -> std::io::Result<()> {
            let _ = self.flushed.try_send(());
            Ok(())
        }
    }

    #[tokio::test(flavor = "current_thread")]
    async fn normal_shutdown_flushes_all_accepted_records() {
        let bytes = Arc::new(Mutex::new(Vec::new()));
        let (_release, release_rx) = mpsc::sync_channel(1);
        let (flushed_tx, _flushed) = mpsc::sync_channel(1);
        let (sink, guard) = queued_logs(
            GatedOutput {
                entered: None,
                release: release_rx,
                flushed: flushed_tx,
                bytes: bytes.clone(),
            },
            8,
        )
        .unwrap();
        sink.make_writer().write_all(b"first\n").unwrap();
        sink.make_writer().write_all(b"second\n").unwrap();
        guard.shutdown().await;
        assert_eq!(&*bytes.lock().unwrap(), b"first\nsecond\n");
    }

    #[tokio::test(flavor = "current_thread")]
    async fn error_queue_overflow_is_reported_as_json_and_shutdown_stays_bounded() {
        let bytes = Arc::new(Mutex::new(Vec::new()));
        let (entered_tx, entered) = mpsc::sync_channel(1);
        let (release, release_rx) = mpsc::sync_channel(1);
        let (flushed_tx, flushed) = mpsc::sync_channel(1);
        let (sink, guard) = queued_logs_with_format(
            GatedOutput {
                entered: Some(entered_tx),
                release: release_rx,
                flushed: flushed_tx,
                bytes: bytes.clone(),
            },
            1,
            true,
        )
        .unwrap();
        sink.make_writer()
            .write_all(b"{\"category\":\"first\"}\n")
            .unwrap();
        tokio::task::spawn_blocking(move || entered.recv_timeout(Duration::from_secs(2)))
            .await
            .unwrap()
            .unwrap();
        sink.make_writer()
            .write_all(b"{\"category\":\"second\"}\n")
            .unwrap();
        sink.make_writer()
            .write_all(b"{\"category\":\"overflow\"}\n")
            .unwrap();
        let started = std::time::Instant::now();
        guard.shutdown().await;
        assert!(started.elapsed() < Duration::from_secs(1));
        release.send(()).unwrap();
        tokio::task::spawn_blocking(move || flushed.recv_timeout(Duration::from_secs(2)))
            .await
            .unwrap()
            .unwrap();
        let text = String::from_utf8(bytes.lock().unwrap().clone()).unwrap();
        let records: Vec<Value> = text
            .lines()
            .map(|line| serde_json::from_str(line).unwrap())
            .collect();
        assert_eq!(records.len(), 3);
        assert_eq!(records[0]["category"], "first");
        assert_eq!(records[1]["category"], "log_records_dropped");
        assert_eq!(records[1]["count"], 1);
        assert_eq!(records[2]["category"], "second");
    }

    #[tokio::test(flavor = "current_thread")]
    async fn stalled_log_sink_keeps_reactor_live_and_recovers_ordered_records() {
        let bytes = Arc::new(Mutex::new(Vec::new()));
        let (entered_tx, entered) = mpsc::sync_channel(1);
        let (release, release_rx) = mpsc::sync_channel(1);
        let (flushed_tx, flushed) = mpsc::sync_channel(1);
        let (sink, guard) = queued_logs(
            GatedOutput {
                entered: Some(entered_tx),
                release: release_rx,
                flushed: flushed_tx,
                bytes: bytes.clone(),
            },
            1,
        )
        .unwrap();
        sink.make_writer()
            .write_all(b"\x1b[32mfirst\x1b[0m\n")
            .unwrap();
        tokio::task::spawn_blocking(move || entered.recv_timeout(Duration::from_secs(2)))
            .await
            .unwrap()
            .unwrap();
        sink.make_writer().write_all(b"second\n").unwrap();
        sink.make_writer().write_all(b"discarded\n").unwrap();
        sink.make_writer()
            .write_all(&vec![b'x'; MAX_LOG_RECORD_BYTES + 1])
            .unwrap();
        assert_eq!(sink.state.dropped.load(Ordering::Relaxed), 2);

        let heartbeat = AtomicBool::new(false);
        tokio::join!(
            async {
                guard.shutdown().await;
                assert!(
                    heartbeat.load(Ordering::Relaxed),
                    "shutdown blocked the reactor"
                );
            },
            async {
                tokio::time::sleep(Duration::from_millis(10)).await;
                heartbeat.store(true, Ordering::Relaxed);
            },
        );
        release.send(()).unwrap();
        tokio::task::spawn_blocking(move || flushed.recv_timeout(Duration::from_secs(2)))
            .await
            .unwrap()
            .unwrap();
        let output = String::from_utf8(bytes.lock().unwrap().clone()).unwrap();
        assert!(output.starts_with("\x1b[32mfirst\x1b[0m\n"), "{output:?}");
        assert!(output.contains("2 log records dropped"), "{output:?}");
        assert!(output.ends_with("second\n"), "{output:?}");
        assert!(!output.contains("discarded"));
    }
}

pub fn init(verbosity: u8) -> LogGuard {
    let (writer, mut guard) =
        queued_logs(std::io::stdout(), LOG_QUEUE_CAPACITY).expect("start log output worker");
    let env_filter = EnvFilter::try_from_default_env()
        .unwrap_or_else(|_| EnvFilter::new(default_filter(verbosity)));
    // Framework events can contain user/model payloads; RUST_LOG must not
    // bypass the existing protocol-payload guard.
    let payload_guard = filter_fn(framework_metadata_allowed);
    let layer = tracing_subscriber::fmt::layer()
        .with_ansi(colors_enabled(
            std::io::stdout().is_terminal(),
            std::env::var("NO_COLOR").ok().as_deref(),
            std::env::var("FORCE_COLOR").ok().as_deref(),
            std::env::var("TERM").ok().as_deref(),
        ))
        .event_format(Compact)
        .with_writer(writer)
        .with_filter(env_filter.and(payload_guard));
    let (errors, error_guard) = error_layer();
    guard.error_guard = error_guard.map(Box::new);
    tracing_subscriber::registry()
        .with(layer)
        .with(errors.map(|layer| layer.with_filter(filter_fn(error_metadata_allowed))))
        .init();
    guard
}

fn framework_metadata_allowed(metadata: &Metadata<'_>) -> bool {
    framework_event_allowed(metadata.target(), metadata.level())
}

pub fn framework_event_allowed(target: &str, _level: &Level) -> bool {
    !target.starts_with("rmcp")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn verbosity_targets_remote_control_before_protocol_internals() {
        assert_eq!(default_filter(0), "info");
        assert_eq!(default_filter(1), "remote_control=debug,rmcp=warn");
        assert_eq!(default_filter(2), "remote_control=trace,rmcp=warn");
        assert_eq!(default_filter(u8::MAX), "remote_control=trace,rmcp=warn");
    }

    #[test]
    fn rmcp_protocol_events_cannot_be_enabled_by_rust_log() {
        assert!(!framework_event_allowed("rmcp::service", &Level::ERROR));
        assert!(!framework_event_allowed("rmcp::service", &Level::WARN));
        assert!(!framework_event_allowed("rmcp::service", &Level::INFO));
        assert!(!framework_event_allowed("rmcp::service", &Level::DEBUG));
        assert!(!framework_event_allowed("rmcp::transport", &Level::TRACE));
        assert!(framework_event_allowed(
            "remote_control::server",
            &Level::DEBUG
        ));
    }

    #[test]
    fn clock_uses_local_wall_time_without_date_or_fraction() {
        let offset = chrono::FixedOffset::east_opt(5 * 3600 + 1800).unwrap();
        let time = offset.with_ymd_and_hms(2026, 10, 17, 23, 4, 9).unwrap();
        assert_eq!(clock_text(time), "23:04:09");
        assert_eq!(clock_text(time.with_timezone(&chrono::Utc)), "17:34:09");
        let local = Local::now();
        assert_eq!(clock_text(local), local.format("%H:%M:%S").to_string());
    }

    #[derive(Clone, Default)]
    struct Buffer(std::sync::Arc<std::sync::Mutex<Vec<u8>>>);

    impl std::io::Write for Buffer {
        fn write(&mut self, bytes: &[u8]) -> std::io::Result<usize> {
            self.0.lock().unwrap().extend_from_slice(bytes);
            Ok(bytes.len())
        }
        fn flush(&mut self) -> std::io::Result<()> {
            Ok(())
        }
    }

    impl<'a> tracing_subscriber::fmt::MakeWriter<'a> for Buffer {
        type Writer = Self;
        fn make_writer(&'a self) -> Self {
            self.clone()
        }
    }

    fn capture() -> (Buffer, tracing::Dispatch) {
        capture_with_color(false)
    }

    fn capture_with_color(ansi: bool) -> (Buffer, tracing::Dispatch) {
        let buffer = Buffer::default();
        let subscriber = tracing_subscriber::registry().with(
            tracing_subscriber::fmt::layer()
                .with_ansi(ansi)
                .event_format(Compact)
                .with_writer(buffer.clone()),
        );
        (buffer, tracing::Dispatch::new(subscriber))
    }

    fn captured(buffer: &Buffer) -> String {
        String::from_utf8(buffer.0.lock().unwrap().clone()).unwrap()
    }

    #[test]
    #[cfg(windows)]
    fn long_unc_roots_leave_room_for_the_filename() {
        let path = format!(r"\\{}\{}\file.rs", "server".repeat(30), "share".repeat(30));
        let display = compact_path(&path, Path::new(r"C:\project"), None);
        assert!(display.starts_with(r"\\"));
        assert!(display.ends_with("file.rs"));
        assert!(display.chars().count() <= 80);
    }

    #[test]
    fn compact_paths_preserve_location_and_filename_without_filesystem_access() {
        let home = std::env::current_dir().unwrap().join("fixture-home");
        let directory = home.join("project");
        let render = |path: &Path| compact_path(&path.to_string_lossy(), &directory, Some(&home));
        assert_eq!(
            render(&directory.join("src").join("main.rs")),
            Path::new("src").join("main.rs").to_string_lossy()
        );
        assert_eq!(render(&directory), ".");
        assert_eq!(render(&home.join("other.txt")), "~/other.txt");
        assert_eq!(render(&home), "~");
        assert_eq!(
            render(&home.join("project-extra").join("file")),
            format!("~/{}", Path::new("project-extra").join("file").display())
        );
        for relative in ["src/main.rs", "./main.rs", "../other/file", "link/../file"] {
            assert_eq!(compact_path(relative, &directory, Some(&home)), relative);
        }
        let external = home.parent().unwrap().join("outside.txt");
        let external_display = render(&external);
        assert!(Path::new(&external_display).is_absolute());
        assert!(external_display.ends_with("outside.txt"));
        let long = directory
            .join("long-directory/".repeat(20))
            .join("final.rs");
        let long_display = render(&long);
        assert!(long_display.starts_with(".../"));
        assert!(long_display.ends_with("final.rs"));
        assert!(long_display.chars().count() <= 80);
        let long_home = home.join("long-directory/".repeat(20)).join("final.rs");
        assert!(render(&long_home).starts_with("~/.../"));
        let long_external = home
            .parent()
            .unwrap()
            .join("long-directory/".repeat(20))
            .join("final.rs");
        assert!(Path::new(&render(&long_external)).is_absolute());
        let unicode = format!("{}終.rs", "名".repeat(100));
        let unicode_display = compact_path(&unicode, &directory, Some(&home));
        assert!(unicode_display.ends_with("終.rs"));
        assert_eq!(unicode_display.chars().count(), 80);
    }

    #[test]
    fn absolute_native_paths_use_the_resolved_request_directory() {
        let initial = std::env::current_dir().unwrap();
        let effective = initial.join("resolved-folder");
        let target = effective.join("file.rs");
        let config = crate::config::default_config(initial.clone());
        let redactor = Arc::new(SecretRedactor::for_tool_logging(&config));
        for tool in ["read", "write", "image", "import", "export", "cd"] {
            let activity = Activity::new(
                tool,
                &serde_json::json!({"path":target}),
                &initial,
                None,
                &redactor,
            );
            let (buffer, dispatch) = capture();
            tracing::dispatcher::with_default(&dispatch, || {
                ACTIVITY.sync_scope(activity, || {
                    record_directory(&effective);
                    tracing::info!(target:"remote_control::tool", call_id=1u64, tool, status="ok", duration_ms=1u64, "tool completed");
                });
            });
            let text = captured(&buffer);
            assert!(
                text.ends_with(&format!("resolved-folder {tool} file.rs\n")),
                "{text}"
            );
            assert!(!text.contains(&initial.to_string_lossy().to_string()));
        }
    }

    #[test]
    fn compact_completion_has_status_path_cwd_and_duration_without_redundancy() {
        let config = crate::config::default_config(Path::new("project").to_path_buf());
        let redactor = Arc::new(SecretRedactor::for_tool_logging(&config));
        let activity = Activity::new(
            "read",
            &serde_json::json!({"path":"src/main.rs"}),
            Path::new("workspace/project"),
            Some("a1234567890123456"),
            &redactor,
        );
        let (buffer, dispatch) = capture();
        tracing::dispatcher::with_default(&dispatch, || {
            ACTIVITY.sync_scope(activity, || {
                tracing::info!(target:"remote_control::tool", call_id=12u64, tool="read", status="ok", mcp_server="-", mcp_tool="-", resolved_tool="read", duration_ms=8u64, "tool completed");
            });
        });
        let text = captured(&buffer);
        assert!(!text.contains("OK "));
        assert!(
            text.ends_with("#12 a12345678901   8ms project read src/main.rs\n"),
            "{text}"
        );
        for absent in [
            "INFO",
            "remote_control",
            "completed",
            "status=",
            "call_id",
            "mcp=",
            "workspace/",
        ] {
            assert!(!text.contains(absent), "{text}");
        }
    }

    #[test]
    fn mcp_and_errors_keep_useful_details_and_duration_in_its_column() {
        let (buffer, dispatch) = capture();
        tracing::dispatcher::with_default(&dispatch, || {
            tracing::info!(target:"remote_control::tool", call_id=3u64, tool="mcp", mcp_server="browser\nforged", mcp_tool="navigate", status="error", duration_ms=9u64, "tool completed");
            tracing::warn!(target:"remote_control::server", error="connection refused", retries=2u64, "Connection failed");
        });
        let text = captured(&buffer);
        let lines: Vec<_> = text.lines().collect();
        assert_eq!(lines.len(), 2);
        assert!(!lines[0].contains("ERROR "));
        assert!(lines[0].ends_with("#3   9ms mcp mcp=browser\\nforged/navigate"));
        assert!(!lines[1].contains("WARN "));
        assert!(lines[1].contains("Connection failed error:connection refused retries:2"));
    }

    #[test]
    fn paths_are_bounded_redacted_and_commands_are_not_logged() {
        let mut config = crate::config::default_config(Path::new("project").to_path_buf());
        config.api_key = Some("secret-fixture-value".into());
        let redactor = Arc::new(SecretRedactor::for_tool_logging(&config));
        let activity = Activity::new(
            "read",
            &serde_json::json!({"path":"secret-fixture-value\n\u{1b}[31mfile"}),
            Path::new("root/secret-fixture-value"),
            None,
            &redactor,
        );
        assert!(!activity.path.contains("secret-fixture-value"));
        assert!(!activity.directory.borrow().contains("secret-fixture-value"));
        let safe = single_line(&activity.path, 160);
        assert!(!safe.contains('\n'));
        assert!(!safe.contains('\u{1b}'));
        assert_eq!(single_line(&"a".repeat(1000), 80).chars().count(), 81);
        for tool in ["exec", "browser", "mcp"] {
            let activity = Activity::new(
                tool,
                &serde_json::json!({"path":"private", "cmd":"private", "value":"private"}),
                Path::new("project"),
                None,
                &redactor,
            );
            assert!(activity.path.is_empty());
            assert!(activity.conversation.is_empty());
        }
    }

    #[tokio::test]
    async fn concurrent_request_scopes_keep_their_own_paths_after_yield() {
        use tracing::instrument::WithSubscriber;
        let config = crate::config::default_config(Path::new("project").to_path_buf());
        let redactor = Arc::new(SecretRedactor::for_tool_logging(&config));
        let (buffer, dispatch) = capture();
        let first = Activity::new(
            "read",
            &serde_json::json!({"path":"first.rs"}),
            Path::new("first"),
            Some("111111111111"),
            &redactor,
        );
        let second = Activity::new(
            "read",
            &serde_json::json!({"path":"second.rs"}),
            Path::new("second"),
            Some("222222222222"),
            &redactor,
        );
        let emit = |id| async move {
            tokio::task::yield_now().await;
            tracing::info!(target:"remote_control::tool", call_id=id, tool="read", status="ok", duration_ms=1u64, "tool completed");
        };
        tokio::join!(
            ACTIVITY
                .scope(first, emit(1u64))
                .with_subscriber(dispatch.clone()),
            ACTIVITY.scope(second, emit(2u64)).with_subscriber(dispatch),
        );
        let text = captured(&buffer);
        assert!(
            text.contains("#1 111111111111   1ms first read first.rs"),
            "{text}"
        );
        assert!(
            text.contains("#2 222222222222   1ms second read second.rs"),
            "{text}"
        );
        assert!(ACTIVITY.try_with(|_| ()).is_err());
    }

    #[test]
    fn imported_path_and_resolved_execution_directory_are_reported() {
        let config = crate::config::default_config(Path::new("project").to_path_buf());
        let redactor = Arc::new(SecretRedactor::for_tool_logging(&config));
        let activity = Activity::new(
            "import",
            &serde_json::json!({"path":"incoming/report.txt"}),
            Path::new("project"),
            None,
            &redactor,
        );
        assert_eq!(activity.path, "incoming/report.txt");
        let (buffer, dispatch) = capture();
        tracing::dispatcher::with_default(&dispatch, || {
            ACTIVITY.sync_scope(activity, || {
                record_directory(Path::new("project/actual-child"));
                tracing::info!(target:"remote_control::tool", call_id=2u64, tool="exec", status="ok", duration_ms=3u64, "tool completed");
            });
        });
        assert!(captured(&buffer).ends_with("#2   3ms actual-child exec incoming/report.txt\n"));
        record_directory(Path::new("outside-a-request"));
    }

    #[test]
    fn duration_is_five_columns_without_rounding_across_unit_boundaries() {
        for (ms, expected) in [
            (0, "  0ms"),
            (14, " 14ms"),
            (999, "999ms"),
            (1_000, "1.00s"),
            (9_999, "9.99s"),
            (10_000, "10.0s"),
            (59_999, "59.9s"),
            (60_000, "1.00m"),
            (599_999, "9.99m"),
            (600_000, "10.0m"),
            (3_599_999, "59.9m"),
        ] {
            let text = duration_text(&ms.to_string());
            assert_eq!(text, expected);
            assert_eq!(text.len(), 5);
        }
        assert_eq!(duration_text("3600000"), "1.00h");
        assert_eq!(duration_text("36000000"), "10.00h");
        assert_eq!(duration_text(""), "    -");
        assert_eq!(duration_text("not-a-number"), "    -");
        assert!(duration_text(&u64::MAX.to_string()).ends_with('h'));
    }

    #[test]
    fn color_policy_respects_output_destination_and_overrides() {
        assert!(colors_enabled(true, None, None, Some("xterm")));
        assert!(!colors_enabled(false, None, None, Some("xterm")));
        assert!(!colors_enabled(true, None, None, Some("dumb")));
        assert!(colors_enabled(false, None, Some("1"), Some("dumb")));
        assert!(!colors_enabled(true, None, Some("0"), None));
        assert!(!colors_enabled(true, Some("1"), Some("1"), None));
        assert!(colors_enabled(true, Some(""), Some(""), None));
    }

    #[test]
    fn ansi_colors_do_not_change_visible_field_order_or_duration_width() {
        let (buffer, dispatch) = capture_with_color(true);
        tracing::dispatcher::with_default(&dispatch, || {
            tracing::info!(target:"remote_control::tool", call_id=12u64, tool="read", status="ok", duration_ms=14u64, "tool completed");
        });
        let text = captured(&buffer);
        assert!(text.starts_with("\x1b[90m"));
        assert!(text.ends_with("\x1b[36m#12\x1b[0m \x1b[90m 14ms\x1b[0m \x1b[37mread\x1b[0m\n"));
        let (error_buffer, error_dispatch) = capture_with_color(true);
        tracing::dispatcher::with_default(&error_dispatch, || {
            tracing::info!(target:"remote_control::tool", call_id=13u64, tool="exec", status="error", duration_ms=2u64, "tool completed");
            tracing::error!(target:"remote_control::server", "Connection failed");
        });
        let errors = captured(&error_buffer);
        assert!(errors.lines().all(|line| line.starts_with("\x1b[31m")));
        assert!(!errors.contains("ERROR"));
        let (buffer, dispatch) = capture();
        tracing::dispatcher::with_default(&dispatch, || {
            tracing::info!(target:"remote_control::tool", call_id=12u64, tool="read", status="started", "tool started");
        });
        let text = captured(&buffer);
        assert!(!text.contains("RUN "));
        assert!(text.ends_with("#12     - read\n"));
        assert!(!text.contains('\x1b'));
        assert!(!text.contains('·'));
        assert!(!text.contains('@'));
    }
}

// Persistent diagnostics deliberately record only metadata. Even arbitrary
// backend error strings may contain credentials, commands, or private payloads.
// The independent bounded queue also keeps a stopped terminal from stalling the
// daemon or swallowing its error journal.
const ERROR_LOG_MAX_BYTES: u64 = 1024 * 1024;
struct ErrorJournal {
    directory: PathBuf,
    failed: bool,
}

fn private_log_file(path: &Path) -> std::io::Result<std::fs::File> {
    let mut options = std::fs::OpenOptions::new();
    options.create(true).append(true).read(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options
            .mode(0o600)
            .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK);
    }
    let file = options.open(path)?;
    let metadata = file.metadata()?;
    if !metadata.is_file() {
        return Err(std::io::Error::other("error log is not a regular file"));
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        if metadata.uid() != unsafe { libc::geteuid() } || metadata.mode() & 0o077 != 0 {
            return Err(std::io::Error::other("error log is not private"));
        }
    }
    Ok(file)
}

impl ErrorJournal {
    fn open(directory: PathBuf) -> std::io::Result<Self> {
        let mut builder = std::fs::DirBuilder::new();
        builder.recursive(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::DirBuilderExt;
            builder.mode(0o700);
        }
        builder.create(&directory)?;
        // Reject redirected log directories; do not change existing permissions.
        for path in [
            directory.as_path(),
            directory.parent().unwrap_or(&directory),
        ] {
            let metadata = std::fs::symlink_metadata(path)?;
            if !metadata.is_dir() || metadata.file_type().is_symlink() {
                return Err(std::io::Error::other(
                    "error log directory is not a directory",
                ));
            }
            #[cfg(unix)]
            {
                use std::os::unix::fs::MetadataExt;
                if metadata.uid() != unsafe { libc::geteuid() } || metadata.mode() & 0o022 != 0 {
                    return Err(std::io::Error::other("error log directory is not private"));
                }
            }
        }
        private_log_file(&directory.join("errors.lock"))?;
        private_log_file(&directory.join("errors.jsonl"))?;
        Ok(Self {
            directory,
            failed: false,
        })
    }

    fn append(&self, bytes: &[u8]) -> std::io::Result<()> {
        use std::io::Write;
        let lock = private_log_file(&self.directory.join("errors.lock"))?;
        let deadline = std::time::Instant::now() + std::time::Duration::from_millis(100);
        loop {
            match lock.try_lock() {
                Ok(()) => break,
                Err(std::fs::TryLockError::WouldBlock) if std::time::Instant::now() < deadline => {
                    std::thread::sleep(std::time::Duration::from_millis(5))
                }
                Err(error) => return Err(std::io::Error::other(error)),
            }
        }
        let path = self.directory.join("errors.jsonl");
        let mut file = private_log_file(&path)?;
        if file.metadata()?.len().saturating_add(bytes.len() as u64) > ERROR_LOG_MAX_BYTES {
            drop(file);
            let previous = self.directory.join("errors.previous.jsonl");
            if previous.try_exists()? {
                // Validate before replacing any old journal; never follow links.
                private_log_file(&previous)?;
                std::fs::remove_file(&previous)?;
            }
            std::fs::rename(&path, previous)?;
            file = private_log_file(&path)?;
        }
        file.write_all(bytes)?;
        // Every record is written to the OS immediately, not buffered until exit.
        Ok(())
    }
}

impl std::io::Write for ErrorJournal {
    fn write(&mut self, bytes: &[u8]) -> std::io::Result<usize> {
        if let Err(error) = self.append(bytes) {
            // This is already a bounded, metadata-only record. A direct stderr
            // fallback cannot recurse into tracing. Report an outage once.
            if !self.failed {
                eprintln!(
                    "codex-free error journal unavailable ({:?}); using stderr",
                    error.kind()
                );
                self.failed = true;
            }
            std::io::stderr().write_all(bytes)?;
        } else {
            self.failed = false;
        }
        Ok(bytes.len())
    }
    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}

struct ErrorMetadata {
    category: &'static str,
    tool: Option<&'static str>,
    call_id: Option<u64>,
    duration_ms: Option<u64>,
    session_id: Option<u64>,
    exit_code: Option<i64>,
}

impl Default for ErrorMetadata {
    fn default() -> Self {
        Self {
            category: "backend_event",
            tool: None,
            call_id: None,
            duration_ms: None,
            session_id: None,
            exit_code: None,
        }
    }
}

impl Visit for ErrorMetadata {
    fn record_debug(&mut self, _field: &Field, _value: &dyn fmt::Debug) {}
    fn record_u64(&mut self, field: &Field, value: u64) {
        match field.name() {
            "call_id" => self.call_id = Some(value),
            "duration_ms" => self.duration_ms = Some(value),
            "session_id" => self.session_id = Some(value),
            "exit_code" => self.exit_code = i64::try_from(value).ok(),
            _ => {}
        }
    }
    fn record_i64(&mut self, field: &Field, value: i64) {
        if field.name() == "exit_code" {
            self.exit_code = Some(value);
        }
    }
    fn record_str(&mut self, field: &Field, value: &str) {
        if field.name() == "category" {
            self.category = match value {
                "invalid_nested_args" => "invalid_nested_args",
                "invalid_attachment_tool" => "invalid_attachment_tool",
                "duplicate_attachment" => "duplicate_attachment",
                "unknown_tool" => "unknown_tool",
                "unauthorized" => "unauthorized",
                "invalid_pc_args" => "invalid_pc_args",
                "pc_request_failed" => "pc_request_failed",
                "pc_selection_failed" => "pc_selection_failed",
                "tool_cancelled" => "tool_cancelled",
                "tool_failed" => "tool_failed",
                "command_exit_failed" => "command_exit_failed",
                "resource_read_failed" => "resource_read_failed",
                "pc_resource_failed" => "pc_resource_failed",
                "resource_not_found" => "resource_not_found",
                "http_unauthorized" => "http_unauthorized",
                "pc_worker_failed" => "pc_worker_failed",
                "projects_list_failed" => "projects_list_failed",
                "daemon_failed" => "daemon_failed",
                "cli_args_invalid" => "cli_args_invalid",
                _ => "backend_event",
            };
        } else if field.name() == "tool" {
            self.tool = Some(match value {
                "mcp" => "mcp",
                "mcp_get" => "mcp_get",
                "pc" => "pc",
                "read" => "read",
                "write" => "write",
                "patch" => "patch",
                "exec" => "exec",
                "interact" => "interact",
                "cd" => "cd",
                "context" => "context",
                "image" => "image",
                "skills" => "skills",
                "memory" => "memory",
                "browser" => "browser",
                "cua" => "cua",
                "topics" => "topics",
                "exchange" => "exchange",
                "setup" => "setup",
                _ => "external_or_unknown",
            });
        }
    }
}

struct ErrorLayer {
    writer: Option<QueuedLogs>,
}
impl<S: Subscriber> Layer<S> for ErrorLayer {
    fn on_event(&self, event: &Event<'_>, _context: tracing_subscriber::layer::Context<'_, S>) {
        use std::io::Write;
        use tracing_subscriber::fmt::MakeWriter;
        let metadata = event.metadata();
        if !error_metadata_allowed(metadata) {
            return;
        }
        let mut fields = ErrorMetadata::default();
        event.record(&mut fields);
        let conversation = ACTIVITY
            .try_with(|a| a.conversation.clone())
            .ok()
            .filter(|v| !v.is_empty());
        let record = serde_json::json!({
            "timestamp": chrono::Utc::now().to_rfc3339(),
            "pid": std::process::id(), "level": metadata.level().as_str(),
            "target": metadata.target(), "source": metadata.file(), "line": metadata.line(),
            "category": fields.category, "tool": fields.tool, "call_id": fields.call_id,
            "duration_ms": fields.duration_ms, "conversation": conversation,
            "session_id": fields.session_id, "exit_code": fields.exit_code,
        });
        let line = record.to_string() + "\n";
        if let Some(writer) = &self.writer {
            let _ = writer.make_writer().write_all(line.as_bytes());
        } else {
            // A thread-creation failure must not disable all diagnostics.
            let _ = std::io::stderr().write_all(line.as_bytes());
        }
    }
}

fn error_layer() -> (Option<ErrorLayer>, Option<LogGuard>) {
    let output: Box<dyn std::io::Write + Send> = match crate::util::home_dir()
        .ok_or_else(|| std::io::Error::other("home unavailable"))
        .and_then(|home| ErrorJournal::open(crate::storage_paths::state_root(&home).join("logs")))
    {
        Ok(journal) => Box::new(journal),
        Err(error) => {
            eprintln!(
                "codex-free error journal unavailable ({:?}); using stderr",
                error.kind()
            );
            Box::new(std::io::stderr())
        }
    };
    match queued_logs_with_format(output, LOG_QUEUE_CAPACITY, true) {
        Ok((writer, guard)) => (
            Some(ErrorLayer {
                writer: Some(writer),
            }),
            Some(guard),
        ),
        Err(error) => {
            eprintln!(
                "codex-free error journal worker unavailable ({:?})",
                error.kind()
            );
            (Some(ErrorLayer { writer: None }), None)
        }
    }
}

/// Private stdio workers must keep stdout free of diagnostic output.
pub fn init_worker() -> Option<LogGuard> {
    let (layer, guard) = error_layer();
    tracing_subscriber::registry()
        .with(layer.map(|layer| layer.with_filter(filter_fn(error_metadata_allowed))))
        .init();
    guard
}

fn error_metadata_allowed(metadata: &Metadata<'_>) -> bool {
    *metadata.level() <= Level::WARN && metadata.target() != "remote_control::tool_payload"
}

#[cfg(test)]
mod error_journal_tests {
    use super::*;
    use std::io::Write;

    #[test]
    fn errors_persist_without_payloads_and_do_not_enable_debug_or_duplicate_payload_logs() {
        let root = tempfile::tempdir().unwrap();
        let directory = root.path().join("logs");
        let journal = ErrorJournal::open(directory.clone()).unwrap();
        let (writer, guard) = queued_logs_with_format(journal, 16, true).unwrap();
        let subscriber = tracing_subscriber::registry().with(
            ErrorLayer {
                writer: Some(writer),
            }
            .with_filter(filter_fn(error_metadata_allowed)),
        );
        tracing::subscriber::with_default(subscriber, || {
            assert!(!tracing::enabled!(target: "remote_control::tool", Level::DEBUG));
            tracing::error!(target: "remote_control::tool", category = "tool_failed", tool = "exec", call_id = 17_u64, duration_ms = 3_u64,
                response = "private command output", password = "secret credential", "private error message");
            tracing::error!(target: "remote_control::tool_payload", response = "duplicate secret", "payload");
            tracing::error!(target: "rmcp::transport", "private protocol body");
            tracing::warn!(target: "remote_control::extension", error = "private extension payload", "backend failed");
            tracing::info!(target: "remote_control::tool", "success");
            tracing::error!(target: "remote_control::tool", category = "malicious category secret", tool = "private injected tool", "secret");
        });
        drop(guard);
        let text = std::fs::read_to_string(directory.join("errors.jsonl")).unwrap();
        assert!(!text.contains("private"), "{text}");
        assert!(!text.contains("secret"), "{text}");
        let records: Vec<Value> = text
            .lines()
            .map(|line| serde_json::from_str(line).unwrap())
            .collect();
        assert_eq!(records.len(), 4);
        assert_eq!(records[0]["category"], "tool_failed");
        assert_eq!(records[0]["tool"], "exec");
        assert_eq!(records[0]["call_id"], 17);
        assert_eq!(records[0]["level"], "ERROR");
        assert_eq!(records[1]["category"], "backend_event");
        assert_eq!(records[1]["target"], "rmcp::transport");
        assert_eq!(records[3]["tool"], "external_or_unknown");
        assert_eq!(records[3]["category"], "backend_event");
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            assert_eq!(
                std::fs::metadata(directory.join("errors.jsonl"))
                    .unwrap()
                    .permissions()
                    .mode()
                    & 0o777,
                0o600
            );
            assert_eq!(
                std::fs::metadata(directory).unwrap().permissions().mode() & 0o777,
                0o700
            );
        }
    }

    #[test]
    fn background_command_failures_keep_numeric_receipts_without_private_payloads() {
        let root = tempfile::tempdir().unwrap();
        let directory = root.path().join("logs");
        let journal = ErrorJournal::open(directory.clone()).unwrap();
        let (writer, guard) = queued_logs_with_format(journal, 16, true).unwrap();
        let subscriber = tracing_subscriber::registry().with(
            ErrorLayer {
                writer: Some(writer),
            }
            .with_filter(filter_fn(error_metadata_allowed)),
        );
        // Process waiters can finish after the tool call's Activity scope exits.
        // Their numeric session receipt must still be enough to identify failure.
        tracing::subscriber::with_default(subscriber, || {
            tracing::error!(target: "remote_control::exec_sessions",
                category = "command_exit_failed", tool = "exec",
                exit_code = -9_i32, session_id = 4_294_967_297_u64,
                command = "private command", output = "secret output", "private error");
            tracing::error!(target: "remote_control::exec_sessions",
                category = "command_exit_failed", tool = "exec",
                exit_code = 7_u64, session_id = 4_294_967_298_u64, "command failed");
            tracing::error!(target: "remote_control::exec_sessions",
                category = "command_exit_failed", tool = "exec",
                exit_code = "private exit", session_id = "secret session", "private error");
        });
        drop(guard);
        let text = std::fs::read_to_string(directory.join("errors.jsonl")).unwrap();
        assert!(!text.contains("private"), "{text}");
        assert!(!text.contains("secret"), "{text}");
        let records: Vec<Value> = text
            .lines()
            .map(|line| serde_json::from_str(line).unwrap())
            .collect();
        assert_eq!(records.len(), 3);
        assert_eq!(records[0]["category"], "command_exit_failed");
        assert_eq!(records[0]["tool"], "exec");
        assert_eq!(records[0]["session_id"], 4_294_967_297_u64);
        assert_eq!(records[0]["exit_code"], -9);
        assert!(records[0]["conversation"].is_null());
        assert_eq!(records[1]["exit_code"], 7);
        assert_eq!(records[1]["session_id"], 4_294_967_298_u64);
        assert!(records[2]["exit_code"].is_null());
        assert!(records[2]["session_id"].is_null());
    }

    #[test]
    fn journal_rotates_to_one_bounded_backup_and_survives_reopen() {
        let root = tempfile::tempdir().unwrap();
        let directory = root.path().join("logs");
        let mut journal = ErrorJournal::open(directory.clone()).unwrap();
        let record = serde_json::json!({"category": "fixture", "padding": "x".repeat(1024)})
            .to_string()
            + "\n";
        for _ in 0..2200 {
            journal.write_all(record.as_bytes()).unwrap();
        }
        drop(journal);
        ErrorJournal::open(directory.clone())
            .unwrap()
            .write_all(b"{\"category\":\"reopened\"}\n")
            .unwrap();
        for name in ["errors.jsonl", "errors.previous.jsonl"] {
            let path = directory.join(name);
            assert!(std::fs::metadata(&path).unwrap().len() <= ERROR_LOG_MAX_BYTES);
            for line in std::fs::read_to_string(path).unwrap().lines() {
                serde_json::from_str::<Value>(line).unwrap();
            }
        }
        assert_eq!(std::fs::read_dir(directory).unwrap().count(), 3);
    }

    #[test]
    fn journal_lock_contention_is_bounded() {
        let root = tempfile::tempdir().unwrap();
        let directory = root.path().join("logs");
        let journal = ErrorJournal::open(directory.clone()).unwrap();
        let lock = private_log_file(&directory.join("errors.lock")).unwrap();
        lock.lock().unwrap();
        let started = std::time::Instant::now();
        assert!(journal.append(b"{}\n").is_err());
        assert!(started.elapsed() < std::time::Duration::from_secs(1));
        drop(lock);
        journal.append(b"{}\n").unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn journal_rejects_symlink_files_without_modifying_target() {
        let root = tempfile::tempdir().unwrap();
        let directory = root.path().join("logs");
        std::fs::create_dir(&directory).unwrap();
        let target = root.path().join("private");
        std::fs::write(&target, b"preserve").unwrap();
        std::os::unix::fs::symlink(&target, directory.join("errors.jsonl")).unwrap();
        assert!(ErrorJournal::open(directory).is_err());
        assert_eq!(std::fs::read(target).unwrap(), b"preserve");
    }
}
