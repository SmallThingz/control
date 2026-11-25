"""Exercise real HTTP endpoints on ephemeral listeners owned by the Rust test."""
import json
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
from http.client import HTTPConnection
from secrets import token_hex
from threading import Barrier

mcp, device = sys.argv[1:3]
request_id = 0


def post(address, route, data, token, session=None, expected=200, discard_reply=False):
    conn = HTTPConnection(address, timeout=10)
    headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream", "Authorization": "Bearer " + token * 64}
    if session:
        headers["Mcp-Session-Id"] = session
        headers["MCP-Protocol-Version"] = "2025-11-25"
    conn.request("POST", route, json.dumps(data), headers)
    response = conn.getresponse()
    if discard_reply:
        assert response.status == expected
        conn.close()
        return
    body = response.read()
    assert response.status in (expected if isinstance(expected, tuple) else (expected,)), (route, response.status, body[:300])
    sid = response.getheader("Mcp-Session-Id")
    if response.getheader("Content-Type", "").startswith("text/event-stream"):
        records = [line[5:].strip() for line in body.splitlines() if line.startswith(b"data:") and line[5:].strip()]
        assert len(records) == 1, records
        body = records[0]
    conn.close()
    return (json.loads(body) if body and response.status == 200 else None), sid


def rpc(method, params, session=None, notification=False):
    global request_id
    request_id += 1
    data = {"jsonrpc": "2.0", "method": method, "params": params}
    if not notification:
        data["id"] = request_id
    return post(mcp, "/mcp", data, "a", session, 202 if notification else 200)


def connect():
    result, sid = rpc("initialize", {"protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": {"name": "host-test", "version": "1"}})
    assert result["result"]["serverInfo"]["name"] == "rc" and sid
    assert result["result"]["serverInfo"]["title"] == "rc"
    rpc("notifications/initialized", {}, sid, True)
    return sid


def module_call(source, tool, arguments=None, **options):
    return {"name": "mcp", "arguments": {
        "source": source, "tool": tool, "arguments": arguments or {}, **options,
    }}


def call(session, tool, args=None, error=False):
    args = dict(args or {})
    if tool == "ui":
        params = module_call("ui", args.pop("action"), args)
    elif tool == "mcp" and "op" in args:
        params = module_call("apps", args.pop("op"), args)
    elif tool in ("upload", "download", "cat_image"):
        options = {"file": args.pop("file")} if "file" in args else {}
        params = module_call("files", "image" if tool == "cat_image" else tool, args, **options)
    else:
        params = {"name": tool, "arguments": args}
    return raw_call(session, params, error)


def raw_call(session, params, error=False):
    result = rpc("tools/call", params, session)[0]["result"]
    is_error = bool(result.get("isError"))
    assert error is None or is_error == error, result
    text = result["content"][0]["text"]
    return text if is_error else json.loads(text)


def cancel(session, args, **kwargs):
    return call(session, "job", {"op": "cancel", **args}, **kwargs)


def mode_status(client):
    result = call(client, "mode")
    result.pop("request_scope", None)
    result.pop("request_time", None)
    return result


process_generations = {}


def phone(route, **fields):
    expected = fields.pop("expected", 200)
    if route == "result" and fields["id"] in process_generations:
        fields.setdefault("process_generation", process_generations[fields["id"]])
    result = post(device, "/phone/" + route, fields, "b", expected=expected)[0]
    if route == "poll" and result and (request := result["request"]) and "process_generation" in request:
        process_generations[request["id"]] = request["process_generation"]
    return result


def process_start(command, mode, job, generation=0, **options):
    return {"action": "process_start", "target": mode, "id": job, "process_generation": generation,
            "process": {**command, "yield_ms": 1000, "limit": 8192, **options}}


def output_frame(runner_id, uid, text="", **options):
    return {"runner_id": runner_id, "uid": uid, "type": "started", "text": text,
            "cursor": 0, "next_cursor": len(text.encode()), "lost_before": 0,
            "running": False, "output_closed": True, "exit_code": 0, "signal": None,
            "accepted_seq": None, "delivered_seq": None, "input_error": None, **options}


def snapshot_receipts(store):
    import os
    from pathlib import Path

    owner, other = connect(), connect()
    pairing = phone("session", targets=["termux"])["session"]
    snapshots = Path(store) / ".control-file-transfers"

    def snapshot(tool, content):
        submitted = call(owner, tool, {"mode": "termux", "path": "/synthetic/attachment.bin"})
        job = submitted["id"]
        request = phone("poll", session=pairing)["request"]
        assert request["id"] == job and request["file"]["kind"] == tool, request
        transfer_id = request["file"]["id"]
        path = snapshots / transfer_id
        path.write_bytes(content)
        phone("claim", session=pairing, id=job)
        phone(
            "result", session=pairing, id=job, outcome="completed",
            file_result={"uid": 10500, "op": tool, "status": "ok", "transfer_id": transfer_id,
                         "sha256": sha256(content).hexdigest(), "bytes": len(content),
                         "name": "attachment.bin"},
        )
        return submitted, path

    def job_result(client, args):
        return rpc("tools/call", {"name": "job", "arguments": args}, client)[0]["result"]

    def check_error(client, submitted, tool, code, message):
        args = {"id": submitted["id"], "receipt_proof": submitted["receipt_proof"]}
        result = job_result(client, args)
        assert result["isError"] is True and len(result["content"]) == 1, result
        assert json.loads(result["content"][0]["text"]) == {
            "id": submitted["id"], "outcome": "completed",
            "file_result": {"uid": 10500, "op": tool, "status": "error",
                            "error": code, "message": message},
        }, result

    from base64 import b64decode, b64encode

    png = b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/xx0AAAAASUVORK5CYII=")
    image, _ = snapshot("cat_image", png)
    result = job_result(owner, {"id": image["id"]})
    assert result["isError"] is False and result["content"][1]["type"] == "image", result
    assert result["content"][1]["mimeType"] == "image/png"
    assert result["content"][1]["data"] == b64encode(png).decode()

    image, path = snapshot("cat_image", b"unsupported bytes")
    assert call(other, "job", {"id": image["id"]}, error=True) == "Unknown request"
    check_error(other, image, "cat_image", "wrong_file_type",
                "Unsupported image. Use PNG, JPEG, GIF, BMP or WebP.")
    expired = time.time() - 301
    os.utime(path, (expired, expired))
    check_error(other, image, "cat_image", "expired", "File snapshot expired.")

    download, path = snapshot("download", b"planned download")
    result = job_result(owner, {"id": download["id"]})
    assert result["isError"] is False and result["content"][1]["type"] == "resource_link", result
    resource = {"uri": result["content"][1]["uri"]}
    result = rpc("resources/read", resource, owner)[0]
    assert result["result"]["contents"][0]["uri"] == resource["uri"], result
    path.unlink()
    check_error(owner, download, "download", "expired", "File snapshot expired.")
    result = rpc("resources/read", resource, owner)[0]
    assert result["error"]["code"] == -32002, result


if len(sys.argv) == 4:
    snapshot_receipts(sys.argv[3])
    sys.exit(0)


post(device, "/phone/session", {}, "a", expected=401)
post(mcp, "/mcp", {}, "b", expected=401)
one, two = connect(), connect()
def catalog_by_name(entries):
    named = {item["name"]: item for item in entries}
    assert len(named) == len(entries), "catalog contains duplicate tool names"
    return named


tools = catalog_by_name(rpc("tools/list", {}, one)[0]["result"]["tools"])
assert set(tools) == {
    "mode", "cd", "context", "exec", "interact", "read", "write", "patch", "mcp_get", "mcp", "job",
    "skills", "memory", "messaging",
}
assert tools["mcp"]["_meta"]["openai/fileParams"] == ["file"]
assert tools["mcp_get"]["annotations"]["readOnlyHint"] is True
assert not tools["mcp"].get("annotations", {}).get("readOnlyHint")
assert [item["name"] for item in call(one, "mcp_get")["sources"]] == ["files", "ui", "requests", "apps"]
request_tools = catalog_by_name(call(one, "mcp_get", {"name": "requests", "show_tools": True})["tools"])
assert set(request_tools) == {"show", "status", "cancel"}
continuations = {"request_key", "receipt_continuation", "cancel_continuation"}
request_show = request_tools["show"]["inputSchema"]
assert set(request_show["required"]) == {"title", "message", "kind"}
assert set(request_show["properties"]) == continuations | {"title", "message", "kind", "delivery", "timeout_seconds"}
assert request_show["properties"]["kind"]["enum"] == ["message", "approval"]
assert request_show["properties"]["delivery"]["enum"] == ["notification", "overlay"]
for name in ("status", "cancel"):
    schema = request_tools[name]["inputSchema"]
    assert schema["required"] == ["request_id"]
    assert set(schema["properties"]) == continuations | {"request_id"}
    assert schema["properties"]["request_id"]["pattern"] == "^[0-9a-f]{32}$"
assert call(one, "mcp_get", {"name": "requests/approve"}, error=True) == "Unknown MCP tool"
file_tools = call(one, "mcp_get", {"name": "files", "show_tools": True})["tools"]
assert [item["name"] for item in file_tools] == ["upload", "download", "image"]
for item in file_tools:
    schema = item["inputSchema"]
    assert "file" not in schema["properties"]
    assert "detail" not in schema["properties"]
    assert schema["oneOf"] == [{"required": ["ctx"]}, {"required": ["mode"]}]
ui_tools = catalog_by_name(call(one, "mcp_get", {"name": "ui", "show_tools": True})["tools"])
assert set(ui_tools) == {
    "show_controls", "open_termux",
    "browser_open", "browser_back", "browser_forward", "browser_reload", "browser_scroll", "browser_links",
    "browser_follow", "browser_snapshot", "browser_click", "browser_fill", "browser_enter",
    "cdp_status", "cdp_open", "cdp_back", "cdp_forward", "cdp_reload", "cdp_tabs", "cdp_select",
    "cdp_snapshot", "cdp_click", "cdp_fill", "cdp_enter", "cdp_scroll",
    "windows", "snapshot", "click", "scroll_forward", "scroll_backward", "set_text", "press_enter", "back", "home", "recents",
}
snapshot_tools = {"browser_links", "browser_snapshot", "cdp_snapshot", "windows", "snapshot"}
reference_tools = {
    "browser_follow", "browser_click", "browser_fill", "browser_enter", "cdp_click", "cdp_fill", "cdp_enter",
    "click", "scroll_forward", "scroll_backward", "set_text", "press_enter", "back", "home", "recents",
}
for name, item in ui_tools.items():
    schema = item["inputSchema"]
    properties = schema["properties"]
    required, optional = set(), set()
    if name in {"browser_open", "cdp_open"}:
        required.add("url")
        assert properties["url"]["maxLength"] == 2048
    elif name in {"browser_scroll", "cdp_scroll"}:
        required.add("direction")
        assert properties["direction"]["enum"] == ["up", "down"]
    elif name == "cdp_select":
        required.add("target_id")
        assert properties["target_id"]["pattern"] == "^[A-Za-z0-9_-]{1,128}$"
    elif name in snapshot_tools:
        optional.add("ref_continuation")
        assert properties["ref_continuation"]["type"] == "boolean"
        if name == "snapshot":
            optional.update(("window_ref", "snapshot_id", "ref_proof"))
            assert properties["window_ref"]["format"] == "uuid"
    elif name in reference_tools:
        required.add("ref")
        optional.update(("snapshot_id", "ref_proof"))
        if name in {"browser_fill", "cdp_fill", "set_text"}:
            required.add("text")
            assert properties["text"]["maxLength"] == 4096
    assert set(schema["required"]) == required
    assert set(properties) == continuations | required | optional
    dependencies = schema.get("dependentRequired")
    if name == "snapshot":
        assert dependencies == {"snapshot_id": ["ref_proof", "window_ref"], "ref_proof": ["snapshot_id", "window_ref"]}
    elif name in reference_tools:
        assert dependencies == {"snapshot_id": ["ref_proof"], "ref_proof": ["snapshot_id"]}
    else:
        assert dependencies is None
for name in ("browser_fill", "cdp_fill", "cdp_select", "cdp_snapshot", "windows", "snapshot"):
    detail = call(one, "mcp_get", {"name": f"ui/{name}"})["tool"]["inputSchema"]
    assert detail == ui_tools[name]["inputSchema"]
assert call(one, "mcp_get", {"name": "files/cat_image"}, error=True) == "Unknown MCP tool"
assert set(catalog_by_name(call(one, "mcp_get", {"name": "apps"})["tools"])) == {
    "discover", "request_enable", "respond_enable", "providers", "tools", "call",
}
for name in ("ui", "upload", "download", "cat_image", "image"):
    assert raw_call(one, {"name": name, "arguments": {}}, True) == "Unknown tool"
assert raw_call(one, module_call("ui", "show_controls", {"action": "home"}), True) == "Invalid MCP tool arguments"
assert raw_call(one, module_call("ui", "browser_open"), True) == "Missing required MCP tool argument"
assert raw_call(one, module_call("files", "image", {"path": "/tmp/image", "detail": "low"}), True) == (
    "Invalid MCP tool arguments"
)
assert raw_call(one, module_call("files", "image", {"path": "/tmp/image"}, file={}), True) == (
    "Only files/upload accepts a native file attachment"
)
assert raw_call(one, module_call("files", "upload", {"path": "/tmp/file"}), True) == (
    "A native file attachment is required"
)
assert raw_call(one, module_call("files", "upload", {"path": "/tmp/file", "file": {}}), True) == (
    "Invalid MCP tool arguments"
)
assert set(tools["skills"]["inputSchema"]["properties"]) == {"name", "resource", "offset", "limit"}
assert set(tools["memory"]["inputSchema"]["properties"]) == {"key", "value"}
assert tools["messaging"]["inputSchema"]["properties"]["action"]["enum"] == [
    "create", "list", "subscribe", "unsubscribe", "send", "read", "inbox", "ack", "configure",
    "gc", "claim", "release", "renew",
]

# The CLI exposes the immutable skill and handles request metadata without an Android app store.
skills_result = rpc("tools/call", {"name": "skills", "arguments": {}}, one)[0]["result"]
assert skills_result["isError"] is False
assert skills_result["structuredContent"]["content"] == skills_result["content"][0]["text"]
assert [entry["name"] for entry in skills_result["structuredContent"]["skills"]] == ["create-skills"]
guide = rpc("tools/call", {"name": "skills", "arguments": {"name": "create-skills"}}, one)[0]["result"]
assert guide["isError"] is False and "create-skills" in guide["content"][0]["text"]
assert "structuredContent" not in guide
assert call(one, "memory", error=True) == "App memory requires a connected phone."
assert call(one, "messaging", {"sender": "reported"}, error=True) == (
    "Messaging requires a stable conversation identity from request metadata."
)
messaging_result = rpc("tools/call", {
    "name": "messaging", "arguments": {},
    "_meta": {"openai/session": "synthetic-conversation"},
}, one)[0]["result"]
assert messaging_result["isError"] is True
assert messaging_result["content"][0]["text"] == "Messaging requires a connected phone."
assert "synthetic-conversation" not in json.dumps(messaging_result)
assert tools["mode"]["inputSchema"] == {
    "type": "object", "properties": {}, "required": [], "additionalProperties": False,
}
assert tools["mode"]["annotations"]["readOnlyHint"] is True
assert tools["mode"]["annotations"]["idempotentHint"] is True
assert set(tools["cd"]["inputSchema"]["required"]) == {"path"}
exec_schema = tools["exec"]["inputSchema"]
assert set(exec_schema["required"]) == {"executable", "argv"}
assert exec_schema["properties"]["agent"]["minLength"] == 1
assert exec_schema["properties"]["agent"]["maxLength"] == 64
assert all("agent" not in tool["inputSchema"]["properties"]
           for name, tool in tools.items() if name != "exec")
for name, required, optional in (
    ("read", {"path"}, {"offset", "limit"}),
    ("write", {"path", "text", "expected_sha256"}, set()),
    ("patch", {"path", "old_text", "new_text", "expected_sha256"}, set()),
):
    schema = tools[name]["inputSchema"]
    assert set(schema["required"]) == required
    assert set(schema["properties"]) == required | optional | {
        "mode", "ctx", "request_key", "receipt_continuation", "cancel_continuation",
    }
    assert schema["additionalProperties"] is False
assert tools["read"]["annotations"]["readOnlyHint"] is True
for name in ("write", "patch"):
    assert not tools[name].get("annotations", {}).get("readOnlyHint")
mcp_schema = tools["mcp"]["inputSchema"]
assert mcp_schema["required"] == ["source", "tool"]
assert mcp_schema["additionalProperties"] is False
assert set(mcp_schema["properties"]) == {"source", "tool", "arguments", "file"}
assert set(tools["job"]["inputSchema"]["properties"]) == {"id", "op", "receipt_proof", "cancel_proof"}
for name in ("cd", "context", "exec", "interact", "read", "write", "patch"):
    assert tools[name]["inputSchema"]["properties"]["request_key"]["type"] == "string"
    for option in ("receipt_continuation", "cancel_continuation"):
        assert tools[name]["inputSchema"]["properties"][option]["type"] == "boolean"
for old_name in ("status", "select", "invoke", "android_cua", "cancel", "request_status", "fs", "list", "ls"):
    assert call(one, old_name, error=True) == "Unknown tool"
assert call(one, "mode") == {"connected": False, "allowed_modes": [], "user_requests_supported": False}
call(one, "ui", {"action": "open_termux"}, error=True)
call(one, "mcp", {"op": "providers"}, error=True)
termux_pairing = phone("session", targets=["termux"])
assert termux_pairing["command_admission"] is True
assert termux_pairing["cdp_backend_supported"] is True and termux_pairing["user_requests_supported"] is True
termux_only = termux_pairing["session"]
assert "command_admission" not in call(one, "mode")
post(device, "/phone/poll", {"session": termux_only, "command_admission": "screen_locked"}, "a", expected=401)
phone("poll", session=termux_only, command_admission="unknown", expected=400)
assert "command_admission" not in call(one, "mode")
assert phone("poll", session=termux_only, command_admission="ready_background")["request"] is None
assert call(one, "mode")["command_admission"] == "ready_background"
assert call(one, "mode")["connected"] is True
for name in ("download", "cat_image"):
    call(one, name, {"mode": "android", "path": "/synthetic/file.bin"}, error=True)
upload = {"mode": "termux", "path": "/synthetic/binary.bin",
          "file": {"file_id": "synthetic", "download_url": "https://oaiusercontent.com.invalid/signed"}}
call(one, "upload", upload, error=True)
upload["file"]["download_url"] = "https://files.oaiusercontent.com/synthetic"
receipt = call(one, "upload", upload)["id"]
queued = phone("poll", session=termux_only)["request"]
assert queued["id"] == receipt and queued["target"] == "termux"
assert queued["file"]["kind"] == "upload" and queued["file"]["expected_sha256"] == "missing"
assert queued["file"]["attachment"] == upload["file"]
cancelled = call(one, "job", {"id": receipt, "op": "cancel"})
assert cancelled["outcome"] == "cancelled" and "file_result" not in cancelled
assert call(one, "mcp", {"op": "providers"}, error=True) == "Target is not enabled for this phone session"
assert phone("poll", session=termux_only)["request"] is None
assert "command_admission" not in call(one, "mode")
# Installed browser and user request admission are each independent of Android execution.
call(one, "ui", {"action": "cdp_snapshot"}, error=True)
show = module_call("requests", "show", {"title": "Fixture", "message": "Synthetic request", "kind": "message"})
raw_call(one, show, True)
installed = {"package_name": "org.example.browser", "revision": "1" * 32}
assert phone("poll", session=termux_only, cdp_backend=installed, user_requests_supported=True)["request"] is None
assert call(one, "mode")["user_requests_supported"] is True
for action in ("browser_snapshot", "snapshot", "windows"):
    call(one, "ui", {"action": action}, error=True)
call(one, "exec", {"mode": "android", "executable": "/system/bin/true", "argv": [], "cwd": "/"}, error=True)

inspected = call(one, "ui", {"action": "cdp_snapshot", "ref_continuation": True})
assert phone("poll", session=termux_only, cdp_backend=installed, user_requests_supported=True)["request"] == {
    "id": inspected["id"], "target": "android", "action": "cdp_snapshot",
}
phone("claim", session=termux_only, id=inspected["id"])
external_ref = "01234567-89ab-4def-8123-456789abcdef"
external_controls = {
    "origin": "https://example.org", "visible_text": "Synthetic search", "truncated": False,
    "items": [{"ref": external_ref, "label": "Search", "actions": ["cdp_fill"]}],
}
phone("result", session=termux_only, id=inspected["id"], outcome="completed", cdp_controls=external_controls)
assert call(one, "job", {"id": inspected["id"]})["cdp_controls"] == external_controls
fill_args = {"action": "cdp_fill", "ref": external_ref, "text": "fixture"}
call(one, "ui", {**fill_args, "action": "cdp_click"}, error=True)
submitted_fill = call(one, "ui", {
    **fill_args, "snapshot_id": inspected["id"], "ref_proof": inspected["ref_proof"],
})
assert phone("poll", session=termux_only, cdp_backend=installed, user_requests_supported=True)["request"] == {
    **fill_args, "id": submitted_fill["id"], "target": "android",
}
phone("claim", session=termux_only, id=submitted_fill["id"])
phone("result", session=termux_only, id=submitted_fill["id"], outcome="completed")
assert call(one, "job", {"id": submitted_fill["id"]})["outcome"] == "completed"

request_id_from_tool = raw_call(one, show)["id"]
wire = phone("poll", session=termux_only, cdp_backend=installed, user_requests_supported=True)["request"]
assert wire["id"] == request_id_from_tool and wire["target"] == "android" and wire["action"] == "user_request"
phone("claim", session=termux_only, id=request_id_from_tool)
denied_notification = {"op": "show", "status": "error", "error": "notification_denied"}
phone("result", session=termux_only, id=request_id_from_tool, outcome="completed", mcp_result=denied_notification)
assert call(one, "job", {"id": request_id_from_tool})["mcp_result"] == denied_notification
assert phone("poll", session=termux_only,
             cdp_backend={"package_name": "", "revision": "2" * 32})["request"] is None
assert call(one, "mode")["user_requests_supported"] is False
call(one, "ui", {"action": "cdp_snapshot"}, error=True)
raw_call(one, show, True)
phone("admit_app_control", session=termux_only, expected=409)
post(device, "/phone/admit_app_control",
     {"session": termux_only, "app_control_epoch": 1}, "a", expected=401)
assert phone("admit_app_control", session=termux_only, app_control_epoch=1) == {
    "app_control": False, "app_control_epoch": 1,
}
call(one, "ui", {"action": "snapshot"}, error=True)
assert phone("resume_app_control", session=termux_only, app_control_epoch=1) == {
    "app_control": True, "app_control_epoch": 2,
}
before_explicit_revoke = call(one, "mode")
assert before_explicit_revoke["allowed_modes"] == ["termux"]
assert before_explicit_revoke["app_control"] is True
call(one, "cd", {"mode": "android", "path": "/"}, error=True)
old_accessibility_request = call(one, "ui", {"action": "snapshot"})
assert phone("poll", session=termux_only)["request"]["id"] == old_accessibility_request["id"]
assert phone("revoke_app_control", session=termux_only) == {
    "app_control": False, "app_control_epoch": 2,
}
assert "app_control" not in call(one, "mode")
phone("admit_app_control", session=termux_only, app_control_epoch=1, expected=409)
assert phone("admit_app_control", session=termux_only, app_control_epoch=3) == {
    "app_control": False, "app_control_epoch": 3,
}
phone("resume_app_control", session=termux_only, app_control_epoch=2, expected=409)
phone("resume_app_control", session=termux_only, app_control_epoch=3)
phone("claim", session=termux_only, id=old_accessibility_request["id"], expected=409)
after_explicit_regrant = call(one, "mode")
for field in ("allowed_modes", "process_modes", "request_scope"):
    assert after_explicit_regrant.get(field) == before_explicit_revoke.get(field)
fresh_accessibility_request = call(one, "ui", {"action": "snapshot"})
cancel(one, {"id": fresh_accessibility_request["id"]})
phone("disconnect", session=termux_only)

late_pairing = phone("session", targets=["android", "termux"])["session"]
post(device, "/phone/admit_app_control", {"session": late_pairing}, "a", expected=401)
phone("resume_app_control", session=late_pairing, app_control_epoch=1, expected=409)
dormant = {"app_control": False, "app_control_epoch": 1}
assert phone("admit_app_control", session=late_pairing) == dormant
assert phone("admit_app_control", session=late_pairing) == dormant
call(one, "ui", {"action": "snapshot"}, error=True)
browser = call(one, "ui", {"action": "browser_reload"})
cancel(one, {"id": browser["id"]})
assert phone("resume_app_control", session=late_pairing, app_control_epoch=1) == {
    "app_control": True, "app_control_epoch": 2,
}
late_snapshot = call(one, "ui", {"action": "snapshot"})
phone("revoke_app_control", session=late_pairing)
assert call(one, "job", {"id": late_snapshot["id"]})["outcome"] == "cancelled"
phone("admit_app_control", session=late_pairing, expected=409)
phone("poll", session=late_pairing, process_observations=[], expected=400)
phone("poll", session=late_pairing, process_generation=0,
      process_observations=[{"id": "0" * 32, "state": "forged"}], expected=400)
assert phone("poll", session=late_pairing, process_generation=0,
             process_observations=[{"id": "0" * 32, "state": "retired"}])["request"] is None
phone("disconnect", session=late_pairing)

# Approval remains a separate, owner-bound offer until the phone claims it.
approval_session = phone("session", targets=["android"], app_control=True)["session"]
approval_provider = "example.provider/example.provider.Service"
enable = {"op": "request_enable", "provider": approval_provider}
approval = call(one, "mcp", enable)
approval_id = approval["id"]
same = call(one, "mcp", {**enable, "receipt_continuation": True})
assert same["id"] == approval_id
call(two, "mcp", enable, error=True)
respond = {"op": "respond_enable", "id": approval_id, "decision": "accept"}
call(one, "mcp", respond, error=True)
discover = call(one, "mcp", {"op": "discover"})
first_offer = phone("poll", session=approval_session)
assert first_offer["integration_offer"]["request"]["provider_request"] == enable
assert first_offer["integration_offer"]["agent_accept"] is None
assert first_offer["request"]["id"] == discover["id"]
phone("claim", session=approval_session, id=discover["id"])
catalog = {"op": "discover", "status": "ok",
           "value": {"providers": [{"id": approval_provider, "label": "Example", "enabled": False}]}}
phone("result", session=approval_session, id=discover["id"], outcome="completed", mcp_result=catalog)
assert call(one, "job", {"id": discover["id"]})["mcp_result"] == catalog
call(one, "mcp", respond, error=True)
post(device, "/phone/poll", {"session": approval_session, "visible_approval": approval_id}, "a", expected=401)
phone("poll", session=approval_session, visible_approval=approval_id)
assert call(one, "job", {"id": approval_id})["prompt_visible"] is True
call(two, "mcp", respond, error=True)
assert call(one, "mcp", respond)["outcome"] == "awaiting_approval"
assert call(one, "mcp", respond)["outcome"] == "awaiting_approval"
call(one, "mcp", {**respond, "decision": "reject"}, error=True)
assert phone("poll", session=approval_session)["integration_offer"]["agent_accept"] is True
cancel(one, {"id": approval_id})
assert phone("poll", session=approval_session).get("integration_offer") is None
phone("claim", session=approval_session, id=approval_id, expected=409)
canceled = call(two, "job", {"id": approval_id, "receipt_proof": same["receipt_proof"]})
assert canceled["outcome"] == "cancelled"

approval_id = call(one, "mcp", enable)["id"]
phone("poll", session=approval_session)
phone("claim", session=approval_session, id=approval_id)
enable_result = {"op": "request_enable", "status": "ok",
                 "value": {"provider": approval_provider, "enabled": True}}
phone("result", session=approval_session, id=approval_id, outcome="completed", mcp_result={
    **enable_result, "value": {"provider": "other.provider/Other", "enabled": True},
}, expected=400)
phone("result", session=approval_session, id=approval_id, outcome="completed", mcp_result=enable_result)
assert call(one, "job", {"id": approval_id})["mcp_result"] == enable_result
phone("disconnect", session=approval_session)

# Exercise advertised plugin discovery through the public MCP and phone endpoints.
# The phone below is a synthetic host fixture, not an Android authorization test.
discovery_schema = tools["mcp_get"]["inputSchema"]["properties"]
assert discovery_schema["mode"]["enum"] == ["active", "inactive"]
discovery_defaults = {name: schema["default"] for name, schema in discovery_schema.items()
                      if "default" in schema}
assert call(one, "mcp_get", discovery_defaults) == call(one, "mcp_get")
discovery_session = phone("session", targets=["android"])["session"]
for arguments, expected_error in [
    ({"mode": "active", "name": "apps"}, "MCP discovery name and mode cannot be combined"),
    ({"mode": "inactive", "show_tools": True}, "Inactive plugins cannot include tools"),
    ({"mode": None}, "Invalid plugin mode"),
]:
    assert call(one, "mcp_get", arguments, error=True) == expected_error
    assert phone("poll", session=discovery_session) == {"request": None}

plugin_metadata = {"id": "example.notes/example.notes.Service", "label": "Notes",
                   "description": "Read notes you choose to share — café."}
for arguments in [
    {"mode": "active"},
    {"mode": "active", "show_tools": True},
    {"mode": "inactive", "receipt_continuation": False},
]:
    mode = arguments["mode"]
    show_tools = arguments.get("show_tools", False)
    submitted = call(one, "mcp_get", arguments)
    discovery_id = submitted["id"]
    assert submitted["outcome"] == "queued"
    assert ("receipt_proof" in submitted) == arguments.get("receipt_continuation", True)
    assert phone("poll", session=discovery_session) == {"request": {
        "id": discovery_id, "target": "android", "action": "mcp_provider",
        "provider_request": {"op": "plugins", "mode": mode, "show_tools": show_tools},
    }}
    assert call(two, "job", {"id": discovery_id}, error=True) == "Unknown request"
    phone("claim", session=discovery_session, id=discovery_id)
    row = dict(plugin_metadata)
    if mode == "active":
        row["route_ref"] = token_hex(16)
    if show_tools:
        row["tools"] = {"tools": [{"name": "get_notes", "description": "Read approved notes.",
                                   "inputSchema": {"type": "object"}}], "nextCursor": "next-notes"}
    result = {"op": "plugins", "status": "ok", "value": {"mode": mode, "providers": [row]}}
    # Rejected reports must leave the claimed request available for a valid result.
    wrong_mode = {**result, "value": {"mode": "inactive" if mode == "active" else "active",
                                      "providers": []}}
    phone("result", session=discovery_session, id=discovery_id, outcome="completed",
          mcp_result=wrong_mode, expected=400)
    malformed_row = dict(row)
    if mode == "inactive":
        malformed_row["route_ref"] = token_hex(16)
    elif show_tools:
        malformed_row.pop("tools")
    else:
        malformed_row.pop("description")
    phone("result", session=discovery_session, id=discovery_id, outcome="completed",
          mcp_result={**result, "value": {"mode": mode, "providers": [malformed_row]}}, expected=400)
    assert call(one, "job", {"id": discovery_id}) == {"id": discovery_id, "outcome": "claimed"}
    phone("result", session=discovery_session, id=discovery_id, outcome="completed", mcp_result=result)
    expected = {"id": discovery_id, "outcome": "completed", "mcp_result": result}
    assert call(one, "job", {"id": discovery_id}) == expected
    if "receipt_proof" in submitted:
        assert call(two, "job", {"id": discovery_id, "receipt_proof": submitted["receipt_proof"]}) == expected
    else:
        assert call(two, "job", {"id": discovery_id}, error=True) == "Unknown request"
    assert phone("poll", session=discovery_session) == {"request": None}
phone("disconnect", session=discovery_session)

pairing = phone("session", targets=["termux", "android"], process_modes=["android"])
assert pairing["workspace_unknown"] is True
assert pairing["root_shell"] is True
session = pairing["session"]
phone("session", expected=409)
initial_status = {
    "connected": True, "allowed_modes": ["termux", "android"], "process_modes": ["android"],
    "user_requests_supported": False,
}
assert mode_status(one) == initial_status
assert call(one, "mode", {"mode": "android"}, error=True) == "Mode takes no arguments"
assert mode_status(two) == initial_status

# The authenticated phone fixture stands in for the on-device provider client.
provider = "example.provider/example.provider.Service"
route_ref = token_hex(16)
provider_route = {"provider": provider, "route_ref": route_ref}
call(one, "mcp", {"op": "call", "provider": provider, "tool": "get_status"}, error=True)
call(one, "mcp", {"op": "providers", "target": "android"}, error=True)
call(one, "ui", {"action": "mcp_provider"}, error=True)
assert phone("poll", session=session)["request"] is None

provider_job = call(one, "mcp", {"op": "providers"})
provider_job_id = provider_job["id"]
assert phone("poll", session=session)["request"] == {
    "id": provider_job_id, "target": "android", "action": "mcp_provider",
    "provider_request": {"op": "providers"},
}
phone("claim", session=session, id=provider_job_id)
catalog = {"op": "providers", "status": "ok", "value": {
    "providers": [{"id": provider, "label": "Example Provider", "route_ref": route_ref}],
}}
phone("result", session=session, id=provider_job_id, outcome="completed", mcp_result=catalog)
call(two, "job", {"id": provider_job_id}, error=True)
assert call(two, "job", {"id": provider_job_id, "receipt_proof": provider_job["receipt_proof"]})["mcp_result"] == catalog

page_request = {"op": "tools", **provider_route, "cursor": "next-page"}
tools_job = call(one, "mcp", {**page_request, "cancel_continuation": True})
tools_job_id = tools_job["id"]
assert phone("poll", session=session)["request"]["provider_request"] == page_request
cancel(two, {"id": tools_job_id}, error=True)
assert cancel(two, {"id": tools_job_id, "cancel_proof": tools_job["cancel_proof"]}) == {
    "id": tools_job_id, "outcome": "cancelled",
}
phone("claim", session=session, id=tools_job_id, expected=409)

invoke = {"op": "call", **provider_route, "tool": "get_status", "arguments": {"label": "é"}}
call_job = call(one, "mcp", invoke)
call_job_id = call_job["id"]
assert phone("poll", session=session)["request"]["provider_request"] == invoke
phone("claim", session=session, id=call_job_id)
cancel(one, {"id": call_job_id}, error=True)
phone("result", session=session, id=call_job_id, outcome="completed",
      mcp_result={"op": "tools", "status": "error", "error": "provider_denied"}, expected=400)
tool_result = {"op": "call", "status": "ok", "value": {
    "resultType": "complete", "content": [{"type": "text", "text": "synthetic result"}],
    "structuredContent": {"label": "é"},
}}
phone("result", session=session, id=call_job_id, outcome="completed", mcp_result=tool_result)
assert call(one, "job", {"id": call_job_id})["mcp_result"] == tool_result
command = {"executable":"/system/bin/id", "argv":["-u"], "cwd":"/"}
call(one,"exec",command,error=True)
call(one,"exec",dict(command,mode="root"),error=True)
call(one,"exec",dict(command,mode="android",unexpected=True),error=True)
call(one, "exec", dict(command, mode="android", cancel_continuation="yes"), error=True)
job = call(one,"exec",dict(command,mode="android",receipt_continuation=True,cancel_continuation=True))
portable_exec = {"id": job["id"], "receipt_proof": job["receipt_proof"]}
portable_cancel = {"id": job["id"], "cancel_proof": job["cancel_proof"]}
assert len(job["cancel_proof"]) == 64 and job["cancel_proof"] != job["receipt_proof"]
assert call(two, "job", portable_exec) == {"id": job["id"], "outcome": "queued"}
call(two, "job", {"op": "get", **portable_cancel}, error=True)
call(two, "job", {**portable_exec, "receipt_proof": "0" * 64}, error=True)
assert call(two, "job", {**portable_exec, "receipt_proof": job["cancel_proof"]}, error=True) == "Unknown request"
post(mcp, "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                  "params": {"name": "job", "arguments": {"op": "cancel", **portable_cancel}}}, "c", two, expected=401)
assert phone("poll",session=session)["request"] == process_start(command, "android", job["id"])
phone("claim",session=session,id=job["id"])
late_shizuku = {"session": session, "targets": ["shizuku"], "process_modes": ["shizuku"]}
post(device, "/phone/targets", late_shizuku, "a", expected=401)
phone("targets", session=session, targets=["shizuku", "shizuku"], expected=400)
assert call(one, "mode")["allowed_modes"] == ["termux", "android"]
post(device, "/phone/targets", late_shizuku, "b", discard_reply=True)
assert phone("targets", **late_shizuku) == {"session": session, "targets": ["termux", "android", "shizuku"], "process_modes": ["android", "shizuku"]}
assert call(one, "mode")["allowed_modes"] == ["termux", "android", "shizuku"]
assert call(two, "job", portable_exec) == {"id": job["id"], "outcome": "claimed"}
initial_receipt = output_frame(job["id"], 10238, "10238\n")
assert cancel(two, portable_cancel, error=True) == "Action already claimed; await outcome"
assert call(two, "job", portable_exec)["outcome"] == "claimed"
phone("result",session=session,id=job["id"],outcome="completed",process_result=initial_receipt)
assert call(one,"job",{"id":job["id"]})["process_result"] == initial_receipt
assert call(two, "job", portable_exec)["process_result"] == initial_receipt
late_job = call(one, "exec", dict(command, mode="shizuku"))["id"]
assert phone("poll", session=session)["request"] == process_start(command, "shizuku", late_job)
assert cancel(one, {"id": late_job})["outcome"] == "cancelled"
assert cancel(two, portable_cancel) == {"id": job["id"], "outcome": "completed"}
android_request = call(two, "ui", {"action": "browser_reload", "cancel_continuation": True})
cancel_android = {"id": android_request["id"], "cancel_proof": android_request["cancel_proof"]}
wrong_cancel = ("a" if cancel_android["cancel_proof"][0] != "a" else "b") + cancel_android["cancel_proof"][1:]
assert cancel(one, {"id": android_request["id"]}, error=True) == "Unknown request"
assert cancel(one, {**cancel_android, "cancel_proof": wrong_cancel}, error=True) == "Unknown request"
assert cancel(one, {**cancel_android, "cancel_proof": portable_cancel["cancel_proof"]}, error=True) == "Unknown request"
assert call(two, "job", {"id": android_request["id"]})["outcome"] == "queued"
for _ in range(2):
    assert cancel(one, cancel_android) == {"id": android_request["id"], "outcome": "cancelled"}
assert phone("poll", session=session)["request"] is None
phone("claim", session=session, id=android_request["id"], expected=409)
for args in [{"action": "status"}, {"action": "workspace_status"},
             {"action": "browser_open", "url": "file:///etc/passwd"},
             {"action": "show_controls", "script": "invalid"}, {"action": "snapshot"}]:
    call(one, "ui", args, error=True)
owner_only_job = call(one, "ui", {"action": "show_controls", "receipt_continuation": False})
assert set(owner_only_job) == {"id", "outcome"}
job = owner_only_job["id"]
assert call(two, "job", {"id": job}, error=True) == "Unknown request"
cancel(two, {"id": job}, error=True)
assert phone("poll", session=session)["request"]["id"] == job
assert cancel(one, {"id": job})["outcome"] == "cancelled"
phone("claim", session=session, id=job, expected=409)
assert phone("poll", session=session) == {"request": None}

# Start a phone claim and a reconnecting client's cancellation of the same pending ID together.
race = call(one, "ui", {"action": "browser_reload", "cancel_continuation": True})
assert phone("poll", session=session)["request"]["id"] == race["id"]
start = Barrier(2, timeout=10)


def claim_pending():
    start.wait()
    return phone("claim", session=session, id=race["id"], expected=(200, 409))


def cancel_pending():
    start.wait()
    return cancel(two, {"id": race["id"], "cancel_proof": race["cancel_proof"]}, error=None)


with ThreadPoolExecutor(max_workers=2) as pool:
    claim_future = pool.submit(claim_pending)
    cancel_future = pool.submit(cancel_pending)
    claim_result = claim_future.result()
    cancel_result = cancel_future.result()
if claim_result is None:
    assert cancel_result == {"id": race["id"], "outcome": "cancelled"}
    phone("result", session=session, id=race["id"], outcome="completed", expected=409)
else:
    assert claim_result["ok"] is True
    assert cancel_result == "Action already claimed; await outcome"
    phone("result", session=session, id=race["id"], outcome="completed")
assert phone("poll", session=session)["request"] is None

args = {"action": "browser_open", "url": "https://example.org/"}
job = call(one, "ui", args)["id"]
assert phone("poll", session=session)["request"] == {**args, "id": job, "target": "android"}
phone("result", session=session, id=job, outcome="completed", expected=409)
time.sleep(0.03)
claim = phone("claim", session=session, id=job)
assert claim["ok"] and 0 < claim["remaining_ms"] <= 119970, claim
cancel(one, {"id": job}, error=True)
phone("claim", session=session, id=job, expected=409)
for _ in range(2):
    phone("result", session=session, id=job, outcome="completed")
assert call(one, "job", {"id": job})["outcome"] == "completed"
printf_command = {
    "executable": "/system/bin/printf", "argv": ["%s\n", "fixture with spaces", ""], "cwd": "/data/local/tmp"
}
call(one, "ui", {"action": "process_start", "process": printf_command}, error=True)
call(one, "exec", {**printf_command, "mode": "android", "cwd": "relative"}, error=True)
job = call(one, "exec", dict(printf_command, mode="android"))["id"]
assert phone("poll", session=session)["request"] == process_start(printf_command, "android", job)
phone("claim", session=session, id=job)
phone("result", session=session, id=job, outcome="completed", expected=400)
observation = output_frame(job, 10123, "fixture with spaces\n", exit_code=2)
phone("result", session=session, id=job, outcome="completed", process_result={**observation, "uid": 0}, expected=400)
phone("result", session=session, id=job, outcome="completed", process_result=observation)
assert call(one, "job", {"id": job})["process_result"] == observation
job = call(one, "exec", dict(printf_command, mode="android"))["id"]
phone("poll", session=session)
phone("claim", session=session, id=job)
phone("result", session=session, id=job, outcome="unknown")
assert call(one, "job", {"id": job})["outcome"] == "unknown"
phone("result", session=session, id=job, outcome="completed", process_result={**observation, "runner_id": job}, expected=409)

# The file request and result stay typed through the ordinary claim and receipt routes.
path = "/data/local/tmp/fixture.txt"
text = "hello\n"
digest = sha256(text.encode()).hexdigest()
read = {"path": path, "offset": 0, "limit": 4}
write = {"path": path, "text": text, "expected_sha256": "missing"}
patch = {"path": path, "old_text": "hello", "new_text": "world", "expected_sha256": digest}
for tool, invalid in (
    ("read", read),
    ("read", {**read, "mode": "root"}),
    ("read", {**read, "mode": "android", "path": "relative"}),
    ("read", {**read, "mode": "android", "limit": 3}),
    ("read", {**read, "mode": "android", "limit": 16385}),
    ("read", {**read, "mode": "android", "text": text}),
    ("read", {**read, "mode": "android", "op": "read"}),
    ("read", {**write, "mode": "android", "op": "write"}),
    ("write", {"path": path, "mode": "android", "text": text}),
    ("write", {"path": path, "mode": "android", "op": "list"}),
    ("patch", {"path": path, "mode": "android", "old_text": "hello", "new_text": "world"}),
    ("patch", {**patch, "mode": "android", "expected_sha256": "missing"}),
    ("patch", {**read, "mode": "android", "op": "read"}),
):
    call(one, tool, invalid, error=True)
assert phone("poll", session=session)["request"] is None

file_cases = [
    ("read", read, {"text": "hell", "sha256": digest, "next_offset": 4}),
    ("read", {**read, "limit": 16384}, {"text": "x" * 16384, "sha256": sha256(b"x" * 16384).hexdigest()}),
    ("write", write, {"sha256": digest}),
    ("patch", patch, {"sha256": sha256(b"world\n").hexdigest()}),
]
for tool, arguments, report in file_cases:
    issued_file = call(one, tool, {**arguments, "mode": "android"})
    file_id = issued_file["id"]
    assert phone("poll", session=session)["request"] == {
        "action": "file_op", "target": "android", "id": file_id, "file": {"op": tool, **arguments},
    }
    phone("claim", session=session, id=file_id)
    file_result = {"uid": 10238, "op": tool, "status": "ok", **report}
    invalid_results = [{**file_result, "uid": 0}, {**file_result, "op": "not_requested"}]
    if tool == "write" or (tool == "read" and "next_offset" not in report):
        invalid_results.append({**file_result, "sha256": "a" * 64})
    for invalid in invalid_results:
        phone("result", session=session, id=file_id, outcome="completed", file_result=invalid, expected=400)
    phone("result", session=session, id=file_id, outcome="completed", file_result=file_result)
    assert call(two, "job", {"id": file_id, "receipt_proof": issued_file["receipt_proof"]}) == {
        "id": file_id, "outcome": "completed", "file_result": file_result,
    }
missing = {"path": "/data/local/tmp/missing.txt"}
file_id = call(one, "read", {**missing, "mode": "android"})["id"]
assert phone("poll", session=session)["request"] == {
    "action": "file_op", "target": "android", "id": file_id, "file": {"op": "read", **missing},
}
phone("claim", session=session, id=file_id)
missing_result = {"uid": 10238, "op": "read", "status": "error", "error": "not_found"}
phone("result", session=session, id=file_id, outcome="completed", file_result=missing_result)
assert call(one, "job", {"id": file_id}) == {
    "id": file_id, "outcome": "completed", "file_result": missing_result,
}

ref = "01234567-89ab-4def-8123-456789abcdef"
follow = {"action": "browser_follow", "ref": ref}
call(one, "ui", follow, error=True)
call(one, "ui", {"action": "browser_links", "receipt_continuation": "yes"}, error=True)
call(one, "ui", {"action": "browser_reload", "ref_continuation": True}, error=True)
issued = call(one, "ui", {
    "action": "browser_links", "receipt_continuation": True,
    "cancel_continuation": True, "ref_continuation": True,
})
job, proof = issued["id"], issued["receipt_proof"]
assert len(proof) == 64 and all(char in "0123456789abcdef" for char in proof)
assert len({proof, issued["ref_proof"], issued["cancel_proof"]}) == 3
portable = {"id": job, "receipt_proof": proof}
continued_follow = {**follow, "snapshot_id": job, "ref_proof": issued["ref_proof"]}
assert call(two, "job", {"id": job}, error=True) == "Unknown request"
assert call(two, "job", {**portable, "id": owner_only_job["id"]}, error=True) == "Unknown request"
wrong_proof = ("a" if proof[0] != "a" else "b") + proof[1:]
assert call(two, "job", {**portable, "receipt_proof": wrong_proof}, error=True) == "Unknown request"
post(mcp, "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                  "params": {"name": "job", "arguments": portable}}, "c", two, expected=401)
cancel(two, portable, error=True)
assert cancel(two, {"id": job, "cancel_proof": proof}, error=True) == "Unknown request"
assert cancel(two, {"id": job}, error=True) == "Unknown request"
assert call(two, "job", portable) == {"id": job, "outcome": "queued"}
assert phone("poll", session=session)["request"] == {"action": "browser_links", "id": job, "target": "android"}
phone("claim", session=session, id=job)
snapshot = {"origin": "https://example.org", "can_go_back": True, "can_go_forward": False,
            "ad_blocking": True, "links": [{"ref": ref, "label": "About"}]}
for invalid in [{**snapshot, "origin": "https://example.org/private?secret"},
                {**snapshot, "password": "invalid"}, {**snapshot, "links": snapshot["links"] * 13}]:
    phone("result", session=session, id=job, outcome="completed", snapshot=invalid, expected=400)
phone("result", session=session, id=job, outcome="completed", snapshot=snapshot)
receipt = {"id": job, "outcome": "completed", "snapshot": snapshot}
assert call(one, "job", {"id": job}) == receipt
assert call(two, "job", portable) == receipt
for invalid in [follow, {**follow, "snapshot_id": job}, {**follow, "ref_proof": issued["ref_proof"]},
                {**continued_follow, "ref": "11234567-89ab-4def-8123-456789abcdef"},
                {**continued_follow, "snapshot_id": owner_only_job["id"]},
                {**continued_follow, "ref_proof": "0" * 64}, {**continued_follow, "ref_proof": proof},
                {**continued_follow, "ref_proof": issued["cancel_proof"]}]:
    call(two, "ui", invalid, error=True)
call(one, "ui", {**continued_follow, "ref_proof": proof}, error=True)
call(two, "job", {"id": job, "receipt_proof": issued["ref_proof"]}, error=True)
cancel(two, {"id": job, "cancel_proof": issued["ref_proof"]}, error=True)
assert cancel(one, {"id": call(one, "ui", follow)["id"]})["outcome"] == "cancelled"
job = call(two, "ui", continued_follow)["id"]
assert phone("poll", session=session)["request"] == {**follow, "id": job, "target": "android"}
phone("claim", session=session, id=job)
phone("result", session=session, id=job, outcome="unavailable")
call(one, "ui", follow, error=True)
call(two, "ui", continued_follow, error=True)
job = call(two, "ui", {"action": "open_termux"})["id"]
phone("poll", session=session)
phone("claim", session=session, id=job)
phone("disconnect", session=session)
assert call(two, "job", {"id": job})["outcome"] == "unknown"
phone("poll", session=session, expected=401)
phone("targets", **late_shizuku, expected=401)
assert not call(one, "mode")["connected"]
assert call(two, "job", portable, error=True) == "Unknown request"
assert cancel(two, portable_cancel, error=True) == "Unknown request"
call(two, "ui", continued_follow, error=True)
assert call(one, "job", {"id": portable["id"]}) == receipt

for invalid in [[], ["android", "android"], ["unknown"], ["root", "root"]]:
    phone("session", targets=invalid, expected=400)
before_pair = connect()
session = phone("session", targets=["android"], process_modes=["android"])["session"]
assert cancel(two, portable_cancel, error=True) == "Unknown request"
after_pair = connect()
for client in (before_pair, after_pair):
    assert mode_status(client) == {
        "connected": True, "allowed_modes": ["android"], "process_modes": ["android"], "user_requests_supported": False,
    }
    job = call(client, "exec", dict(command, mode="android"))["id"]
    assert phone("poll", session=session)["request"]["target"] == "android"
    assert cancel(client, {"id":job})["outcome"] == "cancelled"
assert mode_status(one) == {
        "connected": True, "allowed_modes": ["android"], "process_modes": ["android"], "user_requests_supported": False,
    }
call(one, "exec", command, error=True)
call(two, "ui", {"action":"open_termux"}, error=True)
phone("disconnect", session=session)
session = phone("session", targets=["shizuku"])["session"]
for client in (after_pair, connect()):
    assert mode_status(client) == {"connected": True, "allowed_modes": ["shizuku"], "user_requests_supported": False}
call(after_pair, "exec", command, error=True)
assert phone("poll",session=session)["request"] is None
phone("disconnect",session=session)
session = phone("session", targets=["shizuku", "android"], process_modes=["shizuku"])["session"]
assert call(one, "mode")["allowed_modes"] == ["shizuku", "android"]


def approved(action):
    job = call(one, "ui", {"action":action})["id"]
    assert phone("poll", session=session)["request"]["action"] == action
    phone("claim", session=session, id=job)
    return job


job = approved("cdp_status")
detail = {"adapter":"rc_webview","enabled":False,"ready":False}
phone("result", session=session, id=job, outcome="completed", detail={**detail,"ready":True}, expected=400)
phone("result", session=session, id=job, outcome="completed", detail=detail)
assert call(one, "job", {"id":job})["detail"] == detail
for args in [{"action":"cdp_open","port":9222,"url":"https://example.org/"},
             {"action":"cdp_open","url":"ws://localhost/"}, {"action":"shell_identity","command":"any"}]:
    call(one,"ui",args,error=True)
for action in ["cdp_open", "cdp_back", "cdp_forward", "cdp_reload"]:
    args = {"action":action}
    if action == "cdp_open":
        args["url"] = "https://example.org/"
    job = call(one,"ui",args)["id"]
    assert phone("poll",session=session)["request"] == {**args,"target":"android","id":job}
    phone("claim",session=session,id=job)
    phone("result",session=session,id=job,outcome="unavailable")
    assert call(one,"job",{"id":job})["outcome"] == "unavailable"
for uid in (2000, 0):
    job = call(one, "exec", dict(command, mode="shizuku"))["id"]
    assert phone("poll", session=session)["request"] == process_start(command, "shizuku", job)
    phone("claim", session=session, id=job)
    shizuku_observation = output_frame(job, uid, f"{uid}\n")
    for invalid_uid in (1000, 10001):
        phone("result", session=session, id=job, outcome="completed",
              process_result={**shizuku_observation, "uid": invalid_uid}, expected=400)
    phone("result", session=session, id=job, outcome="completed", process_result=shizuku_observation)
    assert call(one, "job", {"id": job}) == {
        "id": job, "outcome": "completed", "process_result": shizuku_observation,
    }
fresh = connect()
assert mode_status(fresh) == mode_status(one)
call(fresh, "exec", dict(command, mode="termux"), error=True)
call(fresh, "exec", dict(command, mode=True), error=True)
job = call(fresh, "exec", dict(printf_command, mode="shizuku"))["id"]
assert phone("poll", session=session)["request"] == process_start(printf_command, "shizuku", job)
assert cancel(fresh, {"id": job})["outcome"] == "cancelled"
phone("disconnect", session=session)

session = phone("session", targets=["root"], process_modes=["root"])["session"]
root_client = connect()
assert call(root_client, "mode")["allowed_modes"] == ["root"]
for action in ["show_controls", "execution_status", "workspace_status", "snapshot"]:
    call(root_client, "ui", {"action": action}, error=True)
job = call(root_client, "exec", dict(command, mode="root"))["id"]
phone("poll", session=session)
phone("claim", session=session, id=job)
observation = output_frame(job, 0, "0\n")
phone("result", session=session, id=job, outcome="completed", process_result={**observation, "uid": 2000}, expected=400)
phone("result", session=session, id=job, outcome="completed", process_result=observation)
assert call(root_client, "job", {"id": job})["process_result"] == observation
phone("disconnect", session=session)

phone("session", targets=["termux"], app_control=True, expected=400)
phone("session", targets=["android"], app_control="true", expected=400)
phone("session", targets=["android"], cross_app_package="app.example.controls", expected=400)
scope = phone("session", targets=["android", "termux"], app_control=True, process_modes=["android"])
assert scope["app_control"] is True
session = scope["session"]
assert mode_status(one) == {
    "connected": True, "allowed_modes": ["android", "termux"], "app_control": True, "process_modes": ["android"],
    "user_requests_supported": False,
}
ordinary = call(one, "exec", dict(printf_command, mode="android"))["id"]
phone("poll", session=session)
phone("claim", session=session, id=ordinary)
phone("result", session=session, id=ordinary, outcome="unavailable")
ordinary = call(one, "ui", {"action": "browser_reload"})["id"]
phone("poll", session=session)
phone("claim", session=session, id=ordinary)
phone("result", session=session, id=ordinary, outcome="completed")
action = {"action": "snapshot"}
issued_snapshot = call(one, "ui", {**action, "receipt_continuation": True, "ref_continuation": True})
job = issued_snapshot["id"]
assert phone("poll", session=session)["request"] == {**action, "id": job, "target": "android"}
phone("claim", session=session, id=job)
item = {"ref": ref, "label": "Open fixture", "actions": ["click"]}
phone("result", session=session, id=job, outcome="completed", cross_app_snapshot={"items": [item, item]}, expected=400)
snapshot = {"items": [item]}
phone("result", session=session, id=job, outcome="completed", cross_app_snapshot=snapshot)
assert call(one, "job", {"id": job})["cross_app_snapshot"] == snapshot
click = {"action": "click", "ref": ref}
call(two, "ui", click, error=True)
call(one, "ui", {"action": "scroll_forward", "ref": ref}, error=True)
continued_click = {**click, "snapshot_id": job, "ref_proof": issued_snapshot["ref_proof"]}
call(two, "ui", {**continued_click, "action": "scroll_forward"}, error=True)
call(two, "ui", {**continued_click, "action": "browser_follow"}, error=True)
replacement = call(one, "ui", {**action, "ref_continuation": True})
assert phone("poll", session=session)["request"]["id"] == replacement["id"]
phone("claim", session=session, id=replacement["id"])
phone("result", session=session, id=replacement["id"], outcome="completed", cross_app_snapshot=snapshot)
call(two, "ui", continued_click, error=True)
continued_click = {**click, "snapshot_id": replacement["id"], "ref_proof": replacement["ref_proof"]}
job = call(two, "ui", continued_click)["id"]
assert phone("poll", session=session)["request"] == {**click, "id": job, "target": "android"}
phone("claim", session=session, id=job)
phone("result", session=session, id=job, outcome="unknown")
assert call(two, "job", {"id": job})["outcome"] == "unknown"
call(one, "ui", click, error=True)
call(two, "ui", continued_click, error=True)
phone("disconnect", session=session)

# Recreating the pairing does not make an original proof valid again.
session = phone("session", targets=["android"])["session"]
assert call(two, "job", portable, error=True) == "Unknown request"
assert call(one, "job", {"id": portable["id"]}) == receipt
call(two, "ui", continued_follow, error=True)

# Simulate an interrupted caller after the server accepts the request. It never reads the response body.
post(mcp, "/mcp", {"jsonrpc": "2.0", "id": 10000, "method": "tools/call", "params": {
    **module_call("ui", "show_controls", {"receipt_continuation": True}),
}}, "a", one, discard_reply=True)
job = phone("poll", session=session)["request"]["id"]
assert phone("poll", session=session)["request"] == {"action": "show_controls", "id": job, "target": "android"}
assert call(two, "job", {"id": job}, error=True) == "Unknown request"
queued = call(one, "ui", {"action": "show_controls", "receipt_continuation": True})
assert queued["outcome"] == "queued"
assert call(one, "job", {"id": job}) == {"id": job, "outcome": "awaiting_approval"}
assert phone("poll", session=session)["request"]["id"] == job
assert cancel(one, {"id": job}) == {"id": job, "outcome": "cancelled"}
assert phone("poll", session=session)["request"] == {
    "action": "show_controls", "id": queued["id"], "target": "android",
}
assert cancel(one, {"id": queued["id"]}) == {"id": queued["id"], "outcome": "cancelled"}
assert phone("poll", session=session)["request"] is None
phone("disconnect", session=session)

# An authorized receipt reader learns the physical path, but only submission returns ctx.
session = phone("session", targets=["android", "termux"], process_modes=["android"])["session"]
call(one, "cd", {"mode": "android", "path": "relative"}, error=True)
call(one, "read", {"mode": "android", "op": "cd", "path": "/", "cwd": "/"}, error=True)
selected = call(one, "cd", {"mode": "android", "path": "/alias"})
ctx = selected["ctx"]
receipt_access = {k: selected[k] for k in ("id", "receipt_proof")}
relative_file = {"path": "notes.txt"}
assert len(ctx) == 64 and ctx != receipt_access["receipt_proof"]
call(two, "read", {**relative_file, "ctx": ctx}, error=True)
call(two, "job", {"id": selected["id"]}, error=True)
assert call(two, "job", receipt_access) == {"id": selected["id"], "outcome": "queued"}
assert phone("poll", session=session)["request"] == {
    "action": "file_op", "id": selected["id"], "target": "android",
    "file": {"op": "cd", "path": "/alias", "cwd": "/"},
}
phone("claim", session=session, id=selected["id"])
cwd = "/data/user/0/control/files"
report = {"uid": 10238, "op": "cd", "status": "ok", "cwd": cwd}
phone("result", session=session, id=selected["id"], outcome="completed", file_result={**report, "cwd": "relative"}, expected=400)
phone("result", session=session, id=selected["id"], outcome="completed", file_result=report)
assert call(two, "job", receipt_access) == {"id": selected["id"], "outcome": "completed", "file_result": report}
call(two, "read", {**relative_file, "ctx": selected["receipt_proof"]}, error=True)
call(two, "read", {**relative_file, "ctx": ctx, "mode": "termux"}, error=True)
call(two, "exec", {**command, "ctx": ctx}, error=True)
for tool, arguments in (("read", {}), ("write", write), ("patch", patch)):
    using_file = call(two, tool, {**arguments, **relative_file, "ctx": ctx})
    assert phone("poll", session=session)["request"] == {
        "action": "file_op", "id": using_file["id"], "target": "android", "expected_uid": 10238,
        "file": {"op": tool, **arguments, "path": cwd + "/notes.txt"},
    }
    cancel(two, {"id": using_file["id"]})

call(two, "context", {"mode": "android"}, error=True)
call(two, "context", {"ctx": ctx, "mode": "termux"}, error=True)
call(two, "context", {"ctx": selected["receipt_proof"]}, error=True)
call(two, "context", {"ctx": ctx, "path": "/different"}, error=True)
call(two, "context", {"ctx": ctx, "offset": 5}, error=True)
context_hash = "a" * 64
discovery = call(two, "context", {"ctx": ctx, "offset": 5, "limit": 4, "expected_sha256": context_hash})
assert phone("poll", session=session)["request"] == {
    "action": "file_op", "id": discovery["id"], "target": "android", "expected_uid": 10238,
    "file": {"op": "context", "path": cwd, "offset": 5, "limit": 4, "expected_sha256": context_hash},
}
phone("claim", session=session, id=discovery["id"])
page = {"uid": 10238, "op": "context", "status": "ok", "text": "test", "sha256": context_hash, "next_offset": 9}
for invalid in ({**page, "uid": 10239}, {**page, "sha256": "b" * 64}, {**page, "next_offset": 10}):
    phone("result", session=session, id=discovery["id"], outcome="completed", file_result=invalid, expected=400)
phone("result", session=session, id=discovery["id"], outcome="completed", file_result=page)
assert call(two, "job", {"id": discovery["id"]})["file_result"] == page

relative_cd = call(two, "cd", {"ctx": ctx, "path": "missing"})
assert phone("poll", session=session)["request"] == {
    "action": "file_op", "id": relative_cd["id"], "target": "android", "expected_uid": 10238,
    "file": {"op": "cd", "path": "missing", "cwd": cwd},
}
phone("claim", session=session, id=relative_cd["id"])
phone("result", session=session, id=relative_cd["id"], outcome="completed",
      file_result={"uid": 10238, "op": "cd", "status": "error", "error": "not_found"})
call(one, "read", {**relative_file, "ctx": relative_cd["ctx"]}, error=True)

using_exec = call(two, "exec", {"executable": command["executable"], "argv": command["argv"], "ctx": ctx})
assert phone("poll", session=session)["request"] == {
    **process_start({**command, "cwd": cwd}, "android", using_exec["id"]), "expected_uid": 10238,
}
phone("claim", session=session, id=using_exec["id"])
phone("result", session=session, id=using_exec["id"], outcome="completed",
      process_result=output_frame(using_exec["id"], 10239), expected=400)
phone("result", session=session, id=using_exec["id"], outcome="completed",
      process_result=output_frame(using_exec["id"], 10238))
using_file = call(two, "read", {**relative_file, "ctx": ctx})
phone("poll", session=session)
phone("claim", session=session, id=using_file["id"])
phone("result", session=session, id=using_file["id"], outcome="unavailable")
call(two, "read", {**relative_file, "ctx": ctx}, error=True)

fresh = call(one, "cd", {"mode": "android", "path": "/"})
phone("poll", session=session)
phone("claim", session=session, id=fresh["id"])
phone("result", session=session, id=fresh["id"], outcome="completed", file_result={**report, "cwd": "/"})
phone("disconnect", session=session)
session = phone("session", targets=["android"])["session"]
call(two, "read", {**relative_file, "ctx": fresh["ctx"]}, error=True)
phone("disconnect", session=session)

# Independent running processes remain reachable over a new MCP session without publishing their keys.
phone("session", targets=["android"], process_modes=["termux"], expected=400)
phone("session", targets=["android"], process_modes=["android", "android"], expected=400)
session = phone("session", targets=["android", "termux"], process_modes=["android"])["session"]
call(one, "exec", {**command, "mode": "termux"}, error=True)
call(one, "exec", {**command, "mode": "android", "yield_ms": 5001}, error=True)
call(one, "exec", {**command, "mode": "android", "limit": 0}, error=True)


def begin(mode="android", **options):
    return call(one, "exec", {**command, "mode": mode, "receipt_continuation": True, **options})


def interact(client, process, op, **options):
    return call(client, "interact", {"run": process["run"], "op": op, **options})


def claim_process_io(job, started, op, **input_fields):
    assert phone("poll", session=session)["request"] == {
        "id": job["id"], "target": "android", "action": "process_io", "expected_uid": 10238,
        "process_generation": process_generations[started["id"]],
        "process": {"runner_id": started["id"], "op": op, **input_fields},
    }
    phone("claim", session=session, id=job["id"])


pending = begin()
assert interact(two, pending, "read", cursor=0) == {"id": pending["id"], "outcome": "queued"}
assert interact(two, pending, "stop") == {"id": pending["id"], "outcome": "cancelled"}
assert phone("poll", session=session)["request"] is None
call(two, "interact", {"run": pending["run"], "op": "read", "cursor": 0}, error=True)

for claimed, reported, expected_phase in (
    (False, None, "before_claim"),
    (True, None, "after_claim_before_start"),
    (True, "worker_handshake_unavailable", "worker_handshake_unavailable"),
):
    rejected = begin()
    request = phone("poll", session=session)["request"]
    assert request["id"] == rejected["id"] and request["action"] == "process_start"
    job = rejected["id"]
    if claimed:
        phone("claim", session=session, id=job)
        phone("result", session=session, id=job, outcome="unavailable",
              process_start_failure="arbitrary exception payload", expected=400)
        phone("result", session=session, id=job, outcome="unavailable",
              process_start_failure="termux_service_state_rejected", expected=400)
        for outcome in ("completed", "unknown"):
            phone("result", session=session, id=job, outcome=outcome,
                  process_start_failure="worker_handshake_unavailable", expected=400)
    else:
        phone("result", session=session, id=job, outcome="unavailable",
              process_start_failure="worker_launch_rejected", expected=400)
    fields = {} if reported is None else {"process_start_failure": reported}
    phone("result", session=session, id=job, outcome="unavailable", **fields)
    phone("result", session=session, id=job, outcome="unavailable", **fields)
    if reported is not None:
        phone("result", session=session, id=job, outcome="unavailable", expected=409)
        phone("result", session=session, id=job, outcome="unavailable",
              process_start_failure="worker_launch_rejected", expected=409)
    receipt = call(two, "job", {"id": job, "receipt_proof": rejected["receipt_proof"]})
    assert receipt == {
        "id": job, "outcome": "unavailable", "process_start_failure": expected_phase,
    }

first, second = None, None
for options in ({"yield_ms": 5, "limit": 16}, {}):
    started = begin(**options)
    proof = started["receipt_proof"]
    assert len(started["run"]) == 64 and started["run"] != proof
    call(two, "interact", {"run": proof, "op": "read", "cursor": 0}, error=True)
    call(two, "interact", {"run": started["run"], "op": "write", "seq": 0, "text": "input"}, error=True)
    assert phone("poll", session=session)["request"] == process_start(command, "android", started["id"], **options)
    phone("claim", session=session, id=started["id"])
    frame = output_frame(started["id"], 10238, "partial", running=True, output_closed=False, exit_code=None)
    phone("result", session=session, id=started["id"], outcome="completed", process_result={**frame, "runner_id": "0" * 32}, expected=400)
    phone("result", session=session, id=started["id"], outcome="completed", process_result=frame)
    receipt_access = {"id": started["id"], "receipt_proof": proof}
    assert call(two, "job", receipt_access) == {"id": started["id"], "outcome": "completed", "process_result": frame}
    if first is None:
        first = started
    else:
        second = started

write_job = interact(two, first, "write", seq=0, text="hi\n", receipt_continuation=True)
claim_process_io(write_job, first, "write", seq=0, text="hi\n")
phone("result", session=session, id=write_job["id"], outcome="unavailable",
      process_start_failure="worker_handshake_unavailable", expected=400)
ack = {"runner_id": first["id"], "uid": 10238, "type": "ack", "seq": 0}
phone("result", session=session, id=write_job["id"], outcome="completed", process_result={**ack, "seq": 1}, expected=400)
phone("result", session=session, id=write_job["id"], outcome="completed", process_result={**ack, "uid": 10239}, expected=400)
phone("result", session=session, id=write_job["id"], outcome="completed", process_result=ack)
assert call(one, "job", {key: write_job[key] for key in ("id", "receipt_proof")})["process_result"] == ack

read_job = interact(two, second, "read", cursor=4, limit=4)
claim_process_io(read_job, second, "read", cursor=4, limit=4)
page = output_frame(second["id"], 10238, "rest", type="read", cursor=4, next_cursor=8)
phone("result", session=session, id=read_job["id"], outcome="completed", process_result={**page, "cursor": 3}, expected=400)
phone("result", session=session, id=read_job["id"], outcome="completed", process_result=page)
call(two, "interact", {"run": second["run"], "op": "write", "seq": 0, "text": "too late"}, error=True)

close_job = interact(one, first, "eof", seq=1)
claim_process_io(close_job, first, "eof", seq=1)
phone("result", session=session, id=close_job["id"], outcome="completed", process_result={**ack, "seq": 1})
stop_job = interact(two, first, "stop")
claim_process_io(stop_job, first, "stop")
stop = {"runner_id": first["id"], "uid": 10238, "type": "stopped", "exit_code": None, "signal": 15}
phone("result", session=session, id=stop_job["id"], outcome="completed", process_result={**stop, "signal": None}, expected=400)
phone("result", session=session, id=stop_job["id"], outcome="completed", process_result=stop)
assert call(two, "job", {"id": stop_job["id"]})["process_result"] == stop
call(two, "interact", {"run": first["run"], "op": "read", "cursor": 0}, error=True)

lost = begin()
phone("poll", session=session)
phone("claim", session=session, id=lost["id"])
frame = output_frame(lost["id"], 10238, running=True, output_closed=False, exit_code=None)
phone("result", session=session, id=lost["id"], outcome="completed", process_result=frame)
write_job = interact(two, lost, "write", seq=0, text="input")
claim_process_io(write_job, lost, "write", seq=0, text="input")
busy = {"runner_id": lost["id"], "uid": 10238, "type": "error", "error": "input_busy"}
phone("result", session=session, id=write_job["id"], outcome="completed", process_result=busy)
read_job = interact(two, lost, "read", cursor=0)
claim_process_io(read_job, lost, "read", cursor=0)
phone("result", session=session, id=read_job["id"], outcome="unknown", process_result=frame, expected=400)
phone("result", session=session, id=read_job["id"], outcome="completed", process_result={**frame, "type": "read"})
read_job = interact(two, lost, "read", cursor=0)
claim_process_io(read_job, lost, "read", cursor=0)
phone("result", session=session, id=read_job["id"], outcome="unknown")
assert call(two, "job", {"id": read_job["id"]}) == {"id": read_job["id"], "outcome": "unknown"}
call(two, "interact", {"run": lost["run"], "op": "read", "cursor": 0}, error=True)

phone("disconnect", session=session)
session = phone("session", targets=["android"], process_modes=["android"])["session"]
call(two, "interact", {"run": second["run"], "op": "read", "cursor": 0}, error=True)
phone("disconnect", session=session)

# A phone-reported ownership change retires the entire old process scope, including jobs in flight.
phone("session", targets=["android"], process_modes=["android"], process_generation=False, expected=400)
session = phone("session", targets=["android"], process_modes=["android"], process_generation=4)["session"]
runs = []
for _ in range(40):
    started = begin()
    assert phone("poll", session=session, process_generation=4)["request"] == process_start(command, "android", started["id"], generation=4)
    phone("claim", session=session, id=started["id"])
    frame = output_frame(started["id"], 10238, running=True, output_closed=False, exit_code=None)
    phone("result", session=session, id=started["id"], outcome="completed", process_result=frame)
    runs.append(started)
older = interact(two, runs[0], "read", cursor=0)
for invalid_generation in (None, False, -1, "5", 2**63):
    phone("poll", session=session, process_generation=invalid_generation, expected=400)
post(device, "/phone/poll", {"session": session, "process_generation": 5}, "a", expected=401)
phone("poll", session=session, process_generation=5, extra=True, expected=400)
assert phone("poll", session=session, process_generation=4)["request"]["id"] == older["id"]
phone("claim", session=session, id=older["id"])
older_page = output_frame(runs[0]["id"], 10238, type="read", running=True, output_closed=False, exit_code=None)
phone("result", session=session, id=older["id"], outcome="completed", process_generation=5, process_result=older_page, expected=409)
assert call(two, "job", {"id": older["id"]})["outcome"] == "claimed"
assert phone("poll", session=session, process_generation=5)["request"] is None
assert call(two, "job", {"id": older["id"]}) == {"id": older["id"], "outcome": "unknown"}
phone("result", session=session, id=older["id"], outcome="completed", process_result=older_page, expected=409)
assert call(two, "job", {"id": older["id"]})["outcome"] == "unknown"
for run in runs:
    call(two, "interact", {"run": run["run"], "op": "read", "cursor": 0}, error=True)
assert call(one, "job", {"id": runs[-1]["id"]})["process_result"]["running"] is True

start = begin()
assert phone("poll", session=session, process_generation=5)["request"] == process_start(command, "android", start["id"], generation=5)
phone("claim", session=session, id=start["id"])
assert phone("poll", session=session, process_generation=6)["request"] is None
late_start = output_frame(start["id"], 10238, running=True, output_closed=False, exit_code=None)
phone("result", session=session, id=start["id"], outcome="completed", process_result=late_start, expected=409)
assert call(one, "job", {"id": start["id"]})["outcome"] == "unknown"
call(two, "interact", {"run": start["run"], "op": "read", "cursor": 0}, error=True)

queued = begin()
assert phone("poll", session=session, process_generation=7)["request"] is None
assert call(one, "job", {"id": queued["id"]})["outcome"] == "cancelled"
phone("poll", session=session, process_generation=6, expected=409)
nonprocess = call(one, "ui", {"action": "show_controls"})["id"]
assert phone("poll", session=session, process_generation=8)["request"] == {
    "id": nonprocess, "action": "show_controls", "target": "android",
}
phone("claim", session=session, id=nonprocess)
phone("result", session=session, id=nonprocess, outcome="completed", process_generation=8, expected=400)
phone("result", session=session, id=nonprocess, outcome="completed")
start = begin()
assert phone("poll", session=session, process_generation=8)["request"] == process_start(command, "android", start["id"], generation=8)
phone("claim", session=session, id=start["id"])
new_frame = output_frame(start["id"], 10238)
post(device, "/phone/result", {"session": session, "id": start["id"], "outcome": "completed", "process_result": new_frame}, "b", expected=400)
phone("result", session=session, id=start["id"], outcome="completed", process_result=new_frame)
assert call(one, "job", {"id": start["id"]})["process_result"] == new_frame
phone("disconnect", session=session)


# Window inventory authority is distinct from node refs and never grants shell access.
session = phone("session", targets=["android"])["session"]
call(one, "ui", {"action": "windows"}, error=True)
phone("disconnect", session=session)
session = phone("session", targets=["android"], app_control=True)["session"]
window_ref = "61234567-89ab-4def-8123-456789abcdef"
window_node_ref = "71234567-89ab-4def-8123-456789abcdef"
targeted_args = {"action": "snapshot", "window_ref": window_ref}
call(one, "ui", {"action": "snapshot", "window_ref": None}, error=True)
call(one, "ui", targeted_args, error=True)
for action in ("windows", "back", "home", "recents", "cdp_snapshot", "browser_snapshot"):
    call(one, "ui", {"action": action, "window_ref": window_ref}, error=True)
inventory_job = call(one, "ui", {"action": "windows", "ref_continuation": True})
assert len(inventory_job["ref_proof"]) == 64
assert phone("poll", session=session)["request"] == {
    "id": inventory_job["id"], "target": "android", "action": "windows",
}
phone("claim", session=session, id=inventory_job["id"])
window_item = {"window_ref": window_ref, "package_name": "org.example.notes", "display_id": 0, "focused": True}
for invalid_windows in (
    [{**window_item, "title": "Not part of the contract"}],
    [{**window_item, "display_id": -1}],
    [window_item, window_item],
):
    phone("result", session=session, id=inventory_job["id"], outcome="completed",
          window_inventory={"windows": invalid_windows}, expected=400)
inventory = {"windows": [window_item]}
phone("result", session=session, id=inventory_job["id"], outcome="completed", window_inventory=inventory)
# Reference proofs exist only in the initial tool reply, never later job receipts.
inventory_receipt = call(one, "job", {"id": inventory_job["id"]})
assert inventory_receipt["window_inventory"] == inventory
assert "ref_proof" not in inventory_receipt
window_authority = {"snapshot_id": inventory_job["id"], "ref_proof": inventory_job["ref_proof"]}
call(two, "ui", targeted_args, error=True)
call(two, "ui", {**targeted_args, **window_authority, "ref_proof": "0" * 64}, error=True)
call(one, "ui", {"action": "click", "ref": window_ref}, error=True)
call(one, "ui", {"action": "snapshot", **window_authority}, error=True)
targeted = call(two, "ui", {**targeted_args, **window_authority})
assert phone("poll", session=session)["request"] == {
    **targeted_args, "id": targeted["id"], "target": "android",
}
phone("claim", session=session, id=targeted["id"])
for navigation in ("back", "home", "recents"):
    phone("result", session=session, id=targeted["id"], outcome="completed", expected=400,
          cross_app_snapshot={"items": [{"ref": window_node_ref, "label": "Navigation", "actions": [navigation]}]})
targeted_report = {"items": [{"ref": window_node_ref, "label": "Target button", "actions": ["click"]}]}
phone("result", session=session, id=targeted["id"], outcome="completed", cross_app_snapshot=targeted_report)
assert call(two, "job", {"id": targeted["id"]})["cross_app_snapshot"] == targeted_report
call(one, "ui", {**targeted_args, **window_authority}, error=True)
for navigation in ("back", "home", "recents"):
    call(two, "ui", {"action": navigation, "ref": window_node_ref}, error=True)
clicked = call(two, "ui", {"action": "click", "ref": window_node_ref})
assert phone("poll", session=session)["request"] == {
    "action": "click", "ref": window_node_ref, "id": clicked["id"], "target": "android",
}
phone("claim", session=session, id=clicked["id"])
phone("result", session=session, id=clicked["id"], outcome="unknown")
call(two, "ui", {"action": "click", "ref": window_node_ref}, error=True)
phone("revoke_app_control", session=session)
call(one, "ui", {"action": "windows"}, error=True)
phone("disconnect", session=session)

# Ordinary text/key actions require their own advertised refs and the current authorization.
session = phone("session", targets=["android"])["session"]
control_ref = "21234567-89ab-4def-8123-456789abcdef"
button_ref = "31234567-89ab-4def-8123-456789abcdef"
call(one, "ui", {"action": "set_text", "ref": control_ref, "text": "owned fixture"}, error=True)
call(one, "ui", {"action": "browser_fill", "ref": control_ref}, error=True)
call(one, "ui", {"action": "browser_enter", "ref": control_ref, "text": "unexpected"}, error=True)


def share_controls(action, report_key, report):
    issued = call(one, "ui", {"action": action, "receipt_continuation": True, "ref_continuation": True})
    phone("poll", session=session)
    phone("claim", session=session, id=issued["id"])
    phone("result", session=session, id=issued["id"], outcome="completed", **{report_key: report})
    return {"snapshot_id": issued["id"], "ref_proof": issued["ref_proof"]}


browser_report = {"origin": "https://fixture.example", "items": [
    {"ref": control_ref, "label": "Fixture search", "actions": ["browser_fill", "browser_enter"]},
    {"ref": button_ref, "label": "Fixture button", "actions": ["browser_click"]},
]}
authority = share_controls("browser_snapshot", "browser_controls", browser_report)
call(two, "ui", {"action": "browser_click", "ref": control_ref, **authority}, error=True)
call(two, "ui", {"action": "browser_fill", "ref": control_ref, "text": "bad\0text", **authority}, error=True)
call(two, "ui", {"action": "set_text", "ref": control_ref, "text": "fixture", **authority}, error=True)
fill = {"action": "browser_fill", "ref": control_ref, "text": 'owned "fixture"\ntext'}
issued = call(two, "ui", {**fill, **authority})
assert phone("poll", session=session)["request"] == {**fill, "id": issued["id"], "target": "android"}
phone("claim", session=session, id=issued["id"])
phone("result", session=session, id=issued["id"], outcome="unknown")
call(two, "ui", {"action": "browser_enter", "ref": control_ref, **authority}, error=True)
authority = share_controls("browser_snapshot", "browser_controls", browser_report)
enter = call(two, "ui", {"action": "browser_enter", "ref": control_ref, **authority})
phone("poll", session=session)
phone("claim", session=session, id=enter["id"])
phone("result", session=session, id=enter["id"], outcome="completed")
phone("disconnect", session=session)

session = phone("session", targets=["android"], app_control=True)["session"]
app_report = {"items": [{"ref": control_ref, "label": "Owned note", "actions": ["set_text", "press_enter"]}]}
authority = share_controls("snapshot", "cross_app_snapshot", app_report)
call(two, "ui", {"action": "click", "ref": control_ref, **authority}, error=True)
call(two, "ui", {"action": "set_text", "ref": control_ref, **authority}, error=True)
call(two, "ui", {"action": "set_text", "ref": control_ref, "text": "x" * 4097, **authority}, error=True)
text_action = {"action": "set_text", "ref": control_ref, "text": "owned note"}
issued = call(two, "ui", {**text_action, **authority})
assert phone("poll", session=session)["request"] == {**text_action, "target": "android", "id": issued["id"]}
phone("claim", session=session, id=issued["id"])
phone("result", session=session, id=issued["id"], outcome="completed")
call(two, "ui", {"action": "press_enter", "ref": control_ref, **authority}, error=True)
authority = share_controls("snapshot", "cross_app_snapshot", app_report)
issued = call(two, "ui", {"action": "press_enter", "ref": control_ref, **authority})
phone("poll", session=session)
phone("claim", session=session, id=issued["id"])
phone("result", session=session, id=issued["id"], outcome="completed")
phone("disconnect", session=session)
call(two, "ui", {"action": "set_text", "ref": control_ref, "text": "revoked", **authority}, error=True)

# Global navigation is separately advertised on an untargeted navigation-node ref, never an inventory window_ref.
session = phone("session", targets=["android"], app_control=True)["session"]
nav_ref = "41234567-89ab-4def-8123-456789abcdef"
nav_report = {"items": [{"ref": nav_ref, "label": "System navigation", "actions": ["back", "home", "recents"]}]}
for navigation in ["back", "home", "recents"]:
    authority = share_controls("snapshot", "cross_app_snapshot", nav_report)
    call(two, "ui", {"action": "set_text", "ref": nav_ref, "text": "not a field", **authority}, error=True)
    issued = call(two, "ui", {"action": navigation, "ref": nav_ref, **authority})
    assert phone("poll", session=session)["request"] == {"action": navigation, "ref": nav_ref, "target": "android", "id": issued["id"]}
    phone("claim", session=session, id=issued["id"])
    phone("result", session=session, id=issued["id"], outcome="completed")
    call(two, "ui", {"action": navigation, "ref": nav_ref, **authority}, error=True)
phone("disconnect", session=session)

# Permanent withdrawal retires old visible work without changing non-UI authority.
for ui_action, claimed in [("snapshot", False), ("snapshot", True), ("browser_links", True)]:
    session = phone("session", targets=["android"], process_modes=["android"], app_control=True)["session"]
    before = call(one, "mode")
    selected = call(one, "cd", {"mode": "android", "path": "/"})
    phone("poll", session=session)
    phone("claim", session=session, id=selected["id"])
    phone("result", session=session, id=selected["id"], outcome="completed",
          file_result={"uid": 10238, "op": "cd", "status": "ok", "cwd": "/"})
    run = call(one, "exec", {"mode": "android", **command})
    phone("poll", session=session)
    phone("claim", session=session, id=run["id"])
    phone("result", session=session, id=run["id"], outcome="completed",
          process_result=output_frame(run["id"], 10238, running=True, output_closed=False, exit_code=None))
    old_refs = share_controls("browser_snapshot", "browser_controls", browser_report)
    ui_args = {"action": ui_action, "request_key": f"{before['request_scope']}.{before['request_time']}.{'a'*64}"}
    issued = call(one, "ui", ui_args)
    phone("poll", session=session)
    if claimed:
        phone("claim", session=session, id=issued["id"])
    post(device, "/phone/revoke_app_control", {"session": session}, "a", expected=401)
    phone("revoke_app_control", session="0" * 32, expected=401)
    phone("revoke_app_control", session=session, app_control=True, expected=400)
    assert phone("revoke_app_control", session=session) == {
        "app_control": False, "app_control_epoch": 1,
    }
    assert call(two, "ui", ui_args) == issued
    assert call(two, "job", {key: issued[key] for key in ("id", "receipt_proof")})["outcome"] == ("unknown" if claimed else "cancelled")
    phone("claim", session=session, id=issued["id"], expected=409)
    phone("result", session=session, id=issued["id"], outcome="unavailable", expected=409)
    phone("result", session=session, id=issued["id"], outcome="unknown" if claimed else "cancelled", expected=409)
    after = call(one, "mode")
    assert "app_control" not in after and after["request_scope"] == before["request_scope"]
    assert after["allowed_modes"] == before["allowed_modes"] and after["process_modes"] == before["process_modes"]
    call(one, "ui", {"action": "snapshot"}, error=True)
    call(two, "ui", {"action": "browser_click", "ref": button_ref, **old_refs}, error=True)
    for tool, args in [("read", {"path": "notes.txt", "ctx": selected["ctx"]}),
                       ("interact", {"op": "read", "cursor": 0, "run": run["run"]}),
                       ("ui", {"action": "browser_links"})]:
        fresh = call(two, tool, args)
        phone("revoke_app_control", session=session)
        assert phone("poll", session=session)["request"]["id"] == fresh["id"]
        cancel(two, {"id": fresh["id"]})
    phone("disconnect", session=session)

# Screen-off temporarily disables only a pairing that already admitted App control.
pairing = phone("session", targets=["android", "termux"], process_modes=["android"], app_control=True)
session = pairing["session"]
epoch = pairing["app_control_epoch"]
assert pairing["app_control"] is True and epoch == 1
before = call(one, "mode")
assert "app_control_epoch" not in before
selected = call(one, "cd", {"mode": "android", "path": "/"})
phone("poll", session=session)
phone("claim", session=session, id=selected["id"])
phone("result", session=session, id=selected["id"], outcome="completed",
      file_result={"uid": 10238, "op": "cd", "status": "ok", "cwd": "/"})
run = call(one, "exec", {"mode": "android", **command})
phone("poll", session=session)
phone("claim", session=session, id=run["id"])
phone("result", session=session, id=run["id"], outcome="completed",
      process_result=output_frame(run["id"], 10238, running=True, output_closed=False, exit_code=None))
phone("resume_app_control", session=session, app_control_epoch=epoch, expected=409)
for route in ("suspend_app_control", "resume_app_control"):
    post(device, "/phone/" + route, {"session": session, "app_control_epoch": epoch}, "a", expected=401)
    phone(route, session="0" * 32, app_control_epoch=epoch, expected=401)
    phone(route, session=session, expected=400)
    for malformed_epoch in (0, -1, 1 << 63, True, 1.0, "1"):
        phone(route, session=session, app_control_epoch=malformed_epoch, expected=400)
    phone(route, session=session, app_control_epoch=epoch, app_control=True, expected=400)

for ui_action, stage in [("snapshot", "queued"), ("browser_links", "polled"), ("snapshot", "claimed")]:
    old_refs = share_controls("browser_snapshot", "browser_controls", browser_report)
    ui_args = {"action": ui_action,
               "request_key": f"{before['request_scope']}.{before['request_time']}.{token_hex(32)}"}
    issued = call(one, "ui", ui_args)
    if stage != "queued":
        phone("poll", session=session)
    if stage == "claimed":
        phone("claim", session=session, id=issued["id"])
    if epoch > 1:
        # A previous suspend cannot withdraw a newly resumed epoch or its current job.
        phone("suspend_app_control", session=session, app_control_epoch=epoch - 2, expected=409)
    suspended = {"app_control": False, "app_control_epoch": epoch + 1}
    post(device, "/phone/suspend_app_control", {"session": session, "app_control_epoch": epoch}, "b", discard_reply=True)
    assert phone("suspend_app_control", session=session, app_control_epoch=epoch) == suspended
    phone("resume_app_control", session=session, app_control_epoch=epoch, expected=409)
    if epoch > 1:
        phone("resume_app_control", session=session, app_control_epoch=epoch - 1, expected=409)
    phone("suspend_app_control", session=session, app_control_epoch=epoch + 1, expected=409)
    assert phone("poll", session=session)["request"] is None
    assert call(two, "ui", ui_args) == issued
    terminal = "unknown" if stage == "claimed" else "cancelled"
    proof = {key: issued[key] for key in ("id", "receipt_proof")}
    assert call(two, "job", proof)["outcome"] == terminal
    phone("claim", session=session, id=issued["id"], expected=409)
    phone("result", session=session, id=issued["id"], outcome=terminal, expected=409)
    phone("result", session=session, id=old_refs["snapshot_id"], outcome="completed", browser_controls=browser_report, expected=409)
    assert call(one, "job", {"id": old_refs["snapshot_id"]})["outcome"] == "completed"
    for action in ("snapshot", "browser_links", "cdp_status", "open_termux", "show_controls"):
        call(one, "ui", {"action": action}, error=True)
    after = call(one, "mode")
    assert "app_control" not in after and after["request_scope"] == before["request_scope"]
    assert after["allowed_modes"] == before["allowed_modes"] and after["process_modes"] == before["process_modes"]
    for tool, args in [("read", {"path": "notes.txt", "ctx": selected["ctx"]}),
                       ("interact", {"op": "read", "cursor": 0, "run": run["run"]})]:
        shell_job = call(two, tool, args)
        assert phone("poll", session=session)["request"]["id"] == shell_job["id"]
        cancel(two, {"id": shell_job["id"]})

    resumed = {"app_control": True, "app_control_epoch": epoch + 2}
    post(device, "/phone/resume_app_control", {"session": session, "app_control_epoch": epoch + 1}, "b", discard_reply=True)
    assert phone("resume_app_control", session=session, app_control_epoch=epoch + 1) == resumed
    assert call(one, "mode")["app_control"] is True
    phone("suspend_app_control", session=session, app_control_epoch=epoch, expected=409)
    phone("claim", session=session, id=issued["id"], expected=409)
    phone("result", session=session, id=issued["id"], outcome="completed", expected=409)
    phone("result", session=session, id=old_refs["snapshot_id"], outcome="completed", browser_controls=browser_report, expected=409)
    assert call(two, "ui", ui_args) == issued and call(two, "job", proof)["outcome"] == terminal
    call(two, "ui", {"action": "browser_click", "ref": button_ref, **old_refs}, error=True)
    fresh_refs = share_controls("snapshot", "cross_app_snapshot", app_report)
    fresh = call(two, "ui", {**text_action, **fresh_refs})
    assert phone("poll", session=session)["request"]["id"] == fresh["id"]
    phone("claim", session=session, id=fresh["id"])
    phone("result", session=session, id=fresh["id"], outcome="completed")
    epoch += 2

# Permanent revoke and Stop also win if a resume request arrives afterward.
assert phone("suspend_app_control", session=session, app_control_epoch=epoch)["app_control"] is False
assert phone("revoke_app_control", session=session) == {
    "app_control": False, "app_control_epoch": epoch + 1,
}
phone("resume_app_control", session=session, app_control_epoch=epoch + 1, expected=409)
phone("suspend_app_control", session=session, app_control_epoch=epoch, expected=409)
assert "app_control" not in call(one, "mode")
phone("disconnect", session=session)
for resume_first in (False, True):
    stopped_pairing = phone("session", targets=["android"], app_control=True)
    stopped_session = stopped_pairing["session"]
    sleeping = phone("suspend_app_control", session=stopped_session, app_control_epoch=stopped_pairing["app_control_epoch"])
    if resume_first:
        assert phone("resume_app_control", session=stopped_session, app_control_epoch=sleeping["app_control_epoch"])["app_control"] is True
    phone("disconnect", session=stopped_session)
    phone("resume_app_control", session=stopped_session, app_control_epoch=sleeping["app_control_epoch"], expected=401)
    assert call(one, "mode") == {"connected": False, "allowed_modes": [], "user_requests_supported": False}
unadmitted = phone("session", targets=["android"], app_control=False)
session = unadmitted["session"]
assert unadmitted["app_control"] is False and "app_control_epoch" not in unadmitted
phone("resume_app_control", session=stopped_session, app_control_epoch=sleeping["app_control_epoch"], expected=401)
phone("resume_app_control", session=session, app_control_epoch=sleeping["app_control_epoch"], expected=409)
phone("suspend_app_control", session=session, app_control_epoch=1, expected=409)
assert "app_control" not in call(one, "mode")
phone("disconnect", session=session)

# Recovered prior authorization can open dormant while the OS service rebinds.
phone("session", targets=["android"], app_control_suspended=True, expected=400)
phone("session", targets=["android"], app_control=False, app_control_suspended=True, expected=400)
phone("session", targets=["termux"], app_control=True, app_control_suspended=True, expected=400)
for invalid in (None, 1, "true"):
    phone("session", targets=["android"], app_control=True, app_control_suspended=invalid, expected=400)
post(device, "/phone/session", {"targets": ["android"], "app_control": True, "app_control_suspended": True}, "a", expected=401)
assert call(one, "mode") == {"connected": False, "allowed_modes": [], "user_requests_supported": False}
pairing = phone("session", targets=["android"], app_control=True, app_control_suspended=True)
session = pairing["session"]
assert pairing["app_control"] is False and pairing["app_control_epoch"] == 1
before = call(one, "mode")
assert "app_control" not in before
call(one, "ui", {"action": "snapshot"}, error=True)
call(one, "ui", {"action": "browser_open", "url": "https://fixture.example"}, error=True)
phone("suspend_app_control", session=session, app_control_epoch=1, expected=409)
selected = call(one, "cd", {"mode": "android", "path": "/"})
assert phone("poll", session=session)["request"]["id"] == selected["id"]
phone("claim", session=session, id=selected["id"])
phone("result", session=session, id=selected["id"], outcome="completed",
      file_result={"uid": 10238, "op": "cd", "status": "ok", "cwd": "/"})
resumed = {"app_control": True, "app_control_epoch": 2}
assert phone("resume_app_control", session=session, app_control_epoch=1) == resumed
assert phone("resume_app_control", session=session, app_control_epoch=1) == resumed
after = call(one, "mode")
assert after["app_control"] is True and after["request_scope"] == before["request_scope"]
relative = call(two, "read", {"path": "notes.txt", "ctx": selected["ctx"]})
assert phone("poll", session=session)["request"]["id"] == relative["id"]
cancel(two, {"id": relative["id"]})
share_controls("snapshot", "cross_app_snapshot", app_report)
phone("disconnect", session=session)

# A lost submission reply is recovered through a fresh MCP session without starting another process.
session = phone("session", targets=["android"], process_modes=["android"])["session"]
metadata = call(one, "mode")
scope, issued_at = metadata["request_scope"], metadata["request_time"]
assert isinstance(issued_at, int) and len(scope) == 32 and scope != session


def request_key(timestamp=issued_at):
    return ".".join((scope, str(timestamp), token_hex(32)))


agent = "/root/council_state-4"
for invalid_agent in (None, False, "", " padded", "padded ", "bad\nlabel", "bad\u202elabel", "x" * 65):
    call(one, "exec", {**command, "mode": "android", "agent": invalid_agent}, error=True)
assert call(one, "exec", {**command, "mode": "root", "agent": "root"}, error=True) == "Target is not enabled for this phone session"
assert phone("poll", session=session)["request"] is None

key = request_key()
args = {**command, "mode": "android", "agent": agent, "request_key": key, "cancel_continuation": True}
post(mcp, "/mcp", {"jsonrpc": "2.0", "id": 11000, "method": "tools/call", "params": {
    "name": "exec", "arguments": args,
}}, "a", one, discard_reply=True)
queued = phone("poll", session=session)["request"]
expected = process_start(command, "android", queued["id"])
expected["process"]["agent"] = agent
assert queued == expected
new_client = connect()
assert call(new_client, "job", {"id": queued["id"]}, error=True) == "Unknown request"
recovered = call(new_client, "exec", dict(reversed(list(args.items()))))
assert recovered["id"] == queued["id"] and recovered["outcome"] == "queued"
assert set(recovered) == {"id", "outcome", "run", "receipt_proof", "cancel_proof"}
assert call(new_client, "exec", args) == recovered
assert call(new_client, "exec", {**args, "argv": ["different"]}, error=True) == "Request key was used with different arguments or tool"
assert call(new_client, "exec", {**args, "agent": "Other Agent"}, error=True) == "Request key was used with different arguments or tool"
assert call(new_client, "exec", {**args, "cancel_continuation": False}, error=True) == "Request key was used with different arguments or tool"
call(new_client, "cd", {"mode": "android", "path": "/", "request_key": key}, error=True)
phone("claim", session=session, id=queued["id"])
frame = output_frame(queued["id"], 10238, running=True, output_closed=False, exit_code=None)
phone("result", session=session, id=queued["id"], outcome="completed", process_result=frame)
assert call(new_client, "exec", args) == recovered
assert call(new_client, "job", {"id": recovered["id"], "receipt_proof": recovered["receipt_proof"]}) == {
    "id": queued["id"], "outcome": "completed", "process_result": frame,
}
assert phone("poll", session=session)["request"] is None
assert "request_key" not in call(new_client, "mode")

other = call(new_client, "exec", {**command, "mode": "android", "agent": "Other Agent"})
assert call(one, "job", {"id": other["id"]}, error=True) == "Unknown request"
expected_other = process_start(command, "android", other["id"])
expected_other["process"]["agent"] = "Other Agent"
assert phone("poll", session=session)["request"] == expected_other
assert cancel(new_client, {"id": other["id"]})["outcome"] == "cancelled"
assert phone("poll", session=session)["request"] is None

for tool, parameters in (
    ("cd", {"mode": "android", "path": "/"}),
    ("interact", {"run": recovered["run"], "op": "read", "cursor": 0}),
    ("read", {**read, "mode": "android"}),
    ("write", {**write, "mode": "android"}),
    ("patch", {**patch, "mode": "android"}),
    ("ui", {"action": "show_controls"}),
):
    parameters = {**parameters, "request_key": request_key(), "cancel_continuation": True}
    original = call(one, tool, parameters)
    assert call(new_client, tool, parameters) == original
    if tool == "read":
        assert call(new_client, "write", {**write, "mode": "android", "request_key": parameters["request_key"]},
                    error=True) == "Request key was used with different arguments or tool"
    pending = phone("poll", session=session)["request"]
    assert pending["id"] == original["id"] and parameters["request_key"] not in json.dumps(pending)
    assert cancel(new_client, {field: original[field] for field in ("id", "cancel_proof")})["outcome"] == "cancelled"
    assert call(new_client, tool, parameters) == original
    assert phone("poll", session=session)["request"] is None

for stamp in (issued_at - 300, issued_at + 60):
    assert call(new_client, "exec", {**args, "request_key": request_key(stamp)}, error=True) == "Request key has expired or is from the future"
assert phone("poll", session=session)["request"] is None
phone("disconnect", session=session)
assert "request_scope" not in call(new_client, "mode")
call(new_client, "exec", args, error=True)
session = phone("session", targets=["android"], process_modes=["android"])["session"]
assert call(new_client, "mode")["request_scope"] != scope
assert call(new_client, "exec", args, error=True) == "Request key belongs to another phone pairing"
assert phone("poll", session=session)["request"] is None
phone("disconnect", session=session)

# Device-side recovery may retry polls and exact results, never an ambiguous claim.
session = phone("session", targets=["android"], process_modes=["android"])["session"]
recovery_command = {"executable": "/system/bin/sh", "argv": ["-c", "echo synthetic"], "cwd": "/"}
lost_claim = call(one, "exec", {**recovery_command, "mode": "android"})
post(device, "/phone/poll", {"session": session}, "b", discard_reply=True)
offer = phone("poll", session=session)["request"]
assert offer["id"] == lost_claim["id"]
assert phone("poll", session=session)["request"] == offer
post(device, "/phone/claim", {"session": session, "id": lost_claim["id"]}, "b", discard_reply=True)
phone("claim", session=session, id=lost_claim["id"], expected=409)
# No dispatch acknowledgement reached the app; authenticated cancellation settles the claim.
cancel_receipt = {"session": session, "id": lost_claim["id"], "outcome": "cancelled",
                  "process_generation": offer["process_generation"]}
post(device, "/phone/result", cancel_receipt, "b", discard_reply=True)
phone("result", **cancel_receipt)
assert call(one, "job", {"id": lost_claim["id"]})["outcome"] == "cancelled"
assert phone("poll", session=session)["request"] is None

lost_result = call(one, "exec", {**recovery_command, "mode": "android"})
offer = phone("poll", session=session)["request"]
assert offer["id"] == lost_result["id"]
phone("claim", session=session, id=lost_result["id"])
frame = output_frame(lost_result["id"], 10238, text="one execution")
receipt = {"session": session, "id": lost_result["id"], "outcome": "completed",
           "process_generation": offer["process_generation"], "process_result": frame}
post(device, "/phone/result", receipt, "b", discard_reply=True)
phone("result", **receipt)
changed = {**receipt, "process_result": output_frame(lost_result["id"], 10238, text="different result")}
phone("result", **changed, expected=409)
post(device, "/phone/result", receipt, "a", expected=401)
assert call(one, "job", {"id": lost_result["id"]})["process_result"] == frame
assert phone("poll", session=session)["request"] is None
phone("disconnect", session=session)

# Termux I/O diagnostics cross only the authenticated result and receipt routes.
session = phone("session", targets=["termux"], process_modes=["termux"])["session"]


def claimed_termux_read():
    started = begin(mode="termux")
    assert phone("poll", session=session)["request"]["id"] == started["id"]
    phone("claim", session=session, id=started["id"])
    frame = output_frame(started["id"], 10533, running=True, output_closed=False, exit_code=None)
    phone("result", session=session, id=started["id"], outcome="completed", process_result=frame)
    read = interact(one, started, "read", cursor=0, receipt_continuation=True)
    assert phone("poll", session=session)["request"]["id"] == read["id"]
    phone("claim", session=session, id=read["id"])
    return started, read


pending_run, pending_read = claimed_termux_read()
pending_result = {"runner_id": pending_run["id"], "uid": 10533, "type": "error", "error": "read_pending"}
phone("result", session=session, id=pending_read["id"], outcome="completed", process_result=pending_result)
assert call(one, "job", {"id": pending_read["id"]}) == {
    "id": pending_read["id"], "outcome": "completed", "process_result": pending_result,
}
resumed = interact(one, pending_run, "read", cursor=0, receipt_continuation=True)
assert phone("poll", session=session)["request"]["id"] == resumed["id"]
phone("claim", session=session, id=resumed["id"])
resumed_result = output_frame(pending_run["id"], 10533, text="actual", type="read", running=True,
                              output_closed=False, exit_code=None)
phone("result", session=session, id=resumed["id"], outcome="completed", process_result=resumed_result)
assert call(one, "job", {"id": resumed["id"]})["process_result"] == resumed_result

_, errored = claimed_termux_read()
_, retired = claimed_termux_read()
diagnostic = {"source": "phone", "phase": "read_header", "cause": "deadline", "elapsed_ms": 2000}
report = {"session": session, "id": errored["id"], "outcome": "unknown",
          "process_generation": 0, "process_io_failure": diagnostic}
post(device, "/phone/result", report, "a", expected=401)
phone("result", **{**report, "process_io_failure": {"source": "generation_advanced"}}, expected=400)
phone("result", **{**report, "process_io_failure": {**diagnostic, "extra": True}}, expected=400)
post(device, "/phone/result", report, "b", discard_reply=True)
phone("result", **report)
phone("result", **{**report, "process_io_failure": {**diagnostic, "elapsed_ms": 1999}}, expected=409)
phone("result", **{key: value for key, value in report.items() if key != "process_io_failure"}, expected=409)
call(two, "job", {"id": errored["id"]}, error=True)
call(two, "job", {"id": errored["id"], "receipt_proof": "f" * 64}, error=True)
assert call(two, "job", {"id": errored["id"], "receipt_proof": errored["receipt_proof"]}) == {
    "id": errored["id"], "outcome": "unknown", "process_io_failure": diagnostic,
}
assert phone("poll", session=session, process_generation=1)["request"] is None
phone("result", **{**report, "id": retired["id"]}, expected=409)
assert call(one, "job", {"id": retired["id"]}) == {
    "id": retired["id"], "outcome": "unknown", "process_io_failure": {"source": "generation_advanced"},
}
phone("disconnect", session=session)
