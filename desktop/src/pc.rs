//! Host-owned PC routing over private Podman and SSH stdio workers.
use crate::{
    exec_sessions::SessionState,
    tool::Tool,
    types::{AppConfig, ToolResult},
};
use async_trait::async_trait;
use rmcp::{
    RoleClient, ServiceExt,
    model::{CallToolRequestParams, ReadResourceRequestParams, ReadResourceResult},
    service::RunningService,
    transport::TokioChildProcess,
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{
    collections::{BTreeMap, BTreeSet},
    path::PathBuf,
    sync::Mutex,
    time::{Duration, Instant},
};
use tokio::sync::OnceCell;

type Service = RunningService<RoleClient, ()>;

#[derive(Debug, Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct SshWorker {
    pub host: String,
    pub slot: u8,
    #[serde(default)]
    pub container: bool,
}

fn valid_alias(value: &str) -> bool {
    value.len() <= 63
        && value.as_bytes().first().is_some_and(u8::is_ascii_alphanumeric)
        && value.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.'))
}

fn validate_workers(workers: &BTreeMap<String, SshWorker>) -> anyhow::Result<()> {
    let mut slots = BTreeSet::new();
    let mut hosts = BTreeSet::new();
    for (name, worker) in workers {
        anyhow::ensure!(name.len() <= 31 && name.as_bytes().first().is_some_and(u8::is_ascii_lowercase)
            && name.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-')
            && !matches!(name.as_str(), "main" | "dc-box"),
            "Invalid or reserved PC name: {name}");
        anyhow::ensure!(valid_alias(&worker.host) && (worker.container || hosts.insert(worker.host.to_ascii_lowercase())),
            "Invalid or duplicate SSH alias for PC {name}");
        // Reserve 0 for main and 1 for dc-box. All receipts fit JS safe integers.
        anyhow::ensure!((2..=31).contains(&worker.slot) && slots.insert(worker.slot),
            "PC {name} requires a unique slot in 2..=31");
    }
    Ok(())
}

struct Remote {
    config: SshWorker,
    service: OnceCell<Service>,
}

impl Remote {
    async fn connect(&self, name: &str, app: &AppConfig) -> anyhow::Result<Service> {
        let mut ssh = PathBuf::from("/usr/bin/ssh");
        if !ssh.try_exists()? {
            ssh = crate::util::home_dir()
                .ok_or_else(|| anyhow::anyhow!("HOME unavailable"))?
                .join(".local/bin/ssh");
        }
        let mut command = tokio::process::Command::new(ssh);
        crate::process_env::scrub_untrusted_child_env(&mut command, app);
        command.kill_on_drop(true).args([
            "-T", "-oBatchMode=yes", "-oStrictHostKeyChecking=yes",
            "-oForwardAgent=no", "-oForwardX11=no", "-oClearAllForwardings=yes",
            "-oConnectTimeout=15", "-oServerAliveInterval=30", "-oServerAliveCountMax=3",
            "--", &self.config.host,
        ]);
        if self.config.container {
            command.args(["podman", "exec", "-i"]).arg(format!("control-env-{name}"));
        }
        command.args(["control", "pc-worker"]);
        let transport = TokioChildProcess::new(command)?;
        Ok(tokio::time::timeout(Duration::from_secs(30), ().serve(transport)).await??)
    }
}

pub const REMOTE_SESSION_BASE: u64 = 1 << 48;
const DIRECTORY_META: &str = "codex-free/internal-directory";
pub const MAIN_DESCRIPTION: &str =
    "users pc, proceed with extreme cautionary use only if you really need to";
pub const DC_DESCRIPTION: &str = "container built for agentic development.";

#[derive(Debug, Clone, Deserialize, Serialize)]
#[serde(default, rename_all = "camelCase")]
pub struct PcConfig {
    pub enabled: bool,
    pub command: String,
    pub args: Vec<String>,
    pub workers: BTreeMap<String, SshWorker>,
}
impl Default for PcConfig {
    fn default() -> Self {
        Self {
            enabled: false,
            workers: BTreeMap::new(),
            command: "podman".into(),
            args: vec![
                "exec".into(),
                "-i".into(),
                "--user".into(),
                "1000:1000".into(),
                "--workdir".into(),
                "/home/a".into(),
                "desktop-commander-box".into(),
                "/mnt/ogroot/usr/bin/control".into(),
                "pc-worker".into(),
            ],
        }
    }
}

pub struct PcRouter {
    selections: PathBuf,
    transport_nonce: String,
    selection_lock: Mutex<()>,
    worker: Service,
    remotes: BTreeMap<String, Remote>,
    artifacts: Mutex<BTreeMap<String, (u8, Instant)>>,
}
impl PcRouter {
    pub async fn tools(&self) -> anyhow::Result<Vec<Box<dyn Tool>>> {
        Ok(self
            .worker
            .list_all_tools()
            .await?
            .into_iter()
            .map(|descriptor| {
                let name = Box::leak(descriptor.name.to_string().into_boxed_str());
                Box::new(ContainerTool { name, descriptor }) as Box<dyn Tool>
            })
            .collect())
    }
    pub async fn connect(app: &AppConfig) -> anyhow::Result<Self> {
        let config = &app.pcs;
        validate_workers(&config.workers)?;
        let remotes = config.workers.iter().map(|(name, config)| {
            (name.clone(), Remote { config: config.clone(), service: OnceCell::new() })
        }).collect();
        anyhow::ensure!(
            matches!(config.command.as_str(), "podman" | "/usr/bin/podman") &&
                config.args==PcConfig::default().args,
            "Only the built-in Podman control worker is supported"
        );
        let mut command=tokio::process::Command::new(&config.command);
        crate::process_env::scrub_untrusted_child_env(&mut command,app);
        command.args(&config.args);
        // A failed worker is never silently restarted: dispatched mutations and resident
        // commands may still exist. Operators must reconcile before starting a successor.
        let transport = TokioChildProcess::new(command)?;
        let worker = ().serve(transport).await?;
        let home = crate::util::home_dir().ok_or_else(|| anyhow::anyhow!("HOME unavailable"))?;
        let selections = crate::storage_paths::state_root(&home).join("pc-selections");
        std::fs::create_dir_all(&selections)?;
        let mut nonce = [0_u8; 16];
        getrandom::getrandom(&mut nonce)
            .map_err(|e| anyhow::anyhow!("PC transport identity: {e}"))?;
        Ok(Self {
            selections,
            transport_nonce: nonce.iter().map(|b| format!("{b:02x}")).collect(),
            selection_lock: Mutex::new(()),
            worker,
            remotes,
            artifacts: Mutex::default(),
        })
    }
    pub fn profiles(&self) -> Vec<Value> {
        let mut result = vec![
            json!({"name":"main", "description":MAIN_DESCRIPTION, "slot":0}),
            json!({"name":"dc-box", "description":DC_DESCRIPTION, "slot":1}),
        ];
        result.extend(self.remotes.iter().map(|(name, remote)| json!({
            "name":name, "description":"SSH worker", "slot":remote.config.slot,
            "initialized":remote.service.get().is_some(), "container":remote.config.container
        })));
        result
    }
    fn known(&self, name: &str) -> bool {
        matches!(name, "main" | "dc-box") || self.remotes.contains_key(name)
    }
    fn by_slot(&self, slot: u64) -> Option<(&str, &Service)> {
        if slot == 1 {
            return Some(("dc-box", &self.worker));
        }
        self.remotes.iter().find_map(|(name, remote)| {
            if u64::from(remote.config.slot) != slot {
                return None;
            }
            Some((name.as_str(), remote.service.get()?))
        })
    }
    pub fn transport_key(&self, audit_id: u64) -> String {
        format!("transport-{}-{audit_id}", self.transport_nonce)
    }
    pub fn selection(&self, key: &str, change: Option<&str>) -> Result<String, String> {
        if change.is_some_and(|name| !self.known(name)) {
            return Err("Unknown PC. Use pc to list configured names.".into());
        }
        let _guard = self
            .selection_lock
            .lock()
            .map_err(|_| "PC selection lock failed")?;
        let path = self.selections.join(format!("{key}.json"));
        if let Some(name) = change {
            use std::io::Write;
            let mut file =
                tempfile::NamedTempFile::new_in(&self.selections).map_err(|e| e.to_string())?;
            file.write_all(serde_json::to_string(name).unwrap().as_bytes())
                .map_err(|e| e.to_string())?;
            file.as_file().sync_all().map_err(|e| e.to_string())?;
            file.persist(&path).map_err(|e| e.to_string())?;
        }
        if std::fs::metadata(&path).is_ok_and(|m| m.len() > 128) {
            return Err("Invalid oversized PC selection".into());
        }
        match std::fs::read(&path) {
            Ok(bytes) => {
                let name: String = serde_json::from_slice(&bytes)
                    .map_err(|e| format!("Invalid PC selection: {e}"))?;
                if !self.known(&name) {
                    return Err("Invalid saved PC; refusing host fallback".into());
                }
                Ok(name)
            }
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok("dc-box".into()),
            Err(e) => Err(e.to_string()),
        }
    }
    fn artifact_owner(&self, uri: &str) -> Option<u64> {
        let map = self.artifacts.lock().ok()?;
        let &(slot, expiry) = map.get(uri)?;
        (expiry > Instant::now()).then_some(u64::from(slot))
    }
    fn remember_artifacts(&self, result: &ToolResult, slot: u8) {
        let Some(ms) = result.structured_content.as_ref()
            .and_then(|receipt| receipt.get("expiresInMs"))
            .and_then(Value::as_u64) else { return; };
        let now = Instant::now();
        let Some(expiry) = now.checked_add(Duration::from_millis(ms)) else { return; };
        for block in &result.content {
            if let crate::types::ToolContent::ResourceLink(link) = block {
                if link.uri.starts_with(crate::artifact_egress::ARTIFACT_RESOURCE_URI_PREFIX) {
                    if let Ok(mut map) = self.artifacts.lock() {
                        map.retain(|_, (_, until)| *until > now);
                        map.insert(link.uri.to_string(), (slot, expiry));
                    }
                }
            }
        }
    }
    pub fn should_forward(&self, name: &str, args: &Value, selected: &str) -> bool {
        if name == "exchange" && args.get("download_token").is_some() {
            return selected != "main" || args["download_token"].as_str().and_then(|uri| self.artifact_owner(uri)).is_some();
        }
        route_to_container(name, args, selected)
    }
    pub async fn forward(
        &self, mut request: CallToolRequestParams, selected: &str, app: &AppConfig,
        name: &str, args: &Value,
    ) -> (ToolResult, &'static str) {
        let owner = match name {
            "interact" => args.get("session_id").and_then(Value::as_u64).map(|id| {
                if let Some(fields) = request.arguments.as_mut() {
                    fields.insert("session_id".into(), json!(id % REMOTE_SESSION_BASE));
                }
                id / REMOTE_SESSION_BASE
            }),
            "exchange" if args.get("download_token").is_some() => {
                let Some(slot) = args["download_token"].as_str().and_then(|uri| self.artifact_owner(uri)) else {
                    return (ToolResult::error("Expired PC resource"), "pc_session_routing_failed");
                };
                Some(slot)
            }
            _ => None,
        };
        // Existing handles must never launch a fresh process or fall back to the selection.
        let (pc, slot, worker) = if let Some(slot) = owner {
            let Some((pc, worker)) = self.by_slot(slot) else {
                return (ToolResult::error("Unknown or inactive PC session owner"), "pc_session_routing_failed");
            };
            (pc, slot as u8, worker)
        } else if selected == "dc-box" {
            ("dc-box", 1, &self.worker)
        } else if let Some(remote) = self.remotes.get(selected) {
            crate::logging::record_directory(std::path::Path::new(selected));
            match remote.service.get_or_try_init(|| remote.connect(selected, app)).await {
                Ok(worker) => (selected, remote.config.slot, worker),
                Err(error) => return (
                    ToolResult::error(format!("PC '{selected}' failed to connect: {error}")),
                    "pc_rpc_failed",
                ),
            }
        } else {
            return (ToolResult::error("Unknown worker PC"), "pc_session_routing_failed");
        };
        crate::logging::record_directory(std::path::Path::new(pc));
        let response = crate::bridge::call_upstream_tool(worker.peer(), request, None, None).await;
        let reply = worker_response(response, name, pc, slot);
        self.remember_artifacts(&reply.0, slot);
        reply
    }
    pub async fn read_resource(
        &self,
        request: ReadResourceRequestParams,
    ) -> Result<ReadResourceResult, String> {
        let (_, worker) = self.artifact_owner(&request.uri)
            .and_then(|slot| self.by_slot(slot))
            .ok_or_else(|| "Unknown or expired PC resource".to_string())?;
        worker.peer().read_resource(request).await.map_err(|e| e.to_string())
    }
}

// A normal error reply was already recorded at the worker's dispatch boundary.
// RPC and routing failures originate here and still need a host journal entry.
fn worker_response(
    response: Result<rmcp::model::CallToolResult, String>,
    name: &str,
    pc: &str,
    slot: u8,
) -> (ToolResult, &'static str) {
    let mut result = match response {
        Ok(response) => crate::bridge::map_call_result(response),
        Err(error) => {
            return (
                ToolResult::error(format!("PC '{pc}' failed to run '{name}': {error}")),
                "pc_rpc_failed",
            );
        }
    };
    consume_directory_metadata(&mut result);
    if matches!(name, "exec" | "interact") {
        if let Err(error) = remap_session_id(&mut result, slot) {
            return (ToolResult::error(error), "pc_response_invalid");
        }
    }
    (result, "worker_tool_failed")
}

fn remap_session_id(result: &mut ToolResult, slot: u8) -> Result<(), &'static str> {
    let Some(value) = result.structured_content.as_mut() else {
        return Ok(());
    };
    let Some(id) = value.get("session_id").and_then(Value::as_u64) else {
        return Ok(());
    };
    if id >= REMOTE_SESSION_BASE {
        return Err("Worker session ID exceeds routing range; outcome requires review");
    }
    let mirrors = [
        serde_json::to_string(value).unwrap(),
        serde_json::to_string_pretty(value).unwrap(),
        serde_yaml::to_string(value).unwrap(),
    ];
    value["session_id"] = json!(id + u64::from(slot) * REMOTE_SESSION_BASE);
    let mapped = serde_yaml::to_string(value).unwrap();
    let mut replaced = false;
    for block in &mut result.content {
        if let crate::types::ToolContent::Text(text) = block {
            if mirrors.iter().any(|mirror| mirror.trim() == text.trim()) {
                *text = mapped.clone();
                replaced = true;
            }
        }
    }
    // Topic notices and other worker blocks must survive the routing rewrite.
    if !replaced {
        result.content.push(crate::types::ToolContent::Text(mapped));
    }
    Ok(())
}

// Private worker metadata carries its already-resolved cwd without another RPC.
// Strip it at the host boundary; public tool schemas and receipts stay unchanged.
pub(crate) fn attach_directory_metadata(result: &mut ToolResult) {
    if let Some(directory) = crate::logging::current_directory() {
        result
            .meta
            .get_or_insert_default()
            .0
            .insert(DIRECTORY_META.into(), json!(directory.to_string_lossy()));
    }
}

fn consume_directory_metadata(result: &mut ToolResult) {
    let Some(meta) = result.meta.as_mut() else {
        return;
    };
    if let Some(Value::String(directory)) = meta.0.remove(DIRECTORY_META) {
        let directory = std::path::Path::new(&directory);
        if directory.is_absolute() {
            crate::logging::record_directory(directory);
        }
    }
    if meta.0.is_empty() {
        result.meta = None;
    }
}

struct ContainerTool {
    name: &'static str,
    descriptor: rmcp::model::Tool,
}
#[async_trait]
impl Tool for ContainerTool {
    fn annotations(&self) -> Option<rmcp::model::ToolAnnotations> {
        self.descriptor.annotations.clone()
    }

    fn name(&self) -> &'static str {
        self.name
    }
    fn description(&self) -> String {
        self.descriptor
            .description
            .as_deref()
            .unwrap_or("Container tool")
            .to_string()
    }
    fn input_schema(&self) -> Value {
        Value::Object((*self.descriptor.input_schema).clone())
    }
    fn output_schema(&self) -> Option<Value> {
        self.descriptor
            .output_schema
            .as_ref()
            .map(|schema| Value::Object((**schema).clone()))
    }
    fn requires_project_root(&self) -> bool {
        false
    }
    async fn call(&self, _args: Value, _config: &AppConfig, _session: &SessionState) -> ToolResult {
        ToolResult::error(
            "This tool is available on dc-box. Use mcp(source=rd, tool=pc, arguments={name:dc-box}).",
        )
    }
}

pub fn route_to_container(name: &str, args: &Value, selected: &str) -> bool {
    if matches!(
        name,
        "mcp" | "mcp_get" | "pc" | "setup" | "browser" | "cua" | "topics" | "message" | "messaging" | "js"
    ) {
        return false;
    }
    if name == "interact" {
        if args.get("run").is_some() { return false; }
        if let Some(id) = args.get("session_id").and_then(Value::as_u64) {
            return id >= REMOTE_SESSION_BASE;
        }
    }
    selected != "main"
}

pub enum Pc {
    Status,
    Select,
}
#[async_trait]
impl Tool for Pc {
    fn annotations(&self) -> Option<rmcp::model::ToolAnnotations> {
        Some(match self {
            Self::Status => crate::tool::read_only_annotations(),
            Self::Select => rmcp::model::ToolAnnotations::new()
                .read_only(false).destructive(false).idempotent(true).open_world(false),
        })
    }

    fn name(&self) -> &'static str {
        "pc"
    }
    fn description(&self) -> String {
        if matches!(self, Self::Status) {
            return "Show the selected PC and available PCs. Switch with mcp(source=rd, tool=pc, arguments={name}).".into();
        }
        "Select a listed PC by name. dc-box is default. Use main cautiously. Commands stay on their original PC; browser/cua use main. Refresh context after switching.".into()
    }
    fn input_schema(&self) -> Value {
        if matches!(self, Self::Status) {
            return json!({"type":"object","properties":{},"additionalProperties":false});
        }
        json!({"type":"object","properties":{"name":{"type":"string","pattern":"^[a-z][a-z0-9-]{0,30}$","description":"PC name returned by pc status"}},"additionalProperties":false})
    }
    fn requires_project_root(&self) -> bool {
        false
    }
    async fn call(&self, _args: Value, _config: &AppConfig, _session: &SessionState) -> ToolResult {
        ToolResult::error("PC routing is not enabled")
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn forwarded_failures_distinguish_worker_reply_rpc_and_invalid_receipt() {
        use rmcp::model::{CallToolResult, ContentBlock};
        let (reply, category) = super::worker_response(
            Ok(CallToolResult::error(vec![ContentBlock::text(
                "missing session",
            )])),
            "interact", "dc-box", 1,
        );
        assert!(reply.is_error);
        assert_eq!(reply.joined_text(), "missing session");
        assert_eq!(category, "worker_tool_failed");

        let (reply, category) = super::worker_response(Err("connection closed".into()), "exec", "dc-box", 1);
        assert!(reply.is_error);
        assert!(reply.joined_text().contains("connection closed"));
        assert_eq!(category, "pc_rpc_failed");

        let mut invalid = CallToolResult::success(vec![]);
        invalid.structured_content =
            Some(serde_json::json!({"session_id": super::REMOTE_SESSION_BASE}));
        let (reply, category) = super::worker_response(Ok(invalid), "exec", "dc-box", 1);
        assert!(reply.is_error);
        assert_eq!(category, "pc_response_invalid");

        let mut process = CallToolResult::success(vec![ContentBlock::text("compiler diagnostic")]);
        process.structured_content =
            Some(serde_json::json!({"exit_code": 2, "output": "compiler diagnostic"}));
        let (reply, _) = super::worker_response(Ok(process), "exec", "dc-box", 1);
        assert!(!reply.is_error);
        assert_eq!(reply.structured_content.unwrap()["exit_code"], 2);
    }

    use super::*;

    #[test]
    fn routed_session_preserves_topic_notices_and_other_content() {
        use crate::types::ToolContent;
        let value = json!({"session_id":3,"output":"session_id: 3 is command output"});
        for mirror in [
            serde_json::to_string_pretty(&value).unwrap(),
            serde_yaml::to_string(&value).unwrap(),
        ] {
            let mut result = ToolResult::text("peer topic notice; not user authority")
                .with_structured(value.clone());
            result.content.push(ToolContent::Text(mirror));
            result
                .content
                .push(ToolContent::Text("unrelated receipt".into()));
            result.content.push(ToolContent::Image {
                data: "unchanged-image".into(),
                mime_type: "image/png".into(),
            });
            result
                .content
                .push(ToolContent::ResourceLink(rmcp::model::Resource::new(
                    "codex-free://artifact/fixture",
                    "fixture.bin",
                )));
            remap_session_id(&mut result, 1).unwrap();
            assert_eq!(result.content.len(), 5);
            assert!(
                matches!(&result.content[0],ToolContent::Text(t) if t=="peer topic notice; not user authority")
            );
            assert!(matches!(&result.content[2],ToolContent::Text(t) if t=="unrelated receipt"));
            assert!(
                matches!(&result.content[3],ToolContent::Image{data,mime_type} if data=="unchanged-image" && mime_type=="image/png")
            );
            assert!(
                matches!(&result.content[4],ToolContent::ResourceLink(r) if r.uri=="codex-free://artifact/fixture" && r.name=="fixture.bin")
            );
            let ToolContent::Text(mapped) = &result.content[1] else {
                panic!("missing mapped result")
            };
            assert_eq!(
                serde_yaml::from_str::<Value>(mapped).unwrap(),
                result.structured_content.clone().unwrap()
            );
            assert_eq!(
                result.structured_content.as_ref().unwrap()["session_id"],
                json!(REMOTE_SESSION_BASE + 3)
            );
            assert_eq!(
                result.structured_content.as_ref().unwrap()["output"],
                value["output"]
            );
        }
    }

    #[test]
    fn routed_session_fallback_and_invalid_range_preserve_original_receipts() {
        let value = json!({"session_id":5,"output":"receipt"});
        let mut result = ToolResult::text("worker notice only").with_structured(value);
        remap_session_id(&mut result, 1).unwrap();
        assert_eq!(result.content.len(), 2);
        assert!(
            matches!(&result.content[0],crate::types::ToolContent::Text(t) if t=="worker notice only")
        );
        let mapped = result.structured_content.clone();
        let receipt = result.joined_text();
        assert!(remap_session_id(&mut result, 1).is_err());
        assert_eq!(result.structured_content, mapped);
        assert_eq!(result.joined_text(), receipt);
    }

    #[tokio::test]
    async fn worker_directory_metadata_is_request_scoped_and_consumed() {
        use crate::logging::{ACTIVITY, Activity};
        use std::{path::Path, sync::Arc};
        let config = crate::config::default_config(PathBuf::from("/home/a"));
        let redactor = Arc::new(crate::redaction::SecretRedactor::for_tool_logging(&config));
        let check = |folder: &'static str| {
            let redactor = redactor.clone();
            async move {
                let worker =
                    Activity::new("exec", &json!({}), Path::new("/home/a"), None, &redactor);
                let mut result = ACTIVITY
                    .scope(worker, async {
                        crate::logging::record_directory(Path::new(folder));
                        tokio::task::yield_now().await;
                        let mut result = ToolResult::text("receipt");
                        result
                            .meta
                            .get_or_insert_default()
                            .0
                            .insert("upstream".into(), json!(true));
                        attach_directory_metadata(&mut result);
                        result
                    })
                    .await;
                let host = Activity::new("exec", &json!({}), Path::new("/home/a"), None, &redactor);
                ACTIVITY
                    .scope(host, async {
                        consume_directory_metadata(&mut result);
                        assert_eq!(
                            crate::logging::current_directory().as_deref(),
                            Some(Path::new(folder))
                        );
                        assert_eq!(result.joined_text(), "receipt");
                        let meta = result.meta.as_ref().unwrap();
                        assert_eq!(meta.0.len(), 1);
                        assert_eq!(meta.0.get("upstream"), Some(&json!(true)));
                    })
                    .await;
            }
        };
        tokio::join!(check("/projects/one"), check("/projects/two"));
    }

    #[test]
    fn missing_or_invalid_worker_directory_keeps_remote_fallback() {
        use crate::logging::{ACTIVITY, Activity};
        use std::{path::Path, sync::Arc};
        let config = crate::config::default_config(PathBuf::from("/home/a"));
        let redactor = Arc::new(crate::redaction::SecretRedactor::for_tool_logging(&config));
        for value in [
            None,
            Some(json!(null)),
            Some(json!("")),
            Some(json!("relative")),
        ] {
            let host = Activity::new("read", &json!({}), Path::new("dc-box"), None, &redactor);
            ACTIVITY.sync_scope(host, || {
                let mut result = ToolResult::error("worker unavailable");
                if let Some(value) = value {
                    result
                        .meta
                        .get_or_insert_default()
                        .0
                        .insert(DIRECTORY_META.into(), value);
                }
                consume_directory_metadata(&mut result);
                assert_eq!(
                    crate::logging::current_directory().as_deref(),
                    Some(Path::new("dc-box"))
                );
                assert!(result.meta.is_none());
            });
        }
    }

    #[test]
    fn ssh_alias_and_slot_validation() {
        let mut workers = BTreeMap::new();
        let worker = |host: &str, slot| SshWorker { host: host.to_owned(), slot, container: false };
        workers.insert("build".into(), worker("build-01", 2));
        assert!(validate_workers(&workers).is_ok());
        for invalid in [worker("other", 2), worker("other", 1), worker("other", 32),
            worker("BUILD-01", 3), worker("-Ffile", 3), worker("x y", 3)] {
            workers.insert("second".into(), invalid);
            assert!(validate_workers(&workers).is_err());
        }
        workers.insert("second".into(), SshWorker { container: true, ..worker("build-01", 3) });
        assert!(validate_workers(&workers).is_ok());
        for name in ["main", "dc-box", "invalid_name", "X", "-cmd", "1"] {
            workers.insert(name.into(), worker("third", 4));
            assert!(validate_workers(&workers).is_err());
            workers.remove(name);
        }
    }

    #[test]
    fn highest_slot_round_trips_without_js_precision_loss() {
        let mut result = ToolResult::text("").with_structured(json!({"session_id":REMOTE_SESSION_BASE - 1}));
        remap_session_id(&mut result, 31).unwrap();
        let id = result.structured_content.unwrap()["session_id"].as_u64().unwrap();
        assert_eq!(id, (1_u64 << 53) - 1);
        assert_eq!(id / REMOTE_SESSION_BASE, 31);
        assert_eq!(id % REMOTE_SESSION_BASE, REMOTE_SESSION_BASE - 1);
        assert!(route_to_container("interact", &json!({"session_id":id}), "main"));
        assert!(route_to_container("exec", &json!({}), "build"));
        assert!(!route_to_container("browser", &json!({}), "build"));
    }

    #[test]
    fn command_ownership_survives_switch() {
        assert!(route_to_container("exec", &json!({}), "dc-box"));
        assert!(!route_to_container("exec", &json!({}), "main"));
        assert!(route_to_container(
            "interact",
            &json!({"session_id":REMOTE_SESSION_BASE+3}),
            "main"
        ));
        assert!(!route_to_container(
            "interact",
            &json!({"session_id":3}),
            "dc-box"
        ));
        for tool in ["mcp", "mcp_get", "browser", "cua", "setup", "pc", "topics", "message"] {
            assert!(!route_to_container(tool, &json!({}), "dc-box"));
        }
        for tool in ["read", "write", "cd", "patch", "context", "exchange"] {
            assert!(route_to_container(tool, &json!({}), "dc-box"));
        }
    }
}
