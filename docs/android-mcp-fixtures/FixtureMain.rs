use serde_json::{Value, json};
type JsonObject = serde_json::Map<String, Value>;
type ToolReply = Result<Value, &'static str>;
mod mcp_provider;
mod modules;
use mcp_provider::{ProviderRequest, ProviderResult};

// PRODUCTION_HELPERS
fn request(value: &Value) -> Option<ProviderRequest> {
    let request: ProviderRequest = serde_json::from_value(value.clone()).ok()?;
    request.valid().then_some(request)
}
fn accepts(value: &Value, request: &ProviderRequest) -> bool {
    serde_json::from_value::<ProviderResult>(value.clone()).is_ok_and(|result| result.valid(request))
}
fn main() {
    let path = std::env::args().nth(1).expect("fixture path");
    let data: Value = serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap();
    let mut counts = serde_json::Map::new();
    for case in data["valid_discovery"].as_array().unwrap() {
        let args = case["request"]["params"]["arguments"].as_object().unwrap().clone();
        let parsed = modules::plugins(args).expect("valid mcp_get example");
        assert_eq!(serde_json::to_value(parsed).unwrap(), case["expected_provider_request"], "{}", case["case"]);
        let request = request(&case["expected_provider_request"]).expect("valid queued request");
        assert!(accepts(&case["expected_mcp_result"], &request), "{}", case["case"]);
    }
    counts.insert("valid_discovery".into(), json!(data["valid_discovery"].as_array().unwrap().len()));
    for case in data["invalid_mcp_get"].as_array().unwrap() {
        let args = case["request"]["params"]["arguments"].as_object().unwrap().clone();
        let rejected = if args.contains_key("mode") { modules::plugins(args).is_err() } else { modules::discover(args).is_err() };
        assert!(rejected, "{}", case["case"]);
    }
    counts.insert("invalid_mcp_get".into(), json!(data["invalid_mcp_get"].as_array().unwrap().len()));
    for case in data["legacy_static_requests"].as_array().unwrap() {
        assert!(modules::discover(case["params"]["arguments"].as_object().unwrap().clone()).is_ok());
    }
    counts.insert("legacy_static_requests".into(), json!(data["legacy_static_requests"].as_array().unwrap().len()));
    for case in data["invalid_provider_requests"].as_array().unwrap() {
        assert!(request(&case["provider_request"]).is_none(), "{}", case["case"]);
    }
    counts.insert("invalid_provider_requests".into(), json!(data["invalid_provider_requests"].as_array().unwrap().len()));
    for group in ["invalid_results", "legacy_description_compatibility", "standalone_tools_results"] {
        for case in data[group].as_array().unwrap() {
            let request = request(&case["provider_request"]).expect("result fixture request");
            let expected = case["expected"] != "reject";
            assert_eq!(accepts(&case["mcp_result"], &request), expected, "{}", case["case"]);
        }
        counts.insert(group.into(), json!(data[group].as_array().unwrap().len()));
    }
    for case in data["workflow_requests"].as_object().unwrap().values() {
        let args = case["params"]["arguments"].as_object().unwrap().clone();
        if case["params"]["name"] == "mcp_get" {
            assert!(modules::plugins(args).unwrap().valid());
        } else {
            let (source, args) = modules::route(args).expect("workflow route");
            assert_eq!(source, "apps");
            assert!(request(&Value::Object(args)).is_some());
        }
    }
    counts.insert("workflow_requests".into(), json!(data["workflow_requests"].as_object().unwrap().len()));
    let receipt_request = request(&data["valid_discovery"][0]["expected_provider_request"]).unwrap();
    for key in ["completed_body", "completed_error_body"] {
        assert!(accepts(&data["receipt_examples"][key]["mcp_result"], &receipt_request));
    }
    counts.insert("receipt_mcp_results".into(), json!(2));
    let numeric_path = std::env::args().nth(2).expect("JVM numeric report path");
    let cases: Value = serde_json::from_str(&std::fs::read_to_string(numeric_path).unwrap()).unwrap();
    let mut measurements = Vec::new();
    for case in cases.as_array().unwrap() {
        let request = request(&case["provider_request"]).expect("numeric fixture request");
        let wire = case["wire"].as_str().unwrap();
        assert_eq!(wire.len(), case["java_bytes"].as_u64().unwrap() as usize);
        let mut result: ProviderResult = serde_json::from_str(wire).expect("numeric result envelope");
        let native_bytes = serde_json::to_vec(&result).unwrap().len();
        assert_eq!(native_bytes, case["native_bytes"].as_u64().unwrap() as usize, "{}", case["case"]);
        let original = result.clone();
        let normalized = result.normalize_for_receipt(&request);
        let expected = case["native_receipt"].as_str().unwrap();
        let stored_bytes = match expected {
            "ok" => {
                assert_eq!(normalized, Ok(()), "{}", case["case"]);
                assert!(result.valid(&request));
                assert!(result == original);
                assert_eq!(native_bytes, 16_384);
                Some(serde_json::to_vec(&result).unwrap().len())
            }
            "size_error" => {
                assert!(!original.valid(&request));
                assert_eq!(normalized, Ok(()), "{}", case["case"]);
                assert!(result.valid(&request));
                assert_eq!(serde_json::to_value(&result).unwrap(), json!({
                    "op":case["provider_request"]["op"], "status":"error", "error":"provider_result_too_large"
                }));
                let size = serde_json::to_vec(&result).unwrap().len();
                assert!(size <= 16_384);
                Some(size)
            }
            "reject" => {
                assert_eq!(normalized, Err(()), "{}", case["case"]);
                assert!(result == original);
                assert!(!result.valid(&request));
                None
            }
            _ => panic!("Unknown numeric fixture disposition"),
        };
        measurements.push(json!({
            "case":case["case"], "java_utf8_bytes":wire.len(), "native_utf8_bytes":native_bytes,
            "android_helper":case["android_helper"], "native_disposition":expected,
            "accepted_result_utf8_bytes":stored_bytes
        }));
    }
    std::fs::write(std::env::args().nth(3).expect("numeric measurement path"), serde_json::to_vec_pretty(&measurements).unwrap()).unwrap();
    counts.insert("numeric_receipt_boundaries".into(), json!(measurements.len()));
    println!("{}", Value::Object(counts));
}
