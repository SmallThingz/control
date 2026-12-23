//! Private, single-writer durable OAuth token snapshots. Never store bearer values.
use anyhow::{Context, bail};
use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::{
    collections::HashMap,
    fs::{File, OpenOptions},
    io::{Read, Write},
    path::{Path, PathBuf},
    sync::Mutex,
    time::{SystemTime, UNIX_EPOCH},
};

pub(super) fn now() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}
#[derive(Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Token {
    pub expires: u64,
    pub client_id: String,
    // Strict v1/v2 snapshot rows have no grant linkage. Never reconstruct it from client_id.
    #[serde(skip)]
    pub family: Option<[u8; 32]>,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Entry {
    hash: String,
    expires: u64,
    client_id: String,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Snapshot {
    version: u32,
    origin: String,
    owner_hash: String,
    access: Vec<Entry>,
    refresh: Vec<Entry>,
}
// Parse each version into its own strict structure. Missing/null v2 client IDs
// must never acquire the legacy identity, and v1 cannot smuggle a client field.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct LegacyEntry {
    hash: String,
    expires: u64,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct LegacySnapshot {
    version: u32,
    origin: String,
    owner_hash: String,
    access: Vec<LegacyEntry>,
    refresh: Vec<LegacyEntry>,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct AttendedSnapshot {
    version: u32,
    manual_client_id: String,
    origin: String,
    owner_hash: String,
    access: Vec<Entry>,
    refresh: Vec<Entry>,
}

#[derive(Deserialize)]
struct Version {
    version: u32,
}
fn decode_snapshot(bytes: &[u8], manual_client_id: &str) -> anyhow::Result<Snapshot> {
    let version: Version = serde_json::from_slice(bytes)?;
    match version.version {
        1 => {
            let old: LegacySnapshot = serde_json::from_slice(bytes)?;
            let convert = |entries: Vec<LegacyEntry>| {
                entries
                    .into_iter()
                    .map(|e| Entry {
                        hash: e.hash,
                        expires: e.expires,
                        client_id: super::CLIENT.into(),
                    })
                    .collect()
            };
            Ok(Snapshot {
                version: old.version,
                origin: old.origin,
                owner_hash: old.owner_hash,
                access: convert(old.access),
                refresh: convert(old.refresh),
            })
        }
        2 => Ok(serde_json::from_slice(bytes)?),
        3 => {
            let bound: AttendedSnapshot = serde_json::from_slice(bytes)?;
            if manual_client_id == super::CLIENT || bound.manual_client_id != manual_client_id {
                bail!("OAuth token state client binding mismatch");
            }
            Ok(Snapshot {
                version: bound.version,
                origin: bound.origin,
                owner_hash: bound.owner_hash,
                access: bound.access,
                refresh: bound.refresh,
            })
        }
        _ => bail!("Unsupported OAuth token state version"),
    }
}
fn valid_client(client_id: &str, manual_client_id: &str) -> bool {
    client_id == manual_client_id
        || client_id == super::CLIENT
        || client_id == super::client::CHATGPT_CLIENT_ID
}
pub(super) struct DurableStore {
    path: PathBuf,
    origin: String,
    owner_hash: String,
    manual_client_id: String,
    _lock: File,
    committed_hash: Mutex<Option<[u8; 32]>>,
}
fn private_parent(path: &Path) -> anyhow::Result<&Path> {
    let parent = path
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .context("OAuth token state needs an absolute path")?;
    if !path.is_absolute() {
        bail!("OAuth token state needs an absolute path");
    }
    let meta =
        std::fs::symlink_metadata(parent).context("OAuth token state directory unavailable")?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        if !meta.is_dir() || meta.uid() != unsafe { libc::geteuid() } || meta.mode() & 0o077 != 0 {
            bail!(
                "OAuth token state directory must be owned by the running user and private (0700)"
            );
        }
    }
    #[cfg(not(unix))]
    {
        let _ = meta;
        bail!("Private OAuth token storage requires Unix file permissions");
    }
    Ok(parent)
}
fn open_private(path: &Path, create: bool) -> anyhow::Result<File> {
    let mut options = OpenOptions::new();
    options.read(true);
    if create {
        options.write(true).create_new(true);
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options
            .mode(0o600)
            .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK);
    }
    let file = options.open(path)?;
    let meta = file.metadata()?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        if !meta.is_file()
            || meta.uid() != unsafe { libc::geteuid() }
            || meta.mode() & 0o777 != 0o600
            || meta.nlink() != 1
        {
            bail!(
                "OAuth token state must be a private owned regular file (0600), without hard links"
            );
        }
    }
    Ok(file)
}

pub(super) fn owner_key(path: &Path) -> anyhow::Result<zeroize::Zeroizing<String>> {
    private_parent(path)?;
    // Read the same verified descriptor; reject symlinks/FIFOs/hardlinks before reading.
    let file = open_private(path, false).context("Cannot open private OAuth owner key")?;
    let mut key = zeroize::Zeroizing::new(String::new());
    file.take(1025)
        .read_to_string(&mut key)
        .context("Cannot read OAuth owner key")?;
    if key.len() > 1024 {
        bail!("OAuth owner key is too large");
    }
    Ok(key)
}
fn valid_hash(hash: &str) -> bool {
    hash.len() == 43
        && URL_SAFE_NO_PAD
            .decode(hash)
            .is_ok_and(|bytes| bytes.len() == 32 && URL_SAFE_NO_PAD.encode(bytes) == hash)
}
fn entries_to_map(
    entries: Vec<Entry>,
    max_lifetime: u64,
    manual_client_id: &str,
) -> anyhow::Result<HashMap<String, Token>> {
    if entries.len() > 1024 {
        bail!("OAuth token state exceeds token limit");
    }
    let mut result = HashMap::new();
    for entry in entries {
        if !valid_hash(&entry.hash)
            || !valid_client(&entry.client_id, manual_client_id)
            || entry.expires > now().saturating_add(max_lifetime)
            || result
                .insert(
                    entry.hash,
                    Token {
                        expires: entry.expires,
                        client_id: entry.client_id,
                        family: None,
                    },
                )
                .is_some()
        {
            bail!("OAuth token state contains invalid or duplicate records");
        }
    }
    Ok(result)
}
impl DurableStore {
    pub(super) fn open(
        path: PathBuf,
        origin: String,
        owner_hash: String,
        manual_client_id: &str,
    ) -> anyhow::Result<(Self, HashMap<String, Token>, HashMap<String, Token>)> {
        private_parent(&path)?;
        let mut lock_name = path.as_os_str().to_os_string();
        lock_name.push(".lock");
        let lock_path = PathBuf::from(lock_name);
        let lock = match open_private(&lock_path, true) {
            Ok(file) => file,
            Err(error)
                if error
                    .downcast_ref::<std::io::Error>()
                    .is_some_and(|e| e.kind() == std::io::ErrorKind::AlreadyExists) =>
            {
                open_private(&lock_path, false).context("Unsafe OAuth token state lock")?
            }
            Err(_) => bail!("Cannot create private OAuth token state lock"),
        };
        #[cfg(unix)]
        {
            use std::os::fd::AsRawFd;
            if unsafe { libc::flock(lock.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) } != 0 {
                bail!("OAuth token state is already in use or cannot be locked");
            }
        }
        let durable = Self {
            path,
            origin,
            owner_hash,
            manual_client_id: manual_client_id.into(),
            _lock: lock,
            committed_hash: Mutex::new(None),
        };
        let file = match open_private(&durable.path, false) {
            Ok(file) => file,
            Err(error)
                if error
                    .downcast_ref::<std::io::Error>()
                    .is_some_and(|e| e.kind() == std::io::ErrorKind::NotFound) =>
            {
                let empty = HashMap::new();
                durable.save(&empty, &empty)?;
                return Ok((durable, HashMap::new(), HashMap::new()));
            }
            Err(_) => bail!("Unsafe or unreadable OAuth token state; existing file preserved"),
        };
        let mut bytes = Vec::new();
        file.take(512 * 1024 + 1)
            .read_to_end(&mut bytes)
            .context("Cannot read OAuth token state")?;
        if bytes.len() > 512 * 1024 {
            bail!("OAuth token state is too large");
        }
        let snapshot = decode_snapshot(&bytes, manual_client_id)
            .map_err(|_| anyhow::anyhow!("Invalid OAuth token state; existing file preserved"))?;
        if snapshot.origin != durable.origin || snapshot.owner_hash != durable.owner_hash {
            bail!(
                "OAuth token state version, origin or owner binding mismatch; existing file preserved"
            );
        }
        *durable.committed_hash.lock().unwrap() = Some(Sha256::digest(&bytes).into());
        // Unbound versions could only have admitted the fixed public client and CIMD.
        let row_client = if snapshot.version == 3 {
            manual_client_id
        } else {
            super::CLIENT
        };
        let access = entries_to_map(snapshot.access, 3600, row_client)?;
        let refresh = entries_to_map(snapshot.refresh, 30 * 86400, row_client)?;
        if access.keys().any(|hash| refresh.contains_key(hash)) {
            bail!("OAuth token state reuses a hash across token types");
        }
        if snapshot.version == 1 || (snapshot.version == 2 && manual_client_id != super::CLIENT) {
            // Persist only after every legacy record and owner/origin binding passes.
            // Existing atomic save and uncertain-write handling remain authoritative.
            durable.save(&access, &refresh)?;
        }
        Ok((durable, access, refresh))
    }
    pub(super) fn save(
        &self,
        access: &HashMap<String, Token>,
        refresh: &HashMap<String, Token>,
    ) -> anyhow::Result<()> {
        let parent = private_parent(&self.path)?;
        let mut committed_hash = self.committed_hash.lock().unwrap();
        match open_private(&self.path, false) {
            Ok(file) => {
                let mut bytes = Vec::new();
                file.take(512 * 1024 + 1).read_to_end(&mut bytes)?;
                let actual: [u8; 32] = Sha256::digest(&bytes).into();
                if bytes.len() > 512 * 1024 || *committed_hash != Some(actual) {
                    bail!("OAuth token state changed externally; existing file preserved");
                }
            }
            Err(error)
                if error
                    .downcast_ref::<std::io::Error>()
                    .is_some_and(|e| e.kind() == std::io::ErrorKind::NotFound)
                    && committed_hash.is_none() => {}
            Err(_) => bail!("Unsafe OAuth token state destination"),
        }
        let entries = |map: &HashMap<String, Token>| {
            map.iter()
                .map(|(hash, token)| Entry {
                    hash: hash.clone(),
                    expires: token.expires,
                    client_id: token.client_id.clone(),
                })
                .collect()
        };
        if access
            .values()
            .chain(refresh.values())
            .any(|token| !valid_client(&token.client_id, &self.manual_client_id))
        {
            bail!("OAuth token state contains an unrecognized client");
        }
        let snapshot = Snapshot {
            version: 2,
            origin: self.origin.clone(),
            owner_hash: self.owner_hash.clone(),
            access: entries(access),
            refresh: entries(refresh),
        };
        let mut temp =
            tempfile::NamedTempFile::new_in(parent).context("Cannot stage OAuth token state")?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            temp.as_file()
                .set_permissions(std::fs::Permissions::from_mode(0o600))?;
        }
        let encoded = if self.manual_client_id == super::CLIENT {
            serde_json::to_vec(&snapshot)
        } else {
            serde_json::to_vec(&AttendedSnapshot {
                version: 3,
                manual_client_id: self.manual_client_id.clone(),
                origin: snapshot.origin,
                owner_hash: snapshot.owner_hash,
                access: snapshot.access,
                refresh: snapshot.refresh,
            })
        }
        .context("Cannot serialize OAuth token state")?;
        temp.write_all(&encoded)?;
        temp.flush()?;
        temp.as_file()
            .sync_all()
            .context("Cannot sync OAuth token state")?;
        temp.persist(&self.path)
            .map_err(|_| anyhow::anyhow!("Cannot replace OAuth token state"))?;
        File::open(parent)?
            .sync_all()
            .context("Cannot sync OAuth token state directory")?;
        *committed_hash = Some(Sha256::digest(&encoded).into());
        Ok(())
    }
}
