//! Native file exchange between ChatGPT's workspace and the selected RD PC.
use super::{export_host_file::ExportHostFile, import_host_file::ImportHostFile};
use crate::{
    exec_sessions::SessionState,
    tool::{Tool, ToolRequestContext},
    types::{AppConfig, ToolResult},
};
use async_trait::async_trait;
use rmcp::model::{MetaObject, ToolAnnotations};
use serde_json::{Value, json};

pub struct Exchange {
    ingress: ImportHostFile,
}
impl Exchange {
    pub fn new(max_downloads: usize) -> Self {
        Self {
            ingress: ImportHostFile::new(max_downloads),
        }
    }
}
#[async_trait]
impl Tool for Exchange {
    fn name(&self) -> &'static str {
        "exchange"
    }
    fn description(&self) -> String {
        "Transfer files: workspace_to_rd requires a native attachment and new path; rd_to_workspace returns a temporary download.".into()
    }
    fn input_schema(&self) -> Value {
        let mut schema = self.ingress.input_schema();
        schema["properties"]["direction"] =
            json!({"type":"string","enum":["workspace_to_rd","rd_to_workspace"]});
        schema["properties"]["path"]["description"] = json!(
            "RD file path: destination for workspace_to_rd, source for rd_to_workspace. Absolute or relative to the selected PC working directory."
        );
        schema["required"] = json!(["direction", "path"]);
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
