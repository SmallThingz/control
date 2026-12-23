//! Private app consent. No public endpoint can supply the decision capability.
use super::*;
use crate::pending_oauth::Authority;
use serde::Serialize;
use std::sync::MutexGuard;

const CONTINUE_SCRIPT: &str = include_str!("oauth_attended_continue.js");
// Hash the embedded script bytes, including the final newline.
const CONTINUE_SCRIPT_SHA256: &str = "c8lE+2w7rryr+JZM50JPHq2UtYpqAZ6ivxNZn4rTscs=";
const APPROVAL_MEDIA_TYPE: &str = "application/vnd.control.oauth-approval+json";

#[derive(Clone)]
pub(super) struct Consent {
    pub session: String,
    capability: String,
    pub decision: Option<bool>,
}
impl Consent {
    pub fn new(session: String) -> Self {
        Self { session, capability: random(), decision: None }
    }
}

/// All displayed identity fields come from the validated, immutable grant.
/// There is no authenticated ChatGPT account identifier in this protocol.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ConsentRequest {
    transaction: String,
    capability: String,
    client_id: String,
    origin: String,
    resource: String,
    redirect_uri: String,
    scope: &'static str,
    session: String,
    expires_in_millis: u64,
}

impl OAuthState {
    pub(crate) fn new_attended(config: OAuthConfig, key: String, authority: Arc<Authority>) -> anyhow::Result<Arc<Self>> {
        Self::new_with_resolver(config, key, ClientResolver::new()?, Some(authority))
    }
    #[cfg(test)]
    pub(crate) fn new_attended_fixture(config: OAuthConfig, key: String, authority: Arc<Authority>) -> anyhow::Result<Arc<Self>> {
        Self::new_with_resolver(config, key, ClientResolver::fixture(), Some(authority))
    }
    pub(super) fn admit(&self) -> Result<Option<MutexGuard<'_, ()>>, Response> {
        match &self.authority {
            Some(authority) => authority.enter().map(Some).ok_or_else(crate::pending_oauth::unavailable),
            None => Ok(None),
        }
    }
    pub(crate) fn consent_requests(&self, session: &str) -> Vec<ConsentRequest> {
        let Ok(_admission) = self.admit() else { return vec![]; };
        let Some(authority) = &self.authority else { return vec![]; };
        if authority.session().as_deref() != Some(session) { return vec![]; }
        let mut store = self.store.lock().unwrap();
        store.prune();
        store.pending.iter().filter_map(|(id, grant)| {
            let consent = grant.consent.as_ref()?;
            (consent.session == session && consent.decision.is_none()).then(|| ConsentRequest {
                transaction: id.clone(), capability: consent.capability.clone(), client_id: grant.client_id.clone(),
                origin: self.config.public_origin.clone(), resource: grant.resource.clone(),
                redirect_uri: grant.redirect.clone(), scope: SCOPE, session: session.into(),
                expires_in_millis: grant.expires.saturating_duration_since(Instant::now()).as_millis().min(300_000) as u64,
            })
        }).collect()
    }
    pub(crate) fn decide_consent(&self, session: &str, transaction: &str, capability: &str, allow: bool) -> bool {
        let Ok(_admission) = self.admit() else { return false; };
        let Some(authority) = &self.authority else { return false; };
        if authority.session().as_deref() != Some(session) { return false; }
        let mut store = self.store.lock().unwrap();
        store.prune();
        let Some(consent) = store.pending.get_mut(transaction).and_then(|g| g.consent.as_mut()) else { return false; };
        if consent.session != session || consent.decision.is_some() || !equal(consent.capability.as_bytes(), capability.as_bytes()) {
            return false;
        }
        consent.decision = Some(allow);
        true
    }
}

pub(super) fn supports_browser_fetch(origin: &str) -> bool {
    let Ok(url) = url::Url::parse(origin) else { return false; };
    // CSP host-sources have restricted IP matching and a narrower host grammar than URLs.
    let Some(url::Host::Domain(host)) = url.host() else { return false; };
    host.split('.').all(|label| {
        !label.is_empty() && label.bytes().all(|byte| byte.is_ascii_alphanumeric() || byte == b'-')
    })
}

pub(super) fn page(id: &str, origin: &str) -> Response {
    // id is generated base64url, never external HTML. Continue remains in the
    // original public-origin browser, preserving its HttpOnly transaction cookie.
    let mut html = format!(concat!(
        "<!doctype html><html lang=\"en\"><meta charset=\"utf-8\">",
        "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">",
        "<title>Connect Remote Control</title><main><h1>Approve on your phone</h1>",
        "<p>Open Control on the connected phone and review this connection. ",
        "Choose Allow or Deny there, then continue here.</p>",
        "<form id=\"approval\" method=\"post\" action=\"/oauth/approve\">",
        "<input type=\"hidden\" name=\"transaction\" value=\"{}\">",
        "<button type=\"submit\">Continue</button></form>",
    ), id);
    let mut policy = format!("default-src 'none'; form-action 'self' {CALLBACK}; frame-ancestors 'none'; base-uri 'none'");
    if supports_browser_fetch(origin) {
        html.push_str("<p id=\"approval-status\" role=\"status\"></p></main><script>");
        html.push_str(CONTINUE_SCRIPT);
        html.push_str("</script></html>");
        policy.push_str(&format!("; script-src 'sha256-{CONTINUE_SCRIPT_SHA256}'; connect-src {origin}/oauth/approve"));
    } else {
        html.push_str("</main></html>");
    }
    let mut response = Html(html).into_response();
    response.headers_mut().insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    response.headers_mut().insert(header::REFERRER_POLICY, HeaderValue::from_static("strict-origin"));
    response.headers_mut().insert(
        header::CONTENT_SECURITY_POLICY,
        HeaderValue::from_str(&policy).unwrap(),
    );
    response
}

pub(super) fn wants_browser_result(headers: &HeaderMap) -> bool {
    let accept = headers.get_all(header::ACCEPT);
    let mut values = accept.iter();
    matches!((values.next(), values.next()), (Some(value), None) if value.as_bytes() == APPROVAL_MEDIA_TYPE.as_bytes())
}

#[derive(Serialize)]
#[serde(tag = "status", rename_all = "snake_case")]
pub(super) enum BrowserApproval<'a> {
    Pending,
    Allow { callback: &'a str },
    Deny { callback: &'a str },
}

pub(super) fn browser_result(result: BrowserApproval<'_>) -> Response {
    let mut response = Json(result).into_response();
    response.headers_mut().insert(header::CONTENT_TYPE, HeaderValue::from_static(APPROVAL_MEDIA_TYPE));
    response.headers_mut().insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    response.headers_mut().insert(header::X_CONTENT_TYPE_OPTIONS, HeaderValue::from_static("nosniff"));
    response
}

pub(super) fn stale_page(headers: &HeaderMap) -> Response {
    let accept = headers.get(header::ACCEPT).and_then(|value| value.to_str().ok()).unwrap_or("");
    let quality = |mime: &str| {
        accept.split(',').filter_map(|media| {
            let mut parts = media.split(';').map(str::trim);
            if !parts.next()?.eq_ignore_ascii_case(mime) { return None; }
            parts.filter_map(|part| part.split_once('='))
                .find(|(name, _)| name.trim().eq_ignore_ascii_case("q"))
                .map_or(Some(1.0), |(_, value)| value.trim().parse::<f32>().ok())
                .filter(|q| (0.0..=1.0).contains(q))
        }).fold(0.0, f32::max)
    };
    if quality("text/html") <= quality("application/json") {
        return error("invalid_request");
    }
    let html = Html(concat!(
        "<!doctype html><html lang=\"en\"><meta charset=\"utf-8\">",
        "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">",
        "<title>Connection request unavailable</title><main><h1>This tab is out of date</h1>",
        "<p>If you opened a newer approval tab, continue there. Otherwise, return to ChatGPT ",
        "and start the connection again.</p></main></html>"
    ));
    (StatusCode::BAD_REQUEST, [
        (header::CACHE_CONTROL, "no-store"),
        (header::REFERRER_POLICY, "no-referrer"),
        (header::CONTENT_SECURITY_POLICY, "default-src 'none'; frame-ancestors 'none'; base-uri 'none'"),
    ], html).into_response()
}
