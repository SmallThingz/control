pub mod files;
mod lifecycle;
#[cfg(target_os = "android")]
mod policy_jni;
mod report;
mod selection;
mod state;
use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, Request, State},
    http::StatusCode,
    middleware::{self, Next},
    response::{IntoResponse, Response},
    routing::post,
};
use rmcp::{
    ErrorData, ServerHandler,
    model::*,
    service::{RequestContext, RoleServer},
    transport::streamable_http_server::{
        StreamableHttpServerConfig, StreamableHttpService, session::local::LocalSessionManager,
    },
};
use serde_json::{Value, json};
pub use state::allowed_action;
use state::{Action, Continuations, Hub, random_id};
use std::{
    io,
    sync::{Arc, Mutex},
};
use subtle::ConstantTimeEq;
use tokio::net::TcpListener;

#[derive(Clone)]
struct Phone {
    hub: Arc<Mutex<Hub>>,
    owner: String,
    selection: Arc<Mutex<selection::Selection>>,
}
fn object(properties: Value, required: &[&str]) -> serde_json::Map<String, Value> {
    json!({"type":"object","properties":properties,"required":required,"additionalProperties":false}).as_object().unwrap().clone()
}
fn mode_schema() -> Value {
    json!({"type":"string", "enum":["termux", "android", "shizuku", "root"]})
}

fn command_fields() -> Value {
    json!({
        "executable":{"type":"string", "description":"Absolute path to the executable"},
        "argv":{"type":"array", "items":{"type":"string"}, "maxItems":64, "description":"Arguments following the executable"},
        "cwd":{"type":"string", "description":"Absolute working directory"}
    })
}

fn cancel_continuation_schema() -> Value {
    json!({"type":"boolean", "description":"Return a private cancellation proof for this new request"})
}

fn continuations(
    args: &mut JsonObject,
    allow_receipt: bool,
) -> Result<Continuations, &'static str> {
    let receipt = match args.remove("receipt_continuation") {
        Some(Value::Bool(flag)) if allow_receipt => flag,
        None => false,
        _ => return Err("Invalid receipt continuation option"),
    };
    let cancel = match args.remove("cancel_continuation") {
        Some(Value::Bool(flag)) => flag,
        None => false,
        _ => return Err("Invalid cancel continuation option"),
    };
    Ok(Continuations { receipt, cancel })
}

fn action_schema(android: bool) -> JsonObject {
    let mut names = vec![
        "show_controls",
        "browser_open",
        "browser_back",
        "browser_forward",
        "browser_reload",
        "browser_scroll",
        "browser_links",
        "browser_follow",
        "cdp_status",
        "cdp_open",
        "cdp_back",
        "cdp_forward",
        "cdp_reload",
    ];
    if android {
        names.extend([
            "status",
            "snapshot",
            "click",
            "scroll_forward",
            "scroll_backward",
        ]);
    } else {
        names.extend([
            "workspace_status",
            "open_termux",
            "shell_identity",
            "execution_status",
            "shell_exec",
        ]);
    }
    let mut properties = json!({
        "action": {"type":"string", "enum":names},
        "url":{"type":"string", "description":"HTTPS navigation destination for browser_open or cdp_open", "maxLength":2048},
        "direction":{"type":"string", "enum":["up","down"]},
        "ref":{"type":"string", "description":"Opaque reference from this session's locally reviewed browser_links or cross-app snapshot"}
    });
    properties["target"] = json!({
        "type":"string", "enum": if android { vec!["android"] } else { vec!["termux", "android", "shizuku", "root"] },
        "description":"Target for this action. Specify it when separate calls may use different MCP sessions."
    });
    properties["cancel_continuation"] = cancel_continuation_schema();
    if !android {
        properties["receipt_continuation"] = json!({
            "type":"boolean", "description":"Return a private read-only receipt proof for this new request"
        });
        properties["command"] = json!({
            "type":"object", "description":"Exact command for one shell_exec within the enabled session scope",
            "required":["executable","argv","cwd"], "additionalProperties":false,
            "properties":command_fields()
        });
    }
    object(properties, &["action"])
}
impl ServerHandler for Phone {
    fn get_info(&self) -> ServerConfig {
        InitializeResult::new(ServerCapabilities::builder().enable_tools().build())
            .with_server_info(Implementation::new("rc", env!("CARGO_PKG_VERSION")).with_title("control"))
            .with_instructions("Use status for locally enabled targets. Select android and invoke execution_status for device-confirmed Termux, Shizuku, and su visibility. shell_identity on android, shizuku or root returns the effective UID and fixed workspace check. Root uses ordinary app-authorized su. Shizuku uses its granted broker UID, 0 for root or 2000 for shell, as approved locally at Start. cdp_status checks the optional RC browser adapter. Actions run within the targets and control scope enabled for the current phone session.")
    }
    async fn list_tools(
        &self,
        _: Option<PaginatedRequestParams>,
        _: RequestContext<RoleServer>,
    ) -> Result<ListToolsResult, ErrorData> {
        let id = json!({"id":{"type":"string"}});
        let mut receipt = id.clone();
        receipt["receipt_proof"] = json!({
            "type":"string", "pattern":"^[0-9a-f]{64}$",
            "description":"Private read-only proof returned by the original exec or invoke when requested"
        });
        let mut cancel = id;
        cancel["cancel_proof"] = json!({
            "type":"string", "pattern":"^[0-9a-f]{64}$",
            "description":"Private cancellation proof from the original submission. Required when cancelling from another MCP session."
        });
        let read_only = ToolAnnotations::new().read_only(true).idempotent(true);
        let mut exec = command_fields();
        exec["mode"] = mode_schema();
        exec["receipt_continuation"] =
            json!({"type":"boolean", "description":"Return a private read-only receipt proof"});
        exec["cancel_continuation"] = cancel_continuation_schema();
        Ok(ListToolsResult::with_all_items(vec![
            Tool::new(
                "status",
                "Check the phone connection and enabled execution modes",
                object(json!({}), &[]),
            )
            .with_annotations(read_only.clone()),
            Tool::new(
                "mode",
                "Switch execution modes for this connection: Termux, Android, Shizuku, or Root",
                object(json!({"mode":mode_schema()}), &["mode"]),
            ),
            Tool::new(
                "exec",
                "Run one bounded command in an enabled phone execution mode. Use request_status for its receipt.",
                object(exec, &["mode", "executable", "argv", "cwd"]),
            ),
            Tool::new(
                "select",
                "Select an execution mode for this connection",
                object(
                    json!({"target":{"type":"string","enum":["termux","android","shizuku","root"]}}),
                    &["target"],
                ),
            ),
            Tool::new(
                "invoke",
                "Queue one action within the enabled phone session scope. Use request_status for its outcome.",
                action_schema(false),
            ),
            Tool::new(
                "android_cua",
                "Use Android for the current RC browser or cross-app control mode. Status reports the connection. Other actions return a request ID within the enabled session scope.",
                action_schema(true),
            ),
            Tool::new(
                "request_status",
                "Read this session's action receipt or continue a read using its private proof",
                object(receipt, &["id"]),
            )
            .with_annotations(read_only),
            Tool::new(
                "cancel",
                "Cancel a request before the phone claims it. Use its private cancellation proof after reconnecting.",
                object(cancel, &["id"]),
            ),
        ]))
    }
    async fn call_tool(
        &self,
        req: CallToolRequestParams,
        _: RequestContext<RoleServer>,
    ) -> Result<CallToolResponse, ErrorData> {
        let mut args = req.arguments.unwrap_or_default();
        let mut hub = self.hub.lock().unwrap();
        hub.sweep();
        let mut selection = self.selection.lock().unwrap();
        selection.observe(&hub);
        let explicit_target = match req.name.as_ref() {
            "invoke" | "android_cua" => args.remove("target"),
            _ => None,
        };
        let action_target = match explicit_target.as_ref() {
            Some(Value::String(target)) if hub.permits(target) => Ok(Some(target.as_str())),
            Some(_) => Err("Target is not enabled for this phone session"),
            None if req.name.as_ref() == "android_cua"
                && selection.current().is_some()
                && hub.permits("android") =>
            {
                Ok(Some("android"))
            }
            None => Ok(None),
        };
        let result = match req.name.as_ref() {
            "status" if args.is_empty() => {
                let mut status = json!({"connected":hub.connected(),"target":selection.display(),"allowed_targets":hub.targets()});
                if hub.app_control() {
                    status["app_control"] = json!(true);
                }
                Ok(status)
            }
            name @ ("mode" | "select") if args.len() == 1 => {
                let field = if name == "mode" { "mode" } else { "target" };
                match args.get(field).and_then(Value::as_str) {
                    Some(t @ ("termux" | "android" | "shizuku" | "root")) if hub.permits(t) => {
                        selection.choose(t);
                        Ok(if name == "mode" {
                            json!({"mode":t})
                        } else {
                            json!({"target":t})
                        })
                    }
                    _ => Err("Execution mode is not enabled for this phone session"),
                }
            }
            "exec" => {
                let mode = args.remove("mode");
                continuations(&mut args, true).and_then(|continuations| {
                    let mode = mode
                        .as_ref()
                        .and_then(Value::as_str)
                        .filter(|mode| hub.permits(mode))
                        .ok_or("Execution mode is not enabled for this phone session")?;
                    let action = serde_json::from_value::<Action>(
                        json!({"action":"shell_exec", "command":args}),
                    )
                    .map_err(|_| "Invalid command parameters")?;
                    hub.submit(&self.owner, mode, action, continuations)
                })
            }
            "android_cua"
                if action_target.map(|target| target.or(selection.current()))
                    != Ok(Some("android")) =>
            {
                Err("Select the Android PC or specify target android")
            }
            "android_cua"
                if args.len() == 1
                    && args.get("action").and_then(Value::as_str) == Some("status") =>
            {
                let mut status = json!({"connected":hub.connected(),"target":"android"});
                if hub.app_control() {
                    status["app_control"] = json!(true);
                }
                Ok(status)
            }
            "invoke"
                if args
                    .get("action")
                    .and_then(Value::as_str)
                    .is_some_and(state::cross_app_action) =>
            {
                Err("Use android_cua for cross-app actions")
            }
            "android_cua"
                if matches!(
                    args.get("action").and_then(Value::as_str),
                    Some("execution_status" | "shell_identity" | "shell_exec")
                ) =>
            {
                Err("Use invoke for execution actions")
            }
            "invoke" | "android_cua" => continuations(&mut args, req.name.as_ref() == "invoke")
                .and_then(|continuations| {
                    let a = serde_json::from_value::<Action>(Value::Object(args))
                        .map_err(|_| "Invalid action parameters")?;
                    if !hub.connected() {
                        return Err("Phone session is disconnected");
                    }
                    let target = action_target?
                        .or_else(|| {
                            if req.name.as_ref() == "invoke" {
                                selection.for_diagnostic(&a.action, &hub)
                            } else {
                                selection.current()
                            }
                        })
                        .ok_or(
                            "Phone pairing changed. Select a target or specify one in the action",
                        )?;
                    hub.submit(&self.owner, target, a, continuations)
                }),
            "request_status"
                if args.len() == 1 || (args.len() == 2 && args.contains_key("receipt_proof")) =>
            {
                args.get("id")
                    .and_then(Value::as_str)
                    .ok_or("Missing id")
                    .and_then(|id| match args.get("receipt_proof") {
                        Some(Value::String(proof)) => hub.receipt_with_proof(id, proof),
                        None => hub.receipt(&self.owner, id),
                        _ => Err("Invalid receipt proof"),
                    })
            }
            "cancel"
                if args.len() == 1 || (args.len() == 2 && args.contains_key("cancel_proof")) =>
            {
                args.get("id")
                    .and_then(Value::as_str)
                    .ok_or("Missing id")
                    .and_then(|id| match args.get("cancel_proof") {
                        Some(Value::String(proof)) => hub.cancel(&self.owner, id, Some(proof)),
                        None => hub.cancel(&self.owner, id, None),
                        _ => Err("Invalid cancel proof"),
                    })
            }
            _ => Err("Unknown tool or invalid arguments"),
        };
        Ok(match result {
            Ok(v) => CallToolResult::success(vec![ContentBlock::text(v.to_string())]),
            Err(e) => CallToolResult::error(vec![ContentBlock::text(e)]),
        }
        .into())
    }
}
async fn bearer(State(expected): State<Arc<String>>, req: Request, next: Next) -> Response {
    let matches = req
        .headers()
        .get("authorization")
        .is_some_and(|h| bool::from(h.as_bytes().ct_eq(expected.as_bytes())));
    if !matches {
        return StatusCode::UNAUTHORIZED.into_response();
    }
    next.run(req).await
}
async fn phone(
    State(hub): State<Arc<Mutex<Hub>>>,
    uri: axum::http::Uri,
    Json(v): Json<Value>,
) -> Result<Json<Value>, StatusCode> {
    let obj = v.as_object().ok_or(StatusCode::BAD_REQUEST)?;
    let mut h = hub.lock().unwrap();
    h.sweep();
    if uri.path() == "/phone/session" {
        let (targets, app_control) = if obj.is_empty() {
            (vec!["termux".into(), "android".into()], false)
        } else {
            let targets =
                serde_json::from_value(obj.get("targets").ok_or(StatusCode::BAD_REQUEST)?.clone())
                    .map_err(|_| StatusCode::BAD_REQUEST)?;
            let app_control = match obj.len() {
                1 => false,
                2 => obj
                    .get("app_control")
                    .and_then(Value::as_bool)
                    .ok_or(StatusCode::BAD_REQUEST)?,
                _ => return Err(StatusCode::BAD_REQUEST),
            };
            (targets, app_control)
        };
        return h.connect(targets, app_control).map(Json);
    }
    let string = |k: &str| {
        obj.get(k)
            .and_then(Value::as_str)
            .ok_or(StatusCode::BAD_REQUEST)
    };
    h.authenticate(string("session")?)?;
    match (uri.path(), obj.len()) {
        ("/phone/targets", 2) => {
            let targets =
                serde_json::from_value(obj.get("targets").ok_or(StatusCode::BAD_REQUEST)?.clone())
                    .map_err(|_| StatusCode::BAD_REQUEST)?;
            h.add_targets(targets)
        }
        ("/phone/poll", 1) => Ok(h.poll()),
        ("/phone/claim", 2) => h.claim(string("id")?),
        ("/phone/result", 3) => h.finish(string("id")?, string("outcome")?, None),
        ("/phone/result", 4) => {
            let (key, value) = obj
                .iter()
                .find(|(k, _)| !matches!(k.as_str(), "session" | "id" | "outcome"))
                .ok_or(StatusCode::BAD_REQUEST)?;
            let report =
                serde_json::from_value(json!({key:value})).map_err(|_| StatusCode::BAD_REQUEST)?;
            h.finish(string("id")?, string("outcome")?, Some(report))
        }
        ("/phone/disconnect", 1) => {
            h.disconnect();
            Ok(json!({"ok":true}))
        }
        _ => Err(StatusCode::BAD_REQUEST),
    }
    .map(Json)
}
fn valid_token(s: &str) -> bool {
    s.len() == 64
        && s.bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}
pub async fn serve(
    mcp: TcpListener,
    device: TcpListener,
    mcp_token: String,
    pair_token: String,
) -> io::Result<()> {
    if !valid_token(&mcp_token)
        || !valid_token(&pair_token)
        || mcp_token == pair_token
        || !mcp.local_addr()?.ip().is_loopback()
        || !device.local_addr()?.ip().is_loopback()
    {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "Loopback listeners and two independent 64-character lowercase hex keys required",
        ));
    }
    let hub = Arc::new(Mutex::new(Hub::default()));
    let shared = hub.clone();
    // Streamable HTTP factory and per-instance state follow codex-free src/bridge.rs.
    let mut config = StreamableHttpServerConfig::default();
    config.json_response = true;
    let service = StreamableHttpService::new(
        move || {
            let mut selection = selection::Selection::default();
            {
                let mut hub = shared.lock().unwrap();
                hub.sweep();
                selection.observe(&hub);
            }
            Ok(Phone {
                hub: shared.clone(),
                owner: random_id(),
                selection: Arc::new(Mutex::new(selection)),
            })
        },
        Arc::new(LocalSessionManager::default()),
        config,
    );
    let mcp_app =
        Router::new()
            .nest_service("/mcp", service)
            .layer(middleware::from_fn_with_state(
                Arc::new(format!("Bearer {mcp_token}")),
                bearer,
            ));
    let mut app = Router::new();
    for path in ["session", "targets", "poll", "claim", "result", "disconnect"] {
        app = app.route(&format!("/phone/{path}"), post(phone));
    }
    let app = app
        .with_state(hub)
        .layer(DefaultBodyLimit::max(16384))
        .layer(middleware::from_fn_with_state(
            Arc::new(format!("Bearer {pair_token}")),
            bearer,
        ));
    tokio::select! {r=axum::serve(mcp,mcp_app).into_future()=>r,r=axum::serve(device,app).into_future()=>r}
}
