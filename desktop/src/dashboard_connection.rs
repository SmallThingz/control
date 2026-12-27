//! Native dashboard configuration. No provider request or credential is logged or returned.
use crate::openai_tunnel::{validate_runtime_api_key, validate_tunnel_id};
use anyhow::{Context, bail, ensure};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};
use sha2::{Digest, Sha256};
use std::os::unix::fs::{DirBuilderExt, MetadataExt, OpenOptionsExt};
use std::{
    fs,
    io::{self, Read, Write},
    path::{Path, PathBuf},
};
use tempfile::NamedTempFile;
use zeroize::Zeroizing;

const CONFIG_LIMIT: u64 = 1024 * 1024;
const REQUEST_LIMIT: u64 = 96 * 1024;
type Config = Map<String, Value>;

struct Snapshot {
    revision: String,
    config: Config,
    exists: bool,
}

#[derive(Deserialize)]
#[serde(tag = "action", rename_all = "snake_case", deny_unknown_fields)]
enum Request {
    Status {},
    SaveCodex {
        revision: String,
        tunnel_id: String,
        work_dir: String,
        multi_project: bool,
        key: Option<String>,
        replace_legacy_api_key: bool,
        // Exact active provider the user explicitly agreed to replace.
        switch_from: Option<String>,
    },
    #[cfg(target_os = "linux")]
    ActivateNamed {
        revision: String,
        switch_from: String,
        tunnel_id: String,
        origin: String,
    },
}

#[derive(Serialize)]
struct Status {
    revision: String,
    provider: &'static str,
    configured: bool,
    tunnel_id: String,
    work_dir: String,
    multi_project: bool,
    keep_key: bool,
    codex_tunnel_id: String,
    codex_keep_key: bool,
    codex_editable: bool,
    saved_named_id: String,
    saved_named_origin: String,
    legacy_api_key: bool,
    origin: String,
    port: u16,
}

fn uid() -> u32 {
    unsafe { libc::geteuid() }
}

fn check_directory(path: &Path, create: bool, private: bool) -> anyhow::Result<bool> {
    let meta = match fs::symlink_metadata(path) {
        Ok(meta) => meta,
        Err(e) if e.kind() == io::ErrorKind::NotFound && !create => return Ok(false),
        Err(e) if e.kind() == io::ErrorKind::NotFound => {
            // Single-component creation; never follow an unverified parent.
            let mut builder = fs::DirBuilder::new();
            builder.mode(0o700);
            match builder.create(path) {
                Ok(()) => {}
                Err(e) if e.kind() == io::ErrorKind::AlreadyExists => {}
                Err(e) => return Err(e.into()),
            }
            fs::symlink_metadata(path)?
        }
        Err(e) => return Err(e.into()),
    };
    ensure!(
        meta.is_dir() && meta.uid() == uid() && meta.mode() & 0o022 == 0,
        "configuration directory is not an owned directory"
    );
    if private {
        ensure!(
            meta.mode() & 0o077 == 0,
            "credential directory is not private"
        );
    }
    Ok(true)
}

fn config_parent(home: &Path, create: bool) -> anyhow::Result<Option<PathBuf>> {
    ensure!(home.is_absolute(), "invalid home directory");
    ensure!(
        check_directory(home, false, false)?,
        "missing home directory"
    );
    let parent = home.join(".config");
    if !check_directory(&parent, create, false)? {
        return Ok(None);
    }
    let parent = parent.join("control");
    if !check_directory(&parent, create, false)? {
        return Ok(None);
    }
    Ok(Some(parent))
}

fn snapshot(home: &Path) -> anyhow::Result<Snapshot> {
    let missing = || Snapshot {
        revision: "missing".into(),
        config: Config::new(),
        exists: false,
    };
    let Some(parent) = config_parent(home, false)? else {
        return Ok(missing());
    };
    let path = parent.join("control.config.json");
    let file = match fs::OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(&path)
    {
        Ok(file) => file,
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(missing()),
        Err(e) => return Err(e.into()),
    };
    let meta = file.metadata()?;
    ensure!(
        meta.is_file()
            && meta.uid() == uid()
            && meta.mode() & 0o022 == 0
            && meta.len() <= CONFIG_LIMIT,
        "configuration is not an owned bounded regular file"
    );
    let mut bytes = Zeroizing::new(Vec::new());
    (&file).take(CONFIG_LIMIT + 1).read_to_end(&mut bytes)?;
    let after = file.metadata()?;
    let current = fs::symlink_metadata(&path)?;
    let identical = |a: &fs::Metadata, b: &fs::Metadata| {
        (
            a.dev(),
            a.ino(),
            a.mode(),
            a.uid(),
            a.len(),
            a.ctime(),
            a.ctime_nsec(),
        ) == (
            b.dev(),
            b.ino(),
            b.mode(),
            b.uid(),
            b.len(),
            b.ctime(),
            b.ctime_nsec(),
        )
    };
    ensure!(
        bytes.len() as u64 == meta.len() && identical(&meta, &after) && identical(&meta, &current),
        "configuration changed while reading"
    );
    let mut digest = Sha256::new();
    digest.update(meta.dev().to_le_bytes());
    digest.update(meta.ino().to_le_bytes());
    digest.update(meta.ctime().to_le_bytes());
    digest.update(meta.ctime_nsec().to_le_bytes());
    digest.update(bytes.as_slice());
    let config: Config = serde_json::from_slice(&bytes).context("invalid configuration")?;
    Ok(Snapshot {
        revision: format!("{:x}", digest.finalize()),
        config,
        exists: true,
    })
}

fn provider(config: &Config) -> anyhow::Result<&'static str> {
    match config.get("transport") {
        None | Some(Value::Null) => Ok("codex"),
        Some(value) if value.as_str() == Some("codex") => Ok("codex"),
        Some(value) if value.as_str() == Some("cloudflare") => Ok("cloudflare"),
        _ => bail!("unsupported transport"),
    }
}

fn object<'a>(config: &'a Config, key: &str) -> anyhow::Result<Option<&'a Map<String, Value>>> {
    match config.get(key) {
        None | Some(Value::Null) => Ok(None),
        Some(value) => value
            .as_object()
            .map(Some)
            .context("invalid provider configuration"),
    }
}

fn key_reference(tunnel: &Map<String, Value>) -> Option<&str> {
    match tunnel.get("apiKeyRef") {
        None | Some(Value::Null) => Some("env:CONTROL_PLANE_API_KEY"),
        Some(value) => value.as_str().filter(|value| {
            value.strip_prefix("file:").is_some_and(|p| Path::new(p).is_absolute())
                || value.strip_prefix("env:").is_some_and(|p| {
                    let mut chars = p.chars();
                    matches!(chars.next(), Some(first) if first == '_' || first.is_ascii_alphabetic())
                        && chars.all(|ch| ch == '_' || ch.is_ascii_alphanumeric())
                })
        }),
    }
}

fn available_reference(reference: &str) -> bool {
    if let Some(path) = reference.strip_prefix("file:") {
        return fs::metadata(path).is_ok_and(|m| {
            m.is_file() && m.len() > 0 && m.len() <= 64 * 1024 && m.mode() & 0o077 == 0
        });
    }
    // The service's environment may differ from the GUI's. An env reference
    // is only structural and still needs runtime validation, never read here.
    reference.starts_with("env:")
}

fn saved_named_metadata(config: &Config) -> Option<(&str, &str)> {
    let named = config.get("cloudflare")?.as_object()?;
    let id = named.get("tunnelId")?.as_str()?;
    let valid_id = id.len() == 36
        && id.bytes().enumerate().all(|(i, b)| {
            if [8, 13, 18, 23].contains(&i) {
                b == b'-'
            } else {
                b.is_ascii_hexdigit()
            }
        });
    let oauth = named.get("oauth")?.as_object()?;
    let origin = oauth.get("publicOrigin")?.as_str()?;
    let url = url::Url::parse(origin).ok()?;
    let valid_origin = url.scheme() == "https"
        && url.username().is_empty()
        && url.password().is_none()
        && url.port().is_none()
        && url.path() == "/"
        && url.query().is_none()
        && url.fragment().is_none()
        && url.as_str().strip_suffix('/') == Some(origin);
    // Only saved token-file configurations have the same exact native
    // token validation as managed adoption. Legacy manual credentials-file
    // profiles remain untouched; selecting them requires explicit setup.
    let private_refs = [
        named.get("configFile"),
        named.get("tokenFile"),
        oauth.get("ownerKeyFile"),
    ]
    .into_iter()
    .all(|v| {
        v.and_then(Value::as_str)
            .is_some_and(|s| Path::new(s).is_absolute())
    });
    (valid_id && valid_origin && private_refs).then_some((id, origin))
}

fn status(home: &Path, snapshot: &Snapshot) -> anyhow::Result<Status> {
    let config = &snapshot.config;
    let provider = provider(config)?;
    let tunnel = object(
        config,
        if provider == "codex" {
            "openaiTunnel"
        } else {
            "cloudflare"
        },
    )?;
    let id = tunnel
        .and_then(|t| t.get("tunnelId"))
        .and_then(Value::as_str)
        .filter(|id| {
            if provider == "codex" {
                validate_tunnel_id(id).is_ok()
            } else {
                id.len() == 36
                    && id.bytes().enumerate().all(|(i, b)| {
                        if [8, 13, 18, 23].contains(&i) {
                            b == b'-'
                        } else {
                            b.is_ascii_hexdigit()
                        }
                    })
            }
        })
        .unwrap_or("");
    let legacy_api_key = config.get("apiKey").is_some_and(|v| !v.is_null());
    // Expose the inactive Codex *identifier* separately from the active
    // named Cloudflare tunnel. A malformed inactive profile must not hide
    // the currently active provider or its owner approval controls.
    let codex_value = config.get("openaiTunnel");
    let codex = codex_value.and_then(Value::as_object);
    let codex_editable = codex_value.is_none_or(|v| v.is_null() || v.is_object());
    let codex_id = codex
        .and_then(|t| t.get("tunnelId"))
        .and_then(Value::as_str)
        .filter(|id| validate_tunnel_id(id).is_ok())
        .unwrap_or("");
    let codex_keep_key = !codex_id.is_empty()
        && codex
            .and_then(key_reference)
            .is_some_and(available_reference);
    let keep_key = provider == "codex" && codex_keep_key;
    // No secret contents are read to produce this structural status. Runtime health is separate.
    let configured = if provider == "codex" {
        keep_key && !legacy_api_key
    } else {
        tunnel.is_some_and(|t| {
            !id.is_empty()
                && t.get("configFile").is_some_and(Value::is_string)
                && t.get("oauth").is_some_and(Value::is_object)
        })
    };
    let port = match config.get("port") {
        None | Some(Value::Null) => 3000,
        Some(value) => value
            .as_u64()
            .filter(|v| (1..=65535).contains(v))
            .context("invalid service port")? as u16,
    };
    let origin = if provider == "cloudflare" {
        tunnel
            .and_then(|t| t.get("oauth"))
            .and_then(|o| o.get("publicOrigin"))
            .and_then(Value::as_str)
            .filter(|raw| {
                url::Url::parse(raw).is_ok_and(|u| {
                    u.scheme() == "https"
                        && u.username().is_empty()
                        && u.password().is_none()
                        && u.path() == "/"
                        && u.query().is_none()
                        && u.fragment().is_none()
                        && u.as_str().strip_suffix('/') == Some(*raw)
                })
            })
            .unwrap_or("")
            .to_owned()
    } else {
        String::new()
    };
    let (saved_named_id, saved_named_origin) = saved_named_metadata(config).unwrap_or(("", ""));
    Ok(Status {
        revision: snapshot.revision.clone(),
        provider,
        configured,
        tunnel_id: id.to_owned(),
        work_dir: config
            .get("workDir")
            .and_then(Value::as_str)
            .unwrap_or_else(|| home.to_str().unwrap_or(""))
            .to_owned(),
        multi_project: config
            .get("multiProject")
            .and_then(Value::as_bool)
            .unwrap_or(false),
        keep_key,
        codex_tunnel_id: codex_id.to_owned(),
        codex_keep_key,
        codex_editable,
        saved_named_id: saved_named_id.into(),
        saved_named_origin: saved_named_origin.into(),
        legacy_api_key,
        origin,
        port,
    })
}

fn new_key(home: &Path, key: &str) -> anyhow::Result<NamedTempFile> {
    let parent = config_parent(home, true)?
        .context("missing configuration directory")?
        .join("openai-tunnel");
    check_directory(&parent, true, false)?;
    let parent = parent.join("credentials");
    check_directory(&parent, true, true)?;
    let mut file = tempfile::Builder::new()
        .prefix("dashboard-runtime-")
        .tempfile_in(&parent)?;
    // The runtime accepts a key file up to 64 KiB, including its bytes.
    // Do not add a newline that makes a maximum-length valid key unusable.
    file.write_all(key.as_bytes())?;
    file.as_file().sync_all()?;
    Ok(file)
}

fn save_codex(
    home: &Path,
    original: Snapshot,
    revision: &str,
    tunnel_id: &str,
    work_dir: &str,
    multi: bool,
    key: Option<String>,
    replace_legacy: bool,
    switch_from: Option<&str>,
) -> anyhow::Result<()> {
    let key = key.map(Zeroizing::new);
    ensure!(
        original.revision == revision,
        "configuration changed; reload"
    );
    ensure!(
        matches!(
            (provider(&original.config)?, switch_from),
            ("codex", None) | ("cloudflare", Some("cloudflare"))
        ),
        "explicit current provider switch confirmation required"
    );
    ensure!(
        validate_tunnel_id(tunnel_id).is_ok(),
        "invalid tunnel identifier"
    );
    ensure!(
        Path::new(work_dir).is_absolute(),
        "choose an absolute project directory"
    );
    let directory = fs::canonicalize(work_dir).context("invalid project directory")?;
    ensure!(directory.is_dir(), "invalid project directory");
    let directory = directory.to_str().context("non-UTF-8 project directory")?;
    let old_tunnel = object(&original.config, "openaiTunnel")?;
    let old_id = old_tunnel
        .and_then(|t| t.get("tunnelId"))
        .and_then(Value::as_str);
    let existing_ref = old_tunnel.and_then(key_reference);
    if old_id != Some(tunnel_id) {
        ensure!(key.is_some(), "a new tunnel requires a new runtime key");
    }
    if let Some(key) = &key {
        ensure!(
            validate_runtime_api_key(key.trim()).is_ok(),
            "invalid runtime key"
        );
    } else {
        ensure!(
            existing_ref.is_some_and(available_reference),
            "no available existing runtime key reference"
        );
    }
    let had_legacy = original.config.get("apiKey").is_some_and(|v| !v.is_null());
    ensure!(
        !had_legacy || replace_legacy,
        "explicit confirmation required to remove legacy API key"
    );
    if let Some(value) = original
        .config
        .get("conversationAuthToken")
        .filter(|v| !v.is_null())
    {
        let token = value
            .as_str()
            .context("invalid conversation authorization")?;
        ensure!(
            crate::conversation_auth::validate_conversation_auth_token(token).is_ok(),
            "invalid conversation authorization"
        );
    }
    let mut next = original.config.clone();
    let mut tunnel = old_tunnel.cloned().unwrap_or_default();
    let staged_key = if let Some(key) = &key {
        Some(new_key(home, key.trim())?)
    } else {
        None
    };
    let reference = match &staged_key {
        Some(file) => format!("file:{}", file.path().to_str().context("invalid key path")?),
        None => existing_ref.context("missing key reference")?.to_owned(),
    };
    if old_id != Some(tunnel_id) {
        tunnel.remove("organizationId");
    }
    tunnel.insert("tunnelId".into(), Value::String(tunnel_id.into()));
    if staged_key.is_some() || old_tunnel.is_none() {
        tunnel.insert("apiKeyRef".into(), Value::String(reference));
    }
    next.insert("openaiTunnel".into(), Value::Object(tunnel));
    next.insert("transport".into(), Value::String("codex".into()));
    next.insert("workDir".into(), Value::String(directory.into()));
    next.insert("multiProject".into(), Value::Bool(multi));
    if had_legacy {
        next.remove("apiKey");
    }
    if next == original.config {
        return Ok(());
    }
    let parent = config_parent(home, true)?.context("missing configuration directory")?;
    let path = parent.join("control.config.json");
    let mut config = NamedTempFile::new_in(&parent)?;
    let mut bytes = Zeroizing::new(serde_json::to_vec_pretty(&next)?);
    bytes.push(b'\n');
    ensure!(
        bytes.len() as u64 <= CONFIG_LIMIT,
        "configuration too large"
    );
    config.write_all(&bytes)?;
    config.as_file().sync_all()?;
    // Qt holds its established configuration lock during the request. Recheck
    // the file identity and bytes as well, so a stale GUI never overwrites them.
    ensure!(
        snapshot(home)?.revision == original.revision,
        "configuration changed; reload"
    );
    if let Some(key) = staged_key {
        // Keep the new independent key before publishing its reference. Never
        // overwrite or delete an existing key, including on uncertain commit.
        let key_parent = key
            .path()
            .parent()
            .context("missing key parent")?
            .to_owned();
        let (_file, _path) = key
            .keep()
            .map_err(|_| anyhow::anyhow!("could not retain runtime key"))?;
        fs::File::open(key_parent)?.sync_all()?;
    }
    ensure!(
        snapshot(home)?.revision == original.revision,
        "configuration changed; reload"
    );
    if original.exists {
        config
            .persist(&path)
            .map_err(|_| anyhow::anyhow!("could not replace configuration"))?;
    } else {
        config
            .persist_noclobber(&path)
            .map_err(|_| anyhow::anyhow!("configuration appeared; reload"))?;
    }
    fs::File::open(parent)?.sync_all()?;
    Ok(())
}

fn handle(home: &Path, request: Request) -> anyhow::Result<Status> {
    match request {
        Request::Status {} => status(home, &snapshot(home)?),
        Request::SaveCodex {
            revision,
            tunnel_id,
            work_dir,
            multi_project,
            key,
            replace_legacy_api_key,
            switch_from,
        } => {
            // Reject a stale selection before even creating the shared lock.
            ensure!(
                snapshot(home)?.revision == revision,
                "configuration changed; reload"
            );
            let parent = config_parent(home, true)?.context("missing configuration directory")?;
            let path = parent.join("control.config.json");
            let _mutation = crate::config_mutation::ConfigMutation::acquire(&path)
                .context("configuration is busy")?;
            let original = snapshot(home)?;
            save_codex(
                home,
                original,
                &revision,
                &tunnel_id,
                &work_dir,
                multi_project,
                key,
                replace_legacy_api_key,
                switch_from.as_deref(),
            )?;
            status(home, &snapshot(home)?)
        }
        #[cfg(target_os = "linux")]
        Request::ActivateNamed {
            revision,
            switch_from,
            tunnel_id,
            origin,
        } => {
            activate_named_at(home, &revision, &switch_from, &tunnel_id, &origin)?;
            status(home, &snapshot(home)?)
        }
    }
}

// The managed worker holds the account certificate only in memory. It passes
// an exact rereviewed named connection here, never the account credential.
#[cfg(target_os = "linux")]
pub(crate) struct ManagedContext {
    pub revision: String,
    pub port: u16,
    pub work_dir: String,
    pub multi_project: bool,
    pub legacy_api_key: bool,
}
#[cfg(target_os = "linux")]
fn managed_context_at(home: &Path, snapshot: &Snapshot) -> anyhow::Result<ManagedContext> {
    let config = &snapshot.config;
    provider(config)?;
    let port = match config.get("port") {
        None | Some(Value::Null) => 3000,
        Some(value) => value
            .as_u64()
            .filter(|n| (1..=65535).contains(n))
            .context("invalid service port")? as u16,
    };
    Ok(ManagedContext {
        revision: snapshot.revision.clone(),
        port,
        work_dir: config
            .get("workDir")
            .and_then(Value::as_str)
            .unwrap_or_else(|| home.to_str().unwrap_or(""))
            .into(),
        multi_project: config
            .get("multiProject")
            .and_then(Value::as_bool)
            .unwrap_or(false),
        legacy_api_key: config.get("apiKey").is_some_and(|v| !v.is_null()),
    })
}
#[cfg(target_os = "linux")]
pub(crate) fn managed_context() -> anyhow::Result<ManagedContext> {
    let home = crate::util::home_dir().context("missing home directory")?;
    managed_context_at(&home, &snapshot(&home)?)
}
#[cfg(target_os = "linux")]
pub(crate) struct ManagedConnection<'a> {
    pub revision: &'a str,
    pub port: u16,
    pub tunnel_id: &'a str,
    pub origin: &'a str,
    pub token: &'a str,
    pub work_dir: &'a str,
    pub multi_project: bool,
    pub replace_legacy: bool,
}
#[cfg(target_os = "linux")]
fn write_new_private(path: &Path, bytes: &[u8]) -> anyhow::Result<()> {
    let mut file = fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW | libc::O_CLOEXEC)
        .open(path)?;
    file.write_all(bytes)?;
    file.sync_all()?;
    Ok(())
}
#[cfg(target_os = "linux")]
fn save_managed_at(home: &Path, choice: ManagedConnection<'_>) -> anyhow::Result<()> {
    let initial = snapshot(home)?;
    ensure!(
        initial.revision == choice.revision,
        "configuration changed; reload"
    );
    let config_parent = config_parent(home, true)?.context("missing configuration directory")?;
    let path = config_parent.join("control.config.json");
    let _mutation = crate::config_mutation::ConfigMutation::acquire(&path)?;
    let current = snapshot(home)?;
    let context = managed_context_at(home, &current)?;
    ensure!(
        context.revision == choice.revision && context.port == choice.port,
        "configuration changed; review the connection again"
    );
    ensure!(
        !context.legacy_api_key || choice.replace_legacy,
        "explicit confirmation required to remove legacy API key"
    );
    ensure!(
        Path::new(choice.work_dir).is_absolute(),
        "choose a project directory"
    );
    let directory = fs::canonicalize(choice.work_dir)?;
    ensure!(directory.is_dir(), "invalid project directory");
    let directory_text = directory.to_str().context("non-UTF-8 project directory")?;
    let origin = url::Url::parse(choice.origin)?;
    ensure!(
        origin.scheme() == "https"
            && origin.as_str().strip_suffix('/') == Some(choice.origin)
            && origin.username().is_empty()
            && origin.password().is_none()
            && origin.port().is_none()
            && origin.query().is_none()
            && origin.fragment().is_none()
            && origin.path() == "/",
        "invalid reviewed origin"
    );
    let hostname = origin.host_str().context("missing reviewed host")?;
    let cloudflare_parent = config_parent.join("cloudflare");
    check_directory(&cloudflare_parent, true, false)?;
    let private = tempfile::Builder::new()
        .prefix("managed-")
        .tempdir_in(&cloudflare_parent)?;
    let manifest = private.path().join("tunnel.yml");
    let token_file = private.path().join("token");
    let mut token = Zeroizing::new(choice.token.as_bytes().to_vec());
    token.push(b'\n');
    write_new_private(&token_file, &token)?;
    let yaml = serde_yaml::to_string(&serde_json::json!({
        "tunnel":choice.tunnel_id,
        "ingress":[{"hostname":hostname,"service":format!("http://127.0.0.1:{}",choice.port)},
                   {"service":"http_status:404"}]
    }))?;
    write_new_private(&manifest, yaml.as_bytes())?;
    let existing_oauth = object(&current.config, "cloudflare")?
        .and_then(|value| value.get("oauth"))
        .and_then(Value::as_object);
    let mut oauth = if existing_oauth
        .and_then(|v| v.get("publicOrigin"))
        .and_then(Value::as_str)
        == Some(choice.origin)
    {
        // Preserve the owner identity, token store and optional client config
        // only when the exact previously configured public origin is retained.
        existing_oauth
            .cloned()
            .context("missing existing owner configuration")?
    } else {
        let mut random = Zeroizing::new([0u8; 32]);
        getrandom::getrandom(&mut *random)
            .map_err(|_| anyhow::anyhow!("owner key generation failed"))?;
        let mut owner_key = Zeroizing::new(String::with_capacity(65));
        for byte in random.iter() {
            use std::fmt::Write as _;
            write!(&mut *owner_key, "{byte:02x}")?;
        }
        owner_key.push('\n');
        let owner = private.path().join("owner.key");
        write_new_private(&owner, owner_key.as_bytes())?;
        let mut oauth = Map::new();
        oauth.insert(
            "ownerKeyFile".into(),
            Value::String(owner.to_str().context("invalid owner path")?.into()),
        );
        oauth
    };
    oauth.insert("publicOrigin".into(), Value::String(choice.origin.into()));
    let provider = serde_json::json!({
        "tunnelId":choice.tunnel_id, "configFile":manifest, "tokenFile":token_file,
        "oauth":oauth,
    });
    let typed: crate::transport::CloudflareConfig = serde_json::from_value(provider.clone())?;
    ensure!(
        typed.oauth.owner_key_file.is_absolute(),
        "invalid owner key reference"
    );
    let owner = crate::oauth::private_key_hash(&typed.oauth.owner_key_file)?;
    if let Some(client) = &typed.oauth.gemini_client {
        ensure!(
            crate::oauth::private_key_hash(&client.secret_file)? != owner,
            "Gemini client secret must differ from owner key"
        );
    }
    let mut runtime = crate::config::default_config(directory.clone());
    runtime.transport = crate::transport::Transport::Cloudflare;
    runtime.port = choice.port;
    runtime.cloudflare = Some(typed);
    // Actual native transport validator: exact named UUID, token identity,
    // loopback ingress, stable HTTPS origin, and deny-by-default fallback.
    crate::transport::validate(&runtime)?;
    let mut next = current.config.clone();
    next.insert("transport".into(), Value::String("cloudflare".into()));
    next.insert("cloudflare".into(), provider);
    next.insert("workDir".into(), Value::String(directory_text.into()));
    next.insert("multiProject".into(), Value::Bool(choice.multi_project));
    if context.legacy_api_key {
        next.remove("apiKey");
    }
    let mut data = Zeroizing::new(serde_json::to_vec_pretty(&next)?);
    data.push(b'\n');
    ensure!(data.len() as u64 <= CONFIG_LIMIT, "configuration too large");
    let mut output = NamedTempFile::new_in(&config_parent)?;
    output.write_all(&data)?;
    output.as_file().sync_all()?;
    ensure!(
        snapshot(home)?.revision == current.revision,
        "configuration changed; review again"
    );
    fs::File::open(private.path())?.sync_all()?;
    let _retained = private.keep();
    fs::File::open(cloudflare_parent)?.sync_all()?;
    // The new private files are deliberately kept if configuration publication
    // becomes uncertain. No prior key, token, or manifest is ever overwritten.
    ensure!(
        snapshot(home)?.revision == current.revision,
        "configuration changed; review again"
    );
    if current.exists {
        output
            .persist(&path)
            .map_err(|_| anyhow::anyhow!("configuration save uncertain"))?;
    } else {
        output
            .persist_noclobber(&path)
            .map_err(|_| anyhow::anyhow!("configuration appeared; reload"))?;
    }
    fs::File::open(config_parent)?.sync_all()?;
    Ok(())
}

#[cfg(target_os = "linux")]
fn private_saved_reference(path: &Path, limit: u64) -> anyhow::Result<()> {
    ensure!(path.is_absolute(), "saved reference must be absolute");
    let meta = fs::symlink_metadata(path)?;
    ensure!(
        meta.is_file()
            && meta.uid() == uid()
            && meta.mode() & 0o077 == 0
            && (1..=limit).contains(&meta.len()),
        "saved reference is unavailable or unsafe"
    );
    Ok(())
}
#[cfg(target_os = "linux")]
fn activate_named_at(
    home: &Path,
    revision: &str,
    switch_from: &str,
    id: &str,
    origin: &str,
) -> anyhow::Result<()> {
    let initial = snapshot(home)?;
    ensure!(
        initial.revision == revision
            && switch_from == "codex"
            && provider(&initial.config)? == "codex",
        "explicit current provider switch confirmation required"
    );
    let parent = config_parent(home, false)?.context("missing configuration directory")?;
    let path = parent.join("control.config.json");
    let _mutation = crate::config_mutation::ConfigMutation::acquire(&path)?;
    let current = snapshot(home)?;
    let context = managed_context_at(home, &current)?;
    ensure!(
        context.revision == revision
            && provider(&current.config)? == "codex"
            && saved_named_metadata(&current.config) == Some((id, origin)),
        "saved connection changed; reload"
    );
    ensure!(
        !context.legacy_api_key,
        "legacy API key requires separate explicit review"
    );
    let named = current
        .config
        .get("cloudflare")
        .context("missing saved named connection")?;
    let typed: crate::transport::CloudflareConfig = serde_json::from_value(named.clone())?;
    let token = typed
        .token_file
        .as_ref()
        .context("missing saved connector token reference")?;
    private_saved_reference(&typed.config_file, 1024 * 1024)?;
    private_saved_reference(token, 64 * 1024)?;
    private_saved_reference(&typed.oauth.owner_key_file, 1024)?;
    if let Some(client) = &typed.oauth.gemini_client {
        private_saved_reference(&client.secret_file, 1024)?;
    }
    ensure!(
        Path::new(&context.work_dir).is_absolute(),
        "invalid project directory"
    );
    let directory = fs::canonicalize(&context.work_dir)?;
    ensure!(directory.is_dir(), "invalid project directory");
    // Use the existing actual native validators on the selected *local*
    // references. They inspect private key/token bytes inside the app without
    // exposing them to the UI, log, pipe or any remote request.
    let owner = crate::oauth::private_key_hash(&typed.oauth.owner_key_file)?;
    if let Some(client) = &typed.oauth.gemini_client {
        ensure!(
            crate::oauth::private_key_hash(&client.secret_file)? != owner,
            "Gemini client secret must differ from owner key"
        );
    }
    let mut runtime = crate::config::default_config(directory);
    runtime.transport = crate::transport::Transport::Cloudflare;
    runtime.port = context.port;
    runtime.cloudflare = Some(typed);
    crate::transport::validate(&runtime)?;
    let mut next = current.config.clone();
    next.insert("transport".into(), Value::String("cloudflare".into()));
    let mut data = Zeroizing::new(serde_json::to_vec_pretty(&next)?);
    data.push(b'\n');
    ensure!(data.len() as u64 <= CONFIG_LIMIT, "configuration too large");
    let mut output = NamedTempFile::new_in(&parent)?;
    output.write_all(&data)?;
    output.as_file().sync_all()?;
    ensure!(
        snapshot(home)?.revision == current.revision,
        "configuration changed; reload"
    );
    output
        .persist(&path)
        .map_err(|_| anyhow::anyhow!("configuration save uncertain"))?;
    fs::File::open(parent)?.sync_all()?;
    Ok(())
}
#[cfg(target_os = "linux")]
pub(crate) fn save_managed(choice: ManagedConnection<'_>) -> anyhow::Result<()> {
    let home = crate::util::home_dir().context("missing home directory")?;
    save_managed_at(&home, choice)
}

/// Fixed service configuration only; input is an inherited private pipe,
/// output is a redacted status or a generic failure. Never launch a service.
pub fn run() -> anyhow::Result<()> {
    let mut bytes = Zeroizing::new(Vec::new());
    io::stdin()
        .lock()
        .take(REQUEST_LIMIT + 1)
        .read_to_end(&mut bytes)?;
    ensure!(bytes.len() as u64 <= REQUEST_LIMIT, "request too large");
    let request = serde_json::from_slice::<Request>(&bytes)
        .map_err(|_| anyhow::anyhow!("invalid request"))?;
    let home = crate::util::home_dir().context("missing home directory")?;
    let status = handle(&home, request)?;
    serde_json::to_writer(io::stdout().lock(), &status)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::os::unix::fs::{PermissionsExt, symlink};

    const TUNNEL: &str = "tunnel_0123456789abcdef0123456789abcdef";
    const OTHER: &str = "tunnel_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    const KEY: &str = "sk-synthetic-runtime_123";

    fn apply(
        home: &Path,
        revision: String,
        id: &str,
        key: Option<&str>,
        replace: bool,
    ) -> anyhow::Result<Status> {
        handle(
            home,
            Request::SaveCodex {
                revision,
                tunnel_id: id.into(),
                work_dir: home.to_str().unwrap().into(),
                multi_project: true,
                key: key.map(str::to_owned),
                replace_legacy_api_key: replace,
                switch_from: None,
            },
        )
    }

    #[test]
    fn status_is_read_only_and_save_retains_private_independent_key() {
        let tmp = tempfile::tempdir().unwrap();
        let home = tmp.path();
        let start = handle(home, Request::Status {}).unwrap();
        assert_eq!(start.revision, "missing");
        assert!(!home.join(".config").exists());
        let saved = apply(home, start.revision, TUNNEL, Some(KEY), false).unwrap();
        let bytes = serde_json::to_vec(&saved).unwrap();
        assert!(saved.configured && saved.keep_key);
        assert!(!String::from_utf8(bytes).unwrap().contains(KEY));
        let cfg = snapshot(home).unwrap();
        let reference = cfg.config["openaiTunnel"]["apiKeyRef"].as_str().unwrap();
        let file = Path::new(reference.strip_prefix("file:").unwrap());
        assert_eq!(fs::read_to_string(file).unwrap().trim(), KEY);
        assert_eq!(file.metadata().unwrap().permissions().mode() & 0o777, 0o600);
        assert_eq!(
            file.parent()
                .unwrap()
                .metadata()
                .unwrap()
                .permissions()
                .mode()
                & 0o777,
            0o700
        );
        let rerun = apply(home, cfg.revision.clone(), TUNNEL, None, false).unwrap();
        assert_eq!(rerun.revision, cfg.revision);
        assert!(apply(home, "missing".into(), OTHER, Some(KEY), false).is_err());
        assert!(apply(home, cfg.revision, OTHER, None, false).is_err());
        assert_eq!(fs::read_dir(file.parent().unwrap()).unwrap().count(), 1);
    }

    #[test]
    fn explicit_replacement_preserves_other_settings_and_never_overwrites_old_key() {
        let tmp = tempfile::tempdir().unwrap();
        let home = tmp.path();
        let parent = config_parent(home, true).unwrap().unwrap();
        let path = parent.join("control.config.json");
        let token = "1".repeat(64);
        let data = json!({"apiKey":"synthetic-legacy", "conversationAuthToken":token,
            "browser":{"enabled":false},"future":{"value":7}});
        fs::write(&path, data.to_string()).unwrap();
        let start = snapshot(home).unwrap();
        assert!(apply(home, start.revision.clone(), TUNNEL, Some(KEY), false).is_err());
        let saved = apply(home, start.revision, TUNNEL, Some(KEY), true).unwrap();
        let old = snapshot(home).unwrap();
        let old_ref = old.config["openaiTunnel"]["apiKeyRef"]
            .as_str()
            .unwrap()
            .to_owned();
        let changed = apply(home, saved.revision, OTHER, Some("sk-synthetic-new"), false).unwrap();
        assert!(changed.configured);
        let new = snapshot(home).unwrap();
        assert_eq!(new.config["future"], json!({"value":7}));
        assert_eq!(new.config["browser"], data["browser"]);
        assert_eq!(
            new.config["conversationAuthToken"],
            data["conversationAuthToken"]
        );
        assert!(!new.config.contains_key("apiKey"));
        assert_ne!(
            new.config["openaiTunnel"]["apiKeyRef"].as_str().unwrap(),
            old_ref
        );
        assert_eq!(
            fs::read_to_string(old_ref.strip_prefix("file:").unwrap())
                .unwrap()
                .trim(),
            KEY
        );
        assert!(!serde_json::to_string(&changed).unwrap().contains(&token));
    }

    #[test]
    fn stale_symlink_or_other_provider_is_never_modified() {
        let tmp = tempfile::tempdir().unwrap();
        let home = tmp.path();
        let parent = config_parent(home, true).unwrap().unwrap();
        let path = parent.join("control.config.json");
        let target = home.join("sentinel");
        fs::write(&target, "{}").unwrap();
        symlink(&target, &path).unwrap();
        assert!(handle(home, Request::Status {}).is_err());
        assert!(apply(home, "missing".into(), TUNNEL, Some(KEY), false).is_err());
        assert_eq!(fs::read_to_string(&target).unwrap(), "{}");
        fs::remove_file(&path).unwrap();
        fs::write(&path, r#"{"transport":"cloudflare","cloudflare":{"tunnelId":"12345678-1234-1234-1234-123456789abc","configFile":"/sentinel","oauth":{}}}"#).unwrap();
        let first = snapshot(home).unwrap();
        assert_eq!(status(home, &first).unwrap().provider, "cloudflare");
        assert!(apply(home, first.revision.clone(), TUNNEL, Some(KEY), false).is_err());
        assert_eq!(snapshot(home).unwrap().revision, first.revision);
        assert!(!parent.join("openai-tunnel").exists());
        assert!(matches!(
            serde_json::from_str::<Request>(r#"{"action":"status"}"#),
            Ok(Request::Status {})
        ));
        assert!(
            serde_json::from_str::<Request>(r#"{"action":"status","extra":"secret"}"#).is_err()
        );
    }
    #[test]
    fn busy_mutation_refuses_without_new_key_or_config_change() {
        let temp = tempfile::tempdir().unwrap();
        let home = temp.path();
        let parent = config_parent(home, true).unwrap().unwrap();
        let lock =
            crate::config_mutation::ConfigMutation::acquire(&parent.join("control.config.json"))
                .unwrap();
        let initial = snapshot(home).unwrap();
        assert!(apply(home, initial.revision.clone(), TUNNEL, Some(KEY), false).is_err());
        assert_eq!(snapshot(home).unwrap().revision, initial.revision);
        assert!(!parent.join("openai-tunnel").exists());
        drop(lock);
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn reviewed_named_connection_uses_actual_transport_validator_and_keeps_owner() {
        use base64::{Engine, engine::general_purpose::STANDARD};
        let temp = tempfile::tempdir().unwrap();
        let home = temp.path();
        let id = "12345678-1234-1234-1234-123456789abc";
        let token = STANDARD.encode(
            serde_json::to_vec(&json!({"a":"a".repeat(32),"t":id,"s":STANDARD.encode([3u8;32])}))
                .unwrap(),
        );
        let save = |revision: &str| {
            save_managed_at(
                home,
                ManagedConnection {
                    revision,
                    port: 3000,
                    tunnel_id: id,
                    origin: "https://control.example.com",
                    token: &token,
                    work_dir: home.to_str().unwrap(),
                    multi_project: false,
                    replace_legacy: false,
                },
            )
        };
        save("missing").unwrap();
        let first = snapshot(home).unwrap();
        let provider = &first.config["cloudflare"];
        let owner = provider["oauth"]["ownerKeyFile"]
            .as_str()
            .unwrap()
            .to_owned();
        assert_eq!(
            fs::metadata(&owner).unwrap().permissions().mode() & 0o777,
            0o600
        );
        assert_eq!(fs::read_to_string(&owner).unwrap().trim().len(), 64);
        let serialized = serde_json::to_string(&first.config).unwrap();
        assert!(!serialized.contains(&token));
        assert!(save("missing").is_err());
        let first_token = provider["tokenFile"].as_str().unwrap().to_owned();
        save(&first.revision).unwrap();
        let second = snapshot(home).unwrap();
        assert_eq!(
            second.config["cloudflare"]["oauth"]["ownerKeyFile"]
                .as_str()
                .unwrap(),
            owner
        );
        assert_ne!(
            second.config["cloudflare"]["tokenFile"].as_str().unwrap(),
            first_token
        );
        assert_eq!(fs::read_to_string(first_token).unwrap().trim(), token);
    }
    #[cfg(target_os = "linux")]
    #[test]
    fn switch_back_requires_exact_confirmation_and_preserves_inactive_named_profile() {
        use base64::{Engine, engine::general_purpose::STANDARD};
        let temp = tempfile::tempdir().unwrap();
        let home = temp.path();
        let codex = apply(home, "missing".into(), TUNNEL, Some(KEY), false).unwrap();
        let codex_config = snapshot(home).unwrap().config["openaiTunnel"].clone();
        let reference = codex_config["apiKeyRef"].as_str().unwrap();
        let file = Path::new(reference.strip_prefix("file:").unwrap());
        let named = "12345678-1234-1234-1234-123456789abc";
        let token = STANDARD.encode(
            serde_json::to_vec(&json!({
                "a":"a".repeat(32),"t":named,"s":STANDARD.encode([3u8;32])
            }))
            .unwrap(),
        );
        save_managed_at(
            home,
            ManagedConnection {
                revision: &codex.revision,
                port: 3000,
                tunnel_id: named,
                origin: "https://control.example.com",
                token: &token,
                work_dir: home.to_str().unwrap(),
                multi_project: true,
                replace_legacy: false,
            },
        )
        .unwrap();
        let active = snapshot(home).unwrap();
        let named_config = active.config["cloudflare"].clone();
        let view = status(home, &active).unwrap();
        assert_eq!(view.provider, "cloudflare");
        assert_eq!(view.tunnel_id, named);
        assert_eq!(view.codex_tunnel_id, TUNNEL);
        assert!(view.codex_keep_key && view.codex_editable && !view.keep_key);
        assert!(!serde_json::to_string(&view).unwrap().contains(reference));
        let request = |revision: String, id: &str, from: Option<&str>| Request::SaveCodex {
            revision,
            tunnel_id: id.into(),
            work_dir: home.to_str().unwrap().into(),
            multi_project: true,
            key: None,
            replace_legacy_api_key: false,
            switch_from: from.map(str::to_owned),
        };
        assert!(handle(home, request(active.revision.clone(), TUNNEL, None)).is_err());
        assert!(
            handle(
                home,
                request(active.revision.clone(), TUNNEL, Some("codex"))
            )
            .is_err()
        );
        assert!(handle(home, request(codex.revision, TUNNEL, Some("cloudflare"))).is_err());
        assert!(
            handle(
                home,
                request(active.revision.clone(), OTHER, Some("cloudflare"))
            )
            .is_err()
        );
        assert_eq!(snapshot(home).unwrap().revision, active.revision);
        let switched = handle(home, request(active.revision, TUNNEL, Some("cloudflare"))).unwrap();
        assert_eq!(switched.provider, "codex");
        let current = snapshot(home).unwrap();
        assert_eq!(current.config["openaiTunnel"], codex_config);
        assert_eq!(current.config["cloudflare"], named_config);
        assert!(handle(home, request(current.revision, TUNNEL, Some("cloudflare"))).is_err());
        assert_eq!(fs::read_dir(file.parent().unwrap()).unwrap().count(), 1);
    }

    #[test]
    fn inactive_malformed_profile_or_missing_reference_is_not_silently_replaced() {
        let tmp = tempfile::tempdir().unwrap();
        let home = tmp.path();
        let parent = config_parent(home, true).unwrap().unwrap();
        let path = parent.join("control.config.json");
        let base = json!({"transport":"cloudflare","cloudflare":{
            "tunnelId":"12345678-1234-1234-1234-123456789abc","configFile":"/not-real","oauth":{}
        },"openaiTunnel":"invalid"});
        fs::write(&path, base.to_string()).unwrap();
        let active = snapshot(home).unwrap();
        let view = status(home, &active).unwrap();
        assert_eq!(view.provider, "cloudflare");
        assert!(!view.codex_editable && view.codex_tunnel_id.is_empty());
        let mut missing = base;
        missing["openaiTunnel"] = json!({"tunnelId":TUNNEL,
            "apiKeyRef":format!("file:{}",home.join("missing-runtime-key").display())});
        fs::write(&path, missing.to_string()).unwrap();
        let active = snapshot(home).unwrap();
        assert!(!status(home, &active).unwrap().codex_keep_key);
        assert!(
            handle(
                home,
                Request::SaveCodex {
                    revision: active.revision.clone(),
                    tunnel_id: TUNNEL.into(),
                    work_dir: home.to_str().unwrap().into(),
                    multi_project: false,
                    key: None,
                    replace_legacy_api_key: false,
                    switch_from: Some("cloudflare".into())
                }
            )
            .is_err()
        );
        assert_eq!(snapshot(home).unwrap().revision, active.revision);
    }
    #[cfg(target_os = "linux")]
    #[test]
    fn activate_saved_named_is_exact_local_and_preserves_both_profiles() {
        use base64::{Engine, engine::general_purpose::STANDARD};
        let tmp = tempfile::tempdir().unwrap();
        let home = tmp.path();
        let codex = apply(home, "missing".into(), TUNNEL, Some(KEY), false).unwrap();
        let named = "12345678-1234-1234-1234-123456789abc";
        let origin = "https://control.example.com";
        let token = STANDARD.encode(
            serde_json::to_vec(&json!({
                "a":"a".repeat(32),"t":named,"s":STANDARD.encode([3u8;32])
            }))
            .unwrap(),
        );
        save_managed_at(
            home,
            ManagedConnection {
                revision: &codex.revision,
                port: 3000,
                tunnel_id: named,
                origin,
                token: &token,
                work_dir: home.to_str().unwrap(),
                multi_project: true,
                replace_legacy: false,
            },
        )
        .unwrap();
        let first = snapshot(home).unwrap();
        let current = handle(
            home,
            Request::SaveCodex {
                revision: first.revision,
                tunnel_id: TUNNEL.into(),
                work_dir: home.to_str().unwrap().into(),
                multi_project: true,
                key: None,
                replace_legacy_api_key: false,
                switch_from: Some("cloudflare".into()),
            },
        )
        .unwrap();
        assert_eq!(current.saved_named_id, named);
        assert_eq!(current.saved_named_origin, origin);
        let prior = snapshot(home).unwrap();
        let token_file = PathBuf::from(prior.config["cloudflare"]["tokenFile"].as_str().unwrap());
        let managed_dir = token_file.parent().unwrap().parent().unwrap();
        let entries = fs::read_dir(managed_dir).unwrap().count();
        let request =
            |revision: String, from: &str, id: &str, origin: &str| Request::ActivateNamed {
                revision,
                switch_from: from.into(),
                tunnel_id: id.into(),
                origin: origin.into(),
            };
        assert!(
            handle(
                home,
                request(prior.revision.clone(), "cloudflare", named, origin)
            )
            .is_err()
        );
        assert!(
            handle(
                home,
                request(
                    prior.revision.clone(),
                    "codex",
                    named,
                    "https://wrong.example"
                )
            )
            .is_err()
        );
        assert!(handle(home, request("stale".into(), "codex", named, origin)).is_err());
        assert_eq!(snapshot(home).unwrap().revision, prior.revision);
        // The file is user-private synthetic fixture material. An unavailable
        // connector reference must block instead of silently reconfiguring.
        fs::rename(&token_file, token_file.with_extension("held")).unwrap();
        assert!(
            handle(
                home,
                request(prior.revision.clone(), "codex", named, origin)
            )
            .is_err()
        );
        assert_eq!(snapshot(home).unwrap().revision, prior.revision);
        fs::rename(token_file.with_extension("held"), &token_file).unwrap();
        let next = handle(
            home,
            request(prior.revision.clone(), "codex", named, origin),
        )
        .unwrap();
        assert_eq!(next.provider, "cloudflare");
        let actual = snapshot(home).unwrap();
        let mut expected = prior.config;
        expected.insert("transport".into(), Value::String("cloudflare".into()));
        assert_eq!(actual.config, expected);
        assert_eq!(fs::read_dir(managed_dir).unwrap().count(), entries);
        assert!(handle(home, request(actual.revision, "codex", named, origin)).is_err());
    }
}
