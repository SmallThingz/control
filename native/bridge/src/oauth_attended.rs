//! Private app consent. No public endpoint can supply the decision capability.
use super::*;
use crate::pending_oauth::Authority;
use serde::Serialize;
use std::sync::MutexGuard;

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

pub(super) fn page(id: &str) -> Response {
    // id is generated base64url, never external HTML. Continue remains in the
    // original public-origin browser, preserving its HttpOnly transaction cookie.
    let mut response = Html(format!("<!doctype html><html lang=\"en\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Connect Remote Control</title><main><h1>Approve on your phone</h1><p>Open Control on the connected phone and review this connection. Choose Allow or Deny there, then continue here.</p><form method=\"post\" action=\"/oauth/approve\"><input type=\"hidden\" name=\"transaction\" value=\"{id}\"><button type=\"submit\">Continue</button></form></main></html>")).into_response();
    response.headers_mut().insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    response.headers_mut().insert(header::REFERRER_POLICY, HeaderValue::from_static("strict-origin"));
    response.headers_mut().insert(header::CONTENT_SECURITY_POLICY, HeaderValue::from_str(&format!("default-src 'none'; form-action 'self' {CALLBACK}; frame-ancestors 'none'; base-uri 'none'")).unwrap());
    response
}
pub(super) fn denied(issuer: &str, grant: &Grant) -> Response {
    let mut callback = url::Url::parse(&grant.redirect).unwrap();
    callback.query_pairs_mut().append_pair("error", "access_denied").append_pair("state", &grant.state).append_pair("iss", issuer);
    let mut response = Redirect::to(callback.as_str()).into_response();
    response.headers_mut().insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    response.headers_mut().insert(header::SET_COOKIE, HeaderValue::from_static("__Host-rc-login=; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=0"));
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
