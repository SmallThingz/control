//! Lexical admission only. The executing helper must confine filesystem lookup
//! beneath the selected root, including symlink resolution.
#[derive(Clone, Copy, Debug, Eq, PartialEq, serde::Serialize)]
#[serde(rename_all = "lowercase")]
pub(crate) enum Scope {
    Termux,
    Control,
    Shared,
}

#[derive(Debug, Eq, PartialEq)]
pub(crate) struct Destination {
    pub scope: Scope,
    pub root: String,
    pub path: String,
}

fn suffix<'a>(path: &'a str, base: &str) -> Option<&'a str> {
    let rest = path.strip_prefix(base)?;
    (rest.is_empty() || rest.starts_with('/')).then_some(rest)
}

pub(crate) fn managed_namespace(path: &str) -> bool {
    fn managed(parts: &[&str]) -> bool {
        match parts {
            ["sdcard", ..]
            | ["storage", "emulated", ..]
            | ["storage", "self", "primary", ..]
            | ["data", "media", ..]
            | ["mnt", "user" | "runtime" | "pass_through", ..] => true,
            ["data", "data", pkg, "files", ..] | ["data", "user", _, pkg, "files", ..] => matches!(
                *pkg,
                "com.termux"
                    | "app.smallthingz.control"
                    | "app.smallthingz.control.diagnostic"
                    | "app.smallthingz.control.uiqa.cloud"
            ),
            _ => false,
        }
    }

    let mut parts = Vec::new();
    for part in path.split('/') {
        match part {
            "" | "." => continue,
            ".." => {
                parts.pop();
            }
            component => parts.push(component),
        }
        if managed(&parts) {
            return true;
        }
    }
    false
}

pub(crate) fn classify(
    path: &str,
    android_uid: u32,
    files_root: &str,
    mounted_primary: Option<&str>,
) -> Result<Destination, &'static str> {
    const INVALID: &str = "Unknown or unsafe file destination";
    if !path.starts_with('/')
        || path.chars().any(char::is_control)
        || path.split('/').any(|part| matches!(part, "." | ".."))
    {
        return Err(INVALID);
    }
    let path = format!(
        "/{}",
        path.split('/')
            .filter(|p| !p.is_empty())
            .collect::<Vec<_>>()
            .join("/")
    );
    if !(10_000..=19_999).contains(&(android_uid % 100_000)) {
        return Err(INVALID);
    }
    let user = android_uid / 100_000;
    let private = format!("/data/user/{user}");
    let control = [
        "app.smallthingz.control",
        "app.smallthingz.control.diagnostic",
        "app.smallthingz.control.uiqa.cloud",
    ]
    .into_iter()
    .find_map(|package| {
        let root = format!("{private}/{package}/files");
        (files_root == root || (user == 0 && files_root == format!("/data/data/{package}/files")))
            .then_some(root)
    })
    .ok_or(INVALID)?;
    let canonical = if user == 0 {
        suffix(&path, "/data/data").map(|tail| format!("{private}{tail}"))
    } else {
        None
    };
    let private_path = canonical.as_deref().unwrap_or(&path);
    if let Some(tail) = suffix(private_path, &control) {
        return Ok(Destination {
            scope: Scope::Control,
            root: files_root.into(),
            path: format!("{files_root}{tail}"),
        });
    }
    for directory in ["home", "usr"] {
        let root = format!("{private}/com.termux/files/{directory}");
        if let Some(tail) = suffix(private_path, &root) {
            return Ok(Destination {
                scope: Scope::Termux,
                path: format!("{root}{tail}"),
                root,
            });
        }
    }
    let shared_path = ["/storage", "/sdcard", "/mnt", "/data/media"]
        .iter()
        .any(|base| suffix(&path, base).is_some());
    if !shared_path {
        return Err(INVALID);
    }
    let primary = mounted_primary.ok_or("Primary shared storage is unavailable or unmounted")?;
    if primary != format!("/storage/emulated/{user}") {
        return Err("Unsupported primary storage volume for this Android user");
    }
    let aliases = [
        "/sdcard".to_owned(),
        "/storage/self/primary".into(),
        primary.into(),
        format!("/mnt/user/{user}/primary"),
        format!("/data/media/{user}"),
        format!("/mnt/pass_through/{user}/emulated/{user}"),
        format!("/mnt/runtime/default/emulated/{user}"),
        format!("/mnt/runtime/read/emulated/{user}"),
        format!("/mnt/runtime/write/emulated/{user}"),
        format!("/mnt/runtime/full/emulated/{user}"),
    ];
    let tail = aliases
        .iter()
        .find_map(|alias| suffix(&path, alias))
        .ok_or("Unsupported storage volume or Android user")?;
    // Emulated storage can be case-insensitive.
    let lower = tail.to_ascii_lowercase();
    if suffix(&lower, "/android").is_some() && suffix(&lower, "/android/media").is_none() {
        return Err(INVALID);
    }
    Ok(Destination {
        scope: Scope::Shared,
        root: primary.into(),
        path: format!("{primary}{tail}"),
    })
}

#[derive(Debug, PartialEq, Eq)]
pub(crate) struct Authority {
    pub target: &'static str,
    pub uid: u32,
}

impl Destination {
    pub(crate) fn authority(
        &self,
        mutation: bool,
        android_uid: u32,
        granted_termux_uid: Option<u32>,
        verified_root_admitted: bool,
        all_files: bool,
    ) -> Result<Authority, &'static str> {
        if mutation && self.path == self.root {
            return Err("Cannot mutate a destination root");
        }
        if self.scope == Scope::Termux {
            let uid = granted_termux_uid
                .filter(|uid| {
                    *uid != android_uid
                        && uid / 100_000 == android_uid / 100_000
                        && (10_000..=19_999).contains(&(uid % 100_000))
                })
                .ok_or("Termux file access is unavailable")?;
            return Ok(Authority {
                target: "termux",
                uid,
            });
        }
        if self.scope == Scope::Shared && !all_files {
            return Err("Shared storage requires All Files access");
        }
        if mutation && verified_root_admitted && (self.scope == Scope::Control || all_files) {
            return Ok(Authority {
                target: "root",
                uid: 0,
            });
        }
        Ok(Authority {
            target: "android",
            uid: android_uid,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn explicit_legacy_paths_keep_relative_navigation_outside_managed_storage() {
        for path in [
            "/data/local/tmp/.",
            "/data/local/tmp/./a",
            "/data/local/tmp/stage/../a",
            "/system/bin",
            "/storage/removable/a",
        ] {
            assert!(!managed_namespace(path), "{path}");
        }
        for path in [
            "/sdcard/../a",
            "/data/local/tmp/../../../sdcard/a",
            "/mnt/user/10/primary/a",
        ] {
            assert!(managed_namespace(path), "{path}");
        }
        for alias in [
            "/mnt/user/10/primary/a",
            "/mnt/runtime/write/emulated/10/a",
            "/data/media/10/a",
        ] {
            let route = classify(
                alias,
                1010234,
                "/data/user/10/app.smallthingz.control/files",
                Some("/storage/emulated/10"),
            )
            .unwrap();
            assert_eq!(route.path, "/storage/emulated/10/a");
        }
    }

    #[test]
    fn authority_is_bound_to_operation_scope_and_uid() {
        let classify_here = |path| {
            classify(
                path,
                10123,
                "/data/user/0/app.smallthingz.control/files",
                Some("/storage/emulated/0"),
            )
            .unwrap()
        };
        let shared = classify_here("/sdcard/Pictures/a");
        for (write, root, manager, target, uid) in [
            (true, true, true, "root", 0),
            (true, false, true, "android", 10123),
            (false, true, true, "android", 10123),
        ] {
            assert_eq!(
                shared.authority(write, 10123, None, root, manager),
                Ok(Authority { target, uid })
            );
        }
        assert!(shared.authority(true, 10123, None, true, false).is_err());
        let private = classify_here("/data/data/app.smallthingz.control/files/x");
        assert_eq!(
            private
                .authority(true, 10123, None, true, false)
                .unwrap()
                .target,
            "root"
        );
        let home = classify_here("/data/data/com.termux/files/home/x");
        for uid in [None, Some(0), Some(10123), Some(110124)] {
            assert!(home.authority(true, 10123, uid, true, true).is_err());
        }
        assert_eq!(
            home.authority(true, 10123, Some(10124), true, true),
            Ok(Authority {
                target: "termux",
                uid: 10124
            })
        );
        assert!(
            classify_here("/sdcard")
                .authority(true, 10123, None, true, true)
                .is_err()
        );
    }

    #[test]
    fn secondary_user_aliases_and_private_roots() {
        let route = |path| {
            classify(
                path,
                1_010_234,
                "/data/user/10/app.smallthingz.control/files",
                Some("/storage/emulated/10"),
            )
        };
        for alias in [
            "/sdcard/DCIM/a",
            "/storage/self/primary/DCIM/a",
            "/storage/emulated/10/DCIM/a",
        ] {
            assert_eq!(route(alias).unwrap().path, "/storage/emulated/10/DCIM/a");
        }
        assert_eq!(
            route("/data/user/10/com.termux/files/usr/bin/x")
                .unwrap()
                .scope,
            Scope::Termux
        );
        for denied in [
            "/storage/emulated/0/a",
            "/data/data/com.termux/files/home/x",
            "/sdcard/../x",
            "/sdcard/Android/DATA/pkg/x",
            "/data/user/10/com.termux/files/home2/x",
            "/system/bin",
            "/sdcard2/a",
        ] {
            assert!(route(denied).is_err(), "{denied}");
        }
    }
}

#[derive(serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Facts {
    pub android_uid: u32,
    pub files_root: String,
    pub mounted_primary: Option<String>,
    pub all_files: bool,
    pub termux_uid: Option<u32>,
    pub verified_root: bool,
}

#[derive(Clone, PartialEq, Eq, serde::Serialize)]
pub(crate) struct Marker {
    pub root: String,
    pub scope: Scope,
}
