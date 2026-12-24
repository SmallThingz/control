//! Explicit transport selection. Cloudflare always uses a named tunnel.
use crate::types::AppConfig;
use anyhow::{Context, anyhow, bail};
use base64::Engine;
use clap::ValueEnum;
use serde::Deserialize;
use std::io::Read;
use std::path::{Path, PathBuf};
mod edge;
use tokio_util::sync::CancellationToken;
use zeroize::Zeroizing;

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Deserialize, ValueEnum)]
#[serde(rename_all = "lowercase")]
pub enum Transport {
    Cloudflare,
    #[default]
    Codex,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct CloudflareConfig {
    pub oauth: crate::oauth::OAuthConfig,
    pub tunnel_id: String,
    pub config_file: PathBuf,
    #[serde(default)]
    pub token_file: Option<PathBuf>,
    // Accepted for migration only. Never execute a configured path.
    #[serde(default, rename = "client")]
    pub _legacy_client: Option<PathBuf>,
}

fn named_tunnel_id(id: &str) -> bool {
    id.len() == 36
        && id.bytes().enumerate().all(|(i, b)| {
            if [8, 13, 18, 23].contains(&i) {
                b == b'-'
            } else {
                b.is_ascii_hexdigit()
            }
        })
}

const MAX_TOKEN_FILE_BYTES: u64 = 64 * 1024;

#[cfg(unix)]
fn validate_token_metadata(meta: &std::fs::Metadata, expected_uid: u32) -> anyhow::Result<()> {
    use std::os::unix::fs::MetadataExt;
    if !meta.is_file() || meta.uid() != expected_uid || meta.mode() & 0o077 != 0 {
        bail!(
            "Cloudflare tokenFile must be a regular file owned by the running user and private (mode 0600)"
        );
    }
    if meta.len() == 0 || meta.len() > MAX_TOKEN_FILE_BYTES {
        bail!("Cloudflare tokenFile must contain a token of at most 64 KiB");
    }
    Ok(())
}

fn validate_token_file(path: &Path, tunnel_id: &str) -> anyhow::Result<Zeroizing<Vec<u8>>> {
    if !path.is_absolute() {
        bail!("Cloudflare tokenFile must be an absolute private file path");
    }
    #[cfg(not(unix))]
    {
        let _ = (path, tunnel_id);
        bail!("Cloudflare tokenFile ownership checks require a Unix host");
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        // Inspect the opened file, rejecting symlinks and non-regular files before reading.
        let file = std::fs::OpenOptions::new()
            .read(true)
            .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
            .open(path)
            .context("open private Cloudflare tokenFile")?;
        validate_token_metadata(&file.metadata()?, unsafe { libc::geteuid() })?;
        let mut encoded = Zeroizing::new(Vec::new());
        file.take(MAX_TOKEN_FILE_BYTES + 1)
            .read_to_end(&mut encoded)
            .context("read private Cloudflare tokenFile")?;
        if encoded.len() as u64 > MAX_TOKEN_FILE_BYTES {
            bail!("Cloudflare tokenFile exceeds 64 KiB");
        }
        let text = std::str::from_utf8(&encoded)
            .map_err(|_| anyhow!("Cloudflare tokenFile is not a valid tunnel token"))?;
        let decoded = Zeroizing::new(
            base64::engine::general_purpose::STANDARD
                .decode(text.trim())
                .map_err(|_| anyhow!("Cloudflare tokenFile is not a valid tunnel token"))?,
        );
        // Borrow only the public ID. Credentials stay in the zeroized buffer, never a Value.
        #[derive(Deserialize)]
        struct TokenIdentity<'a> {
            #[serde(borrow, rename = "t")]
            tunnel_id: &'a str,
        }
        let token: TokenIdentity<'_> = serde_json::from_slice(&decoded)
            .map_err(|_| anyhow!("Cloudflare tokenFile is not a valid tunnel token"))?;
        if !named_tunnel_id(token.tunnel_id) || !token.tunnel_id.eq_ignore_ascii_case(tunnel_id) {
            bail!("Cloudflare tokenFile tunnel UUID does not match cloudflare.tunnelId");
        }
        Ok(decoded)
    }
}

pub fn validate(config: &AppConfig) -> anyhow::Result<()> {
    match config.transport {
        Transport::Codex => {
            if config.openai_tunnel.is_none() {
                bail!(
                    "--transport codex requires openaiTunnel configuration or --openai-tunnel-id"
                );
            }
        }
        Transport::Cloudflare => {
            let cf = config.cloudflare.as_ref().context("Configure cloudflare.tunnelId and cloudflare.configFile for a named tunnel, or select --transport codex")?;
            if !named_tunnel_id(&cf.tunnel_id) {
                bail!(
                    "cloudflare.tunnelId must be a named tunnel UUID; temporary tunnels are not supported"
                );
            }
            cf.oauth.validate()?;
            let bytes = std::fs::read(&cf.config_file)
                .context("read named Cloudflare tunnel configuration")?;
            let value: serde_yaml::Value = serde_yaml::from_slice(&bytes)
                .map_err(|_| anyhow!("parse Cloudflare tunnel configuration"))?;
            for key in ["token", "token-file", "credentials-contents"] {
                if !value[key].is_null() {
                    bail!(
                        "Cloudflare manifest must not contain token, token-file or credentials-contents; use cloudflare.tokenFile or credentials-file"
                    );
                }
            }
            if value["tunnel"].as_str() != Some(cf.tunnel_id.as_str()) {
                bail!("Cloudflare config tunnel does not match cloudflare.tunnelId");
            }
            let ingress = value["ingress"]
                .as_sequence()
                .context("Cloudflare ingress must be configured explicitly")?;
            let expected = format!("http://127.0.0.1:{}", config.port);
            if ingress.len() != 2
                || ingress[0]["service"].as_str() != Some(expected.as_str())
                || ingress[0]["hostname"].as_str().is_none_or(|h| {
                    h.is_empty() || h.contains('*') || h.ends_with("trycloudflare.com")
                })
                || ingress[1]["service"].as_str() != Some("http_status:404")
                || !ingress[1]["hostname"].is_null()
            {
                bail!(
                    "Cloudflare ingress must route one stable hostname to {expected}, followed by http_status:404"
                );
            }
            if let Some(token_file) = &cf.token_file {
                validate_token_file(token_file, &cf.tunnel_id)?;
            } else if value["credentials-file"]
                .as_str()
                .is_none_or(|p| p.is_empty())
            {
                bail!("Cloudflare named tunnel credentials-file is required");
            }
            let origin = url::Url::parse(&cf.oauth.public_origin)?;
            if origin.host_str() != ingress[0]["hostname"].as_str() {
                bail!("OAuth public origin must match the named tunnel hostname");
            }
        }
    }
    Ok(())
}

pub async fn serve_cloudflare(
    listener: tokio::net::TcpListener,
    app: axum::Router,
    config: &AppConfig,
) -> anyhow::Result<()> {
    let cf = config
        .cloudflare
        .as_ref()
        .context("missing Cloudflare configuration")?;
    let shutdown = CancellationToken::new();
    let edge = edge::serve(cf, app.clone(), shutdown.clone())?;
    tokio::pin!(edge);
    tokio::select! {
        result = axum::serve(listener, app).into_future() => {shutdown.cancel(); edge.await?; result.context("MCP server stopped")},
        result = &mut edge => result,
        _ = crate::server::shutdown_signal() => { shutdown.cancel(); edge.await }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use clap::Parser;

    #[test]
    fn default_and_cli_override() {
        assert_eq!(Transport::default(), Transport::Codex);
        let cli = crate::config::Cli::try_parse_from(["control", "--transport", "codex"]).unwrap();
        assert_eq!(cli.transport, Some(Transport::Codex));
        assert!(crate::config::Cli::try_parse_from(["control", "--transport", "quick"]).is_err());
    }
    #[test]
    fn only_named_tunnel_ids() {
        assert!(named_tunnel_id("01234567-89ab-cdef-0123-456789abcdef"));
        for id in [
            "",
            "quick",
            "https://test.trycloudflare.com",
            "--help",
            "01234567-89ab-cdef-0123-456789abcdeg",
        ] {
            assert!(!named_tunnel_id(id));
        }
    }
    #[test]
    fn default_fails_closed_without_setup() {
        let config = crate::config::default_config(PathBuf::from("."));
        assert!(
            validate(&config)
                .unwrap_err()
                .to_string()
                .contains("requires openaiTunnel")
        );
    }
    #[test]
    fn codex_requires_its_own_configuration() {
        let mut config = crate::config::default_config(PathBuf::from("."));
        config.transport = Transport::Codex;
        assert!(
            validate(&config)
                .unwrap_err()
                .to_string()
                .contains("requires openaiTunnel")
        );
    }
    #[test]
    fn named_ingress_is_loopback_and_authenticated() {
        let root = tempfile::tempdir().unwrap();
        let path = root.path().join("tunnel.yml");
        let mut config = crate::config::default_config(root.path().to_path_buf());
        config.transport = Transport::Cloudflare;
        config.api_key = Some("test-only-key".into());
        config.cloudflare = Some(CloudflareConfig {
            oauth: crate::oauth::OAuthConfig {
                public_origin: "https://rc.example.com".into(),
                owner_key_file: root.path().join("owner.key"),
                token_state_file: None,
                gemini_client: None,
            },
            tunnel_id: "01234567-89ab-cdef-0123-456789abcdef".into(),
            config_file: path.clone(),
            token_file: None,
            _legacy_client: None,
        });
        let yaml = "tunnel: 01234567-89ab-cdef-0123-456789abcdef\ncredentials-file: /private/tunnel.json\ningress:\n  - hostname: rc.example.com\n    service: http://127.0.0.1:3000\n  - service: http_status:404\n";
        std::fs::write(&path, yaml).unwrap();
        assert!(validate(&config).is_ok());
        std::fs::write(&path, yaml.replace("127.0.0.1", "0.0.0.0")).unwrap();
        assert!(validate(&config).is_err());
        std::fs::write(&path, yaml).unwrap();
        config.cloudflare.as_mut().unwrap().oauth.public_origin = "http://rc.example.com".into();
        assert!(validate(&config).is_err());
    }

    #[cfg(unix)]
    fn write_token(path: &Path, tunnel_id: &str) -> String {
        use std::os::unix::fs::PermissionsExt;
        let token = base64::engine::general_purpose::STANDARD.encode(
            serde_json::json!({"t":tunnel_id,"a":"synthetic-account","s":"synthetic-secret"})
                .to_string(),
        );
        std::fs::write(path, &token).unwrap();
        std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600)).unwrap();
        token
    }

    #[cfg(unix)]
    fn remote_config(root: &Path) -> AppConfig {
        let mut config = crate::config::default_config(root.to_path_buf());
        config.transport = Transport::Cloudflare;
        let tunnel_id = "01234567-89ab-cdef-0123-456789abcdef";
        let path = root.join("manifest.yml");
        std::fs::write(&path, format!("tunnel: {tunnel_id}\ningress:\n  - hostname: dc.example.com\n    service: http://127.0.0.1:3000\n  - service: http_status:404\n")).unwrap();
        let token_file = root.join("tunnel.token");
        write_token(&token_file, tunnel_id);
        config.cloudflare = Some(CloudflareConfig {
            oauth: crate::oauth::OAuthConfig {
                public_origin: "https://dc.example.com".into(),
                owner_key_file: root.join("owner.key"),
                token_state_file: None,
                gemini_client: None,
            },
            tunnel_id: tunnel_id.into(),
            config_file: path,
            token_file: Some(token_file),
            _legacy_client: None,
        });
        config
    }

    #[cfg(unix)]
    #[test]
    fn remote_token_requires_matching_uuid_and_keeps_errors_redacted() {
        let root = tempfile::tempdir().unwrap();
        let config = remote_config(root.path());
        assert!(validate(&config).is_ok());
        let cf = config.cloudflare.as_ref().unwrap();
        let token = write_token(
            cf.token_file.as_ref().unwrap(),
            "11234567-89ab-cdef-0123-456789abcdef",
        );
        let error = format!("{:#}", validate(&config).unwrap_err());
        assert!(error.contains("does not match"));
        assert!(!error.contains(&token));
        assert!(!error.contains("synthetic-secret"));
        assert!(!error.contains("11234567"));
    }

    #[cfg(unix)]
    #[test]
    fn remote_token_file_must_be_private_owned_regular_and_not_a_symlink() {
        use std::os::unix::fs::{PermissionsExt, symlink};
        let root = tempfile::tempdir().unwrap();
        let config = remote_config(root.path());
        let cf = config.cloudflare.as_ref().unwrap();
        let path = cf.token_file.as_ref().unwrap();
        let meta = std::fs::metadata(path).unwrap();
        let uid = unsafe { libc::geteuid() };
        assert!(validate_token_metadata(&meta, uid.wrapping_add(1)).is_err());
        std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o644)).unwrap();
        assert!(
            validate(&config)
                .unwrap_err()
                .to_string()
                .contains("private")
        );
        std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600)).unwrap();
        let link = root.path().join("token-link");
        symlink(path, &link).unwrap();
        assert!(validate_token_file(&link, &cf.tunnel_id).is_err());
        assert!(validate_token_file(root.path(), &cf.tunnel_id).is_err());
    }

    #[cfg(unix)]
    #[test]
    fn missing_oversize_or_malformed_remote_tokens_fail_without_contents() {
        let root = tempfile::tempdir().unwrap();
        let config = remote_config(root.path());
        let cf = config.cloudflare.as_ref().unwrap();
        let path = cf.token_file.as_ref().unwrap();
        assert!(validate_token_file(Path::new("relative.token"), &cf.tunnel_id).is_err());
        assert!(validate_token_file(&root.path().join("missing"), &cf.tunnel_id).is_err());
        for contents in [
            String::new(),
            "synthetic-secret:not-base64".into(),
            base64::engine::general_purpose::STANDARD.encode("synthetic-secret:not-json"),
            base64::engine::general_purpose::STANDARD
                .encode(r#"{"t":true,"s":"synthetic-secret"}"#),
            "x".repeat(MAX_TOKEN_FILE_BYTES as usize + 1),
        ] {
            std::fs::write(path, &contents).unwrap();
            let error = format!("{:#}", validate(&config).unwrap_err());
            assert!(!error.contains("synthetic-secret"));
            if !contents.is_empty() {
                assert!(!error.contains(&contents));
            }
        }
    }

    #[cfg(unix)]
    #[test]
    fn remote_manifest_still_checks_hostname_route_and_forbids_auth_overrides() {
        let root = tempfile::tempdir().unwrap();
        let config = remote_config(root.path());
        let cf = config.cloudflare.as_ref().unwrap();
        let original = std::fs::read_to_string(&cf.config_file).unwrap();
        for suffix in [
            "token: synthetic-secret\n",
            "token-file: /other\n",
            "credentials-contents: synthetic-secret\n",
        ] {
            std::fs::write(&cf.config_file, format!("{original}{suffix}")).unwrap();
            let error = format!("{:#}", validate(&config).unwrap_err());
            assert!(error.contains("manifest must not contain"));
            assert!(!error.contains("synthetic-secret"));
        }
        std::fs::write(&cf.config_file, original.replace("127.0.0.1", "0.0.0.0")).unwrap();
        assert!(validate(&config).is_err());
        std::fs::write(
            &cf.config_file,
            original.replace("dc.example.com", "other.example.com"),
        )
        .unwrap();
        assert!(validate(&config).is_err());
    }
}
