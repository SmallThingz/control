use super::{
    JsonObject, MODES, Tool, ToolAnnotations, ToolReply, Value, flag, json, object, proof_schema,
    queued, string,
};

struct Source {
    name: &'static str,
    description: &'static str,
    entries: &'static [(&'static str, &'static str)],
    schema: fn(&str) -> JsonObject,
}

const SOURCES: [Source; 4] = [
    Source {
        name: "files",
        description: "Upload attachments, download phone files, and view phone images.",
        entries: &[
            (
                "upload",
                "Queue a file upload. Supply the native attachment in the top-level mcp file field and use job for its SHA-256 receipt.",
            ),
            (
                "download",
                "Queue a file snapshot. Use job for the downloadable resource.",
            ),
            ("image", "Queue an image. Use job for the image attachment."),
        ],
        schema: file_schema,
    },
    Source {
        name: "ui",
        description: "Control the phone, browser, and Termux.",
        entries: &[
            (
                "windows",
                "List app windows. Retain initial ref_proof via ref_continuation.",
            ),
            ("show_controls", "Show the phone's Control screen."),
            ("open_termux", "Open Termux."),
            ("browser_open", "Open an HTTPS URL in the Control browser."),
            ("browser_back", "Go back in Control browser history."),
            ("browser_forward", "Go forward in Control browser history."),
            ("browser_reload", "Reload the Control browser page."),
            ("browser_scroll", "Scroll the Control browser page."),
            ("browser_links", "Get visible Control browser links."),
            (
                "browser_follow",
                "Follow a link from the current browser links snapshot.",
            ),
            (
                "browser_snapshot",
                "Get visible Control browser form controls.",
            ),
            ("browser_click", "Click a visible Control browser control."),
            (
                "browser_fill",
                "Fill a visible Control browser field. Page handlers may submit it.",
            ),
            (
                "browser_enter",
                "Dispatch Enter in a visible Control browser field. The page controls submission.",
            ),
            ("cdp_status", "Check the selected CDP browser connection."),
            (
                "cdp_open",
                "Open an HTTPS URL in the selected CDP browser. Installed browsers open a new tab.",
            ),
            ("cdp_back", "Go back in the selected CDP browser history."),
            (
                "cdp_forward",
                "Go forward in the selected CDP browser history.",
            ),
            ("cdp_reload", "Reload the selected CDP browser page."),
            (
                "cdp_snapshot",
                "Inspect visible controls in the selected installed browser tab.",
            ),
            (
                "cdp_click",
                "Click a visible control in the selected installed browser tab.",
            ),
            (
                "cdp_fill",
                "Fill an ordinary visible field in the selected installed browser tab.",
            ),
            (
                "cdp_enter",
                "Submit an eligible form in the selected installed browser tab.",
            ),
            ("cdp_scroll", "Scroll the selected installed browser tab."),
            (
                "cdp_tabs",
                "List HTTPS tabs in the selected installed CDP browser.",
            ),
            (
                "cdp_select",
                "Select a tab by ID from cdp_tabs. Subsequent history and reload actions use it.",
            ),
            ("snapshot", "Inspect active or selected app window."),
            ("click", "Click a referenced app control."),
            (
                "scroll_forward",
                "Scroll a referenced Android app control forward.",
            ),
            (
                "scroll_backward",
                "Scroll a referenced Android app control backward.",
            ),
            ("set_text", "Replace text in a referenced Android app field."),
            ("press_enter", "Press Enter in a referenced Android app field that already has input focus."),
            (
                "back",
                "Use the system Back action from a current snapshot.",
            ),
            (
                "home",
                "Use the system Home action from a current snapshot.",
            ),
            (
                "recents",
                "Use the system Recents action from a current snapshot.",
            ),
        ],
        schema: ui_schema,
    },
    Source {
        name: "requests",
        description: "Send user messages or approval requests (8 KiB max) and read responses.",
        entries: &[
            (
                "show",
                "Queue a user message or approval request. Use job for its request ID; user opt-in required.",
            ),
            ("status", "Read a request's current user response."),
            (
                "cancel",
                "Cancel a pending request. Never changes a completed response.",
            ),
        ],
        schema: request_schema,
    },
    Source {
        name: "apps",
        description: "Discover and enable Android integrations and call their authorized tools.",
        entries: &[
            (
                "providers",
                "List the Android integrations currently available to call.",
            ),
            (
                "discover",
                "Discover Android integrations available to enable.",
            ),
            (
                "request_enable",
                "Request approval to enable an Android integration.",
            ),
            (
                "respond_enable",
                "Press a button on the currently visible integration approval prompt.",
            ),
            ("tools", "List an enabled Android integration's tools."),
            ("call", "Call an authorized Android integration tool."),
        ],
        schema: app_schema,
    },
];

fn file_schema(name: &str) -> JsonObject {
    let mut fields = json!({
        "mode":{"type":"string","enum":MODES,"description":"Backend from allowed_modes. Omit with ctx."},
        "ctx":proof_schema("Private context from successful cd. Omit mode."),
        "path":{"type":"string","description":"Absolute with mode. Relative or absolute with ctx."}
    });
    if name == "upload" {
        fields["expected_sha256"] = json!({"type":"string","default":"missing","pattern":"^([0-9a-f]{64}|missing)$",
            "description":"Current SHA-256 to replace a file. Defaults to missing for a new file."});
    }
    let mut schema = queued(fields, &["path"]);
    schema.insert(
        "oneOf".into(),
        json!([{"required":["ctx"]}, {"required":["mode"]}]),
    );
    schema
}

fn ui_schema(name: &str) -> JsonObject {
    let mut fields = json!({});
    let required: &[&str] = match name {
        "browser_open" | "cdp_open" => {
            fields["url"] = json!({"type":"string","maxLength":2048,"description":"HTTPS URL."});
            &["url"]
        }
        "cdp_select" => {
            fields["target_id"] = json!({"type":"string","pattern":"^[A-Za-z0-9_-]{1,128}$"});
            &["target_id"]
        }
        "browser_scroll" | "cdp_scroll" => {
            fields["direction"] = json!({"type":"string","enum":["up","down"]});
            &["direction"]
        }
        "snapshot" => {
            fields["window_ref"] = json!({"type":"string","format":"uuid","description":"From windows; forward its initial id/ref_proof. Omit for active window."});
            fields["snapshot_id"] =
                json!({"type":"string","description":"Initial windows job id."});
            fields["ref_proof"] = proof_schema("Initial windows proof; absent from job receipts.");
            fields["ref_continuation"] =
                json!({"type":"boolean","description":"Return ref_proof now for later calls."});
            &[]
        }
        "browser_links" | "browser_snapshot" | "cdp_snapshot" | "windows" => {
            fields["ref_continuation"] =
                json!({"type":"boolean","description":"Return ref_proof now for later calls."});
            &[]
        }
        "browser_follow" | "browser_click" | "browser_fill" | "browser_enter" | "click"
        | "cdp_click" | "cdp_fill" | "cdp_enter" | "scroll_forward" | "scroll_backward"
        | "set_text" | "press_enter" | "back" | "home" | "recents" => {
            fields["ref"] = json!({"type":"string","description":"Reference from the latest applicable snapshot."});
            fields["snapshot_id"] =
                json!({"type":"string","description":"Snapshot job ID required with ref_proof."});
            fields["ref_proof"] = proof_schema("Private reference proof from the snapshot.");
            if matches!(name, "browser_fill" | "cdp_fill" | "set_text") {
                fields["text"] =
                    json!({"type":"string","maxLength":4096,"description":"Replacement text."});
                &["ref", "text"]
            } else {
                &["ref"]
            }
        }
        _ => &[],
    };
    let uses_snapshot_reference = required.contains(&"ref") || name == "snapshot";
    let mut schema = queued(fields, required);
    if uses_snapshot_reference {
        schema.insert(
            "dependentRequired".into(),
            if name == "snapshot" { json!({"snapshot_id":["ref_proof","window_ref"], "ref_proof":["snapshot_id","window_ref"]}) } else { json!({"snapshot_id":["ref_proof"], "ref_proof":["snapshot_id"]}) },
        );
    }
    schema
}

fn request_schema(name: &str) -> JsonObject {
    if name == "show" {
        queued(
            json!({
                "title":{"type":"string","minLength":1,"maxLength":120},
                "message":{"type":"string","minLength":1,"maxLength":4000},
                "kind":{"type":"string","enum":["message","approval"]},
                "delivery":{"type":"string","enum":["notification","overlay"],"default":"notification","description":"Overlay needs user opt-in and Android permission; notification fallback is reported."},
                "timeout_seconds":{"type":"integer","minimum":30,"maximum":3600,"default":300}
            }),
            &["title", "message", "kind"],
        )
    } else {
        queued(
            json!({"request_id":{"type":"string","pattern":"^[0-9a-f]{32}$","description":"Request ID returned by show."}}),
            &["request_id"],
        )
    }
}

fn app_schema(name: &str) -> JsonObject {
    let provider = json!({"type":"string","maxLength":512,"description":"Provider ID from discover or providers, as applicable."});
    let route = json!({"type":"string","pattern":"^[0-9a-f]{32}$","description":"Provider's current route_ref."});
    match name {
        "request_enable" => queued(json!({"provider":provider}), &["provider"]),
        "respond_enable" => object(
            json!({
                "id":{"type":"string","pattern":"^[0-9a-f]{32}$","description":"Active integration approval job ID."},
                "decision":{"type":"string","enum":["accept","reject"]},
                "request_key":{"type":"string","description":"Private same-request recovery key."}
            }),
            &["id", "decision"],
        ),
        "tools" => queued(
            json!({"provider":provider, "route_ref":route,
                "cursor":{"type":"string","minLength":1,"maxLength":4096,"description":"Same provider's nextCursor."}
            }),
            &["provider", "route_ref"],
        ),
        "call" => queued(
            json!({"provider":provider, "route_ref":route,
                "tool":{"type":"string","pattern":"^[A-Za-z0-9_.-]{1,128}$","description":"Tool from this provider's current catalog."},
                "arguments":{"type":"object","description":"Tool arguments. Defaults to empty."}
            }),
            &["provider", "route_ref", "tool"],
        ),
        _ => queued(json!({}), &[]),
    }
}

pub(super) fn discover_tool() -> Tool {
    Tool::new("mcp_get", "List MCP sources or discover their tools. Use name for a source or source/tool. Use show_tools for schemas.",
        object(json!({
            "name":{"type":"string","description":"Source or source/tool. Omit to list sources."},
            "show_tools":{"type":"boolean","default":false,"description":"Include input schemas."}
        }), &[]))
        .with_annotations(ToolAnnotations::new().read_only(true).idempotent(true))
}

pub(super) fn call_tool() -> Tool {
    Tool::new("mcp", "Call a tool from mcp_get. Put a native attachment in top-level file for files/upload.",
        object(json!({
            "source":{"type":"string","description":"MCP source from mcp_get."},
            "tool":{"type":"string","description":"Tool name from mcp_get."},
            "arguments":{"type":"object","description":"Tool arguments. Defaults to empty."},
            "file":{"type":"object","description":"Native attachment for files/upload only.","properties":{
                "download_url":{"type":"string"},"file_id":{"type":"string"},
                "mime_type":{"type":"string"},"file_name":{"type":"string"}
            },"required":["download_url","file_id"],"additionalProperties":false}
        }), &["source","tool"]))
        .with_meta(serde_json::from_value(json!({"openai/fileParams":["file"]})).expect("file attachment metadata"))
}

fn source(name: &str) -> Result<&'static Source, &'static str> {
    SOURCES
        .iter()
        .find(|source| source.name == name)
        .ok_or("Unknown MCP source")
}

fn entry(source: &Source, (name, description): (&str, &str), include_schema: bool) -> Value {
    if include_schema {
        json!({"name":name, "description":description, "inputSchema":(source.schema)(name)})
    } else {
        json!({"name":name, "description":description})
    }
}

fn source_info(source: &Source, include_tools: bool, include_schema: bool) -> Value {
    let mut value = json!({"name":source.name, "description":source.description});
    if include_tools {
        value["tools"] = json!(
            source
                .entries
                .iter()
                .map(|item| entry(source, *item, include_schema))
                .collect::<Vec<_>>()
        );
    }
    value
}

pub(super) fn discover(mut args: JsonObject) -> ToolReply {
    let name = string(&mut args, "name", "Invalid MCP source or tool")?;
    let schemas = flag(&mut args, "show_tools", false, "Invalid show_tools option")?;
    if !args.is_empty() {
        return Err("Invalid MCP discovery arguments");
    }
    match name.as_deref() {
        None => Ok(
            json!({"sources":SOURCES.iter().map(|source| source_info(source, schemas, schemas)).collect::<Vec<_>>()}),
        ),
        Some(name) => match name.split_once('/') {
            None => Ok(source_info(source(name)?, true, schemas)),
            Some((module, name)) => {
                let source = source(module)?;
                let item = source
                    .entries
                    .iter()
                    .find(|(tool, _)| *tool == name)
                    .ok_or("Unknown MCP tool")?;
                Ok(json!({"source":source.name, "tool":entry(source, *item, true)}))
            }
        },
    }
}

pub(super) fn route(mut args: JsonObject) -> Result<(&'static str, JsonObject), &'static str> {
    let module = string(&mut args, "source", "Invalid MCP source")?.ok_or("Missing MCP source")?;
    let source = source(&module)?;
    let tool = string(&mut args, "tool", "Invalid MCP tool")?.ok_or("Missing MCP tool")?;
    let (name, _) = *source
        .entries
        .iter()
        .find(|(name, _)| *name == tool)
        .ok_or("Unknown MCP tool")?;
    let mut parameters = match args.remove("arguments") {
        None => JsonObject::new(),
        Some(Value::Object(parameters)) => parameters,
        _ => return Err("Invalid MCP tool arguments"),
    };
    let file = args.remove("file");
    if !args.is_empty() {
        return Err("Invalid MCP call arguments");
    }
    let schema = (source.schema)(name);
    let properties = schema["properties"].as_object().unwrap();
    if parameters.keys().any(|key| !properties.contains_key(key)) {
        return Err("Invalid MCP tool arguments");
    }
    let required = schema["required"].as_array().unwrap();
    if required
        .iter()
        .any(|key| !parameters.contains_key(key.as_str().unwrap()))
    {
        return Err("Missing required MCP tool argument");
    }
    match (source.name, name, file) {
        ("files", "upload", Some(file)) => {
            parameters.insert("file".into(), file);
            Ok(("upload", parameters))
        }
        ("files", "upload", None) => Err("A native file attachment is required"),
        (_, _, Some(_)) => Err("Only files/upload accepts a native file attachment"),
        ("files", "image", None) => Ok(("cat_image", parameters)),
        ("files", _, None) => Ok((name, parameters)),
        ("ui", _, None) => {
            parameters.insert("action".into(), json!(name));
            Ok(("ui", parameters))
        }
        ("requests", _, None) => {
            parameters.insert("op".into(), json!(name));
            Ok(("requests", parameters))
        }
        ("apps", _, None) => {
            parameters.insert("op".into(), json!(name));
            Ok(("apps", parameters))
        }
        _ => Err("Unknown MCP source"),
    }
}

#[cfg(test)]
mod request_tests {
    use super::*;

    #[test]
    fn requests_have_no_agent_response_operation() {
        let schema = discover(
            json!({"name":"requests","show_tools":true})
                .as_object()
                .unwrap()
                .clone(),
        )
        .unwrap();
        let names: Vec<_> = schema["tools"]
            .as_array()
            .unwrap()
            .iter()
            .map(|tool| tool["name"].as_str().unwrap())
            .collect();
        assert_eq!(names, vec!["show", "status", "cancel"]);
        assert!(route(json!({"source":"requests","tool":"approve","arguments":{"request_id":"0".repeat(32)}}).as_object().unwrap().clone()).is_err());
        let (name, args) = route(json!({"source":"requests","tool":"show","arguments":{"title":"Title","message":"Body","kind":"message"}}).as_object().unwrap().clone()).unwrap();
        assert_eq!(name, "requests");
        assert_eq!(args["op"], "show");
        assert!(route(json!({"source":"requests","tool":"show","arguments":{"title":"Title","message":"Body","kind":"message","script":"bad"}}).as_object().unwrap().clone()).is_err());
        assert!(
            route(
                json!({"source":"requests","tool":"status","arguments":{}})
                    .as_object()
                    .unwrap()
                    .clone()
            )
            .is_err()
        );
    }
}

#[cfg(test)]
mod cdp_dom_tests {
    use super::*;
    #[test]
    fn cdp_dom_tools_expose_only_typed_controls_and_reference_proofs() {
        for (name, arguments) in [
            ("cdp_snapshot", json!({"ref_continuation":true})),
            (
                "cdp_click",
                json!({"ref":"01234567-89ab-4def-8123-456789abcdef"}),
            ),
            (
                "cdp_fill",
                json!({"ref":"01234567-89ab-4def-8123-456789abcdef","text":"query"}),
            ),
            (
                "cdp_enter",
                json!({"ref":"01234567-89ab-4def-8123-456789abcdef"}),
            ),
            ("cdp_scroll", json!({"direction":"down"})),
        ] {
            let catalog = discover(
                json!({"name":format!("ui/{name}")})
                    .as_object()
                    .unwrap()
                    .clone(),
            )
            .unwrap();
            assert_eq!(catalog["tool"]["name"], name);
            let (module, args) = route(
                json!({"source":"ui","tool":name,"arguments":arguments})
                    .as_object()
                    .unwrap()
                    .clone(),
            )
            .unwrap();
            assert_eq!(module, "ui");
            assert_eq!(args["action"], name);
            assert!(
                route(
                    json!({"source":"ui","tool":name,"arguments":{"script":"alert(1)"}})
                        .as_object()
                        .unwrap()
                        .clone()
                )
                .is_err()
            );
        }
        assert!(
            route(
                json!({"source":"ui","tool":"cdp_fill","arguments":{"ref":"x"}})
                    .as_object()
                    .unwrap()
                    .clone()
            )
            .is_err()
        );
        let fill = discover(json!({"name":"ui/cdp_fill"}).as_object().unwrap().clone()).unwrap();
        let properties = &fill["tool"]["inputSchema"]["properties"];
        assert_eq!(properties["text"]["maxLength"], 4096);
        assert!(properties.get("snapshot_id").is_some());
        assert!(properties.get("ref_proof").is_some());
    }
}
