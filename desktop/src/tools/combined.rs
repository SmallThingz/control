use super::{recall::Recall, remember::Remember, skills_list::SkillsList, skills_read::SkillsRead};
use crate::{
    exec_sessions::SessionState,
    tool::Tool,
    types::{AppConfig, ToolResult},
};
use async_trait::async_trait;
use serde_json::{Value, json};
pub struct Memory;
#[async_trait]
impl Tool for Memory {
    fn name(&self) -> &'static str {
        "memory"
    }
    fn description(&self) -> String {
        "Read notes/plan, or save key/value. Empty value deletes a note.".into()
    }
    fn input_schema(&self) -> Value {
        let mut s = Remember.input_schema();
        s["required"] = json!([]);
        s
    }
    async fn call(&self, args: Value, config: &AppConfig, session: &SessionState) -> ToolResult {
        if args.get("key").is_none() && args.get("value").is_none() {
            return Recall.call(args, config, session).await;
        }
        if !args.get("key").is_some_and(Value::is_string)
            || !args.get("value").is_some_and(Value::is_string)
        {
            return ToolResult::error("Both key and value must be strings when saving a note");
        }
        Remember.call(args, config, session).await
    }
}
pub struct Skills;
#[async_trait]
impl Tool for Skills {
    fn annotations(&self) -> Option<rmcp::model::ToolAnnotations> {
        Some(crate::tool::read_only_annotations())
    }

    fn name(&self) -> &'static str {
        "skills"
    }
    fn description(&self) -> String {
        "List skills, or read name/resource. Page with offset/limit.".into()
    }
    fn input_schema(&self) -> Value {
        let mut s = SkillsRead.input_schema();
        s["required"] = json!([]);
        s
    }
    fn fills_structured_content(&self) -> bool {
        false
    }
    async fn call(&self, args: Value, config: &AppConfig, session: &SessionState) -> ToolResult {
        if args.get("name").is_none() {
            if args.as_object().is_some_and(|a| !a.is_empty()) {
                return ToolResult::error(
                    "name is required when reading a resource or specifying a page",
                );
            }
            SkillsList.call(args, config, session).await
        } else {
            SkillsRead.call(args, config, session).await
        }
    }
}
