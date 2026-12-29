//! Held Control adapter contract for the separately owned Centeral one-off
//! file sender. This file is not connected to the live Exchange tool until
//! the original broker/status/cancellation lifecycle is qualified.
use crate::artifact_egress::LinkedTransferSource;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::process::Stdio;
use tokio::{
    io::{AsyncBufReadExt, AsyncReadExt, BufReader},
    process::Command,
    time::{Duration, timeout},
};

type Result<T> = std::result::Result<T, &'static str>;
const ACCOUNT_HELPER: &str = "/usr/bin/centeral-account";
const MAX_RECEIPT: usize = 128 * 1024;
fn public_id(id: &str) -> bool {
    id.len() == 64
        && id
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
#[serde(deny_unknown_fields)]
pub(crate) struct OwnerDevice {
    pub owner: String,
    pub account: String,
    pub device: String,
}
impl OwnerDevice {
    pub(crate) fn validate(&self) -> Result<()> {
        if [&self.owner, &self.account, &self.device]
            .into_iter()
            .all(|id| public_id(id))
        {
            Ok(())
        } else {
            Err("Invalid selected linked-device owner")
        }
    }
}
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
#[serde(deny_unknown_fields)]
pub(crate) struct FileReview {
    pub owner: String,
    pub account: String,
    pub device: String,
    pub review: String,
}
impl FileReview {
    pub fn validate(&self, selected: &OwnerDevice) -> Result<()> {
        selected.validate()?;
        if self.owner != selected.owner
            || self.account != selected.account
            || self.device != selected.device
            || !public_id(&self.review)
        {
            return Err("Linked device changed. Review again.");
        }
        Ok(())
    }
}
/// A review allocates the original ID before any send call. The caller can
/// recover this exact ID even if the later send response is lost; the ID
/// conveys no authority and can be reserved only once.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct ReviewedOffer {
    pub offer_id: String,
    pub selection: FileReview,
}
impl ReviewedOffer {
    pub fn new(selection: FileReview) -> Result<Self> {
        let mut nonce = [0u8; 16];
        getrandom::getrandom(&mut nonce).map_err(|_| "Original transfer identity unavailable")?;
        let offer_id = nonce.iter().map(|b| format!("{b:02x}")).collect();
        Ok(Self {
            offer_id,
            selection,
        })
    }
}
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct SendIntent {
    pub offer_id: String,
    pub owner: String,
    pub review: String,
    pub account: String,
    pub device: String,
    pub name: String,
    pub size: u64,
    pub sha256: String,
}
fn eligible_name(name: &str) -> bool {
    if name.is_empty()
        || name.len() > 255
        || name == "."
        || name == ".."
        || name.ends_with(['.', ' '])
        || name
            .chars()
            .any(|c| c.is_control() || "/\\:<>\"|?*".contains(c))
    {
        return false;
    }
    let stem = name.split('.').next().unwrap_or("").to_ascii_uppercase();
    !matches!(stem.as_str(), "CON" | "PRN" | "AUX" | "NUL")
        && !((stem.starts_with("COM") || stem.starts_with("LPT"))
            && stem.len() == 4
            && matches!(stem.as_bytes()[3], b'1'..=b'9'))
}
impl SendIntent {
    pub fn new(
        selected: &OwnerDevice,
        reviewed: &ReviewedOffer,
        source: &LinkedTransferSource,
    ) -> Result<Self> {
        let review = &reviewed.selection;
        review.validate(selected)?;
        if !offer_id(&reviewed.offer_id)
            || !eligible_name(&source.name)
            || !public_id(&source.sha256)
        {
            return Err("Invalid selected file label or digest");
        }
        Ok(Self {
            offer_id: reviewed.offer_id.clone(),
            owner: review.owner.clone(),
            review: review.review.clone(),
            account: review.account.clone(),
            device: review.device.clone(),
            name: source.name.clone(),
            size: source.bytes,
            sha256: source.sha256.clone(),
        })
    }
}
fn helper() -> Command {
    let mut cmd = Command::new(ACCOUNT_HELPER);
    cmd.env_clear();
    for name in [
        "HOME",
        "XDG_RUNTIME_DIR",
        "XDG_CONFIG_HOME",
        "XDG_DATA_HOME",
    ] {
        if let Some(v) = std::env::var_os(name) {
            cmd.env(name, v);
        }
    }
    cmd.stderr(Stdio::null());
    cmd
}
/// Metadata-only invocations have a bounded native stdout and deadline.
/// The transfer actor is deliberately not handled by this kill-on-drop path.
async fn metadata_output(operation: &str, argument: String) -> Result<Vec<u8>> {
    timeout(Duration::from_secs(35), async move {
        let mut child = helper()
            .arg(operation)
            .arg(argument)
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .kill_on_drop(true)
            .spawn()
            .map_err(|_| "Native linked metadata unavailable")?;
        let stdout = child
            .stdout
            .take()
            .ok_or("Native linked metadata unavailable")?;
        let mut bytes = Vec::new();
        stdout
            .take((MAX_RECEIPT + 1) as u64)
            .read_to_end(&mut bytes)
            .await
            .map_err(|_| "Native linked metadata unavailable")?;
        if bytes.len() > MAX_RECEIPT {
            return Err("Native linked metadata too large");
        }
        if !child
            .wait()
            .await
            .map_err(|_| "Native linked metadata unavailable")?
            .success()
        {
            return Err("Native linked metadata unavailable");
        }
        Ok(bytes)
    })
    .await
    .map_err(|_| "Native linked metadata unavailable")?
}
/// Exact reviewed selection. Does not create an offer or an app registration.
pub async fn review(selected: &OwnerDevice) -> Result<FileReview> {
    selected.validate()?;
    let input = serde_json::to_string(selected).map_err(|_| "Invalid selected linked device")?;
    let output = metadata_output("file-review", input)
        .await
        .map_err(|_| "Linked device review unavailable")?;
    let value: Value =
        serde_json::from_slice(&output).map_err(|_| "Invalid linked device review")?;
    if !value
        .as_object()
        .is_some_and(|o| o.len() == 1 && o.contains_key("file_review"))
    {
        return Err("Linked device changed. Review again.");
    }
    let review: FileReview = serde_json::from_value(value["file_review"].clone())
        .map_err(|_| "Invalid linked device review")?;
    review.validate(selected)?;
    Ok(review)
}
/// The received file descriptor is inherited directly as stdin. No caller
/// source path is supplied to the peer/broker, and no transport credentials
/// are accepted from the Control tool. Caller retains original process owner.
pub fn start(
    reserved: ReservedIntent,
    source: LinkedTransferSource,
) -> Result<tokio::process::Child> {
    let intent = &reserved.0;
    if !offer_id(&intent.offer_id)
        || ![
            &intent.owner,
            &intent.review,
            &intent.account,
            &intent.device,
            &intent.sha256,
        ]
        .into_iter()
        .all(|id| public_id(id))
        || !eligible_name(&intent.name)
        || intent.name != source.name
        || intent.size != source.bytes
        || intent.sha256 != source.sha256
    {
        return Err("Selected source changed");
    }
    let argument = serde_json::to_string(intent).map_err(|_| "Invalid original file intent")?;
    helper()
        .arg("send-file")
        .arg(argument)
        .stdin(Stdio::from(source.file))
        .stdout(Stdio::piped())
        .spawn()
        .map_err(|_| "Native linked transfer unavailable")
}
/// Existing status input goes over stdin; no source file or network listener.
pub async fn roster() -> Result<Value> {
    let output = metadata_output("file-roster", "{}".into())
        .await
        .map_err(|_| "Centeral unavailable")?;
    let envelope: Value = serde_json::from_slice(&output).map_err(|_| "Centeral unavailable")?;
    if !envelope
        .as_object()
        .is_some_and(|o| o.len() == 1 && o.contains_key("file_roster"))
    {
        return Err("Centeral unavailable");
    }
    let value = &envelope["file_roster"];
    if !value.as_object().is_some_and(|o| {
        o.len() == 3
            && ["owner", "account", "devices"]
                .iter()
                .all(|k| o.contains_key(*k))
    }) || !value["owner"].as_str().is_some_and(public_id)
        || !value["account"].as_str().is_some_and(public_id)
    {
        return Err("Centeral unavailable");
    }
    let devices = value["devices"]
        .as_array()
        .ok_or("Invalid linked devices")?;
    let mut admitted = Vec::new();
    let mut local = 0;
    let mut seen = std::collections::BTreeSet::new();
    for device in devices {
        if !device.as_object().is_some_and(|o| {
            o.len() == 4
                && ["id", "name", "platform", "local"]
                    .iter()
                    .all(|k| o.contains_key(*k))
        }) {
            return Err("Invalid linked device");
        }
        let id = device["id"]
            .as_str()
            .filter(|id| public_id(id))
            .ok_or("Invalid linked device")?;
        if !seen.insert(id) {
            return Err("Duplicate linked device");
        }
        let name = device["name"]
            .as_str()
            .filter(|name| {
                !name.is_empty() && name.len() <= 256 && !name.chars().any(char::is_control)
            })
            .ok_or("Invalid linked device name")?;
        let platform = device["platform"]
            .as_str()
            .filter(|platform| {
                !platform.is_empty()
                    && platform.len() <= 64
                    && !platform.chars().any(char::is_control)
            })
            .ok_or("Invalid linked device platform")?;
        if device["local"].as_bool().ok_or("Invalid linked device")? {
            local += 1;
            continue;
        }
        admitted.push(json!({"id":id,"name":name,"platform":platform}));
    }
    if local != 1 {
        return Err("Invalid linked account roster");
    }
    Ok(json!({"owner":value["owner"],"account":value["account"],"devices":admitted}))
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum Phase {
    Prepared,
    AwaitingAcceptance,
    Sending,
    FinishDispatched,
    ReceiverSavedCleanupPending,
    Completed,
    LocalStoppedRemoteUnconfirmed,
    Unresolved,
}
impl Phase {
    fn terminal(self) -> bool {
        matches!(
            self,
            Self::Completed | Self::LocalStoppedRemoteUnconfirmed | Self::Unresolved
        )
    }
}
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct PublicReceipt {
    pub offer_id: String,
    pub account: String,
    pub device: String,
    pub size: u64,
    pub sha256: String,
    pub acknowledged: u64,
    pub status: Phase,
}
fn offer_id(value: &str) -> bool {
    value.len() == 32
        && value
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}
impl PublicReceipt {
    pub fn valid_for(&self, intent: &SendIntent, prior: Option<&Self>) -> Result<()> {
        if !offer_id(&self.offer_id)
            || self.offer_id != intent.offer_id
            || self.account != intent.account
            || self.device != intent.device
            || self.size != intent.size
            || self.sha256 != intent.sha256
            || self.acknowledged > self.size
        {
            return Err("Native transfer receipt changed");
        }
        if matches!(self.status, Phase::Prepared | Phase::AwaitingAcceptance)
            && self.acknowledged != 0
        {
            return Err("Unexpected native acceptance receipt");
        }
        if matches!(
            self.status,
            Phase::FinishDispatched | Phase::ReceiverSavedCleanupPending | Phase::Completed
        ) && self.acknowledged != self.size
        {
            return Err("Incomplete native transfer receipt");
        }
        if let Some(prior) = prior {
            // The owning CLI emits one final repeated receipt, and an explicit
            // cancel can retire an unresolved original operation afterwards.
            if self == prior {
                return Ok(());
            }
            let transition = matches!(
                (prior.status, self.status),
                (
                    Phase::Prepared,
                    Phase::AwaitingAcceptance | Phase::Unresolved
                ) | (
                    Phase::AwaitingAcceptance,
                    Phase::Sending | Phase::Unresolved
                ) | (Phase::Sending, Phase::FinishDispatched | Phase::Unresolved)
                    | (
                        Phase::FinishDispatched,
                        Phase::ReceiverSavedCleanupPending | Phase::Unresolved
                    )
                    | (Phase::ReceiverSavedCleanupPending, Phase::Completed)
                    | (Phase::Unresolved, Phase::LocalStoppedRemoteUnconfirmed)
            );
            if self.offer_id != prior.offer_id
                || self.acknowledged < prior.acknowledged
                || !transition
            {
                return Err("Native transfer receipt changed");
            }
        } else if self.status != Phase::Prepared || self.acknowledged != 0 {
            return Err("Original native transfer receipt unavailable");
        }
        Ok(())
    }
    fn stable_match(&self, intent: &SendIntent, prior: Option<&Self>) -> Result<()> {
        if !offer_id(&self.offer_id)
            || self.offer_id != intent.offer_id
            || self.account != intent.account
            || self.device != intent.device
            || self.size != intent.size
            || self.sha256 != intent.sha256
            || self.acknowledged > self.size
            || prior.is_some_and(|p| self.acknowledged < p.acknowledged)
            || matches!(
                self.status,
                Phase::ReceiverSavedCleanupPending | Phase::Completed
            ) && self.acknowledged != self.size
        {
            return Err("Original native transfer receipt changed");
        }
        if let Some(prior) = prior {
            let consistent = match prior.status {
                Phase::Completed => self.status == Phase::Completed,
                Phase::LocalStoppedRemoteUnconfirmed => {
                    self.status == Phase::LocalStoppedRemoteUnconfirmed
                }
                Phase::ReceiverSavedCleanupPending => matches!(
                    self.status,
                    Phase::ReceiverSavedCleanupPending | Phase::Completed
                ),
                Phase::Unresolved => matches!(
                    self.status,
                    Phase::Unresolved | Phase::LocalStoppedRemoteUnconfirmed
                ),
                _ => true,
            };
            if !consistent {
                return Err("Original native transfer receipt changed");
            }
        }
        if !self.status.terminal() && self.status != Phase::ReceiverSavedCleanupPending {
            return Err("Native transfer status does not prove active ownership");
        }
        Ok(())
    }
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct TransferLine {
    transfer: PublicReceipt,
}
pub fn parse_transfer_line(line: &[u8]) -> Result<PublicReceipt> {
    if line.is_empty() || line.len() > MAX_RECEIPT {
        return Err("Native transfer receipt unavailable");
    }
    let value: TransferLine =
        serde_json::from_slice(line).map_err(|_| "Native transfer receipt unavailable")?;
    Ok(value.transfer)
}
/// Status-only asks the original durable Centeral record. A persisted
/// nonterminal phase is not evidence of a live original process.
pub async fn status(
    selected: &OwnerDevice,
    intent: &SendIntent,
    prior: Option<&PublicReceipt>,
) -> Result<PublicReceipt> {
    selected.validate()?;
    if intent.owner != selected.owner
        || intent.account != selected.account
        || intent.device != selected.device
        || !offer_id(&intent.offer_id)
    {
        return Err("Original linked transfer changed");
    }
    let argument = json!({"owner":selected.owner,"account":selected.account,"device":selected.device,"offer_id":intent.offer_id});
    let output = metadata_output("file-status", argument.to_string())
        .await
        .map_err(|_| "Original native transfer status unavailable")?;
    let receipt = parse_transfer_line(&output)?;
    receipt.stable_match(intent, prior)?;
    Ok(receipt)
}
/// The caller's original ID is retained before the actor receives its source
/// descriptor. It is a recovery correlation, not an authority or retry token.
#[cfg(target_os = "linux")]
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct OriginalIntentRecord {
    version: u8,
    conversation: Option<String>,
    intent: SendIntent,
}

/// Only a durably reserved original intent may create the child process.
pub(crate) struct ReservedIntent(SendIntent);
impl ReservedIntent {
    pub fn original(&self) -> &SendIntent {
        &self.0
    }
}

#[cfg(target_os = "linux")]
pub(crate) struct IntentStore(std::fs::File);
#[cfg(target_os = "linux")]
impl IntentStore {
    pub fn open(private_root: &std::path::Path) -> Result<Self> {
        Self::open_inner(private_root, true)
    }
    pub fn open_existing(private_root: &std::path::Path) -> Result<Self> {
        Self::open_inner(private_root, false)
    }
    fn open_inner(private_root: &std::path::Path, create: bool) -> Result<Self> {
        use std::os::fd::{AsRawFd, FromRawFd};
        use std::os::unix::fs::{MetadataExt, OpenOptionsExt};
        let uid = unsafe { libc::geteuid() };
        let root = std::fs::OpenOptions::new()
            .read(true)
            .custom_flags(libc::O_DIRECTORY | libc::O_NOFOLLOW | libc::O_CLOEXEC)
            .open(private_root)
            .map_err(|_| "Private transfer state unavailable")?;
        let meta = root
            .metadata()
            .map_err(|_| "Private transfer state unavailable")?;
        if !meta.is_dir() || meta.uid() != uid || meta.mode() & 0o077 != 0 {
            return Err("Private transfer state unavailable");
        }
        let name = c"linked-transfer-intents-v1";
        let made = if create {
            let made = unsafe { libc::mkdirat(root.as_raw_fd(), name.as_ptr(), 0o700) };
            if made != 0 && std::io::Error::last_os_error().raw_os_error() != Some(libc::EEXIST) {
                return Err("Private transfer state unavailable");
            }
            made == 0
        } else {
            false
        };
        let fd = unsafe {
            libc::openat(
                root.as_raw_fd(),
                name.as_ptr(),
                libc::O_RDONLY | libc::O_DIRECTORY | libc::O_NOFOLLOW | libc::O_CLOEXEC,
            )
        };
        if fd < 0 {
            return Err("Private transfer state unavailable");
        }
        let dir = unsafe { std::fs::File::from_raw_fd(fd) };
        if made {
            root.sync_all()
                .map_err(|_| "Private transfer state unavailable")?;
        }
        let meta = dir
            .metadata()
            .map_err(|_| "Private transfer state unavailable")?;
        if !meta.is_dir() || meta.uid() != uid || meta.mode() & 0o077 != 0 {
            return Err("Private transfer state unavailable");
        }
        Ok(Self(dir))
    }
    fn open_entry(&self, id: &str, create: bool) -> Result<std::fs::File> {
        use std::os::fd::{AsRawFd, FromRawFd};
        use std::os::unix::fs::MetadataExt;
        if !offer_id(id) {
            return Err("Original transfer identity invalid");
        }
        let name = std::ffi::CString::new(format!("{id}.json"))
            .map_err(|_| "Original transfer identity invalid")?;
        let flags = if create {
            libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL
        } else {
            libc::O_RDONLY | libc::O_NONBLOCK
        };
        let fd = unsafe {
            libc::openat(
                self.0.as_raw_fd(),
                name.as_ptr(),
                flags | libc::O_NOFOLLOW | libc::O_CLOEXEC,
                0o600,
            )
        };
        if fd < 0 {
            return Err("Original transfer intent unavailable");
        }
        let file = unsafe { std::fs::File::from_raw_fd(fd) };
        let meta = file
            .metadata()
            .map_err(|_| "Original transfer intent unavailable")?;
        if !meta.is_file()
            || meta.uid() != unsafe { libc::geteuid() }
            || meta.mode() & 0o077 != 0
            || meta.nlink() != 1
        {
            return Err("Original transfer intent unavailable");
        }
        Ok(file)
    }
    pub fn reserve(
        &self,
        intent: &SendIntent,
        conversation: Option<&str>,
    ) -> Result<ReservedIntent> {
        use std::io::Write;
        if conversation.is_some_and(|id| !public_id(id)) {
            return Err("Original conversation invalid");
        }
        let record = OriginalIntentRecord {
            version: 1,
            conversation: conversation.map(str::to_owned),
            intent: intent.clone(),
        };
        let encoded =
            serde_json::to_vec(&record).map_err(|_| "Original transfer intent unavailable")?;
        if encoded.len() > 4096 {
            return Err("Original transfer intent too large");
        }
        let mut file = self.open_entry(&intent.offer_id, true)?;
        file.write_all(&encoded)
            .and_then(|_| file.sync_all())
            .and_then(|_| self.0.sync_all())
            .map_err(|_| "Original transfer intent unavailable")?;
        Ok(ReservedIntent(intent.clone()))
    }
    pub fn load(&self, id: &str, conversation: Option<&str>) -> Result<SendIntent> {
        use std::io::Read;
        let file = self.open_entry(id, false)?;
        let mut bytes = Vec::new();
        file.take(4097)
            .read_to_end(&mut bytes)
            .map_err(|_| "Original transfer intent unavailable")?;
        if bytes.len() > 4096 {
            return Err("Original transfer intent unavailable");
        }
        let record: OriginalIntentRecord =
            serde_json::from_slice(&bytes).map_err(|_| "Original transfer intent unavailable")?;
        if record.version != 1
            || record.intent.offer_id != id
            || record.conversation.as_deref() != conversation
        {
            return Err("Original transfer intent owner changed");
        }
        Ok(record.intent)
    }
}
/// A Linux pidfd is pinned immediately to the exact retained child. Never
/// infer process identity from a status file or send SIGINT to a raw/reused PID.
#[cfg(target_os = "linux")]
pub(crate) struct OriginalProcess(std::os::fd::OwnedFd);
#[cfg(target_os = "linux")]
impl OriginalProcess {
    pub fn pin(child: &tokio::process::Child) -> Result<Self> {
        use std::os::fd::FromRawFd;
        let pid = child.id().ok_or("Original transfer process unavailable")?;
        // pidfd_open returns an owned descriptor for the original kernel process.
        let fd = unsafe { libc::syscall(libc::SYS_pidfd_open, pid as libc::pid_t, 0) };
        if fd < 0 {
            return Err("Original transfer cancellation unavailable");
        }
        Ok(Self(unsafe {
            std::os::fd::OwnedFd::from_raw_fd(fd as i32)
        }))
    }
    pub fn cancel(&self) -> Result<()> {
        use std::os::fd::AsRawFd;
        // The approved normal CLI SIGINT path retires its actual original operation;
        // it is not SIGKILL or an inferred status-based cancellation.
        let result = unsafe {
            libc::syscall(
                libc::SYS_pidfd_send_signal,
                self.0.as_raw_fd(),
                libc::SIGINT,
                std::ptr::null::<libc::siginfo_t>(),
                0,
            )
        };
        if result != 0 {
            return Err("Original transfer cancellation unavailable");
        }
        Ok(())
    }
}
/// One existing Exchange Hub owns all in-flight original processes. Transport
/// replacement does not create another actor or cancel a user-approved send.
#[cfg(target_os = "linux")]
#[derive(Clone, Default)]
pub(crate) struct TransferManager {
    active: std::sync::Arc<
        std::sync::Mutex<std::collections::HashMap<String, std::sync::Arc<ActiveTransfer>>>,
    >,
    last_observed: std::sync::Arc<std::sync::Mutex<std::collections::VecDeque<PublicReceipt>>>,
}
#[cfg(target_os = "linux")]
struct ActiveTransfer {
    conversation: String,
    intent: SendIntent,
    state: std::sync::Mutex<ActiveState>,
}
#[cfg(target_os = "linux")]
struct ActiveState {
    process: Option<OriginalProcess>,
    receipt: Option<PublicReceipt>,
    stream_valid: bool,
    cancel_requested: bool,
    cancel_attempted: bool,
    cancel_dispatched: bool,
}
#[cfg(target_os = "linux")]
impl ActiveState {
    fn already_settled(&self) -> bool {
        self.receipt.as_ref().is_some_and(|r| {
            matches!(
                r.status,
                Phase::Completed | Phase::LocalStoppedRemoteUnconfirmed
            )
        })
    }
    fn request_cancel(&mut self) -> Result<()> {
        if self.already_settled() {
            return Err("Original transfer already settled locally");
        }
        if self.process.is_none() {
            return Err("Original transfer cancellation unavailable");
        }
        self.cancel_requested = true;
        self.send_requested_cancel()
    }
    fn send_requested_cancel(&mut self) -> Result<()> {
        if !self.cancel_requested {
            return Ok(());
        }
        if self.cancel_attempted {
            return if self.cancel_dispatched {
                Ok(())
            } else {
                Err("Original transfer cancellation unavailable")
            };
        }
        // The first Prepared confirms the native process installed its
        // cooperative SIGINT handler and retained its original receipt.
        if self.receipt.is_none() {
            return Ok(());
        }
        if self.already_settled() {
            return Err("Original transfer already settled locally");
        }
        let process = self
            .process
            .as_ref()
            .ok_or("Original transfer cancellation unavailable")?;
        // One explicit original signal attempt. Even an error does not let a
        // later receipt or polling caller implicitly repeat the syscall.
        self.cancel_attempted = true;
        let result = process.cancel();
        self.cancel_dispatched = result.is_ok();
        result
    }
}
#[cfg(target_os = "linux")]
#[derive(Serialize)]
pub(crate) struct LiveObservation {
    pub offer_id: String,
    pub local_process_retained: bool,
    pub stream_valid: bool,
    pub cancellation_requested: bool,
    pub cancellation_dispatched: bool,
    pub receipt: Option<PublicReceipt>,
    pub durable_final_verified: bool,
}
#[cfg(target_os = "linux")]
#[derive(Serialize)]
#[serde(untagged)]
pub(crate) enum Observation {
    Live(LiveObservation),
    Durable {
        local_process_retained: bool,
        receipt: PublicReceipt,
    },
}
#[cfg(target_os = "linux")]
impl TransferManager {
    /// Caller must already have admitted exact source and a currently reviewed
    /// selected peer. Keep this method behind the normal authorized Exchange
    /// boundary. Its returned ID does not claim the receiver has accepted.
    pub fn send(
        &self,
        store: &IntentStore,
        conversation: &str,
        selected: &OwnerDevice,
        review: &ReviewedOffer,
        source: LinkedTransferSource,
        max_active: usize,
        max_active_bytes: u64,
    ) -> Result<String> {
        if !public_id(conversation) || max_active == 0 {
            return Err("Original transfer owner unavailable");
        }
        let mut active = self
            .active
            .lock()
            .map_err(|_| "Native linked transfer unavailable")?;
        if active.len() >= max_active {
            return Err("Too many active linked transfers");
        }
        // Reuse the existing configured artifact aggregate budget; do not
        // stage an unbounded number of mutable files in the owning broker.
        let total = active
            .values()
            .try_fold(source.bytes, |sum, actor| {
                sum.checked_add(actor.intent.size)
            })
            .ok_or("Linked transfer size budget exceeded")?;
        if total > max_active_bytes {
            return Err("Linked transfer size budget exceeded");
        }
        let intent = SendIntent::new(selected, review, &source)?;
        let id = intent.offer_id.clone();
        // No child is created until the original caller ID and conversation
        // have been durably reserved. The reservation is consumed on spawn.
        let reservation = store.reserve(&intent, Some(conversation))?;
        let mut child = start(reservation, source)?;
        let process = OriginalProcess::pin(&child).ok();
        let actor = std::sync::Arc::new(ActiveTransfer {
            conversation: conversation.to_owned(),
            intent,
            state: std::sync::Mutex::new(ActiveState {
                process,
                receipt: None,
                stream_valid: true,
                cancel_requested: false,
                cancel_attempted: false,
                cancel_dispatched: false,
            }),
        });
        active.insert(id.clone(), actor.clone());
        drop(active);
        let manager = self.clone();
        tokio::spawn(async move {
            // Keep ownership until child exit even if a caller drops, stdout
            // is malformed, or an individual metadata request times out.
            if let Some(stdout) = child.stdout.take() {
                let mut reader = BufReader::new(stdout);
                loop {
                    let mut line = Vec::new();
                    let read = (&mut reader)
                        .take((MAX_RECEIPT + 1) as u64)
                        .read_until(b'\n', &mut line)
                        .await;
                    if matches!(read.as_ref(), Ok(0)) {
                        break;
                    }
                    let valid = if let Ok(mut state) = actor.state.lock() {
                        if read.is_ok() && line.ends_with(b"\n") && line.len() <= MAX_RECEIPT {
                            if let Ok(receipt) = parse_transfer_line(&line) {
                                if receipt
                                    .valid_for(&actor.intent, state.receipt.as_ref())
                                    .is_ok()
                                {
                                    state.receipt = Some(receipt);
                                    let _ = state.send_requested_cancel();
                                    true
                                } else {
                                    false
                                }
                            } else {
                                false
                            }
                        } else {
                            false
                        }
                    } else {
                        false
                    };
                    if !valid {
                        if let Ok(mut state) = actor.state.lock() {
                            state.stream_valid = false;
                        }
                        // Drain without retaining unknown bytes. Never kill or
                        // replay the original actor for a malformed receipt.
                        let _ = tokio::io::copy(&mut reader, &mut tokio::io::sink()).await;
                        break;
                    }
                }
            } else if let Ok(mut state) = actor.state.lock() {
                state.stream_valid = false;
            }
            let _original_exit = child.wait().await;
            // After process retirement only the exact durable broker status can
            // establish completed/uncertain. Never infer completion from exit.
            if let Ok(state) = actor.state.lock() {
                if let Some(receipt) = state.receipt.clone() {
                    if let Ok(mut previous) = manager.last_observed.lock() {
                        while previous.len() >= max_active {
                            previous.pop_front();
                        }
                        previous.push_back(receipt);
                    }
                }
            }
            if let Ok(mut active) = manager.active.lock() {
                if active
                    .get(&actor.intent.offer_id)
                    .is_some_and(|a| std::sync::Arc::ptr_eq(a, &actor))
                {
                    active.remove(&actor.intent.offer_id);
                }
            }
        });
        Ok(id)
    }
    fn original_active(
        &self,
        id: &str,
        conversation: &str,
        selected: &OwnerDevice,
    ) -> Result<Option<std::sync::Arc<ActiveTransfer>>> {
        selected.validate()?;
        if !offer_id(id) || !public_id(conversation) {
            return Err("Original transfer owner unavailable");
        }
        let active = self
            .active
            .lock()
            .map_err(|_| "Original transfer unavailable")?
            .get(id)
            .cloned();
        if let Some(a) = active.as_ref() {
            if a.conversation != conversation
                || a.intent.owner != selected.owner
                || a.intent.account != selected.account
                || a.intent.device != selected.device
            {
                return Err("Original linked transfer owner changed");
            }
        }
        Ok(active)
    }
    pub async fn observe(
        &self,
        load_original: impl FnOnce(&str, &str) -> Result<SendIntent>,
        id: &str,
        conversation: &str,
        selected: &OwnerDevice,
    ) -> Result<Observation> {
        if let Some(actor) = self.original_active(id, conversation, selected)? {
            let state = actor
                .state
                .lock()
                .map_err(|_| "Original transfer unavailable")?;
            // Preserve the exact native receipt rather than rewriting any
            // phase. The independent durable-final flag stays false while
            // the process is active, even if the last live receipt is Completed.
            let receipt = state.receipt.clone();
            return Ok(Observation::Live(LiveObservation {
                offer_id: id.to_owned(),
                local_process_retained: true,
                stream_valid: state.stream_valid,
                cancellation_requested: state.cancel_requested,
                cancellation_dispatched: state.cancel_dispatched,
                receipt,
                durable_final_verified: false,
            }));
        }
        let intent = load_original(id, conversation)?;
        let prior = self
            .last_observed
            .lock()
            .map_err(|_| "Original transfer unavailable")?
            .iter()
            .find(|r| r.offer_id == id)
            .cloned();
        let receipt = status(selected, &intent, prior.as_ref()).await?;
        Ok(Observation::Durable {
            local_process_retained: false,
            receipt,
        })
    }
    pub fn cancel(&self, id: &str, conversation: &str, selected: &OwnerDevice) -> Result<()> {
        let actor = self
            .original_active(id, conversation, selected)?
            .ok_or("Original transfer is no longer active; check its status")?;
        let mut state = actor
            .state
            .lock()
            .map_err(|_| "Original transfer cancellation unavailable")?;
        state.request_cancel()
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    fn intent() -> SendIntent {
        SendIntent {
            offer_id: "f".repeat(32),
            owner: "a".repeat(64),
            review: "b".repeat(64),
            account: "c".repeat(64),
            device: "d".repeat(64),
            name: "fixture.apk".into(),
            size: 4,
            sha256: "e".repeat(64),
        }
    }
    fn receipt(intent: &SendIntent) -> PublicReceipt {
        PublicReceipt {
            offer_id: intent.offer_id.clone(),
            account: intent.account.clone(),
            device: intent.device.clone(),
            size: intent.size,
            sha256: intent.sha256.clone(),
            acknowledged: 0,
            status: Phase::Prepared,
        }
    }
    #[cfg(target_os = "linux")]
    #[test]
    fn durable_original_reserved_once_and_exact_conversation_owner() {
        use std::os::unix::fs::DirBuilderExt;
        let mut nonce = [0u8; 16];
        getrandom::getrandom(&mut nonce).unwrap();
        let name = nonce.iter().map(|b| format!("{b:02x}")).collect::<String>();
        let root = std::env::temp_dir().join(format!("control-owned-transfer-{name}"));
        let mut builder = std::fs::DirBuilder::new();
        builder.mode(0o700);
        builder.create(&root).unwrap();
        let store = IntentStore::open(&root).unwrap();
        let i = intent();
        let owner = "a".repeat(64);
        let other = "b".repeat(64);
        let reserved = store.reserve(&i, Some(&owner)).unwrap();
        assert_eq!(reserved.original().offer_id, i.offer_id);
        assert!(store.reserve(&i, Some(&owner)).is_err());
        assert_eq!(
            store.load(&i.offer_id, Some(&owner)).unwrap().offer_id,
            i.offer_id
        );
        assert!(store.load(&i.offer_id, None).is_err());
        assert!(store.load(&i.offer_id, Some(&other)).is_err());
        let mut unscoped = i.clone();
        unscoped.offer_id = "e".repeat(32);
        store.reserve(&unscoped, None).unwrap();
        assert!(store.load(&unscoped.offer_id, Some(&owner)).is_err());
        std::fs::remove_file(
            root.join("linked-transfer-intents-v1")
                .join(format!("{}.json", i.offer_id)),
        )
        .unwrap();
        std::fs::remove_file(
            root.join("linked-transfer-intents-v1")
                .join(format!("{}.json", unscoped.offer_id)),
        )
        .unwrap();
        drop(store);
        std::fs::remove_dir(root.join("linked-transfer-intents-v1")).unwrap();
        std::fs::remove_dir(root).unwrap();
    }
    #[cfg(target_os = "linux")]
    #[tokio::test]
    async fn cancellation_attempt_failure_and_settled_rejection_are_not_replayed() {
        let i = intent();
        let mut child = tokio::process::Command::new("/usr/bin/sleep")
            .arg("0.05")
            .spawn()
            .unwrap();
        let process = OriginalProcess::pin(&child).unwrap();
        assert!(child.wait().await.unwrap().success());
        let mut state = ActiveState {
            process: Some(process),
            receipt: Some(receipt(&i)),
            stream_valid: true,
            cancel_requested: false,
            cancel_attempted: false,
            cancel_dispatched: false,
        };
        // Actual pidfd belongs to the exited original; first signal returns ESRCH.
        assert!(state.request_cancel().is_err());
        assert!(state.cancel_requested && state.cancel_attempted && !state.cancel_dispatched);
        assert!(state.send_requested_cancel().is_err());
        assert!(state.request_cancel().is_err());
        assert!(state.cancel_attempted && !state.cancel_dispatched);
        let mut complete = receipt(&i);
        complete.status = Phase::Completed;
        complete.acknowledged = i.size;
        state.receipt = Some(complete);
        state.cancel_requested = false;
        state.cancel_attempted = false;
        assert!(state.request_cancel().is_err());
        assert!(!state.cancel_requested && !state.cancel_attempted && !state.cancel_dispatched);
    }
    #[cfg(target_os = "linux")]
    #[tokio::test]
    async fn queued_original_signal_dispatched_once_after_prepared() {
        let i = intent();
        let mut child = tokio::process::Command::new("/usr/bin/sleep")
            .arg("3")
            .spawn()
            .unwrap();
        let process = OriginalProcess::pin(&child).unwrap();
        let mut state = ActiveState {
            process: Some(process),
            receipt: None,
            stream_valid: true,
            cancel_requested: false,
            cancel_attempted: false,
            cancel_dispatched: false,
        };
        assert!(state.request_cancel().is_ok());
        assert!(state.cancel_requested && !state.cancel_attempted && !state.cancel_dispatched);
        state.receipt = Some(receipt(&i));
        assert!(state.send_requested_cancel().is_ok());
        assert!(state.cancel_attempted && state.cancel_dispatched);
        let _ = child.wait().await.unwrap();
        // The original is now exited, but a later receipt does not signal again.
        assert!(state.send_requested_cancel().is_ok());
        assert!(state.request_cancel().is_ok());
        assert!(state.cancel_attempted && state.cancel_dispatched);
    }
    #[test]
    fn exact_original_receipt_never_infers_completion_or_new_owner() {
        let i = intent();
        let original = receipt(&i);
        assert!(original.valid_for(&i, None).is_ok());
        let mut awaiting = original.clone();
        awaiting.status = Phase::AwaitingAcceptance;
        assert!(awaiting.valid_for(&i, Some(&original)).is_ok());
        let mut progress = awaiting.clone();
        progress.status = Phase::Sending;
        assert!(progress.valid_for(&i, Some(&awaiting)).is_ok());
        let mut finish = progress.clone();
        finish.status = Phase::FinishDispatched;
        finish.acknowledged = 4;
        assert!(finish.valid_for(&i, Some(&progress)).is_ok());
        let mut pending = finish.clone();
        pending.status = Phase::ReceiverSavedCleanupPending;
        assert!(pending.valid_for(&i, Some(&finish)).is_ok());
        let mut completed = pending.clone();
        completed.status = Phase::Completed;
        assert!(completed.valid_for(&i, Some(&pending)).is_ok());
        assert!(completed.valid_for(&i, Some(&completed)).is_ok());
        let mut uncertain = awaiting.clone();
        uncertain.status = Phase::Unresolved;
        assert!(uncertain.valid_for(&i, Some(&awaiting)).is_ok());
        let mut cancelled = uncertain.clone();
        cancelled.status = Phase::LocalStoppedRemoteUnconfirmed;
        assert!(cancelled.valid_for(&i, Some(&uncertain)).is_ok());
        assert!(cancelled.valid_for(&i, Some(&cancelled)).is_ok());
        assert_ne!(pending.status, Phase::Completed);
        let mut fake = progress.clone();
        fake.status = Phase::Completed;
        assert!(fake.valid_for(&i, Some(&progress)).is_err());
        let mut changed = progress.clone();
        changed.offer_id = "0".repeat(32);
        assert!(changed.valid_for(&i, Some(&original)).is_err());
        let mut regressed = progress.clone();
        regressed.acknowledged = 1;
        assert!(regressed.valid_for(&i, Some(&finish)).is_err());
    }
}
