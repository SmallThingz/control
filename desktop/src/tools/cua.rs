//! Integrated desktop CUA tool. Page-level browser operations belong to browser.
use crate::{
    cua::{self, CuaRequest},
    exec_sessions::SessionState,
    tool::Tool,
    types::{AppConfig, ToolContent, ToolResult},
};
use async_trait::async_trait;
use base64::{Engine, engine::general_purpose::STANDARD};
use serde_json::{Value, json};

pub struct RunCua;
#[async_trait]
impl Tool for RunCua {
    fn name(&self) -> &'static str {
        "cua"
    }
    fn title(&self) -> Option<String> {
        Some("Computer Use REPL".into())
    }
    fn requires_project_root(&self) -> bool {
        false
    }
    fn description(&self) -> String {
        "Control the existing desktop with typed actions. Start with status or screenshot. Input requires expected_active_window; screenshot coordinates require frame_id. Use unique request_id values and reconcile uncertain receipts. Prefer browser for background page actions.".into()
    }
    fn input_schema(&self) -> Value {
        let point = json!({"x":{"type":"number"},"y":{"type":"number"},"space":{"enum":["logical","screenshot"],"default":"logical"},"frame_id":{"type":"string","description":"Required for screenshot pixel coordinates; returned by screenshot."}});
        let mut move_props = point.as_object().unwrap().clone();
        move_props.insert("action".into(), json!({"const":"move"}));
        let mut click_props = point.as_object().unwrap().clone();
        click_props.insert("action".into(), json!({"const":"click"}));
        click_props.insert("button".into(), json!({"enum":["left","right","middle"]}));
        let mut scroll_props = point.as_object().unwrap().clone();
        scroll_props.insert("action".into(), json!({"const":"scroll"}));
        scroll_props.insert(
            "dx".into(),
            json!({"type":"integer","minimum":-30,"maximum":30}),
        );
        scroll_props.insert("dy".into(),json!({"type":"integer","minimum":-30,"maximum":30,"description":"Wheel steps; positive moves up."}));
        json!({"type":"object","properties":{
            "request_id":{"type":"string","minLength":1,"maxLength":96,"pattern":"^[A-Za-z0-9_-]+$"},
            "expected_active_window":{"type":"string","description":"Fresh status active_window.address; required for every input batch."},
            "actions":{"type":"array","minItems":1,"maxItems":24,"items":{"oneOf":[
                {"type":"object","properties":{"action":{"const":"status"}},"required":["action"],"additionalProperties":false},
                {"type":"object","properties":{"action":{"const":"screenshot"},"output":{"type":"string"}},"required":["action"],"additionalProperties":false},
                {"type":"object","properties":move_props,"required":["action","x","y"],"additionalProperties":false},
                {"type":"object","properties":click_props,"required":["action","x","y"],"additionalProperties":false},
                {"type":"object","properties":scroll_props,"required":["action","x","y","dy"],"additionalProperties":false},
                {"type":"object","properties":{"action":{"const":"key"},"key":{"type":"string","maxLength":48,"description":"Supported physical US key name: letters/digits, navigation/editing keys, F1-F12 and punctuation keys. Requires a verified US virtual keyboard."},"modifiers":{"type":"array","maxItems":4,"items":{"enum":["CTRL","SHIFT","ALT","SUPER"]}}},"required":["action","key"],"additionalProperties":false},
                {"type":"object","properties":{"action":{"const":"type_text"},"text":{"type":"string","minLength":1,"maxLength":512,"pattern":"^[ -~]+$","description":"Printable ASCII on the verified US virtual keyboard. Use separate guarded key actions for Tab/Return and browser fill for Unicode web text."}},"required":["action","text"],"additionalProperties":false},
                {"type":"object","properties":{"action":{"const":"wait"},"milliseconds":{"type":"integer","minimum":0,"maximum":2000}},"required":["action","milliseconds"],"additionalProperties":false}
            ]}}
        },"required":["request_id","actions"],"additionalProperties":false})
    }
    async fn call_with_context(
        &self,
        args: Value,
        config: &AppConfig,
        session: &SessionState,
        context: &crate::tool::ToolRequestContext,
    ) -> ToolResult {
        if context.cancellation.is_cancelled() {
            return ToolResult::error("CUA call cancelled before dispatch");
        }
        self.call(args, config, session).await
    }
    async fn call(&self, args: Value, _config: &AppConfig, _session: &SessionState) -> ToolResult {
        if !cfg!(target_os = "linux") {
            return ToolResult::error(
                "Desktop CUA requires Linux with a connected Hyprland session",
            );
        }
        let request: CuaRequest=match serde_json::to_vec(&args).map_err(|_|"Invalid CUA request").and_then(|b|cua::parse_request(&b).map_err(|_|"Invalid CUA request: use typed actions, unique request_id and an active-window guard for input")) {
            Ok(r)=>r,Err(e)=>return ToolResult::error(e)
        };
        // Once dispatched, the native helper owns completion and its durable
        // receipt. Dropping an MCP transport must not replay or kill its input.
        match tokio::task::spawn_blocking(move || match cua::execute(request) {
            Ok(mut response) => {
                let mut image = None;
                if let Some(path) = response
                    .get("results")
                    .and_then(Value::as_array)
                    .and_then(|items| {
                        items
                            .iter()
                            .rev()
                            .find_map(|v| v.get("path").and_then(Value::as_str))
                    })
                    .map(str::to_owned)
                {
                    let loaded = (|| -> Result<Vec<u8>, String> {
                        let path = cua::mapped_screenshot(&path)?;
                        let m = std::fs::metadata(&path)
                            .map_err(|e| format!("CUA screenshot unavailable: {e}"))?;
                        if !m.is_file() || m.len() > 5 * 1024 * 1024 {
                            return Err("CUA screenshot is missing or exceeds 5 MiB".into());
                        }
                        let bytes = std::fs::read(path)
                            .map_err(|e| format!("CUA screenshot unavailable: {e}"))?;
                        if !bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
                            return Err("CUA screenshot is not PNG".into());
                        }
                        Ok(bytes)
                    })();
                    match loaded {
                        Ok(bytes) => image = Some(bytes),
                        Err(error) => {
                            response["image_status"] = json!("unavailable");
                            response["image_error"] = json!(error);
                        }
                    }
                }
                let completed = response.get("state").and_then(Value::as_str) == Some("completed")
                    && response.get("image_error").is_none();
                let mut result = ToolResult::text(response.to_string()).with_structured(response);
                result.is_error = !completed;
                if let Some(bytes) = image {
                    result.content.push(ToolContent::Image {
                        data: STANDARD.encode(bytes),
                        mime_type: "image/png".into(),
                    });
                }
                result
            }
            Err(error) => ToolResult::error(error),
        })
        .await
        {
            Ok(result) => result,
            Err(error) => ToolResult::error(format!(
                "CUA worker failed; reconcile request_id before retrying input: {error}"
            )),
        }
    }
}
