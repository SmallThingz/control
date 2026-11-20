"""Exercise real HTTP endpoints on ephemeral listeners owned by the Rust test."""
import json
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPConnection
from threading import Barrier

mcp, device = sys.argv[1:]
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
    rpc("notifications/initialized", {}, sid, True)
    return sid


def call(session, tool, args=None, error=False):
    result = rpc("tools/call", {"name": tool, "arguments": args or {}}, session)[0]["result"]
    is_error = bool(result.get("isError"))
    assert error is None or is_error == error, result
    text = result["content"][0]["text"]
    return text if is_error else json.loads(text)


def phone(route, **fields):
    expected = fields.pop("expected", 200)
    return post(device, "/phone/" + route, fields, "b", expected=expected)[0]


post(device, "/phone/session", {}, "a", expected=401)
post(mcp, "/mcp", {}, "b", expected=401)
one, two = connect(), connect()
tools = {tool["name"]: tool for tool in rpc("tools/list", {}, one)[0]["result"]["tools"]}
assert set(tools) == {"status", "mode", "exec", "select", "invoke", "android_cua", "cancel", "request_status"}
assert set(tools["exec"]["inputSchema"]["required"]) == {"mode", "executable", "argv", "cwd"}
assert tools["invoke"]["inputSchema"]["properties"]["receipt_continuation"]["type"] == "boolean"
assert "receipt_proof" in tools["request_status"]["inputSchema"]["properties"]
assert "receipt_proof" not in tools["cancel"]["inputSchema"]["properties"]
assert "cancel_proof" not in tools["request_status"]["inputSchema"]["properties"]
assert tools["cancel"]["inputSchema"]["properties"]["cancel_proof"]["pattern"] == "^[0-9a-f]{64}$"
for name in ("exec", "invoke", "android_cua"):
    assert tools[name]["inputSchema"]["properties"]["cancel_continuation"]["type"] == "boolean"
assert "receipt_continuation" not in tools["android_cua"]["inputSchema"]["properties"]
for name, tool in tools.items():
    annotations = tool.get("annotations", {})
    assert annotations.get("readOnlyHint", False) == (name in {"status", "request_status"})
    assert annotations.get("idempotentHint", False) == (name in {"status", "request_status"})
call(one, "android_cua", {"action": "status"}, error=True)
assert call(one, "status") == {"target": "termux", "connected": False, "allowed_targets": []}
call(one, "invoke", {"action": "open_termux"}, error=True)
pairing = phone("session")
assert pairing["workspace_unknown"] is True
assert pairing["root_shell"] is True
session = pairing["session"]
phone("session", expected=409)
call(one, "select", {"target": "android"})
assert call(one, "android_cua", {"action": "status"}) == {"target": "android", "connected": True}
# Flat execution uses the explicit mode even when a different default was selected.
assert call(one, "mode", {"mode":"termux"}) == {"mode":"termux"}
assert call(one, "status")["target"] == "termux"
call(one, "mode", {"mode":"root"}, error=True)
command = {"executable":"/system/bin/id", "argv":["-u"], "cwd":"/"}
call(one,"exec",command,error=True)
call(one,"exec",dict(command,mode="root"),error=True)
call(one,"exec",dict(command,mode="android",unexpected=True),error=True)
call(one, "exec", dict(command, mode="android", cancel_continuation="yes"), error=True)
job = call(one,"exec",dict(command,mode="android",receipt_continuation=True,cancel_continuation=True))
portable_exec = {"id": job["id"], "receipt_proof": job["receipt_proof"]}
portable_cancel = {"id": job["id"], "cancel_proof": job["cancel_proof"]}
assert len(job["cancel_proof"]) == 64 and job["cancel_proof"] != job["receipt_proof"]
assert call(two, "request_status", portable_exec) == {"id": job["id"], "outcome": "queued"}
call(two, "request_status", {**portable_exec, "receipt_proof": "0" * 64}, error=True)
assert call(two, "request_status", {**portable_exec, "receipt_proof": job["cancel_proof"]}, error=True) == "Unknown request"
post(mcp, "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                  "params": {"name": "cancel", "arguments": portable_cancel}}, "c", two, expected=401)
assert phone("poll",session=session)["request"] == {"action":"shell_exec", "id":job["id"], "target":"android", "command":command}
phone("claim",session=session,id=job["id"])
late_shizuku = {"session": session, "targets": ["shizuku"]}
post(device, "/phone/targets", late_shizuku, "a", expected=401)
phone("targets", session=session, targets=["shizuku", "shizuku"], expected=400)
assert call(one, "status")["allowed_targets"] == ["termux", "android"]
post(device, "/phone/targets", late_shizuku, "b", discard_reply=True)
assert phone("targets", **late_shizuku) == {"session": session, "targets": ["termux", "android", "shizuku"]}
assert call(one, "status")["target"] == "termux"
assert call(two, "request_status", portable_exec) == {"id": job["id"], "outcome": "claimed"}
shell_receipt = {"uid":10238,"exit_code":0,"output":"10238\n","truncated":False}
assert call(two, "cancel", portable_cancel, error=True) == "Action already claimed; await outcome"
assert call(two, "request_status", portable_exec)["outcome"] == "claimed"
phone("result",session=session,id=job["id"],outcome="completed",shell_result=shell_receipt)
assert call(one,"request_status",{"id":job["id"]})["shell_result"] == shell_receipt
assert call(two, "request_status", portable_exec)["shell_result"] == shell_receipt
late_job = call(one, "exec", dict(command, mode="shizuku"))["id"]
assert phone("poll", session=session)["request"] == {
    "action": "shell_exec", "id": late_job, "target": "shizuku", "command": command,
}
assert call(one, "cancel", {"id": late_job})["outcome"] == "cancelled"
call(one, "select", {"target": "android"})
assert call(two, "cancel", portable_cancel) == {"id": job["id"], "outcome": "completed"}
# A one-call client can use the Android-specific tool even with Termux enabled.
assert call(two, "status")["target"] == "termux"
probe = call(two, "invoke", {"action": "execution_status"})["id"]
assert phone("poll", session=session)["request"] == {"action":"execution_status", "id":probe, "target":"android"}
assert call(two, "cancel", {"id":probe})["outcome"] == "cancelled"
assert call(two, "status")["target"] == "termux"
call(two, "invoke", {"action": "shell_identity"}, error=True)
explicit_termux = connect()
call(explicit_termux, "mode", {"mode": "termux"})
call(explicit_termux, "invoke", {"action": "execution_status"}, error=True)
assert phone("poll", session=session)["request"] is None
assert call(two, "android_cua", {"action": "status"}) == {"target": "android", "connected": True}
android_request = call(two, "android_cua", {"action": "browser_reload", "cancel_continuation": True})
cancel_android = {"id": android_request["id"], "cancel_proof": android_request["cancel_proof"]}
wrong_cancel = ("a" if cancel_android["cancel_proof"][0] != "a" else "b") + cancel_android["cancel_proof"][1:]
assert call(one, "cancel", {"id": android_request["id"]}, error=True) == "Unknown request"
assert call(one, "cancel", {**cancel_android, "cancel_proof": wrong_cancel}, error=True) == "Unknown request"
assert call(one, "cancel", {**cancel_android, "cancel_proof": portable_cancel["cancel_proof"]}, error=True) == "Unknown request"
assert call(two, "request_status", {"id": android_request["id"]})["outcome"] == "queued"
for _ in range(2):
    assert call(one, "cancel", cancel_android) == {"id": android_request["id"], "outcome": "cancelled"}
assert phone("poll", session=session)["request"] is None
phone("claim", session=session, id=android_request["id"], expected=409)
assert call(two, "status")["target"] == "termux"
call(one, "android_cua", {"action": "workspace_status"}, error=True)
assert call(two, "status")["target"] == "termux"
for args in [{"action": "workspace_status"}, {"action": "browser_open", "url": "file:///etc/passwd"}, {"action": "show_controls", "script": "invalid"}]:
    call(one, "invoke", args, error=True)
legacy_job = call(one, "invoke", {"action": "show_controls"})
assert set(legacy_job) == {"id", "outcome"}
job = legacy_job["id"]
call(two, "cancel", {"id": job}, error=True)
assert phone("poll", session=session)["request"]["id"] == job
assert call(one, "cancel", {"id": job})["outcome"] == "cancelled"
phone("claim", session=session, id=job, expected=409)
assert phone("poll", session=session) == {"request": None}

# Start a phone claim and a reconnecting client's cancellation of the same pending ID together.
race = call(one, "invoke", {"action": "browser_reload", "cancel_continuation": True})
assert phone("poll", session=session)["request"]["id"] == race["id"]
start = Barrier(2, timeout=10)


def claim_pending():
    start.wait()
    return phone("claim", session=session, id=race["id"], expected=(200, 409))


def cancel_pending():
    start.wait()
    return call(two, "cancel", {"id": race["id"], "cancel_proof": race["cancel_proof"]}, error=None)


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
job = call(one, "android_cua", args)["id"]
assert phone("poll", session=session)["request"] == {**args, "id": job, "target": "android"}
phone("result", session=session, id=job, outcome="completed", expected=409)
time.sleep(0.03)
claim = phone("claim", session=session, id=job)
assert claim["ok"] and 0 < claim["remaining_ms"] <= 119970, claim
call(one, "cancel", {"id": job}, error=True)
phone("claim", session=session, id=job, expected=409)
for _ in range(2):
    phone("result", session=session, id=job, outcome="completed")
assert call(one, "request_status", {"id": job})["outcome"] == "completed"
shell = {"action": "shell_exec", "command": {
    "executable": "/system/bin/printf", "argv": ["%s\n", "fixture with spaces", ""], "cwd": "/data/local/tmp"
}}
call(one, "android_cua", shell, error=True)
call(one, "invoke", {"action": "shell_exec", "command": {**shell["command"], "cwd": "relative"}}, error=True)
job = call(one, "invoke", shell)["id"]
assert phone("poll", session=session)["request"] == {**shell, "id": job, "target": "android"}
phone("claim", session=session, id=job)
phone("result", session=session, id=job, outcome="completed", expected=400)
observation = {"uid": 10123, "exit_code": 2, "output": "fixture with spaces\n", "truncated": False}
phone("result", session=session, id=job, outcome="completed", shell_result={**observation, "uid": 0}, expected=400)
phone("result", session=session, id=job, outcome="completed", shell_result=observation)
assert call(one, "request_status", {"id": job})["shell_result"] == observation
job = call(one, "invoke", shell)["id"]
phone("poll", session=session)
phone("claim", session=session, id=job)
phone("result", session=session, id=job, outcome="unknown")
assert call(one, "request_status", {"id": job})["outcome"] == "unknown"
phone("result", session=session, id=job, outcome="completed", shell_result=observation, expected=409)
ref = "01234567-89ab-4def-8123-456789abcdef"
follow = {"action": "browser_follow", "ref": ref}
call(one, "invoke", follow, error=True)
call(one, "invoke", {"action": "browser_links", "receipt_continuation": "yes"}, error=True)
call(one, "android_cua", {"action": "browser_links", "receipt_continuation": True}, error=True)
issued = call(one, "invoke", {"action": "browser_links", "receipt_continuation": True})
job, proof = issued["id"], issued["receipt_proof"]
assert len(proof) == 64 and all(char in "0123456789abcdef" for char in proof)
portable = {"id": job, "receipt_proof": proof}
assert call(two, "request_status", {"id": job}, error=True) == "Unknown request"
assert call(two, "request_status", {**portable, "id": legacy_job["id"]}, error=True) == "Unknown request"
wrong_proof = ("a" if proof[0] != "a" else "b") + proof[1:]
assert call(two, "request_status", {**portable, "receipt_proof": wrong_proof}, error=True) == "Unknown request"
post(mcp, "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                  "params": {"name": "request_status", "arguments": portable}}, "c", two, expected=401)
call(two, "cancel", portable, error=True)
assert call(two, "cancel", {"id": job, "cancel_proof": proof}, error=True) == "Unknown request"
assert call(two, "cancel", {"id": job}, error=True) == "Unknown request"
assert call(two, "request_status", portable) == {"id": job, "outcome": "queued"}
assert call(two, "status")["target"] == "termux"
assert phone("poll", session=session)["request"] == {"action": "browser_links", "id": job, "target": "android"}
phone("claim", session=session, id=job)
snapshot = {"origin": "https://example.org", "can_go_back": True, "can_go_forward": False,
            "ad_blocking": True, "links": [{"ref": ref, "label": "About"}]}
for invalid in [{**snapshot, "origin": "https://example.org/private?secret"},
                {**snapshot, "password": "invalid"}, {**snapshot, "links": snapshot["links"] * 13}]:
    phone("result", session=session, id=job, outcome="completed", snapshot=invalid, expected=400)
phone("result", session=session, id=job, outcome="completed", snapshot=snapshot)
receipt = {"id": job, "outcome": "completed", "snapshot": snapshot}
assert call(one, "request_status", {"id": job}) == receipt
assert call(two, "request_status", portable) == receipt
call(two, "select", {"target": "android"})
call(two, "invoke", follow, error=True)
call(two, "select", {"target": "termux"})
job = call(one, "invoke", follow)["id"]
assert phone("poll", session=session)["request"]["ref"] == ref
phone("claim", session=session, id=job)
phone("result", session=session, id=job, outcome="unavailable")
call(one, "invoke", follow, error=True)
job = call(two, "invoke", {"action": "workspace_status"})["id"]
phone("poll", session=session)
phone("claim", session=session, id=job)
phone("result", session=session, id=job, outcome="completed")
assert call(two, "request_status", {"id": job})["working_directory"] == "/data/data/com.termux/files/home"
job = call(two, "invoke", {"action": "workspace_status"})["id"]
phone("poll", session=session)
phone("result", session=session, id=job, outcome="unknown", expected=409)
phone("claim", session=session, id=job)
phone("result", session=session, id=job, outcome="unknown")
phone("result", session=session, id=job, outcome="unknown")
assert call(two, "request_status", {"id": job}) == {"id": job, "outcome": "unknown"}
phone("result", session=session, id=job, outcome="completed", expected=409)
job = call(two, "invoke", {"action": "open_termux"})["id"]
phone("poll", session=session)
phone("claim", session=session, id=job)
phone("disconnect", session=session)
assert call(two, "request_status", {"id": job})["outcome"] == "unknown"
phone("poll", session=session, expected=401)
phone("targets", **late_shizuku, expected=401)
assert not call(one, "status")["connected"]
assert call(two, "request_status", portable, error=True) == "Unknown request"
assert call(two, "cancel", portable_cancel, error=True) == "Unknown request"
assert call(one, "request_status", {"id": portable["id"]}) == receipt

for invalid in [[], ["android", "android"], ["unknown"], ["root", "root"]]:
    phone("session", targets=invalid, expected=400)
before_pair = connect()
session = phone("session", targets=["android"])["session"]
assert call(two, "cancel", portable_cancel, error=True) == "Unknown request"
after_pair = connect()
unused_client = connect()
for client in (before_pair, after_pair):
    assert call(client, "status") == {"connected": True, "target": "android", "allowed_targets": ["android"]}
    job = call(client, "invoke", {"action":"shell_identity"})["id"]
    assert phone("poll", session=session)["request"]["target"] == "android"
    assert call(client,"cancel",{"id":job})["outcome"] == "cancelled"
assert call(one, "status") == {"connected": True, "target": None, "allowed_targets": ["android"]}
call(one,"invoke",{"action":"shell_identity"},error=True)
call(two, "select", {"target":"shizuku"}, error=True)
call(two, "invoke", {"action":"open_termux"}, error=True)
phone("disconnect", session=session)
session = phone("session", targets=["shizuku"])["session"]
assert call(connect(), "status")["target"] == "shizuku"
assert call(after_pair,"status")["target"] is None
assert call(unused_client,"status")["target"] is None
call(after_pair,"invoke",{"action":"shell_identity"},error=True)
assert phone("poll",session=session)["request"] is None
phone("disconnect",session=session)
session = phone("session", targets=["shizuku", "android"])["session"]
assert call(connect(), "status")["target"] == "android"
call(one,"select",{"target":"android"})


def approved(action):
    job = call(one, "invoke", {"action":action})["id"]
    assert phone("poll", session=session)["request"]["action"] == action
    phone("claim", session=session, id=job)
    return job


execution = {"app_uid":10123,"su_visible":True,"shizuku_state":"permission_required",
             "termux_installed":True,"termux_permitted":False}
job = approved("execution_status")
phone("result", session=session, id=job, outcome="completed", expected=400)
phone("result", session=session, id=job, outcome="completed", execution={**execution,"root_granted":True}, expected=400)
phone("result", session=session, id=job, outcome="completed", execution=execution)
assert call(one, "request_status", {"id":job})["execution"] == execution
job = approved("cdp_status")
detail = {"adapter":"rc_webview","enabled":False,"ready":False}
phone("result", session=session, id=job, outcome="completed", detail={**detail,"ready":True}, expected=400)
phone("result", session=session, id=job, outcome="completed", detail=detail)
assert call(one, "request_status", {"id":job})["detail"] == detail
for args in [{"action":"cdp_open","port":9222,"url":"https://example.org/"},
             {"action":"cdp_open","url":"ws://localhost/"}, {"action":"shell_identity","command":"any"}]:
    call(one,"invoke",args,error=True)
for action in ["cdp_open", "cdp_back", "cdp_forward", "cdp_reload"]:
    args = {"action":action}
    if action == "cdp_open":
        args["url"] = "https://example.org/"
    job = call(one,"android_cua",args)["id"]
    assert phone("poll",session=session)["request"] == {**args,"target":"android","id":job}
    phone("claim",session=session,id=job)
    phone("result",session=session,id=job,outcome="unavailable")
    assert call(one,"request_status",{"id":job})["outcome"] == "unavailable"
for target, workspace, uid in [
    ("android", "app_files", 10123),
    ("shizuku", "filesystem_root", 2000),
    ("shizuku", "filesystem_root", 0),
]:
    call(one,"select",{"target":target})
    job = approved("shell_identity")
    identity = {"uid": uid, "workspace": workspace, "workspace_verified": True}
    phone("result",session=session,id=job,outcome="completed", identity={**identity,"workspace":"arbitrary"},expected=400)
    phone("result",session=session,id=job,outcome="completed", identity=identity)
    assert call(one,"request_status",{"id":job})["identity"] == identity
call(one,"invoke",{"action":"cdp_open","url":"https://example.org/"},error=True)
shizuku_command = {"action": "shell_exec", "command": command}
for uid in (2000, 0):
    job = call(one, "invoke", shizuku_command)["id"]
    assert phone("poll", session=session)["request"] == {**shizuku_command, "target": "shizuku", "id": job}
    phone("claim", session=session, id=job)
    shizuku_observation = {"uid": uid, "exit_code": 0, "output": f"{uid}\n", "truncated": False}
    for invalid_uid in (1000, 10001):
        phone("result", session=session, id=job, outcome="completed",
              shell_result={**shizuku_observation, "uid": invalid_uid}, expected=400)
    phone("result", session=session, id=job, outcome="completed", shell_result=shizuku_observation)
    assert call(one, "request_status", {"id": job}) == {
        "id": job, "outcome": "completed", "shell_result": shizuku_observation,
    }
call(one, "android_cua", {"action": "status", "target": "shizuku"}, error=True)
assert call(one, "android_cua", {"action": "status", "target": "android"})["target"] == "android"
assert call(one, "status")["target"] == "shizuku"
fresh = connect()
assert call(fresh, "status")["target"] == "android"
call(fresh, "invoke", {**shell, "target": "termux"}, error=True)
call(fresh, "invoke", {**shell, "target": True}, error=True)
job = call(fresh, "invoke", {**shell, "target": "shizuku"})["id"]
assert phone("poll", session=session)["request"] == {**shell, "target": "shizuku", "id": job}
assert call(fresh, "status")["target"] == "android"
assert call(fresh, "cancel", {"id": job})["outcome"] == "cancelled"
phone("disconnect", session=session)

session = phone("session", targets=["root"])["session"]
root_client = connect()
assert call(root_client, "status")["target"] == "root"
for action in ["show_controls", "execution_status", "workspace_status", "snapshot"]:
    call(root_client, "invoke", {"action": action}, error=True)
job = call(root_client, "invoke", {"action": "shell_identity"})["id"]
phone("poll", session=session)
phone("claim", session=session, id=job)
identity = {"uid": 0, "workspace": "filesystem_root", "workspace_verified": True}
for invalid in [{**identity, "uid": 2000}, {**identity, "workspace": "app_files"}]:
    phone("result", session=session, id=job, outcome="completed", identity=invalid, expected=400)
phone("result", session=session, id=job, outcome="completed", identity=identity)
job = call(root_client, "invoke", shell)["id"]
phone("poll", session=session)
phone("claim", session=session, id=job)
observation = {"uid": 0, "exit_code": 0, "output": "0\n", "truncated": False}
phone("result", session=session, id=job, outcome="completed", shell_result={**observation, "uid": 2000}, expected=400)
phone("result", session=session, id=job, outcome="completed", shell_result=observation)
assert call(root_client, "request_status", {"id": job})["shell_result"] == observation
phone("disconnect", session=session)

phone("session", targets=["termux"], app_control=True, expected=400)
phone("session", targets=["android"], app_control="true", expected=400)
phone("session", targets=["android"], cross_app_package="app.example.controls", expected=400)
scope = phone("session", targets=["android", "termux"], app_control=True)
assert scope["app_control"] is True
session = scope["session"]
call(two, "android_cua", {"action": "status"}, error=True)
for client in (one, two):
    call(client, "select", {"target": "android"})
assert call(one, "android_cua", {"action": "status"}) == {
    "connected": True, "target": "android", "app_control": True
}
call(one, "invoke", {"action": "snapshot"}, error=True)
ordinary = call(one, "invoke", shell)["id"]
phone("poll", session=session)
phone("claim", session=session, id=ordinary)
phone("result", session=session, id=ordinary, outcome="unavailable")
ordinary = call(one, "android_cua", {"action": "browser_reload"})["id"]
phone("poll", session=session)
phone("claim", session=session, id=ordinary)
phone("result", session=session, id=ordinary, outcome="completed")
action = {"action": "snapshot"}
job = call(one, "android_cua", action)["id"]
assert phone("poll", session=session)["request"] == {**action, "id": job, "target": "android"}
phone("claim", session=session, id=job)
item = {"ref": ref, "label": "Open fixture", "actions": ["click"]}
phone("result", session=session, id=job, outcome="completed", cross_app_snapshot={"items": [item, item]}, expected=400)
snapshot = {"items": [item]}
phone("result", session=session, id=job, outcome="completed", cross_app_snapshot=snapshot)
assert call(one, "request_status", {"id": job})["cross_app_snapshot"] == snapshot
click = {"action": "click", "ref": ref}
call(two, "android_cua", click, error=True)
call(one, "android_cua", {"action": "scroll_forward", "ref": ref}, error=True)
job = call(one, "android_cua", click)["id"]
phone("poll", session=session)
phone("claim", session=session, id=job)
phone("result", session=session, id=job, outcome="unknown")
assert call(one, "request_status", {"id": job})["outcome"] == "unknown"
call(one, "android_cua", click, error=True)
phone("disconnect", session=session)

# Recreating the pairing does not make an original proof valid again.
session = phone("session", targets=["android"])["session"]
call(one, "select", {"target": "android"})
assert call(two, "request_status", portable, error=True) == "Unknown request"
assert call(one, "request_status", {"id": portable["id"]}) == receipt

# Simulate an interrupted caller after the server accepts the request. It never reads the response body.
post(mcp, "/mcp", {"jsonrpc": "2.0", "id": 10000, "method": "tools/call", "params": {
    "name": "invoke", "arguments": {"action": "show_controls", "receipt_continuation": True},
}}, "a", one, discard_reply=True)
job = phone("poll", session=session)["request"]["id"]
assert phone("poll", session=session)["request"] == {"action": "show_controls", "id": job, "target": "android"}
assert call(two, "request_status", {"id": job}, error=True) == "Unknown request"
call(one, "invoke", {"action": "show_controls", "receipt_continuation": True}, error=True)
assert call(one, "request_status", {"id": job}) == {"id": job, "outcome": "awaiting_approval"}
assert call(one, "cancel", {"id": job}) == {"id": job, "outcome": "cancelled"}
phone("disconnect", session=session)
