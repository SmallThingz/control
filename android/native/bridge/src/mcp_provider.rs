use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};
use std::collections::BTreeMap;

const MAX_JSON_BYTES: usize = 16 * 1024;
const MAX_CURSOR_BYTES: usize = 4096;
const MAX_PROVIDERS: usize = 32;
const MAX_LABEL_BYTES: usize = 256;
const MAX_DESCRIPTION_BYTES: usize = 512;
const MAX_DESCRIPTION_CHARACTERS: usize = 500;
pub(crate) const MAX_BATCH_CALLS: usize = 32;
pub(crate) const MAX_BINDING_PATH: usize = 16;

#[derive(Clone, Copy, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum ProviderOperation {
    Providers,
    Discover,
    Plugins,
    RequestEnable,
    RequestDisable,
    Tools,
    Call,
    Batch,
    SaveFile,
}

#[derive(Clone, Copy, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum PluginMode {
    Active,
    Inactive,
}

#[derive(Clone, Deserialize, PartialEq, Serialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
pub enum ProviderRequest {
    Providers {},
    Discover {},
    Plugins {
        mode: PluginMode,
        #[serde(default)]
        show_tools: bool,
    },
    RequestEnable {
        provider: String,
    },
    RequestDisable {
        provider: String,
        route_ref: String,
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
    Batch {
        provider: String,
        route_ref: String,
        calls: Vec<BatchCall>,
    },
    SaveFile {
        provider: String,
        route_ref: String,
        uri: String,
        #[serde(
            default,
            deserialize_with = "present",
            skip_serializing_if = "Option::is_none"
        )]
        name: Option<String>,
    },
}

#[derive(Clone, Deserialize, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct BatchCall {
    tool: String,
    #[serde(
        default,
        deserialize_with = "present",
        skip_serializing_if = "Option::is_none"
    )]
    arguments: Option<Map<String, Value>>,
    #[serde(
        default,
        deserialize_with = "present",
        skip_serializing_if = "Option::is_none"
    )]
    bindings: Option<BTreeMap<String, Binding>>,
}

// Preserve supplied values in the wire packet and reject explicit null.
fn present<'de, D: serde::Deserializer<'de>, T: Deserialize<'de>>(
    d: D,
) -> Result<Option<T>, D::Error> {
    T::deserialize(d).map(Some)
}

#[derive(Clone, Deserialize, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
struct Binding {
    from: usize,
    path: Vec<Value>,
}

impl BatchCall {
    fn valid(&self, index: usize) -> bool {
        valid_tool_name(&self.tool)
            && self.bindings.as_ref().is_none_or(|bindings| {
                bindings.iter().all(|(arg, binding)| {
                    !self
                        .arguments
                        .as_ref()
                        .is_some_and(|args| args.contains_key(arg))
                        && binding.from < index
                        && binding.path.len() <= MAX_BINDING_PATH
                        && binding.path.iter().all(|part| {
                            part.is_string() || part.as_u64().is_some_and(|i| i <= i32::MAX as u64)
                        })
                })
            })
    }
}

impl ProviderRequest {
    pub(crate) fn requests_consent(&self) -> bool {
        matches!(
            self,
            Self::RequestEnable { .. } | Self::RequestDisable { .. }
        )
    }

    fn operation(&self) -> ProviderOperation {
        match self {
            Self::Providers {} => ProviderOperation::Providers,
            Self::Discover {} => ProviderOperation::Discover,
            Self::Plugins { .. } => ProviderOperation::Plugins,
            Self::RequestEnable { .. } => ProviderOperation::RequestEnable,
            Self::RequestDisable { .. } => ProviderOperation::RequestDisable,
            Self::Tools { .. } => ProviderOperation::Tools,
            Self::Call { .. } => ProviderOperation::Call,
            Self::Batch { .. } => ProviderOperation::Batch,
            Self::SaveFile { .. } => ProviderOperation::SaveFile,
        }
    }

    pub(crate) fn valid(&self) -> bool {
        bounded_json(self)
            && match self {
                Self::Providers {} | Self::Discover {} => true,
                Self::Plugins { mode, show_tools } => *mode == PluginMode::Active || !show_tools,
                Self::RequestEnable { provider } => valid_provider(provider),
                Self::RequestDisable {
                    provider,
                    route_ref,
                } => valid_provider(provider) && valid_route(route_ref),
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
                Self::SaveFile {
                    provider,
                    route_ref,
                    uri,
                    name,
                } => {
                    valid_provider(provider)
                        && valid_route(route_ref)
                        && valid_content_uri(uri)
                        && name.as_deref().is_none_or(valid_file_name)
                }
                Self::Batch {
                    provider,
                    route_ref,
                    calls,
                } => {
                    valid_provider(provider)
                        && valid_route(route_ref)
                        && (1..=MAX_BATCH_CALLS).contains(&calls.len())
                        && calls.iter().enumerate().all(|(i, call)| call.valid(i))
                }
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
    ProviderRevoking,
    ProviderRevokeUnsupported,
    ProviderRevokeFailed,
}

impl ProviderResult {
    pub(crate) fn valid(&self, request: &ProviderRequest) -> bool {
        bounded_json(self) && self.valid_shape(request)
    }

    /// Native serialization can be larger than the phone's JSON (for example E308 vs e+308).
    /// Retain the exact native limit without turning malformed or mismatched reports into errors.
    pub(crate) fn normalize_for_receipt(&mut self, request: &ProviderRequest) -> Result<(), ()> {
        if !self.valid_shape(request) {
            return Err(());
        }
        while !bounded_json(self) {
            if let Self::Ok {
                op: ProviderOperation::Batch,
                value,
            } = self
            {
                // Keep whole call values and report the first result that cannot be retained.
                let results = value
                    .get_mut("results")
                    .and_then(Value::as_array_mut)
                    .ok_or(())?;
                results.pop().ok_or(())?;
                let index = results.len();
                value.insert(
                    "failed".into(),
                    serde_json::json!({
                        "index":index, "error":ProviderError::ProviderResultTooLarge
                    }),
                );
            } else {
                *self = Self::Error {
                    op: request.operation(),
                    error: ProviderError::ProviderResultTooLarge,
                };
                break;
            }
        }
        Ok(())
    }

    fn valid_shape(&self, request: &ProviderRequest) -> bool {
        match self {
            Self::Ok { op, value } if *op == request.operation() => match op {
                ProviderOperation::Providers => valid_provider_list(value, |row| {
                    row.get("route_ref").and_then(Value::as_str).is_some_and(valid_route)
                }),
                ProviderOperation::Discover => valid_provider_list(value, |row| {
                    row.get("enabled").is_some_and(Value::is_boolean)
                }),
                ProviderOperation::Plugins => match request {
                    ProviderRequest::Plugins { mode, show_tools } => {
                        valid_plugins(value, *mode, *show_tools)
                    }
                    _ => false,
                },
                ProviderOperation::RequestEnable | ProviderOperation::RequestDisable => {
                    match request {
                        ProviderRequest::RequestEnable { provider }
                        | ProviderRequest::RequestDisable { provider, .. } => {
                            value.len() == 2
                                && value.get("provider").and_then(Value::as_str) == Some(provider)
                                && value.get("enabled").and_then(Value::as_bool)
                                    == Some(*op == ProviderOperation::RequestEnable)
                        }
                        _ => false,
                    }
                }
                ProviderOperation::Tools => valid_tools(value),
                ProviderOperation::Call => valid_call(value),
                ProviderOperation::SaveFile => {
                    matches!(request, ProviderRequest::SaveFile { name, .. }
                    if valid_saved_file(value, name.as_deref().unwrap_or("file")))
                }
                ProviderOperation::Batch => matches!(
                    request, ProviderRequest::Batch { calls, .. } if valid_batch(value, calls.len())
                ),
            },
            Self::Error { op, .. } => *op == request.operation() && *op != ProviderOperation::Batch,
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
    reference.len() == 32 && reference.bytes().all(lower_hex)
}

// Provider ownership and the URI grant are checked on Android against the captured route.
fn valid_content_uri(uri: &str) -> bool {
    let Some(rest) = uri.strip_prefix("content://") else {
        return false;
    };
    let authority = rest.split(['/', '?']).next().unwrap_or_default();
    // Inspect escapes without decoding provider path segments or query values.
    let valid_escapes = uri.match_indices('%').all(|(offset, _)| {
        uri.as_bytes()
            .get(offset + 1..offset + 3)
            .is_some_and(|digits| digits.iter().all(u8::is_ascii_hexdigit))
    });
    valid_escapes
        && !authority.is_empty()
        && authority
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
        && !uri
            .chars()
            .any(|c| c.is_control() || c.is_whitespace() || matches!(c, '#' | '\\'))
}

fn valid_file_name(name: &str) -> bool {
    (1..=255).contains(&name.len())
        && !matches!(name, "." | "..")
        && !name
            .chars()
            .any(|c| c.is_control() || matches!(c, '/' | '\\'))
}

fn lower_hex(b: u8) -> bool {
    b.is_ascii_digit() || (b'a'..=b'f').contains(&b)
}

fn valid_saved_path(path: &str, name: &str) -> bool {
    let Some((root, entry)) = path.rsplit_once("/integration-files/") else {
        return false;
    };
    let Some((uuid, saved_name)) = entry.split_once('/') else {
        return false;
    };
    saved_name == name
        && valid_file_name(saved_name)
        && root.strip_prefix('/').is_some_and(|root| {
            root.split('/').all(|p| {
                !matches!(p, "" | "." | "..") && !p.chars().any(|c| c.is_control() || c == '\\')
            })
        })
        && uuid.len() == 36
        && uuid.bytes().enumerate().all(|(i, b)| match i {
            8 | 13 | 18 | 23 => b == b'-',
            _ => lower_hex(b),
        })
}

fn valid_saved_file(value: &Map<String, Value>, name: &str) -> bool {
    value.len() == 3
        && value
            .get("path")
            .and_then(Value::as_str)
            .is_some_and(|p| valid_saved_path(p, name))
        && value
            .get("bytes")
            .and_then(Value::as_u64)
            .is_some_and(|n| n <= crate::files::MAX_TRANSFER_BYTES)
        && value
            .get("sha256")
            .and_then(Value::as_str)
            .is_some_and(|s| s.len() == 64 && s.bytes().all(lower_hex))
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

fn valid_description(description: &str) -> bool {
    description.len() <= MAX_DESCRIPTION_BYTES
        && description.chars().count() <= MAX_DESCRIPTION_CHARACTERS
        && description.chars().all(|ch| {
            !ch.is_control() && !matches!(ch, '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
        })
}

fn valid_provider_metadata(provider: &Map<String, Value>) -> bool {
    provider.get("id").and_then(Value::as_str).is_some_and(valid_provider)
        && provider.get("label").and_then(Value::as_str).is_some_and(|label| label.len() <= MAX_LABEL_BYTES)
        && provider.get("description").and_then(Value::as_str).is_some_and(valid_description)
}

fn valid_provider_list(value: &Map<String, Value>, valid_field: impl Fn(&Map<String, Value>) -> bool) -> bool {
    value.len() == 1
        && value.get("providers").and_then(Value::as_array).is_some_and(|providers| {
            providers.len() <= MAX_PROVIDERS && providers.iter().all(|entry| {
                entry.as_object().is_some_and(|row| {
                    row.len() == 4 && valid_provider_metadata(row) && valid_field(row)
                })
            })
        })
}

fn valid_plugins(value: &Map<String, Value>, mode: PluginMode, show_tools: bool) -> bool {
    let active = mode == PluginMode::Active;
    (active || !show_tools)
        && value.len() == 2
        && value.get("mode").and_then(Value::as_str)
            == Some(if active { "active" } else { "inactive" })
        && value
            .get("providers")
            .and_then(Value::as_array)
            .is_some_and(|providers| {
                providers.len() <= MAX_PROVIDERS
                    && providers.iter().all(|entry| {
                        entry.as_object().is_some_and(|provider| {
                            provider.len() == 3 + usize::from(active) + usize::from(show_tools)
                                && valid_provider_metadata(provider)
                                && (!active
                                    || provider
                                        .get("route_ref")
                                        .and_then(Value::as_str)
                                        .is_some_and(valid_route))
                                && (!show_tools
                                    || provider
                                        .get("tools")
                                        .and_then(Value::as_object)
                                        .is_some_and(valid_plugin_tools))
                        })
                    })
            })
}

fn valid_plugin_tools(value: &Map<String, Value>) -> bool {
    if !value
        .keys()
        .all(|key| matches!(key.as_str(), "tools" | "nextCursor"))
    {
        return false;
    }
    // Nested tools/list results omit the standalone operation's receipt envelope.
    let mut complete = value.clone();
    complete.insert("resultType".into(), Value::String("complete".into()));
    valid_tools(&complete)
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

fn valid_batch(value: &Map<String, Value>, call_count: usize) -> bool {
    let Some(results) = value.get("results").and_then(Value::as_array) else {
        return false;
    };
    let count = results.len();
    if count > call_count
        || !results.iter().all(|result| {
            result.as_object().is_some_and(|call| {
                valid_call(call) && call.get("isError").and_then(Value::as_bool) != Some(true)
            })
        })
    {
        return false;
    }
    let Some(failed) = value.get("failed") else {
        return value.len() == 1 && count == call_count;
    };
    value.len() == 2
        && count < call_count
        && failed.as_object().is_some_and(|failure| {
            failure.len() == 2
                && failure.get("index").and_then(Value::as_u64) == Some(count as u64)
                && failure.get("error").is_some_and(|error| {
                    matches!(error.as_str(), Some("tool_error" | "invalid_binding"))
                        || (error.is_string() && ProviderError::deserialize(error).is_ok())
                })
        })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const PROVIDER: &str = "example.provider/example.provider.Service";
    const REF: &str = "0123456789abcdef0123456789abcdef";

    pub(super) fn call(arguments: Value) -> ProviderRequest {
        serde_json::from_value(json!({
            "op": "call", "provider": PROVIDER, "route_ref": REF, "tool": "get_status",
            "arguments": arguments
        }))
        .unwrap()
    }

    #[test]
    fn save_file_requires_an_enabled_route_content_uri_and_optional_basename() {
        let request = json!({
            "op":"save_file","provider":PROVIDER,"route_ref":REF,
            "uri":"content://example.provider.exports/reports/report.pdf"
        });
        let admitted = |packet: Value| {
            serde_json::from_value::<ProviderRequest>(packet).is_ok_and(|request| request.valid())
        };
        let parsed: ProviderRequest = serde_json::from_value(request.clone()).unwrap();
        assert!(parsed.valid());
        assert!(!parsed.requests_consent());
        assert_eq!(serde_json::to_value(parsed).unwrap(), request);
        for (field, bad) in [
            ("provider", json!("")),
            ("route_ref", json!("invalid")),
            ("uri", json!("content://")),
            ("uri", json!("file:///tmp/report")),
            ("uri", Value::Null),
            ("name", Value::Null),
            ("name", json!(17)),
            ("name", json!("")),
            ("name", json!(".")),
            ("name", json!("..")),
            ("name", json!("one/two")),
            ("name", json!("one\\two")),
            ("name", json!("bad\nname")),
            ("path", json!("/tmp/report")),
        ] {
            let mut packet = request.clone();
            packet[field] = bad;
            assert!(!admitted(packet), "field {field}");
        }
        for field in ["provider", "route_ref", "uri"] {
            let mut packet = request.clone();
            packet.as_object_mut().unwrap().remove(field);
            assert!(!admitted(packet), "missing {field}");
        }
    }

    #[test]
    fn save_file_validates_uri_and_utf8_basename_boundaries() {
        for uri in [
            "content://a",
            "content://A.b_0-1?q=%23",
            "content://a/x%2Fy?q=%aF%00",
        ] {
            assert!(valid_content_uri(uri), "{uri}");
        }
        for uri in [
            "content:",
            "CONTENT://a",
            "content:///p",
            "content://?q",
            "content://a:123/p",
            "content://user@a/p",
            "content://a%2eb/p",
            "content://a/p#x",
            "content://a/p\\x",
            "content://a/p x",
            "content://a?q=\n",
            "content://a/p%",
            "content://a/p%4",
            "content://a?q=%fg",
            "content://a?q=%あ",
        ] {
            assert!(!valid_content_uri(uri), "{uri:?}");
        }
        assert!(valid_file_name(&("é".repeat(127) + "a")));
        assert!(!valid_file_name(&"é".repeat(128)));
        assert!(!valid_file_name("x\u{0085}y"));
    }

    #[test]
    fn save_file_receipt_matches_name_path_size_and_digest() {
        let root = "/data/user/0/app.smallthingz.control/files";
        let uuid = "01234567-89ab-4cde-8123-456789abcdef";
        let sha = "a0".repeat(32);
        let as_result = |value: Value| {
            serde_json::from_value::<ProviderResult>(
                json!({"op":"save_file","status":"ok","value":value}),
            )
            .unwrap()
        };
        for name in [None, Some("résumé %.pdf")] {
            let request = ProviderRequest::SaveFile {
                provider: PROVIDER.into(),
                route_ref: REF.into(),
                uri: "content://notes.export/file".into(),
                name: name.map(str::to_owned),
            };
            let basename = name.unwrap_or("file");
            let path = format!("{root}/integration-files/{uuid}/{basename}");
            let value = json!({"path":path,"bytes":0,"sha256":sha});
            assert!(as_result(value.clone()).valid(&request));
            let mut at_cap = value.clone();
            at_cap["bytes"] = json!(crate::files::MAX_TRANSFER_BYTES);
            assert!(as_result(at_cap).valid(&request));
            for (field, bad) in [
                ("bytes", json!(crate::files::MAX_TRANSFER_BYTES + 1)),
                ("bytes", json!(-1)),
                ("bytes", json!(1.5)),
                ("bytes", json!("10")),
                ("sha256", json!(sha.to_uppercase())),
                ("sha256", json!("a0")),
                (
                    "path",
                    json!(format!("{root}/integration-files/{uuid}/other")),
                ),
                (
                    "path",
                    json!(format!(
                        "{root}/../files/integration-files/{uuid}/{basename}"
                    )),
                ),
                (
                    "path",
                    json!(format!("{root}//integration-files/{uuid}/{basename}")),
                ),
                (
                    "path",
                    json!(format!(
                        "{root}/integration-files/{}/{basename}",
                        uuid.to_uppercase()
                    )),
                ),
                (
                    "path",
                    json!(format!("relative/integration-files/{uuid}/{basename}")),
                ),
                ("path", json!(format!("{root}/{uuid}/{basename}"))),
                ("extra", Value::Null),
            ] {
                let mut wrong = value.clone();
                wrong[field] = bad;
                assert!(
                    as_result(wrong).normalize_for_receipt(&request).is_err(),
                    "field {field}"
                );
            }
            for field in ["bytes", "sha256", "path"] {
                let mut missing = value.clone();
                missing.as_object_mut().unwrap().remove(field);
                assert!(!as_result(missing).valid(&request));
            }
        }
    }

    fn plugins(mode: PluginMode, show_tools: bool) -> ProviderRequest {
        ProviderRequest::Plugins { mode, show_tools }
    }

    pub(super) fn plugin_row(mode: PluginMode, show_tools: bool) -> Value {
        let mut row = json!({"id": PROVIDER, "label": "Example", "description": ""});
        if mode == PluginMode::Active {
            row["route_ref"] = json!(REF);
        }
        if show_tools {
            row["tools"] = json!({"tools": [{"name": "get_status", "inputSchema": {}}]});
        }
        row
    }

    fn plugin_result(mode: PluginMode, rows: Vec<Value>) -> ProviderResult {
        ProviderResult::Ok {
            op: ProviderOperation::Plugins,
            value: json!({"mode": mode, "providers": rows})
                .as_object()
                .unwrap()
                .clone(),
        }
    }

    pub(super) fn numeric_result_wire(
        op: ProviderOperation,
        numbers: &str,
        padding: usize,
    ) -> String {
        let data = json!({
            "examples":"__numeric_tokens__", "title":"literal 1.7976931348623157E308",
            "description":"x".repeat(padding)
        });
        let value = match op {
            ProviderOperation::Plugins => {
                let mut row = plugin_row(PluginMode::Active, true);
                row["tools"]["tools"][0]["inputSchema"] = data;
                json!({"mode":"active", "providers":[row]})
            }
            ProviderOperation::Call => json!({
                "resultType":"complete", "content":[], "structuredContent":data
            }),
            _ => unreachable!(),
        };
        json!({"op":op, "status":"ok", "value":value})
            .to_string()
            .replacen("\"__numeric_tokens__\"", &format!("[{numbers}]"), 1)
    }

    pub(super) fn java_boundary_wire(op: ProviderOperation) -> String {
        let number = "1.7976931348623157E308";
        let overhead = numeric_result_wire(op, number, 0).len();
        let wire = numeric_result_wire(op, number, MAX_JSON_BYTES - overhead);
        assert_eq!(wire.len(), MAX_JSON_BYTES);
        let result: ProviderResult = serde_json::from_str(&wire).unwrap();
        assert_eq!(
            serde_json::to_vec(&result).unwrap().len(),
            MAX_JSON_BYTES + 1
        );
        wire
    }

    #[test]
    fn receipt_normalization_uses_actual_native_bytes_for_all_numeric_spellings() {
        for request in [plugins(PluginMode::Active, true), call(json!({}))] {
            for numbers in [
                "1.7976931348623157E308",
                "1.0E7,1.0E15,1.0E-4,-0,-0.0,18446744073709551616",
                "1.7976931348623157E308,1.7976931348623157E308,1.234E20,0.00001",
            ] {
                let op = request.operation();
                let empty: ProviderResult =
                    serde_json::from_str(&numeric_result_wire(op, numbers, 0)).unwrap();
                let overhead = serde_json::to_vec(&empty).unwrap().len();
                for extra in [0, 1] {
                    let wire = numeric_result_wire(op, numbers, MAX_JSON_BYTES - overhead + extra);
                    let mut result: ProviderResult = serde_json::from_str(&wire).unwrap();
                    let original = result.clone();
                    assert_eq!(
                        serde_json::to_vec(&result).unwrap().len(),
                        MAX_JSON_BYTES + extra
                    );
                    assert_eq!(result.valid(&request), extra == 0);
                    assert_eq!(result.normalize_for_receipt(&request), Ok(()));
                    assert!(result.valid(&request));
                    if extra == 0 {
                        assert!(result == original); // String values containing E308 remain inert.
                    } else {
                        assert_eq!(
                            serde_json::to_value(result).unwrap(),
                            json!({
                                "op":op, "status":"error", "error":"provider_result_too_large"
                            })
                        );
                    }
                }
            }
        }
    }

    #[test]
    fn java_limit_reports_expand_to_bounded_native_size_errors() {
        for request in [plugins(PluginMode::Active, true), call(json!({}))] {
            let mut result: ProviderResult =
                serde_json::from_str(&java_boundary_wire(request.operation())).unwrap();
            assert!(!result.valid(&request));
            assert_eq!(result.normalize_for_receipt(&request), Ok(()));
            assert!(result.valid(&request));
            assert!(serde_json::to_vec(&result).unwrap().len() < MAX_JSON_BYTES);
            assert_eq!(
                serde_json::to_value(result).unwrap(),
                json!({
                    "op":request.operation(), "status":"error", "error":"provider_result_too_large"
                })
            );
        }
    }

    #[test]
    fn oversized_malformed_or_mismatched_reports_are_never_normalized() {
        let request = plugins(PluginMode::Active, true);
        let mut base: Value = serde_json::from_str(&numeric_result_wire(
            ProviderOperation::Plugins,
            "1.7976931348623157E308",
            0,
        ))
        .unwrap();
        base["value"]["providers"][0]["tools"]["tools"][0]["description"] =
            json!("x".repeat(MAX_JSON_BYTES));
        let mutations: [fn(&mut Value); 5] = [
            |value| value["op"] = json!("call"),
            |value| value["value"]["mode"] = json!("inactive"),
            |value| value["value"]["providers"][0]["route_ref"] = json!("invalid"),
            |value| value["value"]["providers"][0]["tools"]["tools"][0]["inputSchema"] = json!([]),
            |value| value["value"]["providers"][0]["tools"]["nextCursor"] = json!(""),
        ];
        for mutate in mutations {
            let mut value = base.clone();
            mutate(&mut value);
            let mut result: ProviderResult = serde_json::from_value(value).unwrap();
            let original = result.clone();
            assert!(serde_json::to_vec(&result).unwrap().len() > MAX_JSON_BYTES);
            assert_eq!(result.normalize_for_receipt(&request), Err(()));
            assert!(result == original);
            assert!(!result.valid(&request));
        }
        for request in [
            plugins(PluginMode::Active, false),
            plugins(PluginMode::Inactive, false),
        ] {
            let mut result: ProviderResult = serde_json::from_value(base.clone()).unwrap();
            assert_eq!(result.normalize_for_receipt(&request), Err(()));
        }
    }

    #[test]
    fn plugin_requests_require_explicit_modes_and_boolean_options() {
        for mode in [PluginMode::Active, PluginMode::Inactive] {
            let wire = json!({"op": "plugins", "mode": mode});
            let request: ProviderRequest = serde_json::from_value(wire).unwrap();
            assert!(request.valid());
            assert!(request.operation() == ProviderOperation::Plugins);
            assert_eq!(
                serde_json::to_value(request).unwrap(),
                json!({
                    "op": "plugins", "mode": mode, "show_tools": false
                })
            );
        }
        assert!(plugins(PluginMode::Active, true).valid());
        let inactive_tools: ProviderRequest = serde_json::from_value(json!({
            "op": "plugins", "mode": "inactive", "show_tools": true
        }))
        .unwrap();
        assert!(!inactive_tools.valid());
        assert!(!plugin_result(PluginMode::Inactive, vec![]).valid(&inactive_tools));

        for mode in [
            json!(null),
            json!(true),
            json!(0),
            json!(""),
            json!("all"),
            json!("Active"),
            json!("inactive "),
        ] {
            assert!(
                serde_json::from_value::<ProviderRequest>(json!({
                    "op": "plugins", "mode": mode
                }))
                .is_err()
            );
        }
        assert!(serde_json::from_value::<ProviderRequest>(json!({"op": "plugins"})).is_err());
        for option in [json!(null), json!(0), json!("false"), json!([]), json!({})] {
            assert!(
                serde_json::from_value::<ProviderRequest>(json!({
                    "op": "plugins", "mode": "active", "show_tools": option
                }))
                .is_err()
            );
        }
        for field in [
            "name",
            "provider",
            "route_ref",
            "tool",
            "arguments",
            "cursor",
            "enabled",
        ] {
            let mut wire = json!({"op": "plugins", "mode": "active"});
            wire[field] = json!("unexpected");
            assert!(
                serde_json::from_value::<ProviderRequest>(wire).is_err(),
                "{field}"
            );
        }
        for op in ["providers", "discover"] {
            let request: ProviderRequest = serde_json::from_value(json!({"op": op})).unwrap();
            assert!(request.valid());
            assert!(
                serde_json::from_value::<ProviderRequest>(json!({"op": op, "mode": "active"}))
                    .is_err()
            );
        }
    }

    #[test]
    fn plugin_receipts_match_the_requested_mode_and_exact_envelope() {
        for mode in [PluginMode::Active, PluginMode::Inactive] {
            let request = plugins(mode, false);
            let other = if mode == PluginMode::Active {
                PluginMode::Inactive
            } else {
                PluginMode::Active
            };
            assert!(plugin_result(mode, vec![]).valid(&request));
            assert!(plugin_result(mode, vec![plugin_row(mode, false)]).valid(&request));
            assert!(!plugin_result(other, vec![]).valid(&request));
            for value in [
                json!({"providers": []}),
                json!({"mode": null, "providers": []}),
                json!({"mode": "all", "providers": []}),
                json!({"mode": mode}),
                json!({"mode": mode, "providers": {}}),
                json!({"mode": mode, "providers": [], "route_ref": REF}),
                json!({"mode": mode, "providers": [], "resultType": "complete"}),
            ] {
                let result = ProviderResult::Ok {
                    op: ProviderOperation::Plugins,
                    value: value.as_object().unwrap().clone(),
                };
                assert!(!result.valid(&request), "{value}");
            }
            for row in [json!(null), json!("provider"), json!([]), json!({})] {
                assert!(!plugin_result(mode, vec![row]).valid(&request));
            }
            for op in [
                ProviderOperation::Providers,
                ProviderOperation::Discover,
                ProviderOperation::RequestEnable,
                ProviderOperation::Tools,
                ProviderOperation::Call,
            ] {
                let result = ProviderResult::Ok {
                    op,
                    value: json!({"mode": mode, "providers": []})
                        .as_object()
                        .unwrap()
                        .clone(),
                };
                assert!(!result.valid(&request));
                assert!(
                    !ProviderResult::Error {
                        op,
                        error: ProviderError::ProviderDenied
                    }
                    .valid(&request)
                );
            }
        }
    }

    #[test]
    fn active_rows_require_routes_and_tools_exactly_when_requested() {
        for show_tools in [false, true] {
            let request = plugins(PluginMode::Active, show_tools);
            let row = plugin_row(PluginMode::Active, show_tools);
            assert!(plugin_result(PluginMode::Active, vec![row.clone()]).valid(&request));
            for field in row.as_object().unwrap().keys() {
                let mut missing = row.clone();
                missing.as_object_mut().unwrap().remove(field);
                assert!(
                    !plugin_result(PluginMode::Active, vec![missing]).valid(&request),
                    "{field}"
                );
            }
            for route in [
                json!(null),
                json!(17),
                json!(""),
                json!("0".repeat(31)),
                json!("0".repeat(33)),
                json!("A".repeat(32)),
                json!("g".repeat(32)),
                json!("é".repeat(16)),
            ] {
                let mut invalid = row.clone();
                invalid["route_ref"] = route;
                assert!(!plugin_result(PluginMode::Active, vec![invalid]).valid(&request));
            }
            for field in ["enabled", "call", "provider", "uid", "_meta"] {
                let mut extra = row.clone();
                extra[field] = json!(true);
                assert!(
                    !plugin_result(PluginMode::Active, vec![extra]).valid(&request),
                    "{field}"
                );
            }
            let other_shape = plugin_row(PluginMode::Active, !show_tools);
            assert!(!plugin_result(PluginMode::Active, vec![other_shape]).valid(&request));
        }
    }

    #[test]
    fn inactive_rows_cannot_publish_capabilities_or_approval_state() {
        let request = plugins(PluginMode::Inactive, false);
        let row = plugin_row(PluginMode::Inactive, false);
        for field in ["id", "label", "description"] {
            let mut missing = row.clone();
            missing.as_object_mut().unwrap().remove(field);
            assert!(!plugin_result(PluginMode::Inactive, vec![missing]).valid(&request));
        }
        for (field, capability) in [
            ("route_ref", json!(REF)),
            ("tools", json!({"tools": []})),
            ("call", json!({"tool": "get_status"})),
            ("enabled", json!(true)),
            ("request_enable", json!(true)),
            ("provider", json!(PROVIDER)),
        ] {
            let mut extra = row.clone();
            extra[field] = capability.clone();
            assert!(
                !plugin_result(PluginMode::Inactive, vec![extra]).valid(&request),
                "{field}"
            );
            let mut substituted = row.clone();
            substituted.as_object_mut().unwrap().remove("description");
            substituted[field] = capability;
            assert!(
                !plugin_result(PluginMode::Inactive, vec![substituted]).valid(&request),
                "{field}"
            );
        }
        assert!(
            !plugin_result(
                PluginMode::Inactive,
                vec![plugin_row(PluginMode::Active, false)]
            )
            .valid(&request)
        );
    }

    #[test]
    fn nested_tools_reuse_standalone_schema_validation_without_receipt_metadata() {
        let request = plugins(PluginMode::Active, true);
        for tools in [
            json!({"tools": []}),
            json!({"tools": [{"name": "get_status", "inputSchema": {}}]}),
            json!({"tools": [], "nextCursor": "é".repeat(MAX_CURSOR_BYTES / 2)}),
        ] {
            let mut row = plugin_row(PluginMode::Active, true);
            row["tools"] = tools.clone();
            assert!(plugin_result(PluginMode::Active, vec![row]).valid(&request));
            let mut standalone = tools.as_object().unwrap().clone();
            assert!(!valid_tools(&standalone));
            standalone.insert("resultType".into(), json!("complete"));
            assert!(valid_tools(&standalone));
        }
        for tools in [
            json!(null),
            json!([]),
            json!({}),
            json!({"tools": {}}),
            json!({"tools": [], "resultType": "complete"}),
            json!({"tools": [], "_meta": {}}),
            json!({"tools": [], "nextCursor": null}),
            json!({"tools": [], "nextCursor": ""}),
            json!({"tools": [], "nextCursor": "é".repeat(MAX_CURSOR_BYTES / 2 + 1)}),
            json!({"tools": [null]}),
            json!({"tools": [{"name": "bad/name", "inputSchema": {}}]}),
            json!({"tools": [{"name": "", "inputSchema": {}}]}),
            json!({"tools": [{"name": "x".repeat(129), "inputSchema": {}}]}),
            json!({"tools": [{"name": "get_status"}]}),
            json!({"tools": [{"name": "get_status", "inputSchema": []}]}),
        ] {
            let mut row = plugin_row(PluginMode::Active, true);
            row["tools"] = tools.clone();
            assert!(
                !plugin_result(PluginMode::Active, vec![row]).valid(&request),
                "{tools}"
            );
        }
    }

    #[test]
    fn descriptions_are_required_plain_text_bounded_in_characters_and_utf8_bytes() {
        for mode in [PluginMode::Active, PluginMode::Inactive] {
            let request = plugins(mode, false);
            for description in [
                "".into(),
                "x".repeat(500),
                format!("{}{}", "x".repeat(496), "🦀".repeat(4)),
                "é".repeat(256),
                "🦀".repeat(128),
                "Use https://example.test [link](url) $(command) <tag>".into(),
            ] {
                let mut row = plugin_row(mode, false);
                row["description"] = json!(description);
                assert!(plugin_result(mode, vec![row]).valid(&request));
            }
            for description in [
                json!(null),
                json!(42),
                json!([]),
                json!("x".repeat(501)),
                json!(format!("{}{}", "x".repeat(498), "🦀".repeat(3))),
                json!("x".repeat(513)),
                json!("é".repeat(257)),
                json!("🦀".repeat(129)),
            ] {
                let mut row = plugin_row(mode, false);
                row["description"] = description;
                assert!(!plugin_result(mode, vec![row]).valid(&request));
            }
            for codepoint in (0..=0x1f)
                .chain(0x7f..=0x9f)
                .chain(0x202a..=0x202e)
                .chain(0x2066..=0x2069)
            {
                let mut row = plugin_row(mode, false);
                row["description"] =
                    json!(format!("before{}after", char::from_u32(codepoint).unwrap()));
                assert!(
                    !plugin_result(mode, vec![row]).valid(&request),
                    "U+{codepoint:04X}"
                );
            }
        }
    }

    #[test]
    fn plugin_ids_and_labels_keep_their_wire_limits() {
        for mode in [PluginMode::Active, PluginMode::Inactive] {
            let request = plugins(mode, false);
            for id in [
                json!(null),
                json!(""),
                json!("package"),
                json!("/Service"),
                json!("package/"),
                json!("package/Service/other"),
                json!("package/white space"),
                json!("package/\u{0000}"),
                json!(format!("package/{}", "x".repeat(505))),
            ] {
                let mut row = plugin_row(mode, false);
                row["id"] = id;
                assert!(!plugin_result(mode, vec![row]).valid(&request));
            }
            for label in ["".into(), "x".repeat(256), "é".repeat(128), "🦀".repeat(64)] {
                let mut row = plugin_row(mode, false);
                row["label"] = json!(label);
                assert!(plugin_result(mode, vec![row]).valid(&request));
            }
            for label in [
                json!(null),
                json!(true),
                json!("x".repeat(257)),
                json!("é".repeat(129)),
                json!("🦀".repeat(65)),
            ] {
                let mut row = plugin_row(mode, false);
                row["label"] = label;
                assert!(!plugin_result(mode, vec![row]).valid(&request));
            }
        }
    }

    #[test]
    fn provider_lists_require_bounded_descriptions() {
        for request in [ProviderRequest::Providers {}, ProviderRequest::Discover {}] {
            let mut row = json!({"id": PROVIDER, "label": "Example"});
            if matches!(request, ProviderRequest::Providers {}) {
                row["route_ref"] = json!(REF);
            } else {
                row["enabled"] = json!(false);
            }
            let valid = |row| {
                ProviderResult::Ok {
                    op: request.operation(),
                    value: json!({"providers": [row]}).as_object().unwrap().clone(),
                }
                .valid(&request)
            };
            assert!(!valid(row.clone()));
            for description in [
                "",
                "Example integration",
                &"x".repeat(500),
                &"é".repeat(256),
            ] {
                row["description"] = json!(description);
                assert!(valid(row.clone()));
            }
            for description in [
                json!(null),
                json!(42),
                json!("x".repeat(501)),
                json!("x".repeat(513)),
                json!("é".repeat(257)),
                json!("unsafe\ntext"),
                json!("unsafe\u{202e}text"),
            ] {
                row["description"] = description;
                assert!(!valid(row.clone()));
            }
            row["description"] = json!("");
            row["tools"] = json!({"tools": []});
            assert!(!valid(row.clone()));
            row.as_object_mut().unwrap().remove("description");
            assert!(!valid(row));
        }
    }

    #[test]
    fn providers_enforce_current_label_and_count_bounds() {
        let valid = |label: String, count| {
            let row = json!({"id": PROVIDER, "label": label, "description": "", "route_ref": REF});
            ProviderResult::Ok {
                op: ProviderOperation::Providers,
                value: json!({"providers": vec![row; count]}).as_object().unwrap().clone(),
            }.valid(&ProviderRequest::Providers {})
        };
        assert!(valid("x".repeat(MAX_LABEL_BYTES), MAX_PROVIDERS));
        assert!(!valid("x".repeat(MAX_LABEL_BYTES + 1), 1));
        assert!(!valid(String::new(), MAX_PROVIDERS + 1));
    }

    #[test]
    fn plugins_enforce_entry_and_serialized_json_limits_including_nested_tools() {
        for mode in [PluginMode::Active, PluginMode::Inactive] {
            let request = plugins(mode, false);
            let row = plugin_row(mode, false);
            assert!(plugin_result(mode, vec![row.clone(); MAX_PROVIDERS]).valid(&request));
            assert!(!plugin_result(mode, vec![row.clone(); MAX_PROVIDERS + 1]).valid(&request));
            for text in ["é".repeat(256), "\"".repeat(500)] {
                let mut large = row.clone();
                large["label"] = json!("x".repeat(256));
                large["description"] = json!(text);
                assert!(plugin_result(mode, vec![large.clone()]).valid(&request));
                let report = plugin_result(mode, vec![large; MAX_PROVIDERS]);
                assert!(serde_json::to_vec(&report).unwrap().len() > MAX_JSON_BYTES);
                assert!(!report.valid(&request));
            }
        }
        let request = plugins(PluginMode::Active, true);
        let mut row = plugin_row(PluginMode::Active, true);
        let overhead = serde_json::to_vec(&plugin_result(PluginMode::Active, vec![row.clone()]))
            .unwrap()
            .len();
        row["tools"]["tools"][0]["description"] = json!("");
        let empty = serde_json::to_vec(&plugin_result(PluginMode::Active, vec![row.clone()]))
            .unwrap()
            .len();
        assert!(empty > overhead);
        row["tools"]["tools"][0]["description"] = json!("x".repeat(MAX_JSON_BYTES - empty));
        let exact = plugin_result(PluginMode::Active, vec![row.clone()]);
        assert_eq!(serde_json::to_vec(&exact).unwrap().len(), MAX_JSON_BYTES);
        assert!(exact.valid(&request));
        row["tools"]["tools"][0]["description"] = json!("x".repeat(MAX_JSON_BYTES - empty + 1));
        assert!(!plugin_result(PluginMode::Active, vec![row]).valid(&request));
    }

    #[test]
    fn request_enable_malformed_success_shapes_remain_rejected_after_normalization() {
        let request = ProviderRequest::RequestEnable {
            provider: PROVIDER.into(),
        };
        let success = json!({
            "op": "request_enable", "status": "ok",
            "value": {"provider": PROVIDER, "enabled": true}
        });
        let cases: [(&str, fn(&mut Value)); 12] = [
            ("enabled_false", |wire| {
                wire["value"]["enabled"] = json!(false)
            }),
            ("enabled_string", |wire| {
                wire["value"]["enabled"] = json!("true")
            }),
            ("enabled_number", |wire| wire["value"]["enabled"] = json!(1)),
            ("enabled_null", |wire| {
                wire["value"]["enabled"] = json!(null)
            }),
            ("enabled_array", |wire| wire["value"]["enabled"] = json!([])),
            ("enabled_object", |wire| {
                wire["value"]["enabled"] = json!({})
            }),
            ("missing_enabled", |wire| {
                wire["value"].as_object_mut().unwrap().remove("enabled");
            }),
            ("missing_provider", |wire| {
                wire["value"].as_object_mut().unwrap().remove("provider");
            }),
            ("extra_route_ref", |wire| {
                wire["value"]["route_ref"] = json!(REF)
            }),
            ("extra_tools", |wire| {
                wire["value"]["tools"] = json!({"tools": []})
            }),
            ("extra_description", |wire| {
                wire["value"]["description"] = json!("Example integration");
            }),
            ("wrong_operation", |wire| {
                // Otherwise-valid discovery must not satisfy an enable request.
                *wire = json!({
                    "op": "discover", "status": "ok", "value": {"providers": []}
                });
            }),
        ];
        for (name, mutate) in cases {
            let mut wire = success.clone();
            mutate(&mut wire);
            let mut result: ProviderResult = serde_json::from_value(wire).unwrap();
            let original = result.clone();
            assert!(
                bounded_json(&result),
                "{name}: fixture must fit the native budget"
            );
            assert!(!result.valid_shape(&request), "{name}: shape");
            assert!(!result.valid(&request), "{name}: validity");
            assert_eq!(result.normalize_for_receipt(&request), Err(()), "{name}");
            assert!(
                result == original,
                "{name}: rejection must not rewrite the receipt"
            );
            assert!(!result.valid_shape(&request), "{name}: normalized shape");
            assert!(!result.valid(&request), "{name}: normalized validity");
        }
    }

    #[test]
    fn request_disable_validates_route_and_normalizes_only_matching_receipts() {
        let wire = json!({"op":"request_disable","provider":PROVIDER,"route_ref":REF});
        let request: ProviderRequest = serde_json::from_value(wire.clone()).unwrap();
        assert!(request.valid());
        for (key, bad) in [
            ("provider", json!("no-service")),
            ("route_ref", json!("A".repeat(32))),
            ("route_ref", json!("")),
            ("route_ref", Value::Null),
            ("approved", json!(true)),
        ] {
            let mut input = wire.clone();
            input[key] = bad;
            assert!(
                !serde_json::from_value::<ProviderRequest>(input)
                    .is_ok_and(|request| request.valid())
            );
        }
        for (op, value, valid) in [
            (
                "request_disable",
                json!({"provider":PROVIDER,"enabled":false}),
                true,
            ),
            (
                "request_enable",
                json!({"provider":PROVIDER,"enabled":false}),
                false,
            ),
            (
                "request_disable",
                json!({"provider":PROVIDER,"enabled":true}),
                false,
            ),
            (
                "request_disable",
                json!({"provider":PROVIDER,"enabled":"false"}),
                false,
            ),
            (
                "request_disable",
                json!({"provider":"other/Service","enabled":false}),
                false,
            ),
            (
                "request_disable",
                json!({"provider":PROVIDER,"enabled":false,"route_ref":REF}),
                false,
            ),
        ] {
            let mut result: ProviderResult =
                serde_json::from_value(json!({"op":op,"status":"ok","value":value})).unwrap();
            assert_eq!(result.normalize_for_receipt(&request).is_ok(), valid);
        }
        let error = json!({"op":"request_disable","status":"error","error":"provider_denied"});
        let mut result: ProviderResult = serde_json::from_value(error.clone()).unwrap();
        result.normalize_for_receipt(&request).unwrap();
        assert_eq!(serde_json::to_value(result).unwrap(), error);
    }

    #[test]
    fn request_enable_matching_success_is_unchanged_after_normalization() {
        let request = ProviderRequest::RequestEnable {
            provider: PROVIDER.into(),
        };
        let wire = json!({
            "op": "request_enable", "status": "ok",
            "value": {"provider": PROVIDER, "enabled": true}
        });
        let mut result: ProviderResult = serde_json::from_value(wire.clone()).unwrap();
        assert!(request.valid());
        assert!(result.valid_shape(&request));
        assert!(result.valid(&request));
        assert_eq!(result.normalize_for_receipt(&request), Ok(()));
        assert!(result.valid_shape(&request));
        assert!(result.valid(&request));
        assert_eq!(serde_json::to_value(result).unwrap(), wire);
    }

    #[test]
    fn request_enable_revocation_errors_round_trip_as_error_receipts() {
        let request = ProviderRequest::RequestEnable {
            provider: PROVIDER.into(),
        };
        for code in [
            "provider_revoking",
            "provider_revoke_unsupported",
            "provider_revoke_failed",
        ] {
            let wire = json!({"op":"request_enable","status":"error","error":code});
            let mut result: ProviderResult = serde_json::from_value(wire.clone()).unwrap();
            assert!(result.valid(&request));
            assert_eq!(result.normalize_for_receipt(&request), Ok(()));
            assert_eq!(serde_json::to_value(&result).unwrap(), wire);
            assert_eq!(result.normalize_for_receipt(&call(json!({}))), Err(()));
        }
    }

    #[test]
    fn request_enable_rejects_unlisted_revocation_errors_and_extra_result_fields() {
        for wire in [
            json!({"op":"request_enable","status":"error","error":"provider_revoke_timeout"}),
            json!({"op":"request_enable","status":"error","error":"provider_revoking",
                "value":{"provider":PROVIDER,"enabled":true}}),
        ] {
            assert!(serde_json::from_value::<ProviderResult>(wire).is_err());
        }
    }

    #[test]
    fn stale_and_denied_provider_errors_remain_tied_to_the_requested_operation() {
        for request in [
            plugins(PluginMode::Active, true),
            plugins(PluginMode::Inactive, false),
            call(json!({})),
            ProviderRequest::RequestEnable {
                provider: PROVIDER.into(),
            },
        ] {
            for error in [
                ProviderError::ProviderChanged,
                ProviderError::ProviderDenied,
                ProviderError::ProviderDisabled,
                ProviderError::ProviderConsentInApp,
            ] {
                let result = ProviderResult::Error {
                    op: request.operation(),
                    error,
                };
                assert!(result.valid(&request));
                let serialized = serde_json::to_value(result).unwrap();
                assert!(serialized.get("value").is_none());
            }
        }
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

    fn batch(calls: Value) -> Value {
        json!({"op":"batch","provider":PROVIDER,"route_ref":REF,"calls":calls})
    }

    #[test]
    fn batch_accepts_only_same_route_calls_with_strict_earlier_bindings() {
        let first = json!({"tool":"a","arguments":{},"bindings":{}});
        let next = json!({"tool":"B_1.-","arguments":{"static":null},"bindings":{
            "":{"from":0,"path":[]},
            "value":{"from":0,"path":["",0,i32::MAX]}
        }});
        let valid = |wire: Value| {
            serde_json::from_value::<ProviderRequest>(wire).is_ok_and(|request| request.valid())
        };
        let wire = batch(json!([first, next]));
        let request: ProviderRequest = serde_json::from_value(wire.clone()).unwrap();
        assert!(request.valid());
        assert_eq!(serde_json::to_value(request).unwrap(), wire);
        assert!(valid(batch(json!(vec![&first; 32]))));
        assert!(!valid(batch(json!(vec![&first; 33]))));
        assert!(!valid(batch(json!([]))));
        for (key, value) in [
            ("provider", json!("missing-service")),
            ("route_ref", json!("A".repeat(32))),
            ("tool", json!("extra")),
        ] {
            let mut invalid = wire.clone();
            invalid[key] = value;
            assert!(!valid(invalid), "{key}");
        }
        for step in [
            Value::Null,
            json!({}),
            json!({"tool":"bad/name"}),
            json!({"tool":"a".repeat(129)}),
            json!({"tool":"b","route_ref":REF}),
            json!({"tool":"b","provider":PROVIDER}),
            json!({"tool":"b","arguments":null}),
            json!({"tool":"b","arguments":[]}),
            json!({"tool":"b","bindings":null}),
            json!({"tool":"b","bindings":[]}),
            json!({"tool":"b","arguments":{"x":null},"bindings":{"x":{"from":0,"path":[]}}}),
        ] {
            assert!(!valid(batch(json!([first, step]))), "{step}");
        }
        let bound = |binding: Value| batch(json!([first, {"tool":"b","bindings":{"x":binding}}]));
        assert!(valid(bound(json!({"from":0,"path":vec!["a"; 16]}))));
        for binding in [
            Value::Null,
            json!({"from":0}),
            json!({"path":[]}),
            json!({"from":0,"path":[],"extra":1}),
            json!({"from":0,"path":"x"}),
            json!({"from":0,"path":vec!["a"; 17]}),
        ] {
            assert!(!valid(bound(binding.clone())), "{binding}");
        }
        for index in [
            json!(1),
            json!(2),
            json!(-1),
            json!(0.0),
            json!("0"),
            Value::Null,
            json!(false),
        ] {
            assert!(!valid(bound(json!({"from":index,"path":[]}))), "{index}");
        }
        for part in [
            json!(-1),
            json!(2147483648_u64),
            json!(0.0),
            json!(true),
            Value::Null,
            json!({}),
            json!([]),
        ] {
            assert!(!valid(bound(json!({"from":0,"path":[part]}))), "{part}");
        }
    }

    #[test]
    fn batch_results_match_call_count_and_keep_errors_out_of_the_successful_prefix() {
        let request: ProviderRequest =
            serde_json::from_value(batch(json!([{"tool":"a"},{"tool":"b"}]))).unwrap();
        let success =
            json!({"resultType":"complete","content":[],"structuredContent":null,"isError":false});
        let valid = |value: Value| {
            serde_json::from_value::<ProviderResult>(json!({
                "op":"batch","status":"ok","value":value
            }))
            .unwrap()
            .valid(&request)
        };
        assert!(valid(json!({"results":[success,success]})));
        for error in [
            "tool_error",
            "invalid_binding",
            "provider_result_too_large",
            "invalid_request",
            "provider_changed",
            "provider_denied",
        ] {
            assert!(valid(
                json!({"results":[],"failed":{"index":0,"error":error}})
            ));
            assert!(valid(
                json!({"results":[success],"failed":{"index":1,"error":error}})
            ));
        }
        for failure in [
            Value::Null,
            json!({"index":0,"error":"provider_changed"}),
            json!({"index":2,"error":"provider_changed"}),
            json!({"index":1.0,"error":"tool_error"}),
            json!({"index":1,"error":"provider_outcome_unknown"}),
            json!({"index":1,"error":{ "provider_changed":null }}),
            json!({"index":1}),
            json!({"index":1,"error":"tool_error","message":"untrusted"}),
        ] {
            assert!(
                !valid(json!({"results":[success],"failed":failure})),
                "{failure}"
            );
        }
        for value in [
            json!({}),
            json!({"results":[success]}),
            json!({"results":[success,success,success]}),
            json!({"results":[success,success],"failed":{"index":2,"error":"invalid_request"}}),
            json!({"results":[success,success],"extra":null}),
            json!({"results":[{"resultType":"complete","content":[],"isError":true},success]}),
            json!({"results":[success,{"resultType":"complete","content":[{}]}]}),
        ] {
            assert!(!valid(value.clone()), "{value}");
        }
        let top_level_error: ProviderResult = serde_json::from_value(json!({
            "op":"batch","status":"error","error":"provider_changed"
        }))
        .unwrap();
        assert!(!top_level_error.valid(&request));
    }

    #[test]
    fn batch_packet_and_receipt_budget_counts_the_full_envelope() {
        let packet =
            |pad: &str| batch(json!([{"tool":"a","arguments":{"text":pad},"bindings":{}}]));
        let padding = "x".repeat(MAX_JSON_BYTES - packet("").to_string().len());
        for (pad, expected) in [(padding.clone(), true), (padding + "x", false)] {
            let request: ProviderRequest = serde_json::from_value(packet(&pad)).unwrap();
            assert_eq!(request.valid(), expected);
        }

        let request: ProviderRequest =
            serde_json::from_value(batch(json!([{"tool":"a"},{"tool":"b"}]))).unwrap();
        let first = json!({"resultType":"complete","content":[{"type":"text","text":"first"}]});
        let receipt = |pad: &str| {
            json!({"op":"batch","status":"ok","value":{"results":[first,{
                "resultType":"complete","content":[],"structuredContent":{"number":1.7976931348623157e308,"text":pad}
            }]}})
        };
        let pad = "x".repeat(MAX_JSON_BYTES - receipt("").to_string().len());
        let mut exact: ProviderResult = serde_json::from_value(receipt(&pad)).unwrap();
        assert!(exact.valid(&request));
        assert_eq!(exact.normalize_for_receipt(&request), Ok(()));
        assert_eq!(serde_json::to_value(exact).unwrap(), receipt(&pad));

        // A phone can spell the exponent one byte shorter, so a legal phone packet can expand.
        let phone_wire = receipt(&(pad + "x")).to_string().replace("e+308", "E308");
        assert_eq!(phone_wire.len(), MAX_JSON_BYTES);
        let mut expanded: ProviderResult = serde_json::from_str(&phone_wire).unwrap();
        assert!(!expanded.valid(&request));
        assert_eq!(expanded.normalize_for_receipt(&request), Ok(()));
        assert!(expanded.valid(&request));
        assert_eq!(
            serde_json::to_value(expanded).unwrap()["value"],
            json!({
                "results":[first],"failed":{"index":1,"error":"provider_result_too_large"}
            })
        );
    }
}

#[cfg(test)]
mod integration_tests {
    use super::tests::{call, java_boundary_wire, numeric_result_wire, plugin_row};
    use super::*;
    use crate::report::Report;
    use crate::state::{AppControlAdmission, Continuations, Hub, allowed_action};
    use axum::http::StatusCode;
    use axum::{Json, extract::State};
    use serde_json::json;
    use std::sync::{Arc, Mutex};

    const PROVIDER: &str = "example.provider/example.provider.Service";
    const REF: &str = "0123456789abcdef0123456789abcdef";

    async fn deliver_provider_result(
        hub: &Arc<Mutex<Hub>>,
        session: &Value,
        id: &str,
        outcome: &str,
        wire: &str,
    ) -> Result<Value, StatusCode> {
        crate::phone(
            State(hub.clone()),
            "/phone/result".parse().unwrap(),
            Json(json!({
                "session":session, "id":id, "outcome":outcome,
                "mcp_result":serde_json::from_str::<Value>(wire).unwrap()
            })),
        )
        .await
        .map(|reply| reply.0)
    }

    #[tokio::test]
    async fn java_boundary_receipts_keep_pairing_proofs_and_idempotent_delivery() {
        for request in [
            ProviderRequest::Plugins {
                mode: PluginMode::Active,
                show_tools: true,
            },
            call(json!({})),
        ] {
            let hub = Arc::new(Mutex::new(Hub::default()));
            let session = hub
                .lock()
                .unwrap()
                .connect(
                    vec!["android".into()],
                    AppControlAdmission::Unadmitted,
                    vec![],
                    0,
                )
                .unwrap()["session"]
                .clone();
            let submitted = hub
                .lock()
                .unwrap()
                .submit_provider(
                    "owner",
                    request.clone(),
                    Continuations {
                        receipt: true,
                        ..Continuations::default()
                    },
                )
                .unwrap();
            let id = submitted["id"].as_str().unwrap();
            let proof = submitted["receipt_proof"].as_str().unwrap();
            let wire = java_boundary_wire(request.operation());
            hub.lock().unwrap().poll();
            assert_eq!(
                deliver_provider_result(&hub, &session, id, "completed", &wire).await,
                Err(StatusCode::CONFLICT)
            );
            hub.lock().unwrap().claim(id).unwrap();
            assert_eq!(
                deliver_provider_result(&hub, &session, id, "denied", &wire).await,
                Err(StatusCode::BAD_REQUEST)
            );
            assert_eq!(
                deliver_provider_result(&hub, &json!("foreign-session"), id, "completed", &wire)
                    .await,
                Err(StatusCode::UNAUTHORIZED)
            );
            for _ in 0..2 {
                assert_eq!(
                    deliver_provider_result(&hub, &session, id, "completed", &wire).await,
                    Ok(json!({"ok":true}))
                );
            }
            {
                let h = hub.lock().unwrap();
                assert!(h.connected());
                assert!(h.receipt("other", id).is_err());
                assert!(h.receipt_with_proof(id, "invalid").is_err());
                let receipt = h.receipt_with_proof(id, proof).unwrap();
                assert_eq!(receipt["outcome"], "completed");
                assert_eq!(
                    receipt["mcp_result"],
                    json!({
                        "op":request.operation(), "status":"error", "error":"provider_result_too_large"
                    })
                );
                assert!(
                    serde_json::to_vec(&receipt["mcp_result"]).unwrap().len() <= MAX_JSON_BYTES
                );
            }

            // The same pairing can admit and complete another request after the bounded error.
            let next = hub
                .lock()
                .unwrap()
                .submit_provider("owner", request.clone(), Continuations::default())
                .unwrap();
            let next_id = next["id"].as_str().unwrap();
            assert_eq!(hub.lock().unwrap().poll()["request"]["id"], next_id);
            hub.lock().unwrap().claim(next_id).unwrap();
            let small = numeric_result_wire(request.operation(), "1.0E7,-0.0", 0);
            assert_eq!(
                deliver_provider_result(&hub, &session, next_id, "completed", &small).await,
                Ok(json!({"ok":true}))
            );
            assert_eq!(
                hub.lock().unwrap().receipt("owner", next_id).unwrap()["mcp_result"]["status"],
                "ok"
            );

            let cancelled = hub
                .lock()
                .unwrap()
                .submit_provider("owner", request, Continuations::default())
                .unwrap();
            let cancelled_id = cancelled["id"].as_str().unwrap();
            hub.lock()
                .unwrap()
                .cancel("owner", cancelled_id, None)
                .unwrap();
            assert_eq!(
                deliver_provider_result(&hub, &session, cancelled_id, "completed", &wire).await,
                Err(StatusCode::CONFLICT)
            );
            assert_eq!(
                hub.lock().unwrap().receipt("owner", cancelled_id).unwrap()["outcome"],
                "cancelled"
            );
        }
    }

    #[tokio::test]
    async fn oversized_malformed_phone_receipt_remains_rejected_and_uncommitted() {
        let hub = Arc::new(Mutex::new(Hub::default()));
        let session = hub
            .lock()
            .unwrap()
            .connect(
                vec!["android".into()],
                AppControlAdmission::Unadmitted,
                vec![],
                0,
            )
            .unwrap()["session"]
            .clone();
        let submitted = hub
            .lock()
            .unwrap()
            .submit_provider(
                "owner",
                ProviderRequest::Plugins {
                    mode: PluginMode::Active,
                    show_tools: true,
                },
                Continuations::default(),
            )
            .unwrap();
        let id = submitted["id"].as_str().unwrap();
        hub.lock().unwrap().poll();
        hub.lock().unwrap().claim(id).unwrap();
        let mut value: Value =
            serde_json::from_str(&java_boundary_wire(ProviderOperation::Plugins)).unwrap();
        value["value"]["providers"][0]["tools"]["nextCursor"] = json!("");
        assert!(serde_json::to_vec(&value).unwrap().len() > MAX_JSON_BYTES);
        assert_eq!(
            deliver_provider_result(&hub, &session, id, "completed", &value.to_string()).await,
            Err(StatusCode::BAD_REQUEST)
        );
        let h = hub.lock().unwrap();
        let receipt = h.receipt("owner", id).unwrap();
        assert_eq!(receipt["outcome"], "claimed");
        assert!(receipt.get("mcp_result").is_none());
        assert!(h.connected());
    }

    #[test]
    fn plugin_jobs_keep_android_pairing_mode_binding_and_receipt_proofs() {
        for mode in [PluginMode::Active, PluginMode::Inactive] {
            let request = ProviderRequest::Plugins {
                mode,
                show_tools: false,
            };
            let mut hub = Hub::default();
            assert!(
                hub.submit_provider("owner", request.clone(), Continuations::default())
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
                hub.submit_provider("owner", request.clone(), Continuations::default())
                    .is_err()
            );
            hub.add_targets(vec!["android".into()], vec![]).unwrap();
            assert!(
                hub.submit_provider(
                    "owner",
                    ProviderRequest::Plugins {
                        mode: PluginMode::Inactive,
                        show_tools: true
                    },
                    Continuations::default()
                )
                .is_err()
            );
            let submitted = hub
                .submit_provider(
                    "owner",
                    request,
                    Continuations {
                        receipt: true,
                        ..Continuations::default()
                    },
                )
                .unwrap();
            let id = submitted["id"].as_str().unwrap();
            let proof = submitted["receipt_proof"].as_str().unwrap();
            let polled = hub.poll();
            assert_eq!(polled["request"]["target"], "android");
            assert_eq!(
                polled["request"]["provider_request"],
                json!({
                    "op": "plugins", "mode": mode, "show_tools": false
                })
            );
            assert!(polled.get("provider_consent_offer").is_none());
            hub.claim(id).unwrap();
            let other = if mode == PluginMode::Active {
                PluginMode::Inactive
            } else {
                PluginMode::Active
            };
            let mismatch: Report = serde_json::from_value(json!({
                "mcp_result": {"op": "plugins", "status": "ok", "value": {"mode": other, "providers": []}}
            })).unwrap();
            assert_eq!(
                hub.finish(id, "completed", Some(mismatch), None),
                Err(StatusCode::BAD_REQUEST)
            );
            let row = plugin_row(mode, false);
            let report: Report = serde_json::from_value(json!({
                "mcp_result": {"op": "plugins", "status": "ok", "value": {"mode": mode, "providers": [row]}}
            })).unwrap();
            hub.finish(id, "completed", Some(report), None).unwrap();
            assert!(hub.receipt("another owner", id).is_err());
            assert!(hub.receipt_with_proof(id, "wrong proof").is_err());
            let receipt = hub.receipt_with_proof(id, proof).unwrap();
            assert_eq!(receipt["mcp_result"]["value"]["providers"][0], row);
        }
    }

    #[test]
    fn discovery_does_not_turn_request_enable_into_automatic_approval() {
        let mut hub = Hub::default();
        hub.connect(
            vec!["android".into()],
            AppControlAdmission::Enabled,
            vec![],
            0,
        )
        .unwrap();
        let discovery = hub
            .submit_provider(
                "owner",
                ProviderRequest::Plugins {
                    mode: PluginMode::Inactive,
                    show_tools: false,
                },
                Continuations::default(),
            )
            .unwrap();
        let discovery_id = discovery["id"].as_str().unwrap();
        assert!(hub.poll().get("provider_consent_offer").is_none());
        hub.claim(discovery_id).unwrap();
        let report: Report = serde_json::from_value(json!({
            "mcp_result": {"op": "plugins", "status": "ok", "value": {
                "mode": "inactive", "providers": [plugin_row(PluginMode::Inactive, false)]
            }}
        }))
        .unwrap();
        hub.finish(discovery_id, "completed", Some(report), None)
            .unwrap();
        let submitted = hub
            .submit_provider(
                "owner",
                ProviderRequest::RequestEnable {
                    provider: PROVIDER.into(),
                },
                Continuations::default(),
            )
            .unwrap();
        let id = submitted["id"].as_str().unwrap();
        let polled = hub.poll();
        assert_eq!(
            polled["provider_consent_offer"]["request"]["provider_request"]["op"],
            "request_enable"
        );
        assert_eq!(
            polled["provider_consent_offer"].as_object().unwrap().len(),
            1
        );
        assert!(polled["provider_consent_offer"].get("remaining_ms").is_none());
        assert!(polled["request"].is_null());
        hub.claim(id).unwrap();
        assert!(
            hub.receipt("owner", id)
                .unwrap()
                .get("mcp_result")
                .is_none()
        );
        hub.finish(id, "denied", None, None).unwrap();
        assert_eq!(hub.claim(id), Err(StatusCode::CONFLICT));
        let receipt = hub.receipt("owner", id).unwrap();
        assert_eq!(receipt["outcome"], "denied");
        assert!(receipt.get("mcp_result").is_none());
    }

    #[test]
    fn provider_changed_receipts_do_not_grant_a_replacement_route() {
        let mut hub = Hub::default();
        hub.connect(
            vec!["android".into()],
            AppControlAdmission::Unadmitted,
            vec![],
            0,
        )
        .unwrap();
        let submitted = hub
            .submit_provider("owner", call(json!({})), Continuations::default())
            .unwrap();
        let id = submitted["id"].as_str().unwrap();
        assert_eq!(hub.poll()["request"]["provider_request"]["route_ref"], REF);
        hub.claim(id).unwrap();
        let report: Report = serde_json::from_value(json!({
            "mcp_result": {"op": "call", "status": "error", "error": "provider_changed"}
        }))
        .unwrap();
        hub.finish(id, "completed", Some(report), None).unwrap();
        assert_eq!(
            hub.receipt("owner", id).unwrap()["mcp_result"],
            json!({
                "op": "call", "status": "error", "error": "provider_changed"
            })
        );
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
