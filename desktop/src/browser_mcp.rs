//! Validate extension calls before dispatch.
#[path = "browser_user_scripts.rs"]
mod browser_user_scripts;
use serde_json::{Value, json};
use std::sync::OnceLock;
pub fn tools() -> &'static Value {
    static TOOLS: OnceLock<Value> = OnceLock::new();
    TOOLS.get_or_init(|| {
        serde_json::from_str(include_str!("../../extension/tools.json"))
            .expect("embedded browser tool schema is valid JSON")
    })
}

fn request_id() -> Result<String, String> {
    let mut bytes = [0_u8; 16];
    getrandom::getrandom(&mut bytes)
        .map_err(|error| format!("Request ID generation failed: {error}"))?;
    Ok(bytes.iter().map(|byte| format!("{byte:02x}")).collect())
}

use control_core::{checked_id, validate};
fn install_userscript_arguments(arguments: &Value) -> Result<(), String> {
    use sha2::{Digest, Sha256};
    let target = arguments["target_token"].as_str().unwrap_or("");
    let origin = arguments["expected_origin"].as_str().unwrap_or("");
    let url = url::Url::parse(origin).map_err(|_| "Expected an exact HTTP or HTTPS origin")?;
    let scoped = matches!(url.scheme(), "http" | "https")
        && url
            .host_str()
            .is_some_and(|host| !host.contains(['*', '%']))
        && url.username().is_empty()
        && url.password().is_none()
        && url.origin().ascii_serialization() == origin;
    if !scoped || target.is_empty() {
        return Err("Expected an exact HTTP or HTTPS origin and current target token".into());
    }
    let source = arguments["script_source"].as_str().unwrap_or("");
    if source.is_empty() {
        return Err("Userscript source must be nonempty text".into());
    }
    let is_sha256 = |text: &str| {
        text.len() == 64
            && text
                .bytes()
                .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
    };
    if let Some(previous) = arguments.get("previous_sha256") {
        if !previous.as_str().is_some_and(is_sha256) {
            return Err("Invalid previous SHA-256".into());
        }
    }
    let expected = arguments["source_sha256"].as_str().unwrap_or("");
    if !is_sha256(expected) || format!("{:x}", Sha256::digest(source.as_bytes())) != expected {
        return Err("Userscript SHA-256 mismatch".into());
    }
    Ok(())
}

fn validate_tool(name: &str, arguments: &Value) -> Result<(), String> {
    let definition = tools()
        .as_array()
        .expect("tool array")
        .iter()
        .find(|tool| tool["name"] == name)
        .ok_or("Unknown browser tool")?;
    validate(&definition["inputSchema"], arguments, "arguments")
}

pub fn command(name: &str, arguments: Value) -> Result<Value, String> {
    validate_tool(name, &arguments)?;
    match name {
        "manage_userscript" => browser_user_scripts::lifecycle(&arguments)?,
        "userscript_catalog" => browser_user_scripts::catalog(&arguments)?,
        "manage_extensions" => browser_user_scripts::extension_admin(&arguments)?,
        "control_backup" => browser_user_scripts::backup(&arguments)?,
        _ => {}
    }
    if name == "install_userscript" {
        install_userscript_arguments(&arguments)?;
    }
    if name == "viewport" {
        let keys = ["width", "height", "device_scale_factor", "mobile"];
        if arguments["action"] == "set" && keys.iter().any(|key| arguments.get(key).is_none()) {
            return Err("Viewport set requires dimensions, scale and mobile".into());
        }
        if arguments["action"] == "reset" && keys.iter().any(|key| arguments.get(key).is_some()) {
            return Err("Viewport reset accepts no dimensions, scale or mobile".into());
        }
    }
    if name == "window_bounds" {
        let has_width = arguments.get("width").is_some();
        let has_height = arguments.get("height").is_some();
        if (arguments["action"] == "resize" && (!has_width || !has_height))
            || (arguments["action"] == "read" && (has_width || has_height))
        {
            return Err("Only window resize requires width and height".into());
        }
    }
    let mut arguments = arguments
        .as_object()
        .cloned()
        .ok_or("Tool arguments must be an object")?;
    if name == "request_status" {
        let id = checked_id(
            arguments
                .get("request_id")
                .ok_or("request_id is required")?,
        )?;
        return Ok(json!({"operation":"status","request_id":id}));
    }
    let id = match arguments.remove("request_id") {
        Some(value) => checked_id(&value)?.to_owned(),
        None if [
            "bridge_status",
            "native_health",
            "list_tabs",
            "snapshot",
            "screenshot",
        ]
        .contains(&name) =>
        {
            request_id()?
        }
        None => return Err("Explicit stable request_id required for browser actions".into()),
    };
    let generation = arguments
        .remove("expected_generation")
        .unwrap_or(Value::Null);
    if name == "native_health" {
        return Ok(json!({"operation":"native_health","request_id":id}));
    }
    if !generation.is_null() && !generation.is_string() {
        return Err("expected_generation must be a string".into());
    }
    Ok(json!({"request_id":id,"name":name,"arguments":arguments,"expected_generation":generation}))
}

pub fn execute_js(
    js: &str,
    target_token: Option<String>,
    cancelled: impl Fn() -> bool + 'static,
) -> Result<Value, String> {
    if cancelled() {
        return Err("Browser JS cancelled before dispatch".into());
    }
    let status = crate::browser_native::dispatch(command("bridge_status", json!({}))?)?;
    let generation = status["generation"]
        .as_str()
        .ok_or("Extension generation unavailable")?;
    let mut args = json!({"js":js,"expected_generation":generation,"request_id":request_id()?});
    if let Some(token) = target_token {
        args["target_token"] = json!(token);
    }
    if cancelled() {
        return Err("Cancelled before browser dispatch".into());
    }
    let mut response = crate::browser_native::dispatch(command("control_js", args)?)?;
    if response["state"] == "completed" && response["result"]["state"] == "error" {
        response["state"] = json!("error");
        response["error"] = response["result"]["error"].clone();
    }
    Ok(response)
}

pub fn content(name: &str, value: Value) -> Value {
    let is_error = value.get("state").and_then(Value::as_str) != Some("completed")
        || value.get("error").is_some();
    if name == "screenshot" && !is_error {
        if let (Some(data), Some(mime)) = (
            value.pointer("/result/data").and_then(Value::as_str),
            value.pointer("/result/mimeType").and_then(Value::as_str),
        ) {
            if !data.is_empty() && ["image/jpeg", "image/png"].contains(&mime) {
                let metadata = json!({"state":value["state"],"generation":value.get("generation"),"request_id":value.get("request_id"),"active_selection_changed":value.pointer("/result/active_selection_changed")});
                return json!({"content":[
                    {"type":"image","data":data,"mimeType":mime},
                    {"type":"text","text":serde_yaml::to_string(&metadata).unwrap_or_default()}
                ],"structuredContent":metadata,"isError":false});
            }
        }
        return json!({"content":[{"type":"text","text":"Invalid screenshot response; inspect the target before retrying"}],"isError":true});
    }
    json!({"content":[{"type":"text","text":serde_yaml::to_string(&value).unwrap_or_else(|_| value.to_string())}],"structuredContent":value,"isError":is_error})
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn download_status_schema_requires_explicit_scope_and_generation() {
        let args = json!({"request_id":"downloads-schema","expected_generation":"current","started_after":"2026-11-02T00:00:00.000Z","started_before":"2026-11-02T00:01:00.000Z","basenames":["Train.csv"],"max_results":2});
        let request = command("download_status", args.clone()).unwrap();
        assert_eq!(request["expected_generation"], "current");
        for key in [
            "request_id",
            "expected_generation",
            "started_after",
            "started_before",
            "basenames",
            "max_results",
        ] {
            let mut missing = args.clone();
            missing.as_object_mut().unwrap().remove(key);
            assert!(
                command("download_status", missing).is_err(),
                "missing {key}"
            );
        }
        for value in [json!(0), json!(21), json!(1.5)] {
            let mut invalid = args.clone();
            invalid["max_results"] = value;
            assert!(command("download_status", invalid).is_err());
        }
    }

    #[test]
    fn userscript_install_pins_origin_sha_and_generation_before_dispatch() {
        let hash = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824";
        let args = json!({"target_token":"fixture","expected_origin":"https://vivarium.st","script_source":"hello",
            "source_sha256":hash,"expected_generation":"fixture-generation","request_id":"userscript-fixture"});
        let request = command("install_userscript", args.clone()).unwrap();
        assert_eq!(request["expected_generation"], "fixture-generation");
        assert_eq!(request["name"], "install_userscript");
        for origin in ["http://localhost:8080", "https://example.test:8443"] {
            let mut local = args.clone();
            local["expected_origin"] = json!(origin);
            assert!(command("install_userscript", local).is_ok());
        }
        for (key, invalid) in [
            ("source_sha256", "bad"),
            ("expected_origin", "https://vivarium.st/path"),
            ("expected_origin", "https://user@example.test"),
            ("target_token", ""),
            ("previous_sha256", "bad"),
        ] {
            let mut rejected = args.clone();
            rejected[key] = json!(invalid);
            assert!(command("install_userscript", rejected).is_err(), "{key}");
        }
    }

    #[test]
    fn schema_and_mutation_identity_are_preserved() {
        let all = tools().as_array().unwrap();
        let names: std::collections::HashSet<_> = all
            .iter()
            .map(|tool| tool["name"].as_str().unwrap())
            .collect();
        assert_eq!(all.len(), names.len(), "tool action names must be unique");
        for name in [
            "open_tab",
            "open_script_manager",
            "install_userscript",
            "manage_userscript",
            "userscript_catalog",
            "manage_extensions",
            "click",
            "move",
            "move_at",
            "fill",
            "navigate",
            "reload",
            "evaluate_script",
        ] {
            assert!(
                command(name, json!({}))
                    .unwrap_err()
                    .contains("is required")
            );
            let schema = &all.iter().find(|tool| tool["name"] == name).unwrap()["inputSchema"];
            assert!(
                schema["required"]
                    .as_array()
                    .unwrap()
                    .contains(&json!("request_id"))
            );
            assert!(
                schema["required"]
                    .as_array()
                    .unwrap()
                    .contains(&json!("expected_generation"))
            );
        }
        let action = command("click", json!({"target_token":"opaque", "expected_generation":"generation", "request_id":"fixed-id", "ref":"snapshot:e1"})).unwrap();
        assert_eq!(
            action,
            json!({"name":"click","arguments":{"target_token":"opaque","ref":"snapshot:e1"},"request_id":"fixed-id","expected_generation":"generation"})
        );
        assert!(command("not-a-tool", json!({})).is_err());
        assert!(command("click", json!({"request_id":"invalid id"})).is_err());
    }

    #[test]
    fn exact_runtime_schema_rejects_invalid_actions_before_dispatch() {
        let base =
            json!({"target_token":"target", "expected_generation":"generation", "request_id":"id"});
        assert!(
            command("snapshot", json!({"request_id":"id"}))
                .unwrap_err()
                .contains("required")
        );
        let mut args = base.clone();
        args["x"] = json!(-1);
        args["y"] = json!(2);
        assert!(
            command("click_at", args.clone())
                .unwrap_err()
                .contains("range")
        );
        assert!(command("scroll", args).is_ok());
        let mut args = base.clone();
        args["unknown"] = json!(true);
        assert!(
            command("snapshot", args)
                .unwrap_err()
                .contains("Unknown argument")
        );
        let mut args = base;
        args["ref"] = json!("ref");
        args["values"] = json!([3]);
        assert!(
            command("select_option", args)
                .unwrap_err()
                .contains("invalid type")
        );
        assert!(command("open_tab", json!({"url":"https://example.com","request_id":"id","expected_generation":"g","active":true})).unwrap_err().contains("invalid value"));
    }

    #[test]
    fn purposeful_pointer_actions_require_target_and_stable_receipt() {
        let base = json!({"target_token":"target", "expected_generation":"generation", "request_id":"pointer-1"});
        for (name, fields) in [
            ("move", json!({"ref":"aabb:e1"})),
            ("move_at", json!({"x":20,"y":30})),
        ] {
            let mut args = base.clone();
            args.as_object_mut()
                .unwrap()
                .extend(fields.as_object().unwrap().clone());
            let action = command(name, args.clone()).unwrap();
            assert_eq!(action["name"], name);
            assert_eq!(action["request_id"], "pointer-1");
            args.as_object_mut().unwrap().remove("request_id");
            assert!(command(name, args).is_err());
        }
        let mut invalid = base;
        invalid["x"] = json!(-1);
        invalid["y"] = json!(2);
        assert!(command("move_at", invalid).unwrap_err().contains("range"));
    }

    #[test]
    fn screenshot_is_an_mcp_image_not_a_base64_text_dump() {
        let result = content(
            "screenshot",
            json!({"state":"completed","generation":"g","request_id":"s","result":{"mimeType":"image/jpeg","data":"aGVsbG8="}}),
        );
        assert_eq!(result["content"][0]["type"], "image");
        assert_eq!(result["content"][0]["mimeType"], "image/jpeg");
        assert!(
            !result["content"][1]["text"]
                .as_str()
                .unwrap()
                .contains("aGVsbG8=")
        );
        let failed = content(
            "screenshot",
            json!({"state":"profile_mismatch","dispatched":false}),
        );
        assert_eq!(failed["isError"], true);
        assert_eq!(failed["content"][0]["type"], "text");
    }
}
