//! Owner-only OAuth authorization-code flow with PKCE and opaque, scoped tokens.
//! Login keys and durable token hashes stay in private local files.
use anyhow::bail;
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

#[path = "oauth_client.rs"]
pub(super) mod client;
use client::ClientResolver;

#[path = "oauth_store.rs"]
mod persistence;
use persistence::{DurableStore, Token};

#[path = "oauth_attended.rs"]
mod attended;
pub(crate) use attended::ConsentRequest;

pub(crate) fn validate_pending_owner(path: &std::path::Path) -> anyhow::Result<()> {
    let key = persistence::owner_key(path)?;
    if key.trim().len() < 32 { bail!("OAuth owner key requires at least 32 random characters"); }
    Ok(())
}

const CLIENT: &str = "remote-control";
const CALLBACK: &str = "https://chatgpt.com/connector_platform_oauth_redirect";
const SCOPE: &str = "remote-control";
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct OAuthConfig {
    pub public_origin: String,
    pub owner_key_file: PathBuf,
    #[serde(default)]
    pub token_state_file: Option<PathBuf>,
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
            || u.origin().ascii_serialization() != self.public_origin
        {
            bail!(
                "oauth.publicOrigin must be an HTTPS origin without trailing slash, credentials, path, query or fragment"
            );
        }
        Ok(())
    }
}
#[derive(Clone)]
struct Grant {
    consent: Option<attended::Consent>,
    client_id: String,
    redirect: String,
    challenge: String,
    state: String,
    resource: String,
    expires: Instant,
}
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
    manual_client_id: String,
    owner_hash: [u8; 32],
    origin_key: String,
    store: Mutex<Store>,
    durable: DurableStore,
    clients: ClientResolver,
    authority: Option<Arc<crate::pending_oauth::Authority>>,
    #[cfg(test)]
    approval_rejections: Mutex<Vec<ApprovalRejection>>,
    #[cfg(test)]
    origin_null_contexts: Mutex<Vec<OriginNullContext>>,
}
pub(crate) fn generation_client_id(generation: &str) -> String {
    let mut hash = Sha256::new();
    hash.update(b"control:oauth:public-client:v1\n");
    hash.update(generation.as_bytes());
    format!("control-{:x}", hash.finalize())
}

fn digest(s: &str) -> [u8; 32] {
    Sha256::digest(s.as_bytes()).into()
}
fn equal(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).fold(0u8, |diff, (x, y)| diff | (x ^ y)) == 0
}
fn random() -> String {
    let mut b = [0u8; 32];
    getrandom::fill(&mut b).expect("OS random source");
    URL_SAFE_NO_PAD.encode(b)
}
fn error(code: &'static str) -> Response {
    (StatusCode::BAD_REQUEST, Json(json!({"error":code}))).into_response()
}
fn cookie(headers: &HeaderMap) -> Option<&str> {
    headers
        .get(header::COOKIE)?
        .to_str()
        .ok()?
        .split(';')
        .find_map(|s| s.trim().strip_prefix("__Host-rc-login="))
}
impl OAuthState {
    pub fn new(config: OAuthConfig, origin_key: String) -> anyhow::Result<Arc<Self>> {
        Self::new_with_resolver(config, origin_key, ClientResolver::new()?, None)
    }
    #[cfg(test)]
    pub(crate) fn new_fixture(
        config: OAuthConfig,
        origin_key: String,
    ) -> anyhow::Result<Arc<Self>> {
        Self::new_with_resolver(config, origin_key, ClientResolver::fixture(), None)
    }
    fn new_with_resolver(
        config: OAuthConfig,
        origin_key: String,
        clients: ClientResolver,
        authority: Option<Arc<crate::pending_oauth::Authority>>,
    ) -> anyhow::Result<Arc<Self>> {
        config.validate()?;
        let key = persistence::owner_key(&config.owner_key_file)?;
        if key.trim().len() < 32 {
            bail!("OAuth owner key requires at least 32 random characters");
        }
        let owner_hash = digest(key.trim());
        let state_path = config
            .token_state_file
            .clone()
            .unwrap_or_else(|| config.owner_key_file.with_file_name("oauth-tokens.json"));
        let manual_client_id = authority.as_ref().map_or_else(
            || CLIENT.to_owned(),
            |authority| generation_client_id(&authority.token_generation),
        );
        let (durable, access, refresh) = DurableStore::open(
            state_path,
            config.public_origin.clone(),
            URL_SAFE_NO_PAD.encode(owner_hash),
            &manual_client_id,
        )?;
        Ok(Arc::new(Self {
            config,
            owner_hash,
            origin_key,
            store: Mutex::new(Store {
                access,
                refresh,
                ..Store::default()
            }),
            durable,
            clients,
            authority,
            manual_client_id,
            #[cfg(test)]
            approval_rejections: Mutex::new(Vec::new()),
            #[cfg(test)]
            origin_null_contexts: Mutex::new(Vec::new()),
        }))
    }
    fn resource(&self) -> String {
        format!("{}/mcp", self.config.public_origin)
    }
    fn issue(
        &self,
        store: &mut Store,
        consumed_refresh: Option<String>,
        client_id: &str,
    ) -> Response {
        store.prune();
        let mut access_tokens = store.access.clone();
        let mut refresh_tokens = store.refresh.clone();
        let previous_family = match consumed_refresh {
            Some(hash) => match refresh_tokens.remove(&hash) {
                Some(token) => token.family,
                None => return error("invalid_grant"),
            },
            None => None,
        };
        if access_tokens.len() >= 1024 || refresh_tokens.len() >= 1024 {
            return error("temporarily_unavailable");
        }
        let access = random();
        let refresh = random();
        let access_hash = digest(&access);
        // A fresh access token supplies a unique family on code exchange or the first
        // refresh of an unlinked snapshot row. Only a validated refresh can carry it forward.
        let family = Some(previous_family.unwrap_or(access_hash));
        access_tokens.insert(
            URL_SAFE_NO_PAD.encode(access_hash),
            Token {
                expires: persistence::now() + 3600,
                client_id: client_id.into(),
                family,
            },
        );
        refresh_tokens.insert(
            URL_SAFE_NO_PAD.encode(digest(&refresh)),
            Token {
                expires: persistence::now() + 30 * 86400,
                client_id: client_id.into(),
                family,
            },
        );
        if self.durable.save(&access_tokens, &refresh_tokens).is_err() {
            // A failed directory sync could follow a successful rename. Refuse all
            // further access until restart reloads the authoritative disk state.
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
async fn resource_metadata(State(s): State<Arc<OAuthState>>) -> Json<serde_json::Value> {
    Json(
        json!({"resource":s.resource(),"authorization_servers":[s.config.public_origin],"scopes_supported":[SCOPE],"bearer_methods_supported":["header"]}),
    )
}
async fn server_metadata(State(s): State<Arc<OAuthState>>) -> Json<serde_json::Value> {
    let o = &s.config.public_origin;
    Json(
        json!({"issuer":o,"authorization_endpoint":format!("{o}/oauth/authorize"),"token_endpoint":format!("{o}/oauth/token"),"response_types_supported":["code"],"grant_types_supported":["authorization_code","refresh_token"],"token_endpoint_auth_methods_supported":["none"],"code_challenge_methods_supported":["S256"],"scopes_supported":[SCOPE],"authorization_response_iss_parameter_supported":true,"client_id_metadata_document_supported":true}),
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
    resource: String,
    scope: Option<String>,
}
// Call only after client, callback, state bounds and CIMD have been validated.
fn authorization_error(q: &AuthQuery, issuer: &str, code: &'static str) -> Response {
    let mut callback = url::Url::parse(&q.redirect_uri).unwrap();
    callback
        .query_pairs_mut()
        .append_pair("error", code)
        .append_pair("state", &q.state)
        .append_pair("iss", issuer);
    let mut response = Redirect::to(callback.as_str()).into_response();
    response
        .headers_mut()
        .insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    response
}
async fn authorize(State(s): State<Arc<OAuthState>>, Query(q): Query<AuthQuery>) -> Response {
    // Never redirect an untrusted client/callback or reflect unbounded state.
    // Missing/malformed required fields are still rejected locally by Query.
    if (q.client_id != s.manual_client_id && q.client_id != client::CHATGPT_CLIENT_ID)
        || q.redirect_uri != CALLBACK
        || q.state.is_empty()
        || q.state.len() > 2048
    {
        return error("invalid_request");
    }
    // Resolve before taking the token-store mutex; no outbound work under it.
    if q.client_id == client::CHATGPT_CLIENT_ID {
        let resolved = match s.clients.resolve(&q.client_id).await {
            Ok(client) => client,
            Err(_) => return error("invalid_request"),
        };
        if resolved.client_id != q.client_id || !resolved.redirect_uris.contains(&q.redirect_uri) {
            return error("invalid_request");
        }
    }
    // Only this point has an exact trusted callback, including CIMD validation.
    if q.response_type != "code" {
        return authorization_error(&q, &s.config.public_origin, "unsupported_response_type");
    }
    if q.scope.as_deref().is_some_and(|v| v != SCOPE) {
        return authorization_error(&q, &s.config.public_origin, "invalid_scope");
    }
    if q.code_challenge_method != "S256"
        || q.code_challenge.len() != 43
        || !q
            .code_challenge
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
        || q.resource != s.resource()
    {
        return authorization_error(&q, &s.config.public_origin, "invalid_request");
    }
    // The resolver above may have awaited; recheck the captured listener authority now.
    let _admission = match s.admit() { Ok(guard) => guard, Err(response) => return response };
    let consent = match s.authority.as_ref() {
        Some(authority) => match authority.session() {
            Some(session) => Some(attended::Consent::new(session)),
            None => return error("temporarily_unavailable"),
        },
        None => None,
    };
    let attended = consent.is_some();
    let id = random();
    let mut store = s.store.lock().unwrap();
    store.prune();
    if store.pending.len() >= 1024 {
        return authorization_error(&q, &s.config.public_origin, "temporarily_unavailable");
    }
    store.pending.insert(
        id.clone(),
        Grant {
            consent,
            client_id: q.client_id,
            redirect: q.redirect_uri,
            challenge: q.code_challenge,
            state: q.state,
            resource: q.resource,
            expires: Instant::now() + Duration::from_secs(300),
        },
    );
    let mut r = if attended {
        attended::page(&id, &s.config.public_origin)
    } else {
        Html(format!("<!doctype html><html lang=\"en\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Connect Remote Control</title><main><h1>Connect Remote Control</h1><p>Authorize ChatGPT to use this phone's Control tools. Existing phone access settings and approval requirements still apply.</p><form method=\"post\" action=\"/oauth/approve\"><input type=\"hidden\" name=\"transaction\" value=\"{id}\"><label for=\"key\">Owner key</label><input id=\"key\" name=\"owner_key\" type=\"password\" autocomplete=\"current-password\" required><button type=\"submit\">Authorize Remote Control</button></form><p>Close this page to cancel.</p></main></html>")).into_response()
    };
    r.headers_mut().insert(
        header::SET_COOKIE,
        HeaderValue::from_str(&format!(
            "__Host-rc-login={id}; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=300"
        ))
        .unwrap(),
    );
    if attended {
        return r;
    }
    r.headers_mut()
        .insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    r.headers_mut().insert(
        header::CONTENT_SECURITY_POLICY,
        // Chromium also checks the form's 303 redirect target against form-action.
        HeaderValue::from_str(&format!(
            "default-src 'none'; form-action 'self' {CALLBACK}; frame-ancestors 'none'; base-uri 'none'"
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
    #[serde(default)]
    owner_key: String,
}

#[derive(Clone, Copy)]
enum ApprovalRejection {
    ApprovalAdmissionClosed,
    CookieMismatch,
    OriginMissingOrInvalid,
    OriginNull,
    OriginMismatch,
    AttendedPendingMissingOrExpired,
    AttendedConsentMissing,
    AttendedSessionMismatch,
    TransactionMissingOrExpired,
    OwnerKeyRejected,
}

impl ApprovalRejection {
    #[cfg(any(target_os = "android", test))]
    fn message(self) -> &'static core::ffi::CStr {
        match self {
            Self::ApprovalAdmissionClosed => c"approval_admission_closed",
            Self::CookieMismatch => c"cookie_mismatch",
            Self::OriginMissingOrInvalid => c"origin_missing_or_invalid",
            Self::OriginNull => c"origin_null",
            Self::OriginMismatch => c"origin_mismatch",
            Self::AttendedPendingMissingOrExpired => c"attended_pending_missing_or_expired",
            Self::AttendedConsentMissing => c"attended_consent_missing",
            Self::AttendedSessionMismatch => c"attended_session_mismatch",
            Self::TransactionMissingOrExpired => c"transaction_missing_or_expired",
            Self::OwnerKeyRejected => c"owner_key_rejected",
        }
    }
}

#[cfg(target_os = "android")]
#[link(name = "log")]
unsafe extern "C" {
    fn __android_log_write(
        priority: core::ffi::c_int,
        tag: *const core::ffi::c_char,
        text: *const core::ffi::c_char,
    ) -> core::ffi::c_int;
}

#[cfg(target_os = "android")]
fn write_approval_warning(tag: &'static core::ffi::CStr, message: &'static core::ffi::CStr) {
    const ANDROID_LOG_WARN: core::ffi::c_int = 5;
    // Both pointers are NUL-terminated static strings. Delivery is best-effort.
    let _ = unsafe { __android_log_write(ANDROID_LOG_WARN, tag.as_ptr(), message.as_ptr()) };
}

#[cfg(any(target_os = "android", test))]
type OriginNullContext = [&'static core::ffi::CStr; 3];

impl OAuthState {
    fn record_approval_rejection(&self, rejection: ApprovalRejection) {
        #[cfg(target_os = "android")]
        write_approval_warning(c"ControlOAuthApprove", rejection.message());
        #[cfg(test)]
        if let Ok(mut rejections) = self.approval_rejections.lock() {
            rejections.push(rejection);
        }
        #[cfg(not(any(target_os = "android", test)))]
        let _ = rejection;
    }

    #[cfg(any(target_os = "android", test))]
    fn record_origin_null_context(&self, headers: &HeaderMap) {
        // Origin:null already matched the first HeaderMap value. This is app-observed
        // multiplicity; earlier HTTP hops may have normalized the request.
        let origin_count = if headers.get_all(header::ORIGIN).iter().nth(1).is_some() {
            c"origin_headers_multiple"
        } else {
            c"origin_headers_one"
        };
        let sites = headers.get_all("sec-fetch-site");
        let mut sites = sites.iter();
        let site = match (sites.next().map(HeaderValue::as_bytes), sites.next()) {
            (None, _) => c"fetch_site_absent",
            (Some(b"same-origin"), None) => c"fetch_site_same_origin",
            (Some(b"same-site"), None) => c"fetch_site_same_site",
            (Some(b"cross-site"), None) => c"fetch_site_cross_site",
            (Some(b"none"), None) => c"fetch_site_none",
            _ => c"fetch_site_other_or_repeated",
        };
        let expected = self.config.public_origin.as_bytes();
        let referers = headers.get_all(header::REFERER);
        let mut referers = referers.iter();
        let referer = match (referers.next().map(HeaderValue::as_bytes), referers.next()) {
            (None, _) => c"referer_absent",
            (Some(value), None) if value == expected || value.split_last() == Some((&b'/', expected)) => {
                c"referer_expected_origin"
            }
            _ => c"referer_other_or_repeated",
        };
        let context: OriginNullContext = [origin_count, site, referer];
        #[cfg(target_os = "android")]
        for message in context {
            write_approval_warning(c"ControlOAuthContext", message);
        }
        #[cfg(test)]
        if let Ok(mut contexts) = self.origin_null_contexts.lock() {
            contexts.push(context);
        }
    }

    #[cfg(test)]
    pub(crate) fn take_approval_rejections(&self) -> Vec<&'static core::ffi::CStr> {
        std::mem::take(&mut *self.approval_rejections.lock().unwrap())
            .into_iter().map(ApprovalRejection::message).collect()
    }

    #[cfg(test)]
    pub(crate) fn take_origin_null_contexts(&self) -> Vec<OriginNullContext> {
        std::mem::take(&mut *self.origin_null_contexts.lock().unwrap())
    }
}

async fn approve(
    State(s): State<Arc<OAuthState>>,
    headers: HeaderMap,
    Form(p): Form<Approval>,
) -> Response {
    let _admission = match s.admit() {
        Ok(guard) => guard,
        Err(response) => {
            s.record_approval_rejection(ApprovalRejection::ApprovalAdmissionClosed);
            return response;
        }
    };
    if cookie(&headers) != Some(p.transaction.as_str()) {
        tracing::warn!(target: "remote_control::oauth", reason = "cookie_mismatch", "OAuth approval rejected");
        s.record_approval_rejection(ApprovalRejection::CookieMismatch);
        if s.authority.is_some() { return attended::stale_page(&headers); }
        return error("invalid_request");
    }
    let origin = headers.get(header::ORIGIN).and_then(|v| v.to_str().ok());
    if origin != Some(s.config.public_origin.as_str()) {
        let (reason, rejection) = match origin {
            None => ("origin_missing_or_invalid", ApprovalRejection::OriginMissingOrInvalid),
            Some("null") => ("origin_null", ApprovalRejection::OriginNull),
            Some(_) => ("origin_mismatch", ApprovalRejection::OriginMismatch),
        };
        tracing::warn!(target: "remote_control::oauth", reason, "OAuth approval rejected");
        s.record_approval_rejection(rejection);
        #[cfg(any(target_os = "android", test))]
        if matches!(rejection, ApprovalRejection::OriginNull) && s.authority.is_some() {
            s.record_origin_null_context(&headers);
        }
        return error("invalid_request");
    }
    let browser_fetch = s.authority.is_some()
        && attended::wants_browser_result(&headers)
        && attended::supports_browser_fetch(&s.config.public_origin);
    let mut store = s.store.lock().unwrap();
    store.prune();
    if let Some(authority) = &s.authority {
        let Some(grant) = store.pending.get(&p.transaction) else {
            s.record_approval_rejection(ApprovalRejection::AttendedPendingMissingOrExpired);
            return attended::stale_page(&headers);
        };
        let Some(consent) = &grant.consent else {
            s.record_approval_rejection(ApprovalRejection::AttendedConsentMissing);
            return error("invalid_request");
        };
        if authority.session().as_deref() != Some(consent.session.as_str()) {
            store.pending.remove(&p.transaction);
            s.record_approval_rejection(ApprovalRejection::AttendedSessionMismatch);
            return error("access_denied");
        }
        if consent.decision.is_none() {
            return if browser_fetch {
                attended::browser_result(attended::BrowserApproval::Pending)
            } else {
                attended::page(&p.transaction, &s.config.public_origin)
            };
        }
    }
    let Some(mut grant) = store.pending.remove(&p.transaction) else {
        tracing::warn!(target: "remote_control::oauth", reason = "transaction_missing_or_expired", "OAuth approval rejected");
        s.record_approval_rejection(ApprovalRejection::TransactionMissingOrExpired);
        return error("invalid_request");
    };
    if s.authority.is_none() && !equal(&digest(&p.owner_key), &s.owner_hash) {
        tracing::warn!(target: "remote_control::oauth", reason = "owner_key_rejected", "OAuth approval rejected");
        s.record_approval_rejection(ApprovalRejection::OwnerKeyRejected);
        return (
            StatusCode::UNAUTHORIZED,
            "Owner key rejected. Return to ChatGPT and connect again.",
        )
            .into_response();
    }
    let denied = grant.consent.as_ref().is_some_and(|consent| consent.decision == Some(false));
    // authorize admitted this exact callback before storing the immutable redirect.
    let mut callback = url::Url::parse(&grant.redirect).unwrap();
    let code = if denied {
        callback.query_pairs_mut().append_pair("error", "access_denied");
        None
    } else {
        grant.expires = Instant::now() + Duration::from_secs(60);
        let code = random();
        callback.query_pairs_mut().append_pair("code", &code);
        Some(code)
    };
    callback
        .query_pairs_mut()
        .append_pair("state", &grant.state)
        .append_pair("iss", &s.config.public_origin);
    if let Some(code) = code {
        store.codes.insert(code, grant);
    }
    let mut r = if browser_fetch {
        let callback = callback.as_str();
        attended::browser_result(if denied {
            attended::BrowserApproval::Deny { callback }
        } else {
            attended::BrowserApproval::Allow { callback }
        })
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
    resource: String,
    code: Option<String>,
    redirect_uri: Option<String>,
    code_verifier: Option<String>,
    refresh_token: Option<String>,
}
async fn token(State(s): State<Arc<OAuthState>>, Form(p): Form<Exchange>) -> Response {
    let _admission = match s.admit() { Ok(guard) => guard, Err(response) => return response };
    // Legacy Android tokens retain their original client binding through refresh.
    let legacy_refresh = p.grant_type == "refresh_token" && p.client_id == CLIENT;
    if (p.client_id != s.manual_client_id && p.client_id != client::CHATGPT_CLIENT_ID && !legacy_refresh)
        || p.resource != s.resource()
    {
        return error("invalid_grant");
    }
    let mut store = s.store.lock().unwrap();
    if store.failed {
        return error("temporarily_unavailable");
    }
    store.prune();
    let mut consumed_refresh = None;
    match p.grant_type.as_str() {
        "authorization_code" => {
            let Some(code) = p.code else {
                return error("invalid_grant");
            };
            // A different known client must not consume another client's code.
            if !store
                .codes
                .get(&code)
                .is_some_and(|g| g.client_id == p.client_id)
            {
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
                || p.resource != grant.resource
                || !equal(
                    URL_SAFE_NO_PAD.encode(digest(&verifier)).as_bytes(),
                    grant.challenge.as_bytes(),
                )
            {
                return error("invalid_grant");
            }
        }
        "refresh_token" => {
            let hash = p.refresh_token.map(|v| URL_SAFE_NO_PAD.encode(digest(&v)));
            if !hash.as_ref().is_some_and(|hash| {
                store
                    .refresh
                    .get(hash)
                    .is_some_and(|token| token.client_id == p.client_id)
            }) {
                return error("invalid_grant");
            }
            consumed_refresh = hash;
        }
        _ => return error("unsupported_grant_type"),
    }
    s.issue(&mut store, consumed_refresh, &p.client_id)
}
pub async fn authenticate(
    State(s): State<Arc<OAuthState>>,
    mut req: Request,
    next: Next,
) -> Response {
    if s.authority.as_ref().is_some_and(|a| !a.is_alive()) { return crate::pending_oauth::unavailable(); }
    let credential = {
        let store = s.store.lock().unwrap();
        req.headers().get(header::AUTHORIZATION)
            .and_then(|v| v.to_str().ok())
            .and_then(|v| v.strip_prefix("Bearer "))
            .map(digest)
            .and_then(|hash| {
                store.access.get(&URL_SAFE_NO_PAD.encode(hash))
                    .filter(|token| !store.failed && token.expires > persistence::now())
                    .map(|token| token.family.unwrap_or(hash))
            })
    };
    let Some(credential) = credential else {
        let mut r = (StatusCode::UNAUTHORIZED, "OAuth authorization required").into_response();
        r.headers_mut().insert(header::WWW_AUTHENTICATE,HeaderValue::from_str(&format!("Bearer resource_metadata=\"{}/.well-known/oauth-protected-resource/mcp\", scope=\"remote-control\"",s.config.public_origin)).unwrap());
        return r;
    };
    req.extensions_mut().insert(crate::http_auth::ScriptCredential(credential));
    req.headers_mut().insert(
        header::AUTHORIZATION,
        HeaderValue::from_str(&format!("Bearer {}", s.origin_key)).unwrap(),
    );
    next.run(req).await
}
