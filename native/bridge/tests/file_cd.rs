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

fn probe(cwd: &Path, path: &Path) -> Value {
    let uid = unsafe { libc::geteuid() };
    let message =
        json!({"uid": uid, "deadline": u64::MAX, "file": {"op": "cd", "path": path, "cwd": cwd}});
    let mut command = Command::new(env!("CARGO_BIN_EXE_phone-files"));
    command.stdin(Stdio::piped()).stdout(Stdio::piped());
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
    assert_eq!(report["op"], "cd");
    report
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
