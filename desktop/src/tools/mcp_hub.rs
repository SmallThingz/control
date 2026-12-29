//! One discovery/dispatch entry point for RD utilities and upstream MCP servers.
use crate::{
    exec_sessions::SessionState,
    tool::{Tool, ToolRequestContext},
    types::{AppConfig, ToolResult},
};
use async_trait::async_trait;
use rmcp::model::ToolAnnotations;
use serde_json::{Value, json};
use std::sync::Arc;

struct Hub {
    private: Arc<Vec<Box<dyn Tool>>>,
    upstream: Option<Box<dyn Tool>>,
    discovery: bool,
    live: Option<crate::live::Catalog>,
}
pub fn install(tools: &mut Vec<Box<dyn Tool>>, config: &AppConfig) {
    install_live(tools, config, None)
}
pub fn install_live(
    tools: &mut Vec<Box<dyn Tool>>,
    config: &AppConfig,
    live: Option<crate::live::Catalog>,
) {
    let mut private: Vec<Box<dyn Tool>> =
        vec![Box::new(super::topics::Topics), Box::new(crate::pc::Pc::Select)];
    if config.artifact_ingress.enabled || config.artifact_egress.enabled {
        private.insert(
            0,
            Box::new(super::exchange::Exchange::new(
                config.artifact_ingress.max_concurrent_downloads,
            )),
        );
    }
    let private = Arc::new(private);
    for name in ["mcp_get", "mcp"] {
        let upstream = tools
            .iter()
            .position(|t| t.name() == name)
            .map(|i| tools.remove(i));
        tools.push(Box::new(Hub {
            private: private.clone(),
            upstream,
            live: live.clone(),
            discovery: name == "mcp_get",
        }));
    }
}
impl Hub {
    async fn run(
        &self,
        args: Value,
        config: &AppConfig,
        session: &SessionState,
        context: Option<&ToolRequestContext>,
    ) -> ToolResult {
        let snapshot = self.live.as_ref().map(|rx| rx.borrow().clone());
        let upstream = snapshot
            .as_ref()
            .and_then(|b| b.tools.iter().find(|t| t.name() == self.name()))
            .or(self.upstream.as_ref());
        if self.discovery {
            let name = match args.get("name") {
                None => None,
                Some(Value::String(n)) if !n.is_empty() => Some(n.as_str()),
                _ => return ToolResult::error("name must be a non-empty string"),
            };
            let show = match args.get("show_tools") {
                None => false,
                Some(Value::Bool(v)) => *v,
                _ => return ToolResult::error("show_tools must be a boolean"),
            };
            if name.is_none() || name == Some("rd") || name.is_some_and(|n| n.starts_with("rd/")) {
                let mut source =
                    json!({"id":"rd","name":"RD utilities","toolCount":self.private.len()});
                let definition = |t: &dyn Tool| {
                    let mut v = json!({"id":t.name(),"name":t.name(),"lookupName":format!("rd/{}",t.name()),"description":t.description(),"inputSchema":t.input_schema()});
                    if let Some(m) = t.meta() {
                        v["_meta"] = json!(m);
                    }
                    if let Some(a) = t.annotations() {
                        v["annotations"] = json!(a);
                    }
                    v
                };
                if let Some(tool_name) = name.and_then(|n| n.strip_prefix("rd/")) {
                    return match self.private.iter().find(|t| t.name() == tool_name) {
                        Some(t) => {
                            structured(json!({"source":source,"tool":definition(t.as_ref())}))
                        }
                        None => ToolResult::error(
                            "Unknown RD tool; inspect mcp_get(name=rd, show_tools=true)",
                        ),
                    };
                }
                if show {
                    source["tools"] = Value::Array(
                        self.private
                            .iter()
                            .map(|t| definition(t.as_ref()))
                            .collect(),
                    );
                }
                let mut sources = vec![source];
                if name.is_none() {
                    if let Some(upstream) = upstream {
                        let other = upstream.call(args, config, session).await;
                        if other.is_error {
                            return other;
                        }
                        if let Some(list) = other
                            .structured_content
                            .as_ref()
                            .and_then(|v| v.get("sources"))
                            .and_then(Value::as_array)
                        {
                            sources.extend(list.clone());
                        }
                    }
                }
                return structured(json!({"total":sources.len(),"sources":sources}));
            }
        }
        match upstream {
            Some(upstream) => match context {
                Some(c) => upstream.call_with_context(args, config, session, c).await,
                None => upstream.call(args, config, session).await,
            },
            None => ToolResult::error("Unknown MCP source; use mcp_get to list sources"),
        }
    }
}
fn structured(v: Value) -> ToolResult {
    ToolResult::text(v.to_string()).with_structured(v)
}
#[async_trait]
impl Tool for Hub {
    fn name(&self) -> &'static str {
        if self.discovery { "mcp_get" } else { "mcp" }
    }
    fn description(&self) -> String {
        if self.discovery {
            "List sources, or inspect name (source or source/tool). Set show_tools for schemas; built-ins use rd.".into()
        } else {
            "Call source/tool with arguments; discover schemas via mcp_get. Built-ins use rd. Uploads use top-level file.".into()
        }
    }
    fn input_schema(&self) -> Value {
        if self.discovery {
            json!({"type":"object","properties":{"name":{"type":"string"},"show_tools":{"type":"boolean","default":false}},"additionalProperties":false})
        } else {
            let ingress = super::import_host_file::ImportHostFile::default().input_schema();
            json!({"type":"object","$defs":ingress["$defs"],"properties":{
                "source":{"type":"string"},"tool":{"type":"string"},"arguments":{"type":"object"},
                "file":{"$ref":"#/$defs/OpenAIFile","description":"Native attachment for rd/exchange workspace_to_rd or an upstream tool declaring openai/fileParams. Put the selected tool’s other parameters in arguments."}
            },"required":["source","tool"],"additionalProperties":false})
        }
    }
    fn meta(&self) -> Option<rmcp::model::MetaObject> {
        if self.discovery {
            None
        } else {
            Some(serde_json::from_value(json!({"openai/fileParams":["file"]})).unwrap())
        }
    }
    fn annotations(&self) -> Option<ToolAnnotations> {
        Some(
            ToolAnnotations::new()
                .read_only(self.discovery)
                .destructive(!self.discovery)
                .idempotent(self.discovery)
                .open_world(!self.discovery),
        )
    }
    fn nested_tool(&self, name: &str) -> Option<&dyn Tool> {
        if self.discovery {
            None
        } else {
            self.private
                .iter()
                .find(|t| t.name() == name)
                .map(|t| t.as_ref())
        }
    }
    fn call_identity(&self, args: &Value) -> crate::tool::ToolCallIdentity {
        let snapshot = self.live.as_ref().map(|rx| rx.borrow().clone());
        snapshot
            .as_ref()
            .and_then(|b| b.tools.iter().find(|t| t.name() == self.name()))
            .or(self.upstream.as_ref())
            .map(|t| t.call_identity(args))
            .unwrap_or_else(|| crate::tool::ToolCallIdentity::native(self.name()))
    }
    fn requires_project_root(&self) -> bool {
        false
    }
    fn fills_structured_content(&self) -> bool {
        false
    }
    async fn call(&self, args: Value, config: &AppConfig, session: &SessionState) -> ToolResult {
        self.run(args, config, session, None).await
    }
    async fn call_with_context(
        &self,
        args: Value,
        config: &AppConfig,
        session: &SessionState,
        context: &ToolRequestContext,
    ) -> ToolResult {
        self.run(args, config, session, Some(context)).await
    }
}
