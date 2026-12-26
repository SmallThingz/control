//! Owner-only OAuth authorization-code flow with PKCE and opaque, scoped tokens.
//! Login keys and durable token hashes stay in private local files.
use anyhow::{Context, bail};
use axum::{
    Form, Json, Router,
    extract::{Query, Request, State},
    http::{HeaderMap, HeaderValue, StatusCode, header},
    middleware::Next,
    response::{Html, IntoResponse, Redirect, Response},
    routing::{get, post},
};
use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use serde::Deserialize;
use serde_json::json;
use sha2::{Digest, Sha256};
use std::{
    collections::HashMap,
    path::PathBuf,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};

#[path = "oauth_store.rs"]
mod persistence;
use persistence::{DurableStore, Token};

const CLIENT: &str = "remote-control";
const CALLBACK: &str = "https://chatgpt.com/connector_platform_oauth_redirect";
const SCOPE: &str = "remote-control";
const GEMINI_CLIENT: &str = "remote-control-gemini";

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, serde::Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
enum Client {
    #[default]
    Chatgpt,
    Gemini,
}
impl Client {
    fn is_chatgpt(&self) -> bool { *self == Self::Chatgpt }
}
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct GeminiClientConfig {
    pub redirect_uri: String,
    pub secret_file: PathBuf,
}
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct OAuthConfig {
    pub public_origin: String,
    pub owner_key_file: PathBuf,
    #[serde(default)]
    pub token_state_file: Option<PathBuf>,
    #[serde(default)]
    pub gemini_client: Option<GeminiClientConfig>,
}
impl OAuthConfig {
    pub fn validate(&self) -> anyhow::Result<()> {
        let u = url::Url::parse(&self.public_origin)?;
        if u.scheme() != "https"
            || u.host_str().is_none()
            || u.path() != "/"
            || u.query().is_some()
            || u.fragment().is_some()
            || !u.username().is_empty()
            || u.password().is_some()
            || self.public_origin.ends_with('/')
        {
            bail!(
                "oauth.publicOrigin must be an HTTPS origin without trailing slash, credentials, path, query or fragment"
            );
        }
        if let Some(gemini) = &self.gemini_client {
            let redirect = url::Url::parse(&gemini.redirect_uri)?;
            if redirect.scheme() != "https"
                || redirect.host_str() != Some("oauth-redirect.googleusercontent.com")
                || redirect.port().is_some()
                || !redirect.path().starts_with("/r/")
                || redirect.path().len() <= 3
                || redirect.query().is_some()
                || redirect.fragment().is_some()
                || !redirect.username().is_empty()
                || redirect.password().is_some()
                || redirect.as_str() != gemini.redirect_uri
            {
                bail!("Invalid Gemini OAuth redirect URI");
            }
        }
        Ok(())
    }
}
#[derive(Clone)]
struct Grant {
    client: Client,
    redirect: String,
    form_proof: String,
    challenge: String,
    state: String,
    resource: String,
    expires: Instant,
}
// Google account linking can leave the owner authorization page open while
// consent is reviewed. Five minutes is too short for that interactive step.
const PENDING_AUTHORIZATION_TTL: Duration = Duration::from_secs(30 * 60);
#[derive(Default)]
struct Store {
    pending: HashMap<String, Grant>,
    codes: HashMap<String, Grant>,
    access: HashMap<String, Token>,
    refresh: HashMap<String, Token>,
    failed: bool,
}
impl Store {
    fn prune(&mut self) {
        let now = Instant::now();
        self.pending.retain(|_, v| v.expires > now);
        self.codes.retain(|_, v| v.expires > now);
        self.access.retain(|_, v| v.expires > persistence::now());
        self.refresh.retain(|_, v| v.expires > persistence::now());
    }
}
pub struct OAuthState {
    config: OAuthConfig,
    owner_hash: [u8; 32],
    gemini_secret_hash: Option<[u8; 32]>,
    origin_key: String,
    store: Mutex<Store>,
    durable: DurableStore,
}
fn digest(s: &str) -> [u8; 32] {
    Sha256::digest(s.as_bytes()).into()
}
fn equal(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).fold(0u8, |diff, (x, y)| diff | (x ^ y)) == 0
}
fn random() -> String {
    let mut b = [0u8; 32];
    getrandom::getrandom(&mut b).expect("OS random source");
    URL_SAFE_NO_PAD.encode(b)
}
fn error(code: &'static str) -> Response {
    (StatusCode::BAD_REQUEST, Json(json!({"error":code}))).into_response()
}
impl OAuthState {
    pub fn new(config: OAuthConfig, origin_key: String) -> anyhow::Result<Arc<Self>> {
        config.validate()?;
        let owner_hash = private_key_hash(&config.owner_key_file)?;
        let gemini_secret_hash = config.gemini_client.as_ref()
            .map(|client| private_key_hash(&client.secret_file)).transpose()?;
        if gemini_secret_hash == Some(owner_hash) {
            bail!("Gemini client secret must differ from owner key");
        }
        let state_path = config
            .token_state_file
            .clone()
            .unwrap_or_else(|| config.owner_key_file.with_file_name("oauth-tokens.json"));
        let (durable, access, refresh) = DurableStore::open(
            state_path,
            config.public_origin.clone(),
            URL_SAFE_NO_PAD.encode(owner_hash),
        )?;
        Ok(Arc::new(Self {
            config,
            owner_hash,
            gemini_secret_hash,
            origin_key,
            store: Mutex::new(Store {
                access,
                refresh,
                ..Store::default()
            }),
            durable,
        }))
    }
    fn resource(&self) -> String {
        format!("{}/mcp", self.config.public_origin)
    }
    fn client(&self, id: &str) -> Option<Client> {
        match id {
            CLIENT => Some(Client::Chatgpt),
            GEMINI_CLIENT if self.gemini_secret_hash.is_some() => Some(Client::Gemini),
            _ => None,
        }
    }
    fn callback(&self, client: Client) -> &str {
        match client {
            Client::Chatgpt => CALLBACK,
            Client::Gemini => &self.config.gemini_client.as_ref().unwrap().redirect_uri,
        }
    }
    fn valid_resource(&self, client: Client, resource: Option<&str>) -> bool {
        resource == Some(self.resource().as_str()) || (client == Client::Gemini && resource.is_none())
    }
    fn issue(&self, store: &mut Store, client: Client, consumed_refresh: Option<String>, existing_refresh: Option<&str>) -> Response {
        store.prune();
        let mut access_tokens = store.access.clone();
        let mut refresh_tokens = store.refresh.clone();
        if let Some(hash) = consumed_refresh {
            refresh_tokens.remove(&hash);
        }
        if access_tokens.len() >= 1024 || refresh_tokens.len() >= 1024 {
            return error("temporarily_unavailable");
        }
        let access = random();
        let refresh = existing_refresh.map(str::to_owned).unwrap_or_else(random);
        access_tokens.insert(
            URL_SAFE_NO_PAD.encode(digest(&access)),
            Token {
                expires: persistence::now() + 3600,
                client,
            },
        );
        refresh_tokens.insert(
            URL_SAFE_NO_PAD.encode(digest(&refresh)),
            Token {
                expires: persistence::now() + 30 * 86400,
                client,
            },
        );
        if self.durable.save(&access_tokens, &refresh_tokens).is_err() {
            store.failed = true;
            tracing::error!("OAuth token state persistence failed; OAuth disabled until restart");
            return error("temporarily_unavailable");
        }
        store.access = access_tokens;
        store.refresh = refresh_tokens;
        let mut r=Json(json!({"access_token":access,"token_type":"Bearer","expires_in":3600,"refresh_token":refresh,"scope":SCOPE})).into_response();
        r.headers_mut()
            .insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
        r
    }
    pub fn routes(self: &Arc<Self>) -> Router {
        Router::new()
            .route(
                "/.well-known/oauth-protected-resource",
                get(resource_metadata),
            )
            .route(
                "/.well-known/oauth-protected-resource/mcp",
                get(resource_metadata),
            )
            .route(
                "/.well-known/oauth-authorization-server",
                get(server_metadata),
            )
            .route("/oauth/authorize", get(authorize))
            .route("/oauth/approve", post(approve))
            .route("/oauth/token", post(token))
            .with_state(self.clone())
    }
}
pub(crate) fn private_key_hash(path: &std::path::Path) -> anyhow::Result<[u8; 32]> {
    use std::io::Read;
    let mut options = std::fs::OpenOptions::new();
    options.read(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK);
    }
    #[cfg(not(unix))]
    {
        if std::fs::symlink_metadata(path)?.file_type().is_symlink() {
            bail!("OAuth key must be a regular file");
        }
    }
    let file = options.open(path).context("open private OAuth key")?;
    let meta = file.metadata()?;
    if !meta.is_file() { bail!("OAuth key must be a regular file"); }
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        if meta.mode() & 0o077 != 0 || meta.uid() != unsafe { libc::geteuid() } {
            bail!("OAuth owner key must be owned by the running user and private (mode 0600)");
        }
    }
    if meta.len() > 1024 { bail!("OAuth key is too large"); }
    let mut key = zeroize::Zeroizing::new(String::new());
    (&file).take(1025).read_to_string(&mut key)?;
    if key.len() as u64 != meta.len() || key.len() > 1024 || key.trim().len() < 32 {
        bail!("OAuth key requires at least 32 random characters and at most 1024 bytes");
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        let after = file.metadata()?;
        if (meta.dev(),meta.ino(),meta.ctime(),meta.ctime_nsec())
            != (after.dev(),after.ino(),after.ctime(),after.ctime_nsec()) {
            bail!("OAuth key changed while reading");
        }
    }
    Ok(digest(key.trim()))
}
async fn resource_metadata(State(s): State<Arc<OAuthState>>) -> Json<serde_json::Value> {
    Json(
        json!({"resource":s.resource(),"authorization_servers":[s.config.public_origin],"scopes_supported":[SCOPE],"bearer_methods_supported":["header"]}),
    )
}
async fn server_metadata(State(s): State<Arc<OAuthState>>) -> Json<serde_json::Value> {
    let o = &s.config.public_origin;
    let methods = if s.gemini_secret_hash.is_some() { vec!["none", "client_secret_post"] } else { vec!["none"] };
    Json(
        json!({"issuer":o,"authorization_endpoint":format!("{o}/oauth/authorize"),"token_endpoint":format!("{o}/oauth/token"),"response_types_supported":["code"],"grant_types_supported":["authorization_code","refresh_token"],"token_endpoint_auth_methods_supported":methods,"code_challenge_methods_supported":["S256"],"scopes_supported":[SCOPE],"authorization_response_iss_parameter_supported":true}),
    )
}
#[derive(Deserialize)]
struct AuthQuery {
    client_id: String,
    redirect_uri: String,
    response_type: String,
    code_challenge: String,
    code_challenge_method: String,
    state: String,
    resource: Option<String>,
    scope: Option<String>,
}
async fn authorize(State(s): State<Arc<OAuthState>>, Query(q): Query<AuthQuery>) -> Response {
    let Some(client) = s.client(&q.client_id) else { return error("invalid_request"); };
    let callback = s.callback(client);
    if q.redirect_uri != callback
        || q.response_type != "code"
        || q.code_challenge_method != "S256"
        || q.code_challenge.len() != 43
        || !q
            .code_challenge
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
        || q.state.is_empty()
        || q.state.len() > 2048
        || !s.valid_resource(client, q.resource.as_deref())
        || q.scope.as_deref().is_some_and(|v| v != SCOPE && !(client == Client::Gemini && v.is_empty()))
    {
        return error("invalid_request");
    }
    let id = random();
    // A separate one-time CSRF proof avoids relying on browser cookie policy
    // during cross-site OAuth redirects. Only this same-origin form receives it.
    let form_proof = random();
    let mut store = s.store.lock().unwrap();
    store.prune();
    if store.pending.len() >= 1024 {
        return error("temporarily_unavailable");
    }
    store.pending.insert(
        id.clone(),
        Grant {
            client,
            redirect: q.redirect_uri,
            form_proof: form_proof.clone(),
            challenge: q.code_challenge,
            state: q.state,
            resource: s.resource(),
            expires: Instant::now() + PENDING_AUTHORIZATION_TTL,
        },
    );
    let client_name = if client == Client::Gemini { "Gemini" } else { "ChatGPT" };
    let mut r=Html(format!("<!doctype html><html lang=\"en\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Connect Remote Control</title><main><h1>Connect Remote Control</h1><p>Authorize {client_name} to use this computer's Remote Control tools, including files, commands, browser and connected services.</p><form method=\"post\" action=\"/oauth/approve\"><input type=\"hidden\" name=\"transaction\" value=\"{id}\"><input type=\"hidden\" name=\"form_proof\" value=\"{form_proof}\"><label for=\"key\">Owner key</label><input id=\"key\" name=\"owner_key\" type=\"password\" autocomplete=\"current-password\" required><button type=\"submit\">Authorize Remote Control</button></form><p>Close this page to cancel.</p></main></html>")).into_response();
    r.headers_mut().insert(
        header::SET_COOKIE,
        HeaderValue::from_str(&format!(
            "__Host-rc-login={id}; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=1800"
        ))
        .unwrap(),
    );
    r.headers_mut()
        .insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    r.headers_mut().insert(
        header::CONTENT_SECURITY_POLICY,
        // Chromium also checks the form's 303 redirect target against form-action.
        HeaderValue::from_str(&format!(
            "default-src 'none'; form-action 'self' {callback}; frame-ancestors 'none'; base-uri 'none'"
        ))
        .unwrap(),
    );
    r.headers_mut().insert(
        header::REFERRER_POLICY,
        // A no-referrer policy makes browser form POSTs send Origin:null.
        // strict-origin preserves our same-origin CSRF check without exposing query values.
        HeaderValue::from_static("strict-origin"),
    );
    r
}
#[derive(Deserialize)]
struct Approval {
    transaction: String,
    form_proof: String,
    owner_key: String,
}
async fn approve(
    State(s): State<Arc<OAuthState>>,
    headers: HeaderMap,
    Form(p): Form<Approval>,
) -> Response {
    let origin = headers.get(header::ORIGIN).and_then(|v| v.to_str().ok());
    if origin != Some(s.config.public_origin.as_str()) {
        let reason = match origin {
            None => "origin_missing_or_invalid",
            Some("null") => "origin_null",
            Some(_) => "origin_mismatch",
        };
        tracing::warn!(target: "remote_control::oauth", reason, "OAuth approval rejected");
        return error("invalid_request");
    }
    let mut store = s.store.lock().unwrap();
    // Check the transaction *before* pruning. Otherwise, an expired or
    // already-consumed form is incorrectly diagnosed as a CSRF proof mismatch.
    let Some(grant) = store.pending.get(&p.transaction) else {
        tracing::warn!(target: "remote_control::oauth", reason = "transaction_missing_or_consumed", "OAuth approval rejected");
        return (StatusCode::BAD_REQUEST, "Authorization request is no longer active. Return to Gemini and connect again.").into_response();
    };
    if grant.expires <= Instant::now() {
        store.pending.remove(&p.transaction);
        tracing::warn!(target: "remote_control::oauth", reason = "transaction_expired", "OAuth approval rejected");
        return (StatusCode::BAD_REQUEST, "Authorization request expired. Return to Gemini and connect again.").into_response();
    }
    // Do not consume a pending grant until the independently generated form
    // proof is validated. This check is not affected by disabled cookies.
    if !equal(grant.form_proof.as_bytes(), p.form_proof.as_bytes()) {
        tracing::warn!(target: "remote_control::oauth", reason = "form_proof_mismatch", "OAuth approval rejected");
        return error("invalid_request");
    }
    let mut grant = store.pending.remove(&p.transaction).expect("pending grant validated while store locked");
    store.prune();
    if !equal(&digest(&p.owner_key), &s.owner_hash) {
        tracing::warn!(target: "remote_control::oauth", reason = "owner_key_rejected", "OAuth approval rejected");
        return (
            StatusCode::UNAUTHORIZED,
            "Owner key rejected. Return to the client and connect again.",
        )
            .into_response();
    }
    grant.expires = Instant::now() + Duration::from_secs(60);
    let code = random();
    let mut callback = url::Url::parse(&grant.redirect).unwrap();
    callback
        .query_pairs_mut()
        .append_pair("code", &code)
        .append_pair("state", &grant.state)
        .append_pair("iss", &s.config.public_origin);
    let client = grant.client;
    store.codes.insert(code, grant);
    tracing::info!(target: "remote_control::oauth", ?client, "OAuth owner approval accepted");
    // Chromium applies the original form-action CSP to the *entire HTTP
    // redirect chain*. Google's callback redirects again to Gemini, so a
    // direct 303 from this POST can be blocked even though the first callback
    // is explicitly allowlisted. A 200 with a meta refresh starts a separate
    // top-level navigation, outside the form submission's redirect chain.
    // This is only required for Gemini; preserve ChatGPT's existing 303.
    let mut r = if client == Client::Gemini {
        let target = callback.as_str().replace('&', "&amp;").replace('"', "&quot;");
        let mut response = Html(format!(
            "<!doctype html><html lang=\"en\"><meta charset=\"utf-8\"><meta name=\"referrer\" content=\"no-referrer\"><meta http-equiv=\"refresh\" content=\"0;url={target}\"><title>Connecting Gemini</title><p>Authorization approved. <a href=\"{target}\">Continue to Gemini</a>.</p></html>"
        )).into_response();
        response.headers_mut().insert(
            header::CONTENT_SECURITY_POLICY,
            HeaderValue::from_static("default-src 'none'; base-uri 'none'; frame-ancestors 'none'"),
        );
        response.headers_mut().insert(
            header::REFERRER_POLICY,
            HeaderValue::from_static("no-referrer"),
        );
        response
    } else {
        Redirect::to(callback.as_str()).into_response()
    };
    r.headers_mut().insert(
        header::SET_COOKIE,
        HeaderValue::from_static(
            "__Host-rc-login=; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=0",
        ),
    );
    r.headers_mut()
        .insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    r
}
#[derive(Deserialize)]
struct Exchange {
    grant_type: String,
    client_id: String,
    resource: Option<String>,
    client_secret: Option<String>,
    code: Option<String>,
    redirect_uri: Option<String>,
    code_verifier: Option<String>,
    refresh_token: Option<String>,
}
async fn token(State(s): State<Arc<OAuthState>>, Form(p): Form<Exchange>) -> Response {
    let Some(client) = s.client(&p.client_id) else { return error("invalid_client"); };
    let secret_ok = match client {
        Client::Chatgpt => p.client_secret.is_none(),
        Client::Gemini => p.client_secret.as_ref().is_some_and(|secret| equal(&digest(secret), &s.gemini_secret_hash.unwrap())),
    };
    if !secret_ok { return error("invalid_client"); }
    if !s.valid_resource(client, p.resource.as_deref()) { return error("invalid_grant"); }
    let mut store = s.store.lock().unwrap();
    if store.failed {
        return error("temporarily_unavailable");
    }
    store.prune();
    let mut consumed_refresh = None;
    let mut existing_refresh = None;
    match p.grant_type.as_str() {
        "authorization_code" => {
            let Some(code) = p.code else {
                return error("invalid_grant");
            };
            if !store.codes.get(&code).is_some_and(|grant| grant.client == client) {
                return error("invalid_grant");
            }
            let Some(grant) = store.codes.remove(&code) else {
                return error("invalid_grant");
            };
            let verifier = p.code_verifier.unwrap_or_default();
            if !(43..=128).contains(&verifier.len())
                || !verifier
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"-._~".contains(&b))
                || p.redirect_uri.as_deref() != Some(grant.redirect.as_str())
                || s.resource() != grant.resource
                || !equal(
                    URL_SAFE_NO_PAD.encode(digest(&verifier)).as_bytes(),
                    grant.challenge.as_bytes(),
                )
            {
                return error("invalid_grant");
            }
        }
        "refresh_token" => {
            let hash = p.refresh_token.as_ref().map(|v| URL_SAFE_NO_PAD.encode(digest(v)));
            if !hash
                .as_ref()
                .is_some_and(|hash| store.refresh.get(hash).is_some_and(|token| token.client == client))
            {
                return error("invalid_grant");
            }
            consumed_refresh = hash;
            // Google persistent linking requires the same refresh token.
            if client == Client::Gemini { existing_refresh = p.refresh_token.as_deref(); }
        }
        _ => return error("unsupported_grant_type"),
    }
    s.issue(&mut store, client, consumed_refresh, existing_refresh)
}
pub async fn authenticate(
    State(s): State<Arc<OAuthState>>,
    mut req: Request,
    next: Next,
) -> Response {
    if req.uri().path() == "/health" {
        return next.run(req).await;
    }
    let valid = {
        let store = s.store.lock().unwrap();
        !store.failed
            && req
                .headers()
                .get(header::AUTHORIZATION)
                .and_then(|v| v.to_str().ok())
                .and_then(|v| v.strip_prefix("Bearer "))
                .is_some_and(|v| {
                    store
                        .access
                        .get(&URL_SAFE_NO_PAD.encode(digest(v)))
                        .is_some_and(|token| token.expires > persistence::now() && (token.client == Client::Chatgpt || s.gemini_secret_hash.is_some()))
                })
    };
    if !valid {
        let mut r = (StatusCode::UNAUTHORIZED, "OAuth authorization required").into_response();
        r.headers_mut().insert(header::WWW_AUTHENTICATE,HeaderValue::from_str(&format!("Bearer resource_metadata=\"{}/.well-known/oauth-protected-resource/mcp\", scope=\"remote-control\"",s.config.public_origin)).unwrap());
        return r;
    }
    req.headers_mut().insert(
        header::AUTHORIZATION,
        HeaderValue::from_str(&format!("Bearer {}", s.origin_key)).unwrap(),
    );
    next.run(req).await
}
