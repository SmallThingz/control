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
    #[cfg(target_os = "linux")]
    linked: crate::linked_transfer::TransferManager,
}
impl Exchange {
    pub fn new(max_downloads: usize) -> Self {
        Self {
            ingress: ImportHostFile::new(max_downloads),
            #[cfg(target_os = "linux")]
            linked: Default::default(),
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
#[cfg(target_os = "linux")]
#[derive(serde::Deserialize)]
#[serde(tag = "direction", rename_all = "snake_case", deny_unknown_fields)]
enum LinkedRequest {
    LinkedDeviceRoster {},
    LinkedDeviceReview {
        owner: String,
        account: String,
        device: String,
    },
    RdToLinkedDevice {
        path: String,
        bytes: u64,
        sha256: String,
        reviewed_offer: crate::linked_transfer::ReviewedOffer,
    },
    LinkedTransferStatus {
        owner: String,
        account: String,
        device: String,
        offer_id: String,
    },
    LinkedTransferCancel {
        owner: String,
        account: String,
        device: String,
        offer_id: String,
    },
}
#[cfg(target_os = "linux")]
fn is_linked_direction(args: &Value) -> bool {
    matches!(
        args["direction"].as_str(),
        Some(
            "linked_device_roster"
                | "linked_device_review"
                | "rd_to_linked_device"
                | "linked_transfer_status"
                | "linked_transfer_cancel"
        )
    )
}
#[cfg(target_os = "linux")]
impl Exchange {
    fn linked_observation(value: crate::linked_transfer::DirectObservation) -> ToolResult {
        use crate::linked_transfer::{DirectObservation, Phase};
        match value {
            DirectObservation::Retained {
                offer_id,
                cancellation_requested,
                cancellation_dispatched,
                receipt,
            } => {
                let message = if receipt
                    .as_ref()
                    .is_some_and(|r| r.status == Phase::Completed)
                {
                    "Receiver save observed; awaiting original provider actor retirement."
                } else if cancellation_requested {
                    "Original provider cancellation requested. Check the same offer status."
                } else {
                    "Original native transfer retained; receiver must accept and save."
                };
                ToolResult::text(message).with_structured(json!({"offer_id":offer_id,"provider_actor_retained":true,
                    "cancellation_requested":cancellation_requested,"cancellation_dispatched":cancellation_dispatched,
                    "receipt":receipt,"durable_final_verified":false}))
            }
            DirectObservation::Durable(receipt) => {
                let message = match receipt.status {
                    Phase::Completed => "Receiver saved the exact file; original transfer retired.",
                    Phase::ReceiverSavedCleanupPending => {
                        "Receiver saved the file; local cleanup pending."
                    }
                    Phase::LocalStoppedRemoteUnconfirmed => {
                        "Original local transfer stopped; remote save not confirmed."
                    }
                    _ => "Original transfer unresolved. Do not resend automatically.",
                };
                ToolResult::text(message).with_structured(
                    json!({"offer_id":receipt.offer_id,"provider_actor_retained":false,
                    "receipt":receipt,"durable_final_verified":true}),
                )
            }
        }
    }
    async fn linked_request(
        &self,
        args: Value,
        config: &AppConfig,
        context: &ToolRequestContext,
    ) -> ToolResult {
        use crate::{
            artifact_egress::open_linked_transfer_source,
            linked_transfer::{IntentStore, OwnerDevice, Submission},
        };
        // The outer existing RD tool router supplies the authenticated, stable
        // conversation. A generic or missing conversation cannot acquire a
        // persistent transfer identity or observe/cancel another actor.
        let Some(conversation) = context
            .conversation
            .as_ref()
            .map(|value| value.stable_key())
        else {
            return ToolResult::error("Linked transfers require an authorized conversation");
        };
        if context.cancellation.is_cancelled() {
            return ToolResult::error("Linked transfer request cancelled");
        }
        let request: LinkedRequest = match serde_json::from_value(args) {
            Ok(request) => request,
            Err(_) => return ToolResult::error("Invalid linked transfer request"),
        };
        // Existing admitted status/cancellation remains available to settle an
        // original offer even if new outgoing file exports are later disabled.
        if !config.artifact_egress.enabled
            && !matches!(
                &request,
                LinkedRequest::LinkedTransferStatus { .. }
                    | LinkedRequest::LinkedTransferCancel { .. }
            )
        {
            return ToolResult::error("File export disabled");
        }
        let selected = |owner, account, device| OwnerDevice {
            owner,
            account,
            device,
        };
        match request {
            LinkedRequest::LinkedDeviceRoster {} => match self.linked.roster(conversation).await {
                Ok(roster) => ToolResult::text("Linked device targets").with_structured(roster),
                Err(error) => ToolResult::error(error),
            },
            LinkedRequest::LinkedDeviceReview {
                owner,
                account,
                device,
            } => {
                let target = selected(owner, account, device);
                match self.linked.review(conversation, &target).await {
                    Ok(review) => ToolResult::text(
                        "Reviewed linked device. Keep this original offer ID before sending.",
                    )
                    .with_structured(json!({"reviewed_offer":review})),
                    Err(error) => ToolResult::error(error),
                }
            }
            LinkedRequest::RdToLinkedDevice {
                path,
                bytes,
                sha256,
                reviewed_offer,
            } => {
                let target = selected(
                    reviewed_offer.selection.owner.clone(),
                    reviewed_offer.selection.account.clone(),
                    reviewed_offer.selection.device.clone(),
                );
                if let Err(error) = reviewed_offer.selection.validate(&target) {
                    return ToolResult::error(error);
                }
                let work_dir = config.work_dir.clone();
                let policy = config.artifact_egress.clone();
                let cancellation = context.cancellation.clone();
                let Some(home) = crate::util::home_dir() else {
                    return ToolResult::error("Private original transfer state unavailable");
                };
                let root = crate::storage_paths::state_root(&home);
                let opened = tokio::task::spawn_blocking(move || {
                    let source = open_linked_transfer_source(
                        &work_dir,
                        &path,
                        bytes,
                        &sha256,
                        &policy,
                        &cancellation,
                    )
                    .map_err(|error| error.to_string())?;
                    let store = IntentStore::open(&root).map_err(str::to_owned)?;
                    Ok::<_, String>((source, store))
                })
                .await;
                let (source, store) = match opened {
                    Ok(Ok(value)) => value,
                    Ok(Err(error)) => return ToolResult::error(error),
                    Err(_) => return ToolResult::error("Selected native file unavailable"),
                };
                if context.cancellation.is_cancelled() {
                    return ToolResult::error(
                        "Linked transfer request cancelled before submission",
                    );
                }
                match self.linked.send(&store,conversation,&target,&reviewed_offer,source,config.artifact_egress.max_references,config.artifact_egress.max_cached_bytes).await{
                    Ok(Submission::Observed{observation,..})=>Self::linked_observation(observation),
                    Ok(Submission::NotAdmitted{original,error})=>ToolResult::text(format!("Original offer not admitted: {error}. Use a fresh review only if you intend a new transfer.")).with_structured(json!({"offer_id":original.offer_id,"status":"not_admitted","error":error})),
                    Ok(Submission::Unknown{original,error})=>ToolResult::text(format!("Original transfer admission unresolved: {error}. Do not resend; check this same offer ID.")).with_structured(json!({"offer_id":original.offer_id,"status":"unresolved","error":error})),
                    Err(error)=>ToolResult::error(error),
                }
            }
            LinkedRequest::LinkedTransferStatus {
                owner,
                account,
                device,
                offer_id,
            } => {
                let target = selected(owner, account, device);
                // The lazy loader is not invoked for retained active status;
                // no per-progress filesystem probe or helper process.
                let load = |id: &str, scope: &str| {
                    let home =
                        crate::util::home_dir().ok_or("Original transfer state unavailable")?;
                    IntentStore::open_existing(&crate::storage_paths::state_root(&home))?
                        .load(id, Some(scope))
                };
                match self
                    .linked
                    .observe(load, &offer_id, conversation, &target)
                    .await
                {
                    Ok(observation) => Self::linked_observation(observation),
                    Err(error) => ToolResult::error(error),
                }
            }
            LinkedRequest::LinkedTransferCancel {
                owner,
                account,
                device,
                offer_id,
            } => {
                let target = selected(owner, account, device);
                match self.linked.cancel(&offer_id, conversation, &target).await {
                    Ok(observation) => Self::linked_observation(observation),
                    Err(error) => ToolResult::error(error),
                }
            }
        }
    }
}

#[async_trait]
impl Tool for Exchange {
    fn name(&self) -> &'static str {
        "exchange"
    }
    fn description(&self) -> String {
        let base = "Transfer files: workspace_to_rd requires a native attachment and new path; rd_to_workspace returns a temporary resource link. To read bytes, repeat rd_to_workspace with download_token set to the private link URI, offset 0 and no path. Decode each structured base64 page, advance to next_offset until eof, and verify bytes and sha256.";
        #[cfg(target_os = "linux")]
        return format!(
            "{base} For private linked-device send, use linked_device_roster, linked_device_review, then rd_to_linked_device on that same selected PC with the original reviewed_offer, exact path, size and SHA-256; the receiver must accept and save. Observe linked_transfer_status or request linked_transfer_cancel for the same original ID. Never auto-retry an uncertain original."
        );
        #[cfg(not(target_os = "linux"))]
        return base.into();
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
        #[cfg(target_os = "linux")]
        {
            schema["properties"]["direction"]["enum"] = json!([
                "workspace_to_rd",
                "rd_to_workspace",
                "linked_device_roster",
                "linked_device_review",
                "rd_to_linked_device",
                "linked_transfer_status",
                "linked_transfer_cancel"
            ]);
            let hex64 = json!({"type":"string","pattern":"^[0-9a-f]{64}$"});
            let hex32 = json!({"type":"string","pattern":"^[0-9a-f]{32}$"});
            for name in ["owner", "account", "device", "sha256"] {
                schema["properties"][name] = hex64.clone();
            }
            schema["properties"]["bytes"] = json!({"type":"integer","minimum":0,"description":"Exact selected regular file size."});
            schema["properties"]["offer_id"] = hex32.clone();
            schema["properties"]["reviewed_offer"] = json!({"type":"object","properties":{"offer_id":hex32,"selection":{"type":"object","properties":{"owner":hex64.clone(),"account":hex64.clone(),"device":hex64.clone(),"review":hex64},"required":["owner","account","device","review"],"additionalProperties":false}},"required":["offer_id","selection"],"additionalProperties":false});
            schema["oneOf"] = json!([
                {"properties":{"direction":{"const":"workspace_to_rd"}},"required":["path"]},
                {"properties":{"direction":{"const":"rd_to_workspace"}},"required":["path"]},
                {"properties":{"direction":{"const":"rd_to_workspace"}},"required":["download_token","offset"]},
                {"properties":{"direction":{"const":"linked_device_roster"}}},
                {"properties":{"direction":{"const":"linked_device_review"}},"required":["owner","account","device"]},
                {"properties":{"direction":{"const":"rd_to_linked_device"}},"required":["path","bytes","sha256","reviewed_offer"]},
                {"properties":{"direction":{"const":"linked_transfer_status"}},"required":["owner","account","device","offer_id"]},
                {"properties":{"direction":{"const":"linked_transfer_cancel"}},"required":["owner","account","device","offer_id"]}
            ]);
        }
        schema
    }
    fn meta(&self) -> Option<MetaObject> {
        Some(serde_json::from_value(json!({"openai/fileParams":["file"]})).unwrap())
    }
    fn annotations(&self) -> Option<ToolAnnotations> {
        self.ingress.annotations()
    }
    fn requires_project_root_for(&self, args: &Value) -> bool {
        #[cfg(target_os = "linux")]
        if matches!(
            args["direction"].as_str(),
            Some(
                "linked_device_roster"
                    | "linked_device_review"
                    | "linked_transfer_status"
                    | "linked_transfer_cancel"
            )
        ) {
            return false;
        }
        self.requires_project_root()
    }
    fn may_modify_project(&self) -> bool {
        true
    }
    fn fills_structured_content(&self) -> bool {
        false
    }
    async fn call(&self, args: Value, config: &AppConfig, session: &SessionState) -> ToolResult {
        #[cfg(target_os = "linux")]
        if is_linked_direction(&args) {
            return ToolResult::error("Linked transfers require an authorized conversation");
        }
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
        #[cfg(target_os = "linux")]
        if is_linked_direction(&args) {
            return self.linked_request(args, config, context).await;
        }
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

#[cfg(all(test, target_os = "linux"))]
mod linked_exchange_tests {
    use super::*;
    #[test]
    fn metadata_root_bypass_is_exact_and_unknown_fields_denied() {
        let tool = Exchange::new(1);
        for dir in [
            "linked_device_roster",
            "linked_device_review",
            "linked_transfer_status",
            "linked_transfer_cancel",
        ] {
            assert!(!tool.requires_project_root_for(&json!({"direction":dir})));
            assert!(
                serde_json::from_value::<LinkedRequest>(
                    json!({"direction":dir,"path":"unexpected","file":"unexpected"})
                )
                .is_err()
            );
        }
        for dir in [
            "rd_to_linked_device",
            "rd_to_workspace",
            "workspace_to_rd",
            "unknown",
        ] {
            assert!(tool.requires_project_root_for(&json!({"direction":dir})));
        }
        assert!(
            serde_json::from_value::<LinkedRequest>(json!({"direction":"linked_device_roster"}))
                .is_ok()
        );
        assert!(
            serde_json::from_value::<LinkedRequest>(
                json!({"direction":"linked_device_roster","url":"https://example.invalid"})
            )
            .is_err()
        );
    }
}
