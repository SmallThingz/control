//! Local-only field transfers. Never return values, hashes of secrets, or OS errors.
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::os::unix::fs::{MetadataExt, OpenOptionsExt, PermissionsExt};
use std::{
    fs::{self, File, OpenOptions},
    io::{Read, Write},
    path::{Path, PathBuf},
};
use zeroize::Zeroizing;
const FAILURE: &str = "Private field transfer failed; inspect local permissions/origin and reconcile request status before retrying";
const LIMIT: u64 = 65536;
type Result<T> = std::result::Result<T, String>;

pub fn is_private(name: &str) -> bool {
    matches!(
        name,
        "private_fill"
            | "private_capture"
            | "private_import"
            | "private_export"
    )
}
fn origin(args: &Value) -> Result<&str> {
    let value = args["expected_origin"].as_str().ok_or(FAILURE)?;
    let url = url::Url::parse(value).map_err(|_| FAILURE)?;
    if url.scheme() != "https"
        || url.origin().ascii_serialization() != value
        || !url.username().is_empty()
        || url.password().is_some()
    {
        return Err(FAILURE.into());
    }
    Ok(value)
}
fn path(root: &Path, args: &Value) -> Result<PathBuf> {
    origin(args)?;
    let id = args["secret_id"].as_str().ok_or(FAILURE)?;
    if id.is_empty()
        || id.len() > 80
        || !id
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || b"_-".contains(&c))
    {
        return Err(FAILURE.into());
    }
    let dir = root.join("private-fields");
    match fs::create_dir(&dir) {
        Ok(()) => {
            fs::set_permissions(&dir, fs::Permissions::from_mode(0o700)).map_err(|_| FAILURE)?
        }
        Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {}
        Err(_) => return Err(FAILURE.into()),
    }
    let m = fs::symlink_metadata(&dir).map_err(|_| FAILURE)?;
    if !m.is_dir()
        || m.file_type().is_symlink()
        || m.uid() != unsafe { libc::geteuid() }
        || m.mode() & 0o077 != 0
    {
        return Err(FAILURE.into());
    }
    Ok(dir.join(format!("{id}.json")))
}
pub fn prepare(name: &str, args: &Value, root: &Path) -> Result<Value> {
    if !is_private(name) {
        return Ok(args.clone());
    }
    let p = path(root, args)?;
    let mut result = args.clone();
    if name == "private_fill" {
        let mut f = OpenOptions::new()
            .read(true)
            .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
            .open(p)
            .map_err(|_| FAILURE)?;
        let m = f.metadata().map_err(|_| FAILURE)?;
        if !m.is_file()
            || m.uid() != unsafe { libc::geteuid() }
            || m.mode() & 0o077 != 0
            || m.len() > LIMIT + 4096
        {
            return Err(FAILURE.into());
        }
        let mut bytes = Zeroizing::new(Vec::new());
        Read::by_ref(&mut f)
            .take(LIMIT + 4097)
            .read_to_end(&mut bytes)
            .map_err(|_| FAILURE)?;
        let mut stored: Value = serde_json::from_slice(&bytes).map_err(|_| FAILURE)?;
        if stored["origin"] != args["expected_origin"] {
            return Err(FAILURE.into());
        }
        let value = stored["value"].take();
        if !value
            .as_str()
            .is_some_and(|s| !s.is_empty() && s.len() <= LIMIT as usize)
        {
            return Err(FAILURE.into());
        }
        result["private_value"] = value;
    } else if name != "private_export" && p.exists() {
        return Err(
            "Private capture handle already exists; choose a new handle, never overwrite".into(),
        );
    }
    Ok(result)
}
pub fn finish(name: &str, args: &Value, result: &Value, root: &Path) -> Result<Value> {
    if name == "private_import" || name == "private_export" {
        if result["ready"] != true {
            return Err(FAILURE.into());
        }
        let raw = args["path"].as_str().ok_or(FAILURE)?;
        let p = Path::new(raw);
        if !p.is_absolute()
            || p.components()
                .any(|c| matches!(c, std::path::Component::ParentDir))
        {
            return Err(FAILURE.into());
        }
        // Explicit native paths: never guess a different file for a secret.
        for parent in p.ancestors().skip(1) {
            if fs::symlink_metadata(parent)
                .map_err(|_| FAILURE)?
                .file_type()
                .is_symlink()
            {
                return Err(FAILURE.into());
            }
        }
        if name == "private_import" {
            let mut file = OpenOptions::new()
                .read(true)
                .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
                .open(p)
                .map_err(|_| FAILURE)?;
            let m = file.metadata().map_err(|_| FAILURE)?;
            if !m.is_file()
                || m.uid() != unsafe { libc::geteuid() }
                || m.mode() & 0o077 != 0
                || m.len() > LIMIT
            {
                return Err(FAILURE.into());
            }
            let mut bytes = Zeroizing::new(Vec::new());
            Read::by_ref(&mut file)
                .take(LIMIT + 1)
                .read_to_end(&mut bytes)
                .map_err(|_| FAILURE)?;
            let value = std::str::from_utf8(&bytes).map_err(|_| FAILURE)?;
            return finish(
                "private_capture",
                args,
                &json!({"origin":args["expected_origin"],"private_value":value}),
                root,
            );
        }
        let m = fs::metadata(p.parent().ok_or(FAILURE)?).map_err(|_| FAILURE)?;
        if m.uid() != unsafe { libc::geteuid() } || m.mode() & 0o077 != 0 {
            return Err(FAILURE.into());
        }
        let secret = prepare("private_fill", args, root)?;
        let mut out = OpenOptions::new()
            .write(true)
            .create_new(true)
            .mode(0o600)
            .custom_flags(libc::O_NOFOLLOW)
            .open(p)
            .map_err(|_| FAILURE)?;
        out.write_all(secret["private_value"].as_str().ok_or(FAILURE)?.as_bytes())
            .and_then(|_| out.sync_all())
            .map_err(|_| FAILURE)?;
        return Ok(json!({"exported":true,"secret_id":args["secret_id"],"value_returned":false}));
    }
    if name == "private_fill" {
        if result["filled"] != true {
            return Err(FAILURE.into());
        }
        // A private handle is only a staging copy. Once the browser confirms
        // the fill, consume it so owner keys and OAuth client secrets are not
        // left indefinitely in bridge storage. Failed/uncertain fills retain
        // the handle for receipt reconciliation and explicit retry.
        fs::remove_file(path(root, args)?).map_err(|_| FAILURE)?;
        return Ok(json!({"filled":true,"secret_id":args["secret_id"],"value_returned":false}));
    }
    let value = result["private_value"].as_str().ok_or(FAILURE)?;
    if value.is_empty()
        || value.len() > LIMIT as usize
        || result["origin"] != args["expected_origin"]
    {
        return Err(FAILURE.into());
    }
    let p = path(root, args)?;
    let mut f = OpenOptions::new()
        .write(true)
        .create_new(true)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW)
        .open(&p)
        .map_err(|_| FAILURE)?;
    let bytes = Zeroizing::new(
        serde_json::to_vec(&json!({"origin":args["expected_origin"],"value":value}))
            .map_err(|_| FAILURE)?,
    );
    // Keep a failed partial write for explicit local reconciliation; never replay it.
    f.write_all(&bytes)
        .and_then(|_| f.sync_all())
        .map_err(|_| FAILURE)?;
    File::open(p.parent().ok_or(FAILURE)?)
        .and_then(|d| d.sync_all())
        .map_err(|_| FAILURE)?;
    Ok(json!({"captured":true,"secret_id":args["secret_id"],"value_returned":false}))
}

// The caller supplies byte identity, not file contents. Resolve the RD/native mount
// spelling by equality, never guess that identical path strings mean identical files.
pub fn upload_args(args: &Value) -> Result<Value> {
    let entries = args["local_files"]
        .as_array()
        .ok_or("Upload file identity missing; use updated Remote Control")?;
    if entries.is_empty() || entries.len() > 16 {
        return Err("Select 1-16 files".into());
    }
    let mut total = 0u64;
    let mut files = Vec::new();
    for entry in entries {
        let input = entry["path"].as_str().ok_or("Invalid upload path")?;
        let size = entry["size"].as_u64().ok_or("Invalid upload size")?;
        total = total.checked_add(size).ok_or("Upload size overflow")?;
        if total > 128 * 1024 * 1024 {
            return Err("Upload exceeds 128 MiB total limit".into());
        }
        let path = Path::new(input);
        if !path.is_absolute()
            || path
                .components()
                .any(|p| matches!(p, std::path::Component::ParentDir))
        {
            return Err("Absolute upload path required".into());
        }
        let mut candidates = vec![path.to_path_buf()];
        if args["native_exact_paths"] != true {
            if let Ok(p) = path.strip_prefix("/mnt/ogroot") {
                candidates.insert(0, Path::new("/").join(p));
            }
            if let Ok(p) = path.strip_prefix("/home/a") {
                candidates.push(Path::new("/home/a/projects/podman").join(p));
            }
        }
        let mut found = None;
        for candidate in candidates {
            let Ok(mut f) = OpenOptions::new()
                .read(true)
                .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
                .open(&candidate)
            else {
                continue;
            };
            let Ok(m) = f.metadata() else { continue };
            if !m.is_file() || m.len() != size {
                continue;
            }
            let mut hash = Sha256::new();
            let mut buf = [0u8; 65536];
            let mut count = 0u64;
            loop {
                let n = f.read(&mut buf).map_err(|_| "Upload read failed")?;
                if n == 0 {
                    break;
                }
                count += n as u64;
                if count > size {
                    break;
                }
                hash.update(&buf[..n]);
            }
            if count == size
                && format!("{:x}", hash.finalize()) == entry["sha256"].as_str().unwrap_or("")
            {
                found = Some(candidate);
                break;
            }
        }
        files.push(found.ok_or("Upload source is changed or not visible to the native browser; keep the original file available")?);
    }
    let mut out = args.clone();
    out.as_object_mut().unwrap().remove("local_files");
    out.as_object_mut().unwrap().remove("paths");
    out.as_object_mut().unwrap().remove("native_exact_paths");
    out["native_files"] = json!(files);
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn temp() -> tempfile::TempDir {
        let p = Path::new(env!("CARGO_MANIFEST_DIR")).join(".tmp");
        fs::create_dir_all(&p).unwrap();
        tempfile::tempdir_in(p).unwrap()
    }
    fn args() -> Value {
        json!({"secret_id":"test-secret","expected_origin":"https://example.com"})
    }
    #[test]
    fn private_roundtrip_and_no_echo() {
        let t = temp();
        let a = args();
        let raw = json!({"origin":"https://example.com","private_value":"fixture-secret"});
        let safe = finish("private_capture", &a, &raw, t.path()).unwrap();
        assert!(!safe.to_string().contains("fixture-secret"));
        let outbound = prepare("private_fill", &a, t.path()).unwrap();
        assert_eq!(outbound["private_value"], "fixture-secret");
        assert!(finish("private_capture", &a, &raw, t.path()).is_err());
        assert!(
            !finish(
                "private_fill",
                &a,
                &json!({"filled":true,"leak":"fixture-secret"}),
                t.path()
            )
            .unwrap()
            .to_string()
            .contains("fixture-secret")
        );
        assert!(
            !t.path().join("private-fields/test-secret.json").exists(),
            "completed private fills must consume staged credentials"
        );
        assert!(
            prepare("private_fill", &a, t.path()).is_err(),
            "a completed handle may not be replayed"
        );
        // A new capture may reuse an already-consumed handle name.
        assert!(finish("private_capture", &a, &raw, t.path()).is_ok());
    }
    #[test]
    fn failed_private_fill_preserves_staging_handle_for_reconciliation() {
        let t = temp();
        let a = args();
        finish(
            "private_capture",
            &a,
            &json!({"origin":"https://example.com","private_value":"fixture-secret"}),
            t.path(),
        )
        .unwrap();
        assert!(finish("private_fill", &a, &json!({"filled":false}), t.path()).is_err());
        assert_eq!(prepare("private_fill", &a, t.path()).unwrap()["private_value"], "fixture-secret");
        let safe = finish("private_fill", &a, &json!({"filled":true}), t.path()).unwrap();
        assert_eq!(safe["value_returned"], false);
        assert!(!t.path().join("private-fields/test-secret.json").exists());
    }
    #[test]
    fn origin_permissions_and_redirects_fail_closed() {
        let t = temp();
        let a = args();
        finish(
            "private_capture",
            &a,
            &json!({"origin":"https://example.com","private_value":"fixture-secret"}),
            t.path(),
        )
        .unwrap();
        let mut wrong = a.clone();
        wrong["expected_origin"] = json!("https://other.example");
        assert!(prepare("private_fill", &wrong, t.path()).is_err());
        let p = t.path().join("private-fields/test-secret.json");
        fs::set_permissions(p, fs::Permissions::from_mode(0o644)).unwrap();
        assert!(prepare("private_fill", &a, t.path()).is_err());
        wrong["secret_id"] = json!("../escape");
        assert!(prepare("private_capture", &wrong, t.path()).is_err());
    }
    #[test]
    fn file_transfers_preserve_exact_bytes_and_refuse_overwrite_or_symlinks() {
        let t = temp();
        fs::set_permissions(t.path(), fs::Permissions::from_mode(0o700)).unwrap();
        let source = t.path().join("source");
        fs::write(&source, "synthetic-password\n").unwrap();
        fs::set_permissions(&source, fs::Permissions::from_mode(0o600)).unwrap();
        let mut a = args();
        a["path"] = json!(source);
        let safe = finish("private_import", &a, &json!({"ready":true}), t.path()).unwrap();
        assert!(!safe.to_string().contains("synthetic-password"));
        a["path"] = json!(t.path().join("export"));
        finish("private_export", &a, &json!({"ready":true}), t.path()).unwrap();
        assert_eq!(
            fs::read(t.path().join("export")).unwrap(),
            b"synthetic-password\n"
        );
        assert!(finish("private_export", &a, &json!({"ready":true}), t.path()).is_err());
        let link = t.path().join("link");
        std::os::unix::fs::symlink(&source, &link).unwrap();
        a["secret_id"] = json!("new-handle");
        a["path"] = json!(link);
        assert!(finish("private_import", &a, &json!({"ready":true}), t.path()).is_err());
        fs::set_permissions(&source, fs::Permissions::from_mode(0o644)).unwrap();
        a["path"] = json!(source);
        assert!(finish("private_import", &a, &json!({"ready":true}), t.path()).is_err());
    }
    #[test]
    fn upload_matches_bytes_and_rejects_change() {
        let t = temp();
        let p = t.path().join("fixture.txt");
        fs::write(&p, b"test").unwrap();
        let a = json!({"local_files":[{"path":p,"size":4,"sha256":format!("{:x}",Sha256::digest(b"test"))}]});
        assert_eq!(upload_args(&a).unwrap()["native_files"][0], json!(p));
        fs::write(&p, b"evil").unwrap();
        assert!(upload_args(&a).is_err());
    }
}
