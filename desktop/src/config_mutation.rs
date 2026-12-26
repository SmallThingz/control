//! Cooperating native configuration writers share a nonblocking, owned file
//! lock. It does not claim to constrain third-party editors or older binaries.
use std::os::unix::{
    fs::{MetadataExt, OpenOptionsExt},
    io::AsRawFd,
};
use std::{
    fs::{File, OpenOptions},
    io,
    path::Path,
};

pub(crate) struct ConfigMutation(File);
impl ConfigMutation {
    pub(crate) fn acquire(config: &Path) -> io::Result<Self> {
        let mut name = config.as_os_str().to_owned();
        name.push(".mutation-lock");
        let file = OpenOptions::new()
            .read(true)
            .write(true)
            .create(true)
            .mode(0o600)
            .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK | libc::O_CLOEXEC)
            .open(name)?;
        let meta = file.metadata()?;
        if !meta.is_file() || meta.uid() != unsafe { libc::geteuid() } || meta.mode() & 0o077 != 0 {
            return Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                "invalid configuration lock",
            ));
        }
        if unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) } != 0 {
            return Err(io::Error::last_os_error());
        }
        Ok(Self(file))
    }
}
impl Drop for ConfigMutation {
    fn drop(&mut self) {
        unsafe {
            libc::flock(self.0.as_raw_fd(), libc::LOCK_UN);
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::symlink;
    #[test]
    fn ownership_busy_release_and_symlink_refusal() {
        let home = tempfile::tempdir().unwrap();
        let path = home.path().join("config.json");
        let first = ConfigMutation::acquire(&path).unwrap();
        assert!(ConfigMutation::acquire(&path).is_err());
        drop(first);
        drop(ConfigMutation::acquire(&path).unwrap());
        let lock = home.path().join("config.json.mutation-lock");
        std::fs::remove_file(&lock).unwrap();
        let target = home.path().join("sentinel");
        std::fs::write(&target, b"unchanged").unwrap();
        symlink(&target, &lock).unwrap();
        assert!(ConfigMutation::acquire(&path).is_err());
        assert_eq!(std::fs::read(target).unwrap(), b"unchanged");
    }
}
