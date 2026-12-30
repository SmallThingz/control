#[cfg(any(target_os = "android", test))]
mod android_topics;
mod app_tools;
#[cfg(any(target_os = "android", test))]
mod browser_filter;
mod binary_transfer;
pub mod bridge_auth;
mod cat_image;
pub mod files;
mod lifecycle;
mod local_mcp;
pub use local_mcp::LocalMcpEndpoint;
#[cfg(any(target_os = "linux", target_os = "android"))]
pub mod local_child;
mod mcp_provider;
mod memory;
mod messaging;
pub mod oauth;
mod pending_oauth;
mod pending_oauth_listener;
mod bridge_keys;
mod http_auth;
#[cfg(test)]
mod protocol_version_tests;
use bridge_keys::valid_token;
use http_auth::{authenticated_mcp, bearer};
#[cfg(test)]
mod oauth_tests;
#[cfg(target_os = "android")]
mod policy_jni;
mod process;
mod phone_wake;
mod phone_facts;
mod report;
use control_core::{script_engine, script_history, script_runs, script_store};
mod script_tools;
mod skills;
mod state;
mod submissions;
mod tools;
mod user_request;
use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, State},
    http::StatusCode,
    middleware,
    routing::post,
};
pub use process::OutputEnd;
use rmcp::model::ProtocolVersion;
use rmcp::transport::streamable_http_server::{
    StreamableHttpServerConfig, StreamableHttpService, session::local::LocalSessionManager,
};
use serde_json::{Value, json};
pub use state::allowed_action;
use state::{AppControlAdmission, Hub, ProcessObservation};
use std::{
    io,
    sync::{Arc, Mutex},
};
use tokio::net::TcpListener;
use tools::Phone;

async fn phone(
    State(hub): State<Arc<Mutex<Hub>>>,
    uri: axum::http::Uri,
    Json(v): Json<Value>,
) -> Result<Json<Value>, StatusCode> {
    if uri.path() == "/phone/wait" {
        return phone_wait(hub, v).await;
    }
    phone_request(hub, uri, v)
}

// No ordinary authenticate/sweep here: the advisory observation cannot renew
// the lease or change route authority. Recheck the original owner after await.
async fn phone_wait(hub: Arc<Mutex<Hub>>, v: Value) -> Result<Json<Value>, StatusCode> {
    let mut request = begin_phone_wait(&hub, v)?;
    request.wait().await;
    finish_phone_wait(&hub, request)
}

struct PhoneWait {
    id: String,
    revision: u64,
    waiter: phone_wake::Waiter,
    budget: std::time::Duration,
    timed_out: bool,
}
impl PhoneWait {
    async fn wait(&mut self) { self.timed_out = self.waiter.wait(self.revision, self.budget).await; }
}

fn begin_phone_wait(hub: &Arc<Mutex<Hub>>, v: Value) -> Result<PhoneWait, StatusCode> {
    let obj = v.as_object().ok_or(StatusCode::BAD_REQUEST)?;
    if obj.len() != 2 { return Err(StatusCode::BAD_REQUEST); }
    let id = obj.get("session").and_then(Value::as_str).ok_or(StatusCode::BAD_REQUEST)?;
    let revision = obj.get("revision").and_then(Value::as_u64).ok_or(StatusCode::BAD_REQUEST)?;
    let h = hub.lock().unwrap();
    let waiter = h.subscribe_phone_wake(id)?;
    let budget = h.phone_wait_budget(id, &waiter)?;
    Ok(PhoneWait { id: id.to_owned(), revision, waiter, budget, timed_out: false })
}

fn finish_phone_wait(hub: &Arc<Mutex<Hub>>, request: PhoneWait) -> Result<Json<Value>, StatusCode> {
    // Check exact underlying owner, not just the random pairing ID string.
    let h = hub.lock().unwrap();
    let current = h.phone_wake_revision_for_waiter(&request.id, &request.waiter)?;
    let mut reply = json!({"revision":current});
    if let Some(generation) = h.fact_request_id() { reply["facts_request_id"] = json!(generation); }
    if h.next_reclaim_wake(&request.id, &request.waiter)? == Some(std::time::Duration::ZERO) {
        reply["reclaim_due"] = json!(true);
    } else if request.timed_out && current == request.revision {
        // Only a genuine captured deadline can justify immediate read-only
        // rearm on the client, never a repeated/lower malformed response.
        reply["idle_wait_ms"] = json!(request.budget.as_millis() as u64);
    }
    Ok(Json(reply))
}

fn phone_request(hub: Arc<Mutex<Hub>>, uri: axum::http::Uri, v: Value) -> Result<Json<Value>, StatusCode> {
    let obj = v.as_object().ok_or(StatusCode::BAD_REQUEST)?;
    let mut h = hub.lock().unwrap();
    let targets = |name: &str| -> Result<Vec<String>, StatusCode> {
        serde_json::from_value(obj.get(name).ok_or(StatusCode::BAD_REQUEST)?.clone())
            .map_err(|_| StatusCode::BAD_REQUEST)
    };
    let process_modes = || {
        if obj.contains_key("process_modes") {
            targets("process_modes")
        } else {
            Ok(Vec::new())
        }
    };
    let process_generation = || {
        obj.get("process_generation")
            .map(|value| {
                value
                    .as_u64()
                    .filter(|&value| value <= i64::MAX as u64)
                    .ok_or(StatusCode::BAD_REQUEST)
            })
            .transpose()
    };
    let history_limit = || {
        obj.get("script_history_limit").map(|value| {
            value.as_u64().filter(|n| (256..=65_536).contains(n))
                .map(|n| n as usize).ok_or(StatusCode::BAD_REQUEST)
        }).transpose()
    };
    if uri.path() == "/phone/session" {
        h.sweep();
        if obj.keys().any(|key| {
            !matches!(
                key.as_str(),
                "targets"
                    | "app_control"
                    | "app_control_suspended"
                    | "process_modes"
                    | "process_generation"
                    | "script_history_limit"
            )
        }) {
            return Err(StatusCode::BAD_REQUEST);
        }
        let targets = if obj.is_empty() {
            vec!["termux".into(), "android".into()]
        } else {
            targets("targets")?
        };
        let flag = |name| match obj.get(name) {
            Some(value) => value.as_bool().ok_or(StatusCode::BAD_REQUEST),
            None => Ok(false),
        };
        let app_control = match (flag("app_control")?, flag("app_control_suspended")?) {
            (true, false) => AppControlAdmission::Enabled,
            (true, true) => AppControlAdmission::Suspended,
            (false, false) => AppControlAdmission::Unadmitted,
            (false, true) => return Err(StatusCode::BAD_REQUEST),
        };
        let modes = process_modes()?;
        let generation = process_generation()?.unwrap_or(0);
        let limit = history_limit()?;
        let response = h.connect(targets, app_control, modes, generation)?;
        if let Some(limit) = limit {
            h.set_script_history_limit(limit);
        }
        return Ok(Json(response));
    }
    let string = |k: &str| {
        obj.get(k)
            .and_then(Value::as_str)
            .ok_or(StatusCode::BAD_REQUEST)
    };
    // Strict heartbeat shape before any lease renewal. The shared listener
    // bearer middleware and exact original session still gate this route.
    if uri.path() == "/phone/heartbeat" {
        if obj.len() != 1 { return Err(StatusCode::BAD_REQUEST); }
        return Ok(Json(h.heartbeat(string("session")?)?));
    }
    h.authenticate(string("session")?)?;
    let app_control_epoch = || {
        obj.get("app_control_epoch")
            .and_then(Value::as_i64)
            .filter(|&epoch| epoch > 0)
            .map(|epoch| epoch as u64)
            .ok_or(StatusCode::BAD_REQUEST)
    };
    match (uri.path(), obj.len()) {
        ("/phone/admit_app_control", 1) => h.admit_app_control(),
        ("/phone/admit_app_control", 2) => h.admit_app_control_at(Some(app_control_epoch()?)),
        ("/phone/revoke_app_control", 1) => h.revoke_app_control(),
        ("/phone/suspend_app_control", 2) => h.set_app_control_enabled(app_control_epoch()?, false),
        ("/phone/resume_app_control", 2) => h.set_app_control_enabled(app_control_epoch()?, true),
        ("/phone/targets", 2) | ("/phone/targets", 3)
            if obj
                .keys()
                .all(|key| matches!(key.as_str(), "session" | "targets" | "process_modes")) =>
        {
            h.add_targets(targets("targets")?, process_modes()?)
        }
        ("/phone/poll", 1..=10)
            if obj.keys().all(|key| {
                matches!(
                    key.as_str(),
                    "session"
                        | "process_generation"
                        | "process_observations"
                        | "file_routes"
                        | "command_admission"
                        | "facts_request_id"
                        | "facts_unavailable"
                        | "cdp_backend"
                        | "user_requests_supported"
                        | "script_history_limit"
                )
            }) =>
        {
            let limit = history_limit()?;
            let routes = obj.get("file_routes").map(|v| serde_json::from_value(v.clone())).transpose().map_err(|_| StatusCode::BAD_REQUEST)?;
            let user_requests_supported = obj
                .get("user_requests_supported")
                .map(|value| value.as_bool().ok_or(StatusCode::BAD_REQUEST))
                .transpose()?
                .unwrap_or(false);
            let admission = obj
                .get("command_admission")
                .map(|value| serde_json::from_value(value.clone()))
                .transpose()
                .map_err(|_| StatusCode::BAD_REQUEST)?;
            let generation = obj.get("facts_request_id").map(|v| v.as_u64()
                .filter(|n| *n > 0 && *n <= i64::MAX as u64).ok_or(StatusCode::BAD_REQUEST)).transpose()?;
            let unavailable = match obj.get("facts_unavailable") {
                None => false,
                Some(Value::Bool(true)) => true,
                _ => return Err(StatusCode::BAD_REQUEST),
            };
            if unavailable && routes.is_some() ||
                !unavailable && generation.is_some() && (routes.is_none() || admission.is_none()) {
                return Err(StatusCode::BAD_REQUEST);
            }
            match (process_generation()?, obj.get("process_observations")) {
                (Some(generation), Some(value)) => {
                    let observations: Vec<ProcessObservation> =
                        serde_json::from_value(value.clone())
                            .map_err(|_| StatusCode::BAD_REQUEST)?;
                    h.observe_processes(generation, &observations)?;
                }
                (Some(generation), None) => h.observe_process_generation(generation)?,
                (None, Some(_)) => return Err(StatusCode::BAD_REQUEST),
                (None, None) => {}
            }
            if let Some(Value::Object(backend)) = obj.get("cdp_backend") {
                if backend.keys().any(|key| !matches!(key.as_str(), "package_name" | "revision" | "catalog" | "readiness"))
                    || backend.contains_key("catalog") && backend.contains_key("readiness") {
                    return Err(StatusCode::BAD_REQUEST);
                }
                let field = |name| {
                    backend
                        .get(name)
                        .and_then(Value::as_str)
                        .ok_or(StatusCode::BAD_REQUEST)
                };
                let catalog = backend.get("catalog").map(|value| {
                    serde_json::from_value::<state::BrowserCatalog>(value.clone())
                        .ok().filter(|catalog| catalog.valid()).ok_or(StatusCode::BAD_REQUEST)
                }).transpose()?;
                let readiness = backend.get("readiness").map(|value| {
                    let obj = value.as_object().filter(|obj| obj.len() == 2).ok_or(StatusCode::BAD_REQUEST)?;
                    Ok::<_, StatusCode>((
                        obj.get("built_in").and_then(Value::as_bool).ok_or(StatusCode::BAD_REQUEST)?,
                        obj.get("selected_ready").and_then(Value::as_bool).ok_or(StatusCode::BAD_REQUEST)?,
                    ))
                }).transpose()?;
                h.observe_cdp_backend(field("package_name")?, field("revision")?)?;
                if let Some(catalog) = catalog { h.observe_browser_catalog(catalog)?; }
                if let Some((built_in, selected_ready)) = readiness { h.observe_browser_readiness(built_in, selected_ready)?; }
            } else if obj.contains_key("cdp_backend") {
                return Err(StatusCode::BAD_REQUEST);
            }
            h.observe_user_requests_supported(user_requests_supported);
            if unavailable { h.observe_poll_fact_failure(admission, generation); }
            else { h.observe_poll_facts(routes, admission, generation)?; }
            if let Some(limit) = limit {
                h.set_script_history_limit(limit);
            }
            let mut response = h.poll();
            response["wake_revision"] = json!(h.current_phone_wake_revision());
            if let Some(generation) = h.fact_request_id() { response["facts_request_id"] = json!(generation); }
            Ok(response)
        }
        ("/phone/claim", 2) => h.claim(string("id")?),
        ("/phone/claim", 3) if obj.contains_key("claim_file_routes") => {
            let routes = serde_json::from_value(obj["claim_file_routes"].clone())
                .map_err(|_| StatusCode::BAD_REQUEST)?;
            h.claim_with_routes(string("id")?, Some(routes))
        }
        ("/phone/result", 3..=6) => {
            let mut fields = obj.iter().filter(|(key, _)| {
                !matches!(
                    key.as_str(),
                    "session"
                        | "id"
                        | "outcome"
                        | "process_generation"
                        | "process_start_failure"
                        | "process_io_failure"
                )
            });
            let report = fields
                .next()
                .map(|(key, value)| {
                    serde_json::from_value(json!({key:value})).map_err(|_| StatusCode::BAD_REQUEST)
                })
                .transpose()?;
            if fields.next().is_some() {
                return Err(StatusCode::BAD_REQUEST);
            }
            let failure = obj
                .get("process_start_failure")
                .map(|value| {
                    serde_json::from_value(value.clone()).map_err(|_| StatusCode::BAD_REQUEST)
                })
                .transpose()?;
            let io_failure = obj
                .get("process_io_failure")
                .map(|value| {
                    serde_json::from_value(value.clone()).map_err(|_| StatusCode::BAD_REQUEST)
                })
                .transpose()?;
            h.finish_report(
                string("id")?,
                string("outcome")?,
                report,
                process_generation()?,
                failure,
                io_failure,
            )
        }
        ("/phone/disconnect", 1) => {
            h.disconnect();
            Ok(json!({"ok":true}))
        }
        _ => Err(StatusCode::BAD_REQUEST),
    }
    .map(Json)
}

const MCP_PROTOCOLS: &[ProtocolVersion] = &[ProtocolVersion::V_2026_07_28];

fn mcp_router(factory: impl Fn() -> io::Result<Phone> + Send + Sync + 'static) -> Router {
    mcp_router_at(factory, None)
}

fn mcp_router_at(
    factory: impl Fn() -> io::Result<Phone> + Send + Sync + 'static,
    local: Option<LocalMcpEndpoint>,
) -> Router {
    let mut config = StreamableHttpServerConfig::default()
        .with_legacy_session_mode(false)
        .with_stateless_protocol_metadata_required(true)
        .with_json_response(true);
    if let Some(endpoint) = &local {
        config = endpoint.configure(config);
    }
    let app = Router::new().nest_service(
        "/mcp",
        StreamableHttpService::new(factory, Arc::new(LocalSessionManager::default()), config),
    );
    match local {
        Some(endpoint) => app.layer(middleware::from_fn_with_state(endpoint, local_mcp::validate_headers)),
        None => app,
    }
}

pub async fn serve(
    mcp: TcpListener,
    device: TcpListener,
    mcp_token: String,
    pair_token: String,
) -> io::Result<()> {
    serve_with_app_tools(mcp, device, mcp_token, pair_token, None).await
}

enum McpAccess {
    Loopback(Option<Arc<oauth::OAuthState>>),
    Local(LocalMcpEndpoint),
}

pub async fn serve_local(
    endpoint: LocalMcpEndpoint,
    mcp: TcpListener,
    device: TcpListener,
    mcp_token: String,
    pair_token: String,
) -> io::Result<()> {
    serve_with_app_tools_and_auth(mcp, device, mcp_token, pair_token, None, McpAccess::Local(endpoint)).await
}

pub(crate) async fn serve_with_app_tools(
    mcp: TcpListener,
    device: TcpListener,
    mcp_token: String,
    pair_token: String,
    app_tools: Option<Arc<app_tools::AppTools>>,
) -> io::Result<()> {
    serve_with_app_tools_and_auth(mcp, device, mcp_token, pair_token, app_tools, McpAccess::Loopback(None)).await
}

async fn serve_with_app_tools_and_auth(
    mcp: TcpListener,
    device: TcpListener,
    mcp_token: String,
    pair_token: String,
    app_tools: Option<Arc<app_tools::AppTools>>,
    access: McpAccess,
) -> io::Result<()> {
    let address = mcp.local_addr()?;
    let (direct, oauth) = match access {
        McpAccess::Local(endpoint) if address == endpoint.address().into() => (Some(endpoint), None),
        McpAccess::Loopback(oauth) if address.ip().is_loopback() => (None, oauth),
        _ => return Err(io::Error::new(io::ErrorKind::InvalidInput, "Invalid MCP listener address")),
    };
    if !valid_token(&mcp_token)
        || !valid_token(&pair_token)
        || mcp_token == pair_token
        || !device.local_addr()?.ip().is_loopback()
    {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "Loopback pairing listener and two independent 64-character lowercase hex keys required",
        ));
    }
    let hub = Arc::new(Mutex::new(Hub::default()));
    let shared = hub.clone();
    let service = mcp_router_at(move || Ok(Phone::new(shared.clone(), app_tools.clone())), direct);
    let mcp_app = authenticated_mcp(service, mcp_token, oauth);
    let app = phone_router(hub, pair_token);
    tokio::select! {r=axum::serve(mcp,mcp_app).into_future()=>r,r=axum::serve(device,app).into_future()=>r}
}

// One route inventory for both existing listener authority models.
const PHONE_PATHS: &[&str] = &[
    "session", "targets", "admit_app_control", "revoke_app_control",
    "suspend_app_control", "resume_app_control", "poll", "wait",
    "claim", "result", "disconnect", "heartbeat",
];
fn phone_router(hub: Arc<Mutex<Hub>>, pair_token: String) -> Router {
    let mut app = Router::new();
    for path in PHONE_PATHS {
        app = app.route(&format!("/phone/{path}"), post(phone));
    }
    app.with_state(hub)
        // File results bound their JSON payload below this limit to leave room for the receipt envelope.
        .layer(DefaultBodyLimit::max(32 * 1024))
        .layer(middleware::from_fn_with_state(
            Arc::new(format!("Bearer {pair_token}")),
            bearer,
        ))
}

#[cfg(test)]
mod user_request_phone_tests {
    use super::*;

    #[tokio::test]
    async fn user_request_support_requires_authenticated_phone_poll() {
        let hub = Arc::new(Mutex::new(Hub::default()));
        let session = phone(
            State(hub.clone()),
            "/phone/session".parse().unwrap(),
            Json(json!({"targets":["termux"]})),
        )
        .await
        .unwrap()
        .0;
        assert_eq!(session["user_requests_supported"], true);
        assert!(!hub.lock().unwrap().user_requests_supported());
        for value in [json!("true"), json!(1), Value::Null] {
            let invalid = phone(
                State(hub.clone()),
                "/phone/poll".parse().unwrap(),
                Json(json!({"session":session["session"],"user_requests_supported":value})),
            )
            .await;
            assert!(matches!(invalid, Err(StatusCode::BAD_REQUEST)));
            assert!(!hub.lock().unwrap().user_requests_supported());
        }
        let foreign=phone(
            State(hub.clone()), "/phone/poll".parse().unwrap(),
            Json(json!({"session":"00000000000000000000000000000000","user_requests_supported":true}))
        ).await;
        assert!(matches!(foreign, Err(StatusCode::UNAUTHORIZED)));
        assert!(!hub.lock().unwrap().user_requests_supported());
        let _ = phone(
            State(hub.clone()),
            "/phone/poll".parse().unwrap(),
            Json(json!({"session":session["session"],"user_requests_supported":true})),
        )
        .await
        .unwrap();
        {
            let h = hub.lock().unwrap();
            assert!(h.user_requests_supported());
            assert!(!h.permits("android"));
        }
        let _ = phone(
            State(hub.clone()),
            "/phone/poll".parse().unwrap(),
            Json(json!({"session":session["session"]})),
        )
        .await
        .unwrap();
        assert!(!hub.lock().unwrap().user_requests_supported());
    }
}

#[cfg(test)]
mod phone_wake_http_tests {
    use super::*;

    #[tokio::test(start_paused = true)]
    async fn ordinary_listener_wait_uses_same_bearer_and_body_limit() {
        use axum::{body::Body, http::Request};
        use tower::ServiceExt;
        let hub = Arc::new(Mutex::new(Hub::default()));
        let key = "a".repeat(64);
        let app = phone_router(hub.clone(), key.clone());
        let session = hub.lock().unwrap().connect(vec!["android".into()],
            AppControlAdmission::Unadmitted, vec![], 0).unwrap();
        let valid = json!({"session":session["session"],"revision":0}).to_string();
        let request = |key: &str, body: String| Request::builder().method("POST")
            .uri("/phone/wait").header("content-type","application/json")
            .header("authorization",format!("Bearer {key}")).body(Body::from(body)).unwrap();
        let unauthorized = app.clone().oneshot(request("wrong", valid.clone())).await.unwrap();
        assert_eq!(unauthorized.status(), StatusCode::UNAUTHORIZED);
        let oversized = app.clone().oneshot(request(&key, " ".repeat(33 * 1024))).await.unwrap();
        assert_eq!(oversized.status(), StatusCode::PAYLOAD_TOO_LARGE);
        let response = app.oneshot(request(&key, valid)).await.unwrap();
        assert_eq!(response.status(), StatusCode::OK);
    }

    #[tokio::test]
    async fn actual_poll_unavailable_completes_only_original_generation_without_route_authority() {
        let hub = Arc::new(Mutex::new(Hub::default()));
        let call = |path: &str, value| phone_request(hub.clone(), path.parse().unwrap(), value);
        let connected = call("/phone/session", json!({"targets":["android"]})).unwrap().0;
        let id = connected["session"].as_str().unwrap();
        let (mut waiter, _) = hub.lock().unwrap().begin_fact_wait(id).unwrap();
        let generation = hub.lock().unwrap().fact_request_id().unwrap();
        assert!(matches!(call("/phone/poll", json!({"session":id,"facts_request_id":generation})),
            Err(StatusCode::BAD_REQUEST)));
        call("/phone/poll", json!({"session":id,"facts_request_id":generation+1,"facts_unavailable":true})).unwrap();
        assert!(!waiter.completed());
        let result = call("/phone/poll", json!({"session":id,"facts_request_id":generation,
            "facts_unavailable":true,"command_admission":"user_locked"})).unwrap().0;
        assert!(result["request"].is_null() && result.get("facts_request_id").is_none());
        assert!(waiter.ready().await && waiter.unavailable());
        let h = hub.lock().unwrap();
        assert!(!h.file_routes_fresh() && h.command_admission().is_some());
        assert!(h.fact_wait_current(id, &waiter));
    }

    #[tokio::test]
    async fn heartbeat_uses_same_listener_bearer_and_strict_session_only_shape() {
        use axum::{body::Body, http::Request};
        use tower::ServiceExt;
        let hub=Arc::new(Mutex::new(Hub::default()));
        let key="a".repeat(64);
        let app=phone_router(hub.clone(),key.clone());
        let session=hub.lock().unwrap().connect(vec!["android".into()],
            AppControlAdmission::Unadmitted,vec![],0).unwrap();
        let valid=json!({"session":session["session"]});
        let request=|key:&str,body:Value|Request::builder().method("POST")
            .uri("/phone/heartbeat").header("content-type","application/json")
            .header("authorization",format!("Bearer {key}")).body(Body::from(body.to_string())).unwrap();
        assert_eq!(app.clone().oneshot(request("wrong",valid.clone())).await.unwrap().status(),StatusCode::UNAUTHORIZED);
        assert_eq!(app.clone().oneshot(request(&key,json!({"session":session["session"],"command_admission":"ready_background"}))).await.unwrap().status(),StatusCode::BAD_REQUEST);
        assert_eq!(app.clone().oneshot(request(&key,json!({"session":"wrong"}))).await.unwrap().status(),StatusCode::UNAUTHORIZED);
        assert_eq!(app.oneshot(request(&key,valid)).await.unwrap().status(),StatusCode::OK);
    }

    #[tokio::test(start_paused = true)]
    async fn wait_is_advisory_exact_owner_and_never_dispatches_a_job() {
        let hub = Arc::new(Mutex::new(Hub::default()));
        let call = |path: &str, input| phone(State(hub.clone()), path.parse().unwrap(), Json(input));
        let connected = call("/phone/session", json!({"targets":["android"]})).await.unwrap().0;
        let id = connected["session"].as_str().unwrap();
        let poll = call("/phone/poll", json!({"session":id})).await.unwrap().0;
        let rev = poll["wake_revision"].as_u64().unwrap();
        for input in [
            json!({"session":id,"revision":null}),
            json!({"session":id,"revision":rev,"process_generation":9}),
        ] {
            assert!(matches!(call("/phone/wait", input).await, Err(StatusCode::BAD_REQUEST)));
        }
        assert!(matches!(call("/phone/wait", json!({"session":"foreign","revision":rev})).await,
            Err(StatusCode::UNAUTHORIZED)));
        let job = hub.lock().unwrap().submit("owner", "android",
            serde_json::from_value(json!({"action":"shell_identity"})).unwrap(),
            state::Continuations::default()).unwrap();
        let changed = call("/phone/wait", json!({"session":id,"revision":rev})).await.unwrap().0;
        assert_ne!(changed["revision"], rev);
        // Only the ordinary poll, not wait, makes the first real offer.
        assert!(matches!(call("/phone/claim", json!({"session":id,"id":job["id"]})).await,
            Err(StatusCode::CONFLICT)));
        let offered = call("/phone/poll", json!({"session":id})).await.unwrap().0;
        assert_eq!(offered["request"]["id"], job["id"]);
    }
}
