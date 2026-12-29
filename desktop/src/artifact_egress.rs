use std::collections::{HashMap, VecDeque};
use std::fmt;
use std::future::Future;
use std::io::{Read, Write};
use std::path::{Component, Path, PathBuf};
use std::pin::Pin;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use base64::{
    Engine, engine::general_purpose::STANDARD, engine::general_purpose::URL_SAFE_NO_PAD,
    read::DecoderReader, write::EncoderWriter,
};
use getrandom::getrandom;
use rmcp::model::{Resource, ResourceContents};
use sha2::{Digest, Sha256};
use tokio::sync::{OwnedSemaphorePermit, Semaphore};
use tokio_util::sync::CancellationToken;

use crate::types::ArtifactEgressConfig;

pub const ARTIFACT_RESOURCE_URI_PREFIX: &str = "codex-free://artifact/";
const TOKEN_BYTES: usize = 32;
const TOKEN_LENGTH: usize = 43;
const TOKEN_ATTEMPTS: usize = 8;
const MAX_SOURCE_PATH_BYTES: usize = 4096;
// Registered-cache bounds do not cover snapshots or encoded responses in flight.
// Admit only one of each memory-heavy operation at once; reject rather than queue.
const EGRESS_CHUNK: usize = 64 * 1024;

#[derive(Debug)]
pub struct ArtifactEgressError {
    code: &'static str,
    message: String,
}

impl ArtifactEgressError {
    fn new(code: &'static str, message: impl Into<String>) -> Self {
        Self {
            code,
            message: message.into(),
        }
    }

    pub fn code(&self) -> &'static str {
        self.code
    }
}

impl fmt::Display for ArtifactEgressError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(formatter, "{}: {}", self.code, self.message)
    }
}

impl std::error::Error for ArtifactEgressError {}

#[derive(Debug)]
pub struct ArtifactSnapshot {
    name: String,
    mime_type: String,
    bytes: Arc<[u8]>,
    sha256: String,
}

impl ArtifactSnapshot {
    pub fn name(&self) -> &str {
        &self.name
    }

    pub fn mime_type(&self) -> &str {
        &self.mime_type
    }

    pub fn byte_count(&self) -> u64 {
        self.bytes.len() as u64
    }

    pub(crate) fn bytes(&self) -> &[u8] {
        &self.bytes
    }

    pub fn sha256(&self) -> &str {
        &self.sha256
    }
}

#[derive(Debug)]
pub struct RegisteredArtifact {
    pub resource: Resource,
    pub sha256: String,
    pub byte_count: u64,
    pub mime_type: String,
    pub name: String,
    pub expires_in_ms: u64,
}

const CONTROL_SNAPSHOT_PREFIX: &str = "control-file://snapshot/";
const CONTROL_SNAPSHOT_MIME: &str = "application/octet-stream";
const CONTROL_SNAPSHOT_TTL: Duration = Duration::from_secs(300);

// The reader is created only from a successfully delivered resource link and
// retains its exact authenticated upstream peer and original URI. It never
// accepts a downstream-supplied URI.
pub(crate) trait ControlSnapshotReader: Send + Sync {
    fn read<'a>(
        &'a self,
        cancellation: &'a CancellationToken,
    ) -> Pin<Box<dyn Future<Output = Result<ResourceContents, ()>> + Send + 'a>>;
}

struct ControlSnapshot {
    uri: String,
    sha256: String,
    bytes: u64,
    reader: Arc<dyn ControlSnapshotReader>,
}

impl fmt::Debug for ControlSnapshot {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter
            .debug_struct("ControlSnapshot")
            .field("bytes", &self.bytes)
            .finish_non_exhaustive()
    }
}

#[derive(Debug)]
enum ArtifactPayload {
    Local(Arc<ArtifactSnapshot>),
    Control(Arc<ControlSnapshot>),
}

impl ArtifactPayload {
    fn byte_count(&self) -> u64 {
        match self {
            Self::Local(snapshot) => snapshot.byte_count(),
            Self::Control(snapshot) => snapshot.bytes,
        }
    }
}

#[derive(Debug)]
struct StoredArtifact {
    payload: Arc<ArtifactPayload>,
    expires_at: Instant,
}

#[derive(Debug, Default)]
struct StoreState {
    entries: HashMap<String, StoredArtifact>,
    order: VecDeque<String>,
    cached_bytes: u64,
}

impl StoreState {
    fn remove(&mut self, token: &str) {
        if let Some(entry) = self.entries.remove(token) {
            self.cached_bytes = self.cached_bytes.saturating_sub(entry.payload.byte_count());
        }
    }

    fn prune_expired(&mut self, now: Instant) {
        // A proxied snapshot has a shorter maximum lifetime than a local
        // export. Keep the queue ordered by admission, not by expiry.
        let expired: Vec<_> = self
            .entries
            .iter()
            .filter(|(_, entry)| entry.expires_at <= now)
            .map(|(token, _)| token.clone())
            .collect();
        for token in expired {
            self.remove(&token);
        }
        self.order.retain(|token| self.entries.contains_key(token));
    }

    fn evict_oldest(&mut self) -> bool {
        while let Some(token) = self.order.pop_front() {
            if self.entries.contains_key(&token) {
                self.remove(&token);
                return true;
            }
        }
        false
    }
}

#[derive(Debug)]
pub struct ArtifactEgressStore {
    config: ArtifactEgressConfig,
    state: Mutex<StoreState>,
    export_slot: Arc<Semaphore>,
    read_slot: Arc<Semaphore>,
}

impl ArtifactEgressStore {
    pub fn new(config: ArtifactEgressConfig) -> Self {
        Self {
            config,
            state: Mutex::new(StoreState::default()),
            export_slot: Arc::new(Semaphore::new(1)),
            read_slot: Arc::new(Semaphore::new(1)),
        }
    }

    #[cfg(test)]
    pub(crate) fn hold_export_slot_for_test(&self) -> OwnedSemaphorePermit {
        self.export_slot.clone().try_acquire_owned().unwrap()
    }

    /// Expired snapshots must release their bytes even if nobody exports again.
    pub fn spawn_reaper(self: &Arc<Self>) {
        self.spawn_reaper_every(Duration::from_secs(30));
    }

    fn spawn_reaper_every(self: &Arc<Self>, period: Duration) {
        let weak = Arc::downgrade(self);
        tokio::spawn(async move {
            let mut interval = tokio::time::interval(period);
            interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
            loop {
                interval.tick().await;
                let Some(store) = weak.upgrade() else {
                    break;
                };
                store
                    .state
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .prune_expired(Instant::now());
            }
        });
    }

    pub fn register(
        &self,
        snapshot: ArtifactSnapshot,
    ) -> Result<RegisteredArtifact, ArtifactEgressError> {
        let byte_count = snapshot.byte_count();
        if byte_count > self.config.max_file_bytes || byte_count > self.config.max_cached_bytes {
            return Err(ArtifactEgressError::new(
                "artifact_too_large",
                "The exported file exceeds the configured artifact-egress limit.",
            ));
        }

        let now = Instant::now();
        let expires_at = now
            .checked_add(Duration::from_millis(self.config.reference_ttl_ms))
            .ok_or_else(|| {
                ArtifactEgressError::new(
                    "artifact_egress_invalid",
                    "artifactEgress.referenceTtlMs is too large for this platform.",
                )
            })?;
        let snapshot = Arc::new(snapshot);
        let mut state = self.state.lock().unwrap_or_else(|error| error.into_inner());
        state.prune_expired(now);

        let token = (0..TOKEN_ATTEMPTS)
            .find_map(|_| {
                let token = generate_token().ok()?;
                (!state.entries.contains_key(&token)).then_some(token)
            })
            .ok_or_else(|| {
                ArtifactEgressError::new(
                    "artifact_reference_failed",
                    "A unique artifact reference could not be generated.",
                )
            })?;

        while state.entries.len() >= self.config.max_references
            || state.cached_bytes.saturating_add(byte_count) > self.config.max_cached_bytes
        {
            if !state.evict_oldest() {
                return Err(ArtifactEgressError::new(
                    "artifact_cache_full",
                    "The artifact-egress cache could not make room for this file.",
                ));
            }
        }

        let uri = format!("{ARTIFACT_RESOURCE_URI_PREFIX}{token}");

        state.cached_bytes = state.cached_bytes.saturating_add(byte_count);
        state.order.push_back(token.clone());
        state.entries.insert(
            token,
            StoredArtifact {
                payload: Arc::new(ArtifactPayload::Local(Arc::clone(&snapshot))),
                expires_at,
            },
        );

        let resource = Resource::new(uri, snapshot.name.clone())
            .with_title(snapshot.name.clone())
            .with_description("Immutable exported file snapshot")
            .with_mime_type(snapshot.mime_type.clone())
            .with_size(byte_count);

        Ok(RegisteredArtifact {
            resource,
            sha256: snapshot.sha256.clone(),
            byte_count,
            mime_type: snapshot.mime_type.clone(),
            name: snapshot.name.clone(),
            expires_in_ms: self.config.reference_ttl_ms,
        })
    }

    fn payload(&self, uri: &str) -> Option<Arc<ArtifactPayload>> {
        let token = parse_token(uri)?;
        let mut state = self.state.lock().unwrap_or_else(|error| error.into_inner());
        // Reads need only the selected entry's exact expiration, not a scan of
        // other references. Registration and the reaper bound aggregate state.
        let entry = state.entries.get(token)?;
        if entry.expires_at <= Instant::now() {
            state.remove(token);
            return None;
        }
        Some(Arc::clone(&entry.payload))
    }

    pub(crate) fn snapshot(&self, uri: &str) -> Option<Arc<ArtifactSnapshot>> {
        match self.payload(uri)?.as_ref() {
            ArtifactPayload::Local(snapshot) => Some(Arc::clone(snapshot)),
            ArtifactPayload::Control(_) => None,
        }
    }

    pub(crate) fn register_control_snapshot(
        &self,
        resource: &Resource,
        reader: Arc<dyn ControlSnapshotReader>,
    ) -> Result<Resource, ArtifactEgressError> {
        let (id, sha256) = resource
            .uri
            .strip_prefix(CONTROL_SNAPSHOT_PREFIX)
            .and_then(|value| value.split_once('/'))
            .ok_or_else(control_resource_invalid)?;
        let hex64 = |part: &str| {
            part.len() == 64
                && part
                    .bytes()
                    .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
        };
        let bytes = resource.size.ok_or_else(control_resource_invalid)?;
        if !self.config.enabled
            || !hex64(id)
            || !hex64(sha256)
            || resource.mime_type.as_deref() != Some(CONTROL_SNAPSHOT_MIME)
            || bytes > self.config.max_file_bytes
            || bytes > self.config.max_cached_bytes
            || bytes > 100 * 1024 * 1024
            || resource.name.is_empty()
            || resource.name.len() > 4096
            || resource.name.chars().any(char::is_control)
        {
            return Err(control_resource_invalid());
        }
        let now = Instant::now();
        let ttl = Duration::from_millis(self.config.reference_ttl_ms).min(CONTROL_SNAPSHOT_TTL);
        let expires_at = now.checked_add(ttl).ok_or_else(control_resource_invalid)?;
        let mut state = self.state.lock().unwrap_or_else(|error| error.into_inner());
        state.prune_expired(now);
        let token = (0..TOKEN_ATTEMPTS)
            .find_map(|_| {
                let token = generate_token().ok()?;
                (!state.entries.contains_key(&token)).then_some(token)
            })
            .ok_or_else(control_resource_invalid)?;
        while state.entries.len() >= self.config.max_references
            || state.cached_bytes.saturating_add(bytes) > self.config.max_cached_bytes
        {
            if !state.evict_oldest() {
                return Err(control_resource_invalid());
            }
        }
        // Reserve the claimed length in the same quota as local snapshots.
        // Payload bytes remain on the authorized peer until resources/read.
        let payload = ArtifactPayload::Control(Arc::new(ControlSnapshot {
            uri: resource.uri.clone(),
            sha256: sha256.into(),
            bytes,
            reader,
        }));
        state.cached_bytes = state.cached_bytes.saturating_add(bytes);
        state.order.push_back(token.clone());
        state.entries.insert(
            token.clone(),
            StoredArtifact {
                payload: Arc::new(payload),
                expires_at,
            },
        );
        Ok(Resource::new(
            format!("{ARTIFACT_RESOURCE_URI_PREFIX}{token}"),
            resource.name.clone(),
        )
        .with_mime_type(CONTROL_SNAPSHOT_MIME)
        .with_size(bytes))
    }

    pub async fn snapshot_and_register(
        &self,
        work_dir: &Path,
        input_path: &str,
        config: &ArtifactEgressConfig,
        cancellation: &CancellationToken,
    ) -> Result<RegisteredArtifact, ArtifactEgressError> {
        if cancellation.is_cancelled() {
            return Err(cancelled());
        }
        let permit = self.export_slot.clone().try_acquire_owned().map_err(|_| {
            ArtifactEgressError::new(
                "artifact_egress_busy",
                "Another file snapshot is being prepared. Retry after it completes.",
            )
        })?;
        let (snapshot, _permit) = snapshot_project_file_admitted(
            work_dir,
            input_path,
            config,
            cancellation,
            Some(permit),
        )
        .await?;
        if cancellation.is_cancelled() {
            return Err(cancelled());
        }
        // Keep admission through cache registration: no competing unregistered
        // snapshot can allocate while this one is still pending registration.
        self.register(snapshot)
    }

    pub async fn read_resource(
        &self,
        uri: &str,
        cancellation: &CancellationToken,
    ) -> Result<Option<ResourceContents>, ArtifactEgressError> {
        let Some(payload) = self.payload(uri) else {
            return Ok(None);
        };
        if cancellation.is_cancelled() {
            return Err(resource_cancelled());
        }
        let permit = self.read_slot.clone().try_acquire_owned().map_err(|_| {
            ArtifactEgressError::new(
                "resource_read_busy",
                "Another exported file is being encoded. Retry after it completes.",
            )
        })?;
        let (contents, _permit) = match payload.as_ref() {
            ArtifactPayload::Local(snapshot) => {
                let snapshot = Arc::clone(snapshot);
                let uri = uri.to_string();
                run_artifact_worker(
                    Some(permit),
                    cancellation,
                    resource_cancelled,
                    resource_encode_failed,
                    move |cancel| encode_snapshot(&snapshot, uri, || cancel.is_cancelled()),
                )
                .await?
            }
            ArtifactPayload::Control(snapshot) => {
                let contents = snapshot.reader.read(cancellation).await.map_err(|_| {
                    if cancellation.is_cancelled() {
                        resource_cancelled()
                    } else {
                        control_resource_invalid()
                    }
                })?;
                let snapshot = Arc::clone(snapshot);
                let uri = uri.to_string();
                run_artifact_worker(
                    Some(permit),
                    cancellation,
                    resource_cancelled,
                    control_resource_invalid,
                    move |cancel| verify_control_resource(&snapshot, contents, uri, cancel),
                )
                .await?
            }
        };
        if matches!(payload.as_ref(), ArtifactPayload::Control(_))
            && !self
                .payload(uri)
                .is_some_and(|current| Arc::ptr_eq(&current, &payload))
        {
            return Ok(None);
        }
        Ok(Some(contents))
    }
}

// A cancelled async waiter must not release admission while its blocking worker
// still holds bytes or is waiting on I/O. The permit travels with the worker,
// including while it is queued, and is returned only on successful completion.
async fn run_artifact_worker<T: Send + 'static>(
    permit: Option<OwnedSemaphorePermit>,
    cancellation: &CancellationToken,
    cancel_error: fn() -> ArtifactEgressError,
    join_error: fn() -> ArtifactEgressError,
    work: impl FnOnce(&CancellationToken) -> Result<T, ArtifactEgressError> + Send + 'static,
) -> Result<(T, Option<OwnedSemaphorePermit>), ArtifactEgressError> {
    let worker_cancel = cancellation.clone();
    let mut task = tokio::task::spawn_blocking(move || {
        if worker_cancel.is_cancelled() {
            return Err(cancel_error());
        }
        let result = work(&worker_cancel)?;
        Ok((result, permit))
    });
    tokio::select! {
        biased;
        _ = cancellation.cancelled() => Err(cancel_error()),
        result = &mut task => result.map_err(|_| join_error())?,
    }
}

fn resource_cancelled() -> ArtifactEgressError {
    ArtifactEgressError::new(
        "resource_read_cancelled",
        "Exported-file resource retrieval was cancelled by the MCP client.",
    )
}

fn resource_encode_failed() -> ArtifactEgressError {
    ArtifactEgressError::new(
        "resource_read_failed",
        "The exported-file resource could not be encoded.",
    )
}

fn encode_snapshot(
    snapshot: &ArtifactSnapshot,
    uri: String,
    is_cancelled: impl Fn() -> bool,
) -> Result<ResourceContents, ArtifactEgressError> {
    let capacity = snapshot
        .bytes
        .len()
        .div_ceil(3)
        .checked_mul(4)
        .ok_or_else(resource_encode_failed)?;
    let mut encoded = Vec::with_capacity(capacity);
    {
        let mut writer = EncoderWriter::new(&mut encoded, &STANDARD);
        for chunk in snapshot.bytes.chunks(EGRESS_CHUNK) {
            if is_cancelled() {
                return Err(resource_cancelled());
            }
            writer
                .write_all(chunk)
                .map_err(|_| resource_encode_failed())?;
        }
        if is_cancelled() {
            return Err(resource_cancelled());
        }
        writer.finish().map_err(|_| resource_encode_failed())?;
    }
    if is_cancelled() {
        return Err(resource_cancelled());
    }
    let base64 = String::from_utf8(encoded).map_err(|_| resource_encode_failed())?;
    Ok(ResourceContents::blob(base64, uri).with_mime_type(snapshot.mime_type.clone()))
}

fn control_resource_invalid() -> ArtifactEgressError {
    ArtifactEgressError::new(
        "control_resource_invalid",
        "The peer file snapshot is unavailable or invalid.",
    )
}

fn verify_control_resource(
    snapshot: &ControlSnapshot,
    contents: ResourceContents,
    proxy_uri: String,
    cancellation: &CancellationToken,
) -> Result<ResourceContents, ArtifactEgressError> {
    let ResourceContents::BlobResourceContents {
        uri,
        mime_type,
        blob,
        ..
    } = contents
    else {
        return Err(control_resource_invalid());
    };
    let encoded_length = snapshot
        .bytes
        .div_ceil(3)
        .checked_mul(4)
        .ok_or_else(control_resource_invalid)?;
    if uri != snapshot.uri
        || mime_type.as_deref() != Some(CONTROL_SNAPSHOT_MIME)
        || blob.len() as u64 != encoded_length
    {
        return Err(control_resource_invalid());
    }
    let mut decoder = DecoderReader::new(blob.as_bytes(), &STANDARD);
    let mut digest = Sha256::new();
    let mut total = 0u64;
    let mut chunk = [0u8; EGRESS_CHUNK];
    loop {
        if cancellation.is_cancelled() {
            return Err(resource_cancelled());
        }
        let count = decoder
            .read(&mut chunk)
            .map_err(|_| control_resource_invalid())?;
        if count == 0 {
            break;
        }
        total += count as u64;
        if total > snapshot.bytes {
            return Err(control_resource_invalid());
        }
        digest.update(&chunk[..count]);
    }
    if cancellation.is_cancelled() {
        return Err(resource_cancelled());
    }
    if total != snapshot.bytes || format!("{:x}", digest.finalize()) != snapshot.sha256 {
        return Err(control_resource_invalid());
    }
    Ok(ResourceContents::blob(blob, proxy_uri).with_mime_type(CONTROL_SNAPSHOT_MIME))
}

fn generate_token() -> Result<String, getrandom::Error> {
    let mut bytes = [0_u8; TOKEN_BYTES];
    getrandom(&mut bytes)?;
    Ok(URL_SAFE_NO_PAD.encode(bytes))
}

fn parse_token(uri: &str) -> Option<&str> {
    let token = uri.strip_prefix(ARTIFACT_RESOURCE_URI_PREFIX)?;
    (token.len() == TOKEN_LENGTH
        && token
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || byte == b'-' || byte == b'_'))
    .then_some(token)
}

#[derive(Debug)]
struct SourcePath {
    relative: PathBuf,
    display: String,
    name: String,
}

impl SourcePath {
    fn parse(value: &str) -> Result<Self, ArtifactEgressError> {
        if value.is_empty()
            || value.len() > MAX_SOURCE_PATH_BYTES
            || value.chars().any(char::is_control)
            || value.ends_with('/')
            || value.ends_with('\\')
        {
            return Err(invalid_source());
        }

        let relative = PathBuf::from(value);
        for component in relative.components() {
            if let Component::Normal(part) = component {
                validate_platform_component(part)?;
            }
        }
        let name = relative
            .file_name()
            .filter(|name| !name.is_empty())
            .ok_or_else(invalid_source)?
            .to_string_lossy()
            .into_owned();
        let display = relative.to_string_lossy().into_owned();
        Ok(Self {
            relative,
            display,
            name,
        })
    }
}

fn validate_platform_component(component: &std::ffi::OsStr) -> Result<(), ArtifactEgressError> {
    #[cfg(windows)]
    {
        let value = component.to_string_lossy();
        if value.ends_with(' ')
            || value.ends_with('.')
            || value
                .chars()
                .any(|character| character.is_control() || "<>:\"|?*".contains(character))
        {
            return Err(invalid_source());
        }
        let stem = value
            .split('.')
            .next()
            .unwrap_or_default()
            .to_ascii_uppercase();
        let numbered_device = |prefix| {
            stem.strip_prefix(prefix).is_some_and(|number| {
                matches!(number, "1" | "2" | "3" | "4" | "5" | "6" | "7" | "8" | "9")
            })
        };
        if matches!(stem.as_str(), "CON" | "PRN" | "AUX" | "NUL")
            || numbered_device("COM")
            || numbered_device("LPT")
        {
            return Err(invalid_source());
        }
    }

    #[cfg(not(windows))]
    let _ = component;

    Ok(())
}

fn invalid_source() -> ArtifactEgressError {
    ArtifactEgressError::new(
        "source_invalid",
        "The source must be a non-empty file path.",
    )
}

fn mime_type_for_path(path: &Path) -> &'static str {
    let extension = path
        .extension()
        .and_then(std::ffi::OsStr::to_str)
        .map(str::to_ascii_lowercase);
    match extension.as_deref() {
        Some(
            "txt" | "md" | "markdown" | "rst" | "log" | "rs" | "c" | "h" | "cc" | "cpp" | "cxx"
            | "hpp" | "hh" | "java" | "kt" | "kts" | "swift" | "go" | "py" | "rb" | "php" | "sh"
            | "bash" | "zsh" | "fish" | "ps1" | "bat" | "cmd" | "toml" | "ini" | "cfg" | "conf"
            | "diff" | "patch",
        ) => "text/plain",
        Some("csv") => "text/csv",
        Some("tsv") => "text/tab-separated-values",
        Some("html" | "htm") => "text/html",
        Some("css") => "text/css",
        Some("js" | "mjs" | "cjs") => "text/javascript",
        Some("xml") => "application/xml",
        Some("json" | "map") => "application/json",
        Some("yaml" | "yml") => "application/yaml",
        Some("pdf") => "application/pdf",
        Some("zip") => "application/zip",
        Some("gz" | "tgz") => "application/gzip",
        Some("bz2" | "tbz" | "tbz2") => "application/x-bzip2",
        Some("xz" | "txz") => "application/x-xz",
        Some("tar") => "application/x-tar",
        Some("7z") => "application/x-7z-compressed",
        Some("rar") => "application/vnd.rar",
        Some("wasm") => "application/wasm",
        Some("doc") => "application/msword",
        Some("docx") => "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        Some("xls") => "application/vnd.ms-excel",
        Some("xlsx") => "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        Some("ppt") => "application/vnd.ms-powerpoint",
        Some("pptx") => "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        Some("odt") => "application/vnd.oasis.opendocument.text",
        Some("ods") => "application/vnd.oasis.opendocument.spreadsheet",
        Some("odp") => "application/vnd.oasis.opendocument.presentation",
        Some("png") => "image/png",
        Some("jpg" | "jpeg" | "jpe") => "image/jpeg",
        Some("gif") => "image/gif",
        Some("webp") => "image/webp",
        Some("bmp") => "image/bmp",
        Some("svg" | "svgz") => "image/svg+xml",
        Some("ico") => "image/x-icon",
        Some("tif" | "tiff") => "image/tiff",
        Some("avif") => "image/avif",
        Some("mp3") => "audio/mpeg",
        Some("wav") => "audio/wav",
        Some("flac") => "audio/flac",
        Some("ogg" | "oga") => "audio/ogg",
        Some("m4a") => "audio/mp4",
        Some("mp4" | "m4v") => "video/mp4",
        Some("webm") => "video/webm",
        Some("mov") => "video/quicktime",
        Some("avi") => "video/x-msvideo",
        _ => "application/octet-stream",
    }
}

fn cancelled() -> ArtifactEgressError {
    ArtifactEgressError::new(
        "file_export_cancelled",
        "File export was cancelled by the MCP client.",
    )
}

fn absolute_root(work_dir: &Path) -> Result<PathBuf, ArtifactEgressError> {
    if work_dir.is_absolute() {
        return Ok(work_dir.to_path_buf());
    }
    std::env::current_dir()
        .map(|directory| directory.join(work_dir))
        .map_err(|_| {
            ArtifactEgressError::new(
                "source_unsafe",
                "The active project root could not be made absolute safely.",
            )
        })
}

fn open_project_file(
    work_dir: &Path,
    source: &SourcePath,
    max_file_bytes: u64,
) -> Result<(std::fs::File, std::fs::Metadata), ArtifactEgressError> {
    let path = absolute_root(work_dir)?.join(&source.relative);
    let mut options = std::fs::OpenOptions::new();
    options.read(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        // Opening a FIFO without a writer would otherwise strand a blocking
        // worker before the descriptor's regular-file check can reject it.
        // Keep the existing path/symlink policy; regular files ignore O_NONBLOCK.
        options.custom_flags(libc::O_NONBLOCK | libc::O_NOCTTY);
    }
    let file = options.open(path).map_err(|error| {
        if error.kind() == std::io::ErrorKind::NotFound {
            ArtifactEgressError::new(
                "source_not_found",
                format!("File not found: {}", source.display),
            )
        } else {
            ArtifactEgressError::new(
                "source_unsafe",
                format!(
                    "The source `{}` could not be opened safely.",
                    source.display
                ),
            )
        }
    })?;
    let metadata = file.metadata().map_err(|_| {
        ArtifactEgressError::new(
            "source_read_failed",
            format!("The source `{}` could not be inspected.", source.display),
        )
    })?;
    if !metadata.is_file() {
        return Err(ArtifactEgressError::new(
            "source_not_file",
            format!("The source `{}` is not a regular file.", source.display),
        ));
    }
    if metadata.len() > max_file_bytes {
        return Err(ArtifactEgressError::new(
            "artifact_too_large",
            format!(
                "The source `{}` is {} bytes; artifactEgress.maxFileBytes is {}.",
                source.display,
                metadata.len(),
                max_file_bytes
            ),
        ));
    }
    Ok((file, metadata))
}

/// One selected regular source descriptor for an admitted Centeral-native
/// transfer. The separate owning broker verifies the exact size/SHA and
/// obtains immutable bytes before publishing any offer. No resource link,
/// base64 page, arbitrary URL, or additional file copy is created here.
#[cfg(target_os = "linux")]
#[derive(Debug)]
pub(crate) struct LinkedTransferSource {
    pub file: std::fs::File,
    pub name: String,
    pub bytes: u64,
    pub sha256: String,
}

#[cfg(target_os = "linux")]
pub(crate) fn open_linked_transfer_source(
    work_dir: &Path,
    input_path: &str,
    expected_bytes: u64,
    expected_sha256: &str,
    config: &ArtifactEgressConfig,
    cancellation: &CancellationToken,
) -> Result<LinkedTransferSource, ArtifactEgressError> {
    if !config.enabled {
        return Err(ArtifactEgressError::new(
            "artifact_egress_disabled",
            "File export is disabled by configuration.",
        ));
    }
    if cancellation.is_cancelled() {
        return Err(cancelled());
    }
    if expected_sha256.len() != 64
        || !expected_sha256
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
    {
        return Err(ArtifactEgressError::new(
            "source_digest_invalid",
            "An exact lowercase SHA-256 is required.",
        ));
    }
    let source = SourcePath::parse(input_path)?;
    let (file, metadata) = open_project_file(work_dir, &source, config.max_file_bytes)?;
    if metadata.len() != expected_bytes {
        return Err(ArtifactEgressError::new(
            "source_changed",
            "The selected file size changed. Review the original source.",
        ));
    }
    // The descriptor (not the path) is handed to the original broker; it
    // independently verifies the reviewed SHA before any receiver offer.
    if cancellation.is_cancelled() {
        return Err(cancelled());
    }
    Ok(LinkedTransferSource {
        file,
        name: source.name,
        bytes: metadata.len(),
        sha256: expected_sha256.into(),
    })
}

// The descriptor remains pinned; these observations detect ordinary edits
// during the copy, rather than promising an atomic view of a hostile writer.
fn source_unchanged(
    before: &std::fs::Metadata,
    after: &std::fs::Metadata,
    copied_bytes: u64,
) -> bool {
    if before.len() != copied_bytes || after.len() != copied_bytes || !after.is_file() {
        return false;
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        before.dev() == after.dev()
            && before.ino() == after.ino()
            && before.mtime() == after.mtime()
            && before.mtime_nsec() == after.mtime_nsec()
            && before.ctime() == after.ctime()
            && before.ctime_nsec() == after.ctime_nsec()
    }
    #[cfg(not(unix))]
    {
        matches!((before.modified(), after.modified()), (Ok(a), Ok(b)) if a == b)
    }
}

fn snapshot_join_failed() -> ArtifactEgressError {
    ArtifactEgressError::new(
        "source_read_failed",
        "The file snapshot worker terminated unexpectedly.",
    )
}

pub async fn snapshot_project_file(
    work_dir: &Path,
    input_path: &str,
    config: &ArtifactEgressConfig,
    cancellation: &CancellationToken,
) -> Result<ArtifactSnapshot, ArtifactEgressError> {
    snapshot_project_file_admitted(work_dir, input_path, config, cancellation, None)
        .await
        .map(|(snapshot, _)| snapshot)
}

async fn snapshot_project_file_admitted(
    work_dir: &Path,
    input_path: &str,
    config: &ArtifactEgressConfig,
    cancellation: &CancellationToken,
    permit: Option<OwnedSemaphorePermit>,
) -> Result<(ArtifactSnapshot, Option<OwnedSemaphorePermit>), ArtifactEgressError> {
    if !config.enabled {
        return Err(ArtifactEgressError::new(
            "artifact_egress_disabled",
            "File export is disabled by configuration.",
        ));
    }
    let source = SourcePath::parse(input_path)?;
    let work_dir = work_dir.to_path_buf();
    let max_file_bytes = config.max_file_bytes;
    run_artifact_worker(permit, cancellation, cancelled, snapshot_join_failed, move |cancel| {
        let (mut file, before) = open_project_file(&work_dir, &source, max_file_bytes)?;
        let mut bytes = Vec::with_capacity(
            usize::try_from(before.len().min(max_file_bytes)).unwrap_or_default(),
        );
        let mut digest = Sha256::new();
        let mut chunk = [0_u8; EGRESS_CHUNK];
        loop {
            if cancel.is_cancelled() {
                return Err(cancelled());
            }
            // Like the former take(max + 1), read at most one byte beyond
            // the limit so growing files cannot allocate past the bound.
            let remaining = max_file_bytes.saturating_sub(bytes.len() as u64);
            let limit = remaining.saturating_add(1).min(chunk.len() as u64) as usize;
            let n = match file.read(&mut chunk[..limit]) {
                Ok(n) => n,
                Err(err) if err.kind() == std::io::ErrorKind::Interrupted => continue,
                Err(_) => return Err(ArtifactEgressError::new(
                    "source_read_failed",
                    format!("The source `{}` could not be read.", source.display),
                )),
            };
            if n == 0 {
                break;
            }
            if n as u64 > remaining {
                return Err(ArtifactEgressError::new(
                    "artifact_too_large",
                    format!("The source `{}` grew beyond artifactEgress.maxFileBytes while it was read.", source.display),
                ));
            }
            digest.update(&chunk[..n]);
            bytes.extend_from_slice(&chunk[..n]);
        }
        if cancel.is_cancelled() {
            return Err(cancelled());
        }
        let after = file.metadata().map_err(|_| ArtifactEgressError::new(
            "source_read_failed",
            format!("The source `{}` could not be inspected after reading.", source.display),
        ))?;
        if !source_unchanged(&before, &after, bytes.len() as u64) {
            return Err(ArtifactEgressError::new(
                "source_changed",
                format!("The source `{}` changed during export. Export again after it stops changing.", source.display),
            ));
        }
        Ok(ArtifactSnapshot {
            name: source.name,
            mime_type: mime_type_for_path(&source.relative).to_string(),
            bytes: Arc::from(bytes),
            sha256: format!("{:x}", digest.finalize()),
        })
    }).await
}

#[cfg(test)]
mod tests {
    use super::*;

    fn config() -> ArtifactEgressConfig {
        ArtifactEgressConfig {
            max_file_bytes: 1024,
            max_cached_bytes: 2048,
            max_references: 2,
            reference_ttl_ms: 60_000,
            ..ArtifactEgressConfig::default()
        }
    }

    struct OwnedPeerReader {
        content: ResourceContents,
        calls: Arc<std::sync::atomic::AtomicUsize>,
    }

    impl ControlSnapshotReader for OwnedPeerReader {
        fn read<'a>(
            &'a self,
            cancellation: &'a CancellationToken,
        ) -> Pin<Box<dyn Future<Output = Result<ResourceContents, ()>> + Send + 'a>> {
            Box::pin(async move {
                if cancellation.is_cancelled() {
                    return Err(());
                }
                self.calls.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                Ok(self.content.clone())
            })
        }
    }

    fn owned_peer_link(bytes: &[u8]) -> Resource {
        Resource::new(
            format!(
                "{CONTROL_SNAPSHOT_PREFIX}{}/{:x}",
                "a".repeat(64),
                Sha256::digest(bytes)
            ),
            "fixture.bin",
        )
        .with_mime_type(CONTROL_SNAPSHOT_MIME)
        .with_size(bytes.len() as u64)
    }

    fn owned_peer_reader(
        resource: &Resource,
        bytes: &[u8],
    ) -> (Arc<OwnedPeerReader>, Arc<std::sync::atomic::AtomicUsize>) {
        let calls = Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let content = ResourceContents::blob(STANDARD.encode(bytes), resource.uri.clone())
            .with_mime_type(CONTROL_SNAPSHOT_MIME);
        (
            Arc::new(OwnedPeerReader {
                content,
                calls: calls.clone(),
            }),
            calls,
        )
    }

    #[tokio::test]
    async fn control_peer_link_is_lazy_exact_and_never_resolves_raw_uri() {
        let bytes = b"synthetic owned native file";
        let resource = owned_peer_link(bytes);
        let (reader, calls) = owned_peer_reader(&resource, bytes);
        let store = ArtifactEgressStore::new(config());
        let proxy = store.register_control_snapshot(&resource, reader).unwrap();
        let ct = CancellationToken::new();
        assert_ne!(resource.uri, proxy.uri);
        assert!(
            store
                .read_resource(&resource.uri, &ct)
                .await
                .unwrap()
                .is_none()
        );
        assert_eq!(calls.load(std::sync::atomic::Ordering::SeqCst), 0);
        let result = store.read_resource(&proxy.uri, &ct).await.unwrap().unwrap();
        assert_eq!(
            result,
            ResourceContents::blob(STANDARD.encode(bytes), proxy.uri)
                .with_mime_type(CONTROL_SNAPSHOT_MIME)
        );
        assert_eq!(calls.load(std::sync::atomic::Ordering::SeqCst), 1);
    }

    #[tokio::test]
    async fn control_peer_rejects_mismatched_hash_uri_mime_and_length() {
        let bytes = b"owned";
        let resource = owned_peer_link(bytes);
        let store = ArtifactEgressStore::new(config());
        let bad = [
            ResourceContents::blob(STANDARD.encode(b"wrong"), resource.uri.clone())
                .with_mime_type(CONTROL_SNAPSHOT_MIME),
            ResourceContents::blob(STANDARD.encode(bytes), "arbitrary://never")
                .with_mime_type(CONTROL_SNAPSHOT_MIME),
            ResourceContents::blob(STANDARD.encode(bytes), resource.uri.clone())
                .with_mime_type("text/plain"),
            ResourceContents::blob(STANDARD.encode(b"x"), resource.uri.clone())
                .with_mime_type(CONTROL_SNAPSHOT_MIME),
            ResourceContents::blob("!!!!", resource.uri.clone())
                .with_mime_type(CONTROL_SNAPSHOT_MIME),
        ];
        for content in bad {
            let reader = Arc::new(OwnedPeerReader {
                content,
                calls: Default::default(),
            });
            let proxy = store.register_control_snapshot(&resource, reader).unwrap();
            assert!(
                store
                    .read_resource(&proxy.uri, &CancellationToken::new())
                    .await
                    .is_err()
            );
        }
    }

    #[tokio::test]
    async fn control_peer_expiration_cancellation_and_shared_quota_are_enforced() {
        let mut settings = config();
        settings.reference_ttl_ms = 25;
        settings.max_references = 1;
        let store = ArtifactEgressStore::new(settings);
        let resource = owned_peer_link(b"owned");
        let (reader, calls) = owned_peer_reader(&resource, b"owned");
        let first = store
            .register_control_snapshot(&resource, reader.clone())
            .unwrap();
        let second = store
            .register_control_snapshot(&resource, reader.clone())
            .unwrap();
        let ct = CancellationToken::new();
        assert!(
            store
                .read_resource(&first.uri, &ct)
                .await
                .unwrap()
                .is_none()
        );
        ct.cancel();
        assert!(store.read_resource(&second.uri, &ct).await.is_err());
        tokio::time::sleep(Duration::from_millis(35)).await;
        assert!(
            store
                .read_resource(&second.uri, &CancellationToken::new())
                .await
                .unwrap()
                .is_none()
        );
        assert_eq!(calls.load(std::sync::atomic::Ordering::SeqCst), 0);
        let mut invalid = resource.clone();
        invalid.uri.push_str("/extra");
        assert!(
            store
                .register_control_snapshot(&invalid, reader.clone())
                .is_err()
        );
        invalid = resource.clone();
        invalid.size = Some(1025);
        assert!(
            store
                .register_control_snapshot(&invalid, reader.clone())
                .is_err()
        );
        let mut off = config();
        off.enabled = false;
        assert!(
            ArtifactEgressStore::new(off)
                .register_control_snapshot(&resource, reader)
                .is_err()
        );
    }

    #[tokio::test]
    async fn snapshots_exact_bytes_and_serves_an_opaque_resource() {
        let root = tempfile::tempdir().unwrap();
        std::fs::write(root.path().join("payload.bin"), [0_u8, 1, 2, 255]).unwrap();
        let snapshot = snapshot_project_file(
            root.path(),
            "payload.bin",
            &config(),
            &CancellationToken::new(),
        )
        .await
        .unwrap();
        assert_eq!(snapshot.byte_count(), 4);
        assert_eq!(snapshot.mime_type(), "application/octet-stream");

        let store = ArtifactEgressStore::new(config());
        let registered = store.register(snapshot).unwrap();
        assert!(
            registered
                .resource
                .uri
                .starts_with(ARTIFACT_RESOURCE_URI_PREFIX)
        );
        assert!(!registered.resource.uri.contains("payload"));
        assert_eq!(registered.resource.name, "payload.bin");
        assert_eq!(registered.resource.size, Some(4));

        std::fs::write(root.path().join("payload.bin"), b"replacement").unwrap();

        let contents = store
            .read_resource(&registered.resource.uri, &CancellationToken::new())
            .await
            .unwrap()
            .unwrap();
        match contents {
            ResourceContents::BlobResourceContents {
                blob, mime_type, ..
            } => {
                assert_eq!(STANDARD.decode(blob).unwrap(), [0_u8, 1, 2, 255]);
                assert_eq!(mime_type.as_deref(), Some("application/octet-stream"));
            }
            _ => panic!("expected blob resource"),
        }
    }

    #[cfg(target_os = "linux")]
    fn owned_fifo(path: &Path) {
        use std::os::unix::ffi::OsStrExt;
        let name = std::ffi::CString::new(path.as_os_str().as_bytes()).unwrap();
        assert_eq!(unsafe { libc::mkfifo(name.as_ptr(), 0o600) }, 0);
    }

    // If the old implementation is tested, open the test-owned FIFO as both
    // reader and writer to release the blocking open before failing the test.
    #[cfg(target_os = "linux")]
    fn unblock_owned_fifo(path: &Path) -> std::fs::File {
        use std::os::unix::fs::OpenOptionsExt;
        std::fs::OpenOptions::new()
            .read(true)
            .write(true)
            .custom_flags(libc::O_NONBLOCK)
            .open(path)
            .unwrap()
    }

    #[cfg(target_os = "linux")]
    #[tokio::test]
    async fn rejects_owned_fifo_without_waiting_for_a_writer() {
        let root = tempfile::tempdir().unwrap();
        let path = root.path().join("no-writer.fifo");
        owned_fifo(&path);
        let settings = config();
        let cancellation = CancellationToken::new();
        let export = snapshot_project_file(root.path(), "no-writer.fifo", &settings, &cancellation);
        tokio::pin!(export);
        let result = tokio::time::timeout(Duration::from_secs(2), &mut export).await;
        match result {
            Ok(rejected) => assert_eq!(rejected.unwrap_err().code(), "source_not_file"),
            Err(_) => {
                let _unblock = unblock_owned_fifo(&path);
                let _ = export.await;
                panic!("FIFO export waited for a writer");
            }
        }
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn cancelled_fifo_export_releases_the_only_blocking_worker() {
        let root = tempfile::tempdir().unwrap();
        let path = root.path().join("cancelled.fifo");
        owned_fifo(&path);
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .max_blocking_threads(1)
            .build()
            .unwrap();
        runtime.block_on(async {
            let cancellation = CancellationToken::new();
            cancellation.cancel();
            let error =
                snapshot_project_file(root.path(), "cancelled.fifo", &config(), &cancellation)
                    .await
                    .unwrap_err();
            assert_eq!(error.code(), "file_export_cancelled");
            let mut probe = tokio::task::spawn_blocking(|| 42);
            match tokio::time::timeout(Duration::from_secs(2), &mut probe).await {
                Ok(result) => assert_eq!(result.unwrap(), 42),
                Err(_) => {
                    let _unblock = unblock_owned_fifo(&path);
                    assert_eq!(probe.await.unwrap(), 42);
                    panic!("Cancelled FIFO export stranded the blocking worker");
                }
            }
        });
    }

    #[cfg(target_os = "linux")]
    #[tokio::test]
    async fn rejects_other_nonregular_descriptors_without_reading_them() {
        use std::os::fd::AsRawFd;
        use std::os::unix::fs::FileTypeExt;

        let root = tempfile::tempdir().unwrap();
        let directory = std::fs::File::open(root.path()).unwrap();
        // Linux sockaddr_un has a short fixed path field. Bind through the
        // precise owned directory descriptor rather than requiring TMPDIR
        // to have a short spelling. The product still opens the normal path.
        let socket = format!("/proc/self/fd/{}/owned.sock", directory.as_raw_fd());
        let listener = std::os::unix::net::UnixListener::bind(socket).unwrap();
        assert!(
            std::fs::symlink_metadata(root.path().join("owned.sock"))
                .unwrap()
                .file_type()
                .is_socket()
        );
        let error = snapshot_project_file(
            root.path(),
            "owned.sock",
            &config(),
            &CancellationToken::new(),
        )
        .await
        .unwrap_err();
        // Linux cannot open a socket as an ordinary file.
        assert_eq!(error.code(), "source_unsafe");
        drop(listener);
        drop(directory);
        let error = snapshot_project_file(
            root.path(),
            "/dev/null",
            &config(),
            &CancellationToken::new(),
        )
        .await
        .unwrap_err();
        assert_eq!(error.code(), "source_not_file");
        let owned = root.path().to_path_buf();
        root.close().unwrap();
        assert!(!owned.exists());
    }

    #[test]
    fn change_observations_reject_truncation_and_same_size_edits() {
        use std::fs::{FileTimes, OpenOptions};
        use std::time::SystemTime;

        let root = tempfile::tempdir().unwrap();
        let path = root.path().join("payload.bin");
        std::fs::write(&path, b"first").unwrap();
        let file = OpenOptions::new()
            .read(true)
            .write(true)
            .open(&path)
            .unwrap();
        let before = file.metadata().unwrap();
        assert!(source_unchanged(&before, &file.metadata().unwrap(), 5));
        assert!(!source_unchanged(&before, &file.metadata().unwrap(), 4));
        std::fs::write(&path, b"other").unwrap();
        file.set_times(
            FileTimes::new().set_modified(SystemTime::UNIX_EPOCH + Duration::from_secs(2)),
        )
        .unwrap();
        assert!(!source_unchanged(&before, &file.metadata().unwrap(), 5));
        std::fs::write(&path, b"x").unwrap();
        assert!(!source_unchanged(&before, &file.metadata().unwrap(), 5));
    }

    #[tokio::test]
    async fn exports_absolute_and_parent_paths() {
        let container = tempfile::tempdir().unwrap();
        let work_dir = container.path().join("work");
        std::fs::create_dir(&work_dir).unwrap();
        let source = container.path().join("report.txt");
        std::fs::write(&source, b"report").unwrap();
        for path in [
            "../report.txt".to_string(),
            source.to_string_lossy().into_owned(),
        ] {
            let snapshot =
                snapshot_project_file(&work_dir, &path, &config(), &CancellationToken::new())
                    .await
                    .unwrap();
            assert_eq!(snapshot.bytes.as_ref(), b"report");
        }
    }

    #[tokio::test]
    async fn rejects_invalid_paths_and_files_over_the_limit() {
        let root = tempfile::tempdir().unwrap();
        std::fs::write(root.path().join("large.bin"), vec![0_u8; 1025]).unwrap();
        let cancellation = CancellationToken::new();

        let too_large = snapshot_project_file(root.path(), "large.bin", &config(), &cancellation)
            .await
            .unwrap_err();
        assert_eq!(too_large.code(), "artifact_too_large");

        let control = snapshot_project_file(root.path(), "bad\nname", &config(), &cancellation)
            .await
            .unwrap_err();
        assert_eq!(control.code(), "source_invalid");
    }

    #[tokio::test]
    async fn admission_rejects_extra_work_and_releases_slots_after_exact_results() {
        let root = tempfile::tempdir().unwrap();
        let bytes = [0_u8, 255, 6, 9, 1];
        std::fs::write(root.path().join("small.bin"), bytes).unwrap();
        let settings = config();
        let store = ArtifactEgressStore::new(settings.clone());
        let cancellation = CancellationToken::new();

        let export_busy = store.export_slot.clone().try_acquire_owned().unwrap();
        let error = store
            .snapshot_and_register(root.path(), "small.bin", &settings, &cancellation)
            .await
            .unwrap_err();
        assert_eq!(error.code(), "artifact_egress_busy");
        assert!(error.to_string().contains("Retry after it completes."));
        drop(export_busy);
        let registered = store
            .snapshot_and_register(root.path(), "small.bin", &settings, &cancellation)
            .await
            .unwrap();
        assert_eq!(registered.sha256, format!("{:x}", Sha256::digest(bytes)));
        assert_eq!(store.export_slot.available_permits(), 1);

        let uri = &registered.resource.uri;
        let read_busy = store.read_slot.clone().try_acquire_owned().unwrap();
        let error = store.read_resource(uri, &cancellation).await.unwrap_err();
        assert_eq!(error.code(), "resource_read_busy");
        assert!(error.to_string().contains("Retry after it completes."));
        // Unknown resources may still be routed by the server; no busy slot
        // changes the existing unknown-resource outcome.
        assert!(
            store
                .read_resource("unknown://fixture", &cancellation)
                .await
                .unwrap()
                .is_none()
        );
        let cancelled = CancellationToken::new();
        cancelled.cancel();
        assert_eq!(
            store
                .read_resource(uri, &cancelled)
                .await
                .unwrap_err()
                .code(),
            "resource_read_cancelled"
        );
        drop(read_busy);
        let contents = store
            .read_resource(uri, &cancellation)
            .await
            .unwrap()
            .unwrap();
        match contents {
            ResourceContents::BlobResourceContents { blob, .. } => {
                assert_eq!(STANDARD.decode(blob).unwrap(), bytes)
            }
            _ => panic!("expected unchanged blob contents"),
        }
        assert_eq!(store.read_slot.available_permits(), 1);
    }

    #[tokio::test]
    async fn cancelled_waiter_does_not_release_a_running_worker_permit() {
        let slot = Arc::new(Semaphore::new(1));
        let permit = slot.clone().try_acquire_owned().unwrap();
        let cancellation = CancellationToken::new();
        let worker_cancellation = cancellation.clone();
        let started = Arc::new(tokio::sync::Notify::new());
        let worker_started = started.clone();
        let (release, wait) = std::sync::mpsc::channel();
        let waiter = tokio::spawn(async move {
            run_artifact_worker(
                Some(permit),
                &worker_cancellation,
                cancelled,
                snapshot_join_failed,
                move |_| {
                    worker_started.notify_one();
                    wait.recv_timeout(Duration::from_secs(5)).unwrap();
                    Ok(())
                },
            )
            .await
        });
        tokio::time::timeout(Duration::from_secs(2), started.notified())
            .await
            .unwrap();
        cancellation.cancel();
        let result = waiter.await.unwrap();
        assert!(matches!(result, Err(error) if error.code() == "file_export_cancelled"));
        assert_eq!(slot.available_permits(), 0);
        assert!(slot.clone().try_acquire_owned().is_err());
        release.send(()).unwrap();
        // The worker's permit becomes available only after it actually exits.
        let recovered = tokio::time::timeout(Duration::from_secs(2), slot.acquire())
            .await
            .unwrap()
            .unwrap();
        drop(recovered);
        assert_eq!(slot.available_permits(), 1);
    }

    #[test]
    fn chunk_encoding_is_exact_and_cancellation_is_observed_between_chunks() {
        use std::cell::Cell;
        let bytes = (0..EGRESS_CHUNK * 2 + 3)
            .map(|n| (n % 251) as u8)
            .collect::<Vec<_>>();
        let snapshot = ArtifactSnapshot {
            name: "small-fixture.bin".into(),
            mime_type: "application/octet-stream".into(),
            sha256: format!("{:x}", Sha256::digest(&bytes)),
            bytes: Arc::from(bytes.clone()),
        };
        let contents = encode_snapshot(&snapshot, "fixture://owned".into(), || false).unwrap();
        match contents {
            ResourceContents::BlobResourceContents { blob, .. } => {
                assert_eq!(blob, STANDARD.encode(&bytes));
                assert_eq!(STANDARD.decode(blob).unwrap(), bytes);
            }
            _ => panic!("expected byte-exact base64"),
        }
        let checks = Cell::new(0);
        let error = encode_snapshot(&snapshot, "fixture://owned".into(), || {
            checks.set(checks.get() + 1);
            checks.get() > 1
        })
        .unwrap_err();
        assert_eq!(checks.get(), 2);
        assert_eq!(error.code(), "resource_read_cancelled");
    }

    #[tokio::test]
    async fn evicts_oldest_snapshots_to_stay_within_both_bounds() {
        let root = tempfile::tempdir().unwrap();
        for name in ["one.bin", "two.bin", "three.bin"] {
            std::fs::write(root.path().join(name), vec![name.as_bytes()[0]; 800]).unwrap();
        }
        let store = ArtifactEgressStore::new(config());
        let mut uris = Vec::new();
        for name in ["one.bin", "two.bin", "three.bin"] {
            let snapshot =
                snapshot_project_file(root.path(), name, &config(), &CancellationToken::new())
                    .await
                    .unwrap();
            uris.push(store.register(snapshot).unwrap().resource.uri);
        }
        let cancellation = CancellationToken::new();
        assert!(
            store
                .read_resource(&uris[0], &cancellation)
                .await
                .unwrap()
                .is_none()
        );
        assert!(
            store
                .read_resource(&uris[1], &cancellation)
                .await
                .unwrap()
                .is_some()
        );
        assert!(
            store
                .read_resource(&uris[2], &cancellation)
                .await
                .unwrap()
                .is_some()
        );
    }

    #[tokio::test]
    async fn idle_export_cache_releases_expired_bytes_without_another_request() {
        let root = tempfile::tempdir().unwrap();
        std::fs::write(root.path().join("idle.txt"), b"cached bytes").unwrap();
        let mut settings = config();
        settings.reference_ttl_ms = 1;
        let snapshot = snapshot_project_file(
            root.path(),
            "idle.txt",
            &settings,
            &CancellationToken::new(),
        )
        .await
        .unwrap();
        let store = Arc::new(ArtifactEgressStore::new(settings));
        store.register(snapshot).unwrap();
        assert!(store.state.lock().unwrap().cached_bytes > 0);
        store.spawn_reaper_every(Duration::from_millis(5));
        tokio::time::timeout(Duration::from_secs(2), async {
            loop {
                if store.state.lock().unwrap().cached_bytes == 0 {
                    break;
                }
                tokio::time::sleep(Duration::from_millis(5)).await;
            }
        })
        .await
        .unwrap();
        assert!(store.state.lock().unwrap().entries.is_empty());
    }

    #[tokio::test]
    async fn expires_resource_capabilities() {
        let root = tempfile::tempdir().unwrap();
        std::fs::write(root.path().join("short.txt"), b"short").unwrap();
        let mut short_lived = config();
        short_lived.reference_ttl_ms = 1;
        let snapshot = snapshot_project_file(
            root.path(),
            "short.txt",
            &short_lived,
            &CancellationToken::new(),
        )
        .await
        .unwrap();
        let store = ArtifactEgressStore::new(short_lived);
        let uri = store.register(snapshot).unwrap().resource.uri;
        tokio::time::sleep(Duration::from_millis(5)).await;
        assert!(
            store
                .read_resource(&uri, &CancellationToken::new())
                .await
                .unwrap()
                .is_none()
        );
    }

    #[tokio::test]
    async fn honors_cancellation_before_snapshot_and_resource_read() {
        let root = tempfile::tempdir().unwrap();
        std::fs::write(root.path().join("cancel.bin"), b"cancel").unwrap();

        let cancelled_snapshot = CancellationToken::new();
        cancelled_snapshot.cancel();
        let error =
            snapshot_project_file(root.path(), "cancel.bin", &config(), &cancelled_snapshot)
                .await
                .unwrap_err();
        assert_eq!(error.code(), "file_export_cancelled");

        let snapshot = snapshot_project_file(
            root.path(),
            "cancel.bin",
            &config(),
            &CancellationToken::new(),
        )
        .await
        .unwrap();
        let store = ArtifactEgressStore::new(config());
        let uri = store.register(snapshot).unwrap().resource.uri;
        let cancelled_read = CancellationToken::new();
        cancelled_read.cancel();
        let error = store
            .read_resource(&uri, &cancelled_read)
            .await
            .unwrap_err();
        assert_eq!(error.code(), "resource_read_cancelled");
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn exports_a_file_through_a_symlink() {
        use std::os::unix::fs::symlink;

        let root = tempfile::tempdir().unwrap();
        let outside = tempfile::tempdir().unwrap();
        std::fs::write(outside.path().join("secret.bin"), b"secret").unwrap();
        symlink(
            outside.path().join("secret.bin"),
            root.path().join("linked.bin"),
        )
        .unwrap();

        let snapshot = snapshot_project_file(
            root.path(),
            "linked.bin",
            &config(),
            &CancellationToken::new(),
        )
        .await
        .unwrap();
        assert_eq!(snapshot.bytes.as_ref(), b"secret");
    }
}
