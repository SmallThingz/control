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
    review_id: String,
    compare_code: String,
    local_approved: bool,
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
    fn valid_access(&self,bearer:&str,gemini_enabled:bool)->bool{
        !self.failed && self.access.get(&URL_SAFE_NO_PAD.encode(digest(bearer)))
            .is_some_and(|token|token.expires>persistence::now()&&(token.client==Client::Chatgpt||gemini_enabled))
    }
    fn prune(&mut self) {
        let now = Instant::now();
        self.pending.retain(|_, v| v.expires > now);
        self.codes.retain(|_, v| v.expires > now);
        self.access.retain(|_, v| v.expires > persistence::now());
        self.refresh.retain(|_, v| v.expires > persistence::now());
    }
}

#[cfg(target_os = "linux")]
#[derive(serde::Serialize)]
pub(crate) struct OwnerReview {
    id: String,
    code: String,
    client: &'static str,
    origin: String,
    remaining_seconds: u64,
    approved: bool,
}
#[cfg(target_os = "linux")]
impl Store {
    fn owner_reviews(&mut self, origin: &str) -> Vec<OwnerReview> {
        self.prune();
        let now=Instant::now();
        let mut rows=self.pending.values().map(|grant|OwnerReview{
            id:grant.review_id.clone(), code:grant.compare_code.clone(),
            client:if grant.client==Client::Gemini{"Gemini"}else{"ChatGPT"},
            origin:origin.into(),remaining_seconds:grant.expires.saturating_duration_since(now).as_secs(),
            approved:grant.local_approved,
        }).collect::<Vec<_>>();
        rows.sort_by(|a,b|a.id.cmp(&b.id));
        rows
    }
    fn owner_decide(&mut self,id:&str,code:&str,approve:bool)->bool {
        self.prune();
        let selected=self.pending.iter().filter(|(_,g)|equal(g.review_id.as_bytes(),id.as_bytes())
            && equal(g.compare_code.as_bytes(),code.as_bytes())).map(|(key,_)|key.clone()).collect::<Vec<_>>();
        if selected.len()!=1{return false}
        let key=&selected[0];
        if approve {
            let grant=self.pending.get_mut(key).expect("selected under store lock");
            if grant.local_approved{return false}
            grant.local_approved=true;
        } else {self.pending.remove(key);}
        true
    }
}

#[cfg(target_os="linux")]
#[derive(serde::Serialize)]
pub(crate) struct ClientReview {
    client: &'static str,
    receipt: String,
    access_count: usize,
    refresh_count: usize,
    pending_count: usize,
    code_count: usize,
}
#[cfg(target_os="linux")]
impl Store {
    fn client_review(&self, client:Client, epoch:&str)->Option<ClientReview> {
        let name=if client==Client::Gemini{"Gemini"}else{"ChatGPT"};
        let mut digest=Sha256::new();
        digest.update(epoch.as_bytes());
        digest.update(name.as_bytes());
        let mut access=self.access.iter().filter(|(_,v)|v.client==client).collect::<Vec<_>>();
        let mut refresh=self.refresh.iter().filter(|(_,v)|v.client==client).collect::<Vec<_>>();
        let mut pending=self.pending.iter().filter(|(_,v)|v.client==client).collect::<Vec<_>>();
        let mut codes=self.codes.iter().filter(|(_,v)|v.client==client).collect::<Vec<_>>();
        if access.is_empty()&&refresh.is_empty()&&pending.is_empty()&&codes.is_empty(){return None}
        access.sort_by(|a,b|a.0.cmp(b.0));refresh.sort_by(|a,b|a.0.cmp(b.0));
        pending.sort_by(|a,b|a.0.cmp(b.0));codes.sort_by(|a,b|a.0.cmp(b.0));
        // Never return any token hash or browser transaction. The opaque
        // receipt is bound to the service generation and exact client sets.
        for (name,entries) in [(b'a',&access),(b'r',&refresh)]{
            for (id,v) in entries{
                digest.update([name]);digest.update((id.len() as u64).to_le_bytes());
                digest.update(id.as_bytes());digest.update(v.expires.to_le_bytes());
            }
        }
        for (name,entries) in [(b'p',&pending),(b'c',&codes)]{
            for (id,v) in entries{
                digest.update([name]);digest.update((id.len() as u64).to_le_bytes());
                digest.update(id.as_bytes());digest.update([u8::from(v.local_approved)]);
            }
        }
        Some(ClientReview{client:name,receipt:URL_SAFE_NO_PAD.encode(digest.finalize()),
            access_count:access.len(),refresh_count:refresh.len(),pending_count:pending.len(),code_count:codes.len()})
    }
}
pub struct OAuthState {
    config: OAuthConfig,
    owner_hash: [u8; 32],
    gemini_secret_hash: Option<[u8; 32]>,
    origin_key: String,
    store: Mutex<Store>,
    durable: DurableStore,
    #[cfg(target_os="linux")]
    review_epoch: String,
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
            #[cfg(target_os="linux")]
            review_epoch:random(),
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
    #[cfg(target_os = "linux")]
    pub(crate) fn owner_origin(&self)->&str { &self.config.public_origin }
    #[cfg(target_os = "linux")]
    pub(crate) fn owner_reviews(&self) -> Vec<OwnerReview> {
        self.store.lock().unwrap().owner_reviews(&self.config.public_origin)
    }
    #[cfg(target_os = "linux")]
    pub(crate) fn owner_decide(&self,id:&str,code:&str,approve:bool)->bool {
        let mut store=self.store.lock().unwrap();
        !store.failed && store.owner_decide(id,code,approve)
    }
    #[cfg(target_os="linux")]
    pub(crate) fn owner_clients(&self)->Vec<ClientReview>{
        let mut store=self.store.lock().unwrap();
        store.prune();
        [Client::Chatgpt,Client::Gemini].into_iter().filter_map(|client|store.client_review(client,&self.review_epoch)).collect()
    }
    #[cfg(target_os="linux")]
    pub(crate) fn owner_revoke(&self,name:&str,receipt:&str)->bool{
        let client=match name{"ChatGPT"=>Client::Chatgpt,"Gemini"=>Client::Gemini,_=>return false};
        let mut store=self.store.lock().unwrap();
        if store.failed{return false}
        store.prune();
        let Some(review)=store.client_review(client,&self.review_epoch)else{return false};
        if !equal(review.receipt.as_bytes(),receipt.as_bytes()){return false}
        let mut access=store.access.clone();let mut refresh=store.refresh.clone();
        access.retain(|_,token|token.client!=client);
        refresh.retain(|_,token|token.client!=client);
        if access.len()!=store.access.len()||refresh.len()!=store.refresh.len(){
            // Same actual persistence transaction as token issuance. Keep
            // prior maps until the exact durable replacement succeeds.
            if self.durable.save(&access,&refresh).is_err(){
                store.failed=true;
                tracing::error!("OAuth client revocation persistence failed; OAuth disabled until restart");
                return false;
            }
        }
        store.access=access;store.refresh=refresh;
        store.pending.retain(|_,grant|grant.client!=client);
        store.codes.retain(|_,grant|grant.client!=client);
        // authenticate() rechecks this in-memory access table on every later
        // request. Already admitted in-flight tool operations are not cancelled.
        true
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
    let review_id = random();
    // A separately generated short comparison value is display-only. It is
    // never accepted as a browser CSRF proof or bearer credential.
    let compare_code = random()[..8].to_owned();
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
            review_id,
            compare_code: compare_code.clone(),
            local_approved: false,
        },
    );
    drop(store);
    approval_page(&s, client, &id, &form_proof, &compare_code, false)
}
fn approval_page(s:&OAuthState, client:Client, id:&str, form_proof:&str, compare_code:&str, waiting:bool)->Response {
    let callback=s.callback(client);
    let client_name = if client == Client::Gemini { "Gemini" } else { "ChatGPT" };
    let notice=if waiting{"<p>Still waiting for your approval in Control.</p>"}else{""};
    let native_prompt=if cfg!(target_os="linux"){
        format!("<p>Open Control, compare the review code <strong>{compare_code}</strong> and approve this request, then return here.</p>")
    }else{String::new()};
    // Every interpolated field below is either a fixed value or a generated
    // base64url identifier. The browser still owns the original form proof.
    let mut r=Html(format!("<!doctype html><html lang=\"en\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Connect Remote Control</title><main><h1>Connect Remote Control</h1><p>Authorize {client_name} to use this computer's Remote Control tools, including files, commands, browser and connected services.</p>{native_prompt}{notice}<form method=\"post\" action=\"/oauth/approve\"><input type=\"hidden\" name=\"transaction\" value=\"{id}\"><input type=\"hidden\" name=\"form_proof\" value=\"{form_proof}\"><label for=\"key\">Owner key (manual alternative)</label><input id=\"key\" name=\"owner_key\" type=\"password\" autocomplete=\"current-password\"><button type=\"submit\">Continue</button></form><p>Close this page to cancel.</p></main></html>")).into_response();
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
    #[serde(default)]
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
    // Local approval never bypasses exact origin, transaction lifetime or
    // the browser's independently generated form proof. A premature Continue
    // leaves the same exact pending request alive for the user to review.
    if cfg!(target_os="linux") && !grant.local_approved && p.owner_key.is_empty() {
        return approval_page(&s,grant.client,&p.transaction,&grant.form_proof,&grant.compare_code,true);
    }
    let mut grant = store.pending.remove(&p.transaction).expect("pending grant validated while store locked");
    store.prune();
    if !grant.local_approved && !equal(&digest(&p.owner_key), &s.owner_hash) {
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
        req.headers().get(header::AUTHORIZATION).and_then(|v|v.to_str().ok())
            .and_then(|v|v.strip_prefix("Bearer "))
            .is_some_and(|v|store.valid_access(v,s.gemini_secret_hash.is_some()))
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

#[cfg(all(test,target_os="linux"))]
mod owner_review_tests {
    use super::*;
    fn grant(id:&str,code:&str,expires:Instant)->Grant {
        Grant{client:Client::Chatgpt,redirect:CALLBACK.into(),form_proof:"synthetic-form".into(),
            challenge:"synthetic-pkce".into(),state:"synthetic-state".into(),resource:"synthetic-resource".into(),
            expires,review_id:id.into(),compare_code:code.into(),local_approved:false}
    }
    #[test]
    fn local_review_never_mints_a_code_and_is_exact_single_use() {
        let mut store=Store::default();
        let expires=Instant::now()+Duration::from_secs(60);
        store.pending.insert("actual-browser-a".into(),grant("local-a","compare-a",expires));
        store.pending.insert("actual-browser-b".into(),grant("local-b","compare-b",expires));
        store.pending.insert("expired".into(),grant("expired","compare-c",Instant::now()));
        let rows=store.owner_reviews("https://control.example.com");
        assert_eq!(rows.len(),2);
        let text=serde_json::to_string(&rows).unwrap();
        for raw in ["actual-browser","synthetic-form","synthetic-pkce","synthetic-state"] {assert!(!text.contains(raw));}
        assert!(!store.owner_decide("local-a","compare-b",true));
        assert!(store.owner_decide("local-a","compare-a",true));
        assert!(!store.owner_decide("local-a","compare-a",true));
        assert!(!store.pending["actual-browser-b"].local_approved);
        assert!(store.codes.is_empty());
        assert!(store.owner_decide("local-a","compare-a",false));
        assert!(!store.owner_decide("local-a","compare-a",true));
        assert!(!store.owner_decide("expired","compare-c",true));
        assert!(store.codes.is_empty());
    }
    #[tokio::test]
    async fn desktop_review_still_requires_original_origin_and_form_proof() {
        use std::os::unix::fs::PermissionsExt;
        let tmp=tempfile::tempdir().unwrap();
        let owner=tmp.path().join("owner.key");
        std::fs::write(&owner,"1".repeat(64)).unwrap();
        std::fs::set_permissions(&owner,std::fs::Permissions::from_mode(0o600)).unwrap();
        let origin="https://control.example.com";
        let state=OAuthState::new(OAuthConfig{public_origin:origin.into(),owner_key_file:owner,
            token_state_file:Some(tmp.path().join("tokens.json")),gemini_client:None},"synthetic-origin-key".into()).unwrap();
        let response=authorize(State(state.clone()),Query(AuthQuery{client_id:CLIENT.into(),redirect_uri:CALLBACK.into(),
            response_type:"code".into(),code_challenge:"a".repeat(43),code_challenge_method:"S256".into(),
            state:"synthetic-state".into(),resource:Some(format!("{origin}/mcp")),scope:Some(SCOPE.into())})).await;
        assert_eq!(response.status(),StatusCode::OK);
        let (transaction, proof, review, code)={
            let store=state.store.lock().unwrap();
            let (transaction,grant)=store.pending.iter().next().unwrap();
            (transaction.clone(),grant.form_proof.clone(),grant.review_id.clone(),grant.compare_code.clone())
        };
        let header=|value:&str|{let mut h=HeaderMap::new();h.insert(header::ORIGIN,HeaderValue::from_str(value).unwrap());h};
        let form=|value:&str|Form(Approval{transaction:transaction.clone(),form_proof:value.into(),owner_key:String::new()});
        let waiting=approve(State(state.clone()),header(origin),form(&proof)).await;
        assert_eq!(waiting.status(),StatusCode::OK);
        assert!(state.store.lock().unwrap().codes.is_empty());
        assert!(state.owner_decide(&review,&code,true));
        assert!(state.store.lock().unwrap().codes.is_empty());
        let wrong_origin=approve(State(state.clone()),header("https://wrong.example"),form(&proof)).await;
        assert_eq!(wrong_origin.status(),StatusCode::BAD_REQUEST);
        let wrong_proof=approve(State(state.clone()),header(origin),form("wrong")).await;
        assert_eq!(wrong_proof.status(),StatusCode::BAD_REQUEST);
        assert!(state.store.lock().unwrap().pending.contains_key(&transaction));
        let accepted=approve(State(state.clone()),header(origin),form(&proof)).await;
        assert_eq!(accepted.status(),StatusCode::SEE_OTHER);
        assert!(!state.store.lock().unwrap().pending.contains_key(&transaction));
        assert_eq!(state.store.lock().unwrap().codes.len(),1);
        let replay=approve(State(state.clone()),header(origin),form(&proof)).await;
        assert_eq!(replay.status(),StatusCode::BAD_REQUEST);
        assert_eq!(state.store.lock().unwrap().codes.len(),1);
    }

    #[tokio::test]
    async fn durable_client_revoke_rejects_old_receipt_and_leaves_other_client_valid() {
        use std::os::unix::fs::PermissionsExt;
        let tmp=tempfile::tempdir().unwrap();
        let owner=tmp.path().join("owner.key");
        let gemini=tmp.path().join("gemini.key");
        for (file,text) in [(&owner,"1".repeat(64)),(&gemini,"2".repeat(64))] {
            std::fs::write(file,text).unwrap();
            std::fs::set_permissions(file,std::fs::Permissions::from_mode(0o600)).unwrap();
        }
        let config=OAuthConfig{public_origin:"https://control.example.com".into(),owner_key_file:owner,
            token_state_file:Some(tmp.path().join("tokens.json")),
            gemini_client:Some(GeminiClientConfig{redirect_uri:"https://oauth-redirect.googleusercontent.com/r/synthetic".into(),secret_file:gemini})};
        let state=OAuthState::new(config.clone(),"synthetic-origin-key".into()).unwrap();
        async fn issued(state:&OAuthState,client:Client)->serde_json::Value{
            let response={let mut store=state.store.lock().unwrap();state.issue(&mut store,client,None,None)};
            assert_eq!(response.status(),StatusCode::OK);
            serde_json::from_slice(&axum::body::to_bytes(response.into_body(),65536).await.unwrap()).unwrap()
        }
        let first=issued(&state,Client::Chatgpt).await;
        let gemini=issued(&state,Client::Gemini).await;
        let receipt=state.owner_clients().into_iter().find(|row|row.client=="ChatGPT").unwrap().receipt;
        let another=issued(&state,Client::Chatgpt).await;
        assert!(!state.owner_revoke("ChatGPT",&receipt));
        let fresh=state.owner_clients().into_iter().find(|row|row.client=="ChatGPT").unwrap().receipt;
        assert!(state.owner_revoke("ChatGPT",&fresh));
        assert!(!state.owner_revoke("ChatGPT",&fresh));
        let verify=|state:&OAuthState|{
            let store=state.store.lock().unwrap();
            assert!(!store.valid_access(first["access_token"].as_str().unwrap(),true));
            assert!(!store.valid_access(another["access_token"].as_str().unwrap(),true));
            assert!(store.valid_access(gemini["access_token"].as_str().unwrap(),true));
            assert!(store.refresh.values().all(|token|token.client==Client::Gemini));
        };
        verify(&state);
        drop(state);
        let reopened=OAuthState::new(config,"other-synthetic-origin".into()).unwrap();
        verify(&reopened);
    }

    #[tokio::test]
    async fn gemini_desktop_review_preserves_registered_callback_and_form_proof() {
        use std::os::unix::fs::PermissionsExt;
        let tmp=tempfile::tempdir().unwrap();
        let owner=tmp.path().join("owner.key");
        let gemini=tmp.path().join("gemini.key");
        for (file,text) in [(&owner,"1".repeat(64)),(&gemini,"2".repeat(64))] {
            std::fs::write(file,text).unwrap();
            std::fs::set_permissions(file,std::fs::Permissions::from_mode(0o600)).unwrap();
        }
        let origin="https://control.example.com";
        let callback="https://oauth-redirect.googleusercontent.com/r/synthetic";
        let state=OAuthState::new(OAuthConfig{public_origin:origin.into(),owner_key_file:owner,
            token_state_file:Some(tmp.path().join("tokens.json")),gemini_client:Some(GeminiClientConfig{
                redirect_uri:callback.into(),secret_file:gemini
            })},"synthetic-origin-key".into()).unwrap();
        let request=|redirect:&str|Query(AuthQuery{client_id:GEMINI_CLIENT.into(),redirect_uri:redirect.into(),
            response_type:"code".into(),code_challenge:"a".repeat(43),code_challenge_method:"S256".into(),
            state:"synthetic-state".into(),resource:None,scope:None});
        assert_eq!(authorize(State(state.clone()),request("https://wrong.example")).await.status(),StatusCode::BAD_REQUEST);
        assert_eq!(authorize(State(state.clone()),request(callback)).await.status(),StatusCode::OK);
        let (tx,proof,review,code)={
            let store=state.store.lock().unwrap();
            let (tx,grant)=store.pending.iter().next().unwrap();
            (tx.clone(),grant.form_proof.clone(),grant.review_id.clone(),grant.compare_code.clone())
        };
        assert!(state.owner_decide(&review,&code,true));
        let mut headers=HeaderMap::new();headers.insert(header::ORIGIN,HeaderValue::from_static(origin));
        let response=approve(State(state.clone()),headers.clone(),Form(Approval{
            transaction:tx.clone(),form_proof:"wrong".into(),owner_key:String::new()})).await;
        assert_eq!(response.status(),StatusCode::BAD_REQUEST);
        let response=approve(State(state.clone()),headers,Form(Approval{
            transaction:tx,form_proof:proof,owner_key:String::new()})).await;
        // Existing Gemini callback meta-refresh remains the exact allowed destination.
        assert_eq!(response.status(),StatusCode::OK);
        let body=axum::body::to_bytes(response.into_body(),65536).await.unwrap();
        assert!(std::str::from_utf8(&body).unwrap().contains(callback));
        assert_eq!(state.store.lock().unwrap().codes.len(),1);
    }

}
