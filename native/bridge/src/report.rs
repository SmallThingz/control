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
    WindowInventory(WindowInventory),
    BrowserControls(BrowserControls),
    Execution(Execution),
    Identity(Identity),
    Detail(CdpStatus),
    CdpTabs(CdpTabs),
    CdpControls(BrowserControls),
    CdpSelection(CdpSelection),
    ShellResult(ShellResult),
    FileResult(FileResult),
    ProcessResult(ProcessResult),
    McpResult(McpResult),
    SiteResult(crate::sites::SiteResult),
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
                && part
                    .bytes()
                    .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_')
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
                    && (tab.url == "about:blank"
                        || url::Url::parse(&tab.url).is_ok_and(|url| {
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
pub struct WindowInventory {
    windows: Vec<AppWindow>,
}
#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct AppWindow {
    window_ref: String,
    package_name: String,
    display_id: u32,
    focused: bool,
}
impl WindowInventory {
    fn valid(&self) -> bool {
        self.windows.len() <= 12
            && self.windows.iter().enumerate().all(|(index, window)| {
                valid_ref(&window.window_ref)
                    && valid_cdp_package(&window.package_name)
                    && window.display_id <= i32::MAX as u32
                    && !self.windows[..index]
                        .iter()
                        .any(|prior| prior.window_ref == window.window_ref)
            })
    }
}

#[derive(Clone, PartialEq, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct BrowserControls {
    origin: String,
    items: Vec<CrossAppItem>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    visible_text: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    truncated: Option<bool>,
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
    CdpClick,
    CdpFill,
    CdpEnter,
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
                | (Self::CdpClick, "cdp_click")
                | (Self::CdpFill, "cdp_fill")
                | (Self::CdpEnter, "cdp_enter")
        )
    }
}

impl CrossAppSnapshot {
    fn valid(&self) -> bool {
        self.valid_items(|action| {
            !matches!(
                action,
                Control::BrowserClick
                    | Control::BrowserFill
                    | Control::BrowserEnter
                    | Control::CdpClick
                    | Control::CdpFill
                    | Control::CdpEnter
            )
        })
    }
    fn valid_items(&self, allowed: impl Fn(&Control) -> bool) -> bool {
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
                    && item.actions.iter().all(&allowed)
                    && item
                        .actions
                        .iter()
                        .enumerate()
                        .all(|(offset, action)| !item.actions[..offset].contains(action))
            })
    }
}

impl BrowserControls {
    fn valid(&self, cdp: bool) -> bool {
        if cdp != self.visible_text.is_some()
            || cdp != self.truncated.is_some()
            || self.visible_text.as_ref().is_some_and(|text| {
                text.chars().count() > 2048
                    || text.chars().any(|character| {
                        character.is_control() || matches!(character, '\u{2028}' | '\u{2029}')
                    })
            })
        {
            return false;
        }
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
        .valid_items(|action| {
            if cdp {
                matches!(
                    action,
                    Control::CdpClick | Control::CdpFill | Control::CdpEnter
                )
            } else {
                matches!(
                    action,
                    Control::BrowserClick | Control::BrowserFill | Control::BrowserEnter
                )
            }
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
        matches!(
            self,
            Self::Snapshot(_)
                | Self::WindowInventory(_)
                | Self::CrossAppSnapshot(_)
                | Self::BrowserControls(_)
                | Self::CdpControls(_)
        )
    }

    pub fn is_targeted_snapshot(&self) -> bool {
        matches!(self, Self::CrossAppSnapshot(snapshot) if snapshot.items.iter().all(|item|
            item.actions.iter().all(|action| !matches!(action, Control::Back | Control::Home | Control::Recents))))
    }
    pub fn admits_ref(&self, action: &str, reference: &str) -> bool {
        match self {
            Self::WindowInventory(inventory) => {
                action == "snapshot"
                    && inventory
                        .windows
                        .iter()
                        .any(|window| window.window_ref == reference)
            }

            Self::Snapshot(snapshot) if action == "browser_follow" => snapshot.admits(reference),
            Self::CrossAppSnapshot(snapshot) => snapshot.items.iter().any(|item| {
                item.reference == reference
                    && item.actions.iter().any(|allowed| allowed.admits(action))
            }),
            Self::BrowserControls(snapshot) | Self::CdpControls(snapshot) => {
                snapshot.items.iter().any(|item| {
                    item.reference == reference
                        && item.actions.iter().any(|allowed| allowed.admits(action))
                })
            }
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
                target == "android" && s.valid(false)
            }
            ("cdp_snapshot", Some(Self::CdpControls(s))) => target == "android" && s.valid(true),
            ("snapshot", Some(Self::CrossAppSnapshot(s))) => target == "android" && s.valid(),
            ("windows", Some(Self::WindowInventory(inventory))) => {
                target == "android" && inventory.valid()
            }
            ("execution_status", Some(Self::Execution(_))) => target == "android",
            ("shell_identity", Some(Self::Identity(i))) => matches!(
                (target, &i.workspace, i.uid),
                ("android", Workspace::AppFiles, 10000..)
                    | ("shizuku", Workspace::FilesystemRoot, 0 | 2000)
                    | ("root", Workspace::FilesystemRoot, 0)
            ),
            ("cdp_status", Some(Self::Detail(d))) => {
                target == "android"
                    && (!d.ready || d.enabled)
                    && d.selected_target.as_deref().is_none_or(valid_cdp_target)
                    && match (&d.adapter, &d.package_name) {
                        (Adapter::RcWebview, None) => d.selected_target.is_none(),
                        (Adapter::AndroidInstalledBrowser, Some(package)) => {
                            valid_cdp_package(package)
                        }
                        _ => false,
                    }
            }
            ("cdp_tabs", Some(Self::CdpTabs(tabs))) => target == "android" && tabs.valid(),
            (
                "cdp_select" | "cdp_open" | "cdp_back" | "cdp_forward" | "cdp_reload",
                Some(Self::CdpSelection(selection)),
            ) => target == "android" && valid_cdp_target(&selection.selected_target),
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
                "browser_links" | "windows" | "execution_status" | "shell_identity" | "cdp_status"
                | "shell_exec" | "snapshot" | "browser_snapshot" | "cdp_tabs" | "cdp_select"
                | "cdp_snapshot",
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
    fn window_inventory_is_bounded_private_and_source_specific() {
        let item = json!({"window_ref":"41234567-89ab-4def-8123-456789abcdef",
            "package_name":"org.example.notes","display_id":0,"focused":true});
        let value = json!({"window_inventory":{"windows":[item.clone()]}});
        let report: Report = serde_json::from_value(value.clone()).unwrap();
        assert!(Report::valid(
            Some(&report),
            "windows",
            "android",
            "completed"
        ));
        assert!(report.is_snapshot());
        assert!(report.admits_ref("snapshot", item["window_ref"].as_str().unwrap()));
        assert!(!report.admits_ref("click", item["window_ref"].as_str().unwrap()));
        assert!(!Report::valid(
            Some(&report),
            "snapshot",
            "android",
            "completed"
        ));
        assert!(!Report::valid(
            Some(&report),
            "windows",
            "termux",
            "completed"
        ));
        assert!(!Report::valid(None, "windows", "android", "completed"));
        for (key, invalid) in [
            ("package_name", json!("invalid package")),
            ("window_ref", json!("invalid")),
            ("display_id", json!(2147483648_u64)),
        ] {
            let mut v = value.clone();
            v["window_inventory"]["windows"][0][key] = invalid;
            let report: Report = serde_json::from_value(v).unwrap();
            assert!(!Report::valid(
                Some(&report),
                "windows",
                "android",
                "completed"
            ));
        }
        let duplicate: Report = serde_json::from_value(
            json!({"window_inventory":{"windows":[item.clone(),item.clone()]}}),
        )
        .unwrap();
        assert!(!Report::valid(
            Some(&duplicate),
            "windows",
            "android",
            "completed"
        ));
        for count in [12, 13] {
            let windows: Vec<_> = (0..count)
                .map(|index| {
                    let mut window = item.clone();
                    window["window_ref"] = json!(format!("41234567-89ab-4def-8123-{index:012x}"));
                    window
                })
                .collect();
            let report: Report =
                serde_json::from_value(json!({"window_inventory":{"windows":windows}})).unwrap();
            assert_eq!(
                Report::valid(Some(&report), "windows", "android", "completed"),
                count == 12
            );
        }
        for (key, invalid) in [
            ("title", json!("Private title")),
            ("display_id", json!(-1)),
            ("focused", json!("yes")),
        ] {
            let mut v = value.clone();
            v["window_inventory"]["windows"][0][key] = invalid;
            assert!(serde_json::from_value::<Report>(v).is_err());
        }
    }

    #[test]
    fn cdp_snapshot_controls_require_external_refs_and_bounded_text() {
        let reference = "12345678-1234-1234-1234-123456789abc";
        let report = |action: &str, text: String| {
            serde_json::from_value(json!({"cdp_controls": {
                "origin": "https://example.org",
                "items": [{"ref": reference, "label": "Search", "actions": [action]}],
                "visible_text": text,
                "truncated": false
            }}))
            .unwrap()
        };
        let accepted: Report = report("cdp_fill", "😀".repeat(2048));
        assert!(Report::valid(
            Some(&accepted),
            "cdp_snapshot",
            "android",
            "completed"
        ));
        assert!(accepted.admits_ref("cdp_fill", reference));
        assert!(!accepted.admits_ref("browser_fill", reference));
        assert!(!Report::valid(
            Some(&accepted),
            "browser_snapshot",
            "android",
            "completed"
        ));
        assert!(!Report::valid(
            Some(&report("cdp_fill", "😀".repeat(2049))),
            "cdp_snapshot",
            "android",
            "completed"
        ));
        assert!(!Report::valid(
            Some(&report("browser_fill", "Text".into())),
            "cdp_snapshot",
            "android",
            "completed"
        ));
    }

    #[test]
    fn cdp_snapshot_requires_complete_bounded_metadata_and_own_report_family() {
        let original = json!({"cdp_controls":{
            "origin":"https://example.org","items":[],"visible_text":"","truncated":false
        }});
        for key in ["visible_text", "truncated"] {
            let mut value = original.clone();
            value["cdp_controls"].as_object_mut().unwrap().remove(key);
            let report: Report = serde_json::from_value(value).unwrap();
            assert!(!Report::valid(
                Some(&report),
                "cdp_snapshot",
                "android",
                "completed"
            ));
        }
        for codepoint in [10, 9, 0x2028] {
            let text = format!("a{}b", char::from_u32(codepoint).unwrap());
            let mut value = original.clone();
            value["cdp_controls"]["visible_text"] = json!(text);
            let report: Report = serde_json::from_value(value).unwrap();
            assert!(!Report::valid(
                Some(&report),
                "cdp_snapshot",
                "android",
                "completed"
            ));
        }
        let report: Report = serde_json::from_value(original).unwrap();
        assert!(Report::valid(
            Some(&report),
            "cdp_snapshot",
            "android",
            "completed"
        ));
        assert!(!Report::valid(
            Some(&report),
            "cdp_snapshot",
            "termux",
            "completed"
        ));
        assert!(!Report::valid(
            Some(&report),
            "snapshot",
            "android",
            "completed"
        ));
        assert!(!Report::valid(
            Some(&report),
            "browser_snapshot",
            "android",
            "completed"
        ));
        assert!(!Report::valid(None, "cdp_snapshot", "android", "completed"));
        for mutation in ["cdp_click", "cdp_fill", "cdp_enter", "cdp_scroll"] {
            assert!(Report::valid(None, mutation, "android", "completed"));
            assert!(Report::valid(None, mutation, "android", "unknown"));
            assert!(!Report::valid(
                Some(&report),
                mutation,
                "android",
                "completed"
            ));
        }
    }

    #[test]
    fn installed_cdp_receipts_validate_shape_and_bounds() {
        let status = serde_json::from_value(json!({"detail": {
            "adapter": "android_installed_browser", "enabled": true, "ready": true,
            "package_name": "com.example.browser", "selected_target": "42"
        }}))
        .unwrap();
        assert!(Report::valid(
            Some(&status),
            "cdp_status",
            "android",
            "completed"
        ));
        let tabs = |url: &str| {
            serde_json::from_value(json!({"cdp_tabs": {
                "tabs": [{"id": "42", "title": "Fixture", "url": url}], "truncated": false
            }}))
            .unwrap()
        };
        assert!(Report::valid(
            Some(&tabs("about:blank")),
            "cdp_tabs",
            "android",
            "completed"
        ));
        assert!(!Report::valid(
            Some(&tabs("http://example.org/")),
            "cdp_tabs",
            "android",
            "completed"
        ));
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
