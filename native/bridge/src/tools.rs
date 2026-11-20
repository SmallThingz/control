use crate::{
    selection::Selection,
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
    "cdp_status",
    "cdp_open",
    "cdp_back",
    "cdp_forward",
    "cdp_reload",
    "snapshot",
    "click",
    "scroll_forward",
    "scroll_backward",
];

type ToolReply = Result<Value, &'static str>;

#[derive(Clone)]
pub(super) struct Phone {
    hub: Arc<Mutex<Hub>>,
    owner: String,
    selection: Arc<Mutex<Selection>>,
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
        let mut selection = Selection::default();
        {
            let mut hub = hub.lock().unwrap();
            hub.sweep();
            selection.observe(&hub);
        }
        Self {
            hub,
            owner: random_id(),
            selection: Arc::new(Mutex::new(selection)),
        }
    }

    fn mode(hub: &Hub, selection: &mut Selection, args: &JsonObject) -> ToolReply {
        if !args.is_empty() {
            let selected = args
                .get("mode")
                .and_then(Value::as_str)
                .filter(|mode| args.len() == 1 && hub.permits(mode))
                .ok_or("Execution mode is not enabled for this phone session")?;
            selection.choose(selected);
        }
        let mut status = json!({"connected":hub.connected(), "mode":selection.display(), "allowed_modes":hub.targets()});
        if hub.app_control() {
            status["app_control"] = json!(true);
        }
        Ok(status)
    }

    fn submit(&self, hub: &mut Hub, name: &str, mut args: JsonObject) -> ToolReply {
        let mut continuations = continuations(&mut args)?;
        let (mode, action) = if name == "ui" {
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
            (mode.to_owned(), Value::Object(args))
        } else {
            let mode = string(&mut args, "mode", "Invalid execution mode")?
                .ok_or("An explicit execution mode is required")?;
            let action = if name == "exec" {
                json!({"action":"shell_exec", "command":args})
            } else {
                json!({"action":"file_op", "file":args})
            };
            (mode, action)
        };
        let action =
            serde_json::from_value::<Action>(action).map_err(|_| "Invalid action parameters")?;
        hub.submit(&self.owner, &mode, action, continuations)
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
            .with_instructions("Use mode without arguments to check the connection and locally enabled modes. Supply mode on each exec or fs call. Use job to check the outcome of a queued request. For clients that reconnect, request private proofs at submission and retain them with the request ID. Shizuku uses its locally approved broker UID. Root requires a separate app-authorized su grant.")
    }

    async fn list_tools(
        &self,
        _: Option<PaginatedRequestParams>,
        _: RequestContext<RoleServer>,
    ) -> Result<ListToolsResult, ErrorData> {
        let mode = json!({"type":"string", "enum":MODES});
        Ok(ListToolsResult::with_all_items(vec![
            Tool::new(
                "mode",
                "Check the phone connection and choose an allowed mode for this MCP session.",
                object(json!({"mode":mode}), &[]),
            ),
            Tool::new(
                "exec",
                "Run one command in the specified phone mode.",
                queued(
                    json!({
                        "mode":mode,
                        "executable":{"type":"string", "description":"Absolute executable path"},
                        "argv":{"type":"array", "items":{"type":"string"}, "maxItems":64},
                        "cwd":{"type":"string", "description":"Absolute working directory"}
                    }),
                    &["mode", "executable", "argv", "cwd"],
                ),
            ),
            Tool::new(
                "fs",
                "List a directory, read UTF-8 text, write a file, or patch one exact match in the specified phone mode.",
                queued(
                    json!({
                        "mode":mode,
                        "op":{"type":"string", "enum":["list","read","write","patch"]},
                        "path":{"type":"string", "description":"Absolute path"},
                        "offset":{"type":"integer", "minimum":0, "description":"Byte offset for read or entry index for list"},
                    "limit":{"type":"integer", "minimum":1, "maximum":16384, "description":"Read 4 to 16384 bytes (default 8192) or list 1 to 64 entries (default 16)"},
                        "text":{"type":"string", "description":"Complete UTF-8 text for write"},
                        "old_text":{"type":"string", "description":"Exact text occurring once for patch"},
                        "new_text":{"type":"string", "description":"Replacement text for patch"},
                        "expected_sha256":{"type":"string", "pattern":"^([0-9a-f]{64}|missing)$", "description":"Required full-file SHA-256 for write or patch. Use missing only to create a new file."}
                    }),
                    &["mode", "op", "path"],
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
                        "ref_continuation":{"type":"boolean", "description":"Request a private proof to use this browser_links or snapshot reference set after reconnecting"},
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
        let mut selection = self.selection.lock().unwrap();
        selection.observe(&hub);
        let result = match req.name.as_ref() {
            "mode" => Self::mode(&hub, &mut selection, &args),
            name @ ("exec" | "fs" | "ui") => self.submit(&mut hub, name, args),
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
