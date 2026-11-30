//! One private QuickJS realm per invocation. The adapter owns the dispatcher,
//! its authorization, and cancellation of any blocking host call.
use rquickjs::{
    Context, Ctx, Exception, Function, Promise, Runtime, Value as JsValue, context::intrinsic,
    function::MutFn,
};
use serde_json::Value;
use std::{
    cell::Cell,
    io::{self, Write},
    rc::Rc,
    time::{Duration, Instant},
};

pub(crate) const MAX_BYTES: usize = 65_536;
pub(crate) const MAX_DURATION: Duration = Duration::from_secs(30);
const HEAP_BYTES: usize = 8 * 1024 * 1024;
const STACK_BYTES: usize = 256 * 1024;

// Compile the body as a function argument. It cannot escape into this bootstrap.
// Capture the JSON builtins and remove JS-visible string compilers before calling it.
const START: &str = r#"
((source, input, host) => {
    const AsyncFunction = Object.getPrototypeOf(async function() {}).constructor;
    const run = new AsyncFunction("input", "tools", '"use strict";\n' + source);
    for (const fn of [function(){}, async function(){}, function*(){}, async function*(){}]) {
        Object.defineProperty(Object.getPrototypeOf(fn), "constructor",
                              {value: undefined, writable: false, configurable: false});
    }
    delete globalThis.eval;
    delete globalThis.Function;
    const {parse, stringify} = JSON;
    const {isArray} = Array;
    const isArgs = args => args !== null && typeof args === "object" && !isArray(args);
    const invoke = (name, args) => parse(host(name, stringify(args)));
    const tools = Object.freeze({
        async call(name, args = {}) {
            if (arguments.length > 2 || typeof name !== "string" || name === "$wait")
                throw new TypeError("expected tools.call(name, args?)");
            return invoke(name, args);
        },
        async mcp(source, tool, args = {}) {
            if (arguments.length > 3 || typeof source !== "string" || typeof tool !== "string")
                throw new TypeError("expected tools.mcp(source, tool, args?)");
            return invoke("mcp", {source, tool, arguments: args});
        },
        async wait(receipt) {
            if (arguments.length !== 1) throw new TypeError("expected tools.wait(receipt)");
            return invoke("$wait", receipt);
        },
        async mode() {
            if (arguments.length !== 0) throw new TypeError("expected tools.mode()");
            return tools.call("mode");
        },
        async mcp_get(args = {}) {
            if (arguments.length > 1 || !isArgs(args))
                throw new TypeError("expected tools.mcp_get(args?)");
            return tools.call("mcp_get", args);
        },
        apps: Object.freeze({
            __proto__: null,
            async providers() {
                if (arguments.length !== 0) throw new TypeError("expected tools.apps.providers()");
                return tools.mcp("apps", "providers");
            },
            async discover(args = {}) {
                if (arguments.length > 1 || !isArgs(args))
                    throw new TypeError("expected tools.apps.discover(args?)");
                return tools.mcp("apps", "discover", args);
            },
            async tools(args) {
                if (arguments.length !== 1 || !isArgs(args))
                    throw new TypeError("expected tools.apps.tools(args)");
                return tools.mcp("apps", "tools", args);
            },
        }),
    });
    return run(input, tools);
})
"#;

struct Budget<C> {
    deadline: Instant,
    cancelled: C,
    stopped: Cell<Option<&'static str>>,
}

impl<C: Fn() -> bool> Budget<C> {
    fn check(&self) -> Result<(), &'static str> {
        let stopped = self.stopped.get().or_else(|| {
            if Instant::now() >= self.deadline {
                Some("script deadline exceeded")
            } else if (self.cancelled)() {
                Some("script cancelled")
            } else {
                None
            }
        });
        self.stopped.set(stopped);
        stopped.map_or(Ok(()), Err)
    }
}

/// Serialize into a bounded host buffer even when a dispatcher supplies a large value.
fn encode(value: &Value) -> Result<Vec<u8>, &'static str> {
    struct Buffer(Vec<u8>);
    impl Write for Buffer {
        fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
            if bytes.len() > MAX_BYTES - self.0.len() {
                return Err(io::Error::other("JSON byte limit exceeded"));
            }
            self.0.extend_from_slice(bytes);
            Ok(bytes.len())
        }
        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }
    let mut out = Buffer(Vec::new());
    serde_json::to_writer(&mut out, value).map_err(|_| "JSON exceeds script byte limit")?;
    Ok(out.0)
}

fn diagnostic(ctx: &Ctx<'_>, error: rquickjs::Error) -> String {
    if !error.is_exception() {
        return error.to_string();
    }
    let thrown = ctx.catch();
    let message = if let Some(string) = thrown.as_string() {
        string.to_string().ok()
    } else {
        thrown.as_exception().and_then(|e| e.message())
    };
    match message.filter(|s| !s.is_empty()) {
        Some(s) => s.chars().take(512).collect(),
        None => "JavaScript exception".into(),
    }
}

pub(crate) fn run_script<F, C>(
    code: &str,
    input: &Value,
    deadline: Instant,
    cancelled: C,
    mut dispatch: F,
) -> Result<Value, String>
where
    C: Fn() -> bool + 'static,
    F: FnMut(&str, Value) -> Result<Value, String> + 'static,
{
    if code.len() > MAX_BYTES {
        return Err("script exceeds source byte limit".into());
    }
    let budget = Rc::new(Budget {
        deadline: deadline.min(Instant::now() + MAX_DURATION),
        cancelled,
        stopped: Cell::new(None),
    });
    budget.check()?;
    let input = encode(input)?;
    let runtime = Runtime::new().map_err(|e| e.to_string())?;
    runtime.set_memory_limit(HEAP_BYTES);
    runtime.set_max_stack_size(STACK_BYTES);
    let interrupts = budget.clone();
    runtime.set_interrupt_handler(Some(Box::new(move || interrupts.check().is_err())));
    let context = Context::custom::<(
        intrinsic::Eval,
        intrinsic::Json,
        intrinsic::MapSet,
        intrinsic::Promise,
        intrinsic::Date,
        intrinsic::RegExpCompiler,
        intrinsic::RegExp,
    )>(&runtime)
    .map_err(|e| e.to_string())?;
    let answer = context.with(|ctx| {
        let active = Rc::new(Cell::new(true));
        let allow = active.clone();
        let calls = budget.clone();
        let invoke = move |ctx: Ctx<'_>, name: String, args: String| -> rquickjs::Result<String> {
            let fail = |why: &str| Exception::throw_message(&ctx, why);
            calls.check().map_err(fail)?;
            if !allow.get() {
                return Err(fail("script has finished"));
            }
            if name.is_empty() || name.len() > MAX_BYTES || args.len() > MAX_BYTES {
                return Err(fail(
                    "invalid tool name or arguments exceed script byte limit",
                ));
            }
            let args: Value = serde_json::from_str(&args).map_err(|_| fail("invalid tool JSON"))?;
            if !args.is_object() {
                return Err(fail("tool arguments must be an object"));
            }
            calls.check().map_err(fail)?;
            let reply = dispatch(&name, args);
            calls.check().map_err(fail)?;
            let reply = reply.map_err(|e| fail(&e.chars().take(512).collect::<String>()))?;
            let bytes = encode(&reply).map_err(fail)?;
            Ok(String::from_utf8(bytes).expect("serde_json emits UTF-8"))
        };

        let launched = (|| {
            let start: Function = ctx.eval(START)?;
            let host = Function::new(ctx.clone(), MutFn::new(invoke))?;
            let input = ctx.json_parse(input)?;
            start.call::<_, Promise>((code, input, host))
        })();

        let result = (|| {
            let promise = launched?;
            loop {
                budget
                    .check()
                    .map_err(|why| Exception::throw_message(&ctx, why))?;
                if let Some(answer) = promise.result::<JsValue>() {
                    active.set(false);
                    let value = answer?;
                    if value.is_undefined() {
                        return Ok(Value::Null);
                    }
                    let encoded = ctx
                        .json_stringify(value)?
                        .ok_or_else(|| Exception::throw_type(&ctx, "script result must be JSON"))?
                        .to_string()?;
                    if encoded.len() > MAX_BYTES {
                        return Err(Exception::throw_range(
                            &ctx,
                            "result exceeds script byte limit",
                        ));
                    }
                    return serde_json::from_str(&encoded)
                        .map_err(|_| Exception::throw_type(&ctx, "invalid JSON result"));
                }
                if !ctx.execute_pending_job() {
                    return Err(Exception::throw_message(
                        &ctx,
                        "script promise did not settle",
                    ));
                }
            }
        })();
        active.set(false);
        result.map_err(|e| diagnostic(&ctx, e))
    });
    budget.check()?;
    answer
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn run(code: &str) -> Result<Value, String> {
        run_script(
            code,
            &Value::Null,
            Instant::now() + MAX_DURATION,
            || false,
            |_, _| Err("unexpected tool dispatch".into()),
        )
    }

    #[test]
    fn real_async_control_flow_chains_tool_results_and_preserves_envelopes() {
        let envelope = json!({"content":[{"type":"text","text":"abc"},{"type":"image","data":"AA==","mimeType":"image/png"}]});
        let attachment = envelope.clone();
        let value = run_script(
            r#"
            let n = input.start;
            for (let i = 0; i < 70; ++i) {
                if (i % 2 === 0) n = await tools.call("increment", {n});
                else n = await tools.mcp("apps", "increment", {n});
            }
            const receipt = await tools.call("receipt");
            return {n, attachment: await tools.wait(receipt)};
        "#,
            &json!({"start": 10}),
            Instant::now() + MAX_DURATION,
            || false,
            move |name, args| match name {
                "increment" => Ok(json!(args["n"].as_u64().unwrap() + 1)),
                "mcp" => {
                    assert_eq!(args["source"], "apps");
                    assert_eq!(args["tool"], "increment");
                    Ok(json!(args["arguments"]["n"].as_u64().unwrap() + 1))
                }
                "receipt" => {
                    assert_eq!(args, json!({}));
                    Ok(json!({"job_id":"example","proof":"private-test-proof"}))
                }
                "$wait" => {
                    assert_eq!(args["proof"], "private-test-proof");
                    Ok(attachment.clone())
                }
                _ => panic!("unexpected tool"),
            },
        )
        .unwrap();
        assert_eq!(value, json!({"n":80,"attachment":envelope}));
    }

    #[test]
    fn named_helpers_use_the_existing_dispatch_routes() {
        let routes = run_script(
            r#"
                if (!Object.isFrozen(tools) || !Object.isFrozen(tools.apps))
                    throw new Error("mutable tools namespace");
                return [
                    await tools.mode(), await tools.mcp_get(), await tools.mcp_get(input.catalog),
                    await tools.apps.providers(), await tools.apps.discover(),
                    await tools.apps.discover({}), await tools.apps.tools(input.provider),
                ];
            "#,
            &json!({"catalog":{"mode":"active"}, "provider":{"provider":"x/y","route_ref":"a".repeat(32)}}),
            Instant::now() + MAX_DURATION,
            || false,
            |name, args| Ok(json!([name, args])),
        )
        .unwrap();
        assert_eq!(
            routes,
            json!([
                ["mode", {}], ["mcp_get", {}], ["mcp_get", {"mode":"active"}],
                ["mcp", {"source":"apps","tool":"providers","arguments":{}}],
                ["mcp", {"source":"apps","tool":"discover","arguments":{}}],
                ["mcp", {"source":"apps","tool":"discover","arguments":{}}],
                ["mcp", {"source":"apps","tool":"tools","arguments":{"provider":"x/y","route_ref":"a".repeat(32)}}],
            ])
        );
    }

    #[test]
    fn helpers_reject_extra_options_and_internal_names_before_dispatch() {
        for expression in [
            "tools.mode({})",
            "tools.mcp_get({}, {})",
            "tools.mcp_get('active')",
            "tools.apps.providers({})",
            "tools.apps.discover({}, {})",
            "tools.apps.discover(null)",
            "tools.apps.tools()",
            "tools.apps.tools([])",
            "tools.apps.tools({}, {})",
            "tools.call('mode', {}, {extra:true})",
            "tools.call('$wait', {id:'job'})",
            "tools.mcp('apps', 'providers', {}, {receipt_continuation:true})",
            "tools.wait({id:'job'}, {extra:true})",
        ] {
            let result = run_script(
                &format!("return await {expression}"),
                &Value::Null,
                Instant::now() + MAX_DURATION,
                || false,
                |_, _| panic!("invalid helper dispatched"),
            );
            assert!(
                result.unwrap_err().starts_with("expected tools."),
                "{expression}"
            );
        }
    }

    #[test]
    fn dispatch_errors_reject_and_are_catchable_by_js() {
        assert_eq!(
            run("try { await tools.call('no'); } catch(e) { return e.message; }").unwrap(),
            "unexpected tool dispatch"
        );
        assert!(
            run("await tools.call('no')")
                .unwrap_err()
                .contains("unexpected tool dispatch")
        );
        assert_eq!(
            run("await Promise.resolve(); return undefined;").unwrap(),
            Value::Null
        );
        assert!(run("return (").is_err());
        assert!(run("return 1n;").is_err());
        assert!(
            run("return await new Promise(() => {});")
                .unwrap_err()
                .contains("did not settle")
        );
    }

    #[test]
    fn pure_sandbox_has_no_host_io_or_string_compilers() {
        assert_eq!(run(r#"
            const names = ["eval","Function","std","os","fetch","process","require","Deno","Bun",
                           "readFile","WebSocket","XMLHttpRequest","Worker","Atomics","SharedArrayBuffer"];
            for (const name of names) if (typeof globalThis[name] !== "undefined") throw name;
            for (const fn of [()=>{}, async()=>{}, function*(){}, async function*(){}, tools.call])
                if (fn.constructor !== undefined) throw "function constructor";
            try { await import("std"); } catch { return true; }
            return false;
        "#).unwrap(), true);
    }

    #[test]
    fn source_input_call_and_return_sizes_use_utf8_bytes() {
        let no_calls =
            |_: &str, _: Value| -> Result<Value, String> { panic!("unexpected dispatch") };
        let deadline = Instant::now() + MAX_DURATION;
        assert!(
            run(&"é".repeat(MAX_BYTES / 2 + 1))
                .unwrap_err()
                .contains("source byte")
        );
        assert!(
            run_script(
                "return input",
                &json!("a".repeat(MAX_BYTES - 1)),
                deadline,
                || false,
                no_calls
            )
            .unwrap_err()
            .contains("byte limit")
        );
        let exact = json!("é".repeat((MAX_BYTES - 2) / 2));
        assert_eq!(
            run_script("return input", &exact, deadline, || false, no_calls).unwrap(),
            exact
        );
        assert!(
            run_script(
                "return await tools.call('read', {v:'é'.repeat(32768)})",
                &Value::Null,
                deadline,
                || false,
                no_calls
            )
            .unwrap_err()
            .contains("byte limit")
        );
        assert!(
            run_script(
                "await tools.call('read')",
                &Value::Null,
                deadline,
                || false,
                |_, _| Ok(json!("a".repeat(MAX_BYTES)))
            )
            .unwrap_err()
            .contains("byte limit")
        );
        assert!(
            run("return 'é'.repeat(32768)")
                .unwrap_err()
                .contains("byte limit")
        );
    }

    #[test]
    fn infinite_js_and_self_scheduling_microtasks_stop_at_deadline() {
        for source in [
            "while(true) {}",
            "while(true) await Promise.resolve();",
            "const f = () => { Promise.resolve().then(f); }; f(); await new Promise(() => {});",
        ] {
            let start = Instant::now();
            let error = run_script(
                source,
                &Value::Null,
                start + Duration::from_millis(100),
                || false,
                |_, _| panic!("unexpected dispatch"),
            )
            .unwrap_err();
            assert_eq!(error, "script deadline exceeded", "{source}");
            assert!(start.elapsed() < Duration::from_secs(5));
        }
    }

    #[test]
    fn disconnect_interrupts_running_js_and_late_host_results_cannot_resume_it() {
        use std::sync::{
            Arc,
            atomic::{AtomicBool, Ordering},
        };
        let gone = Arc::new(AtomicBool::new(false));
        let signal = gone.clone();
        let d = Instant::now() + Duration::from_secs(3);
        let err = run_script(
            "await tools.call('start'); while(true) {}",
            &Value::Null,
            d,
            move || gone.load(Ordering::Acquire),
            move |_, _| {
                let signal = signal.clone();
                std::thread::spawn(move || {
                    std::thread::sleep(Duration::from_millis(30));
                    signal.store(true, Ordering::Release);
                });
                Ok(Value::Null)
            },
        )
        .unwrap_err();
        assert_eq!(err, "script cancelled");

        let gone = Rc::new(Cell::new(false));
        let signal = gone.clone();
        let err = run_script(
            "try { await tools.call('slow') } catch {} return 1",
            &Value::Null,
            d,
            move || gone.get(),
            move |_, _| {
                signal.set(true);
                Ok(Value::Null)
            },
        )
        .unwrap_err();
        assert_eq!(err, "script cancelled");
    }

    #[test]
    fn heap_and_stack_failures_and_abandoned_jobs_release_host_callbacks() {
        for source in [
            "const a=[]; for(;;) a.push(new Array(8192).fill(1))",
            "function f(){ return 1+f() } return f()",
            "await new Promise(() => {})",
            "Promise.resolve().then(() => tools.call('late')); return 12",
        ] {
            let guard = Rc::new(());
            let captured = guard.clone();
            let value = run_script(
                source,
                &Value::Null,
                Instant::now() + MAX_DURATION,
                || false,
                move |_, _| {
                    let _ = &captured;
                    panic!("detached dispatch")
                },
            );
            if source.ends_with("return 12") {
                assert_eq!(value.unwrap(), 12);
            } else {
                assert!(value.is_err());
            }
            assert_eq!(Rc::strong_count(&guard), 1);
        }
        assert_eq!(
            run("globalThis.privateData=42; return privateData;").unwrap(),
            42
        );
        assert_eq!(
            run("return typeof globalThis.privateData").unwrap(),
            "undefined"
        );
    }
}
