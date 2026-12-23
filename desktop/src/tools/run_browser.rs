//! Native original-profile browser control, independent of upstream MCP registration.
use crate::{
    browser_mcp,
    exec_sessions::SessionState,
    tool::{Tool, ToolRequestContext},
    types::{AppConfig, ToolContent, ToolResult},
};
use async_trait::async_trait;
use serde_json::Value;

pub struct RunBrowser;

#[async_trait]
impl Tool for RunBrowser {
    fn name(&self) -> &'static str {
        "browser"
    }
    fn description(&self) -> String {
        "Execute JavaScript in the running Control extension sandbox. help() obtains the live extension API documentation; control.call(name,args) uses the guarded browser interface. Return an expression or use an async function body. Use optional target_token for page operations; reconcile retained receipts after failures.".into()
    }
    fn requires_project_root(&self) -> bool {
        false
    }
    fn input_schema(&self) -> Value {
        control_core::Browser::Desktop.schema()
    }
    async fn call(&self, args: Value, _config: &AppConfig, _session: &SessionState) -> ToolResult {
        run_js(args, tokio_util::sync::CancellationToken::new()).await
    }
    async fn call_with_context(
        &self,
        args: Value,
        config: &AppConfig,
        session: &SessionState,
        context: &ToolRequestContext,
    ) -> ToolResult {
        let _ = (config, session);
        run_js(args, context.cancellation.clone()).await
    }
}

async fn run_js(args: Value, cancel: tokio_util::sync::CancellationToken) -> ToolResult {
    let (js, target) = match control_core::Browser::Desktop.request(args) {
        Ok(request) => request,
        Err(e) => return ToolResult::error(e),
    };
    match tokio::task::spawn_blocking(move || {
        browser_mcp::execute_js(&js, target, move || cancel.is_cancelled())
    })
    .await
    {
        Ok(Ok(value)) => from_content(browser_mcp::content("javascript", value)),
        Ok(Err(error)) => ToolResult::error(error),
        Err(error) => ToolResult::error(format!(
            "Browser JS worker interrupted: {error}; reconcile any dispatched receipts before retrying"
        )),
    }
}

fn from_content(value: Value) -> ToolResult {
    let mut result = ToolResult {
        is_error: value["isError"].as_bool().unwrap_or(true),
        structured_content: value.get("structuredContent").cloned(),
        ..Default::default()
    };
    if let Some(blocks) = value["content"].as_array() {
        for block in blocks {
            match block["type"].as_str() {
                Some("text") => {
                    if let Some(text) = block["text"].as_str() {
                        result.content.push(ToolContent::Text(text.to_owned()));
                    }
                }
                Some("image") => {
                    if let (Some(data), Some(mime)) =
                        (block["data"].as_str(), block["mimeType"].as_str())
                    {
                        result.content.push(ToolContent::Image {
                            data: data.to_owned(),
                            mime_type: mime.to_owned(),
                        });
                    }
                }
                _ => {}
            }
        }
    }
    if result.content.is_empty() {
        return ToolResult::error(
            "Empty browser response; reconcile the original request_id before retrying",
        );
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn one_js_input_and_optional_target() {
        let schema = RunBrowser.input_schema();
        assert_eq!(schema["required"], serde_json::json!(["js"]));
        assert_eq!(schema["properties"].as_object().unwrap().len(), 2);
        assert!(!RunBrowser.requires_project_root());
    }
}
