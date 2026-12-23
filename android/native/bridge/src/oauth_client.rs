//! Deliberately ChatGPT-scoped CIMD: one exact public URL, public-none + PKCE.
//! No OAuth store lock may be held while awaiting resolve(). No document URL is followed.
use anyhow::{Result, anyhow, bail};
use reqwest::{
    Client,
    header::{
        ACCEPT, ACCEPT_ENCODING, AGE, CACHE_CONTROL, CONTENT_ENCODING, CONTENT_LENGTH,
        CONTENT_TYPE, DATE, EXPIRES, HeaderMap, VARY,
    },
};
use serde::Deserialize;
use std::{
    future::Future,
    net::{IpAddr, SocketAddr, ToSocketAddrs},
    pin::Pin,
    sync::{
        Arc,
        atomic::{AtomicBool, Ordering},
    },
    time::{Duration, SystemTime},
};
use tokio::{
    sync::{Mutex, Semaphore, oneshot},
    time::{Instant, timeout},
};

pub(super) const CHATGPT_CLIENT_ID: &str = "https://chatgpt.com/oauth/client.json";
const HOST: &str = "chatgpt.com";
const CALLBACK: &str = "https://chatgpt.com/connector_platform_oauth_redirect";
const MAX_BODY: usize = 64 * 1024;
const MAX_ADDRESSES: usize = 8;
const DEADLINE: Duration = Duration::from_secs(8);
const CONNECT_TIMEOUT: Duration = Duration::from_secs(3);
const MAX_CACHE: Duration = Duration::from_secs(3600);
const FETCH_INTERVAL: Duration = Duration::from_secs(5);
static FETCH_SLOT: Semaphore = Semaphore::const_new(1);
static DNS_BUSY: AtomicBool = AtomicBool::new(false);

#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct ResolvedClient {
    pub(super) client_id: String,
    pub(super) redirect_uris: Vec<String>,
}

#[derive(Deserialize)]
struct Document {
    client_id: String,
    client_name: String,
    redirect_uris: Vec<String>,
    grant_types: Vec<String>,
    response_types: Vec<String>,
    // Value distinguishes absent from null: malformed plural never uses singular fallback.
    #[serde(default)]
    token_endpoint_auth_methods_supported: Field,
    #[serde(default)]
    token_endpoint_auth_method: Field,
}

#[derive(Default)]
enum Field {
    #[default]
    Absent,
    Present(serde_json::Value),
}
impl<'de> Deserialize<'de> for Field {
    fn deserialize<D: serde::Deserializer<'de>>(d: D) -> std::result::Result<Self, D::Error> {
        serde_json::Value::deserialize(d).map(Self::Present)
    }
}

fn parse_document(bytes: &[u8]) -> Result<ResolvedClient> {
    if bytes.is_empty() || bytes.len() > MAX_BODY {
        bail!("invalid client metadata");
    }
    let doc: Document =
        serde_json::from_slice(bytes).map_err(|_| anyhow!("invalid client metadata"))?;
    if doc.client_id != CHATGPT_CLIENT_ID
        || doc.client_name.trim().is_empty()
        || doc.client_name.len() > 128
        || doc.client_name.chars().any(char::is_control)
        || doc.redirect_uris.is_empty()
        || doc.redirect_uris.len() > 16
        || !doc.redirect_uris.iter().any(|v| v == CALLBACK)
        || doc
            .redirect_uris
            .iter()
            .any(|v| !valid_redirect_metadata(v))
        || !valid_list(&doc.grant_types)
        || !doc.grant_types.iter().any(|v| v == "authorization_code")
        || !valid_list(&doc.response_types)
        || !doc.response_types.iter().any(|v| v == "code")
    {
        bail!("invalid client metadata");
    }
    let public_none = match doc.token_endpoint_auth_methods_supported {
        Field::Present(serde_json::Value::Array(methods)) => {
            !methods.is_empty()
                && methods.len() <= 16
                && methods
                    .iter()
                    .all(|v| v.as_str().is_some_and(|v| !v.is_empty() && v.len() <= 128))
                && methods.iter().any(|v| v.as_str() == Some("none"))
        }
        Field::Present(_) => false,
        Field::Absent => matches!(doc.token_endpoint_auth_method,
            Field::Present(serde_json::Value::String(ref value)) if value == "none"),
    };
    if !public_none {
        bail!("unsupported client authentication");
    }
    // Extra advertised grants/auth methods do not enable server flows. Unknown
    // logo/client/JWKS fields are ignored, never dereferenced or copied into a request.
    Ok(ResolvedClient {
        client_id: doc.client_id,
        redirect_uris: vec![CALLBACK.into()],
    })
}

fn valid_list(values: &[String]) -> bool {
    !values.is_empty()
        && values.len() <= 16
        && values.iter().all(|v| !v.is_empty() && v.len() <= 256)
}

fn valid_redirect_metadata(value: &str) -> bool {
    if value.is_empty()
        || value.len() > 2048
        || !value.bytes().all(|b| (0x21..=0x7e).contains(&b))
        || value.contains('*')
    {
        return false;
    }
    url::Url::parse(value).is_ok_and(|url| {
        url.scheme() == "https"
            && url.host_str().is_some()
            && url.username().is_empty()
            && url.password().is_none()
            && url.fragment().is_none()
    })
}

fn public_address(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v) => {
            let [a, b, c, _] = v.octets();
            !matches!(a, 0 | 10 | 127 | 224..=255)
                && !(a == 100 && (64..=127).contains(&b))
                && !(a == 169 && b == 254)
                && !(a == 172 && (16..=31).contains(&b))
                && !(a == 192
                    && (b == 168 || (b == 0 && matches!(c, 0 | 2)) || (b == 88 && c == 99)))
                && !(a == 198 && (matches!(b, 18 | 19) || (b == 51 && c == 100)))
                && !(a == 203 && b == 0 && c == 113)
        }
        IpAddr::V6(v) => {
            let s = v.segments();
            // Only ordinary global unicast; exclude IANA special-purpose,
            // documentation, transition and mapped/translation ranges.
            (s[0] & 0xe000) == 0x2000
                && !(s[0] == 0x2001 && (s[1] < 0x0200 || s[1] == 0x0db8))
                && s[0] != 0x2002
                && !(s[0] == 0x3fff && s[1] < 0x1000)
        }
    }
}

fn pinned_addresses(values: Vec<SocketAddr>) -> Result<Vec<SocketAddr>> {
    if values.is_empty()
        || values.len() > MAX_ADDRESSES
        || values.iter().any(|v| {
            v.port() != 443
                || !public_address(v.ip())
                || matches!(v, SocketAddr::V6(v) if v.scope_id() != 0)
        })
    {
        bail!("client metadata destination rejected");
    }
    Ok(values)
}

struct DnsLease;
impl Drop for DnsLease {
    fn drop(&mut self) {
        DNS_BUSY.store(false, Ordering::Release);
    }
}

async fn resolve_public_addresses() -> Result<Vec<SocketAddr>> {
    DNS_BUSY
        .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
        .map_err(|_| anyhow!("client metadata unavailable"))?;
    let lease = DnsLease;
    let (tx, rx) = oneshot::channel();
    // libc DNS is not cancellable. One detached worker owns the global lease
    // even after caller timeout; no unbounded blocking-pool growth or runtime
    // shutdown join. A dropped receiver cannot initiate any subsequent HTTPS.
    std::thread::Builder::new()
        .name("cimd-dns".into())
        .spawn(move || {
            let _lease = lease;
            let result = (HOST, 443)
                .to_socket_addrs()
                .map(|iter| iter.take(MAX_ADDRESSES + 1).collect::<Vec<_>>())
                .map_err(|_| anyhow!("client metadata unavailable"));
            let _ = tx.send(result);
        })
        .map_err(|_| anyhow!("client metadata unavailable"))?;
    pinned_addresses(
        rx.await
            .map_err(|_| anyhow!("client metadata unavailable"))??,
    )
}

fn pinned_client(addresses: &[SocketAddr]) -> Result<Client> {
    // A fresh client per fetch prevents pooled connections surviving a DNS
    // policy decision. URL hostname remains chatgpt.com for SNI/cert validation.
    Client::builder()
        .https_only(true)
        .use_rustls_tls()
        .no_proxy()
        .redirect(reqwest::redirect::Policy::none())
        .retry(reqwest::retry::for_host(HOST).max_retries_per_request(0))
        .referer(false)
        .no_gzip()
        .no_brotli()
        .no_deflate()
        .no_zstd()
        .min_tls_version(reqwest::tls::Version::TLS_1_2)
        .http1_only()
        .connect_timeout(CONNECT_TIMEOUT)
        .timeout(DEADLINE)
        .pool_max_idle_per_host(0)
        .resolve_to_addrs(HOST, addresses)
        .build()
        .map_err(|_| anyhow!("client metadata unavailable"))
}

struct Response {
    status: u16,
    headers: HeaderMap,
    body: Vec<u8>,
    elapsed: Duration,
}
type FetchFuture<'a> = Pin<Box<dyn Future<Output = Result<Response>> + Send + 'a>>;
trait Fetch: Send + Sync {
    fn fetch(&self) -> FetchFuture<'_>;
}
struct HttpsFetch;
impl Fetch for HttpsFetch {
    fn fetch(&self) -> FetchFuture<'_> {
        Box::pin(async {
            let _slot = FETCH_SLOT
                .try_acquire()
                .map_err(|_| anyhow!("client metadata unavailable"))?;
            let started = Instant::now();
            let addresses = resolve_public_addresses().await?;
            let client = pinned_client(&addresses)?;
            let mut response = client
                .get(CHATGPT_CLIENT_ID)
                .header(ACCEPT, "application/json")
                .header(ACCEPT_ENCODING, "identity")
                .send()
                .await
                .map_err(|_| anyhow!("client metadata unavailable"))?;
            let status = response.status().as_u16();
            let headers = response.headers().clone();
            validate_headers(status, &headers)?;
            let mut body = Vec::new();
            while let Some(chunk) = response
                .chunk()
                .await
                .map_err(|_| anyhow!("client metadata unavailable"))?
            {
                if chunk.len() > MAX_BODY.saturating_sub(body.len()) {
                    bail!("invalid client metadata");
                }
                body.extend_from_slice(&chunk);
            }
            Ok(Response {
                status,
                headers,
                body,
                elapsed: started.elapsed(),
            })
        })
    }
}

fn single_header<'a>(headers: &'a HeaderMap, name: &str) -> Result<Option<&'a str>> {
    let mut entries = headers.get_all(name).iter();
    let first = entries.next();
    if entries.next().is_some() {
        bail!("invalid client metadata headers");
    }
    first
        .map(|v| {
            v.to_str()
                .map_err(|_| anyhow!("invalid client metadata headers"))
        })
        .transpose()
}

fn validate_headers(status: u16, headers: &HeaderMap) -> Result<()> {
    if status != 200
        || headers.len() > 64
        || headers
            .iter()
            .map(|(k, v)| k.as_str().len() + v.as_bytes().len())
            .sum::<usize>()
            > 16 * 1024
    {
        bail!("client metadata unavailable");
    }
    let mime = single_header(headers, CONTENT_TYPE.as_str())?
        .unwrap_or("")
        .split(';')
        .next()
        .unwrap_or("")
        .trim();
    if !mime.eq_ignore_ascii_case("application/json") {
        bail!("invalid client metadata content type");
    }
    if single_header(headers, CONTENT_ENCODING.as_str())?
        .is_some_and(|v| !v.eq_ignore_ascii_case("identity"))
    {
        bail!("invalid client metadata encoding");
    }
    if let Some(value) = single_header(headers, CONTENT_LENGTH.as_str())? {
        if value
            .parse::<usize>()
            .ok()
            .filter(|v| *v <= MAX_BODY)
            .is_none()
        {
            bail!("invalid client metadata length");
        }
    }
    Ok(())
}

// Conservative HTTP cache: no heuristics, stale reuse, conditional requests or
// stale-if-error. Explicit freshness is an upper bound, capped locally at 1h.
fn freshness(headers: &HeaderMap, elapsed: Duration, now: SystemTime) -> Duration {
    fn compute(headers: &HeaderMap, elapsed: Duration, now: SystemTime) -> Result<Duration> {
        if headers.contains_key(VARY) || headers.contains_key("set-cookie") {
            return Ok(Duration::ZERO);
        }
        let mut max_age = None;
        let mut seen_max_age = false;
        let mut seen_s_maxage = false;
        for header in headers.get_all(CACHE_CONTROL) {
            let text = header.to_str().map_err(|_| anyhow!("cache"))?;
            for part in text.split(',') {
                let mut kv = part.trim().splitn(2, '=');
                let name = kv.next().unwrap_or("").trim();
                let value = kv.next().map(str::trim);
                if name.is_empty() || !name.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-')
                {
                    return Ok(Duration::ZERO);
                }
                if ["no-store", "no-cache", "private"]
                    .iter()
                    .any(|v| name.eq_ignore_ascii_case(v))
                {
                    return Ok(Duration::ZERO);
                }
                if name.eq_ignore_ascii_case("max-age") || name.eq_ignore_ascii_case("s-maxage") {
                    let seen = if name.eq_ignore_ascii_case("max-age") {
                        &mut seen_max_age
                    } else {
                        &mut seen_s_maxage
                    };
                    if *seen {
                        return Ok(Duration::ZERO);
                    }
                    *seen = true;
                    let value = value.ok_or_else(|| anyhow!("cache"))?;
                    let value = value
                        .strip_prefix('"')
                        .and_then(|v| v.strip_suffix('"'))
                        .unwrap_or(value);
                    if value.is_empty() || !value.bytes().all(|v| v.is_ascii_digit()) {
                        bail!("cache");
                    }
                    let age = value.parse::<u64>().map_err(|_| anyhow!("cache"))?;
                    max_age = Some(max_age.map_or(age, |old: u64| old.min(age)));
                }
            }
        }
        if single_header(headers, "pragma")?.is_some_and(|v| v.eq_ignore_ascii_case("no-cache")) {
            return Ok(Duration::ZERO);
        }
        let date =
            single_header(headers, DATE.as_str())?.and_then(|v| httpdate::parse_http_date(v).ok());
        let lifetime = if let Some(age) = max_age {
            Duration::from_secs(age)
        } else if let (Some(date), Some(expires)) = (
            date,
            single_header(headers, EXPIRES.as_str())?
                .and_then(|v| httpdate::parse_http_date(v).ok()),
        ) {
            expires.duration_since(date).unwrap_or_default()
        } else {
            return Ok(Duration::ZERO);
        };
        // Missing/invalid Date is conservatively non-cacheable.
        let Some(date) = date else {
            return Ok(Duration::ZERO);
        };
        let age = match single_header(headers, AGE.as_str())? {
            Some(v) if !v.is_empty() && v.bytes().all(|b| b.is_ascii_digit()) => {
                Duration::from_secs(v.parse::<u64>().map_err(|_| anyhow!("cache"))?)
            }
            Some(_) => return Ok(Duration::ZERO),
            None => Duration::ZERO,
        };
        let current_age = now
            .duration_since(date)
            .unwrap_or_default()
            .max(age)
            .saturating_add(elapsed);
        Ok(lifetime.saturating_sub(current_age).min(MAX_CACHE))
    }
    compute(headers, elapsed, now).unwrap_or_default()
}

#[derive(Default)]
struct Cache {
    entry: Option<(ResolvedClient, Instant)>,
    last_attempt: Option<Instant>,
}
pub(super) struct ClientResolver {
    fetcher: Arc<dyn Fetch>,
    cache: Mutex<Cache>,
}
impl ClientResolver {
    pub(super) fn new() -> Result<Self> {
        Ok(Self {
            fetcher: Arc::new(HttpsFetch),
            cache: Mutex::new(Cache::default()),
        })
    }

    pub(super) async fn resolve(&self, client_id: &str) -> Result<ResolvedClient> {
        if client_id != CHATGPT_CLIENT_ID {
            bail!("unsupported client");
        }
        // Fail busy immediately rather than accumulating waiters/requests. This
        // is the resolver's own lock, never the OAuth grant/token store mutex.
        let mut cache = self
            .cache
            .try_lock()
            .map_err(|_| anyhow!("client metadata unavailable"))?;
        let now = Instant::now();
        if let Some((value, expires)) = &cache.entry {
            if *expires > now {
                return Ok(value.clone());
            }
        }
        cache.entry = None; // no stale success on refresh failure
        if cache
            .last_attempt
            .is_some_and(|last| now.duration_since(last) < FETCH_INTERVAL)
        {
            bail!("client metadata unavailable");
        }
        cache.last_attempt = Some(now);
        let response = timeout(DEADLINE, self.fetcher.fetch())
            .await
            .map_err(|_| anyhow!("client metadata unavailable"))?
            .map_err(|_| anyhow!("client metadata unavailable"))?;
        validate_headers(response.status, &response.headers)?;
        if single_header(&response.headers, CONTENT_LENGTH.as_str())?
            .is_some_and(|v| v.parse::<usize>().ok() != Some(response.body.len()))
        {
            bail!("invalid client metadata length");
        }
        let client = parse_document(&response.body)?;
        let ttl = freshness(&response.headers, response.elapsed, SystemTime::now());
        if !ttl.is_zero() {
            cache.entry = Some((client.clone(), Instant::now() + ttl));
        }
        Ok(client)
    }

    #[cfg(test)]
    pub(super) fn fixture() -> Self {
        let value = parse_document(br#"{"client_id":"https://chatgpt.com/oauth/client.json","client_name":"ChatGPT","redirect_uris":["https://chatgpt.com/connector_platform_oauth_redirect"],"grant_types":["authorization_code","refresh_token","urn:ietf:params:oauth:grant-type:jwt-bearer"],"response_types":["code"],"token_endpoint_auth_methods_supported":["none","private_key_jwt"],"token_endpoint_auth_method":"private_key_jwt"}"#)
            .expect("fixed synthetic CIMD fixture");
        Self {
            fetcher: Arc::new(FixtureNoNetwork),
            cache: Mutex::new(Cache {
                entry: Some((value, Instant::now() + MAX_CACHE)),
                last_attempt: None,
            }),
        }
    }
}
#[cfg(test)]
struct FixtureNoNetwork;
#[cfg(test)]
impl Fetch for FixtureNoNetwork {
    fn fetch(&self) -> FetchFuture<'_> {
        Box::pin(async { bail!("fixture cache expired; network forbidden") })
    }
}

#[cfg(test)]
#[path = "oauth_client_tests.rs"]
mod tests;
