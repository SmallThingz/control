#![cfg(any(target_os = "android", target_os = "linux"))]

use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{
    fs,
    io::{self, Read, Write},
    net::{Ipv4Addr, TcpListener, TcpStream},
    os::unix::fs::PermissionsExt,
    path::{Path, PathBuf},
    process::{Command, Stdio},
    thread,
    time::{Duration, Instant},
};

const TIMEOUT: Duration = Duration::from_secs(4);
const CHUNK: usize = 32 * 1024;
const ORIGINAL: &[u8] = b"original binary \x00\xff";
const REPLACEMENT: &[u8] = b"replacement binary \x00\xfe";

struct Sandbox(PathBuf);

impl Sandbox {
    fn new() -> Self {
        let path = std::env::temp_dir().join(format!(
            "control-transfer-test-{:016x}",
            getrandom::u64().unwrap(),
        ));
        fs::create_dir(&path).unwrap();
        Self(path.canonicalize().unwrap())
    }

    fn wait_for_stage(&self) {
        let deadline = Instant::now() + TIMEOUT;
        loop {
            if fs::read_dir(&self.0).unwrap().any(|entry| {
                entry
                    .unwrap()
                    .file_name()
                    .to_string_lossy()
                    .starts_with(".rc-file-")
            }) {
                return;
            }
            assert!(
                Instant::now() < deadline,
                "helper never created a staging file"
            );
            thread::sleep(Duration::from_millis(10));
        }
    }

    fn assert_only(&self, expected: &str) {
        let names: Vec<_> = fs::read_dir(&self.0)
            .unwrap()
            .map(|entry| entry.unwrap().file_name())
            .collect();
        assert_eq!(names, [std::ffi::OsString::from(expected)]);
    }
}

impl Drop for Sandbox {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

fn upload(path: &Path, expected: &str, send: impl FnOnce(&mut TcpStream)) -> Value {
    transfer("upload", path, Some(expected), u64::MAX, send).0
}

fn transfer<T>(
    kind: &str,
    path: &Path,
    expected: Option<&str>,
    deadline: u64,
    exchange: impl FnOnce(&mut TcpStream) -> T,
) -> (Value, T) {
    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
    listener.set_nonblocking(true).unwrap();
    let key = "1".repeat(64);
    let uid = unsafe { libc::geteuid() };
    let mut file = json!({
        "op": "transfer", "kind": kind, "id": "2".repeat(64),
        "path": path,
        "channel": {"port": listener.local_addr().unwrap().port(), "key": key.as_str()},
    });
    if let Some(expected) = expected {
        file["expected_sha256"] = json!(expected);
    }
    let mut child = Command::new(env!("CARGO_BIN_EXE_phone-files"))
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    serde_json::to_writer(
        child.stdin.take().unwrap(),
        &json!({"uid": uid, "deadline": deadline, "file": file}),
    )
    .unwrap();
    let deadline = Instant::now() + TIMEOUT;
    let mut stream = loop {
        match listener.accept() {
            Ok((stream, _)) => break stream,
            Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                if child.try_wait().unwrap().is_some() {
                    let output = child.wait_with_output().unwrap();
                    panic!(
                        "helper exited before handshake ({}); helper report: {}",
                        output.status,
                        String::from_utf8_lossy(&output.stdout)
                    );
                }
                assert!(Instant::now() < deadline, "helper did not connect");
                thread::sleep(Duration::from_millis(10));
            }
            Err(error) => panic!("test listener: {error}"),
        }
    };
    stream.set_nonblocking(false).unwrap();
    stream.set_read_timeout(Some(TIMEOUT)).unwrap();
    stream.set_write_timeout(Some(TIMEOUT)).unwrap();
    let mut supplied = [0; 64];
    stream.read_exact(&mut supplied).unwrap();
    assert_eq!(supplied.as_slice(), key.as_bytes());
    stream.write_all(&[1]).unwrap();
    let exchange_result = exchange(&mut stream);
    drop(stream);
    let output = child.wait_with_output().unwrap();
    assert!(output.status.success());
    let report: Value = serde_json::from_slice(&output.stdout).unwrap();
    assert_eq!(report["uid"], uid);
    assert_eq!(report["op"], kind);
    (report, exchange_result)
}

fn send_frame(stream: &mut TcpStream, data: &[u8], digest: &[u8]) {
    send_chunk(stream, data);
    stream.write_all(&[0; 4]).unwrap();
    stream.write_all(digest).unwrap();
}

fn send_chunk(stream: &mut TcpStream, data: &[u8]) {
    stream
        .write_all(&(data.len() as u32).to_be_bytes())
        .unwrap();
    stream.write_all(data).unwrap();
}

fn boot_millis() -> u64 {
    let mut time = std::mem::MaybeUninit::uninit();
    assert_eq!(
        unsafe { libc::clock_gettime(libc::CLOCK_BOOTTIME, time.as_mut_ptr()) },
        0
    );
    let time = unsafe { time.assume_init() };
    time.tv_sec as u64 * 1000 + time.tv_nsec as u64 / 1_000_000
}

fn await_commit_request(stream: &mut TcpStream) -> io::Result<()> {
    let mut ready = [0; 1];
    stream.read_exact(&mut ready)?;
    if ready != [2] {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("expected approval request byte 2, got {}", ready[0]),
        ));
    }
    Ok(())
}

#[test]
fn interrupted_corrupt_or_unapproved_upload_preserves_the_destination() {
    let sandbox = Sandbox::new();
    let path = sandbox.0.join("destination.bin");
    fs::write(&path, ORIGINAL).unwrap();
    let expected = format!("{:x}", Sha256::digest(ORIGINAL));
    let interrupted = upload(&path, &expected, |stream| {
        sandbox.wait_for_stage();
        stream.write_all(&32u32.to_be_bytes()).unwrap();
        stream.write_all(b"truncated").unwrap();
    });
    assert_eq!(interrupted["status"], "error");
    assert_eq!(fs::read(&path).unwrap(), ORIGINAL);
    sandbox.assert_only("destination.bin");

    let corrupt = upload(&path, &expected, |stream| {
        send_frame(stream, REPLACEMENT, &[0; 32]);
    });
    assert_eq!(corrupt["error"], "changed");
    assert_eq!(fs::read(&path).unwrap(), ORIGINAL);
    sandbox.assert_only("destination.bin");

    let unapproved = upload(&path, &expected, |stream| {
        send_frame(stream, REPLACEMENT, &Sha256::digest(REPLACEMENT));
        await_commit_request(stream).unwrap();
        // Losing the approving side after staging must leave the destination unchanged.
    });
    assert_eq!(unapproved["status"], "error");
    assert_eq!(fs::read(&path).unwrap(), ORIGINAL);
    sandbox.assert_only("destination.bin");
}

#[test]
fn guarded_upload_replaces_file_and_preserves_its_mode() {
    let sandbox = Sandbox::new();
    let path = sandbox.0.join("destination.bin");
    fs::write(&path, ORIGINAL).unwrap();
    fs::set_permissions(&path, fs::Permissions::from_mode(0o640)).unwrap();
    let expected = format!("{:x}", Sha256::digest(ORIGINAL));
    let digest = Sha256::digest(REPLACEMENT);
    let result = upload(&path, &expected, |stream| {
        send_frame(stream, REPLACEMENT, &digest);
        await_commit_request(stream).unwrap();
        stream.write_all(&[1]).unwrap();
    });
    assert_eq!(result["status"], "ok");
    assert_eq!(result["bytes"], REPLACEMENT.len());
    assert_eq!(result["sha256"], format!("{digest:x}"));
    assert_eq!(fs::read(&path).unwrap(), REPLACEMENT);
    assert_eq!(
        fs::metadata(&path).unwrap().permissions().mode() & 0o777,
        0o640
    );
    sandbox.assert_only("destination.bin");
}

#[test]
fn upload_keeps_a_destination_an_independent_writer_changed_during_transfer() {
    let digest = Sha256::digest(REPLACEMENT);
    for initially_present in [false, true] {
        let sandbox = Sandbox::new();
        let path = sandbox.0.join("destination.bin");
        let expected = if initially_present {
            fs::write(&path, ORIGINAL).unwrap();
            format!("{:x}", Sha256::digest(ORIGINAL))
        } else {
            "missing".to_owned()
        };
        let result = upload(&path, &expected, |stream| {
            sandbox.wait_for_stage();
            let competing = sandbox.0.join("competing.bin");
            fs::write(&competing, b"independent writer").unwrap();
            fs::rename(competing, &path).unwrap();
            send_frame(stream, REPLACEMENT, &digest);
            await_commit_request(stream).unwrap();
            stream.write_all(&[1]).unwrap();
        });
        assert_eq!(result["error"], "changed");
        assert_eq!(fs::read(&path).unwrap(), b"independent writer");
        sandbox.assert_only("destination.bin");
    }
}

#[test]
fn final_approval_after_deadline_preserves_original() {
    let sandbox = Sandbox::new();
    let path = sandbox.0.join("destination.bin");
    fs::write(&path, ORIGINAL).unwrap();
    let expected = format!("{:x}", Sha256::digest(ORIGINAL));
    let deadline = boot_millis() + 2_000;
    let (result, exchange) = transfer("upload", &path, Some(&expected), deadline, |stream| {
        send_frame(stream, REPLACEMENT, &Sha256::digest(REPLACEMENT));
        await_commit_request(stream).map_err(|error| ("waiting for approval request", error))?;
        while let Some(remaining) = deadline.checked_sub(boot_millis()) {
            thread::sleep(Duration::from_millis(remaining + 1));
        }
        stream
            .write_all(&[1])
            .map_err(|error| ("sending late approval", error))
    });
    if let Err((phase, error)) = exchange {
        panic!("failed while {phase}: {error}; helper report: {result}");
    }
    assert_eq!(result["error"], "expired", "helper report: {result}");
    assert_eq!(fs::read(&path).unwrap(), ORIGINAL);
    sandbox.assert_only("destination.bin");
}

#[test]
fn active_binary_round_trip_exceeds_thirty_seconds_with_six_second_pauses() {
    let sandbox = Sandbox::new();
    let path = sandbox.0.join("destination.bin");
    let payload = [0, 0xff, 0xfe, 0x80, b'a', b'\n', b'\r', 0].repeat(128 * 1024);
    let digest = Sha256::digest(&payload);
    let start = Instant::now();
    let (uploaded, ()) = transfer(
        "upload",
        &path,
        Some("missing"),
        boot_millis() + 120_000,
        |stream| {
            for (index, chunk) in payload.chunks(CHUNK).enumerate() {
                if index % 5 == 0 && index > 0 {
                    thread::sleep(Duration::from_secs(6));
                }
                send_chunk(stream, chunk);
            }
            stream.write_all(&[0; 4]).unwrap();
            stream.write_all(&digest).unwrap();
            await_commit_request(stream).unwrap();
            stream.write_all(&[1]).unwrap();
        },
    );
    assert!(start.elapsed() > Duration::from_secs(30));
    assert_eq!(uploaded["status"], "ok");
    assert_eq!(uploaded["bytes"], payload.len());
    assert_eq!(uploaded["sha256"], format!("{digest:x}"));

    let (downloaded, ()) = transfer("download", &path, None, boot_millis() + 120_000, |stream| {
        let mut received = Vec::new();
        loop {
            let mut size = [0; 4];
            stream.read_exact(&mut size).unwrap();
            let size = u32::from_be_bytes(size) as usize;
            if size == 0 {
                break;
            }
            assert!(size <= CHUNK);
            let offset = received.len();
            assert!(offset + size <= payload.len());
            received.resize(offset + size, 0);
            stream.read_exact(&mut received[offset..]).unwrap();
        }
        let mut received_digest = [0; 32];
        stream.read_exact(&mut received_digest).unwrap();
        assert_eq!(received_digest.as_slice(), digest.as_slice());
        assert_eq!(received, payload);
    });
    assert_eq!(downloaded["status"], "ok");
    assert_eq!(downloaded["bytes"], payload.len());
    assert_eq!(downloaded["sha256"], format!("{digest:x}"));
    sandbox.assert_only("destination.bin");
}
