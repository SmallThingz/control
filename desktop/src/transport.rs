//! Explicit transport selection. Cloudflare always uses a named tunnel.
use crate::types::AppConfig;
use anyhow::{Context, anyhow, bail};
use base64::Engine;
use clap::ValueEnum;
use serde::Deserialize;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::time::Duration;
use tokio::time::Instant;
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
    #[serde(default = "default_client")]
    pub client: PathBuf,
}
fn default_client() -> PathBuf {
    PathBuf::from("cloudflared")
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

fn validate_token_file(path: &Path, tunnel_id: &str) -> anyhow::Result<()> {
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
        Ok(())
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

fn cloudflared_command(
    cf: &CloudflareConfig,
    metrics: std::net::SocketAddr,
) -> tokio::process::Command {
    let mut command = tokio::process::Command::new(&cf.client);
    // In token mode this is an expected-route manifest; Cloudflare controls live ingress.
    command
        .arg("tunnel")
        .arg("--no-autoupdate")
        .arg("--config")
        .arg(&cf.config_file)
        .arg("--metrics")
        .arg(metrics.to_string());
    command.arg("run");
    if let Some(token_file) = &cf.token_file {
        command.arg("--token-file").arg(token_file);
    }
    command.arg(&cf.tunnel_id);
    // cloudflared's inline token overrides token-file, including inherited environment values.
    for key in [
        "TUNNEL_TOKEN",
        "TUNNEL_TOKEN_FILE",
        "TUNNEL_CRED_FILE",
        "TUNNEL_CRED_CONTENTS",
    ] {
        command.env_remove(key);
    }
    command
        .stdin(std::process::Stdio::null())
        .kill_on_drop(true);
    command
}

#[derive(Clone, Copy)]
struct TunnelRecovery {
    poll: Duration,
    request_timeout: Duration,
    startup_grace: Duration,
    disconnected_grace: Duration,
    retry_min: Duration,
    retry_max: Duration,
}

impl Default for TunnelRecovery {
    fn default() -> Self {
        Self {
            poll: Duration::from_secs(10),
            request_timeout: Duration::from_secs(2),
            startup_grace: Duration::from_secs(120),
            disconnected_grace: Duration::from_secs(90),
            retry_min: Duration::from_secs(1),
            retry_max: Duration::from_secs(30),
        }
    }
}

async fn supervise_cloudflare(
    cf: &CloudflareConfig,
    recovery: TunnelRecovery,
    shutdown: CancellationToken,
) -> anyhow::Result<()> {
    // A live cloudflared process can have no surviving edge connections. Its
    // loopback /ready endpoint reports connection readiness, not merely liveness.
    let client = crate::tls::client_builder()
        .no_proxy()
        .redirect(reqwest::redirect::Policy::none())
        .timeout(recovery.request_timeout)
        .build()?;
    let mut retry = recovery.retry_min;
    loop {
        if shutdown.is_cancelled() {
            return Ok(());
        }
        if let Some(token_file) = &cf.token_file {
            validate_token_file(token_file, &cf.tunnel_id)?;
        }
        let reserved = std::net::TcpListener::bind((std::net::Ipv4Addr::LOCALHOST, 0))?;
        let metrics = reserved.local_addr()?;
        drop(reserved);
        let mut child = cloudflared_command(cf, metrics)
            .spawn()
            .context("launch named Cloudflare tunnel")?;
        tracing::info!(transport = "cloudflare", tunnel_id = %cf.tunnel_id, "Named tunnel started; MCP origin is loopback-only");
        let ready_url = format!("http://{metrics}/ready");
        let mut connected_once = false;
        let mut unhealthy_since = Some(Instant::now());
        let mut ticks = tokio::time::interval(recovery.poll);
        ticks.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
        loop {
            tokio::select! {
                _ = shutdown.cancelled() => {
                    child.kill().await.context("stop owned Cloudflare tunnel")?;
                    return Ok(());
                }
                result = child.wait() => {
                    tracing::warn!(status = ?result?, "Owned Cloudflare tunnel exited; preserving MCP server and restarting tunnel");
                    break;
                }
                _ = ticks.tick() => {
                    let ready = client.get(&ready_url).send().await
                        .is_ok_and(|response| response.status() == reqwest::StatusCode::OK);
                    if ready {
                        connected_once = true;
                        unhealthy_since = None;
                        retry = recovery.retry_min;
                    } else {
                        let since = unhealthy_since.get_or_insert_with(Instant::now);
                        let grace = if connected_once { recovery.disconnected_grace } else { recovery.startup_grace };
                        if since.elapsed() >= grace {
                            tracing::warn!(unready_seconds = since.elapsed().as_secs(), "Owned Cloudflare tunnel remained unready; preserving MCP server and restarting tunnel");
                            child.kill().await.context("stop unready owned Cloudflare tunnel")?;
                            break;
                        }
                    }
                }
            }
        }
        tokio::select! {
            _ = shutdown.cancelled() => return Ok(()),
            _ = tokio::time::sleep(retry) => {}
        }
        retry = (retry * 2).min(recovery.retry_max);
    }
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
    let server = serve_cloudflare_until(
        listener,
        app,
        cf,
        TunnelRecovery::default(),
        shutdown.clone(),
    );
    tokio::pin!(server);
    tokio::select! {
        result = &mut server => result,
        _ = crate::server::shutdown_signal() => {
            shutdown.cancel();
            server.await
        }
    }
}

async fn serve_cloudflare_until(
    listener: tokio::net::TcpListener,
    app: axum::Router,
    cf: &CloudflareConfig,
    recovery: TunnelRecovery,
    shutdown: CancellationToken,
) -> anyhow::Result<()> {
    let tunnel = supervise_cloudflare(cf, recovery, shutdown.clone());
    tokio::pin!(tunnel);
    tokio::select! {
        result = axum::serve(listener, app).into_future() => {
            shutdown.cancel();
            tunnel.await?;
            result.context("MCP server stopped")
        },
        result = &mut tunnel => result,
        _ = shutdown.cancelled() => tunnel.await,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use clap::Parser;

    #[cfg(unix)]
    async fn recovery_fixture(mode: &str) {
        use std::os::unix::fs::PermissionsExt;
        let root = tempfile::tempdir().unwrap();
        let script = root.path().join("fake-cloudflared.py");
        std::fs::write(
            &script,
            r#"#!/usr/bin/python3
import http.server, os, pathlib, sys
root = pathlib.Path(__file__).parent
pid = os.getpid()
with (root / 'pids').open('a') as f:
    f.write(str(pid) + '\n')
    f.flush()
first = len((root / 'pids').read_text().splitlines()) == 1
host, port = sys.argv[sys.argv.index('--metrics') + 1].rsplit(':', 1)
class Ready(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        state = (root / 'state').read_text()
        if first and state == 'exit':
            os._exit(7)
        self.send_response(503 if first and state == 'unready' else 200)
        self.end_headers()
    def log_message(self, *args):
        pass
http.server.HTTPServer((host, int(port)), Ready).serve_forever()
"#,
        )
        .unwrap();
        std::fs::set_permissions(&script, std::fs::Permissions::from_mode(0o700)).unwrap();
        std::fs::write(root.path().join("state"), "ready").unwrap();
        let mut cf = remote_config(root.path()).cloudflare.unwrap();
        cf.client = script;
        let shutdown = CancellationToken::new();
        let cancel = shutdown.clone();
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let origin_url = format!("http://{}/health", listener.local_addr().unwrap());
        let origin_client = crate::tls::client_builder().no_proxy().build().unwrap();
        let app = axum::Router::new().route(
            "/health",
            axum::routing::get(|| async { "origin survives" }),
        );
        let task = tokio::spawn(async move {
            serve_cloudflare_until(
                listener,
                app,
                &cf,
                TunnelRecovery {
                    poll: Duration::from_millis(20),
                    request_timeout: Duration::from_millis(100),
                    startup_grace: Duration::from_secs(2),
                    disconnected_grace: Duration::from_millis(200),
                    retry_min: Duration::from_millis(20),
                    retry_max: Duration::from_millis(40),
                },
                cancel,
            )
            .await
        });
        let pids = || -> Vec<i32> {
            std::fs::read_to_string(root.path().join("pids"))
                .unwrap_or_default()
                .lines()
                .map(|line| line.parse().unwrap())
                .collect()
        };
        tokio::time::timeout(Duration::from_secs(3), async {
            while pids().is_empty() {
                tokio::time::sleep(Duration::from_millis(10)).await;
            }
        })
        .await
        .unwrap();
        // Let the genuine readiness probe observe a healthy child first.
        tokio::time::sleep(Duration::from_millis(100)).await;
        assert_eq!(
            origin_client
                .get(&origin_url)
                .send()
                .await
                .unwrap()
                .text()
                .await
                .unwrap(),
            "origin survives"
        );
        std::fs::write(root.path().join("state"), mode).unwrap();
        if mode == "transient" {
            std::fs::write(root.path().join("state"), "unready").unwrap();
            tokio::time::sleep(Duration::from_millis(60)).await;
            std::fs::write(root.path().join("state"), "ready").unwrap();
            tokio::time::sleep(Duration::from_millis(300)).await;
            assert_eq!(
                pids().len(),
                1,
                "a brief loss must not interrupt a surviving tunnel"
            );
        } else {
            tokio::time::timeout(Duration::from_secs(3), async {
                while pids().len() < 2 {
                    tokio::time::sleep(Duration::from_millis(10)).await;
                }
            })
            .await
            .unwrap();
            tokio::time::sleep(Duration::from_millis(300)).await;
            assert_eq!(pids().len(), 2, "the recovered child should remain running");
            assert_eq!(
                unsafe { libc::kill(pids()[0], 0) },
                -1,
                "old child must be reaped before replacement"
            );
        }
        assert!(
            !task.is_finished(),
            "tunnel loss must not terminate the DC server's supervisor future"
        );
        assert_eq!(
            origin_client
                .get(&origin_url)
                .send()
                .await
                .unwrap()
                .text()
                .await
                .unwrap(),
            "origin survives"
        );
        shutdown.cancel();
        tokio::time::timeout(Duration::from_secs(2), task)
            .await
            .unwrap()
            .unwrap()
            .unwrap();
        for pid in pids() {
            assert_eq!(
                unsafe { libc::kill(pid, 0) },
                -1,
                "shutdown must reap every owned child"
            );
        }
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn recovers_alive_but_disconnected_tunnel() {
        recovery_fixture("unready").await;
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn recovers_exited_tunnel_without_stopping_origin() {
        recovery_fixture("exit").await;
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn transient_connection_loss_does_not_restart_tunnel() {
        recovery_fixture("transient").await;
    }
    #[test]
    fn default_and_cli_override() {
        assert_eq!(Transport::default(), Transport::Codex);
        let cli =
            crate::config::Cli::try_parse_from(["control", "--transport", "codex"]).unwrap();
        assert_eq!(cli.transport, Some(Transport::Codex));
        assert!(
            crate::config::Cli::try_parse_from(["control", "--transport", "quick"]).is_err()
        );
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
            client: default_client(),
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
            client: default_client(),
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

    #[cfg(unix)]
    #[test]
    fn remote_launch_uses_only_token_path_and_strips_auth_environment_overrides() {
        let root = tempfile::tempdir().unwrap();
        let config = remote_config(root.path());
        let cf = config.cloudflare.as_ref().unwrap();
        let metrics = "127.0.0.1:12345".parse().unwrap();
        let command = cloudflared_command(cf, metrics);
        let args: Vec<_> = command
            .as_std()
            .get_args()
            .map(|a| a.to_string_lossy().into_owned())
            .collect();
        assert_eq!(
            args,
            [
                "tunnel",
                "--no-autoupdate",
                "--config",
                cf.config_file.to_str().unwrap(),
                "--metrics",
                "127.0.0.1:12345",
                "run",
                "--token-file",
                cf.token_file.as_ref().unwrap().to_str().unwrap(),
                &cf.tunnel_id
            ]
        );
        let encoded = std::fs::read_to_string(cf.token_file.as_ref().unwrap()).unwrap();
        assert!(!format!("{command:?}").contains(&encoded));
        for name in [
            "TUNNEL_TOKEN",
            "TUNNEL_TOKEN_FILE",
            "TUNNEL_CRED_FILE",
            "TUNNEL_CRED_CONTENTS",
        ] {
            assert!(
                command
                    .as_std()
                    .get_envs()
                    .any(|(key, value)| key == name && value.is_none())
            );
        }
        let mut local = cf.clone();
        local.token_file = None;
        let local_command = cloudflared_command(&local, metrics);
        let local_args: Vec<_> = local_command
            .as_std()
            .get_args()
            .map(|arg| arg.to_string_lossy().into_owned())
            .collect();
        assert_eq!(
            local_args,
            [
                "tunnel",
                "--no-autoupdate",
                "--config",
                local.config_file.to_str().unwrap(),
                "--metrics",
                "127.0.0.1:12345",
                "run",
                &local.tunnel_id
            ]
        );
    }
}
