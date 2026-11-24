#!/usr/bin/env python3
"""Offline tests: synthetic files and loopback only; never the deployed relay."""
import gzip
import hashlib
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import io
import json
import os
from pathlib import Path
import socket
import stat
import tempfile
import threading
import unittest
from unittest import mock

import campaign_artifact_upload as qa


class LocalConnection(http.client.HTTPConnection):
    send = qa.IdleHTTPSConnection.send


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_PUT(self):
        self.handle_artifact()

    def do_GET(self):
        self.handle_artifact()

    def handle_artifact(self):
        fixture = self.server.fixture
        length = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(length)
        journal = fixture.slot / ("dispatch.json" if self.command == "PUT" else "reconcile-dispatch.json")
        fixture.requests.append((self.command, self.path, self.headers, body, journal.is_file(),
                                 stat.S_IMODE(journal.stat().st_mode) if journal.exists() else None))
        if self.command == "PUT":
            fixture.uploaded = body
        if fixture.drop_response:
            self.close_connection = True
            return
        response = fixture.response_body
        if response is None:
            response = fixture.uploaded if self.command == "GET" else json.dumps(
                dict(qa.identity(fixture.prepared), status="stored")).encode()
        self.send_response(fixture.status or (200 if self.command == "GET" else 201))
        headers = [("Content-Length", str(len(response))),
                   ("Content-Type", "application/gzip" if self.command == "GET" else "application/json")]
        if self.command == "GET":
            headers += [("X-Content-SHA256", fixture.prepared["sha256"]),
                        ("ETag", '"' + fixture.prepared["sha256"] + '"')]
        for name, value in headers:
            if name not in fixture.omit_headers:
                self.send_header(name, fixture.replace_headers.get(name, value))
        for name, value in fixture.extra_headers:
            self.send_header(name, value)
        self.end_headers()
        try:
            self.wfile.write(response)
        except (BrokenPipeError, ConnectionResetError):
            pass


class CampaignTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        base = Path(__file__).resolve().parents[2] / ".tmp"
        base.mkdir(exist_ok=True, mode=0o700)
        cls.evidence = Path(tempfile.mkdtemp(prefix="campaign-upload-tests-", dir=base))

    def setUp(self):
        self.base = Path(tempfile.mkdtemp(prefix=self._testMethodName + "-", dir=self.evidence))
        self.run, self.spool = self.base / "run", self.base / "spool"
        self.run.mkdir(mode=0o700)
        self.spool.mkdir(mode=0o700)
        self.owner_patch = mock.patch.object(qa, "OWNER", os.geteuid())
        self.owner_patch.start()
        self.addCleanup(self.owner_patch.stop)
        self.raw = b"INSTRUMENTATION_RESULT: shortMsg=preserved failed test\nFAILURES!!!\n\x00\xff"
        self.interface = dict(schema="control-perf-floating-run-v1", planned_sequence=0,
                              planned_attempt_id="original-attempt", raw_transcript_path="raw/original.txt")
        self.receipt = dict(terminal_status="known_exit", instrumentation_exit_code=1,
                            transcript_complete=True, unread_output_possible=False,
                            transcript_retention_failed=False, retention_bytes_at_risk=0,
                            receipt_persisted=True, raw_bytes=len(self.raw), raw_sha256=hashlib.sha256(self.raw).hexdigest(),
                            raw_transcript_path="raw/original.txt", errors=["original JUnit failure"],
                            requires_root_reconciliation=True, physical_performance_acceptance=False)
        self.write(self.run / "stdout.txt", self.raw)
        self.sync_inputs()
        self.token = hashlib.sha256(b"synthetic-test-only").hexdigest()
        assert len(self.token) == 64
        self.auth = self.base / "auth"
        self.write(self.auth, ("Authorization: Bearer " + self.token + "\n").encode())
        self.auth_patch = mock.patch.object(qa, "AUTH_FILE", str(self.auth))
        self.auth_patch.start()
        self.addCleanup(self.auth_patch.stop)
        self.slot = self.spool / "00"
        self.requests, self.uploaded = [], b""
        self.status, self.response_body = None, None
        self.drop_response = False
        self.omit_headers, self.replace_headers, self.extra_headers = set(), {}, []
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.server.fixture = self
        self.thread = threading.Thread(target=lambda: self.server.serve_forever(poll_interval=0.01), daemon=True)
        self.thread.start()
        self.addCleanup(self.stop_server)
        self.connection_patch = mock.patch.object(qa, "connection", self.local_connection)
        self.connection_patch.start()
        self.addCleanup(self.connection_patch.stop)

    def stop_server(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()

    def local_connection(self):
        client = LocalConnection("127.0.0.1", self.server.server_port, timeout=qa.IDLE_SECONDS)
        client.auto_open = 0
        return client

    def write(self, path, data):
        path.write_bytes(data)
        path.chmod(0o600)

    def sync_inputs(self):
        self.write(self.run / "run-interface.json", json.dumps(self.interface).encode())
        self.write(self.run / "orchestration.json", json.dumps(self.receipt).encode())

    def prepare(self):
        self.prepared = qa.prepare("00", self.run, self.spool)
        return self.prepared

    def put(self):
        return qa.dispatch("00", self.spool)

    def reconcile(self):
        return qa.dispatch("00", self.spool, reconcile=True)

    def test_prepare_preserves_failed_run_and_deterministic_bytes(self):
        originals = {p.name: p.read_bytes() for p in self.run.iterdir()}
        result = self.prepare()
        data = (self.slot / result["filename"]).read_bytes()
        self.assertEqual(gzip.decompress(data), self.raw)
        self.assertEqual(data[:10], b"\x1f\x8b\x08\x00\x00\x00\x00\x00\x02\xff")
        self.assertEqual(hashlib.sha256(data).hexdigest(), result["sha256"])
        self.assertEqual(len(data), result["bytes"])
        self.assertEqual(result["instrumentation_exit_code"], 1)
        self.assertFalse(result["physical_performance_acceptance"])
        self.assertEqual(originals, {p.name: p.read_bytes() for p in self.run.iterdir()})
        other = self.base / "other-spool"
        other.mkdir(mode=0o700)
        qa.prepare("00", self.run, other)
        self.assertEqual(data, (other / "00" / result["filename"]).read_bytes())
        for path in self.slot.iterdir():
            self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o400)
        self.assertFalse(self.requests)

    def test_all_slots_and_forbidden_aliases(self):
        for slot in range(12):
            self.assertEqual(qa.slot_name(f"{slot:02d}"), f"control-perf-campaign2-{slot:02d}.txt.gz")
        for slot in ("0", "12", "-1", "probe", "00/../01", "00\n", "００", 0, None):
            with self.subTest(slot=slot), self.assertRaises(qa.Refused):
                qa.slot_name(slot)

    def test_incomplete_or_unbound_transcript_refused_before_reservation(self):
        for key, invalid in (("terminal_status", "unknown"), ("instrumentation_exit_code", None),
                             ("instrumentation_exit_code", True), ("transcript_complete", False),
                             ("unread_output_possible", True), ("transcript_retention_failed", True),
                             ("retention_bytes_at_risk", 1), ("retention_bytes_at_risk", False),
                             ("receipt_persisted", False), ("raw_sha256", "A" * 64),
                             ("raw_transcript_path", "another.txt"), ("raw_bytes", True)):
            original = self.receipt[key]
            self.receipt[key] = invalid
            self.sync_inputs()
            with self.subTest(key=key, invalid=invalid), self.assertRaises(qa.Refused):
                self.prepare()
            self.assertFalse(self.slot.exists())
            self.receipt[key] = original

    def test_wrong_planned_sequence_refused(self):
        for sequence in (1, False, "0"):
            self.interface["planned_sequence"] = sequence
            self.sync_inputs()
            with self.assertRaises(qa.Refused):
                self.prepare()

    def test_source_mismatch_retains_partial_without_manifest(self):
        self.write(self.run / "stdout.txt", b"truncated")
        with self.assertRaises(qa.Refused):
            self.prepare()
        self.assertFalse((self.slot / "prepared.json").exists())
        self.assertTrue((self.slot / qa.slot_name("00")).exists())
        with self.assertRaises(FileExistsError):
            self.prepare()
        self.assertFalse(self.requests)

    def test_prepare_never_overwrites(self):
        self.prepare()
        before = {p.name: p.read_bytes() for p in self.slot.iterdir()}
        with self.assertRaises(FileExistsError):
            self.prepare()
        self.assertEqual(before, {p.name: p.read_bytes() for p in self.slot.iterdir()})

    def test_compression_limit_retains_failure(self):
        with mock.patch.object(qa, "MAX_BYTES", 20), self.assertRaises(qa.Refused):
            self.prepare()
        self.assertFalse((self.slot / "prepared.json").exists())
        self.assertLessEqual((self.slot / qa.slot_name("00")).stat().st_size, 20)

    def test_exact_64mib_boundary_without_allocating_it(self):
        output = io.BytesIO()
        writer = qa.BoundedWriter(output)
        writer.count = qa.MAX_BYTES - 1
        writer.write(b"a")
        self.assertEqual(writer.count, 67108864)
        with self.assertRaises(qa.Refused):
            writer.write(b"b")
        self.assertEqual(output.getvalue(), b"a")

    def test_source_symlink_hardlink_and_fifo_refused(self):
        path = self.run / "stdout.txt"
        original = self.base / "original"
        path.rename(original)
        for kind in ("symlink", "hardlink", "fifo"):
            if kind == "symlink":
                path.symlink_to(original)
            elif kind == "hardlink":
                os.link(original, path)
            else:
                os.mkfifo(path, 0o600)
            with self.subTest(kind=kind), qa.directory(self.run) as fd, self.assertRaises((OSError, qa.Refused)):
                with qa.read_file(fd, "stdout.txt"):
                    self.fail("unsafe source opened")
            path.unlink()  # Synthetic test fixtures only.

    def test_ancestor_symlink_and_nonprivate_spool_refused(self):
        link = self.base / "link"
        link.symlink_to(self.run, target_is_directory=True)
        with self.assertRaises(OSError):
            qa.prepare("00", link, self.spool)
        self.spool.chmod(0o755)
        with self.assertRaises(qa.Refused):
            self.prepare()

    def test_root_required(self):
        with mock.patch.object(qa.os, "geteuid", return_value=qa.OWNER + 1):
            with self.assertRaises(qa.Refused):
                self.prepare()
            with self.assertRaises(qa.Refused):
                self.put()

    def test_put_exact_wire_and_durable_journal(self):
        self.prepare()
        self.assertEqual(self.put()["outcome"], "stored")
        method, path, headers, body, journal_exists, mode = self.requests[0]
        self.assertEqual((method, path), ("PUT", "/artifacts/" + qa.slot_name("00")))
        self.assertTrue(journal_exists)
        self.assertEqual(mode, 0o400)
        self.assertEqual(headers.get_all("Authorization"), ["Bearer " + self.token])
        self.assertEqual(headers.get_all("Content-Length"), [str(len(body))])
        self.assertEqual(headers.get_all("X-Content-SHA256"), [hashlib.sha256(body).hexdigest()])
        for header in ("Transfer-Encoding", "Content-Encoding", "Accept-Encoding"):
            self.assertIsNone(headers.get(header))
        self.assertEqual(body, (self.slot / self.prepared["filename"]).read_bytes())
        self.assertEqual(json.loads((self.slot / "dispatch.json").read_bytes())["fixedContentLength"], len(body))
        with self.assertRaises(FileExistsError):
            self.put()
        self.assertEqual(len(self.requests), 1)

    def test_auth_malformed_and_wrong_permissions_never_dispatch(self):
        self.prepare()
        valid = self.auth.read_bytes()
        for data in (b"", b"Bearer token\n", valid + valid, valid.replace(b"Bearer", b"bearer"),
                     valid.replace(b"\n", b"\r\nX-Secret: bad\n"), b"x" * 1024):
            self.write(self.auth, data)
            with self.assertRaises(qa.Refused):
                self.put()
            self.assertFalse((self.slot / "dispatch.json").exists())
        self.write(self.auth, valid)
        self.auth.chmod(0o644)
        with self.assertRaises(qa.Refused):
            self.put()
        self.assertFalse(self.requests)

    def test_auth_wrong_owner_symlink_and_hardlink_refused(self):
        with qa.directory(self.base) as fd, mock.patch.object(qa, "OWNER", os.geteuid() + 1):
            with self.assertRaises(qa.Refused):
                with qa.read_file(fd, "auth", 0o600):
                    self.fail("wrong owner")
        original = self.base / "auth-original"
        self.auth.rename(original)
        self.auth.symlink_to(original)
        with self.assertRaises(OSError):
            qa.authorization()
        self.auth.unlink()
        os.link(original, self.auth)
        with self.assertRaises(qa.Refused):
            qa.authorization()

    def test_artifact_change_refused_before_dispatch(self):
        self.prepare()
        artifact = self.slot / self.prepared["filename"]
        artifact.chmod(0o600)
        artifact.write_bytes(b"replaced")
        artifact.chmod(0o400)
        with self.assertRaises(qa.Refused):
            self.put()
        self.assertFalse((self.slot / "dispatch.json").exists())
        self.assertFalse(self.requests)

    def test_oversize_or_mismatched_manifest_never_dispatches(self):
        self.prepare()
        path = self.slot / "prepared.json"
        for key, bad in (("bytes", 67108865), ("bytes", True), ("bytes", -1),
                         ("sha256", "A" * 64), ("filename", "probe.txt.gz"),
                         ("slot", "01"), ("origin", "https://example.invalid")):
            path.chmod(0o600)
            path.write_text(json.dumps(dict(self.prepared, **{key: bad})))
            path.chmod(0o400)
            with self.subTest(key=key, bad=bad), self.assertRaises(qa.Refused):
                self.put()
            self.assertFalse((self.slot / "dispatch.json").exists())
        self.assertFalse(self.requests)

    def test_duplicate_binding_json_never_reserves_slot(self):
        path = self.run / "orchestration.json"
        path.write_text('{"transcript_complete":true,"transcript_complete":false}')
        with self.assertRaises(qa.Refused):
            self.prepare()
        self.assertFalse(self.slot.exists())

    def test_concurrent_put_has_exactly_one_dispatch(self):
        self.prepare()
        barrier = threading.Barrier(2)
        results = []
        def put_once():
            barrier.wait()
            try:
                results.append(self.put()["outcome"])
            except FileExistsError:
                results.append("exclusive_reservation_blocked")
        threads = [threading.Thread(target=put_once) for _ in range(2)]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
        self.assertCountEqual(results, ["stored", "exclusive_reservation_blocked"])
        self.assertEqual(len(self.requests), 1)

    def test_interrupted_get_is_unknown_and_original_put_remains(self):
        self.prepare()
        self.put()
        before = (self.slot / "put.json").read_bytes()
        self.response_body = self.uploaded[:-1]
        self.replace_headers = {"Content-Length": str(self.prepared["bytes"])}
        self.assertEqual(self.reconcile()["outcome"], "unknown")
        self.assertEqual(before, (self.slot / "put.json").read_bytes())
        self.assertEqual([r[0] for r in self.requests], ["PUT", "GET"])
        with self.assertRaises(FileExistsError):
            self.put()

    def test_connection_failure_is_unknown_no_replay_and_no_secret_log(self):
        self.prepare()
        def broken_connection():
            self.assertTrue((self.slot / "dispatch.json").exists())
            raise OSError(self.token)
        with mock.patch.object(qa, "connection", side_effect=broken_connection):
            result = self.put()
        self.assertEqual(result["outcome"], "unknown")
        with self.assertRaises(FileExistsError):
            self.put()
        self.assertFalse(self.requests)
        for path in self.slot.iterdir():
            self.assertNotIn(self.token.encode(), path.read_bytes())

    def test_response_loss_then_explicit_reconcile_never_replays(self):
        self.prepare()
        self.drop_response = True
        self.assertEqual(self.put()["outcome"], "unknown")
        original = (self.slot / "put.json").read_bytes()
        self.assertEqual([row[0] for row in self.requests], ["PUT"])
        self.drop_response = False
        self.assertEqual(self.reconcile()["outcome"], "reconciled")
        self.assertEqual([row[0] for row in self.requests], ["PUT", "GET"])
        self.assertEqual(original, (self.slot / "put.json").read_bytes())
        for operation in (self.put, self.reconcile):
            with self.assertRaises(FileExistsError):
                operation()
        self.assertEqual(len(self.requests), 2)

    def test_interrupted_journal_never_replayed(self):
        self.prepare()
        self.write(self.slot / "dispatch.json", b'{"partial":')
        with self.assertRaises(FileExistsError):
            self.put()
        with self.assertRaises(qa.Refused):
            self.reconcile()
        self.assertFalse(self.requests)

    def test_crash_after_dispatch_can_reconcile_without_put_result(self):
        self.prepare()
        class Crash(BaseException):
            pass
        with mock.patch.object(qa, "connection", side_effect=Crash), self.assertRaises(Crash):
            self.put()
        self.assertFalse((self.slot / "put.json").exists())
        self.uploaded = (self.slot / self.prepared["filename"]).read_bytes()
        self.assertEqual(self.reconcile()["outcome"], "reconciled")
        self.assertEqual([r[0] for r in self.requests], ["GET"])

    def test_journal_fsync_failure_prevents_network(self):
        self.prepare()
        with mock.patch.object(qa.os, "fsync", side_effect=OSError("synthetic disk failure")):
            with self.assertRaises(OSError):
                self.put()
        self.assertTrue((self.slot / "dispatch.json").exists())
        self.assertFalse(self.requests)
        with self.assertRaises(FileExistsError):
            self.put()

    def test_reconcile_requires_matching_dispatch(self):
        self.prepare()
        with self.assertRaises(FileNotFoundError):
            self.reconcile()
        self.assertFalse(self.requests)

    def test_strict_receipt_rejects_duplicate_boolean_extra_and_nonfinite(self):
        self.prepare()
        expected = dict(qa.identity(self.prepared), status="stored")
        bodies = [b'{"bytes":1,"bytes":1}', json.dumps(dict(expected, bytes=True)).encode(),
                  json.dumps(dict(expected, extra="wrong")).encode(),
                  json.dumps(dict(expected, sha256="a" * 64)).encode(), b'{"bytes":NaN}']
        # Separate synthetic spools represent independent test fixtures, not retries.
        for index, body in enumerate(bodies):
            if index:
                self.spool = self.base / f"spool-{index}"
                self.spool.mkdir(mode=0o700)
                self.slot = self.spool / "00"
                self.prepare()
            self.response_body = body
            self.assertEqual(self.put()["outcome"], "unknown")
        self.assertEqual(len(self.requests), len(bodies))

    def test_non201_redirect_server_error_and_rejection_no_retry(self):
        for index, status in enumerate((200, 202, 301, 302, 307, 308, 401, 409, 422, 500)):
            if index:
                self.spool = self.base / f"spool-{index}"
                self.spool.mkdir(mode=0o700)
            self.slot = self.spool / "00"
            self.prepare()
            self.status = status
            self.extra_headers = [("Location", "https://example.invalid/must-never-follow")]
            self.response_body = self.token.encode()  # Even a credential-echoing error is not retained.
            result = self.put()
            self.assertEqual(result["outcome"], "rejected" if status in (401, 409, 422) else "unknown")
            self.assertNotIn(self.token, json.dumps(result))
            self.assertEqual(result["http_status"], status)
            with self.assertRaises(FileExistsError):
                self.put()
        self.assertEqual(len(self.requests), 10)

    def test_put_duplicate_header_truncated_and_encoded_receipts_unknown(self):
        cases = [("duplicate", [("Content-Length", "1")], {}, b"{}"),
                 ("encoded", [("Content-Encoding", "gzip")], {}, b"{}"),
                 ("chunked", [("Transfer-Encoding", "chunked")], {}, b"0\r\n\r\n"),
                 ("truncated", [], {"Content-Length": "100"}, b"{}")]
        for index, (_, extra, replace, body) in enumerate(cases):
            if index:
                self.spool = self.base / f"spool-{index}"
                self.spool.mkdir(mode=0o700)
            self.slot = self.spool / "00"
            self.prepare()
            self.extra_headers, self.replace_headers, self.response_body = extra, replace, body
            self.assertEqual(self.put()["outcome"], "unknown")

    def test_get_404_409_never_authorize_replay(self):
        for index, status in enumerate((404, 409)):
            if index:
                self.spool = self.base / f"spool-{index}"
                self.spool.mkdir(mode=0o700)
            self.slot = self.spool / "00"
            self.prepare()
            self.drop_response = True
            self.put()
            self.drop_response = False
            self.status = status
            result = self.reconcile()
            self.assertEqual((result["outcome"], result["http_status"]), ("unknown", status))
            with self.assertRaises(FileExistsError):
                self.put()

    def test_get_rejects_header_and_body_mismatch(self):
        cases = [("Content-Length", "1"), ("X-Content-SHA256", "A" * 64),
                 ("ETag", '"wrong"'), ("Content-Type", "text/html"), ("body", None),
                 ("duplicate", None), ("encoding", None), ("missing", None)]
        for index, (key, value) in enumerate(cases):
            if index:
                self.spool = self.base / f"spool-{index}"
                self.spool.mkdir(mode=0o700)
            self.slot = self.spool / "00"
            self.prepare()
            self.omit_headers, self.extra_headers, self.replace_headers = set(), [], {}
            self.response_body = None
            self.put()
            if key == "body":
                self.response_body = b"x" * self.prepared["bytes"]
            elif key == "duplicate":
                self.extra_headers = [("X-Content-SHA256", self.prepared["sha256"])]
            elif key == "encoding":
                self.extra_headers = [("Content-Encoding", "gzip")]
            elif key == "missing":
                self.omit_headers = {"Content-Length"}
            else:
                self.replace_headers = {key: value}
            self.assertEqual(self.reconcile()["outcome"], "unknown")

    def test_idle_send_handles_progress_and_stall_without_reconnect(self):
        client = qa.IdleHTTPSConnection(qa.HOST, timeout=30)
        sock = mock.Mock()
        sock.send.side_effect = [1, 1, 1]
        client.sock = sock
        client.send(b"abc")
        self.assertEqual([bytes(c.args[0]) for c in sock.send.call_args_list], [b"abc", b"bc", b"c"])
        sock.send.side_effect = socket.timeout()
        with self.assertRaises(socket.timeout):
            client.send(b"x")
        client.sock = None
        with mock.patch.object(client, "connect") as connect, self.assertRaises(qa.Refused):
            client.send(b"x")
        connect.assert_not_called()

    def test_production_connection_fixed_origin_verified_tls_and_idle_only(self):
        self.connection_patch.stop()
        client = qa.connection()
        self.assertEqual(client.host, qa.HOST)
        self.assertEqual(client.timeout, 30)
        self.assertEqual(client.auto_open, 0)
        self.assertTrue(client._context.check_hostname)
        self.assertEqual(client._context.verify_mode, qa.ssl.CERT_REQUIRED)
        self.assertNotIn("deadline", vars(client))
        client.close()


if __name__ == "__main__":
    unittest.main(verbosity=2)
