//! Desktop managed Cloudflare login uses the same official, explicitly versioned
//! cloudflared bootstrap as Android. The service's native edge remains independent
//! of cloudflared. Account-management credentials exist only in this worker.
use anyhow::{Context, bail, ensure};
use base64::{
    Engine,
    engine::general_purpose::{STANDARD, URL_SAFE},
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{
    collections::HashSet,
    fs,
    io::{self, BufRead, Read, Write},
    os::unix::fs::{MetadataExt, OpenOptionsExt},
    path::{Path, PathBuf},
    process::Stdio,
    time::Duration,
};
use tokio::{
    io::AsyncReadExt,
    process::Command,
    sync::mpsc,
    time::{Instant, timeout},
};
use zeroize::Zeroizing;

const TOOL: &str = "/usr/bin/cloudflared";
const VERSION: &str = "2026.10.7";
const AUTH_PREFIX: &str = "https://dash.cloudflare.com/argotunnel?aud=&callback=https%3A%2F%2Flogin.cloudflareaccess.org%2F";
const LINE_LIMIT: usize = 4096;
const OUTPUT_LIMIT: usize = 256 * 1024;
const CERT_LIMIT: u64 = 32 * 1024;
const RESPONSE_LIMIT: usize = 2 * 1024 * 1024;

#[derive(Deserialize)]
#[serde(tag = "action", rename_all = "snake_case", deny_unknown_fields)]
enum Request {
    Cancel,
    Page { page: u32 },
}

fn emit(value: Value) -> anyhow::Result<()> {
    let mut output = io::stdout().lock();
    serde_json::to_writer(&mut output, &value)?;
    output.write_all(b"\n")?;
    output.flush()?;
    Ok(())
}

fn input() -> mpsc::Receiver<Request> {
    let (send, receive) = mpsc::channel(2);
    std::thread::spawn(move || {
        let stdin = io::stdin();
        let mut stdin = stdin.lock();
        loop {
            let mut line = Vec::new();
            let complete = loop {
                let available = match stdin.fill_buf() {
                    Ok(value) => value,
                    Err(_) => return,
                };
                if available.is_empty() {
                    return;
                }
                let end = available.iter().position(|b| *b == b'\n');
                let count = end.map(|i| i + 1).unwrap_or(available.len());
                if count > 1024usize.saturating_sub(line.len()) {
                    return;
                }
                line.extend_from_slice(&available[..count]);
                stdin.consume(count);
                if end.is_some() {
                    break true;
                }
            };
            if !complete {
                return;
            }
            let request = match serde_json::from_slice::<Request>(&line) {
                Ok(request) => request,
                Err(_) => return,
            };
            if send.blocking_send(request).is_err() {
                return;
            }
        }
    });
    receive
}

fn canonical_login_url(value: &str) -> bool {
    let Some(key) = value
        .strip_prefix(AUTH_PREFIX)
        .and_then(|v| v.strip_suffix("%3D"))
    else {
        return false;
    };
    if key.len() != 43
        || !key
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
    {
        return false;
    }
    let padded = format!("{key}=");
    let Ok(decoded) = URL_SAFE.decode(&padded) else {
        return false;
    };
    let decoded = Zeroizing::new(decoded);
    decoded.len() == 32 && URL_SAFE.encode(decoded.as_slice()) == padded
}

#[derive(Default)]
struct Lines {
    bytes: Zeroizing<Vec<u8>>,
}
impl Lines {
    fn accept(
        &mut self,
        data: &[u8],
        seen: &mut Option<Zeroizing<String>>,
        total: &mut usize,
    ) -> anyhow::Result<Option<String>> {
        *total += data.len();
        ensure!(*total <= OUTPUT_LIMIT, "login output exceeded bound");
        let mut fresh = None;
        for &byte in data {
            if byte == b'\n' {
                let slice = self.bytes.strip_suffix(b"\r").unwrap_or(&self.bytes);
                if let Ok(line) = std::str::from_utf8(slice) {
                    if line.starts_with("https://") {
                        ensure!(canonical_login_url(line), "unrecognized login address");
                        if let Some(previous) = seen {
                            ensure!(previous.as_str() == line, "conflicting login address");
                        } else {
                            let url = line.to_owned();
                            *seen = Some(Zeroizing::new(url.clone()));
                            fresh = Some(url);
                        }
                    }
                }
                self.bytes.fill(0);
                self.bytes.clear();
            } else {
                ensure!(self.bytes.len() < LINE_LIMIT, "login line exceeded bound");
                self.bytes.push(byte);
            }
        }
        Ok(fresh)
    }
}

fn trusted_binary() -> anyhow::Result<()> {
    let metadata = fs::symlink_metadata(TOOL).context("cloudflared is not installed")?;
    ensure!(
        metadata.is_file()
            && metadata.uid() == 0
            && metadata.mode() & 0o022 == 0
            && metadata.mode() & 0o111 != 0,
        "cloudflared must be a root-owned regular executable"
    );
    Ok(())
}

fn private_home() -> anyhow::Result<tempfile::TempDir> {
    let uid = unsafe { libc::geteuid() };
    let root = PathBuf::from(format!("/run/user/{uid}"));
    let meta = fs::symlink_metadata(&root)?;
    ensure!(
        meta.is_dir() && meta.uid() == uid && meta.mode() & 0o077 == 0,
        "private volatile login directory unavailable"
    );
    Ok(tempfile::Builder::new()
        .prefix("control-cloudflare-login-")
        .tempdir_in(root)?)
}

fn command(home: &Path) -> Command {
    let mut cmd = Command::new(TOOL);
    cmd.env_clear()
        .env("HOME", home)
        .env("TMPDIR", home)
        .env("PATH", home)
        // Do not inherit any browser session, account, proxy, or display environment.
        .current_dir(home)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .kill_on_drop(true);
    let parent = unsafe { libc::getpid() };
    // SAFETY: only async-signal-safe libc operations in the post-fork child.
    unsafe {
        cmd.pre_exec(move || {
            if libc::prctl(libc::PR_SET_PDEATHSIG, libc::SIGKILL) != 0 || libc::getppid() != parent
            {
                return Err(io::Error::last_os_error());
            }
            Ok(())
        });
    }
    cmd
}

async fn version(home: &Path) -> anyhow::Result<()> {
    trusted_binary()?;
    let result = timeout(
        Duration::from_secs(5),
        command(home).arg("--version").output(),
    )
    .await??;
    ensure!(
        result.status.success() && result.stdout.len() <= 4096 && result.stderr.len() <= 4096,
        "cloudflared version unavailable"
    );
    let version = std::str::from_utf8(&result.stdout)?
        .split_whitespace()
        .collect::<Vec<_>>();
    ensure!(
        version.get(..3) == Some(&["cloudflared", "version", VERSION]),
        "unsupported cloudflared version"
    );
    Ok(())
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Certificate {
    #[serde(rename = "accountID")]
    account: String,
    #[serde(rename = "zoneID")]
    zone: String,
    #[serde(rename = "apiToken")]
    token: String,
    #[serde(default)]
    endpoint: String,
}
struct Session {
    account: String,
    zone: String,
    token: Zeroizing<String>,
}
fn hex_id(s: &str) -> bool {
    s.len() == 32
        && s.bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}
fn tunnel_id(s: &str) -> bool {
    s.len() == 36
        && s.bytes().enumerate().all(|(i, b)| {
            if [8, 13, 18, 23].contains(&i) {
                b == b'-'
            } else {
                b.is_ascii_digit() || (b'a'..=b'f').contains(&b)
            }
        })
}
fn parse_certificate(bytes: &[u8]) -> anyhow::Result<Session> {
    ensure!(
        !bytes.is_empty() && bytes.len() as u64 <= CERT_LIMIT,
        "invalid login certificate"
    );
    let text = std::str::from_utf8(bytes)?;
    let text = text
        .strip_prefix("-----BEGIN ARGO TUNNEL TOKEN-----\n")
        .and_then(|t| {
            t.strip_suffix("-----END ARGO TUNNEL TOKEN-----\n")
                .or_else(|| t.strip_suffix("-----END ARGO TUNNEL TOKEN-----"))
        })
        .context("invalid login certificate")?;
    ensure!(text.ends_with('\n'), "invalid login certificate");
    let encoded = Zeroizing::new(text.replace('\n', ""));
    let decoded = Zeroizing::new(STANDARD.decode(encoded.as_bytes())?);
    ensure!(
        STANDARD.encode(decoded.as_slice()) == *encoded,
        "noncanonical login certificate"
    );
    let cert: Certificate = serde_json::from_slice(&decoded)?;
    let token = Zeroizing::new(cert.token);
    ensure!(
        hex_id(&cert.account)
            && hex_id(&cert.zone)
            && cert.endpoint.is_empty()
            && !token.is_empty()
            && token.len() <= 8192
            && token.bytes().all(|b| (33..=126).contains(&b)),
        "unsupported login certificate"
    );
    Ok(Session {
        account: cert.account,
        zone: cert.zone,
        token,
    })
}

fn read_certificate(home: &Path) -> anyhow::Result<Session> {
    let uid = unsafe { libc::geteuid() };
    let directory = home.join(".cloudflared");
    let dm = fs::symlink_metadata(&directory)?;
    ensure!(
        dm.is_dir() && dm.uid() == uid && dm.mode() & 0o022 == 0,
        "invalid certificate directory"
    );
    let file = fs::OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(directory.join("cert.pem"))?;
    let meta = file.metadata()?;
    ensure!(
        meta.is_file()
            && meta.uid() == uid
            && meta.mode() & 0o022 == 0
            && (1..=CERT_LIMIT).contains(&meta.len()),
        "invalid certificate file"
    );
    let mut bytes = Zeroizing::new(Vec::new());
    (&file).take(CERT_LIMIT + 1).read_to_end(&mut bytes)?;
    let after = file.metadata()?;
    ensure!(
        bytes.len() as u64 == meta.len()
            && (meta.ino(), meta.dev(), meta.ctime(), meta.ctime_nsec())
                == (after.ino(), after.dev(), after.ctime(), after.ctime_nsec()),
        "certificate changed"
    );
    parse_certificate(&bytes)
}

async fn login(rx: &mut mpsc::Receiver<Request>) -> anyhow::Result<Option<Session>> {
    trusted_binary()?;
    let home = private_home()?;
    version(home.path()).await?;
    emit(json!({"event":"waiting"}))?;
    let mut child = command(home.path())
        .args([
            "tunnel",
            "--no-autoupdate",
            "--loglevel",
            "info",
            "--output",
            "json",
            "login",
        ])
        .spawn()?;
    let mut out = child.stdout.take().context("missing login stdout")?;
    let mut err = child.stderr.take().context("missing login stderr")?;
    let mut out_done = false;
    let mut err_done = false;
    let mut out_lines = Lines::default();
    let mut err_lines = Lines::default();
    let mut out_buf = Zeroizing::new([0u8; 4096]);
    let mut err_buf = Zeroizing::new([0u8; 4096]);
    let mut total = 0;
    let mut seen = None;
    let mut exit = None;
    let deadline = Instant::now() + Duration::from_secs(600);
    let monitor: anyhow::Result<bool> = async {
        loop {
            if exit.is_some() && out_done && err_done { return Ok(true); }
            tokio::select! {
                biased;
                request = rx.recv() => return match request {
                    None | Some(Request::Cancel) => Ok(false),
                    _ => Err(anyhow::anyhow!("request before sign-in completed")),
                },
                _ = tokio::time::sleep_until(deadline) => bail!("login timed out"),
                result = child.wait(), if exit.is_none() => {
                    exit = Some(result?);
                    if !exit.as_ref().is_some_and(|status| status.success()) { bail!("login failed"); }
                },
                n = out.read(&mut *out_buf), if !out_done => {
                    let n = n?;
                    if n == 0 { out_done = true; }
                    else if let Some(url) = out_lines.accept(&out_buf[..n], &mut seen, &mut total)? {
                        emit(json!({"event":"browser","url":url}))?;
                    }
                    out_buf.fill(0);
                },
                n = err.read(&mut *err_buf), if !err_done => {
                    let n = n?;
                    if n == 0 { err_done = true; }
                    else if let Some(url) = err_lines.accept(&err_buf[..n], &mut seen, &mut total)? {
                        emit(json!({"event":"browser","url":url}))?;
                    }
                    err_buf.fill(0);
                },
            }
        }
    }.await;
    if exit.is_none() {
        let _ = child.start_kill();
        if !matches!(
            timeout(Duration::from_secs(3), child.wait()).await,
            Ok(Ok(_))
        ) {
            // Never delete a directory that an unreaped child may still use.
            let _ = home.keep();
            bail!("login child did not retire");
        }
    }
    let session = match monitor {
        Ok(true) if seen.is_some() && exit.is_some_and(|s| s.success()) => {
            read_certificate(home.path()).map(Some)
        }
        Ok(false) => Ok(None),
        Ok(true) => Err(anyhow::anyhow!("incomplete login")),
        Err(e) => Err(e),
    };
    drop(seen);
    home.close().context("login cleanup failed")?;
    session
}

fn display_name(value: &Value) -> anyhow::Result<String> {
    let value = value.as_str().context("missing display name")?;
    ensure!(
        !value.is_empty() && value.len() <= 512 && !value.chars().any(char::is_control),
        "invalid display name"
    );
    Ok(value.into())
}
fn host_name(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= 253
        && value.split('.').all(|label| {
            !label.is_empty()
                && label.len() <= 63
                && !label.starts_with('-')
                && !label.ends_with('-')
                && label
                    .bytes()
                    .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-')
        })
}

#[derive(Serialize)]
struct Tunnel {
    id: String,
    name: String,
    remote: bool,
}
struct Catalog {
    account: String,
    zone: String,
    tunnels: Vec<Tunnel>,
    next: bool,
}

struct Management {
    client: reqwest::Client,
    session: Session,
}
impl Management {
    fn new(session: Session) -> anyhow::Result<Self> {
        let client = reqwest::Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .no_proxy()
            .timeout(Duration::from_secs(20))
            .build()?;
        Ok(Self { client, session })
    }
    async fn get(&self, segments: &[&str], query: &[(&str, &str)]) -> anyhow::Result<Value> {
        // All callers provide explicit bound account/zone paths, never a supplied URL.
        let mut url = url::Url::parse("https://api.cloudflare.com/client/v4/")?;
        url.path_segments_mut()
            .map_err(|_| anyhow::anyhow!("invalid API origin"))?
            .pop_if_empty()
            .extend(segments);
        if !query.is_empty() {
            url.query_pairs_mut().extend_pairs(query);
        }
        let mut response = self
            .client
            .get(url)
            .bearer_auth(self.session.token.as_str())
            .send()
            .await?;
        ensure!(
            response.status().is_success()
                && response
                    .content_length()
                    .is_none_or(|n| n <= RESPONSE_LIMIT as u64),
            "Cloudflare permission or response failure"
        );
        let mut bytes = Zeroizing::new(Vec::new());
        while let Some(chunk) = response.chunk().await? {
            ensure!(
                chunk.len() <= RESPONSE_LIMIT.saturating_sub(bytes.len()),
                "Cloudflare response too large"
            );
            bytes.extend_from_slice(&chunk);
        }
        let value: Value = serde_json::from_slice(&bytes)?;
        ensure!(
            value["success"].as_bool() == Some(true),
            "Cloudflare request rejected"
        );
        Ok(value)
    }
    async fn page(&self, page: u32) -> anyhow::Result<Catalog> {
        ensure!((1..=100).contains(&page), "invalid catalogue page");
        let zone = self.get(&["zones", &self.session.zone], &[]).await?;
        let zone = &zone["result"];
        ensure!(
            zone["id"].as_str() == Some(self.session.zone.as_str())
                && zone["status"].as_str() == Some("active")
                && zone["account"]["id"].as_str() == Some(self.session.account.as_str()),
            "account binding changed"
        );
        let account = display_name(&zone["account"]["name"])?;
        let zone = display_name(&zone["name"])?;
        ensure!(host_name(&zone), "invalid zone hostname");
        let page_text = page.to_string();
        let response = self
            .get(
                &["accounts", &self.session.account, "cfd_tunnel"],
                &[
                    ("is_deleted", "false"),
                    ("page", &page_text),
                    ("per_page", "50"),
                ],
            )
            .await?;
        let rows = response["result"].as_array().context("invalid catalogue")?;
        ensure!(rows.len() <= 50, "catalogue too large");
        if let Some(info) = response.get("result_info") {
            ensure!(
                info.is_object()
                    && info
                        .get("page")
                        .is_none_or(|v| v.as_u64() == Some(page as u64))
                    && info.get("per_page").is_none_or(|v| v.as_u64() == Some(50)),
                "invalid catalogue page"
            );
        }
        let mut ids = HashSet::new();
        let mut tunnels = Vec::with_capacity(rows.len());
        for row in rows {
            let id = row["id"].as_str().context("invalid tunnel identity")?;
            ensure!(
                tunnel_id(id)
                    && ids.insert(id.to_owned())
                    && row["deleted_at"].is_null()
                    && row
                        .get("account_tag")
                        .is_none_or(|v| v.as_str() == Some(self.session.account.as_str())),
                "invalid tunnel row"
            );
            let remote = match row["config_src"].as_str() {
                Some("cloudflare") => true,
                Some("local") => false,
                _ => bail!("unknown tunnel configuration source"),
            };
            tunnels.push(Tunnel {
                id: id.into(),
                name: display_name(&row["name"])?,
                remote,
            });
        }
        Ok(Catalog {
            account,
            zone,
            next: !tunnels.is_empty() && page < 100,
            tunnels,
        })
    }
}

pub async fn run() -> anyhow::Result<()> {
    let mut rx = input();
    let session = match login(&mut rx).await {
        Ok(Some(session)) => session,
        Ok(None) => {
            emit(json!({"event":"cancelled"}))?;
            return Ok(());
        }
        Err(_) => {
            emit(json!({"event":"error","reason":"login_failed"}))?;
            return Ok(());
        }
    };
    let management = Management::new(session)?;
    let deadline = Instant::now() + Duration::from_secs(600);
    let mut page = 1;
    loop {
        let operation = management.page(page);
        let result = tokio::select! {
            biased;
            request = rx.recv() => {
                ensure!(matches!(request, None | Some(Request::Cancel)), "unexpected request");
                emit(json!({"event":"cancelled"}))?;
                return Ok(());
            },
            _ = tokio::time::sleep_until(deadline) => bail!("managed session expired"),
            result = operation => match result {
                Ok(result) => result,
                Err(_) => { emit(json!({"event":"error","reason":"catalogue_failed"}))?; return Ok(()); }
            },
        };
        emit(
            json!({"event":"catalogue","account":result.account,"zone":result.zone,
            "tunnels":result.tunnels,"next":result.next,"page":page}),
        )?;
        match tokio::select! {
            _ = tokio::time::sleep_until(deadline) => bail!("managed session expired"),
            request = rx.recv() => request,
        } {
            None | Some(Request::Cancel) => {
                emit(json!({"event":"cancelled"}))?;
                return Ok(());
            }
            Some(Request::Page { page: requested })
                if requested == page
                    || (page > 1 && requested == page - 1)
                    || (result.next && requested == page + 1) =>
            {
                page = requested
            }
            _ => bail!("invalid catalogue transition"),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn canonical_browser_receipt_exact_and_conflicting_output_denied() {
        let key = URL_SAFE.encode([7u8; 32]);
        let url = format!("{AUTH_PREFIX}{}%3D", key.strip_suffix('=').unwrap());
        assert!(canonical_login_url(&url));
        assert!(!canonical_login_url(&format!("{url}&unexpected=1")));
        assert!(!canonical_login_url(
            &url.replace("dash.cloudflare.com", "evil.invalid")
        ));
        let mut lines = Lines::default();
        let mut seen = None;
        let mut total = 0;
        assert!(
            lines
                .accept(url.as_bytes(), &mut seen, &mut total)
                .unwrap()
                .is_none()
        );
        assert_eq!(
            lines
                .accept(b"\n", &mut seen, &mut total)
                .unwrap()
                .as_deref(),
            Some(url.as_str())
        );
        assert!(
            lines
                .accept(b"https://evil.invalid\n", &mut seen, &mut total)
                .is_err()
        );
    }
    #[test]
    fn certificate_does_not_allow_credential_or_binding_substitution() {
        let pem = |json: &Value| {
            format!(
                "-----BEGIN ARGO TUNNEL TOKEN-----\n{}\n-----END ARGO TUNNEL TOKEN-----\n",
                STANDARD.encode(serde_json::to_vec(json).unwrap())
            )
        };
        let valid = json!({"accountID":"a".repeat(32),"zoneID":"b".repeat(32),"apiToken":"synthetic-api-token"});
        let session = parse_certificate(pem(&valid).as_bytes()).unwrap();
        assert_eq!(session.account, "a".repeat(32));
        assert_eq!(session.zone, "b".repeat(32));
        let mut bad = valid.clone();
        bad["endpoint"] = json!("https://evil.invalid");
        assert!(parse_certificate(pem(&bad).as_bytes()).is_err());
        bad["endpoint"] = Value::Null;
        assert!(parse_certificate(pem(&bad).as_bytes()).is_err());
        bad = valid.clone();
        bad["unknown"] = json!(true);
        assert!(parse_certificate(pem(&bad).as_bytes()).is_err());
        bad = valid.clone();
        bad["apiToken"] = json!("bad\nvalue");
        assert!(parse_certificate(pem(&bad).as_bytes()).is_err());
    }
}
