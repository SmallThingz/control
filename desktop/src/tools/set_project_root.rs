use crate::exec_sessions::SessionState;
use crate::project_bindings::ProjectRootSelection;
use crate::tool::{Tool, arg_str};
use crate::types::{AppConfig, ToolResult};
use async_trait::async_trait;
use rmcp::model::ToolAnnotations;
use serde_json::{Value, json};
use std::future::Future;

pub struct SetProjectRoot;

impl SetProjectRoot {
    pub const NAME: &'static str = "cd";
}

pub async fn select_and_render<F, Fut>(args: &Value, select: F) -> ToolResult
where
    F: FnOnce(String) -> Fut,
    Fut: Future<Output = Result<ProjectRootSelection, String>>,
{
    let Some(path) = arg_str(args, "path") else {
        return ToolResult::error("path must be a string");
    };
    let selection = match select(path.to_string()).await {
        Ok(selection) => selection,
        Err(error) => return ToolResult::error(error),
    };
    crate::logging::record_directory(&selection.project_root);
    let content = format!(
        "Working directory: {}\nCall context to read the instructions for this directory.",
        selection.project_root.display()
    );
    ToolResult::text(content.clone()).with_structured(json!({
        "work_dir": selection.project_root.to_string_lossy(),
        "changed": selection.newly_selected,
        "binding_scope": selection.scope.as_str(),
        "content": content,
    }))
}

#[async_trait]
impl Tool for SetProjectRoot {
    fn name(&self) -> &'static str {
        Self::NAME
    }
    fn title(&self) -> Option<String> {
        Some("Change directory".into())
    }
    fn annotations(&self) -> Option<ToolAnnotations> {
        Some(
            ToolAnnotations::new()
                .read_only(false)
                .destructive(false)
                .idempotent(false)
                .open_world(false),
        )
    }
    fn description(&self) -> String {
        "Change cwd to an existing directory. Running commands keep their original cwd; refresh context afterward.".into()
    }
    fn input_schema(&self) -> Value {
        json!({"type":"object","properties":{"path":{"type":"string","description":"Existing directory, absolute or relative to the current working directory"}},"required":["path"],"additionalProperties":false})
    }
    fn output_schema(&self) -> Option<Value> {
        Some(json!({"type":"object","properties":{
            "work_dir":{"type":"string"},"changed":{"type":"boolean"},
            "binding_scope":{"type":"string","enum":["chatgpt_conversation","mcp_transport_session"]},
            "content":{"type":"string"}
        },"required":["work_dir","changed","binding_scope","content"]}))
    }
    fn fills_structured_content(&self) -> bool {
        false
    }
    fn requires_project_root(&self) -> bool {
        false
    }
    async fn call(&self, args: Value, config: &AppConfig, session: &SessionState) -> ToolResult {
        select_and_render(&args, |path| async move {
            session.change_directory(config, &path).await
        })
        .await
    }
}
