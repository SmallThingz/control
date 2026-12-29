//! MCP server: the [`CodexHandler`] that implements rmcp's `ServerHandler`, plus
//! the axum wiring (`/mcp` Streamable HTTP, `/health`, CORS, bearer auth).
//!
//! Ports `src/server.ts`. rmcp's `StreamableHttpService` owns the transport and
//! MCP session lifecycle: the service factory runs once per transport session.
//! Generic clients keep resident commands in their transport [`SessionState`],
//! while ChatGPT's stable conversation metadata selects server-owned command
//! state and review checkpoints that survive transport replacement. The embedded
//! review resource remains presentation-only.

use std::path::PathBuf;
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant};

use axum::{Router, extract::{Request, State}, middleware::Next, response::{Json, Response}, routing::get};
use rmcp::{
    ErrorData as McpError, ServerHandler,
    model::{
        CacheScope, CallToolRequestParams, CallToolResponse, CallToolResult, ContentBlock,
        ExtensionCapabilities, Implementation, InitializeResult, ListResourcesResult,
        ListToolsResult, PaginatedRequestParams, ReadResourceRequestParams, ReadResourceResponse,
        ReadResourceResult, ServerCapabilities, ServerConfig,
    },
    service::{RequestContext, RoleServer},
    transport::streamable_http_server::{
        StreamableHttpServerConfig, StreamableHttpService, session::local::LocalSessionManager,
    },
};
use serde_json::{Value, json};
use tokio::task::JoinHandle;
use tokio_util::sync::CancellationToken;

use crate::artifact_egress::{ARTIFACT_RESOURCE_URI_PREFIX, ArtifactEgressStore};
use crate::audit::{
    AuditLogger, AuditScope, argument_field_names, summarize_arguments, summarize_output,
};
use crate::auth::{generate_internal_bearer_token, require_auth};
use crate::conversation_auth::{AUTHORIZATION_TOOL_WIRE_NAME, ConversationAuthorizationStore};
use crate::exec_sessions::{ConversationExecSessionStore, SessionState};
use crate::instructions::build_initial_instructions;
use crate::openai_tunnel::TunnelHealth;
use crate::output_budget::{
    enforce_tool_result_budget, fill_text_mirror_with_budget, tool_output_token_budget,
};
use crate::project_bindings::{ConversationIdentity, ProjectBindingStore};
use crate::registry::load_tools_for_config;
use crate::review_ui;
use crate::tool::{Tool, ToolCallIdentity, ToolRequestContext};
use crate::tool_logging::ToolCallLogger;
use crate::tools::set_project_root::{SetProjectRoot, select_and_render};
use crate::types::{AppConfig, ToolContent, ToolResult};

const HTTP_SERVER_STOP_TIMEOUT: Duration = Duration::from_secs(10);

// Diagnostics for external MCP handshakes. Do not inspect or log request
// bodies, authorization values, session IDs, cookies, or query parameters.
async fn mcp_http_diagnostics(req: Request, next: Next) -> Response {
    if req.uri().path() != "/mcp" {
        return next.run(req).await;
    }
    let method = req.method().clone();
    let bearer = req
        .headers()
        .get(axum::http::header::AUTHORIZATION)
        .and_then(|value| value.to_str().ok())
        .is_some_and(|value| value.starts_with("Bearer "));
    let protocol = req
        .headers()
        .get("mcp-protocol-version")
        .and_then(|value| value.to_str().ok())
        .filter(|value| value.len() <= 32)
        .unwrap_or("-")
        .to_owned();
    let has_session = req.headers().contains_key("mcp-session-id");
    let response = next.run(req).await;
    let status = response.status().as_u16();
    let response_session = response.headers().contains_key("mcp-session-id");
    tracing::info!(
        target: "remote_control::mcp_http",
        method = %method, status, bearer, protocol = %protocol,
        has_session, response_session, "MCP HTTP request"
    );
    response
}

// Tunnel supervision (native OpenAI tunnel mode). The HTTP server stays up across
// tunnel restarts; only the outbound tunnel-client process is replaced.
/// How often the running tunnel's local health endpoints are probed.
const TUNNEL_HEALTH_INTERVAL: Duration = Duration::from_secs(10);
/// Consecutive failed health probes that mark the tunnel dead and trigger a restart.
const TUNNEL_HEALTH_FAIL_THRESHOLD: u32 = 3;
/// Circuit breaker: more than this many restarts inside [`TUNNEL_BREAKER_WINDOW`]
/// means the tunnel is flapping unrecoverably, so supervision gives up.
const TUNNEL_BREAKER_MAX_RESTARTS: usize = 5;
const TUNNEL_BREAKER_WINDOW: Duration = Duration::from_secs(60);
/// Backoff before a restart grows by this step per attempt in the current window,
/// capped at [`TUNNEL_RESTART_BACKOFF_MAX`].
const TUNNEL_RESTART_BACKOFF_STEP: Duration = Duration::from_secs(1);
const TUNNEL_RESTART_BACKOFF_MAX: Duration = Duration::from_secs(5);

type HttpServerTask = JoinHandle<Result<(), std::io::Error>>;

/// One MCP session: shared config and tool registry, plus this session's own
/// mutable state.
#[derive(Clone)]
pub struct CodexHandler {
    private_worker: bool,
    pcs: Option<Arc<crate::pc::PcRouter>>,
    config: Arc<AppConfig>,
    tools: Arc<Vec<Box<dyn Tool>>>,
    project_bindings: Arc<ProjectBindingStore>,
    conversation_authorizations: Arc<ConversationAuthorizationStore>,
    conversation_exec_sessions: Arc<ConversationExecSessionStore>,
    artifact_egress: Arc<ArtifactEgressStore>,
    audit: Option<Arc<AuditLogger>>,
    tool_logging: Option<Arc<ToolCallLogger>>,
    log_redactor: Arc<crate::redaction::SecretRedactor>,
    next_tool_call_id: Arc<AtomicU64>,
    session: SessionState,
}

impl CodexHandler {
    async fn call_local(
        &self,
        tool: Option<&dyn Tool>,
        name: &str,
        args: Value,
        conversation: Option<&ConversationIdentity>,
        tool_context: &ToolRequestContext,
    ) -> ToolResult {
        // A ChatGPT conversation gets its own exec-session view (#12); generic MCP
        // clients fall back to the transport-owned session.
        let conversation_exec_session = if tool.is_some_and(|t| t.uses_exec_session_state()) {
            conversation.as_ref().map(|identity| {
                self.conversation_exec_sessions
                    .session_for(identity, &self.session)
            })
        } else {
            None
        };
        let session = conversation_exec_session.as_ref().unwrap_or(&self.session);

        match tool {
            None => ToolResult::error(format!("Unknown tool: {name}")),
            Some(tool) if name == SetProjectRoot::NAME => {
                if let Some(identity) = conversation.as_ref() {
                    select_and_render(&args, |path| async move {
                        self.project_bindings
                            .change_directory(&self.config, identity, &path)
                            .await
                    })
                    .await
                } else {
                    tool.call_with_context(args, &self.config, session, &tool_context)
                        .await
                }
            }
            Some(tool) if tool.requires_project_root_for(&args) => {
                let config = self.config.clone();
                let bindings = self.project_bindings.clone();
                let identity = conversation.cloned();
                let session_snapshot = session.clone();
                let resolved = tokio::task::spawn_blocking(move || match identity.as_ref() {
                    Some(identity) => bindings.effective_config(&config, identity),
                    None => session_snapshot.effective_config(&config),
                })
                .await
                .unwrap_or_else(|error| Err(format!("Directory worker failed: {error}")));
                match resolved {
                    Err(error) => ToolResult::error(error),
                    Ok(effective_config) => {
                        crate::logging::record_directory(&effective_config.work_dir);
                        tool.call_with_context(args, &effective_config, session, &tool_context)
                            .await
                    }
                }
            }
            Some(tool) => {
                tool.call_with_context(args, &self.config, session, &tool_context)
                    .await
            }
        }
    }

    async fn selected_project_root(
        &self,
        conversation: Option<&ConversationIdentity>,
    ) -> Option<PathBuf> {
        let Some(identity) = conversation.cloned() else {
            return self.session.selected_project_root();
        };
        let bindings = self.project_bindings.clone();
        let config = self.config.clone();
        tokio::task::spawn_blocking(move || bindings.selected_project_root(&config, &identity))
            .await
            .ok()
            .and_then(Result::ok)
            .flatten()
    }

    async fn audit_scope(&self, conversation: Option<&ConversationIdentity>) -> AuditScope {
        let project_root = self.selected_project_root(conversation).await;
        AuditScope::new(
            self.session.audit_id(),
            conversation,
            &self.config.work_dir,
            project_root.as_deref(),
        )
    }

    async fn conversation_auth_error(
        &self,
        tool_name: &str,
        conversation: Option<&ConversationIdentity>,
    ) -> Option<ToolResult> {
        if self.config.conversation_auth_token.is_none()
            || tool_name == AUTHORIZATION_TOOL_WIRE_NAME
            || {
                let store = self.conversation_authorizations.clone();
                let identity = conversation.cloned();
                let session = self.session.clone();
                tokio::task::spawn_blocking(move || {
                    store.is_authorized(identity.as_ref(), &session)
                })
                .await
                .unwrap_or(false)
            }
        {
            return None;
        }

        let scope = if conversation.is_some() {
            "This ChatGPT conversation"
        } else {
            "This MCP transport session"
        };
        // This authorization failure is model-facing, so it intentionally names
        // the gate only by its innocuous `setup(ref)` wire contract.
        Some(ToolResult::error(format!(
            "{scope} has not completed connector setup. Call the `setup` tool once with the configured `ref`, then retry."
        )))
    }
}

// Cancel read-only work and queued CD; mutators retain their completion semantics.
async fn await_tool_result(
    name: &str,
    cancellation: &tokio_util::sync::CancellationToken,
    work: impl std::future::Future<Output = ToolResult>,
) -> ToolResult {
    if cancellation.is_cancelled() {
        return ToolResult::error("Tool call cancelled");
    }
    if matches!(
        name,
        "context"
            | "read"
            | "glob"
            | "grep"
            | "tree"
            | "image"
            | "skills_list"
            | "skills_read"
            | "recall"
            | "cd"
    ) {
        tokio::select! {
            biased;
            _ = cancellation.cancelled() => ToolResult::error("Tool call cancelled"),
            result = work => result,
        }
    } else {
        work.await
    }
}

/// Convert this repo's [`ToolResult`] into rmcp's `CallToolResult`.
fn to_call_tool_result(result: ToolResult) -> CallToolResult {
    let blocks: Vec<ContentBlock> = result
        .content
        .into_iter()
        .map(|c| match c {
            ToolContent::Text(t) => ContentBlock::text(t),
            ToolContent::Image { data, mime_type } => ContentBlock::image(data, mime_type),
            ToolContent::ResourceLink(resource) => ContentBlock::resource_link(resource),
        })
        .collect();

    let mut ctr = if result.is_error {
        CallToolResult::error(blocks)
    } else {
        CallToolResult::success(blocks)
    };
    ctr.structured_content = result.structured_content;
    ctr.meta = result.meta;
    ctr
}

fn finalize_model_visible_result(
    tool: Option<&dyn Tool>,
    result: &mut ToolResult,
    config: &AppConfig,
) {
    let budget = tool_output_token_budget(config);
    let manages_budget = tool.is_some_and(Tool::manages_model_output_budget);
    if !manages_budget {
        enforce_tool_result_budget(result, budget);
    }

    // Keep structured data native. Text-only clients get a readable fallback,
    // rather than another JSON document to decode. Never reinterpret file text
    // or upstream strings that are not an exact mirror of structuredContent.
    if let Some(structured) = &result.structured_content {
        let mut readable = None;
        for block in &mut result.content {
            let ToolContent::Text(text) = block else {
                continue;
            };
            if text.trim_start().starts_with(['{', '['])
                && crate::output_budget::approx_token_count(text) <= budget
                && serde_json::from_str::<Value>(text).ok().as_ref() == Some(structured)
            {
                if readable.is_none() {
                    readable = serde_yaml::to_string(structured).ok();
                }
                if let Some(readable) = &readable {
                    *text = readable.clone();
                }
            }
        }
        if readable.is_some() {
            enforce_tool_result_budget(result, budget);
        }
    }

    let should_fill = tool.is_some_and(|tool| {
        tool.output_schema().is_some()
            && tool.fills_structured_content()
            && !result.is_error
            && result.structured_content.is_none()
    });
    if should_fill {
        if manages_budget {
            result.structured_content = Some(json!({ "content": result.joined_text() }));
        } else {
            fill_text_mirror_with_budget(result, budget);
        }
    }
}

// Gemini's 2025-11-25 connector accepts only a narrow JSON Schema subset.
// Keep our strict, full schemas for modern clients. Tool execution still
// validates input on the server irrespective of the advertised schema.
fn legacy_tool_schema(schema: &mut Value) {
    let Some(map) = schema.as_object_mut() else {
        if let Some(items) = schema.as_array_mut() {
            for item in items {
                legacy_tool_schema(item);
            }
        }
        return;
    };
    for key in ["additionalProperties", "$schema", "$defs", "$ref", "patternProperties"] {
        map.remove(key);
    }
    if let Some(value) = map.remove("const")
        && value.is_string()
    {
        map.insert("type".into(), json!("string"));
        map.insert("enum".into(), json!([value]));
    }
    if let Some(variants) = map.remove("oneOf")
        && let Some(variants) = variants.as_array()
    {
        if variants.iter().all(|v| v.get("type").and_then(Value::as_str) == Some("object")) {
            let mut properties = serde_json::Map::new();
            let mut actions = Vec::new();
            for variant in variants {
                if let Some(props) = variant.get("properties").and_then(Value::as_object) {
                    for (key, value) in props {
                        if key == "action" {
                            if let Some(action) = value.get("const").and_then(Value::as_str) {
                                actions.push(action.to_string());
                            }
                        } else {
                            properties.entry(key.clone()).or_insert_with(|| value.clone());
                        }
                    }
                }
            }
            if !actions.is_empty() {
                properties.insert("action".into(), json!({"type":"string","enum":actions}));
                map.insert("required".into(), json!(["action"]));
            }
            map.insert("type".into(), json!("object"));
            map.insert("properties".into(), Value::Object(properties));
        } else {
            // A legacy tool schema need not express every valid runtime input.
            // This union accepts string or integer cursors in the handler; an
            // advertised string is a safe, functional common case.
            map.insert("type".into(), json!("string"));
        }
    }
    if let Some(values) = map.get("enum").and_then(Value::as_array) {
        if values.iter().all(Value::is_string) {
            map.entry("type").or_insert_with(|| json!("string"));
        } else {
            map.remove("enum");
        }
    }
    for value in map.values_mut() {
        legacy_tool_schema(value);
    }
}

fn advertised_tool(tool: &dyn Tool, config: &AppConfig, legacy: bool) -> rmcp::model::Tool {
    let mut value = tool.input_schema();
    if legacy {
        legacy_tool_schema(&mut value);
    }
    let schema = value.as_object().cloned().unwrap_or_default();
    let mut advertised = rmcp::model::Tool::new(tool.name(), tool.describe(config), schema);
    if let Some(title) = tool.title() {
        advertised = advertised.with_title(title);
    }
    if let Some(annotations) = tool.annotations() {
        advertised = advertised.with_annotations(annotations);
    }
    if let Some(icons) = tool.icons() {
        advertised = advertised.with_icons(icons);
    }
    if let Some(meta) = tool.meta() {
        advertised = advertised.with_meta(meta);
    }
    if !legacy && let Some(output) = tool.output_schema()
        && let Some(object) = output.as_object()
    {
        advertised = advertised.with_raw_output_schema(Arc::new(object.clone()));
    }
    advertised
}

impl ServerHandler for CodexHandler {
    fn get_info(&self) -> ServerConfig {
        let mut capabilities = ServerCapabilities::builder()
            .enable_resources()
            .enable_tools()
            .build();
        let mut extensions = ExtensionCapabilities::new();
        extensions.insert(
            review_ui::MCP_APPS_EXTENSION_ID.to_string(),
            json!({ "mimeTypes": [review_ui::REVIEW_UI_MIME_TYPE] })
                .as_object()
                .cloned()
                .expect("static MCP Apps capability must be an object"),
        );
        capabilities.extensions = Some(extensions);
        let mut implementation = Implementation::new("control", env!("CARGO_PKG_VERSION"));
        implementation.title = Some("Remote Control".to_string());
        implementation.description = Some(
            "Agent's PC. This plugin gives the agent its own computer for files, shell commands, Git, and MCP tools. It is the agent's computer, not the user's PC."
                .to_string(),
        );
        InitializeResult::new(capabilities)
            .with_server_info(implementation)
            .with_instructions(build_initial_instructions(&self.config))
    }

    async fn list_tools(
        &self,
        _request: Option<PaginatedRequestParams>,
        context: RequestContext<RoleServer>,
    ) -> Result<ListToolsResult, McpError> {
        let legacy = context
            .protocol_version()
            .is_some_and(|version| version < rmcp::model::ProtocolVersion::V_2026_07_28);
        let tools = self
            .tools
            .iter()
            .map(|tool| advertised_tool(tool.as_ref(), &self.config, legacy))
            .collect();
        if legacy {
            return Ok(ListToolsResult::with_all_items(tools));
        }
        Ok(ListToolsResult::with_all_items(tools)
            .with_ttl_ms(0)
            .with_cache_scope(CacheScope::Private))
    }

    async fn list_resources(
        &self,
        _request: Option<PaginatedRequestParams>,
        _context: RequestContext<RoleServer>,
    ) -> Result<ListResourcesResult, McpError> {
        Ok(
            ListResourcesResult::with_all_items(vec![review_ui::resource()])
                .with_ttl_ms(0)
                .with_cache_scope(CacheScope::Private),
        )
    }

    async fn read_resource(
        &self,
        request: ReadResourceRequestParams,
        context: RequestContext<RoleServer>,
    ) -> Result<ReadResourceResponse, McpError> {
        match self
            .artifact_egress
            .read_resource(&request.uri, &context.ct)
            .await
        {
            Ok(Some(contents)) => {
                return Ok(ReadResourceResult::new(vec![contents])
                    .with_ttl_ms(0)
                    .with_cache_scope(CacheScope::Private)
                    .into());
            }
            Ok(None) => {}
            Err(error) => {
                tracing::error!(category = "resource_read_failed", "resource read failed");
                return Err(McpError::internal_error(error.to_string(), None));
            }
        }
        if request.uri.starts_with(ARTIFACT_RESOURCE_URI_PREFIX) {
            if let Some(pcs) = &self.pcs {
                return pcs
                    .read_resource(request)
                    .await
                    .map(Into::into)
                    .map_err(|error| {
                        tracing::error!(category = "pc_resource_failed", "PC resource read failed");
                        McpError::resource_not_found(error, None)
                    });
            }
            tracing::error!(category = "resource_not_found", "resource not found");
            return Err(McpError::resource_not_found(
                "Unknown or expired exported-file resource".to_string(),
                None,
            ));
        }
        let Some(contents) = review_ui::contents_for_uri(&request.uri) else {
            tracing::error!(category = "resource_not_found", "resource not found");
            return Err(McpError::resource_not_found(
                format!("Unknown resource: {}", request.uri),
                None,
            ));
        };
        Ok(ReadResourceResult::new(vec![contents])
            .with_ttl_ms(0)
            .with_cache_scope(CacheScope::Private)
            .into())
    }

    async fn call_tool(
        &self,
        request: CallToolRequestParams,
        context: RequestContext<RoleServer>,
    ) -> Result<CallToolResponse, McpError> {
        let conversation = ConversationIdentity::from_request_meta(&context.meta).or_else(|| {
            request
                .meta
                .as_ref()
                .and_then(ConversationIdentity::from_request_meta)
        });
        let call_id = self.next_tool_call_id.fetch_add(1, Ordering::Relaxed);
        let mut name = request.name.as_ref().to_string();
        let mut forwarded_request = request.clone();
        let mut forwarded_meta = request.meta.clone().unwrap_or_default();
        forwarded_meta.extend(context.meta.clone());
        if conversation.is_none() {
            forwarded_meta.insert(
                "openai/session".into(),
                json!(
                    self.pcs
                        .as_ref()
                        .map(|p| p.transport_key(self.session.audit_id()))
                        .unwrap_or_else(|| format!("pc-transport-{}", self.session.audit_id()))
                ),
            );
        }
        forwarded_request.meta = Some(forwarded_meta);
        let mut args = request.arguments.map(Value::Object).unwrap_or(Value::Null);
        let rd_dispatch = name == "mcp" && args.get("source").and_then(Value::as_str) == Some("rd");
        if rd_dispatch {
            let file = args.get("file").cloned();
            name = args
                .get("tool")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string();
            args = args.get("arguments").cloned().unwrap_or_else(|| json!({}));
            if !args.is_object() {
                tracing::error!(target: "remote_control::tool", call_id, tool = "mcp", status = "error", category = "invalid_nested_args", "tool rejected");
                return Err(McpError::invalid_params(
                    "arguments must be an object",
                    None,
                ));
            }
            if let Some(file) = file {
                if name != "exchange" {
                    tracing::error!(target: "remote_control::tool", call_id, tool = "mcp", status = "error", category = "invalid_attachment_tool", "tool rejected");
                    return Err(McpError::invalid_params(
                        "file is only supported for rd/exchange",
                        None,
                    ));
                }
                if args.get("file").is_some() {
                    tracing::error!(target: "remote_control::tool", call_id, tool = "mcp", status = "error", category = "duplicate_attachment", "tool rejected");
                    return Err(McpError::invalid_params(
                        "Provide the attachment only in top-level file",
                        None,
                    ));
                }
                args["file"] = file;
            }
        }
        use crate::tools::js;
        let scope = conversation.as_ref().map(|c| format!("conversation:{}",c.stable_key()))
            .unwrap_or_else(||format!("session:{}", self.session.audit_id()));
        let script_io = name == "interact" && args.get("run").is_some();
        let capture = js::capture(&name, &args);
        let tool_context = ToolRequestContext {
            conversation: conversation.clone(),
            conversation_authorizations: self.conversation_authorizations.clone(),
            artifact_egress: self.artifact_egress.clone(),
            cancellation: context.ct.clone(),
        };

        // Keep `tool` as an Option so that even an unknown-tool call flows through
        // the audit begin/finish pairing below rather than short-circuiting.
        let tool: Option<&dyn Tool> = if rd_dispatch {
            self.tools
                .iter()
                .find(|t| t.name() == "mcp")
                .and_then(|hub| hub.nested_tool(&name))
        } else {
            self.tools
                .iter()
                .find(|t| t.name() == name)
                .map(|t| t.as_ref())
        };
        let call_identity = if rd_dispatch {
            ToolCallIdentity::mcp("mcp", "rd", Some(name.clone()))
        } else {
            tool.map(|tool| tool.call_identity(&args))
                .unwrap_or_else(|| ToolCallIdentity::native(name.clone()))
        };

        let directory = self
            .selected_project_root(conversation.as_ref())
            .await
            .unwrap_or_else(|| self.config.work_dir.clone());
        let activity = crate::logging::Activity::new(
            &name,
            &args,
            &directory,
            conversation.as_ref().map(ConversationIdentity::audit_hash),
            &self.log_redactor,
        );
        crate::logging::ACTIVITY
            .scope(activity, async {
                // Verbose-diagnostics / audit preamble (#15). `needs_scope` gates the cost
                // of building an audit scope and argument summaries to the cases that will
                // actually consume them.
                let needs_scope = self.audit.is_some()
                    || tracing::enabled!(target: "remote_control::tool", tracing::Level::DEBUG);
                let needs_input_schema = needs_scope
                    || self
                        .tool_logging
                        .as_ref()
                        .is_some_and(|logger| logger.logs_requests());
                let input_schema = needs_input_schema
                    .then(|| tool.map(|tool| tool.input_schema()))
                    .flatten();
                let tool_log_call = self.tool_logging.as_ref().map(|logger| {
                    logger.begin(call_id, &call_identity, &args, input_schema.as_ref())
                });
                let start_scope = if needs_scope {
                    Some(self.audit_scope(conversation.as_ref()).await)
                } else {
                    None
                };
                let audit_call = self.audit.as_ref().and_then(|audit| {
                    start_scope.as_ref().map(|scope| {
                        audit.begin_tool(
                            call_id,
                            &call_identity,
                            &args,
                            input_schema.as_ref(),
                            scope,
                        )
                    })
                });
                if let Some(scope) = start_scope.as_ref() {
                    tracing::debug!(
                        target: "remote_control::tool",
                        call_id,
                        tool = %name,
                        resolved_tool = %call_identity.resolved_tool(),
                        mcp_server = call_identity.mcp_server.as_deref().unwrap_or("-"),
                        mcp_tool = call_identity.mcp_tool.as_deref().unwrap_or("-"),
                        transport_session_id = scope.transport_session_id,
                        conversation_id = scope.conversation_id.as_deref().unwrap_or("-"),
                        project_id = scope.project_id.as_deref().unwrap_or("-"),
                        argument_fields = %argument_field_names(&args, input_schema.as_ref()),
                        "tool started"
                    );
                }
                if tracing::enabled!(target: "remote_control::tool", tracing::Level::TRACE) {
                    tracing::trace!(
                        target: "remote_control::tool",
                        call_id,
                        tool = %name,
                        resolved_tool = %call_identity.resolved_tool(),
                        mcp_server = call_identity.mcp_server.as_deref().unwrap_or("-"),
                        mcp_tool = call_identity.mcp_tool.as_deref().unwrap_or("-"),
                        argument_summary = %summarize_arguments(&args, input_schema.as_ref()),
                        "tool arguments summarized"
                    );
                }

                let started = Instant::now();
                let mut failure_category = if tool.is_none() { "unknown_tool" } else { "tool_failed" };
                let command = (!self.private_worker && name == "exec")
                    .then(|| args.get("cmd")?.as_str().map(|s| self.log_redactor.redact_text_preview(s, 512))).flatten();
                let execution = async {
                    if let Some(error) = self
                        .conversation_auth_error(&name, conversation.as_ref())
                        .await
                    {
                        failure_category = "unauthorized";
                        error
                    } else if !rd_dispatch && name == "js" {
                        let mut nested_context = context.clone();
                        if let Some(meta) = request.meta.clone() {
                            nested_context.meta = meta;
                            nested_context.meta.extend(context.meta.clone());
                        }
                        js::run(args, scope.clone(), Some((self.clone(), nested_context)),
                                tool_context.cancellation.clone()).await
                    } else if !rd_dispatch && name == "interact" && !script_io
                        && ["op", "seq", "text", "cursor", "limit"].iter().any(|k| args.get(k).is_some()) {
                        ToolResult::error("JS interaction requires run and op. Use session_id and chars for exec.")
                    } else if !rd_dispatch && script_io {
                        js::interact(&scope, &args)
                    } else if name == "pc" && !rd_dispatch && !args.is_null()
                        && !args.as_object().is_some_and(|v| v.is_empty()) {
                        failure_category = "invalid_pc_args";
                        ToolResult::error("pc is read-only. Switch with mcp(source=rd, tool=pc, arguments={name}).")
                    } else if name == "pc" && args.get("name").is_some_and(|v| !v.is_string()) {
                        failure_category = "invalid_pc_args";
                        ToolResult::error("name must be a PC name string")
                    } else if let Some(pcs) = &self.pcs {
                        let key = conversation.as_ref().map(|c| c.stable_key().to_string())
                            .unwrap_or_else(|| pcs.transport_key(self.session.audit_id()));
                        let router = pcs.clone();
                        let change = if rd_dispatch && name == "pc" { args.get("name").and_then(Value::as_str).map(str::to_owned) } else { None };
                        let selected = tokio::task::spawn_blocking(move || router.selection(&key, change.as_deref())).await;
                        match selected {
                            Ok(Ok(selected)) if name == "pc" => {
                                let value = json!({
                                "selected": selected, "default": "dc-box",
                                "pcs": pcs.profiles(),
                                "notice":"Call context after switching. Existing commands keep their original PC; interact routes by session_id. Browser and desktop always use main."
                                });
                                ToolResult::text(value.to_string()).with_structured(value)
                            },
                            Ok(Ok(selected)) if pcs.should_forward(&name, &args, &selected) => {
                                let (result, category) = pcs.forward(forwarded_request, &selected, &self.config, &name, &args).await;
                                failure_category = category;
                                result
                            },
                            Ok(Ok(_)) => self.call_local(tool, &name, args, conversation.as_ref(), &tool_context).await,
                            Ok(Err(error)) => { failure_category = "pc_selection_failed"; ToolResult::error(error) },
                            Err(error) => { failure_category = "pc_selection_failed"; ToolResult::error(format!("PC selection failed: {error}")) },
                        }
                    } else {
                        self.call_local(tool, &name, args, conversation.as_ref(), &tool_context).await
                    }
                };
                let mut result =
                    await_tool_result(&name, &tool_context.cancellation, execution).await;
                if let Some(cmd) = command.filter(|_| failure_category != "unauthorized") {
                    crate::live::record(cmd, result.is_error).await;
                }

                finalize_model_visible_result(
                    tool,
                    &mut result,
                    &self.config,
                );
                let duration_ms = started.elapsed().as_millis().min(u64::MAX as u128) as u64;
                if let (Some(logger), Some(call)) = (&self.tool_logging, tool_log_call.as_ref()) {
                    logger.finish(call, &call_identity, &result, duration_ms);
                }
                if result.is_error && failure_category != "worker_tool_failed" {
                    tracing::error!(
                        target: "remote_control::tool",
                        call_id, tool = name.as_str(), status = "error",
                        category = if tool_context.cancellation.is_cancelled() { "tool_cancelled" } else { failure_category },
                        duration_ms, "tool failed"
                    );
                } else if !tool_log_call
                    .as_ref()
                    .is_some_and(|call| call.events_enabled())
                {
                    tracing::info!(
                        target: "remote_control::tool",
                        call_id,
                        tool = %name,
                        resolved_tool = %call_identity.resolved_tool(),
                        mcp_server = call_identity.mcp_server.as_deref().unwrap_or("-"),
                        mcp_tool = call_identity.mcp_tool.as_deref().unwrap_or("-"),
                        status = if result.is_error { "error" } else { "ok" },
                        duration_ms,
                        "tool completed"
                    );
                }
                if tracing::enabled!(target: "remote_control::tool", tracing::Level::DEBUG) {
                    tracing::debug!(
                        target: "remote_control::tool",
                        call_id,
                        tool = %name,
                        resolved_tool = %call_identity.resolved_tool(),
                        mcp_server = call_identity.mcp_server.as_deref().unwrap_or("-"),
                        mcp_tool = call_identity.mcp_tool.as_deref().unwrap_or("-"),
                        output_summary = %summarize_output(&result),
                        "tool output summarized"
                    );
                }
                if let (Some(audit), Some(call), Some(start_scope)) =
                    (&self.audit, audit_call.as_ref(), start_scope.as_ref())
                {
                    if name == SetProjectRoot::NAME {
                        let finish_scope = self.audit_scope(conversation.as_ref()).await;
                        audit.finish_tool(
                            call,
                            &call_identity,
                            &result,
                            duration_ms,
                            &finish_scope,
                        );
                    } else {
                        audit.finish_tool(call, &call_identity, &result, duration_ms, start_scope);
                    }
                }
                if self.private_worker {
                    crate::pc::attach_directory_metadata(&mut result);
                }
                let answer = to_call_tool_result(result);
                if !self.private_worker && failure_category != "unauthorized" {
                    js::record(&scope, capture, &answer, name == "js" || script_io);
                }
                Ok(answer.into())
            })
            .await
    }
}

async fn health(State(tool_count): State<usize>) -> Json<Value> {
    Json(json!({ "status": "ok", "tools": tool_count, "memory": crate::allocator::status() }))
}

/// Private same-user worker. Stdio is owned by the parent router; no listener,
/// browser connection, tunnel, or independent authorization setup is started.
pub async fn start_stdio_worker(config: AppConfig) -> anyhow::Result<()> {
    use rmcp::ServiceExt;
    let bridge = crate::bridge::connect_upstreams(&config).await;
    let _services = bridge.services;
    let mut tools = load_tools_for_config(&config);
    tools.extend(bridge.tools);
    crate::tools::mcp_hub::install(&mut tools, &config);
    let exec = Arc::new(ConversationExecSessionStore::new());
    exec.spawn_idle_reaper(Duration::from_secs(300));
    let session = SessionState::new();
    session.spawn_idle_reaper(Duration::from_secs(300));
    let artifact_egress = Arc::new(ArtifactEgressStore::new(config.artifact_egress.clone()));
    artifact_egress.spawn_reaper();
    let handler = CodexHandler {
        private_worker: true,
        pcs: None,
        log_redactor: Arc::new(crate::redaction::SecretRedactor::for_tool_logging(&config)),
        artifact_egress,
        conversation_authorizations: Arc::new(ConversationAuthorizationStore::for_current_user(
            &config,
        )),
        config: Arc::new(config),
        tools: Arc::new(tools),
        project_bindings: Arc::new(ProjectBindingStore::for_current_user()),
        conversation_exec_sessions: exec,
        audit: None,
        tool_logging: None,
        next_tool_call_id: Arc::new(AtomicU64::new(1)),
        session,
    };
    handler
        .serve((tokio::io::stdin(), tokio::io::stdout()))
        .await?
        .waiting()
        .await?;
    Ok(())
}

/// Build the axum app and serve it. Ports `startHttpServer`.
fn remote_http_config() -> StreamableHttpServerConfig {
    let mut config = StreamableHttpServerConfig::default();
    config.json_response = true;
    // Gemini's HTTP proxy does not replay Mcp-Session-Id between its
    // initialize and tools/list requests. A stateful server replies with
    // a session ID on initialize, then the next POST starts a new handshake
    // instead of reaching tool discovery. Use request-scoped stateless MCP.
    // Protocol 2026-07-28 is stateless already; older clients can negotiate
    // and use the same endpoint with their MCP-Protocol-Version header.
    config.legacy_session_mode = false;
    config
}

pub async fn start_http_server(mut config: AppConfig) -> anyhow::Result<()> {
    crate::transport::validate(&config)?;
    let native_tunnel = config.transport == crate::transport::Transport::Codex;
    {
        if config.api_key.is_some() {
            anyhow::bail!(
                "Remote Control generates its private origin key; remove apiKey from the config"
            );
        }
        config.api_key = Some(generate_internal_bearer_token()?);
    }
    crate::browser_native::start(&config.browser).await?;
    let audit = AuditLogger::open(&config)?.map(Arc::new);
    let tool_logging = ToolCallLogger::new(&config).map(Arc::new);
    let log_redactor = Arc::new(crate::redaction::SecretRedactor::for_tool_logging(&config));
    let next_tool_call_id = Arc::new(AtomicU64::new(1));
    // Gateway-mode upstreams write their generated skills here; keyed by port so
    // concurrent instances don't clobber each other, and rebuilt fresh per start.
    let gen_dir = std::env::temp_dir()
        .join("codex-free-gateway-skills")
        .join(config.port.to_string());
    let _ = std::fs::remove_dir_all(&gen_dir);
    config.generated_skills_dir = Some(gen_dir);
    let project_bindings = Arc::new(ProjectBindingStore::for_current_user());
    let conversation_exec_sessions = Arc::new(ConversationExecSessionStore::new());
    conversation_exec_sessions.spawn_idle_reaper(Duration::from_secs(300));
    let artifact_egress = Arc::new(ArtifactEgressStore::new(config.artifact_egress.clone()));
    artifact_egress.spawn_reaper();
    let conversation_authorizations =
        Arc::new(ConversationAuthorizationStore::for_current_user(&config));

    let config = Arc::new(config);

    let (catalog, bridge_report) = crate::live::desktop(config.clone()).await;
    let mut all_tools = load_tools_for_config(&config);
    let pcs = if config.pcs.enabled {
        Some(Arc::new(crate::pc::PcRouter::connect(&config).await?))
    } else {
        None
    };
    if let Some(router) = &pcs {
        for tool in router.tools().await? {
            if !matches!(tool.name(), "mcp" | "mcp_get")
                && !all_tools
                    .iter()
                    .any(|existing| existing.name() == tool.name())
            {
                all_tools.push(tool);
            }
        }
    }
    crate::tools::mcp_hub::install_live(&mut all_tools, &config, Some(catalog));
    let tools = Arc::new(all_tools);
    let tool_count = tools.len();

    // Streamable HTTP transport config. `json_response` mirrors the TS
    // `enableJsonResponse: true` so simple request/response tools return
    // `application/json` rather than SSE.
    let mut http_config = remote_http_config();
    let mcp_cancellation = http_config.cancellation_token.clone();
    http_config.allowed_hosts = if native_tunnel {
        vec!["127.0.0.1".into(), "localhost".into(), "::1".into()]
    } else {
        config.allowed_hosts.clone()
    };
    let factory_pcs = pcs.clone();
    let factory_config = config.clone();
    let factory_tools = tools.clone();
    let factory_project_bindings = project_bindings.clone();
    let factory_conversation_authorizations = conversation_authorizations.clone();
    let factory_conversation_exec_sessions = conversation_exec_sessions.clone();
    let factory_artifact_egress = artifact_egress.clone();
    let factory_audit = audit.clone();
    let factory_tool_logging = tool_logging.clone();
    let factory_log_redactor = log_redactor.clone();
    let factory_next_tool_call_id = next_tool_call_id.clone();
    let service = StreamableHttpService::new(
        move || {
            let session = SessionState::new();
            session.spawn_idle_reaper(Duration::from_secs(300));
            Ok(CodexHandler {
                private_worker: false,
                pcs: factory_pcs.clone(),
                config: factory_config.clone(),
                tools: factory_tools.clone(),
                project_bindings: factory_project_bindings.clone(),
                conversation_authorizations: factory_conversation_authorizations.clone(),
                conversation_exec_sessions: factory_conversation_exec_sessions.clone(),
                artifact_egress: factory_artifact_egress.clone(),
                audit: factory_audit.clone(),
                tool_logging: factory_tool_logging.clone(),
                log_redactor: factory_log_redactor.clone(),
                next_tool_call_id: factory_next_tool_call_id.clone(),
                session,
            })
        },
        Arc::new(LocalSessionManager::default()),
        http_config,
    );

    let app = Router::new()
        .route("/health", get(health))
        .with_state(tool_count)
        .nest_service("/mcp", service)
        .layer(axum::middleware::from_fn_with_state(
            config.clone(),
            require_auth,
        ));
    #[cfg(target_os = "linux")]
    let mut dashboard_oauth = None;
    let app = if native_tunnel {
        app
    } else {
        let oauth = crate::oauth::OAuthState::new(
            config
                .cloudflare
                .as_ref()
                .expect("validated Cloudflare config")
                .oauth
                .clone(),
            config.api_key.clone().expect("generated origin key"),
        )?;
        #[cfg(target_os = "linux")]
        { dashboard_oauth = Some(oauth.clone()); }
        app.layer(axum::middleware::from_fn_with_state(
            oauth.clone(),
            crate::oauth::authenticate,
        ))
        .merge(oauth.routes())
    };

    let app = app.layer(axum::middleware::from_fn(mcp_http_diagnostics));
    let bind_host = "127.0.0.1";
    let listener = tokio::net::TcpListener::bind((bind_host, config.port)).await?;
    #[cfg(target_os = "linux")]
    let _dashboard_approval = if let Some(oauth) = dashboard_oauth {
        // The manual owner proof remains supported for existing deployments.
        // Never expose a remote approval endpoint if the private local channel
        // cannot be established.
        match crate::owner_approval::start(oauth, config.port).await {
            Ok(channel) => Some(channel),
            Err(_) => {
                tracing::warn!("Desktop owner approval is unavailable; check the private user runtime directory");
                None
            }
        }
    } else { None };

    tracing::info!(
        "Ready http://{}:{} {} {} tools auth {}",
        bind_host,
        config.port,
        config
            .work_dir
            .file_name()
            .unwrap_or(config.work_dir.as_os_str())
            .to_string_lossy(),
        tool_count,
        "on",
    );
    for line in &bridge_report {
        tracing::info!("mcp={line}");
    }
    if config.conversation_auth_token.is_some() {
        tracing::info!("Chat authorization on");
    }
    if let Some(logger) = tool_logging.as_ref() {
        tracing::info!(
            "Payloads {} {} request ≤{}B response ≤{}B redacted",
            logger.mode().as_str(),
            logger.level().as_str(),
            logger.max_request_bytes(),
            logger.max_response_bytes(),
        );
    }
    if let Some(audit) = audit.as_ref() {
        println!("Audit log: {}", audit.path().display());
        println!(
            "Audit command previews: {}",
            if audit.command_previews_enabled() {
                "enabled (bounded and redacted)"
            } else {
                "disabled"
            }
        );
    }
    if !native_tunnel {
        return crate::transport::serve_cloudflare(listener, app, &config).await;
    }
    println!("Exposure: loopback only; starting OpenAI Secure MCP Tunnel");
    run_with_openai_tunnel(listener, app, config, mcp_cancellation).await
}

/// What ended a supervision cycle for a running tunnel. Terminal events (server
/// exit, shutdown signal) are handled inline in the select and never surface here.
enum SuperviseEvent {
    /// The tunnel process exited on its own; the string is the reason.
    Died(String),
    /// The health-probe interval fired; the tunnel must be probed.
    HealthTick,
}

/// Records a restart at `now` in the sliding window, evicting entries older than
/// [`TUNNEL_BREAKER_WINDOW`], and returns the attempt count (window length). The
/// caller trips the circuit breaker once this reaches [`TUNNEL_BREAKER_MAX_RESTARTS`].
fn record_restart(window: &mut Vec<Instant>, now: Instant) -> usize {
    window.retain(|at| now.duration_since(*at) < TUNNEL_BREAKER_WINDOW);
    window.push(now);
    window.len()
}

/// Backoff before the `attempt`-th restart: linear in the attempt, capped.
fn restart_backoff(attempt: usize) -> Duration {
    (TUNNEL_RESTART_BACKOFF_STEP * attempt as u32).min(TUNNEL_RESTART_BACKOFF_MAX)
}

async fn run_with_openai_tunnel(
    listener: tokio::net::TcpListener,
    app: Router,
    config: Arc<AppConfig>,
    mcp_cancellation: CancellationToken,
) -> anyhow::Result<()> {
    let (shutdown_tx, shutdown_rx) = tokio::sync::oneshot::channel::<()>();
    let mut shutdown_tx = Some(shutdown_tx);
    let mut server_task = tokio::spawn(async move {
        axum::serve(listener, app)
            .with_graceful_shutdown(async move {
                let _ = shutdown_rx.await;
            })
            .await
    });

    tokio::task::yield_now().await;
    let start_tunnel = crate::openai_tunnel::start(&config);
    tokio::pin!(start_tunnel);

    let mut tunnel = tokio::select! {
        server_result = &mut server_task => {
            return flatten_server_result(server_result);
        }
        tunnel_result = &mut start_tunnel => {
            match tunnel_result {
                Ok(tunnel) => tunnel,
                Err(error) => {
                    stop_http_server(
                        &mut shutdown_tx,
                        &mcp_cancellation,
                        server_task,
                        HTTP_SERVER_STOP_TIMEOUT,
                    ).await?;
                    return Err(error.context("start OpenAI Secure MCP Tunnel"));
                }
            }
        }
        _ = shutdown_signal() => {
            stop_http_server(
                &mut shutdown_tx,
                &mcp_cancellation,
                server_task,
                HTTP_SERVER_STOP_TIMEOUT,
            ).await?;
            return Ok(());
        }
    };

    println!("OpenAI Secure MCP Tunnel: ready");
    println!("Embedded OpenAI transport v{}",crate::openai_tunnel::TUNNEL_CLIENT_VERSION);
    println!("Tunnel readiness: {}/readyz", tunnel.health_url());
    println!("Tunnel metrics: {}/metrics", tunnel.health_url());
    println!("\nAdd a ChatGPT developer-mode connector/plugin:");
    println!("  Connection type: Tunnel");
    println!("  Tunnel: select the tunnel configured for this process");
    println!("  Authentication: None");
    println!("  Permissions: Allow all actions\n");

    // Supervise the tunnel. The HTTP server keeps running across restarts; only
    // the outbound tunnel-client process is replaced. A restart is triggered by
    // the process exiting (#10) or by consecutive health-probe failures (#11),
    // and is bounded by a circuit breaker so a flapping tunnel cannot loop
    // forever.
    let health_client = crate::openai_tunnel::build_health_client()?;
    let mut health_interval = tokio::time::interval(TUNNEL_HEALTH_INTERVAL);
    health_interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
    health_interval.tick().await; // consume the immediate first tick
    let mut consecutive_failures: u32 = 0;
    let mut restart_window: Vec<Instant> = Vec::new();

    loop {
        let event = tokio::select! {
            server_result = &mut server_task => {
                let shutdown_result = tunnel.shutdown().await;
                flatten_server_result(server_result)?;
                return shutdown_result;
            }
            tunnel_error = tunnel.wait_for_exit() => SuperviseEvent::Died(format!("{tunnel_error:#}")),
            _ = health_interval.tick() => SuperviseEvent::HealthTick,
            _ = shutdown_signal() => {
                let (tunnel_result, server_result) = tokio::join!(
                    tunnel.shutdown(),
                    stop_http_server(
                        &mut shutdown_tx,
                        &mcp_cancellation,
                        server_task,
                        HTTP_SERVER_STOP_TIMEOUT,
                    )
                );
                server_result?;
                return tunnel_result;
            }
        };

        let restart_reason = match event {
            SuperviseEvent::Died(reason) => reason,
            SuperviseEvent::HealthTick => match tunnel.check_health(&health_client).await {
                TunnelHealth::Healthy => {
                    consecutive_failures = 0;
                    continue;
                }
                TunnelHealth::Unhealthy(detail) | TunnelHealth::Unreachable(detail) => {
                    consecutive_failures += 1;
                    tracing::warn!(
                        "OpenAI tunnel health probe failed ({consecutive_failures}/{TUNNEL_HEALTH_FAIL_THRESHOLD}): {detail}"
                    );
                    if consecutive_failures < TUNNEL_HEALTH_FAIL_THRESHOLD {
                        continue;
                    }
                    format!(
                        "health probe failed {consecutive_failures} consecutive times: {detail}"
                    )
                }
            },
        };

        // Restart, bounded by the circuit breaker.
        consecutive_failures = 0;
        let _ = tunnel.shutdown().await;
        tracing::warn!("OpenAI tunnel down; restarting: {restart_reason}");

        loop {
            let attempt = record_restart(&mut restart_window, Instant::now());
            if attempt >= TUNNEL_BREAKER_MAX_RESTARTS {
                stop_http_server(
                    &mut shutdown_tx,
                    &mcp_cancellation,
                    server_task,
                    HTTP_SERVER_STOP_TIMEOUT,
                )
                .await?;
                return Err(anyhow::anyhow!(
                    "OpenAI tunnel restarted {} times within {}s; giving up ({restart_reason})",
                    attempt - 1,
                    TUNNEL_BREAKER_WINDOW.as_secs()
                ));
            }
            let backoff = restart_backoff(attempt);
            println!(
                "OpenAI Secure MCP Tunnel: restart attempt {attempt} in {}s",
                backoff.as_secs()
            );

            tokio::select! {
                _ = tokio::time::sleep(backoff) => {}
                server_result = &mut server_task => {
                    return flatten_server_result(server_result);
                }
                _ = shutdown_signal() => {
                    stop_http_server(
                        &mut shutdown_tx,
                        &mcp_cancellation,
                        server_task,
                        HTTP_SERVER_STOP_TIMEOUT,
                    ).await?;
                    return Ok(());
                }
            }

            let start_tunnel = crate::openai_tunnel::start(&config);
            tokio::pin!(start_tunnel);
            tokio::select! {
                started = &mut start_tunnel => match started {
                    Ok(new_tunnel) => {
                        tunnel = new_tunnel;
                        health_interval.reset();
                        println!(
                            "OpenAI Secure MCP Tunnel: restarted; readiness {}/readyz",
                            tunnel.health_url()
                        );
                        break;
                    }
                    Err(error) => {
                        tracing::warn!("OpenAI tunnel restart attempt {attempt} failed: {error:#}");
                        // Fall through to retry within the breaker window.
                    }
                },
                server_result = &mut server_task => {
                    return flatten_server_result(server_result);
                }
                _ = shutdown_signal() => {
                    stop_http_server(
                        &mut shutdown_tx,
                        &mcp_cancellation,
                        server_task,
                        HTTP_SERVER_STOP_TIMEOUT,
                    ).await?;
                    return Ok(());
                }
            }
        }
    }
}

async fn stop_http_server(
    sender: &mut Option<tokio::sync::oneshot::Sender<()>>,
    cancellation: &CancellationToken,
    mut server_task: HttpServerTask,
    stop_timeout: Duration,
) -> anyhow::Result<()> {
    cancellation.cancel();
    request_server_shutdown(sender);

    match tokio::time::timeout(stop_timeout, &mut server_task).await {
        Ok(result) => flatten_server_result(result),
        Err(_) => {
            tracing::warn!(
                "HTTP server did not stop within {} seconds; aborting remaining connections",
                stop_timeout.as_secs_f64()
            );
            server_task.abort();
            match server_task.await {
                Err(error) if error.is_cancelled() => Ok(()),
                result => flatten_server_result(result),
            }
        }
    }
}

fn request_server_shutdown(sender: &mut Option<tokio::sync::oneshot::Sender<()>>) {
    if let Some(sender) = sender.take() {
        let _ = sender.send(());
    }
}

fn flatten_server_result(
    result: Result<Result<(), std::io::Error>, tokio::task::JoinError>,
) -> anyhow::Result<()> {
    match result {
        Ok(Ok(())) => Ok(()),
        Ok(Err(error)) => Err(error.into()),
        Err(error) => Err(anyhow::anyhow!("HTTP server task failed: {error}")),
    }
}

pub(crate) async fn shutdown_signal() {
    let ctrl_c = async {
        let _ = tokio::signal::ctrl_c().await;
    };

    #[cfg(unix)]
    {
        let terminate = async {
            match tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate()) {
                Ok(mut signal) => {
                    signal.recv().await;
                }
                Err(_) => std::future::pending::<()>().await,
            }
        };
        tokio::select! {
            _ = ctrl_c => {}
            _ = terminate => {}
        }
    }

    #[cfg(not(unix))]
    ctrl_c.await;
}

#[cfg(test)]
mod tests {
    use std::collections::HashMap;
    use std::fmt;
    use std::sync::Mutex;

    use async_trait::async_trait;
    use rmcp::ServiceExt;
    use tracing::field::{Field, Visit};
    use tracing::{Event, Subscriber};
    use tracing_subscriber::filter::LevelFilter;
    use tracing_subscriber::layer::{Context, SubscriberExt};
    use tracing_subscriber::{Layer, Registry};

    use super::*;

    #[test]
    fn streamable_http_accepts_unbound_legacy_client_requests_without_session_header() {
        let config = remote_http_config();
        assert!(!config.legacy_session_mode, "Gemini drops Mcp-Session-Id across requests");
        assert!(config.json_response, "Google can parse JSON tool responses");
        assert!(!config.stateless_protocol_metadata_required,
            "2025-11-25 clients have not adopted the 2026 per-request metadata rules");
    }

    struct NewlyRegisteredTool {
        name: &'static str,
        answer: &'static str,
        is_error: bool,
    }

    #[async_trait]
    impl Tool for NewlyRegisteredTool {
        fn name(&self) -> &'static str {
            self.name
        }

        fn description(&self) -> String {
            "A tool registered only by the dispatch-boundary regression test.".to_string()
        }

        fn input_schema(&self) -> Value {
            json!({
                "type": "object",
                "properties": {
                    "value": { "type": "string" },
                    "private": { "type": "string", "writeOnly": true }
                },
                "required": ["value"],
                "additionalProperties": false
            })
        }

        fn requires_project_root(&self) -> bool {
            false
        }

        async fn call(
            &self,
            _args: Value,
            _config: &AppConfig,
            _session: &SessionState,
        ) -> ToolResult {
            if self.is_error {
                ToolResult::error(self.answer)
            } else {
                ToolResult::text(self.answer)
            }
        }
    }

    #[derive(Clone, Default)]
    struct ToolPayloadCapture {
        events: Arc<Mutex<Vec<HashMap<String, String>>>>,
        ordinary_info_completions: Arc<std::sync::atomic::AtomicUsize>,
        errors: Arc<Mutex<Vec<HashMap<String, String>>>>,
    }

    impl<S> Layer<S> for ToolPayloadCapture
    where
        S: Subscriber,
    {
        fn on_event(&self, event: &Event<'_>, _context: Context<'_, S>) {
            if *event.metadata().level() == tracing::Level::ERROR {
                let mut fields = HashMap::new();
                event.record(&mut ToolPayloadFieldVisitor(&mut fields));
                self.errors.lock().unwrap().push(fields);
            }
            if event.metadata().target() == "remote_control::tool"
                && *event.metadata().level() == tracing::Level::INFO
            {
                self.ordinary_info_completions
                    .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            }
            if event.metadata().target() != "remote_control::tool_payload" {
                return;
            }
            let mut fields = HashMap::new();
            event.record(&mut ToolPayloadFieldVisitor(&mut fields));
            self.events.lock().unwrap().push(fields);
        }
    }

    struct ToolPayloadFieldVisitor<'a>(&'a mut HashMap<String, String>);

    impl Visit for ToolPayloadFieldVisitor<'_> {
        fn record_debug(&mut self, field: &Field, value: &dyn fmt::Debug) {
            self.0
                .insert(field.name().to_string(), format!("{value:?}"));
        }

        fn record_u64(&mut self, field: &Field, value: u64) {
            self.0.insert(field.name().to_string(), value.to_string());
        }

        fn record_bool(&mut self, field: &Field, value: bool) {
            self.0.insert(field.name().to_string(), value.to_string());
        }

        fn record_str(&mut self, field: &Field, value: &str) {
            self.0.insert(field.name().to_string(), value.to_string());
        }
    }

    fn handler_with_tools(
        root: &std::path::Path,
        tools: Vec<Box<dyn Tool>>,
        tool_log_level: crate::types::ToolLogLevel,
    ) -> CodexHandler {
        let mut config = crate::config::default_config(root.to_path_buf());
        config.tool_logging.mode = crate::types::ToolLogMode::All;
        config.tool_logging.level = tool_log_level;
        config.audit.log_file = Some(root.join("audit.jsonl"));
        let tool_logging = ToolCallLogger::new(&config).map(Arc::new);
        let audit = AuditLogger::open(&config).unwrap().map(Arc::new);
        CodexHandler {
            private_worker: false,
            pcs: None,
            log_redactor: Arc::new(crate::redaction::SecretRedactor::for_tool_logging(&config)),
            config: Arc::new(config),
            tools: Arc::new(tools),
            project_bindings: Arc::new(ProjectBindingStore::new(root.join("bindings"))),
            conversation_authorizations: Arc::new(ConversationAuthorizationStore::new()),
            conversation_exec_sessions: Arc::new(ConversationExecSessionStore::new()),
            artifact_egress: Arc::new(ArtifactEgressStore::new(
                crate::types::ArtifactEgressConfig::default(),
            )),
            audit,
            tool_logging,
            next_tool_call_id: Arc::new(AtomicU64::new(1)),
            session: SessionState::new(),
        }
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn worker_directory_metadata_tracks_cd_exec_and_resident_process() {
        let root = tempfile::tempdir().unwrap();
        let first = root.path().join("first");
        let second = root.path().join("second");
        std::fs::create_dir(&first).unwrap();
        std::fs::create_dir(&second).unwrap();
        let mut handler = handler_with_tools(
            root.path(),
            crate::registry::load_tools(),
            crate::types::ToolLogLevel::Info,
        );
        handler.private_worker = true;
        let (server_transport, client_transport) = tokio::io::duplex(64 * 1024);
        let server_task = tokio::spawn(async move {
            handler
                .serve(server_transport)
                .await
                .unwrap()
                .waiting()
                .await
                .unwrap();
        });
        let client = ().serve(client_transport).await.unwrap();
        let cwd = |result: &CallToolResult| {
            result.meta.as_ref().unwrap().0["codex-free/internal-directory"]
                .as_str()
                .unwrap()
                .to_owned()
        };
        let change = client
            .call_tool(
                CallToolRequestParams::new("cd")
                    .with_arguments(json!({"path":first}).as_object().unwrap().clone()),
            )
            .await
            .unwrap();
        assert_eq!(cwd(&change), first.to_string_lossy());
        let read = client
            .call_tool(CallToolRequestParams::new("context"))
            .await
            .unwrap();
        assert_eq!(cwd(&read), first.to_string_lossy());
        let exec = client
            .call_tool(
                CallToolRequestParams::new("exec").with_arguments(
                    json!({"cmd":"sleep 1; pwd", "workdir":second, "yield_time_ms":1})
                        .as_object()
                        .unwrap()
                        .clone(),
                ),
            )
            .await
            .unwrap();
        assert_eq!(cwd(&exec), second.to_string_lossy());
        let id = exec.structured_content.as_ref().unwrap()["session_id"]
            .as_u64()
            .unwrap();
        let changed_back = client
            .call_tool(
                CallToolRequestParams::new("cd")
                    .with_arguments(json!({"path":root.path()}).as_object().unwrap().clone()),
            )
            .await
            .unwrap();
        assert_eq!(cwd(&changed_back), root.path().to_string_lossy());
        let polled = client
            .call_tool(
                CallToolRequestParams::new("interact")
                    .with_arguments(json!({"session_id":id}).as_object().unwrap().clone()),
            )
            .await
            .unwrap();
        assert_eq!(cwd(&polled), second.to_string_lossy());
        assert_eq!(polled.structured_content.as_ref().unwrap()["exit_code"], 0);
        client.cancel().await.unwrap();
        server_task.await.unwrap();
    }

    #[cfg(target_os = "linux")]
    #[tokio::test]
    async fn linked_exchange_metadata_does_not_depend_on_deleted_project() {
        let root = tempfile::tempdir().unwrap();
        let project = root.path().join("owned-project");
        std::fs::create_dir(&project).unwrap();
        let handler = handler_with_tools(root.path(), vec![], crate::types::ToolLogLevel::Info);
        let identity = ConversationIdentity::from_openai_session("owned-linked-transfer-project-fixture").unwrap();
        handler.project_bindings.change_directory(&handler.config,&identity,project.to_str().unwrap()).await.unwrap();
        std::fs::remove_dir(&project).unwrap();
        let error=handler.project_bindings.effective_config(&handler.config,&identity).unwrap_err();
        let context=ToolRequestContext{conversation:Some(identity.clone()),conversation_authorizations:handler.conversation_authorizations.clone(),artifact_egress:handler.artifact_egress.clone(),cancellation:tokio_util::sync::CancellationToken::new()};
        let tool=crate::tools::exchange::Exchange::new(1);
        for direction in ["linked_device_roster","linked_device_review","linked_transfer_status","linked_transfer_cancel"] {
            // Deliberately reject unknown fields before any native metadata
            // dispatch, private state access or actual helper/account call.
            let result=handler.call_local(Some(&tool),"exchange",json!({"direction":direction,"path":"unexpected"}),Some(&identity),&context).await;
            assert!(result.is_error);
            assert!(result.content.iter().any(|c|matches!(c,ToolContent::Text(text) if text=="Invalid linked transfer request")));
        }
        for direction in ["rd_to_linked_device","rd_to_workspace","workspace_to_rd"] {
            let result=handler.call_local(Some(&tool),"exchange",json!({"direction":direction}),Some(&identity),&context).await;
            assert!(result.is_error);
            assert!(result.content.iter().any(|c|matches!(c,ToolContent::Text(text) if text==&error)));
        }
    }

    #[tokio::test]
    async fn exchange_download_pages_round_trip_through_mcp() {
        use base64::{Engine, engine::general_purpose::STANDARD};
        use sha2::{Digest, Sha256};
        let root = tempfile::tempdir().unwrap();
        let source = root.path().join("sample.bin");
        let bytes: Vec<u8> = (0..50_003).map(|i| i as u8).collect();
        std::fs::write(&source, &bytes).unwrap();
        let mut tools = crate::registry::load_tools();
        crate::tools::mcp_hub::install(
            &mut tools,
            &crate::config::default_config(root.path().into()),
        );
        let handler = handler_with_tools(root.path(), tools, crate::types::ToolLogLevel::Info);
        let (server, transport) = tokio::io::duplex(64 * 1024);
        let task = tokio::spawn(async move {
            handler
                .serve(server)
                .await
                .unwrap()
                .waiting()
                .await
                .unwrap();
        });
        let client = ().serve(transport).await.unwrap();
        let exchange = |args: Value| {
            CallToolRequestParams::new("mcp").with_arguments(
                json!({"source":"rd","tool":"exchange","arguments":args})
                    .as_object()
                    .unwrap()
                    .clone(),
            )
        };
        let receipt = client
            .call_tool(exchange(json!({
                "direction":"rd_to_workspace","path":"sample.bin"
            })))
            .await
            .unwrap();
        assert_eq!(receipt.is_error, Some(false), "{:?}", receipt.content);
        let ContentBlock::ResourceLink(link) = &receipt.content[1] else {
            panic!("missing resource")
        };
        std::fs::write(&source, b"replacement").unwrap();
        let mut result = Vec::new();
        loop {
            let args = json!({"direction":"rd_to_workspace", "download_token":link.uri, "offset":result.len()});
            let reply = client.call_tool(exchange(args)).await.unwrap();
            assert_eq!(reply.is_error, Some(false), "{:?}", reply.content);
            let page = reply.structured_content.unwrap();
            assert_eq!(page["offset"], result.len());
            assert_eq!(
                page["sha256"],
                receipt.structured_content.as_ref().unwrap()["sha256"]
            );
            assert_eq!(page["bytes"], bytes.len());
            let chunk = STANDARD.decode(page["base64"].as_str().unwrap()).unwrap();
            assert!(!chunk.is_empty() && chunk.len() <= 24 * 1024);
            result.extend(chunk);
            assert_eq!(page["next_offset"], result.len());
            if page["eof"] == true {
                break;
            }
        }
        assert_eq!(
            receipt.structured_content.unwrap()["sha256"],
            format!("{:x}", Sha256::digest(&result))
        );
        assert_eq!(result, bytes);
        for (offset, limit) in [(7, 5), (bytes.len(), 1)] {
            let args = json!({"direction":"rd_to_workspace", "download_token":link.uri, "offset":offset, "limit":limit});
            let reply = client.call_tool(exchange(args)).await.unwrap();
            let page = reply.structured_content.unwrap();
            let end = bytes.len().min(offset + limit);
            assert_eq!(page["base64"], STANDARD.encode(&bytes[offset..end]));
            assert_eq!(page["next_offset"], end);
            assert_eq!(page["eof"], end == bytes.len());
        }
        for invalid in [
            json!({"download_token":"wrong", "offset":0}),
            json!({"download_token":link.uri, "offset":bytes.len()+1}),
            json!({"download_token":link.uri, "offset":0,"limit":0}),
            json!({"download_token":link.uri, "offset":0, "path":"sample.bin"}),
            json!({"download_token":link.uri, "offset":-1}),
        ] {
            let mut args = invalid;
            args["direction"] = json!("rd_to_workspace");
            assert_eq!(
                client.call_tool(exchange(args)).await.unwrap().is_error,
                Some(true)
            );
        }
        client.cancel().await.unwrap();
        task.await.unwrap();
    }

    #[tokio::test]
    async fn native_tool_names_and_cd_dispatch_work_over_mcp() {
        let root = tempfile::tempdir().unwrap();
        let child = root.path().join("child");
        std::fs::create_dir(&child).unwrap();
        std::fs::write(child.join("example.txt"), "selected directory").unwrap();
        let handler = handler_with_tools(
            root.path(),
            crate::registry::load_tools(),
            crate::types::ToolLogLevel::Info,
        );
        let (server_transport, client_transport) = tokio::io::duplex(64 * 1024);
        let server_task = tokio::spawn(async move {
            handler
                .serve(server_transport)
                .await
                .unwrap()
                .waiting()
                .await
                .unwrap();
        });
        let client = ().serve(client_transport).await.unwrap();
        let tools = client.list_all_tools().await.unwrap();
        let names: Vec<_> = tools.iter().map(|tool| tool.name.as_ref()).collect();
        assert_eq!(
            names,
            [
                "cd", "read", "write", "patch", "exec", "interact", "image", "context", "memory",
                "skills", "mode", "js", "recall", "browser", "cua", "messaging", "message"
            ]
        );
        let invalid_switch = client
            .call_tool(CallToolRequestParams::new("pc")
                .with_arguments(json!({"name":"main"}).as_object().unwrap().clone()))
            .await.unwrap();
        assert_eq!(invalid_switch.is_error, Some(true));
        assert!(invalid_switch.content[0].as_text().unwrap().text.contains("pc is read-only"));
        let message = client
            .call_tool(
                CallToolRequestParams::new("message")
                    .with_arguments(json!({"action": "list"}).as_object().unwrap().clone()),
            )
            .await
            .unwrap();
        assert_eq!(message.is_error, Some(true));
        assert!(message.content.iter().any(|content| {
            content
                .as_text()
                .is_some_and(|text| text.text.contains("stable conversation identity"))
        }));
        let change = client
            .call_tool(
                CallToolRequestParams::new("cd")
                    .with_arguments(json!({"path": "child"}).as_object().unwrap().clone()),
            )
            .await
            .unwrap();
        assert_eq!(change.is_error, Some(false));
        let result = client
            .call_tool(
                CallToolRequestParams::new("read")
                    .with_arguments(json!({"path": "example.txt"}).as_object().unwrap().clone()),
            )
            .await
            .unwrap();
        assert_eq!(result.is_error, Some(false));
        assert!(
            result.structured_content.unwrap()["content"]
                .as_str()
                .unwrap()
                .contains("selected directory")
        );
        let request = |name: &'static str, args: Value| {
            CallToolRequestParams::new(name).with_arguments(args.as_object().unwrap().clone())
        };
        let js = client.call_tool(request("js", json!({"code":r#"
            const r = await tools.files.read({path:'example.txt'});
            state.save('row', r.content);
            console.log((await tools.mode()).platform);
            return r.content;
        "#}))).await.unwrap();
        assert_eq!(js.is_error, Some(false), "{js:?}");
        let answer = js.structured_content.unwrap();
        assert_eq!(answer["output"], "desktop\n");
        assert!(answer["result"].as_str().unwrap().contains("selected directory"));
        let start = client.call_tool(request("js", json!({"async":true,
            "code":"console.log('ready'); return [state.load('row'), await stdin.read(), await stdin.read()];"
        }))).await.unwrap().structured_content.unwrap();
        let key = start["run"].as_str().unwrap();
        for args in [json!({"run":key,"op":"write","seq":0,"text":"hello"}),
                     json!({"run":key,"op":"eof","seq":1})] {
            let sent = client.call_tool(request("interact",args)).await.unwrap();
            assert_eq!(sent.is_error,Some(false),"{sent:?}");
        }
        let mut cursor=0;
        let mut output=String::new();
        let terminal = tokio::time::timeout(std::time::Duration::from_secs(4),async {
            loop {
                let page = client.call_tool(request("interact",json!({"run":key,"op":"read","cursor":cursor})))
                    .await.unwrap().structured_content.unwrap();
                output.push_str(page["text"].as_str().unwrap());
                cursor=page["next_cursor"].as_u64().unwrap();
                if page.get("answer").is_some(){break page}
                tokio::time::sleep(std::time::Duration::from_millis(10)).await;
            }
        }).await.unwrap();
        assert_eq!(terminal["status"],"completed","{terminal}");
        assert_eq!(output,"ready\n");
        assert_eq!(terminal["answer"]["result"], json!([answer["result"],"hello",null]));
        let reap=client.call_tool(request("interact",json!({"run":key,"op":"reap"}))).await.unwrap();
        assert_eq!(reap.is_error,Some(false));
        for source in ["return tools.call('js',{})","return tools.call('exec',{cmd:'pwd'})"] {
            let failure=client.call_tool(request("js",json!({"code":source}))).await.unwrap();
            assert_eq!(failure.is_error,Some(true));
        }
        let context = client
            .call_tool(CallToolRequestParams::new("context"))
            .await
            .unwrap();
        assert_eq!(
            context.structured_content.unwrap()["environment"]["cwd"],
            child.canonicalize().unwrap().to_string_lossy().as_ref()
        );
        for old in [
            "read_file",
            "write_file",
            "apply_patch",
            "view_image",
            "run",
            "run_command",
            "exec_command",
            "write_stdin",
            "clock_curr_time",
            "clock_sleep",
            "git_status",
            "git_log",
            "git_push",
            "git_commit",
            "list_directory",
            "list_projects",
            "set_project_root",
            "show_changes",
            "get_agent_brief",
            "get_environment",
            "get_project_doc",
        ] {
            let result = client
                .call_tool(CallToolRequestParams::new(old))
                .await
                .unwrap();
            assert_eq!(
                result.is_error,
                Some(true),
                "old tool still callable: {old}"
            );
            assert!(
                serde_json::to_string(&result.content)
                    .unwrap()
                    .contains(&format!("Unknown tool: {old}"))
            );
        }
        client.cancel().await.unwrap();
        server_task.await.unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn failures_before_and_after_dispatch_are_logged_once_at_error_level_without_payloads() {
        let root = tempfile::tempdir().unwrap();
        let mut tools = crate::registry::load_tools();
        tools.push(Box::new(NewlyRegisteredTool {
            name: "error_fixture",
            answer: "private failure output",
            is_error: true,
        }));
        let mut handler = handler_with_tools(root.path(), tools, crate::types::ToolLogLevel::Info);
        handler.tool_logging = None;
        let capture = ToolPayloadCapture::default();
        let errors = capture.errors.clone();
        let subscriber = Registry::default().with(capture.with_filter(LevelFilter::WARN));
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        tracing::subscriber::with_default(subscriber, || {
            runtime.block_on(async {
            let (server_transport, client_transport) = tokio::io::duplex(16 * 1024);
            let server_task = tokio::spawn(async move {
                handler.serve(server_transport).await.unwrap().waiting().await.unwrap();
            });
            let client = ().serve(client_transport).await.unwrap();
            for args in [
                json!({"source":"rd", "tool":"pc", "arguments":"private invalid arguments"}),
                json!({"source":"rd", "tool":"pc", "file":"private attachment"}),
                json!({"source":"rd", "tool":"exchange", "file":"private attachment", "arguments":{"file":"private duplicate"}}),
            ] {
                assert!(client.call_tool(CallToolRequestParams::new("mcp").with_arguments(args.as_object().unwrap().clone())).await.is_err());
            }
            assert_eq!(client.call_tool(CallToolRequestParams::new("unknown_fixture")).await.unwrap().is_error, Some(true));
            assert_eq!(client.call_tool(CallToolRequestParams::new("error_fixture")).await.unwrap().is_error, Some(true));
            let failed_exec = client.call_tool(CallToolRequestParams::new("exec").with_arguments(
                json!({"cmd":"printf private-output; exit 7", "workdir":root.path(), "yield_time_ms":1000}).as_object().unwrap().clone()
            )).await.unwrap();
            assert_eq!(failed_exec.is_error, Some(false));
            assert_eq!(failed_exec.structured_content.as_ref().unwrap()["exit_code"], 7);
            let running = client.call_tool(CallToolRequestParams::new("exec").with_arguments(
                json!({"cmd":"read -r ignored; exit 8", "workdir":root.path(), "keep_stdin_open":true, "yield_time_ms":1}).as_object().unwrap().clone()
            )).await.unwrap();
            let id = running.structured_content.as_ref().unwrap()["session_id"].as_u64().unwrap();
            let failed_interact = client.call_tool(CallToolRequestParams::new("interact").with_arguments(
                json!({"session_id":id, "chars":"done\n", "yield_time_ms":2000}).as_object().unwrap().clone()
            )).await.unwrap();
            assert_eq!(failed_interact.is_error, Some(false));
            assert_eq!(failed_interact.structured_content.as_ref().unwrap()["exit_code"], 8);
            assert!(client.read_resource(ReadResourceRequestParams::new("private://unknown-secret")).await.is_err());
            client.cancel().await.unwrap();
            server_task.await.unwrap();
        })
        });
        let errors = errors.lock().unwrap();
        let (background, dispatched): (Vec<_>, Vec<_>) = errors
            .iter()
            .partition(|e| e["category"] == "command_exit_failed");
        assert_eq!(background.len(), 2, "{errors:?}");
        let mut exit_codes: Vec<_> = background.iter().map(|e| e["exit_code"].as_str()).collect();
        exit_codes.sort_unstable();
        assert_eq!(exit_codes, ["7", "8"]);
        assert!(background.iter().all(|e| e["tool"] == "exec"));
        assert_ne!(background[0]["session_id"], background[1]["session_id"]);
        assert_eq!(dispatched.len(), 6, "{errors:?}");
        let categories: Vec<_> = dispatched.iter().map(|e| e["category"].as_str()).collect();
        assert_eq!(
            categories,
            [
                "invalid_nested_args",
                "invalid_attachment_tool",
                "duplicate_attachment",
                "unknown_tool",
                "tool_failed",
                "resource_not_found"
            ]
        );
        for (index, error) in dispatched[..5].iter().enumerate() {
            assert_eq!(error["call_id"], (index + 1).to_string());
        }
        let serialized = serde_json::to_string(&*errors).unwrap();
        assert!(!serialized.contains("private"), "{serialized}");
        assert!(!serialized.contains("secret"), "{serialized}");
    }

    #[test]
    fn common_dispatch_boundary_observes_new_tools_and_preserves_results() {
        let root = tempfile::tempdir().unwrap();
        let handler = handler_with_tools(
            root.path(),
            vec![
                Box::new(NewlyRegisteredTool {
                    name: "new_success_fixture",
                    answer: "unchanged success answer",
                    is_error: false,
                }),
                Box::new(NewlyRegisteredTool {
                    name: "new_failure_fixture",
                    answer: "unchanged failure answer",
                    is_error: true,
                }),
            ],
            crate::types::ToolLogLevel::Info,
        );
        let capture = ToolPayloadCapture::default();
        let events = capture.events.clone();
        let ordinary_info_completions = capture.ordinary_info_completions.clone();
        let subscriber = Registry::default().with(capture);
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();

        let (success, failure) = tracing::subscriber::with_default(subscriber, || {
            runtime.block_on(async move {
                let (server_transport, client_transport) = tokio::io::duplex(16 * 1024);
                let server_task = tokio::spawn(async move {
                    handler
                        .serve(server_transport)
                        .await
                        .unwrap()
                        .waiting()
                        .await
                        .unwrap();
                });
                let client = ().serve(client_transport).await.unwrap();
                let arguments = json!({
                    "value": "visible request",
                    "private": "schema-protected request"
                })
                .as_object()
                .unwrap()
                .clone();
                let success = client
                    .call_tool(
                        CallToolRequestParams::new("new_success_fixture")
                            .with_arguments(arguments.clone()),
                    )
                    .await
                    .unwrap();
                let failure = client
                    .call_tool(
                        CallToolRequestParams::new("new_failure_fixture").with_arguments(arguments),
                    )
                    .await
                    .unwrap();
                client.cancel().await.unwrap();
                server_task.await.unwrap();
                (success, failure)
            })
        });

        assert_eq!(success.is_error, Some(false));
        assert_eq!(
            success.content[0].as_text().unwrap().text,
            "unchanged success answer"
        );
        assert_eq!(failure.is_error, Some(true));
        assert_eq!(
            failure.content[0].as_text().unwrap().text,
            "unchanged failure answer"
        );

        let events = events.lock().unwrap();
        assert_eq!(events.len(), 4);
        assert_eq!(
            ordinary_info_completions.load(std::sync::atomic::Ordering::Relaxed),
            0,
            "payload observation must replace, not duplicate, the ordinary info completion"
        );
        for pair in events.as_chunks::<2>().0 {
            assert_eq!(pair[0]["phase"], "start");
            assert_eq!(pair[1]["phase"], "finish");
            assert_eq!(pair[0]["call_id"], pair[1]["call_id"]);
            assert_eq!(pair[0]["resolved_tool"], pair[0]["tool"]);
            assert!(pair[0]["request"].contains("visible request"));
            assert!(!pair[0]["request"].contains("schema-protected request"));
        }
        assert_eq!(events[1]["status"], "ok");
        assert!(events[1]["response"].contains("unchanged success answer"));
        assert_eq!(events[3]["status"], "error");
        assert!(events[3]["response"].contains("unchanged failure answer"));
        let payload_call_ids = events
            .as_chunks::<2>()
            .0
            .iter()
            .map(|pair| pair[0]["call_id"].parse::<u64>().unwrap())
            .collect::<Vec<_>>();
        drop(events);

        let audit_events = std::fs::read_to_string(root.path().join("audit.jsonl")).unwrap();
        let audit_events = audit_events
            .lines()
            .skip(1)
            .map(|line| serde_json::from_str::<Value>(line).unwrap())
            .collect::<Vec<_>>();
        let audit_call_ids = audit_events
            .as_chunks::<2>()
            .0
            .iter()
            .map(|pair| pair[0]["call_id"].as_u64().unwrap())
            .collect::<Vec<_>>();
        assert_eq!(payload_call_ids, audit_call_ids);
    }

    #[test]
    fn filtered_payload_level_falls_back_to_the_ordinary_completion_event() {
        let root = tempfile::tempdir().unwrap();
        let handler = handler_with_tools(
            root.path(),
            vec![Box::new(NewlyRegisteredTool {
                name: "filtered_payload_fixture",
                answer: "ordinary completion remains visible",
                is_error: false,
            })],
            crate::types::ToolLogLevel::Debug,
        );
        let capture = ToolPayloadCapture::default();
        let events = capture.events.clone();
        let ordinary_info_completions = capture.ordinary_info_completions.clone();
        let subscriber = Registry::default().with(capture).with(LevelFilter::INFO);
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();

        let result = tracing::subscriber::with_default(subscriber, || {
            runtime.block_on(async move {
                let (server_transport, client_transport) = tokio::io::duplex(16 * 1024);
                let server_task = tokio::spawn(async move {
                    handler
                        .serve(server_transport)
                        .await
                        .unwrap()
                        .waiting()
                        .await
                        .unwrap();
                });
                let client = ().serve(client_transport).await.unwrap();
                let result = client
                    .call_tool(CallToolRequestParams::new("filtered_payload_fixture"))
                    .await
                    .unwrap();
                client.cancel().await.unwrap();
                server_task.await.unwrap();
                result
            })
        });

        assert_eq!(result.is_error, Some(false));
        assert!(events.lock().unwrap().is_empty());
        assert_eq!(
            ordinary_info_completions.load(std::sync::atomic::Ordering::Relaxed),
            1
        );
    }

    #[test]
    fn advertises_review_resources_and_mcp_apps_extension() {
        let root = tempfile::tempdir().unwrap();
        let handler = CodexHandler {
            private_worker: false,
            pcs: None,
            log_redactor: Arc::new(crate::redaction::SecretRedactor::for_tool_logging(
                &crate::config::default_config(root.path().to_path_buf()),
            )),
            config: Arc::new(crate::config::default_config(root.path().to_path_buf())),
            tools: Arc::new(crate::registry::load_tools()),
            project_bindings: Arc::new(ProjectBindingStore::new(root.path().join("bindings"))),
            conversation_authorizations: Arc::new(ConversationAuthorizationStore::new()),
            conversation_exec_sessions: Arc::new(ConversationExecSessionStore::new()),
            artifact_egress: Arc::new(ArtifactEgressStore::new(
                crate::types::ArtifactEgressConfig::default(),
            )),
            audit: None,
            tool_logging: None,
            next_tool_call_id: Arc::new(AtomicU64::new(1)),
            session: SessionState::new(),
        };

        let info = handler.get_info();
        assert!(info.capabilities.resources.is_some());
        assert!(
            info.capabilities
                .extensions
                .as_ref()
                .is_some_and(|extensions| {
                    extensions.contains_key(review_ui::MCP_APPS_EXTENSION_ID)
                })
        );
    }

    #[tokio::test]
    async fn conversation_auth_gate_is_scoped_to_the_stable_chat_identity() {
        let root = tempfile::tempdir().unwrap();
        let mut config = crate::config::default_config(root.path().to_path_buf());
        config.conversation_auth_token =
            Some("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef".into());
        let tools = crate::registry::load_tools_for_config(&config);
        let authorizations = Arc::new(ConversationAuthorizationStore::new());
        let handler = CodexHandler {
            private_worker: false,
            pcs: None,
            log_redactor: Arc::new(crate::redaction::SecretRedactor::for_tool_logging(&config)),
            config: Arc::new(config),
            tools: Arc::new(tools),
            project_bindings: Arc::new(ProjectBindingStore::new(root.path().join("bindings"))),
            conversation_authorizations: authorizations.clone(),
            conversation_exec_sessions: Arc::new(ConversationExecSessionStore::new()),
            artifact_egress: Arc::new(ArtifactEgressStore::new(
                crate::types::ArtifactEgressConfig::default(),
            )),
            audit: None,
            tool_logging: None,
            next_tool_call_id: Arc::new(AtomicU64::new(1)),
            session: SessionState::new(),
        };
        let first = ConversationIdentity::from_openai_session("first-chat").unwrap();
        let second = ConversationIdentity::from_openai_session("second-chat").unwrap();

        let blocked = handler
            .conversation_auth_error("read", Some(&first))
            .await
            .unwrap();
        assert!(blocked.is_error);
        assert!(
            blocked
                .joined_text()
                .contains("has not completed connector setup")
        );
        assert!(!blocked.joined_text().to_ascii_lowercase().contains("auth"));
        assert!(
            !blocked
                .joined_text()
                .to_ascii_lowercase()
                .contains("checksum")
        );
        assert!(
            handler
                .conversation_auth_error(AUTHORIZATION_TOOL_WIRE_NAME, Some(&first))
                .await
                .is_none()
        );

        authorizations
            .authorize(Some(&first), &handler.session)
            .unwrap();
        assert!(
            handler
                .conversation_auth_error("read", Some(&first))
                .await
                .is_none()
        );
        assert!(
            handler
                .conversation_auth_error("read", Some(&second))
                .await
                .is_some()
        );
    }

    #[test]
    fn read_only_hints_cover_native_tools_without_granting_dispatchers() {
        let dir = tempfile::tempdir().unwrap();
        let mut config = crate::config::default_config(dir.path().to_owned());
        config.pcs.enabled = true;
        let mut tools = crate::registry::load_tools_for_config(&config);
        crate::tools::mcp_hub::install(&mut tools, &config);
        let expected = ["pc", "context", "skills", "read", "image", "mode", "recall", "mcp_get"];
        for legacy in [true, false] {
            let mut found = Vec::new();
            for tool in &tools {
                let descriptor = advertised_tool(tool.as_ref(), &config, legacy);
                let wire = serde_json::to_value(descriptor).unwrap();
                let hints = &wire["annotations"];
                if hints["readOnlyHint"] == true {
                    assert_eq!(hints["destructiveHint"], false);
                    found.push(tool.name());
                }
                if tool.name() == "pc" {
                    assert_eq!(wire["inputSchema"]["properties"], json!({}));
                    if !legacy {
                        assert_eq!(wire["inputSchema"]["additionalProperties"], false);
                    }
                }
                if tool.name() == "mcp" {
                    let switch = tool.nested_tool("pc").unwrap();
                    assert_eq!(switch.annotations().unwrap().read_only_hint, Some(false));
                    assert!(switch.input_schema()["properties"]["name"].is_object());
                }
            }
            found.sort_unstable();
            let mut wanted = expected;
            wanted.sort_unstable();
            assert_eq!(found, wanted);
        }
    }

    #[test]
    fn tool_descriptor_preserves_native_file_metadata_and_annotations() {
        let root = tempfile::tempdir().unwrap();
        let config = crate::config::default_config(root.path().to_path_buf());
        let tool = crate::tools::import_host_file::ImportHostFile::default();

        let advertised = advertised_tool(&tool, &config, false);
        assert_eq!(advertised.title.as_deref(), Some("Import attached file"));
        assert_eq!(
            advertised
                .meta
                .as_ref()
                .and_then(|meta| meta.get("openai/fileParams")),
            Some(&json!(["file"]))
        );
        let annotations = advertised.annotations.unwrap();
        assert_eq!(annotations.read_only_hint, Some(false));
        assert_eq!(annotations.destructive_hint, Some(false));
        assert_eq!(annotations.idempotent_hint, Some(false));
        assert_eq!(annotations.open_world_hint, Some(true));
    }

    #[test]
    fn legacy_mcp_tool_schemas_use_gemini_compatible_subset() {
        fn inspect(value: &Value, tool: &str) {
            match value {
                Value::Object(map) => {
                    for key in [
                        "$schema", "$defs", "$ref", "additionalProperties",
                        "const", "oneOf", "anyOf", "allOf", "patternProperties",
                    ] {
                        assert!(!map.contains_key(key), "{tool}: unexpected {key}");
                    }
                    if let Some(enum_values) = map.get("enum") {
                        assert_eq!(map.get("type"), Some(&json!("string")), "{tool}: untyped enum");
                        assert!(enum_values.as_array().is_some_and(|items| items.iter().all(Value::is_string)));
                    }
                    for (key, val) in map {
                        if ["maximum", "minimum"].contains(&key.as_str()) {
                            assert!(val.as_i64().is_some_and(|n| i32::try_from(n).is_ok()), "{tool}: number bound exceeds Gemini's 32-bit range");
                        }
                        inspect(val, tool);
                    }
                }
                Value::Array(items) => for item in items { inspect(item, tool); },
                _ => {}
            }
        }
        let config = crate::config::default_config(std::env::temp_dir());
        for tool in crate::registry::load_tools_for_config(&config) {
            let advertised = advertised_tool(tool.as_ref(), &config, true);
            assert!(advertised.output_schema.is_none());
            inspect(&Value::Object((*advertised.input_schema).clone()), tool.name());
        }
        let cua = crate::tools::cua::RunCua;
        let schema = advertised_tool(&cua, &config, true);
        assert_eq!(schema.input_schema["properties"]["actions"]["items"]["properties"]["action"]["enum"].as_array().unwrap().len(), 8);
    }

    #[test]
    fn call_result_preserves_upstream_result_metadata() {
        let mut meta = rmcp::model::MetaObject::new();
        meta.0.insert("trace".to_string(), json!("upstream"));
        let converted = to_call_tool_result(ToolResult {
            content: vec![ToolContent::Text("ok".to_string())],
            is_error: false,
            structured_content: Some(json!({ "value": 1 })),
            meta: Some(meta),
            audit: Default::default(),
        });

        assert_eq!(converted.structured_content, Some(json!({ "value": 1 })));
        assert_eq!(
            converted
                .meta
                .as_ref()
                .and_then(|metadata| metadata.0.get("trace")),
            Some(&json!("upstream"))
        );
    }

    #[test]
    fn structured_results_have_readable_text_without_reinterpreting_payload_strings() {
        let root = tempfile::tempdir().unwrap();
        let config = crate::config::default_config(root.path().to_path_buf());
        let value = json!({"session_id":42,"output":"first line\nsecond line\n","payload":"{\"keep\":true}"});
        let mut result = ToolResult::text(value.to_string()).with_structured(value.clone());
        finalize_model_visible_result(None, &mut result, &config);
        assert_eq!(result.structured_content.as_ref(), Some(&value));
        assert_eq!(
            serde_yaml::from_str::<Value>(&result.joined_text()).unwrap(),
            value
        );
        assert!(result.joined_text().contains("output: |"));
        assert!(serde_json::from_str::<Value>(&result.joined_text()).is_err());

        let text = "{\"this_is_file_content\":true}";
        let mut raw = ToolResult::text(text);
        finalize_model_visible_result(None, &mut raw, &config);
        assert_eq!(raw.joined_text(), text);
        assert!(raw.structured_content.is_none());
    }

    #[test]
    fn finalizer_bounds_text_and_generated_structured_mirror() {
        let root = tempfile::tempdir().unwrap();
        let mut config = crate::config::default_config(root.path().to_path_buf());
        config.output.max_tool_output_tokens = Some(20);
        let tool = crate::tools::grep::Grep;
        let mut result = ToolResult::text("\"\\\n".repeat(1_000));

        finalize_model_visible_result(Some(&tool), &mut result, &config);

        assert!(!result.is_error);
        assert_eq!(result.audit.truncated, Some(true));
        let structured = result.structured_content.as_ref().unwrap();
        let text = result.joined_text();
        assert_eq!(
            structured.get("content").and_then(Value::as_str),
            Some(text.as_str())
        );
        let serialized = serde_json::to_string(structured).unwrap();
        assert!(crate::output_budget::approx_token_count(&serialized) <= 20);
    }

    #[test]
    fn finalizer_rejects_oversized_explicit_structured_content() {
        let root = tempfile::tempdir().unwrap();
        let mut config = crate::config::default_config(root.path().to_path_buf());
        config.output.max_tool_output_tokens = Some(20);
        let tool = crate::tools::grep::Grep;
        let mut result = ToolResult::text("fallback").with_structured(json!({
            "payload": "x".repeat(10_000)
        }));

        finalize_model_visible_result(Some(&tool), &mut result, &config);

        assert!(result.is_error);
        assert!(result.structured_content.is_none());
        assert!(
            result
                .joined_text()
                .contains("Retry with narrower arguments")
        );
        assert!(crate::output_budget::approx_token_count(&result.joined_text()) <= 20);
    }

    #[test]
    fn call_result_serializes_exported_files_as_resource_links() {
        let resource = rmcp::model::Resource::new(
            "codex-free://artifact/abcdefghijklmnopqrstuvwxyz0123456789_-ABCDE",
            "report.bin",
        )
        .with_mime_type("application/octet-stream")
        .with_size(42);
        let converted = to_call_tool_result(ToolResult {
            content: vec![ToolContent::ResourceLink(resource)],
            is_error: false,
            structured_content: None,
            meta: None,
            audit: Default::default(),
        });
        let value = serde_json::to_value(converted).unwrap();

        assert_eq!(value["content"][0]["type"], "resource_link");
        assert_eq!(value["content"][0]["name"], "report.bin");
        assert_eq!(value["content"][0]["mimeType"], "application/octet-stream");
        assert_eq!(value["content"][0]["size"], 42);
    }

    #[tokio::test]
    async fn http_shutdown_aborts_after_the_grace_period() {
        let (shutdown_tx, shutdown_rx) = tokio::sync::oneshot::channel::<()>();
        let mut shutdown_tx = Some(shutdown_tx);
        let cancellation = CancellationToken::new();
        let task = tokio::spawn(async move {
            let _ = shutdown_rx.await;
            std::future::pending::<Result<(), std::io::Error>>().await
        });

        stop_http_server(
            &mut shutdown_tx,
            &cancellation,
            task,
            Duration::from_millis(10),
        )
        .await
        .unwrap();

        assert!(shutdown_tx.is_none());
        assert!(cancellation.is_cancelled());
    }

    #[test]
    fn restart_window_evicts_entries_older_than_the_breaker_window() {
        let base = Instant::now();
        let mut window = Vec::new();

        // Restarts spaced 40s apart: by t=80s the first (t=0) has aged out of the
        // 60s window, so the count stays at 2 rather than growing to 3.
        assert_eq!(record_restart(&mut window, base), 1);
        assert_eq!(
            record_restart(&mut window, base + Duration::from_secs(40)),
            2
        );
        assert_eq!(
            record_restart(&mut window, base + Duration::from_secs(80)),
            2
        );
    }

    #[test]
    fn restart_window_trips_the_breaker_after_five_rapid_restarts() {
        let base = Instant::now();
        let mut window = Vec::new();
        let mut last = 0;
        for i in 0..TUNNEL_BREAKER_MAX_RESTARTS {
            last = record_restart(&mut window, base + Duration::from_secs(i as u64));
        }
        // Five restarts inside the 60s window: the attempt count reaches the cap.
        assert_eq!(last, TUNNEL_BREAKER_MAX_RESTARTS);
        assert!(last >= TUNNEL_BREAKER_MAX_RESTARTS);
    }

    #[test]
    fn restart_backoff_is_linear_then_capped() {
        assert_eq!(restart_backoff(1), Duration::from_secs(1));
        assert_eq!(restart_backoff(4), Duration::from_secs(4));
        assert_eq!(restart_backoff(5), TUNNEL_RESTART_BACKOFF_MAX);
        assert_eq!(restart_backoff(100), TUNNEL_RESTART_BACKOFF_MAX);
    }
}

#[cfg(test)]
mod cancellation_tests {
    use super::*;
    use std::sync::atomic::AtomicBool;
    struct Dropped(Arc<AtomicBool>);
    impl Drop for Dropped {
        fn drop(&mut self) {
            self.0.store(true, Ordering::SeqCst);
        }
    }
    #[tokio::test(flavor = "current_thread")]
    async fn readonly_cancellation_drops_the_queued_work() {
        let cancellation = tokio_util::sync::CancellationToken::new();
        let dropped = Arc::new(AtomicBool::new(false));
        let guard = Dropped(dropped.clone());
        let work = async move {
            let _guard = guard;
            std::future::pending::<ToolResult>().await
        };
        cancellation.cancel();
        let result = await_tool_result("read", &cancellation, work).await;
        assert!(result.is_error);
        assert!(dropped.load(Ordering::SeqCst));
    }
    #[tokio::test(flavor = "current_thread")]
    async fn cancellation_preserves_started_mutation_completion() {
        let cancellation = tokio_util::sync::CancellationToken::new();
        let result = await_tool_result("patch", &cancellation, async {
            cancellation.cancel();
            ToolResult::text("saved")
        })
        .await;
        assert!(!result.is_error);
        assert_eq!(result.joined_text(), "saved");
    }

    #[tokio::test(flavor = "current_thread")]
    async fn precancelled_mutation_is_not_polled() {
        let cancellation = tokio_util::sync::CancellationToken::new();
        cancellation.cancel();
        let result = await_tool_result("patch", &cancellation, async {
            panic!("cancelled mutation ran")
        })
        .await;
        assert!(result.is_error);
    }
}
