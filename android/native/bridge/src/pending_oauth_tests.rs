use super::*;
use axum::{body::{Body, to_bytes}, http::{Method, Request}, routing::get};
use std::sync::{Barrier, mpsc};

const ORIGIN: &str = "https://phone.example.com";
const KEY: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
const GENERATION: &str = "00000000-0000-4000-8000-000000000001";
const MANUAL_CLIENT: &str = "control-4c6d9f34055f88a0f6201bb2921f5148410c9b88aa77b4eb54080bafe2eb9edf";
const CIMD_CLIENT: &str = "https://chatgpt.com/oauth/client.json";
const ATTENDED_BROWSER_TYPE: &str = "application/vnd.control.oauth-approval+json";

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
async fn open_approval_tab(gate: &Arc<PendingOAuthGate>) -> Response {
    open_approval_tab_at(gate, ORIGIN).await
}
async fn open_approval_tab_at(gate: &Arc<PendingOAuthGate>, origin: &str) -> Response {
    let resource = format!("{origin}/mcp");
    let query = url::form_urlencoded::Serializer::new(String::new()).extend_pairs([
        ("client_id", MANUAL_CLIENT), ("redirect_uri", "https://chatgpt.com/connector_platform_oauth_redirect"),
        ("response_type", "code"), ("code_challenge", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"),
        ("code_challenge_method", "S256"), ("state", "browser-state"), ("resource", &resource),
    ]).finish();
    call(&gate.public_router(), Method::GET, &format!("/oauth/authorize?{query}")).await
}
async fn authorize(gate: &Arc<PendingOAuthGate>) -> (String, serde_json::Value) {
    let session = connect(gate);
    let response = open_approval_tab(gate).await;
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
async fn attended_page_pins_the_rendered_script_and_exact_approval_endpoint() {
    use base64::{Engine as _, engine::general_purpose::STANDARD};
    use sha2::{Digest, Sha256};

    let (_root, gate) = fixture();
    assert_eq!(activate(&gate), Activation::Ready);
    connect(&gate);
    let response = open_approval_tab(&gate).await;
    assert_eq!(response.status(), StatusCode::OK);
    assert_eq!(response.headers()[header::CACHE_CONTROL], "no-store");
    assert_eq!(response.headers()[header::REFERRER_POLICY], "strict-origin");
    let policy = response.headers()[header::CONTENT_SECURITY_POLICY].to_str().unwrap().to_owned();
    let body = to_bytes(response.into_body(), 16384).await.unwrap();
    let html = std::str::from_utf8(&body).unwrap();
    let script = html.split_once("<script>").unwrap().1.split_once("</script>").unwrap().0;
    assert_eq!(script, include_str!("oauth_attended_continue.js"));
    let hash = STANDARD.encode(Sha256::digest(script.as_bytes()));
    assert_eq!(policy, format!(concat!(
        "default-src 'none'; form-action 'self' https://chatgpt.com/connector_platform_oauth_redirect; ",
        "frame-ancestors 'none'; base-uri 'none'; script-src 'sha256-{}'; connect-src {}/oauth/approve",
    ), hash, ORIGIN));
    assert!(html.contains(r#"method="post" action="/oauth/approve""#));
    assert!(html.contains(r#"<button type="submit">Continue</button>"#));
}

#[tokio::test]
async fn attended_negotiated_results_require_cookie_origin_and_phone_decision() {
    for allow in [true, false] {
        let (_root, gate) = fixture();
        assert_eq!(activate(&gate), Activation::Ready);
        let (session, consent) = authorize(&gate).await;
        let tx = consent["transaction"].as_str().unwrap();
        let capability = consent["capability"].as_str().unwrap();
        let lease = gate.lease();
        let oauth = gate.oauth(&lease.native_lease, lease.generation).unwrap();
        let app = gate.public_router();
        let submit = |origin: &str, cookie_tx: &str, accept: &[&str]| {
            let mut request = Request::post("/oauth/approve")
                .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded")
                .header(header::COOKIE, format!("__Host-rc-login={cookie_tx}"))
                .header(header::ORIGIN, origin);
            for value in accept {
                request = request.header(header::ACCEPT, *value);
            }
            app.clone().oneshot(request.body(Body::from(format!("transaction={tx}"))).unwrap())
        };
        let exact_accept = [ATTENDED_BROWSER_TYPE];
        for duplicate_accept in [
            [ATTENDED_BROWSER_TYPE, "text/html"],
            ["text/html", ATTENDED_BROWSER_TYPE],
            [ATTENDED_BROWSER_TYPE, ATTENDED_BROWSER_TYPE],
        ] {
            let legacy = submit(ORIGIN, tx, &duplicate_accept).await.unwrap();
            assert_eq!(legacy.status(), StatusCode::OK);
            assert!(legacy.headers()[header::CONTENT_TYPE].to_str().unwrap().starts_with("text/html"));
            assert!(!legacy.headers().contains_key(header::LOCATION));
            assert!(!legacy.headers().contains_key(header::SET_COOKIE));
        }
        let pending = submit(ORIGIN, tx, &exact_accept).await.unwrap();
        assert_eq!(pending.status(), StatusCode::OK);
        assert_eq!(pending.headers()[header::CONTENT_TYPE], ATTENDED_BROWSER_TYPE);
        assert_eq!(pending.headers()[header::CACHE_CONTROL], "no-store");
        assert!(!pending.headers().contains_key(header::SET_COOKIE));
        assert!(!pending.headers().contains_key(header::LOCATION));
        assert_eq!(
            serde_json::from_slice::<serde_json::Value>(&to_bytes(pending.into_body(), 16384).await.unwrap()).unwrap(),
            serde_json::json!({"status": "pending"}),
        );
        assert!(oauth.decide_consent(&session, tx, capability, allow));

        for (origin, cookie_tx) in [("null", tx), ("https://foreign.invalid", tx), (ORIGIN, "other-tab")] {
            let rejected = submit(origin, cookie_tx, &exact_accept).await.unwrap();
            assert_eq!(rejected.status(), StatusCode::BAD_REQUEST);
            assert_ne!(rejected.headers()[header::CONTENT_TYPE], ATTENDED_BROWSER_TYPE);
            assert!(!rejected.headers().contains_key(header::LOCATION));
            assert!(!rejected.headers().contains_key(header::SET_COOKIE));
        }

        let completed = submit(ORIGIN, tx, &exact_accept).await.unwrap();
        assert_eq!(completed.status(), StatusCode::OK);
        assert_eq!(completed.headers()[header::CONTENT_TYPE], ATTENDED_BROWSER_TYPE);
        assert_eq!(completed.headers()[header::CACHE_CONTROL], "no-store");
        assert_eq!(completed.headers()[header::SET_COOKIE], "__Host-rc-login=; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=0");
        assert!(!completed.headers().contains_key(header::LOCATION));
        assert!(!completed.headers().contains_key(header::ACCESS_CONTROL_ALLOW_ORIGIN));
        let body = to_bytes(completed.into_body(), 16384).await.unwrap();
        let result: serde_json::Value = serde_json::from_slice(&body).unwrap();
        assert_eq!(result["status"], if allow { "allow" } else { "deny" });
        let mut callback = url::Url::parse(result["callback"].as_str().unwrap()).unwrap();
        let pairs: Vec<_> = callback.query_pairs().into_owned().collect();
        assert_eq!(pairs.len(), 3);
        if allow {
            assert_eq!(pairs[0].0, "code");
            assert_eq!(pairs[0].1.len(), 43);
        } else {
            assert_eq!((pairs[0].0.as_str(), pairs[0].1.as_str()), ("error", "access_denied"));
        }
        assert_eq!((pairs[1].0.as_str(), pairs[1].1.as_str()), ("state", "browser-state"));
        assert_eq!((pairs[2].0.as_str(), pairs[2].1.as_str()), ("iss", ORIGIN));
        assert!(callback.fragment().is_none());
        callback.set_query(None);
        assert_eq!(callback.as_str(), "https://chatgpt.com/connector_platform_oauth_redirect");
        assert_eq!(submit(ORIGIN, tx, &exact_accept).await.unwrap().status(), StatusCode::BAD_REQUEST);
    }
}

#[tokio::test]
async fn attended_ip_origins_keep_the_form_and_redirect_even_with_browser_accept() {
    async fn assert_legacy_page(response: Response) {
        assert_eq!(response.status(), StatusCode::OK);
        assert_eq!(response.headers()[header::CONTENT_SECURITY_POLICY], concat!(
            "default-src 'none'; form-action 'self' https://chatgpt.com/connector_platform_oauth_redirect; ",
            "frame-ancestors 'none'; base-uri 'none'",
        ));
        let body = to_bytes(response.into_body(), 16384).await.unwrap();
        let html = std::str::from_utf8(&body).unwrap();
        assert!(html.contains(r#"method="post" action="/oauth/approve""#));
        assert!(!html.contains("<script"));
    }

    for origin in ["https://192.0.2.1", "https://[2001:db8::1]"] {
        let (_root, gate) = fixture();
        let lease = gate.lease();
        assert_eq!(
            gate.activate_with(&lease.native_lease, lease.generation, origin, OAuthState::new_attended_fixture),
            Activation::Ready,
        );
        let session = connect(&gate);
        assert_legacy_page(open_approval_tab_at(&gate, origin).await).await;
        let oauth = gate.oauth(&lease.native_lease, lease.generation).unwrap();
        let requests = serde_json::to_value(oauth.consent_requests(&session)).unwrap();
        let tx = requests[0]["transaction"].as_str().unwrap();
        let capability = requests[0]["capability"].as_str().unwrap();
        let submit = || gate.public_router().oneshot(Request::post("/oauth/approve")
            .header(header::ACCEPT, ATTENDED_BROWSER_TYPE)
            .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded")
            .header(header::COOKIE, format!("__Host-rc-login={tx}"))
            .header(header::ORIGIN, origin)
            .body(Body::from(format!("transaction={tx}"))).unwrap());
        assert_legacy_page(submit().await.unwrap()).await;
        assert!(oauth.decide_consent(&session, tx, capability, false));
        let denied = submit().await.unwrap();
        assert_eq!(denied.status(), StatusCode::SEE_OTHER);
        assert!(denied.headers()[header::LOCATION].to_str().unwrap().contains("error=access_denied"));
    }
}

#[tokio::test]
async fn superseded_approval_tab_can_recover_without_replacing_the_current_cookie() {
    let (_root, gate) = fixture();
    assert_eq!(activate(&gate), Activation::Ready);
    let (_, consent) = authorize(&gate).await;
    let original = consent["transaction"].as_str().unwrap();
    let current = open_approval_tab(&gate).await;
    assert_eq!(current.status(), StatusCode::OK);
    let cookie = current.headers()[header::SET_COOKIE].to_str().unwrap().split(';').next().unwrap();
    let current_id = cookie.strip_prefix("__Host-rc-login=").unwrap();
    assert_ne!(current_id, original);

    for (accept, submitted, browser_cookie, html) in [
        ("text/html,application/xhtml+xml", original, cookie, true),
        ("text/html;q=0.9", original, cookie, true),
        ("application/json", original, cookie, false),
        ("application/json,text/html;q=0.5", original, cookie, false),
        ("application/json,text/html;q=0", original, cookie, false),
        ("text/html", "no-longer-pending", "__Host-rc-login=no-longer-pending", true),
    ] {
        let request = Request::post("/oauth/approve")
            .header(header::ACCEPT, accept).header(header::COOKIE, browser_cookie)
            .header(header::ORIGIN, ORIGIN).header(header::CONTENT_TYPE, "application/x-www-form-urlencoded")
            .body(Body::from(format!("transaction={submitted}"))).unwrap();
        let response = gate.public_router().oneshot(request).await.unwrap();
        assert_eq!(response.status(), StatusCode::BAD_REQUEST);
        assert!(!response.headers().contains_key(header::LOCATION));
        assert!(!response.headers().contains_key(header::SET_COOKIE));
        let content_type = response.headers()[header::CONTENT_TYPE].to_str().unwrap();
        assert_eq!(content_type.split(';').next().unwrap(), if html { "text/html" } else { "application/json" });
        let body = to_bytes(response.into_body(), 16384).await.unwrap();
        if html {
            let page = std::str::from_utf8(&body).unwrap();
            assert!(page.contains("return to ChatGPT"));
            assert!(!page.contains(original));
            assert!(!page.contains(current_id));
        } else {
            assert_eq!(serde_json::from_slice::<serde_json::Value>(&body).unwrap(), serde_json::json!({"error":"invalid_request"}));
        }
    }
    let waiting = approve_browser(&gate, current_id).await;
    assert_eq!(waiting.status(), StatusCode::OK);
    assert!(std::str::from_utf8(&to_bytes(waiting.into_body(), 16384).await.unwrap()).unwrap().contains("Approve on your phone"));
}

#[tokio::test]
async fn approval_rejections_report_fixed_reasons_without_changing_responses() {
    use axum::http::HeaderValue;

    let (_root, gate) = fixture();
    assert_eq!(activate(&gate), Activation::Ready);
    let (session, consent) = authorize(&gate).await;
    let tx = consent["transaction"].as_str().unwrap();
    let capability = consent["capability"].as_str().unwrap();
    let lease = gate.lease();
    let oauth = gate.oauth(&lease.native_lease, lease.generation).unwrap();
    let cookie_canary = "synthetic-cookie-canary";
    let stale_canary = "synthetic-stale-transaction-canary";
    let foreign_origin = "https://synthetic-origin-canary.invalid";
    let exact_origin = || Some(HeaderValue::from_static(ORIGIN));
    let cases = [
        ("text/html", tx, cookie_canary, Some(HeaderValue::from_static(foreign_origin)), c"cookie_mismatch", true),
        ("application/json", tx, cookie_canary, exact_origin(), c"cookie_mismatch", false),
        ("text/html", tx, tx, None, c"origin_missing_or_invalid", false),
        ("text/html", tx, tx, Some(HeaderValue::from_bytes(b"\xff").unwrap()), c"origin_missing_or_invalid", false),
        ("text/html", tx, tx, Some(HeaderValue::from_static("null")), c"origin_null", false),
        ("text/html", tx, tx, Some(HeaderValue::from_static(foreign_origin)), c"origin_mismatch", false),
        ("text/html", stale_canary, stale_canary, exact_origin(), c"attended_pending_missing_or_expired", true),
        ("application/json", stale_canary, stale_canary, exact_origin(), c"attended_pending_missing_or_expired", false),
    ];
    for (accept, submitted, browser_cookie, origin, reason, html) in cases {
        let mut request = Request::post("/oauth/approve")
            .header(header::ACCEPT, accept)
            .header(header::COOKIE, format!("__Host-rc-login={browser_cookie}"))
            .header(header::HOST, "127.0.0.1:28766")
            .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded");
        if let Some(origin) = origin {
            request = request.header(header::ORIGIN, origin);
        }
        let request = request.body(Body::from(format!("transaction={submitted}"))).unwrap();
        let response = gate.public_router().oneshot(request).await.unwrap();
        assert_eq!(response.status(), StatusCode::BAD_REQUEST);
        assert!(!response.headers().contains_key(header::SET_COOKIE));
        assert!(!response.headers().contains_key(header::LOCATION));
        let content_type = response.headers()[header::CONTENT_TYPE].to_str().unwrap();
        assert_eq!(content_type.split(';').next().unwrap(), if html { "text/html" } else { "application/json" });
        let body = to_bytes(response.into_body(), 16384).await.unwrap();
        if html {
            let page = std::str::from_utf8(&body).unwrap();
            assert!(page.contains("This tab is out of date"));
            assert!(!page.contains(tx));
            assert!(!page.contains(stale_canary));
        } else {
            assert_eq!(serde_json::from_slice::<serde_json::Value>(&body).unwrap(), serde_json::json!({"error":"invalid_request"}));
        }
        assert_eq!(oauth.take_approval_rejections(), vec![reason]);
    }

    let waiting = approve_browser(&gate, tx).await;
    assert_eq!(waiting.status(), StatusCode::OK);
    let waiting_body = to_bytes(waiting.into_body(), 16384).await.unwrap();
    assert!(std::str::from_utf8(&waiting_body).unwrap().contains("Approve on your phone"));
    assert!(oauth.take_approval_rejections().is_empty());

    assert!(oauth.decide_consent(&session, tx, capability, true));
    let approved = approve_browser(&gate, tx).await;
    assert_eq!(approved.status(), StatusCode::SEE_OTHER);
    let location = url::Url::parse(approved.headers()[header::LOCATION].to_str().unwrap()).unwrap();
    assert_eq!(location.origin().ascii_serialization(), "https://chatgpt.com");
    assert_eq!(location.path(), "/connector_platform_oauth_redirect");
    assert!(location.query_pairs().any(|(name, value)| name == "state" && value == "browser-state"));
    assert!(location.query_pairs().any(|(name, value)| name == "iss" && value == ORIGIN));
    assert!(location.query_pairs().any(|(name, value)| name == "code" && !value.is_empty()));
    assert!(oauth.take_approval_rejections().is_empty());
}

#[tokio::test]
async fn attended_null_origin_reports_only_fixed_request_context() {
    async fn assert_invalid_request(response: Response) {
        assert_eq!(response.status(), StatusCode::BAD_REQUEST);
        assert!(!response.headers().contains_key(header::SET_COOKIE));
        assert!(!response.headers().contains_key(header::LOCATION));
        let body = to_bytes(response.into_body(), 16384).await.unwrap();
        assert_eq!(serde_json::from_slice::<serde_json::Value>(&body).unwrap(), serde_json::json!({"error":"invalid_request"}));
    }

    let (_root, gate) = fixture();
    assert_eq!(activate(&gate), Activation::Ready);
    let (_, consent) = authorize(&gate).await;
    let tx = consent["transaction"].as_str().unwrap();
    let lease = gate.lease();
    let oauth = gate.oauth(&lease.native_lease, lease.generation).unwrap();
    let request = |cookie: &str, origin: &str| {
        Request::post("/oauth/approve")
            .header(header::ACCEPT, "application/json")
            .header(header::COOKIE, format!("__Host-rc-login={cookie}"))
            .header(header::ORIGIN, origin)
            .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded")
            .body(Body::from(format!("transaction={tx}"))).unwrap()
    };

    let origin_slash = format!("{ORIGIN}/");
    let referer_canary = format!("{ORIGIN}/private-page-canary?private-query-canary");
    let cases: &[(&[&str], &[&str], bool, [&core::ffi::CStr; 3])] = &[
        (&[], &[], false, [c"origin_headers_one", c"fetch_site_absent", c"referer_absent"]),
        (&["same-origin"], &[ORIGIN], false,
            [c"origin_headers_one", c"fetch_site_same_origin", c"referer_expected_origin"]),
        (&["same-site"], &[origin_slash.as_str()], false,
            [c"origin_headers_one", c"fetch_site_same_site", c"referer_expected_origin"]),
        (&["cross-site"], &[referer_canary.as_str()], false,
            [c"origin_headers_one", c"fetch_site_cross_site", c"referer_other_or_repeated"]),
        (&["none"], &[], true, [c"origin_headers_multiple", c"fetch_site_none", c"referer_absent"]),
        (&["same-origin", "same-origin"], &[ORIGIN, ORIGIN], false,
            [c"origin_headers_one", c"fetch_site_other_or_repeated", c"referer_other_or_repeated"]),
        (&["SAME-ORIGIN"], &["https://phone.example.com.private-referrer-canary.invalid/"], false,
            [c"origin_headers_one", c"fetch_site_other_or_repeated", c"referer_other_or_repeated"]),
        (&["private-fetch-site-canary"], &[], false,
            [c"origin_headers_one", c"fetch_site_other_or_repeated", c"referer_absent"]),
    ];
    for &(sites, referers, repeat_origin, expected) in cases {
        let mut post = request(tx, "null");
        let headers = post.headers_mut();
        if repeat_origin {
            headers.append(header::ORIGIN, header::HeaderValue::from_static(ORIGIN));
        }
        for &site in sites {
            headers.append("sec-fetch-site", site.parse().unwrap());
        }
        for &referer in referers {
            headers.append(header::REFERER, referer.parse().unwrap());
        }
        assert_invalid_request(gate.public_router().oneshot(post).await.unwrap()).await;
        assert_eq!(oauth.take_approval_rejections(), vec![c"origin_null"]);
        assert_eq!(oauth.take_origin_null_contexts(), vec![expected]);
    }

    for (cookie, origin, reason) in [
        ("wrong-cookie-canary", "null", c"cookie_mismatch"),
        (tx, "https://wrong-origin-canary.invalid", c"origin_mismatch"),
    ] {
        let response = gate.public_router().oneshot(request(cookie, origin)).await.unwrap();
        assert_invalid_request(response).await;
        assert_eq!(oauth.take_approval_rejections(), vec![reason]);
        assert!(oauth.take_origin_null_contexts().is_empty());
    }
    assert_eq!(approve_browser(&gate, tx).await.status(), StatusCode::OK);
    assert!(oauth.take_approval_rejections().is_empty());
    assert!(oauth.take_origin_null_contexts().is_empty());

    let (_legacy_root, legacy_gate) = fixture();
    let legacy = OAuthState::new_fixture(OAuthConfig {
        public_origin: ORIGIN.into(),
        owner_key_file: legacy_gate.config.owner_key_file.clone(),
        token_state_file: Some(legacy_gate.config.token_state_file.clone()),
    }, KEY.into()).unwrap();
    assert_invalid_request(legacy.routes().oneshot(request(tx, "null")).await.unwrap()).await;
    assert_eq!(legacy.take_approval_rejections(), vec![c"origin_null"]);
    assert!(legacy.take_origin_null_contexts().is_empty());
}

#[tokio::test]
async fn consent_is_session_bound_once_only_and_browser_still_requires_decision() {
    let (_root, gate) = fixture();
    assert_eq!(activate(&gate), Activation::Ready);
    let (session, consent) = authorize(&gate).await;
    assert_eq!(consent["origin"], ORIGIN);
    assert_eq!(consent["clientId"], MANUAL_CLIENT);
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
    for (client, other) in [(MANUAL_CLIENT, CIMD_CLIENT), (CIMD_CLIENT, MANUAL_CLIENT)] {
        attended_client_round_trip(client, other, ApprovalFormat::Form).await;
    }
}

#[tokio::test]
async fn attended_cimd_typed_approval_redeems_code_and_authenticates_gated_mcp() {
    attended_client_round_trip(CIMD_CLIENT, MANUAL_CLIENT, ApprovalFormat::Typed).await;
}

#[derive(Clone, Copy)]
enum ApprovalFormat {
    Form,
    Typed,
}

async fn attended_client_round_trip(client: &str, other: &str, format: ApprovalFormat) {
    use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
    use crate::protocol_version_tests::{reply, rpc};
    use serde_json::{Value, json};
    use sha2::{Digest, Sha256};
    use std::time::Duration;


    const CALLBACK: &str = "https://chatgpt.com/connector_platform_oauth_redirect";
    fn form(fields: &[(&str, &str)]) -> String {
        url::form_urlencoded::Serializer::new(String::new())
            .extend_pairs(fields.iter().copied()).finish()
    }
    async fn browser_approval(app: &Router, tx: &str, cookie: &str, format: ApprovalFormat) -> Response {
        let mut request = Request::builder().method(Method::POST).uri("/oauth/approve")
            .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded")
            .header(header::COOKIE, cookie).header(header::ORIGIN, ORIGIN);
        if matches!(format, ApprovalFormat::Typed) {
            request = request.header(header::ACCEPT, ATTENDED_BROWSER_TYPE);
        }
        app.clone().oneshot(request.body(Body::from(form(&[("transaction", tx)]))).unwrap())
            .await.unwrap()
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
        let gate = PendingOAuthGate::new(PendingConfig {
            owner_key_file: owner, token_state_file: directory.join("tokens.state"),
            token_generation: GENERATION.into(),
        }, KEY.into(), 18766, 18765, hub.clone(), move |authority| {
            crate::mcp_router(move || Ok(crate::Phone::new_gated(shared.clone(), None, authority.clone())))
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
            ("client_id", client), ("redirect_uri", CALLBACK), ("response_type", "code"),
            ("code_challenge", &challenge), ("code_challenge_method", "S256"),
            ("state", "attended-fixture-state"), ("resource", &resource),
        ]);
        let foreign = crate::oauth::generation_client_id("00000000-0000-4000-8000-000000000002");
        for rejected in ["remote-control", foreign.as_str()] {
            let denied = form(&[("client_id", rejected), ("redirect_uri", CALLBACK),
                ("response_type", "code"), ("code_challenge", &challenge),
                ("code_challenge_method", "S256"), ("state", "denied"), ("resource", &resource)]);
            let response = call(&app, Method::GET, &format!("/oauth/authorize?{denied}")).await;
            assert_eq!(response.status(), StatusCode::BAD_REQUEST);
            assert!(response.headers().get(header::LOCATION).is_none());
        }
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
        assert_eq!(consent["clientId"], client);
        assert_eq!(consent["session"], phone_session);
        assert_eq!(consent["origin"], ORIGIN);
        assert_eq!(consent["resource"], resource);
        assert_eq!(consent["redirectUri"], CALLBACK);
        let tx = consent["transaction"].as_str().unwrap();
        let capability = consent["capability"].as_str().unwrap();
        assert!(browser_cookie == format!("__Host-rc-login={tx}"));
        assert_eq!(browser_approval(&app, tx, &browser_cookie, format).await.status(), StatusCode::OK);
        assert!(oauth.decide_consent(&phone_session, tx, capability, true));
        // The approval request carries no owner key.
        let approved = browser_approval(&app, tx, &browser_cookie, format).await;
        let redirect = match format {
            ApprovalFormat::Form => {
                assert_eq!(approved.status(), StatusCode::SEE_OTHER);
                url::Url::parse(approved.headers()[header::LOCATION].to_str().unwrap()).unwrap()
            }
            ApprovalFormat::Typed => {
                assert_eq!(approved.status(), StatusCode::OK);
                assert_eq!(approved.headers()[header::CONTENT_TYPE], ATTENDED_BROWSER_TYPE);
                assert!(!approved.headers().contains_key(header::LOCATION));
                let body = to_bytes(approved.into_body(), 16384).await.unwrap();
                let result: Value = serde_json::from_slice(&body).unwrap();
                assert_eq!(result["status"], "allow");
                url::Url::parse(result["callback"].as_str().unwrap()).unwrap()
            }
        };
        let mut destination = redirect.clone();
        destination.set_query(None);
        destination.set_fragment(None);
        assert_eq!(destination.as_str(), CALLBACK);
        assert!(redirect.query_pairs().any(|(k, v)| k == "state" && v == "attended-fixture-state"));
        assert!(redirect.query_pairs().any(|(k, v)| k == "iss" && v == ORIGIN));
        let code = redirect.query_pairs().find(|(key, _)| key == "code").unwrap().1.into_owned();
        assert!(!code.is_empty());
        let exchange_code = |claimant: &str| app.clone().oneshot(Request::builder().method(Method::POST).uri("/oauth/token")
            .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded")
            .body(Body::from(form(&[
                ("grant_type", "authorization_code"), ("client_id", claimant), ("code", &code),
                ("code_verifier", &verifier), ("redirect_uri", CALLBACK), ("resource", &resource),
            ]))).unwrap());
        for claimant in [other, foreign.as_str(), "remote-control"] {
            assert_eq!(exchange_code(claimant).await.unwrap().status(), StatusCode::BAD_REQUEST);
        }
        let exchange = exchange_code(client).await.unwrap();
        assert_eq!(exchange.status(), StatusCode::OK);
        let tokens: Value = serde_json::from_slice(&to_bytes(exchange.into_body(), 65536).await.unwrap()).unwrap();
        assert!(tokens["token_type"] == "Bearer");
        let original_refresh = tokens["refresh_token"].as_str().unwrap();
        let access = tokens["access_token"].as_str().unwrap();
        assert!(!access.is_empty());
        assert_eq!(rpc(&app, KEY, "server/discover", json!({})).await.status(), StatusCode::UNAUTHORIZED);
        let discovery = rpc(&app, access, "server/discover", json!({})).await;
        assert_eq!(discovery.status(), StatusCode::OK);
        assert_eq!(reply(discovery).await["result"]["supportedVersions"], json!(["2026-07-28"]));
        let response = rpc(&app, access, "tools/list", json!({})).await;
        assert_eq!(response.status(), StatusCode::OK);
        let listed = &reply(response).await["result"];
        assert_eq!(listed["tools"].as_array().unwrap().iter().filter(|tool| tool["name"] == "mode").count(), 1);
        {
            let _admission = gate.authority.enter().unwrap();
            crate::phone_request(hub.clone(), "/phone/poll".parse().unwrap(),
                json!({"session":phone_session,"command_admission":"ready_foreground"})).unwrap();
        }
        let mode_request = json!({"name":"mode","arguments":{}});
        let response = rpc(&app, access, "tools/call", mode_request.clone()).await;
        assert_eq!(response.status(), StatusCode::OK);
        let called = &reply(response).await["result"];
        assert!(called.get("isError").is_none_or(|value| value == &json!(false)));
        let content = called["content"].as_array().unwrap();
        assert_eq!(content.len(), 1);
        assert!(content[0]["type"] == "text");
        let mode: Value = serde_json::from_str(content[0]["text"].as_str().unwrap()).unwrap();
        assert!(mode["connected"] == true);
        assert!(mode["allowed_modes"] == json!(["termux"]));
        assert_eq!(gate.authority.session().as_deref(), Some(phone_session.as_str()));
        assert!(gate.close(&lease.native_lease, lease.generation));
        assert!(!hub.lock().unwrap().connected());
        // The same bearer must fail through both an
        // already-cloned ready router and the public router after revocation.
        for router in [&old_ready_router, &app] {
            let revoked = rpc(router, access, "tools/call", mode_request.clone()).await;
            assert_eq!(revoked.status(), StatusCode::SERVICE_UNAVAILABLE);
            assert_eq!(revoked.headers()[header::CACHE_CONTROL], "no-store");
        }
        assert!(!oauth.decide_consent(&phone_session, tx, capability, true));
        drop(oauth);
        drop(old_ready_router);
        drop(app);
        let restarted = PendingOAuthGate::new(PendingConfig {
            owner_key_file: directory.join("owner.key"), token_state_file: directory.join("tokens.state"),
            token_generation: GENERATION.into(),
        }, KEY.into(), 18766, 18765, Arc::new(Mutex::new(Hub::default())), |_| Router::new()).unwrap();
        assert_eq!(activate(&restarted), Activation::Ready);
        let restarted_app = restarted.public_router();
        for (claimant, expected) in [(other, StatusCode::BAD_REQUEST), (foreign.as_str(), StatusCode::BAD_REQUEST),
            ("remote-control", StatusCode::BAD_REQUEST), (client, StatusCode::OK), (client, StatusCode::BAD_REQUEST)] {
            let response = restarted_app.clone().oneshot(Request::builder().method(Method::POST).uri("/oauth/token")
                .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded")
                .body(Body::from(form(&[("grant_type", "refresh_token"), ("client_id", claimant),
                    ("refresh_token", original_refresh), ("resource", &resource)]))).unwrap()).await.unwrap();
            assert_eq!(response.status(), expected);
        }
    }).await.expect("attended OAuth to gated MCP and revocation completed within 20 seconds");
}

#[tokio::test]
async fn rotation_rejects_copied_empty_attended_snapshot_and_preserves_it() {
    let (root, gate) = fixture();
    assert_eq!(activate(&gate), Activation::Ready);
    let source = root.path().join(GENERATION);
    let snapshot = std::fs::read(source.join("tokens.state")).unwrap();
    let state: serde_json::Value = serde_json::from_slice(&snapshot).unwrap();
    assert_eq!(state["version"], 3);
    assert_eq!(state["manual_client_id"], MANUAL_CLIENT);
    assert!(state["access"].as_array().unwrap().is_empty());
    assert!(state["refresh"].as_array().unwrap().is_empty());

    let next_generation = "00000000-0000-4000-8000-000000000002";
    let next = root.path().join(next_generation);
    std::fs::create_dir(&next).unwrap();
    std::fs::set_permissions(&next, std::fs::metadata(&source).unwrap().permissions()).unwrap();
    for name in ["owner.key", "tokens.state"] {
        std::fs::copy(source.join(name), next.join(name)).unwrap();
    }
    let rotated = PendingOAuthGate::new(PendingConfig {
        owner_key_file: next.join("owner.key"), token_state_file: next.join("tokens.state"),
        token_generation: next_generation.into(),
    }, KEY.into(), 18766, 18765, Arc::new(Mutex::new(Hub::default())), |_| Router::new()).unwrap();
    assert_eq!(activate(&rotated), Activation::PrepareFailed);
    assert_eq!(std::fs::read(next.join("tokens.state")).unwrap(), snapshot);
}

#[tokio::test(start_paused = true)]
async fn owned_phone_advisory_wait_cannot_block_gate_retirement_or_reuse_old_authority() {
    let (_root, gate) = fixture();
    let lease = gate.lease();
    let pair_key = "b".repeat(64);
    let app = crate::pending_oauth_listener::owned_phone_router(gate.authority.clone(), pair_key.clone());
    let session = gate.authority.hub.lock().unwrap().connect(vec!["android".into()],
        crate::state::AppControlAdmission::Unadmitted, vec![], 0).unwrap();
    let body = serde_json::json!({"session":session["session"],"revision":0}).to_string();
    let request = |key: &str| Request::builder().method(Method::POST).uri("/phone/wait")
        .header("authorization",format!("Bearer {key}")).header("content-type","application/json")
        .body(Body::from(body.clone())).unwrap();
    let unauthorized = app.clone().oneshot(request(KEY)).await.unwrap();
    assert_eq!(unauthorized.status(), StatusCode::UNAUTHORIZED);
    let mut pending = Box::pin(app.clone().oneshot(request(&pair_key)));
    tokio::select! {
        biased;
        _ = &mut pending => panic!("idle wait resolved before close"),
        _ = tokio::task::yield_now() => {}
    }
    // A synchronous gate close would deadlock if the wait retained its guard.
    assert!(gate.close(&lease.native_lease, lease.generation));
    assert_eq!(pending.await.unwrap().status(), StatusCode::SERVICE_UNAVAILABLE);
    assert_eq!(app.oneshot(request(&pair_key)).await.unwrap().status(), StatusCode::SERVICE_UNAVAILABLE);
}
