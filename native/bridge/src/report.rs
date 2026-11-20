use crate::{
    files::{FileRequest, FileResult},
    process::ProcessResult,
    state::{Snapshot, valid_ref},
};
use serde::{Deserialize, Serialize};

#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Report {
    Snapshot(Snapshot),
    CrossAppSnapshot(CrossAppSnapshot),
    Execution(Execution),
    Identity(Identity),
    Detail(CdpStatus),
    ShellResult(ShellResult),
    FileResult(FileResult),
    ProcessResult(ProcessResult),
}
#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct Execution {
    app_uid: u32,
    su_visible: bool,
    shizuku_state: ShizukuState,
    termux_installed: bool,
    termux_permitted: bool,
}
#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
enum ShizukuState {
    Unavailable,
    Stopped,
    Unsupported,
    PermissionRequired,
    Denied,
    Granted,
}
#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct Identity {
    uid: u32,
    workspace_verified: bool,
    workspace: Workspace,
}
#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
enum Workspace {
    AppFiles,
    FilesystemRoot,
}
#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct CdpStatus {
    adapter: Adapter,
    enabled: bool,
    ready: bool,
}
#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
enum Adapter {
    RcWebview,
}

#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct ShellResult {
    uid: u32,
    exit_code: i32,
    output: String,
    truncated: bool,
}

#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct CrossAppSnapshot {
    items: Vec<CrossAppItem>,
}

#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CrossAppItem {
    #[serde(rename = "ref")]
    reference: String,
    label: String,
    actions: Vec<Control>,
}

#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
enum Control {
    Click,
    ScrollForward,
    ScrollBackward,
}

impl Control {
    fn admits(&self, action: &str) -> bool {
        matches!(
            (self, action),
            (Self::Click, "click")
                | (Self::ScrollForward, "scroll_forward")
                | (Self::ScrollBackward, "scroll_backward")
        )
    }
}

impl CrossAppSnapshot {
    fn valid(&self) -> bool {
        self.items.len() <= 12
            && self.items.iter().enumerate().all(|(index, item)| {
                valid_ref(&item.reference)
                    && !item.label.trim().is_empty()
                    && item.label.chars().count() <= 100
                    && !item.label.chars().any(|character| {
                        character.is_control() || matches!(character, '\u{2028}' | '\u{2029}')
                    })
                    && !self.items[..index]
                        .iter()
                        .any(|other| other.reference == item.reference)
                    && !item.actions.is_empty()
                    && item
                        .actions
                        .iter()
                        .enumerate()
                        .all(|(offset, action)| !item.actions[..offset].contains(action))
            })
    }
}

impl Report {
    pub fn execution_uid(&self) -> Option<u32> {
        match self {
            Self::Identity(result) => Some(result.uid),
            Self::ShellResult(result) => Some(result.uid),
            Self::FileResult(result) => Some(result.uid),
            Self::ProcessResult(result) => Some(result.uid),
            _ => None,
        }
    }

    pub fn is_snapshot(&self) -> bool {
        matches!(self, Self::Snapshot(_) | Self::CrossAppSnapshot(_))
    }

    pub fn admits_ref(&self, action: &str, reference: &str) -> bool {
        match self {
            Self::Snapshot(snapshot) if action == "browser_follow" => snapshot.admits(reference),
            Self::CrossAppSnapshot(snapshot) => snapshot.items.iter().any(|item| {
                item.reference == reference
                    && item.actions.iter().any(|allowed| allowed.admits(action))
            }),
            _ => false,
        }
    }
    pub fn valid(report: Option<&Self>, action: &str, target: &str, outcome: &str) -> bool {
        if outcome != "completed" {
            return report.is_none();
        }
        match (action, report) {
            ("browser_links", Some(Self::Snapshot(s))) => s.valid(),
            ("snapshot", Some(Self::CrossAppSnapshot(s))) => target == "android" && s.valid(),
            ("execution_status", Some(Self::Execution(_))) => target == "android",
            ("shell_identity", Some(Self::Identity(i))) => matches!(
                (target, &i.workspace, i.uid),
                ("android", Workspace::AppFiles, 10000..)
                    | ("shizuku", Workspace::FilesystemRoot, 0 | 2000)
                    | ("root", Workspace::FilesystemRoot, 0)
            ),
            ("cdp_status", Some(Self::Detail(d))) => !d.ready || d.enabled,
            ("shell_exec", Some(Self::ShellResult(result))) => {
                result.exit_code >= 0
                    && result.output.len() <= 2048
                    && match target {
                        "android" | "termux" => result.uid >= 10000,
                        "shizuku" => matches!(result.uid, 0 | 2000),
                        "root" => result.uid == 0,
                        _ => false,
                    }
            }
            (
                "browser_links" | "execution_status" | "shell_identity" | "cdp_status"
                | "shell_exec" | "snapshot",
                _,
            ) => false,
            (_, None) => true,
            _ => false,
        }
    }

    pub fn valid_file(
        report: Option<&Self>,
        request: &FileRequest,
        target: &str,
        outcome: &str,
    ) -> bool {
        if outcome == "completed" {
            matches!(report, Some(Self::FileResult(result)) if result.valid(request, target))
        } else {
            report.is_none()
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn shell_receipts_admit_only_uids_allowed_for_the_job_target() {
        for (target, expected) in [
            ("root", &[0][..]),
            ("shizuku", &[0, 2000][..]),
            ("android", &[10123][..]),
        ] {
            for uid in [0, 1000, 2000, 10123] {
                for workspace in ["app_files", "filesystem_root"] {
                    let report: Report = serde_json::from_value(json!({"identity": {
                        "uid": uid, "workspace": workspace, "workspace_verified": true
                    }}))
                    .unwrap();
                    assert_eq!(
                        Report::valid(Some(&report), "shell_identity", target, "completed"),
                        expected.contains(&uid) && (target == "android") == (workspace == "app_files"),
                        "{target} uid={uid} workspace={workspace}"
                    );
                }
                let report: Report = serde_json::from_value(json!({"shell_result": {
                    "uid": uid, "exit_code": 0, "output": "ok", "truncated": false
                }}))
                .unwrap();
                assert_eq!(
                    Report::valid(Some(&report), "shell_exec", target, "completed"),
                    expected.contains(&uid),
                    "{target} uid={uid}"
                );
            }
        }
    }
}
