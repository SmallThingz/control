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

// Real attended OAuth and gated MCP composition, entirely in process. The only
// client metadata source is the existing fixture whose fallback forbids network.
#[tokio::test]
async fn attended_allow_redeems_code_and_authenticates_gated_mcp_then_revokes_live_session() {
    use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
    use rmcp::transport::streamable_http_server::{
        StreamableHttpServerConfig, StreamableHttpService,
        session::{SessionManager, local::LocalSessionManager},
    };
    use serde_json::{Value, json};
    use sha2::{Digest, Sha256};
    use std::time::Duration;

    const CLIENT: &str = "https://chatgpt.com/oauth/client.json";
    const CALLBACK: &str = "https://chatgpt.com/connector_platform_oauth_redirect";
    // Exercise the supported initialize/initialized handshake, as in the
    // existing offline MCP integration test; do not alter server defaults.
    const PROTOCOL: &str = "2025-11-25";

    fn form(fields: &[(&str, &str)]) -> String {
        url::form_urlencoded::Serializer::new(String::new())
            .extend_pairs(fields.iter().copied()).finish()
    }
    async fn browser_approval(app: &Router, tx: &str, cookie: &str) -> Response {
        app.clone().oneshot(Request::builder().method(Method::POST).uri("/oauth/approve")
            .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded")
            .header(header::COOKIE, cookie).header(header::ORIGIN, ORIGIN)
            .body(Body::from(form(&[("transaction", tx)]))).unwrap()).await.unwrap()
    }
    async fn mcp(app: &Router, access: &str, session: Option<&str>, message: Value) -> Response {
        let mut request = Request::builder().method(Method::POST).uri("/mcp")
            .header(header::HOST, "127.0.0.1:18766")
            .header(header::CONTENT_TYPE, "application/json")
            .header(header::ACCEPT, "application/json, text/event-stream")
            .header(header::AUTHORIZATION, format!("Bearer {access}"))
            .header("mcp-protocol-version", PROTOCOL);
        if let Some(session) = session { request = request.header("mcp-session-id", session); }
        app.clone().oneshot(request.body(Body::from(message.to_string())).unwrap()).await.unwrap()
    }
    async fn rpc(response: Response, id: u64) -> Value {
        assert_eq!(response.status(), StatusCode::OK);
        let mime = response.headers()[header::CONTENT_TYPE].to_str().unwrap()
            .split(';').next().unwrap().to_owned();
        let bytes = to_bytes(response.into_body(), 256 * 1024).await.unwrap();
        let messages: Vec<Value> = match mime.as_str() {
            "application/json" => vec![serde_json::from_slice(&bytes).unwrap()],
            "text/event-stream" => {
                let text = std::str::from_utf8(&bytes).unwrap().replace("\r\n", "\n");
                text.split("\n\n").filter_map(|event| {
                    let data = event.lines().filter_map(|line| line.strip_prefix("data:"))
                        .map(|value| value.strip_prefix(' ').unwrap_or(value))
                        .collect::<Vec<_>>().join("\n");
                    if data.trim().is_empty() { None } else { Some(serde_json::from_str(&data).unwrap()) }
                }).collect()
            }
            _ => panic!("unexpected MCP response media type"),
        };
        let mut replies = messages.into_iter()
            .filter(|message| message.get("id").and_then(Value::as_u64) == Some(id));
        let reply = replies.next().expect("matching MCP response");
        assert!(replies.next().is_none(), "one response per request");
        assert!(reply["jsonrpc"] == "2.0");
        assert!(reply.get("error").is_none(), "MCP request succeeded");
        reply.get("result").expect("MCP result present").clone()
    }

    tokio::time::timeout(Duration::from_secs(20), async {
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
        let hub = Arc::new(Mutex::new(Hub::default()));
        let shared = hub.clone();
        let sessions = Arc::new(LocalSessionManager::default());
        let service_sessions = sessions.clone();
        let mut transport_config = StreamableHttpServerConfig::default();
        transport_config.json_response = true;
        let _cancel_on_exit = transport_config.cancellation_token.clone().drop_guard();
        // Same composition as listener_gate, retaining the session manager only
        // to verify and retire the in-memory session without opening listeners.
        let gate = PendingOAuthGate::new(PendingConfig {
            owner_key_file: owner, token_state_file: directory.join("tokens.state"),
            token_generation: GENERATION.into(),
        }, KEY.into(), 18766, 18765, hub.clone(), move |authority| {
            let service = StreamableHttpService::new(
                move || Ok(crate::tools::Phone::new_gated(shared.clone(), None, authority.clone())),
                service_sessions, transport_config,
            );
            Router::new().nest_service("/mcp", service)
        }).unwrap();
        assert_eq!(activate(&gate), Activation::Ready);
        let lease = gate.lease();
        let phone_session = connect(&gate); // Real Hub.connect, synthetic phone admission only.
        let app = gate.public_router();
        let old_ready_router = gate.ready_router().unwrap();
        let verifier = "v".repeat(43);
        let challenge = URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes()));
        let resource = format!("{ORIGIN}/mcp");
        let query = form(&[
            ("client_id", CLIENT), ("redirect_uri", CALLBACK), ("response_type", "code"),
            ("code_challenge", &challenge), ("code_challenge_method", "S256"),
            ("state", "attended-fixture-state"), ("resource", &resource),
        ]);
        let response = call(&app, Method::GET, &format!("/oauth/authorize?{query}")).await;
        assert_eq!(response.status(), StatusCode::OK);
        let browser_cookie = response.headers()[header::SET_COOKIE].to_str().unwrap()
            .split(';').next().unwrap().to_owned();
        let html = String::from_utf8(to_bytes(response.into_body(), 16384).await.unwrap().to_vec()).unwrap();
        assert!(html.contains("Approve on your phone"));
        assert!(!html.contains("owner_key"));
        let oauth = gate.oauth(&lease.native_lease, lease.generation).unwrap();
        let requests = serde_json::to_value(oauth.consent_requests(&phone_session)).unwrap();
        assert_eq!(requests.as_array().unwrap().len(), 1);
        let consent = &requests[0];
        assert_eq!(consent["clientId"], CLIENT);
        assert_eq!(consent["session"], phone_session);
        assert_eq!(consent["origin"], ORIGIN);
        assert_eq!(consent["resource"], resource);
        assert_eq!(consent["redirectUri"], CALLBACK);
        let tx = consent["transaction"].as_str().unwrap();
        let capability = consent["capability"].as_str().unwrap();
        assert!(browser_cookie == format!("__Host-rc-login={tx}"));
        assert_eq!(browser_approval(&app, tx, &browser_cookie).await.status(), StatusCode::OK);
        assert!(oauth.decide_consent(&phone_session, tx, capability, true));
        // The browser submits only its transaction, cookie and origin: no owner key.
        let approved = browser_approval(&app, tx, &browser_cookie).await;
        assert_eq!(approved.status(), StatusCode::SEE_OTHER);
        let redirect = url::Url::parse(approved.headers()[header::LOCATION].to_str().unwrap()).unwrap();
        let mut destination = redirect.clone();
        destination.set_query(None);
        destination.set_fragment(None);
        assert_eq!(destination.as_str(), CALLBACK);
        assert!(redirect.query_pairs().any(|(k, v)| k == "state" && v == "attended-fixture-state"));
        assert!(redirect.query_pairs().any(|(k, v)| k == "iss" && v == ORIGIN));
        let code = redirect.query_pairs().find(|(key, _)| key == "code").unwrap().1.into_owned();
        assert!(!code.is_empty());
        let exchange = app.clone().oneshot(Request::builder().method(Method::POST).uri("/oauth/token")
            .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded")
            .body(Body::from(form(&[
                ("grant_type", "authorization_code"), ("client_id", CLIENT), ("code", &code),
                ("code_verifier", &verifier), ("redirect_uri", CALLBACK), ("resource", &resource),
            ]))).unwrap()).await.unwrap();
        assert_eq!(exchange.status(), StatusCode::OK);
        let tokens: Value = serde_json::from_slice(&to_bytes(exchange.into_body(), 65536).await.unwrap()).unwrap();
        assert!(tokens["token_type"] == "Bearer");
        let access = tokens["access_token"].as_str().unwrap();
        assert!(!access.is_empty());
        let initialize = json!({"jsonrpc":"2.0", "id":1, "method":"initialize", "params":{
            "protocolVersion":PROTOCOL, "capabilities":{},
            "clientInfo":{"name":"attended-gated-offline-fixture", "version":"1"}
        }});
        assert_eq!(mcp(&app, KEY, None, initialize.clone()).await.status(), StatusCode::UNAUTHORIZED);
        let initialized = mcp(&app, access, None, initialize).await;
        assert_eq!(initialized.status(), StatusCode::OK);
        let mcp_session = initialized.headers().get("mcp-session-id").unwrap().to_str().unwrap().to_owned();
        assert!(!mcp_session.is_empty());
        let result = rpc(initialized, 1).await;
        assert!(result["protocolVersion"] == PROTOCOL);
        assert!(result["serverInfo"]["name"] == "rc");
        let notification = mcp(&app, access, Some(&mcp_session), json!({
            "jsonrpc":"2.0", "method":"notifications/initialized"
        })).await;
        assert_eq!(notification.status(), StatusCode::ACCEPTED);
        assert!(to_bytes(notification.into_body(), 1024).await.unwrap().is_empty());
        let listed = rpc(mcp(&app, access, Some(&mcp_session), json!({
            "jsonrpc":"2.0", "id":2, "method":"tools/list", "params":{}
        })).await, 2).await;
        assert_eq!(listed["tools"].as_array().unwrap().iter().filter(|tool| tool["name"] == "mode").count(), 1);
        let mode_request = json!({"jsonrpc":"2.0", "id":3, "method":"tools/call",
            "params":{"name":"mode", "arguments":{}}});
        let called = rpc(mcp(&app, access, Some(&mcp_session), mode_request.clone()).await, 3).await;
        assert!(called.get("isError").is_none_or(|value| value == &json!(false)));
        let content = called["content"].as_array().unwrap();
        assert_eq!(content.len(), 1);
        assert!(content[0]["type"] == "text");
        let mode: Value = serde_json::from_str(content[0]["text"].as_str().unwrap()).unwrap();
        assert!(mode["connected"] == true);
        assert!(mode["allowed_modes"] == json!(["termux"]));
        assert_eq!(gate.authority.session().as_deref(), Some(phone_session.as_str()));
        let session_id = mcp_session.clone().into();
        assert!(sessions.has_session(&session_id).await.unwrap());
        assert!(gate.close(&lease.native_lease, lease.generation));
        assert!(!hub.lock().unwrap().connected());
        // The same bearer and established MCP session must fail through both an
        // already-cloned ready router and the public router after revocation.
        for router in [&old_ready_router, &app] {
            let revoked = mcp(router, access, Some(&mcp_session), mode_request.clone()).await;
            assert_eq!(revoked.status(), StatusCode::SERVICE_UNAVAILABLE);
            assert_eq!(revoked.headers()[header::CACHE_CONTROL], "no-store");
        }
        assert!(!oauth.decide_consent(&phone_session, tx, capability, true));
        assert!(sessions.close_session(&session_id).await.is_ok());
    }).await.expect("attended OAuth to gated MCP and revocation completed within 20 seconds");
}
