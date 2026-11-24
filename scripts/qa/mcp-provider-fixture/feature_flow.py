#!/usr/bin/env python3
"""Root-operated, phase-driven QA MCP feature flow. No install, UI input or automatic replay."""
import argparse
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import stat
import sys
import types

sys.dont_write_bytecode = True
FIXTURE = "app.smallthingz.control.qa.mcpprovider"
FIXTURE_SHA = "8bbda04b1b4ac1e9616e6ddd11bb43eb6b4839a881abba88bc27374a69126cbc"
DEPENDENCIES = {
    "qa_recovery.py": "8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2",
    "qa_recovery_mcp.py": "4563b022aca5530b4dd76eb19d1117af11a081215f23ac81ed3848173f8887b8",
}
PROVIDERS = {name: FIXTURE + "/" + FIXTURE + "." + service for name, service in (
    ("plain", "PlainProvider"), ("missing", "MissingDescriptionProvider"), ("long", "LongDescriptionProvider"))}
# Literal expected output for the immutable fixture APK, not a second normalizer implementation.
DESCRIPTIONS = {
    "plain": "Read-only synthetic QA tools. Access requires Control approval and this provider’s consent.",
    "missing": "",
    "long": "QA provider with Unicode bidi safe 多言語 😀 onetwo " + "é" * 227,
}
PHASES = ("baseline", "request-enable", "resume-enable", "active", "call-status", "call-echo", "revoked", "finish")
NEGATIVE_PHASES = ("baseline", "request-enable", "resume-denial", "denied-inactive", "finish")
SCENARIOS = ("positive", "control-decline", "provider-decline")
PHASE_CHOICES = tuple(dict.fromkeys(PHASES + NEGATIVE_PHASES))
HEX32, HEX64 = re.compile(r"[0-9a-f]{32}"), re.compile(r"[0-9a-f]{64}")
PENDING_OUTCOMES = frozenset(("queued", "awaiting_approval", "claimed"))
STATE_MAX = 1024 * 1024
ECHO = "QA 多言語 😀"


class FlowFailure(Exception):
    """Only fixed nonsecret codes."""


class Pending(Exception):
    pass


def need(ok, code):
    if not ok:
        raise FlowFailure(code)


def hex_arg(value):
    if HEX64.fullmatch(value) is None:
        raise argparse.ArgumentTypeError("expected 64 lowercase hexadecimal characters")
    return value


def read_code(path, expected):
    with open(path, "rb", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW)) as stream:
        info = os.fstat(stream.fileno())
        need(stat.S_ISREG(info.st_mode) and info.st_uid == 0 and info.st_nlink == 1
             and info.st_mode & 0o022 == 0 and info.st_size <= 128 * 1024, "unsafe_script_file")
        data = stream.read(128 * 1024 + 1)
        need(hashlib.sha256(data).hexdigest() == expected, "script_hash_mismatch")
        return data


class PrivateState:
    """Root-owned 0700 directory, locked 0600 regular files, atomic/fsynced state."""
    def __init__(self, path):
        need(path.is_absolute() and path.parent.resolve() == path.parent, "state_directory_not_canonical")
        self.name = path.name
        need(re.fullmatch(r"[A-Za-z0-9_-]+\.json", self.name) is not None, "state_filename_invalid")
        self.directory = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        info = os.fstat(self.directory)
        need(info.st_uid == 0 and stat.S_IMODE(info.st_mode) == 0o700, "state_directory_not_private_root")
        self.lock = os.open(self.name + ".lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW,
                            0o600, dir_fd=self.directory)
        self.check_file(self.lock)
        try:
            fcntl.flock(self.lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise FlowFailure("state_in_use") from None
        try:
            fd = os.open(self.name, os.O_RDONLY | os.O_NOFOLLOW, dir_fd=self.directory)
        except FileNotFoundError:
            self.data = None
        else:
            with os.fdopen(fd, "rb") as stream:
                self.check_file(stream.fileno())
                self.data = json.loads(stream.read(STATE_MAX + 1))
            need(isinstance(self.data, dict) and self.data.get("schema") == 1, "state_format_invalid")

    @staticmethod
    def check_file(fd):
        info = os.fstat(fd)
        need(stat.S_ISREG(info.st_mode) and info.st_uid == 0 and info.st_nlink == 1
             and stat.S_IMODE(info.st_mode) == 0o600 and info.st_size <= STATE_MAX, "state_file_not_private_root")

    def save(self):
        data = json.dumps(self.data, ensure_ascii=True, separators=(",", ":")).encode()
        need(len(data) <= STATE_MAX, "state_too_large")
        name = self.name + ".new-" + secrets.token_hex(12)
        fd = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW,
                     0o600, dir_fd=self.directory)
        try:
            with os.fdopen(fd, "wb") as stream:
                stream.write(data)
                stream.flush()
                os.fsync(stream.fileno())
            os.replace(name, self.name, src_dir_fd=self.directory, dst_dir_fd=self.directory)
            os.fsync(self.directory)
        finally:
            try:
                os.unlink(name, dir_fd=self.directory)
            except FileNotFoundError:
                pass

    def close(self):
        os.close(self.lock)
        os.close(self.directory)


def package_identity(api, package, expected_sha):
    # Reuse qa_recovery identity primitives, but deliberately never call its process/production snapshot.
    need(package in (api.QA, FIXTURE), "package_not_allowed")
    listing = api.command("/system/bin/cmd", "package", "list", "packages", "-U", "--user", "0", package)
    uid = api.package_uid(listing, package)
    dedicated = api.command("/system/bin/cmd", "package", "list", "packages", "-U", "--user", "0", "--uid", str(uid))
    need(dedicated.strip() == f"package:{package} uid:{uid}", "package_uid_not_dedicated")
    paths = api.command("/system/bin/pm", "path", "--user", "0", package).splitlines()
    need(len(paths) == 1 and paths[0].startswith("package:/data/app/") and paths[0].endswith("/base.apk"),
         "monolithic_apk_required")
    actual = api.digest_file(paths[0][8:])
    need(actual["sha256"] == expected_sha, "installed_apk_hash_mismatch")
    details = api.command("/system/bin/dumpsys", "package", package)
    install = re.findall(r"\bfirstInstallTime=([^\r\n]+)", details)
    need(len(install) == 1, "installation_identity_unresolved")
    need(re.search(r"User 0:[^\n]*\bstopped=false\b", details) is not None, "package_stopped")
    return {"package": package, "uid": uid, "apk_sha256": expected_sha, "first_install": install[0].strip()}


class Flow:
    def __init__(self, args, store, api, mcp):
        self.args, self.store, self.api, self.mcp = args, store, api, mcp
        self.phases = PHASES if args.scenario == "positive" else NEGATIVE_PHASES
        need(args.phase in self.phases, "phase_not_allowed_for_scenario")
        identities = self.identities()
        need(identities["qa"]["uid"] != identities["fixture"]["uid"], "fixture_shares_qa_uid")
        binding = {"identities": identities, "variant": args.variant, "script_sha256": args.expected_script_sha256,
                   "dependency_sha256": DEPENDENCIES, "scenario": args.scenario}
        if store.data is None:
            need(args.phase == "baseline", "baseline_required")
            store.data = {"schema": 1, "binding": binding, "completed": [], "ops": {}, "session": None, "serial": 0}
            store.save()
        self.state = store.data
        need(self.state.get("binding") == binding, "state_candidate_or_installation_changed")
        self.uid = identities["qa"]["uid"]
        self.guard_endpoint()
        if "finish" in self.state["completed"]:
            need(args.phase == "finish", "flow_already_closed")
            return
        self.client = mcp.Client(mcp.qa_token(self.uid))
        self.client.session = self.state.get("session")
        self.client.serial = self.state.get("serial", 0)
        # Guard every HTTP POST, including initialize/mode/job. Never use Client.queued's replay/poll loop.
        original_call = self.client.call
        def guarded_call(*values, **options):
            self.guard_endpoint()
            try:
                return original_call(*values, **options)
            finally:
                self.state["session"] = self.client.session
                self.state["serial"] = self.client.serial
                self.store.save()
        self.client.call = guarded_call
        need(self.client.session is None or self.state.get("initialized") is True,
             "session_initialization_incomplete_no_retry")
        if self.client.session is None:
            need(not self.state.get("initialized"), "session_missing_no_automatic_reinitialization")
            init = self.client.call("initialize", {"protocolVersion": mcp.VERSION, "capabilities": {},
                "clientInfo": {"name": "control-qa-provider-flow", "version": "1"}})
            need(init.get("protocolVersion") == mcp.VERSION and init.get("serverInfo", {}).get("name") == "rc", "qa_mcp_identity")
            self.client.call("notifications/initialized", notification=True)
            self.state["initialized"] = True
            self.store.save()
        self.mode()

    def identities(self):
        return {"qa": package_identity(self.api, self.api.QA, self.args.expected_qa_sha256),
                "fixture": package_identity(self.api, FIXTURE, FIXTURE_SHA)}

    def guard_endpoint(self):
        rows = [row for row in self.api.listeners() if row["port"] == 18766]
        need(len(rows) == 1 and rows[0]["uid"] == self.uid and rows[0]["ipv4_loopback"], "qa_endpoint_not_owned_loopback")

    def mode(self):
        mode = self.client.tool("mode", {})
        need(mode.get("connected") is True and "android" in mode.get("allowed_modes", []), "qa_android_not_admitted")
        need(isinstance(mode.get("request_scope"), str) and HEX32.fullmatch(mode["request_scope"])
             and type(mode.get("request_time")) is int and mode["request_time"] > 0, "qa_request_scope_missing")
        previous = self.state.setdefault("scope", mode["request_scope"])
        need(previous == mode["request_scope"], "qa_pairing_changed")
        self.store.save()
        return mode

    def submit_or_read(self, tag, tool, arguments, submit_only=False, expect_control_decline=False):
        operations = self.state["ops"]
        if tag not in operations:
            need(self.identities() == self.state["binding"]["identities"], "installed_identity_changed")
            mode = self.mode()
            key = f"{mode['request_scope']}.{mode['request_time']}.{secrets.token_hex(32)}"
            submitted_arguments = json.loads(json.dumps(arguments))
            nested = submitted_arguments if tool == "mcp_get" else submitted_arguments["arguments"]
            nested.update(request_key=key, receipt_continuation=True)
            operations[tag] = {"status": "dispatching", "tool": tool, "arguments": submitted_arguments}
            self.store.save()  # A crash/lost response here blocks resubmission, even for synthetic calls.
            receipt = self.client.tool(tool, submitted_arguments)
            need(isinstance(receipt, dict) and isinstance(receipt.get("id"), str)
                 and HEX32.fullmatch(receipt["id"]) and isinstance(receipt.get("receipt_proof"), str)
                 and HEX64.fullmatch(receipt["receipt_proof"]), "submission_receipt_invalid")
            operations[tag].update(status="received", id=receipt["id"], proof=receipt["receipt_proof"], receipt=receipt)
            self.store.save()
        operation = operations[tag]
        need(operation.get("status") == "received", "submission_outcome_unknown_no_replay")
        saved_arguments = json.loads(json.dumps(operation["arguments"]))
        saved_nested = saved_arguments if operation["tool"] == "mcp_get" else saved_arguments["arguments"]
        saved_nested.pop("request_key", None)
        saved_nested.pop("receipt_continuation", None)
        need(operation["tool"] == tool and saved_arguments == arguments, "saved_operation_mismatch_no_replay")
        receipt = operation["receipt"]
        if submit_only:
            need(receipt.get("outcome") in PENDING_OUTCOMES, "enable_not_pending_for_manual_approval")
            return receipt
        if receipt.get("outcome") in PENDING_OUTCOMES:
            receipt = self.client.tool("job", {"op": "get", "id": operation["id"], "receipt_proof": operation["proof"]})
            need(isinstance(receipt, dict) and receipt.get("id") == operation["id"], "job_receipt_mismatch")
            operation["receipt"] = receipt
            self.store.save()
        if receipt.get("outcome") in PENDING_OUTCOMES:
            raise Pending()
        if expect_control_decline:
            need(self.args.scenario == "control-decline" and tag == "enable" and tool == "mcp"
                 and arguments == {"source": "apps", "tool": "request_enable",
                                   "arguments": {"provider": PROVIDERS[self.args.variant]}}, "denial_scope_invalid")
            need(receipt.get("outcome") == "denied", "control_decline_not_definitive_no_replay")
        else:
            need(receipt.get("outcome") == "completed", "job_terminal_not_completed_no_replay")
        return receipt

    def result(self, tag, tool, arguments, operation):
        receipt = self.submit_or_read(tag, tool, arguments)
        result = receipt.get("mcp_result")
        need(isinstance(result, dict) and result.get("op") == operation, "provider_result_operation_mismatch")
        need(len(json.dumps(result, ensure_ascii=False, separators=(",", ":")).encode()) <= 16384, "provider_result_oversize")
        return result

    def apps(self, tag, operation, arguments):
        need(arguments.get("provider") == PROVIDERS[self.args.variant], "provider_outside_fixture_selection")
        return self.result(tag, "mcp", {"source": "apps", "tool": operation, "arguments": arguments}, operation)

    def plugins(self, tag, mode, show_tools=False):
        result = self.result(tag, "mcp_get", {"mode": mode, "show_tools": show_tools}, "plugins")
        need(result.get("status") == "ok", "plugin_query_failed")
        value = result.get("value")
        need(isinstance(value, dict) and set(value) == {"mode", "providers"} and value["mode"] == mode,
             "plugin_value_shape")
        rows = value["providers"]
        need(isinstance(rows, list) and len(rows) <= 32, "plugin_provider_limit")
        ids = set()
        own = {}
        for row in rows:
            keys = {"id", "label", "description"} | ({"route_ref"} if mode == "active" else set()) | ({"tools"} if show_tools else set())
            need(isinstance(row, dict) and set(row) == keys, "plugin_row_shape")
            need(isinstance(row["id"], str) and row["id"] not in ids, "plugin_duplicate_id")
            ids.add(row["id"])
            need(isinstance(row["label"], str) and len(row["label"].encode()) <= 256, "plugin_label_bound")
            text = row["description"]
            need(isinstance(text, str) and len(text.encode()) <= 512 and text == text.strip()
                 and "  " not in text and all(c == " " or not c.isspace() for c in text)
                 and not any(ord(c) < 32 or 127 <= ord(c) <= 159 or 0x202a <= ord(c) <= 0x202e
                             or 0x2066 <= ord(c) <= 0x2069 for c in text), "plugin_description_not_sanitized")
            if mode == "active":
                need(isinstance(row["route_ref"], str) and HEX32.fullmatch(row["route_ref"]), "plugin_route_invalid")
            for variant, provider in PROVIDERS.items():
                if row["id"] == provider:
                    need(row["label"] == "Control MCP QA fixture" and text == DESCRIPTIONS[variant], "fixture_metadata_mismatch")
                    if show_tools:
                        self.check_tools(row["tools"])
                    own[variant] = row
        if mode == "active":
            # Never ask show_tools=true while another integration is active.
            need(ids <= set(PROVIDERS.values()), "nonfixture_active_provider_stop_before_tool_listing")
        return own

    @staticmethod
    def check_tools(value):
        need(isinstance(value, dict) and set(value) == {"tools"}, "fixture_tools_envelope")
        tools = value["tools"]
        need(isinstance(tools, list) and len(tools) == 2, "fixture_tool_count")
        need({tool.get("name") for tool in tools} == {"fixture_status", "fixture_echo"}, "fixture_tool_names")
        for tool in tools:
            schema = tool.get("inputSchema", {})
            need(schema.get("type") == "object" and schema.get("additionalProperties") is False
                 and isinstance(schema.get("properties"), dict), "fixture_tool_schema")
            expected = {"type": "object", "properties": {}, "additionalProperties": False}
            if tool["name"] == "fixture_echo":
                expected["properties"] = {"text": {"type": "string", "maxLength": 128}}
                expected["required"] = ["text"]
            need(schema == expected, "fixture_tool_schema_mismatch")
            need(tool.get("annotations", {}).get("readOnlyHint") is True
                 and tool.get("annotations", {}).get("destructiveHint") is False, "fixture_tool_not_readonly")

    def baseline(self):
        if not self.state.get("legacy_checked"):
            legacy = self.client.tool("mcp_get", {})
            need(set(legacy) == {"sources"} and [s.get("name") for s in legacy["sources"]] == ["files", "ui", "requests", "apps"]
                 and all("tools" not in s for s in legacy["sources"]), "legacy_discovery_changed")
            expanded = self.client.tool("mcp_get", {"show_tools": True})
            need(set(expanded) == {"sources"} and [s.get("name") for s in expanded["sources"]] == ["files", "ui", "requests", "apps"]
                 and all(isinstance(t.get("inputSchema"), dict) for s in expanded["sources"] for t in s["tools"]), "legacy_schema_missing")
            named = self.client.tool("mcp_get", {"name": "apps/call"})
            need(named.get("source") == "apps" and named.get("tool", {}).get("name") == "call"
                 and set(named["tool"]["inputSchema"]["required"]) == {"provider", "route_ref", "tool"}, "apps_call_schema_missing")
            listed = self.client.call("tools/list", {})
            candidates = [t for t in listed.get("tools", []) if t.get("name") == "mcp_get"]
            need(len(candidates) == 1, "live_mcp_get_schema_missing")
            schema = candidates[0].get("inputSchema", {})
            props = schema.get("properties", {})
            need(props.get("mode", {}).get("type") == "string" and props["mode"].get("enum") == ["active", "inactive"]
                 and props.get("show_tools", {}).get("type") == "boolean" and isinstance(schema.get("oneOf"), list), "live_plugin_schema_missing")
            self.state["legacy_checked"] = True
            self.store.save()
        rows = self.plugins("baseline-inactive", "inactive")
        need(set(rows) == set(PROVIDERS), "fixture_not_fully_inactive_at_baseline")
        need(not self.plugins("baseline-active", "active"), "fixture_active_before_approval")

    def request_enable(self):
        self.submit_or_read("enable", "mcp", {"source": "apps", "tool": "request_enable",
            "arguments": {"provider": PROVIDERS[self.args.variant]}}, submit_only=True)

    def resume_enable(self):
        need("enable" in self.state["ops"], "enable_submission_required")
        result = self.apps("enable", "request_enable", {"provider": PROVIDERS[self.args.variant]})
        need(result.get("status") == "ok" and result.get("value") == {"provider": PROVIDERS[self.args.variant], "enabled": True},
             "enable_not_approved")

    def resume_denial(self):
        need(self.args.scenario in ("control-decline", "provider-decline") and "enable" in self.state["ops"],
             "negative_enable_submission_required")
        receipt = self.submit_or_read("enable", "mcp", {"source": "apps", "tool": "request_enable",
            "arguments": {"provider": PROVIDERS[self.args.variant]}},
            expect_control_decline=self.args.scenario == "control-decline")
        need(len(json.dumps(receipt, ensure_ascii=False, separators=(",", ":")).encode()) <= 16384,
             "denial_receipt_oversize")
        if self.args.scenario == "control-decline":
            need(set(receipt) == {"id", "outcome"} and receipt["outcome"] == "denied", "control_denial_receipt_shape")
        else:
            need(set(receipt) == {"id", "outcome", "mcp_result"} and receipt["outcome"] == "completed"
                 and receipt["mcp_result"] == {"op": "request_enable", "status": "error", "error": "provider_denied"},
                 "provider_decline_not_definitive_no_replay")
        # Cancelled, expired, unavailable, forbidden, failed and unknown are never evidence of a manual decline.

    def denied_inactive(self):
        need(self.args.scenario != "positive" and "route" not in self.state, "negative_route_or_scenario_invalid")
        for operation in self.state["ops"].values():
            need(operation["tool"] == "mcp_get" or
                 (operation["tool"] == "mcp" and operation["arguments"].get("source") == "apps"
                  and operation["arguments"].get("tool") == "request_enable"), "negative_flow_submitted_tool_call")
        need(set(self.plugins("denied-inactive", "inactive")) == set(PROVIDERS), "denied_fixture_not_inactive")
        need(not self.plugins("denied-active", "active"), "denied_fixture_has_active_route")

    def active(self):
        plain = self.plugins("active-without-tools", "active")
        need(set(plain) == {self.args.variant}, "selected_fixture_not_exclusively_active")
        detailed = self.plugins("active-with-tools", "active", True)
        need(set(detailed) == {self.args.variant} and detailed[self.args.variant]["route_ref"] == plain[self.args.variant]["route_ref"],
             "route_changed_during_active_discovery")
        self.state["route"] = detailed[self.args.variant]["route_ref"]
        self.store.save()

    def call_tool(self, name, arguments, tag):
        result = self.apps(tag, "call", {"provider": PROVIDERS[self.args.variant], "route_ref": self.state["route"],
                                        "tool": name, "arguments": arguments})
        need(result.get("status") == "ok", "fixture_call_failed")
        value = result.get("value", {})
        need(value.get("resultType") == "complete" and value.get("isError") is False, "fixture_tool_result_failed")
        content, data = value.get("content"), value.get("structuredContent")
        need(isinstance(data, dict) and isinstance(content, list) and len(content) == 1 and content[0].get("type") == "text"
             and json.loads(content[0]["text"]) == data, "fixture_tool_content_mismatch")
        need(data.get("variant") == self.args.variant and type(data.get("tool_calls")) is int
             and data["tool_calls"] > 0, "fixture_tool_identity_mismatch")
        if name == "fixture_status":
            need(data.get("fixture") == "control-qa" and type(data.get("generation")) is int
                 and data["generation"] >= 0, "fixture_status_invalid")
            self.state["status_calls"] = data["tool_calls"]
        else:
            need(data.get("text") == ECHO and data["tool_calls"] == self.state["status_calls"] + 1, "fixture_echo_or_counter_mismatch")
        self.store.save()

    def revoked(self):
        inactive = self.plugins("revoked-inactive", "inactive")
        need(set(inactive) == set(PROVIDERS), "revocation_not_observed_in_inactive")
        need(not self.plugins("revoked-active", "active"), "revoked_fixture_still_active")
        result = self.apps("stale-call", "call", {"provider": PROVIDERS[self.args.variant], "route_ref": self.state["route"],
                                                 "tool": "fixture_status", "arguments": {}})
        need(result.get("status") == "error" and result.get("error") in
             ("provider_denied", "provider_disabled", "provider_changed"), "stale_route_not_definitively_rejected")
        # provider_outcome_unknown / unavailable / forbidden never count as successful revocation evidence.

    def run(self):
        phase = self.args.phase
        index = self.phases.index(phase)
        need(set(self.phases[:index]) <= set(self.state["completed"]), "previous_phase_required")
        if phase in self.state["completed"]:
            return "already_complete"
        if phase == "call-status":
            self.call_tool("fixture_status", {}, "status-call")
        elif phase == "call-echo":
            self.call_tool("fixture_echo", {"text": ECHO}, "echo-call")
        elif phase == "finish":
            self.guard_endpoint()
            self.client.close()
            self.state["session"] = None
        else:
            getattr(self, phase.replace("-", "_"))()
        need(self.identities() == self.state["binding"]["identities"], "installed_identity_changed")
        self.state["completed"].append(phase)
        self.store.save()
        return "complete"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", choices=PHASE_CHOICES)
    parser.add_argument("--state", required=True, type=Path, help="JSON file in an existing root-owned 0700 directory")
    parser.add_argument("--expected-qa-sha256", required=True, type=hex_arg, help="Root's final signed main QA APK SHA-256")
    parser.add_argument("--expected-script-sha256", required=True, type=hex_arg)
    parser.add_argument("--variant", choices=tuple(PROVIDERS), default="plain")
    parser.add_argument("--scenario", choices=SCENARIOS, default="positive",
                        help="Negative scenarios require a separate fresh journal and root's manual decline")
    parser.add_argument("--qa-scripts-dir", type=Path, default=Path(__file__).resolve().parents[2])
    args = parser.parse_args()
    store = None
    failure_type = FlowFailure
    try:
        need(os.getuid() == 0 and Path("/system/bin/cmd").is_file(), "android_root_required")
        os.umask(0o077)
        read_code(Path(__file__), args.expected_script_sha256)
        need(args.qa_scripts_dir.is_absolute() and args.qa_scripts_dir.resolve() == args.qa_scripts_dir, "dependency_directory_not_canonical")
        info = args.qa_scripts_dir.lstat()
        need(stat.S_ISDIR(info.st_mode) and info.st_uid == 0 and info.st_mode & 0o022 == 0, "unsafe_dependency_directory")
        sources = {name: read_code(args.qa_scripts_dir / name, digest) for name, digest in DEPENDENCIES.items()}
        # Execute exactly the verified bytes, avoiding a second file read/import race or .pyc writes.
        for filename, source in sources.items():
            name = filename[:-3]
            module = types.ModuleType(name)
            module.__file__ = str(args.qa_scripts_dir / filename)
            sys.modules[name] = module
            exec(compile(source, module.__file__, "exec"), module.__dict__)
        api, mcp = sys.modules["qa_recovery"], sys.modules["qa_recovery_mcp"]
        failure_type = (FlowFailure, api.Failure)
        store = PrivateState(args.state)
        flow = Flow(args, store, api, mcp)
        try:
            status = flow.run()
        except Pending:
            status = "pending_repeat_same_phase"
        result = {"passed": status != "pending_repeat_same_phase", "status": status, "phase": args.phase,
                  "variant": args.variant, "scenario": args.scenario, "qa_uid": flow.uid, "fixture_uid": flow.state["binding"]["identities"]["fixture"]["uid"],
                  "submission_replay_allowed": False, "phone_ui_automated": False,
                  "flow_complete": set(flow.phases[:-1] if args.scenario == "positive" else flow.phases)
                                   <= set(flow.state["completed"])}
        if args.phase == "request-enable" and status in ("complete", "already_complete"):
            result["next_action"] = {
                "positive": "Root manually approves visible Control prompt and provider consent, then runs resume-enable",
                "control-decline": "Root manually rejects the visible Control prompt, then runs resume-denial",
                "provider-decline": "Root manually approves Control and denies provider consent, then runs resume-denial",
            }[args.scenario]
        if args.phase == "call-echo" and status in ("complete", "already_complete"):
            result["next_action"] = "Root manually revokes the selected fixture service, then runs revoked"
        if args.scenario != "positive" and status in ("complete", "already_complete"):
            result["fixture_calls_submitted"] = sum(operation.get("tool") == "mcp"
                and operation.get("arguments", {}).get("tool") == "call" for operation in flow.state["ops"].values())
            need(result["fixture_calls_submitted"] == 0, "negative_flow_submitted_tool_call")
            if args.phase == "denied-inactive":
                result["next_action"] = "Run finish, then manually reset for positive testing with a fresh journal"
        if args.phase == "baseline" and status in ("complete", "already_complete"):
            result["description_utf8_bytes"] = {k: len(v.encode()) for k, v in DESCRIPTIONS.items()}
        print(json.dumps(result, sort_keys=True))
        return 0
    except failure_type as error:
        print(json.dumps({"passed": False, "phase": args.phase, "error": str(error), "submission_replay_allowed": False}))
    except Exception as error:
        print(json.dumps({"passed": False, "phase": args.phase, "error": type(error).__name__, "submission_replay_allowed": False}))
    finally:
        if store is not None:
            store.close()
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
