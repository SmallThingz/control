use super::*;
use axum::body::{Body, to_bytes};
use axum::extract::Request;
use axum::response::Response;
use tower::ServiceExt;

const CURRENT: &str = "2026-07-28";
const RETIRED: [&str; 4] = ["2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25"];

#[test]
fn paired_phone_can_resize_one_shared_script_history() {
    let hub = Arc::new(Mutex::new(Hub::default()));
    let device = |path: &str, payload| {
        phone_request(hub.clone(), path.parse().unwrap(), payload).map(|json| json.0)
    };
    let connected = device("/phone/session", json!({
        "targets": ["android"], "script_history_limit": 257
    })).unwrap();
    assert_eq!(connected["script_history_limit_supported"], true);
    let pairing = connected["session"].as_str().unwrap();
    {
        let mut hub = hub.lock().unwrap();
        let (_, history) = hub.script_data(pairing).unwrap();
        let result = rmcp::model::CallToolResult::structured(json!({}));
        for index in 0..257 {
            let owner = if index == 0 { "first-agent" } else { "second-agent" };
            let call = script_history::ScriptHistory::capture("mode", &Default::default());
            history.record(owner, call, &result, false);
        }
    }
    let first_rows = || {
        hub.lock().unwrap().script_data(pairing).unwrap().1
            .page("first-agent", 10, None).unwrap()["entries"].as_array().unwrap().len()
    };
    assert_eq!(first_rows(), 1);
    for invalid in [json!(255), json!(65537), json!(256.5), json!("256")] {
        assert_eq!(device("/phone/poll", json!({
            "session": pairing, "script_history_limit": invalid
        })).unwrap_err(), StatusCode::BAD_REQUEST);
    }
    assert!(device("/phone/poll", json!({
        "session": "wrong", "script_history_limit": 256
    })).is_err());
    assert_eq!(first_rows(), 1);
    device("/phone/poll", json!({"session":pairing, "script_history_limit":256})).unwrap();
    assert_eq!(first_rows(), 0);
}

fn app() -> Router {
    let hub = Arc::new(Mutex::new(Hub::default()));
    mcp_router(move || Ok(Phone::new(hub.clone(), None)))
}

async fn post(
    app: &Router,
    method: &str,
    params: Value,
    version: Option<&str>,
    bearer: Option<&str>,
) -> Response {
    let mut req = Request::builder()
        .method("POST")
        .uri("/mcp")
        .header("Host", "localhost")
        .header("Content-Type", "application/json")
        .header("Accept", "application/json, text/event-stream")
        .header("Mcp-Method", method);
    if let Some(name) = params.get("name").and_then(Value::as_str) {
        req = req.header("Mcp-Name", name);
    }
    if let Some(version) = version {
        req = req.header("MCP-Protocol-Version", version);
    }
    if let Some(token) = bearer {
        req = req.header("Authorization", format!("Bearer {token}"));
    }
    let message = json!({"jsonrpc":"2.0","id":1,"method":method,"params":params});
    app.clone()
        .oneshot(req.body(Body::from(message.to_string())).unwrap())
        .await
        .unwrap()
}

pub(super) async fn rpc(app: &Router, bearer: &str, method: &str, mut params: Value) -> Response {
    for (key, value) in meta(CURRENT).as_object().unwrap() {
        params["_meta"][key] = value.clone();
    }
    post(app, method, params, Some(CURRENT), Some(bearer)).await
}

pub(super) async fn reply(response: Response) -> Value {
    assert!(!response.headers().contains_key("mcp-session-id"));
    let bytes = to_bytes(response.into_body(), 512 * 1024).await.unwrap();
    let rpc: Value = serde_json::from_slice(&bytes).unwrap();
    assert_eq!(rpc["id"], 1);
    rpc
}

fn meta(version: &str) -> Value {
    json!({
        "io.modelcontextprotocol/protocolVersion":version,
        "io.modelcontextprotocol/clientCapabilities":{},
        "io.modelcontextprotocol/clientInfo":{"name":"wire-test","version":"1"}
    })
}

fn assert_unsupported(rpc: &Value, requested: &str) {
    assert!(rpc.get("result").is_none(), "{rpc}");
    assert_eq!(rpc["error"]["code"], -32022);
    assert_eq!(rpc["error"]["data"]["requested"], requested);
    assert_eq!(rpc["error"]["data"]["supported"], json!([CURRENT]));
}

#[tokio::test]
async fn no_revision_can_open_an_initialize_session() {
    let app = app();
    for version in RETIRED.into_iter().chain([CURRENT]) {
        let params = json!({"protocolVersion":version,"capabilities":{},"clientInfo":{"name":"wire-test","version":"1"}});
        for header in [None, Some(version)] {
            let response = post(&app, "initialize", params.clone(), header, None).await;
            assert_unsupported(&reply(response).await, version);
        }
    }
}

#[tokio::test]
async fn inline_requests_require_current_version_and_protocol_metadata() {
    let app = app();
    for old in RETIRED {
        for method in ["server/discover", "tools/list"] {
            let response = post(&app, method, json!({"_meta":meta(old)}), Some(old), None).await;
            assert_eq!(response.status(), StatusCode::BAD_REQUEST, "{method} {old}");
            assert_unsupported(&reply(response).await, old);
        }
        for (header, metadata) in [(old, CURRENT), (CURRENT, old)] {
            let params = json!({"name":"mode","arguments":{},"_meta":meta(metadata)});
            let response = post(&app, "tools/call", params, Some(header), None).await;
            assert_eq!(response.status(), StatusCode::BAD_REQUEST);
        }
        let response = post(&app, "tools/list", json!({}), Some(old), None).await;
        assert_eq!(response.status(), StatusCode::BAD_REQUEST);
    }
    for (version, params) in [
        (None, json!({})),
        (Some(CURRENT), json!({})),
        (None, json!({"_meta":meta(CURRENT)})),
    ] {
        let response = post(&app, "tools/list", params, version, None).await;
        assert_eq!(response.status(), StatusCode::BAD_REQUEST);
    }
    let response = post(
        &app,
        "server/discover",
        json!({"_meta":meta(CURRENT)}),
        Some(CURRENT),
        None,
    )
    .await;
    assert_eq!(response.status(), StatusCode::OK);
    assert_eq!(
        reply(response).await["result"]["supportedVersions"],
        json!([CURRENT])
    );
}

#[tokio::test]
async fn advertised_read_only_hints_exclude_mixed_and_mutating_tools() {
    let response = post(&app(), "tools/list", json!({"_meta":meta(CURRENT)}), Some(CURRENT), None).await;
    let result = reply(response).await;
    let mut readers = Vec::new();
    for tool in result["result"]["tools"].as_array().unwrap() {
        if tool["annotations"]["readOnlyHint"] == true {
            assert_eq!(tool["annotations"]["destructiveHint"], false);
            readers.push(tool["name"].as_str().unwrap());
        }
    }
    readers.sort_unstable();
    assert_eq!(readers, ["context", "mcp_get", "mode", "read", "skills"]);
}

#[tokio::test]
async fn public_script_reads_its_catalog_without_importing_receipts_or_inbox() {
    use std::sync::atomic::{AtomicUsize, Ordering};

    let token = "a".repeat(64);
    let hub = Arc::new(Mutex::new(Hub::default()));
    let device = |op: &str, fields: Value| {
        phone_request(hub.clone(), format!("/phone/{op}").parse().unwrap(), fields)
            .unwrap()
            .0
    };
    let session =
        device("session", json!({"targets":["android"],"app_control":true}))["session"].clone();
    let files = tempfile::tempdir().unwrap();
    std::fs::write(files.path().join("topics.sqlite3"), []).unwrap();
    let inbox_reads = Arc::new(AtomicUsize::new(0));
    let reads = inbox_reads.clone();
    let topics = Arc::new(move |_: &str, args: &Value| {
        assert_eq!(args["action"], "inbox");
        reads.fetch_add(1, Ordering::Relaxed);
        Ok(json!({"batch_id":"wire","messages":[{"text":"pending topic fixture"}]}))
    });
    let services =
        Arc::new(app_tools::AppTools::open(files.path().to_path_buf(), Some(topics)).unwrap());
    let service_hub = hub.clone();
    let router = mcp_router(move || Ok(Phone::new(service_hub.clone(), Some(services.clone()))));
    let app = authenticated_mcp(router, token.clone(), None);
    let call = async |name: &str, arguments: Value| {
        let mut metadata = meta(CURRENT);
        metadata["openai/session"] = json!("fixture-conversation");
        let response = post(
            &app,
            "tools/call",
            json!({"name":name,"arguments":arguments,"_meta":metadata}),
            Some(CURRENT),
            Some(&token),
        )
        .await;
        assert_eq!(response.status(), StatusCode::OK);
        reply(response).await["result"].clone()
    };

    let mode = call("mode", json!({})).await;
    assert!(
        mode["content"][1]["text"]
            .as_str()
            .unwrap()
            .contains("pending topic fixture")
    );
    let status: Value = serde_json::from_str(mode["content"][0]["text"].as_str().unwrap()).unwrap();
    let request_key = format!(
        "{}.{}.{}",
        status["request_scope"].as_str().unwrap(),
        status["request_time"],
        "a".repeat(64)
    );
    let keyed = json!({"request_key":request_key});
    let direct = call(
        "mcp",
        json!({"source":"apps","tool":"providers","arguments":keyed}),
    )
    .await;
    let issued: Value =
        serde_json::from_str(direct["content"][0]["text"].as_str().unwrap()).unwrap();
    let id = &issued["id"];
    assert_eq!(
        device("poll", json!({"session":session}))["request"]["id"],
        *id
    );
    device("claim", json!({"session":session,"id":id}));
    let report = json!({"op":"providers","status":"ok","value":{"providers":[]}});
    device(
        "result",
        json!({"session":session,"id":id,"outcome":"completed","mcp_result":report}),
    );
    let access = json!({"op":"get","id":id,"receipt_proof":issued["receipt_proof"]});

    let reads_before = inbox_reads.load(Ordering::Relaxed);
    let script = call("js", json!({"code":"return await tools.mode();"})).await;
    assert_eq!(script["isError"], false, "{script}");
    let returned = &script["structuredContent"]["result"];
    assert_eq!(returned["connected"], true, "{returned}");
    assert!(!returned.to_string().contains("pending topic fixture"));
    // Only the outer public response may add an inbox notice.
    assert!(inbox_reads.load(Ordering::Relaxed) <= reads_before + 1);
    let query = call(
        "js",
        json!({"code":"
        const submitted = await tools.apps.providers();
        const done = await tools.wait(submitted);
        return {submitted, report: done.mcp_result};
    "}),
    );
    let phone = async {
        let request = tokio::time::timeout(std::time::Duration::from_secs(10), async {
            loop {
                let poll = device("poll", json!({"session":session}));
                if !poll["request"].is_null() {
                    break poll["request"].clone();
                }
                tokio::time::sleep(std::time::Duration::from_millis(10)).await;
            }
        })
        .await
        .unwrap();
        assert_eq!(request["provider_request"], json!({"op":"providers"}));
        let id = &request["id"];
        device("claim", json!({"session":session,"id":id}));
        device(
            "result",
            json!({"session":session,"id":id,"outcome":"completed","mcp_result":report}),
        );
    };
    let (completed, ()) = tokio::join!(query, phone);
    assert_eq!(completed["isError"], false, "{completed}");
    let completed = &completed["structuredContent"]["result"];
    assert_eq!(completed["report"], report);
    let previous_script = &completed["submitted"];
    assert!(previous_script["receipt_proof"].is_string());
    for code in [
        format!("return await tools.call('job', {access});"),
        format!("return await tools.wait({previous_script});"),
        format!("return await tools.wait({issued});"),
        format!("return await tools.mcp('apps', 'providers', {keyed});"),
    ] {
        let denied = call("js", json!({"code":code})).await;
        assert_eq!(denied["isError"], true, "{denied}");
        assert_eq!(denied["structuredContent"]["calls"], 0);
    }

    let direct = call("job", access).await;
    let receipt: Value =
        serde_json::from_str(direct["content"][0]["text"].as_str().unwrap()).unwrap();
    assert_eq!(receipt["mcp_result"], report);
    assert!(device("poll", json!({"session":session}))["request"].is_null());
}

#[tokio::test]
async fn browser_entry_uses_connected_catalog_and_rejects_non_browser_calls() {
    let token = "a".repeat(64);
    let hub = Arc::new(Mutex::new(Hub::default()));
    {
        let mut hub = hub.lock().unwrap();
        hub.connect(vec!["android".into()], AppControlAdmission::Enabled, vec![], 0).unwrap();
        hub.observe_browser_catalog(serde_json::from_value(json!({
            "built_in":true, "selected_ready":true, "packages":[]
        })).unwrap()).unwrap();
    }
    let router = mcp_router(move || Ok(Phone::new(hub.clone(), None)));
    let app = authenticated_mcp(router, token.clone(), None);
    let call = async |js: &str| {
        let params = json!({"name":"browser","arguments":{"js":js},"_meta":{"openai/session":"browser-test"}});
        reply(rpc(&app, &token, "tools/call", params).await).await["result"].clone()
    };
    let result = call("control.status()").await;
    assert_eq!(result["structuredContent"]["result"]["state"], "completed", "{result}");
    assert_eq!(result["structuredContent"]["calls"], 1);
    assert_eq!(call("state.history()").await["isError"], true);
    assert_eq!(call("control.call('exec',{})").await["isError"], true);
}
