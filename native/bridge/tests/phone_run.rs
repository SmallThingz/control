use serde_json::{Value, json};
use std::io::{Read, Write};
use std::net::{Ipv4Addr, TcpListener, TcpStream};
use std::process::{Child, Command, Stdio};
use std::thread::sleep;
use std::time::{Duration, Instant};

const NONCE: &str = "SyntheticOnly_12345678901234567890";

fn temporary_cwd() -> String {
    std::env::temp_dir()
        .canonicalize()
        .unwrap()
        .to_str()
        .unwrap()
        .to_owned()
}

fn send(mut stream: impl Write, value: Value) {
    let bytes = serde_json::to_vec(&value).unwrap();
    stream
        .write_all(&(bytes.len() as u32).to_be_bytes())
        .unwrap();
    stream.write_all(&bytes).unwrap();
}

fn receive(stream: impl Read) -> (Value, usize) {
    receive_frame(stream, 28 * 1024)
}

fn receive_frame(mut stream: impl Read, max_bytes: usize) -> (Value, usize) {
    let mut size = [0; 4];
    stream.read_exact(&mut size).unwrap();
    let size = u32::from_be_bytes(size) as usize;
    assert!((1..=max_bytes).contains(&size));
    let mut bytes = vec![0; size];
    stream.read_exact(&mut bytes).unwrap();
    (serde_json::from_slice(&bytes).unwrap(), size)
}

struct Worker(Child);

impl Drop for Worker {
    fn drop(&mut self) {
        let _ = self.0.kill();
        let _ = self.0.wait();
    }
}

impl Worker {
    fn finish(&mut self) -> bool {
        let deadline = Instant::now() + Duration::from_secs(5);
        loop {
            if let Some(status) = self.0.try_wait().unwrap() {
                return status.success();
            }
            assert!(Instant::now() < deadline);
            sleep(Duration::from_millis(10));
        }
    }
}

fn worker(cwd: &str, code: &str) -> (Worker, TcpStream) {
    let (child, socket, _) = launch_worker(cwd, "/bin/sh", code, false);
    (child, socket)
}

fn launch_worker(
    cwd: &str,
    executable: &str,
    code: &str,
    report_terminal: bool,
) -> (Worker, TcpStream, Option<TcpStream>) {
    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
    listener.set_nonblocking(true).unwrap();
    let mut child = Worker(
        Command::new(env!("CARGO_BIN_EXE_phone-run"))
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .unwrap(),
    );
    let uid = unsafe { libc::geteuid() };
    serde_json::to_writer(
        child.0.stdin.take().unwrap(),
        &json!({ "uid": uid, "port": listener.local_addr().unwrap().port(),
        "nonce": NONCE, "executable": executable, "argv": ["-c", code], "cwd": cwd,
        "report_terminal": report_terminal }),
    )
    .unwrap();
    let deadline = Instant::now() + Duration::from_secs(5);
    let accept = || loop {
        match listener.accept() {
            Ok((socket, _)) => break socket,
            Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
                assert!(Instant::now() < deadline);
                sleep(Duration::from_millis(10));
            }
            Err(error) => panic!("accept: {error}"),
        }
    };
    let socket = accept();
    socket
        .set_read_timeout(Some(Duration::from_secs(5)))
        .unwrap();
    assert_eq!(
        receive(&socket).0,
        json!({"type":"hello","nonce":NONCE,"uid":uid})
    );
    let terminal = report_terminal.then(|| {
        let side = accept();
        side.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
        assert_eq!(
            receive(&side).0,
            json!({"type":"terminal_hello","nonce":NONCE,"uid":uid,"output_handoff":true})
        );
        side
    });
    (child, socket, terminal)
}

fn start(socket: &mut TcpStream) {
    assert_eq!(
        call(socket, json!({"op":"start"})).0,
        json!({"type":"started","uid":unsafe{libc::geteuid()}})
    );
}

fn call(socket: &mut TcpStream, request: Value) -> (Value, usize) {
    send(&mut *socket, request);
    receive(socket)
}

fn drain(socket: &mut TcpStream) -> (String, Value) {
    let mut cursor = 0;
    let mut output = String::new();
    let deadline = Instant::now() + Duration::from_secs(5);
    loop {
        let (page, _) = call(socket, json!({"op":"read","cursor":cursor,"limit":16384}));
        let text = page["text"].as_str().unwrap();
        output.push_str(text);
        let next = page["next_cursor"].as_u64().unwrap();
        if next == cursor && page["running"] == false && page["output_closed"] == true {
            return (output, page);
        }
        cursor = next;
        assert!(Instant::now() < deadline);
        sleep(Duration::from_millis(10));
    }
}

fn terminal_worker(code: &str) -> (Worker, TcpStream, TcpStream) {
    let shell = if cfg!(target_os = "android") {
        "/system/bin/sh"
    } else {
        "/bin/sh"
    };
    let cwd = std::env::current_dir().unwrap();
    let (child, control, terminal) = launch_worker(cwd.to_str().unwrap(), shell, code, true);
    (child, control, terminal.unwrap())
}

fn expect_terminal(terminal: &mut TcpStream) -> (u8, i32) {
    let mut marker = [0; 5];
    terminal.read_exact(&mut marker).unwrap();
    assert_eq!(terminal.read(&mut [0]).unwrap(), 0);
    (
        marker[0],
        i32::from_be_bytes(marker[1..].try_into().unwrap()),
    )
}

#[test]
fn terminal_signal_preserves_output_without_a_control_read() {
    let (mut worker, mut control, mut terminal) = terminal_worker("printf 'retained'; exit 17");
    start(&mut control);
    assert_eq!(expect_terminal(&mut terminal), (1, 17));
    let (output, result) = drain(&mut control);
    assert_eq!(output, "retained");
    assert_eq!(result["exit_code"], 17);
    assert_eq!(result["output_closed"], true);
    drop(control);
    assert!(worker.finish());
}

#[test]
fn terminal_signal_waits_for_own_control_disconnect_cleanup() {
    let (mut worker, mut control, mut terminal) =
        terminal_worker("exec 1>&- 2>&-; read -r ignored");
    start(&mut control);
    assert_eq!(
        call(&mut control, json!({"op":"take_output"})).0,
        json!({"type":"error","error":"output_open"})
    );
    terminal
        .set_read_timeout(Some(Duration::from_millis(350)))
        .unwrap();
    let mut marker = [0];
    assert!(matches!(
        terminal.read(&mut marker).unwrap_err().kind(),
        std::io::ErrorKind::TimedOut | std::io::ErrorKind::WouldBlock
    ));
    terminal
        .set_read_timeout(Some(Duration::from_secs(5)))
        .unwrap();
    drop(control);
    let (kind, value) = expect_terminal(&mut terminal);
    assert!(kind == 1 && value >= 0 || kind == 2 && value > 0);
    assert!(worker.finish());
}

#[test]
fn missing_terminal_listener_leaves_control_output_available() {
    let (mut worker, mut control, terminal) = terminal_worker("printf 'independent'");
    drop(terminal);
    start(&mut control);
    let (output, result) = drain(&mut control);
    assert_eq!(output, "independent");
    assert_eq!(result["exit_code"], 0);
    drop(control);
    assert!(worker.finish());
}

#[test]
fn lost_terminal_channel_preserves_live_input_then_hands_off_and_exits() {
    let (mut worker, mut control, terminal) = terminal_worker("cat; exit 17");
    let scenario = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        start(&mut control);
        // Lose only the already-authenticated status channel, never the owned control socket.
        drop(terminal);
        assert_eq!(
            call(&mut control, json!({"op":"take_output"})).0,
            json!({"type":"error","error":"output_open"})
        );
        assert!(worker.0.try_wait().unwrap().is_none());

        let text = "prefix\0😀\nsecond line\n";
        assert_eq!(
            call(&mut control, json!({"op":"write","seq":0,"text":text})).0,
            json!({"type":"ack","seq":0})
        );
        // The single-slot input queue may still hold the write. Retry only the same
        // unaccepted EOF sequence, without resending the accepted input bytes.
        let deadline = Instant::now() + Duration::from_secs(5);
        loop {
            let reply = call(&mut control, json!({"op":"eof","seq":1})).0;
            if reply == json!({"type":"ack","seq":1}) {
                break;
            }
            assert_eq!(reply, json!({"type":"error","error":"input_busy"}));
            assert!(Instant::now() < deadline);
            sleep(Duration::from_millis(10));
        }
        // Completion is proved on control by the native snapshot, not by the lost
        // beacon or a timeout. Until then, output_open leaves the worker intact.
        let deadline = Instant::now() + Duration::from_secs(5);
        let snapshot = loop {
            send(&control, json!({"op":"take_output"}));
            let reply = receive_frame(&control, 400 * 1024).0;
            if reply["type"] == "snapshot" {
                break reply;
            }
            assert_eq!(reply, json!({"type":"error","error":"output_open"}));
            assert!(Instant::now() < deadline);
            sleep(Duration::from_millis(10));
        };
        assert_eq!(snapshot["text"], text);
        assert_eq!(snapshot["replacement_widths"], "");
        assert_eq!(snapshot["lost_before"], 0);
        assert_eq!(snapshot["exit_code"], 17);
        assert_eq!(snapshot["signal"], Value::Null);
        assert_eq!(snapshot["accepted_seq"], 1);
        assert_eq!(snapshot["delivered_seq"], 1);
        assert_eq!(snapshot["input_error"], Value::Null);
        assert_eq!(snapshot["last_input_sha256"], Value::Null);
        // Observe real helper termination before closing control or the Drop guard.
        assert!(worker.finish());
        assert_eq!(control.read(&mut [0; 1]).unwrap(), 0);
    }));
    if let Err(original_panic) = scenario {
        // Control EOF lets the actual helper stop/reap its owned group before
        // Worker::Drop's abrupt-death fallback. Never replace the first failure
        // with a secondary cleanup timeout or a nonzero helper exit.
        let _ = control.shutdown(std::net::Shutdown::Both);
        let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            worker.finish();
        }));
        std::panic::resume_unwind(original_panic);
    }
}

#[test]
fn requires_start_before_spawning_and_propagates_nonzero_exit() {
    let (mut unstarted, mut socket) = worker(&temporary_cwd(), "exit 17");
    send(&mut socket, json!({"op":"stop"}));
    let mut byte = [0];
    assert_eq!(socket.read(&mut byte).unwrap(), 0);
    assert!(!unstarted.finish());

    let (mut child, mut socket) = worker(&temporary_cwd(), "pwd; printf err >&2; exit 17");
    start(&mut socket);
    let (output, page) = drain(&mut socket);
    assert_eq!(output, format!("{}\nerr", temporary_cwd()));
    assert_eq!(page["exit_code"], 17);
    assert_eq!(page["signal"], Value::Null);
    assert_eq!(
        call(&mut socket, json!({"op":"stop"})).0,
        json!({"type":"stopped","exit_code":17,"signal":null})
    );
    assert!(child.finish());
}

#[test]
fn stdin_is_ordered_and_duplicate_payload_is_not_replayed() {
    let (mut child, mut socket) = worker(&temporary_cwd(), "cat");
    start(&mut socket);
    let write = json!({"op":"write","seq":0,"text":"line 雪\0\n"});
    let ack = json!({"type":"ack","seq":0});
    assert_eq!(call(&mut socket, write.clone()).0, ack);
    assert_eq!(call(&mut socket, write).0, ack);
    assert_eq!(
        call(&mut socket, json!({"op":"write","seq":0,"text":"wrong"})).0["error"],
        "invalid_sequence"
    );
    let eof = json!({"op":"eof","seq":1});
    assert_eq!(
        call(&mut socket, eof.clone()).0,
        json!({"type":"ack","seq":1})
    );
    assert_eq!(call(&mut socket, eof).0, json!({"type":"ack","seq":1}));
    assert_eq!(
        call(&mut socket, json!({"op":"write","seq":2,"text":"wrong"})).0["error"],
        "input_closed"
    );
    let (output, page) = drain(&mut socket);
    assert_eq!(output, "line 雪\0\n");
    assert_eq!(page["exit_code"], 0);
    assert_eq!(page["accepted_seq"], 1);
    assert_eq!(page["delivered_seq"], 1);
    assert_eq!(page["input_error"], Value::Null);
    assert_eq!(
        call(&mut socket, json!({"op":"eof","seq":1})).0,
        json!({"type":"ack","seq":1})
    );
    drop(socket);
    assert!(child.finish());
}

#[test]
fn escaped_output_is_paged_and_old_cursor_reports_loss() {
    let (mut child, mut socket) = worker(
        &temporary_cwd(),
        "head -c 70000 /dev/zero; printf '\\342'; sleep 0.05; printf '\\230\\203'; printf '\\377'",
    );
    start(&mut socket);
    let deadline = Instant::now() + Duration::from_secs(5);
    let (page, size) = loop {
        let result = call(&mut socket, json!({"op":"read","cursor":0,"limit":16384}));
        if result.0["output_closed"] == true {
            break result;
        }
        assert!(Instant::now() < deadline);
        sleep(Duration::from_millis(10));
    };
    assert_eq!(page["lost_before"], 4468);
    assert_eq!(page["cursor"], 4468);
    assert!(size > 26000);
    assert!(page["next_cursor"].as_u64().unwrap() - 4468 < 16384);
    let (output, status) = drain(&mut socket);
    assert!(output.starts_with(&"\0".repeat(65532)));
    assert_eq!(&output[65532..], "☃�");
    assert_eq!(status["next_cursor"], 70004);
    assert_eq!(status["exit_code"], 0);
    drop(socket);
    assert!(child.finish());
}

#[test]
fn replacement_characters_keep_their_source_width_across_read_pages() {
    // One invalid byte, a two-byte invalid prefix, a literal U+FFFD, and a three-byte prefix at EOF.
    let (mut child, mut socket) = worker(
        "/",
        "printf '\\377A\\342\\202B\\357\\277\\275C\\360\\237\\222'",
    );
    start(&mut socket);
    let (text, status) = drain(&mut socket);
    assert_eq!(text, "�A�B�C�");
    assert_eq!(status["next_cursor"], 12);
    for (cursor, expected) in [(0, "�A�"), (4, "B�"), (8, "C�")] {
        let (page, _) = call(&mut socket, json!({"op":"read","cursor":cursor,"limit":4}));
        assert_eq!(page["text"], expected);
        assert_eq!(page["next_cursor"], cursor + 4);
    }
    drop(socket);
    assert!(child.finish());
}

#[test]
fn disconnect_stops_active_child_even_with_backpressured_stdin() {
    let (mut child, mut socket) = worker(&temporary_cwd(), "printf '%s' \"$$\"; exec sleep 60");
    start(&mut socket);
    let deadline = Instant::now() + Duration::from_secs(5);
    let pid = loop {
        let (page, _) = call(&mut socket, json!({"op":"read","cursor":0}));
        if let Ok(pid) = page["text"].as_str().unwrap().parse::<libc::pid_t>() {
            break pid;
        }
        assert!(Instant::now() < deadline);
    };
    assert_eq!(
        call(
            &mut socket,
            json!({"op":"write","seq":0,"text":"x".repeat(16384)})
        )
        .0["type"],
        "ack"
    );
    socket.write_all(&[0, 0]).unwrap();
    drop(socket);
    assert!(child.finish());
    assert_eq!(unsafe { libc::kill(pid, 0) }, -1);
    assert_eq!(
        std::io::Error::last_os_error().raw_os_error(),
        Some(libc::ESRCH)
    );
}

#[test]
fn failed_stdin_delivery_is_visible_after_ack() {
    let (mut child, mut socket) =
        worker(&temporary_cwd(), "exec 0<&-; printf ready; exec sleep 60");
    start(&mut socket);
    let deadline = Instant::now() + Duration::from_secs(5);
    loop {
        let (page, _) = call(&mut socket, json!({"op":"read","cursor":0}));
        if page["text"] == "ready" {
            break;
        }
        assert!(Instant::now() < deadline);
        sleep(Duration::from_millis(10));
    }
    assert_eq!(
        call(&mut socket, json!({"op":"write","seq":0,"text":"x"})).0["type"],
        "ack"
    );
    loop {
        let (page, _) = call(&mut socket, json!({"op":"read","cursor":5}));
        assert_eq!(page["accepted_seq"], 0);
        assert_eq!(page["delivered_seq"], Value::Null);
        if page["input_error"] != Value::Null {
            assert_eq!(page["input_error"], json!({"seq":0,"error":"write_failed"}));
            break;
        }
        assert!(Instant::now() < deadline);
        sleep(Duration::from_millis(10));
    }
    assert_eq!(
        call(&mut socket, json!({"op":"stop"})).0["signal"],
        libc::SIGKILL
    );
    assert!(child.finish());
}

#[test]
fn slash_output_fits_android_http_result_envelope() {
    let (mut child, mut socket) = worker("/", "head -c 16384 /dev/zero | tr '\\000' '/'");
    start(&mut socket);
    let deadline = Instant::now() + Duration::from_secs(5);
    let page = loop {
        let (page, _) = call(&mut socket, json!({"op":"read","cursor":0,"limit":16384}));
        if page["output_closed"] == true {
            break page;
        }
        assert!(Instant::now() < deadline);
        sleep(Duration::from_millis(10));
    };
    // Android's JSONObject also escapes each slash when it forwards the page.
    let envelope = serde_json::to_string(&json!({
        "session":"a".repeat(32), "id":"b".repeat(32), "outcome":"completed", "process_result":page,
    }))
    .unwrap()
    .replace('/', "\\/");
    assert!(
        envelope.len() < 32 * 1024,
        "HTTP result needs {} bytes",
        envelope.len()
    );
    let (text, page) = drain(&mut socket);
    assert_eq!(text, "/".repeat(16384));
    assert_eq!(page["next_cursor"], 16384);
    drop(socket);
    assert!(child.finish());
}

#[test]
fn exited_process_rejects_new_input_and_eof() {
    let (mut child, mut socket) = worker("/", "exit 0");
    start(&mut socket);
    let (_, status) = drain(&mut socket);
    assert_eq!(status["exit_code"], 0);
    assert_eq!(status["accepted_seq"], Value::Null);
    for request in [
        json!({"op":"write","seq":0,"text":""}),
        json!({"op":"eof","seq":0}),
    ] {
        assert_eq!(
            call(&mut socket, request).0,
            json!({"type":"error","error":"input_closed"})
        );
    }
    let (page, _) = call(&mut socket, json!({"op":"read","cursor":0}));
    assert_eq!(page["accepted_seq"], Value::Null);
    assert_eq!(page["delivered_seq"], Value::Null);
    drop(socket);
    assert!(child.finish());
}

#[test]
fn captured_stdout_and_stderr_are_write_only() {
    let (mut child, mut socket) = worker(
        "/",
        "exec python3 -c 'import fcntl, os; print(*(fcntl.fcntl(fd, fcntl.F_GETFL) & os.O_ACCMODE for fd in (1, 2)))'",
    );
    start(&mut socket);
    let (output, page) = drain(&mut socket);
    assert_eq!(page["exit_code"], 0);
    assert_eq!(output, "1 1\n");
    drop(socket);
    assert!(child.finish());
}

#[test]
fn finished_worker_releases_itself_after_one_snapshot_without_controller_reads() {
    let (mut worker, mut control, mut terminal) = terminal_worker(
        "printf retained; printf '\\360\\237\\230\\200\\377\\342\\202\\357\\277\\275\\342\\202\\254'; exit 17",
    );
    start(&mut control);
    assert_eq!(expect_terminal(&mut terminal), (1, 17));
    let (snapshot, _) = call(&mut control, json!({"op":"take_output"}));
    assert_eq!(snapshot["type"], "snapshot");
    assert_eq!(snapshot["text"], "retained😀���€");
    assert_eq!(snapshot["replacement_widths"], "123");
    assert_eq!(snapshot["lost_before"], 0);
    assert_eq!(snapshot["exit_code"], 17);
    assert!(worker.finish());
    assert_eq!(control.read(&mut [0; 1]).unwrap(), 0);
}

#[test]
fn snapshot_transfers_the_full_maximum_ring_with_json_expansion() {
    let (mut worker, mut control, mut terminal) =
        terminal_worker("head -c 70000 /dev/zero; printf '\\377\\342\\202\\357\\277\\275'; exit 4");
    start(&mut control);
    assert_eq!(expect_terminal(&mut terminal), (1, 4));
    send(&control, json!({"op":"take_output"}));
    let (snapshot, encoded) = receive_frame(&control, 400 * 1024);
    assert!(encoded > 6 * (65536 - 6));
    let output = snapshot["text"].as_str().unwrap();
    assert!(output.starts_with(&"\0".repeat(65536 - 6)));
    assert_eq!(&output[65536 - 6..], "���");
    assert_eq!(snapshot["replacement_widths"], "123");
    assert_eq!(snapshot["lost_before"], 4470);
    assert!(worker.finish());
}

#[test]
fn snapshot_settles_accepted_input_before_transferring_the_result() {
    let (mut worker, mut control, mut terminal) =
        terminal_worker("read -r line; printf '%s' \"$line\"; exit 9");
    start(&mut control);
    assert_eq!(
        call(
            &mut control,
            json!({"op":"write","seq":0,"text":"written\n"})
        )
        .0["type"],
        "ack"
    );
    assert_eq!(expect_terminal(&mut terminal), (1, 9));
    let (snapshot, _) = call(&mut control, json!({"op":"take_output"}));
    assert_eq!(snapshot["accepted_seq"], 0);
    assert_eq!(snapshot["delivered_seq"], 0);
    assert_eq!(snapshot["input_error"], Value::Null);
    assert_eq!(snapshot["text"], "written");
    assert!(worker.finish());
}
