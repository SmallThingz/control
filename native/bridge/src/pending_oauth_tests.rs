use super::*;
use axum::{body::{Body, to_bytes}, http::{Method, Request}, routing::get};
use std::sync::{Barrier, mpsc};

const ORIGIN: &str = "https://phone.example.com";
const KEY: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
const GENERATION: &str = "01234567-89ab-cdef-0123-456789abcdef";

pub(crate) fn fixture() -> (tempfile::TempDir, Arc<PendingOAuthGate>) {
    let root = tempfile::tempdir().unwrap();
    let directory = root.path().join(GENERATION);
    std::fs::create_dir(&directory).unwrap();
    let owner = directory.join("owner.key");
    std::fs::write(&owner, "synthetic-private-owner-key-0123456789").unwrap();
    #[cfg(unix)] {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(&directory, std::fs::Permissions::from_mode(0o700)).unwrap();
        std::fs::set_permissions(&owner, std::fs::Permissions::from_mode(0o600)).unwrap();
    }
    let gate = PendingOAuthGate::new(PendingConfig { owner_key_file: owner,
        token_state_file: directory.join("tokens.state"), token_generation: GENERATION.into() },
        KEY.into(), 18766, 18765, Arc::new(Mutex::new(Hub::default())),
        |_| Router::new().route("/mcp", get(|| async { panic!("unauthenticated MCP execution"); "unreachable" }))).unwrap();
    (root, gate)
}
fn activate(gate: &Arc<PendingOAuthGate>) -> Activation {
    let lease = gate.lease();
    gate.activate_with(&lease.native_lease, lease.generation, ORIGIN, OAuthState::new_attended_fixture)
}
async fn call(router: &Router, method: Method, uri: &str) -> Response {
    router.clone().oneshot(Request::builder().method(method).uri(uri)
        .header("authorization", format!("Bearer {KEY}"))
        .body(Body::from("invalid body must not reach extraction")).unwrap()).await.unwrap()
}

#[tokio::test]
async fn pending_all_routes_and_methods_are_503_before_auth_or_extraction() {
    let (_root, gate) = fixture();
    let app = gate.public_router();
    for uri in ["/", "/mcp", "/mcp/", "/oauth/authorize", "/oauth/approve", "/oauth/token",
        "/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/mcp",
        "/.well-known/oauth-authorization-server", "/unknown"] {
        for method in [Method::GET, Method::HEAD, Method::POST, Method::PUT, Method::DELETE, Method::OPTIONS, Method::PATCH, Method::TRACE] {
            let response = call(&app, method.clone(), uri).await;
            assert_eq!(response.status(), StatusCode::SERVICE_UNAVAILABLE, "{method} {uri}");
            assert_eq!(response.headers()[header::CACHE_CONTROL], "no-store");
        }
    }
}

#[tokio::test]
async fn ready_does_not_accept_static_key_and_closed_old_router_cannot_serve_metadata() {
    let (_root, gate) = fixture();
    let lease = gate.lease();
    assert_eq!(activate(&gate), Activation::Ready);
    let old = gate.ready_router().unwrap();
    assert_eq!(call(&old, Method::GET, "/mcp").await.status(), StatusCode::UNAUTHORIZED);
    assert_eq!(call(&old, Method::GET, "/.well-known/oauth-authorization-server").await.status(), StatusCode::OK);
    assert_eq!(gate.activate(&lease.native_lease, lease.generation, "https://different.example.com"), Activation::AlreadyUsed);
    assert!(!gate.close("wrong", lease.generation));
    assert!(gate.ready_router().is_some());
    assert!(gate.close(&lease.native_lease, lease.generation));
    assert!(gate.close(&lease.native_lease, lease.generation));
    for uri in ["/mcp", "/oauth/approve", "/.well-known/oauth-authorization-server"] {
        assert_eq!(call(&old, Method::GET, uri).await.status(), StatusCode::SERVICE_UNAVAILABLE);
        assert_eq!(call(&gate.public_router(), Method::GET, uri).await.status(), StatusCode::SERVICE_UNAVAILABLE);
    }
    assert_eq!(activate(&gate), Activation::Stale);
}

#[tokio::test]
async fn close_during_prepare_never_publishes_ready_and_concurrent_activate_is_used() {
    let (_root, gate) = fixture();
    let lease = gate.lease();
    let (entered, wait_entered) = mpsc::channel();
    let (release, wait_release) = mpsc::channel();
    let worker_gate = gate.clone();
    let worker = std::thread::spawn(move || {
        let lease = worker_gate.lease();
        worker_gate.activate_with(&lease.native_lease, lease.generation, ORIGIN, |config, key, authority| {
            entered.send(()).unwrap();
            wait_release.recv().unwrap();
            OAuthState::new_attended_fixture(config, key, authority)
        })
    });
    wait_entered.recv().unwrap();
    assert_eq!(gate.activate(&lease.native_lease, lease.generation, ORIGIN), Activation::AlreadyUsed);
    assert_eq!(call(&gate.public_router(), Method::POST, "/mcp").await.status(), StatusCode::SERVICE_UNAVAILABLE);
    assert!(gate.close(&lease.native_lease, lease.generation));
    release.send(()).unwrap();
    assert_eq!(worker.join().unwrap(), Activation::Stale);
    gate.wait_preparation();
    assert!(gate.ready_router().is_none());
}

#[test]
fn invalid_origin_prepare_failure_and_foreign_generation_are_terminal_or_stale() {
    let (_root, gate) = fixture();
    let lease = gate.lease();
    assert_eq!(gate.activate("foreign", lease.generation, ORIGIN), Activation::Stale);
    assert_eq!(gate.activate(&lease.native_lease, lease.generation + 1, ORIGIN), Activation::Stale);
    assert_eq!(gate.activate(&lease.native_lease, lease.generation, "http://unsafe.example.com"), Activation::InvalidOrigin);
    assert_eq!(activate(&gate), Activation::Stale);
    let (_other_root, other) = fixture();
    let lease = other.lease();
    assert_eq!(other.activate_with(&lease.native_lease, lease.generation, ORIGIN, |_, _, _| anyhow::bail!("inert prepare failure")), Activation::PrepareFailed);
    assert!(!other.authority.is_alive());
    assert_eq!(activate(&other), Activation::Stale);
}

fn connect(gate: &PendingOAuthGate) -> String {
    gate.authority.hub.lock().unwrap().connect(vec!["termux".into()], crate::state::AppControlAdmission::Unadmitted, vec![], 0)
        .unwrap()["session"].as_str().unwrap().into()
}
async fn authorize(gate: &Arc<PendingOAuthGate>) -> (String, serde_json::Value) {
    let session = connect(gate);
    let query = url::form_urlencoded::Serializer::new(String::new()).extend_pairs([
        ("client_id", "remote-control"), ("redirect_uri", "https://chatgpt.com/connector_platform_oauth_redirect"),
        ("response_type", "code"), ("code_challenge", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"),
        ("code_challenge_method", "S256"), ("state", "browser-state"), ("resource", "https://phone.example.com/mcp"),
    ]).finish();
    let response = call(&gate.public_router(), Method::GET, &format!("/oauth/authorize?{query}")).await;
    assert_eq!(response.status(), StatusCode::OK);
    let html = String::from_utf8(to_bytes(response.into_body(), 16384).await.unwrap().to_vec()).unwrap();
    assert!(html.contains("Approve on your phone"));
    assert!(!html.contains("owner_key"));
    let lease = gate.lease();
    let oauth = gate.oauth(&lease.native_lease, lease.generation).unwrap();
    let requests = serde_json::to_value(oauth.consent_requests(&session)).unwrap();
    assert_eq!(requests.as_array().unwrap().len(), 1);
    (session, requests[0].clone())
}
async fn approve_browser(gate: &Arc<PendingOAuthGate>, tx: &str) -> Response {
    gate.public_router().oneshot(Request::builder().method(Method::POST).uri("/oauth/approve")
        .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded")
        .header(header::COOKIE, format!("__Host-rc-login={tx}"))
        .header(header::ORIGIN, ORIGIN)
        .body(Body::from(format!("transaction={tx}"))).unwrap()).await.unwrap()
}

#[tokio::test]
async fn consent_is_session_bound_once_only_and_browser_still_requires_decision() {
    let (_root, gate) = fixture();
    assert_eq!(activate(&gate), Activation::Ready);
    let (session, consent) = authorize(&gate).await;
    assert_eq!(consent["origin"], ORIGIN);
    assert_eq!(consent["clientId"], "remote-control");
    assert!(consent["expiresInMillis"].as_u64().unwrap() <= 300000);
    let tx = consent["transaction"].as_str().unwrap();
    let capability = consent["capability"].as_str().unwrap();
    let lease = gate.lease();
    let oauth = gate.oauth(&lease.native_lease, lease.generation).unwrap();
    assert!(oauth.consent_requests("foreign-session").is_empty());
    assert!(!oauth.decide_consent("foreign-session", tx, capability, true));
    assert!(!oauth.decide_consent(&session, tx, "foreign-capability", true));
    assert_eq!(approve_browser(&gate, tx).await.status(), StatusCode::OK);
    let barrier = Arc::new(Barrier::new(3));
    let workers: Vec<_> = (0..2).map(|_| {
        let (oauth, barrier, session, tx, capability) = (oauth.clone(), barrier.clone(), session.clone(), tx.to_owned(), capability.to_owned());
        std::thread::spawn(move || { barrier.wait(); oauth.decide_consent(&session, &tx, &capability, true) })
    }).collect();
    barrier.wait();
    assert_eq!(workers.into_iter().map(|w| usize::from(w.join().unwrap())).sum::<usize>(), 1);
    let response = approve_browser(&gate, tx).await;
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    assert!(response.headers()[header::LOCATION].to_str().unwrap().contains("code="));
    assert_eq!(approve_browser(&gate, tx).await.status(), StatusCode::BAD_REQUEST);
    gate.close(&lease.native_lease, lease.generation);
    assert!(!oauth.decide_consent(&session, tx, capability, false));
    assert!(oauth.consent_requests(&session).is_empty());
}

#[tokio::test]
async fn denial_never_issues_code_and_new_phone_session_cannot_take_old_consent() {
    let (_root, gate) = fixture();
    assert_eq!(activate(&gate), Activation::Ready);
    let (session, consent) = authorize(&gate).await;
    let lease = gate.lease();
    let oauth = gate.oauth(&lease.native_lease, lease.generation).unwrap();
    let (tx, cap) = (consent["transaction"].as_str().unwrap(), consent["capability"].as_str().unwrap());
    assert!(oauth.decide_consent(&session, tx, cap, false));
    let response = approve_browser(&gate, tx).await;
    let location = response.headers()[header::LOCATION].to_str().unwrap();
    assert!(location.contains("error=access_denied"));
    assert!(!location.contains("code="));
    gate.authority.hub.lock().unwrap().disconnect();
    let (session, consent) = authorize(&gate).await;
    gate.authority.hub.lock().unwrap().disconnect();
    let replacement = connect(&gate);
    assert_ne!(replacement, session);
    assert!(!oauth.decide_consent(&session, consent["transaction"].as_str().unwrap(), consent["capability"].as_str().unwrap(), true));
    assert!(oauth.consent_requests(&replacement).is_empty());
}

#[test]
fn close_publishes_revocation_then_waits_for_admitted_synchronous_work() {
    let (_root, gate) = fixture();
    let admission = gate.authority.enter().unwrap();
    let closing = gate.clone();
    let (completed, completion) = mpsc::channel();
    let worker = std::thread::spawn(move || {
        let lease = closing.lease();
        closing.close(&lease.native_lease, lease.generation);
        completed.send(()).unwrap();
    });
    while gate.authority.is_alive() { std::thread::yield_now(); }
    assert!(completion.try_recv().is_err(), "close must await the admitted commit");
    drop(admission);
    completion.recv().unwrap();
    worker.join().unwrap();
    assert!(gate.authority.enter().is_none());
}
