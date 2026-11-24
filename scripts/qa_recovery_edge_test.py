"""Offline rejection checks using synthetic proc files and mocked HTTP/package APIs."""

import contextlib
import copy
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import qa_recovery_edge as edge


SHA = "a" * 64
UID = 10700
PORT = 39001


def response(status=200, count=4, raw=None, headers=None):
    raw = raw if raw is not None else json.dumps({"status": status, "readyConnections": count,
                                                 "connectorId": "not-for-output"}).encode()
    headers = {"Content-Length": str(len(raw))} if headers is None else headers
    result = Mock(status=status)
    result.getheader.side_effect = headers.get
    result.read.side_effect = lambda limit: raw[:limit]
    return result


class EdgeTests(unittest.TestCase):
    def setUp(self):
        self.stack = contextlib.ExitStack()
        self.addCleanup(self.stack.close)
        self.proc = Path(self.stack.enter_context(tempfile.TemporaryDirectory()))
        self.stack.enter_context(patch.object(edge, "PROC", self.proc))
        self.package = {"package": edge.QA, "uid": UID, "apk_sha256": SHA,
                        "version_code": 36, "stopped": False,
                        "processes": [{"pid": 700, "start_ticks": 100}]}
        self.snapshot = self.stack.enter_context(patch.object(edge, "package_snapshot", return_value=self.package))
        self.http = self.stack.enter_context(patch.object(edge.http.client, "HTTPConnection"))
        self.connection = self.http.return_value
        self.connection.getresponse.return_value = response()
        self.process(700, 1, 100, children=[710])
        self.process(710, 700, 110, children=[720], exe="librc_tunnel_launcher.so")
        self.process(720, 710, 120, exe=edge.CONNECTOR)
        self.cmdline()
        self.socket()
        self.tcp()
        self.read = self.stack.enter_context(patch.object(edge, "read_limited", wraps=edge.read_limited))

    def process(self, pid, parent, start, children=(), exe=None, uid=UID):
        path = self.proc / str(pid)
        (path / "task" / str(pid)).mkdir(parents=True, exist_ok=True)
        (path / "status").write_text(f"Name:\tfixture\nPid:\t{pid}\nTgid:\t{pid}\nUid:\t{uid}\t{uid}\t{uid}\t{uid}\n")
        (path / "stat").write_text(f"{pid} (fixture) S {parent} " + "0 " * 17 + str(start) + "\n")
        (path / "task" / str(pid) / "children").write_text(" ".join(map(str, children)))
        if exe:
            link = path / "exe"
            if link.is_symlink():
                link.unlink()
            link.symlink_to("/fixture/" + exe)

    def cmdline(self, pid=720, args=None):
        args = args or [b"librc_cloudflared.so", b"tunnel", b"--no-autoupdate", b"--metrics",
                        f"127.0.0.1:{PORT}".encode(), b"run"]
        (self.proc / str(pid) / "cmdline").write_bytes(b"\0".join(args) + b"\0")

    def socket(self, inode=555):
        directory = self.proc / "720" / "fd"
        directory.mkdir(exist_ok=True)
        link = directory / "3"
        if link.is_symlink():
            link.unlink()
        link.symlink_to(f"socket:[{inode}]")

    def tcp(self, address="0100007F", uid=UID, inode=555, extra="", table="tcp"):
        (self.proc / "net").mkdir(exist_ok=True)
        (self.proc / "net" / table).write_text("  sl local_address rem_address st\n" +
            f"0: {address}:{PORT:04X} 00000000:0000 0A 0:0 0:0 0 {uid} 0 {inode}\n" + extra)

    def reject(self, code=None):
        with self.assertRaises(edge.Failure) as failure:
            edge.probe(SHA)
        if code is not None:
            self.assertEqual(str(failure.exception), code)
        self.connection.request.assert_not_called()

    def test_owned_descendant_socket_and_ready_emit_only_public_fields(self):
        (self.proc / "720" / "environ").write_bytes(b"TUNNEL_TOKEN=private-environment-sentinel")
        self.cmdline(args=[b"fixture", b"--unrelated", b"private-cmdline-sentinel", b"--metrics",
                           f"127.0.0.1:{PORT}".encode()])
        result = edge.probe(SHA)
        self.assertTrue(result["edge_ready"])
        self.assertEqual(result["main"], {"pid": 700, "start_ticks": 100})
        self.assertEqual(result["connector"], {"pid": 720, "start_ticks": 120})
        self.assertEqual(result["ready_connections"], 4)
        self.http.assert_called_once_with("127.0.0.1", PORT)
        self.connection.request.assert_called_once_with("GET", "/ready", headers={"Connection": "close"})
        self.connection.close.assert_called_once()
        self.assertEqual(self.connection.auto_open, 0)
        self.assertEqual(self.snapshot.call_count, 2)
        for call in self.snapshot.call_args_list:
            self.assertEqual(call.args, (edge.QA,))
        paths = [call.args[0].relative_to(self.proc) for call in self.read.call_args_list]
        self.assertTrue(all(path.parts[0] in ("700", "710", "720", "net") for path in paths))
        self.assertFalse(any(path.name == "environ" for path in paths))
        self.assertEqual({str(path) for path in paths if path.name == "cmdline"}, {"720/cmdline"})
        self.assertNotIn("private-", json.dumps(result))
        self.assertNotIn("not-for-output", json.dumps(result))

    def test_legitimate_503_is_not_edge_readiness(self):
        self.connection.getresponse.return_value = response(503, 0)
        result = edge.probe(SHA)
        self.assertFalse(result["edge_ready"])
        self.assertEqual((result["http_status"], result["ready_connections"]), (503, 0))

    def test_wrong_apk_stops_before_process_or_http_inspection(self):
        self.package["apk_sha256"] = "b" * 64
        self.reject("qa_apk_hash_mismatch")
        self.read.assert_not_called()
        self.http.assert_not_called()

    def test_main_ambiguity_exit_start_and_uid_rejected(self):
        original = copy.deepcopy(self.package)
        cases = [[], [{"pid": 700, "exited_during_sample": True}],
                 [{"pid": 700, "start_ticks": 101}],
                 original["processes"] * 2]
        for processes in cases:
            with self.subTest(processes=processes):
                self.package["processes"] = processes
                self.reject()
        self.package.update(original)
        self.package["uid"] = UID + 1
        self.reject("process_uid_mismatch")

    def test_protected_pid_rejected_without_reading_it(self):
        (self.proc / "700/task/700/children").write_text("21768")
        self.reject("protected_or_invalid_pid")
        self.assertFalse(any("21768" in call.args[0].parts for call in self.read.call_args_list))

    def test_child_uid_or_relationship_changes_rejected(self):
        for parent, start, uid in ((710, 120, UID + 1), (700, 120, UID), (710, 109, UID)):
            with self.subTest(parent=parent, start=start, uid=uid):
                self.process(720, parent, start, exe=edge.CONNECTOR, uid=uid)
                self.reject()

    def test_pid_reuse_between_identity_samples_rejected(self):
        normal = edge.identity
        reads = 0
        def reused(pid, uid):
            nonlocal reads
            value = normal(pid, uid)
            if pid == 720:
                reads += 1
                if reads > 1:
                    value["start_ticks"] += 1
            return value
        with patch.object(edge, "identity", side_effect=reused):
            self.reject("process_changed")

    def test_actual_executable_required_and_multiple_connectors_rejected(self):
        self.process(720, 710, 120, exe="other.so")
        self.reject("qa_connector_absent_or_ambiguous")
        self.assertFalse(any(call.args[0].name == "cmdline" for call in self.read.call_args_list))
        self.process(720, 710, 120, exe=edge.CONNECTOR)
        self.process(721, 710, 121, exe=edge.CONNECTOR)
        self.cmdline(721)
        (self.proc / "710/task/710/children").write_text("720 721")
        self.reject("qa_connector_absent_or_ambiguous")

    def test_per_thread_absence_does_not_fall_back_to_broad_scan(self):
        (self.proc / "700/task/700/children").write_text("")
        other_thread = self.proc / "700/task/701"
        other_thread.mkdir()
        (other_thread / "children").write_text("710")
        self.reject("qa_connector_absent_or_ambiguous")
        self.assertFalse(any("701" in call.args[0].parts for call in self.read.call_args_list))

    def test_cycles_and_excessive_children_rejected(self):
        for children in ("700", " ".join(str(n) for n in range(1000, 1065))):
            with self.subTest(children=children):
                (self.proc / "700/task/700/children").write_text(children)
                self.reject()

    def test_metrics_argument_accepts_only_one_literal_safe_loopback_port(self):
        for arg in (b"--metrics\0" + f"127.0.0.1:{PORT}".encode(),
                    b"--metrics=" + f"127.0.0.1:{PORT}".encode()):
            self.assertEqual(edge.metrics_port(b"fixture\0" + arg + b"\0"), PORT)
        invalid = [b"0.0.0.0:39001", b"localhost:39001", b"[::1]:39001", b"127.0.0.2:39001",
                   b"127.0.0.1:0", b"127.0.0.1:65536", b"127.0.0.1:039001",
                   b"127.0.0.1:80", b"127.0.0.1:8765", b"127.0.0.1:8766",
                   b"127.0.0.1:18765", b"127.0.0.1:18766", b"http://127.0.0.1:39001"]
        for value in invalid:
            with self.subTest(value=value), self.assertRaises(edge.Failure):
                edge.metrics_port(b"fixture\0--metrics\0" + value + b"\0")
        for raw in (b"fixture\0", b"fixture\0--metrics\0", b"fixture\0--metrics\0invalid",
                    b"fixture\0--metrics=127.0.0.1:39001\0--metrics=127.0.0.1:39002\0",
                    b"x" * 8192 + b"\0"):
            with self.assertRaises(edge.Failure):
                edge.metrics_port(raw)

    def test_listener_uid_wildcard_ipv6_duplicate_or_zero_inode_rejected(self):
        for arguments in ({"uid": UID + 1}, {"address": "00000000"}, {"inode": 0},
                          {"extra": f"1: 0100007F:{PORT:04X} 00000000:0000 0A 0:0 0:0 0 {UID} 0 556\n"}):
            with self.subTest(arguments=arguments):
                self.tcp(**arguments)
                self.reject()
        self.tcp()
        self.tcp(table="tcp6", address="00000000000000000000000001000000")
        self.reject("metrics_listener_absent_or_ambiguous")

    def test_matching_uid_without_connector_socket_fd_is_rejected(self):
        self.socket(556)
        self.reject("metrics_socket_not_owned_by_connector")

    def test_listener_replaced_on_connect_rejected_before_get(self):
        def replace():
            self.tcp(inode=556)
            self.socket(556)
        self.connection.connect.side_effect = replace
        self.reject("qa_connector_or_listener_changed")
        self.connection.close.assert_called_once()

    def test_restart_during_get_rejects_readiness_and_never_retries(self):
        def restart(*args, **kwargs):
            self.process(720, 710, 121, exe=edge.CONNECTOR)
        self.connection.request.side_effect = restart
        with self.assertRaises(edge.Failure):
            edge.probe(SHA)
        self.connection.request.assert_called_once()
        self.connection.close.assert_called_once()

    def test_apk_or_main_change_after_get_rejected(self):
        changed = copy.deepcopy(self.package)
        changed["apk_sha256"] = "b" * 64
        self.snapshot.side_effect = [self.package, changed]
        with self.assertRaises(edge.Failure) as failure:
            edge.probe(SHA)
        self.assertEqual(str(failure.exception), "qa_package_or_process_changed")
        self.connection.request.assert_called_once()

    def test_http_redirect_is_never_followed_or_body_read(self):
        redirected = response(302)
        self.connection.getresponse.return_value = redirected
        with self.assertRaises(edge.Failure):
            edge.probe(SHA)
        redirected.read.assert_not_called()
        self.connection.request.assert_called_once()
        self.http.assert_called_once()

    def test_response_size_schema_status_and_count_rejections(self):
        cases = [response(count=True), response(count=-1), response(count=0), response(count=1.5),
                 response(503, 1), response(raw=b"[]"), response(raw=b'{"status":200}'),
                 response(raw=b'{"status":200,"readyConnections":1,"readyConnections":2}'),
                 response(raw=b'{"status":503,"readyConnections":1}'),
                 response(raw=b"x" * 4097, headers={}),
                 response(headers={"Content-Length": "4097"}),
                 response(headers={"Content-Length": "1"}),
                 response(headers={"Content-Encoding": "gzip"}),
                 response(raw=b"private-body-invalid-json")]
        for item in cases:
            with self.subTest(item=item), self.assertRaises((edge.Failure, ValueError)):
                edge.ready_response(item)
        oversized = response(headers={"Content-Length": "4097"})
        with self.assertRaises(edge.Failure):
            edge.ready_response(oversized)
        oversized.read.assert_not_called()

    def test_cli_redacts_unexpected_exception_detail(self):
        output = io.StringIO()
        with patch("sys.argv", ["qa_recovery_edge.py", "--expected-qa-sha256", SHA]), \
                patch.object(edge.os, "getuid", return_value=0), \
                patch.object(Path, "is_file", return_value=True), \
                patch.object(edge, "probe", side_effect=RuntimeError("private-token-body")), \
                contextlib.redirect_stdout(output):
            self.assertEqual(edge.main(), 1)
        self.assertEqual(json.loads(output.getvalue()),
                         {"schema": 1, "edge_ready": False, "error": "readiness_probe_failed"})


if __name__ == "__main__":
    unittest.main()
