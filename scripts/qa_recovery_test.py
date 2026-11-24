#!/usr/bin/env python3
"""Synthetic offline checks. No Android commands, real sockets, credentials or process probes."""
import copy
import hashlib
import json
import os
from pathlib import Path
import tempfile
import subprocess
import unittest
from unittest.mock import patch

import qa_recovery as qa
import qa_recovery_mcp as mcp


def snapshot():
    return {"schema": 1, "boot_id": "fixture-boot", "qa": {
        "package": qa.QA, "uid": 10700, "apk_sha256": "a" * 64, "version_code": 36,
        "processes": [{"pid": 700, "start_ticks": 100}]}, "production": {
        "package": qa.PRODUCTION, "uid": 10382, "apk_sha256": "b" * 64, "version_code": 36,
        "processes": [{"pid": 800, "start_ticks": 200}]},
        "listeners": [{"port": port, "uid": 10382, "inode": port, "ipv4_loopback": True} for port in (8765, 8766)],
        "qa_service": {"present": False, "foreground": False},
        "qa_files": {"ce/shared_prefs/rc.onboarding.xml": {"sha256": "c" * 64, "bytes": 100, "uid": 10700}}}


class SnapshotTests(unittest.TestCase):
    def test_termux_linker_settings_do_not_break_android_command_or_change_parent(self):
        def android_process(args, **kwargs):
            env = kwargs.get("env", os.environ)
            broken = "LD_LIBRARY_PATH" in env or "LD_PRELOAD" in env
            return subprocess.CompletedProcess(args, 1 if broken else 0, b"android metadata\n")
        with patch.dict(os.environ, {"LD_LIBRARY_PATH": "/fixture/termux/lib",
                                     "LD_PRELOAD": "/fixture/termux/preload.so",
                                     "QA_ENV_SENTINEL": "preserved"}):
            with patch.object(qa.subprocess, "run", side_effect=android_process) as run:
                self.assertEqual(qa.command("/system/bin/cmd", "package", "list"), "android metadata\n")
                self.assertEqual(run.call_args.kwargs["env"]["QA_ENV_SENTINEL"], "preserved")
            self.assertEqual(os.environ["LD_LIBRARY_PATH"], "/fixture/termux/lib")
            self.assertEqual(os.environ["LD_PRELOAD"], "/fixture/termux/preload.so")

    def test_exact_package_uid_ignores_suffix_and_rejects_absence(self):
        text = f"package:{qa.QA}.test uid:10800\npackage:{qa.QA} uid:10700\n"
        self.assertEqual(qa.package_uid(text, qa.QA), 10700)
        with self.assertRaises(qa.Failure):
            qa.package_uid(text, qa.PRODUCTION)

    def test_tcp_reducer_discards_unrelated_ports_remote_addresses(self):
        rows = "header\n0: 0100007F:495E DEADBEEF:1234 0A 0:0 0:0 0 10700 0 42\n" + \
               "1: 00000000:0035 DEADBEEF:4321 0A 0:0 0:0 0 0 0 43\n"
        result = qa.listener_rows(rows)
        self.assertEqual(result, [])
        rows = rows.replace("495E", format(18766, "04X"))
        result = qa.listener_rows(rows)
        self.assertEqual(result[0]["port"], 18766)
        self.assertNotIn("DEADBEEF", json.dumps(result))

    def test_ipv6_or_wildcard_is_not_declared_ipv4_loopback(self):
        raw = "header\n0: 00000000:4956 00000000:0 0A 0:0 0:0 0 10700 0 42\n"
        raw = raw.replace("4956", format(18766, "04X"))
        self.assertFalse(qa.listener_rows(raw)[0]["ipv4_loopback"])
        self.assertFalse(qa.listener_rows(raw.replace("00000000:", "0100007F:", 1), ipv6=True)[0]["ipv4_loopback"])

    def test_protected_pid_fails_before_reading_proc(self):
        with patch.object(Path, "read_text", side_effect=AssertionError("must not read")):
            with self.assertRaises(qa.Failure):
                qa.process_identity(21768, 10382)

    def test_service_reducer_selects_exact_component_and_fails_on_unknown_dump(self):
        header = "ACTIVITY MANAGER SERVICES (dumpsys activity services)\n"
        target = f"  * ServiceRecord{{abc u0 {qa.QA}/dev.aicore.app.phone.BridgeAvailabilityService}}\n"
        other = f"  * ServiceRecord{{def u0 {qa.QA}/other.Service}}\n    isForeground=true startRequested=true\n"
        self.assertEqual(qa.service_snapshot(header + target + other),
                         {"present": True, "foreground": False, "start_requested": False})
        self.assertTrue(qa.service_snapshot(header + target + "    isForeground=true\n")["foreground"])
        self.assertFalse(qa.service_snapshot(header + target + other.replace("* ServiceRecord", "* Pending ServiceRecord"))["foreground"])
        self.assertFalse(qa.service_snapshot(header + "  (nothing)\n")["present"])
        for invalid in ("", "Permission Denial", header + target + target,
                        header + "changed-format " + target.strip(), target,
                        header + target.replace("* ServiceRecord", "* Restarting ServiceRecord")):
            with self.subTest(invalid=invalid), self.assertRaises(qa.Failure):
                qa.service_snapshot(invalid)

    def test_quiescent_update_and_same_apk_reinstall_are_distinguished(self):
        before = snapshot()
        after = copy.deepcopy(before)
        after["qa"]["apk_sha256"] = "d" * 64
        result = qa.compare(before, after, "d" * 64)
        self.assertTrue(result["checks_passed"])
        self.assertFalse(result["same_apk_reinstall"])
        self.assertFalse(result["runtime_recovery_established"])
        self.assertTrue(qa.compare(before, before, "a" * 64)["same_apk_reinstall"])

    def test_data_uid_hash_and_production_changes_fail(self):
        changes = [lambda v: v["qa"].update(uid=10701),
                   lambda v: v["qa"].update(apk_sha256="0" * 64),
                   lambda v: v["qa_files"].clear(),
                   lambda v: v["production"].update(apk_sha256="0" * 64),
                   lambda v: v["production"].update(processes=[]),
                   lambda v: v["listeners"].clear()]
        for mutate in changes:
            with self.subTest(mutate=mutate):
                before = snapshot(); after = copy.deepcopy(before); mutate(after)
                self.assertFalse(qa.compare(before, after, "a" * 64)["checks_passed"])

    def test_missing_production_observation_is_not_equality_proof(self):
        value = snapshot(); value["listeners"] = []; value["production"]["processes"] = []
        self.assertFalse(qa.compare(value, value, "a" * 64)["checks_passed"])

    def test_active_recovery_only_exempts_the_mutable_grant(self):
        before = snapshot()
        before["qa_service"] = {"present": True, "foreground": True}
        before["qa_files"]["de/no_backup/control-background-run"] = {"sha256": "e" * 64}
        before["listeners"] += [{"port": p, "uid": 10700, "inode": p, "ipv4_loopback": True} for p in (18765, 18766)]
        after = copy.deepcopy(before)
        after["qa"]["processes"] = [{"pid": 701, "start_ticks": 300}]
        after["qa_files"]["de/no_backup/control-background-run"]["sha256"] = "f" * 64
        self.assertTrue(qa.compare(before, after, "a" * 64, active=True)["checks_passed"])
        for mutate in (lambda v: v["qa_files"].pop("de/no_backup/control-background-run"),
                       lambda v: v["qa"].update(processes=[{"pid": 701, "exited_during_sample": True}]),
                       lambda v: v["listeners"][-1].update(uid=10382)):
            invalid = copy.deepcopy(after); mutate(invalid)
            self.assertFalse(qa.compare(before, invalid, "a" * 64, active=True)["checks_passed"])
        after["qa_files"]["ce/shared_prefs/rc.onboarding.xml"]["sha256"] = "0" * 64
        self.assertFalse(qa.compare(before, after, "a" * 64, active=True)["checks_passed"])

    def test_file_hash_rejects_symlink_and_wrong_owner(self):
        owned = Path(__file__).resolve().parents[1] / "docs/qa/20261124-control-app/recovery"
        with tempfile.TemporaryDirectory(dir=owned) as temporary:
            path = Path(temporary) / "fixture"; path.write_bytes(b"synthetic")
            self.assertEqual(qa.digest_file(path, os.getuid(), 100)["sha256"], hashlib.sha256(b"synthetic").hexdigest())
            with self.assertRaises(qa.Failure):
                qa.digest_file(path, os.getuid() + 1, 100)
            alias = path.with_name("link"); alias.symlink_to(path)
            with self.assertRaises(OSError):
                qa.digest_file(alias)


class FakeClient:
    def __init__(self, uid=10700):
        self.uid, self.calls, self.reads = uid, [], 0

    def call(self, method, params=None, notification=False):
        return {"protocolVersion": mcp.VERSION, "serverInfo": {"name": "rc"}}

    def tool(self, name, arguments):
        return {"connected": True, "allowed_modes": ["android"], "process_modes": ["android"]}

    def queued(self, name, args):
        self.calls.append((name, args))
        if name == "cd":
            return {"ctx": "private-context"}, {"file_result": {"status": "ok", "op": "cd", "uid": self.uid, "cwd": args["path"]}}
        if name == "exec" or (name == "interact" and args["op"] == "read"):
            if name == "interact":
                self.reads += 1
                if self.reads == 1:
                    return {}, {"process_result": {"uid": self.uid, "type": "error", "error": "read_pending"}}
            text = str(self.uid) + "\n" if name == "exec" else ""
            end = len(str(self.uid)) + 1
            return {"run": "private-run"}, {"process_result": {"uid": self.uid, "type": "started" if name == "exec" else "read",
                "cursor": 0 if name == "exec" else end, "next_cursor": end, "lost_before": 0, "text": text,
                "running": False, "output_closed": True, "exit_code": 0, "signal": None}}
        if name == "interact":
            return {}, {"process_result": {"uid": self.uid, "type": "stopped", "exit_code": 0, "signal": None}}
        if name == "write":
            self.text, self.path = args["text"], args["path"]
        result = {"status": "ok", "uid": self.uid, "op": name, "sha256": hashlib.sha256(self.text.encode()).hexdigest()}
        if name == "read":
            result["text"] = self.text
        return {}, {"file_result": result}


class TransportTests(unittest.TestCase):
    def test_local_record_parser_skips_labels_and_rejects_external_kind(self):
        raw = b"\x01"
        for field in (b"fixture-id", b"private-label", b"", b"a" * 64):
            raw += len(field).to_bytes(2, "big") + field
        self.assertEqual(mcp.record_token(raw), "a" * 64)
        self.assertIsNone(mcp.record_token(b"\x02" + raw[1:]))
        for invalid in (raw[:-1], raw + b"x", raw[:-64] + b"Z" * 64, b"\x00" + raw[1:]):
            with self.assertRaises(qa.Failure):
                mcp.record_token(invalid)

    def test_protocol_sequence_drains_and_reports_only_nonsecret_receipt(self):
        client = FakeClient()
        with patch.object(mcp.time, "sleep"):
            result = mcp.exercise(client, 10700, "/owned-qa-files")
        self.assertTrue(result["exec_uid_verified"] and result["write_read_verified"])
        self.assertEqual([n for n, _ in client.calls], ["cd", "exec", "interact", "interact", "interact", "write", "read"])
        self.assertNotIn("private-", json.dumps(result))
        self.assertEqual(client.calls[-2][1]["expected_sha256"], "missing")
        self.assertTrue(client.path.startswith("qa-recovery-"))

    def test_wrong_backend_uid_stops_before_exec_or_write(self):
        client = FakeClient(uid=10382)
        with self.assertRaises(qa.Failure):
            mcp.exercise(client, 10700, "/owned-qa-files")
        self.assertEqual([n for n, _ in client.calls], ["cd"])

    def test_disconnected_backend_stops_before_queued_work(self):
        client = FakeClient()
        client.tool = lambda *args: {"connected": False}
        with self.assertRaises(qa.Failure):
            mcp.exercise(client, 10700, "/owned-qa-files")
        self.assertFalse(client.calls)

    def test_http_is_fixed_loopback_and_rejects_redirects(self):
        with patch.object(mcp.http.client, "HTTPConnection") as connection:
            connection.return_value.getresponse.return_value.status = 302
            with self.assertRaises(qa.Failure):
                mcp.Client("synthetic-token").call("initialize")
            connection.assert_called_once_with("127.0.0.1", 18766)
            self.assertEqual(connection.return_value.request.call_args.args[1], "/mcp")

    def test_lost_write_reply_preserves_fixture_name_without_replaying(self):
        client = FakeClient()
        normal = client.queued

        def lose_write(name, arguments):
            result = normal(name, arguments)
            if name == "write":
                raise ConnectionError("synthetic lost reply")
            return result

        client.queued = lose_write
        with patch.object(mcp.time, "sleep"), self.assertRaises(ConnectionError):
            mcp.exercise(client, 10700, "/owned-qa-files")
        self.assertEqual([name for name, _ in client.calls].count("write"), 1)
        self.assertEqual(client.fixture_basename, client.path)
        self.assertNotIn("read", [name for name, _ in client.calls])


if __name__ == "__main__":
    unittest.main()
