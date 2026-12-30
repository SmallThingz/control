use crate::{
    app_tools::{AppTools, tool_error},
    binary_transfer, cat_image,
    files::{Attachment, FileRequest, TransferKind},
    mcp_provider::ProviderRequest,
    memory, messaging,
    process::{DEFAULT_READ_LIMIT, DEFAULT_YIELD_MS, ProcessAction, ProcessInput, ProcessStart},
    state::{Continuations, Hub, ReferenceAccess, random_id},
    submissions::Admission,
    user_request::UserRequest,
};
use rmcp::{
    ErrorData, ServerHandler,
    model::*,
    service::{RequestContext, RoleServer},
};
use serde_json::{Value, json};
use std::sync::{Arc, Mutex};

// Base64 belongs to the MCP blob wire format. Keep only one large resource read in flight.
static RESOURCE_READER: tokio::sync::Semaphore = tokio::sync::Semaphore::const_new(1);

const MODES: &[&str] = &["termux", "android", "shizuku", "root"];
mod modules;

type ToolReply = Result<Value, &'static str>;

enum PrepareRouteError {
    NeedsFacts,
    Invalid(&'static str),
}
impl From<&'static str> for PrepareRouteError {
    fn from(error: &'static str) -> Self { Self::Invalid(error) }
}
struct PreparedRoute {
    mode: String,
    cwd: Option<String>,
    uid: Option<u32>,
    marker: Option<crate::files::destination::Marker>,
    file_only: bool,
    normalized_path: Option<String>,
}
enum SubmitProgress { Ready(Value), NeedsFacts(JsonObject) }
enum DeferredWork { Submit { name: String, args: JsonObject }, Mode }
struct DeferredFacts {
    work: DeferredWork,
    waiter: crate::phone_facts::Wait,
    remaining: std::time::Duration,
}
fn route_tool(name: &str) -> bool {
    matches!(name, "cd" | "context" | "exec" | "read" | "write" | "patch" | "delete"
        | "upload" | "download" | "cat_image")
}
fn borrowed_string<'a>(args: &'a JsonObject, name: &str, error: &'static str) -> Result<Option<&'a str>, &'static str> {
    match args.get(name) {
        Some(Value::String(value)) => Ok(Some(value)),
        None => Ok(None),
        _ => Err(error),
    }
}


// Internal request context only. The authenticated outer call owns inbox delivery.
#[derive(Clone)]
struct ScriptCallback;

#[derive(Clone)]
pub(super) struct Phone {
    pub(super) hub: Arc<Mutex<Hub>>,
    owner: String,
    app_tools: Option<Arc<AppTools>>,
    authority: Option<Arc<crate::pending_oauth::Authority>>,
}

fn object(properties: Value, required: &[&str]) -> JsonObject {
    json!({"type":"object", "properties":properties, "required":required, "additionalProperties":false})
        .as_object()
        .unwrap()
        .clone()
}

fn proof_schema(description: &str) -> Value {
    json!({"type":"string", "pattern":"^[0-9a-f]{64}$", "description":description})
}

fn queued(mut properties: Value, required: &[&str]) -> JsonObject {
    properties["request_key"] = json!({
        "type":"string", "pattern":"^[0-9a-f]{32}\\.[0-9]{1,20}\\.[0-9a-f]{64}$",
        "description":"Replay key."
    });
    properties["receipt_continuation"] = json!({
        "type":"boolean", "default":true, "description":"Return proof for later POSTs."
    });
    properties["cancel_continuation"] = json!({
        "type":"boolean", "description":"Return a pre-claim cancel proof."
    });
    object(properties, required)
}

fn flag(
    args: &mut JsonObject,
    name: &str,
    default: bool,
    invalid: &'static str,
) -> Result<bool, &'static str> {
    match args.remove(name) {
        Some(Value::Bool(value)) => Ok(value),
        None => Ok(default),
        _ => Err(invalid),
    }
}

fn string(
    args: &mut JsonObject,
    name: &str,
    invalid: &'static str,
) -> Result<Option<String>, &'static str> {
    match args.remove(name) {
        Some(Value::String(value)) => Ok(Some(value)),
        None => Ok(None),
        _ => Err(invalid),
    }
}

fn number(args: &mut JsonObject, name: &str, default: u64) -> Result<u64, &'static str> {
    match args.remove(name) {
        Some(value) => value.as_u64().ok_or("Invalid numeric parameter"),
        None => Ok(default),
    }
}

fn continuations(args: &mut JsonObject) -> Result<Continuations, &'static str> {
    Ok(Continuations {
        receipt: flag(
            args,
            "receipt_continuation",
            true,
            "Invalid receipt continuation option",
        )?,
        cancel: flag(
            args,
            "cancel_continuation",
            false,
            "Invalid cancel continuation option",
        )?,
        ..Continuations::default()
    })
}

impl Phone {
    pub(super) fn new(hub: Arc<Mutex<Hub>>, app_tools: Option<Arc<AppTools>>) -> Self {
        Self {
            hub,
            owner: random_id(),
            app_tools,
            authority: None,
        }
    }

    pub(super) fn new_gated(hub: Arc<Mutex<Hub>>, app_tools: Option<Arc<AppTools>>, authority: Arc<crate::pending_oauth::Authority>) -> Self {
        let mut phone = Self::new(hub, app_tools);
        phone.authority = Some(authority);
        phone
    }
    pub(crate) fn check_gate(&self) -> Result<(), ErrorData> {
        if self.authority.as_ref().is_some_and(|a| !a.is_alive()) {
            return Err(ErrorData::invalid_request("OAuth listener closed", None));
        }
        Ok(())
    }

    async fn call_app_tool(
        &self,
        name: &str,
        args: JsonObject,
        actor: Option<&str>,
        session: Option<&str>,
        context: &RequestContext<RoleServer>,
        fact_owner: Option<crate::phone_facts::Owner>,
    ) -> CallToolResult {
        let is_messaging = name == "messaging";
        if is_messaging && actor.is_none() {
            return tool_error(messaging::IDENTITY_REQUIRED);
        }
        let deadline = is_messaging.then(|| std::time::Instant::now() + messaging::TIMEOUT);
        let cancellation = context.ct.clone();
        let session = session.map(str::to_owned);
        let actor = actor.map(str::to_owned);
        let hub = self.hub.clone();
        let resources = self.app_tools.clone();
        let name = name.to_owned();
        let authority = self.authority.clone();
        let work = tokio::task::spawn_blocking(move || {
            let _data = resources
                .as_ref()
                .map(|_| crate::app_tools::lock_tool_data());
            // Acquire only after TOOL_DATA; close publishes revocation first and then
            // waits for this synchronous operation, including persisted mutations.
            let _admission = match authority.as_ref() {
                Some(authority) => match authority.enter() {
                    Some(guard) => Some(guard), None => return tool_error("OAuth listener closed"),
                },
                None => None,
            };
            let active = {
                let mut hub = hub.lock().unwrap();
                hub.sweep();
                session
                    .as_deref()
                    .is_some_and(|id| hub.app_tool_session() == Some(id)
                        && fact_owner.as_ref().is_none_or(|owner| hub.fact_owner_current(id, owner)))
            };
            if cancellation.is_cancelled() {
                return tool_error("App tool was cancelled.");
            }
            if deadline.is_some_and(|deadline| std::time::Instant::now() >= deadline) {
                return tool_error(messaging::TIMEOUT_ERROR);
            }
            let app = resources.as_deref().filter(|_| active);
            let args = Value::Object(args);
            match name.as_str() {
                "skills" => AppTools::call_skills(app, &args),
                "memory" => app.map_or_else(
                    || tool_error("App memory requires a connected phone."),
                    |app| app.call_memory(&args),
                ),
                "messaging" => match (app, actor) {
                    (Some(app), Some(actor)) => match app.topics.as_deref() {
                        Some(engine) => messaging::call(engine, &actor, args),
                        None => tool_error("Messaging is unavailable."),
                    },
                    _ => tool_error("Messaging requires a connected phone."),
                },
                _ => tool_error("Unknown tool"),
            }
        });
        let result = if is_messaging {
            match tokio::time::timeout(messaging::TIMEOUT, work).await {
                Ok(result) => result,
                Err(_) => return tool_error(messaging::TIMEOUT_ERROR),
            }
        } else {
            work.await
        };
        result.unwrap_or_else(|_| tool_error("App tool is unavailable."))
    }

    fn mode(hub: &Hub) -> Value {
        let mut status = json!({"connected":hub.connected(), "allowed_modes":hub.targets(), "user_requests_supported":hub.user_requests_supported()});
        if let Some(admission) = hub.command_admission() {
            status["command_admission"] = json!(admission);
        }
        if hub.app_control() {
            status["app_control"] = json!(true);
        }
        if !hub.process_modes().is_empty() {
            status["process_modes"] = json!(hub.process_modes());
        }
        if let Some((scope, time)) = hub.request_scope() {
            status["request_scope"] = json!(scope);
            status["request_time"] = json!(time);
        }
        status
    }

    fn submit(&self, hub: &mut Hub, name: &str, args: JsonObject) -> ToolReply {
        match self.submit_attempt(hub, name, args)? {
            SubmitProgress::Ready(reply) => Ok(reply),
            SubmitProgress::NeedsFacts(_) => Err("Phone file routing facts unavailable"),
        }
    }

    fn submit_attempt(&self, hub: &mut Hub, name: &str, mut args: JsonObject)
        -> Result<SubmitProgress, &'static str>
    {
        let key = string(&mut args, "request_key", "Invalid request key")?;
        let ticket = match key.as_deref() {
            Some(key) => match hub.submissions()?.check(key, name, &args)? {
                Admission::Replay(reply) => return Ok(SubmitProgress::Ready(reply)),
                Admission::New(ticket) => Some(ticket),
            },
            None => None,
        };
        // Validate these exact original options before any fact demand.
        let prepared = if route_tool(name) {
            for (option, error) in [("receipt_continuation", "Invalid receipt continuation option"),
                ("cancel_continuation", "Invalid cancel continuation option")] {
                if args.get(option).is_some_and(|v| !v.is_boolean()) { return Err(error); }
            }
            match Self::prepare_route(hub, name, &args) {
                Ok(route) => Some(route),
                Err(PrepareRouteError::Invalid(error)) => return Err(error),
                Err(PrepareRouteError::NeedsFacts) => {
                    // Drop temporary replay reservation before the caller
                    // awaits. The original argument allocation stays owned.
                    drop(ticket);
                    if let Some(key) = key { args.insert("request_key".into(), json!(key)); }
                    return Ok(SubmitProgress::NeedsFacts(args));
                }
            }
        } else { None };
        let reply = self.dispatch_submission(hub, name, args, prepared)?;
        if let Some(ticket) = ticket { hub.submissions()?.remember(ticket, &reply); }
        Ok(SubmitProgress::Ready(reply))
    }

    fn submit_or_defer(&self, hub: &mut Hub, name: &str, args: JsonObject, session: Option<&str>,
        deferred: &mut Option<DeferredFacts>) -> Option<ToolReply>
    {
        match self.submit_attempt(hub, name, args) {
            Ok(SubmitProgress::Ready(reply)) => Some(Ok(reply)),
            Err(error) => Some(Err(error)),
            Ok(SubmitProgress::NeedsFacts(args)) => {
                let Some(session) = session else { return Some(Err("Phone session unavailable")); };
                match hub.begin_fact_wait(session) {
                    Ok((waiter, remaining)) => {
                        *deferred = Some(DeferredFacts { work: DeferredWork::Submit {
                            name: name.to_owned(), args }, waiter, remaining });
                        None
                    }
                    Err(error) => Some(Err(error)),
                }
            }
        }
    }

    fn discover(&self, hub: &mut Hub, args: JsonObject) -> ToolReply {
        if args.contains_key("mode") {
            self.submit(hub, "mcp_get", args)
        } else {
            modules::discover(args)
        }
    }

    fn prepare_route(hub: &Hub, name: &str, args: &JsonObject)
        -> Result<PreparedRoute, PrepareRouteError>
    {
        let context = borrowed_string(args, "ctx", "Invalid directory context")?;
        let mode = borrowed_string(args, "mode", "Invalid execution mode")?;
        let file_tool = name != "exec";
        let mutation = matches!(name, "write" | "patch" | "delete" | "upload");
        if context.is_some() && mode.is_some() {
            return Err("Use either ctx or mode".into());
        }
        let directory = context.map(|ctx| hub.directory(ctx)).transpose()?;
        let requested = directory.map(|d| d.target.as_str()).or(mode);
        let mut cwd = directory.map(|d| d.path.clone());
        let mut uid = directory.map(|d| d.uid);
        let bound = directory.and_then(|d| d.file_route.as_ref());
        if requested.is_some_and(|mode| !MODES.contains(&mode) || !hub.permits(mode)) {
            return Err("Target is not enabled for this phone session".into());
        }
        if !file_tool && let Some(dir) = directory {
            if dir.file_only { return Err("This directory context is scoped to file operations".into()); }
            if let Some(marker) = bound {
                if !hub.file_routes_fresh() { return Err(PrepareRouteError::NeedsFacts); }
                let (_, authority, current) = hub.file_destination(&dir.path, false, requested)?;
                if current != *marker || authority.uid != dir.uid {
                    return Err("Directory context authority changed".into());
                }
            }
        }
        let file_only = name == "cd" && (requested.is_none() || directory.is_some_and(|d| d.file_only));
        let mut mode = requested.map(str::to_owned);
        let mut marker = None;
        let mut normalized_path = None;
        if file_tool {
            let path = if name == "context" {
                if args.contains_key("path") || args.contains_key("op") { return Err("Context does not accept a path or operation".into()); }
                cwd.clone().ok_or("Use ctx from a successful cd")?
            } else {
                let path = args.get("path").and_then(Value::as_str).filter(|s| !s.is_empty())
                    .ok_or("Missing file path")?;
                if path.starts_with('/') { path.into() } else {
                    format!("{}/{path}", cwd.as_deref().ok_or("Relative paths require ctx")?.trim_end_matches('/'))
                }
            };
            if path.len() > 4096 || path.chars().any(char::is_control) {
                return Err("Invalid file path".into());
            }
            if requested.is_none() || bound.is_some() || hub.guards_explicit_destination(&path) {
                if !hub.file_routes_fresh() { return Err(PrepareRouteError::NeedsFacts); }
                let (path, authority, resolved) = hub.file_destination(&path, mutation, requested)?;
                if uid.is_some_and(|u| u != authority.uid) || bound.is_some_and(|b| b != &resolved) {
                    return Err("Directory context does not authorize this destination".into());
                }
                if name == "context" { cwd = Some(path); } else {
                    normalized_path = Some(path);
                    if name == "cd" { cwd = Some(resolved.root.clone()); }
                }
                mode = Some(authority.target.into());
                uid = Some(authority.uid);
                marker = Some(resolved);
            }
        }
        Ok(PreparedRoute { mode: mode.ok_or("Supply mode or ctx")?, cwd, uid, marker, file_only, normalized_path })
    }

    fn dispatch_submission(&self, hub: &mut Hub, name: &str, mut args: JsonObject,
        prepared: Option<PreparedRoute>) -> ToolReply {
        if name == "interact" {
            return self.interact(hub, args);
        }
        let mut continuations = continuations(&mut args)?;
        if name == "mcp_get" {
            return hub.submit_provider(&self.owner, modules::plugins(args)?, continuations);
        }
        if name == "requests" {
            let request: UserRequest = serde_json::from_value(Value::Object(args))
                .map_err(|_| "Invalid user request parameters")?;
            return hub.submit_user_request(&self.owner, request, continuations);
        }
        if name == "apps" {
            let request: ProviderRequest = serde_json::from_value(Value::Object(args))
                .map_err(|_| "Invalid Android MCP parameters")?;
            return hub.submit_provider(&self.owner, request, continuations);
        }
        if name == "ui" {
            if args.get("action").and_then(Value::as_str) == Some("browsers") {
                return hub.browsers();
            }
            if let Some(action) = args.get("action").and_then(Value::as_str)
                .filter(|action| action.starts_with("browser_") || action.starts_with("cdp_")).map(str::to_owned) {
                let browser = string(&mut args, "browser", "Invalid browser ID")?;
                let resolved = hub.browser_action(&action, browser.as_deref())?;
                if resolved == "browser_open_external" {
                    args.insert("browser_package".into(), json!(browser));
                }
                args.insert("action".into(), json!(resolved));
            }
            continuations.issue_reference = flag(
                &mut args,
                "ref_continuation",
                false,
                "Invalid reference continuation option",
            )?;
            let snapshot_id = string(&mut args, "snapshot_id", "Invalid snapshot ID")?;
            let proof = string(&mut args, "ref_proof", "Invalid reference proof")?;
            continuations.reference = match (snapshot_id, proof) {
                (Some(snapshot_id), Some(proof)) => Some(ReferenceAccess { snapshot_id, proof }),
                (None, None) => None,
                _ => return Err("Both snapshot_id and ref_proof are required"),
            };
            let action = args
                .get("action")
                .and_then(Value::as_str)
                .ok_or("Invalid UI action")?;
            let mode = if action == "open_termux" {
                "termux"
            } else {
                "android"
            };
            let action = serde_json::from_value(Value::Object(args))
                .map_err(|_| "Invalid action parameters")?;
            return hub.submit(&self.owner, mode, action, continuations);
        }

        let PreparedRoute { mode, cwd, uid, marker, file_only, normalized_path } =
            prepared.ok_or("Unknown tool")?;
        args.remove("ctx");
        args.remove("mode");
        continuations.file_only = file_only;
        continuations.file_route = marker;
        if let Some(path) = normalized_path { args.insert("path".into(), json!(path)); }
        match name {
            "cd" => {
                let path =
                    string(&mut args, "path", "Invalid directory path")?.ok_or("Missing path")?;
                if !args.is_empty() || (cwd.is_none() && !path.starts_with('/')) {
                    return Err("Use an absolute path with mode, or a path with ctx");
                }
                hub.submit_file(
                    &self.owner,
                    &mode,
                    FileRequest::Cd {
                        path,
                        cwd: cwd.unwrap_or_else(|| "/".into()),
                    },
                    continuations,
                    uid,
                )
            }
            "context" => {
                let path = cwd.ok_or("Use ctx from a successful cd")?;
                if args.insert("path".into(), json!(path)).is_some()
                    || args.insert("op".into(), json!(name)).is_some()
                {
                    return Err("Context does not accept a path or operation");
                }
                let file = serde_json::from_value(Value::Object(args))
                    .map_err(|_| "Invalid context parameters")?;
                hub.submit_file(&self.owner, &mode, file, continuations, uid)
            }
            "exec" => {
                if let Some(cwd) = cwd {
                    if args.insert("cwd".into(), json!(cwd)).is_some() {
                        return Err("Use either ctx or cwd");
                    }
                }
                let agent = string(&mut args, "agent", "Invalid reported agent label")?;
                let yield_ms = number(&mut args, "yield_ms", DEFAULT_YIELD_MS)?;
                let limit = number(&mut args, "limit", DEFAULT_READ_LIMIT)?;
                let command = serde_json::from_value(Value::Object(args))
                    .map_err(|_| "Invalid command parameters")?;
                hub.submit_process(
                    &self.owner,
                    &mode,
                    ProcessAction::Start(ProcessStart {
                        command,
                        yield_ms,
                        limit,
                        agent,
                    }),
                    continuations,
                    uid,
                )
            }
            "upload" | "download" | "cat_image" => {
                let kind = match name {
                    "upload" => TransferKind::Upload,
                    "download" => TransferKind::Download,
                    _ => TransferKind::CatImage,
                };
                let path = string(&mut args, "path", "Invalid file path")?
                    .filter(|path| !path.is_empty())
                    .ok_or("Missing path")?;
                let path = if path.starts_with('/') {
                    path
                } else {
                    let cwd = cwd.ok_or("Use an absolute path with mode, or a path with ctx")?;
                    format!("{}/{path}", cwd.trim_end_matches('/'))
                };
                let (attachment, expected_sha256) = if kind == TransferKind::Upload {
                    let source = args
                        .remove("file")
                        .ok_or("A native file attachment is required")?;
                    let attachment: Attachment = serde_json::from_value(source)
                        .map_err(|_| "Invalid native file attachment")?;
                    let expected = string(&mut args, "expected_sha256", "Invalid file hash")?
                        .unwrap_or_else(|| "missing".into());
                    (Some(attachment), Some(expected))
                } else {
                    (None, None)
                };
                if !args.is_empty() {
                    return Err("Invalid file transfer arguments");
                }
                let session = hub
                    .app_tool_session()
                    .ok_or("Phone session is disconnected")?;
                if !hub.permits(&mode) {
                    return Err("Target is not enabled for this phone session");
                }
                if kind != TransferKind::Upload
                    && !self
                        .app_tools
                        .as_ref()
                        .is_some_and(|app| app.snapshot_authority.is_some())
                {
                    return Err("File downloads and images require on-device MCP.");
                }

                let id = binary_transfer::new_id(session);
                hub.submit_file(
                    &self.owner,
                    &mode,
                    FileRequest::Transfer {
                        path,
                        kind,
                        id,
                        attachment,
                        expected_sha256,
                        channel: None,
                    },
                    continuations,
                    uid,
                )
            }
            "read" | "write" | "patch" | "delete" => {
                if args.insert("op".into(), json!(name)).is_some() {
                    return Err("The tool name selects the file operation");
                }
                if let Some(cwd) = cwd {
                    let path = string(&mut args, "path", "Invalid file path")?
                        .filter(|path| !path.is_empty())
                        .ok_or("Missing path")?;
                    let path = if path.starts_with('/') {
                        path
                    } else {
                        format!("{}/{path}", cwd.trim_end_matches('/'))
                    };
                    args.insert("path".into(), json!(path));
                }
                let file = serde_json::from_value(Value::Object(args))
                    .map_err(|_| "Invalid file parameters")?;
                hub.submit_file(&self.owner, &mode, file, continuations, uid)
            }
            _ => Err("Unknown tool"),
        }
    }

    fn interact(&self, hub: &mut Hub, mut args: JsonObject) -> ToolReply {
        let continuations = continuations(&mut args)?;
        let token = string(&mut args, "run", "Invalid run key")?.ok_or("Missing run key")?;
        let input = serde_json::from_value::<ProcessInput>(Value::Object(args))
            .map_err(|_| "Invalid process input")?;
        hub.interact(&self.owner, &token, input, continuations)
    }

    fn job(&self, hub: &mut Hub, mut args: JsonObject) -> ToolReply {
        let id = string(&mut args, "id", "Invalid request ID")?.ok_or("Missing id")?;
        let op = string(&mut args, "op", "Invalid job operation")?;
        match op.as_deref().unwrap_or("get") {
            "get" => {
                let proof = string(&mut args, "receipt_proof", "Invalid receipt proof")?;
                if !args.is_empty() {
                    return Err("Invalid job arguments");
                }
                match proof {
                    Some(proof) => hub.receipt_with_proof(&id, &proof),
                    None => hub.receipt(&self.owner, &id),
                }
            }
            "cancel" => {
                let proof = string(&mut args, "cancel_proof", "Invalid cancel proof")?;
                if !args.is_empty() {
                    return Err("Invalid job arguments");
                }
                hub.cancel(&self.owner, &id, proof.as_deref())
            }
            _ => Err("Invalid job operation"),
        }
    }
    fn snapshot_admitted(&self, session: &str, kind: TransferKind, id: &str, sha: &str) -> bool {
        let Some((target, uid)) = self
            .hub
            .lock()
            .unwrap()
            .snapshot_authority(session, kind, id, sha)
        else {
            return false;
        };
        let approved = self
            .app_tools
            .as_ref()
            .and_then(|app| app.snapshot_authority.as_ref())
            .is_some_and(|allowed| allowed(id, &target, uid));
        // A binder callback can wait while another request stops or replaces the pairing.
        approved
            && self
                .hub
                .lock()
                .unwrap()
                .snapshot_authority(session, kind, id, sha)
                == Some((target, uid))
    }

    fn retire_snapshot(&self, id: &str) {
        if let Some(app) = &self.app_tools {
            app.retire_snapshot(id);
        }
    }

    fn snapshot_block(
        &self,
        session: Option<&str>,
        kind: TransferKind,
        id: Option<&str>,
        file: &JsonObject,
    ) -> Result<ContentBlock, (&'static str, &'static str)> {
        let id = id.ok_or(("io", "File snapshot identity unavailable."))?;
        let sha = file
            .get("sha256")
            .and_then(Value::as_str)
            .ok_or(("io", "File snapshot identity unavailable."))?;
        let expired = ("expired", "File snapshot expired.");
        let session = session
            .filter(|session| binary_transfer::belongs_to(id, session))
            .ok_or(expired)?;
        if !self.snapshot_admitted(session, kind, id, sha) {
            return Err(expired);
        }

        if kind == TransferKind::Download {
            let name = file
                .get("name")
                .and_then(Value::as_str)
                .ok_or(("io", "File snapshot name unavailable."))?;
            let bytes = file
                .get("bytes")
                .and_then(Value::as_u64)
                .ok_or(("io", "File snapshot size unavailable."))?;
            return Ok(ContentBlock::resource_link(binary_transfer::resource(
                id, sha, name, bytes,
            )));
        }

        let data = self.app_tools.as_ref().and_then(|app| {
            binary_transfer::read_snapshot(
                &app.files_dir,
                id,
                sha,
                cat_image::MAX_IMAGE_BYTES as u64,
            )
        });
        if !self.snapshot_admitted(session, kind, id, sha) {
            self.retire_snapshot(id);
            return Err(expired);
        }
        cat_image::content(data.as_deref().ok_or(expired)?)
            .map_err(|message| ("wrong_file_type", message))
    }

    fn transfer_job(&self, mut value: Value, session: Option<&str>) -> CallToolResult {
        let mut extra = None;
        if let Some(file) = value.get_mut("file_result").and_then(Value::as_object_mut) {
            let id = file.remove("transfer_id");
            let kind = match file.get("op").and_then(Value::as_str) {
                Some("download") => Some(TransferKind::Download),
                Some("cat_image") => Some(TransferKind::CatImage),
                _ => None,
            };
            if let Some(kind) =
                kind.filter(|_| file.get("status").and_then(Value::as_str) == Some("ok"))
            {
                match self.snapshot_block(session, kind, id.as_ref().and_then(Value::as_str), file)
                {
                    Ok(block) => extra = Some(block),
                    Err((error, message)) => {
                        file.retain(|key, _| matches!(key.as_str(), "op" | "uid"));
                        file.insert("status".into(), json!("error"));
                        file.insert("error".into(), json!(error));
                        file.insert("message".into(), json!(message));
                        return CallToolResult::error(vec![ContentBlock::text(value.to_string())]);
                    }
                }
            }
        }
        let mut blocks = vec![ContentBlock::text(value.to_string())];
        blocks.extend(extra);
        CallToolResult::success(blocks)
    }
}

impl ServerHandler for Phone {
    fn supported_protocol_versions(&self) -> std::borrow::Cow<'static, [ProtocolVersion]> {
        std::borrow::Cow::Borrowed(crate::MCP_PROTOCOLS)
    }

    fn get_info(&self) -> ServerConfig {
        InitializeResult::new(ServerCapabilities::builder().enable_tools().enable_resources().build())
            .with_server_info(Implementation::new("rc", env!("CARGO_PKG_VERSION")).with_title("rc"))
            .with_instructions("Check mode first. Poll job with id and receipt_proof. Check file_result.status, process_result.type or mcp_result.status. Keep ctx, run, keys and proofs private. For a lost submission, replay identical args and request_key within 5 min. Use request_scope.request_time.<64 secure random lowercase hex digits>.")
    }

    async fn list_resources(
        &self,
        _: Option<PaginatedRequestParams>,
        _: RequestContext<RoleServer>,
    ) -> Result<ListResourcesResult, ErrorData> {
        self.check_gate()?;
        // File snapshots are retrieved only by owning their job receipt and resource link.
        Ok(ListResourcesResult::with_all_items(vec![]))
    }

    async fn read_resource(
        &self,
        request: ReadResourceRequestParams,
        context: RequestContext<RoleServer>,
    ) -> Result<ReadResourceResponse, ErrorData> {
        self.check_gate()?;
        let unavailable =
            || ErrorData::resource_not_found("File snapshot is no longer available.", None);
        let (id, sha256) =
            binary_transfer::resource_identity(&request.uri).ok_or_else(unavailable)?;
        let identity = (id.to_owned(), sha256.to_owned());
        let session = self
            .hub
            .lock()
            .unwrap()
            .app_tool_session()
            .ok_or_else(unavailable)?
            .to_owned();
        if !self.snapshot_admitted(&session, TransferKind::Download, id, sha256) {
            return Err(unavailable());
        }
        let holder = tokio::select! {
            _ = context.ct.cancelled() => return Err(unavailable()),
            permit = RESOURCE_READER.acquire() => permit.map_err(|_| unavailable())?,
        };
        if !self.snapshot_admitted(&session, TransferKind::Download, id, sha256) {
            self.retire_snapshot(id);
            return Err(unavailable());
        }
        let files = self
            .app_tools
            .as_ref()
            .ok_or_else(unavailable)?
            .files_dir
            .clone();
        let active = session.clone();
        let cancellation = context.ct.clone();
        let authority = self.authority.clone();
        let mut read = tokio::task::spawn_blocking(move || {
            let _holder = holder;
            binary_transfer::read_resource(&files, &active, &request.uri, || {
                cancellation.is_cancelled() || authority.as_ref().is_some_and(|a| !a.is_alive())
            })
        });
        let contents = tokio::select! {
            _ = context.ct.cancelled() => return Err(unavailable()),
            result = &mut read => result.ok().flatten(),
        };
        let Some(contents) = contents else {
            if context.ct.is_cancelled() {
                return Err(unavailable());
            }
            self.retire_snapshot(&identity.0);
            return Err(unavailable());
        };
        if !self.snapshot_admitted(&session, TransferKind::Download, &identity.0, &identity.1) {
            self.retire_snapshot(&identity.0);
            return Err(unavailable());
        }
        self.check_gate()?;
        Ok(ReadResourceResult::new(vec![contents])
            .with_ttl_ms(0)
            .with_cache_scope(CacheScope::Private)
            .into())
    }

    async fn list_tools(
        &self,
        _: Option<PaginatedRequestParams>,
        _: RequestContext<RoleServer>,
    ) -> Result<ListToolsResult, ErrorData> {
        self.check_gate()?;
        let mode = json!({"type":"string", "enum":MODES, "description":"Use allowed_modes, or process_modes for exec. Omit with ctx."});
        let ctx = proof_schema("From successful cd. Omit mode and cwd.");
        let path = json!({"type":"string", "description":"Absolute paths automatically select an authorized file target. Supply mode to select a backend or ctx for a verified directory."});
        let mut tools = vec![
            Tool::new(
                "mode",
                "Check connection and backends. Shizuku uses its broker UID. Android/Termux su needs its own grant.",
                object(json!({}), &[]),
            )
            .with_annotations(ToolAnnotations::new().read_only(true).idempotent(true)),
            Tool::new(
                "cd",
                "Verify a directory and return ctx. Omit mode for a file-only context. Explicit mode preserves supported exec use.",
                queued(
                    json!({
                        "mode":mode,
                        "ctx":ctx,
                        "path":path
                    }),
                    &["path"],
                ),
            ),
            Tool::new(
                "context",
                "Read all instruction pages for the verified directory before working.",
                queued(
                    json!({
                        "ctx":ctx,
                        "offset":{"type":"integer", "minimum":0, "default":0, "description":"Continue at next_offset."},
                        "limit":{"type":"integer", "minimum":4, "maximum":16384, "default":8192, "description":"UTF-8 page bytes."},
                        "expected_sha256":{"type":"string", "pattern":"^[0-9a-f]{64}$", "description":"For nonzero offsets, pass the previous page's sha256. Restart at 0 on change."}
                    }),
                    &["ctx"],
                ),
            )
            .with_annotations(ToolAnnotations::new().read_only(true)),
            Tool::new(
                "exec",
                "Start a process with executable and argv. Poll job for the first process_result, then use interact with the run key for further output or stdin.",
                queued(
                    json!({
                        "mode":mode,
                        "ctx":ctx,
                        "executable":{"type":"string", "description":"Absolute path."},
                        "argv":{"type":"array", "items":{"type":"string"}, "maxItems":64},
                        "cwd":{"type":"string", "description":"Required absolute path with mode."},
                        "agent":{"type":"string", "minLength":1, "maxLength":64,
                            "pattern":r"^[A-Za-z0-9._/@-](?:[A-Za-z0-9 ._/@-]{0,62}[A-Za-z0-9._/@-])?$",
                            "description":"Caller-supplied display label only."},
                        "yield_ms":{"type":"integer", "minimum":0, "maximum":5000, "default":1000, "description":"Wait for first output or exit."},
                        "limit":{"type":"integer", "minimum":4, "maximum":16384, "default":8192, "description":"First page, in child bytes."}
                    }),
                    &["executable", "argv"],
                ),
            ),
            Tool::new(
                "interact",
                "Read or control a run. For async js, omit queue options. Read from cursor 0, advance to next_cursor, then check answer and is_error on the closed empty page before reap. For exec, poll any returned job for process_result, drain to closed empty output, check output_end, delivered_seq and input_error, then stop to release. Write stdin with seq and text, or send eof.",
                queued(
                    json!({
                        "run":{"type":"string","pattern":"^(js-)?[0-9a-f]{64}$","description":"Run key from exec or async js."},
                        "op":{"type":"string", "enum":["read","write","eof","stop","reap"],"description":"reap releases a finished js run."},
                        "cursor":{"type":"integer", "minimum":0, "description":"0 or next_cursor, in bytes."},
                        "limit":{"type":"integer", "minimum":4, "maximum":16384, "default":8192, "description":"Max child bytes."},
                        "seq":{"type":"integer", "minimum":0, "description":"Start writes/EOF at 0. Advance on acceptance. Reuse seq for an exact retry."},
                        "text":{"type":"string", "description":"Stdin, 1–16,384 UTF-8 bytes."}
                    }),
                    &["run", "op"],
                ),
            ),
            Tool::new(
                "read",
                "Page UTF-8 files up to 8 MiB with SHA-256 and next_offset.",
                queued(
                    json!({
                        "mode":mode,
                        "ctx":ctx,
                        "path":path,
                        "offset":{"type":"integer", "minimum":0, "default":0, "description":"UTF-8 boundary. Resume at next_offset."},
                        "limit":{"type":"integer", "minimum":4, "maximum":16384, "default":8192, "description":"Max page bytes."}
                    }),
                    &["path"],
                ),
            )
            .with_annotations(ToolAnnotations::new().read_only(true)),
            Tool::new(
                "write",
                "Create or replace a UTF-8 file.",
                queued(
                    json!({
                        "mode":mode,
                        "ctx":ctx,
                        "path":path,
                        "text":{"type":"string", "description":"Full UTF-8 text, up to 32 KiB."},
                        "expected_sha256":{"type":"string", "pattern":"^([0-9a-f]{64}|missing)$", "description":"Whole-file hash or missing to create only."}
                    }),
                    &["path", "text", "expected_sha256"],
                ),
            ),
            Tool::new(
                "patch",
                "Replace a unique match in a UTF-8 file up to 8 MiB.",
                queued(
                    json!({
                        "mode":mode,
                        "ctx":ctx,
                        "path":path,
                        "old_text":{"type":"string", "minLength":1, "description":"One exact match. Both texts total up to 32 KiB UTF-8."},
                        "new_text":{"type":"string", "description":"Replacement."},
                        "expected_sha256":{"type":"string", "pattern":"^[0-9a-f]{64}$", "description":"Whole-file hash."}
                    }),
                    &["path", "old_text", "new_text", "expected_sha256"],
                ),
            ),
            modules::discover_tool(),
            modules::call_tool(),
            modules::js_tool(),
            Tool::new("browser",
                "Run JavaScript with the Control browser API. Try help(), control.status(), control.tabs() or control.snapshot(). Android uses the connected browser and its existing permissions.",
                control_core::Browser::WebView.schema().as_object().unwrap().clone()),

            Tool::new(
                "job",
                "Poll with id and receipt_proof. On completion check file_result.status, mcp_result.status or process_result for the operation's outcome. To cancel before claim, pass op:'cancel' and cancel_proof.",
                object(
                    json!({
                        "id":{"type":"string"},
                        "op":{"type":"string", "enum":["get","cancel"], "default":"get"},
                        "receipt_proof":proof_schema("For receipt reads."),
                        "cancel_proof":proof_schema("For pre-claim cancellation.")
                    }),
                    &["id"],
                ),
            ),
            Tool::new(
                "skills",
                "Browse skill resources.",
                object(json!({
                    "name":{"type":"string", "description":"Omit to list."},
                    "resource":{"type":"string", "description":"Relative path (default SKILL.md)."},
                    "offset":{"type":"integer", "minimum":0, "description":"Lines to skip."},
                    "limit":{"type":"integer", "minimum":1, "maximum":1000, "description":"Line limit."}
                }), &[]),
            )
            .with_annotations(ToolAnnotations::new().read_only(true).idempotent(true)),
            Tool::new("memory", memory::DESCRIPTION,
                memory::schema().as_object().expect("memory schema").clone()),
            Tool::new("messaging", messaging::DESCRIPTION, messaging::schema()),
        ];
        for tool in &mut tools {
            if matches!(tool.name.as_ref(), "mode" | "context" | "read" | "skills" | "mcp_get") {
                tool.annotations = Some(rmcp::model::ToolAnnotations::new()
                    .read_only(true).destructive(false).idempotent(true).open_world(false));
            }
        }
        Ok(ListToolsResult::with_all_items(tools))
    }

    async fn call_tool(
        &self,
        req: CallToolRequestParams,
        context: RequestContext<RoleServer>,
    ) -> Result<CallToolResponse, ErrorData> {
        let mut context = context;
        let mut name = req.name.as_ref();
        let mut args = Some(req.arguments.unwrap_or_default());
        if name == "browser" {
            let input = Value::Object(args.take().unwrap());
            let (code, _) = match control_core::Browser::WebView.request(input) {
                Ok(request) => request,
                Err(message) => return Ok(tool_error(&message).into()),
            };
            args = Some(JsonObject::from_iter([("code".into(), Value::String(code))]));
            // Apply the same privacy and pairing rules as other script calls.
            name = "js";
            context.extensions.insert(crate::script_tools::BrowserOnly);
        }
        let actor = messaging::actor(&context.meta);
        let credential = context.extensions.get::<axum::http::request::Parts>()
            .and_then(|parts| parts.extensions.get::<crate::http_auth::ScriptCredential>());
        let scope = credential.zip(actor.as_deref()).map(|(c, a)| (c.scope(a), c.0));
        let script_io = name == "interact" && args.as_ref()
            .and_then(|a| a.get("run")).and_then(Value::as_str).is_some_and(|s| s.starts_with("js-"));
        let mut capture = scope.as_ref().map(|_| crate::script_history::ScriptHistory::capture(
            name, args.as_ref().unwrap(),
        ));
        let mut deferred = None;
        let (session, mut existing) = {
            let _admission = match self.authority.as_ref() {
                Some(authority) => Some(authority.enter().ok_or_else(|| ErrorData::invalid_request("OAuth listener closed", None))?),
                None => None,
            };
            let mut hub = self.hub.lock().unwrap();
            self.check_gate()?;
            hub.sweep();
            let session = hub.app_tool_session().map(str::to_owned);
            if let (Some((scope, _)), Some(capture)) = (scope.as_ref(), capture.as_mut()) {
                hub.bind_history_share(scope, capture);
            }
            if let Some(owner) = context.extensions.get::<crate::script_tools::ScriptOwner>() {
                if context.ct.is_cancelled() {
                    return Ok(tool_error("js cancelled").into());
                }
                if session.as_deref() != Some(owner.pairing.as_str()) {
                    return Ok(tool_error("The phone pairing for this script ended").into());
                }
            }
            let existing = match name {
                "interact" if script_io => None,
                "skills" | "memory" | "messaging" | "js" => None,
                "mode" if args.as_ref().is_some_and(JsonObject::is_empty) => {
                    if let Some(id) = session.as_deref().filter(|_| hub.command_admission().is_none()) {
                        match hub.begin_fact_wait(id) {
                            Ok((waiter, remaining)) => {
                                deferred = Some(DeferredFacts { work: DeferredWork::Mode, waiter, remaining });
                                None
                            }
                            Err(error) => Some(Err(error)),
                        }
                    } else {
                        let mut mode = Self::mode(&hub);
                        if self.app_tools.is_some() { mode["openai_session_present"] = json!(actor.is_some()); }
                        Some(Ok(mode))
                    }
                }
                "mode" => Some(Err("Mode takes no arguments")),
                "cd" | "context" | "exec" | "interact" | "read" | "write" | "patch" => {
                    self.submit_or_defer(&mut hub, name, args.take().unwrap_or_default(), session.as_deref(), &mut deferred)
                }
                "mcp_get" => Some(self.discover(&mut hub, args.take().unwrap_or_default())),
                "mcp" => match modules::route(args.take().unwrap_or_default()) {
                    Ok((name, args)) => self.submit_or_defer(&mut hub, name, args, session.as_deref(), &mut deferred),
                    Err(error) => Some(Err(error)),
                },
                "job" => Some(self.job(&mut hub, args.take().unwrap_or_default())),
                _ => Some(Err("Unknown tool")),
            };
            (session, existing)
        };
        let mut deferred_owner = None;
        if let Some(mut pending) = deferred {
            deferred_owner = Some(pending.waiter.owner());
            let ready = tokio::select! {
                _ = context.ct.cancelled() => false,
                result = tokio::time::timeout(pending.remaining, pending.waiter.ready()) => result.unwrap_or(false),
            };
            existing = Some(if !ready || context.ct.is_cancelled() {
                Err("Phone fact observation cancelled or unavailable")
            } else {
                // Exact original authority and Hub identity; never rebind a
                // parked request to a successor with the same textual ID.
                let _admission = match self.authority.as_ref() {
                    Some(authority) => Some(authority.enter().ok_or_else(|| ErrorData::invalid_request("OAuth listener closed", None))?),
                    None => None,
                };
                let mut hub = self.hub.lock().unwrap();
                hub.sweep();
                if context.ct.is_cancelled() || !session.as_deref().is_some_and(|id| hub.fact_wait_current(id, &pending.waiter)) {
                    Err("Original phone pairing or fact request ended")
                } else {
                    match pending.work {
                        DeferredWork::Submit { .. } if pending.waiter.unavailable() =>
                            Err("Phone file routing facts unavailable"),
                        DeferredWork::Submit { name, args } => match self.submit_attempt(&mut hub, &name, args) {
                            Ok(SubmitProgress::Ready(reply)) => Ok(reply),
                            Ok(SubmitProgress::NeedsFacts(_)) => Err("Requested phone facts expired before admission"),
                            Err(error) => Err(error),
                        },
                        DeferredWork::Mode => {
                            if hub.command_admission().is_none() {
                                Err("Requested phone command admission observation unavailable")
                            } else {
                                let mut mode = Self::mode(&hub);
                                if self.app_tools.is_some() { mode["openai_session_present"] = json!(actor.is_some()); }
                                Ok(mode)
                            }
                        }
                    }
                }
            });
        }
        let owner = session.as_deref().zip(scope).map(|(pairing, (scope, family))| {
            crate::script_tools::ScriptOwner { pairing: pairing.to_owned(), scope, family }
        });
        let private_js = (name == "js").then(crate::script_tools::PrivateScriptData::default);
        let mut result = match existing {
            Some(Ok(value)) if name == "job" => self.transfer_job(value, session.as_deref()),
            Some(Ok(value)) => CallToolResult::success(vec![ContentBlock::text(value.to_string())]),
            Some(Err(error)) => tool_error(error),
            None if script_io => {
                let mut hub = self.hub.lock().unwrap();
                self.check_gate()?;
                hub.sweep();
                let reply = owner.as_ref().and_then(|owner| {
                    hub.script_runs(&owner.pairing).map(|runs| runs.interact(&owner.scope, args.as_ref().unwrap()))
                });
                match reply {
                    Some(Ok(value)) => CallToolResult::structured(value),
                    Some(Err(error)) => tool_error(error),
                    None => tool_error("Script interaction requires the original paired conversation"),
                }
            }
            None if name == "js" => {
                let mut script_context = context.clone();
                script_context.extensions.insert(ScriptCallback);
                if let Some(marker) = &private_js {
                    script_context.extensions.insert(marker.clone());
                }
                if let Some(owner) = &owner {
                    script_context.extensions.insert(owner.clone());
                }
                Box::pin(crate::script_tools::run(
                    self.clone(),
                    args.take().unwrap_or_default(),
                    script_context,
                ))
                .await
            }
            None => {
                self.call_app_tool(
                    name,
                    args.take().unwrap_or_default(),
                    actor.as_deref(),
                    session.as_deref(),
                    &context,
                    None,
                )
                .await
            }
        };
        self.check_gate()?;
        if let (Some(owner), Some(capture)) = (&owner, capture) {
            let mut hub = self.hub.lock().unwrap();
            if deferred_owner.as_ref().is_none_or(|token| hub.fact_owner_current(&owner.pairing, token)) {
                if let Some((_, history)) = hub.script_data(&owner.pairing) {
                    history.record(&owner.scope, capture, &result, private_js.as_ref().is_some_and(|m| m.used()));
                }
            }
        }
        if name != "messaging"
            && context.extensions.get::<ScriptCallback>().is_none()
            && actor.is_some()
            && session.is_some()
            && self.app_tools.as_ref().is_some_and(|app| {
                app.topics.is_some() && app.files_dir.join("topics.sqlite3").is_file()
            })
        {
            let inbox_args = JsonObject::from_iter([("action".into(), json!("inbox"))]);
            let inbox = self
                .call_app_tool(
                    "messaging",
                    inbox_args,
                    actor.as_deref(),
                    session.as_deref(),
                    &context,
                    deferred_owner,
                )
                .await;
            if let Some(inbox) = inbox.structured_content.as_ref() {
                messaging::append_inbox(&mut result, inbox);
            }
        }
        self.check_gate()?;
        Ok(result.into())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{report::Report, state::AppControlAdmission};
    use axum::http::StatusCode;

    fn args(value: Value) -> JsonObject {
        value.as_object().unwrap().clone()
    }

    fn plugin_phone() -> Phone {
        let mut hub = Hub::default();
        hub.connect(
            vec!["android".into()],
            AppControlAdmission::Enabled,
            vec![],
            0,
        )
        .unwrap();
        Phone::new(Arc::new(Mutex::new(hub)), None)
    }

    fn route_facts(all_files: bool, root: bool) -> crate::files::destination::Facts {
        serde_json::from_value(json!({"android_uid":10123,"files_root":"/data/user/0/app.smallthingz.control/files",
            "mounted_primary":"/storage/emulated/0","all_files":all_files,"termux_uid":10124,"verified_root":root})).unwrap()
    }

    #[test]
    fn file_module_route_replay_and_revocation_keep_original_authority() {
        let phone = plugin_phone();
        let mut hub = phone.hub.lock().unwrap();
        hub.add_targets(vec!["root".into()], vec![]).unwrap();
        hub.observe_file_routes(Some(route_facts(true, true)));
        let (scope, time) = hub.request_scope().unwrap();
        let key = format!("{scope}.{time}.{}", "a".repeat(64));
        let (op, input) = modules::route(args(json!({"source":"files","tool":"delete","arguments":{
            "path":"/sdcard/Android/media/test/a","expected_sha256":"0".repeat(64),"request_key":key
        }}))).unwrap();
        let reply = phone.submit(&mut hub, op, input.clone()).unwrap();
        let request = hub.poll()["request"].clone();
        assert_eq!(
            request["file"]["path"],
            "/storage/emulated/0/Android/media/test/a"
        );
        assert_eq!(request["expected_uid"], 0);
        assert_eq!(request["target"], "root");
        assert_eq!(
            request["file_route"],
            json!({"scope":"shared","root":"/storage/emulated/0"})
        );
        hub.observe_file_routes(Some(route_facts(false, false)));
        assert_eq!(phone.submit(&mut hub, op, input).unwrap(), reply);
        assert!(hub.claim_with_routes(reply["id"].as_str().unwrap(), Some(route_facts(false, false))).is_err());
        assert!(hub.poll()["request"].is_null());
        for mode in ["android", "root"] {
            assert!(
                phone
                    .submit(
                        &mut hub,
                        "read",
                        args(json!({"mode":mode,"path":"/sdcard/a"}))
                    )
                    .is_err()
            );
        }
        let (op, input) = modules::route(args(json!({
            "source":"files", "tool":"upload", "file":{"file_id":"test","download_url":"https://oaiusercontent.com/test"},
            "arguments":{"mode":"root","path":"/data/local/tmp/update.apk"}
        }))).unwrap();
        phone.submit(&mut hub, op, input).unwrap();
        let request = hub.poll()["request"].clone();
        assert_eq!(request["target"], "root");
        assert!(request.get("file_route").is_none());
    }

    #[test]
    fn directory_context_keeps_android_uid_for_shared_mutation() {
        let phone = plugin_phone();
        let mut hub = phone.hub.lock().unwrap();
        hub.add_targets(vec!["root".into()], vec![]).unwrap();
        hub.observe_file_routes(Some(route_facts(true, true)));
        let reply = phone
            .submit(&mut hub, "cd", args(json!({"path":"/sdcard/Documents"})))
            .unwrap();
        let id = reply["id"].as_str().unwrap();
        let request = hub.poll()["request"].clone();
        assert_eq!(request["file"]["cwd"], "/storage/emulated/0");
        assert_eq!(request["expected_uid"], 10123);
        hub.claim_with_routes(id, Some(route_facts(true, true))).unwrap();
        let report = serde_json::from_value(json!({"file_result":{"op":"cd","status":"ok","uid":10123,"cwd":"/storage/emulated/0/Documents"}})).unwrap();
        hub.finish(id, "completed", Some(report), None).unwrap();
        let ctx = reply["ctx"].as_str().unwrap();
        phone
            .submit(
                &mut hub,
                "write",
                args(json!({"ctx":ctx,"path":"a","text":"test","expected_sha256":"missing"})),
            )
            .unwrap();
        let request = hub.poll()["request"].clone();
        assert_eq!(request["file"]["path"], "/storage/emulated/0/Documents/a");
        assert_eq!(request["target"], "android");
        assert_eq!(request["expected_uid"], 10123);
    }

    #[test]
    fn termux_cd_retains_explicit_exec_intent_and_uid() {
        for explicit in [true, false] {
            let phone = plugin_phone();
            let mut hub = phone.hub.lock().unwrap();
            hub.add_targets(vec!["termux".into()], vec!["termux".into()])
                .unwrap();
            hub.observe_file_routes(Some(route_facts(true, true)));
            let path = "/data/user/0/com.termux/files/home";
            let mut input = args(json!({"path":path}));
            if explicit {
                input.insert("mode".into(), json!("termux"));
            }
            let cd = phone.submit(&mut hub, "cd", input).unwrap();
            let id = cd["id"].as_str().unwrap();
            assert_eq!(hub.poll()["request"]["target"], "termux");
            hub.claim_with_routes(id, Some(route_facts(true, true))).unwrap();
            let result = serde_json::from_value(
                json!({"file_result":{"op":"cd","status":"ok","uid":10124,"cwd":path}}),
            )
            .unwrap();
            hub.finish(id, "completed", Some(result), None).unwrap();
            let exec = args(json!({"ctx":cd["ctx"],"executable":"/system/bin/pwd","argv":[]}));
            assert_eq!(phone.submit(&mut hub, "exec", exec).is_ok(), explicit);
            let request = hub.poll()["request"].clone();
            if explicit {
                assert_eq!(request["target"], "termux");
                assert_eq!(request["expected_uid"], 10124);
                assert!(request.get("file_route").is_none());
            } else {
                assert!(request.is_null());
            }
        }
    }

    #[tokio::test]
    async fn actual_mcp_route_coalesces_original_waiters_and_replays_one_admission() {
        use crate::protocol_version_tests::{reply, rpc};
        use std::time::Duration;
        let phone = plugin_phone();
        let hub = phone.hub.clone();
        let (session, key) = {
            let h = hub.lock().unwrap();
            let (scope, time) = h.request_scope().unwrap();
            (h.app_tool_session().unwrap().to_owned(), format!("{scope}.{time}.{}", "c".repeat(64)))
        };
        let shared = hub.clone();
        let app = crate::authenticated_mcp(crate::mcp_router(move || Ok(Phone::new(shared.clone(), None))),
            "a".repeat(64), None);
        // Remote MCP exposes the digest-guarded delete operation. Download
        // and image require on-device snapshot authority; read is script-only.
        // This isolated Hub fixture queues/claims only; no file is executed.
        assert!(matches!(modules::route(args(json!({"source":"files","tool":"read","arguments":{
            "path":"/sdcard/a","request_key":key}}))), Err("Unknown MCP tool")));
        let expected_sha256 = "0".repeat(64);
        let parameters = json!({"path":"/sdcard/a","expected_sha256":expected_sha256,"request_key":key});
        let routed = json!({"source":"files","tool":"delete","arguments":parameters});
        let (operation, input) = modules::route(args(routed.clone())).unwrap();
        assert_eq!(operation, "delete");
        assert_eq!(Value::Object(input), parameters);
        let request = json!({"name":"mcp","arguments":routed});
        let call = || async {
            reply(rpc(&app, &"a".repeat(64), "tools/call", request.clone()).await).await
        };
        let drive = async {
            tokio::time::timeout(Duration::from_secs(2), async {
                loop {
                    if hub.lock().unwrap().fact_waiter_count() == 2 { break; }
                    tokio::task::yield_now().await;
                }
            }).await.unwrap();
            let generation = hub.lock().unwrap().fact_request_id().unwrap();
            let facts = || json!({"android_uid":10123,"files_root":"/data/user/0/app.smallthingz.control/files",
                "mounted_primary":"/storage/emulated/0","all_files":true,"termux_uid":10124,"verified_root":false});
            let ordinary = crate::phone_request(hub.clone(), "/phone/poll".parse().unwrap(),
                json!({"session":session,"file_routes":facts(),"command_admission":"ready_foreground"})).unwrap().0;
            assert!(ordinary["request"].is_null());
            assert_eq!(ordinary["facts_request_id"], generation);
            assert_eq!(hub.lock().unwrap().fact_waiter_count(), 2);
            let ack = crate::phone_request(hub.clone(), "/phone/poll".parse().unwrap(),
                json!({"session":session,"facts_request_id":generation,"file_routes":facts(),
                    "command_admission":"ready_foreground"})).unwrap().0;
            assert!(ack["request"].is_null());
            assert!(ack.get("facts_request_id").is_none());
        };
        let one = call();
        let two = call();
        tokio::pin!(one, two, drive);
        // A real early RPC error is actionable fixture evidence, not a
        // generic wait-count timeout. The original bounded wait stays.
        tokio::select! {
            result = &mut one => panic!("First RPC ended before exact facts ACK: {result}"),
            result = &mut two => panic!("Second RPC ended before exact facts ACK: {result}"),
            _ = &mut drive => {},
        }
        let (one, two) = tokio::join!(one, two);
        let data = |r: Value| -> Value {
            let result = &r["result"];
            assert!(result.get("isError").is_none_or(|v| v == &json!(false)), "{result}");
            serde_json::from_str(result["content"][0]["text"].as_str().unwrap()).unwrap()
        };
        let one = data(one);
        let two = data(two);
        assert_eq!(one, two);
        let mut h = hub.lock().unwrap();
        let offered = h.poll()["request"].clone();
        assert_eq!(offered["id"], one["id"]);
        assert_eq!(offered["file_route"]["scope"], "shared");
        assert_eq!(offered["expected_uid"], 10123);
        assert_eq!(offered["file"]["op"], "delete");
        assert_eq!(offered["file"]["path"], "/storage/emulated/0/a");
        assert_eq!(offered["file"]["expected_sha256"], expected_sha256);
        assert_eq!(h.claim_with_routes(one["id"].as_str().unwrap(), Some(route_facts(true, false))).unwrap()["ok"], true);
        assert!(h.poll()["request"].is_null());
    }

    #[tokio::test]
    async fn actual_mcp_parked_original_does_not_resume_after_pairing_retirement() {
        use crate::protocol_version_tests::{reply, rpc};
        let phone = plugin_phone();
        let hub = phone.hub.clone();
        let shared = hub.clone();
        let app = crate::authenticated_mcp(crate::mcp_router(move || Ok(Phone::new(shared.clone(), None))),
            "b".repeat(64), None);
        let call = async {
            reply(rpc(&app, &"b".repeat(64), "tools/call",
                json!({"name":"mode","arguments":{}})).await).await
        };
        let drive = async {
            tokio::time::timeout(std::time::Duration::from_secs(2), async {
                loop {
                    if hub.lock().unwrap().fact_waiter_count() == 1 { break; }
                    tokio::task::yield_now().await;
                }
            }).await.unwrap();
            let mut h = hub.lock().unwrap();
            h.disconnect();
            h.connect(vec!["android".into()], AppControlAdmission::Enabled, vec![], 0).unwrap();
            h.observe_command_admission(Some(crate::state::CommandAdmission::ReadyForeground));
        };
        let (result, ()) = tokio::join!(call, drive);
        assert_eq!(result["result"]["isError"], true);
        let mut h = hub.lock().unwrap();
        assert_eq!(h.fact_request_id(), None);
        assert!(h.poll()["request"].is_null());
    }

    #[test]
    fn managed_path_requires_actual_facts_even_before_first_observation() {
        let phone = plugin_phone();
        let mut hub = phone.hub.lock().unwrap();
        let input = args(json!({"mode":"android","path":"/sdcard/Documents"}));
        // Unmanaged explicit destinations and definitive malformed/denied
        // routes never allocate a fact waiter.
        let normal = args(json!({"mode":"android","path":"/data/local/tmp/a"}));
        assert!(matches!(phone.submit_attempt(&mut hub, "read", normal), Ok(SubmitProgress::Ready(_))));
        let current = hub.poll()["request"]["id"].as_str().unwrap().to_owned();
        hub.claim(&current).unwrap();
        hub.finish(&current, "cancelled", None, None).unwrap();
        assert!(phone.submit_attempt(&mut hub, "read", args(json!({"mode":"root","path":"/sdcard/a"}))).is_err());
        assert!(phone.submit_attempt(&mut hub, "read", args(json!({"path":42}))).is_err());
        assert_eq!(hub.fact_request_id(), None);
        let (scope, time) = hub.request_scope().unwrap();
        let key = format!("{scope}.{time}.{}", "b".repeat(64));
        let mut original = input;
        original.insert("request_key".into(), json!(key));
        let SubmitProgress::NeedsFacts(retained) = phone.submit_attempt(&mut hub, "cd", original.clone()).unwrap() else { panic!() };
        assert_eq!(retained, original);
        assert!(hub.poll()["request"].is_null());
        hub.observe_file_routes(Some(route_facts(true, true)));
        let SubmitProgress::Ready(reply) = phone.submit_attempt(&mut hub, "cd", retained).unwrap() else { panic!() };
        let SubmitProgress::Ready(replay) = phone.submit_attempt(&mut hub, "cd", original).unwrap() else { panic!() };
        assert_eq!(reply, replay);
        assert_eq!(hub.poll()["request"]["file_route"]["scope"], "shared");
    }

    fn plugin_report(value: Value) -> Report {
        serde_json::from_value(json!({
            "mcp_result":{"op":"plugins","status":"ok","value":value}
        }))
        .unwrap()
    }

    #[test]
    fn plugin_discovery_requires_android_but_static_discovery_stays_offline() {
        let phone = Phone::new(Arc::new(Mutex::new(Hub::default())), None);
        let mut hub = phone.hub.lock().unwrap();
        for connected in [false, true] {
            if connected {
                hub.connect(
                    vec!["termux".into()],
                    AppControlAdmission::Unadmitted,
                    vec![],
                    0,
                )
                .unwrap();
            }
            assert!(phone.discover(&mut hub, args(json!({}))).unwrap()["sources"].is_array());
            let named = phone
                .discover(&mut hub, args(json!({"name":"apps/call"})))
                .unwrap();
            assert!(named["tool"]["inputSchema"].is_object());
            for mode in ["active", "inactive"] {
                assert!(
                    phone
                        .discover(&mut hub, args(json!({"mode":mode})))
                        .is_err()
                );
            }
            assert!(hub.poll()["request"].is_null());
        }
    }

    #[test]
    fn plugin_discovery_queues_exact_wire_requests_and_private_typed_receipts() {
        for (mode, show_tools) in [("active", false), ("active", true), ("inactive", false)] {
            let phone = plugin_phone();
            let other = Phone::new(phone.hub.clone(), None);
            let mut hub = phone.hub.lock().unwrap();
            let issued = phone
                .discover(&mut hub, args(json!({"mode":mode,"show_tools":show_tools})))
                .unwrap();
            let id = issued["id"].as_str().unwrap();
            let proof = issued["receipt_proof"].as_str().unwrap();
            assert_eq!(proof.len(), 64);
            assert_eq!(issued["outcome"], "queued");
            assert!(issued.get("providers").is_none());
            assert!(issued.get("cancel_proof").is_none());
            let polled = hub.poll();
            assert_eq!(polled["request"]["id"], id);
            assert_eq!(polled["request"]["target"], "android");
            assert_eq!(polled["request"]["action"], "mcp_provider");
            assert_eq!(
                polled["request"]["provider_request"],
                json!({"op":"plugins","mode":mode,"show_tools":show_tools})
            );
            assert!(polled.get("provider_consent_offer").is_none());

            let mut provider = json!({
                "id":"example/Service", "label":"Example", "description":"Provider text"
            });
            if mode == "active" {
                provider["route_ref"] = json!("0123456789abcdef0123456789abcdef");
            }
            if show_tools {
                provider["tools"] = json!({
                    "tools":[{"name":"status","inputSchema":{"type":"object"}}],
                    "nextCursor":"next-page"
                });
            }
            let value = json!({"mode":mode,"providers":[provider]});
            let report = plugin_report(value.clone());
            assert_eq!(
                hub.finish(id, "completed", Some(report.clone()), None),
                Err(StatusCode::CONFLICT)
            );
            hub.claim(id).unwrap();
            assert!(
                phone
                    .job(&mut hub, args(json!({"id":id,"op":"cancel"})))
                    .is_err()
            );
            let mismatch = plugin_report(json!({
                "mode":if mode == "active" { "inactive" } else { "active" }, "providers":[]
            }));
            assert_eq!(
                hub.finish(id, "completed", Some(mismatch), None),
                Err(StatusCode::BAD_REQUEST)
            );
            if !show_tools {
                let mut unexpected_tools = value.clone();
                unexpected_tools["providers"][0]["tools"] = json!({"tools":[]});
                assert_eq!(
                    hub.finish(id, "completed", Some(plugin_report(unexpected_tools)), None),
                    Err(StatusCode::BAD_REQUEST)
                );
            }
            if mode == "inactive" {
                let mut unexpected_route = value.clone();
                unexpected_route["providers"][0]["route_ref"] = json!("0".repeat(32));
                assert_eq!(
                    hub.finish(id, "completed", Some(plugin_report(unexpected_route)), None),
                    Err(StatusCode::BAD_REQUEST)
                );
            }
            hub.finish(id, "completed", Some(report), None).unwrap();

            assert!(other.job(&mut hub, args(json!({"id":id}))).is_err());
            assert!(
                other
                    .job(&mut hub, args(json!({"id":id,"receipt_proof":"invalid"})))
                    .is_err()
            );
            let receipt = other
                .job(&mut hub, args(json!({"id":id,"receipt_proof":proof})))
                .unwrap();
            assert_eq!(receipt["mcp_result"]["value"], value);
            assert!(receipt.get("receipt_proof").is_none());
            assert!(receipt.get("cancel_proof").is_none());
        }
    }

    #[test]
    fn plugin_discovery_keeps_request_key_replay_and_preclaim_cancellation() {
        let phone = plugin_phone();
        let other = Phone::new(phone.hub.clone(), None);
        let mut hub = phone.hub.lock().unwrap();
        let (scope, time) = hub.request_scope().unwrap();
        let key = format!("{scope}.{time}.{}", "a".repeat(64));
        let input = json!({"mode":"active","request_key":key,"cancel_continuation":true});
        let mut invalid = input.clone();
        invalid["name"] = json!("apps");
        assert!(phone.discover(&mut hub, args(invalid)).is_err());
        let issued = phone.discover(&mut hub, args(input.clone())).unwrap();
        assert_eq!(
            phone.discover(&mut hub, args(input.clone())).unwrap(),
            issued
        );
        for changes in [
            json!({"mode":"inactive"}),
            json!({"show_tools":true}),
            json!({"receipt_continuation":false}),
        ] {
            let mut changed = args(input.clone());
            changed.extend(args(changes));
            assert!(phone.discover(&mut hub, changed).is_err());
        }
        let id = issued["id"].as_str().unwrap();
        hub.poll();
        assert!(
            other
                .job(&mut hub, args(json!({"id":id,"op":"cancel"})))
                .is_err()
        );
        let cancelled = other
            .job(
                &mut hub,
                args(json!({
                    "id":id,"op":"cancel","cancel_proof":issued["cancel_proof"]
                })),
            )
            .unwrap();
        assert_eq!(cancelled["outcome"], "cancelled");
        assert_eq!(hub.claim(id), Err(StatusCode::CONFLICT));
        assert!(hub.poll()["request"].is_null());

        let private = phone
            .discover(
                &mut hub,
                args(json!({
                    "mode":"inactive","receipt_continuation":false,"cancel_continuation":false
                })),
            )
            .unwrap();
        assert!(private.get("receipt_proof").is_none());
        assert!(private.get("cancel_proof").is_none());
    }

    #[test]
    fn malformed_discovery_never_queues_or_changes_legacy_options() {
        let phone = plugin_phone();
        let mut hub = phone.hub.lock().unwrap();
        for input in [
            json!({"mode":"unknown"}),
            json!({"mode":null}),
            json!({"mode":[]}),
            json!({"mode":"active","name":"apps"}),
            json!({"mode":"inactive","show_tools":true}),
            json!({"mode":"active","show_tools":1}),
            json!({"mode":"active","op":"request_enable"}),
            json!({"mode":"active","receipt_continuation":null}),
            json!({"mode":"inactive","cancel_continuation":"true"}),
            json!({"mode":"active","request_key":false}),
            json!({"mode":"active","request_key":"invalid"}),
            json!({"mode":"active","ref_continuation":true}),
            json!({"mode":"active","unknown":false}),
            json!({"receipt_continuation":true}),
            json!({"cancel_continuation":false}),
            json!({"request_key":"invalid"}),
            json!({"name":"apps","mode":"inactive"}),
        ] {
            assert!(
                phone.discover(&mut hub, args(input.clone())).is_err(),
                "accepted {input}"
            );
            assert!(hub.poll()["request"].is_null());
        }
    }

    #[test]
    fn plugin_jobs_and_proofs_cannot_survive_pairing_replacement() {
        for claimed in [false, true] {
            let phone = plugin_phone();
            let mut hub = phone.hub.lock().unwrap();
            let issued = phone
                .discover(&mut hub, args(json!({"mode":"active"})))
                .unwrap();
            let id = issued["id"].as_str().unwrap();
            hub.poll();
            if claimed {
                hub.claim(id).unwrap();
            }
            hub.disconnect();
            hub.connect(
                vec!["android".into()],
                AppControlAdmission::Enabled,
                vec![],
                0,
            )
            .unwrap();
            assert!(
                phone
                    .job(
                        &mut hub,
                        args(json!({
                            "id":id,"receipt_proof":issued["receipt_proof"]
                        }))
                    )
                    .is_err()
            );
            assert_eq!(hub.claim(id), Err(StatusCode::CONFLICT));
            let report = plugin_report(json!({"mode":"active","providers":[]}));
            assert_eq!(
                hub.finish(id, "completed", Some(report), None),
                Err(StatusCode::CONFLICT)
            );
            assert!(hub.poll()["request"].is_null());
        }
    }

    #[test]
    fn browser_choice_routes_before_submission_and_cancels_on_revision_change() {
        let phone = plugin_phone();
        let mut hub = phone.hub.lock().unwrap();
        hub.observe_cdp_backend("org.example.browser", "10000000000000000000000000000000").unwrap();
        hub.observe_browser_catalog(serde_json::from_value(json!({"built_in":true,"selected_ready":true,"packages":[]})).unwrap()).unwrap();
        let (name, parameters) = modules::route(args(json!({"source":"ui","tool":"browsers"}))).unwrap();
        assert_eq!(phone.submit(&mut hub, name, parameters).unwrap()["connected"], "org.example.browser");
        let (name, parameters) = modules::route(args(json!({
            "source":"ui","tool":"browser_open","arguments":{"url":"https://example.org"}
        }))).unwrap();
        let issued = phone.submit(&mut hub, name, parameters).unwrap();
        assert_eq!(hub.poll()["request"]["action"], "cdp_open");
        hub.observe_cdp_backend("org.example.browser", "20000000000000000000000000000000").unwrap();
        assert_eq!(hub.claim(issued["id"].as_str().unwrap()), Err(StatusCode::CONFLICT));
        let (name, parameters) = modules::route(args(json!({
            "source":"ui","tool":"cdp_open","arguments":{"browser":"control","url":"https://example.org"}
        }))).unwrap();
        phone.submit(&mut hub, name, parameters).unwrap();
        assert_eq!(hub.poll()["request"]["action"], "browser_open");
    }

    #[test]
    fn browser_choice_open_only_dispatches_exact_package_without_cdp() {
        let phone = plugin_phone();
        let mut hub = phone.hub.lock().unwrap();
        let package = "org.example.public";
        hub.observe_cdp_backend("", "10000000000000000000000000000000").unwrap();
        hub.observe_browser_catalog(serde_json::from_value(json!({
            "built_in":true,"selected_ready":false,"packages":[package]
        })).unwrap()).unwrap();
        for (tool, arguments) in [
            ("cdp_tabs", json!({"browser":package})),
            ("browser_open", json!({"browser":"org.example.absent","url":"https://example.org"})),
        ] {
            let (name, args) = modules::route(args(json!({"source":"ui","tool":tool,"arguments":arguments}))).unwrap();
            assert!(phone.submit(&mut hub, name, args).is_err());
        }
        let (name, args) = modules::route(args(json!({"source":"ui","tool":"browser_open",
            "arguments":{"browser":package,"url":"https://example.org"}}))).unwrap();
        phone.submit(&mut hub, name, args).unwrap();
        let offered = hub.poll();
        assert_eq!(offered["request"]["action"], "browser_open_external");
        assert_eq!(offered["request"]["browser_package"], package);
        assert_eq!(offered["request"]["url"], "https://example.org");
    }

    #[test]
    fn connection_requests_offer_provider_consent_and_preserve_denial() {
        let phone = plugin_phone();
        let mut hub = phone.hub.lock().unwrap();
        let (name, parameters) = modules::route(args(json!({
            "source":"apps","tool":"request_enable","arguments":{"provider":"example/Service"}
        })))
        .unwrap();
        let issued = phone.submit(&mut hub, name, parameters).unwrap();
        let id = issued["id"].as_str().unwrap();
        let polled = hub.poll();
        assert_eq!(
            polled["provider_consent_offer"]["request"]["provider_request"],
            json!({"op":"request_enable","provider":"example/Service"})
        );
        assert!(polled["request"].is_null());
        hub.claim(id).unwrap();
        hub.finish(id, "denied", None, None).unwrap();
        assert_eq!(
            phone.job(&mut hub, args(json!({"id":id}))).unwrap()["outcome"],
            "denied"
        );
        assert_eq!(hub.claim(id), Err(StatusCode::CONFLICT));
        assert!(hub.poll().get("provider_consent_offer").is_none());
    }

    #[test]
    fn apps_calls_forward_routes_and_preserve_provider_rejections() {
        for error in ["provider_changed", "provider_denied", "provider_disabled"] {
            let phone = plugin_phone();
            let mut hub = phone.hub.lock().unwrap();
            let route_ref = "0123456789abcdef0123456789abcdef";
            let (name, parameters) = modules::route(args(json!({
                "source":"apps","tool":"call",
                "arguments":{"provider":"example/Service","route_ref":route_ref,"tool":"status"}
            })))
            .unwrap();
            let issued = phone.submit(&mut hub, name, parameters).unwrap();
            let id = issued["id"].as_str().unwrap();
            assert_eq!(
                hub.poll()["request"]["provider_request"]["route_ref"],
                route_ref
            );
            hub.claim(id).unwrap();
            let report = serde_json::from_value(json!({
                "mcp_result":{"op":"call","status":"error","error":error}
            }))
            .unwrap();
            hub.finish(id, "completed", Some(report), None).unwrap();
            let receipt = phone.job(&mut hub, args(json!({"id":id}))).unwrap();
            assert_eq!(receipt["mcp_result"]["error"], error);
            assert!(hub.poll()["request"].is_null());
        }
    }

    #[test]
    fn missing_snapshot_identity_is_a_file_error() {
        let phone = Phone::new(Arc::new(Mutex::new(Hub::default())), None);
        let result = phone.transfer_job(
            json!({
                "id": "test-job",
                "outcome": "completed",
                "file_result": {"op": "download", "status": "ok", "uid": 10500}
            }),
            None,
        );
        assert_eq!(result.is_error, Some(true));
        assert_eq!(result.content.len(), 1);
        let encoded = serde_json::to_value(&result.content[0]).unwrap();
        let receipt: Value = serde_json::from_str(encoded["text"].as_str().unwrap()).unwrap();
        assert_eq!(
            receipt,
            json!({
                "id": "test-job",
                "outcome": "completed",
                "file_result": {
                    "op": "download", "status": "error", "uid": 10500, "error": "io",
                    "message": "File snapshot identity unavailable."
                }
            })
        );
    }

    #[tokio::test]
    async fn snapshot_receipts_over_http() {
        use std::{fs, process::Command};
        use tokio::net::TcpListener;

        let files = std::env::temp_dir().join(format!("control-receipt-{}", random_id()));
        let snapshots = files.join(".control-file-transfers");
        fs::create_dir_all(&snapshots).unwrap();
        let mut app = AppTools::open(files.clone(), None).unwrap();
        app.snapshot_authority = Some(Arc::new(move |id, _, _| snapshots.join(id).is_file()));

        let mcp = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let phone = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addresses = [
            mcp.local_addr().unwrap().to_string(),
            phone.local_addr().unwrap().to_string(),
        ];
        let server = tokio::spawn(crate::serve_with_app_tools(
            mcp,
            phone,
            "a".repeat(64),
            "b".repeat(64),
            Some(Arc::new(app)),
        ));
        let status = tokio::task::spawn_blocking({
            let files = files.clone();
            move || {
                Command::new("node")
                    .arg("tests/transport.mjs")
                    .args(addresses)
                    .arg(files)
                    .status()
            }
        })
        .await
        .unwrap();
        server.abort();
        fs::remove_dir_all(files).unwrap();
        assert!(status.unwrap().success());
    }
}
