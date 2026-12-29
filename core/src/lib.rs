use serde_json::Value;
#[cfg(feature = "scripts")]
pub mod script_engine;
#[cfg(feature = "scripts")]
pub mod script_store;
#[cfg(feature = "scripts")]
pub mod script_runs;
#[cfg(feature = "scripts")]
pub mod script_history;
#[cfg(feature = "scripts")]
pub mod portable_sync;

pub const WEBVIEW: &[(&str, &str)] = &[
    ("bridge_status", "browsers"),
    ("list_tabs", "cdp_tabs"),
    ("open_tab", "browser_open"),
    ("snapshot", "browser_snapshot"),
    ("click", "browser_click"),
    ("fill", "browser_fill"),
    ("scroll", "browser_scroll"),
    ("reload", "browser_reload"),
    ("focus_tab", "cdp_select"),
];

pub fn is_browser_route(tool: &str) -> bool {
    WEBVIEW.iter().any(|(_, route)| tool == *route)
}

#[derive(Clone, Copy)]
pub enum Browser {
    Desktop,
    WebView,
}

impl Browser {
    pub fn schema(self) -> Value {
        let limit = match self {
            Self::Desktop => 500_000,
            Self::WebView => 65_536,
        };
        let mut schema = serde_json::json!({"type":"object","properties":{"js":{"type":"string","maxLength":limit}},"required":["js"],"additionalProperties":false});
        if matches!(self, Self::Desktop) {
            schema["properties"]["target_token"] =
                serde_json::json!({"type":"string","maxLength":256});
        }
        schema
    }

    pub fn request(self, mut args: Value) -> Result<(String, Option<String>), String> {
        validate(&self.schema(), &args, "browser")?;
        let Value::String(js) = args["js"].take() else {
            return Err("js is required".into());
        };
        if matches!(self, Self::WebView) && js.len() > 65_536 {
            return Err("Script exceeds WebView byte limit".into());
        }
        let target = args["target_token"].as_str().map(str::to_owned);
        Ok((js, target))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn shared_requests_preserve_targets() {
        let args = serde_json::json!({"js":"control.tabs()","target_token":"doc"});
        assert!(Browser::WebView.request(args.clone()).is_err());
        assert_eq!(
            Browser::Desktop.request(args).unwrap().1.as_deref(),
            Some("doc")
        );
        for client in [Browser::Desktop, Browser::WebView] {
            assert!(client.request(serde_json::json!({"js":3})).is_err());
            assert!(client.request(serde_json::json!({"js":"help()"})).is_ok());
        }
    }
}

pub fn checked_id(value: &Value) -> Result<&str, String> {
    let id = value.as_str().ok_or("request_id must be a string")?;
    if id.is_empty()
        || id.len() > 120
        || !id
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || b"._-".contains(&byte))
    {
        return Err(
            "Stable request_id must contain 1-120 letters, digits, dots, underscores or hyphens"
                .into(),
        );
    }
    Ok(id)
}

// Validate the exact action schema before opening the native socket. The integrated
// dispatcher merges properties for discovery; that broader schema is not authority.
pub fn validate(schema: &Value, value: &Value, field: &str) -> Result<(), String> {
    let valid = match schema["type"].as_str() {
        Some("object") => value.is_object(),
        Some("string") => value.is_string(),
        Some("boolean") => value.is_boolean(),
        Some("number") => value.is_number(),
        Some("integer") => value.is_i64() || value.is_u64(),
        Some("array") => value.is_array(),
        _ => false,
    };
    if !valid {
        return Err(format!("{field} has invalid type"));
    }
    if let Some(choices) = schema["enum"].as_array() {
        if !choices.contains(value) {
            return Err(format!("{field} has invalid value"));
        }
    }
    if let Some(object) = value.as_object() {
        if let Some(required) = schema["required"].as_array() {
            for key in required.iter().filter_map(Value::as_str) {
                if !object.contains_key(key) {
                    return Err(format!("{field}.{key} is required"));
                }
            }
        }
        for (key, item) in object {
            let property = schema["properties"]
                .get(key)
                .ok_or_else(|| format!("Unknown argument {field}.{key}"))?;
            validate(property, item, &format!("{field}.{key}"))?;
        }
    }
    if let Some(text) = value.as_str() {
        if schema["maxLength"]
            .as_u64()
            .is_some_and(|max| text.chars().count() as u64 > max)
        {
            return Err(format!("{field} exceeds length limit"));
        }
    }
    if let Some(number) = value.as_f64() {
        if schema["minimum"].as_f64().is_some_and(|min| number < min)
            || schema["maximum"].as_f64().is_some_and(|max| number > max)
        {
            return Err(format!("{field} is out of range"));
        }
    }
    if let Some(items) = value.as_array() {
        if schema["minItems"]
            .as_u64()
            .is_some_and(|min| (items.len() as u64) < min)
            || schema["maxItems"]
                .as_u64()
                .is_some_and(|max| items.len() as u64 > max)
        {
            return Err(format!("{field} has invalid item count"));
        }
        for item in items {
            validate(&schema["items"], item, field)?;
        }
    }
    Ok(())
}
