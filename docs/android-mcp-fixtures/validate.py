#!/usr/bin/env python3
"""Run docs fixtures against production source; build only two small host drivers."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

DEFAULT_REF = "b92f82f761bf0555a9b7cb08c3a4f69f20652142"
RUST_PATHS = {
    "provider": "native/bridge/src/mcp_provider.rs",
    "modules": "native/bridge/src/tools/modules.rs",
    "helpers": "native/bridge/src/tools.rs",
}
KOTLIN_PATHS = {
    "normalizer": "app/src/main/java/dev/aicore/app/phone/mcp/AndroidMcpDescription.kt",
    "parser": "app/src/main/java/dev/aicore/app/phone/PhoneAction.kt",
    "report_budget": "app/src/main/java/dev/aicore/app/phone/PhoneSession.kt",
    "exception": "app/src/main/java/dev/aicore/app/phone/mcp/AndroidMcpException.kt",
}

RUST_DRIVER = r'''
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
'''

KOTLIN_DRIVER = r'''
package dev.aicore.app.phone
import dev.aicore.app.phone.mcp.normalizeAndroidMcpDescription
import java.io.File
import org.json.JSONObject
import org.json.JSONArray
import dev.aicore.app.phone.mcp.AndroidMcpException

fun main(args: Array<String>) {
    val descriptions = JSONObject(File(args[0]).readText()).getJSONArray("cases")
    for (i in 0 until descriptions.length()) {
        val case = descriptions.getJSONObject(i)
        val input = if (case.isNull("input")) "" else case.getString("input")
        val actual = normalizeAndroidMcpDescription(input)
        check(actual == case.getString("expected")) { "Description mismatch: ${case.getString("case")}" }
        check(actual.toByteArray(Charsets.UTF_8).size == case.getInt("expected_utf8_bytes"))
    }
    val fixture = JSONObject(File(args[1]).readText())
    val valid = fixture.getJSONArray("valid_discovery")
    for (i in 0 until valid.length()) {
        val case = valid.getJSONObject(i)
        val args = case.getJSONObject("request").getJSONObject("params").getJSONObject("arguments")
        val request = JSONObject(args.toString()).put("op", "plugins")
        val parsed = PhoneMcpProviderRequest.parse(request) as PhoneMcpProviderRequest.Plugins
        val expected = case.getJSONObject("expected_provider_request")
        check(parsed.mode.wireValue == expected.getString("mode"))
        check(parsed.showTools == expected.getBoolean("show_tools"))
    }
    val invalid = fixture.getJSONArray("invalid_provider_requests")
    for (i in 0 until invalid.length()) {
        val case = invalid.getJSONObject(i)
        check(runCatching { PhoneMcpProviderRequest.parse(case.getJSONObject("provider_request")) }.isFailure) {
            "Accepted invalid provider request: ${case.getString("case")}"
        }
    }
    val workflow = fixture.getJSONObject("workflow_requests")
    var routed = 0
    for (key in workflow.keys()) {
        val params = workflow.getJSONObject(key).getJSONObject("params")
        if (params.getString("name") == "mcp") {
            val args = params.getJSONObject("arguments")
            val request = JSONObject(args.getJSONObject("arguments").toString()).put("op", args.getString("tool"))
            PhoneMcpProviderRequest.parse(request)
            routed++
        }
    }
    val numeric = JSONObject(File(args[2]).readText())
    val boundaryCases = numeric.getJSONArray("cases")
    val wireCases = JSONArray()
    for (i in 0 until boundaryCases.length()) {
        val case = boundaryCases.getJSONObject(i)
        val report = JSONObject(numeric.getJSONObject("report_template").toString())
        val tool = report.getJSONObject("value").getJSONArray("providers").getJSONObject(0)
            .getJSONObject("tools").getJSONArray("tools").getJSONObject(0)
        tool.getJSONObject("inputSchema").getJSONObject("properties").getJSONObject("n")
            .put("maximum", numeric.getString("number_as_java_double").toDouble())
        if (case.has("mutation")) {
            val mutation = case.getJSONObject("mutation")
            val path = mutation.getJSONArray("path")
            var parent: Any = report
            for (part in 0 until path.length() - 1) {
                parent = when (val value = parent) {
                    is JSONObject -> value.get(path.getString(part))
                    is JSONArray -> value.get(path.getInt(part))
                    else -> error("Invalid fixture mutation path")
                }
            }
            (parent as JSONObject).put(path.getString(path.length() - 1), mutation.get("value"))
        }
        val emptySize = report.toString().toByteArray(Charsets.UTF_8).size
        val padding = case.getInt("java_bytes") - emptySize
        check(padding >= 0)
        tool.put("description", "x".repeat(padding))
        val wire = report.toString()
        check(wire.toByteArray(Charsets.UTF_8).size == case.getInt("java_bytes"))
        check(wire.contains(numeric.getString("number_as_java_double")))
        val outcome = try {
            val checked = phoneMcpProviderReport(report.getString("op"), report.getJSONObject("value"))
            check(checked.toString() == wire)
            "ok"
        } catch (failure: AndroidMcpException) {
            check(failure.code == "provider_result_too_large")
            "size_error"
        }
        check(outcome == case.getString("android_helper")) { case.getString("case") }
        wireCases.put(JSONObject().put("case", case.getString("case"))
            .put("provider_request", case.optJSONObject("request") ?: numeric.getJSONObject("provider_request"))
            .put("wire", wire).put("java_bytes", case.getInt("java_bytes"))
            .put("native_bytes", case.getInt("native_bytes"))
            .put("native_receipt", case.getString("native_receipt"))
            .put("android_helper", outcome))
    }
    File(args[3]).writeText(wireCases.toString())
    println(JSONObject()
        .put("descriptions", descriptions.length())
        .put("valid_plugin_requests", valid.length())
        .put("invalid_provider_requests", invalid.length())
        .put("routed_workflow_requests", routed)
        .put("numeric_report_budget", boundaryCases.length()))
}
'''


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def top_level_block(source, pattern):
    """Extract one existing top-level declaration verbatim; fail on layout drift."""
    matches = list(re.finditer(pattern, source, re.M))
    if len(matches) != 1:
        raise RuntimeError(f"Expected one production declaration: {pattern}")
    start = matches[0].start()
    end = source.index("\n}", start) + 2
    return source[start:end]


def rust_function(source, name):
    return top_level_block(source, r"^(?:pub(?:\([^)]*\))? )?fn " + name + r"\b")


def cached_jar(cache, group, artifact, version):
    matches = sorted((cache / group / artifact / version).glob("*/*.jar"))
    if len(matches) != 1:
        raise RuntimeError(f"Expected one cached {group}:{artifact}:{version}; found {len(matches)}. No download attempted.")
    return str(matches[0])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-ref", default=DEFAULT_REF, help="Git source revision, defaults to the frozen integrated commit")
    parser.add_argument("--output-dir", type=Path, help="New directory under this worktree's .tmp; default creates a fresh unique directory")
    parser.add_argument("--cargo", default=shutil.which("cargo") or str(Path.home() / ".cargo/bin/cargo"))
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--gradle-cache", type=Path, default=Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1")
    parser.add_argument("--prepare-only", action="store_true", help="Generate drivers and exact commands, without running compilers or validators")
    args = parser.parse_args()
    fixtures = Path(__file__).resolve().parent
    root = fixtures.parents[1]
    git = lambda *argv: subprocess.check_output(["git", "-C", str(root), *argv], text=True).strip()
    source_ref = git("rev-parse", "--verify", args.source_ref + "^{commit}")
    if not args.prepare_only and shutil.disk_usage(root).free < 64 * 1024 * 1024:
        raise RuntimeError("Need at least 64 MiB free for isolated host compilation; use --prepare-only to save the recipe without compiling")
    tmp = root / ".tmp"
    tmp.mkdir(exist_ok=True)
    if args.output_dir:
        output = (root / args.output_dir).resolve()
        if not output.is_relative_to(tmp.resolve()) or output == tmp.resolve():
            raise RuntimeError("Output must be a new owned subdirectory of this worktree's .tmp")
        output.mkdir(parents=True, exist_ok=False)
    else:
        output = Path(tempfile.mkdtemp(prefix="plugin-fixture-validation-", dir=tmp))
    print(f"Validation directory: {output}", flush=True)
    report = {
        "status": "prepared",
        "source_ref": source_ref,
        "runner_sha256": digest(Path(__file__)),
        "fixtures": {name: {"sha256": digest(fixtures / name)} for name in ["plugin-discovery-v1.json", "description-v1.json", "numeric-boundaries-v1.json"]},
        "source_bindings": {},
        "commands": [],
        "scope": "Host production-source fixture checks only. No full bridge/app build, Gradle invocation, Android runtime, network, UI, transport or stateful authorization QA.",
    }

    def source(path):
        value = subprocess.check_output(["git", "-C", str(root), "show", f"{source_ref}:{path}"], text=True)
        report["source_bindings"][path] = {"git_blob": git("rev-parse", f"{source_ref}:{path}")}
        return value

    rust = output / "rust"
    src = rust / "src"
    src.mkdir(parents=True)
    (src / "mcp_provider.rs").write_text(source(RUST_PATHS["provider"]))
    modules = source(RUST_PATHS["modules"])
    # Keep production discover/plugins/route/schema functions unchanged. Only the
    # two MCP Tool constructors need rmcp; they are outside this fixture scope.
    for name in ["discover_tool", "call_tool"]:
        modules = modules.replace(rust_function(modules, name), "", 1)
    old_import = "JsonObject, MODES, Tool, ToolAnnotations, ToolReply, Value, flag, json, object, proof_schema,"
    if modules.count(old_import) != 1:
        raise RuntimeError("Production module import layout changed; review source binding")
    modules = modules.replace(old_import, "JsonObject, MODES, ToolReply, Value, flag, json, object, proof_schema,", 1)
    (src / "modules.rs").write_text(modules)
    helpers = source(RUST_PATHS["helpers"])
    modes = re.search(r"^const MODES:.*;$", helpers, re.M)
    if not modes:
        raise RuntimeError("Missing production MODES declaration")
    bound_helpers = modes.group(0) + "\n" + "\n\n".join(rust_function(helpers, name) for name in ["object", "proof_schema", "queued", "flag", "string"])
    (src / "main.rs").write_text(RUST_DRIVER.replace("// PRODUCTION_HELPERS", bound_helpers))
    (rust / "Cargo.toml").write_text("""[package]
name = "control-doc-fixture-validator"
version = "0.0.0"
edition = "2024"
[dependencies]
serde = { version = "=1.0.229", features = ["derive"] }
serde_json = "=1.0.154"
[profile.dev]
debug = 0
incremental = false
""")
    kotlin = output / "kotlin"
    kotlin.mkdir()
    (kotlin / "AndroidMcpDescription.kt").write_text(source(KOTLIN_PATHS["normalizer"]))
    request_type = top_level_block(source(KOTLIN_PATHS["parser"]), r"^internal sealed interface PhoneMcpProviderRequest \{")
    (kotlin / "PhoneMcpProviderRequest.kt").write_text("package dev.aicore.app.phone\nimport org.json.JSONObject\n\n" + request_type + "\n")
    (kotlin / "AndroidMcpException.kt").write_text(source(KOTLIN_PATHS["exception"]))
    report_helper = top_level_block(source(KOTLIN_PATHS["report_budget"]), r"^internal fun phoneMcpProviderReport\b")
    (kotlin / "PhoneMcpReportBudget.kt").write_text("package dev.aicore.app.phone\nimport org.json.JSONObject\nimport dev.aicore.app.phone.mcp.AndroidMcpException\n\n" + report_helper + "\n")
    (kotlin / "FixtureMain.kt").write_text(KOTLIN_DRIVER)
    cache = args.gradle_cache.expanduser().resolve()
    stdlib = cached_jar(cache, "org.jetbrains.kotlin", "kotlin-stdlib", "2.4.21")
    annotations = cached_jar(cache, "org.jetbrains", "annotations", "23.0.0")
    jsonjar = cached_jar(cache, "org.json", "json", "20250517")
    compiler_cp = [cached_jar(cache, "org.jetbrains.kotlin", artifact, "2.4.21") for artifact in ["kotlin-compiler-embeddable", "kotlin-script-runtime", "kotlin-daemon-embeddable"]]
    compiler_cp += [stdlib, annotations, cached_jar(cache, "org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.9.0"), cached_jar(cache, "org.jetbrains.kotlin", "kotlin-reflect", "1.6.10")]
    classes = kotlin / "classes"
    classes.mkdir()
    cargo = str(Path(args.cargo).absolute()) if os.sep in args.cargo else args.cargo
    env = os.environ.copy()
    env["TMPDIR"] = str(output)
    # Override inherited build-output locations so another worker's cache is not mutated.
    env["CARGO_TARGET_DIR"] = str(rust / "target")
    env["CARGO_INCREMENTAL"] = "0"
    env["PATH"] = str(Path(cargo).parent) + os.pathsep + env.get("PATH", "")
    report["environment_overrides"] = {key: env[key] for key in ["TMPDIR", "CARGO_TARGET_DIR", "CARGO_INCREMENTAL"]}
    java = [args.java, "-Xmx256m", "-XX:-UsePerfData", f"-Djava.io.tmpdir={output}"]
    rust_command = [cargo, "run", "--offline", "--quiet", "--jobs", "1", "--manifest-path", str(rust / "Cargo.toml"), "--", str(fixtures / "plugin-discovery-v1.json"), str(output / "numeric-reports.json"), str(output / "numeric-boundary-results.json")]
    compile_command = java + ["-cp", os.pathsep.join(compiler_cp), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-classpath", os.pathsep.join([stdlib, annotations, jsonjar]), "-d", str(classes)] + [str(kotlin / name) for name in ["AndroidMcpDescription.kt", "PhoneMcpProviderRequest.kt", "FixtureMain.kt", "AndroidMcpException.kt", "PhoneMcpReportBudget.kt"]]
    kotlin_command = java + ["-cp", os.pathsep.join([str(classes), stdlib, jsonjar]), "dev.aicore.app.phone.FixtureMainKt", str(fixtures / "description-v1.json"), str(fixtures / "plugin-discovery-v1.json"), str(fixtures / "numeric-boundaries-v1.json"), str(output / "numeric-reports.json")]
    report["commands"] = [compile_command, kotlin_command, rust_command]
    record = output / "validation.json"
    record.write_text(json.dumps(report, indent=2) + "\n")
    if args.prepare_only:
        print(f"Prepared commands only; no validation run. See {record}")
        return
    try:
        subprocess.run(compile_command, env=env, cwd=root, check=True)
        kotlin_run = subprocess.run(kotlin_command, env=env, cwd=root, text=True, stdout=subprocess.PIPE, check=True)
        report["kotlin_counts"] = json.loads(kotlin_run.stdout)
        print(f"Kotlin fixture evaluations: {sum(report['kotlin_counts'].values())}", flush=True)
        rust_run = subprocess.run(rust_command, env=env, cwd=root, text=True, stdout=subprocess.PIPE, check=True)
        report["rust_counts"] = json.loads(rust_run.stdout)
        report["numeric_boundary_results"] = json.loads((output / "numeric-boundary-results.json").read_text())
        print(f"Rust fixture evaluations: {sum(report['rust_counts'].values())}", flush=True)
        report["status"] = "passed"
        # Retain a small rerunnable binary and the bound sources, not compiler output.
        shutil.copy2(rust / "target/debug/control-doc-fixture-validator", rust / "validate-fixtures")
        shutil.rmtree(rust / "target")
    except (subprocess.CalledProcessError, ValueError) as error:
        report["status"] = "failed"
        report["failure"] = str(error)
        raise
    finally:
        record.write_text(json.dumps(report, indent=2) + "\n")
    print(f"Source bindings, exact commands and counts: {record}")


if __name__ == "__main__":
    main()
