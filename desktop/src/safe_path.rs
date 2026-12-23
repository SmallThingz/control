//! Filesystem path resolution. The working directory is a base, not an access boundary.

use std::path::{Component, Path, PathBuf};

/// Fold `.` and `..` segments lexically, keeping any root/prefix. Never walks
/// above the root; a leading `..` on a rooted path is dropped, matching how
/// `path.normalize` collapses traversal that would escape the anchor.
pub fn lexical_normalize(path: &Path) -> PathBuf {
    let mut out = PathBuf::new();
    for comp in path.components() {
        match comp {
            Component::Prefix(_) | Component::RootDir => out.push(comp.as_os_str()),
            Component::CurDir => {}
            Component::ParentDir => {
                // Pop the last *normal* component; never pop a root or prefix.
                let popped = matches!(out.components().next_back(), Some(Component::Normal(_)));
                if popped {
                    out.pop();
                } else if out.components().next().is_none() {
                    // Relative path with no anchor yet: preserve the `..`.
                    out.push("..");
                }
                // Otherwise (rooted, at the top) drop the `..`.
            }
            Component::Normal(seg) => out.push(seg),
        }
    }
    out
}

/// Resolve a path against the current working directory without restricting access.
/// Keep `..` intact: the OS must resolve symlinks before parent components.
/// Empty paths are accepted only for optional directory arguments.
pub fn resolve_safe_path(
    input_path: &str,
    work_dir: &Path,
    allow_empty: bool,
) -> Result<PathBuf, String> {
    if input_path.is_empty() && !allow_empty {
        return Err("Path must not be empty".to_string());
    }
    Ok(work_dir.join(input_path))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn wd() -> PathBuf {
        if cfg!(windows) {
            PathBuf::from("C:\\work\\project")
        } else {
            PathBuf::from("/work/project")
        }
    }

    #[test]
    fn resolves_relative_within() {
        let p = resolve_safe_path("src/main.rs", &wd(), false).unwrap();
        assert!(p.ends_with("src/main.rs"));
        assert!(p.starts_with(wd()));
    }

    #[test]
    fn empty_allowed_returns_workdir() {
        assert_eq!(
            resolve_safe_path("", &wd(), true).unwrap(),
            lexical_normalize(&wd())
        );
        assert!(resolve_safe_path("", &wd(), false).is_err());
    }

    #[test]
    fn allows_parent_paths() {
        assert_eq!(
            resolve_safe_path("../secret", &wd(), false).unwrap(),
            wd().join("../secret")
        );
        assert_eq!(
            resolve_safe_path("a/../../secret", &wd(), false).unwrap(),
            wd().join("a/../../secret")
        );
    }

    #[test]
    fn allows_workdir_itself() {
        assert!(resolve_safe_path(".", &wd(), false).is_ok());
    }

    #[test]
    fn absolute_outside_allowed() {
        let outside = if cfg!(windows) {
            "C:\\other\\x"
        } else {
            "/other/x"
        };
        assert_eq!(
            resolve_safe_path(outside, &wd(), false).unwrap(),
            PathBuf::from(outside)
        );
    }
}
