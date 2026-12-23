//! In-process lifecycle for OpenAI's outbound Secure MCP Tunnel.

use std::ffi::OsString;
use std::path::Path;
use std::time::Duration;

use anyhow::{Context, anyhow, bail};
use reqwest::{Client, StatusCode, Url};
use tempfile::TempDir;
use tokio::time::{Instant, sleep};
use zeroize::Zeroizing;

use crate::process_env::{CHILD_CONTROL_PLANE_API_KEY_ENV, CHILD_MCP_AUTHORIZATION_ENV};
use crate::types::{AppConfig, OpenAiTunnelConfig};

pub const TUNNEL_CLIENT_VERSION: &str = "0.0.12";
const MAX_KEY_BYTES: u64 = 64 * 1024;
const READY_TIMEOUT: Duration = Duration::from_secs(120);
const READY_POLL_INTERVAL: Duration = Duration::from_millis(500);
const DETAIL_MAX_CHARS: usize = 2_000;
const POLL_SUCCESS_METRIC: &str = "commands_poll_last_successful_timestamp_seconds";

pub(crate) fn validate_tunnel_id(value: &str) -> anyhow::Result<()> {
    if value.strip_prefix("tunnel_").is_some_and(|suffix| {
        suffix.len() == 32
            && suffix
                .bytes()
                .all(|byte| byte.is_ascii_lowercase() || byte.is_ascii_digit())
    }) {
        return Ok(());
    }

    bail!("OpenAI tunnel id must be tunnel_ followed by 32 lowercase letters or digits")
}

/// Result of probing the tunnel-client's local health endpoints. Used both to
/// gate startup readiness and to monitor a running tunnel. `Unreachable` means
/// the probe itself failed (health endpoint down, connection refused/timeout);
/// `Unhealthy` means the endpoint answered but reported the tunnel not ready
/// (non-200, or the control-plane poll metric is missing/zero). The distinction
/// is diagnostic — both count as a health failure for the supervisor.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TunnelHealth {
    Healthy,
    Unhealthy(String),
    Unreachable(String),
}

/// Builds the loopback-only HTTP client used to probe the tunnel-client's health
/// endpoints. Shared by startup readiness and the running-tunnel health monitor.
pub fn build_health_client() -> anyhow::Result<Client> {
    crate::tls::client_builder()
        .no_proxy()
        .timeout(Duration::from_secs(3))
        .build()
        .context("build loopback health client")
}

pub struct RunningOpenAiTunnel {
    runtime: Runtime,
    _runtime_dir: TempDir,
    health_url: String,
    base_url: Url,
}

impl RunningOpenAiTunnel {
    pub fn health_url(&self) -> &str {
        &self.health_url
    }

    /// Probes the running tunnel's local health endpoints. Cheap and side-effect
    /// free, so the supervisor can call it on a fixed interval.
    pub async fn check_health(&self, client: &Client) -> TunnelHealth {
        probe_tunnel_health(client, &self.base_url).await
    }

    pub async fn wait_for_exit(&mut self) -> anyhow::Error {
        while !self.runtime.done() {
            sleep(READY_POLL_INTERVAL).await;
        }
        anyhow!("Embedded OpenAI transport stopped")
    }
    pub async fn shutdown(&mut self) -> anyhow::Result<()> {
        let runtime = std::mem::take(&mut self.runtime);
        tokio::task::spawn_blocking(move || drop(runtime)).await?;
        Ok(())
    }
}

unsafe extern "C" {
    fn controlStart(config: *const std::ffi::c_char) -> usize;
    fn controlDone(handle: usize) -> i32;
    fn controlStop(handle: usize);
}
// The Go runtime copies the configuration during start. Only this owner
// releases the opaque handle, including on cancelled startup.
#[derive(Default)]
struct Runtime(usize);
impl Runtime {
    fn done(&self) -> bool {
        self.0 == 0 || unsafe { controlDone(self.0) != 0 }
    }
}
impl Drop for Runtime {
    fn drop(&mut self) {
        if self.0 != 0 {
            unsafe { controlStop(self.0) }
        }
    }
}

pub async fn start(config: &AppConfig) -> anyhow::Result<RunningOpenAiTunnel> {
    let settings = config
        .openai_tunnel
        .as_ref()
        .context("OpenAI tunnel configuration is missing")?;
    let control_plane_api_key = resolve_key_reference(&settings.api_key_ref)?;
    let internal_mcp_bearer = config
        .api_key
        .as_deref()
        .context("native tunnel mode requires an internal MCP bearer token")?;
    let internal_mcp_authorization = bearer_authorization_value(internal_mcp_bearer);
    let runtime_dir = tempfile::Builder::new().prefix("control-").tempdir()?;
    make_private_dir(runtime_dir.path())?;
    let path = runtime_dir.path().join("health.url");
    let args = runtime_args(
        settings,
        &path,
        &format!("http://127.0.0.1:{}/mcp", config.port),
    );
    let args = args[1..]
        .iter()
        .map(|v| v.to_str().context("invalid UTF-8 in transport settings"))
        .collect::<anyhow::Result<Vec<_>>>()?;
    let env = std::collections::BTreeMap::from([
        (
            CHILD_CONTROL_PLANE_API_KEY_ENV,
            control_plane_api_key.as_str(),
        ),
        (
            CHILD_MCP_AUTHORIZATION_ENV,
            internal_mcp_authorization.as_str(),
        ),
    ]);
    #[derive(serde::Serialize)]
    struct Options<'a> {
        args: Vec<&'a str>,
        env: std::collections::BTreeMap<&'a str, &'a str>,
    }
    let mut input = Zeroizing::new(serde_json::to_vec(&Options{args,env})?);
    input.push(0);
    let runtime = Runtime(unsafe { controlStart(input.as_ptr().cast()) });
    drop(input);
    if runtime.0 == 0 {
        bail!("Invalid embedded OpenAI transport configuration")
    }
    let base_url = wait_until_ready(&runtime, &path).await?;
    let health_url = base_url.as_str().trim_end_matches('/').to_owned();
    Ok(RunningOpenAiTunnel {
        runtime,
        _runtime_dir: runtime_dir,
        health_url,
        base_url,
    })
}

fn runtime_args(
    settings: &OpenAiTunnelConfig,
    health_url_path: &Path,
    target_url: &str,
) -> Vec<OsString> {
    let mut args = vec![
        OsString::from("run"),
        OsString::from("--control-plane.tunnel-id"),
        OsString::from(&settings.tunnel_id),
        OsString::from("--control-plane.api-key"),
        OsString::from(format!("env:{CHILD_CONTROL_PLANE_API_KEY_ENV}")),
        OsString::from("--mcp.server-url"),
        OsString::from(target_url),
        OsString::from("--mcp.extra-headers"),
        OsString::from(format!("Authorization: env:{CHILD_MCP_AUTHORIZATION_ENV}")),
        OsString::from("--mcp.discovery-extra-headers"),
        OsString::from(format!("Authorization: env:{CHILD_MCP_AUTHORIZATION_ENV}")),
        OsString::from("--mcp.startup-wait-timeout"),
        OsString::from("15s"),
        OsString::from("--health.listen-addr"),
        OsString::from("127.0.0.1:0"),
        OsString::from("--health.url-file"),
        health_url_path.as_os_str().to_os_string(),
        OsString::from("--log.format"),
        OsString::from("json"),
    ];
    if let Some(organization_id) = &settings.organization_id {
        args.push(OsString::from("--control-plane.organization-id"));
        args.push(OsString::from(organization_id));
    }
    args
}

fn bearer_authorization_value(token: &str) -> Zeroizing<String> {
    Zeroizing::new(format!("Bearer {token}"))
}

async fn wait_until_ready(runtime: &Runtime, health_url_path: &Path) -> anyhow::Result<Url> {
    let client = build_health_client()?;
    let deadline = Instant::now() + READY_TIMEOUT;
    let mut last_detail = "waiting for tunnel-client to publish its health URL".to_string();

    loop {
        if runtime.done() {
            bail!("Embedded transport exited during startup")
        }
        if let Ok(raw) = std::fs::read_to_string(health_url_path) {
            match parse_loopback_health_url(&raw) {
                Ok(base_url) => match probe_tunnel_health(&client, &base_url).await {
                    TunnelHealth::Healthy => return Ok(base_url),
                    TunnelHealth::Unhealthy(detail) | TunnelHealth::Unreachable(detail) => {
                        last_detail = detail
                    }
                },
                Err(error) => last_detail = error.to_string(),
            }
        }

        if Instant::now() >= deadline {
            bail!("OpenAI transport readiness timeout ({last_detail})");
        }
        sleep(READY_POLL_INTERVAL).await;
    }
}

async fn probe_tunnel_health(client: &Client, base_url: &Url) -> TunnelHealth {
    let ready_url = match base_url.join("readyz") {
        Ok(url) => url,
        Err(error) => {
            return TunnelHealth::Unhealthy(sanitize_detail(format!(
                "could not build tunnel-client readiness URL: {error}"
            )));
        }
    };
    match client.get(ready_url).send().await {
        Ok(response) if response.status() == StatusCode::OK => {}
        Ok(response) => {
            let status = response.status();
            let body = response
                .bytes()
                .await
                .map(|bytes| String::from_utf8_lossy(&bytes).into_owned())
                .unwrap_or_default();
            return TunnelHealth::Unhealthy(sanitize_detail(format!(
                "/readyz returned {status}: {}",
                body.trim()
            )));
        }
        Err(error) => {
            return TunnelHealth::Unreachable(sanitize_detail(format!(
                "could not query tunnel-client /readyz: {error}"
            )));
        }
    }

    let metrics_url = match base_url.join("metrics") {
        Ok(url) => url,
        Err(error) => {
            return TunnelHealth::Unhealthy(sanitize_detail(format!(
                "could not build tunnel-client metrics URL: {error}"
            )));
        }
    };
    let metrics = match client.get(metrics_url).send().await {
        Ok(response) if response.status() == StatusCode::OK => match response.text().await {
            Ok(text) => text,
            Err(error) => {
                return TunnelHealth::Unreachable(sanitize_detail(format!(
                    "could not read tunnel-client metrics: {error}"
                )));
            }
        },
        Ok(response) => {
            return TunnelHealth::Unhealthy(format!(
                "tunnel-client metrics returned {}",
                response.status()
            ));
        }
        Err(error) => {
            return TunnelHealth::Unreachable(sanitize_detail(format!(
                "could not query tunnel-client metrics: {error}"
            )));
        }
    };

    match parse_metric_value(&metrics, POLL_SUCCESS_METRIC) {
        Some(value) if value > 0.0 => TunnelHealth::Healthy,
        Some(_) => {
            TunnelHealth::Unhealthy("waiting for a successful OpenAI control-plane poll".into())
        }
        None => TunnelHealth::Unhealthy(format!(
            "tunnel-client metrics did not expose {POLL_SUCCESS_METRIC}"
        )),
    }
}

fn parse_metric_value(metrics: &str, name: &str) -> Option<f64> {
    metrics.lines().find_map(|line| {
        let line = line.trim();
        if line.is_empty() || line.starts_with('#') {
            return None;
        }
        let split_at = line
            .char_indices()
            .find_map(|(index, ch)| (ch == '{' || ch.is_ascii_whitespace()).then_some(index))?;
        let metric_name = &line[..split_at];
        if metric_name != name {
            return None;
        }
        let remainder = &line[split_at..];
        let sample = if remainder.starts_with('{') {
            &remainder[remainder.rfind('}')? + 1..]
        } else {
            remainder
        };
        sample.split_whitespace().next()?.parse().ok()
    })
}

fn parse_loopback_health_url(raw: &str) -> anyhow::Result<Url> {
    let url = Url::parse(raw.trim()).context("tunnel-client wrote an invalid health URL")?;
    if url.scheme() != "http" {
        bail!("tunnel-client health URL must use loopback HTTP");
    }
    if !url.username().is_empty() || url.password().is_some() {
        bail!("tunnel-client health URL must not contain credentials");
    }
    let loopback = match url.host_str() {
        Some("localhost" | "::1") => true,
        Some(host) => host
            .trim_start_matches('[')
            .trim_end_matches(']')
            .parse::<std::net::IpAddr>()
            .is_ok_and(|address| address.is_loopback()),
        None => false,
    };
    if !loopback {
        bail!("tunnel-client health URL is not loopback-only");
    }
    Ok(url)
}

fn resolve_key_reference(reference: &str) -> anyhow::Result<Zeroizing<String>> {
    if let Some(name) = reference.strip_prefix("env:") {
        let value = std::env::var(name).map_err(|error| match error {
            std::env::VarError::NotPresent => {
                anyhow!("OpenAI tunnel API-key environment variable {name} is not set")
            }
            std::env::VarError::NotUnicode(_) => {
                anyhow!("OpenAI tunnel API-key environment variable {name} is not valid Unicode")
            }
        })?;
        validate_runtime_api_key(&value)?;
        return Ok(Zeroizing::new(value));
    }

    let path = reference
        .strip_prefix("file:")
        .map(Path::new)
        .context("OpenAI tunnel API key must use an env:NAME or file:/path reference")?;
    let metadata = std::fs::metadata(path).with_context(|| {
        format!(
            "OpenAI tunnel API-key file does not exist: {}",
            path.display()
        )
    })?;
    if !metadata.is_file() || metadata.len() == 0 || metadata.len() > MAX_KEY_BYTES {
        bail!("OpenAI tunnel API-key file must be a non-empty regular file under 64 KiB");
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        if metadata.permissions().mode() & 0o077 != 0 {
            bail!(
                "OpenAI tunnel API-key file is readable by other users; run chmod 600 {}",
                path.display()
            );
        }
    }
    let contents = Zeroizing::new(
        std::fs::read_to_string(path)
            .with_context(|| format!("read OpenAI tunnel API-key file {}", path.display()))?,
    );
    let value = Zeroizing::new(contents.trim().to_string());
    validate_runtime_api_key(&value)?;
    Ok(value)
}

pub(crate) fn validate_runtime_api_key(value: &str) -> anyhow::Result<()> {
    if value.is_empty() {
        bail!("OpenAI tunnel API key is empty");
    }
    if value.len() as u64 > MAX_KEY_BYTES {
        bail!("OpenAI tunnel API key exceeds 64 KiB");
    }
    if !value
        .bytes()
        .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'_' | b'-'))
    {
        bail!("OpenAI tunnel API key is malformed");
    }
    Ok(())
}

fn make_private_dir(path: &Path) -> anyhow::Result<()> {
    std::fs::create_dir_all(path)
        .with_context(|| format!("create private directory {}", path.display()))?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o700))?;
    }
    Ok(())
}

#[cfg_attr(not(unix), allow(unused_variables))]
fn sanitize_detail(value: impl AsRef<str>) -> String {
    let tunnel_id = regex::Regex::new(r"tunnel_[a-z0-9]{32}").expect("valid tunnel-id regex");
    let api_key = regex::Regex::new(r"sk-[A-Za-z0-9_-]{12,}").expect("valid API-key regex");
    let redacted = tunnel_id.replace_all(value.as_ref(), "[tunnel-id]");
    api_key
        .replace_all(&redacted, "[redacted-key]")
        .chars()
        .take(DETAIL_MAX_CHARS)
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn embedded_runtime_polls_without_a_child() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("health.url");
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let origin = format!("http://{}", listener.local_addr().unwrap());
        let (tx, mut rx) = tokio::sync::mpsc::channel(1);
        let server = tokio::spawn(async move {
            let router = axum::Router::new().fallback(move |request: axum::extract::Request| {
                let tx = tx.clone();
                async move {
                    if request.uri().path() != "/mcp" {
                        let _ = tx.try_send(request.headers().get("authorization").cloned());
                        tokio::time::sleep(Duration::from_millis(50)).await;
                    }
                    axum::Json(serde_json::json!({"commands":[]}))
                }
            });
            axum::serve(listener, router).await.unwrap();
        });
        let args = runtime_args(&settings(), &path, &format!("{origin}/mcp"));
        let mut args: Vec<_> = args
            .into_iter()
            .skip(1)
            .map(|a| a.into_string().unwrap())
            .collect();
        let timeout = args.iter().position(|s| s == "15s").unwrap();
        args[timeout] = "100ms".into();
        args.extend(["--control-plane.base-url".into(), origin]);
        let env = std::collections::BTreeMap::from([
            (CHILD_CONTROL_PLANE_API_KEY_ENV, "sk-testfixture"),
            (CHILD_MCP_AUTHORIZATION_ENV, "Bearer fixture"),
        ]);
        let input =
            std::ffi::CString::new(serde_json::json!({"Args":args,"Env":env}).to_string()).unwrap();
        let runtime = Runtime(unsafe { controlStart(input.as_ptr()) });
        assert_ne!(runtime.0, 0);
        let auth = tokio::time::timeout(Duration::from_secs(10), rx.recv())
            .await
            .unwrap()
            .unwrap()
            .unwrap();
        assert_eq!(auth, "Bearer sk-testfixture");
        assert!(!runtime.done());
        assert!(path.is_file());
        tokio::task::spawn_blocking(move || drop(runtime))
            .await
            .unwrap();
        server.abort();
    }

    fn settings() -> OpenAiTunnelConfig {
        OpenAiTunnelConfig {
            tunnel_id: "tunnel_0123456789abcdef0123456789abcdef".into(),
            api_key_ref: "env:CONTROL_PLANE_API_KEY".into(),
            organization_id: Some("org_test".into()),
        }
    }

    #[test]
    fn builds_runtime_arguments_without_literal_secret_material() {
        let args = runtime_args(
            &settings(),
            Path::new("/tmp/health.url"),
            "http://127.0.0.1:3000/mcp",
        )
        .into_iter()
        .map(|value| value.to_string_lossy().into_owned())
        .collect::<Vec<_>>();
        assert_eq!(args[0], "run");
        assert!(args.windows(2).any(|pair| pair
            == [
                "--control-plane.api-key",
                "env:CODEX_FREE_OPENAI_TUNNEL_API_KEY"
            ]));
        assert!(args.windows(2).any(|pair| pair
            == [
                "--mcp.extra-headers",
                "Authorization: env:CODEX_FREE_INTERNAL_MCP_AUTHORIZATION"
            ]));
        assert!(args.windows(2).any(|pair| pair
            == [
                "--mcp.discovery-extra-headers",
                "Authorization: env:CODEX_FREE_INTERNAL_MCP_AUTHORIZATION"
            ]));
        assert!(
            args.windows(2)
                .any(|pair| { pair == ["--mcp.server-url", "http://127.0.0.1:3000/mcp"] })
        );
        assert!(
            args.windows(2)
                .any(|pair| { pair == ["--control-plane.organization-id", "org_test"] })
        );
        assert!(!args.iter().any(|arg| arg == "env:CONTROL_PLANE_API_KEY"));
    }

    #[test]
    fn internal_mcp_header_uses_the_bearer_scheme() {
        assert_eq!(
            bearer_authorization_value("internal-token").as_str(),
            "Bearer internal-token"
        );
    }

    #[test]
    fn runtime_api_key_validation_matches_the_official_character_set() {
        assert!(validate_runtime_api_key("sk-valid_key-123").is_ok());
        assert!(validate_runtime_api_key("").is_err());
        assert!(validate_runtime_api_key("key with spaces").is_err());
        assert!(validate_runtime_api_key("key\nvalue").is_err());
        assert!(validate_runtime_api_key(&"a".repeat(MAX_KEY_BYTES as usize + 1)).is_err());
    }

    #[test]
    fn health_url_must_be_plain_loopback_http() {
        assert!(parse_loopback_health_url("http://127.0.0.1:49152/").is_ok());
        assert!(parse_loopback_health_url("http://[::1]:49152/").is_ok());
        assert!(parse_loopback_health_url("https://127.0.0.1:49152/").is_err());
        assert!(parse_loopback_health_url("http://example.com:49152/").is_err());
        assert!(parse_loopback_health_url("http://user@127.0.0.1:49152/").is_err());
    }

    #[test]
    fn diagnostics_redact_tunnel_ids_and_api_keys() {
        let detail = sanitize_detail(
            "tunnel=tunnel_0123456789abcdef0123456789abcdef key=sk-example_secret_123456",
        );
        assert_eq!(detail, "tunnel=[tunnel-id] key=[redacted-key]");
    }

    #[test]
    fn reads_the_first_successful_control_plane_poll_metric() {
        let metrics = "# HELP commands_poll_last_successful_timestamp_seconds last success\n\
                       commands_poll_cycles_total 2\n\
                       commands_poll_last_successful_timestamp_seconds{otel_scope_name=\"controlplane\",otel_scope_schema_url=\"\",otel_scope_version=\"\"} 1787429375\n";
        assert_eq!(
            parse_metric_value(metrics, POLL_SUCCESS_METRIC),
            Some(1_787_429_375.0)
        );
        assert_eq!(parse_metric_value(metrics, "missing"), None);
    }

    #[tokio::test]
    async fn runtime_only_health_contract_needs_no_admin_api() {
        use axum::{Router, routing::get};

        let app = Router::new()
            .route("/readyz", get(|| async { "ready" }))
            .route(
                "/metrics",
                get(|| async {
                    "commands_poll_last_successful_timestamp_seconds{otel_scope_name=\"controlplane\"} 1787429375\n"
                }),
            );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        let server = tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
        let base_url = Url::parse(&format!("http://{address}/")).unwrap();
        let client = crate::tls::client_builder().no_proxy().build().unwrap();

        assert_eq!(
            client
                .get(base_url.join("api/status").unwrap())
                .send()
                .await
                .unwrap()
                .status(),
            StatusCode::NOT_FOUND
        );
        assert_eq!(
            probe_tunnel_health(&client, &base_url).await,
            TunnelHealth::Healthy
        );

        server.abort();
    }
}
