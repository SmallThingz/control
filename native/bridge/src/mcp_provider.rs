use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

const MAX_JSON_BYTES: usize = 16 * 1024;
const MAX_CURSOR_BYTES: usize = 4096;

#[derive(Clone, Copy, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum ProviderOperation {
    Providers,
    Discover,
    RequestEnable,
    Tools,
    Call,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
pub enum ProviderRequest {
    Providers {},
    Discover {},
    RequestEnable {
        provider: String,
    },
    Tools {
        provider: String,
        route_ref: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        cursor: Option<String>,
    },
    Call {
        provider: String,
        route_ref: String,
        tool: String,
        #[serde(default)]
        arguments: Map<String, Value>,
    },
}

impl ProviderRequest {
    fn operation(&self) -> ProviderOperation {
        match self {
            Self::Providers {} => ProviderOperation::Providers,
            Self::Discover {} => ProviderOperation::Discover,
            Self::RequestEnable { .. } => ProviderOperation::RequestEnable,
            Self::Tools { .. } => ProviderOperation::Tools,
            Self::Call { .. } => ProviderOperation::Call,
        }
    }

    pub(crate) fn valid(&self) -> bool {
        bounded_json(self)
            && match self {
                Self::Providers {} | Self::Discover {} => true,
                Self::RequestEnable { provider } => valid_provider(provider),
                Self::Tools {
                    provider,
                    route_ref,
                    cursor,
                } => {
                    valid_provider(provider)
                        && valid_route(route_ref)
                        && cursor.as_deref().is_none_or(valid_cursor)
                }
                Self::Call {
                    provider,
                    route_ref,
                    tool,
                    ..
                } => valid_provider(provider) && valid_route(route_ref) && valid_tool_name(tool),
            }
    }
}

#[derive(Clone, Deserialize, PartialEq, Serialize)]
#[serde(tag = "status", rename_all = "snake_case", deny_unknown_fields)]
pub enum ProviderResult {
    Ok {
        op: ProviderOperation,
        value: Map<String, Value>,
    },
    Error {
        op: ProviderOperation,
        error: ProviderError,
    },
}

#[derive(Clone, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum ProviderError {
    InvalidRequest,
    ProviderDisabled,
    ProviderDenied,
    ProviderChanged,
    ProviderUnavailable,
    ProviderProtocolError,
    ProviderRejected,
    ProviderForbidden,
    ProviderResultTooLarge,
    ProviderConsentInApp,
}

impl ProviderResult {
    pub(crate) fn valid(&self, request: &ProviderRequest) -> bool {
        bounded_json(self)
            && match self {
                Self::Ok { op, value } if *op == request.operation() => match op {
                    ProviderOperation::Providers => valid_providers(value),
                    ProviderOperation::Discover => valid_catalog(value),
                    ProviderOperation::RequestEnable => match request {
                        ProviderRequest::RequestEnable { provider } => {
                            value.len() == 2
                                && value.get("provider").and_then(Value::as_str) == Some(provider)
                                && value.get("enabled").and_then(Value::as_bool) == Some(true)
                        }
                        _ => false,
                    },
                    ProviderOperation::Tools => valid_tools(value),
                    ProviderOperation::Call => valid_call(value),
                },
                Self::Error { op, .. } => *op == request.operation(),
                _ => false,
            }
    }
}

fn bounded_json(value: &impl Serialize) -> bool {
    serde_json::to_vec(value).is_ok_and(|encoded| encoded.len() <= MAX_JSON_BYTES)
}

fn valid_provider(id: &str) -> bool {
    id.len() <= 512
        && id.split_once('/').is_some_and(|(package, service)| {
            !package.is_empty() && !service.is_empty() && !service.contains('/')
        })
        && id.chars().all(|ch| !ch.is_control() && !ch.is_whitespace())
}

fn valid_route(reference: &str) -> bool {
    reference.len() == 32
        && reference
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn valid_tool_name(name: &str) -> bool {
    (1..=128).contains(&name.len())
        && name
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'_' | b'-' | b'.'))
}

fn valid_cursor(cursor: &str) -> bool {
    (1..=MAX_CURSOR_BYTES).contains(&cursor.len())
}

fn valid_providers(value: &Map<String, Value>) -> bool {
    value.len() == 1
        && value
            .get("providers")
            .and_then(Value::as_array)
            .is_some_and(|providers| {
                providers.iter().all(|entry| {
                    entry.as_object().is_some_and(|provider| {
                        provider.len() == 3
                            && provider
                                .get("id")
                                .and_then(Value::as_str)
                                .is_some_and(valid_provider)
                            && provider.get("label").is_some_and(Value::is_string)
                            && provider
                                .get("route_ref")
                                .and_then(Value::as_str)
                                .is_some_and(valid_route)
                    })
                })
            })
}

fn valid_catalog(value: &Map<String, Value>) -> bool {
    value.len() == 1
        && value
            .get("providers")
            .and_then(Value::as_array)
            .is_some_and(|providers| {
                providers.len() <= 32
                    && providers.iter().all(|entry| {
                        entry.as_object().is_some_and(|provider| {
                            provider.len() == 3
                                && provider
                                    .get("id")
                                    .and_then(Value::as_str)
                                    .is_some_and(valid_provider)
                                && provider
                                    .get("label")
                                    .and_then(Value::as_str)
                                    .is_some_and(|label| label.len() <= 256)
                                && provider.get("enabled").is_some_and(Value::is_boolean)
                        })
                    })
            })
}

fn valid_tools(value: &Map<String, Value>) -> bool {
    value
        .keys()
        .all(|key| matches!(key.as_str(), "resultType" | "tools" | "nextCursor"))
        && value.get("resultType").and_then(Value::as_str) == Some("complete")
        && value
            .get("nextCursor")
            .is_none_or(|cursor| cursor.as_str().is_some_and(valid_cursor))
        && value
            .get("tools")
            .and_then(Value::as_array)
            .is_some_and(|tools| {
                tools.iter().all(|tool| {
                    tool.get("name")
                        .and_then(Value::as_str)
                        .is_some_and(valid_tool_name)
                        && tool.get("inputSchema").is_some_and(Value::is_object)
                })
            })
}

fn valid_call(value: &Map<String, Value>) -> bool {
    value.keys().all(|key| {
        matches!(
            key.as_str(),
            "resultType" | "content" | "structuredContent" | "isError"
        )
    }) && value.get("resultType").and_then(Value::as_str) == Some("complete")
        && value.get("isError").is_none_or(Value::is_boolean)
        && value
            .get("content")
            .and_then(Value::as_array)
            .is_some_and(|items| {
                items
                    .iter()
                    .all(|item| item.get("type").is_some_and(Value::is_string))
            })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::report::Report;
    use crate::state::{AppControlAdmission, Continuations, Hub, allowed_action};
    use axum::http::StatusCode;
    use serde_json::json;

    const PROVIDER: &str = "example.provider/example.provider.Service";
    const REF: &str = "0123456789abcdef0123456789abcdef";

    fn call(arguments: Value) -> ProviderRequest {
        serde_json::from_value(json!({
            "op": "call", "provider": PROVIDER, "route_ref": REF, "tool": "get_status",
            "arguments": arguments
        }))
        .unwrap()
    }

    #[test]
    fn only_the_selected_operation_fields_and_bounded_wire_bytes_are_accepted() {
        for request in [
            json!({"op":"providers", "provider":PROVIDER}),
            json!({"op":"call", "provider":PROVIDER, "tool":"get_status"}),
            json!({"op":"call", "provider":PROVIDER, "route_ref":REF, "tool":"get_status", "arguments":[]}),
            json!({"op":"call", "provider":PROVIDER, "route_ref":REF, "tool":"get_status", "_meta":{}}),
            json!({"op":"tools", "provider":PROVIDER, "route_ref":REF, "uid":10000}),
            json!({"op":"authorize", "provider":PROVIDER, "route_ref":REF}),
        ] {
            assert!(serde_json::from_value::<ProviderRequest>(request).is_err());
        }
        assert!(call(json!({"data":"é".repeat(8000)})).valid());
        assert!(!call(json!({"data":"é".repeat(8200)})).valid());
        assert!(!call(json!({"data":"\"".repeat(8200)})).valid());
    }

    #[test]
    fn provider_receipts_count_serialized_bytes_and_reject_metadata() {
        let request = call(json!({}));
        for text in ["é".repeat(8200), "\"".repeat(8200)] {
            let report: ProviderResult = serde_json::from_value(json!({
                "op": "call", "status": "ok", "value": {
                    "resultType": "complete", "content": [{"type": "text", "text": text}]
                }
            }))
            .unwrap();
            assert!(!report.valid(&request));
        }
        let report: ProviderResult = serde_json::from_value(json!({
            "op": "call", "status": "ok", "value": {
                "resultType": "complete", "content": [], "_meta": {"unknown": true}
            }
        }))
        .unwrap();
        assert!(!report.valid(&request));
    }

    #[test]
    fn provider_jobs_keep_pairing_cancellation_and_typed_receipts() {
        let mut hub = Hub::default();
        assert!(!allowed_action("termux", "mcp_provider"));
        assert!(
            hub.submit_provider("owner", call(json!({})), Continuations::default())
                .is_err()
        );
        hub.connect(
            vec!["termux".into()],
            AppControlAdmission::Unadmitted,
            vec![],
            0,
        )
        .unwrap();
        assert!(
            hub.submit_provider("owner", call(json!({})), Continuations::default())
                .is_err()
        );
        hub.add_targets(vec!["android".into()], vec![]).unwrap();
        let first = hub
            .submit_provider("owner", call(json!({})), Continuations::default())
            .unwrap();
        let first_id = first["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["provider_request"]["route_ref"], REF);
        assert!(hub.cancel("another owner", first_id, None).is_err());
        hub.cancel("owner", first_id, None).unwrap();
        assert_eq!(hub.claim(first_id), Err(StatusCode::CONFLICT));

        let second = hub
            .submit_provider("owner", call(json!({})), Continuations::default())
            .unwrap();
        let id = second["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["target"], "android");
        hub.claim(id).unwrap();
        assert!(hub.cancel("owner", id, None).is_err());
        assert_eq!(
            hub.finish(id, "completed", None, None),
            Err(StatusCode::BAD_REQUEST)
        );
        let mismatch: Report = serde_json::from_value(json!({
            "mcp_result":{"op":"tools", "status":"error", "error":"provider_denied"}
        }))
        .unwrap();
        assert_eq!(
            hub.finish(id, "completed", Some(mismatch), None),
            Err(StatusCode::BAD_REQUEST)
        );

        let report: Report = serde_json::from_value(json!({
            "mcp_result":{"op":"call", "status":"ok", "value":{
                "resultType":"complete", "content":[], "structuredContent":["synthetic"]
            }}
        }))
        .unwrap();
        hub.finish(id, "completed", Some(report), None).unwrap();
        assert!(hub.receipt("another owner", id).is_err());
        let receipt = hub.receipt("owner", id).unwrap();
        assert_eq!(
            receipt["mcp_result"]["value"]["structuredContent"][0],
            "synthetic"
        );
    }
}
