use crate::state::Snapshot;
use serde::{Deserialize, Serialize};

#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Report {
    Snapshot(Snapshot),
    Execution(Execution),
    Identity(Identity),
    Detail(CdpStatus),
    ShellResult(ShellResult),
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

impl Report {
    pub fn snapshot(&self) -> Option<&Snapshot> {
        if let Self::Snapshot(s) = self {
            Some(s)
        } else {
            None
        }
    }
    pub fn valid(report: Option<&Self>, action: &str, target: &str, outcome: &str) -> bool {
        if outcome != "completed" {
            return report.is_none();
        }
        match (action, report) {
            ("browser_links", Some(Self::Snapshot(s))) => s.valid(),
            ("execution_status", Some(Self::Execution(_))) => target == "android",
            ("shell_identity", Some(Self::Identity(i))) => matches!(
                (target, &i.workspace),
                ("android", Workspace::AppFiles) | ("shizuku", Workspace::FilesystemRoot)
            ),
            ("cdp_status", Some(Self::Detail(d))) => !d.ready || d.enabled,
            ("shell_exec", Some(Self::ShellResult(result))) => {
                result.exit_code >= 0
                    && result.output.len() <= 2048
                    && match target {
                        "android" | "termux" => result.uid >= 10000,
                        "shizuku" => result.uid == 2000,
                        _ => false,
                    }
            }
            (
                "browser_links" | "execution_status" | "shell_identity" | "cdp_status"
                | "shell_exec",
                _,
            ) => false,
            (_, None) => true,
            _ => false,
        }
    }
}
