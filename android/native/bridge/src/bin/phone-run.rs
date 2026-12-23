//! Phone-local command worker. A lost control connection stops the owned group.
//! Abrupt worker death and descendants that escape the group are outside that guarantee.
use phone_bridge::{OutputEnd, local_child::LocalChild};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::VecDeque;
use std::io::{self, Read, Write};
use std::net::{Ipv4Addr, SocketAddrV4, TcpStream};
use std::os::fd::AsRawFd;
use std::os::unix::process::ExitStatusExt;
use std::path::Path;
use std::process::{ChildStdin, Command, ExitStatus, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, mpsc};
use std::thread;
use std::time::Duration;

const MAX_FRAME: usize = 256 * 1024;
const MAX_PAGE: usize = 28 * 1024;
// Each source byte can expand to six JSON bytes, plus snapshot metadata.
const MAX_SNAPSHOT: usize = 400 * 1024;
const MAX_INPUT: usize = 16 * 1024;
const RETAINED_OUTPUT: usize = 64 * 1024;
const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(5);
const MONITOR_INTERVAL: Duration = Duration::from_millis(200);
const TERMINAL_SIGNAL_TIMEOUT: Duration = Duration::from_millis(250);

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Config {
    uid: u32,
    port: u16,
    nonce: String,
    #[serde(default)]
    report_terminal: bool,
    executable: String,
    argv: Vec<String>,
    cwd: String,
}

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
enum Request {
    Start,
    TakeOutput,
    Read { cursor: u64, limit: Option<usize> },
    Write { seq: u64, text: String },
    Eof { seq: u64 },
    Stop,
}

#[derive(Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum Response<'a> {
    Hello {
        nonce: &'a str,
        uid: u32,
    },
    TerminalHello {
        nonce: &'a str,
        uid: u32,
        output_handoff: bool,
    },
    Started {
        uid: u32,
    },
    Read {
        text: String,
        cursor: u64,
        next_cursor: u64,
        lost_before: u64,
        running: bool,
        output_closed: bool,
        #[serde(skip_serializing_if = "Option::is_none")]
        output_end: Option<OutputEnd>,
        accepted_seq: Option<u64>,
        delivered_seq: Option<u64>,
        input_error: Option<InputError>,
        exit_code: Option<i32>,
        signal: Option<i32>,
    },
    Ack {
        seq: u64,
    },
    Stopped {
        exit_code: Option<i32>,
        signal: Option<i32>,
    },
    Error {
        error: &'static str,
    },
}

fn invalid() -> io::Error {
    io::ErrorKind::InvalidData.into()
}

fn read_frame(
    mut stream: impl Read,
    mut tick: impl FnMut() -> io::Result<()>,
) -> io::Result<Vec<u8>> {
    let mut read = |mut remaining: &mut [u8]| {
        while !remaining.is_empty() {
            tick()?;
            match stream.read(remaining) {
                Ok(0) => return Err(io::Error::from(io::ErrorKind::UnexpectedEof)),
                Ok(bytes) => remaining = &mut remaining[bytes..],
                Err(error)
                    if matches!(
                        error.kind(),
                        io::ErrorKind::Interrupted
                            | io::ErrorKind::WouldBlock
                            | io::ErrorKind::TimedOut
                    ) => {}
                Err(error) => return Err(error),
            }
        }
        Ok(())
    };
    let mut header = [0; 4];
    read(&mut header)?;
    let length = u32::from_be_bytes(header) as usize;
    if !(1..=MAX_FRAME).contains(&length) {
        return Err(invalid());
    }
    let mut body = vec![0; length];
    read(&mut body)?;
    Ok(body)
}

fn decode<T: serde::de::DeserializeOwned>(bytes: &[u8]) -> io::Result<T> {
    serde_json::from_slice(bytes).map_err(|_| invalid())
}

fn send(mut stream: impl Write, response: Response<'_>) -> io::Result<()> {
    send_frame(&mut stream, &response, MAX_PAGE)
}

fn send_frame(mut stream: impl Write, frame: &impl Serialize, limit: usize) -> io::Result<()> {
    let body = serde_json::to_vec(frame).map_err(|_| invalid())?;
    if body.len() > limit {
        return Err(invalid());
    }
    stream.write_all(&(body.len() as u32).to_be_bytes())?;
    stream.write_all(&body)
}

#[derive(Serialize)]
struct Snapshot {
    #[serde(rename = "type")]
    kind: &'static str,
    text: String,
    replacement_widths: String,
    lost_before: u64,
    output_end: OutputEnd,
    accepted_seq: Option<u64>,
    last_input_sha256: Option<[u8; 32]>,
    delivered_seq: Option<u64>,
    input_error: Option<InputError>,
    exit_code: Option<i32>,
    signal: Option<i32>,
}

#[derive(Default)]
struct Output {
    chars: VecDeque<(char, u8)>,
    retained_bytes: usize,
    start: u64,
    end: Option<OutputEnd>,
}

impl Output {
    fn push(&mut self, ch: char, raw_bytes: u8) {
        self.chars.push_back((ch, raw_bytes));
        self.retained_bytes += raw_bytes as usize;
        while self.retained_bytes > RETAINED_OUTPUT {
            let (_, removed) = self.chars.pop_front().unwrap();
            self.retained_bytes -= removed as usize;
            self.start += removed as u64;
        }
    }

    fn snapshot(
        &self,
        end: OutputEnd,
        status: ExitStatus,
        input: &Input,
        delivery: Delivery,
    ) -> Snapshot {
        let mut text = String::with_capacity(self.retained_bytes);
        let mut replacement_widths = String::new();
        for &(ch, width) in &self.chars {
            text.push(ch);
            if ch == '\u{fffd}' {
                replacement_widths.push(char::from(b'0' + width));
            }
        }
        Snapshot {
            kind: "snapshot",
            text,
            replacement_widths,
            lost_before: self.start,
            output_end: end,
            accepted_seq: input.previous.map(|(seq, _)| seq),
            last_input_sha256: input.previous.and_then(|(_, digest)| digest),
            delivered_seq: delivery.delivered_seq,
            input_error: delivery.error,
            exit_code: status.code(),
            signal: status.signal(),
        }
    }

    fn page(
        &self,
        cursor: u64,
        limit: Option<usize>,
        status: Option<ExitStatus>,
        accepted_seq: Option<u64>,
        delivery: Delivery,
    ) -> Response<'static> {
        let cursor = cursor.max(self.start);
        let limit = limit.unwrap_or(8192);
        if !(4..=16384).contains(&limit) {
            return Response::Error {
                error: "invalid_limit",
            };
        }
        let mut chars = self.chars.iter();
        let mut position = self.start;
        while position < cursor {
            let Some((_, raw_bytes)) = chars.next() else {
                return Response::Error {
                    error: "invalid_cursor",
                };
            };
            position += *raw_bytes as u64;
        }
        if position != cursor {
            return Response::Error {
                error: "invalid_cursor",
            };
        }
        let mut text = String::new();
        let mut bytes = 0;
        let mut encoded = 0;
        for &(ch, raw_bytes) in chars {
            // Android's JSONObject escapes slashes when forwarding the page.
            let cost = match ch {
                '"' | '\\' | '/' | '\u{08}' | '\t' | '\n' | '\u{0c}' | '\r' => 2,
                '\u{00}'..='\u{1f}' => 6,
                _ => ch.len_utf8(),
            };
            if bytes + raw_bytes as usize > limit || encoded + cost > MAX_PAGE - 512 {
                break;
            }
            text.push(ch);
            bytes += raw_bytes as usize;
            encoded += cost;
        }
        Response::Read {
            text,
            cursor,
            next_cursor: cursor + bytes as u64,
            lost_before: self.start,
            running: status.is_none(),
            output_closed: self.end.is_some(),
            output_end: self.end,
            accepted_seq,
            delivered_seq: delivery.delivered_seq,
            input_error: delivery.error,
            exit_code: status.and_then(|value| value.code()),
            signal: status.and_then(|value| value.signal()),
        }
    }
}

fn collect_output(mut pipe: impl Read, output: &Mutex<Output>) {
    let mut buffer = [0; 8192];
    let mut carry = 0;
    let end = loop {
        let read = match pipe.read(&mut buffer[carry..]) {
            Ok(0) => break OutputEnd::Eof,
            Ok(read) => read,
            Err(error) if error.kind() == io::ErrorKind::Interrupted => continue,
            Err(_) => break OutputEnd::ReadError,
        };
        let total = carry + read;
        let mut offset = 0;
        let mut output = output.lock().unwrap();
        carry = 0;
        while offset < total {
            let bytes = &buffer[offset..total];
            match std::str::from_utf8(bytes) {
                Ok(text) => {
                    for ch in text.chars() {
                        output.push(ch, ch.len_utf8() as u8);
                    }
                    break;
                }
                Err(error) => {
                    let valid = error.valid_up_to();
                    for ch in std::str::from_utf8(&bytes[..valid]).unwrap().chars() {
                        output.push(ch, ch.len_utf8() as u8);
                    }
                    offset += valid;
                    if let Some(invalid) = error.error_len() {
                        output.push('\u{fffd}', invalid as u8);
                        offset += invalid;
                    } else {
                        carry = total - offset;
                        buffer.copy_within(offset..total, 0);
                        break;
                    }
                }
            }
        }
    };
    let mut output = output.lock().unwrap();
    if carry != 0 {
        output.push('\u{fffd}', carry as u8);
    }
    output.end = Some(end);
}

#[derive(Clone, Copy, Default)]
struct Delivery {
    delivered_seq: Option<u64>,
    error: Option<InputError>,
}

#[derive(Clone, Copy, Serialize)]
struct InputError {
    seq: u64,
    error: &'static str,
}

#[derive(Default)]
struct Input {
    previous: Option<(u64, Option<[u8; 32]>)>,
}

impl Input {
    fn submit(
        &mut self,
        tx: Option<&mpsc::SyncSender<(u64, Option<String>)>>,
        seq: u64,
        text: Option<String>,
    ) -> Response<'static> {
        if text.as_ref().is_some_and(|text| text.len() > MAX_INPUT) {
            return Response::Error {
                error: "input_too_large",
            };
        }
        let digest = text.as_ref().map(|text| Sha256::digest(text).into());
        if self.previous == Some((seq, digest)) {
            return Response::Ack { seq };
        }
        let expected = self
            .previous
            .map_or(Some(0), |(previous, _)| previous.checked_add(1));
        if expected != Some(seq) {
            return Response::Error {
                error: "invalid_sequence",
            };
        }
        if self.previous.is_some_and(|(_, digest)| digest.is_none()) {
            return Response::Error {
                error: "input_closed",
            };
        }
        match tx.map(|tx| tx.try_send((seq, text))) {
            Some(Ok(())) => {
                self.previous = Some((seq, digest));
                Response::Ack { seq }
            }
            Some(Err(mpsc::TrySendError::Full(_))) => Response::Error {
                error: "input_busy",
            },
            Some(Err(mpsc::TrySendError::Disconnected(_))) | None => Response::Error {
                error: "input_closed",
            },
        }
    }
}

// A descendant outside the owned group may still hold the input pipe. Keep a
// blocked writer interruptible so the terminal snapshot has final input state.
fn write_input(pipe: &mut ChildStdin, mut bytes: &[u8], cancelled: &AtomicBool) -> io::Result<()> {
    let mut poll = libc::pollfd {
        fd: pipe.as_raw_fd(),
        events: libc::POLLOUT,
        revents: 0,
    };
    while !bytes.is_empty() {
        if cancelled.load(Ordering::Acquire) {
            return Err(io::ErrorKind::BrokenPipe.into());
        }
        match pipe.write(bytes) {
            Ok(0) => return Err(io::ErrorKind::WriteZero.into()),
            Ok(count) => bytes = &bytes[count..],
            Err(error) if error.kind() == io::ErrorKind::Interrupted => {}
            Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                if unsafe { libc::poll(&mut poll, 1, MONITOR_INTERVAL.as_millis() as i32) } < 0 {
                    let error = io::Error::last_os_error();
                    if error.kind() != io::ErrorKind::Interrupted {
                        return Err(error);
                    }
                }
            }
            Err(error) => return Err(error),
        }
    }
    Ok(())
}

fn signal_terminal(
    channel: &mut Option<TcpStream>,
    output: &Mutex<Output>,
    status: std::process::ExitStatus,
) {
    if channel.is_none() || output.lock().unwrap().end.is_none() {
        return;
    }
    let Some((kind, value)) = status
        .code()
        .map(|code| (1, code))
        .or_else(|| status.signal().map(|signal| (2, signal)))
    else {
        return;
    };
    let mut event = [0; 5];
    event[0] = kind;
    event[1..].copy_from_slice(&value.to_be_bytes());
    // This fixed frame stays on the separate terminal socket.
    let _ = channel.take().unwrap().write_all(&event);
}

fn run() -> io::Result<()> {
    let mut config_bytes = Vec::new();
    io::stdin()
        .lock()
        .take((MAX_FRAME + 1) as u64)
        .read_to_end(&mut config_bytes)?;
    if config_bytes.len() > MAX_FRAME {
        return Err(invalid());
    }
    let config: Config = decode(&config_bytes)?;
    drop(config_bytes);
    if config.uid != unsafe { libc::geteuid() }
        || config.port == 0
        || !Path::new(&config.cwd).is_absolute()
        || !Path::new(&config.executable).is_absolute()
        || !(32..=128).contains(&config.nonce.len())
        || !config
            .nonce
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'_' | b'-'))
    {
        return Err(invalid());
    }
    let address = SocketAddrV4::new(Ipv4Addr::LOCALHOST, config.port);
    let mut socket = TcpStream::connect_timeout(&address.into(), HANDSHAKE_TIMEOUT)?;
    socket.set_nodelay(true)?;
    socket.set_write_timeout(Some(HANDSHAKE_TIMEOUT))?;
    socket.set_read_timeout(Some(MONITOR_INTERVAL))?;
    send(
        &mut socket,
        Response::Hello {
            nonce: &config.nonce,
            uid: config.uid,
        },
    )?;
    let mut terminal = if config.report_terminal {
        let channel = TcpStream::connect_timeout(&address.into(), TERMINAL_SIGNAL_TIMEOUT)?;
        channel.set_write_timeout(Some(TERMINAL_SIGNAL_TIMEOUT))?;
        send(
            &channel,
            Response::TerminalHello {
                nonce: &config.nonce,
                uid: config.uid,
                output_handoff: true,
            },
        )?;
        Some(channel)
    } else {
        None
    };
    let deadline = std::time::Instant::now() + HANDSHAKE_TIMEOUT;
    let start = decode(&read_frame(&mut socket, || {
        if std::time::Instant::now() >= deadline {
            return Err(io::ErrorKind::TimedOut.into());
        }
        Ok(())
    })?)?;
    if !matches!(start, Request::Start) {
        return Err(invalid());
    }
    let (read, write) = io::pipe()?;
    let stdout = Stdio::from(write.try_clone()?);
    let stderr = Stdio::from(write);
    let child = LocalChild::spawn(
        Command::new(config.executable)
            .args(config.argv)
            .current_dir(config.cwd)
            .stdin(Stdio::piped())
            .stdout(stdout)
            .stderr(stderr),
    );
    let mut child = match child {
        Ok(child) => child,
        Err(_) => {
            return send(
                socket,
                Response::Error {
                    error: "spawn_failed",
                },
            );
        }
    };
    let stdin = child.take_stdin().ok_or_else(invalid)?;
    let fd = stdin.as_raw_fd();
    let flags = unsafe { libc::fcntl(fd, libc::F_GETFL) };
    if flags < 0 || unsafe { libc::fcntl(fd, libc::F_SETFL, flags | libc::O_NONBLOCK) } < 0 {
        return Err(io::Error::last_os_error());
    }
    let (tx, rx) = mpsc::sync_channel::<(u64, Option<String>)>(1);
    let delivery = Arc::new(Mutex::new(Delivery::default()));
    let input_delivery = delivery.clone();
    let cancelled = Arc::new(AtomicBool::new(false));
    let writer_cancelled = cancelled.clone();
    let writer = thread::Builder::new().spawn(move || {
        let mut stdin = Some(stdin);
        while let Ok((seq, text)) = rx.recv() {
            let eof = text.is_none();
            let mut result = Ok(());
            if let Some(text) = text {
                result = write_input(stdin.as_mut().unwrap(), text.as_bytes(), &writer_cancelled);
            } else {
                drop(stdin.take());
            }
            let mut state = input_delivery.lock().unwrap();
            if result.is_err() {
                state.error = Some(InputError {
                    seq,
                    error: "write_failed",
                });
                break;
            }
            state.delivered_seq = Some(seq);
            if eof {
                break;
            }
        }
    })?;
    let output = Arc::new(Mutex::new(Output::default()));
    let reader = output.clone();
    thread::Builder::new().spawn(move || collect_output(read, &reader))?;
    send(&mut socket, Response::Started { uid: config.uid })?;
    let mut input = Input::default();
    let mut tx = Some(tx);
    let mut writer = Some(writer);
    let finish_input = |tx: &mut Option<_>, writer: &mut Option<thread::JoinHandle<()>>| {
        cancelled.store(true, Ordering::Release);
        drop(tx.take());
        if let Some(writer) = writer.take() {
            let _ = writer.join();
        }
    };
    let mut status = None;
    loop {
        let mut refresh_status = || {
            if status.is_none() {
                status = child.try_finish()?;
                if status.is_some() {
                    finish_input(&mut tx, &mut writer);
                }
            }
            if let Some(exit) = status {
                signal_terminal(&mut terminal, &output, exit);
            }
            Ok(())
        };
        let bytes = match read_frame(&mut socket, &mut refresh_status) {
            Ok(bytes) => bytes,
            Err(error) => {
                let exit = if terminal.is_some() {
                    child.stop().ok()
                } else {
                    None
                };
                if let Some(exit) = exit {
                    finish_input(&mut tx, &mut writer);
                    // Wait briefly for the owned collector to finish after cleanup.
                    let deadline = std::time::Instant::now() + TERMINAL_SIGNAL_TIMEOUT;
                    while output.lock().unwrap().end.is_none()
                        && std::time::Instant::now() < deadline
                    {
                        thread::sleep(Duration::from_millis(5));
                    }
                    signal_terminal(&mut terminal, &output, exit);
                }
                return if error.kind() == io::ErrorKind::UnexpectedEof {
                    Ok(())
                } else {
                    Err(error)
                };
            }
        };
        // The last socket read could have blocked after the previous status check.
        refresh_status()?;
        let response = match decode(&bytes) {
            Ok(Request::Read { cursor, limit }) => output.lock().unwrap().page(
                cursor,
                limit,
                status,
                input.previous.map(|(seq, _)| seq),
                *delivery.lock().unwrap(),
            ),
            Ok(Request::Write { seq, text }) => input.submit(tx.as_ref(), seq, Some(text)),
            Ok(Request::Eof { seq }) => input.submit(tx.as_ref(), seq, None),
            Ok(Request::Stop) => {
                let status = child.stop()?;
                finish_input(&mut tx, &mut writer);
                return send(
                    socket,
                    Response::Stopped {
                        exit_code: status.code(),
                        signal: status.signal(),
                    },
                );
            }
            Ok(Request::TakeOutput) if config.report_terminal => {
                let output = output.lock().unwrap();
                if let (Some(exit), Some(end)) = (status, output.end) {
                    let snapshot = output.snapshot(end, exit, &input, *delivery.lock().unwrap());
                    return send_frame(socket, &snapshot, MAX_SNAPSHOT);
                }
                Response::Error {
                    error: "output_open",
                }
            }
            Ok(Request::Start | Request::TakeOutput) | Err(_) => Response::Error {
                error: "invalid_request",
            },
        };
        send(&mut socket, response)?;
    }
}

fn main() -> std::process::ExitCode {
    if run().is_ok() {
        std::process::ExitCode::SUCCESS
    } else {
        // Config, nonce, and command data may be sensitive.
        std::process::ExitCode::FAILURE
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    struct FinalRead(OutputEnd);

    impl Read for FinalRead {
        fn read(&mut self, _: &mut [u8]) -> io::Result<usize> {
            match self.0 {
                OutputEnd::Eof => Ok(0),
                OutputEnd::ReadError => Err(io::Error::from(io::ErrorKind::Other)),
            }
        }
    }

    #[test]
    fn output_end_preserves_prefix_cursor_and_child_status() {
        let prefix = b"prefix\n\xe2\x82";
        for (end, wire) in [
            (OutputEnd::Eof, "eof"),
            (OutputEnd::ReadError, "read_error"),
        ] {
            let output = Mutex::new(Output::default());
            collect_output(io::Cursor::new(prefix).chain(FinalRead(end)), &output);
            let output = output.into_inner().unwrap();
            let delivery = Delivery::default();
            let running = serde_json::to_value(output.page(0, None, None, None, delivery)).unwrap();
            assert_eq!(running["output_end"], wire);
            assert_eq!(running["output_closed"], true);
            assert_eq!(running["running"], true);
            assert!(running["exit_code"].is_null());

            let status = ExitStatus::from_raw(0);
            let page =
                serde_json::to_value(output.page(0, None, Some(status), None, delivery)).unwrap();
            let empty = serde_json::to_value(output.page(
                prefix.len() as u64,
                None,
                Some(status),
                None,
                delivery,
            ))
            .unwrap();
            let snapshot = serde_json::to_value(output.snapshot(
                output.end.expect("collector ended"),
                status,
                &Input::default(),
                delivery,
            ))
            .unwrap();

            assert_eq!(page["text"], "prefix\n\u{fffd}");
            assert_eq!(page["next_cursor"], serde_json::json!(prefix.len()));
            assert_eq!(page["lost_before"], 0);
            assert_eq!(page["running"], false);
            assert_eq!(empty["text"], "");
            assert_eq!(empty["cursor"], empty["next_cursor"]);
            assert_eq!(snapshot["text"], page["text"]);
            assert_eq!(snapshot["replacement_widths"], "2");
            for terminal in [page, empty, snapshot] {
                assert_eq!(terminal["output_end"], wire);
                assert_eq!(terminal["exit_code"], 0);
                assert!(terminal["signal"].is_null());
            }
        }
    }
}
