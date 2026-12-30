//! Typed native linked-file transfer via the installed MySync shared API.
use crate::artifact_egress::LinkedTransferSource;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
type Result<T> = std::result::Result<T, &'static str>;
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
pub(crate) fn offer_id(value: &str) -> bool {
    value.len() == 32
        && value
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}
impl PublicReceipt {
    fn original_identity(&self, intent: &SendIntent) -> Result<()> {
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
        Ok(())
    }
    #[cfg(test)]
    pub fn valid_for(&self, intent: &SendIntent, prior: Option<&Self>) -> Result<()> {
        self.original_identity(intent)?;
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

#[cfg(target_os = "linux")]
mod direct;
#[cfg(target_os = "linux")]
pub(crate) use direct::{DirectObservation, NativeTransferManager as TransferManager, Submission};
