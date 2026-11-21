use crate::{
    files::FileRequest,
    mcp_provider::ProviderRequest,
    process::{ProcessAction, ProcessFrame, ProcessInput, ProcessIo},
    report::Report,
    submissions::Submissions,
};
use axum::http::StatusCode;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{collections::VecDeque, time::Duration};
use subtle::ConstantTimeEq;

pub type Reply = Result<Value, StatusCode>;
const LEASE: Duration = Duration::from_secs(45);
const REQUEST_LIFE: Duration = Duration::from_secs(120);
const CONTINUATION_LIFE: Duration = Duration::from_secs(300);
const DIRECTORY_LIMIT: usize = 128;
const RUN_LIMIT: usize = 16;

#[derive(Default)]
pub struct Continuations {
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
                        | "mcp_provider"
                )
        }
        _ => false,
    }
}

pub(crate) fn cross_app_action(action: &str) -> bool {
    matches!(
        action,
        "snapshot"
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

fn visible_ui_action(action: &str) -> bool {
    cross_app_action(action)
        || action.starts_with("browser_")
        || action.starts_with("cdp_")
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
}
impl Action {
    fn valid(&self, target: &str) -> bool {
        if !allowed_action(target, &self.action) {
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
        let fills = matches!(self.action.as_str(), "set_text" | "browser_fill");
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
            "browser_open" | "cdp_open" => {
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
            "browser_scroll" => {
                self.url.is_none() && matches!(self.direction.as_deref(), Some("up" | "down"))
            }
            _ => self.url.is_none() && self.direction.is_none(),
        }
    }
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
}

struct Session {
    id: String,
    targets: Vec<String>,
    app_control: Option<AppControl>,
    seen: Duration,
    directories: VecDeque<Directory>,
    process_modes: Vec<String>,
    process_generation: u64,
    runs: Vec<Run>,
    submissions: Submissions,
}

pub struct Directory {
    token: String,
    pub target: String,
    pub path: String,
    pub uid: u32,
}

struct Run {
    token: String,
    id: String,
    target: String,
    uid: Option<u32>,
    exited: bool,
}

struct Job {
    id: String,
    owner: String,
    target: String,
    action: Action,
    stage: String,
    ui_revoked: bool,
    deadline: Duration,
    report: Option<Report>,
    proof_expires_at: Option<Duration>,
    receipt_proof: Option<String>,
    cancel_proof: Option<String>,
    reference_proof: Option<String>,
    expected_uid: Option<u32>,
    directory_token: Option<String>,
    process_generation: Option<u64>,
}
impl Job {
    fn active(&self) -> bool {
        matches!(
            self.stage.as_str(),
            "queued" | "awaiting_approval" | "claimed"
        )
    }
    fn status(&self) -> Value {
        json!({"id":self.id,"outcome":self.stage})
    }
    fn receipt(&self) -> Value {
        let mut result = self.status();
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
        for job in &mut self.jobs {
            if job.proof_expires_at.is_some_and(|expiry| now >= expiry) {
                job.proof_expires_at = None;
                job.receipt_proof = None;
                job.cancel_proof = None;
                job.reference_proof = None;
            }
            if job.active() && now >= job.deadline {
                job.directory_token = None;
                job.stage = if job.stage == "claimed" {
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
            session.runs.retain(|run| {
                run.uid.is_some() || self.jobs.iter().any(|job| job.id == run.id && job.active())
            });
        }
    }
    pub fn connected(&self) -> bool {
        self.session.is_some()
    }
    pub fn targets(&self) -> &[String] {
        self.session.as_ref().map_or(&[], |s| s.targets.as_slice())
    }
    pub fn permits(&self, target: &str) -> bool {
        self.targets().iter().any(|t| t == target)
    }
    pub fn app_control(&self) -> bool {
        self.session
            .as_ref()
            .and_then(|session| session.app_control.as_ref())
            .is_some_and(|control| control.enabled)
    }
    pub fn process_modes(&self) -> &[String] {
        self.session
            .as_ref()
            .map_or(&[], |s| s.process_modes.as_slice())
    }

    /// Permanently withdraw App control from this pairing.
    pub fn revoke_app_control(&mut self) -> Reply {
        let session = self.session.as_mut().ok_or(StatusCode::UNAUTHORIZED)?;
        if session.app_control.take().is_some() {
            self.retire_visible_jobs();
        }
        Ok(json!({"app_control":false}))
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
        } else if expected_epoch == 0 || control.epoch - 1 != expected_epoch {
            return Err(StatusCode::CONFLICT);
        }
        let epoch = control.epoch;
        if changed && !enabled {
            self.retire_visible_jobs();
        }
        Ok(json!({"app_control":enabled,"app_control_epoch":epoch}))
    }

    fn retire_visible_jobs(&mut self) {
        self.last_snapshot = None;
        for job in &mut self.jobs {
            job.reference_proof = None;
            if !visible_ui_action(&job.action.action) {
                continue;
            }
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
        .map(|enabled| AppControl { epoch: 1, enabled });
        if app_control.is_some() && !targets.iter().any(|target| target == "android") {
            return Err(StatusCode::BAD_REQUEST);
        }
        if self.connected() {
            return Err(StatusCode::CONFLICT);
        }
        let id = random_id();
        let mut response = json!({"session":id,"workspace_unknown":true,"root_shell":true});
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
            id: id.clone(),
            targets,
            app_control,
            seen,
            directories: VecDeque::new(),
            process_modes,
            process_generation,
            runs: Vec::new(),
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
        session.targets = merged_targets;
        for mode in process_modes {
            if !session.process_modes.contains(&mode) {
                session.process_modes.push(mode);
            }
        }
        let mut response = json!({"session":session.id,"targets":session.targets});
        if !session.process_modes.is_empty() {
            response["process_modes"] = json!(session.process_modes);
        }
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

    pub fn observe_process_generation(&mut self, generation: u64) -> Result<(), StatusCode> {
        let session = self.session.as_mut().ok_or(StatusCode::UNAUTHORIZED)?;
        if generation < session.process_generation {
            return Err(StatusCode::CONFLICT);
        }
        if generation > session.process_generation {
            session.process_generation = generation;
            session.runs.clear();
            for job in &mut self.jobs {
                if job.active() && job.process_generation.is_some_and(|old| old < generation) {
                    job.stage = if job.stage == "claimed" {
                        "unknown"
                    } else {
                        "cancelled"
                    }
                    .into();
                }
            }
        }
        Ok(())
    }
    pub fn disconnect(&mut self) {
        self.session = None;
        self.lease_expired_session = None;
        self.last_snapshot = None;
        for j in &mut self.jobs {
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

    pub fn submit_provider(
        &mut self,
        owner: &str,
        request: ProviderRequest,
        continuations: Continuations,
    ) -> Result<Value, &'static str> {
        self.submit(
            owner,
            "android",
            Action {
                action: "mcp_provider".into(),
                url: None,
                direction: None,
                text: None,
                reference: None,
                command: None,
                file: None,
                process: None,
                provider_request: Some(request),
            },
            continuations,
        )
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
            direction: None,
            text: None,
            reference: None,
            command: None,
            file: Some(file),
            process: None,
            provider_request: None,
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
            direction: None,
            text: None,
            reference: None,
            command: None,
            file: None,
            process: Some(process),
            provider_request: None,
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
                    Ok(job.status())
                }
                ProcessInput::Stop => Err("Process startup is claimed; retry stop after startup"),
                _ => Err("Process startup has not been verified"),
            };
        };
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
                "browser_links" | "browser_snapshot" | "snapshot"
            )
        {
            return Err("Reference continuation is only available for a snapshot");
        }
        if continuations.reference.is_some() && action.reference.is_none() {
            return Err("Reference proof requires an action using a reference");
        }
        if !self.connected() {
            return Err("Phone session is disconnected");
        }
        if !self.permits(target) {
            return Err("Target is not enabled for this phone session");
        }
        if action.process.is_some() && !self.process_modes().iter().any(|mode| mode == target) {
            return Err("Processes are unavailable for this mode");
        }
        let app_control_suspended = self
            .session
            .as_ref()
            .and_then(|session| session.app_control.as_ref())
            .is_some_and(|control| !control.enabled);
        if (cross_app_action(&action.action) && !self.app_control())
            || (app_control_suspended && visible_ui_action(&action.action))
        {
            return Err("Action is unavailable in the current control mode");
        }
        if self.jobs.iter().any(Job::active) {
            return Err("Phone has an active request");
        }
        let now = self
            .pairing_elapsed()
            .ok_or("Phone session clock is unavailable")?;
        let deadline = now
            .checked_add(REQUEST_LIFE)
            .ok_or("Phone session clock is unavailable")?;
        if let Some(reference) = action.reference.as_deref() {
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
        let proof_expires_at =
            if continuations.receipt || continuations.cancel || continuations.issue_reference {
                Some(
                    now.checked_add(CONTINUATION_LIFE)
                        .ok_or("Continuation proof clock is unavailable")?,
                )
            } else {
                None
            };
        let run_token = if matches!(&action.process, Some(ProcessAction::Start(_))) {
            let runs = &mut self.session.as_mut().unwrap().runs;
            if runs.len() >= RUN_LIMIT {
                let expired = runs
                    .iter()
                    .position(|run| run.exited)
                    .ok_or("Phone process limit reached")?;
                runs.remove(expired);
            }
            Some(random_hex::<32>())
        } else {
            None
        };
        if self.jobs.len() >= 128 {
            self.jobs.pop_front();
        }
        let directory_token =
            matches!(&action.file, Some(FileRequest::Cd { .. })).then(random_hex::<32>);
        let process_generation = action
            .process
            .is_some()
            .then(|| self.session.as_ref().unwrap().process_generation);
        let job = Job {
            id: random_id(),
            owner: owner.into(),
            target: target.into(),
            action,
            stage: "queued".into(),
            ui_revoked: false,
            deadline,
            report: None,
            proof_expires_at,
            receipt_proof: continuations.receipt.then(random_hex::<32>),
            cancel_proof: continuations.cancel.then(random_hex::<32>),
            reference_proof: continuations.issue_reference.then(random_hex::<32>),
            expected_uid,
            directory_token,
            process_generation,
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
            self.session.as_mut().unwrap().runs.push(Run {
                token,
                id: job.id.clone(),
                target: target.into(),
                uid: None,
                exited: false,
            });
        }
        self.jobs.push_back(job);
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
        if j.active() {
            j.stage = "cancelled".into();
            j.directory_token = None;
        }
        Ok(if proof.is_some() {
            j.status()
        } else {
            j.receipt()
        })
    }
    pub fn poll(&mut self) -> Value {
        let Some(j) = self
            .jobs
            .iter_mut()
            .find(|j| j.stage == "queued" || j.stage == "awaiting_approval")
        else {
            return json!({"request":null});
        };
        j.stage = "awaiting_approval".into();
        let mut request = serde_json::to_value(&j.action).unwrap();
        request["id"] = json!(j.id);
        request["target"] = json!(j.target);
        if let Some(uid) = j.expected_uid {
            request["expected_uid"] = json!(uid);
        }
        if let Some(generation) = j.process_generation {
            request["process_generation"] = json!(generation);
        }
        json!({"request":request})
    }
    pub fn claim(&mut self, id: &str) -> Reply {
        let now = self
            .pairing_elapsed()
            .ok_or(StatusCode::SERVICE_UNAVAILABLE)?;
        let j = self
            .jobs
            .iter_mut()
            .find(|j| j.id == id && j.stage == "awaiting_approval")
            .ok_or(StatusCode::CONFLICT)?;
        let remaining_ms = j.deadline.saturating_sub(now).as_millis() as u64;
        if remaining_ms == 0 {
            j.stage = "expired".into();
            j.directory_token = None;
            return Err(StatusCode::CONFLICT);
        }
        j.stage = "claimed".into();
        if j.action.action.starts_with("browser_")
            || cross_app_action(&j.action.action)
            || matches!(
                j.action.action.as_str(),
                "cdp_open" | "cdp_back" | "cdp_forward" | "cdp_reload"
            )
        {
            self.last_snapshot = None;
        }
        Ok(json!({"ok":true,"remaining_ms":remaining_ms}))
    }
    pub fn finish(
        &mut self,
        id: &str,
        outcome: &str,
        report: Option<Report>,
        process_generation: Option<u64>,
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
            ) || cross_app_action(&j.action.action)))
        {
            return Err(StatusCode::BAD_REQUEST);
        }
        let valid_report = if let Some(file) = &j.action.file {
            Report::valid_file(report.as_ref(), file, &j.target, outcome)
        } else if let Some(process) = &j.action.process {
            match (outcome, &report, process) {
                ("completed", Some(Report::ProcessResult(result)), ProcessAction::Start(start)) => {
                    result.valid(&j.target, &j.id, start.limit, None)
                }
                ("completed", Some(Report::ProcessResult(result)), ProcessAction::Io(io)) => {
                    result.valid(&j.target, &io.runner_id, 0, Some(&io.input))
                }
                ("completed", _, _) => false,
                (_, None, _) => true,
                _ => false,
            }
        } else if let Some(request) = &j.action.provider_request {
            match (outcome, &report) {
                ("completed", Some(Report::McpResult(result))) => result.valid(request),
                ("completed", _) => false,
                (_, None) => true,
                _ => false,
            }
        } else {
            Report::valid(report.as_ref(), &j.action.action, &j.target, outcome)
        };
        if !valid_report {
            return Err(StatusCode::BAD_REQUEST);
        }
        if j.stage == outcome && j.report == report {
            if outcome == "unknown" {
                if let (Some(session), Some(ProcessAction::Io(io))) =
                    (&mut self.session, &j.action.process)
                {
                    session.runs.retain(|run| run.id != io.runner_id);
                }
            }
            return Ok(json!({"ok":true}));
        }
        if j.stage != "claimed"
            && !(j.stage == "awaiting_approval"
                && matches!(outcome, "denied" | "cancelled" | "failed" | "unavailable"))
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
                            run.exited = output.exited();
                        }
                    }
                }
                (Some(ProcessAction::Start(_)), _) => session.runs.retain(|run| run.id != j.id),
                (Some(ProcessAction::Io(io)), Some(Report::ProcessResult(result))) => {
                    match &result.frame {
                        ProcessFrame::Stopped { .. } => {
                            session.runs.retain(|run| run.id != io.runner_id)
                        }
                        ProcessFrame::Read(output) if output.exited() => {
                            if let Some(run) =
                                session.runs.iter_mut().find(|run| run.id == io.runner_id)
                            {
                                run.exited = true;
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
        j.stage = outcome.into();
        if report.as_ref().is_some_and(Report::is_snapshot) {
            self.last_snapshot = Some(j.id.clone());
        }
        j.report = report;
        Ok(json!({"ok":true}))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use AppControlAdmission::{Enabled, Unadmitted};
    use std::cell::Cell;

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
}
