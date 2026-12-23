#![cfg(target_os = "linux")]

use phone_bridge::files::{FileRequest, FileResult};
use serde_json::{Value, json};
use std::fs;
use std::io::{self, Write};
use std::os::unix::fs::{PermissionsExt, symlink};
use std::os::unix::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

struct Sandbox(PathBuf);

impl Sandbox {
    fn new() -> Self {
        let scratch = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../.tmp");
        fs::create_dir_all(&scratch).unwrap();
        let sandbox = scratch.join(format!("cd-test-{:016x}", getrandom::u64().unwrap()));
        fs::create_dir(&sandbox).unwrap();
        Self(sandbox.canonicalize().unwrap())
    }
}

impl Drop for Sandbox {
    fn drop(&mut self) {
        fs::remove_dir_all(&self.0).unwrap();
    }
}

fn ordinary_command(program: &str) -> Command {
    let mut command = Command::new(program);
    // Some non-root build hosts inherit DAC override capabilities. Use the test UID's
    // ordinary permissions inside the helper without changing the parent process.
    unsafe {
        command.pre_exec(|| {
            let result = libc::prctl(
                libc::PR_CAP_AMBIENT,
                libc::PR_CAP_AMBIENT_CLEAR_ALL as libc::c_ulong,
                0 as libc::c_ulong,
                0 as libc::c_ulong,
                0 as libc::c_ulong,
            );
            if result == 0 {
                return Ok(());
            }
            let error = io::Error::last_os_error();
            if error.raw_os_error() == Some(libc::EINVAL) {
                Ok(())
            } else {
                Err(error)
            }
        });
    }
    command
}

fn run_helper(file: Value) -> Value {
    let uid = unsafe { libc::geteuid() };
    let message = json!({"uid": uid, "deadline": u64::MAX, "file": file});
    let mut command = ordinary_command(env!("CARGO_BIN_EXE_phone-files"));
    command.stdin(Stdio::piped()).stdout(Stdio::piped());
    let mut child = command.spawn().unwrap();
    child
        .stdin
        .take()
        .unwrap()
        .write_all(message.to_string().as_bytes())
        .unwrap();
    let output = child.wait_with_output().unwrap();
    assert!(output.status.success());
    let report: Value = serde_json::from_slice(&output.stdout).unwrap();
    assert_eq!(report["uid"], uid);
    assert_eq!(report["op"], file["op"]);
    report
}

fn probe(cwd: &Path, path: &Path) -> Value {
    run_helper(json!({"op": "cd", "path": path, "cwd": cwd}))
}

#[test]
fn resolves_relative_absolute_and_symlink_paths_physically() {
    let sandbox = Sandbox::new();
    let base = &sandbox.0;
    let child = base.join("child");
    let nested = child.join("nested");
    fs::create_dir_all(&nested).unwrap();
    symlink(&nested, base.join("link")).unwrap();

    let relative = probe(base, Path::new("child"));
    assert_eq!(relative["cwd"], json!(child));
    assert_eq!(probe(base, Path::new("link"))["cwd"], json!(nested));
    assert_eq!(probe(base, Path::new("link/.."))["cwd"], json!(child));
    assert_eq!(
        probe(&base.join("missing-base"), &nested)["cwd"],
        json!(nested)
    );
    let report: FileResult = serde_json::from_value(relative).unwrap();
    assert_eq!(report.physical_cwd(), child.to_str());
}

#[test]
fn rejects_file_missing_and_unsearchable_directories() {
    let sandbox = Sandbox::new();
    let base = &sandbox.0;
    fs::write(base.join("regular"), "text").unwrap();
    assert_eq!(
        probe(base, Path::new("regular"))["error"],
        "wrong_file_type"
    );
    assert_eq!(probe(base, Path::new("missing"))["error"], "not_found");
    let deleted = base.join("deleted");
    fs::create_dir(&deleted).unwrap();
    fs::remove_dir(&deleted).unwrap();
    assert_eq!(probe(&deleted, Path::new("."))["error"], "not_found");

    if unsafe { libc::geteuid() } != 0 {
        let restricted = base.join("restricted");
        fs::create_dir(&restricted).unwrap();
        fs::set_permissions(&restricted, fs::Permissions::from_mode(0o400)).unwrap();
        let report = probe(base, Path::new("restricted"));
        fs::set_permissions(&restricted, fs::Permissions::from_mode(0o700)).unwrap();
        assert_eq!(report["error"], "permission_denied");
        assert!(report.get("cwd").is_none());
    }
}

#[test]
fn accepts_only_physical_success_paths_and_mode_uids() {
    let request = FileRequest::Cd {
        path: "child".into(),
        cwd: "/base".into(),
    };
    assert!(request.valid("shizuku"));
    let result = |cwd: &str| {
        serde_json::from_value::<FileResult>(
            json!({"uid": 2000, "op": "cd", "status": "ok", "cwd": cwd}),
        )
        .unwrap()
    };
    assert!(result("/base/child").valid(&request, "shizuku"));
    assert!(result("/").valid(&request, "shizuku"));
    assert!(!result("base/child").valid(&request, "shizuku"));
    assert!(!result("/base/../child").valid(&request, "shizuku"));
    assert!(!result("/base/child").valid(&request, "root"));
}

#[test]
fn reads_named_file_without_directory_listing_permission() {
    if unsafe { libc::geteuid() } == 0 {
        return;
    }
    let sandbox = Sandbox::new();
    let directory = sandbox.0.join("search-only");
    let path = directory.join("known.txt");
    fs::create_dir(&directory).unwrap();
    fs::write(&path, "known file\n").unwrap();
    fs::set_permissions(&directory, fs::Permissions::from_mode(0o100)).unwrap();
    let direct_listing = ordinary_command("ls").arg(&directory).output().unwrap();
    let direct_read = ordinary_command("cat").arg(&path).output().unwrap();
    let helper_listing = run_helper(json!({"op": "list", "path": directory}));
    let helper_read = run_helper(json!({"op": "read", "path": path}));
    fs::set_permissions(&directory, fs::Permissions::from_mode(0o400)).unwrap();
    let without_search = run_helper(json!({"op": "read", "path": path}));
    fs::set_permissions(&directory, fs::Permissions::from_mode(0o700)).unwrap();
    assert!(!direct_listing.status.success());
    assert!(direct_read.status.success());
    assert_eq!(direct_read.stdout, b"known file\n");
    assert_eq!(helper_listing["error"], "permission_denied");
    assert_eq!(helper_read["status"], "ok", "helper receipt: {helper_read}");
    assert_eq!(helper_read["text"], "known file\n");
    assert_eq!(without_search["error"], "permission_denied");
}
