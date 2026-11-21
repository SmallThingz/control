use crate::{
    files::FileRequest,
    mcp_provider::ProviderRequest,
    process::{DEFAULT_READ_LIMIT, DEFAULT_YIELD_MS, ProcessAction, ProcessInput, ProcessStart},
    state::{Continuations, Hub, ReferenceAccess, random_id},
    submissions::Admission,
};
use rmcp::{
    ErrorData, ServerHandler,
    model::*,
    service::{RequestContext, RoleServer},
};
use serde_json::{Value, json};
use std::sync::{Arc, Mutex};

const MODES: &[&str] = &["termux", "android", "shizuku", "root"];
const UI_ACTIONS: &[&str] = &[
    "show_controls",
    "open_termux",
    "browser_open",
    "browser_back",
    "browser_forward",
    "browser_reload",
    "browser_scroll",
    "browser_links",
    "browser_follow",
    "browser_snapshot",
    "browser_click",
    "browser_fill",
    "browser_enter",
    "cdp_status",
    "cdp_open",
    "cdp_back",
    "cdp_forward",
    "cdp_reload",
    "snapshot",
    "click",
    "scroll_forward",
    "scroll_backward",
    "set_text",
    "press_enter",
    "back",
    "home",
    "recents",
];

type ToolReply = Result<Value, &'static str>;

#[derive(Clone)]
pub(super) struct Phone {
    hub: Arc<Mutex<Hub>>,
    owner: String,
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
        "description":"Optional private submission key: mode's request_scope, request_time, and 64 fresh random lowercase hex characters, joined with dots. Save it before submitting. To recover the reply, repeat the exact tool and arguments with the same key within five minutes."
    });
    properties["receipt_continuation"] = json!({
        "type":"boolean", "default":true, "description":"Return a private receipt proof for job after reconnecting. Set false to omit it."
    });
    properties["cancel_continuation"] = json!({
        "type":"boolean", "description":"Return a separate private proof to cancel before the phone claims the request"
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
    pub(super) fn new(hub: Arc<Mutex<Hub>>) -> Self {
        Self {
            hub,
            owner: random_id(),
        }
    }

    fn mode(hub: &Hub) -> Value {
        let mut status = json!({"connected":hub.connected(), "allowed_modes":hub.targets()});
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

    fn submit(&self, hub: &mut Hub, name: &str, mut args: JsonObject) -> ToolReply {
        let ticket = match string(&mut args, "request_key", "Invalid request key")? {
            Some(key) => match hub.submissions()?.check(&key, name, &args)? {
                Admission::Replay(reply) => return Ok(reply),
                Admission::New(ticket) => Some(ticket),
            },
            None => None,
        };
        let reply = self.dispatch_submission(hub, name, args)?;
        if let Some(ticket) = ticket {
            hub.submissions()?.remember(ticket, &reply);
        }
        Ok(reply)
    }

    fn dispatch_submission(&self, hub: &mut Hub, name: &str, mut args: JsonObject) -> ToolReply {
        if name == "interact" {
            return self.interact(hub, args);
        }
        let mut continuations = continuations(&mut args)?;
        if name == "mcp" {
            let request: ProviderRequest = serde_json::from_value(Value::Object(args))
                .map_err(|_| "Invalid Android MCP parameters")?;
            return hub.submit_provider(&self.owner, request, continuations);
        }
        if name == "ui" {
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
                .filter(|action| UI_ACTIONS.contains(action))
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

        let context = string(&mut args, "ctx", "Invalid directory context")?;
        let mode = string(&mut args, "mode", "Invalid execution mode")?;
        let (mode, cwd, uid) = match (context.as_deref(), mode) {
            (Some(_), Some(_)) => return Err("Use either ctx or mode"),
            (Some(ctx), None) => {
                let directory = hub.directory(ctx)?;
                (
                    directory.target.clone(),
                    Some(directory.path.clone()),
                    Some(directory.uid),
                )
            }
            (None, Some(mode)) => (mode, None, None),
            (None, None) => return Err("Supply mode or ctx"),
        };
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
            "read" | "write" | "patch" => {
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
}

impl ServerHandler for Phone {
    fn get_info(&self) -> ServerConfig {
        InitializeResult::new(ServerCapabilities::builder().enable_tools().build())
            .with_server_info(Implementation::new("rc", env!("CARGO_PKG_VERSION")).with_title("rc"))
            .with_instructions("Use mode to check the connection and enabled backends. For queued submissions, save id and receipt_proof and use job for the result, including across reconnects. Check file_result.status, process_result.type, or mcp_result.status for operation errors even when the job completed. Use the ctx from cd after its file_result.status is ok. Save the exec run key for interact. Set request_key before submission to recover a lost reply with the same arguments. Keep request keys, ctx, run keys and proofs private. Shizuku uses its locally approved broker UID. Root requires a separate app-authorized su grant.")
    }

    async fn list_tools(
        &self,
        _: Option<PaginatedRequestParams>,
        _: RequestContext<RoleServer>,
    ) -> Result<ListToolsResult, ErrorData> {
        let mode = json!({"type":"string", "enum":MODES, "description":"Explicit phone backend from allowed_modes, or process_modes for exec. Omit when using ctx. For exec with mode, also supply cwd."});
        let ctx = proof_schema(
            "Private context from the cd submission. Use after job reports file_result.status ok. Omit mode and cwd with ctx.",
        );
        let path = json!({"type":"string", "description":"Absolute path with mode, or relative or absolute path with ctx"});
        Ok(ListToolsResult::with_all_items(vec![
            Tool::new(
                "mode",
                "Inspect the phone connection, allowed backends, process support, and App control availability.",
                object(json!({}), &[]),
            )
            .with_annotations(ToolAnnotations::new().read_only(true).idempotent(true)),
            Tool::new(
                "cd",
                "Queue a physical working-directory check and return a job ID and private ctx.",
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
                "exec",
                "Queue a phone process and return its job ID and private run key. Use job for initial output and interact to continue. Check exit_code or signal when running is false.",
                queued(
                    json!({
                        "mode":mode,
                        "ctx":ctx,
                        "executable":{"type":"string", "description":"Absolute executable path"},
                        "argv":{"type":"array", "items":{"type":"string"}, "maxItems":64},
                        "cwd":{"type":"string", "description":"Absolute working directory when using mode"},
                        "agent":{"type":"string", "minLength":1, "maxLength":64,
                            "pattern":r"^[A-Za-z0-9._/@-](?:[A-Za-z0-9 ._/@-]{0,62}[A-Za-z0-9._/@-])?$",
                            "description":"Optional caller-reported agent label for display. It does not authenticate the caller."},
                        "yield_ms":{"type":"integer", "minimum":0, "maximum":5000, "default":1000, "description":"Maximum initial observation time. First output or observed exit can end the wait early."},
                        "limit":{"type":"integer", "minimum":4, "maximum":16384, "default":8192, "description":"Initial output page size in child bytes"}
                    }),
                    &["executable", "argv"],
                ),
            ),
            Tool::new(
                "interact",
                "Read output, write stdin, send EOF, or stop the owned phone process. Use job for queued results. An ack accepts input. Check delivered_seq and input_error for delivery. After exit, read until output_closed is true and a page adds no bytes.",
                queued(
                    json!({
                        "run":proof_schema("Private run key from exec"),
                        "op":{"type":"string", "enum":["read","write","eof","stop"]},
                        "cursor":{"type":"integer", "minimum":0, "description":"Output byte cursor for read. Use 0 or the previous next_cursor."},
                        "limit":{"type":"integer", "minimum":4, "maximum":16384, "default":8192, "description":"Maximum child bytes for read"},
                        "seq":{"type":"integer", "minimum":0, "description":"For write or eof, start at 0 and increment after acceptance. To recover an uncertain reply, repeat the latest sequence with the identical operation and payload."},
                        "text":{"type":"string", "description":"Nonempty UTF-8 text for write, at most 16,384 bytes"}
                    }),
                    &["run", "op"],
                ),
            ),
            Tool::new(
                "read",
                "Queue a page read of a UTF-8 file up to 8 MiB. Use job for file_result with text, the full-file SHA-256 and next_offset when more bytes remain.",
                queued(
                    json!({
                        "mode":mode,
                        "ctx":ctx,
                        "path":path,
                        "offset":{"type":"integer", "minimum":0, "default":0, "description":"Byte offset at a UTF-8 character boundary. Use next_offset to continue."},
                        "limit":{"type":"integer", "minimum":4, "maximum":16384, "default":8192, "description":"Maximum bytes in the page"}
                    }),
                    &["path"],
                ),
            )
            .with_annotations(ToolAnnotations::new().read_only(true)),
            Tool::new(
                "write",
                "Create or replace a UTF-8 file with a hash guard. Use job and check file_result.status.",
                queued(
                    json!({
                        "mode":mode,
                        "ctx":ctx,
                        "path":path,
                        "text":{"type":"string", "description":"Complete UTF-8 file content, at most 32,768 bytes"},
                        "expected_sha256":{"type":"string", "pattern":"^([0-9a-f]{64}|missing)$", "description":"Current full-file SHA-256, or missing to create a file only if absent"}
                    }),
                    &["path", "text", "expected_sha256"],
                ),
            ),
            Tool::new(
                "patch",
                "Replace one exact match in a UTF-8 file up to 8 MiB with a hash guard. Use job and check file_result.status.",
                queued(
                    json!({
                        "mode":mode,
                        "ctx":ctx,
                        "path":path,
                        "old_text":{"type":"string", "minLength":1, "description":"Nonempty exact text occurring once. The old and new text can total up to 32,768 UTF-8 bytes."},
                        "new_text":{"type":"string", "description":"Replacement text"},
                        "expected_sha256":{"type":"string", "pattern":"^[0-9a-f]{64}$", "description":"Current full-file SHA-256"}
                    }),
                    &["path", "old_text", "new_text", "expected_sha256"],
                ),
            ),
            Tool::new(
                "ui",
                "Queue an approved Android browser or focused app action, or open Termux. Use job for the result.",
                queued(
                    json!({
                        "action":{"type":"string", "enum":UI_ACTIONS, "description":"For browser_enter, a completed receipt confirms the form-submission attempt was dispatched. Validation and page handlers determine whether submission proceeds."},
                        "url":{"type":"string", "maxLength":2048, "description":"HTTPS URL for browser_open or cdp_open"},
                        "direction":{"type":"string", "enum":["up","down"]},
                        "ref":{"type":"string", "description":"Opaque control or link reference from the latest applicable snapshot"},
                        "text":{"type":"string", "maxLength":4096, "description":"Replacement ordinary text for set_text or browser_fill. Page handlers may react to browser edits, including submitting a form."},
                        "ref_continuation":{"type":"boolean", "description":"Request a private proof to use this browser_links, browser_snapshot or snapshot reference set after reconnecting"},
                        "snapshot_id":{"type":"string", "description":"Original snapshot job ID when using a ref_proof"},
                        "ref_proof":proof_schema("Private reference proof issued when the snapshot was submitted")
                    }),
                    &["action"],
                ),
            ),
            Tool::new(
                "mcp",
                "Queue Android MCP provider discovery, tool listing, or a call. This requires the Android target and local provider access. Use job for mcp_result.",
                queued(
                    json!({
                        "op":{"type":"string", "enum":["providers","tools","call"]},
                        "provider":{"type":"string", "maxLength":512, "description":"Provider ID returned by providers. Required for tools and call."},
                        "route_ref":{"type":"string", "pattern":"^[0-9a-f]{32}$", "description":"Opaque route reference returned with the same provider ID. Required for tools and call."},
                        "tool":{"type":"string", "pattern":"^[A-Za-z0-9_.-]{1,128}$", "description":"Tool name from tools. Required for call."},
                        "arguments":{"type":"object", "description":"Tool arguments for call. An omitted object defaults to empty."},
                        "cursor":{"type":"string", "minLength":1, "maxLength":4096, "description":"Optional nextCursor from tools for the same provider."}
                    }),
                    &["op"],
                ),
            ),
            Tool::new(
                "job",
                "Get a request's current outcome and any available result, or cancel it before the phone claims it.",
                object(
                    json!({
                        "id":{"type":"string"},
                        "op":{"type":"string", "enum":["get","cancel"], "default":"get"},
                        "receipt_proof":proof_schema("Private proof for get"),
                        "cancel_proof":proof_schema("Private proof for cancel")
                    }),
                    &["id"],
                ),
            ),
        ]))
    }

    async fn call_tool(
        &self,
        req: CallToolRequestParams,
        _: RequestContext<RoleServer>,
    ) -> Result<CallToolResponse, ErrorData> {
        let args = req.arguments.unwrap_or_default();
        let mut hub = self.hub.lock().unwrap();
        hub.sweep();
        let result = match req.name.as_ref() {
            "mode" if args.is_empty() => Ok(Self::mode(&hub)),
            "mode" => Err("Mode takes no arguments"),
            name @ ("cd" | "exec" | "interact" | "read" | "write" | "patch" | "ui" | "mcp") => {
                self.submit(&mut hub, name, args)
            }
            "job" => self.job(&mut hub, args),
            _ => Err("Unknown tool"),
        };
        Ok(match result {
            Ok(value) => CallToolResult::success(vec![ContentBlock::text(value.to_string())]),
            Err(error) => CallToolResult::error(vec![ContentBlock::text(error)]),
        }
        .into())
    }
}
