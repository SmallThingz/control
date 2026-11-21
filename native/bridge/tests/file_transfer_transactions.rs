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
    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
    listener.set_nonblocking(true).unwrap();
    let key = "1".repeat(64);
    let uid = unsafe { libc::geteuid() };
    let file = json!({
        "op": "transfer", "kind": "upload", "id": "2".repeat(64),
        "path": path, "expected_sha256": expected,
        "channel": {"port": listener.local_addr().unwrap().port(), "key": key.as_str()},
    });
    let mut child = Command::new(env!("CARGO_BIN_EXE_phone-files"))
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    serde_json::to_writer(
        child.stdin.take().unwrap(),
        &json!({"uid": uid, "deadline": u64::MAX, "file": file}),
    )
    .unwrap();
    let deadline = Instant::now() + TIMEOUT;
    let mut stream = loop {
        match listener.accept() {
            Ok((stream, _)) => break stream,
            Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                assert!(
                    child.try_wait().unwrap().is_none(),
                    "helper exited before handshake"
                );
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
    send(&mut stream);
    drop(stream);
    let output = child.wait_with_output().unwrap();
    assert!(output.status.success());
    let report: Value = serde_json::from_slice(&output.stdout).unwrap();
    assert_eq!(report["uid"], uid);
    assert_eq!(report["op"], "upload");
    report
}

fn send_frame(stream: &mut TcpStream, data: &[u8], digest: &[u8]) {
    stream
        .write_all(&(data.len() as u32).to_be_bytes())
        .unwrap();
    stream.write_all(data).unwrap();
    stream.write_all(&[0; 4]).unwrap();
    stream.write_all(digest).unwrap();
}

fn await_commit_request(stream: &mut TcpStream) {
    let mut ready = [0; 1];
    stream.read_exact(&mut ready).unwrap();
    assert_eq!(ready, [2]);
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
        await_commit_request(stream);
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
        await_commit_request(stream);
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
            await_commit_request(stream);
            stream.write_all(&[1]).unwrap();
        });
        assert_eq!(result["error"], "changed");
        assert_eq!(fs::read(&path).unwrap(), b"independent writer");
        sandbox.assert_only("destination.bin");
    }
}
