use crate::oauth::{OAuthConfig, OAuthState};
use axum::{
    Router,
    body::{Body, to_bytes},
    http::{Request, StatusCode, header},
    routing::get,
};
use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use sha2::{Digest, Sha256};
use std::{path::PathBuf, sync::Arc};
use tower::ServiceExt;
const INTERNAL: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
const OWNER: &str = "synthetic-owner-key-for-tests-0123456789";
const ORIGIN: &str = "https://rc.example.com";
const CALLBACK: &str = "https://chatgpt.com/connector_platform_oauth_redirect";
fn setup() -> (tempfile::TempDir, Arc<OAuthState>, Router) {
    let dir = tempfile::tempdir().unwrap();
    write_fixture_owner(dir.path());
    let (state, app) = reopen(dir.path());
    (dir, state, app)
}
fn write_fixture_owner(dir: &std::path::Path) {
    let path = dir.join("owner.key");
    std::fs::write(&path, OWNER).unwrap();
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(dir, std::fs::Permissions::from_mode(0o700)).unwrap();
        std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o600)).unwrap();
    }
}
fn config(dir: &std::path::Path) -> OAuthConfig {
    OAuthConfig {
        public_origin: ORIGIN.into(),
        owner_key_file: dir.join("owner.key"),
        token_state_file: Some(dir.join("oauth-tokens.json")),
    }
}
fn reopen(dir: &std::path::Path) -> (Arc<OAuthState>, Router) {
    let state = OAuthState::new_fixture(config(dir), INTERNAL.into()).unwrap();
    let app = crate::authenticated_mcp(
        Router::new().route("/mcp", get(|| async { "protected" })),
        INTERNAL.into(),
        Some(state.clone()),
    );
    (state, app)
}
fn form(pairs: &[(&str, &str)]) -> String {
    url::form_urlencoded::Serializer::new(String::new())
        .extend_pairs(pairs.iter().copied())
        .finish()
}

const CIMD: &str = "https://chatgpt.com/oauth/client.json";

async fn exchange_for(
    app: &Router,
    client: &str,
    code: &str,
    verifier: &str,
) -> axum::response::Response {
    post(
        app,
        "/oauth/token",
        &[
            ("grant_type", "authorization_code"),
            ("client_id", client),
            ("resource", "https://rc.example.com/mcp"),
            ("code", code),
            ("code_verifier", verifier),
            ("redirect_uri", CALLBACK),
        ],
        None,
    )
    .await
}

async fn refresh_for(app: &Router, client: &str, token: &str) -> axum::response::Response {
    post(
        app,
        "/oauth/token",
        &[
            ("grant_type", "refresh_token"),
            ("client_id", client),
            ("resource", "https://rc.example.com/mcp"),
            ("refresh_token", token),
        ],
        None,
    )
    .await
}

async fn response_json(response: axum::response::Response) -> serde_json::Value {
    serde_json::from_slice(&to_bytes(response.into_body(), 65536).await.unwrap()).unwrap()
}

#[tokio::test]
async fn discovery_advertises_complete_cimd_public_client_without_dcr() {
    let (_dir, _state, app) = setup();
    let get = |path: &'static str| Request::builder().uri(path).body(Body::empty()).unwrap();
    let metadata = response_json(
        app.clone()
            .oneshot(get("/.well-known/oauth-authorization-server"))
            .await
            .unwrap(),
    )
    .await;
    assert_eq!(metadata["issuer"], ORIGIN);
    assert_eq!(metadata["client_id_metadata_document_supported"], true);
    assert_eq!(
        metadata["authorization_response_iss_parameter_supported"],
        true
    );
    assert_eq!(
        metadata["token_endpoint_auth_methods_supported"],
        serde_json::json!(["none"])
    );
    assert_eq!(
        metadata["code_challenge_methods_supported"],
        serde_json::json!(["S256"])
    );
    assert!(metadata.get("registration_endpoint").is_none());
    let resource = response_json(
        app.clone()
            .oneshot(get("/.well-known/oauth-protected-resource/mcp"))
            .await
            .unwrap(),
    )
    .await;
    assert_eq!(
        resource["authorization_servers"],
        serde_json::json!([ORIGIN])
    );
    assert_eq!(resource["resource"], "https://rc.example.com/mcp");
    assert_eq!(
        app.oneshot(get("/oauth/register")).await.unwrap().status(),
        StatusCode::NOT_FOUND
    );
}

#[tokio::test]
async fn each_client_code_is_bound_and_other_client_cannot_consume_it() {
    let (_dir, _state, app) = setup();
    let verifier = "b".repeat(43);
    for (client, other) in [(CIMD, "remote-control"), ("remote-control", CIMD)] {
        let code = code_for(&app, &verifier, client).await;
        assert_eq!(
            exchange_for(&app, other, &code, &verifier).await.status(),
            StatusCode::BAD_REQUEST
        );
        let response = exchange_for(&app, client, &code, &verifier).await;
        assert_eq!(response.status(), StatusCode::OK);
        let tokens = response_json(response).await;
        assert_eq!(
            access(&app, tokens["access_token"].as_str().unwrap()).await,
            StatusCode::OK
        );
        assert_eq!(
            exchange_for(&app, client, &code, &verifier).await.status(),
            StatusCode::BAD_REQUEST
        );
    }
}

#[tokio::test]
async fn cimd_keeps_exact_callback_resource_pkce_and_unknown_client_guards() {
    let (_dir, _state, app) = setup();
    let verifier = "c".repeat(43);
    for (client, callback) in [
        (CIMD, "https://chatgpt.com/connector/oauth/not-registered"),
        (
            CIMD,
            "https://chatgpt.com/connector_platform_oauth_redirect?extra=1",
        ),
        ("https://untrusted.invalid/client.json", CALLBACK),
    ] {
        let query = authorization_query_for(&verifier, callback, client);
        assert_eq!(
            app.clone()
                .oneshot(
                    Request::builder()
                        .uri(format!("/oauth/authorize?{query}"))
                        .body(Body::empty())
                        .unwrap()
                )
                .await
                .unwrap()
                .status(),
            StatusCode::BAD_REQUEST
        );
    }
    let code = code_for(&app, &verifier, CIMD).await;
    assert_eq!(
        exchange_for(&app, CIMD, &code, &"d".repeat(43))
            .await
            .status(),
        StatusCode::BAD_REQUEST
    );
    let code = code_for(&app, &verifier, CIMD).await;
    assert_eq!(
        post(
            &app,
            "/oauth/token",
            &[
                ("grant_type", "authorization_code"),
                ("client_id", CIMD),
                ("resource", "https://other.invalid/mcp"),
                ("code", &code),
                ("code_verifier", &verifier),
                ("redirect_uri", CALLBACK),
            ],
            None
        )
        .await
        .status(),
        StatusCode::BAD_REQUEST
    );
}

#[tokio::test]
async fn client_bound_refresh_rotation_survives_restart_for_both_clients() {
    for (client, other) in [(CIMD, "remote-control"), ("remote-control", CIMD)] {
        let (dir, state, app) = setup();
        let verifier = "e".repeat(43);
        let code = code_for(&app, &verifier, client).await;
        let tokens = response_json(exchange_for(&app, client, &code, &verifier).await).await;
        let raw = std::fs::read(dir.path().join("oauth-tokens.json")).unwrap();
        let snapshot: serde_json::Value = serde_json::from_slice(&raw).unwrap();
        assert_eq!(snapshot["version"], 2);
        for kind in ["access", "refresh"] {
            assert_eq!(snapshot[kind][0]["client_id"], client);
        }
        let raw = String::from_utf8(raw).unwrap();
        assert!(!raw.contains(OWNER));
        assert!(!raw.contains(tokens["access_token"].as_str().unwrap()));
        assert!(!raw.contains(tokens["refresh_token"].as_str().unwrap()));
        drop(app);
        drop(state);
        let (state, app) = reopen(dir.path());
        let old = tokens["refresh_token"].as_str().unwrap();
        assert_eq!(
            refresh_for(&app, other, old).await.status(),
            StatusCode::BAD_REQUEST
        );
        assert_eq!(
            access(&app, tokens["access_token"].as_str().unwrap()).await,
            StatusCode::OK
        );
        let rotated = refresh_for(&app, client, old).await;
        assert_eq!(rotated.status(), StatusCode::OK);
        let rotated = response_json(rotated).await;
        drop(app);
        drop(state);
        let (_state, app) = reopen(dir.path());
        assert_eq!(
            refresh_for(&app, client, old).await.status(),
            StatusCode::BAD_REQUEST
        );
        let new = rotated["refresh_token"].as_str().unwrap();
        assert_eq!(
            refresh_for(&app, other, new).await.status(),
            StatusCode::BAD_REQUEST
        );
        assert_eq!(
            refresh_for(&app, client, new).await.status(),
            StatusCode::OK
        );
    }
}

#[tokio::test]
async fn strict_v1_migration_preserves_hashes_expirations_and_legacy_client_only() {
    let (dir, state, app) = setup();
    let tokens = issue(&app).await;
    drop(app);
    drop(state);
    let path = dir.path().join("oauth-tokens.json");
    let mut old: serde_json::Value =
        serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap();
    old["version"] = 1.into();
    for kind in ["access", "refresh"] {
        for row in old[kind].as_array_mut().unwrap() {
            row.as_object_mut().unwrap().remove("client_id");
        }
    }
    std::fs::write(&path, serde_json::to_vec(&old).unwrap()).unwrap();
    let (_state, app) = reopen(dir.path());
    let migrated: serde_json::Value =
        serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap();
    assert_eq!(migrated["version"], 2);
    assert_eq!(migrated["origin"], old["origin"]);
    assert_eq!(migrated["owner_hash"], old["owner_hash"]);
    for kind in ["access", "refresh"] {
        assert_eq!(migrated[kind][0]["hash"], old[kind][0]["hash"]);
        assert_eq!(migrated[kind][0]["expires"], old[kind][0]["expires"]);
        assert_eq!(migrated[kind][0]["client_id"], "remote-control");
    }
    assert_eq!(
        access(&app, tokens["access_token"].as_str().unwrap()).await,
        StatusCode::OK
    );
    let old_refresh = tokens["refresh_token"].as_str().unwrap();
    assert_eq!(
        refresh_for(&app, CIMD, old_refresh).await.status(),
        StatusCode::BAD_REQUEST
    );
    assert_eq!(refresh(&app, old_refresh).await.status(), StatusCode::OK);
}

#[tokio::test]
async fn ambiguous_versions_or_client_records_preserve_file_and_fail_closed() {
    let (dir, state, app) = setup();
    issue(&app).await;
    drop(app);
    drop(state);
    let path = dir.path().join("oauth-tokens.json");
    let original: serde_json::Value =
        serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap();
    for case in [
        "v1_client_field",
        "v2_missing",
        "v2_null",
        "v2_unknown",
        "v2_duplicate",
        "v1_duplicate",
        "v1_owner",
    ] {
        let mut data = original.clone();
        match case {
            "v1_client_field" => data["version"] = 1.into(),
            "v2_missing" => {
                data["refresh"][0]
                    .as_object_mut()
                    .unwrap()
                    .remove("client_id");
            }
            "v2_null" => data["refresh"][0]["client_id"] = serde_json::Value::Null,
            "v2_unknown" => {
                data["refresh"][0]["client_id"] = "https://other.invalid/client.json".into()
            }
            "v1_duplicate" | "v1_owner" => {
                data["version"] = 1.into();
                for kind in ["access", "refresh"] {
                    for row in data[kind].as_array_mut().unwrap() {
                        row.as_object_mut().unwrap().remove("client_id");
                    }
                }
                if case == "v1_owner" {
                    data["owner_hash"] = "different".into();
                } else {
                    let duplicate = data["refresh"][0].clone();
                    data["refresh"].as_array_mut().unwrap().push(duplicate);
                }
            }
            _ => {}
        }
        let mut raw = serde_json::to_string(&data).unwrap();
        if case == "v2_duplicate" {
            raw = raw.replacen(
                "\"client_id\":\"remote-control\"",
                "\"client_id\":\"remote-control\",\"client_id\":\"remote-control\"",
                1,
            );
        }
        std::fs::write(&path, raw.as_bytes()).unwrap();
        assert!(
            OAuthState::new_fixture(config(dir.path()), INTERNAL.into()).is_err(),
            "{case}"
        );
        assert_eq!(std::fs::read(&path).unwrap(), raw.as_bytes(), "{case}");
    }
}
async fn post(
    app: &Router,
    path: &str,
    pairs: &[(&str, &str)],
    cookie: Option<&str>,
) -> axum::response::Response {
    post_with_origin(app, path, pairs, cookie, Some(ORIGIN)).await
}
async fn post_with_origin(
    app: &Router,
    path: &str,
    pairs: &[(&str, &str)],
    cookie: Option<&str>,
    origin: Option<&str>,
) -> axum::response::Response {
    let mut b = Request::builder()
        .method("POST")
        .uri(path)
        .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded");
    if let Some(origin) = origin {
        b = b.header(header::ORIGIN, origin);
    }
    if let Some(c) = cookie {
        b = b.header(header::COOKIE, c);
    }
    app.clone()
        .oneshot(b.body(Body::from(form(pairs))).unwrap())
        .await
        .unwrap()
}
fn authorization_query(verifier: &str, callback: &str) -> String {
    authorization_query_for(verifier, callback, "remote-control")
}
fn authorization_query_for(verifier: &str, callback: &str, client_id: &str) -> String {
    let challenge = URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes()));
    form(&[
        ("client_id", client_id),
        ("redirect_uri", callback),
        ("response_type", "code"),
        ("code_challenge", &challenge),
        ("code_challenge_method", "S256"),
        ("state", "client-state"),
        ("resource", "https://rc.example.com/mcp"),
        ("scope", "remote-control"),
    ])
}
async fn begin(app: &Router, verifier: &str) -> (String, String) {
    begin_for(app, verifier, "remote-control").await
}
async fn begin_for(app: &Router, verifier: &str, client_id: &str) -> (String, String) {
    let query = authorization_query_for(verifier, CALLBACK, client_id);
    let r = app
        .clone()
        .oneshot(
            Request::builder()
                .uri(format!("/oauth/authorize?{query}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(r.status(), StatusCode::OK);
    // Fetch's append-Origin algorithm sends null for form POSTs under no-referrer.
    // Keep query values out of Referer while allowing the exact HTTPS Origin below.
    assert_eq!(r.headers()[header::REFERRER_POLICY], "strict-origin");
    assert_eq!(r.headers()[header::CACHE_CONTROL], "no-store");
    assert_eq!(
        r.headers()[header::CONTENT_SECURITY_POLICY]
            .to_str()
            .unwrap(),
        format!(
            "default-src 'none'; form-action 'self' {CALLBACK}; frame-ancestors 'none'; base-uri 'none'"
        )
    );
    let cookie = r.headers()[header::SET_COOKIE]
        .to_str()
        .unwrap()
        .split(';')
        .next()
        .unwrap()
        .to_string();
    let id = cookie.split_once('=').unwrap().1.to_string();
    (cookie, id)
}
async fn code(app: &Router, verifier: &str) -> String {
    code_for(app, verifier, "remote-control").await
}
async fn code_for(app: &Router, verifier: &str, client_id: &str) -> String {
    let (c, id) = begin_for(app, verifier, client_id).await;
    let r = post(
        app,
        "/oauth/approve",
        &[("transaction", &id), ("owner_key", OWNER)],
        Some(&c),
    )
    .await;
    assert_eq!(r.status(), StatusCode::SEE_OTHER);
    let u = url::Url::parse(r.headers()[header::LOCATION].to_str().unwrap()).unwrap();
    assert!(u.query_pairs().any(|(k, v)| k == "iss" && v == ORIGIN));
    assert!(
        u.query_pairs()
            .any(|(k, v)| k == "state" && v == "client-state")
    );
    u.query_pairs()
        .find(|(k, _)| k == "code")
        .unwrap()
        .1
        .to_string()
}
#[tokio::test]
async fn owner_pkce_token_and_rotating_refresh_flow() {
    let (_d, _s, app) = setup();
    let verifier = "a".repeat(43);
    let code = code(&app, &verifier).await;
    let params = [
        ("grant_type", "authorization_code"),
        ("client_id", "remote-control"),
        ("resource", "https://rc.example.com/mcp"),
        ("code", &code),
        ("code_verifier", &verifier),
        ("redirect_uri", CALLBACK),
    ];
    let r = post(&app, "/oauth/token", &params, None).await;
    assert_eq!(r.status(), StatusCode::OK);
    let tokens: serde_json::Value =
        serde_json::from_slice(&to_bytes(r.into_body(), 65536).await.unwrap()).unwrap();
    let r = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/mcp")
                .header(
                    header::AUTHORIZATION,
                    format!("Bearer {}", tokens["access_token"].as_str().unwrap()),
                )
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(r.status(), StatusCode::OK);
    assert_eq!(
        post(&app, "/oauth/token", &params, None).await.status(),
        StatusCode::BAD_REQUEST
    );
    let refresh = [
        ("grant_type", "refresh_token"),
        ("client_id", "remote-control"),
        ("resource", "https://rc.example.com/mcp"),
        ("refresh_token", tokens["refresh_token"].as_str().unwrap()),
    ];
    assert_eq!(
        post(&app, "/oauth/token", &refresh, None).await.status(),
        StatusCode::OK
    );
    assert_eq!(
        post(&app, "/oauth/token", &refresh, None).await.status(),
        StatusCode::BAD_REQUEST
    );
}
#[tokio::test]
async fn anonymous_internal_key_and_unknown_tokens_rejected() {
    let (_d, _s, app) = setup();
    for key in [None, Some(INTERNAL), Some("unknown")] {
        let mut r = Request::builder().uri("/mcp");
        if let Some(k) = key {
            r = r.header(header::AUTHORIZATION, format!("Bearer {k}"));
        }
        let response = app
            .clone()
            .oneshot(r.body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
        assert!(response.headers().contains_key(header::WWW_AUTHENTICATE));
    }
}
#[tokio::test]
async fn wrong_owner_and_missing_csrf_cookie_rejected() {
    let (_d, _s, app) = setup();
    let v = "a".repeat(43);
    let (c, id) = begin(&app, &v).await;
    assert_eq!(
        post(
            &app,
            "/oauth/approve",
            &[("transaction", &id), ("owner_key", OWNER)],
            None
        )
        .await
        .status(),
        StatusCode::BAD_REQUEST
    );
    assert_eq!(
        post(
            &app,
            "/oauth/approve",
            &[("transaction", &id), ("owner_key", "wrong")],
            Some(&c)
        )
        .await
        .status(),
        StatusCode::UNAUTHORIZED
    );
    assert_eq!(
        post(
            &app,
            "/oauth/approve",
            &[("transaction", &id), ("owner_key", OWNER)],
            Some(&c)
        )
        .await
        .status(),
        StatusCode::BAD_REQUEST
    );
}
#[tokio::test]
async fn browser_form_origin_and_cookie_guards_remain_strict() {
    let (_dir, _state, app) = setup();
    let (cookie, transaction) = begin(&app, &"a".repeat(43)).await;
    let params = [("transaction", transaction.as_str()), ("owner_key", OWNER)];
    for origin in [
        None,
        Some("null"),
        Some("https://other.example"),
        Some("https://rc.example.com.evil.example"),
    ] {
        assert_eq!(
            post_with_origin(&app, "/oauth/approve", &params, Some(&cookie), origin)
                .await
                .status(),
            StatusCode::BAD_REQUEST
        );
    }
    assert_eq!(
        post(
            &app,
            "/oauth/approve",
            &params,
            Some("__Host-rc-login=wrong-transaction")
        )
        .await
        .status(),
        StatusCode::BAD_REQUEST
    );
    // Rejected CSRF attempts neither authorize nor consume the valid pending consent.
    assert_eq!(
        post(&app, "/oauth/approve", &params, Some(&cookie))
            .await
            .status(),
        StatusCode::SEE_OTHER
    );
}
#[tokio::test]
async fn authorization_rejects_every_non_exact_callback() {
    let (_dir, _state, app) = setup();
    for callback in [
        "https://evil.example/connector_platform_oauth_redirect",
        "http://chatgpt.com/connector_platform_oauth_redirect",
        "https://chatgpt.com/another-path",
        "https://chatgpt.com/connector_platform_oauth_redirect/extra",
        "https://chatgpt.com/connector_platform_oauth_redirect?extra=1",
        "https://chatgpt.com/connector_platform_oauth_redirect#fragment",
    ] {
        let query = authorization_query(&"a".repeat(43), callback);
        let response = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri(format!("/oauth/authorize?{query}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_local_error(&response, StatusCode::BAD_REQUEST);
        assert!(!response.headers().contains_key(header::SET_COOKIE));
    }
}
#[tokio::test]
async fn wrong_verifier_audience_and_redirect_rejected() {
    let (_d, _s, app) = setup();
    let v = "a".repeat(43);
    for failure in ["verifier", "audience", "redirect"] {
        let c = code(&app, &v).await;
        let wrong = "b".repeat(43);
        let params = [
            ("grant_type", "authorization_code"),
            ("client_id", "remote-control"),
            (
                "resource",
                if failure == "audience" {
                    "https://other.example/mcp"
                } else {
                    "https://rc.example.com/mcp"
                },
            ),
            ("code", &c),
            (
                "code_verifier",
                if failure == "verifier" { &wrong } else { &v },
            ),
            (
                "redirect_uri",
                if failure == "redirect" {
                    "https://evil.example/"
                } else {
                    CALLBACK
                },
            ),
        ];
        assert_eq!(
            post(&app, "/oauth/token", &params, None).await.status(),
            StatusCode::BAD_REQUEST
        );
    }
}
#[test]
fn rejects_non_https_or_non_origin_issuer() {
    for origin in [
        "http://rc.example.com",
        "https://rc.example.com/",
        "https://rc.example.com/path",
        "https://user@rc.example.com",
        "https://rc.example.com?x=y",
        "https://rc.example.com\n",
        "https://rc.exa\tmple.com",
    ] {
        assert!(
            OAuthConfig {
                public_origin: origin.into(),
                owner_key_file: PathBuf::new(),
                token_state_file: None,
            }
            .validate()
            .is_err()
        );
    }
}

async fn issue(app: &Router) -> serde_json::Value {
    let verifier = "a".repeat(43);
    let code = code(app, &verifier).await;
    let response = post(
        app,
        "/oauth/token",
        &[
            ("grant_type", "authorization_code"),
            ("client_id", "remote-control"),
            ("resource", "https://rc.example.com/mcp"),
            ("code", &code),
            ("code_verifier", &verifier),
            ("redirect_uri", CALLBACK),
        ],
        None,
    )
    .await;
    assert_eq!(response.status(), StatusCode::OK);
    serde_json::from_slice(&to_bytes(response.into_body(), 65536).await.unwrap()).unwrap()
}
async fn refresh(app: &Router, value: &str) -> axum::response::Response {
    post(
        app,
        "/oauth/token",
        &[
            ("grant_type", "refresh_token"),
            ("client_id", "remote-control"),
            ("resource", "https://rc.example.com/mcp"),
            ("refresh_token", value),
        ],
        None,
    )
    .await
}
async fn access(app: &Router, value: &str) -> StatusCode {
    app.clone()
        .oneshot(
            Request::builder()
                .uri("/mcp")
                .header(header::AUTHORIZATION, format!("Bearer {value}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap()
        .status()
}
#[tokio::test]
async fn tokens_and_refresh_rotation_survive_restart_without_plaintext_storage() {
    let (dir, state, app) = setup();
    let tokens = issue(&app).await;
    let original = std::fs::read_to_string(dir.path().join("oauth-tokens.json")).unwrap();
    for field in ["access_token", "refresh_token"] {
        assert!(!original.contains(tokens[field].as_str().unwrap()));
    }
    assert!(!original.contains(OWNER));
    assert!(
        OAuthState::new(config(dir.path()), "other".into()).is_err(),
        "exclusive state lock"
    );
    drop(app);
    drop(state);
    let (state, app) = reopen(dir.path());
    assert_eq!(
        access(&app, tokens["access_token"].as_str().unwrap()).await,
        StatusCode::OK
    );
    assert_eq!(
        std::fs::read_to_string(dir.path().join("oauth-tokens.json")).unwrap(),
        original,
        "reload must not extend expiration"
    );
    let response = refresh(&app, tokens["refresh_token"].as_str().unwrap()).await;
    assert_eq!(response.status(), StatusCode::OK);
    let rotated: serde_json::Value =
        serde_json::from_slice(&to_bytes(response.into_body(), 65536).await.unwrap()).unwrap();
    drop(app);
    drop(state);
    let (_state, app) = reopen(dir.path());
    assert_eq!(
        refresh(&app, tokens["refresh_token"].as_str().unwrap())
            .await
            .status(),
        StatusCode::BAD_REQUEST
    );
    assert_eq!(
        access(&app, rotated["access_token"].as_str().unwrap()).await,
        StatusCode::OK
    );
    assert_eq!(
        refresh(&app, rotated["refresh_token"].as_str().unwrap())
            .await
            .status(),
        StatusCode::OK
    );
}
#[tokio::test]
async fn expired_durable_tokens_remain_expired_after_restart() {
    let (dir, state, app) = setup();
    let tokens = issue(&app).await;
    drop(app);
    drop(state);
    let path = dir.path().join("oauth-tokens.json");
    let mut snapshot: serde_json::Value =
        serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap();
    for field in ["access", "refresh"] {
        snapshot[field][0]["expires"] = 1.into();
    }
    std::fs::write(&path, serde_json::to_vec(&snapshot).unwrap()).unwrap();
    let (_state, app) = reopen(dir.path());
    assert_eq!(
        access(&app, tokens["access_token"].as_str().unwrap()).await,
        StatusCode::UNAUTHORIZED
    );
    assert_eq!(
        refresh(&app, tokens["refresh_token"].as_str().unwrap())
            .await
            .status(),
        StatusCode::BAD_REQUEST
    );
}
#[tokio::test]
async fn malformed_unsafe_and_mismatched_state_is_preserved_and_rejected() {
    use std::os::unix::fs::{PermissionsExt, symlink};
    let (dir, state, app) = setup();
    issue(&app).await;
    drop(app);
    drop(state);
    let path = dir.path().join("oauth-tokens.json");
    let original = std::fs::read(&path).unwrap();
    for failure in [
        "corrupt",
        "version",
        "origin",
        "owner",
        "hash",
        "duplicate",
        "future",
        "limit",
    ] {
        let mut data: serde_json::Value = serde_json::from_slice(&original).unwrap();
        match failure {
            "version" => data["version"] = 99.into(),
            "origin" => data["origin"] = "https://other.example".into(),
            "owner" => data["owner_hash"] = "wrong-owner".into(),
            "hash" => data["access"][0]["hash"] = "not-a-digest".into(),
            "duplicate" => {
                let entry = data["refresh"][0].clone();
                data["refresh"].as_array_mut().unwrap().push(entry);
            }
            "future" => data["access"][0]["expires"] = u64::MAX.into(),
            "limit" => {
                data["refresh"] = serde_json::Value::Array(vec![data["refresh"][0].clone(); 1025])
            }
            _ => {}
        }
        let bytes = if failure == "corrupt" {
            b"invalid-json synthetic-secret".to_vec()
        } else {
            serde_json::to_vec(&data).unwrap()
        };
        std::fs::write(&path, &bytes).unwrap();
        let result = OAuthState::new(config(dir.path()), "other".into());
        assert!(result.is_err(), "{failure}");
        assert!(
            !result
                .err()
                .unwrap()
                .to_string()
                .contains("synthetic-secret")
        );
        assert_eq!(std::fs::read(&path).unwrap(), bytes);
    }
    std::fs::write(&path, &original).unwrap();
    std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o644)).unwrap();
    assert!(OAuthState::new(config(dir.path()), "other".into()).is_err());
    std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o600)).unwrap();
    let target = dir.path().join("preserved.json");
    std::fs::rename(&path, &target).unwrap();
    symlink(&target, &path).unwrap();
    assert!(OAuthState::new(config(dir.path()), "other".into()).is_err());
    assert_eq!(std::fs::read(&target).unwrap(), original);
    std::fs::remove_file(&path).unwrap();
    std::fs::rename(&target, &path).unwrap();
    std::fs::set_permissions(dir.path(), std::fs::Permissions::from_mode(0o755)).unwrap();
    assert!(OAuthState::new(config(dir.path()), "other".into()).is_err());
    std::fs::set_permissions(dir.path(), std::fs::Permissions::from_mode(0o700)).unwrap();
}
#[tokio::test]
async fn refresh_write_failure_issues_nothing_and_fails_closed_until_restart() {
    use std::os::unix::fs::MetadataExt;
    let (dir, state, app) = setup();
    let tokens = issue(&app).await;
    let path = dir.path().join("oauth-tokens.json");
    let original = std::fs::read(&path).unwrap();
    assert_eq!(std::fs::metadata(&path).unwrap().mode() & 0o777, 0o600);
    // Make storage unavailable without modifying its committed contents. Unlike
    // chmod, this also exercises failure under a container with DAC override.
    let offline = tempfile::tempdir_in(dir.path().parent().unwrap()).unwrap();
    let moved = offline.path().join("state");
    std::fs::rename(dir.path(), &moved).unwrap();
    let response = refresh(&app, tokens["refresh_token"].as_str().unwrap()).await;
    std::fs::rename(&moved, dir.path()).unwrap();
    assert_eq!(response.status(), StatusCode::BAD_REQUEST);
    let result: serde_json::Value =
        serde_json::from_slice(&to_bytes(response.into_body(), 65536).await.unwrap()).unwrap();
    assert_eq!(
        result,
        serde_json::json!({"error": "temporarily_unavailable"})
    );
    assert_eq!(std::fs::read(&path).unwrap(), original);
    assert_eq!(
        access(&app, tokens["access_token"].as_str().unwrap()).await,
        StatusCode::UNAUTHORIZED
    );
    drop(app);
    drop(state);
    let (_state, app) = reopen(dir.path());
    // The failed refresh never consumed the durable input or issued replacements.
    assert_eq!(
        refresh(&app, tokens["refresh_token"].as_str().unwrap())
            .await
            .status(),
        StatusCode::OK
    );
}

#[test]
fn default_state_path_and_private_lock_guards() {
    use std::os::unix::fs::{PermissionsExt, symlink};
    let (dir, state, app) = setup();
    drop(app);
    drop(state);
    let mut cfg = config(dir.path());
    cfg.token_state_file = None;
    let state = OAuthState::new(cfg.clone(), "origin".into()).unwrap();
    drop(state);
    let path = dir.path().join("oauth-tokens.json");
    let lock = dir.path().join("oauth-tokens.json.lock");
    let bytes = std::fs::read(&path).unwrap();
    std::fs::set_permissions(&lock, std::fs::Permissions::from_mode(0o644)).unwrap();
    assert!(OAuthState::new(cfg.clone(), "origin".into()).is_err());
    std::fs::set_permissions(&lock, std::fs::Permissions::from_mode(0o600)).unwrap();
    let alias = dir.path().join("alias");
    std::fs::hard_link(&path, &alias).unwrap();
    assert!(OAuthState::new(cfg.clone(), "origin".into()).is_err());
    std::fs::remove_file(&alias).unwrap();
    std::fs::remove_file(&lock).unwrap();
    symlink(&path, &lock).unwrap();
    assert!(OAuthState::new(cfg, "origin".into()).is_err());
    assert_eq!(std::fs::read(&path).unwrap(), bytes);
}

#[tokio::test]
async fn externally_corrupted_live_state_is_not_overwritten() {
    let (dir, _state, app) = setup();
    let tokens = issue(&app).await;
    let path = dir.path().join("oauth-tokens.json");
    let bytes = b"malformed-external-state";
    std::fs::write(&path, bytes).unwrap();
    let response = refresh(&app, tokens["refresh_token"].as_str().unwrap()).await;
    assert_eq!(response.status(), StatusCode::BAD_REQUEST);
    assert_eq!(std::fs::read(&path).unwrap(), bytes);
    assert_eq!(
        access(&app, tokens["access_token"].as_str().unwrap()).await,
        StatusCode::UNAUTHORIZED
    );
}

#[test]
fn explicit_native_config_has_no_missing_or_malformed_static_fallback() {
    use crate::bridge_auth::BridgeAuthConfig;
    for json in [
        "null",
        "{}",
        r#"{"mode":"unknown"}"#,
        r#"{"mode":"static","publicOrigin":"https://rc.example.com"}"#,
        r#"{"mode":"static","mode":"cloudflare_oauth"}"#,
        r#"{"mode":"cloudflare_oauth"}"#,
        r#"{"mode":"cloudflare_oauth","publicOrigin":"https://rc.example.com","ownerKeyFile":"/private/owner.key"}"#,
        r#"{"mode":"cloudflare_oauth","publicOrigin":"https://rc.example.com","ownerKeyFile":"/private/owner.key","tokenStateFile":"/private/state.json","clientSecret":"synthetic-private-value"}"#,
    ] {
        let result = BridgeAuthConfig::from_json(json);
        assert!(result.is_err());
        assert!(
            !result
                .err()
                .unwrap()
                .to_string()
                .contains("synthetic-private-value")
        );
    }
    assert!(BridgeAuthConfig::from_json(&" ".repeat(16385)).is_err());
    assert!(
        BridgeAuthConfig::from_json(r#"{"mode":"static"}"#)
            .unwrap()
            .prepare(INTERNAL)
            .unwrap()
            .is_none()
    );
    assert!(
        BridgeAuthConfig::from_json(r#"{"mode":"static"}"#)
            .unwrap()
            .prepare("invalid")
            .is_err()
    );
}

fn native_config(dir: &std::path::Path) -> crate::bridge_auth::BridgeAuthConfig {
    crate::bridge_auth::BridgeAuthConfig::from_json(
        &serde_json::json!({
            "mode": "cloudflare_oauth", "publicOrigin": ORIGIN,
            "ownerKeyFile": dir.join("owner.key"),
            "tokenStateFile": dir.join("oauth-tokens.json"),
        })
        .to_string(),
    )
    .unwrap()
}

#[tokio::test]
async fn native_preparation_fails_locked_or_corrupt_and_releases_on_shutdown() {
    let (dir, state, app) = setup();
    assert!(native_config(dir.path()).prepare(INTERNAL).is_err());
    drop(app);
    drop(state);
    let prepared = native_config(dir.path())
        .prepare(INTERNAL)
        .unwrap()
        .unwrap();
    assert!(native_config(dir.path()).prepare(INTERNAL).is_err());
    drop(prepared);
    let path = dir.path().join("oauth-tokens.json");
    std::fs::write(&path, b"synthetic-corrupt-state").unwrap();
    assert!(native_config(dir.path()).prepare(INTERNAL).is_err());
    assert_eq!(std::fs::read(&path).unwrap(), b"synthetic-corrupt-state");
    assert!(
        native_config(std::path::Path::new("relative"))
            .prepare(INTERNAL)
            .is_err()
    );
}

#[tokio::test]
async fn static_auth_keeps_existing_key_and_has_no_oauth_login_routes() {
    let app = crate::authenticated_mcp(
        Router::new().route("/mcp", get(|| async { "protected" })),
        INTERNAL.into(),
        None,
    );
    assert_eq!(access(&app, INTERNAL).await, StatusCode::OK);
    assert_eq!(access(&app, OWNER).await, StatusCode::UNAUTHORIZED);
    assert_eq!(
        access(&app, &"b".repeat(64)).await,
        StatusCode::UNAUTHORIZED
    );
    for path in [
        "/oauth/authorize",
        "/.well-known/oauth-authorization-server",
    ] {
        let result = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri(path)
                    .header(header::AUTHORIZATION, format!("Bearer {INTERNAL}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(result.status(), StatusCode::NOT_FOUND);
    }
}

#[tokio::test]
async fn oauth_discovery_describes_public_pkce_client_and_no_pair_or_health_routes() {
    let (_dir, _state, app) = setup();
    for (path, expected) in [
        ("/.well-known/oauth-protected-resource/mcp", "resource"),
        ("/.well-known/oauth-authorization-server", "issuer"),
    ] {
        let response = app
            .clone()
            .oneshot(Request::builder().uri(path).body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::OK);
        let value: serde_json::Value =
            serde_json::from_slice(&to_bytes(response.into_body(), 65536).await.unwrap()).unwrap();
        if expected == "resource" {
            assert_eq!(value[expected], format!("{ORIGIN}/mcp"));
        } else {
            assert_eq!(value[expected], ORIGIN);
            assert_eq!(
                value["token_endpoint_auth_methods_supported"],
                serde_json::json!(["none"])
            );
            assert_eq!(
                value["code_challenge_methods_supported"],
                serde_json::json!(["S256"])
            );
        }
    }
    for path in ["/health", "/phone/session"] {
        let response = app
            .clone()
            .oneshot(Request::builder().uri(path).body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_ne!(response.status(), StatusCode::OK);
    }
    for key in [OWNER, INTERNAL, &"b".repeat(64)] {
        assert_eq!(access(&app, key).await, StatusCode::UNAUTHORIZED);
    }
}

#[tokio::test]
async fn exact_client_resource_scope_and_pkce_are_required_before_owner_login() {
    let (_dir, _state, app) = setup();
    let valid = authorization_query(&"a".repeat(43), CALLBACK);
    for (field, invalid) in [
        ("client_id", "other-client"),
        ("resource", "https://other.example/mcp"),
        ("scope", "other-scope"),
        ("code_challenge_method", "plain"),
        ("state", ""),
        ("response_type", "token"),
    ] {
        let mut pairs: Vec<(String, String)> = url::form_urlencoded::parse(valid.as_bytes())
            .into_owned()
            .collect();
        pairs.iter_mut().find(|(key, _)| key == field).unwrap().1 = invalid.into();
        let query = url::form_urlencoded::Serializer::new(String::new())
            .extend_pairs(pairs)
            .finish();
        let response = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri(format!("/oauth/authorize?{query}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        if matches!(field, "client_id" | "state") {
            assert_local_error(&response, StatusCode::BAD_REQUEST);
        } else {
            let expected = match field {
                "scope" => "invalid_scope",
                "response_type" => "unsupported_response_type",
                _ => "invalid_request",
            };
            assert_authorization_error(&response, expected, "client-state");
        }
        assert!(!response.headers().contains_key(header::SET_COOKIE));
    }
}

#[test]
fn owner_file_rejects_links_non_regular_or_non_private_and_preserves_state() {
    use std::os::unix::fs::{PermissionsExt, symlink};
    let (dir, state, app) = setup();
    drop(app);
    drop(state);
    let owner = dir.path().join("owner.key");
    let target = dir.path().join("preserved-owner.key");
    let state_path = dir.path().join("oauth-tokens.json");
    let original = std::fs::read(&state_path).unwrap();
    std::fs::rename(&owner, &target).unwrap();
    symlink(&target, &owner).unwrap();
    assert!(native_config(dir.path()).prepare(INTERNAL).is_err());
    std::fs::remove_file(&owner).unwrap();
    std::fs::hard_link(&target, &owner).unwrap();
    assert!(native_config(dir.path()).prepare(INTERNAL).is_err());
    std::fs::remove_file(&owner).unwrap();
    std::fs::create_dir(&owner).unwrap();
    assert!(native_config(dir.path()).prepare(INTERNAL).is_err());
    std::fs::remove_dir(&owner).unwrap();
    std::fs::rename(&target, &owner).unwrap();
    std::fs::set_permissions(&owner, std::fs::Permissions::from_mode(0o644)).unwrap();
    assert!(native_config(dir.path()).prepare(INTERNAL).is_err());
    std::fs::set_permissions(&owner, std::fs::Permissions::from_mode(0o600)).unwrap();
    std::fs::write(&owner, "x".repeat(1025)).unwrap();
    assert!(native_config(dir.path()).prepare(INTERNAL).is_err());
    assert_eq!(std::fs::read(&state_path).unwrap(), original);
}

#[test]
fn owner_rotation_requires_explicit_fresh_state_and_preserves_old_hashes() {
    let (dir, state, app) = setup();
    drop(app);
    drop(state);
    let path = dir.path().join("oauth-tokens.json");
    let before = std::fs::read(&path).unwrap();
    std::fs::write(
        dir.path().join("owner.key"),
        "rotated-synthetic-owner-key-0123456789",
    )
    .unwrap();
    assert!(native_config(dir.path()).prepare(INTERNAL).is_err());
    assert_eq!(std::fs::read(&path).unwrap(), before);
    let fresh = crate::bridge_auth::BridgeAuthConfig::from_json(
        &serde_json::json!({
            "mode": "cloudflare_oauth", "publicOrigin": ORIGIN,
            "ownerKeyFile": dir.path().join("owner.key"),
            "tokenStateFile": dir.path().join("explicit-new-state.json"),
        })
        .to_string(),
    )
    .unwrap();
    assert!(fresh.prepare(INTERNAL).unwrap().is_some());
    assert_eq!(std::fs::read(&path).unwrap(), before);
}

fn assert_local_error(response: &axum::response::Response, status: StatusCode) {
    assert_eq!(response.status(), status);
    assert!(!response.headers().contains_key(header::LOCATION));
    assert!(!response.headers().contains_key(header::SET_COOKIE));
}

fn assert_authorization_error(response: &axum::response::Response, error: &str, state: &str) {
    assert_eq!(response.status(), StatusCode::SEE_OTHER);
    assert_eq!(response.headers()[header::CACHE_CONTROL], "no-store");
    assert!(!response.headers().contains_key(header::SET_COOKIE));
    let mut callback =
        url::Url::parse(response.headers()[header::LOCATION].to_str().unwrap()).unwrap();
    let pairs: Vec<(String, String)> = callback.query_pairs().into_owned().collect();
    // Exact keys, no code/tokens, no duplicate or unencoded state parameters.
    assert_eq!(
        pairs,
        vec![
            ("error".into(), error.into()),
            ("state".into(), state.into()),
            ("iss".into(), ORIGIN.into()),
        ]
    );
    callback.set_query(None);
    assert_eq!(callback.as_str(), CALLBACK);
}

async fn authorization_request(app: &Router, query: &str) -> axum::response::Response {
    app.clone()
        .oneshot(
            Request::builder()
                .uri(format!("/oauth/authorize?{query}"))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap()
}

#[tokio::test]
async fn trusted_authorization_errors_preserve_encoded_state_and_issuer_for_both_clients() {
    let state = "state &plus+percent%=fragment# slash/ unicode-é";
    for client in ["remote-control", CIMD] {
        let (dir, _state, app) = setup();
        let initial_tokens = std::fs::read(dir.path().join("oauth-tokens.json")).unwrap();
        for (field, value, expected) in [
            ("response_type", "token", "unsupported_response_type"),
            ("scope", "other-scope", "invalid_scope"),
            ("resource", "https://other.example/mcp", "invalid_request"),
            ("code_challenge_method", "plain", "invalid_request"),
            ("code_challenge", "short", "invalid_request"),
            (
                "code_challenge",
                "!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!",
                "invalid_request",
            ),
        ] {
            let valid = authorization_query_for(&"a".repeat(43), CALLBACK, client);
            let pairs: Vec<(String, String)> = url::form_urlencoded::parse(valid.as_bytes())
                .into_owned()
                .map(|(k, v)| {
                    let v = if k == field {
                        value.into()
                    } else if k == "state" {
                        state.into()
                    } else {
                        v
                    };
                    (k, v)
                })
                .collect();
            let query = url::form_urlencoded::Serializer::new(String::new())
                .extend_pairs(pairs)
                .finish();
            let response = authorization_request(&app, &query).await;
            assert_authorization_error(&response, expected, state);
            assert_eq!(std::fs::read(dir.path().join("oauth-tokens.json")).unwrap(), initial_tokens);
        }
        // Rejected requests must not prevent a subsequent valid consent/token flow.
        let verifier = "b".repeat(43);
        let code = code_for(&app, &verifier, client).await;
        assert_eq!(
            exchange_for(&app, client, &code, &verifier).await.status(),
            StatusCode::OK
        );
    }
}

#[tokio::test]
async fn trusted_authorization_capacity_failure_returns_error_callback() {
    let (_dir, _state, app) = setup();
    let query = authorization_query(&"a".repeat(43), CALLBACK);
    for _ in 0..1024 {
        assert_eq!(
            authorization_request(&app, &query).await.status(),
            StatusCode::OK
        );
    }
    for client in ["remote-control", CIMD] {
        let query = authorization_query_for(&"a".repeat(43), CALLBACK, client);
        assert_authorization_error(
            &authorization_request(&app, &query).await,
            "temporarily_unavailable",
            "client-state",
        );
    }
}

#[tokio::test]
async fn extraction_and_untrusted_authorization_failures_stay_local() {
    let (_dir, _state, app) = setup();
    for client in ["remote-control", CIMD] {
        let valid = authorization_query_for(&"a".repeat(43), CALLBACK, client);
        let pairs: Vec<(String, String)> = url::form_urlencoded::parse(valid.as_bytes())
            .into_owned()
            .collect();
        for missing in [
            "client_id",
            "redirect_uri",
            "response_type",
            "code_challenge",
            "code_challenge_method",
            "state",
            "resource",
        ] {
            let query = url::form_urlencoded::Serializer::new(String::new())
                .extend_pairs(pairs.iter().filter(|(k, _)| k != missing).cloned())
                .finish();
            assert_local_error(
                &authorization_request(&app, &query).await,
                StatusCode::BAD_REQUEST,
            );
        }
        let oversized_state = "s".repeat(2049);
        for (field, value) in [
            ("client_id", "unknown"),
            ("redirect_uri", "https://other.example/callback"),
            ("state", ""),
            ("state", oversized_state.as_str()),
        ] {
            let query = url::form_urlencoded::Serializer::new(String::new())
                .extend_pairs(
                    pairs
                        .iter()
                        .map(|(k, v)| (k.as_str(), if k == field { value } else { v.as_str() })),
                )
                .finish();
            assert_local_error(
                &authorization_request(&app, &query).await,
                StatusCode::BAD_REQUEST,
            );
        }
    }
}

#[tokio::test]
async fn approval_csrf_transaction_and_owner_failures_stay_local() {
    let (_dir, _state, app) = setup();
    let (cookie, transaction) = begin(&app, &"a".repeat(43)).await;
    let params = [("transaction", transaction.as_str()), ("owner_key", OWNER)];
    for origin in [None, Some("null"), Some("https://other.example")] {
        assert_local_error(
            &post_with_origin(&app, "/oauth/approve", &params, Some(&cookie), origin).await,
            StatusCode::BAD_REQUEST,
        );
    }
    for cookie_value in [None, Some("__Host-rc-login=other")] {
        assert_local_error(
            &post(&app, "/oauth/approve", &params, cookie_value).await,
            StatusCode::BAD_REQUEST,
        );
    }
    assert_local_error(
        &post(
            &app,
            "/oauth/approve",
            &[("transaction", "missing"), ("owner_key", OWNER)],
            Some("__Host-rc-login=missing"),
        )
        .await,
        StatusCode::BAD_REQUEST,
    );
    assert_local_error(
        &post(
            &app,
            "/oauth/approve",
            &[
                ("transaction", transaction.as_str()),
                ("owner_key", "wrong"),
            ],
            Some(&cookie),
        )
        .await,
        StatusCode::UNAUTHORIZED,
    );
    assert_local_error(
        &post(&app, "/oauth/approve", &params, Some(&cookie)).await,
        StatusCode::BAD_REQUEST,
    );
}

// Positive, in-process integration only: real OAuth middleware and real Phone MCP
// transport/handler. No listeners, pairing routes, AppTools or external services.
#[tokio::test]
async fn cimd_consent_to_production_mcp_mode_offline() {
    use crate::protocol_version_tests::{reply, rpc};
    use serde_json::{Value, json};
    use std::{sync::Mutex, time::Duration};

    tokio::time::timeout(Duration::from_secs(20), async {
        let dir = tempfile::tempdir().unwrap();
        let owner_path = dir.path().join("owner.key");
        std::fs::write(&owner_path, OWNER).unwrap();
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            std::fs::set_permissions(dir.path(), std::fs::Permissions::from_mode(0o700)).unwrap();
            std::fs::set_permissions(&owner_path, std::fs::Permissions::from_mode(0o600)).unwrap();
        }
        // Fixed CIMD document; its fallback transport explicitly forbids network.
        let oauth = OAuthState::new_fixture(config(dir.path()), INTERNAL.into()).unwrap();
        let hub = Arc::new(Mutex::new(crate::Hub::default()));
        let shared = hub.clone();
        let app = crate::authenticated_mcp(
            crate::mcp_router(move || Ok(crate::Phone::new(shared.clone(), None))),
            INTERNAL.into(),
            Some(oauth),
        );

        // Existing positive helpers actually GET consent, submit the synthetic
        // owner/cookie/transaction, and validate returned state and issuer.
        let verifier = "p".repeat(43);
        let code = code_for(&app, &verifier, CIMD).await;
        let exchange = exchange_for(&app, CIMD, &code, &verifier).await;
        assert_eq!(exchange.status(), StatusCode::OK);
        let tokens = response_json(exchange).await;
        assert!(tokens["token_type"] == "Bearer");
        let access = tokens["access_token"].as_str().expect("access token present");
        assert!(!access.is_empty());

        let discovered = rpc(&app, access, "server/discover", json!({})).await;
        assert_eq!(discovered.status(), StatusCode::OK);
        let discovery = reply(discovered).await;
        assert_eq!(discovery["result"]["supportedVersions"], json!(["2026-07-28"]));
        assert_eq!(discovery["result"]["_meta"]["io.modelcontextprotocol/serverInfo"]["name"], "rc");
        let response = rpc(&app, access, "tools/list", json!({})).await;
        assert_eq!(response.status(), StatusCode::OK);
        let listed = &reply(response).await["result"];
        let tools = listed["tools"].as_array().expect("actual tool catalog");
        assert_eq!(tools.iter().filter(|tool| tool["name"] == "mode").count(), 1);

        let response = rpc(&app, access, "tools/call", json!({"name":"mode","arguments":{}})).await;
        assert_eq!(response.status(), StatusCode::OK);
        let called = &reply(response).await["result"];
        assert!(called.get("isError").is_none_or(|value| value == &json!(false)));
        let content = called["content"].as_array().expect("mode content");
        assert_eq!(content.len(), 1);
        assert!(content[0]["type"] == "text");
        let mode: Value = serde_json::from_str(content[0]["text"].as_str().unwrap()).unwrap();
        assert!(mode["connected"] == false);
        assert!(mode["allowed_modes"] == json!([]));
        assert!(mode["user_requests_supported"] == false);
        {
            let hub = hub.lock().unwrap();
            assert!(!hub.connected());
            assert!(hub.targets().is_empty());
        }
    }).await.expect("offline OAuth-to-MCP positive flow completed within 20 seconds");
}

#[tokio::test]
async fn separate_oauth_grants_cannot_share_script_state_for_the_same_agent_label() {
    use crate::protocol_version_tests::{reply, rpc};
    use serde_json::json;
    const ACTOR: &str = "same-agent-label";
    const EMPTY: &str = "return [load('x') === undefined, history().entries.length]";
    const SAVED: &str = "return [load('x'), history().entries.some(e => e.name === 'mode')]";

    async fn script(app: &Router, bearer: &str, actor: &str, code: &str) -> serde_json::Value {
        let response = rpc(app, bearer, "tools/call", json!({"name":"js","arguments":{"code":code},
            "_meta":{"openai/session":actor}})).await;
        assert_eq!(response.status(), StatusCode::OK);
        let result = &reply(response).await["result"];
        assert_eq!(result["isError"], false, "{result}");
        result["structuredContent"]["result"].clone()
    }

    let (_dir, oauth, routes) = setup();
    let hub = Arc::new(std::sync::Mutex::new(crate::Hub::default()));
    let pair = || crate::phone_request(hub.clone(), "/phone/session".parse().unwrap(),
        json!({"targets":["android"]})).unwrap().0["session"].as_str().unwrap().to_owned();
    let session = pair();
    let shared = hub.clone();
    let service = crate::mcp_router(move || Ok(crate::Phone::new(shared.clone(), None)));
    let app = crate::authenticated_mcp(service, INTERNAL.into(), Some(oauth));
    let mut grants = Vec::new();
    for verifier in ["a".repeat(43), "b".repeat(43)] {
        let code = code_for(&routes, &verifier, CIMD).await;
        let response = exchange_for(&routes, CIMD, &code, &verifier).await;
        assert_eq!(response.status(), StatusCode::OK);
        grants.push(response_json(response).await);
    }
    let first = grants[0]["access_token"].as_str().unwrap();
    let second = grants[1]["access_token"].as_str().unwrap();
    for (token, code, expected) in [
        (first, "save('x', 17); return load('x')", json!(17)),
        (second, EMPTY, json!([true, 0])),
        (first, "return load('x')", json!(17)),
    ] {
        assert_eq!(script(&app, token, ACTOR, code).await, expected);
    }
    crate::phone_request(hub.clone(), "/phone/poll".parse().unwrap(),
        json!({"session":session,"command_admission":"ready_foreground"})).unwrap();
    let mode = rpc(&app, first, "tools/call", json!({"name":"mode","arguments":{},
        "_meta":{"openai/session":ACTOR}})).await;
    assert_eq!(mode.status(), StatusCode::OK);
    assert!(reply(mode).await["result"]["content"].as_array().is_some_and(|items| !items.is_empty()));

    let refresh = grants[0]["refresh_token"].as_str().unwrap();
    let wrong_client = refresh_for(&routes, "remote-control", refresh).await;
    assert_eq!(wrong_client.status(), StatusCode::BAD_REQUEST);
    assert_eq!(response_json(wrong_client).await["error"], "invalid_grant");
    let rotation = refresh_for(&routes, CIMD, refresh).await;
    assert_eq!(rotation.status(), StatusCode::OK);
    let rotated = response_json(rotation).await;
    let bearer = rotated["access_token"].as_str().unwrap();
    assert_ne!(bearer, first);
    assert_eq!(script(&app, bearer, ACTOR, SAVED).await, json!([17, true]));
    assert_eq!(script(&app, bearer, "another-actor", EMPTY).await, json!([true, 0]));
    assert_eq!(script(&app, second, ACTOR,
        "return [load('x') === undefined, history().entries.some(e => e.name === 'mode')]").await,
        json!([true, false]));
    assert_eq!(access(&routes, first).await, StatusCode::OK);

    let invite = script(&app, bearer, ACTOR, "return state.history.invite('worker')").await;
    assert!(invite.is_string());
    let join = format!("try {{ state.history.join({invite}); return true }} catch {{ return false }}");
    assert_eq!(script(&app, second, "worker", &join).await, false);
    assert_eq!(script(&app, bearer, "worker", &join).await, true);
    assert_eq!(script(&app, bearer, "worker", "return 703").await, 703);
    let find_id = "return history({includeSubagents:true}).entries.find(e => e.subagent === 'worker' && e.arguments?.code === 'return 703')?.id";
    let id = script(&app, bearer, ACTOR, find_id).await;
    assert!(id.is_string());
    let lookup = format!("return state.history.get({id}, {{includeSubagents:true}})?.arguments?.code ?? null");
    assert_eq!(script(&app, bearer, ACTOR, &lookup).await, "return 703");
    assert!(script(&app, second, ACTOR, &lookup).await.is_null());
    assert_eq!(script(&app, bearer, "worker", "return state.history.leave()").await, true);
    assert!(script(&app, bearer, ACTOR, &lookup).await.is_null());

    let disconnected = crate::phone_request(hub.clone(), "/phone/disconnect".parse().unwrap(),
        json!({"session":session})).unwrap().0;
    assert_eq!(disconnected["ok"], true);
    assert_ne!(pair(), session);
    assert_eq!(script(&app, bearer, ACTOR, EMPTY).await, json!([true, 0]));
}

#[tokio::test]
async fn supervised_refresh_of_unlinked_snapshot_starts_isolated_family_and_rejects_replay() {
    use crate::http_auth::ScriptCredential;
    use crate::pending_oauth::{Activation, PendingConfig, PendingOAuthGate};

    async fn scope(app: &Router, bearer: &str) -> String {
        let request = Request::builder().uri("/mcp")
            .header(header::AUTHORIZATION, format!("Bearer {bearer}"))
            .body(Body::empty()).unwrap();
        let response = app.clone().oneshot(request).await.unwrap();
        assert_eq!(response.status(), StatusCode::OK);
        String::from_utf8(to_bytes(response.into_body(), 256).await.unwrap().to_vec()).unwrap()
    }

    let root = tempfile::tempdir().unwrap();
    let generation = "01234567-89ab-cdef-0123-456789abcdef";
    let dir = root.path().join(generation);
    std::fs::create_dir(&dir).unwrap();
    write_fixture_owner(&dir);
    let (first, second) = {
        let (_state, app) = reopen(&dir);
        (issue(&app).await, issue(&app).await)
    };
    let path = dir.join("oauth-tokens.json");
    let snapshot: serde_json::Value = serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap();
    assert_eq!(snapshot["version"], 2);
    for kind in ["access", "refresh"] {
        let rows = snapshot[kind].as_array().unwrap();
        assert_eq!(rows.len(), 2);
        assert!(rows.iter().all(|row| row.as_object().unwrap().len() == 3
            && row.get("hash").is_some() && row.get("expires").is_some()
            && row["client_id"] == "remote-control"));
    }

    // Inspect the scope only after the real supervised router authenticates the bearer.
    let gate = PendingOAuthGate::new(PendingConfig {
        owner_key_file: dir.join("owner.key"), token_state_file: path,
        token_generation: generation.into(),
    }, INTERNAL.into(), 18766, 18765, Arc::new(std::sync::Mutex::new(crate::Hub::default())),
        |_| Router::new().route("/mcp", get(|axum::Extension(key): axum::Extension<ScriptCredential>|
            async move { key.scope("same-agent-label") }))).unwrap();
    let lease = gate.lease();
    assert_eq!(gate.activate(&lease.native_lease, lease.generation, ORIGIN), Activation::Ready);
    let app = gate.public_router();
    let first_access = first["access_token"].as_str().unwrap();
    let second_access = second["access_token"].as_str().unwrap();
    let first_scope = scope(&app, first_access).await;
    let second_scope = scope(&app, second_access).await;
    assert_ne!(first_scope, second_scope);

    let original = first["refresh_token"].as_str().unwrap();
    let generated = crate::oauth::generation_client_id(generation);
    assert_eq!(refresh_for(&app, &generated, original).await.status(), StatusCode::BAD_REQUEST);
    let query = authorization_query_for(&"p".repeat(43), CALLBACK, "remote-control");
    assert_local_error(&authorization_request(&app, &query).await, StatusCode::BAD_REQUEST);
    let (a, b) = tokio::join!(refresh(&app, original), refresh(&app, original));
    let (accepted, replay) = if a.status() == StatusCode::OK { (a, b) } else { (b, a) };
    assert_eq!(accepted.status(), StatusCode::OK);
    assert_eq!(replay.status(), StatusCode::BAD_REQUEST);
    assert_eq!(response_json(replay).await["error"], "invalid_grant");
    let rotation = response_json(accepted).await;
    let new_scope = scope(&app, rotation["access_token"].as_str().unwrap()).await;
    assert_ne!(new_scope, first_scope);
    assert_ne!(new_scope, second_scope);
    assert_eq!(scope(&app, first_access).await, first_scope);
    assert_eq!(scope(&app, second_access).await, second_scope);

    let next = refresh(&app, rotation["refresh_token"].as_str().unwrap()).await;
    assert_eq!(next.status(), StatusCode::OK);
    let next = response_json(next).await;
    let bearer = next["access_token"].as_str().unwrap();
    assert_eq!(scope(&app, bearer).await, new_scope);
    let independent = refresh(&app, second["refresh_token"].as_str().unwrap()).await;
    assert_eq!(independent.status(), StatusCode::OK);
    let independent = response_json(independent).await;
    let independent_scope = scope(&app, independent["access_token"].as_str().unwrap()).await;
    assert_ne!(independent_scope, new_scope);
    assert_ne!(independent_scope, second_scope);
    assert_ne!(independent_scope, first_scope);

    assert!(gate.close(&lease.native_lease, lease.generation));
    assert_eq!(access(&app, bearer).await, StatusCode::SERVICE_UNAVAILABLE);
    assert_eq!(refresh(&app, next["refresh_token"].as_str().unwrap()).await.status(),
        StatusCode::SERVICE_UNAVAILABLE);
}

#[tokio::test]
async fn stateless_provider_job_and_receipt_with_static_and_oauth_bearers() {
    use crate::{Hub, Phone, protocol_version_tests::rpc};
    use serde_json::{Value, json};

    async fn tool(app: &Router, bearer: &str, name: &str, arguments: Value) -> axum::response::Response {
        rpc(app, bearer, "tools/call", json!({"name":name,"arguments":arguments})).await
    }

    async fn content(response: axum::response::Response, error: bool) -> String {
        assert_eq!(response.status(), StatusCode::OK);
        assert!(!response.headers().contains_key("mcp-session-id"));
        let rpc = response_json(response).await;
        assert_eq!(rpc["id"], 1);
        assert!(rpc.get("error").is_none());
        let result = &rpc["result"];
        assert_eq!(result["isError"].as_bool().unwrap_or(false), error);
        result["content"][0]["text"].as_str().unwrap().to_owned()
    }

    let (_dir, oauth, auth_routes) = setup();
    let verifier = "s".repeat(43);
    let code = code_for(&auth_routes, &verifier, CIMD).await;
    let exchange = exchange_for(&auth_routes, CIMD, &code, &verifier).await;
    assert_eq!(exchange.status(), StatusCode::OK);
    let tokens = response_json(exchange).await;
    let access = tokens["access_token"].as_str().unwrap();

    let hub = Arc::new(std::sync::Mutex::new(Hub::default()));
    let paired = crate::phone_request(hub.clone(), "/phone/session".parse().unwrap(),
        json!({"targets":["android"],"app_control":true})).unwrap().0;
    let device = |op: &str, mut fields: Value| {
        fields["session"] = paired["session"].clone();
        crate::phone_request(hub.clone(), format!("/phone/{op}").parse().unwrap(), fields).unwrap().0
    };
    let shared = hub.clone();
    let router = crate::mcp_router(move || Ok(Phone::new(shared.clone(), None)));
    for (app, bearer) in [
        (crate::authenticated_mcp(router.clone(), INTERNAL.into(), None), INTERNAL),
        (crate::authenticated_mcp(router, INTERNAL.into(), Some(oauth)), access),
    ] {
        let route = json!({"provider":"dev.fixture/Service","route_ref":"a".repeat(32),
            "tool":"get_status","arguments":{}});
        let arguments = json!({"source":"apps","tool":"call","arguments":route});
        let denied = tool(&app, "invalid", "mcp", arguments.clone()).await;
        assert_eq!(denied.status(), StatusCode::UNAUTHORIZED);
        assert!(device("poll", json!({}))["request"].is_null());

        let submission = tool(&app, bearer, "mcp", arguments).await;
        let issued: Value = serde_json::from_str(&content(submission, false).await).unwrap();
        let id = &issued["id"];
        let proof = issued["receipt_proof"].as_str().unwrap();
        assert_eq!(issued["outcome"], "queued");
        let polled = device("poll", json!({}));
        assert_eq!(polled["request"]["id"], *id);
        let mut expected = route;
        expected["op"] = json!("call");
        assert_eq!(polled["request"]["provider_request"], expected);
        assert_eq!(device("claim", json!({"id":id}))["ok"], true);
        // The paired phone fixture supplies a completed, normalized provider tool result.
        let report = json!({"op":"call","status":"ok","value":{"resultType":"complete",
            "content":[{"type":"text","text":"ready"}]}});
        device("result", json!({"id":id,"outcome":"completed","mcp_result":report}));

        let id_only = tool(&app, bearer, "job", json!({"id":id})).await;
        assert_eq!(content(id_only, true).await, "Unknown request");
        let receipt = tool(&app, bearer, "job", json!({"id":id,"receipt_proof":proof})).await;
        let result: Value = serde_json::from_str(&content(receipt, false).await).unwrap();
        assert_eq!(result, json!({"id":id,"outcome":"completed","mcp_result":report}));
    }
}


#[test]
fn attended_manual_client_matches_android_vector() {
    assert_eq!(crate::oauth::generation_client_id("00000000-0000-4000-8000-000000000001"),
        "control-4c6d9f34055f88a0f6201bb2921f5148410c9b88aa77b4eb54080bafe2eb9edf");
}
