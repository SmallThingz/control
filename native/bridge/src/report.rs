use crate::{
    files::{FileRequest, FileResult},
    mcp_provider::{ProviderRequest, ProviderResult},
    process::ProcessResult,
    state::{Snapshot, valid_cdp_target, valid_ref},
    user_request::{UserRequest, UserRequestResult},
};
use serde::{Deserialize, Serialize};

#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(untagged)]
pub enum McpResult {
    Provider(ProviderResult),
    UserRequest(UserRequestResult),
}
impl McpResult {
    pub fn valid_provider(&self, request: &ProviderRequest) -> bool {
        matches!(self, Self::Provider(result) if result.valid(request))
    }
    pub fn valid_user_request(&self, request: &UserRequest) -> bool {
        matches!(self, Self::UserRequest(result) if result.valid(request))
    }
}

#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Report {
    Snapshot(Snapshot),
    CrossAppSnapshot(CrossAppSnapshot),
    BrowserControls(BrowserControls),
    Execution(Execution),
    Identity(Identity),
    Detail(CdpStatus),
    CdpTabs(CdpTabs),
    CdpSelection(CdpSelection),
    ShellResult(ShellResult),
    FileResult(FileResult),
    ProcessResult(ProcessResult),
    McpResult(McpResult),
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
    #[serde(default, skip_serializing_if = "Option::is_none")]
    package_name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    selected_target: Option<String>,
}
#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
enum Adapter {
    RcWebview,
    AndroidInstalledBrowser,
}

#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct CdpTabs {
    tabs: Vec<CdpTab>,
    truncated: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    selected_target: Option<String>,
}

#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CdpTab {
    id: String,
    title: String,
    url: String,
}

#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct CdpSelection {
    selected_target: String,
}

pub(crate) fn valid_cdp_package(package: &str) -> bool {
    package.len() <= 255
        && package.contains('.')
        && package.split('.').all(|part| {
            part.as_bytes().first().is_some_and(u8::is_ascii_alphabetic)
                && part.bytes().all(|byte| byte.is_ascii_alphanumeric() || byte == b'_')
        })
}

impl CdpTabs {
    fn valid(&self) -> bool {
        let mut ids = std::collections::HashSet::new();
        self.tabs.len() <= 40
            && serde_json::to_vec(self).is_ok_and(|encoded| encoded.len() <= 24 * 1024)
            && self.selected_target.as_deref().is_none_or(valid_cdp_target)
            && self.tabs.iter().all(|tab| {
                valid_cdp_target(&tab.id)
                    && ids.insert(&tab.id)
                    && tab.title.chars().count() <= 256
                    && tab.url.len() <= 2048
                    && (tab.url == "about:blank" || url::Url::parse(&tab.url).is_ok_and(|url| {
                        url.scheme() == "https"
                            && url.host().is_some()
                            && url.username().is_empty()
                            && url.password().is_none()
                    }))
            })
    }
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
pub struct BrowserControls {
    origin: String,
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
    SetText,
    PressEnter,
    Back,
    Home,
    Recents,
    BrowserClick,
    BrowserFill,
    BrowserEnter,
}

impl Control {
    fn admits(&self, action: &str) -> bool {
        matches!(
            (self, action),
            (Self::Click, "click")
                | (Self::ScrollForward, "scroll_forward")
                | (Self::ScrollBackward, "scroll_backward")
                | (Self::SetText, "set_text")
                | (Self::PressEnter, "press_enter")
                | (Self::Back, "back")
                | (Self::Home, "home")
                | (Self::Recents, "recents")
                | (Self::BrowserClick, "browser_click")
                | (Self::BrowserFill, "browser_fill")
                | (Self::BrowserEnter, "browser_enter")
        )
    }
}

impl CrossAppSnapshot {
    fn valid(&self) -> bool {
        self.valid_family(false)
    }
    fn valid_family(&self, browser: bool) -> bool {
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
                    && item.actions.iter().all(|action| {
                        matches!(
                            action,
                            Control::BrowserClick | Control::BrowserFill | Control::BrowserEnter
                        ) == browser
                    })
                    && item
                        .actions
                        .iter()
                        .enumerate()
                        .all(|(offset, action)| !item.actions[..offset].contains(action))
            })
    }
}

impl BrowserControls {
    fn valid(&self) -> bool {
        url::Url::parse(&self.origin).is_ok_and(|url| {
            url.scheme() == "https"
                && url.host().is_some()
                && url.username().is_empty()
                && url.password().is_none()
                && url.query().is_none()
                && url.fragment().is_none()
                && url.path() == "/"
                && url.origin().ascii_serialization() == self.origin
        }) && CrossAppSnapshot {
            items: self.items.clone(),
        }
        .valid_family(true)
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
        matches!(
            self,
            Self::Snapshot(_) | Self::CrossAppSnapshot(_) | Self::BrowserControls(_)
        )
    }

    pub fn admits_ref(&self, action: &str, reference: &str) -> bool {
        match self {
            Self::Snapshot(snapshot) if action == "browser_follow" => snapshot.admits(reference),
            Self::CrossAppSnapshot(snapshot) => snapshot.items.iter().any(|item| {
                item.reference == reference
                    && item.actions.iter().any(|allowed| allowed.admits(action))
            }),
            Self::BrowserControls(snapshot) => snapshot.items.iter().any(|item| {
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
            ("browser_snapshot", Some(Self::BrowserControls(s))) => {
                target == "android" && s.valid()
            }
            ("snapshot", Some(Self::CrossAppSnapshot(s))) => target == "android" && s.valid(),
            ("execution_status", Some(Self::Execution(_))) => target == "android",
            ("shell_identity", Some(Self::Identity(i))) => matches!(
                (target, &i.workspace, i.uid),
                ("android", Workspace::AppFiles, 10000..)
                    | ("shizuku", Workspace::FilesystemRoot, 0 | 2000)
                    | ("root", Workspace::FilesystemRoot, 0)
            ),
            ("cdp_status", Some(Self::Detail(d))) => {
                target == "android" && (!d.ready || d.enabled)
                    && d.selected_target.as_deref().is_none_or(valid_cdp_target)
                    && match (&d.adapter, &d.package_name) {
                    (Adapter::RcWebview, None) => d.selected_target.is_none(),
                    (Adapter::AndroidInstalledBrowser, Some(package)) => valid_cdp_package(package),
                    _ => false,
                }
            }
            ("cdp_tabs", Some(Self::CdpTabs(tabs))) => target == "android" && tabs.valid(),
            ("cdp_select" | "cdp_open" | "cdp_back" | "cdp_forward" | "cdp_reload", Some(Self::CdpSelection(selection))) => {
                target == "android" && valid_cdp_target(&selection.selected_target)
            }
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
                | "shell_exec" | "snapshot" | "browser_snapshot" | "cdp_tabs" | "cdp_select",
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
    fn installed_cdp_receipts_validate_shape_and_bounds() {
        let status = serde_json::from_value(json!({"detail": {
            "adapter": "android_installed_browser", "enabled": true, "ready": true,
            "package_name": "com.example.browser", "selected_target": "42"
        }})).unwrap();
        assert!(Report::valid(Some(&status), "cdp_status", "android", "completed"));
        let tabs = |url: &str| serde_json::from_value(json!({"cdp_tabs": {
            "tabs": [{"id": "42", "title": "Fixture", "url": url}], "truncated": false
        }})).unwrap();
        assert!(Report::valid(Some(&tabs("about:blank")), "cdp_tabs", "android", "completed"));
        assert!(!Report::valid(Some(&tabs("http://example.org/")), "cdp_tabs", "android", "completed"));
        assert!(!Report::valid(None, "cdp_select", "android", "completed"));
    }

    #[test]
    fn browser_and_android_control_authorities_have_distinct_action_families() {
        let reference = "01234567-89ab-4def-8123-456789abcdef";
        let item = json!({"ref":reference, "label":"Owned field", "actions":["browser_fill", "browser_enter"]});
        let browser: Report = serde_json::from_value(json!({"browser_controls":{
            "origin":"https://fixture.example", "items":[item.clone()]
        }}))
        .unwrap();
        assert!(Report::valid(
            Some(&browser),
            "browser_snapshot",
            "android",
            "completed"
        ));
        assert!(browser.admits_ref("browser_fill", reference));
        assert!(!browser.admits_ref("set_text", reference));
        assert!(!browser.admits_ref("browser_click", reference));
        let forged: Report =
            serde_json::from_value(json!({"cross_app_snapshot":{"items":[item]}})).unwrap();
        assert!(!Report::valid(
            Some(&forged),
            "snapshot",
            "android",
            "completed"
        ));
        let android: Report = serde_json::from_value(json!({"cross_app_snapshot":{"items":[{
            "ref":reference, "label":"Owned field", "actions":["set_text", "press_enter"]
        }]}}))
        .unwrap();
        assert!(Report::valid(
            Some(&android),
            "snapshot",
            "android",
            "completed"
        ));
        assert!(android.admits_ref("set_text", reference));
        assert!(!android.admits_ref("home", reference));
    }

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
                        expected.contains(&uid)
                            && (target == "android") == (workspace == "app_files"),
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
