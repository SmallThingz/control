//! One configuration/state tree; never create product roots in the home directory.
use std::path::{Path, PathBuf};

pub fn config_root(home: &Path) -> PathBuf {
    home.join(".config").join("remote-control")
}

/// The retained Codex transport keeps separate state inside the same tree.
pub fn state_root(home: &Path) -> PathBuf {
    let root = config_root(home);
    if std::env::var_os("REMOTE_CONTROL_STATE_NAMESPACE").as_deref()
        == Some(std::ffi::OsStr::new("codex-free"))
    {
        root.join("codex-free")
    } else {
        root
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn default_root_is_a_single_standard_config_tree() {
        assert_eq!(
            config_root(Path::new("/users/alice")),
            PathBuf::from("/users/alice/.config/remote-control")
        );

    }
}
