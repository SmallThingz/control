//! The desktop shares the Android JS runtime and bounded stores. Nested tools
//! re-enter the MCP handler so authorization, project roots and PC routing apply.
use crate::{
    exec_sessions::SessionState,
    server::CodexHandler,
    tool::Tool,
    types::{AppConfig, ToolResult},
};
use async_trait::async_trait;
use control_core::{
    script_engine as engine,
    script_history::{HistoryCapture, ScriptHistory},
    script_runs::{ScriptRun, ScriptRuns},
    script_store::ScriptStore,
};
use rmcp::{
    ServerHandler,
    model::{CallToolRequestParams, CallToolResponse, CallToolResult},
    service::{RequestContext, RoleServer},
};
use serde_json::{Value, json};
use std::{
    sync::{Arc, LazyLock, Mutex},
    time::Instant,
};
use tokio::{runtime::Handle, sync::Semaphore};
use tokio_util::sync::CancellationToken;

static WORKERS: Semaphore = Semaphore::const_new(2);
static RUNS: LazyLock<Mutex<ScriptRuns>> = LazyLock::new(Default::default);
static STORE: LazyLock<Mutex<ScriptStore>> = LazyLock::new(Default::default);
static HISTORY: LazyLock<Mutex<ScriptHistory>> = LazyLock::new(Default::default);

pub struct Js;
pub struct Mode;

fn reply(value: Value) -> ToolResult {
    ToolResult::text(value.to_string()).with_structured(value)
}

#[async_trait]
impl Tool for Mode {
    fn annotations(&self) -> Option<rmcp::model::ToolAnnotations> {
        Some(crate::tool::read_only_annotations())
    }

    fn name(&self) -> &'static str {
        "mode"
    }
    fn description(&self) -> String {
        "Identify the current platform and execution environment. Use context for project details."
            .into()
    }
    fn input_schema(&self) -> Value {
        json!({"type":"object","properties":{},"additionalProperties":false})
    }
    fn requires_project_root(&self) -> bool {
        false
    }
    async fn call(&self, args: Value, _: &AppConfig, _: &SessionState) -> ToolResult {
        if !args.is_null() && !args.as_object().is_some_and(|o| o.is_empty()) {
            return ToolResult::error("mode takes no arguments");
        }
        reply(
            json!({"platform":"desktop","os":std::env::consts::OS,"arch":std::env::consts::ARCH,
            "runtime":"QuickJS","connected":true}),
        )
    }
}

#[async_trait]
impl Tool for Js {
    fn name(&self) -> &'static str {
        "js"
    }
    fn description(&self) -> String {
        "Run an async QuickJS body and return JSON or console.log output. Fresh realm, 30 s, 64 KiB per value. No Node or direct OS access. Await tools.mode(), tools.mcp_get(), tools.files.read/write/patch(args), control.tabs() or tools.call('context',{}). Desktop calls finish inline. state.save(key,value,ttlSeconds=900), state.load(key), state.remove(key) and state.history(limit) are conversation scoped. Use async:true for a run handle, await stdin.read() for input and interact for logs, EOF, stop and reap.".into()
    }
    fn input_schema(&self) -> Value {
        json!({"type":"object","properties":{
        "code":{"type":"string","maxLength":engine::MAX_BYTES,"description":"Async body, e.g. const env = await tools.mode(); return env.os;"},
        "async":{"type":"boolean","default":false}},"required":["code"],"additionalProperties":false})
    }
    fn requires_project_root(&self) -> bool {
        false
    }
    async fn call(&self, args: Value, _: &AppConfig, session: &SessionState) -> ToolResult {
        run(
            args,
            format!("session:{}", session.audit_id()),
            None,
            CancellationToken::new(),
        )
        .await
    }
}

pub fn capture(name: &str, args: &Value) -> HistoryCapture {
    ScriptHistory::capture(name, args.as_object().unwrap_or(&Default::default()))
}
pub fn record(scope: &str, capture: HistoryCapture, result: &CallToolResult, private: bool) {
    HISTORY
        .lock()
        .unwrap()
        .record(scope, capture, result, private)
}

pub fn interact(scope: &str, args: &Value) -> ToolResult {
    match RUNS
        .lock()
        .unwrap()
        .interact(scope, args.as_object().unwrap())
    {
        Ok(value) => reply(value),
        Err(e) => ToolResult::error(e),
    }
}

type Host = (CodexHandler, RequestContext<RoleServer>);

fn state(scope: &str, name: &str, mut args: Value) -> Result<Value, String> {
    let key = args["key"].as_str().unwrap_or("").to_owned();
    match name {
        "$save" => STORE
            .lock()
            .unwrap()
            .set(scope, &key, args["value"].take(), args["ttl"].as_u64())
            .map(|_| Value::Null),
        "$load" => STORE
            .lock()
            .unwrap()
            .get(scope, &key)
            .map(|v| Value::Array(v.into_iter().collect())),
        "$remove" => STORE.lock().unwrap().remove(scope, &key).map(Value::Bool),
        "$history" => {
            return HISTORY.lock().unwrap().page(
                scope,
                args["limit"].as_u64().unwrap_or(10) as usize,
                args["before"].as_str(),
            ).map_err(str::to_owned);
        }
        "$historyGet" => {
            return Ok(HISTORY
                .lock()
                .unwrap()
                .get(scope, args["id"].as_str().unwrap_or(""), false)
                .unwrap_or(Value::Null));
        }
        _ => return Err("This state operation is unavailable on desktop".into()),
    }
    .map_err(|e| e.to_string())
}

async fn nested(
    host: &Host,
    name: &str,
    mut args: Value,
    cancel: CancellationToken,
) -> Result<Value, String> {
    let mut browser = false;
    let tool = match name {
        "read" | "write" | "patch" | "skills" | "context" | "mode" | "mcp_get" => name,
        "memory" if args.as_object().is_some_and(|a| a.is_empty()) => name,
        "mcp" if args["source"] == "ui" => {
            let action = control_core::WEBVIEW
                .iter()
                .find(|(_, route)| args["tool"] == *route)
                .ok_or("Unsupported browser action")?
                .0;
            let params = &args["arguments"];
            if !params.is_object() {
                return Err("Browser arguments must be an object".into());
            }
            args = json!({"js":format!("return control.checked(await control.call({action:?},{params}))")});
            browser = true;
            "browser"
        }
        "js" => return Err("recursive js calls are not allowed".into()),
        _ => return Err(format!("Unsupported JS tool: {name}")),
    };
    let mut ctx = host.1.clone();
    ctx.ct = cancel;
    let request = CallToolRequestParams::new(tool.to_owned())
        .with_arguments(args.as_object().unwrap().clone());
    let CallToolResponse::Complete(result) = host
        .0
        .call_tool(request, ctx)
        .await
        .map_err(|e| e.to_string())?
    else {
        return Err("Tool requires a top-level call".into());
    };
    let text = || {
        result
            .content
            .iter()
            .filter_map(|v| v.as_text().map(|t| t.text.as_str()))
            .collect::<Vec<_>>()
            .join("\n")
    };
    if result.is_error == Some(true) {
        return Err(text());
    }
    let value = result.structured_content.unwrap_or_else(|| {
        let raw = text();
        serde_json::from_str(&raw).unwrap_or(Value::String(raw))
    });
    if browser && value.pointer("/result/value").is_some() {
        return Ok(value["result"]["value"].clone());
    }
    Ok(value)
}

pub async fn run(
    mut args: Value,
    scope: String,
    host: Option<Host>,
    cancel: CancellationToken,
) -> ToolResult {
    let Some(fields) = args.as_object_mut() else {
        return ToolResult::error("js requires code");
    };
    let Some(Value::String(code)) = fields.remove("code") else {
        return ToolResult::error("js requires a string code argument");
    };
    let background = match fields.remove("async") {
        None => false,
        Some(Value::Bool(v)) => v,
        _ => return ToolResult::error("async must be boolean"),
    };
    if !fields.is_empty() || code.len() > engine::MAX_BYTES {
        return ToolResult::error("Pass only code (up to 65536 bytes) and optional async");
    }
    let Ok(permit) = WORKERS.try_acquire() else {
        return ToolResult::error("js workers are busy");
    };
    let (key, interactive) = if background {
        match RUNS.lock().unwrap().create(&scope) {
            Ok((key, run)) => (key, Some(run)),
            Err(e) => return ToolResult::error(e),
        }
    } else {
        (String::new(), None)
    };
    let stop = interactive
        .as_ref()
        .map(|r| r.cancel_token())
        .unwrap_or_else(|| cancel.child_token());
    let guard = stop.clone().drop_guard();
    let handle = Handle::current();
    let stream = interactive.clone();
    let task = tokio::task::spawn_blocking(move || {
        let _permit = permit;
        execute(code, scope, host, stop, stream, handle)
    });
    let finish = async move {
        task.await.unwrap_or_else(|_| {
            CallToolResult::structured_error(json!({"error":"JS worker stopped"}))
        })
    };
    if let Some(run) = interactive {
        tokio::spawn(async move {
            let _guard = guard;
            run.finish(finish.await)
        });
        return reply(json!({"run":key,"status":"running"}));
    }
    let _guard = guard;
    let answer = finish.await;
    let mut result = reply(answer.structured_content.unwrap());
    result.is_error = answer.is_error == Some(true);
    result
}

fn execute(
    code: String,
    scope: String,
    host: Option<Host>,
    stop: CancellationToken,
    stream: Option<Arc<ScriptRun>>,
    handle: Handle,
) -> CallToolResult {
    let deadline = Instant::now() + engine::MAX_DURATION;
    let cancelled = stop.clone();
    let report = Arc::new(Mutex::new((0usize, String::new())));
    let log = report.clone();
    let mut remaining = 4 * 1024 * 1024usize;
    let result = engine::run_script(
        &code,
        deadline,
        move || cancelled.is_cancelled(),
        move |name, args| {
            remaining = remaining
                .checked_sub(args.to_string().len())
                .ok_or("JS aggregate data exceeds 4 MiB")?;
            let value = match name {
                "$log" => {
                    let line = args["text"].as_str().ok_or("Expected log text")?;
                    if let Some(run) = &stream {
                        run.log(&format!("{line}\n"))?
                    } else {
                        let mut report = log.lock().unwrap();
                        if report.1.len() + line.len() + 1 > engine::MAX_BYTES {
                            return Err("console.log exceeds 64 KiB".into());
                        }
                        report.1.push_str(line);
                        report.1.push('\n');
                    }
                    Value::Null
                }
                "$stdin" => Value::from(
                    handle.block_on(
                        stream
                            .as_ref()
                            .ok_or("stdin requires async:true")?
                            .read_input(deadline),
                    )?,
                ),
                "$wait" => args,
                n if n.starts_with('$') => state(&scope, n, args)?,
                _ => {
                    log.lock().unwrap().0 += 1;
                    let host = host.as_ref().ok_or("No connected tool host")?;
                    let token = stop.child_token();
                    let _guard = token.clone().drop_guard();
                    handle.block_on(async{
                    tokio::select!{
                        _=stop.cancelled()=>Err("script cancelled".to_string()),
                        _=tokio::time::sleep_until(deadline.into())=>Err("script deadline exceeded".to_string()),
                        value=nested(host,name,args,token)=>value,
                    }
                })?
                }
            };
            remaining = remaining
                .checked_sub(value.to_string().len())
                .ok_or("JS aggregate data exceeds 4 MiB")?;
            Ok(value)
        },
    );
    let report = report.lock().unwrap();
    let mut payload = json!({"calls":report.0});
    if !report.1.is_empty() {
        payload["output"] = json!(report.1)
    }
    match result {
        Ok(v) => {
            payload["result"] = v;
            CallToolResult::structured(payload)
        }
        Err(e) => {
            payload["error"] = json!(e);
            CallToolResult::structured_error(payload)
        }
    }
}
