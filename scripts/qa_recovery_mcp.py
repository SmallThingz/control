#!/usr/bin/env python3
"""Opt-in local QA MCP exercise. Requires an already admitted, active QA Android backend.

Does not enable a service, seed credentials, start a tunnel or contact production.
Reads only the QA-generated local bearer in memory; emits no capabilities/text.
Leaves one small uniquely named synthetic file as evidence; never replays a mutation.
"""
import argparse
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import secrets
import stat
import time

from qa_recovery import QA, Failure, require, sha_arg, package_snapshot, listeners, owned_directory

VERSION = "2025-11-25"


def record_token(raw):
    require(1 <= len(raw) <= 1024, "qa_record_length")
    require(raw[0] in (1, 2), "qa_record_kind")
    if raw[0] == 2:  # Do not use an external bridge bearer.
        return None
    fields = []
    pos = 1
    for _ in range(4):
        require(pos + 2 <= len(raw), "qa_record_format")
        size = int.from_bytes(raw[pos:pos + 2], "big")
        pos += 2
        require(pos + size <= len(raw), "qa_record_format")
        fields.append(raw[pos:pos + size])
        pos += size
    # Skip Java modified-UTF labels without interpreting or emitting them.
    require(pos == len(raw) and fields[2] == b"" and re.fullmatch(b"[0-9a-f]{64}", fields[3]), "qa_record_format")
    return fields[3].decode("ascii")


def qa_token(uid):
    base = Path("/data/user_de/0") / QA
    owned_directory(base, uid)
    base /= "no_backup"
    owned_directory(base, uid)
    for name in ("control-controller", "control-native-controller"):
        path = base / name
        if not path.exists() and not path.is_symlink():
            continue
        with open(path, "rb", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW)) as stream:
            info = os.fstat(stream.fileno())
            require(stat.S_ISREG(info.st_mode) and info.st_uid == uid and
                    stat.S_IMODE(info.st_mode) == 0o600 and info.st_size <= 1024, "qa_record_owner_or_size")
            token = record_token(stream.read(1025))
        if token is not None:
            return token
    raise Failure("blocked_no_qa_local_controller")


class Client:
    def __init__(self, token):
        self.token, self.session, self.serial = token, None, 0

    def call(self, method, params=None, notification=False):
        self.serial += 1
        payload = {"jsonrpc": "2.0", "method": method, "params": params or {}}
        if not notification:
            payload["id"] = self.serial
        headers = {"Authorization": "Bearer " + self.token, "Content-Type": "application/json",
                   "Accept": "application/json, text/event-stream"}
        if self.session is not None:
            headers.update({"Mcp-Session-Id": self.session, "MCP-Protocol-Version": VERSION})
        # Fixed loopback origin: no redirects, proxies, caller URL or external network.
        connection = http.client.HTTPConnection("127.0.0.1", 18766)
        try:
            connection.request("POST", "/mcp", json.dumps(payload).encode(), headers)
            response = connection.getresponse()
            require(response.status == (202 if notification else 200), "qa_mcp_http_status")
            if notification:
                return {}
            require(response.getheader("Content-Type", "").split(";")[0] == "application/json", "qa_mcp_non_json_reply")
            data = response.read(262145)
            require(len(data) <= 262144, "qa_mcp_reply_too_large")
            reply = json.loads(data)
            require(reply.get("id") == self.serial and reply.get("jsonrpc") == "2.0" and "error" not in reply, "qa_mcp_rpc_error")
            if method == "initialize":
                self.session = response.getheader("Mcp-Session-Id")
                require(self.session is not None and re.fullmatch(r"[!-~]{1,256}", self.session), "qa_mcp_session_missing")
            return reply["result"]
        finally:
            connection.close()

    def tool(self, name, arguments):
        result = self.call("tools/call", {"name": name, "arguments": arguments})
        require(not result.get("isError", False), "qa_tool_error")
        content = result.get("content", [])
        require(len(content) == 1 and content[0].get("type") == "text", "qa_tool_reply_format")
        return json.loads(content[0]["text"])

    def queued(self, name, arguments):
        state = self.tool("mode", {})
        require(state.get("connected") is True, "qa_disconnected")
        arguments = dict(arguments, request_key=f"{state['request_scope']}.{state['request_time']}.{secrets.token_hex(32)}")
        # No automatic retry of submissions. Lost response means an unresolved operation.
        submitted = self.tool(name, arguments)
        receipt = submitted
        while receipt.get("outcome") in ("queued", "claimed"):
            time.sleep(0.2)
            receipt = self.tool("job", {"id": submitted["id"], "receipt_proof": submitted["receipt_proof"]})
        require(receipt.get("outcome") == "completed", "qa_operation_not_completed")
        return submitted, receipt

    def close(self):
        if self.session is None:
            return
        connection = http.client.HTTPConnection("127.0.0.1", 18766)
        try:
            connection.request("DELETE", "/mcp", headers={"Authorization": "Bearer " + self.token,
                "Mcp-Session-Id": self.session, "MCP-Protocol-Version": VERSION})
            require(connection.getresponse().status in (200, 202, 204), "qa_mcp_session_close_failed")
        finally:
            connection.close()


def file_ok(receipt, uid, op):
    result = receipt.get("file_result", {})
    require(result.get("status") == "ok" and result.get("uid") == uid and result.get("op") == op, "qa_file_receipt_failed")
    return result


def exercise(client, uid, directory):
    init = client.call("initialize", {"protocolVersion": VERSION, "capabilities": {},
        "clientInfo": {"name": "control-qa-recovery", "version": "1"}})
    require(init.get("protocolVersion") == VERSION and init.get("serverInfo", {}).get("name") == "rc", "qa_mcp_identity")
    client.call("notifications/initialized", notification=True)
    mode = client.tool("mode", {})
    require(mode.get("connected") is True and "android" in mode.get("allowed_modes", []) and
            "android" in mode.get("process_modes", []), "blocked_no_active_qa_android_backend")
    submitted, receipt = client.queued("cd", {"mode": "android", "path": directory})
    result = file_ok(receipt, uid, "cd")
    require(result.get("cwd") == directory, "qa_cwd_mismatch")
    ctx = submitted["ctx"]
    submitted, receipt = client.queued("exec", {"ctx": ctx, "executable": "/system/bin/id", "argv": ["-u"], "limit": 1024})
    run = submitted["run"]
    result = receipt.get("process_result", {})
    output = ""
    cursor = 0
    while True:
        if result.get("uid") == uid and result.get("type") == "error" and result.get("error") == "read_pending":
            time.sleep(0.2)
            _, receipt = client.queued("interact", {"run": run, "op": "read", "cursor": cursor, "limit": 1024})
            result = receipt.get("process_result", {})
            continue
        require(result.get("uid") == uid and result.get("type") in ("started", "read"), "qa_process_receipt_failed")
        require(result.get("lost_before") == 0 and result.get("cursor") == cursor, "qa_process_output_lost")
        output += result.get("text", "")
        require(len(output) <= 64, "qa_process_output_unexpected")
        end = result["next_cursor"]
        if result.get("output_closed") and end == cursor:
            require(result.get("running") is False and result.get("exit_code") == 0 and
                    result.get("signal") is None and output.strip() == str(uid), "qa_exec_identity_failed")
            break
        cursor = end
        _, receipt = client.queued("interact", {"run": run, "op": "read", "cursor": cursor, "limit": 1024})
        result = receipt.get("process_result", {})
    _, receipt = client.queued("interact", {"run": run, "op": "stop"})
    stopped = receipt.get("process_result", {})
    require(stopped.get("type") == "stopped" and stopped.get("uid") == uid and
            stopped.get("exit_code") == 0 and stopped.get("signal") is None, "qa_exited_handle_close_failed")
    basename = "qa-recovery-" + secrets.token_hex(16) + ".txt"
    client.fixture_basename = basename  # Nonsecret reconciliation handle, retained even after a lost reply.
    text = "Control QA recovery fixture\n"
    digest = hashlib.sha256(text.encode()).hexdigest()
    _, receipt = client.queued("write", {"ctx": ctx, "path": basename, "text": text, "expected_sha256": "missing"})
    require(file_ok(receipt, uid, "write").get("sha256") == digest, "qa_write_digest_failed")
    _, receipt = client.queued("read", {"ctx": ctx, "path": basename, "limit": 1024})
    result = file_ok(receipt, uid, "read")
    require(result.get("text") == text and result.get("sha256") == digest and result.get("next_offset") is None, "qa_readback_failed")
    return {"qa_uid": uid, "exec_uid_verified": True, "write_read_verified": True,
            "fixture_basename": basename, "fixture_sha256": digest, "fixture_bytes": len(text.encode()),
            "external_connector_tested": False, "scope": "Authenticated QA loopback MCP Android backend only"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--expected-qa-sha256", required=True, type=sha_arg)
    args = parser.parse_args()
    client = None
    try:
        require(os.getuid() == 0 and Path("/system/bin/cmd").is_file(), "android_root_required")
        package = package_snapshot(QA)
        require(package["apk_sha256"] == args.expected_qa_sha256, "qa_apk_hash_mismatch")
        rows = [r for r in listeners() if r["port"] in (18765, 18766)]
        require(len(rows) == 2 and {r["port"] for r in rows} == {18765, 18766} and
                all(r["uid"] == package["uid"] and r["ipv4_loopback"] for r in rows), "blocked_no_owned_qa_listeners")
        directory = Path("/data/user/0") / QA / "files"
        owned_directory(directory.parent, package["uid"])
        owned_directory(directory, package["uid"])
        client = Client(qa_token(package["uid"]))
        try:
            result = exercise(client, package["uid"], str(directory.resolve()))
        finally:
            client.close()
        print(json.dumps(result, sort_keys=True))
        return 0
    except Failure as error:
        print(json.dumps({"passed": False, "error": str(error), "mutation_replay_allowed": False,
                          "fixture_basename": getattr(client, "fixture_basename", None)}))
    except Exception as error:
        print(json.dumps({"passed": False, "error": type(error).__name__, "mutation_replay_allowed": False,
                          "fixture_basename": getattr(client, "fixture_basename", None)}))
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
