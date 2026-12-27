//! Native file exchange between ChatGPT's workspace and the selected RD PC.
use super::{export_host_file::ExportHostFile, import_host_file::ImportHostFile};
use crate::{
    exec_sessions::SessionState,
    output_budget::{approx_bytes_for_tokens, tool_output_token_budget},
    tool::{Tool, ToolRequestContext},
    types::{AppConfig, ToolResult},
};
use async_trait::async_trait;
use base64::{Engine, engine::general_purpose::STANDARD};
use rmcp::model::{MetaObject, ToolAnnotations};
use serde_json::{Value, json};

const MAX_PAGE: usize = 24 * 1024;

pub struct Exchange {
    ingress: ImportHostFile,
}
impl Exchange {
    pub fn new(max_downloads: usize) -> Self {
        Self {
            ingress: ImportHostFile::new(max_downloads),
        }
    }

    fn page(args: &Value, config: &AppConfig, context: &ToolRequestContext) -> ToolResult {
        if !config.artifact_egress.enabled || context.cancellation.is_cancelled() {
            return ToolResult::error("Download disabled or cancelled");
        }
        if args.get("path").is_some() || args.get("file").is_some() {
            return ToolResult::error("Omit path and file when reading a download page");
        }
        let Some(snapshot) = args["download_token"]
            .as_str()
            .and_then(|uri| context.artifact_egress.snapshot(uri))
        else {
            return ToolResult::error("Unknown or expired download on this PC");
        };
        let bytes = snapshot.bytes();
        let Some(start) = args["offset"]
            .as_u64()
            .and_then(|n| usize::try_from(n).ok())
            .filter(|&n| n <= bytes.len())
        else {
            return ToolResult::error("Invalid byte offset");
        };
        let limit = match args.get("limit").map(Value::as_u64) {
            None => MAX_PAGE,
            Some(Some(n)) if (1..=MAX_PAGE as u64).contains(&n) => n as usize,
            _ => return ToolResult::error("Invalid page limit"),
        };
        // Leave room for JSON metadata and account for base64 expansion.
        let budget =
            approx_bytes_for_tokens(tool_output_token_budget(config)).saturating_sub(256) / 4 * 3;
        if budget == 0 {
            return ToolResult::error("Output budget too small for file exchange");
        }
        let end = start.saturating_add(limit.min(budget)).min(bytes.len());
        ToolResult::text(format!(
            "Downloaded bytes {start}..{end} of {}",
            bytes.len()
        ))
        .with_structured(json!({
            "offset": start, "next_offset": end, "eof": end == bytes.len(),
            "bytes": bytes.len(), "sha256": snapshot.sha256(),
            "base64": STANDARD.encode(&bytes[start..end])
        }))
    }
}
#[async_trait]
impl Tool for Exchange {
    fn name(&self) -> &'static str {
        "exchange"
    }
    fn description(&self) -> String {
        "Transfer files: workspace_to_rd requires a native attachment and new path; rd_to_workspace returns a temporary resource link. To read bytes, repeat rd_to_workspace with download_token set to the private link URI, offset 0 and no path. Decode each structured base64 page, advance to next_offset until eof, and verify bytes and sha256.".into()
    }
    fn input_schema(&self) -> Value {
        let mut schema = self.ingress.input_schema();
        schema["properties"]["direction"] =
            json!({"type":"string","enum":["workspace_to_rd","rd_to_workspace"]});
        schema["properties"]["path"]["description"] = json!(
            "RD file path: destination for workspace_to_rd, source for rd_to_workspace. Absolute or relative to the selected PC working directory."
        );
        schema["properties"]["download_token"] = json!({"type":"string","description":"Private resource link URI from an earlier rd_to_workspace on this PC. Omit path."});
        schema["properties"]["offset"] = json!({"type":"integer","minimum":0,"description":"Start at 0, then use next_offset in bytes."});
        schema["properties"]["limit"] = json!({"type":"integer","minimum":1,"maximum":MAX_PAGE,"description":"Maximum decoded bytes per page."});
        schema["required"] = json!(["direction"]);
        schema["oneOf"] = json!([{"required":["path"]},{"required":["download_token","offset"]}]);
        schema
    }
    fn meta(&self) -> Option<MetaObject> {
        Some(serde_json::from_value(json!({"openai/fileParams":["file"]})).unwrap())
    }
    fn annotations(&self) -> Option<ToolAnnotations> {
        self.ingress.annotations()
    }
    fn may_modify_project(&self) -> bool {
        true
    }
    fn fills_structured_content(&self) -> bool {
        false
    }
    async fn call(&self, args: Value, config: &AppConfig, session: &SessionState) -> ToolResult {
        match args.get("direction").and_then(Value::as_str) {
            Some("workspace_to_rd") => self.ingress.call(args, config, session).await,
            Some("rd_to_workspace") => ExportHostFile.call(args, config, session).await,
            _ => ToolResult::error("direction must be workspace_to_rd or rd_to_workspace"),
        }
    }
    async fn call_with_context(
        &self,
        args: Value,
        config: &AppConfig,
        session: &SessionState,
        context: &ToolRequestContext,
    ) -> ToolResult {
        if ["download_token", "offset", "limit"]
            .iter()
            .any(|&key| args.get(key).is_some())
        {
            if args["direction"] != "rd_to_workspace" {
                return ToolResult::error("Download pages require rd_to_workspace");
            }
            return Self::page(&args, config, context);
        }
        match args.get("direction").and_then(Value::as_str) {
            Some("workspace_to_rd") => {
                self.ingress
                    .call_with_context(args, config, session, context)
                    .await
            }
            Some("rd_to_workspace") => {
                ExportHostFile
                    .call_with_context(args, config, session, context)
                    .await
            }
            _ => ToolResult::error("direction must be workspace_to_rd or rd_to_workspace"),
        }
    }
}
