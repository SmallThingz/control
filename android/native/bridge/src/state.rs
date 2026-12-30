use crate::files::destination::{self, Authority, Facts, Marker};
use crate::{
    files::{FileRequest, TransferKind},
    mcp_provider::ProviderRequest,
    process::{
        ProcessAction, ProcessError, ProcessFrame, ProcessInput, ProcessIo, ProcessOutput,
        ProcessResult,
    },
    report::{McpResult, Report},
    submissions::Submissions,
    user_request::UserRequest,
};
use axum::http::StatusCode;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{
    collections::{HashSet, VecDeque},
    time::Duration,
};
use subtle::ConstantTimeEq;

pub type Reply = Result<Value, StatusCode>;
pub(crate) const COMMAND_ADMISSION_FRESHNESS: Duration = Duration::from_secs(5);
pub(crate) const LEASE: Duration = Duration::from_secs(45);
const REQUEST_LIFE: Duration = Duration::from_secs(120);
const CONTINUATION_LIFE: Duration = Duration::from_secs(300);
const DIRECTORY_LIMIT: usize = 128;
// Phone admission budgets, independent of individual request limits. Each job
// reserves its encoded action, owner, 2 KiB for metadata/recovery and the full
// 32 KiB result envelope *before* acceptance. Settlement replaces that reserve
// with the actual receipt size. Completion never needs more quota. Distinct
// active/retained limits allow normal polling throughout the 5-minute recovery
// window without reserving a full envelope for every tiny completed receipt.
// These are retained-payload budgets, not a claim about total process RSS.
const ACTIVE_JOB_LIMIT: usize = 512;
const JOB_LIMIT: usize = 4096;
const JOB_BYTES: usize = 32 * 1024 * 1024;
const JOB_METADATA_BYTES: usize = 2 * 1024;
const JOB_RESULT_BYTES: usize = 32 * 1024;
const EXPIRED_HISTORY_BYTES: usize = 8 * 1024 * 1024;
// New work cannot consume the last 64 jobs / 4 MiB needed for read/stop progress.
// Control traffic is still bounded and may backpressure until receipts expire.
const CONTROL_JOBS: usize = 64;
const CONTROL_BYTES: usize = 4 * 1024 * 1024;
const JOB_CAPACITY_ERROR: &str =
    "Phone request capacity reached; retry after requests settle or retained receipts expire";
// Match PhoneProcesses: 256 handles, 48 MiB of reservations (122 output slots).
// Reserve 400 KiB for a retained response payload or decoded output accounting.
// This is not an RSS limit and does not bound transient decoding allocations.
// Reserve the maximum even for a quiet worker. An exit alone does not release
// it: only a confirmed drain/stop or retirement does. Drained handles retain
// their small terminal reply until stopped, pairing ends, or handle pressure
// recycles an idle drained record. Its job receipts/proofs and request-key replay
// remain subject to their existing retention; a recycled run token is unknown
// for NEW I/O. Recycling never touches unread output or signals a worker.
const RUN_LIMIT: usize = 256;
const IDLE_OUTPUT_GRACE: Duration = Duration::from_secs(15 * 60);
const OUTPUT_EXPIRED: &str =
    "Run output expired under capacity pressure; use stop for terminal status";
const RUN_OUTPUT_BYTES: usize = 48 * 1024 * 1024;
const RUN_OUTPUT_RESERVATION: usize = 400 * 1024;
const RUN_CAPACITY_ERROR: &str =
    "Phone process capacity reached; drain or stop existing runs before retrying";
#[derive(Default)]
pub struct Continuations {
    pub(crate) file_route: Option<Marker>,
    pub(crate) file_only: bool,
    pub receipt: bool,
    pub cancel: bool,
    pub issue_reference: bool,
    pub reference: Option<ReferenceAccess>,
}

pub struct ReferenceAccess {
    pub snapshot_id: String,
    pub proof: String,
}

pub fn random_id() -> String {
    random_hex::<16>()
}

fn random_hex<const N: usize>() -> String {
    let mut bytes = [0u8; N];
    getrandom::fill(&mut bytes).expect("OS random source unavailable");
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn allowed_action(target: &str, action: &str) -> bool {
    match target {
        "termux" => matches!(
            action,
            "workspace_status"
                | "open_termux"
                | "shell_exec"
                | "file_op"
                | "process_start"
                | "process_io"
        ),
        "shizuku" | "root" => matches!(
            action,
            "shell_identity" | "shell_exec" | "file_op" | "process_start" | "process_io"
        ),
        "android" => {
            cross_app_action(action)
                || matches!(
                    action,
                    "show_controls"
                        | "browser_open"
                        | "browser_open_external"
                        | "browser_back"
                        | "browser_forward"
                        | "browser_reload"
                        | "browser_scroll"
                        | "browser_links"
                        | "browser_follow"
                        | "browser_snapshot"
                        | "browser_click"
                        | "browser_fill"
                        | "browser_enter"
                        | "execution_status"
                        | "shell_identity"
                        | "shell_exec"
                        | "file_op"
                        | "process_start"
                        | "process_io"
                        | "cdp_status"
                        | "cdp_open"
                        | "cdp_back"
                        | "cdp_forward"
                        | "cdp_reload"
                        | "cdp_snapshot"
                        | "cdp_click"
                        | "cdp_fill"
                        | "cdp_enter"
                        | "cdp_scroll"
                        | "cdp_tabs"
                        | "cdp_select"
                        | "mcp_provider"
                        | "user_request"
                )
        }
        _ => false,
    }
}

pub(crate) fn cross_app_action(action: &str) -> bool {
    matches!(
        action,
        "windows"
            | "snapshot"
            | "click"
            | "scroll_forward"
            | "scroll_backward"
            | "set_text"
            | "press_enter"
            | "back"
            | "home"
            | "recents"
    )
}

fn cdp_mutating_action(action: &str) -> bool {
    matches!(
        action,
        "cdp_open"
            | "cdp_back"
            | "cdp_forward"
            | "cdp_reload"
            | "cdp_select"
            | "cdp_click"
            | "cdp_fill"
            | "cdp_enter"
            | "cdp_scroll"
    )
}

fn visible_ui_action(action: &str, installed_cdp: bool) -> bool {
    cross_app_action(action)
        || action.starts_with("browser_")
        || (!installed_cdp && action.starts_with("cdp_"))
        || matches!(action, "show_controls" | "open_termux")
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct ShellCommand {
    executable: String,
    argv: Vec<String>,
    cwd: String,
}
impl ShellCommand {
    pub fn valid(&self) -> bool {
        self.executable.starts_with('/')
            && self.cwd.starts_with('/')
            && self.argv.len() <= 64
            && !self.executable.contains('\0')
            && !self.cwd.contains('\0')
            && self.argv.iter().all(|arg| !arg.contains('\0'))
            && serde_json::to_vec(self).is_ok_and(|encoded| encoded.len() <= 12288)
    }
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct Action {
    pub action: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub url: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub target_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub browser_package: Option<String>,
    #[serde(
        default,
        deserialize_with = "present_window_ref",
        skip_serializing_if = "Option::is_none"
    )]
    pub window_ref: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub direction: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub text: Option<String>,
    #[serde(rename = "ref", skip_serializing_if = "Option::is_none")]
    pub reference: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    command: Option<ShellCommand>,
    #[serde(skip_serializing_if = "Option::is_none")]
    file: Option<FileRequest>,
    #[serde(skip_deserializing, skip_serializing_if = "Option::is_none")]
    process: Option<ProcessAction>,
    #[serde(skip_deserializing, skip_serializing_if = "Option::is_none")]
    provider_request: Option<ProviderRequest>,
    #[serde(skip_deserializing, skip_serializing_if = "Option::is_none")]
    user_request: Option<UserRequest>,
}
fn present_window_ref<'de, D: serde::Deserializer<'de>>(
    deserializer: D,
) -> Result<Option<String>, D::Error> {
    String::deserialize(deserializer).map(Some)
}

impl Action {
    fn valid(&self, target: &str) -> bool {
        if !allowed_action(target, &self.action) {
            return false;
        }
        if self
            .window_ref
            .as_deref()
            .is_some_and(|reference| self.action != "snapshot" || !valid_ref(reference))
        {
            return false;
        }
        if (self.action == "browser_open_external") != self.browser_package.is_some()
            || self.browser_package.as_deref().is_some_and(|id| !crate::report::valid_cdp_package(id)) {
            return false;
        }
        if (self.action == "cdp_select") != self.target_id.is_some()
            || self
                .target_id
                .as_deref()
                .is_some_and(|id| !valid_cdp_target(id))
        {
            return false;
        }
        if self.action == "user_request" {
            return self.url.is_none()
                && self.direction.is_none()
                && self.text.is_none()
                && self.reference.is_none()
                && self.command.is_none()
                && self.file.is_none()
                && self.process.is_none()
                && self.provider_request.is_none()
                && self.user_request.as_ref().is_some_and(UserRequest::valid);
        }
        if self.user_request.is_some() {
            return false;
        }
        if self.action == "mcp_provider" {
            return self.url.is_none()
                && self.direction.is_none()
                && self.text.is_none()
                && self.reference.is_none()
                && self.command.is_none()
                && self.file.is_none()
                && self.process.is_none()
                && self
                    .provider_request
                    .as_ref()
                    .is_some_and(ProviderRequest::valid);
        }
        if self.provider_request.is_some() {
            return false;
        }
        if matches!(self.action.as_str(), "process_start" | "process_io") {
            return self.url.is_none()
                && self.direction.is_none()
                && self.reference.is_none()
                && self.command.is_none()
                && self.file.is_none()
                && match (self.action.as_str(), &self.process) {
                    ("process_start", Some(ProcessAction::Start(start))) => start.valid(),
                    ("process_io", Some(ProcessAction::Io(io))) => io.input.valid(),
                    _ => false,
                };
        }
        if self.process.is_some() {
            return false;
        }
        let fills = matches!(
            self.action.as_str(),
            "set_text" | "browser_fill" | "cdp_fill"
        );
        if fills != self.text.is_some()
            || self
                .text
                .as_deref()
                .is_some_and(|text| !valid_ui_text(text))
        {
            return false;
        }
        if self.action == "file_op" {
            return self.url.is_none()
                && self.direction.is_none()
                && self.reference.is_none()
                && self.command.is_none()
                && self.file.as_ref().is_some_and(|file| file.valid(target));
        }
        if self.file.is_some() {
            return false;
        }
        if self.action == "shell_exec" {
            return self.url.is_none()
                && self.direction.is_none()
                && self.reference.is_none()
                && self.command.as_ref().is_some_and(ShellCommand::valid);
        }
        if self.command.is_some() {
            return false;
        }
        if matches!(
            self.action.as_str(),
            "browser_follow"
                | "browser_click"
                | "browser_fill"
                | "browser_enter"
                | "cdp_click"
                | "cdp_fill"
                | "cdp_enter"
                | "click"
                | "scroll_forward"
                | "scroll_backward"
                | "set_text"
                | "press_enter"
                | "back"
                | "home"
                | "recents"
        ) {
            return self.url.is_none()
                && self.direction.is_none()
                && self.reference.as_deref().is_some_and(valid_ref);
        }
        if self.reference.is_some() {
            return false;
        }
        match self.action.as_str() {
            "browser_open" | "cdp_open" | "browser_open_external" => {
                self.direction.is_none()
                    && self.url.as_ref().is_some_and(|s| {
                        s.len() <= 2048
                            && url::Url::parse(s).is_ok_and(|u| {
                                u.scheme() == "https"
                                    && u.host().is_some()
                                    && u.username().is_empty()
                                    && u.password().is_none()
                            })
                    })
            }
            "browser_scroll" | "cdp_scroll" => {
                self.url.is_none() && matches!(self.direction.as_deref(), Some("up" | "down"))
            }
            _ => self.url.is_none() && self.direction.is_none(),
        }
    }
}
pub(crate) fn valid_cdp_target(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 128
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-'))
}

fn valid_ui_text(text: &str) -> bool {
    text.chars().count() <= 4096
        && !text
            .chars()
            .any(|c| c.is_control() && !matches!(c, '\n' | '\t'))
}

pub(crate) fn valid_ref(s: &str) -> bool {
    s.len() == 36
        && s.bytes().enumerate().all(|(i, b)| {
            if matches!(i, 8 | 13 | 18 | 23) {
                b == b'-'
            } else {
                b.is_ascii_digit() || (b'a'..=b'f').contains(&b)
            }
        })
}

#[derive(Deserialize, Serialize, Clone, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct Link {
    #[serde(rename = "ref")]
    reference: String,
    label: String,
}

#[derive(Deserialize, Serialize, Clone, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct Snapshot {
    origin: String,
    can_go_back: bool,
    can_go_forward: bool,
    ad_blocking: bool,
    links: Vec<Link>,
}
impl Snapshot {
    pub(crate) fn admits(&self, reference: &str) -> bool {
        self.links.iter().any(|link| link.reference == reference)
    }

    pub(crate) fn valid(&self) -> bool {
        let Ok(origin) = url::Url::parse(&self.origin) else {
            return false;
        };
        let canonical = origin.origin().ascii_serialization();
        origin.scheme() == "https"
            && origin.host().is_some()
            && self.origin.len() <= 512
            && (self.origin == canonical || self.origin == format!("{canonical}/"))
            && self.links.len() <= 12
            && self.links.iter().enumerate().all(|(i, link)| {
                valid_ref(&link.reference)
                    && !link.label.trim().is_empty()
                    && link.label.chars().count() <= 100
                    && !link.label.chars().any(char::is_control)
                    && !self.links[..i]
                        .iter()
                        .any(|other| other.reference == link.reference)
            })
    }
}
pub(crate) enum AppControlAdmission {
    Unadmitted,
    Enabled,
    Suspended,
}

struct AppControl {
    epoch: u64,
    enabled: bool,
    suspend_visible_ui: bool,
}

#[derive(Clone, Copy, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum CommandAdmission {
    ReadyForeground,
    ReadyBackground,
    UserLocked,
    ScreenLocked,
    BackgroundUnavailable,
    PresentationUnavailable,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct BrowserCatalog {
    built_in: bool,
    selected_ready: bool,
    packages: Vec<String>,
}

impl BrowserCatalog {
    pub fn valid(&self) -> bool {
        self.packages.len() <= 64 && self.packages.iter().all(|id| crate::report::valid_cdp_package(id))
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum RouteAdmission { Admitted, NeedsFacts, Changed }

struct Session {
    wake: crate::phone_wake::Wake,
    fact_demand: crate::phone_facts::Demand,
    file_routes: Option<(Facts, Duration)>,
    file_routes_unavailable: bool,
    id: String,
    script_runs: crate::script_runs::ScriptRuns,
    script_store: crate::script_store::ScriptStore,
    script_history: crate::script_history::ScriptHistory,
    targets: Vec<String>,
    app_control: Option<AppControl>,
    app_control_revoked: bool,
    app_control_admitted_at: u64,
    user_requests_supported: bool,
    command_admission: Option<(CommandAdmission, Duration)>,
    cdp_backend: Option<String>,
    cdp_backend_revision: Option<String>,
    browser_catalog: Option<BrowserCatalog>,
    seen: Duration,
    directories: VecDeque<Directory>,
    process_modes: Vec<String>,
    process_generation: u64,
    runs: Vec<Run>,
    reclaim_block: Option<ReclaimBlock>,
    submissions: Submissions,
}

pub struct Directory {
    pub(crate) file_route: Option<Marker>,
    pub(crate) file_only: bool,
    token: String,
    pub target: String,
    pub path: String,
    pub uid: u32,
}

#[derive(Clone, Copy, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
enum ProcessObservationState {
    Finished,
    Retired,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ProcessObservation {
    id: String,
    state: ProcessObservationState,
}

// The deferred admission is scoped to this exact Session, never transferred
// to a successor. Keep the original diagnostic and BOOTTIME observation.
#[derive(Clone, Copy, PartialEq, Eq)]
struct ReclaimCapacity {
    jobs: usize,
    active: usize,
    bytes: usize,
}

impl ReclaimCapacity {
    fn improved_since(self, old: Self) -> bool {
        self.jobs < old.jobs || self.active < old.active || self.bytes < old.bytes
    }
}

#[derive(PartialEq, Eq)]
struct ReclaimKey {
    id: String,
    uid: u32,
    cursor: u64,
    deadline: Duration,
    generation: u64,
}

struct ReclaimBlock {
    key: ReclaimKey,
    capacity: ReclaimCapacity,
    checked_at: Duration,
    error: &'static str,
}

struct Run {
    token: String,
    id: String,
    target: String,
    uid: Option<u32>,
    exited: bool,
    covered_output: u64,
    drained: Option<ProcessOutput>,
    reclaim_after: Option<Duration>,
    expired_output: bool,
}

impl Run {
    fn observe_output(&mut self, output: &ProcessOutput, requested: u64) {
        self.exited |= output.exited();
        let (covered, drained) = output.drain_progress(self.covered_output, requested);
        if self.expired_output && covered > self.covered_output {
            // Continue on the next idle poll only when the phone made progress.
            self.reclaim_after = Some(Duration::ZERO);
        }
        self.covered_output = covered;
        if drained {
            self.drained = Some(output.clone());
        }
    }
}

/// A failed process handoff exposes only a fixed phase, never an exception or command.
#[derive(Clone, Copy, Deserialize, Serialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum ProcessStartFailure {
    BeforeClaim,
    AfterClaimBeforeStart,
    ExecutionIdentityUnavailable,
    ExecutionAuthorizationUnavailable,
    ResourceCapacity,
    LocalWorkerSetup,
    WorkerLaunchRejected,
    WorkerHandshakeUnavailable,
    TermuxServiceNotStarted,
    TermuxServiceStateRejected,
    TermuxServicePermissionDenied,
    TermuxServiceStartFailed,
}

impl ProcessStartFailure {
    fn supplied_by_phone(self, target: &str) -> bool {
        match self {
            Self::BeforeClaim | Self::AfterClaimBeforeStart => false,
            Self::TermuxServiceNotStarted
            | Self::TermuxServiceStateRejected
            | Self::TermuxServicePermissionDenied
            | Self::TermuxServiceStartFailed => target == "termux",
            _ => true,
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(tag = "source", rename_all = "snake_case", deny_unknown_fields)]
pub enum ProcessIoFailure {
    Phone {
        phase: ProcessIoPhase,
        cause: ProcessIoCause,
        elapsed_ms: u32,
    },
    GenerationAdvanced {},
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ProcessIoPhase {
    RequestSetup,
    WriteRequest,
    ReadHeader,
    ValidateHeader,
    ReadBody,
    DecodeResponse,
    CheckAuthorization,
    ValidateResponse,
    BuildReceipt,
    PublishReceipt,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ProcessIoCause {
    Deadline,
    RemoteEof,
    IoError,
    InvalidResponse,
    AuthorizationWithdrawn,
    Other,
}

struct Job {
    file_only: bool,
    file_route: Option<Marker>,
    id: String,
    owner: String,
    target: String,
    action: Action,
    stage: String,
    ui_revoked: bool,
    snapshot_at_submission: Option<String>,
    deadline: Duration,
    report: Option<Report>,
    process_start_failure: Option<ProcessStartFailure>,
    process_io_failure: Option<ProcessIoFailure>,
    proof_expires_at: Option<Duration>,
    receipt_proof: Option<String>,
    cancel_proof: Option<String>,
    reference_proof: Option<String>,
    expected_uid: Option<u32>,
    directory_token: Option<String>,
    process_generation: Option<u64>,
    payload_bytes: usize,
    result_bytes: usize,
    // Keep even proof-less receipts through the request-key recovery window.
    // None means the originating pairing has ended and its keys are revoked.
    retain_until: Option<Duration>,
}
impl Job {
    fn charged_bytes(&self) -> usize {
        self.payload_bytes
            + if self.active() {
                JOB_RESULT_BYTES
            } else {
                self.result_bytes
            }
    }

    fn requests_provider_consent(&self) -> bool {
        self.action
            .provider_request
            .as_ref()
            .is_some_and(ProviderRequest::requests_consent)
    }

    fn active(&self) -> bool {
        matches!(
            self.stage.as_str(),
            "queued" | "awaiting_approval" | "awaiting_provider_consent" | "claimed"
        )
    }
    fn status(&self) -> Value {
        json!({"id":self.id,"outcome":self.stage})
    }
    fn receipt(&self) -> Value {
        let mut result = self.status();
        if let Some(failure) = self.process_start_failure {
            result["process_start_failure"] = json!(failure);
        }
        if let Some(failure) = self.process_io_failure {
            result["process_io_failure"] = json!(failure);
        }
        if self.action.action == "workspace_status" && self.stage == "completed" {
            result["working_directory"] = json!("/data/data/com.termux/files/home");
        }
        if let Some(report) = &self.report {
            result
                .as_object_mut()
                .unwrap()
                .extend(json!(report).as_object().unwrap().clone());
        }
        result
    }
    fn accepts_proof(&self, now: Option<Duration>, expected: Option<&str>, proof: &str) -> bool {
        now.zip(self.proof_expires_at)
            .is_some_and(|(now, expiry)| now < expiry)
            && crate::valid_token(proof)
            && expected
                .is_some_and(|expected| bool::from(expected.as_bytes().ct_eq(proof.as_bytes())))
    }
}
#[derive(Default)]
pub struct Hub {
    session: Option<Session>,
    lease_expired_session: Option<String>,
    jobs: VecDeque<Job>,
    last_snapshot: Option<String>,
}

fn valid_targets(targets: &[String]) -> bool {
    !targets.is_empty()
        && targets.len() <= 4
        && targets.iter().enumerate().all(|(i, target)| {
            matches!(target.as_str(), "android" | "termux" | "shizuku" | "root")
                && !targets[..i].contains(target)
        })
}

fn valid_process_modes(modes: &[String], targets: &[String]) -> bool {
    modes.is_empty() || valid_targets(modes) && modes.iter().all(|mode| targets.contains(mode))
}

impl Hub {
    fn pairing_elapsed(&self) -> Option<Duration> {
        self.session.as_ref()?.submissions.pairing_elapsed()
    }

    fn signal_phone_wake(&self) {
        if let Some(session) = self.session.as_ref() {
            session.wake.changed();
        }
    }

    fn wake_session(&self, id: &str) -> Result<&Session, StatusCode> {
        let Some(session) = self.session.as_ref().filter(|session| session.id == id) else {
            return Err(if self.lease_expired_session.as_deref() == Some(id) {
                StatusCode::GONE
            } else { StatusCode::UNAUTHORIZED });
        };
        let now = self.pairing_elapsed().ok_or(StatusCode::SERVICE_UNAVAILABLE)?;
        if now.saturating_sub(session.seen) >= LEASE { return Err(StatusCode::GONE); }
        Ok(session)
    }

    pub(crate) fn current_phone_wake_revision(&self) -> Option<u64> {
        self.session.as_ref().map(|session| session.wake.revision())
    }

    #[cfg(test)]
    fn phone_wake_revision(&self, id: &str) -> Result<u64, StatusCode> {
        Ok(self.wake_session(id)?.wake.revision())
    }

    pub(crate) fn phone_wake_revision_for_waiter(&self, id: &str, waiter: &crate::phone_wake::Waiter) -> Result<u64, StatusCode> {
        let session = self.wake_session(id)?;
        if !session.wake.owns(waiter) { return Err(StatusCode::UNAUTHORIZED); }
        Ok(session.wake.revision())
    }

    pub(crate) fn subscribe_phone_wake(&self, id: &str) -> Result<crate::phone_wake::Waiter, StatusCode> {
        self.wake_session(id)?.wake.subscribe().ok_or(StatusCode::CONFLICT)
    }

    pub(crate) fn phone_wait_budget(&self, id: &str, waiter: &crate::phone_wake::Waiter)
        -> Result<Duration, StatusCode>
    {
        let session = self.wake_session(id)?;
        if !session.wake.owns(waiter) { return Err(StatusCode::UNAUTHORIZED); }
        let now = self.pairing_elapsed().ok_or(StatusCode::SERVICE_UNAVAILABLE)?;
        let remaining = LEASE.saturating_sub(now.saturating_sub(session.seen));
        Ok(self.next_reclaim_wake(id, waiter)?.map_or(remaining, |reclaim| remaining.min(reclaim)))
    }

    pub fn sweep(&mut self) {
        self.sweep_at(self.pairing_elapsed());
    }

    fn sweep_at(&mut self, now: Option<Duration>) {
        let Some(now) = now else {
            if self.connected() {
                self.disconnect();
            }
            return;
        };
        if let Some(session) = &mut self.session {
            session.script_store.prune(std::time::Instant::now());
            session.script_runs.prune();
        }
        let mut wake = false;
        for job in &mut self.jobs {
            if job.proof_expires_at.is_some_and(|expiry| now >= expiry) {
                job.proof_expires_at = None;
                job.receipt_proof = None;
                job.cancel_proof = None;
                job.reference_proof = None;
            }
            if job.active() && !job.requests_provider_consent() && now >= job.deadline {
                wake = true;
                job.directory_token = None;
                job.stage = if job.stage == "claimed" {
                    if let (Some(session), Some(ProcessAction::Io(io))) =
                        (&mut self.session, &job.action.process)
                    {
                        // Retire the handle with the unknown outcome; a later
                        // phone report cannot change the terminal receipt.
                        session.runs.retain(|run| run.id != io.runner_id);
                    }
                    "unknown"
                } else {
                    "expired"
                }
                .into();
            }
        }
        let expired = self
            .session
            .as_ref()
            .filter(|session| now.saturating_sub(session.seen) >= LEASE)
            .map(|session| session.id.clone());
        if expired.is_some() {
            self.disconnect();
            self.lease_expired_session = expired;
        } else if let Some(session) = &mut self.session {
            session.submissions.prune_expired();
            session.runs.retain(|run| {
                run.uid.is_some() || self.jobs.iter().any(|job| job.id == run.id && job.active())
            });
        }
        let before = self.jobs.len();
        self.prune_history(now);
        if wake || self.jobs.len() < before { self.signal_phone_wake(); }
    }

    fn prune_history(&mut self, now: Duration) {
        let last_snapshot = self.last_snapshot.as_ref();
        let expired = |job: &Job| {
            !job.active()
                && job.retain_until.is_none_or(|until| now >= until)
                && !job.proof_expires_at.is_some_and(|until| now < until)
                && last_snapshot != Some(&job.id)
        };
        // Keep up to 128 expired optional receipts, also bounded to 8 MiB.
        // Never prune live recovery records or output to make a new job fit.
        let mut count = self.jobs.iter().filter(|job| expired(job)).count();
        let mut bytes: usize = self
            .jobs
            .iter()
            .filter(|job| expired(job))
            .map(Job::charged_bytes)
            .sum();
        self.jobs.retain(|job| {
            if (count <= 128 && bytes <= EXPIRED_HISTORY_BYTES) || !expired(job) {
                return true;
            }
            count -= 1;
            bytes -= job.charged_bytes();
            false
        });
    }
    pub fn connected(&self) -> bool {
        self.session.is_some()
    }
    pub(crate) fn app_tool_session(&self) -> Option<&str> {
        self.session.as_ref().map(|session| session.id.as_str())
    }
    pub(crate) fn bind_history_share(&self, scope: &str, capture: &mut crate::script_history::HistoryCapture) {
        if let Some(session) = &self.session {
            session.script_history.bind_share(scope, capture);
        }
    }
    pub(crate) fn script_data(&mut self, pairing: &str) -> Option<(&mut crate::script_store::ScriptStore, &mut crate::script_history::ScriptHistory)> {
        self.sweep();
        let session = self.session.as_mut().filter(|s| s.id == pairing)?;
        Some((&mut session.script_store, &mut session.script_history))
    }
    pub(crate) fn set_script_history_limit(&mut self, limit: usize) {
        if let Some(session) = &mut self.session {
            session.script_history.set_limit(limit);
        }
    }
    pub(crate) fn script_runs(&mut self, pairing: &str) -> Option<&mut crate::script_runs::ScriptRuns> {
        self.session.as_mut().filter(|s| s.id == pairing).map(|s| &mut s.script_runs)
    }
    pub(crate) fn snapshot_authority(
        &mut self,
        session: &str,
        kind: TransferKind,
        id: &str,
        sha256: &str,
    ) -> Option<(String, u32)> {
        self.sweep();
        if self.app_tool_session() != Some(session)
            || !crate::binary_transfer::belongs_to(id, session)
        {
            return None;
        }
        self.jobs.iter().find_map(|job| {
            if job.stage != "completed" || !self.permits(&job.target) {
                return None;
            }
            match &job.report {
                Some(Report::FileResult(file)) if file.matches_snapshot(kind, id, sha256) => {
                    Some((job.target.clone(), file.uid))
                }
                _ => None,
            }
        })
    }

    pub fn targets(&self) -> &[String] {
        self.session.as_ref().map_or(&[], |s| s.targets.as_slice())
    }
    pub fn permits(&self, target: &str) -> bool {
        self.targets().iter().any(|t| t == target)
    }
    pub fn user_requests_supported(&self) -> bool {
        self.session
            .as_ref()
            .is_some_and(|session| session.user_requests_supported)
    }
    /// Phone implementation capability, not user consent. Only the authenticated
    /// session/poll route may update it; Android checks opt-in on dispatch.
    pub fn observe_user_requests_supported(&mut self, supported: bool) {
        let mut changed = false;
        if let Some(session) = &mut self.session {
            changed = session.user_requests_supported != supported;
            session.user_requests_supported = supported;
        }
        if !supported {
            for job in &mut self.jobs {
                if job.action.action == "user_request"
                    && matches!(job.stage.as_str(), "queued" | "awaiting_approval")
                {
                    job.stage = "cancelled".into();
                    changed = true;
                }
            }
        }
        if changed { self.signal_phone_wake(); }
    }
    pub fn app_control(&self) -> bool {
        self.session
            .as_ref()
            .and_then(|session| session.app_control.as_ref())
            .is_some_and(|control| control.enabled)
    }
    pub(crate) fn observe_file_routes(&mut self, facts: Option<Facts>) {
        if let (Some(session), Some(facts)) = (&mut self.session, facts) {
            session.file_routes = Some((facts, session.seen));
            session.file_routes_unavailable = false;
        }
    }

    pub(crate) fn guards_explicit_destination(&self, path: &str) -> bool {
        destination::managed_namespace(path)
    }

    pub(crate) fn file_routes_fresh(&self) -> bool {
        self.pairing_elapsed().is_some_and(|now| self.session.as_ref()
            .and_then(|s| s.file_routes.as_ref())
            .is_some_and(|(_, seen)| now.saturating_sub(*seen) < COMMAND_ADMISSION_FRESHNESS))
    }

    pub(crate) fn begin_fact_wait(&mut self, id: &str)
        -> Result<(crate::phone_facts::Wait, Duration), &'static str>
    {
        let now = self.pairing_elapsed().ok_or("Phone session unavailable")?;
        let remaining = {
            let session = self.wake_session(id).map_err(|_| "Phone session unavailable")?;
            LEASE.saturating_sub(now.saturating_sub(session.seen))
        };
        let session = self.session.as_mut().ok_or("Phone session unavailable")?;
        let (waiter, created) = session.fact_demand.subscribe(ACTIVE_JOB_LIMIT - CONTROL_JOBS)?;
        if created { self.signal_phone_wake(); }
        Ok((waiter, remaining))
    }

    pub(crate) fn fact_wait_current(&self, id: &str, waiter: &crate::phone_facts::Wait) -> bool {
        self.wake_session(id).is_ok_and(|session| session.fact_demand.owns(waiter) && waiter.completed())
    }

    pub(crate) fn fact_owner_current(&self, id: &str, owner: &crate::phone_facts::Owner) -> bool {
        self.wake_session(id).is_ok_and(|session| session.fact_demand.owns_token(owner))
    }

    #[cfg(test)]
    pub(crate) fn fact_waiter_count(&self) -> usize {
        self.session.as_ref().map_or(0, |s| s.fact_demand.waiter_count())
    }

    pub(crate) fn fact_request_id(&self) -> Option<u64> {
        self.session.as_ref()?.fact_demand.pending_id()
    }

    /// Only exact observation of the demanded generation completes a parked
    /// original. Earlier/no-token regular observations cannot do so.
    pub(crate) fn observe_poll_facts(&mut self, routes: Option<Facts>, admission: Option<CommandAdmission>,
        generation: Option<u64>) -> Result<(), StatusCode>
    {
        if let Some(generation) = generation {
            // A canceled, delayed, or duplicate observation is not fresh
            // evidence for any successor generation or session-wide cache.
            if self.fact_request_id() != Some(generation) { return Ok(()); }
            if routes.is_none() || admission.is_none() { return Err(StatusCode::BAD_REQUEST); }
        }
        self.observe_file_routes(routes);
        self.observe_command_admission(admission);
        if let (Some(generation), Some(session)) = (generation, self.session.as_mut()) {
            if session.fact_demand.complete(generation) { self.signal_phone_wake(); }
        }
        Ok(())
    }

    /// Actual unavailable route evidence is not authority denial. Keep the
    /// original queued job and retire this exact demand without timer retry.
    pub(crate) fn observe_poll_fact_failure(&mut self, admission: Option<CommandAdmission>,
        generation: Option<u64>) {
        if generation.is_some() && self.fact_request_id() != generation { return; }
        if let Some(session) = self.session.as_mut() {
            session.file_routes = None;
            session.file_routes_unavailable = true;
            session.command_admission = admission.map(|value| (value, session.seen));
            if let Some(generation) = generation {
                if session.fact_demand.unavailable(generation) { self.signal_phone_wake(); }
            }
        }
    }

    pub(crate) fn file_destination(
        &self,
        path: &str,
        mutation: bool,
        target: Option<&str>,
    ) -> Result<(String, Authority, Marker), &'static str> {
        let now = self.pairing_elapsed().ok_or("Phone session unavailable")?;
        let (facts, _) = self
            .session
            .as_ref()
            .and_then(|s| s.file_routes.as_ref())
            .filter(|(_, seen)| now.saturating_sub(*seen) < COMMAND_ADMISSION_FRESHNESS)
            .ok_or("Phone file routing facts unavailable")?;
        self.file_destination_with_facts(path, mutation, target, facts)
    }

    fn file_destination_with_facts(
        &self,
        path: &str,
        mutation: bool,
        target: Option<&str>,
        facts: &Facts,
    ) -> Result<(String, Authority, Marker), &'static str> {
        let destination = destination::classify(
            path,
            facts.android_uid,
            &facts.files_root,
            facts.mounted_primary.as_deref(),
        )?;
        let use_root = facts.verified_root
            && self.permits("root")
            && target.is_none_or(|requested| requested == "root");
        let authority = destination.authority(
            mutation,
            facts.android_uid,
            facts.termux_uid,
            use_root,
            facts.all_files,
        )?;
        let marker = Marker {
            root: destination.root,
            scope: destination.scope,
        };
        if !self.permits(authority.target)
            || target.is_some_and(|requested| requested != authority.target)
        {
            return Err("File destination authority unavailable");
        }
        Ok((destination.path, authority, marker))
    }

    pub fn command_admission(&self) -> Option<CommandAdmission> {
        let now = self.pairing_elapsed()?;
        self.session
            .as_ref()?
            .command_admission
            .filter(|(_, reported)| now.saturating_sub(*reported) < COMMAND_ADMISSION_FRESHNESS)
            .map(|(admission, _)| admission)
    }

    pub fn observe_command_admission(&mut self, admission: Option<CommandAdmission>) {
        if let (Some(session), Some(admission)) = (&mut self.session, admission) {
            session.command_admission = Some((admission, session.seen));
        }
    }

    pub fn process_modes(&self) -> &[String] {
        self.session
            .as_ref()
            .map_or(&[], |s| s.process_modes.as_slice())
    }

    /// Stage dormant App control. The phone supplies a fresh epoch after an explicit OS grant.
    pub fn admit_app_control(&mut self) -> Reply {
        self.admit_app_control_at(None)
    }

    pub fn admit_app_control_at(&mut self, explicit_epoch: Option<u64>) -> Reply {
        let session = self.session.as_mut().ok_or(StatusCode::UNAUTHORIZED)?;
        if let Some(epoch) = explicit_epoch {
            if let Some(control) = &session.app_control {
                if session.app_control_admitted_at != epoch {
                    return Err(StatusCode::CONFLICT);
                }
                return Ok(
                    json!({"app_control": control.enabled, "app_control_epoch": control.epoch}),
                );
            }
            if session.app_control_admitted_at.checked_add(1) != Some(epoch) {
                return Err(StatusCode::CONFLICT);
            }
            session.app_control_revoked = false;
            session.app_control_admitted_at = epoch;
        } else if session.app_control_revoked
            || !session.targets.iter().any(|target| target == "android")
        {
            return Err(StatusCode::CONFLICT);
        } else if session.app_control_admitted_at == 0 {
            session.app_control_admitted_at = 1;
        }
        let changed = session.app_control.is_none();
        let control = session.app_control.get_or_insert(AppControl {
            epoch: session.app_control_admitted_at,
            enabled: false,
            suspend_visible_ui: false,
        });
        let response = json!({"app_control": control.enabled, "app_control_epoch": control.epoch});
        if changed { self.signal_phone_wake(); }
        Ok(response)
    }

    /// Withdraw App control and reject all operations tied to its old epoch.
    pub fn revoke_app_control(&mut self) -> Reply {
        let session = self.session.as_mut().ok_or(StatusCode::UNAUTHORIZED)?;
        let changed = !session.app_control_revoked;
        if changed {
            session.app_control_admitted_at = session.app_control.as_ref().map_or(
                session.app_control_admitted_at.saturating_add(1),
                |control| control.epoch,
            );
        }
        session.app_control_revoked = true;
        let epoch = session.app_control_admitted_at;
        let retire_visible = session
            .app_control
            .take()
            .is_some_and(|control| control.suspend_visible_ui);
        let jobs_changed = self.retire_visible_jobs(retire_visible);
        if changed || jobs_changed { self.signal_phone_wake(); }
        Ok(json!({"app_control": false, "app_control_epoch": epoch}))
    }

    pub fn set_app_control_enabled(&mut self, expected_epoch: u64, enabled: bool) -> Reply {
        let session = self.session.as_mut().ok_or(StatusCode::UNAUTHORIZED)?;
        let control = session.app_control.as_mut().ok_or(StatusCode::CONFLICT)?;
        let changed = control.enabled != enabled;
        if changed {
            if control.epoch != expected_epoch || control.epoch == i64::MAX as u64 {
                return Err(StatusCode::CONFLICT);
            }
            control.epoch += 1;
            control.enabled = enabled;
            control.suspend_visible_ui = true;
        } else if expected_epoch == 0 || control.epoch - 1 != expected_epoch {
            return Err(StatusCode::CONFLICT);
        }
        let epoch = control.epoch;
        if changed && !enabled {
            self.retire_visible_jobs(true);
        }
        if changed { self.signal_phone_wake(); }
        Ok(json!({"app_control":enabled,"app_control_epoch":epoch}))
    }

    fn retire_visible_jobs(&mut self, retire_visible: bool) -> bool {
        let mut changed = false;
        if retire_visible {
            self.last_snapshot = None;
        }
        let installed_cdp = self
            .session
            .as_ref()
            .is_some_and(|session| session.cdp_backend.is_some());
        for job in &mut self.jobs {
            if retire_visible {
                job.reference_proof = None;
            }
            if !(job.active() && job.requests_provider_consent())
                && !(retire_visible && visible_ui_action(&job.action.action, installed_cdp))
            {
                continue;
            }
            changed |= !job.ui_revoked || job.active();
            job.ui_revoked = true;
            if job.active() {
                job.stage = if job.stage == "claimed" {
                    "unknown"
                } else {
                    "cancelled"
                }
                .into();
            }
        }
        changed
    }

    pub fn request_scope(&self) -> Option<(&str, u64)> {
        self.session
            .as_ref()
            .and_then(|session| Some((session.submissions.scope(), session.submissions.time()?)))
    }

    pub fn submissions(&mut self) -> Result<&mut Submissions, &'static str> {
        self.session
            .as_mut()
            .map(|session| &mut session.submissions)
            .ok_or("Phone session is disconnected")
    }

    pub fn connect(
        &mut self,
        targets: Vec<String>,
        app_control: AppControlAdmission,
        process_modes: Vec<String>,
        process_generation: u64,
    ) -> Reply {
        if !valid_targets(&targets) || !valid_process_modes(&process_modes, &targets) {
            return Err(StatusCode::BAD_REQUEST);
        }
        let app_control = match app_control {
            AppControlAdmission::Unadmitted => None,
            AppControlAdmission::Enabled => Some(true),
            AppControlAdmission::Suspended => Some(false),
        }
        .map(|enabled| AppControl {
            epoch: 1,
            enabled,
            suspend_visible_ui: true,
        });
        if app_control.is_some() && !targets.iter().any(|target| target == "android") {
            return Err(StatusCode::BAD_REQUEST);
        }
        if self.connected() {
            return Err(StatusCode::CONFLICT);
        }
        let id = random_id();
        let mut response = json!({"session":id,"workspace_unknown":true,"file_routes":true,"root_shell":true,"command_admission":true});
        response["process_output_end_v1"] = json!(true);
        response["browser_catalog_supported"] = json!(true);
        response["cdp_backend_supported"] = json!(true);
        response["user_requests_supported"] = json!(true);
        response["script_history_limit_supported"] = json!(true);
        response["wake_stream_v1"] = json!(true);
        response["facts_demand_v1"] = json!(true);
        response["command_facts_freshness_ms"] = json!(COMMAND_ADMISSION_FRESHNESS.as_millis() as u64);
        response["idle_events_v1"] = json!(true);
        response["transport_lease_ms"] = json!(LEASE.as_millis() as u64);
        response["wake_wait_budget_ms"] = json!(LEASE.as_millis() as u64);
        response["app_control"] =
            json!(app_control.as_ref().is_some_and(|control| control.enabled));
        if let Some(control) = &app_control {
            response["app_control_epoch"] = json!(control.epoch);
        }
        if !process_modes.is_empty() {
            response["process_modes"] = json!(process_modes);
        }
        let submissions = Submissions::new(random_id());
        let seen = submissions
            .pairing_elapsed()
            .ok_or(StatusCode::SERVICE_UNAVAILABLE)?;
        self.lease_expired_session = None;
        self.session = Some(Session {
            wake: Default::default(),
            fact_demand: Default::default(),
            id: id.clone(),
            script_runs: Default::default(),
            script_store: crate::script_store::ScriptStore::new(),
            script_history: Default::default(),
            targets,
            app_control_admitted_at: if app_control.is_some() { 1 } else { 0 },
            app_control,
            app_control_revoked: false,
            user_requests_supported: false,
            file_routes: None,
            file_routes_unavailable: false,
            command_admission: None,
            cdp_backend: None,
            cdp_backend_revision: None,
            browser_catalog: None,
            seen,
            directories: VecDeque::new(),
            process_modes,
            process_generation,
            runs: Vec::new(),
            reclaim_block: None,
            submissions,
        });
        Ok(response)
    }

    pub fn add_targets(&mut self, targets: Vec<String>, process_modes: Vec<String>) -> Reply {
        if !valid_targets(&targets) {
            return Err(StatusCode::BAD_REQUEST);
        }
        let session = self.session.as_mut().ok_or(StatusCode::UNAUTHORIZED)?;
        let mut merged_targets = session.targets.clone();
        for target in targets {
            if !merged_targets.contains(&target) {
                merged_targets.push(target);
            }
        }
        if !valid_process_modes(&process_modes, &merged_targets) {
            return Err(StatusCode::BAD_REQUEST);
        }
        let mut changed = session.targets != merged_targets;
        session.targets = merged_targets;
        for mode in process_modes {
            if !session.process_modes.contains(&mode) {
                session.process_modes.push(mode);
                changed = true;
            }
        }
        let mut response = json!({"session":session.id,"targets":session.targets});
        if !session.process_modes.is_empty() {
            response["process_modes"] = json!(session.process_modes);
        }
        if changed { self.signal_phone_wake(); }
        Ok(response)
    }
    pub fn authenticate(&mut self, id: &str) -> Result<(), StatusCode> {
        let now = self.pairing_elapsed();
        self.sweep_at(now);
        let session = self.session.as_mut().filter(|session| session.id == id);
        if let (Some(session), Some(now)) = (session, now) {
            session.seen = now;
            Ok(())
        } else if self.lease_expired_session.as_deref() == Some(id) {
            Err(StatusCode::GONE)
        } else {
            Err(StatusCode::UNAUTHORIZED)
        }
    }

    /// Transport liveness only: the existing exact session authentication
    /// and BOOTTIME sweep/lease renewal, with no ordinary poll or fact update.
    pub(crate) fn heartbeat(&mut self, id: &str) -> Result<Value, StatusCode> {
        self.authenticate(id)?;
        let now = self.pairing_elapsed().ok_or(StatusCode::SERVICE_UNAVAILABLE)?;
        let session = self.session.as_ref().filter(|session| session.id == id)
            .ok_or(StatusCode::UNAUTHORIZED)?;
        let remaining = LEASE.saturating_sub(now.saturating_sub(session.seen));
        if remaining.is_zero() { return Err(StatusCode::GONE); }
        Ok(json!({"lease_ms": LEASE.as_millis(), "remaining_ms": remaining.as_millis()}))
    }

    pub fn observe_process_generation(&mut self, generation: u64) -> Result<(), StatusCode> {
        let session = self.session.as_mut().ok_or(StatusCode::UNAUTHORIZED)?;
        if generation < session.process_generation {
            return Err(StatusCode::CONFLICT);
        }
        if generation > session.process_generation {
            session.process_generation = generation;
            session.runs.clear();
            session.reclaim_block = None;
            for job in &mut self.jobs {
                if job.active() && job.process_generation.is_some_and(|old| old < generation) {
                    job.stage = if job.stage == "claimed" {
                        if job.target == "termux"
                            && matches!(job.action.process.as_ref(), Some(ProcessAction::Io(_)))
                        {
                            job.process_io_failure = Some(ProcessIoFailure::GenerationAdvanced {});
                        }
                        "unknown"
                    } else {
                        "cancelled"
                    }
                    .into();
                }
            }
            self.signal_phone_wake();
        }
        Ok(())
    }
    pub fn observe_processes(
        &mut self,
        generation: u64,
        observations: &[ProcessObservation],
    ) -> Result<(), StatusCode> {
        let mut seen = HashSet::new();
        if observations.iter().any(|observation| {
            observation.id.len() != 32
                || !observation
                    .id
                    .bytes()
                    .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
                || !seen.insert(observation.id.as_str())
        }) {
            return Err(StatusCode::BAD_REQUEST);
        }
        self.observe_process_generation(generation)?;
        let session = self.session.as_mut().ok_or(StatusCode::UNAUTHORIZED)?;
        let mut changed = false;
        for observation in observations {
            match observation.state {
                ProcessObservationState::Finished => {
                    if let Some(run) = session
                        .runs
                        .iter_mut()
                        .find(|run| run.id == observation.id && run.uid.is_some())
                    {
                        changed |= !run.exited;
                        run.exited = true;
                    }
                }
                ProcessObservationState::Retired => {
                    // A START result can arrive after its retirement poll when the
                    // phone lost the result ACK. Remove even an unbound run; the
                    // late result keeps its receipt but must not recreate a handle.
                    let count = session.runs.len();
                    session
                        .runs
                        .retain(|run| run.id != observation.id);
                    changed |= count != session.runs.len();
                }
            }
        }
        if changed { self.signal_phone_wake(); }
        Ok(())
    }

    pub fn disconnect(&mut self) {
        self.session = None;
        self.lease_expired_session = None;
        self.last_snapshot = None;
        for j in &mut self.jobs {
            j.retain_until = None;
            j.proof_expires_at = None;
            j.receipt_proof = None;
            j.cancel_proof = None;
            j.reference_proof = None;
            j.directory_token = None;
            if j.active() {
                j.stage = if j.stage == "claimed" {
                    "unknown"
                } else {
                    "cancelled"
                }
                .into();
            }
        }
    }
    pub fn submit(
        &mut self,
        owner: &str,
        target: &str,
        action: Action,
        continuations: Continuations,
    ) -> Result<Value, &'static str> {
        self.submit_with_uid(owner, target, action, continuations, None)
    }

    pub fn directory(&self, token: &str) -> Result<&Directory, &'static str> {
        self.session
            .as_ref()
            .filter(|_| crate::valid_token(token))
            .and_then(|session| {
                session.directories.iter().find(|directory| {
                    bool::from(directory.token.as_bytes().ct_eq(token.as_bytes()))
                })
            })
            .ok_or("Unknown or inactive directory context")
    }

    pub fn submit_user_request(
        &mut self,
        owner: &str,
        request: UserRequest,
        continuations: Continuations,
    ) -> Result<Value, &'static str> {
        self.submit(
            owner,
            "android",
            Action {
                action: "user_request".into(),
                url: None,
                browser_package: None,
                target_id: None,
                window_ref: None,
                direction: None,
                text: None,
                reference: None,
                command: None,
                file: None,
                process: None,
                provider_request: None,
                user_request: Some(request),
            },
            continuations,
        )
    }

    pub fn submit_provider(
        &mut self,
        owner: &str,
        request: ProviderRequest,
        continuations: Continuations,
    ) -> Result<Value, &'static str> {
        if request.requests_consent() {
            if !request.valid() || !self.permits("android") {
                return Err("Provider consent requires an enabled Android target");
            }
            let now = self.pairing_elapsed().ok_or("Pairing clock unavailable")?;
            self.sweep_at(Some(now));
            if !self.connected() {
                return Err("Phone session is disconnected");
            }
            let matching = self
                .jobs
                .iter_mut()
                .find(|job| job.active() && job.requests_provider_consent());
            if let Some(job) = matching {
                if job.owner != owner || job.action.provider_request.as_ref() != Some(&request) {
                    return Err("Another provider consent request is pending");
                }
                let mut receipt = job.status();
                if continuations.receipt || continuations.cancel {
                    let deadline = now
                        .checked_add(CONTINUATION_LIFE)
                        .ok_or("Pairing clock unavailable")?;
                    job.proof_expires_at.get_or_insert(deadline);
                }
                if continuations.receipt {
                    receipt["receipt_proof"] =
                        json!(job.receipt_proof.get_or_insert_with(random_hex::<32>));
                }
                if continuations.cancel && job.stage != "claimed" {
                    receipt["cancel_proof"] =
                        json!(job.cancel_proof.get_or_insert_with(random_hex::<32>));
                }
                return Ok(receipt);
            }
        }
        self.submit(
            owner,
            "android",
            Action {
                action: "mcp_provider".into(),
                url: None,
                browser_package: None,
                target_id: None,
                window_ref: None,
                direction: None,
                text: None,
                reference: None,
                command: None,
                file: None,
                process: None,
                provider_request: Some(request),
                user_request: None,
            },
            continuations,
        )
    }

    pub fn observe_browser_catalog(&mut self, catalog: BrowserCatalog) -> Result<(), StatusCode> {
        self.session.as_mut().ok_or(StatusCode::CONFLICT)?.browser_catalog = Some(catalog);
        Ok(())
    }

    // Effective selected readiness is independent of the package inventory.
    // A failed package lookup must not fabricate an empty catalog.
    pub(crate) fn observe_browser_readiness(&mut self, built_in: bool, selected_ready: bool) -> Result<(), StatusCode> {
        if let Some(catalog) = self.session.as_mut().ok_or(StatusCode::CONFLICT)?.browser_catalog.as_mut() {
            catalog.built_in = built_in;
            catalog.selected_ready = selected_ready;
        }
        Ok(())
    }

    pub fn browsers(&self) -> Result<Value, &'static str> {
        let session = self.session.as_ref().ok_or("Phone session is disconnected")?;
        let catalog = session.browser_catalog.as_ref().ok_or("Browser discovery is unavailable for this phone session")?;
        let selected = session.cdp_backend.as_deref();
        let connected = self.connected_browser(catalog, selected);
        let mut browsers = vec![json!({"id":"control","automation":if catalog.built_in && self.permits("android") { "visible_control" } else { "unavailable" }})];
        if let Some(package) = selected {
            browsers.push(json!({"id":package,"automation":if catalog.selected_ready { "connected_endpoint" } else { "selected_endpoint_requires_authorization" }}));
        }
        for package in &catalog.packages {
            if Some(package.as_str()) != selected {
                browsers.push(json!({"id":package,"automation":if self.permits("android") { "open_only" } else { "unavailable" }}));
            }
        }
        Ok(json!({"connected":connected,"selected_package":selected,"browsers":browsers}))
    }

    fn connected_browser<'a>(&self, catalog: &BrowserCatalog, selected: Option<&'a str>) -> Option<&'a str> {
        selected.filter(|_| catalog.selected_ready).or_else(|| {
            (catalog.built_in && self.permits("android")).then_some("control")
        })
    }

    pub fn browser_action(&self, action: &str, browser: Option<&str>) -> Result<String, &'static str> {
        let session = self.session.as_ref().ok_or("Phone session is disconnected")?;
        let Some(catalog) = &session.browser_catalog else {
            return if browser.is_none() { Ok(action.to_owned()) } else { Err("Browser choice is unavailable for this phone session") };
        };
        let selected = session.cdp_backend.as_deref();
        let target = match browser {
            None | Some("connected") => self.connected_browser(catalog, selected).ok_or("No browser is connected to this phone session")?,
            Some(id) => id,
        };
        let (_, operation) = action.split_once('_').ok_or("Invalid browser action")?;
        if target == "control" {
            if !catalog.built_in { return Err("Control browser is disabled"); }
            if action.starts_with("browser_") || selected.is_none() {
                return Ok(action.to_owned());
            }
            if matches!(operation, "tabs" | "select" | "status") {
                return Err("This operation is unavailable for the Control browser");
            }
            return Ok(format!("browser_{operation}"));
        }
        if Some(target) != selected {
            if operation == "open" && self.permits("android") && catalog.packages.iter().any(|id| id == target) {
                return Ok("browser_open_external".into());
            }
            return Err("Browser automation is unavailable for this package. Choose an authorized browser from ui/browsers");
        }
        if matches!(operation, "links" | "follow") {
            return Err("Link listing and following are unavailable on this browser");
        }
        Ok(format!("cdp_{operation}"))
    }

    pub fn observe_cdp_backend(&mut self, backend: &str, revision: &str) -> Result<(), StatusCode> {
        if (!backend.is_empty() && !crate::report::valid_cdp_package(backend))
            || revision.len() != 32
            || !revision
                .bytes()
                .all(|byte| byte.is_ascii_digit() || matches!(byte, b'a'..=b'f'))
        {
            return Err(StatusCode::BAD_REQUEST);
        }
        let session = self.session.as_mut().ok_or(StatusCode::CONFLICT)?;
        let selection = (!backend.is_empty()).then_some(backend);
        let changed = session.cdp_backend.as_deref() != selection
            || session
                .cdp_backend_revision
                .as_deref()
                .is_some_and(|previous| previous != revision);
        session.cdp_backend = selection.map(str::to_owned);
        session.cdp_backend_revision = Some(revision.to_owned());
        if changed {
            // The previous selected endpoint cannot establish readiness of
            // a different backend/revision, even if discovery is unavailable.
            if let Some(catalog) = session.browser_catalog.as_mut() { catalog.selected_ready = false; }
            if self.last_snapshot.as_ref().is_some_and(|id| {
                self.jobs
                    .iter()
                    .any(|job| &job.id == id && matches!(job.action.action.as_str(), "cdp_snapshot" | "browser_snapshot" | "browser_links"))
            }) {
                self.last_snapshot = None;
            }
            for job in &mut self.jobs {
                if job.active() && (job.action.action.starts_with("cdp_") || job.action.action.starts_with("browser_")) {
                    job.ui_revoked = true;
                    job.stage = if job.stage == "claimed" {
                        "unknown"
                    } else {
                        "cancelled"
                    }
                    .into();
                }
            }
            self.signal_phone_wake();
        }
        Ok(())
    }

    pub fn submit_file(
        &mut self,
        owner: &str,
        target: &str,
        file: FileRequest,
        continuations: Continuations,
        expected_uid: Option<u32>,
    ) -> Result<Value, &'static str> {
        let action = Action {
            action: "file_op".into(),
            url: None,
            browser_package: None,
            target_id: None,
            window_ref: None,
            direction: None,
            text: None,
            reference: None,
            command: None,
            file: Some(file),
            process: None,
            provider_request: None,
            user_request: None,
        };
        self.submit_with_uid(owner, target, action, continuations, expected_uid)
    }

    pub fn submit_process(
        &mut self,
        owner: &str,
        target: &str,
        process: ProcessAction,
        continuations: Continuations,
        expected_uid: Option<u32>,
    ) -> Result<Value, &'static str> {
        let action = Action {
            action: match process {
                ProcessAction::Start(_) => "process_start",
                ProcessAction::Io(_) => "process_io",
            }
            .into(),
            url: None,
            browser_package: None,
            target_id: None,
            window_ref: None,
            direction: None,
            text: None,
            reference: None,
            command: None,
            file: None,
            process: Some(process),
            provider_request: None,
            user_request: None,
        };
        self.submit_with_uid(owner, target, action, continuations, expected_uid)
    }

    pub fn interact(
        &mut self,
        owner: &str,
        token: &str,
        input: ProcessInput,
        continuations: Continuations,
    ) -> Result<Value, &'static str> {
        if !input.valid() {
            return Err("Invalid process input");
        }
        let run = self
            .session
            .as_mut()
            .filter(|_| crate::valid_token(token))
            .and_then(|session| {
                session
                    .runs
                    .iter()
                    .find(|run| bool::from(run.token.as_bytes().ct_eq(token.as_bytes())))
            })
            .ok_or("Unknown run")?;
        let runner_id = run.id.clone();
        let Some(uid) = run.uid else {
            let job = self
                .jobs
                .iter_mut()
                .find(|job| job.id == runner_id && job.active())
                .ok_or("Unknown run")?;
            return match input {
                ProcessInput::Read { .. } => Ok(job.status()),
                ProcessInput::Stop if job.stage != "claimed" => {
                    job.stage = "cancelled".into();
                    self.session
                        .as_mut()
                        .unwrap()
                        .runs
                        .retain(|run| run.id != runner_id);
                    let status = job.status();
                    self.signal_phone_wake();
                    Ok(status)
                }
                ProcessInput::Stop => Err("Process startup is claimed; retry stop after startup"),
                _ => Err("Process startup has not been verified"),
            };
        };
        if run.expired_output && !matches!(input, ProcessInput::Stop) {
            return Err(OUTPUT_EXPIRED);
        }
        if run.exited && matches!(input, ProcessInput::Write { .. } | ProcessInput::Eof { .. }) {
            return Err("Process has exited");
        }
        let target = run.target.clone();
        self.submit_process(
            owner,
            &target,
            ProcessAction::Io(ProcessIo { runner_id, input }),
            continuations,
            Some(uid),
        )
    }

    pub fn submit_with_uid(
        &mut self,
        owner: &str,
        target: &str,
        action: Action,
        continuations: Continuations,
        expected_uid: Option<u32>,
    ) -> Result<Value, &'static str> {
        if !action.valid(target) {
            return Err("Invalid action or parameters for the selected phone backend");
        }
        if continuations.issue_reference
            && !matches!(
                action.action.as_str(),
                "browser_links" | "browser_snapshot" | "cdp_snapshot" | "snapshot" | "windows"
            )
        {
            return Err("Reference continuation is only available for a snapshot");
        }
        if continuations.reference.is_some()
            && action.reference.is_none()
            && action.window_ref.is_none()
        {
            return Err("Reference proof requires an action using a reference");
        }
        if !self.connected() {
            return Err("Phone session is disconnected");
        }
        let installed_cdp = self
            .session
            .as_ref()
            .is_some_and(|session| session.cdp_backend.is_some());
        let installed_browser_action =
            installed_cdp && target == "android" && action.action.starts_with("cdp_");
        if let Some(package) = &action.browser_package {
            if self.browser_action("browser_open", Some(package))?.as_str() != "browser_open_external" {
                return Err("Public browser route is unavailable");
            }
        }
        if action.action == "user_request" {
            if !self.user_requests_supported() {
                return Err("User requests are unavailable for this phone session");
            }
        } else if !self.permits(target)
            && !installed_browser_action
            && !(target == "android" && cross_app_action(&action.action) && self.app_control())
        {
            return Err("Target is not enabled for this phone session");
        }
        if action.process.is_some() && !self.process_modes().iter().any(|mode| mode == target) {
            return Err("Processes are unavailable for this mode");
        }
        let app_control_suspended = self
            .session
            .as_ref()
            .and_then(|session| session.app_control.as_ref())
            .is_some_and(|control| !control.enabled && control.suspend_visible_ui);
        if (cross_app_action(&action.action) && !self.app_control())
            || (app_control_suspended && visible_ui_action(&action.action, installed_cdp))
            || (!installed_cdp
                && matches!(
                    action.action.as_str(),
                    "cdp_tabs"
                        | "cdp_select"
                        | "cdp_snapshot"
                        | "cdp_click"
                        | "cdp_fill"
                        | "cdp_enter"
                        | "cdp_scroll"
                ))
        {
            return Err("Action is unavailable in the current control mode");
        }

        let now = self
            .pairing_elapsed()
            .ok_or("Phone session clock is unavailable")?;
        self.sweep_at(Some(now));
        if !self.connected() {
            return Err("Phone session is disconnected");
        }
        let deadline = now
            .checked_add(REQUEST_LIFE)
            .ok_or("Phone session clock is unavailable")?;
        if let Some(reference) = action.reference.as_deref().or(action.window_ref.as_deref()) {
            let issued = self
                .jobs
                .iter()
                .find(|j| Some(&j.id) == self.last_snapshot.as_ref())
                .filter(|j| match continuations.reference.as_ref() {
                    Some(access) => {
                        j.id == access.snapshot_id
                            && j.accepts_proof(
                                Some(now),
                                j.reference_proof.as_deref(),
                                &access.proof,
                            )
                    }
                    None => j.owner == owner,
                })
                .and_then(|j| j.report.as_ref());
            if !issued.is_some_and(|report| report.admits_ref(&action.action, reference)) {
                return Err(if action.action == "browser_follow" {
                    "Unknown or stale browser link"
                } else {
                    "Unknown or stale control reference"
                });
            }
        }
        let retain_until = now
            .checked_add(CONTINUATION_LIFE)
            .ok_or("Continuation proof clock is unavailable")?;
        let proof_expires_at =
            if continuations.receipt || continuations.cancel || continuations.issue_reference {
                Some(retain_until)
            } else {
                None
            };
        // Tools checks an existing request_key replay before reaching this gate;
        // provider/startup coalescing also returns the existing job first.
        let control = matches!(
            &action.process,
            Some(ProcessAction::Io(ProcessIo {
                input: ProcessInput::Read { .. } | ProcessInput::Stop,
                ..
            }))
        );
        let count_limit = JOB_LIMIT - if control { 0 } else { CONTROL_JOBS };
        let active_limit = ACTIVE_JOB_LIMIT - if control { 0 } else { CONTROL_JOBS };
        let byte_limit = JOB_BYTES - if control { 0 } else { CONTROL_BYTES };
        let payload_bytes = serde_json::to_vec(&action)
            .map_err(|_| "Invalid action encoding")?
            .len()
            .saturating_add(owner.len())
            .saturating_add(target.len())
            .saturating_add(JOB_METADATA_BYTES);
        let reserved_bytes = payload_bytes.saturating_add(JOB_RESULT_BYTES);
        let used_bytes: usize = self.jobs.iter().map(Job::charged_bytes).sum();
        if self.jobs.len() >= count_limit
            || self.jobs.iter().filter(|job| job.active()).count() >= active_limit
            || reserved_bytes > byte_limit.saturating_sub(used_bytes)
        {
            return Err(JOB_CAPACITY_ERROR);
        }
        let starting = matches!(&action.process, Some(ProcessAction::Start(_)));
        let recycle_run = if starting {
            let runs = &self.session.as_ref().unwrap().runs;
            let output_bytes =
                runs.iter().filter(|run| run.drained.is_none()).count() * RUN_OUTPUT_RESERVATION;
            if RUN_OUTPUT_RESERVATION > RUN_OUTPUT_BYTES.saturating_sub(output_bytes) {
                return Err(RUN_CAPACITY_ERROR);
            }
            if runs.len() >= RUN_LIMIT {
                // Insertion order bounds terminal recovery without imposing a
                // lifetime launch limit. Keep every in-flight I/O's run stable.
                Some(
                    runs.iter()
                        .position(|run| {
                            run.drained.is_some()
                                && !self.jobs.iter().any(|job| {
                                    job.active()
                                        && matches!(&job.action.process,
                                    Some(ProcessAction::Io(io)) if io.runner_id == run.id)
                                })
                        })
                        .ok_or(RUN_CAPACITY_ERROR)?,
                )
            } else {
                None
            }
        } else {
            None
        };
        let run_token = starting.then(random_hex::<32>);
        let directory_token =
            matches!(&action.file, Some(FileRequest::Cd { .. })).then(random_hex::<32>);
        let process_generation = action
            .process
            .is_some()
            .then(|| self.session.as_ref().unwrap().process_generation);
        let snapshot_at_submission = action
            .reference
            .as_ref()
            .or(action.window_ref.as_ref())
            .and(self.last_snapshot.clone());
        let job = Job {
            file_route: continuations.file_route,
            file_only: continuations.file_only,
            id: random_id(),
            owner: owner.into(),
            target: target.into(),
            action,
            stage: "queued".into(),
            ui_revoked: false,
            snapshot_at_submission,
            deadline,
            report: None,
            process_start_failure: None,
            process_io_failure: None,
            proof_expires_at,
            receipt_proof: continuations.receipt.then(random_hex::<32>),
            cancel_proof: continuations.cancel.then(random_hex::<32>),
            reference_proof: continuations.issue_reference.then(random_hex::<32>),
            expected_uid,
            directory_token,
            process_generation,
            payload_bytes,
            result_bytes: 0,
            retain_until: Some(retain_until),
        };
        let mut result = job.receipt();
        if let Some(proof) = &job.receipt_proof {
            result["receipt_proof"] = json!(proof);
        }
        if let Some(proof) = &job.cancel_proof {
            result["cancel_proof"] = json!(proof);
        }
        if let Some(proof) = &job.reference_proof {
            result["ref_proof"] = json!(proof);
        }
        if let Some(token) = &job.directory_token {
            result["ctx"] = json!(token);
        }
        if let Some(token) = run_token {
            result["run"] = json!(token);
            // All admission checks passed; rejected submissions evict nothing.
            if let Some(index) = recycle_run {
                self.session.as_mut().unwrap().runs.remove(index);
            }
            self.session.as_mut().unwrap().runs.push(Run {
                token,
                id: job.id.clone(),
                target: target.into(),
                uid: None,
                exited: false,
                covered_output: 0,
                drained: None,
                reclaim_after: None,
                expired_output: false,
            });
        }
        if let Some(ProcessAction::Io(io)) = &job.action.process
            && let Some(run) = self
                .session
                .as_mut()
                .unwrap()
                .runs
                .iter_mut()
                .find(|run| run.id == io.runner_id)
        {
            run.reclaim_after = None;
        }
        self.jobs.push_back(job);
        self.signal_phone_wake();
        Ok(result)
    }

    pub fn receipt_with_proof(&self, id: &str, proof: &str) -> Result<Value, &'static str> {
        let now = self.pairing_elapsed();
        self.jobs
            .iter()
            .find(|job| job.id == id && job.accepts_proof(now, job.receipt_proof.as_deref(), proof))
            .map(Job::receipt)
            .ok_or("Unknown request")
    }

    pub fn receipt(&self, owner: &str, id: &str) -> Result<Value, &'static str> {
        self.jobs
            .iter()
            .find(|j| j.owner == owner && j.id == id)
            .map(Job::receipt)
            .ok_or("Unknown request")
    }

    pub fn cancel(
        &mut self,
        owner: &str,
        id: &str,
        proof: Option<&str>,
    ) -> Result<Value, &'static str> {
        let now = self.pairing_elapsed();
        let j = self
            .jobs
            .iter_mut()
            .find(|j| {
                j.id == id
                    && match proof {
                        Some(proof) => j.accepts_proof(now, j.cancel_proof.as_deref(), proof),
                        None => j.owner == owner,
                    }
            })
            .ok_or("Unknown request")?;
        if j.stage == "claimed" {
            return Err("Action already claimed; await outcome");
        }
        let changed = j.active();
        if changed {
            j.stage = "cancelled".into();
            j.directory_token = None;
        }
        let response = if proof.is_some() { j.status() } else { j.receipt() };
        if changed { self.signal_phone_wake(); }
        Ok(response)
    }
    fn finish_released_process(&mut self, index: usize) -> bool {
        let job = &mut self.jobs[index];
        let Some(ProcessAction::Io(io)) = &job.action.process else {
            return false;
        };
        let Some(session) = &mut self.session else {
            return false;
        };
        let Some((uid, frame)) = session
            .runs
            .iter()
            .find(|run| run.id == io.runner_id && run.uid == job.expected_uid)
            .and_then(|run| Some((run.uid?, run.drained.as_ref()?.released_frame(&io.input)?)))
        else {
            return false;
        };
        if matches!(frame, ProcessFrame::Stopped { .. }) {
            session.runs.retain(|run| run.id != io.runner_id);
        }
        job.stage = "completed".into();
        job.report = Some(Report::ProcessResult(ProcessResult {
            runner_id: io.runner_id.clone(),
            uid,
            frame,
        }));
        job.result_bytes = serde_json::to_vec(&job.report).unwrap().len();
        true
    }

    fn reclaim_capacity(&self) -> ReclaimCapacity {
        ReclaimCapacity {
            jobs: self.jobs.len(),
            active: self.jobs.iter().filter(|job| job.active()).count(),
            bytes: self.jobs.iter().map(Job::charged_bytes).sum(),
        }
    }

    fn reclaim_eligible<'a>(&self, session: &'a Session) -> impl Iterator<Item = &'a Run> {
        let pressure = session.runs.iter().filter(|r| r.drained.is_none()).count()
            >= RUN_OUTPUT_BYTES / RUN_OUTPUT_RESERVATION;
        session.runs.iter()
            .filter(move |r| r.drained.is_none() && r.exited && r.uid.is_some())
            .filter(move |r| session.process_modes.contains(&r.target))
            .filter(move |r| pressure || r.expired_output)
            .filter(|r| r.reclaim_after.is_some())
    }

    fn reclaim_key(session: &Session, run: &Run) -> ReclaimKey {
        ReclaimKey {
            id: run.id.clone(),
            uid: run.uid.unwrap(),
            cursor: run.covered_output,
            deadline: run.reclaim_after.unwrap(),
            generation: session.process_generation,
        }
    }

    fn reclaim_blocked(&self, session: &Session, run: &Run) -> bool {
        session.reclaim_block.as_ref().is_some_and(|block| {
            block.key.id == run.id
                && Some(block.key.uid) == run.uid
                && block.key.cursor == run.covered_output
                && Some(block.key.deadline) == run.reclaim_after
                && block.key.generation == session.process_generation
                && (block.error != JOB_CAPACITY_ERROR
                    || !self.reclaim_capacity().improved_since(block.capacity))
        })
    }

    // Read-only C3 integration seam. Return a deadline relative to the exact
    // original owner's BOOTTIME clock, not a transport renewal or authority.
    // The negotiated C3 waiter will use it alongside its lease/fact-demand
    // deadline. Stage B's existing wait/cadence remains unchanged here.
    pub(crate) fn next_reclaim_wake(
        &self, id: &str, waiter: &crate::phone_wake::Waiter,
    ) -> Result<Option<Duration>, StatusCode> {
        let session = self.wake_session(id)?;
        if !session.wake.owns(waiter) { return Err(StatusCode::UNAUTHORIZED); }
        let now = self.pairing_elapsed().ok_or(StatusCode::SERVICE_UNAVAILABLE)?;
        if self.jobs.iter().any(|job| job.active() && !job.requests_provider_consent()) {
            return Ok(None);
        }
        let due = self.reclaim_eligible(session)
            .filter(|r| r.reclaim_after.unwrap() <= now)
            .min_by_key(|r| (!r.expired_output, r.reclaim_after));
        if due.is_some_and(|run| !self.reclaim_blocked(session, run)) {
            return Ok(Some(Duration::ZERO));
        }
        let next_run = self.reclaim_eligible(session)
            .filter_map(|r| r.reclaim_after.filter(|deadline| *deadline > now))
            .min();
        // A real retained history/proof expiry may release charged capacity.
        // Even if the sweep keeps optional history, the next ordinary poll
        // advances checked_at so that the same expiry cannot wake in a loop.
        let next_expiry = due.and_then(|_| session.reclaim_block.as_ref())
            .filter(|block| block.error == JOB_CAPACITY_ERROR)
            .and_then(|block| self.jobs.iter()
                .filter(|j| !j.active() && self.last_snapshot.as_ref() != Some(&j.id))
                .filter_map(|j| j.retain_until.into_iter().chain(j.proof_expires_at).max())
                .filter(|expiry| *expiry > block.checked_at)
                .min());
        Ok(next_run.into_iter().chain(next_expiry).min()
            .map(|deadline| deadline.saturating_sub(now)))
    }

    // The phone holds a matching output reservation. Never fake a drain here.
    // Read through the normal UID/generation-bound queue until both sides accept
    // the same closed empty page. Maintenance has no public receipt or stop op.
    fn reclaim_idle_output(&mut self) {
        let Some(now) = self.pairing_elapsed() else {
            return;
        };
        let Some(session) = self.session.as_mut() else {
            return;
        };
        for run in &mut session.runs {
            if run.drained.is_none() && run.exited && run.uid.is_some() && run.reclaim_after.is_none() {
                run.reclaim_after = now.checked_add(IDLE_OUTPUT_GRACE);
            }
        }
        if self.jobs.iter().any(|job| job.active() && !job.requests_provider_consent()) {
            return;
        }
        let session = self.session.as_ref().unwrap();
        let Some(run) = self.reclaim_eligible(session)
            .filter(|r| r.reclaim_after.unwrap() <= now)
            .min_by_key(|r| (!r.expired_output, r.reclaim_after))
        else {
            return;
        };
        if self.reclaim_blocked(session, run) {
            // Ordinary transport has already swept; retire this observation
            // even when no retained optional receipt was removed.
            self.session.as_mut().unwrap().reclaim_block.as_mut().unwrap().checked_at = now;
            return;
        }
        let key = Self::reclaim_key(session, run);
        let target = run.target.clone();
        let uid = run.uid;
        let id = run.id.clone();
        let io = ProcessIo {
            runner_id: id.clone(),
            input: ProcessInput::Read {
                cursor: run.covered_output,
                limit: Some(crate::process::MAX_BYTES as u64),
            },
        };
        match self.submit_process(
            &random_id(), &target, ProcessAction::Io(io),
            Continuations::default(), uid,
        ) {
            Ok(_) => {
                // Submission can sweep the session. Locate the exact accepted run.
                if let Some(session) = self.session.as_mut() {
                    session.reclaim_block = None;
                    if let Some(run) = session.runs.iter_mut().find(|r| r.id == id) {
                        run.expired_output = true;
                        run.reclaim_after = now.checked_add(Duration::from_secs(30));
                    }
                }
            }
            Err(error) => {
                let capacity = self.reclaim_capacity();
                if let Some(session) = self.session.as_mut() {
                    session.reclaim_block = Some(ReclaimBlock { key, capacity, checked_at: now, error });
                }
            }
        }
    }

    pub fn poll(&mut self) -> Value {
        self.reclaim_idle_output();
        let mut changed = false;
        let offer = self
            .jobs
            .iter_mut()
            .find(|job| {
                matches!(job.stage.as_str(), "queued" | "awaiting_provider_consent")
                    && !job.ui_revoked
                    && job.requests_provider_consent()
            })
            .map(|job| {
                changed |= job.stage != "awaiting_provider_consent";
                job.stage = "awaiting_provider_consent".into();
                let mut request = serde_json::to_value(&job.action).unwrap();
                request["id"] = json!(job.id);
                request["target"] = json!(job.target);
                json!({"request": request})
            });
        let mut reply = self.poll_command(&mut changed);
        if changed { self.signal_phone_wake(); }
        if let Some(offer) = offer {
            reply["provider_consent_offer"] = offer;
        }
        reply
    }

    fn route_admission(&self, job: &Job) -> RouteAdmission {
        let Some(file) = &job.action.file else {
            return if job.file_route.is_none() { RouteAdmission::Admitted } else { RouteAdmission::Changed };
        };
        let Some(marker) = &job.file_route else {
            // An old request submitted before the first facts poll has no
            // bound authority for a newly recognized managed namespace.
            let path = file.path();
            if let FileRequest::Cd { cwd, .. } = file
                && !path.starts_with('/')
            {
                return if self.guards_explicit_destination(&format!("{cwd}/{path}")) {
                    RouteAdmission::Changed
                } else { RouteAdmission::Admitted };
            }
            return if self.guards_explicit_destination(path) { RouteAdmission::Changed } else { RouteAdmission::Admitted };
        };
        if !self.file_routes_fresh() || self.session.as_ref().is_some_and(|s| s.fact_demand.queued_pending()) {
            return RouteAdmission::NeedsFacts;
        }
        let mutation = matches!(file.op(), "write" | "patch" | "delete" | "upload");
        if self.file_destination(file.path(), mutation, Some(&job.target))
            .is_ok_and(|(path, authority, current)| {
                path == file.path() && current == *marker && Some(authority.uid) == job.expected_uid
            }) {
            RouteAdmission::Admitted
        } else { RouteAdmission::Changed }
    }

    fn route_still_admitted(&self, job: &Job) -> bool {
        self.route_admission(job) == RouteAdmission::Admitted
    }

    // Claim observations belong only to the original offered route. They
    // never update the session's full discovery/freshness observation.
    fn scoped_claim_matches(&self, job: &Job, facts: &Facts) -> bool {
        let (Some(file), Some(marker)) = (&job.action.file, &job.file_route) else {
            return false;
        };
        let mutation = matches!(file.op(), "write" | "patch" | "delete" | "upload");
        let matches = |path: &str, mutation| self.file_destination_with_facts(
            path, mutation, Some(&job.target), facts,
        ).is_ok_and(|(resolved, authority, current)| {
            resolved == path && current == *marker && Some(authority.uid) == job.expected_uid
        });
        matches(file.path(), mutation) && match file {
            FileRequest::Cd { cwd, .. } => matches(cwd, false),
            _ => true,
        }
    }

    fn poll_command(&mut self, changed: &mut bool) -> Value {
        let index = loop {
            let has_bound_route = self.jobs.iter().any(|job|
                matches!(job.stage.as_str(), "queued" | "awaiting_approval") && job.file_route.is_some());
            let needs_facts = has_bound_route && (!self.file_routes_fresh()
                || self.session.as_ref().is_some_and(|s| s.fact_demand.queued_pending()));
            if let Some(session) = self.session.as_mut() {
                // The practically unreachable generation overflow leaves jobs
                // intact: never turn absent evidence into authority revocation.
                if session.fact_demand.queued(needs_facts && !session.file_routes_unavailable).unwrap_or(false) {
                    *changed = true;
                }
            }
            if let Some(index) = self.jobs.iter().position(|job|
                matches!(job.stage.as_str(), "queued" | "awaiting_approval")
                    && self.route_admission(job) == RouteAdmission::Changed) {
                self.jobs[index].stage = "cancelled".into();
                *changed = true;
                continue;
            }
            if let Some(index) = self.jobs.iter().position(|job| {
                job.stage == "awaiting_approval" && !job.requests_provider_consent()
            }) {
                if needs_facts && self.jobs[index].file_route.is_some() {
                    // Retain the original awaiting approval. Never offer a
                    // second ordinary action in place of that original.
                    return json!({"request":null});
                }
                break index;
            }
            let mut shared_claimed = false;
            let mut busy_runners = HashSet::new();
            for job in self.jobs.iter().filter(|job| job.stage == "claimed") {
                match &job.action.process {
                    None => {
                        if !job.requests_provider_consent() {
                            shared_claimed = true;
                        }
                    }
                    Some(ProcessAction::Io(io)) => {
                        busy_runners.insert(io.runner_id.as_str());
                    }
                    Some(ProcessAction::Start(_)) => {}
                }
            }
            let Some(index) = self.jobs.iter().position(|job| {
                job.stage == "queued"
                    && !job.requests_provider_consent()
                    // Earlier definitive cancellation pass already checked
                    // the exact route, so do not classify it a second time.
                    && (!needs_facts || job.file_route.is_none())
                    && match &job.action.process {
                        None => !shared_claimed,
                        Some(ProcessAction::Io(io)) => {
                            !busy_runners.contains(io.runner_id.as_str())
                        }
                        Some(ProcessAction::Start(_)) => true,
                    }
            }) else {
                return json!({"request":null});
            };
            if self.jobs[index]
                .snapshot_at_submission
                .as_ref()
                .is_some_and(|snapshot| self.last_snapshot.as_ref() != Some(snapshot))
            {
                self.jobs[index].stage = "cancelled".into();
                *changed = true;
                continue;
            }
            if !self.finish_released_process(index) {
                break index;
            }
            *changed = true;
        };
        let j = &mut self.jobs[index];
        *changed |= j.stage != "awaiting_approval";
        j.stage = "awaiting_approval".into();
        let mut request = serde_json::to_value(&j.action).unwrap();
        request["id"] = json!(j.id);
        request["target"] = json!(j.target);
        if let Some(route) = &j.file_route { request["file_route"] = json!(route); }
        if let Some(uid) = j.expected_uid {
            request["expected_uid"] = json!(uid);
        }
        if let Some(generation) = j.process_generation {
            request["process_generation"] = json!(generation);
        }
        json!({"request":request})
    }
    pub fn claim(&mut self, id: &str) -> Reply {
        self.claim_with_routes(id, None)
    }

    pub(crate) fn claim_with_routes(&mut self, id: &str, facts: Option<Facts>) -> Reply {
        let now = self
            .pairing_elapsed()
            .ok_or(StatusCode::SERVICE_UNAVAILABLE)?;
        let app_control = self.app_control();
        if let Some(index) = self.jobs.iter().position(|job| job.id == id
            && !job.ui_revoked && matches!(job.stage.as_str(), "awaiting_approval" | "awaiting_provider_consent")) {
            let job = &self.jobs[index];
            let admitted = if job.stage == "awaiting_provider_consent" {
                if facts.is_some() { return Err(StatusCode::BAD_REQUEST); }
                true
            } else if job.file_route.is_some() {
                let facts = facts.as_ref().ok_or(StatusCode::BAD_REQUEST)?;
                self.scoped_claim_matches(job, facts)
            } else {
                if facts.is_some() { return Err(StatusCode::BAD_REQUEST); }
                self.route_still_admitted(job)
            };
            if !admitted {
                self.jobs[index].stage = "cancelled".into();
                self.signal_phone_wake();
                return Err(StatusCode::CONFLICT);
            }
        }
        let j = self
            .jobs
            .iter_mut()
            .find(|j| {
                j.id == id
                    && !j.ui_revoked
                    && if j.requests_provider_consent() {
                        app_control && j.stage == "awaiting_provider_consent"
                    } else {
                        j.stage == "awaiting_approval"
                    }
            })
            .ok_or(StatusCode::CONFLICT)?;
        let remaining_ms = j.deadline.saturating_sub(now).as_millis() as u64;
        if !j.requests_provider_consent() && remaining_ms == 0 {
            j.stage = "expired".into();
            j.directory_token = None;
            self.signal_phone_wake();
            return Err(StatusCode::CONFLICT);
        }
        j.stage = "claimed".into();
        if j.action.action.starts_with("browser_")
            || cross_app_action(&j.action.action)
            || cdp_mutating_action(&j.action.action)
        {
            self.last_snapshot = None;
        }
        let response = if j.requests_provider_consent() {
            json!({"ok":true})
        } else {
            json!({"ok":true,"remaining_ms":remaining_ms})
        };
        self.signal_phone_wake();
        Ok(response)
    }
    #[cfg(test)]
    pub fn finish(
        &mut self,
        id: &str,
        outcome: &str,
        report: Option<Report>,
        process_generation: Option<u64>,
    ) -> Reply {
        self.finish_report(id, outcome, report, process_generation, None, None)
    }

    pub fn finish_report(
        &mut self,
        id: &str,
        outcome: &str,
        mut report: Option<Report>,
        process_generation: Option<u64>,
        process_start_failure: Option<ProcessStartFailure>,
        process_io_failure: Option<ProcessIoFailure>,
    ) -> Reply {
        let j = self
            .jobs
            .iter_mut()
            .find(|j| j.id == id)
            .ok_or(StatusCode::CONFLICT)?;
        if j.ui_revoked {
            return Err(StatusCode::CONFLICT);
        }
        match (j.process_generation, process_generation) {
            (None, None) => {}
            (Some(expected), Some(observed)) => {
                if expected != observed
                    || !self
                        .session
                        .as_ref()
                        .is_some_and(|session| session.process_generation == observed)
                {
                    return Err(StatusCode::CONFLICT);
                }
            }
            _ => return Err(StatusCode::BAD_REQUEST),
        }
        if !matches!(
            outcome,
            "completed" | "denied" | "cancelled" | "failed" | "unavailable" | "needs_user"
        ) && !(outcome == "unknown"
            && (matches!(
                j.action.action.as_str(),
                "workspace_status"
                    | "shell_exec"
                    | "file_op"
                    | "process_start"
                    | "process_io"
                    | "browser_fill"
                    | "browser_click"
                    | "browser_enter"
                    | "mcp_provider"
                    | "user_request"
            ) || cross_app_action(&j.action.action)
                || cdp_mutating_action(&j.action.action)))
        {
            return Err(StatusCode::BAD_REQUEST);
        }
        if let (Some(request), "completed", Some(Report::McpResult(McpResult::Provider(result)))) =
            (&j.action.provider_request, outcome, &mut report)
        {
            result
                .normalize_for_receipt(request)
                .map_err(|_| StatusCode::BAD_REQUEST)?;
        }
        // The HTTP route caps the incoming envelope at 32 KiB. Charge the stored
        // receipt after provider normalization, including on identical delivery retries.
        let result_bytes = report
            .as_ref()
            .map_or(Ok(0), |report| {
                serde_json::to_vec(report).map(|encoded| encoded.len())
            })
            .map_err(|_| StatusCode::BAD_REQUEST)?;
        if result_bytes > JOB_RESULT_BYTES {
            return Err(StatusCode::BAD_REQUEST);
        }
        let valid_report = if let Some(file) = &j.action.file {
            let scoped_cwd_matches = j.file_route.is_none() || !matches!(&report,
                Some(Report::FileResult(result)) if result.physical_cwd().is_some_and(|cwd| cwd != file.path()));
            scoped_cwd_matches && Report::valid_file(report.as_ref(), file, &j.target, outcome)
        } else if let Some(process) = &j.action.process {
            match (outcome, &report, process) {
                ("completed", Some(Report::ProcessResult(result)), ProcessAction::Start(start)) => {
                    matches!(&result.frame, ProcessFrame::Started(_))
                        && result.valid(&j.target, &j.id, start.limit, None)
                }
                ("failed", Some(Report::ProcessResult(result)), ProcessAction::Start(start)) => {
                    matches!(
                        &result.frame,
                        ProcessFrame::Error {
                            error: ProcessError::SpawnFailed
                        }
                    ) && result.valid(&j.target, &j.id, start.limit, None)
                }
                ("completed", Some(Report::ProcessResult(result)), ProcessAction::Io(io)) => {
                    result.valid(&j.target, &io.runner_id, 0, Some(&io.input))
                }
                ("completed", _, _) => false,
                (_, None, _) => true,
                _ => false,
            }
        } else if let Some(request) = &j.action.user_request {
            match (outcome, &report) {
                ("completed", Some(Report::McpResult(result))) => {
                    result.valid_user_request(request)
                }
                ("completed", _) => false,
                (_, None) => true,
                _ => false,
            }
        } else if let Some(request) = &j.action.provider_request {
            match (outcome, &report) {
                ("completed", Some(Report::McpResult(result))) => result.valid_provider(request),
                ("completed", _) => false,
                (_, None) => true,
                _ => false,
            }
        } else {
            Report::valid(report.as_ref(), &j.action.action, &j.target, outcome)
        };
        if !valid_report
            || (j.action.window_ref.is_some()
                && report
                    .as_ref()
                    .is_some_and(|report| !report.is_targeted_snapshot()))
        {
            return Err(StatusCode::BAD_REQUEST);
        }
        let process_start_unavailable = outcome == "unavailable"
            && matches!(j.action.process.as_ref(), Some(ProcessAction::Start(_)));
        if let Some(failure) = process_start_failure {
            if !process_start_unavailable
                || report.is_some()
                || !failure.supplied_by_phone(&j.target)
            {
                return Err(StatusCode::BAD_REQUEST);
            }
            if j.active() && j.stage != "claimed" {
                return Err(StatusCode::BAD_REQUEST);
            }
            if !j.active() && j.process_start_failure != Some(failure) {
                return Err(StatusCode::CONFLICT);
            }
        }
        if let Some(failure) = process_io_failure {
            if !matches!(
                failure,
                ProcessIoFailure::Phone {
                    elapsed_ms: 0..=120_000,
                    ..
                }
            ) || j.target != "termux"
                || !matches!(j.action.process.as_ref(), Some(ProcessAction::Io(_)))
                || outcome != "unknown"
                || report.is_some()
            {
                return Err(StatusCode::BAD_REQUEST);
            }
        }
        if j.stage == outcome && j.report == report {
            let accepted_failure = j
                .process_start_failure
                .filter(|failure| failure.supplied_by_phone(&j.target));
            if accepted_failure != process_start_failure
                || j.process_io_failure != process_io_failure
            {
                return Err(StatusCode::CONFLICT);
            }
            if outcome == "unknown" {
                if let (Some(session), Some(ProcessAction::Io(io))) =
                    (&mut self.session, &j.action.process)
                {
                    let count = session.runs.len();
                    session.runs.retain(|run| run.id != io.runner_id);
                    if count != session.runs.len() { self.signal_phone_wake(); }
                }
            }
            return Ok(json!({"ok":true}));
        }
        if j.stage != "claimed"
            && !(matches!(
                j.stage.as_str(),
                "awaiting_approval" | "awaiting_provider_consent"
            ) && matches!(outcome, "denied" | "cancelled" | "failed" | "unavailable"))
        {
            return Err(StatusCode::CONFLICT);
        }
        let uid = report.as_ref().and_then(Report::execution_uid);
        if let (Some(actual), Some(expected)) = (uid, j.expected_uid) {
            if actual != expected {
                return Err(StatusCode::BAD_REQUEST);
            }
        }
        if let Some(session) = &mut self.session {
            if let Some(uid) = uid {
                session
                    .directories
                    .retain(|directory| directory.target != j.target || directory.uid == uid);
                session.runs.retain(|run| {
                    run.target != j.target || run.uid.is_none_or(|bound| uid == bound)
                });
            } else if j.stage == "claimed"
                && outcome == "unavailable"
                && j.expected_uid.is_some()
                && !matches!(&j.action.process, Some(ProcessAction::Io(_)))
            {
                session
                    .directories
                    .retain(|directory| directory.target != j.target);
            }
            if let (Some(token), Some(Report::FileResult(file))) =
                (j.directory_token.take(), &report)
            {
                if let Some(path) = file.physical_cwd() {
                    if session.directories.len() == DIRECTORY_LIMIT {
                        session.directories.pop_front();
                    }
                    session.directories.push_back(Directory {
                        file_route: j.file_route.clone(),
                        file_only: j.file_only,
                        token,
                        target: j.target.clone(),
                        path: path.into(),
                        uid: file.uid,
                    });
                }
            }
            match (&j.action.process, &report) {
                (Some(ProcessAction::Start(_)), Some(Report::ProcessResult(result))) => {
                    if let ProcessFrame::Started(output) = &result.frame {
                        if let Some(run) = session.runs.iter_mut().find(|run| run.id == j.id) {
                            run.uid = Some(result.uid);
                            run.observe_output(output, 0);
                        }
                    } else {
                        session.runs.retain(|run| run.id != j.id);
                    }
                }
                (Some(ProcessAction::Start(_)), _) => session.runs.retain(|run| run.id != j.id),
                (Some(ProcessAction::Io(io)), Some(Report::ProcessResult(result))) => {
                    match &result.frame {
                        ProcessFrame::Stopped { .. } => {
                            session.runs.retain(|run| run.id != io.runner_id)
                        }
                        ProcessFrame::Read(output) => {
                            if let ProcessInput::Read { cursor, .. } = &io.input {
                                if let Some(run) =
                                    session.runs.iter_mut().find(|run| run.id == io.runner_id)
                                {
                                    run.observe_output(output, *cursor);
                                }
                            }
                        }
                        _ => {}
                    }
                }
                (Some(ProcessAction::Io(io)), None)
                    if matches!(outcome, "unavailable" | "unknown") =>
                {
                    session.runs.retain(|run| run.id != io.runner_id);
                }
                _ => {}
            }
        }
        j.directory_token = None;
        if process_start_unavailable {
            j.process_start_failure = process_start_failure.or(Some(if j.stage == "claimed" {
                ProcessStartFailure::AfterClaimBeforeStart
            } else {
                ProcessStartFailure::BeforeClaim
            }));
        }
        j.process_io_failure = process_io_failure;
        j.stage = outcome.into();
        if report.as_ref().is_some_and(Report::is_snapshot) {
            self.last_snapshot = Some(j.id.clone());
        }
        j.report = report;
        j.result_bytes = result_bytes;
        self.signal_phone_wake();
        Ok(json!({"ok":true}))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use AppControlAdmission::{Enabled, Unadmitted};
    use std::cell::Cell;

    mod request_enable_public;

    thread_local! {
        static BOOT_SECONDS: Cell<Option<u64>> = const { Cell::new(None) };
    }

    fn paired_with_test_clock() -> Hub {
        BOOT_SECONDS.set(Some(100));
        let mut hub = Hub::default();
        hub.connect(vec!["android".into()], Unadmitted, vec![], 0)
            .unwrap();
        let session = hub.session.as_mut().unwrap();
        session.submissions =
            Submissions::with_clock(random_id(), || BOOT_SECONDS.get().map(Duration::from_secs));
        session.seen = Duration::ZERO;
        hub
    }

    fn renew_test_pairing_until(hub: &mut Hub, target: u64) {
        let session = hub.session.as_ref().unwrap().id.clone();
        let mut at = BOOT_SECONDS.get().unwrap();
        while at < target {
            at = (at + 40).min(target);
            BOOT_SECONDS.set(Some(at));
            hub.authenticate(&session).unwrap();
        }
    }

    #[tokio::test]
    async fn demanded_observation_is_correlated_and_old_pairing_cannot_resume() {
        let mut hub = paired_with_test_clock();
        let id = hub.session.as_ref().unwrap().id.clone();
        let (mut waiter, _) = hub.begin_fact_wait(&id).unwrap();
        let generation = waiter.generation();
        let facts = || Facts { android_uid: 10123, files_root: "/data/user/0/app.smallthingz.control/files".into(),
            mounted_primary: Some("/storage/emulated/0".into()), all_files: true,
            termux_uid: Some(10124), verified_root: false };
        hub.observe_poll_facts(Some(facts()), Some(CommandAdmission::ReadyForeground), None).unwrap();
        assert!(!waiter.completed());
        assert_eq!(hub.fact_request_id(), Some(generation));
        hub.observe_poll_facts(Some(Facts { android_uid: 10125, ..facts() }), Some(CommandAdmission::UserLocked), Some(generation+1)).unwrap();
        assert_eq!(hub.session.as_ref().unwrap().file_routes.as_ref().unwrap().0.android_uid, 10123);
        assert_eq!(hub.observe_poll_facts(Some(facts()), None, Some(generation)), Err(StatusCode::BAD_REQUEST));
        hub.observe_poll_facts(Some(facts()), Some(CommandAdmission::ReadyForeground), Some(generation)).unwrap();
        assert!(waiter.ready().await && hub.fact_wait_current(&id, &waiter));
        hub.disconnect();
        hub.connect(vec!["android".into()], Unadmitted, vec![], 0).unwrap();
        assert!(!hub.fact_wait_current(&id, &waiter));
    }

    #[tokio::test]
    async fn failed_fact_observation_terminates_wait_retains_original_queue_without_idle_retry() {
        let mut h = paired_with_test_clock();
        let id = h.session.as_ref().unwrap().id.clone();
        let facts = || Facts { android_uid: 10123, files_root: "/data/user/0/app.smallthingz.control/files".into(),
            mounted_primary: Some("/storage/emulated/0".into()), all_files: true,
            termux_uid: None, verified_root: false };
        h.observe_file_routes(Some(facts()));
        let original = h.submit_file("owner", "android", FileRequest::Read {
            path: "/storage/emulated/0/a".into(), offset: None, limit: None,
        }, Continuations { file_route: Some(Marker { root: "/storage/emulated/0".into(), scope: destination::Scope::Shared }),
            ..Default::default() }, Some(10123)).unwrap();
        assert_eq!(h.poll()["request"]["id"], original["id"]);
        renew_test_pairing_until(&mut h, 106);
        assert!(h.poll()["request"].is_null());
        let generation = h.fact_request_id().unwrap();
        let (mut caller, _) = h.begin_fact_wait(&id).unwrap();
        h.observe_poll_fact_failure(Some(CommandAdmission::UserLocked), Some(generation));
        assert!(caller.ready().await && caller.unavailable());
        assert!(h.command_admission().is_some());
        assert!(!h.file_routes_fresh());
        for _ in 0..3 { assert!(h.poll()["request"].is_null()); assert_eq!(h.fact_request_id(), None); }
        // Actual new local evidence after availability change, not timer.
        h.observe_poll_facts(Some(facts()), Some(CommandAdmission::ReadyForeground), None).unwrap();
        assert_eq!(h.poll()["request"]["id"], original["id"]);
    }

    #[test]
    fn stale_route_awaiting_approval_is_held_for_exact_fresh_facts_not_cancelled() {
        let mut hub = paired_with_test_clock();
        let facts = || Facts { android_uid: 10123, files_root: "/data/user/0/app.smallthingz.control/files".into(),
            mounted_primary: Some("/storage/emulated/0".into()), all_files: true,
            termux_uid: None, verified_root: false };
        hub.observe_file_routes(Some(facts()));
        let reply = hub.submit_file("owner", "android", FileRequest::Read {
            path: "/storage/emulated/0/a".into(), offset: None, limit: None,
        }, Continuations { file_route: Some(Marker { root: "/storage/emulated/0".into(),
            scope: destination::Scope::Shared }), ..Default::default() }, Some(10123)).unwrap();
        let id = reply["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["id"], id);
        renew_test_pairing_until(&mut hub, 106);
        assert!(hub.poll()["request"].is_null());
        assert_eq!(hub.jobs.iter().find(|job| job.id == id).unwrap().stage, "awaiting_approval");
        let generation = hub.fact_request_id().unwrap();
        // A previous ordinary poll already in flight cannot satisfy the
        // explicit queued demand, even if its actual observation was valid.
        hub.observe_poll_facts(Some(facts()), Some(CommandAdmission::ReadyForeground), None).unwrap();
        assert!(hub.poll()["request"].is_null());
        assert_eq!(hub.fact_request_id(), Some(generation));
        hub.observe_poll_facts(Some(facts()), Some(CommandAdmission::ReadyForeground), Some(generation)).unwrap();
        assert_eq!(hub.poll()["request"]["id"], id);
        assert_eq!(hub.fact_request_id(), None);
    }

    #[test]
    fn scoped_claim_uses_current_original_route_without_refreshing_discovery() {
        let facts = || Facts {
            android_uid: 10123, files_root: "/data/user/0/app.smallthingz.control/files".into(),
            mounted_primary: Some("/storage/emulated/0".into()), all_files: true,
            termux_uid: Some(10124), verified_root: false,
        };
        let mut hub = paired_with_test_clock();
        hub.observe_file_routes(Some(facts()));
        let path = "/storage/emulated/0/Documents/a";
        let marker = Marker { root: "/storage/emulated/0".into(), scope: destination::Scope::Shared };
        let submit = |hub: &mut Hub| hub.submit_file("owner", "android", FileRequest::Read {
            path: path.into(), offset: None, limit: None,
        }, Continuations { file_route: Some(marker.clone()), ..Default::default() }, Some(10123)).unwrap();
        let first = submit(&mut hub);
        let id = first["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["id"], id);
        renew_test_pairing_until(&mut hub, 106);
        assert!(hub.file_destination(path, false, None).is_err());
        let revision = hub.current_phone_wake_revision();
        assert_eq!(hub.claim(id), Err(StatusCode::BAD_REQUEST));
        assert_eq!(hub.current_phone_wake_revision(), revision);
        let scoped = Facts { termux_uid: None, ..facts() };
        assert!(hub.claim_with_routes(id, Some(scoped)).is_ok());
        assert!(hub.file_destination(path, false, None).is_err());
        assert_eq!(hub.session.as_ref().unwrap().file_routes.as_ref().unwrap().0.termux_uid, Some(10124));
        assert_eq!(hub.claim_with_routes(id, Some(facts())), Err(StatusCode::CONFLICT));
    }

    #[test]
    fn scoped_claim_rejects_changed_uid_or_permission_without_changing_other_routes() {
        for changed_uid in [false, true] {
            let mut hub = paired_with_test_clock();
            let facts = || Facts {
                android_uid: 10123, files_root: "/data/user/0/app.smallthingz.control/files".into(),
                mounted_primary: Some("/storage/emulated/0".into()), all_files: true,
                termux_uid: Some(10124), verified_root: false,
            };
            hub.observe_file_routes(Some(facts()));
            let reply = hub.submit_file("owner", "android", FileRequest::Read {
                path: "/storage/emulated/0/a".into(), offset: None, limit: None,
            }, Continuations { file_route: Some(Marker {
                root: "/storage/emulated/0".into(), scope: destination::Scope::Shared,
            }), ..Default::default() }, Some(10123)).unwrap();
            let id = reply["id"].as_str().unwrap();
            assert_eq!(hub.poll()["request"]["id"], id);
            let scoped = Facts { android_uid: if changed_uid { 10125 } else { 10123 },
                all_files: changed_uid, termux_uid: None, ..facts() };
            assert_eq!(hub.claim_with_routes(id, Some(scoped)), Err(StatusCode::CONFLICT));
            assert_eq!(hub.jobs.iter().find(|job| job.id == id).unwrap().stage, "cancelled");
            assert_eq!(hub.session.as_ref().unwrap().file_routes.as_ref().unwrap().0.termux_uid, Some(10124));
        }
    }

    #[test]
    fn user_request_uses_phone_support_without_foreground_ui_authority() {
        let request: UserRequest = serde_json::from_value(json!({
            "op":"show", "title":"Continue?", "message":"Review the action.", "kind":"approval"
        }))
        .unwrap();
        let mut absent = Hub::default();
        assert!(
            absent
                .submit_user_request("owner", request.clone(), Continuations::default())
                .is_err()
        );
        let mut hub = paired_with_test_clock();
        hub.observe_user_requests_supported(true);
        let receipt = hub
            .submit_user_request("owner", request, Continuations::default())
            .unwrap();
        let id = receipt["id"].as_str().unwrap();
        let delivered = hub.poll();
        assert_eq!(delivered["request"]["target"], "android");
        assert_eq!(delivered["request"]["action"], "user_request");
        assert_eq!(
            delivered["request"]["user_request"]["delivery"],
            "overlay"
        );
        assert!(!visible_ui_action("user_request", false));
        hub.claim(id).unwrap();
        // The phone may fall back to a notification without granting foreground UI authority.
        let valid: Report = serde_json::from_value(json!({"mcp_result":{
            "status":"ok","op":"show","value":{
                "request_id":"0123456789abcdef0123456789abcdef",
                "state":"pending","delivery":"notification"
            }
        }}))
        .unwrap();
        assert!(hub.finish(id, "completed", Some(valid), None).is_ok());
        assert_eq!(
            hub.receipt("owner", id).unwrap()["mcp_result"]["value"]["state"],
            "pending"
        );
        assert!(hub.receipt("other-owner", id).is_err());
    }

    #[test]
    fn user_request_report_cannot_cross_operation_or_request_identity() {
        let requested = "0123456789abcdef0123456789abcdef";
        let request: UserRequest =
            serde_json::from_value(json!({"op":"status","request_id":requested})).unwrap();
        let mut hub = paired_with_test_clock();
        hub.observe_user_requests_supported(true);
        let receipt = hub
            .submit_user_request("owner", request, Continuations::default())
            .unwrap();
        let id = receipt["id"].as_str().unwrap();
        hub.poll();
        hub.claim(id).unwrap();
        for (op, request_id) in [
            ("cancel", requested),
            ("status", "ffffffffffffffffffffffffffffffff"),
        ] {
            let report: Report = serde_json::from_value(json!({"mcp_result":{
                "status":"ok","op":op,"value":{"request_id":request_id,"state":"rejected","delivery":"overlay"}
            }})).unwrap();
            assert!(hub.finish(id, "completed", Some(report), None).is_err());
        }
        let report: Report = serde_json::from_value(json!({"mcp_result":{
            "status":"ok","op":"status","value":{"request_id":requested,"state":"rejected","delivery":"overlay"}
        }})).unwrap();
        assert!(hub.finish(id, "completed", Some(report), None).is_ok());
    }

    #[test]
    fn user_request_support_does_not_grant_android_shell_or_ui() {
        let mut hub = paired_with_test_clock();
        hub.session.as_mut().unwrap().targets = vec!["termux".into()];
        let request: UserRequest = serde_json::from_value(json!({
            "op":"show", "title":"Continue?", "message":"Review.", "kind":"approval"
        }))
        .unwrap();
        assert!(
            hub.submit_user_request("owner", request.clone(), Continuations::default())
                .is_err()
        );
        hub.observe_user_requests_supported(true);
        assert!(!hub.permits("android"));
        assert!(!hub.app_control());
        for action in [
            json!({"action":"show_controls"}),
            json!({"action":"browser_open","url":"https://example.com"}),
            json!({"action":"shell_exec","command":{"executable":"/system/bin/id","argv":[],"cwd":"/"}}),
        ] {
            let action: Action = serde_json::from_value(action).unwrap();
            assert!(action.valid("android"));
            assert!(
                hub.submit("owner", "android", action, Continuations::default())
                    .is_err()
            );
        }
        for request in [
            request,
            serde_json::from_value(
                json!({"op":"status","request_id":"0123456789abcdef0123456789abcdef"}),
            )
            .unwrap(),
            serde_json::from_value(
                json!({"op":"cancel","request_id":"0123456789abcdef0123456789abcdef"}),
            )
            .unwrap(),
        ] {
            let receipt = hub
                .submit_user_request("owner", request, Continuations::default())
                .unwrap();
            assert_eq!(hub.poll()["request"]["id"], receipt["id"]);
            hub.observe_user_requests_supported(false);
            assert_eq!(
                hub.receipt("owner", receipt["id"].as_str().unwrap())
                    .unwrap()["outcome"],
                "cancelled"
            );
            assert!(hub.poll()["request"].is_null());
            assert!(hub.claim(receipt["id"].as_str().unwrap()).is_err());
            hub.observe_user_requests_supported(true);
        }
        hub.disconnect();
        assert!(!hub.user_requests_supported());
    }

    #[test]
    fn user_request_support_revocation_preserves_claimed_uncertainty() {
        let mut hub = paired_with_test_clock();
        hub.observe_user_requests_supported(true);
        let request: UserRequest = serde_json::from_value(json!({
            "op":"show","title":"Notice","message":"Review.","kind":"message"
        }))
        .unwrap();
        let receipt = hub
            .submit_user_request("owner", request.clone(), Continuations::default())
            .unwrap();
        let id = receipt["id"].as_str().unwrap();
        hub.poll();
        hub.claim(id).unwrap();
        hub.observe_user_requests_supported(false);
        assert_eq!(hub.receipt("owner", id).unwrap()["outcome"], "claimed");
        assert!(
            hub.submit_user_request("owner", request, Continuations::default())
                .is_err()
        );
        assert!(hub.finish(id, "unknown", None, None).is_ok());
    }

    #[test]
    fn suspend_expires_queued_and_claimed_requests() {
        for claimed in [false, true] {
            let mut hub = paired_with_test_clock();
            let session = hub.session.as_ref().unwrap().id.clone();
            let action = serde_json::from_value(json!({"action":"show_controls"})).unwrap();
            let issued = hub
                .submit("owner", "android", action, Continuations::default())
                .unwrap();
            let id = issued["id"].as_str().unwrap();
            if claimed {
                hub.poll();
                BOOT_SECONDS.set(Some(105));
                assert_eq!(hub.claim(id).unwrap()["remaining_ms"], 115_000);
            }
            for seconds in [139, 178, 217] {
                BOOT_SECONDS.set(Some(seconds));
                hub.sweep();
                hub.authenticate(&session).unwrap();
            }
            BOOT_SECONDS.set(Some(221));
            hub.sweep();
            assert!(hub.connected());
            assert_eq!(hub.poll(), json!({"request": null}));
            assert_eq!(
                hub.receipt("owner", id).unwrap()["outcome"],
                if claimed { "unknown" } else { "expired" },
            );
        }
    }

    #[test]
    fn suspend_expires_the_pairing_without_authorizing_old_requests() {
        let mut hub = paired_with_test_clock();
        let session = hub.session.as_ref().unwrap().id.clone();
        let action = serde_json::from_value(json!({"action":"show_controls"})).unwrap();
        let issued = hub
            .submit(
                "owner",
                "android",
                action,
                Continuations {
                    receipt: true,
                    ..Continuations::default()
                },
            )
            .unwrap();
        let id = issued["id"].as_str().unwrap();
        let proof = issued["receipt_proof"].as_str().unwrap();
        BOOT_SECONDS.set(Some(144));
        hub.sweep();
        assert!(hub.connected());
        BOOT_SECONDS.set(Some(145));
        hub.sweep();
        assert!(!hub.connected());
        assert_eq!(hub.authenticate(&session), Err(StatusCode::GONE));
        assert_eq!(hub.authenticate("other"), Err(StatusCode::UNAUTHORIZED));
        assert_eq!(hub.receipt("owner", id).unwrap()["outcome"], "cancelled");
        assert_eq!(hub.receipt_with_proof(id, proof), Err("Unknown request"));
        assert_eq!(hub.poll(), json!({"request": null}));
        let replacement = hub
            .connect(vec!["android".into()], Unadmitted, vec![], 0)
            .unwrap();
        assert_ne!(replacement["session"], session);
        assert_eq!(hub.authenticate(&session), Err(StatusCode::UNAUTHORIZED));
        assert_eq!(hub.poll(), json!({"request": null}));
    }

    #[test]
    fn clock_failure_revokes_dispatch_without_rewriting_completed_receipts() {
        let mut hub = paired_with_test_clock();
        let session = hub.session.as_ref().unwrap().id.clone();
        let action: Action = serde_json::from_value(json!({"action":"show_controls"})).unwrap();
        let completed = hub
            .submit("owner", "android", action.clone(), Continuations::default())
            .unwrap();
        let completed_id = completed["id"].as_str().unwrap();
        hub.poll();
        hub.claim(completed_id).unwrap();
        hub.finish(completed_id, "completed", None, None).unwrap();
        let claimed = hub
            .submit("owner", "android", action.clone(), Continuations::default())
            .unwrap();
        let claimed_id = claimed["id"].as_str().unwrap();
        hub.poll();
        hub.claim(claimed_id).unwrap();
        BOOT_SECONDS.set(None);
        hub.sweep();
        assert!(!hub.connected());
        assert_eq!(hub.authenticate(&session), Err(StatusCode::UNAUTHORIZED));
        assert!(
            hub.submit("owner", "android", action, Continuations::default())
                .is_err()
        );
        assert_eq!(
            hub.receipt("owner", completed_id).unwrap()["outcome"],
            "completed"
        );
        assert_eq!(
            hub.receipt("owner", claimed_id).unwrap()["outcome"],
            "unknown"
        );
    }

    #[tokio::test(start_paused = true)]
    async fn advisory_wait_parked_before_queue_arrival_wakes_without_ordinary_dispatch() {
        use std::sync::{Arc, Mutex};
        let hub = Arc::new(Mutex::new(paired_with_test_clock()));
        let id = hub.lock().unwrap().session.as_ref().unwrap().id.clone();
        let revision = hub.lock().unwrap().phone_wake_revision(&id).unwrap();
        let mut wait = Box::pin(crate::phone_wait(hub.clone(), json!({"session":id,"revision":revision})));
        tokio::select! {
            biased;
            _ = &mut wait => panic!("idle request returned before real submit"),
            _ = tokio::task::yield_now() => {}
        }
        let job = hub.lock().unwrap().submit("owner", "android",
            serde_json::from_value(json!({"action":"shell_identity"})).unwrap(),
            Continuations::default()).unwrap();
        let started = tokio::time::Instant::now();
        assert_ne!(wait.await.unwrap().0["revision"], revision);
        assert_eq!(started.elapsed(), Duration::ZERO);
        let mut h = hub.lock().unwrap();
        assert!(matches!(h.claim(job["id"].as_str().unwrap()), Err(StatusCode::CONFLICT)));
        assert_eq!(h.poll()["request"]["id"], job["id"]);
    }

    #[tokio::test(start_paused = true)]
    async fn advisory_parked_wait_observes_result_unlock_and_user_request_revocation() {
        use std::sync::{Arc, Mutex};
        let hub = Arc::new(Mutex::new(paired_with_test_clock()));
        let (id, first, second, revision) = {
            let mut h = hub.lock().unwrap();
            let id = h.session.as_ref().unwrap().id.clone();
            let submit = |h: &mut Hub| h.submit("owner", "android",
                serde_json::from_value(json!({"action":"shell_identity"})).unwrap(),
                Continuations::default()).unwrap()["id"].as_str().unwrap().to_owned();
            let first = submit(&mut h);
            let second = submit(&mut h);
            assert_eq!(h.poll()["request"]["id"], first);
            h.claim(&first).unwrap();
            assert!(h.poll()["request"].is_null());
            let revision = h.phone_wake_revision(&id).unwrap();
            (id, first, second, revision)
        };
        let mut wait = Box::pin(crate::phone_wait(hub.clone(), json!({"session":id,"revision":revision})));
        tokio::select! {
            biased;
            _ = &mut wait => panic!("wait resolved before original result"),
            _ = tokio::task::yield_now() => {}
        }
        hub.lock().unwrap().finish(&first, "failed", None, None).unwrap();
        assert_ne!(wait.await.unwrap().0["revision"], revision);
        let (request_id, revision) = {
            let mut h = hub.lock().unwrap();
            assert_eq!(h.poll()["request"]["id"], second);
            h.cancel("owner", &second, None).unwrap();
            h.observe_user_requests_supported(true);
            let request = serde_json::from_value(json!({"op":"show","title":"Notice","message":"Review.","kind":"message"})).unwrap();
            let request_id = h.submit_user_request("owner", request, Continuations::default()).unwrap()["id"]
                .as_str().unwrap().to_owned();
            assert_eq!(h.poll()["request"]["id"], request_id);
            let revision = h.phone_wake_revision(&id).unwrap();
            (request_id, revision)
        };
        let mut wait = Box::pin(crate::phone_wait(hub.clone(), json!({"session":id,"revision":revision})));
        tokio::select! {
            biased;
            _ = &mut wait => panic!("wait resolved before revocation"),
            _ = tokio::task::yield_now() => {}
        }
        hub.lock().unwrap().observe_user_requests_supported(false);
        assert_ne!(wait.await.unwrap().0["revision"], revision);
        let mut h = hub.lock().unwrap();
        assert_eq!(h.receipt("owner", &request_id).unwrap()["outcome"], "cancelled");
        assert!(h.poll()["request"].is_null());
        assert!(matches!(h.claim(&request_id), Err(StatusCode::CONFLICT)));
    }

    #[tokio::test(start_paused = true)]
    async fn advisory_wait_expiry_during_await_does_not_sweep_or_renew() {
        use std::sync::{Arc, Mutex};
        let hub = Arc::new(Mutex::new(paired_with_test_clock()));
        let id = hub.lock().unwrap().session.as_ref().unwrap().id.clone();
        let revision = hub.lock().unwrap().phone_wake_revision(&id).unwrap();
        let mut wait = Box::pin(crate::phone_wait(hub.clone(), json!({"session":id,"revision":revision})));
        tokio::select! {
            biased;
            _ = &mut wait => panic!("idle request returned before expiry"),
            _ = tokio::task::yield_now() => {}
        }
        BOOT_SECONDS.set(Some(145));
        assert!(matches!(wait.await, Err(StatusCode::GONE)));
        let mut h = hub.lock().unwrap();
        assert!(h.connected());
        assert!(matches!(h.authenticate(&id), Err(StatusCode::GONE)));
        assert!(!h.connected());
    }

    #[test]
    fn advisory_wake_reads_never_renew_lease_or_facts_or_expire_jobs() {
        let mut hub = paired_with_test_clock();
        let id = hub.session.as_ref().unwrap().id.clone();
        hub.authenticate(&id).unwrap();
        hub.observe_command_admission(Some(CommandAdmission::ReadyBackground));
        let revision = hub.phone_wake_revision(&id).unwrap();
        BOOT_SECONDS.set(Some(104));
        assert_eq!(hub.phone_wake_revision(&id).unwrap(), revision);
        assert!(hub.subscribe_phone_wake(&id).is_ok());
        BOOT_SECONDS.set(Some(105));
        assert!(hub.command_admission().is_none());
        assert_eq!(hub.phone_wake_revision(&id).unwrap(), revision);
        BOOT_SECONDS.set(Some(145));
        assert!(matches!(hub.phone_wake_revision(&id), Err(StatusCode::GONE)));
        assert!(matches!(hub.subscribe_phone_wake(&id), Err(StatusCode::GONE)));
        // It does not sweep or disconnect as a side effect of observation.
        assert!(hub.connected());
        assert!(matches!(hub.authenticate(&id), Err(StatusCode::GONE)));
        assert!(!hub.connected());
    }

    #[tokio::test(start_paused = true)]
    async fn real_idle_wait_and_independent_heartbeats_never_make_full_fact_poll() {
        use std::sync::{Arc, Mutex};
        let hub = Arc::new(Mutex::new(paired_with_test_clock()));
        let id = hub.lock().unwrap().session.as_ref().unwrap().id.clone();
        let revision = {
            let mut h = hub.lock().unwrap();
            h.observe_command_admission(Some(CommandAdmission::ReadyForeground));
            h.phone_wake_revision(&id).unwrap()
        };
        // No ordinary poll or full facts between these three real wait/lease
        // cycles. Simulated BOOTTIME advances independently of Tokio timer.
        for _ in 0..5 {
            let start = BOOT_SECONDS.get().unwrap();
            let budget = {
                let h = hub.lock().unwrap();
                LEASE.saturating_sub(h.pairing_elapsed().unwrap().saturating_sub(h.session.as_ref().unwrap().seen)).as_secs()
            };
            assert!(budget > 1);
            let mut wait = Box::pin(crate::phone_wait(hub.clone(), json!({"session":id,"revision":revision})));
            tokio::select! { biased;
                _ = &mut wait => panic!("idle wait completed immediately"),
                _ = tokio::task::yield_now() => {}
            }
            BOOT_SECONDS.set(Some(start + budget / 2));
            hub.lock().unwrap().heartbeat(&id).unwrap();
            BOOT_SECONDS.set(Some(start + budget));
            let reply = wait.await.unwrap().0;
            assert_eq!(reply["revision"], revision);
            assert!(reply["idle_wait_ms"].as_u64().is_some_and(|n| n > 0 && n <= 45_000));
            assert!(reply.get("reclaim_due").is_none() && reply.get("facts_request_id").is_none());
            assert!(hub.lock().unwrap().command_admission().is_none());
        }
        assert!(BOOT_SECONDS.get().unwrap() - 100 >= 3 * LEASE.as_secs());
    }

    #[test]
    fn browser_readiness_change_preserves_accepted_packages_without_fabricating_empty_catalog() {
        let mut h = paired_with_test_clock();
        h.observe_cdp_backend("com.example.first", &"a".repeat(32)).unwrap();
        h.observe_browser_catalog(BrowserCatalog { built_in: true, selected_ready: true,
            packages: vec!["com.example.first".into(), "com.example.second".into()] }).unwrap();
        assert_eq!(h.browsers().unwrap()["connected"], "com.example.first");
        h.observe_cdp_backend("com.example.second", &"b".repeat(32)).unwrap();
        let catalog = h.session.as_ref().unwrap().browser_catalog.as_ref().unwrap();
        assert!(!catalog.selected_ready);
        assert_eq!(catalog.packages.len(), 2);
        h.observe_browser_readiness(false, true).unwrap();
        let catalog = h.session.as_ref().unwrap().browser_catalog.as_ref().unwrap();
        assert!(!catalog.built_in && catalog.selected_ready);
        assert_eq!(catalog.packages.len(), 2);
        assert_eq!(h.browsers().unwrap()["connected"], "com.example.second");
    }

    #[test]
    fn idle_advisory_budget_tracks_exact_remaining_transport_lease_without_renewal() {
        let mut hub = paired_with_test_clock();
        let id = hub.session.as_ref().unwrap().id.clone();
        let waiter = hub.subscribe_phone_wake(&id).unwrap();
        assert_eq!(hub.phone_wait_budget(&id, &waiter).unwrap(), LEASE);
        BOOT_SECONDS.set(Some(111));
        assert_eq!(hub.phone_wait_budget(&id, &waiter).unwrap(), Duration::from_secs(34));
        assert_eq!(hub.session.as_ref().unwrap().seen, Duration::ZERO);
        hub.heartbeat(&id).unwrap();
        assert_eq!(hub.phone_wait_budget(&id, &waiter).unwrap(), LEASE);
        hub.disconnect();
        assert_eq!(hub.phone_wait_budget(&id, &waiter), Err(StatusCode::UNAUTHORIZED));
    }

    #[test]
    fn heartbeat_renews_only_original_transport_and_leaves_facts_and_offers_untouched() {
        use std::sync::{Arc, Mutex};
        let hub = Arc::new(Mutex::new(paired_with_test_clock()));
        let id = hub.lock().unwrap().session.as_ref().unwrap().id.clone();
        let call = |body: Value| crate::phone_request(hub.clone(), "/phone/heartbeat".parse().unwrap(), body);
        {
            let mut h=hub.lock().unwrap();
            h.observe_command_admission(Some(CommandAdmission::ReadyBackground));
        }
        BOOT_SECONDS.set(Some(104));
        assert!(matches!(call(json!({"session":id,"file_routes":null})), Err(StatusCode::BAD_REQUEST)));
        assert_eq!(hub.lock().unwrap().session.as_ref().unwrap().seen, Duration::ZERO);
        // Renew after fact freshness expires but before original transport
        // lease expires. Malformed calls did not move the original deadline.
        BOOT_SECONDS.set(Some(144));
        let job;
        let revision;
        {
            let mut h=hub.lock().unwrap();
            assert!(h.command_admission().is_none());
            let result=h.submit("owner","android",serde_json::from_value(json!({"action":"shell_identity"})).unwrap(),
                Continuations::default()).unwrap();
            job=result["id"].as_str().unwrap().to_owned();
            revision=h.phone_wake_revision(&id).unwrap();
        }
        let reply=call(json!({"session":id})).unwrap().0;
        assert_eq!(reply,json!({"lease_ms":45000,"remaining_ms":45000}));
        {
            let h=hub.lock().unwrap();
            assert_eq!(h.session.as_ref().unwrap().seen,Duration::from_secs(44));
            assert!(h.command_admission().is_none());
            assert_eq!(h.phone_wake_revision(&id).unwrap(),revision);
            assert_eq!(h.jobs.iter().find(|row|row.id==job).unwrap().stage,"queued");
        }
        BOOT_SECONDS.set(Some(146));
        assert!(hub.lock().unwrap().wake_session(&id).is_ok());
        // A different session cannot renew this owner. Ordinary sweep may
        // still perform existing expiry handling.
        BOOT_SECONDS.set(Some(188));
        assert!(matches!(call(json!({"session":"not-original"})),Err(StatusCode::UNAUTHORIZED)));
        assert_eq!(hub.lock().unwrap().session.as_ref().unwrap().seen,Duration::from_secs(44));
        BOOT_SECONDS.set(Some(189));
        assert!(matches!(call(json!({"session":id})),Err(StatusCode::GONE)));
        assert!(!hub.lock().unwrap().connected());
    }

    #[test]
    fn advisory_wake_tracks_real_queue_changes_not_idle_or_repeated_poll() {
        let mut hub = paired_with_test_clock();
        let id = hub.session.as_ref().unwrap().id.clone();
        let revision = |hub: &Hub| hub.phone_wake_revision(&id).unwrap();
        let initial = revision(&hub);
        for _ in 0..20 {
            hub.authenticate(&id).unwrap();
            assert!(hub.poll()["request"].is_null());
        }
        assert_eq!(revision(&hub), initial);
        let submit = |hub: &mut Hub| {
            hub.submit("owner", "android", serde_json::from_value(json!({"action":"shell_identity"})).unwrap(),
                Continuations::default()).unwrap()
        };
        let first = submit(&mut hub);
        let second = submit(&mut hub);
        let queued = revision(&hub);
        assert!(queued > initial);
        assert_eq!(hub.poll()["request"]["id"], first["id"]);
        let offered = revision(&hub);
        assert!(offered > queued);
        assert_eq!(hub.poll()["request"]["id"], first["id"]);
        assert_eq!(revision(&hub), offered);
        hub.claim(first["id"].as_str().unwrap()).unwrap();
        let claimed = revision(&hub);
        assert!(claimed > offered);
        assert!(hub.poll()["request"].is_null());
        assert_eq!(revision(&hub), claimed);
        hub.finish(first["id"].as_str().unwrap(), "failed", None, None).unwrap();
        let settled = revision(&hub);
        assert!(settled > claimed);
        hub.finish(first["id"].as_str().unwrap(), "failed", None, None).unwrap();
        assert_eq!(revision(&hub), settled);
        assert_eq!(hub.poll()["request"]["id"], second["id"]);
        let next = revision(&hub);
        hub.cancel("owner", second["id"].as_str().unwrap(), None).unwrap();
        assert!(revision(&hub) > next);
        assert!(hub.poll()["request"].is_null());
    }

    #[test]
    fn advisory_wake_old_owner_cannot_observe_successor_or_hold_its_wait_slot() {
        let mut hub = paired_with_test_clock();
        let old = hub.session.as_ref().unwrap().id.clone();
        let old_waiter = hub.subscribe_phone_wake(&old).unwrap();
        assert!(matches!(hub.subscribe_phone_wake(&old), Err(StatusCode::CONFLICT)));
        hub.disconnect();
        let successor = hub.connect(vec!["android".into()], Unadmitted, vec![], 0).unwrap();
        let successor = successor["session"].as_str().unwrap();
        let new_waiter = hub.subscribe_phone_wake(successor).unwrap();
        assert!(matches!(hub.phone_wake_revision(&old), Err(StatusCode::UNAUTHORIZED)));
        // Deliberate fixture collision, even a reused ID cannot identify the
        // underlying old waiter as the successor's actual channel owner.
        hub.session.as_mut().unwrap().id = old.clone();
        assert!(matches!(hub.phone_wake_revision_for_waiter(&old, &old_waiter), Err(StatusCode::UNAUTHORIZED)));
        hub.session.as_mut().unwrap().id = successor.to_owned();
        drop(old_waiter);
        assert!(matches!(hub.subscribe_phone_wake(successor), Err(StatusCode::CONFLICT)));
        drop(new_waiter);
        assert!(hub.subscribe_phone_wake(successor).is_ok());
    }

    #[test]
    fn command_admission_expires_independently_of_the_pairing_lease() {
        let mut hub = paired_with_test_clock();
        let session = hub.session.as_ref().unwrap().id.clone();
        hub.authenticate(&session).unwrap();
        hub.observe_command_admission(Some(CommandAdmission::ReadyBackground));
        BOOT_SECONDS.set(Some(104));
        assert!(matches!(
            hub.command_admission(),
            Some(CommandAdmission::ReadyBackground)
        ));
        hub.authenticate(&session).unwrap();
        BOOT_SECONDS.set(Some(105));
        assert!(hub.command_admission().is_none());
        assert!(hub.connected());
        assert!(hub.permits("android"));
    }

    #[test]
    fn request_enable_claim_requires_enabled_app_control() {
        let mut hub = paired_with_test_clock();
        let issued = hub
            .submit_provider(
                "owner",
                ProviderRequest::RequestEnable {
                    provider: "dev.fixture/Service".into(),
                },
                Continuations::default(),
            )
            .unwrap();
        let id = issued["id"].as_str().unwrap();
        hub.poll();
        assert_eq!(hub.claim(id), Err(StatusCode::CONFLICT));
        hub.admit_app_control().unwrap();
        assert_eq!(hub.claim(id), Err(StatusCode::CONFLICT));
        hub.set_app_control_enabled(1, true).unwrap();
        hub.claim(id).unwrap();
        assert_eq!(hub.claim(id), Err(StatusCode::CONFLICT));
    }

    #[test]
    fn request_disable_serializes_consent_by_owner_operation_provider_and_route() {
        let mut hub = paired_with_test_clock();
        hub.admit_app_control().unwrap();
        hub.set_app_control_enabled(1, true).unwrap();
        let provider = "dev.fixture/Service";
        let disable = |id: &str, digit: &str| ProviderRequest::RequestDisable {
            provider: id.into(),
            route_ref: digit.repeat(32),
        };
        let request = disable(provider, "a");
        let issued = hub
            .submit_provider("owner", request.clone(), Continuations::default())
            .unwrap();
        let id = issued["id"].as_str().unwrap();
        let offer = hub.poll()["provider_consent_offer"]["request"].clone();
        assert_eq!(offer["id"], id);
        assert_eq!(
            offer["provider_request"],
            serde_json::to_value(&request).unwrap()
        );
        hub.claim(id).unwrap();
        renew_test_pairing_until(&mut hub, 219);
        assert_eq!(
            hub.submit_provider("owner", request.clone(), Continuations::default())
                .unwrap()["id"],
            id
        );
        for (owner, conflicting) in [
            ("other", request),
            ("owner", disable(provider, "b")),
            ("owner", disable("dev.other/Service", "a")),
            (
                "owner",
                ProviderRequest::RequestEnable {
                    provider: provider.into(),
                },
            ),
        ] {
            assert_eq!(
                hub.submit_provider(owner, conflicting, Continuations::default()),
                Err("Another provider consent request is pending")
            );
        }
        BOOT_SECONDS.set(Some(220));
        let session = hub.session.as_ref().unwrap().id.clone();
        hub.authenticate(&session).unwrap();
        assert_eq!(hub.receipt("owner", id).unwrap()["outcome"], "claimed");
    }

    #[test]
    fn request_enable_rejects_same_owner_different_provider_while_active() {
        for stage in ["queued", "awaiting_provider_consent", "claimed"] {
            let mut hub = paired_with_test_clock();
            hub.admit_app_control().unwrap();
            hub.set_app_control_enabled(1, true).unwrap();
            let issued = hub
                .submit_provider(
                    "owner",
                    ProviderRequest::RequestEnable {
                        provider: "dev.fixture/Service".into(),
                    },
                    Continuations::default(),
                )
                .unwrap();
            let id = issued["id"].as_str().unwrap();
            if stage != "queued" {
                assert_eq!(hub.poll()["provider_consent_offer"]["request"]["id"], id);
            }
            if stage == "claimed" {
                hub.claim(id).unwrap();
            }
            let other = ProviderRequest::RequestEnable {
                provider: "dev.other/Service".into(),
            };
            assert_eq!(
                hub.submit_provider("owner", other.clone(), Continuations::default()),
                Err("Another provider consent request is pending"),
                "{stage}"
            );
            assert_eq!(hub.jobs.len(), 1);
            assert_eq!(hub.receipt("owner", id).unwrap()["outcome"], stage);

            if stage == "claimed" {
                hub.finish(id, "denied", None, None).unwrap();
            } else {
                hub.cancel("owner", id, None).unwrap();
            }
            let replacement = hub
                .submit_provider("owner", other, Continuations::default())
                .unwrap();
            assert_ne!(replacement["id"], id);
            let offer = hub.poll()["provider_consent_offer"].clone();
            assert_eq!(offer["request"]["id"], replacement["id"]);
            assert_eq!(
                offer["request"]["provider_request"]["provider"],
                "dev.other/Service"
            );
        }
    }

    #[test]
    fn request_enable_reuses_claimed_consent_without_a_second_dispatch() {
        let mut hub = paired_with_test_clock();
        hub.admit_app_control().unwrap();
        hub.set_app_control_enabled(1, true).unwrap();
        let session = hub.session.as_ref().unwrap().id.clone();
        let enable = ProviderRequest::RequestEnable {
            provider: "dev.fixture/Service".into(),
        };
        let issued = hub
            .submit_provider("owner", enable.clone(), Continuations::default())
            .unwrap();
        let id = issued["id"].as_str().unwrap();
        let deadline = hub.jobs[0].deadline;
        assert_eq!(hub.poll()["provider_consent_offer"]["request"]["id"], id);
        hub.claim(id).unwrap();

        let mut receipt_proof = None;
        for seconds in [110, 111] {
            BOOT_SECONDS.set(Some(seconds));
            hub.authenticate(&session).unwrap();
            let reused = hub
                .submit_provider(
                    "owner",
                    enable.clone(),
                    Continuations {
                        receipt: true,
                        cancel: true,
                        ..Continuations::default()
                    },
                )
                .unwrap();
            assert_eq!(reused["id"], id);
            assert_eq!(reused["outcome"], "claimed");
            assert!(reused.get("cancel_proof").is_none());
            let proof = reused["receipt_proof"].as_str().unwrap().to_owned();
            assert_eq!(receipt_proof.get_or_insert(proof.clone()).as_str(), proof);
            assert_eq!(
                hub.receipt_with_proof(id, &proof).unwrap()["outcome"],
                "claimed"
            );
            assert_eq!(hub.jobs.len(), 1);
            assert_eq!(hub.jobs[0].deadline, deadline);
            assert_eq!(
                hub.jobs[0].proof_expires_at,
                Some(Duration::from_secs(10) + CONTINUATION_LIFE)
            );
            assert_eq!(hub.poll(), json!({"request":null}));
        }
    }

    #[test]
    fn request_enable_withdrawal_retires_offer_and_claim() {
        for claimed in [false, true] {
            for revoke in [false, true] {
                let mut hub = paired_with_test_clock();
                hub.admit_app_control().unwrap();
                hub.set_app_control_enabled(1, true).unwrap();
                let issued = hub
                    .submit_provider(
                        "owner",
                        ProviderRequest::RequestEnable {
                            provider: "dev.fixture/Service".into(),
                        },
                        Continuations::default(),
                    )
                    .unwrap();
                let id = issued["id"].as_str().unwrap();
                hub.poll();
                if claimed {
                    hub.claim(id).unwrap();
                }
                if revoke {
                    hub.revoke_app_control().unwrap();
                } else {
                    hub.set_app_control_enabled(2, false).unwrap();
                    hub.set_app_control_enabled(3, true).unwrap();
                }
                assert_eq!(hub.poll(), json!({"request":null}));
                assert_eq!(hub.claim(id), Err(StatusCode::CONFLICT));
                assert_eq!(
                    hub.receipt("owner", id).unwrap()["outcome"],
                    if claimed { "unknown" } else { "cancelled" }
                );
            }
        }
    }

    #[test]
    fn provider_consent_retry_renews_proofs_at_the_exact_deadline() {
        let mut hub = paired_with_test_clock();
        hub.admit_app_control().unwrap();
        hub.set_app_control_enabled(1, true).unwrap();
        let enable = ProviderRequest::RequestEnable {
            provider: "dev.fixture/Service".into(),
        };
        let proofs = || Continuations {
            receipt: true,
            cancel: true,
            ..Continuations::default()
        };
        let issued = hub
            .submit_provider("owner", enable.clone(), proofs())
            .unwrap();
        let id = issued["id"].as_str().unwrap();
        let old_receipt = issued["receipt_proof"].as_str().unwrap();
        let old_cancel = issued["cancel_proof"].as_str().unwrap();

        renew_test_pairing_until(&mut hub, 399);
        assert!(hub.receipt_with_proof(id, old_receipt).is_ok());
        // Cross the deadline after the last heartbeat, with no intervening sweep.
        BOOT_SECONDS.set(Some(400));
        let retry = hub.submit_provider("owner", enable, proofs()).unwrap();
        assert_eq!(retry["id"], id);
        assert_eq!(hub.jobs.len(), 1);
        assert_eq!(
            hub.receipt_with_proof(id, old_receipt),
            Err("Unknown request")
        );
        assert_eq!(
            hub.cancel("owner", id, Some(old_cancel)),
            Err("Unknown request")
        );
        let receipt = retry["receipt_proof"].as_str().unwrap();
        let cancel = retry["cancel_proof"].as_str().unwrap();
        assert_eq!(
            hub.receipt_with_proof(id, receipt).unwrap()["outcome"],
            "queued"
        );
        assert_eq!(
            hub.cancel("owner", id, Some(cancel)).unwrap()["outcome"],
            "cancelled"
        );
    }

    #[test]
    fn provider_consent_remains_pending_after_a_day_until_a_user_decision() {
        for stage in ["queued", "awaiting_provider_consent", "claimed"] {
            let mut hub = paired_with_test_clock();
            hub.admit_app_control().unwrap();
            hub.set_app_control_enabled(1, true).unwrap();
            let enable = ProviderRequest::RequestEnable {
                provider: "dev.fixture/Service".into(),
            };
            let issued = hub
                .submit_provider(
                    "owner",
                    enable.clone(),
                    Continuations {
                        receipt: true,
                        ..Continuations::default()
                    },
                )
                .unwrap();
            let id = issued["id"].as_str().unwrap();
            let original_proof = issued["receipt_proof"].as_str().unwrap();
            if stage != "queued" {
                hub.poll();
            }
            if stage == "claimed" {
                assert_eq!(hub.claim(id).unwrap(), json!({"ok":true}));
            }
            renew_test_pairing_until(&mut hub, 86_500);
            assert_eq!(hub.receipt("owner", id).unwrap()["outcome"], stage);
            // A short-lived receipt continuation is not the approval itself.
            assert!(hub.receipt_with_proof(id, original_proof).is_err());
            let same = hub
                .submit_provider(
                    "owner",
                    enable.clone(),
                    Continuations {
                        receipt: true,
                        ..Continuations::default()
                    },
                )
                .unwrap();
            assert_eq!(same["id"], id);
            assert_eq!(hub.jobs.len(), 1);
            let refreshed = same["receipt_proof"].as_str().unwrap();
            assert_ne!(original_proof, refreshed);
            assert_eq!(
                hub.receipt_with_proof(id, refreshed).unwrap()["outcome"],
                stage
            );
            if stage != "claimed" {
                let offer = hub.poll()["provider_consent_offer"].clone();
                assert_eq!(offer["request"]["id"], id);
                assert!(offer.get("remaining_ms").is_none());
                assert_eq!(hub.claim(id).unwrap(), json!({"ok":true}));
            }
            let report: Report = serde_json::from_value(json!({"mcp_result":{
                "op":"request_enable","status":"ok",
                "value":{"provider":"dev.fixture/Service","enabled":true}
            }}))
            .unwrap();
            hub.finish(id, "completed", Some(report), None).unwrap();
            assert_eq!(hub.receipt("owner", id).unwrap()["outcome"], "completed");
            assert_eq!(hub.poll(), json!({"request":null}));
        }
    }

    #[test]
    fn request_enable_lease_expiry_revokes_proofs_and_late_completion() {
        for claimed in [false, true] {
            let mut hub = paired_with_test_clock();
            hub.admit_app_control().unwrap();
            hub.set_app_control_enabled(1, true).unwrap();
            let session = hub.session.as_ref().unwrap().id.clone();
            let enable = ProviderRequest::RequestEnable {
                provider: "dev.fixture/Service".into(),
            };
            let issued = hub
                .submit_provider(
                    "owner",
                    enable.clone(),
                    Continuations {
                        receipt: true,
                        ..Continuations::default()
                    },
                )
                .unwrap();
            let id = issued["id"].as_str().unwrap();
            let proof = issued["receipt_proof"].as_str().unwrap();
            hub.poll();
            if claimed {
                hub.claim(id).unwrap();
            }
            BOOT_SECONDS.set(Some(144));
            hub.sweep();
            assert!(hub.connected());
            assert_eq!(
                hub.receipt_with_proof(id, proof).unwrap()["outcome"],
                if claimed {
                    "claimed"
                } else {
                    "awaiting_provider_consent"
                }
            );
            BOOT_SECONDS.set(Some(145));
            assert_eq!(hub.authenticate(&session), Err(StatusCode::GONE));
            assert!(!hub.connected());
            let terminal = hub.receipt("owner", id).unwrap();
            assert_eq!(
                terminal,
                json!({"id":id,"outcome":if claimed { "unknown" } else { "cancelled" }})
            );
            assert_eq!(hub.receipt_with_proof(id, proof), Err("Unknown request"));
            assert_eq!(hub.poll(), json!({"request":null}));

            let replacement_session = hub
                .connect(vec!["android".into()], Enabled, vec![], 0)
                .unwrap();
            assert_ne!(replacement_session["session"], session);
            let new_session = hub.session.as_mut().unwrap();
            new_session.submissions = Submissions::with_clock(random_id(), || {
                BOOT_SECONDS.get().map(Duration::from_secs)
            });
            new_session.seen = Duration::ZERO;
            assert_eq!(hub.authenticate(&session), Err(StatusCode::UNAUTHORIZED));
            assert_eq!(hub.claim(id), Err(StatusCode::CONFLICT));
            let report: Report = serde_json::from_value(json!({"mcp_result":{
                "op":"request_enable","status":"ok",
                "value":{"provider":"dev.fixture/Service","enabled":true}
            }}))
            .unwrap();
            assert_eq!(
                hub.finish(id, "completed", Some(report), None),
                Err(StatusCode::CONFLICT)
            );
            assert_eq!(hub.receipt("owner", id).unwrap(), terminal);
            assert_eq!(hub.receipt_with_proof(id, proof), Err("Unknown request"));
            let replacement = hub
                .submit_provider("owner", enable, Continuations::default())
                .unwrap();
            assert_ne!(replacement["id"], id);
            let offer = hub.poll()["provider_consent_offer"].clone();
            assert_eq!(offer["request"]["id"], replacement["id"]);
            assert!(offer.get("agent_accept").is_none());
        }
    }

    #[test]
    fn app_control_is_an_additive_capability_with_session_revocation() {
        let mut hub = Hub::default();
        assert!(
            hub.connect(vec!["android".into(), "termux".into()], Enabled, vec![], 0)
                .is_ok()
        );
        assert!(hub.app_control());
        assert!(hub.permits("termux"));
        let ordinary = serde_json::from_value(json!({"action":"browser_reload"})).unwrap();
        assert!(
            hub.submit("owner", "android", ordinary, Continuations::default())
                .is_ok()
        );
        hub.disconnect();
        assert!(!hub.app_control());
        assert!(
            hub.connect(vec!["android".into()], Unadmitted, vec![], 0)
                .is_ok()
        );
        let snapshot = serde_json::from_value(json!({"action":"snapshot"})).unwrap();
        assert!(
            hub.submit("owner", "android", snapshot, Continuations::default())
                .is_err()
        );
    }

    #[test]
    fn browser_choice_uses_only_connected_or_enabled_control() {
        let mut hub = paired_with_test_clock();
        let package = "org.example.selected";
        let other = "org.example.other";
        assert!(hub.browser_action("browser_open", Some(package)).is_err());
        hub.observe_cdp_backend(package, "10000000000000000000000000000000").unwrap();
        hub.observe_browser_catalog(BrowserCatalog { built_in: true, selected_ready: true, packages: vec![other.into(), package.into()] }).unwrap();
        let catalog = hub.browsers().unwrap();
        assert_eq!(catalog["connected"], package);
        assert_eq!(catalog["browsers"][2], json!({"id":other,"automation":"open_only"}));
        for browser in [None, Some("connected"), Some(package)] {
            assert_eq!(hub.browser_action("browser_open", browser).unwrap(), "cdp_open");
        }
        assert_eq!(hub.browser_action("cdp_open", Some("control")).unwrap(), "browser_open");
        assert!(hub.browser_action("cdp_tabs", Some("control")).is_err());
        assert!(hub.browser_action("cdp_tabs", Some(other)).is_err());
        assert_eq!(hub.browser_action("browser_open", Some(other)).unwrap(), "browser_open_external");
        assert!(hub.browser_action("browser_open", Some("unknown")).is_err());
        assert!(hub.browser_action("browser_links", None).is_err());
        hub.observe_browser_catalog(BrowserCatalog { built_in: false, selected_ready: false, packages: vec![] }).unwrap();
        assert!(hub.browser_action("browser_open", Some("control")).is_err());
        hub.observe_cdp_backend(other, "20000000000000000000000000000000").unwrap();
        assert!(hub.browser_action("cdp_tabs", Some(package)).is_err());
        assert!(hub.browsers().unwrap()["connected"].is_null());
        assert!(hub.browser_action("browser_open", None).is_err());
        hub.observe_browser_catalog(BrowserCatalog { built_in: true, selected_ready: false, packages: vec![] }).unwrap();
        assert_eq!(hub.browsers().unwrap()["connected"], "control");
        assert_eq!(hub.browser_action("cdp_open", None).unwrap(), "browser_open");
    }

    fn window_test_hub() -> Hub {
        let mut hub = paired_with_test_clock();
        hub.admit_app_control().unwrap();
        hub.set_app_control_enabled(1, true).unwrap();
        hub
    }
    fn window_inventory(hub: &mut Hub) -> Value {
        let issued = hub
            .submit(
                "origin",
                "android",
                serde_json::from_value(json!({"action":"windows"})).unwrap(),
                Continuations {
                    issue_reference: true,
                    ..Continuations::default()
                },
            )
            .unwrap();
        let id = issued["id"].as_str().unwrap();
        hub.poll();
        hub.claim(id).unwrap();
        let report = serde_json::from_value(json!({"window_inventory":{"windows":[{
            "window_ref":"41234567-89ab-4def-8123-456789abcdef",
            "package_name":"org.example.notes","display_id":0,"focused":true
        }]}}))
        .unwrap();
        hub.finish(id, "completed", Some(report), None).unwrap();
        issued
    }
    #[test]
    fn window_targeting_requires_app_control_and_never_expands_shell_access() {
        assert!(
            serde_json::from_value::<Action>(json!({"action":"snapshot","window_ref":null}))
                .is_err()
        );
        let action: Action = serde_json::from_value(json!({"action":"windows"})).unwrap();
        let mut hub = paired_with_test_clock();
        assert!(action.valid("android"));
        assert!(
            hub.submit(
                "origin",
                "android",
                action.clone(),
                Continuations::default()
            )
            .is_err()
        );
        hub.session.as_mut().unwrap().targets = vec!["termux".into()];
        hub.observe_cdp_backend("org.example.browser", "10000000000000000000000000000000")
            .unwrap();
        assert!(
            hub.submit("origin", "android", action, Continuations::default())
                .is_err()
        );
        assert!(!hub.permits("android"));
        for name in [
            "windows",
            "back",
            "home",
            "recents",
            "click",
            "browser_snapshot",
            "cdp_snapshot",
            "shell_identity",
        ] {
            let value = json!({"action":name,"window_ref":"41234567-89ab-4def-8123-456789abcdef"});
            let action: Action = serde_json::from_value(value).unwrap();
            assert!(!action.valid("android"), "{name} accepted window_ref");
        }
        let invalid: Action =
            serde_json::from_value(json!({"action":"snapshot","window_ref":"invalid"})).unwrap();
        assert!(!invalid.valid("android"));
    }

    #[test]
    fn window_targeting_binds_inventory_owner_and_excludes_global_navigation() {
        let mut hub = window_test_hub();
        let issued = window_inventory(&mut hub);
        let action: Action = serde_json::from_value(json!({
            "action":"snapshot","window_ref":"41234567-89ab-4def-8123-456789abcdef"
        }))
        .unwrap();
        assert!(
            hub.submit("other", "android", action.clone(), Continuations::default())
                .is_err()
        );
        let forwarded = || Continuations {
            reference: Some(ReferenceAccess {
                snapshot_id: issued["id"].as_str().unwrap().into(),
                proof: issued["ref_proof"].as_str().unwrap().into(),
            }),
            ..Continuations::default()
        };
        let mut wrong = forwarded();
        wrong.reference.as_mut().unwrap().proof = "0".repeat(64);
        assert!(
            hub.submit("other", "android", action.clone(), wrong)
                .is_err()
        );
        let target = hub
            .submit("other", "android", action.clone(), forwarded())
            .unwrap();
        assert_eq!(
            hub.poll()["request"]["window_ref"],
            action.window_ref.as_deref().unwrap()
        );
        let id = target["id"].as_str().unwrap();
        hub.claim(id).unwrap();
        let reference = "51234567-89ab-4def-8123-456789abcdef";
        for nav in ["back", "home", "recents"] {
            let report = serde_json::from_value(json!({"cross_app_snapshot":{"items":[{
                "ref":reference,"label":"Navigation","actions":[nav]
            }]}}))
            .unwrap();
            assert_eq!(
                hub.finish(id, "completed", Some(report), None),
                Err(StatusCode::BAD_REQUEST)
            );
        }
        let report = serde_json::from_value(json!({"cross_app_snapshot":{"items":[{
            "ref":reference,"label":"Target button","actions":["click"]
        }]}}))
        .unwrap();
        hub.finish(id, "completed", Some(report), None).unwrap();
        assert!(
            hub.submit("origin", "android", action, forwarded())
                .is_err()
        );
        let back: Action =
            serde_json::from_value(json!({"action":"back","ref":reference})).unwrap();
        assert!(
            hub.submit("other", "android", back, Continuations::default())
                .is_err()
        );
        let click: Action =
            serde_json::from_value(json!({"action":"click","ref":reference})).unwrap();
        assert!(
            hub.submit("other", "android", click, Continuations::default())
                .is_ok()
        );
    }

    #[test]
    fn window_discovery_and_revocation_retire_old_references() {
        let mut hub = window_test_hub();
        let issued = window_inventory(&mut hub);
        let old: Action = serde_json::from_value(json!({
            "action":"snapshot","window_ref":"41234567-89ab-4def-8123-456789abcdef"
        }))
        .unwrap();
        let fresh = hub
            .submit(
                "origin",
                "android",
                serde_json::from_value(json!({"action":"windows"})).unwrap(),
                Continuations::default(),
            )
            .unwrap();
        hub.poll();
        hub.claim(fresh["id"].as_str().unwrap()).unwrap();
        let empty = serde_json::from_value(json!({"window_inventory":{"windows":[]}})).unwrap();
        hub.finish(
            fresh["id"].as_str().unwrap(),
            "completed",
            Some(empty),
            None,
        )
        .unwrap();
        assert_eq!(
            hub.receipt("origin", issued["id"].as_str().unwrap())
                .unwrap()["outcome"],
            "completed"
        );
        assert!(
            hub.submit("origin", "android", old, Continuations::default())
                .is_err()
        );
        let live = window_inventory(&mut hub);
        let snapshot = hub
            .submit(
                "origin",
                "android",
                serde_json::from_value(json!({
                    "action":"snapshot","window_ref":"41234567-89ab-4def-8123-456789abcdef"
                }))
                .unwrap(),
                Continuations::default(),
            )
            .unwrap();
        hub.revoke_app_control().unwrap();
        assert_eq!(
            hub.receipt("origin", snapshot["id"].as_str().unwrap())
                .unwrap()["outcome"],
            "cancelled"
        );
        assert!(
            !hub.last_snapshot
                .as_ref()
                .is_some_and(|id| id == live["id"].as_str().unwrap())
        );
        assert!(
            hub.submit(
                "origin",
                "android",
                serde_json::from_value(json!({"action":"windows"})).unwrap(),
                Continuations::default()
            )
            .is_err()
        );
    }

    fn cdp_dom_snapshot(hub: &mut Hub) -> Value {
        let issued = hub
            .submit(
                "origin",
                "android",
                serde_json::from_value(json!({"action":"cdp_snapshot"})).unwrap(),
                Continuations {
                    issue_reference: true,
                    ..Continuations::default()
                },
            )
            .unwrap();
        let id = issued["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["id"], id);
        hub.claim(id).unwrap();
        let report = serde_json::from_value(json!({"cdp_controls":{
            "origin":"https://example.org",
            "items":[{"ref":"01234567-89ab-4def-8123-456789abcdef","label":"Search",
                "actions":["cdp_click","cdp_fill","cdp_enter"]}],
            "visible_text":"Search", "truncated":false
        }}))
        .unwrap();
        hub.finish(id, "completed", Some(report), None).unwrap();
        issued
    }

    fn cdp_dom_action(name: &str) -> Action {
        let mut value = json!({"action":name,"ref":"01234567-89ab-4def-8123-456789abcdef"});
        if name == "cdp_fill" || name == "browser_fill" {
            value["text"] = json!("query");
        }
        serde_json::from_value(value).unwrap()
    }

    fn cdp_dom_reference(issued: &Value) -> Continuations {
        Continuations {
            reference: Some(ReferenceAccess {
                snapshot_id: issued["id"].as_str().unwrap().into(),
                proof: issued["ref_proof"].as_str().unwrap().into(),
            }),
            ..Continuations::default()
        }
    }

    #[test]
    fn cdp_dom_admission_requires_installed_selection() {
        for value in [
            json!({"action":"cdp_snapshot"}),
            json!({"action":"cdp_scroll","direction":"down"}),
        ] {
            let mut hub = paired_with_test_clock();
            let action: Action = serde_json::from_value(value).unwrap();
            assert!(action.valid("android"));
            assert!(
                hub.submit(
                    "origin",
                    "android",
                    action.clone(),
                    Continuations::default()
                )
                .is_err()
            );
            hub.session.as_mut().unwrap().targets = vec!["termux".into()];
            hub.observe_cdp_backend("org.example.browser", "10000000000000000000000000000000")
                .unwrap();
            assert!(
                hub.submit("origin", "android", action, Continuations::default())
                    .is_ok()
            );
            assert!(!hub.permits("android"));
        }
    }

    #[test]
    fn cdp_dom_refs_bind_owner_proof_family_and_uncertain_mutation() {
        for name in ["cdp_click", "cdp_fill", "cdp_enter"] {
            let mut hub = paired_with_test_clock();
            hub.observe_cdp_backend("org.example.browser", "10000000000000000000000000000000")
                .unwrap();
            let snapshot = cdp_dom_snapshot(&mut hub);
            let action = cdp_dom_action(name);
            assert!(action.valid("android"));
            assert!(
                hub.submit("other", "android", action.clone(), Continuations::default())
                    .is_err()
            );
            let mut wrong = cdp_dom_reference(&snapshot);
            wrong.reference.as_mut().unwrap().proof = "0".repeat(64);
            assert!(
                hub.submit("other", "android", action.clone(), wrong)
                    .is_err()
            );
            assert!(
                hub.submit(
                    "origin",
                    "android",
                    cdp_dom_action("browser_fill"),
                    Continuations::default()
                )
                .is_err()
            );
            let forwarded = hub
                .submit(
                    "other",
                    "android",
                    action.clone(),
                    cdp_dom_reference(&snapshot),
                )
                .unwrap();
            let queued = hub
                .submit(
                    "origin",
                    "android",
                    action.clone(),
                    Continuations::default(),
                )
                .unwrap();
            let id = forwarded["id"].as_str().unwrap();
            assert_eq!(hub.poll()["request"]["id"], id);
            hub.claim(id).unwrap();
            assert!(hub.last_snapshot.is_none());
            hub.finish(id, "unknown", None, None).unwrap();
            assert!(hub.poll()["request"].is_null());
            assert_eq!(
                hub.receipt("origin", queued["id"].as_str().unwrap())
                    .unwrap()["outcome"],
                "cancelled"
            );
            assert!(
                hub.submit("other", "android", action, cdp_dom_reference(&snapshot))
                    .is_err()
            );
        }
    }

    #[test]
    fn cdp_dom_epoch_change_retires_refs_and_late_snapshot_results() {
        let mut hub = paired_with_test_clock();
        hub.observe_cdp_backend("org.example.browser", "10000000000000000000000000000000")
            .unwrap();
        let snapshot = cdp_dom_snapshot(&mut hub);
        let queued = hub
            .submit(
                "origin",
                "android",
                cdp_dom_action("cdp_click"),
                Continuations::default(),
            )
            .unwrap();
        hub.observe_cdp_backend("org.example.browser", "20000000000000000000000000000000")
            .unwrap();
        assert!(hub.last_snapshot.is_none());
        assert_eq!(
            hub.receipt("origin", snapshot["id"].as_str().unwrap())
                .unwrap()["outcome"],
            "completed"
        );
        assert_eq!(
            hub.receipt("origin", queued["id"].as_str().unwrap())
                .unwrap()["outcome"],
            "cancelled"
        );
        assert!(
            hub.submit(
                "other",
                "android",
                cdp_dom_action("cdp_click"),
                cdp_dom_reference(&snapshot)
            )
            .is_err()
        );
        let late = hub
            .submit(
                "origin",
                "android",
                serde_json::from_value(json!({"action":"cdp_snapshot"})).unwrap(),
                Continuations::default(),
            )
            .unwrap();
        let id = late["id"].as_str().unwrap();
        hub.poll();
        hub.claim(id).unwrap();
        hub.observe_cdp_backend("org.example.browser", "30000000000000000000000000000000")
            .unwrap();
        assert_eq!(hub.receipt("origin", id).unwrap()["outcome"], "unknown");
        let report = serde_json::from_value(json!({"cdp_controls":{
            "origin":"https://example.org","items":[],"visible_text":"Late","truncated":false
        }}))
        .unwrap();
        assert!(hub.finish(id, "completed", Some(report), None).is_err());
        assert!(hub.last_snapshot.is_none());
    }

    #[test]
    fn selected_installed_cdp_does_not_grant_or_require_android_execution() {
        let mut hub = Hub::default();
        hub.connect(vec!["termux".into()], Unadmitted, vec![], 0)
            .unwrap();
        let action = |name: &str| serde_json::from_value(json!({"action": name})).unwrap();
        assert!(
            hub.submit(
                "owner",
                "android",
                action("cdp_status"),
                Continuations::default()
            )
            .is_err()
        );
        hub.observe_cdp_backend("org.example.browser", "10000000000000000000000000000000")
            .unwrap();
        assert!(
            hub.submit(
                "owner",
                "android",
                action("execution_status"),
                Continuations::default()
            )
            .is_err()
        );
        let receipt = hub
            .submit(
                "owner",
                "android",
                action("cdp_reload"),
                Continuations::default(),
            )
            .unwrap();
        let id = receipt["id"].as_str().unwrap();
        hub.poll();
        hub.claim(id).unwrap();
        assert!(hub.finish(id, "unknown", None, None).is_ok());
        assert!(!hub.permits("android"));
    }

    #[test]
    fn installed_cdp_outlives_visible_suspension_and_switch_cancels_work() {
        let mut hub = paired_with_test_clock();
        hub.admit_app_control().unwrap();
        let action = |name: &str| serde_json::from_value(json!({"action": name})).unwrap();
        // Late admission is dormant until the phone performs a real resume/suspend cycle.
        assert_eq!(
            hub.set_app_control_enabled(1, true).unwrap()["app_control_epoch"],
            2
        );
        let built_in = hub
            .submit(
                "owner",
                "android",
                action("cdp_status"),
                Continuations::default(),
            )
            .unwrap();
        let built_in_id = built_in["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["id"], built_in_id);
        hub.claim(built_in_id).unwrap();
        let status = serde_json::from_value(json!({"detail": {
            "adapter": "rc_webview", "enabled": false, "ready": false
        }}))
        .unwrap();
        hub.finish(built_in_id, "completed", Some(status), None)
            .unwrap();
        assert_eq!(
            hub.set_app_control_enabled(2, false).unwrap()["app_control_epoch"],
            3
        );
        assert!(
            hub.submit(
                "owner",
                "android",
                action("cdp_status"),
                Continuations::default()
            )
            .is_err()
        );
        assert!(
            hub.submit(
                "owner",
                "android",
                action("cdp_tabs"),
                Continuations::default()
            )
            .is_err()
        );

        let revision = "10000000000000000000000000000000";
        let later_revision = "30000000000000000000000000000000";
        assert_eq!(
            hub.observe_cdp_backend("not a package", revision),
            Err(StatusCode::BAD_REQUEST)
        );
        hub.observe_cdp_backend("org.example.browser", revision)
            .unwrap();
        let issued = hub
            .submit(
                "owner",
                "android",
                action("cdp_tabs"),
                Continuations::default(),
            )
            .unwrap();
        let id = issued["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["id"], id);
        hub.claim(id).unwrap();
        hub.set_app_control_enabled(3, true).unwrap();
        hub.set_app_control_enabled(4, false).unwrap();
        assert_eq!(hub.receipt("owner", id).unwrap()["outcome"], "claimed");
        // A→B→A between polls must still retire work from the earlier selection.
        hub.observe_cdp_backend("org.example.browser", later_revision)
            .unwrap();
        assert_eq!(hub.receipt("owner", id).unwrap()["outcome"], "unknown");

        let queued = hub
            .submit(
                "owner",
                "android",
                action("cdp_tabs"),
                Continuations::default(),
            )
            .unwrap();
        let queued_id = queued["id"].as_str().unwrap();
        hub.observe_cdp_backend("", revision).unwrap();
        assert_eq!(
            hub.receipt("owner", queued_id).unwrap()["outcome"],
            "cancelled"
        );
        assert!(
            hub.submit(
                "owner",
                "android",
                action("cdp_status"),
                Continuations::default()
            )
            .is_err()
        );
    }

    #[test]
    fn late_app_control_admission_is_dormant_and_cannot_restore_revocation() {
        let mut hub = Hub::default();
        hub.connect(vec!["termux".into()], Unadmitted, vec![], 0)
            .unwrap();
        assert_eq!(hub.admit_app_control(), Err(StatusCode::CONFLICT));
        hub.disconnect();
        hub.connect(
            vec!["android".into(), "termux".into()],
            Unadmitted,
            vec![],
            0,
        )
        .unwrap();
        assert_eq!(
            hub.set_app_control_enabled(1, true),
            Err(StatusCode::CONFLICT)
        );
        let dormant = json!({"app_control":false,"app_control_epoch":1});
        assert_eq!(hub.admit_app_control().unwrap(), dormant);
        assert_eq!(hub.admit_app_control().unwrap(), dormant);
        assert!(!hub.app_control());
        let snapshot = serde_json::from_value(json!({"action":"snapshot"})).unwrap();
        assert!(
            hub.submit("owner", "android", snapshot, Continuations::default())
                .is_err()
        );

        assert_eq!(
            hub.set_app_control_enabled(1, true).unwrap()["app_control_epoch"],
            2
        );
        assert!(hub.app_control());
        hub.revoke_app_control().unwrap();
        assert!(!hub.app_control());
        assert_eq!(hub.admit_app_control(), Err(StatusCode::CONFLICT));
        assert!(hub.permits("termux"));
    }

    #[test]
    fn explicit_app_control_regrant_retires_old_operations_without_admitting_shell() {
        let mut hub = Hub::default();
        let windows = || serde_json::from_value(json!({"action": "windows"})).unwrap();
        let session = hub
            .connect(vec!["termux".into()], Unadmitted, vec![], 0)
            .unwrap()["session"]
            .as_str()
            .unwrap()
            .to_owned();
        assert!(hub.admit_app_control_at(Some(2)).is_err());
        let dormant = json!({"app_control":false,"app_control_epoch":1});
        assert_eq!(hub.admit_app_control_at(Some(1)).unwrap(), dormant);
        assert_eq!(hub.admit_app_control_at(Some(1)).unwrap(), dormant);
        assert!(
            hub.submit("owner", "android", windows(), Continuations::default())
                .is_err()
        );
        hub.set_app_control_enabled(1, true).unwrap();
        let inventory = window_inventory(&mut hub);
        let stale_window: Action = serde_json::from_value(json!({
            "action":"snapshot","window_ref":"41234567-89ab-4def-8123-456789abcdef"
        }))
        .unwrap();
        let old = hub
            .submit("owner", "android", windows(), Continuations::default())
            .unwrap();
        hub.poll();
        let id = old["id"].as_str().unwrap();
        hub.claim(id).unwrap();
        assert_eq!(hub.revoke_app_control().unwrap()["app_control_epoch"], 2);
        assert_eq!(hub.receipt("owner", id).unwrap()["outcome"], "unknown");
        let completed_id = inventory["id"].as_str().unwrap();
        assert_eq!(
            hub.receipt("origin", completed_id).unwrap()["outcome"],
            "completed"
        );
        assert_eq!(hub.claim(id), Err(StatusCode::CONFLICT));
        assert!(hub.admit_app_control_at(Some(1)).is_err());
        assert!(hub.set_app_control_enabled(2, true).is_err());
        assert_eq!(
            hub.admit_app_control_at(Some(3)).unwrap()["app_control_epoch"],
            3
        );
        assert!(hub.set_app_control_enabled(2, true).is_err());
        hub.set_app_control_enabled(3, true).unwrap();
        assert_eq!(hub.claim(id), Err(StatusCode::CONFLICT));
        assert!(
            hub.submit("origin", "android", stale_window, Continuations::default())
                .is_err()
        );
        assert!(hub.app_control());
        assert!(hub.permits("termux"));
        assert!(!hub.permits("android"));
        assert!(
            hub.submit(
                "owner",
                "android",
                serde_json::from_value(json!({"action": "execution_status"})).unwrap(),
                Continuations::default()
            )
            .is_err()
        );
        assert!(
            hub.submit("owner", "android", windows(), Continuations::default())
                .is_ok()
        );
        hub.disconnect();
        assert_eq!(hub.authenticate(&session), Err(StatusCode::UNAUTHORIZED));
        assert_eq!(
            hub.admit_app_control_at(Some(5)),
            Err(StatusCode::UNAUTHORIZED)
        );
    }

    #[test]
    fn independent_processes_overlap_and_only_acknowledged_empty_reads_release_output() {
        let mut hub = Hub::default();
        hub.connect(
            vec!["android".into()],
            AppControlAdmission::Unadmitted,
            vec!["android".into()],
            0,
        )
        .unwrap();
        let launch = || {
            ProcessAction::Start(crate::process::ProcessStart {
                command: ShellCommand {
                    executable: "/system/bin/true".into(),
                    argv: Vec::new(),
                    cwd: "/".into(),
                },
                yield_ms: 0,
                limit: 64,
                agent: None,
            })
        };
        let launches: Vec<_> = (0..40)
            .map(|_| {
                hub.submit_process("owner", "android", launch(), Continuations::default(), None)
                    .unwrap()
            })
            .collect();
        for answer in &launches {
            let id = answer["id"].as_str().unwrap();
            assert_eq!(hub.poll()["request"]["id"], id);
            hub.claim(id).unwrap();
        }
        assert_eq!(
            hub.jobs.iter().filter(|job| job.stage == "claimed").count(),
            40
        );
        for (index, answer) in launches.iter().enumerate() {
            let id = answer["id"].as_str().unwrap();
            let (outcome, result) = if index == 39 {
                (
                    "failed",
                    json!({"runner_id":id,"uid":10001,"type":"error","error":"spawn_failed"}),
                )
            } else {
                let text = if index == 0 { "kept" } else { "" };
                (
                    "completed",
                    json!({"runner_id":id,"uid":10001,"type":"started",
                    "text":text,"cursor":0,"next_cursor":text.len(),"lost_before":0,
                    "running":index!=0,"output_closed":index==0,"exit_code":(index==0).then_some(7)}),
                )
            };
            let report = Report::ProcessResult(serde_json::from_value(result).unwrap());
            hub.finish(id, outcome, Some(report), Some(0)).unwrap();
        }
        let failed_id = launches[39]["id"].as_str().unwrap();
        assert_eq!(
            hub.receipt("owner", failed_id).unwrap()["process_result"]["error"],
            "spawn_failed"
        );
        let session = hub.session.as_ref().unwrap();
        assert_eq!(session.runs.len(), 39);
        assert!(session.runs[0].exited && session.runs[0].drained.is_none());
        assert!(session.runs[1].drained.is_none());

        let read = |hub: &mut Hub, launch: usize, cursor| {
            let run = launches[launch]["run"].as_str().unwrap();
            hub.interact(
                "other",
                run,
                ProcessInput::Read {
                    cursor,
                    limit: None,
                },
                Continuations {
                    receipt: true,
                    ..Continuations::default()
                },
            )
            .unwrap()
        };
        let drained = read(&mut hub, 0, 4);
        let replay = read(&mut hub, 0, 0);
        let independent = read(&mut hub, 1, 0);
        let drained_id = drained["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["id"], drained_id);
        hub.claim(drained_id).unwrap();
        assert_eq!(hub.poll()["request"]["id"], independent["id"]);
        hub.claim(independent["id"].as_str().unwrap()).unwrap();
        assert!(hub.poll()["request"].is_null());
        let runner_id = launches[0]["id"].as_str().unwrap();
        let result = serde_json::from_value(json!({"runner_id":runner_id,"uid":10001,"type":"read",
            "text":"","cursor":4,"next_cursor":4,"lost_before":0,"running":false,"output_closed":true,
            "exit_code":7})).unwrap();
        hub.finish(
            drained_id,
            "completed",
            Some(Report::ProcessResult(result)),
            Some(0),
        )
        .unwrap();
        assert!(hub.session.as_ref().unwrap().runs[0].drained.is_some());
        assert!(hub.poll()["request"].is_null());
        let receipt = hub
            .receipt_with_proof(
                replay["id"].as_str().unwrap(),
                replay["receipt_proof"].as_str().unwrap(),
            )
            .unwrap();
        assert_eq!(receipt["outcome"], "completed");
        assert_eq!(receipt["process_result"]["exit_code"], 7);
        assert_eq!(receipt["process_result"]["lost_before"], 4);
        assert_eq!(receipt["process_result"]["text"], "");
        assert_eq!(
            hub.receipt("owner", runner_id).unwrap()["process_result"]["text"],
            "kept"
        );
    }

    #[test]
    fn shared_actions_are_queued_without_blocking_independent_process_claims() {
        let mut hub = Hub::default();
        hub.connect(
            vec!["android".into()],
            AppControlAdmission::Unadmitted,
            vec!["android".into()],
            0,
        )
        .unwrap();
        let submit_shared = |hub: &mut Hub| {
            let action = serde_json::from_value(json!({"action":"shell_identity"})).unwrap();
            hub.submit_with_uid("owner", "android", action, Continuations::default(), None)
                .unwrap()
        };
        let first = submit_shared(&mut hub);
        let second = submit_shared(&mut hub)["id"].as_str().unwrap().to_owned();
        let process = hub
            .submit_process(
                "owner",
                "android",
                ProcessAction::Start(crate::process::ProcessStart {
                    command: ShellCommand {
                        executable: "/system/bin/true".into(),
                        argv: Vec::new(),
                        cwd: "/".into(),
                    },
                    yield_ms: 0,
                    limit: 64,
                    agent: None,
                }),
                Continuations::default(),
                None,
            )
            .unwrap();
        assert_eq!(hub.poll()["request"]["id"], first["id"]);
        hub.claim(first["id"].as_str().unwrap()).unwrap();
        assert_eq!(hub.poll()["request"]["id"], process["id"]);
        hub.claim(process["id"].as_str().unwrap()).unwrap();
        assert!(hub.poll()["request"].is_null());
        hub.finish(first["id"].as_str().unwrap(), "failed", None, None)
            .unwrap();
        assert_eq!(hub.poll()["request"]["id"], second);
    }

    #[test]
    fn keeps_claimed_receipts_above_history_size_and_retires_cancelled_startup() {
        let mut hub = Hub::default();
        hub.connect(
            vec!["android".into()],
            AppControlAdmission::Unadmitted,
            vec!["android".into()],
            0,
        )
        .unwrap();
        let submit = |hub: &mut Hub| {
            hub.submit_process(
                "owner",
                "android",
                ProcessAction::Start(crate::process::ProcessStart {
                    command: ShellCommand {
                        executable: "/system/bin/true".into(),
                        argv: Vec::new(),
                        cwd: "/".into(),
                    },
                    yield_ms: 0,
                    limit: 64,
                    agent: None,
                }),
                Continuations {
                    receipt: true,
                    ..Continuations::default()
                },
                None,
            )
            .unwrap()
        };
        // Exercise history retention independently of the process-output quota.
        // Seed claimed nonprocess receipts through the real claim transition;
        // awaiting_approval is fixture state, not a claim that poll dispatches
        // ordinary commands concurrently (it deliberately serializes them).
        let history: Vec<_> = (0..140)
            .map(|_| {
                let receipt = hub
                    .submit(
                        "owner",
                        "android",
                        serde_json::from_value(json!({"action":"show_controls"})).unwrap(),
                        Continuations {
                            receipt: true,
                            ..Continuations::default()
                        },
                    )
                    .unwrap();
                let id = receipt["id"].as_str().unwrap();
                hub.jobs.iter_mut().find(|job| job.id == id).unwrap().stage =
                    "awaiting_approval".into();
                hub.claim(id).unwrap();
                receipt
            })
            .collect();
        assert!(
            history.len() > 128,
            "claimed history must exceed the pruning count"
        );
        assert!(hub.session.as_ref().unwrap().runs.is_empty());
        let assert_history = |hub: &Hub| {
            for receipt in &history {
                assert_eq!(
                    hub.receipt_with_proof(
                        receipt["id"].as_str().unwrap(),
                        receipt["receipt_proof"].as_str().unwrap(),
                    )
                    .unwrap()["outcome"],
                    "claimed"
                );
            }
        };
        // Four owned startups plus the cancelled spare fit the unchanged
        // output reservation budget; history size must not set process count.
        const STARTUPS: usize = 4;
        assert!((STARTUPS + 1) * RUN_OUTPUT_RESERVATION <= RUN_OUTPUT_BYTES);
        assert!(STARTUPS + 1 <= RUN_LIMIT);
        let queued: Vec<_> = (0..STARTUPS).map(|_| submit(&mut hub)).collect();
        let spare = submit(&mut hub);
        let id = |index: usize| queued[index]["id"].as_str().unwrap();
        let proof = |index: usize| queued[index]["receipt_proof"].as_str().unwrap();
        for index in 0..STARTUPS {
            assert_eq!(hub.poll()["request"]["id"], id(index));
            hub.claim(id(index)).unwrap();
        }
        hub.cancel("owner", spare["id"].as_str().unwrap(), None)
            .unwrap();
        assert!(
            hub.jobs.iter().filter(|job| job.stage == "claimed").count() > 128
        );
        hub.sweep();
        assert_history(&hub);
        assert_eq!(
            hub.receipt_with_proof(
                spare["id"].as_str().unwrap(),
                spare["receipt_proof"].as_str().unwrap(),
            )
            .unwrap()["outcome"],
            "cancelled"
        );
        assert_eq!(hub.session.as_ref().unwrap().runs.len(), STARTUPS);
        assert_eq!(
            hub.receipt_with_proof(id(0), proof(0)).unwrap()["outcome"],
            "claimed"
        );
        hub.finish(id(STARTUPS - 1), "failed", None, Some(0)).unwrap();
        hub.finish(id(0), "unknown", None, Some(0)).unwrap();
        assert_eq!(
            hub.receipt_with_proof(id(STARTUPS - 1), proof(STARTUPS - 1))
                .unwrap()["outcome"],
            "failed"
        );
        assert_eq!(
            hub.receipt_with_proof(id(0), proof(0)).unwrap()["outcome"],
            "unknown"
        );
        assert_eq!(
            hub.receipt_with_proof(id(1), proof(1)).unwrap()["outcome"],
            "claimed"
        );
        assert_eq!(hub.session.as_ref().unwrap().runs.len(), STARTUPS - 2);
        let result = serde_json::from_value(json!({
            "runner_id":id(1),"uid":10001,"type":"started","text":"",
            "cursor":0,"next_cursor":0,"lost_before":0,"running":false,"output_closed":true,
            "exit_code":0
        }))
        .unwrap();
        hub.finish(
            id(1),
            "completed",
            Some(Report::ProcessResult(result)),
            Some(0),
        )
        .unwrap();
        for index in 2..STARTUPS - 1 {
            hub.finish(id(index), "failed", None, Some(0)).unwrap();
        }
        assert_eq!(submit(&mut hub)["outcome"], "queued");
        let completed = hub.receipt_with_proof(id(1), proof(1)).unwrap();
        assert_eq!(completed["outcome"], "completed");
        assert_eq!(completed["process_result"]["exit_code"], 0);
        assert_eq!(
            hub.receipt_with_proof(id(2), proof(2)).unwrap()["outcome"],
            "failed"
        );
        assert_eq!(
            hub.receipt_with_proof(id(0), proof(0)).unwrap()["outcome"],
            "unknown"
        );
        hub.sweep();
        assert_history(&hub);
    }

    fn started_termux_run(hub: &mut Hub) -> Value {
        let launch = hub
            .submit_process(
                "owner",
                "termux",
                ProcessAction::Start(crate::process::ProcessStart {
                    command: ShellCommand {
                        executable: "/system/bin/true".into(),
                        argv: vec![],
                        cwd: "/".into(),
                    },
                    yield_ms: 0,
                    limit: 64,
                    agent: None,
                }),
                Continuations::default(),
                None,
            )
            .unwrap();
        let runner = launch["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["id"], runner);
        hub.claim(runner).unwrap();
        let report = serde_json::from_value(json!({
            "runner_id":runner,"uid":10533,"type":"started","text":"","cursor":0,
            "next_cursor":0,"lost_before":0,"running":true,"output_closed":false
        }))
        .unwrap();
        hub.finish(
            runner,
            "completed",
            Some(Report::ProcessResult(report)),
            Some(0),
        )
        .unwrap();
        launch
    }

    fn submit_termux_read(hub: &mut Hub, launch: &Value) -> Result<Value, &'static str> {
        hub.interact(
            "owner",
            launch["run"].as_str().unwrap(),
            ProcessInput::Read {
                cursor: 0,
                limit: None,
            },
            Continuations {
                receipt: true,
                ..Continuations::default()
            },
        )
    }

    fn claimed_termux_read(hub: &mut Hub) -> Value {
        let launch = started_termux_run(hub);
        let read = submit_termux_read(hub, &launch).unwrap();
        let id = read["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["id"], id);
        hub.claim(id).unwrap();
        read
    }

    #[test]
    fn expired_claimed_process_io_retires_only_its_run_before_late_attribution() {
        let mut hub = paired_with_test_clock();
        hub.add_targets(vec!["termux".into()], vec!["termux".into()])
            .unwrap();
        let expired_run = started_termux_run(&mut hub);
        let retained_run = started_termux_run(&mut hub);

        let claimed = submit_termux_read(&mut hub, &expired_run).unwrap();
        let claimed_id = claimed["id"].as_str().unwrap();
        let proof = claimed["receipt_proof"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["id"], claimed_id);
        hub.claim(claimed_id).unwrap();
        let unclaimed = submit_termux_read(&mut hub, &retained_run).unwrap();

        renew_test_pairing_until(&mut hub, 219);
        let fresh = submit_termux_read(&mut hub, &retained_run).unwrap();
        assert_eq!(
            hub.receipt_with_proof(claimed_id, proof).unwrap()["outcome"],
            "claimed"
        );

        renew_test_pairing_until(&mut hub, 220);
        let original = hub.receipt_with_proof(claimed_id, proof).unwrap();
        assert_eq!(original, json!({"id":claimed_id,"outcome":"unknown"}));
        assert_eq!(
            hub.receipt("owner", unclaimed["id"].as_str().unwrap())
                .unwrap()["outcome"],
            "expired"
        );
        assert_eq!(
            hub.receipt("owner", fresh["id"].as_str().unwrap()).unwrap()["outcome"],
            "queued"
        );
        let late = ProcessIoFailure::Phone {
            phase: ProcessIoPhase::ReadHeader,
            cause: ProcessIoCause::Deadline,
            elapsed_ms: 2000,
        };
        assert_eq!(
            hub.finish_report(claimed_id, "unknown", None, Some(0), None, Some(late)),
            Err(StatusCode::CONFLICT)
        );
        assert_eq!(hub.receipt_with_proof(claimed_id, proof).unwrap(), original);
        assert!(submit_termux_read(&mut hub, &retained_run).is_ok());
        assert_eq!(
            submit_termux_read(&mut hub, &expired_run),
            Err("Unknown run")
        );
    }

    #[test]
    fn native_generation_advance_and_phone_unknown_have_distinct_receipts() {
        let mut hub = Hub::default();
        hub.connect(vec!["termux".into()], Unadmitted, vec!["termux".into()], 0)
            .unwrap();
        let phone = claimed_termux_read(&mut hub);
        let generation = claimed_termux_read(&mut hub);
        let phone_id = phone["id"].as_str().unwrap();
        let generation_id = generation["id"].as_str().unwrap();
        let failure =
            json!({"source":"phone", "phase":"read_header","cause":"deadline","elapsed_ms":2000});
        let parsed = serde_json::from_value::<ProcessIoFailure>(failure.clone()).unwrap();
        assert_eq!(
            hub.finish_report(
                phone_id,
                "unknown",
                None,
                Some(0),
                None,
                Some(ProcessIoFailure::GenerationAdvanced {})
            ),
            Err(StatusCode::BAD_REQUEST)
        );
        assert_eq!(
            hub.finish_report(phone_id, "completed", None, Some(0), None, Some(parsed)),
            Err(StatusCode::BAD_REQUEST)
        );
        assert_eq!(
            hub.finish_report(
                phone_id,
                "unknown",
                None,
                Some(0),
                None,
                Some(ProcessIoFailure::Phone {
                    phase: ProcessIoPhase::ReadHeader,
                    cause: ProcessIoCause::Deadline,
                    elapsed_ms: 120_001
                })
            ),
            Err(StatusCode::BAD_REQUEST)
        );
        hub.finish_report(phone_id, "unknown", None, Some(0), None, Some(parsed))
            .unwrap();
        hub.finish_report(phone_id, "unknown", None, Some(0), None, Some(parsed))
            .unwrap();
        assert_eq!(
            hub.finish_report(phone_id, "unknown", None, Some(0), None, None),
            Err(StatusCode::CONFLICT)
        );
        assert_eq!(
            hub.finish_report(
                phone_id,
                "unknown",
                None,
                Some(0),
                None,
                Some(ProcessIoFailure::Phone {
                    phase: ProcessIoPhase::ReadHeader,
                    cause: ProcessIoCause::RemoteEof,
                    elapsed_ms: 2000
                })
            ),
            Err(StatusCode::CONFLICT)
        );
        hub.observe_processes(1, &[]).unwrap();
        assert_eq!(
            hub.finish_report(generation_id, "unknown", None, Some(0), None, Some(parsed)),
            Err(StatusCode::CONFLICT)
        );
        for (job, expected) in [
            (&phone, failure),
            (&generation, json!({"source": "generation_advanced"})),
        ] {
            let receipt = hub
                .receipt_with_proof(
                    job["id"].as_str().unwrap(),
                    job["receipt_proof"].as_str().unwrap(),
                )
                .unwrap();
            assert_eq!(receipt["outcome"], "unknown");
            assert_eq!(receipt["process_io_failure"], expected);
            assert!(receipt.get("process_result").is_none());
        }
        assert!(hub.session.as_ref().unwrap().runs.is_empty());
    }

    #[test]
    fn process_io_failure_wire_schema_accepts_only_fixed_fields() {
        for bad in [
            json!({"source":"phone", "phase":"command","cause":"deadline","elapsed_ms":2}),
            json!({"source":"phone", "phase":"read_header","cause":"other","elapsed_ms":2,"runner_id":"secret"}),
            json!({"source":"phone", "phase":"read_header","cause":"other","elapsed_ms":-1}),
            json!({"source":"generation_advanced","cause":"other"}),
        ] {
            assert!(serde_json::from_value::<ProcessIoFailure>(bad).is_err());
        }
    }

    #[test]
    fn distinct_root_target_is_limited_to_shell_and_file_actions() {
        let mut hub = Hub::default();
        assert!(
            hub.connect(vec!["root".into()], Unadmitted, vec![], 0)
                .is_ok()
        );
        assert!(hub.permits("root"));
        assert!(!hub.permits("shizuku"));
        for action in ["shell_identity", "shell_exec", "file_op"] {
            assert!(allowed_action("root", action));
        }
        for action in [
            "execution_status",
            "workspace_status",
            "snapshot",
            "click",
            "browser_open",
        ] {
            assert!(!allowed_action("root", action));
        }
        assert!(
            hub.connect(vec!["root".into(), "root".into()], Unadmitted, vec![], 0)
                .is_err()
        );
        assert!(
            hub.connect(vec!["root".into()], Enabled, vec![], 0)
                .is_err()
        );
        let mut hub = Hub::default();
        let targets = ["android", "termux", "shizuku", "root"].map(str::to_owned);
        assert!(hub.connect(targets.into(), Unadmitted, vec![], 0).is_ok());
    }

    #[test]
    fn expired_reference_proof_cannot_continue_the_current_snapshot() {
        let mut hub = paired_with_test_clock();
        let action = serde_json::from_value(json!({"action":"browser_links"})).unwrap();
        let issued = hub
            .submit(
                "owner",
                "android",
                action,
                Continuations {
                    issue_reference: true,
                    ..Continuations::default()
                },
            )
            .unwrap();
        let id = issued["id"].as_str().unwrap();
        let proof = issued["ref_proof"].as_str().unwrap();
        let reference = "01234567-89ab-4def-8123-456789abcdef";
        let report = serde_json::from_value(json!({"snapshot": {
            "origin": "https://example.org", "can_go_back": false, "can_go_forward": false,
            "ad_blocking": true, "links": [{"ref": reference, "label": "Example"}]
        }}))
        .unwrap();
        hub.poll();
        hub.claim(id).unwrap();
        hub.finish(id, "completed", Some(report), None).unwrap();

        let follow: Action =
            serde_json::from_value(json!({"action":"browser_follow", "ref":reference})).unwrap();
        renew_test_pairing_until(&mut hub, 401);
        assert_eq!(
            hub.submit(
                "other",
                "android",
                follow.clone(),
                Continuations {
                    reference: Some(ReferenceAccess {
                        snapshot_id: id.into(),
                        proof: proof.into(),
                    }),
                    ..Continuations::default()
                },
            ),
            Err("Unknown or stale browser link")
        );
        hub.sweep();
        assert!(hub.jobs.back().unwrap().reference_proof.is_none());
        assert!(
            hub.submit("owner", "android", follow, Continuations::default())
                .is_ok()
        );
    }

    #[test]
    fn unavailable_clock_rejects_submissions_before_queueing() {
        let mut hub = paired_with_test_clock();
        let action: Action = serde_json::from_value(json!({"action":"browser_links"})).unwrap();
        BOOT_SECONDS.set(None);
        for (receipt, cancel, issue_reference) in [
            (false, false, false),
            (true, false, false),
            (false, true, false),
            (false, false, true),
        ] {
            let flags = Continuations {
                receipt,
                cancel,
                issue_reference,
                reference: None,
                file_route: None,
                file_only: false,
            };
            assert_eq!(
                hub.submit("owner", "android", action.clone(), flags),
                Err("Phone session clock is unavailable")
            );
            assert_eq!(hub.poll(), json!({"request": null}));
        }
    }

    #[test]
    fn continuation_proofs_expire_without_erasing_legacy_receipt() {
        let mut hub = paired_with_test_clock();
        let issued_at = 250;
        renew_test_pairing_until(&mut hub, issued_at);
        let action = serde_json::from_value(json!({"action":"show_controls"})).unwrap();
        let issued = hub
            .submit(
                "owner",
                "android",
                action,
                Continuations {
                    receipt: true,
                    cancel: true,
                    ..Continuations::default()
                },
            )
            .unwrap();
        let id = issued["id"].as_str().unwrap();
        let receipt = issued["receipt_proof"].as_str().unwrap();
        let cancel = issued["cancel_proof"].as_str().unwrap();
        renew_test_pairing_until(&mut hub, issued_at + 299);
        assert!(hub.receipt_with_proof(id, receipt).is_ok());
        renew_test_pairing_until(&mut hub, issued_at + 300);
        assert_eq!(hub.receipt_with_proof(id, receipt), Err("Unknown request"));
        renew_test_pairing_until(&mut hub, issued_at + 301);
        assert_eq!(hub.receipt_with_proof(id, receipt), Err("Unknown request"));
        assert_eq!(
            hub.cancel("other", id, Some(cancel)),
            Err("Unknown request")
        );
        hub.sweep();
        assert!(hub.jobs.back().unwrap().receipt_proof.is_none());
        assert!(hub.jobs.back().unwrap().cancel_proof.is_none());
        assert!(hub.connected());
        assert_eq!(hub.receipt("owner", id).unwrap()["outcome"], "expired");
        assert_eq!(hub.receipt("other", id), Err("Unknown request"));
    }

    fn budget_hub() -> Hub {
        let mut hub = paired_with_test_clock();
        hub.session.as_mut().unwrap().process_modes = vec!["android".into()];
        hub
    }

    fn budget_start(hub: &mut Hub) -> Result<Value, &'static str> {
        hub.submit_process(
            "owner",
            "android",
            ProcessAction::Start(crate::process::ProcessStart {
                command: ShellCommand {
                    executable: "/system/bin/true".into(),
                    argv: vec![],
                    cwd: "/".into(),
                },
                yield_ms: 0,
                limit: 64,
                agent: None,
            }),
            Continuations {
                receipt: true,
                ..Continuations::default()
            },
            None,
        )
    }

    fn budget_job(hub: &mut Hub) -> Result<Value, &'static str> {
        hub.submit(
            "owner",
            "android",
            serde_json::from_value(json!({"action":"show_controls"})).unwrap(),
            Continuations::default(),
        )
    }

    fn budget_started(hub: &mut Hub, launch: &Value, text: &str, terminal: bool) -> Report {
        let id = launch["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["id"], id);
        hub.claim(id).unwrap();
        let report = Report::ProcessResult(
            serde_json::from_value(json!({
                "runner_id":id,"uid":10001,"type":"started","text":text,
                "cursor":0,"next_cursor":text.len(),"lost_before":0,
                "running":!terminal,"output_closed":terminal,"exit_code":terminal.then_some(0)
            }))
            .unwrap(),
        );
        hub.finish(id, "completed", Some(report.clone()), Some(0))
            .unwrap();
        report
    }

    #[test]
    fn process_retirement_before_or_after_start_result_never_recreates_handle() {
        for result_first in [false, true] {
            let mut hub = budget_hub();
            hub.observe_process_generation(1).unwrap();
            let started = budget_start(&mut hub).unwrap();
            let id = started["id"].as_str().unwrap();
            assert_eq!(hub.poll()["request"]["id"], id);
            hub.claim(id).unwrap();
            let other = budget_start(&mut hub).unwrap();
            let report = Report::ProcessResult(
                serde_json::from_value(json!({
                    "runner_id":id,"uid":10001,"type":"started","text":"kept",
                    "cursor":0,"next_cursor":4,"lost_before":0,
                    "running":true,"output_closed":false,"exit_code":null
                }))
                .unwrap(),
            );
            let retirement = [ProcessObservation {
                id: id.into(),
                state: ProcessObservationState::Retired,
            }];
            assert_eq!(
                hub.observe_processes(0, &retirement),
                Err(StatusCode::CONFLICT)
            );
            assert_eq!(hub.session.as_ref().unwrap().runs.len(), 2);
            if result_first {
                hub.finish(id, "completed", Some(report.clone()), Some(1))
                    .unwrap();
            }
            hub.observe_processes(1, &retirement).unwrap();
            assert!(
                hub.session.as_ref().unwrap().runs.iter().all(|run| run.id != id),
                "Retirement must remove even a START awaiting its result"
            );
            // The late result stays truthful, but cannot reinsert the retired handle.
            hub.finish(id, "completed", Some(report.clone()), Some(1))
                .unwrap();
            let receipt = hub.receipt("owner", id).unwrap();
            assert_eq!(receipt["outcome"], "completed");
            assert_eq!(receipt["process_result"]["text"], "kept");
            for _ in 0..2 {
                hub.observe_processes(1, &retirement).unwrap();
                hub.finish(id, "completed", Some(report.clone()), Some(1))
                    .unwrap();
            }
            let runs = &hub.session.as_ref().unwrap().runs;
            assert_eq!(runs.len(), 1);
            assert_eq!(runs[0].id, other["id"].as_str().unwrap());
            assert_eq!(
                runs.iter().filter(|run| run.drained.is_none()).count() * RUN_OUTPUT_RESERVATION,
                RUN_OUTPUT_RESERVATION
            );
            assert_eq!(hub.receipt("owner", id).unwrap(), receipt);
            assert_eq!(
                hub.receipt_with_proof(id, started["receipt_proof"].as_str().unwrap()).unwrap(),
                receipt
            );
            assert_eq!(
                hub.interact("owner", started["run"].as_str().unwrap(), ProcessInput::Stop,
                    Continuations::default()),
                Err("Unknown run")
            );
        }
    }

    #[test]
    fn admission_budget_stalled_dispatch_preserves_jobs_and_reserves_bounded_control_capacity() {
        let mut hub = budget_hub();
        let run = budget_start(&mut hub).unwrap();
        budget_started(&mut hub, &run, "", false);
        while hub.jobs.iter().filter(|job| job.active()).count() < ACTIVE_JOB_LIMIT - CONTROL_JOBS {
            budget_job(&mut hub).unwrap();
        }
        let ids: Vec<_> = hub.jobs.iter().map(|job| job.id.clone()).collect();
        for _ in 0..20 {
            assert_eq!(budget_job(&mut hub), Err(JOB_CAPACITY_ERROR));
        }
        assert_eq!(
            ids,
            hub.jobs
                .iter()
                .map(|job| job.id.clone())
                .collect::<Vec<_>>()
        );
        for _ in 0..CONTROL_JOBS {
            hub.interact(
                "owner",
                run["run"].as_str().unwrap(),
                ProcessInput::Read {
                    cursor: 0,
                    limit: None,
                },
                Continuations::default(),
            )
            .unwrap();
        }
        assert_eq!(hub.jobs.len(), ACTIVE_JOB_LIMIT + 1);
        assert_eq!(
            hub.interact(
                "owner",
                run["run"].as_str().unwrap(),
                ProcessInput::Stop,
                Continuations::default()
            ),
            Err(JOB_CAPACITY_ERROR)
        );
        assert_eq!(
            hub.receipt_with_proof(
                run["id"].as_str().unwrap(),
                run["receipt_proof"].as_str().unwrap()
            )
            .unwrap()["outcome"],
            "completed"
        );
        // Expiry frees active capacity without erasing retained recovery records.
        renew_test_pairing_until(&mut hub, 399);
        assert_eq!(hub.jobs.len(), ACTIVE_JOB_LIMIT + 1);
        assert!(
            hub.receipt_with_proof(
                run["id"].as_str().unwrap(),
                run["receipt_proof"].as_str().unwrap()
            )
            .is_ok()
        );
        assert!(budget_job(&mut hub).is_ok());
        renew_test_pairing_until(&mut hub, 400);
        assert!(hub.jobs.len() <= 129);
        assert!(budget_job(&mut hub).is_ok());
    }

    #[test]
    fn admission_budget_stalled_large_files_hit_bytes_before_count_and_recover_after_expiry() {
        let mut hub = budget_hub();
        let action: Action = serde_json::from_value(json!({"action":"file_op", "file":{
            "op":"write","path":"/fixture","text":"\0".repeat(32768),"expected_sha256":"missing"
        }}))
        .unwrap();
        let mut accepted = Vec::new();
        loop {
            match hub.submit("owner", "android", action.clone(), Continuations::default()) {
                Ok(job) => accepted.push(job),
                Err(error) => {
                    assert_eq!(error, JOB_CAPACITY_ERROR);
                    break;
                }
            }
            assert!(accepted.len() < ACTIVE_JOB_LIMIT - CONTROL_JOBS);
        }
        let charged: usize = hub.jobs.iter().map(Job::charged_bytes).sum();
        assert!(charged <= JOB_BYTES - CONTROL_BYTES);
        assert!(charged + hub.jobs[0].charged_bytes() > JOB_BYTES - CONTROL_BYTES);
        for job in &accepted {
            assert_eq!(
                hub.receipt("owner", job["id"].as_str().unwrap()).unwrap()["outcome"],
                "queued"
            );
        }
        renew_test_pairing_until(&mut hub, 400);
        assert!(hub.jobs.iter().map(Job::charged_bytes).sum::<usize>() <= EXPIRED_HISTORY_BYTES);
        assert!(
            hub.submit("owner", "android", action, Continuations::default())
                .is_ok()
        );
    }

    #[test]
    fn admission_budget_full_queue_preserves_submission_replay_and_lost_result_ack() {
        use crate::submissions::Admission;
        let mut hub = budget_hub();
        let (scope, time) = hub.request_scope().unwrap();
        let key = format!("{scope}.{time}.{}", "a".repeat(64));
        let args = json!({"mode":"android","executable":"/system/bin/true","argv":[],"cwd":"/"})
            .as_object()
            .unwrap()
            .clone();
        let Admission::New(ticket) = hub
            .submissions()
            .unwrap()
            .check(&key, "exec", &args)
            .unwrap()
        else {
            panic!()
        };
        let launch = budget_start(&mut hub).unwrap();
        hub.submissions().unwrap().remember(ticket, &launch);
        let report = budget_started(&mut hub, &launch, "kept", false);
        let write = hub
            .interact(
                "owner",
                launch["run"].as_str().unwrap(),
                ProcessInput::Write {
                    seq: 0,
                    text: "once".into(),
                },
                Continuations::default(),
            )
            .unwrap();
        let write_id = write["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["id"], write_id);
        hub.claim(write_id).unwrap();
        while hub.jobs.iter().filter(|job| job.active()).count() < ACTIVE_JOB_LIMIT - CONTROL_JOBS {
            budget_job(&mut hub).unwrap();
        }
        assert_eq!(budget_start(&mut hub), Err(JOB_CAPACITY_ERROR));
        let charged: usize = hub.jobs.iter().map(Job::charged_bytes).sum();
        // This is the real Submissions API used before Tools dispatches to Hub.
        let Admission::Replay(replay) = hub
            .submissions()
            .unwrap()
            .check(&key, "exec", &args)
            .unwrap()
        else {
            panic!()
        };
        assert_eq!(replay, launch);
        let id = launch["id"].as_str().unwrap();
        for _ in 0..3 {
            hub.finish(id, "completed", Some(report.clone()), Some(0))
                .unwrap();
        }
        let ack = Report::ProcessResult(
            serde_json::from_value(json!({
                "runner_id":id,"uid":10001,"type":"ack","seq":0
            }))
            .unwrap(),
        );
        hub.finish(write_id, "completed", Some(ack.clone()), Some(0))
            .unwrap();
        let settled: usize = hub.jobs.iter().map(Job::charged_bytes).sum();
        assert!(settled < charged);
        for _ in 0..3 {
            hub.finish(write_id, "completed", Some(ack.clone()), Some(0))
                .unwrap();
        }
        assert_eq!(hub.claim(id), Err(StatusCode::CONFLICT));
        assert_eq!(hub.claim(write_id), Err(StatusCode::CONFLICT));
        assert_eq!(
            hub.jobs.iter().map(Job::charged_bytes).sum::<usize>(),
            settled
        );
        assert_eq!(hub.session.as_ref().unwrap().runs.len(), 1);
        assert_eq!(
            hub.receipt("owner", id).unwrap()["process_result"]["text"],
            "kept"
        );
        assert_eq!(
            hub.receipt("owner", write_id).unwrap()["process_result"]["seq"],
            0
        );
    }

    #[test]
    fn admission_budget_output_exit_is_not_drain_and_accepted_drain_restores_admission_once() {
        let mut hub = budget_hub();
        let count = RUN_OUTPUT_BYTES / RUN_OUTPUT_RESERVATION;
        assert_eq!(count, 122);
        assert!(count < RUN_LIMIT);
        let launches: Vec<_> = (0..count)
            .map(|_| budget_start(&mut hub).unwrap())
            .collect();
        for launch in &launches {
            budget_started(&mut hub, launch, "kept", true);
        }
        assert_eq!(budget_start(&mut hub), Err(RUN_CAPACITY_ERROR));
        let first = &launches[0];
        hub.observe_processes(
            0,
            &[ProcessObservation {
                id: first["id"].as_str().unwrap().into(),
                state: ProcessObservationState::Finished,
            }],
        )
        .unwrap();
        assert_eq!(budget_start(&mut hub), Err(RUN_CAPACITY_ERROR));
        let read = hub
            .interact(
                "owner",
                first["run"].as_str().unwrap(),
                ProcessInput::Read {
                    cursor: 4,
                    limit: None,
                },
                Continuations::default(),
            )
            .unwrap();
        let id = read["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["id"], id);
        hub.claim(id).unwrap();
        // Merely issuing the drain does not free unread output.
        assert_eq!(budget_start(&mut hub), Err(RUN_CAPACITY_ERROR));
        let report = Report::ProcessResult(serde_json::from_value(json!({
            "runner_id":first["id"],"uid":10001,"type":"read","text":"", "cursor":4,"next_cursor":4,
            "lost_before":0,"running":false,"output_closed":true,"exit_code":0
        })).unwrap());
        for _ in 0..2 {
            hub.finish(id, "completed", Some(report.clone()), Some(0))
                .unwrap();
        }
        assert!(budget_start(&mut hub).is_ok());
        assert_eq!(budget_start(&mut hub), Err(RUN_CAPACITY_ERROR));
        assert_eq!(
            hub.receipt("owner", first["id"].as_str().unwrap()).unwrap()["process_result"]["text"],
            "kept"
        );
        hub.observe_processes(
            0,
            &[ProcessObservation {
                id: launches[1]["id"].as_str().unwrap().into(),
                state: ProcessObservationState::Retired,
            }],
        )
        .unwrap();
        assert!(budget_start(&mut hub).is_ok());
        assert_eq!(budget_start(&mut hub), Err(RUN_CAPACITY_ERROR));
        hub.observe_process_generation(1).unwrap();
        assert!(hub.session.as_ref().unwrap().runs.is_empty());
        assert!(budget_start(&mut hub).is_ok());
        hub.disconnect();
        hub.connect(
            vec!["android".into()],
            Unadmitted,
            vec!["android".into()],
            0,
        )
        .unwrap();
        assert!(budget_start(&mut hub).is_ok());
    }

    #[test]
    fn idle_output_reclamation_requires_pressure_grace_and_confirmed_drain() {
        let mut hub = budget_hub();
        let count = RUN_OUTPUT_BYTES / RUN_OUTPUT_RESERVATION;
        let runs: Vec<_> = (0..count - 1)
            .map(|_| budget_start(&mut hub).unwrap())
            .collect();
        for (i, launch) in runs.iter().enumerate() {
            budget_started(&mut hub, launch, "kept", i != 0);
        }
        assert!(hub.poll()["request"].is_null());
        let grace = BOOT_SECONDS.get().unwrap() + IDLE_OUTPUT_GRACE.as_secs();
        renew_test_pairing_until(&mut hub, grace);
        assert!(hub.poll()["request"].is_null());
        let last = budget_start(&mut hub).unwrap();
        budget_started(&mut hub, &last, "last", true);
        // The first run is still live. Pick the oldest eligible run.
        let token = runs[1]["run"].as_str().unwrap();
        for (start, text) in [(4, "more"), (8, "")] {
            let request = hub.poll()["request"].clone();
            let id = request["id"].as_str().unwrap();
            let Some(ProcessAction::Io(io)) = &hub.jobs.back().unwrap().action.process else {
                panic!("expected maintenance read")
            };
            assert_eq!(io.runner_id, runs[1]["id"].as_str().unwrap());
            assert!(matches!(&io.input, ProcessInput::Read { cursor, .. } if *cursor == start));
            hub.claim(id).unwrap();
            assert!(hub.poll()["request"].is_null());
            assert_eq!(budget_start(&mut hub), Err(RUN_CAPACITY_ERROR));
            let report = Report::ProcessResult(
                serde_json::from_value(json!({
                    "runner_id":runs[1]["id"], "uid":10001, "type":"read", "text":text,
                    "cursor":start, "next_cursor":start + text.len() as u64, "lost_before":0,
                    "running":false, "output_closed":true, "exit_code":0
                }))
                .unwrap(),
            );
            hub.finish(id, "completed", Some(report), Some(0)).unwrap();
        }
        assert!(hub.poll()["request"].is_null());
        assert_eq!(
            hub.interact(
                "owner",
                token,
                ProcessInput::Read {
                    cursor: 4,
                    limit: None
                },
                Continuations::default()
            ),
            Err(OUTPUT_EXPIRED)
        );
        assert!(budget_start(&mut hub).is_ok());
        assert_eq!(budget_start(&mut hub), Err(RUN_CAPACITY_ERROR));
    }

    #[tokio::test]
    async fn reclaim_deadline_is_owner_scoped_and_defers_full_retained_capacity() {
        let mut hub = budget_hub();
        let owner = hub.session.as_ref().unwrap().id.clone();
        let waiter = hub.subscribe_phone_wake(&owner).unwrap();
        let count = RUN_OUTPUT_BYTES / RUN_OUTPUT_RESERVATION;
        let live = budget_start(&mut hub).unwrap();
        budget_started(&mut hub, &live, "live", false);
        let runs: Vec<_> = (0..count - 2)
            .map(|_| budget_start(&mut hub).unwrap()).collect();
        for run in &runs { budget_started(&mut hub, run, "kept", true); }
        assert!(hub.poll()["request"].is_null());
        assert_eq!(hub.next_reclaim_wake(&owner, &waiter).unwrap(), None);
        let last = budget_start(&mut hub).unwrap();
        budget_started(&mut hub, &last, "last", true);
        assert!(hub.poll()["request"].is_null());
        let grace = BOOT_SECONDS.get().unwrap() + IDLE_OUTPUT_GRACE.as_secs();
        assert_eq!(hub.next_reclaim_wake(&owner, &waiter).unwrap(), Some(IDLE_OUTPUT_GRACE));
        let busy = budget_job(&mut hub).unwrap();
        assert_eq!(hub.next_reclaim_wake(&owner, &waiter).unwrap(), None);
        hub.cancel("owner", busy["id"].as_str().unwrap(), None).unwrap();
        renew_test_pairing_until(&mut hub, grace - 1);
        assert_eq!(hub.next_reclaim_wake(&owner, &waiter).unwrap(), Some(Duration::from_secs(1)));
        assert_eq!(hub.phone_wait_budget(&owner, &waiter).unwrap(), Duration::from_secs(1));
        // Real admitted, settled recovery receipts fill ordinary and then
        // reserved read/stop capacity, without editing a production quota.
        while hub.jobs.len() < JOB_LIMIT - CONTROL_JOBS {
            let j = budget_job(&mut hub).unwrap();
            hub.cancel("owner", j["id"].as_str().unwrap(), None).unwrap();
        }
        while hub.jobs.len() < JOB_LIMIT {
            let j = hub.interact("owner", live["run"].as_str().unwrap(),
                ProcessInput::Read { cursor: 0, limit: None },
                Continuations::default()).unwrap();
            hub.cancel("owner", j["id"].as_str().unwrap(), None).unwrap();
        }
        let retained = hub.jobs.back().unwrap().id.clone();
        renew_test_pairing_until(&mut hub, grace);
        assert_eq!(hub.next_reclaim_wake(&owner, &waiter).unwrap(), Some(Duration::ZERO));
        // Actual same-owner native wait advertises reclaim_due without
        // authenticating, enqueuing a maintenance job or altering receipts.
        let revision = hub.phone_wake_revision_for_waiter(&owner, &waiter).unwrap();
        drop(waiter);
        let shared = std::sync::Arc::new(std::sync::Mutex::new(hub));
        let notice = crate::phone_wait(shared.clone(), json!({"session":owner,"revision":revision})).await.unwrap().0;
        assert_eq!(notice["reclaim_due"], true);
        assert_eq!(notice["revision"], revision);
        assert!(notice.get("idle_wait_ms").is_none());
        let mut hub = std::sync::Arc::try_unwrap(shared).ok().unwrap().into_inner().unwrap();
        assert!(hub.session.as_ref().unwrap().reclaim_block.is_none());
        assert_eq!(hub.jobs.len(), JOB_LIMIT);
        let waiter = hub.subscribe_phone_wake(&owner).unwrap();
        assert!(hub.poll()["request"].is_null());
        let block = hub.session.as_ref().unwrap().reclaim_block.as_ref().unwrap();
        assert_eq!(block.error, JOB_CAPACITY_ERROR);
        assert_eq!(block.key.id, runs[0]["id"].as_str().unwrap());
        assert_eq!(hub.jobs.len(), JOB_LIMIT);
        assert_eq!(hub.receipt("owner", &retained).unwrap()["outcome"], "cancelled");
        let revision = hub.phone_wake_revision_for_waiter(&owner, &waiter).unwrap();
        assert_eq!(hub.next_reclaim_wake(&owner, &waiter).unwrap(), Some(Duration::from_secs(299)));
        for _ in 0..3 {
            assert!(hub.poll()["request"].is_null());
            assert_eq!(hub.phone_wake_revision_for_waiter(&owner, &waiter).unwrap(), revision);
            assert_eq!(hub.jobs.len(), JOB_LIMIT);
        }
        renew_test_pairing_until(&mut hub, grace + 299);
        assert!(hub.phone_wake_revision_for_waiter(&owner, &waiter).unwrap() != revision);
        assert!(hub.jobs.len() <= 128);
        assert_eq!(hub.next_reclaim_wake(&owner, &waiter).unwrap(), Some(Duration::ZERO));
        // The fixture advances absolute BOOTTIME; deadlines are anchored
        // to this original pairing's start (BOOT_SECONDS initial 100).
        let accepted_at = hub.pairing_elapsed().unwrap();
        assert_eq!(BOOT_SECONDS.get().unwrap(), grace + 299);
        assert_eq!(accepted_at, Duration::from_secs(grace + 299 - 100));
        let accepted = hub.poll()["request"].clone();
        assert!(accepted["id"].is_string());
        assert!(hub.session.as_ref().unwrap().reclaim_block.is_none());
        let original = hub.session.as_ref().unwrap().runs.iter()
            .find(|r| r.id == runs[0]["id"].as_str().unwrap()).unwrap();
        assert!(original.expired_output);
        assert_eq!(original.reclaim_after, Some(accepted_at + Duration::from_secs(30)));
        hub.disconnect();
        hub.connect(vec!["android".into()], Unadmitted, vec!["android".into()], 0).unwrap();
        let successor = hub.session.as_ref().unwrap().id.clone();
        assert_eq!(hub.next_reclaim_wake(&successor, &waiter), Err(StatusCode::UNAUTHORIZED));
        assert!(hub.session.as_ref().unwrap().reclaim_block.is_none());
    }

    #[test]
    fn idle_output_reclamation_protects_pending_io_and_recent_reads() {
        let mut hub = budget_hub();
        let count = RUN_OUTPUT_BYTES / RUN_OUTPUT_RESERVATION;
        let runs: Vec<_> = (0..count)
            .map(|_| budget_start(&mut hub).unwrap())
            .collect();
        for (i, launch) in runs.iter().enumerate() {
            budget_started(&mut hub, launch, "kept", i == 0);
        }
        assert!(hub.poll()["request"].is_null());
        let grace = BOOT_SECONDS.get().unwrap() + IDLE_OUTPUT_GRACE.as_secs();
        renew_test_pairing_until(&mut hub, grace - 1);
        assert!(hub.poll()["request"].is_null());
        renew_test_pairing_until(&mut hub, grace);
        let read = hub
            .interact(
                "owner",
                runs[0]["run"].as_str().unwrap(),
                ProcessInput::Read {
                    cursor: 0,
                    limit: None,
                },
                Continuations::default(),
            )
            .unwrap();
        let id = read["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["id"], id);
        hub.claim(id).unwrap();
        assert!(hub.poll()["request"].is_null());
        let report = Report::ProcessResult(
            serde_json::from_value(json!({
                "runner_id":runs[0]["id"], "uid":10001, "type":"read", "text":"kept",
                "cursor":0, "next_cursor":4, "lost_before":0, "running":false,
                "output_closed":true, "exit_code":0
            }))
            .unwrap(),
        );
        hub.finish(id, "completed", Some(report), Some(0)).unwrap();
        assert!(hub.poll()["request"].is_null());
        assert_eq!(budget_start(&mut hub), Err(RUN_CAPACITY_ERROR));
    }

    #[test]
    fn admission_budget_drained_handles_recycle_only_under_pressure() {
        use crate::submissions::Admission;
        let mut hub = budget_hub();
        let (scope, time) = hub.request_scope().unwrap();
        let key = format!("{scope}.{time}.{}", "b".repeat(64));
        let args = json!({"mode":"android","executable":"/system/bin/true","argv":[],"cwd":"/"})
            .as_object()
            .unwrap()
            .clone();
        let Admission::New(ticket) = hub
            .submissions()
            .unwrap()
            .check(&key, "exec", &args)
            .unwrap()
        else {
            panic!()
        };
        let first = budget_start(&mut hub).unwrap();
        hub.submissions().unwrap().remember(ticket, &first);
        let report = budget_started(&mut hub, &first, "", true);
        let first_id = first["id"].as_str().unwrap();
        let receipt = hub.receipt("owner", first_id).unwrap();
        for _ in 1..RUN_LIMIT {
            let run = budget_start(&mut hub).unwrap();
            budget_started(&mut hub, &run, "", true);
        }
        // Retain recent terminal read/stop recovery until a new start needs room.
        assert!(
            hub.session
                .as_ref()
                .unwrap()
                .runs
                .iter()
                .any(|r| r.id == first_id)
        );
        for _ in 0..32 {
            let run = budget_start(&mut hub).unwrap();
            budget_started(&mut hub, &run, "", true);
            assert_eq!(hub.session.as_ref().unwrap().runs.len(), RUN_LIMIT);
        }
        assert_eq!(
            hub.interact(
                "owner",
                first["run"].as_str().unwrap(),
                ProcessInput::Read {
                    cursor: 0,
                    limit: None
                },
                Continuations::default()
            ),
            Err("Unknown run")
        );
        assert_eq!(
            hub.interact(
                "owner",
                first["run"].as_str().unwrap(),
                ProcessInput::Stop,
                Continuations::default()
            ),
            Err("Unknown run")
        );
        // The retained request receipt/proof and exact submission replay survive.
        assert_eq!(hub.receipt("owner", first_id).unwrap(), receipt);
        assert_eq!(
            hub.receipt_with_proof(first_id, first["receipt_proof"].as_str().unwrap())
                .unwrap(),
            receipt
        );
        assert_eq!(
            hub.receipt_with_proof(first_id, &"0".repeat(64)),
            Err("Unknown request")
        );
        let Admission::Replay(replay) = hub
            .submissions()
            .unwrap()
            .check(&key, "exec", &args)
            .unwrap()
        else {
            panic!()
        };
        assert_eq!(replay, first);
        let ids: Vec<_> = hub
            .session
            .as_ref()
            .unwrap()
            .runs
            .iter()
            .map(|r| r.id.clone())
            .collect();
        for _ in 0..2 {
            hub.finish(first_id, "completed", Some(report.clone()), Some(0))
                .unwrap();
            hub.observe_processes(
                0,
                &[ProcessObservation {
                    id: first_id.into(),
                    state: ProcessObservationState::Finished,
                }],
            )
            .unwrap();
        }
        assert_eq!(
            ids,
            hub.session
                .as_ref()
                .unwrap()
                .runs
                .iter()
                .map(|r| r.id.clone())
                .collect::<Vec<_>>()
        );
    }

    #[test]
    fn admission_budget_drained_recycling_protects_active_io_and_oldest_order() {
        for stage in ["queued", "awaiting_approval", "claimed"] {
            let mut hub = budget_hub();
            let runs: Vec<_> = (0..RUN_LIMIT)
                .map(|_| {
                    let run = budget_start(&mut hub).unwrap();
                    budget_started(&mut hub, &run, "", true);
                    run
                })
                .collect();
            let pending = hub
                .interact(
                    "owner",
                    runs[0]["run"].as_str().unwrap(),
                    ProcessInput::Read {
                        cursor: 0,
                        limit: None,
                    },
                    Continuations::default(),
                )
                .unwrap();
            // Queued is the normal locally-served terminal path. Also protect
            // a retained dispatch at either later active stage defensively.
            hub.jobs
                .iter_mut()
                .find(|j| j.id == pending["id"].as_str().unwrap())
                .unwrap()
                .stage = stage.into();
            let replacement = budget_start(&mut hub).unwrap();
            let retained = &hub.session.as_ref().unwrap().runs;
            assert_eq!(retained.len(), RUN_LIMIT);
            assert!(
                retained
                    .iter()
                    .any(|r| r.id == runs[0]["id"].as_str().unwrap())
            );
            assert!(
                !retained
                    .iter()
                    .any(|r| r.id == runs[1]["id"].as_str().unwrap())
            );
            assert!(
                retained
                    .iter()
                    .any(|r| r.id == replacement["id"].as_str().unwrap())
            );
            assert_eq!(
                hub.receipt("owner", pending["id"].as_str().unwrap())
                    .unwrap()["outcome"],
                stage
            );
        }
    }

    #[test]
    fn admission_budget_drained_recycling_waits_for_pending_io_to_settle() {
        let mut hub = budget_hub();
        let runs: Vec<_> = (0..RUN_LIMIT)
            .map(|_| {
                let run = budget_start(&mut hub).unwrap();
                budget_started(&mut hub, &run, "", true);
                run
            })
            .collect();
        let pending: Vec<_> = runs
            .iter()
            .map(|run| {
                hub.interact(
                    "owner",
                    run["run"].as_str().unwrap(),
                    ProcessInput::Read {
                        cursor: 0,
                        limit: None,
                    },
                    Continuations::default(),
                )
                .unwrap()
            })
            .collect();
        assert_eq!(budget_start(&mut hub), Err(RUN_CAPACITY_ERROR));
        assert_eq!(hub.session.as_ref().unwrap().runs.len(), RUN_LIMIT);
        // Existing local terminal handling completes these without phone work.
        assert!(hub.poll()["request"].is_null());
        for io in pending {
            assert_eq!(
                hub.receipt("owner", io["id"].as_str().unwrap()).unwrap()["outcome"],
                "completed"
            );
        }
        assert!(budget_start(&mut hub).is_ok());
        assert!(
            !hub.session
                .as_ref()
                .unwrap()
                .runs
                .iter()
                .any(|r| r.id == runs[0]["id"].as_str().unwrap())
        );
    }

    #[test]
    fn admission_budget_drained_recycling_preserves_last_output_slot() {
        let mut hub = budget_hub();
        let undrained = RUN_OUTPUT_BYTES / RUN_OUTPUT_RESERVATION - 1;
        for _ in 0..RUN_LIMIT - undrained {
            let run = budget_start(&mut hub).unwrap();
            budget_started(&mut hub, &run, "", true);
        }
        for _ in 0..undrained {
            let run = budget_start(&mut hub).unwrap();
            budget_started(&mut hub, &run, "unread", true);
        }
        assert!(budget_start(&mut hub).is_ok());
        let runs = &hub.session.as_ref().unwrap().runs;
        assert_eq!(runs.len(), RUN_LIMIT);
        assert_eq!(
            runs.iter().filter(|r| r.drained.is_none()).count(),
            undrained + 1
        );
        let ids: Vec<_> = runs.iter().map(|r| r.id.clone()).collect();
        assert_eq!(budget_start(&mut hub), Err(RUN_CAPACITY_ERROR));
        assert_eq!(
            ids,
            hub.session
                .as_ref()
                .unwrap()
                .runs
                .iter()
                .map(|r| r.id.clone())
                .collect::<Vec<_>>()
        );
    }

    #[test]
    fn admission_budget_drained_recycling_does_not_mutate_rejected_admissions() {
        let mut hub = budget_hub();
        // 134 drained records + 122 exited but unread outputs fill both limits.
        for _ in 0..RUN_LIMIT - RUN_OUTPUT_BYTES / RUN_OUTPUT_RESERVATION {
            let run = budget_start(&mut hub).unwrap();
            budget_started(&mut hub, &run, "", true);
        }
        for _ in 0..RUN_OUTPUT_BYTES / RUN_OUTPUT_RESERVATION {
            let run = budget_start(&mut hub).unwrap();
            budget_started(&mut hub, &run, "unread", true);
        }
        let ids: Vec<_> = hub
            .session
            .as_ref()
            .unwrap()
            .runs
            .iter()
            .map(|r| r.id.clone())
            .collect();
        assert_eq!(budget_start(&mut hub), Err(RUN_CAPACITY_ERROR));
        assert_eq!(
            ids,
            hub.session
                .as_ref()
                .unwrap()
                .runs
                .iter()
                .map(|r| r.id.clone())
                .collect::<Vec<_>>()
        );
        // Job-capacity failure must also leave eligible terminal records intact.
        while hub.jobs.iter().filter(|j| j.active()).count() < ACTIVE_JOB_LIMIT - CONTROL_JOBS {
            budget_job(&mut hub).unwrap();
        }
        assert_eq!(budget_start(&mut hub), Err(JOB_CAPACITY_ERROR));
        assert_eq!(
            ids,
            hub.session
                .as_ref()
                .unwrap()
                .runs
                .iter()
                .map(|r| r.id.clone())
                .collect::<Vec<_>>()
        );
    }

    #[test]
    fn admission_budget_cancelled_and_failed_startups_release_only_their_reservations() {
        let mut hub = budget_hub();
        let launches: Vec<_> = (0..RUN_OUTPUT_BYTES / RUN_OUTPUT_RESERVATION)
            .map(|_| budget_start(&mut hub).unwrap())
            .collect();
        assert_eq!(budget_start(&mut hub), Err(RUN_CAPACITY_ERROR));
        let cancelled = hub
            .interact(
                "owner",
                launches[0]["run"].as_str().unwrap(),
                ProcessInput::Stop,
                Continuations::default(),
            )
            .unwrap();
        assert_eq!(cancelled["outcome"], "cancelled");
        assert!(budget_start(&mut hub).is_ok());
        assert_eq!(budget_start(&mut hub), Err(RUN_CAPACITY_ERROR));
        let failed = launches[1]["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["id"], failed);
        hub.claim(failed).unwrap();
        for _ in 0..2 {
            hub.finish_report(
                failed,
                "unavailable",
                None,
                Some(0),
                Some(ProcessStartFailure::ResourceCapacity),
                None,
            )
            .unwrap();
        }
        assert!(budget_start(&mut hub).is_ok());
        assert_eq!(budget_start(&mut hub), Err(RUN_CAPACITY_ERROR));
        assert_eq!(
            hub.receipt("owner", failed).unwrap()["process_start_failure"],
            "resource_capacity"
        );
    }

    #[test]
    fn admission_budget_settled_receipts_have_a_separate_bound_and_are_not_evicted_early() {
        let mut hub = budget_hub();
        let run = budget_start(&mut hub).unwrap();
        budget_started(&mut hub, &run, "", false);
        let mut first = None;
        while hub.jobs.len() < JOB_LIMIT - CONTROL_JOBS {
            let job = budget_job(&mut hub).unwrap();
            hub.cancel("owner", job["id"].as_str().unwrap(), None)
                .unwrap();
            first.get_or_insert(job);
        }
        assert!(hub.jobs.iter().all(|job| !job.active()));
        assert_eq!(budget_job(&mut hub), Err(JOB_CAPACITY_ERROR));
        assert!(hub.jobs.iter().map(Job::charged_bytes).sum::<usize>() < JOB_BYTES - CONTROL_BYTES);
        let first = first.unwrap();
        assert_eq!(
            hub.receipt("owner", first["id"].as_str().unwrap()).unwrap()["outcome"],
            "cancelled"
        );
        let read = hub
            .interact(
                "owner",
                run["run"].as_str().unwrap(),
                ProcessInput::Read {
                    cursor: 0,
                    limit: None,
                },
                Continuations::default(),
            )
            .unwrap();
        assert_eq!(read["outcome"], "queued");
        renew_test_pairing_until(&mut hub, 399);
        assert_eq!(budget_job(&mut hub), Err(JOB_CAPACITY_ERROR));
        assert!(hub.receipt("owner", first["id"].as_str().unwrap()).is_ok());
        renew_test_pairing_until(&mut hub, 400);
        assert!(hub.jobs.len() <= 128);
        assert!(budget_job(&mut hub).is_ok());
    }
}
