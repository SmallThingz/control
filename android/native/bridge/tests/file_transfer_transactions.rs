#![cfg(any(target_os = "android", target_os = "linux"))]

use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{
    cell::Cell,
    fs,
    io::{self, Read, Write},
    net::{Ipv4Addr, TcpListener, TcpStream},
    os::unix::{
        fs::{MetadataExt, PermissionsExt, symlink},
        process::{CommandExt, ExitStatusExt},
    },
    path::{Path, PathBuf},
    process::{Child, Command, Output, Stdio},
    thread,
    time::{Duration, Instant},
};

const TIMEOUT: Duration = Duration::from_secs(4);
const CHUNK: usize = 32 * 1024;
const ORIGINAL: &[u8] = b"original binary \x00\xff";
const REPLACEMENT: &[u8] = b"replacement binary \x00\xfe";

thread_local! { static FORCE_NAMED_STAGE: Cell<bool> = const { Cell::new(false) }; }

fn with_named_staging(test: impl FnOnce()) {
    struct Restore(bool);
    impl Drop for Restore {
        fn drop(&mut self) {
            FORCE_NAMED_STAGE.set(self.0);
        }
    }
    let _restore = Restore(FORCE_NAMED_STAGE.replace(true));
    test();
}

// The child executes the unmodified production helper. Its kernel filter
// returns the same errno as Android shared storage for O_TMPFILE only; normal
// openat, renameat2, networking, and file/directory fsync remain real syscalls.
// There is no environment switch or test mode in the production executable.
fn reject_tmpfile() -> io::Result<()> {
    let stmt = |code, k| libc::sock_filter {
        code,
        jt: 0,
        jf: 0,
        k,
    };
    let mut filter = [
        stmt((libc::BPF_LD | libc::BPF_W | libc::BPF_ABS) as u16, 0),
        libc::sock_filter {
            code: (libc::BPF_JMP | libc::BPF_JEQ | libc::BPF_K) as u16,
            jt: 0,
            jf: 3,
            k: libc::SYS_openat as u32,
        },
        stmt(
            (libc::BPF_LD | libc::BPF_W | libc::BPF_ABS) as u16,
            if cfg!(target_endian = "little") {
                32
            } else {
                36
            },
        ),
        stmt(
            (libc::BPF_ALU | libc::BPF_AND | libc::BPF_K) as u16,
            libc::O_TMPFILE as u32,
        ),
        libc::sock_filter {
            code: (libc::BPF_JMP | libc::BPF_JEQ | libc::BPF_K) as u16,
            jt: 1,
            jf: 0,
            k: libc::O_TMPFILE as u32,
        },
        stmt(
            (libc::BPF_RET | libc::BPF_K) as u16,
            libc::SECCOMP_RET_ALLOW,
        ),
        stmt(
            (libc::BPF_RET | libc::BPF_K) as u16,
            libc::SECCOMP_RET_ERRNO | libc::EOPNOTSUPP as u32,
        ),
    ];
    let program = libc::sock_fprog {
        len: filter.len() as u16,
        filter: filter.as_mut_ptr(),
    };
    if unsafe { libc::prctl(libc::PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) } != 0
        || unsafe { libc::prctl(libc::PR_SET_SECCOMP, libc::SECCOMP_MODE_FILTER, &program) } != 0
    {
        return Err(io::Error::last_os_error());
    }
    Ok(())
}

fn helper() -> HelperChild {
    let mut command = Command::new(env!("CARGO_BIN_EXE_phone-files"));
    command.stdin(Stdio::piped()).stdout(Stdio::piped());
    if FORCE_NAMED_STAGE.get() {
        unsafe {
            command.pre_exec(reject_tmpfile);
        }
    }
    HelperChild(Some(command.spawn().unwrap()))
}

struct HelperChild(Option<Child>);

impl std::ops::Deref for HelperChild {
    type Target = Child;
    fn deref(&self) -> &Child {
        self.0.as_ref().unwrap()
    }
}

impl std::ops::DerefMut for HelperChild {
    fn deref_mut(&mut self) -> &mut Child {
        self.0.as_mut().unwrap()
    }
}

impl HelperChild {
    fn wait_with_output(mut self) -> io::Result<Output> {
        let deadline = Instant::now() + TIMEOUT;
        while self.try_wait()?.is_none() {
            assert!(Instant::now() < deadline, "helper did not terminate");
            thread::sleep(Duration::from_millis(10));
        }
        self.0.take().unwrap().wait_with_output()
    }
}

impl Drop for HelperChild {
    fn drop(&mut self) {
        // An assertion/timeout must not leave a helper holding the directory
        // lock, an anonymous inode or its transport socket after this test.
        if let Some(child) = &mut self.0 {
            let _ = child.kill();
            let _ = child.wait();
        }
    }
}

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

    fn wait_for_anonymous_stage(&self, child: &mut HelperChild, minimum_length: u64) {
        self.wait_for_stage(child, minimum_length, 0);
    }

    fn wait_for_stage(&self, child: &mut HelperChild, minimum_length: u64, links: u64) {
        let deadline = Instant::now() + TIMEOUT;
        loop {
            let descriptors = fs::read_dir(format!("/proc/{}/fd", child.id())).unwrap();
            if descriptors.filter_map(Result::ok).any(|entry| {
                fs::metadata(entry.path()).is_ok_and(|metadata| {
                    metadata.is_file()
                        && metadata.nlink() == links
                        && metadata.len() >= minimum_length
                        && metadata.blocks() > 0
                })
            }) {
                return;
            }
            assert!(
                child.try_wait().unwrap().is_none(),
                "helper exited before staging data"
            );
            assert!(
                Instant::now() < deadline,
                "helper never wrote the expected staging file"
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
    let (child, mut stream) = start_transfer(kind, path, expected, deadline);
    let exchange_result = exchange(&mut stream);
    drop(stream);
    let output = child.wait_with_output().unwrap();
    assert!(output.status.success());
    let report: Value = serde_json::from_slice(&output.stdout).unwrap();
    assert_eq!(report["uid"], unsafe { libc::geteuid() });
    assert_eq!(report["op"], kind);
    (report, exchange_result)
}

fn start_transfer(
    kind: &str,
    path: &Path,
    expected: Option<&str>,
    deadline: u64,
) -> (HelperChild, TcpStream) {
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
    let mut child = helper();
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
    (child, stream)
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
            // Approval is requested only after staging the full payload. Change
            // the destination then, so this exercises final revalidation.
            send_frame(stream, REPLACEMENT, &digest);
            await_commit_request(stream).unwrap();
            let competing = sandbox.0.join("competing.bin");
            fs::write(&competing, b"independent writer").unwrap();
            fs::rename(competing, &path).unwrap();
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
fn killed_incomplete_uploads_leave_no_named_staging_files_or_destination_changes() {
    let sandbox = Sandbox::new();
    let path = sandbox.0.join("destination.bin");
    fs::write(&path, ORIGINAL).unwrap();
    let expected = format!("{:x}", Sha256::digest(ORIGINAL));
    let chunk = [0x5a; CHUNK];
    // Exercise repeated interrupted 100 MiB-cap transfers, including one that
    // has allocated nearly the entire allowed payload. /proc observes an
    // actual open, unlinked, allocated inode before SIGKILL (not just a sender
    // buffer). Once the child is reaped no descriptor or name retains it.
    for bytes in [96, 8, 8, 8].map(|mib| mib * 1024 * 1024) {
        let (mut child, mut stream) = start_transfer("upload", &path, Some(&expected), u64::MAX);
        for _ in 0..bytes / CHUNK {
            send_chunk(&mut stream, &chunk);
        }
        sandbox.wait_for_anonymous_stage(&mut child, bytes as u64);
        sandbox.assert_only("destination.bin");
        child.kill().unwrap();
        let output = child.wait_with_output().unwrap();
        assert_eq!(output.status.signal(), Some(libc::SIGKILL));
        assert!(
            output.stdout.is_empty(),
            "a killed transfer must not claim success"
        );
        drop(stream);
        sandbox.assert_only("destination.bin");
        assert_eq!(fs::read(&path).unwrap(), ORIGINAL);
    }
}

#[test]
fn killed_upload_awaiting_approval_leaves_no_named_stage() {
    let sandbox = Sandbox::new();
    let path = sandbox.0.join("destination.bin");
    let (mut child, mut stream) = start_transfer("upload", &path, Some("missing"), u64::MAX);
    send_frame(&mut stream, REPLACEMENT, &Sha256::digest(REPLACEMENT));
    await_commit_request(&mut stream).unwrap();
    sandbox.wait_for_anonymous_stage(&mut child, REPLACEMENT.len() as u64);
    assert_eq!(fs::read_dir(&sandbox.0).unwrap().count(), 0);
    child.kill().unwrap();
    assert_eq!(child.wait().unwrap().signal(), Some(libc::SIGKILL));
    assert_eq!(fs::read_dir(&sandbox.0).unwrap().count(), 0);
}

#[test]
fn upload_cannot_replace_a_symlink_introduced_before_approval() {
    for initially_present in [false, true] {
        let sandbox = Sandbox::new();
        let path = sandbox.0.join("destination.bin");
        let target = sandbox.0.join("untouched.bin");
        fs::write(&target, b"unrelated").unwrap();
        let expected = if initially_present {
            fs::write(&path, ORIGINAL).unwrap();
            format!("{:x}", Sha256::digest(ORIGINAL))
        } else {
            "missing".to_owned()
        };
        let result = upload(&path, &expected, |stream| {
            send_frame(stream, REPLACEMENT, &Sha256::digest(REPLACEMENT));
            await_commit_request(stream).unwrap();
            if initially_present {
                fs::remove_file(&path).unwrap();
            }
            symlink(&target, &path).unwrap();
            stream.write_all(&[1]).unwrap();
        });
        assert_eq!(result["error"], "changed");
        assert!(fs::symlink_metadata(&path).unwrap().is_symlink());
        assert_eq!(fs::read(&target).unwrap(), b"unrelated");
        assert_eq!(fs::read_dir(&sandbox.0).unwrap().count(), 2);
    }
}

#[test]
fn named_staging_fallback_preserves_upload_failure_and_guard_contracts() {
    with_named_staging(|| {
        interrupted_corrupt_or_unapproved_upload_preserves_the_destination();
        guarded_upload_replaces_file_and_preserves_its_mode();
        upload_keeps_a_destination_an_independent_writer_changed_during_transfer();
        final_approval_after_deadline_preserves_original();
        upload_cannot_replace_a_symlink_introduced_before_approval();
    });
}

#[test]
fn named_staging_fallback_round_trips_binary_bytes_and_hashes() {
    with_named_staging(|| {
        let sandbox = Sandbox::new();
        let path = sandbox.0.join("destination.bin");
        let payload = [0, 0xff, 0xfe, b'a', b'\n', b'\r', 0x80, 0].repeat(128 * 1024);
        let digest = Sha256::digest(&payload);
        let result = upload(&path, "missing", |stream| {
            for chunk in payload.chunks(CHUNK) {
                send_chunk(stream, chunk);
            }
            stream.write_all(&[0; 4]).unwrap();
            stream.write_all(&digest).unwrap();
            await_commit_request(stream).unwrap();
            stream.write_all(&[1]).unwrap();
        });
        assert_eq!(result["status"], "ok");
        assert_eq!(result["sha256"], format!("{digest:x}"));
        assert_eq!(result["bytes"], payload.len());
        let (download, ()) = transfer("download", &path, None, u64::MAX, |stream| {
            let mut received = Vec::new();
            loop {
                let mut size = [0; 4];
                stream.read_exact(&mut size).unwrap();
                let size = u32::from_be_bytes(size) as usize;
                if size == 0 {
                    break;
                }
                assert!(size <= CHUNK && received.len() + size <= payload.len());
                let start = received.len();
                received.resize(start + size, 0);
                stream.read_exact(&mut received[start..]).unwrap();
            }
            let mut received_hash = [0; 32];
            stream.read_exact(&mut received_hash).unwrap();
            assert_eq!(received_hash.as_slice(), digest.as_slice());
            assert_eq!(received, payload);
        });
        assert_eq!(download["status"], "ok");
        assert_eq!(download["sha256"], result["sha256"]);
        assert_eq!(download["bytes"], result["bytes"]);
        sandbox.assert_only("destination.bin");
    });
}

#[test]
fn named_staging_fallback_preserves_text_write_patch_read_and_hash_guards() {
    with_named_staging(|| {
        let sandbox = Sandbox::new();
        let path = sandbox.0.join("text '😀'.txt");
        let request = |file: Value| {
            let mut child = helper();
            serde_json::to_writer(
                child.stdin.take().unwrap(),
                &json!({"uid": unsafe { libc::geteuid() }, "deadline": u64::MAX, "file": file}),
            )
            .unwrap();
            let output = child.wait_with_output().unwrap();
            assert!(output.status.success());
            serde_json::from_slice::<Value>(&output.stdout).unwrap()
        };
        let created = request(
            json!({"op":"write","path":path,"text":"first😀\n", "expected_sha256":"missing"}),
        );
        assert_eq!(created["status"], "ok");
        let patched = request(
            json!({"op":"patch","path":path,"old_text":"first","new_text":"second", "expected_sha256":created["sha256"]}),
        );
        assert_eq!(patched["status"], "ok");
        let read = request(json!({"op":"read","path":path}));
        assert_eq!(read["text"], "second😀\n");
        assert_eq!(read["sha256"], patched["sha256"]);
        let stale = request(
            json!({"op":"write","path":path,"text":"clobber", "expected_sha256":created["sha256"]}),
        );
        assert_eq!(stale["error"], "changed");
        assert_eq!(fs::read_to_string(&path).unwrap(), "second😀\n");
        sandbox.assert_only("text '😀'.txt");
    });
}

#[test]
fn killed_named_staging_fallback_documents_the_preexisting_orphan_limit() {
    with_named_staging(|| {
        let sandbox = Sandbox::new();
        let path = sandbox.0.join("destination.bin");
        fs::write(&path, ORIGINAL).unwrap();
        let expected = format!("{:x}", Sha256::digest(ORIGINAL));
        let (mut child, mut stream) = start_transfer("upload", &path, Some(&expected), u64::MAX);
        for _ in 0..16 {
            send_chunk(&mut stream, &[0x5a; CHUNK]);
        }
        sandbox.wait_for_stage(&mut child, 16 * CHUNK as u64, 1);
        child.kill().unwrap();
        assert_eq!(child.wait().unwrap().signal(), Some(libc::SIGKILL));
        assert_eq!(fs::read(&path).unwrap(), ORIGINAL);
        let stages: Vec<_> = fs::read_dir(&sandbox.0)
            .unwrap()
            .map(Result::unwrap)
            .filter(|entry| entry.file_name().to_string_lossy().starts_with(".rc-file-"))
            .collect();
        assert_eq!(stages.len(), 1, "named fallback is not claimed crash-clean");
        assert_eq!(stages[0].metadata().unwrap().len(), 16 * CHUNK as u64);
        // Sandbox owns this complete fixture directory and removes it on drop.
        // Production deliberately does not scavenge similarly named files.
    });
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
