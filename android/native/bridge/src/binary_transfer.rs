use base64::{engine::general_purpose::STANDARD, write::EncoderWriter};
use rmcp::model::{Resource, ResourceContents};
use sha2::{Digest, Sha256};
use std::{fs::File, io::Read, path::Path, time::Duration};
use subtle::ConstantTimeEq;

const PREFIX: &str = "control-file://snapshot/";
const TTL: Duration = Duration::from_secs(5 * 60);
const MIME: &str = "application/octet-stream";

fn hex64(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

fn tag(session: &str, nonce: &str) -> String {
    let mut digest = Sha256::new();
    digest.update(b"control-file-transfer-v1");
    digest.update(session);
    digest.update(nonce);
    format!("{:x}", digest.finalize())[..32].to_owned()
}

pub(crate) fn new_id(session: &str) -> String {
    let nonce = crate::state::random_id();
    format!("{nonce}{}", tag(session, &nonce))
}

pub(crate) fn belongs_to(id: &str, session: &str) -> bool {
    if !hex64(id) {
        return false;
    }
    let (nonce, proof) = id.split_at(32);
    bool::from(tag(session, nonce).as_bytes().ct_eq(proof.as_bytes()))
}

pub(crate) fn resource(id: &str, sha256: &str, name: &str, bytes: u64) -> Resource {
    Resource::new(format!("{PREFIX}{id}/{sha256}"), name.to_owned())
        .with_mime_type(MIME)
        .with_size(bytes)
}

pub(crate) fn resource_identity(uri: &str) -> Option<(&str, &str)> {
    let (id, sha256) = uri.strip_prefix(PREFIX)?.split_once('/')?;
    (hex64(id) && hex64(sha256)).then_some((id, sha256))
}

pub(crate) fn read_resource(
    files: &Path,
    session: &str,
    uri: &str,
    cancelled: impl Fn() -> bool,
) -> Option<ResourceContents> {
    use std::io::Write;
    let (id, sha256) = resource_identity(uri)?;
    if !belongs_to(id, session) || cancelled() {
        return None;
    }
    let (mut file, length) = verified_snapshot(files, id, crate::files::MAX_TRANSFER_BYTES)?;
    let mut encoded = Vec::with_capacity((length.div_ceil(3) * 4) as usize);
    let mut digest = Sha256::new();
    let mut count = 0u64;
    {
        let mut encoder = EncoderWriter::new(&mut encoded, &STANDARD);
        let mut chunk = [0u8; 32 * 1024];
        loop {
            if cancelled() {
                return None;
            }
            let consumed = file.read(&mut chunk).ok()?;
            if consumed == 0 {
                break;
            }
            count += consumed as u64;
            if count > length {
                return None;
            }
            digest.update(&chunk[..consumed]);
            encoder.write_all(&chunk[..consumed]).ok()?;
        }
        encoder.finish().ok()?;
    }
    if count != length || format!("{:x}", digest.finalize()) != sha256 {
        return None;
    }
    Some(
        ResourceContents::blob(String::from_utf8(encoded).ok()?, uri.to_owned())
            .with_mime_type(MIME),
    )
}

fn verified_snapshot(files: &Path, id: &str, cap: u64) -> Option<(File, u64)> {
    let file = open_snapshot(files, id)?;
    let metadata = file.metadata().ok()?;
    if !metadata.is_file()
        || metadata.len() > cap
        || metadata.modified().ok()?.elapsed().ok()? >= TTL
    {
        return None;
    }
    Some((file, metadata.len()))
}

pub(crate) fn read_snapshot(files: &Path, id: &str, sha256: &str, cap: u64) -> Option<Vec<u8>> {
    if !hex64(id) || !hex64(sha256) {
        return None;
    }
    let (file, length) = verified_snapshot(files, id, cap)?;
    let mut data = Vec::with_capacity(length as usize);
    file.take(cap + 1).read_to_end(&mut data).ok()?;
    if data.len() as u64 != length || format!("{:x}", Sha256::digest(&data)) != sha256 {
        return None;
    }
    Some(data)
}

#[cfg(unix)]
fn open_snapshot_directory(files: &Path) -> Option<File> {
    use std::{fs::OpenOptions, os::unix::fs::OpenOptionsExt};
    OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_DIRECTORY | libc::O_NOFOLLOW | libc::O_CLOEXEC)
        .open(files.join(".control-file-transfers"))
        .ok()
}

#[cfg(unix)]
fn open_snapshot(files: &Path, id: &str) -> Option<File> {
    use std::{
        ffi::CString,
        os::fd::{AsRawFd, FromRawFd},
    };
    let directory = open_snapshot_directory(files)?;
    let name = CString::new(id).ok()?;
    let fd = unsafe {
        libc::openat(
            directory.as_raw_fd(),
            name.as_ptr(),
            libc::O_RDONLY | libc::O_NOFOLLOW | libc::O_NONBLOCK | libc::O_CLOEXEC,
        )
    };
    (fd >= 0).then(|| unsafe { File::from_raw_fd(fd) })
}

#[cfg(unix)]
pub(crate) fn retire_snapshot(files: &Path, id: &str) {
    use std::{ffi::CString, os::fd::AsRawFd};
    if !hex64(id) {
        return;
    }
    if let Some((directory, name)) = open_snapshot_directory(files).zip(CString::new(id).ok()) {
        unsafe {
            libc::unlinkat(directory.as_raw_fd(), name.as_ptr(), 0);
        }
    }
}

#[cfg(not(unix))]
pub(crate) fn retire_snapshot(_: &Path, _: &str) {}

#[cfg(not(unix))]
fn open_snapshot(_: &Path, _: &str) -> Option<File> {
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use base64::Engine;

    #[test]
    fn transfer_id_is_random_and_bound_to_pairing() {
        let session = crate::state::random_id();
        let id = new_id(&session);
        assert_ne!(id, new_id(&session));
        assert!(belongs_to(&id, &session));
        assert!(!belongs_to(&id, &crate::state::random_id()));
        assert!(!belongs_to("../a", &session));
    }

    #[cfg(unix)]
    #[test]
    fn serves_only_verified_regular_unexpired_snapshots() {
        use std::fs::{self, FileTimes};
        use std::os::unix::fs::symlink;
        use std::time::SystemTime;
        let root = std::env::temp_dir().join(format!(
            "control-transfer-test-{}",
            crate::state::random_id()
        ));
        let directory = root.join(".control-file-transfers");
        fs::create_dir_all(&directory).unwrap();
        struct Cleanup(std::path::PathBuf);
        impl Drop for Cleanup {
            fn drop(&mut self) {
                let _ = std::fs::remove_dir_all(&self.0);
            }
        }
        let _cleanup = Cleanup(root.clone());
        let session = crate::state::random_id();
        let id = new_id(&session);
        let bytes = [0, 255, 13, 10, 128];
        let sha = format!("{:x}", Sha256::digest(bytes));
        let snapshot = directory.join(&id);
        fs::write(&snapshot, bytes).unwrap();
        let link = resource(&id, &sha, "fixture.bin", bytes.len() as u64);
        let contents =
            serde_json::to_value(read_resource(&root, &session, &link.uri, || false).unwrap())
                .unwrap();
        assert_eq!(
            STANDARD.decode(contents["blob"].as_str().unwrap()).unwrap(),
            bytes
        );
        assert!(read_resource(&root, "wrong pairing", &link.uri, || false).is_none());
        assert!(
            read_snapshot(
                &root,
                &id,
                &"0".repeat(64),
                crate::files::MAX_TRANSFER_BYTES
            )
            .is_none()
        );
        File::open(&snapshot)
            .unwrap()
            .set_times(
                FileTimes::new().set_modified(SystemTime::now() - TTL - Duration::from_secs(1)),
            )
            .unwrap();
        assert!(read_resource(&root, &session, &link.uri, || false).is_none());
        retire_snapshot(&root, &id);
        assert!(!snapshot.exists());
        let outside = root.join("unowned.bin");
        fs::write(&outside, bytes).unwrap();
        symlink(&outside, &snapshot).unwrap();
        assert!(read_resource(&root, &session, &link.uri, || false).is_none());
        retire_snapshot(&root, &id);
        assert_eq!(fs::read(&outside).unwrap(), bytes);
    }
}
