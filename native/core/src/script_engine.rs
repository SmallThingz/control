//! One private QuickJS realm per invocation. The adapter owns the dispatcher,
//! its authorization, and cancellation of any blocking host call.
//!
//! Select arguments or a result from a single recorded tool call by its stable ID:
//! ```javascript
//! const id = state.history(1).entries[0]?.id;
//! if (!id) return null;
//! const row = state.history.get(id);
//! return row?.result; // Use row?.arguments for the original tool input.
//! ```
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

pub const MAX_BYTES: usize = 65_536;
pub const MAX_DURATION: Duration = Duration::from_secs(30);
pub const SNAPSHOT_TTL_ADVISORY: &str =
    "Snapshot TTL was capped at 86400 seconds (24 hours). Use memory for long-lived data.";
const HEAP_BYTES: usize = 8 * 1024 * 1024;
const STACK_BYTES: usize = 256 * 1024;

// Compile the body as a function argument. It cannot escape into this bootstrap.
// Capture the JSON builtins and remove JS-visible string compilers before calling it.
const START: &str = concat!(
    r#"
((source, host, ttlCapAdvisory, byteLimit,routeJSON,browserOnly) => {
"#,
    include_str!("../../../extension/control-client.js"),
    r#"
    const AsyncFunction = Object.getPrototypeOf(async function() {}).constructor;
    let run;
    if(browserOnly){
        try {run=new AsyncFunction("control","help",'"use strict";return (\n'+source+'\n);');}
        catch(error){if(!(error instanceof SyntaxError))throw error;}
    }
    if(!run)run = new AsyncFunction(browserOnly?"control":"tools", '"use strict";\n' + source);
    for (const fn of [function(){}, async function(){}, function*(){}, async function*(){}]) {
        Object.defineProperty(Object.getPrototypeOf(fn), "constructor",
                              {value: undefined, writable: false, configurable: false});
    }
    delete globalThis.eval;
    delete globalThis.Function;
    const {parse, stringify} = JSON;
    const {isArray} = Array;
    const {hasOwn, getPrototypeOf, keys, getOwnPropertyDescriptor, prototype: objectPrototype} = Object;
    const {ownKeys, apply} = Reflect;
    const {isFinite, isInteger} = Number;
    const isArgs = args => args !== null && typeof args === "object" && !isArray(args);
    const invoke = (name, args, replacer) => parse(host(name, stringify(args, replacer)));
    function readHistoryOptions(options, args, allowPaging) {
        if (!isArgs(options)) throw new TypeError("expected a history options object");
        const proto = getPrototypeOf(options);
        if (proto !== null && proto !== objectPrototype)
            throw new TypeError("expected a plain history options object");
        const fields = ownKeys(options);
        for (let i = 0; i < fields.length; i++) {
            const key = fields[i];
            if (key !== "includeSubagents" && !(allowPaging && (key === "limit" || key === "before")))
                throw new TypeError("unknown history option");
            const field = getOwnPropertyDescriptor(options, key);
            if (!field || !hasOwn(field, "value"))
                throw new TypeError("history options must be data properties");
            if (key === "includeSubagents") {
                if (typeof field.value !== "boolean") throw new TypeError("expected boolean includeSubagents");
                if (field.value) args.includeSubagents = true;
            } else {
                args[key] = field.value;
            }
        }
    }
    const snapshotValue = (_, value) => {
        if (typeof value === "undefined" || typeof value === "function" ||
            typeof value === "symbol" || typeof value === "bigint" ||
            (typeof value === "number" && !isFinite(value)))
            throw new TypeError("snapshot value must be JSON");
        return value;
    };
    Object.defineProperties(globalThis, {
        save: {value: function save(key, value, ttlSeconds = 900) {
            if (arguments.length < 2 || arguments.length > 3 || typeof key !== "string" ||
                !isInteger(ttlSeconds) || ttlSeconds < 1)
                throw new TypeError("expected save(key, value, ttlSeconds?)");
            // JSON.stringify runs toJSON before its replacer and converts many built-ins to {}.
            // Check the supplied value before either conversion can change its type.
            snapshotValue("", value);
            if (value !== null && typeof value === "object" && !isArray(value)) {
                const proto = getPrototypeOf(value);
                if (proto !== null && proto !== objectPrototype)
                    throw new TypeError("snapshot value must be JSON");
            }
            const capped = ttlSeconds > 86400;
            const ttl = capped ? 86400 : ttlSeconds;
            const args = {__proto__: null, key, value, ttl};
            if (capped) args.capped = true;
            if (invoke("$save", args, snapshotValue) !== null)
                throw new TypeError("invalid snapshot save reply");
            if (capped) return {ttl_seconds: ttl, advisory: ttlCapAdvisory};
        }},
        load: {value: function load(key) {
            if (arguments.length !== 1 || typeof key !== "string")
                throw new TypeError("expected load(key)");
            const found = invoke("$load", {__proto__: null, key});
            if (!isArray(found) || found.length > 1)
                throw new TypeError("invalid snapshot load reply");
            return found.length === 0 ? undefined : found[0];
        }},
        remove: {value: function remove(key) {
            if (arguments.length !== 1 || typeof key !== "string")
                throw new TypeError("expected remove(key)");
            const removed = invoke("$remove", {__proto__: null, key});
            if (typeof removed !== "boolean") throw new TypeError("invalid snapshot remove reply");
            return removed;
        }},
        history: {value: function history(limit = 10, before) {
            const args = {__proto__: null, limit};
            if (isArgs(limit)) {
                if (arguments.length !== 1) throw new TypeError("expected a single history options object");
                args.limit = 10;
                readHistoryOptions(limit, args, true);
            } else {
                if (arguments.length > 2) throw new TypeError("expected history(limit?, before?)");
                if (before !== undefined) args.before = before;
            }
            if (!isInteger(args.limit) || args.limit < 1 || args.limit > 50 ||
                (hasOwn(args, "before") && typeof args.before !== "string"))
                throw new TypeError("expected a history limit from 1 to 50 and an optional string cursor");
            const page = invoke("$history", args);
            if (!isArgs(page) || !hasOwn(page, "entries") || !isArray(page.entries) ||
                page.entries.length > args.limit || !hasOwn(page, "next_cursor") ||
                (page.next_cursor !== null && typeof page.next_cursor !== "string"))
                throw new TypeError("invalid snapshot history reply");
            return page;
        }},
    });
    Object.assign(history, {
        get(id, options) {
            if (arguments.length < 1 || arguments.length > 2 || typeof id !== "string" || id.length === 0)
                throw new TypeError("expected state.history.get(id, options?)");
            const args = {__proto__: null, id};
            if (arguments.length === 2) readHistoryOptions(options, args, false);
            const row = invoke("$historyGet", args);
            if (row !== null && (!isArgs(row) || !hasOwn(row, "id") || row.id !== id))
                throw new TypeError("invalid history get reply");
            return row;
        },
        invite(label) {
            if (arguments.length !== 1 || typeof label !== "string" || label.length === 0)
                throw new TypeError("expected state.history.invite(label)");
            let token;
            try { token = invoke("$historyInvite", {__proto__: null, label}); }
            catch { throw new Error("could not issue a history invite"); }
            if (typeof token !== "string" || token.length === 0)
                throw new TypeError("invalid history invite reply");
            return token;
        },
        join(token) {
            if (arguments.length !== 1 || typeof token !== "string" || token.length === 0)
                throw new TypeError("expected state.history.join(token)");
            let result;
            try { result = invoke("$historyJoin", {__proto__: null, invite: token}); }
            catch { throw new Error("could not accept the history invite"); }
            if (result !== null) throw new TypeError("invalid history join reply");
        },
        leave() {
            if (arguments.length !== 0) throw new TypeError("expected state.history.leave()");
            const left = invoke("$historyLeave", {__proto__: null});
            if (typeof left !== "boolean") throw new TypeError("invalid history leave reply");
            return left;
        },
    });
    Object.freeze(history.get);
    Object.freeze(history.invite);
    Object.freeze(history.join);
    Object.freeze(history.leave);
    Object.freeze(history);
    const state = Object.freeze({__proto__: null, save, load, remove, history});
    const asString = String;
    const slice = String.prototype.slice;
    const lineEscapes = {__proto__: null, "\r": "\\r", "\n": "\\n", "\u2028": "\\u2028", "\u2029": "\\u2029"};
    function logLine(values) {
        let line = "";
        const ancestors = {__proto__: null};
        function append(text) {
            // UTF-16 length is a lower bound; the native callback checks the full UTF-8 envelope.
            if (text.length > byteLimit - line.length) throw new RangeError("log exceeds script byte limit");
            line += text;
        }
        function visit(value, depth) {
            if (typeof value === "object" && value !== null) {
                const array = isArray(value);
                const proto = getPrototypeOf(value);
                if (!array && proto !== objectPrototype && proto !== null) {
                    value = "[Object]";
                } else {
                    for (let i = 0; i < depth; i++) {
                        if (ancestors[i] === value) { append('"[Circular]"'); return; }
                    }
                    if (depth >= 64) throw new RangeError("log value is too deeply nested");
                    ancestors[depth] = value;
                    const names = array ? null : keys(value);
                    const count = array ? value.length : names.length;
                    append(array ? "[" : "{");
                    for (let i = 0; i < count; i++) {
                        if (i) append(",");
                        const key = array ? i : names[i];
                        if (!array) {
                            if (key.length > byteLimit - line.length) throw new RangeError("log exceeds script byte limit");
                            append(stringify(key)); append(":");
                        }
                        const prop = getOwnPropertyDescriptor(value, key);
                        visit(!prop ? null : hasOwn(prop, "value") ? prop.value : "[Accessor]", depth + 1);
                    }
                    append(array ? "]" : "}");
                    delete ancestors[depth];
                    return;
                }
            }
            if (typeof value === "function") value = "[Function]";
            if (typeof value === "bigint") value = asString(value) + "n";
            if (typeof value === "symbol" || value === undefined ||
                (typeof value === "number" && !isFinite(value))) value = asString(value);
            if (typeof value === "string" && value.length > byteLimit - line.length)
                throw new RangeError("log exceeds script byte limit");
            append(depth === 0 && typeof value === "string" ? value : stringify(value));
        }
        for (let i = 0; i < values.length; i++) {
            if (i) append(" ");
            visit(values[i], 0);
        }
        const text = line;
        line = "";
        let start = 0;
        for (let i = 0; i < text.length; i++) {
            const escaped = lineEscapes[text[i]];
            if (escaped !== undefined) {
                append(apply(slice, text, [start, i]));
                append(escaped);
                start = i + 1;
            }
        }
        append(start ? apply(slice, text, [start]) : text);
        return line;
    }
    Object.defineProperties(globalThis, {
        state: {value: state},
        console: {value: Object.freeze({__proto__: null, log(...values) {
            if (invoke("$log", {__proto__: null, text: logLine(values)}) !== null)
                throw new TypeError("invalid console.log reply");
        }})},
        stdin: {value: Object.freeze({__proto__: null, read() {
            if (arguments.length !== 0) throw new TypeError("expected stdin.read()");
            const chunk = invoke("$stdin", {__proto__: null});
            if (chunk !== null && typeof chunk !== "string") throw new TypeError("invalid stdin.read reply");
            return chunk;
        }})},
    });
    const routes=JSON.parse(routeJSON);
    const help=async name=>name===undefined?Object.keys(routes):routes[name]??null;
    const control=createControl(async(name,args={})=>{
        if(!hasOwn(routes,name)||!isArgs(args))throw Error("Unsupported Android browser call");
        let result=await tools.mcp("ui",routes[name],args);
        if(result?.receipt_proof || result?.content) result=await tools.wait(result);
        if(result?.error||result?.isError||result?.outcome&&result.outcome!=="completed")
            return {state:"error",error:result?.error??result?.outcome??"Browser action failed",result};
        return {state:"completed",result};
    },help);
    Object.defineProperty(globalThis,"control",{value:control});
    if(browserOnly)Object.defineProperty(globalThis,"help",{value:help});
    const tools = Object.freeze({
        async call(name, args = {}) {
            if (arguments.length > 2 || typeof name !== "string" || name[0] === "$")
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
        files: Object.freeze({
            __proto__: null,
            async read(args) { return tools.call("read", args); },
            async write(args) { return tools.call("write", args); },
            async patch(args) { return tools.call("patch", args); },
            async delete(args) { return tools.mcp("files", "delete", args); },
        }),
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
    return browserOnly ? run(control,help) : run(tools);
})
"#
);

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

fn user_location(code: &str, stack: &str, compiling: bool) -> Option<(usize, Option<usize>)> {
    // QuickJS's AsyncFunction adds two lines before its body. START prepends one strict directive.
    const PREFIX_LINES: usize = 3;
    let source = code
        .replace("\r\n", "\n")
        .replace(['\r', '\u{2028}', '\u{2029}'], "\n");
    stack.lines().take(64).find_map(|frame| {
        let frame = frame.strip_prefix("    at ")?;
        let coordinates = if compiling {
            frame.strip_prefix("<input>:")?
        } else {
            // JSON.parse can also supply a bare "<input>" frame, for the JSON text.
            frame.strip_suffix(')')?.rsplit_once(" (<input>:")?.1
        };
        let (raw_line, raw_column) = coordinates.split_once(':')?;
        let line = raw_line.parse::<usize>().ok()?.checked_sub(PREFIX_LINES)?;
        let index = line.checked_sub(1)?;
        let Some(text) = source.split('\n').nth(index) else {
            // A parse error on AsyncFunction's generated closing "})" points at user EOF.
            if compiling && index == source.split('\n').count() && matches!(raw_column, "1" | "2") {
                let last = source.rsplit('\n').next()?;
                return Some((index, Some(last.chars().count() + 1)));
            }
            return None;
        };
        // QuickJS columns are one-based UTF-8 byte offsets. Report Unicode character columns.
        let column = raw_column
            .parse::<usize>()
            .ok()
            .and_then(|n| n.checked_sub(1))
            .and_then(|bytes| text.get(..bytes))
            .map(|prefix| prefix.chars().count() + 1);
        Some((line, column))
    })
}

fn diagnostic(ctx: &Ctx<'_>, error: rquickjs::Error, code: &str, compiling: bool) -> String {
    let (message, location) = if error.is_exception() {
        let thrown = ctx.catch();
        let exception = thrown.as_exception();
        let message = thrown
            .as_string()
            .and_then(|s| s.to_string().ok())
            .or_else(|| exception.and_then(|e| e.message()))
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "JavaScript exception".into());
        let location = exception
            .and_then(|e| e.stack())
            .and_then(|stack| user_location(code, &stack, compiling));
        (message, location)
    } else {
        (error.to_string(), None)
    };
    let suffix = match location {
        Some((line, Some(column))) => format!(" (line {line}, column {column})"),
        Some((line, None)) => format!(" (line {line})"),
        None => String::new(),
    };
    let end = message.floor_char_boundary((512 - suffix.len()).min(message.len()));
    format!("{}{suffix}", &message[..end])
}

pub fn run_script<F, C>(
    code: &str,
    deadline: Instant,
    cancelled: C,
    dispatch: F,
) -> Result<Value, String>
where
    C: Fn() -> bool + 'static,
    F: FnMut(&str, Value) -> Result<Value, String> + 'static,
{
    run_with_mode(false, code, deadline, cancelled, dispatch)
}

pub fn run_with_mode<F, C>(
    browser_only: bool,
    code: &str,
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
            if browser_only
                && name != "$wait"
                && !(name == "mcp"
                    && args["source"] == "ui"
                    && args["tool"].as_str().is_some_and(crate::is_browser_route))
            {
                return Err(fail("Only browser actions are available here"));
            }
            let reply = dispatch(&name, args);
            calls.check().map_err(fail)?;
            let reply = reply.map_err(|e| fail(&e.chars().take(512).collect::<String>()))?;
            let bytes = encode(&reply).map_err(fail)?;
            Ok(String::from_utf8(bytes).expect("serde_json emits UTF-8"))
        };

        let launched = (|| {
            let start: Function = ctx.eval(START)?;
            let host = Function::new(ctx.clone(), MutFn::new(invoke))?;
            start.call::<_, Promise>((
                code,
                host,
                SNAPSHOT_TTL_ADVISORY,
                MAX_BYTES as u32,
                serde_json::to_string(
                    &crate::WEBVIEW
                        .iter()
                        .copied()
                        .collect::<std::collections::BTreeMap<_, _>>(),
                )
                .unwrap(),
                browser_only,
            ))
        })();
        let compiling = launched.is_err();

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
        result.map_err(|e| diagnostic(&ctx, e, code, compiling))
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
            Instant::now() + MAX_DURATION,
            || false,
            |_, _| Err("unexpected tool dispatch".into()),
        )
    }

    #[test]
    fn browser_entry_accepts_expressions_and_bodies_and_restricts_dispatch() {
        let eval = |code: &str| {
            run_with_mode(
                true,
                code,
                Instant::now() + MAX_DURATION,
                || false,
                |_, _| panic!("unexpected call"),
            )
        };
        assert_eq!(eval("help('snapshot')").unwrap(), "browser_snapshot");
        assert_eq!(
            eval("return await help('reload')").unwrap(),
            "browser_reload"
        );
        assert!(eval("state.history()").is_err());
    }
    #[test]
    fn browser_helpers_use_ui_routes() {
        let value = run_script(
            "return control.checked(await control.snapshot())",
            Instant::now() + MAX_DURATION,
            || false,
            |name, args| {
                assert_eq!(name, "mcp");
                assert_eq!(
                    args,
                    json!({"source":"ui","tool":"browser_snapshot","arguments":{}})
                );
                Ok(json!({"title":"Control"}))
            },
        )
        .unwrap();
        assert_eq!(value["title"], "Control");
        assert!(run("return control.call('not_a_route')").is_err());
    }
    #[test]
    fn real_async_control_flow_chains_tool_results_and_preserves_envelopes() {
        let envelope = json!({"content":[{"type":"text","text":"abc"},{"type":"image","data":"AA==","mimeType":"image/png"}]});
        let attachment = envelope.clone();
        let value = run_script(
            r#"
            let n = 10;
            for (let i = 0; i < 70; ++i) {
                if (i % 2 === 0) n = await tools.call("increment", {n});
                else n = await tools.mcp("apps", "increment", {n});
            }
            const receipt = await tools.call("receipt");
            return {n, attachment: await tools.wait(receipt)};
        "#,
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
                if (!Object.isFrozen(tools) || !Object.isFrozen(tools.apps) || !Object.isFrozen(tools.files))
                    throw new Error("mutable tools namespace");
                return [
                    await tools.files.read({path:"/sdcard/a"}), await tools.files.delete({path:"/sdcard/a", expected_sha256:"0".repeat(64)}),
                    await tools.mode(), await tools.mcp_get(), await tools.mcp_get({mode:"active"}),
                    await tools.apps.providers(), await tools.apps.discover(),
                    await tools.apps.discover({}), await tools.apps.tools({provider:"x/y", route_ref:"a".repeat(32)}),
                ];
            "#,
            Instant::now() + MAX_DURATION,
            || false,
            |name, args| Ok(json!([name, args])),
        )
        .unwrap();
        assert_eq!(
            routes,
            json!([
                ["read", {"path":"/sdcard/a"}], ["mcp", {"source":"files","tool":"delete","arguments":{"path":"/sdcard/a","expected_sha256":"0".repeat(64)}}],
                ["mode", {}], ["mcp_get", {}], ["mcp_get", {"mode":"active"}],
                ["mcp", {"source":"apps","tool":"providers","arguments":{}}],
                ["mcp", {"source":"apps","tool":"discover","arguments":{}}],
                ["mcp", {"source":"apps","tool":"discover","arguments":{}}],
                ["mcp", {"source":"apps","tool":"tools","arguments":{"provider":"x/y","route_ref":"a".repeat(32)}}],
            ])
        );
    }

    #[test]
    fn snapshot_globals_are_synchronous_and_preserve_json_by_value() {
        let mut entries = std::collections::HashMap::new();
        let result = run_script(
            r#"
                const original = {list: [1, null, false]};
                if (!Object.isFrozen(state) || state.save !== save || state.load !== load ||
                    state.remove !== remove || state.history !== history) throw new Error("state bindings");
                const saved = state.save("object", original);
                original.list[0] = 2;
                const loaded = state.load("object");
                loaded.list[0] = 3;
                globalThis.save("null", null, 17);
                return [saved === undefined, load("object"), load("null") === null,
                        load("absent") === undefined, state.remove("object"), remove("object"),
                        load("object") === undefined];
            "#,
            Instant::now() + MAX_DURATION,
            || false,
            move |name, args| {
                let key = args["key"].as_str().unwrap();
                match name {
                    "$save" => {
                        let expected = match key {
                            "object" => {
                                json!({"key":"object","value":{"list":[1,null,false]},"ttl":900})
                            }
                            "null" => json!({"key":"null","value":null,"ttl":17}),
                            _ => panic!("unexpected key"),
                        };
                        assert_eq!(args, expected);
                        entries.insert(key.to_owned(), args["value"].clone());
                        Ok(Value::Null)
                    }
                    "$load" => {
                        assert_eq!(args, json!({"key":key}));
                        Ok(Value::Array(
                            entries.get(key).cloned().into_iter().collect(),
                        ))
                    }
                    "$remove" => {
                        assert_eq!(args, json!({"key":key}));
                        Ok(Value::Bool(entries.remove(key).is_some()))
                    }
                    _ => panic!("unexpected tool dispatch"),
                }
            },
        )
        .unwrap();
        assert_eq!(
            result,
            json!([true, {"list":[1,null,false]}, true, true, true, false, true])
        );
    }

    #[test]
    fn history_preserves_page_order_and_forwards_the_opaque_cursor() {
        let result = run_script(
            r#"
                const newest = state.history();
                const older = history(50, newest.next_cursor);
                return [newest.entries, older.entries, older.next_cursor];
            "#,
            Instant::now() + MAX_DURATION,
            || false,
            |name, args| {
                assert_eq!(name, "$history");
                if args == json!({"limit":10}) {
                    Ok(
                        json!({"entries":[{"id":"newest"},{"id":"middle"}],"next_cursor":"opaque/+"}),
                    )
                } else {
                    assert_eq!(args, json!({"limit":50,"before":"opaque/+"}));
                    Ok(json!({"entries":[{"id":"oldest"}],"next_cursor":null}))
                }
            },
        );
        assert_eq!(
            result.unwrap(),
            json!([[{"id":"newest"},{"id":"middle"}],[{"id":"oldest"}],null])
        );
    }

    #[test]
    fn joined_history_uses_explicit_private_routes_and_self_remains_default() {
        let calls = Rc::new(std::cell::RefCell::new(Vec::new()));
        let recorded = calls.clone();
        let result = run_script(
            r#"
                const h = state.history;
                if (h !== history || ![h, h.get, h.invite, h.join, h.leave].every(Object.isFrozen))
                    throw new Error("mutable history interface");
                const invite = h.invite("research");
                if (h.join(invite) !== undefined) throw new Error("unexpected join result");
                h();
                h({});
                h({limit: 2});
                h({includeSubagents: false, limit: 2});
                h({includeSubagents: true});
                h({__proto__: null, includeSubagents: true, before: "page/+", limit: 3});
                return h.leave();
            "#,
            Instant::now() + MAX_DURATION,
            || false,
            move |name, args| {
                recorded.borrow_mut().push(json!([name, args]));
                match name {
                    "$historyInvite" => Ok(json!("private-test-token")),
                    "$historyJoin" => Ok(Value::Null),
                    "$historyLeave" => Ok(json!(false)),
                    "$history" => Ok(json!({"entries":[], "next_cursor":null})),
                    _ => panic!("unexpected dispatch"),
                }
            },
        );
        assert_eq!(result.unwrap(), false);
        assert_eq!(
            *calls.borrow(),
            vec![
                json!(["$historyInvite", {"label":"research"}]),
                json!(["$historyJoin", {"invite":"private-test-token"}]),
                json!(["$history", {"limit":10}]),
                json!(["$history", {"limit":10}]),
                json!(["$history", {"limit":2}]),
                json!(["$history", {"limit":2}]),
                json!(["$history", {"includeSubagents":true,"limit":10}]),
                json!(["$history", {"includeSubagents":true,"limit":3,"before":"page/+"}]),
                json!(["$historyLeave", {}]),
            ]
        );
    }

    #[test]
    fn history_get_selects_one_row_by_id_and_defaults_to_self() {
        let calls = Rc::new(std::cell::RefCell::new(Vec::new()));
        let recorded = calls.clone();
        let result = run_script(
            r#"
                const id = "AAAAAAAAAAAAAAAAAAAAAA";
                const history = state.history;
                const args = history.get(id).arguments;
                const result = history.get(id, {}).result;
                const merged = history.get(id, {includeSubagents:true});
                const missing = history.get("BBBBBBBBBBBBBBBBBBBBBA", {includeSubagents:false});
                return [args, result, merged.arguments_omitted, Object.hasOwn(merged, "arguments"), missing];
            "#,
            Instant::now() + MAX_DURATION,
            || false,
            move |name, args| {
                assert_eq!(name, "$historyGet");
                recorded.borrow_mut().push(args.clone());
                let id = &args["id"];
                if id == "BBBBBBBBBBBBBBBBBBBBBA" {
                    Ok(Value::Null)
                } else if args.get("includeSubagents").is_some() {
                    Ok(json!({"id":id,"arguments_omitted":"private","result":false}))
                } else {
                    Ok(json!({"id":id,"arguments":{"limit":1},"result":[null, false]}))
                }
            },
        );
        assert_eq!(
            result.unwrap(),
            json!([{"limit":1},[null,false],"private",false,null])
        );
        assert_eq!(
            *calls.borrow(),
            vec![
                json!({"id":"AAAAAAAAAAAAAAAAAAAAAA"}),
                json!({"id":"AAAAAAAAAAAAAAAAAAAAAA"}),
                json!({"id":"AAAAAAAAAAAAAAAAAAAAAA","includeSubagents":true}),
                json!({"id":"BBBBBBBBBBBBBBBBBBBBBA"}),
            ]
        );
        for reply in [json!([]), json!({"name":"mode"}), json!({"id":"other"})] {
            let err = run_script(
                "history.get('AAAAAAAAAAAAAAAAAAAAAA')",
                Instant::now() + MAX_DURATION,
                || false,
                move |_, _| Ok(reply.clone()),
            )
            .unwrap_err();
            assert!(err.starts_with("invalid history get reply"), "{err}");
        }
    }

    #[test]
    fn history_rejects_malformed_options_and_membership_calls_before_dispatch() {
        let calls = Rc::new(Cell::new(0));
        let count = calls.clone();
        let result = run_script(
            r#"
                const h = state.history;
                let getterRead = false;
                for (const invalid of [
                    () => h({includeSubagents: undefined}), () => h({includeSubagents: "true"}),
                    () => h({includeSubagents: true, scope: "raw"}),
                    () => h(Object.create({includeSubagents: true})),
                    () => h({get includeSubagents() { getterRead = true; return true; }}),
                    () => h(Object.defineProperty({includeSubagents: true}, "scope", {value: "raw"})),
                    () => h({includeSubagents: true, [Symbol()]: "raw"}),
                    () => h({includeSubagents: true}, undefined),
                    () => h({includeSubagents: true, limit: undefined}),
                    () => h({includeSubagents: true, limit: 51}),
                    () => h({includeSubagents: true, before: undefined}),
                    () => h({includeSubagents: true, before: null}),
                    () => h.get(), () => h.get(null), () => h.get(""), () => h.get({id:"x"}),
                    () => h.get("x", undefined), () => h.get("x", null), () => h.get("x", []),
                    () => h.get("x", {}, true), () => h.get("x", {includeSubagents: undefined}),
                    () => h.get("x", {includeSubagents: 1}), () => h.get("x", {scope: "raw"}),
                    () => h.get("x", {limit: 1}), () => h.get("x", {before: "cursor"}),
                    () => h.get("x", Object.create({includeSubagents:true})),
                    () => h.get("x", {get includeSubagents() { getterRead = true; return true; }}),
                    () => h.invite(), () => h.invite(""), () => h.invite({label:"x"}),
                    () => h.invite("x", "scope"), () => h.join(), () => h.join(""),
                    () => h.join({invite:"x"}), () => h.join("x", "scope"), () => h.leave("scope"),
                ]) {
                    try { invalid(); } catch { continue; }
                    throw new Error("accepted invalid history call");
                }
                return getterRead;
            "#,
            Instant::now() + MAX_DURATION,
            || false,
            move |_, _| {
                count.set(count.get() + 1);
                Err("unexpected dispatch".into())
            },
        );
        assert_eq!(result.unwrap(), false);
        assert_eq!(calls.get(), 0);
    }

    #[test]
    fn history_membership_errors_do_not_disclose_tokens() {
        for (code, reply, expected) in [
            (
                "history.invite('research')",
                Err("backend error: private-test-token"),
                "could not issue",
            ),
            (
                "history.join('private-test-token')",
                Err("unknown invite: private-test-token"),
                "could not accept",
            ),
            (
                "history.invite('research')",
                Ok(json!({"invite":"private-test-token"})),
                "invalid history invite reply",
            ),
            (
                "history.join('private-test-token')",
                Ok(json!("private-test-token")),
                "invalid history join reply",
            ),
            (
                "history.leave()",
                Ok(Value::Null),
                "invalid history leave reply",
            ),
        ] {
            let err = run_script(
                code,
                Instant::now() + MAX_DURATION,
                || false,
                move |_, _| reply.clone().map_err(str::to_owned),
            )
            .unwrap_err();
            assert!(
                err.starts_with(expected) && !err.contains("private-test-token"),
                "{err}"
            );
        }
    }

    #[test]
    fn capped_saves_notify_the_script_and_signal_the_host_even_if_ignored() {
        let calls = Rc::new(std::cell::RefCell::new(Vec::new()));
        let recorded = calls.clone();
        let result = run_script(
            r#"
                const ordinary = save("key", 1, 86400);
                const capped = save("key", 1, 86401);
                save("ignored", 2, 1e20);
                return [ordinary === undefined, capped];
            "#,
            Instant::now() + MAX_DURATION,
            || false,
            move |name, args| {
                assert_eq!(name, "$save");
                recorded.borrow_mut().push(args);
                Ok(Value::Null)
            },
        );
        assert_eq!(
            *calls.borrow(),
            vec![
                json!({"key":"key","value":1,"ttl":86400}),
                json!({"key":"key","value":1,"ttl":86400,"capped":true}),
                json!({"key":"ignored","value":2,"ttl":86400,"capped":true}),
            ]
        );
        assert_eq!(
            result.unwrap(),
            json!([true, {"ttl_seconds":86400,"advisory":SNAPSHOT_TTL_ADVISORY}])
        );
    }

    #[test]
    fn invalid_snapshot_calls_fail_before_dispatch() {
        let result = run_script(
            r#"
                const cycle = {}; cycle.self = cycle;
                for (const invalid of [
                    () => save("k"), () => save("k", undefined), () => save({}, 1),
                    () => save("k", 1, "2"), () => save("k", 1, 0), () => save("k", 1, 1.5),
                    () => save("k", 1, 2, {}), () => save("k", cycle), () => save("k", 1n),
                    () => save("k", {bad: undefined}), () => save("k", [NaN]), () => save("k", () => 1),
                    () => load(), () => load(123), () => load("k", {}), () => remove(null),
                    () => remove("k", true), () => save("k", 1, NaN), () => save("k", 1, Infinity),
                    () => save("k", new Map([["a", 1]])), () => save("k", new Set([1])),
                    () => save("k", new Date(0)), () => save("k", /x/), () => save("k", Promise.resolve(1)),
                    () => save("k", Object(true)), () => save("k", Object.assign(() => 1, {toJSON: () => 1})),
                    () => history(0), () => history(51), () => history(1.5), () => history("10"),
                    () => history(10, null), () => history(10, 123), () => history(1, "cur", true),
                ]) {
                    try { invalid(); } catch { continue; }
                    throw new Error("invalid snapshot accepted");
                }
                return true;
            "#,
            Instant::now() + MAX_DURATION,
            || false,
            |_, _| panic!("invalid snapshot dispatched"),
        );
        assert_eq!(result.unwrap(), true);
    }

    #[test]
    fn malformed_snapshot_replies_and_late_writes_fail() {
        for (code, reply) in [
            ("save('key', 1)", json!(true)),
            ("load('key')", Value::Null),
            ("load('key')", json!([1, 2])),
            ("remove('key')", json!(0)),
            ("history()", json!({"entries":[]})),
            ("history()", json!({"entries":{},"next_cursor":null})),
            ("history()", json!({"entries":[],"next_cursor":10})),
            ("history(1)", json!({"entries":[1,2],"next_cursor":null})),
        ] {
            let err = run_script(
                code,
                Instant::now() + MAX_DURATION,
                || false,
                move |_, _| Ok(reply.clone()),
            )
            .unwrap_err();
            assert!(err.contains("invalid snapshot"), "{code}: {err}");
        }
        assert!(
            run("return { toJSON() { save('late', 1); } }")
                .unwrap_err()
                .starts_with("script has finished (line 1, column ")
        );
    }

    #[test]
    fn snapshot_argument_and_reply_limits_include_the_whole_envelope() {
        let result = run_script(
            r#"
                const space = 65536 - JSON.stringify({key:"k", value:"", ttl:900}).length;
                const value = "é".repeat(Math.floor(space / 2)) + "x".repeat(space % 2);
                function expectLimit(operation) {
                    try { operation(); } catch (e) {
                        if (e.message.includes("byte limit")) return;
                        throw e;
                    }
                    throw new Error("oversized snapshot accepted");
                }
                save("k", value);
                expectLimit(() => save("k", value + "x"));
                const exact = load("exact");
                expectLimit(() => load("over"));
                expectLimit(() => history(1, "é".repeat(32768)));
                expectLimit(() => history(1));
                return exact.length;
            "#,
            Instant::now() + MAX_DURATION,
            || false,
            |name, args| match name {
                "$save" => {
                    assert_eq!(serde_json::to_vec(&args).unwrap().len(), MAX_BYTES);
                    Ok(Value::Null)
                }
                "$load" => {
                    let mut value = "é".repeat((MAX_BYTES - 4) / 2);
                    if args["key"] == "over" {
                        value.push('x');
                    }
                    Ok(json!([value]))
                }
                "$history" => {
                    assert_eq!(args, json!({"limit":1}));
                    Ok(json!({"entries":["x".repeat(MAX_BYTES)],"next_cursor":null}))
                }
                _ => panic!("unexpected tool dispatch"),
            },
        );
        assert_eq!(result.unwrap(), json!((MAX_BYTES - 4) / 2));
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
            "tools.call('$save', {key:'x',value:1,ttl:900})",
            "tools.call('$load', {key:'x'})",
            "tools.call('$remove', {key:'x'})",
            "tools.call('$history', {limit:10})",
            "tools.call('$historyGet', {id:'x'})",
            "tools.call('$historyInvite', {label:'x'})",
            "tools.call('$historyJoin', {invite:'x'})",
            "tools.call('$historyLeave', {})",
            "tools.call('$log', {text:'hi'})",
            "tools.call('$stdin', {})",
            "tools.call('$future', {})",
            "tools.mcp('apps', 'providers', {}, {receipt_continuation:true})",
            "tools.wait({id:'job'}, {extra:true})",
        ] {
            let result = run_script(
                &format!("return await {expression}"),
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
    fn console_and_stdin_use_private_synchronous_callbacks() {
        let expected_line = r#"hello\nworld {"n":[1,true,null],"access":"[Accessor]","self":"[Circular]"} 4n undefined"#;
        let mut lines = [expected_line, ""].into_iter();
        let mut chunks = [json!(""), json!("line\n"), Value::Null].into_iter();
        let result = run_script(
            r#"
                const obj = {n: [1, true, null], get access() { throw "getter ran"; }};
                obj.self = obj;
                if (console.log("hello\nworld", obj, 4n, undefined) !== undefined) throw "log return";
                console.log();
                return [stdin.read(), await stdin.read(), stdin.read(), Object.isFrozen(stdin),
                        Object.isFrozen(console), typeof process, typeof require];
            "#,
            Instant::now() + MAX_DURATION,
            || false,
            move |name, args| match name {
                "$log" => {
                    assert_eq!(args, json!({"text":lines.next().unwrap()}));
                    Ok(Value::Null)
                }
                "$stdin" => {
                    assert_eq!(args, json!({}));
                    Ok(chunks.next().unwrap())
                }
                _ => panic!("unexpected route {name}"),
            },
        );
        assert_eq!(
            result.unwrap(),
            json!(["", "line\n", null, true, true, "undefined", "undefined"])
        );
    }

    #[test]
    fn console_limits_the_whole_utf8_line_before_dispatch() {
        let result = run_script(
            r#"
                const space = 65536 - JSON.stringify({text:""}).length;
                const exact = "é".repeat(Math.floor(space / 2)) + "x".repeat(space % 2);
                console.log(exact);
                for (const value of [exact + "x", {long: "a".repeat(65536)}, "\n".repeat(32768)]) {
                    try { console.log(value); } catch (e) {
                        if (e.message.includes("byte limit")) continue;
                        throw e;
                    }
                    throw "oversized log accepted";
                }
                return true;
            "#,
            Instant::now() + MAX_DURATION,
            || false,
            |name, args| {
                assert_eq!(name, "$log");
                assert_eq!(serde_json::to_vec(&args).unwrap().len(), MAX_BYTES);
                Ok(Value::Null)
            },
        );
        assert_eq!(result.unwrap(), true);
        assert!(
            run("stdin.read(1)")
                .unwrap_err()
                .starts_with("expected stdin.read()")
        );
        for (code, reason) in [
            ("stdin.read()", "invalid stdin.read reply"),
            ("console.log()", "invalid console.log reply"),
        ] {
            let err = run_script(
                code,
                Instant::now() + MAX_DURATION,
                || false,
                |_, _| Ok(json!(1)),
            )
            .unwrap_err();
            assert!(err.starts_with(reason), "{err}");
        }
    }

    #[test]
    fn diagnostics_report_quickjs_user_locations_only() {
        assert_eq!(
            run("await Promise.resolve();\n\n throw new Error('boom')").unwrap_err(),
            "boom (line 3, column 12)"
        );
        assert_eq!(
            run("await Promise.resolve();\n await tools.call('no')").unwrap_err(),
            "unexpected tool dispatch (line 2, column 14)"
        );
        let syntax = run("const x = 1;\n  const broken = ;").unwrap_err();
        assert!(syntax.ends_with("(line 2, column 18)"), "{syntax}");
        let eof = run("const x = 1;\nreturn (").unwrap_err();
        assert!(eof.ends_with("(line 2, column 9)"), "{eof}");
        assert_eq!(
            run("try {\n  const s='é🦊'; throw new Error('x');\n} catch(e){throw e}").unwrap_err(),
            "x (line 2, column 27)"
        );
        let parse = run("const x = 1;\nJSON.parse('\\n\\n\\n?')").unwrap_err();
        assert!(parse.ends_with("(line 2, column 6)"), "{parse}");
        assert_eq!(
            run("await Promise.resolve(); throw 'plain'").unwrap_err(),
            "plain"
        );
        let long = run("throw new Error('🦊'.repeat(1000))").unwrap_err();
        assert!(
            long.len() <= 512 && long.ends_with("(line 1, column 21)"),
            "{long}"
        );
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
    fn tools_is_the_only_script_argument() {
        assert_eq!(
            run("return [arguments.length, arguments[0] === tools, typeof input]").unwrap(),
            json!([1, true, "undefined"])
        );
        assert!(run("return input").is_err());
    }

    #[test]
    fn source_call_reply_and_return_sizes_use_utf8_bytes() {
        let source = format!("//{}", "é".repeat((MAX_BYTES - 2) / 2));
        assert_eq!(run(&source).unwrap(), Value::Null);
        assert!(run(&(source + "x")).unwrap_err().contains("source byte"));

        // Send the same exact-limit JSON object across all three value boundaries.
        let deadline = Instant::now() + MAX_DURATION;
        let result = run_script(
            "return await tools.mcp_get({name:'x' + 'é'.repeat(32762)})",
            deadline,
            || false,
            |name, args| {
                assert_eq!(name, "mcp_get");
                assert_eq!(serde_json::to_vec(&args).unwrap().len(), MAX_BYTES);
                Ok(args)
            },
        )
        .unwrap();
        assert_eq!(result, json!({"name":format!("x{}", "é".repeat(32762))}));
        assert!(
            run_script(
                "return await tools.mcp_get({name:'xx' + 'é'.repeat(32762)})",
                deadline,
                || false,
                |_, _| panic!("oversized arguments dispatched")
            )
            .unwrap_err()
            .contains("byte limit")
        );
        assert!(
            run_script(
                "await tools.mode()",
                deadline,
                || false,
                |_, _| { Ok(json!("a".repeat(MAX_BYTES - 1))) }
            )
            .unwrap_err()
            .contains("byte limit")
        );
        assert!(
            run("return 'x' + 'é'.repeat(32767)")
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
