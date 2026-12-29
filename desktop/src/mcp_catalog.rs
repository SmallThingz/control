//! Progressive disclosure for transitively discovered MCP tools.

use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::time::Duration;

use async_trait::async_trait;
use rmcp::RoleClient;
use rmcp::model::{
    CallToolRequestParams, Implementation, ServerPeerInfo, Tool as McpTool, ToolAnnotations,
};
use rmcp::service::Peer;
use serde_json::{Map, Value, json};
use tokio_util::sync::CancellationToken;

use crate::artifact_egress::ArtifactEgressStore;
use crate::bridge::forward_tool_call_with_artifacts;
use crate::exec_sessions::SessionState;
use crate::tool::{Tool, ToolCallIdentity, ToolRequestContext};
use crate::types::{AppConfig, McpServerProvenance, ToolResult};

pub(crate) const MCP_GET_TOOL: &str = "mcp_get";
pub(crate) const MCP_CALL_TOOL: &str = "mcp";

pub(crate) struct CatalogSourceInput {
    pub raw_name: String,
    pub provenance: McpServerProvenance,
    pub transport: String,
    pub peer_info: Option<Arc<ServerPeerInfo>>,
    pub tools: Vec<McpTool>,
    pub peer: Peer<RoleClient>,
    pub tool_timeout: Option<Duration>,
}

struct CatalogTool {
    id: String,
    raw: McpTool,
}

struct CatalogSource {
    id: String,
    raw_name: String,
    provenance: McpServerProvenance,
    transport: String,
    implementation: Option<Implementation>,
    instructions: Option<String>,
    tools: Vec<CatalogTool>,
    tool_by_id: HashMap<String, usize>,
    peer: Peer<RoleClient>,
    tool_timeout: Option<Duration>,
}

struct Catalog {
    sources: Vec<CatalogSource>,
    source_by_id: HashMap<String, usize>,
}

impl Catalog {
    fn new(mut inputs: Vec<CatalogSourceInput>) -> Self {
        inputs.sort_by(|left, right| left.raw_name.cmp(&right.raw_name));
        let mut used_sources = HashSet::from(["rd".to_string()]);
        let mut sources = Vec::with_capacity(inputs.len());

        for input in inputs {
            let source_id = unique_identifier(
                model_identifier(&input.raw_name, "source"),
                &mut used_sources,
            );
            let mut used_tools = HashSet::new();
            let mut raw_tools = input.tools;
            raw_tools.sort_by(|left, right| {
                left.name
                    .cmp(&right.name)
                    .then_with(|| left.title.cmp(&right.title))
                    .then_with(|| left.description.cmp(&right.description))
            });
            let mut tools = Vec::with_capacity(raw_tools.len());
            let mut tool_by_id = HashMap::new();

            for raw in raw_tools {
                let id =
                    unique_identifier(model_identifier(raw.name.as_ref(), "tool"), &mut used_tools);
                tool_by_id.insert(id.clone(), tools.len());
                tools.push(CatalogTool { id, raw });
            }

            let (implementation, instructions) = input
                .peer_info
                .as_deref()
                .map(|info| (info.server_info.clone(), info.instructions.clone()))
                .unwrap_or((None, None));
            sources.push(CatalogSource {
                id: source_id,
                raw_name: input.raw_name,
                provenance: input.provenance,
                transport: input.transport,
                implementation,
                instructions,
                tools,
                tool_by_id,
                peer: input.peer,
                tool_timeout: input.tool_timeout,
            });
        }

        let source_by_id = sources
            .iter()
            .enumerate()
            .map(|(index, source)| (source.id.clone(), index))
            .collect();
        Self {
            sources,
            source_by_id,
        }
    }

    fn source(&self, id: &str) -> Result<&CatalogSource, String> {
        self.source_by_id
            .get(id)
            .and_then(|index| self.sources.get(*index))
            .ok_or_else(|| format!("Unknown MCP source id '{id}'. Call `{MCP_GET_TOOL}` first."))
    }

    fn tool<'a>(&'a self, source: &'a CatalogSource, id: &str) -> Result<&'a CatalogTool, String> {
        source
            .tool_by_id
            .get(id)
            .and_then(|index| source.tools.get(*index))
            .ok_or_else(|| {
                format!(
                    "Unknown tool id '{id}' for MCP source '{}'. Inspect with `{MCP_GET_TOOL}` first.",
                    source.id
                )
            })
    }

    fn manifest_description(&self) -> String {
        let mut entries = self
            .sources
            .iter()
            .take(20)
            .map(|source| {
                if source.id == source.raw_name {
                    format!("`{}` ({} tools)", source.id, source.tools.len())
                } else {
                    format!(
                        "`{}` / `{}` ({} tools)",
                        source.id,
                        source.raw_name,
                        source.tools.len()
                    )
                }
            })
            .collect::<Vec<_>>();
        if self.sources.len() > entries.len() {
            entries.push(format!("{} more", self.sources.len() - entries.len()));
        }
        if entries.is_empty() {
            "No catalog-mode sources are connected.".to_string()
        } else {
            format!("Connected private sources: {}.", entries.join(", "))
        }
    }

    fn source_summary(source: &CatalogSource) -> Value {
        let mut value = Map::new();
        value.insert("id".into(), Value::String(source.id.clone()));
        value.insert("name".into(), Value::String(source.raw_name.clone()));
        value.insert(
            "provenance".into(),
            Value::String(source.provenance.as_str().to_string()),
        );
        value.insert("transport".into(), Value::String(source.transport.clone()));
        value.insert("exposure".into(), Value::String("catalog".into()));
        value.insert("toolCount".into(), json!(source.tools.len()));
        if let Some(implementation) = &source.implementation
            && let Ok(serialized) = serde_json::to_value(implementation)
        {
            value.insert("implementation".into(), serialized);
        }
        if let Some(instructions) = &source.instructions {
            value.insert("instructions".into(), Value::String(instructions.clone()));
        }
        Value::Object(value)
    }

    fn tool_metadata(source: &CatalogSource, tool: &CatalogTool) -> Value {
        let mut serialized = serde_json::to_value(&tool.raw)
            .ok()
            .and_then(|value| value.as_object().cloned())
            .unwrap_or_default();
        serialized.insert("id".into(), Value::String(tool.id.clone()));
        json!({
            "source": Self::source_summary(source),
            "tool": serialized,
        })
    }

    fn get(&self, name: Option<&str>, show_tools: bool) -> Result<Value, String> {
        if let Some((source_id, tool_id)) = name.and_then(|n| n.split_once('/')) {
            let source = self.source(source_id)?;
            return Ok(Self::tool_metadata(source, self.tool(source, tool_id)?));
        }
        let sources: Vec<_> = match name {
            Some(name) => vec![self.source(name)?],
            None => self.sources.iter().collect(),
        };
        let sources: Vec<_> = sources
            .into_iter()
            .map(|source| {
                let mut summary = Self::source_summary(source);
                if show_tools {
                    summary["tools"] = Value::Array(
                        source
                            .tools
                            .iter()
                            .map(|tool| {
                                let mut value = serde_json::to_value(&tool.raw).unwrap();
                                value["id"] = json!(tool.id);
                                value["lookupName"] = json!(format!("{}/{}", source.id, tool.id));
                                value
                            })
                            .collect(),
                    );
                }
                summary
            })
            .collect();
        Ok(json!({"total":sources.len(), "sources":sources}))
    }
}

fn model_identifier(raw: &str, fallback: &str) -> String {
    let mut identifier = raw
        .chars()
        .map(|character| {
            if character.is_ascii_alphanumeric() || character == '_' {
                character
            } else {
                '_'
            }
        })
        .collect::<String>();
    if identifier.is_empty() || identifier.chars().all(|character| character == '_') {
        identifier = fallback.to_string();
    }
    identifier.truncate(64);
    identifier
}

fn unique_identifier(base: String, used: &mut HashSet<String>) -> String {
    if used.insert(base.clone()) {
        return base;
    }
    for suffix_number in 2..10_000 {
        let suffix = format!("_{suffix_number}");
        let mut candidate = base.clone();
        candidate.truncate(64usize.saturating_sub(suffix.len()));
        candidate.push_str(&suffix);
        if used.insert(candidate.clone()) {
            return candidate;
        }
    }
    unreachable!("identifier space exhausted")
}

fn required_string<'a>(args: &'a Value, key: &str) -> Result<&'a str, String> {
    args.get(key)
        .and_then(Value::as_str)
        .filter(|value| !value.trim().is_empty())
        .ok_or_else(|| format!("`{key}` must be a non-empty string"))
}

fn structured_json(value: Value) -> ToolResult {
    let rendered = serde_json::to_string_pretty(&value).unwrap_or_else(|_| value.to_string());
    ToolResult::text(rendered).with_structured(value)
}

fn dispatcher_annotations() -> ToolAnnotations {
    ToolAnnotations::new()
        .read_only(false)
        .destructive(true)
        .idempotent(false)
        .open_world(true)
}

struct McpGetToolTool {
    catalog: Arc<Catalog>,
}
#[async_trait]
impl Tool for McpGetToolTool {
    fn name(&self) -> &'static str {
        MCP_GET_TOOL
    }
    fn title(&self) -> Option<String> {
        Some("Inspect MCP sources and tools".into())
    }
    fn description(&self) -> String {
        format!(
            "List sources, or inspect name (source or source/tool). Set show_tools for schemas. {}",
            self.catalog.manifest_description()
        )
    }
    fn annotations(&self) -> Option<ToolAnnotations> {
        Some(crate::tool::read_only_annotations())
    }
    fn input_schema(&self) -> Value {
        json!({"type":"object","properties":{
        "name":{"type":"string","description":"Source id, or source/tool lookupName. Omit to list all sources."},
        "show_tools":{"type":"boolean","default":false,"description":"Include tool definitions for listed sources."}
    },"additionalProperties":false})
    }
    fn output_schema(&self) -> Option<Value> {
        Some(json!({"type":"object"}))
    }
    fn requires_project_root(&self) -> bool {
        false
    }
    async fn call(&self, args: Value, _config: &AppConfig, _session: &SessionState) -> ToolResult {
        let name = match args.get("name") {
            None => None,
            Some(Value::String(name)) if !name.trim().is_empty() => Some(name.as_str()),
            _ => return ToolResult::error("name must be a non-empty source id or source/tool"),
        };
        let show_tools = match args.get("show_tools") {
            None => false,
            Some(Value::Bool(value)) => *value,
            _ => return ToolResult::error("show_tools must be a boolean"),
        };
        match self.catalog.get(name, show_tools) {
            Ok(value) => structured_json(value),
            Err(error) => ToolResult::error(error),
        }
    }
}

fn catalog_arguments(
    args: &Value,
    tool: &McpTool,
    config: &crate::types::ArtifactIngressConfig,
) -> Result<Map<String, Value>, String> {
    let mut arguments = match args.get("arguments") {
        None | Some(Value::Null) => Map::new(),
        Some(Value::Object(arguments)) => arguments.clone(),
        Some(_) => return Err("`arguments` must be a JSON object".into()),
    };
    let declares_file = tool
        .meta
        .as_ref()
        .and_then(|meta| meta.0.get("openai/fileParams"))
        .and_then(Value::as_array)
        .is_some_and(|params| params.iter().any(|name| name.as_str() == Some("file")))
        && tool
            .input_schema
            .get("properties")
            .and_then(Value::as_object)
            .is_some_and(|props| props.contains_key("file"));
    if declares_file && arguments.contains_key("file") {
        return Err("Supply a native attachment in the top-level file parameter only.".into());
    }
    if let Some(file) = args.get("file").filter(|value| !value.is_null()) {
        if !declares_file || arguments.contains_key("file") || !config.enabled {
            return Err("The selected tool does not accept a native attachment.".into());
        }
        let parsed = crate::artifact_ingress::OpenAiFileParam::parse(file)
            .map_err(|_| "Invalid native attachment.")?;
        let url = parsed
            .validated_url()
            .map_err(|_| "Invalid native attachment.")?;
        crate::artifact_ingress::validate_download_url(&url, &config.allowed_hosts)
            .map_err(|_| "Invalid native attachment.")?;
        // Preserve the host-issued object byte-for-byte; never create a new URL
        // or fetch arbitrary content for the selected tool.
        arguments.insert("file".into(), file.clone());
    }
    Ok(arguments)
}

struct McpCallToolTool {
    catalog: Arc<Catalog>,
}

impl McpCallToolTool {
    async fn run(
        &self,
        args: Value,
        cancellation: Option<&CancellationToken>,
        config: &AppConfig,
        artifacts: Option<&ArtifactEgressStore>,
    ) -> ToolResult {
        let source_id = match required_string(&args, "source") {
            Ok(source) => source,
            Err(error) => return ToolResult::error(error),
        };
        let tool_id = match required_string(&args, "tool") {
            Ok(tool) => tool,
            Err(error) => return ToolResult::error(error),
        };
        let source = match self.catalog.source(source_id) {
            Ok(source) => source,
            Err(error) => return ToolResult::error(error),
        };
        let tool = match self.catalog.tool(source, tool_id) {
            Ok(tool) => tool,
            Err(error) => return ToolResult::error(error),
        };

        let arguments = match catalog_arguments(&args, &tool.raw, &config.artifact_ingress) {
            Ok(arguments) => arguments,
            Err(error) => return ToolResult::error(error),
        };
        let mut params = CallToolRequestParams::new(tool.raw.name.to_string());
        if !arguments.is_empty() {
            params = params.with_arguments(arguments);
        }

        forward_tool_call_with_artifacts(
            &source.peer,
            params,
            &source.raw_name,
            tool.raw.name.as_ref(),
            source.tool_timeout,
            cancellation,
            artifacts,
        )
        .await
    }
}

#[async_trait]
impl Tool for McpCallToolTool {
    fn name(&self) -> &'static str {
        MCP_CALL_TOOL
    }

    fn title(&self) -> Option<String> {
        Some("Call a transitive MCP tool".to_string())
    }

    fn description(&self) -> String {
        format!(
            "Call source/tool with arguments. Inspect its schema and effects with `{MCP_GET_TOOL}` first."
        )
    }

    fn annotations(&self) -> Option<ToolAnnotations> {
        Some(dispatcher_annotations())
    }

    fn input_schema(&self) -> Value {
        json!({
            "type": "object",
            "properties": {
                "source": {
                    "type": "string",
                    "description": format!("Model-visible source id returned by `{MCP_GET_TOOL}` .")
                },
                "tool": {
                    "type": "string",
                    "description": format!("Model-visible tool id returned by `{MCP_GET_TOOL}`.")
                },
                "arguments": {
                    "type": "object",
                    "description": format!("Arguments matching the selected tool's input schema from `{MCP_GET_TOOL}`.")
                }
            },
            "required": ["source", "tool"],
            "additionalProperties": false
        })
    }

    fn call_identity(&self, args: &Value) -> ToolCallIdentity {
        let source = args
            .get("source")
            .and_then(Value::as_str)
            .and_then(|source_id| self.catalog.source(source_id).ok());
        match source {
            Some(source) => {
                let tool = args
                    .get("tool")
                    .and_then(Value::as_str)
                    .and_then(|tool_id| self.catalog.tool(source, tool_id).ok())
                    .map(|tool| tool.raw.name.to_string());
                ToolCallIdentity::mcp(self.name(), source.raw_name.clone(), tool)
            }
            None => ToolCallIdentity::native(self.name()),
        }
    }

    fn fills_structured_content(&self) -> bool {
        false
    }

    fn requires_project_root(&self) -> bool {
        false
    }

    async fn call(&self, args: Value, config: &AppConfig, _session: &SessionState) -> ToolResult {
        self.run(args, None, config, None).await
    }

    async fn call_with_context(
        &self,
        args: Value,
        config: &AppConfig,
        _session: &SessionState,
        context: &ToolRequestContext,
    ) -> ToolResult {
        self.run(
            args,
            Some(&context.cancellation),
            config,
            Some(&context.artifact_egress),
        )
        .await
    }
}

pub(crate) fn build_catalog_tools(inputs: Vec<CatalogSourceInput>) -> Vec<Box<dyn Tool>> {
    if inputs.is_empty() {
        return Vec::new();
    }
    let catalog = Arc::new(Catalog::new(inputs));
    vec![
        Box::new(McpGetToolTool {
            catalog: catalog.clone(),
        }),
        Box::new(McpCallToolTool { catalog }),
    ]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn native_attachment_only_forwarded_to_declared_parameter() {
        let metadata: rmcp::model::MetaObject =
            serde_json::from_value(json!({"openai/fileParams":["file"]})).unwrap();
        let input = |declared| {
            if declared {
                json!({"properties":{"file":{"type":"object"}}})
            } else {
                json!({"properties":{}})
            }
        };
        let tool = |declared, meta| {
            let mut tool = McpTool::new(
                "upload",
                "fixture",
                Arc::new(input(declared).as_object().unwrap().clone()),
            );
            tool.meta = meta;
            tool
        };
        let config = crate::types::ArtifactIngressConfig::default();
        let file =
            json!({"download_url":"https://files.oaiusercontent.com/fixture","file_id":"fixture"});
        let args = json!({"arguments":{"source":"files","tool":"upload"},"file":file});
        let selected = tool(true, Some(metadata.clone()));
        let forwarded = catalog_arguments(&args, &selected, &config).unwrap();
        assert_eq!(forwarded["file"], file);
        assert_eq!(forwarded["tool"], "upload");
        assert!(catalog_arguments(&args, &tool(false, Some(metadata.clone())), &config).is_err());
        assert!(catalog_arguments(&args, &tool(true, None), &config).is_err());
        let nested = json!({"arguments":{"file":file}});
        assert!(catalog_arguments(&nested, &selected, &config).is_err());
        let forged = json!({"file":{"download_url":"https://127.0.0.1/owned","file_id":"fixture"}});
        assert!(catalog_arguments(&forged, &selected, &config).is_err());
        let mut both = args.clone();
        both["arguments"]["file"] = file;
        assert!(catalog_arguments(&both, &selected, &config).is_err());
    }

    #[test]
    fn identifiers_keep_raw_name_collisions_distinct() {
        let mut used = HashSet::new();
        let first = unique_identifier(model_identifier("a-b", "tool"), &mut used);
        let second = unique_identifier(model_identifier("a b", "tool"), &mut used);
        assert_eq!(first, "a_b");
        assert_eq!(second, "a_b_2");
    }
}
