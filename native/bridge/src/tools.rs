use crate::{
    files::FileRequest,
    process::{DEFAULT_READ_LIMIT, DEFAULT_YIELD_MS, ProcessAction, ProcessInput, ProcessStart},
    state::{Action, Continuations, Hub, ReferenceAccess, random_id},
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
    properties["receipt_continuation"] = json!({
        "type":"boolean", "description":"Return a private receipt proof for job after reconnecting"
    });
    properties["cancel_continuation"] = json!({
        "type":"boolean", "description":"Return a separate private proof to cancel before the phone claims the request"
    });
    object(properties, required)
}

fn flag(args: &mut JsonObject, name: &str, invalid: &'static str) -> Result<bool, &'static str> {
    match args.remove(name) {
        Some(Value::Bool(value)) => Ok(value),
        None => Ok(false),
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
            "Invalid receipt continuation option",
        )?,
        cancel: flag(
            args,
            "cancel_continuation",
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
        status
    }

    fn submit(&self, hub: &mut Hub, name: &str, mut args: JsonObject) -> ToolReply {
        let mut continuations = continuations(&mut args)?;
        if name == "ui" {
            continuations.issue_reference = flag(
                &mut args,
                "ref_continuation",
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
        let action = match name {
            "cd" => {
                let path =
                    string(&mut args, "path", "Invalid directory path")?.ok_or("Missing path")?;
                if !args.is_empty() || (cwd.is_none() && !path.starts_with('/')) {
                    return Err("Use an absolute path with mode, or a path with ctx");
                }
                return hub.submit_cd(
                    &self.owner,
                    &mode,
                    FileRequest::Cd {
                        path,
                        cwd: cwd.unwrap_or_else(|| "/".into()),
                    },
                    continuations,
                    uid,
                );
            }
            "exec" => {
                if let Some(cwd) = cwd {
                    if args.insert("cwd".into(), json!(cwd)).is_some() {
                        return Err("Use either ctx or cwd");
                    }
                }
                let yield_ms = number(&mut args, "yield_ms", DEFAULT_YIELD_MS)?;
                let limit = number(&mut args, "limit", DEFAULT_READ_LIMIT)?;
                let command = serde_json::from_value(Value::Object(args))
                    .map_err(|_| "Invalid command parameters")?;
                return hub.submit_process(
                    &self.owner,
                    &mode,
                    ProcessAction::Start(ProcessStart {
                        command,
                        yield_ms,
                        limit,
                    }),
                    continuations,
                    uid,
                );
            }
            "fs" => {
                if args.get("op").and_then(Value::as_str) == Some("cd") {
                    return Err("Use cd to select a working directory");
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
                json!({"action":"file_op", "file":args})
            }
            _ => return Err("Unknown tool"),
        };
        let action: Action =
            serde_json::from_value(action).map_err(|_| "Invalid action parameters")?;
        hub.submit_with_uid(&self.owner, &mode, action, continuations, uid)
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
            .with_instructions("Use mode to check the connection and locally enabled modes. Use cd to create a private working-directory context for exec and fs. Check the cd result with job before using ctx. Exec starts a phone process and later returns initial output through job. Use its run key with interact for further output, input, EOF or stop. Keep ctx and run keys private. For clients that reconnect, request private receipt proofs at submission and retain them with the request ID. Shizuku uses its locally approved broker UID. Root requires a separate app-authorized su grant.")
    }

    async fn list_tools(
        &self,
        _: Option<PaginatedRequestParams>,
        _: RequestContext<RoleServer>,
    ) -> Result<ListToolsResult, ErrorData> {
        let mode = json!({"type":"string", "enum":MODES});
        let ctx = proof_schema("Private working-directory context from a completed cd");
        Ok(ListToolsResult::with_all_items(vec![
            Tool::new(
                "mode",
                "Check the phone connection and allowed execution modes.",
                object(json!({}), &[]),
            )
            .with_annotations(ToolAnnotations::new().read_only(true).idempotent(true)),
            Tool::new(
                "cd",
                "Verify a working directory on the phone and create a private ctx for subsequent commands and file operations.",
                queued(
                    json!({
                        "mode":mode,
                        "ctx":ctx,
                        "path":{"type":"string", "description":"Absolute path with mode, or relative or absolute path with ctx"}
                    }),
                    &["path"],
                ),
            ),
            Tool::new(
                "exec",
                "Start a phone process and return initial output after a short yield. Keep its private run key to continue with interact.",
                queued(
                    json!({
                        "mode":mode,
                        "ctx":ctx,
                        "executable":{"type":"string", "description":"Absolute executable path"},
                        "argv":{"type":"array", "items":{"type":"string"}, "maxItems":64},
                        "cwd":{"type":"string", "description":"Absolute working directory when using mode"},
                        "yield_ms":{"type":"integer", "minimum":0, "maximum":5000, "default":1000, "description":"Initial observation time, independent of process lifetime"},
                        "limit":{"type":"integer", "minimum":4, "maximum":16384, "default":8192, "description":"Initial output page size in child bytes"}
                    }),
                    &["executable", "argv"],
                ),
            ),
            Tool::new(
                "interact",
                "Read output, write stdin, close stdin with EOF, or stop the owned phone process.",
                queued(
                    json!({
                        "run":proof_schema("Private run key from exec"),
                        "op":{"type":"string", "enum":["read","write","eof","stop"]},
                        "cursor":{"type":"integer", "minimum":0, "description":"Output byte cursor for read. Use 0 or the previous next_cursor."},
                        "limit":{"type":"integer", "minimum":4, "maximum":16384, "default":8192, "description":"Maximum child bytes for read"},
                        "seq":{"type":"integer", "minimum":0, "description":"Input sequence for write or eof, starting at 0. Reuse the sequence when reconciling an uncertain request."},
                        "text":{"type":"string", "description":"UTF-8 text for write, at most 16384 bytes"}
                    }),
                    &["run", "op"],
                ),
            ),
            Tool::new(
                "fs",
                "List a directory, read UTF-8 text, write a file, or patch one exact match in the specified phone mode.",
                queued(
                    json!({
                        "mode":mode,
                        "ctx":ctx,
                        "op":{"type":"string", "enum":["list","read","write","patch"]},
                        "path":{"type":"string", "description":"Absolute path with mode, or relative or absolute path with ctx"},
                        "offset":{"type":"integer", "minimum":0, "description":"Byte offset for read or entry index for list"},
                    "limit":{"type":"integer", "minimum":1, "maximum":16384, "description":"Read 4 to 16384 bytes (default 8192) or list 1 to 64 entries (default 16)"},
                        "text":{"type":"string", "description":"Complete UTF-8 text for write"},
                        "old_text":{"type":"string", "description":"Exact text occurring once for patch"},
                        "new_text":{"type":"string", "description":"Replacement text for patch"},
                        "expected_sha256":{"type":"string", "pattern":"^([0-9a-f]{64}|missing)$", "description":"Required full-file SHA-256 for write or patch. Use missing only to create a new file."}
                    }),
                    &["op", "path"],
                ),
            ),
            Tool::new(
                "ui",
                "Operate the approved Android browser or focused app controls, or open Termux.",
                queued(
                    json!({
                        "action":{"type":"string", "enum":UI_ACTIONS},
                        "url":{"type":"string", "maxLength":2048, "description":"HTTPS URL for browser_open or cdp_open"},
                        "direction":{"type":"string", "enum":["up","down"]},
                        "ref":{"type":"string", "description":"Opaque control or link reference from the latest applicable snapshot"},
                        "text":{"type":"string", "maxLength":4096, "description":"Replacement ordinary text for set_text or browser_fill; never submits"},
                        "ref_continuation":{"type":"boolean", "description":"Request a private proof to use this browser_links, browser_snapshot or snapshot reference set after reconnecting"},
                        "snapshot_id":{"type":"string", "description":"Original snapshot job ID when using a ref_proof"},
                        "ref_proof":proof_schema("Private reference proof issued when the snapshot was submitted")
                    }),
                    &["action"],
                ),
            ),
            Tool::new(
                "job",
                "Read a request receipt or withdraw the request before the phone claims it.",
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
            name @ ("cd" | "exec" | "fs" | "ui") => self.submit(&mut hub, name, args),
            "interact" => self.interact(&mut hub, args),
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
