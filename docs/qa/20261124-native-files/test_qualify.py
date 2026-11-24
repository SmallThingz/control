"""Harness safety tests; temporary files are owned and confined to this QA directory."""
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import socket
import struct
import sys
import tempfile
import unittest
from unittest import mock

import qualify as qa

HERE = Path(__file__).resolve().parent


class SafetyTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="harness-test-", dir=HERE)
        self.parent = Path(self.temp.name)
        self.addCleanup(self.temp.cleanup)

    def helper(self, code):
        path = self.parent / "fake-helper"
        data = ("#!" + sys.executable + "\n" + code + "\n").encode()
        path.write_bytes(data)
        path.chmod(0o700)
        helper = qa.PinnedHelper(path, qa.sha(data))
        self.addCleanup(helper.close)
        return helper

    @contextlib.contextmanager
    def fixture(self):
        fixture = qa.Fixture(self.parent)
        try:
            yield fixture
        finally:
            receipt = fixture.cleanup()
            self.assertEqual("ok", receipt["status"], receipt)

    def args(self, helper, candidate_hash=None):
        return ["--baseline", str(helper.path), "--candidate", str(helper.path),
                "--baseline-sha256", helper.digest, "--candidate-sha256", candidate_hash or helper.digest,
                "--fixture-parent", str(self.parent), "--mode", "host", "--backend", "posix"]

    def test_both_hashes_checked_before_fixture_creation_or_execution(self):
        marker = self.parent / "executed"
        helper = self.helper("from pathlib import Path\nPath(" + repr(str(marker)) + ").write_text('ran')")
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            code = qa.main(self.args(helper, "0" * 64))
        report = json.loads(output.getvalue())
        self.assertEqual(1, code)
        self.assertEqual("not_created", report["cleanup"]["status"])
        self.assertEqual("helper_hash_mismatch", report["failures"][0]["code"])
        self.assertFalse(marker.exists())
        self.assertEqual([], list(self.parent.glob("rc-native-qa-*")))

    def test_outside_and_context_requests_are_rejected_without_lookup(self):
        with self.fixture() as f:
            for request in [dict(op="read", path=str(self.parent / "outside")),
                            dict(op="read", path=str(f.path / ".." / "outside")),
                            dict(op="context", path=str(f.path)),
                            dict(op="cd", cwd=str(self.parent), path=".")]:
                with self.assertRaises(qa.CheckError):
                    f.validate_request(request)

    def test_fixture_cleanup_unlinks_links_without_following_them(self):
        f = qa.Fixture(self.parent)
        f.put("baseline.target", b"owned")
        os.symlink("baseline.target", "baseline.link", dir_fd=f.fd)
        receipt = f.cleanup()
        self.assertEqual("ok", receipt["status"])
        self.assertEqual(2, receipt["unlinked_entries"])
        self.assertFalse(f.path.exists())
        self.assertTrue(self.parent.exists())

    def test_ignored_chmod_probe_does_not_mutate_the_guarded_write_target(self):
        with self.fixture() as f:
            name = "candidate.functional.txt"
            f.put(name, b"original")
            before = os.stat(name, dir_fd=f.fd)
            with mock.patch.object(qa.os, "fchmod", return_value=None) as ignored:
                probe = f.probe_mode("candidate", 0o640)
            after = os.stat(name, dir_fd=f.fd)
            self.assertEqual(1, ignored.call_count)
            self.assertFalse(probe["requested_mode_applied"])
            self.assertTrue(probe["separate_probe_file"])
            self.assertEqual(0o600, probe["observed"]["mode"])
            self.assertEqual((before.st_ino, before.st_mtime_ns, before.st_ctime_ns),
                             (after.st_ino, after.st_mtime_ns, after.st_ctime_ns))
            self.assertEqual(b"original", f.get(name))

    def test_consumed_retained_cursor_cannot_hide_new_stages_or_cleanup_entries(self):
        f = qa.Fixture(self.parent)
        f.put("baseline.first", b"owned")
        real_listdir = os.listdir
        scans = []

        def consuming_listdir(fd):
            # Model the observed Android failure: retained-fd scans do not rewind a
            # consumed cursor. Use the real kernel offset so dup(self.fd) also fails.
            scans.append(fd)
            if os.lseek(fd, 0, os.SEEK_CUR) != 0:
                return []
            names = real_listdir(fd)
            os.lseek(fd, 1, os.SEEK_SET)
            return names

        with mock.patch.object(qa.os, "listdir", side_effect=consuming_listdir):
            try:
                # Positive control: this reproduces the old zero-entry scan despite a file.
                self.assertEqual(["baseline.first"], os.listdir(f.fd))
                self.assertEqual([], os.listdir(f.fd))
                self.assertEqual(["baseline.first"], f.entries())
                self.assertEqual([], f.stages())
                stage = ".rc-file-0123456789abcdef"
                fd = os.open(stage, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600, dir_fd=f.fd)
                os.close(fd)
                self.assertEqual([stage], f.stages())
                self.assertEqual([stage], f.stages())
                f.put("candidate.later", b"added after earlier scans")
                self.assertEqual({"baseline.first", "candidate.later", stage}, set(f.entries()))
                self.assertEqual(1, os.lseek(f.fd, 0, os.SEEK_CUR))
            finally:
                receipt = f.cleanup()
        self.assertEqual("ok", receipt["status"], receipt)
        self.assertEqual(3, receipt["unlinked_entries"])
        self.assertFalse(f.path.exists())
        self.assertTrue(all(fd != f.fd for fd in scans[2:]))

    def test_failed_fresh_enumeration_closes_scan_fd_and_keeps_anchor_open(self):
        with self.fixture() as f:
            f.put("candidate.file", b"owned")
            scan_fds = []
            def fail(fd):
                scan_fds.append(fd)
                raise OSError(5, "synthetic enumeration failure")
            with mock.patch.object(qa.os, "listdir", side_effect=fail):
                with self.assertRaises(OSError):
                    f.entries()
            self.assertNotEqual(f.fd, scan_fds[0])
            with self.assertRaises(OSError):
                os.fstat(scan_fds[0])
            self.assertEqual(f.identity.st_ino, os.fstat(f.fd).st_ino)
            self.assertEqual(["candidate.file"], f.entries())

    def test_cleanup_keeps_replacement_directory_and_uses_pinned_original(self):
        f = qa.Fixture(self.parent)
        f.put("candidate.file", b"owned")
        moved = self.parent / "moved-owned-root"
        f.path.rename(moved)
        f.path.mkdir()
        sentinel = f.path / "replacement"
        sentinel.write_bytes(b"leave this replacement alone")
        receipt = f.cleanup()
        self.assertEqual("failed", receipt["status"])
        self.assertEqual(b"leave this replacement alone", sentinel.read_bytes())
        self.assertEqual([], list(moved.iterdir()))
        self.assertEqual("cleanup_identity_changed", receipt["errors"][0]["code"])

    def test_changed_helper_is_rejected_and_no_child_runs(self):
        helper = self.helper("raise SystemExit(0)")
        helper.path.write_text("changed")
        with self.fixture() as f:
            with self.assertRaisesRegex(qa.CheckError, "helper_changed"):
                qa.invoke(helper, dict(op="cd", path=".", cwd=str(f.path)), f, 1)

    def test_child_environment_strips_termux_linker_paths(self):
        helper = self.helper("import json,os,sys\nr=json.load(sys.stdin)\nprint(json.dumps({"
                             "'uid':os.getuid(),'op':'cd','status':'ok','cwd':r['file']['cwd'],"
                             "'ld_present':any(k.startswith('LD_') for k in os.environ)}))")
        with self.fixture() as f, mock.patch.dict(os.environ, {"LD_LIBRARY_PATH": "/synthetic", "LD_PRELOAD": "/synthetic"}):
            sample, reply = qa.invoke(helper, dict(op="cd", path=".", cwd=str(f.path)), f, 2)
            self.assertEqual(0, sample["returncode"])
            self.assertFalse(reply["ld_present"])
            self.assertEqual(os.getuid(), reply["uid"])
            self.assertEqual([], sample["transport_failures"])

    def test_timeout_kills_and_reaps_the_owned_child(self):
        helper = self.helper("import time\ntime.sleep(30)")
        processes = []
        real_popen = qa.subprocess.Popen
        def spawn(*args, **kwargs):
            proc = real_popen(*args, **kwargs)
            processes.append(proc)
            return proc
        with self.fixture() as f, mock.patch.object(qa.subprocess, "Popen", side_effect=spawn):
            sample, _ = qa.invoke(helper, dict(op="cd", path=".", cwd=str(f.path)), f, 0.05)
        self.assertIn("helper_timeout", sample["transport_failures"])
        self.assertLess(sample["returncode"], 0)
        self.assertIsNotNone(processes[0].poll())

    def test_output_is_bounded_and_raw_content_never_enters_record(self):
        helper = self.helper("import sys\nsys.stdout.write('SYNTHETIC_PRIVATE_VALUE' * 10000)")
        with self.fixture() as f:
            sample, _ = qa.invoke(helper, dict(op="cd", path=".", cwd=str(f.path)), f, 2)
            self.assertIn("helper_output_limit", sample["transport_failures"])
            self.assertLessEqual(sample["stdout_bytes"], qa.MAX_CAPTURE + 8192)
            self.assertNotIn("SYNTHETIC_PRIVATE_VALUE", json.dumps(sample))

    def test_unknown_error_and_stderr_are_not_serialized(self):
        helper = self.helper("import sys,json\nprint(json.dumps({'status':'error','error':'SYNTHETIC_PRIVATE_VALUE'}))"
                             "\nsys.stderr.write('SYNTHETIC_PRIVATE_VALUE')")
        with self.fixture() as f:
            args = qa.parser().parse_args(self.args(helper))
            report = {"samples": []}
            run = qa.Run(args, {"baseline": helper}, f, report)
            run.call("baseline", "probe", 0, dict(op="cd", path=".", cwd=str(f.path)))
            self.assertEqual("fail", report["samples"][0]["status"])
            self.assertNotIn("SYNTHETIC_PRIVATE_VALUE", json.dumps(report))

    def test_only_explicit_unsupported_operations_are_skipped(self):
        helper = self.helper("raise SystemExit(1)")
        with self.fixture() as f:
            args = qa.parser().parse_args(self.args(helper) + ["--baseline-unsupported", "transfer"])
            report = {"samples": []}
            run = qa.Run(args, {"baseline": helper}, f, report)
            run.call("baseline", "binary", 0, dict(op="transfer", kind="download", path=str(f.file("baseline.a"))), data=b"x")
            run.call("baseline", "cd", 0, dict(op="cd", path=".", cwd=str(f.path)))
            self.assertEqual(["skip", "fail"], [s["status"] for s in report["samples"]])
            self.assertIn("nonzero_exit", report["samples"][1]["failures"])

    def test_response_boolean_uid_and_new_fields_are_not_accepted_as_v1(self):
        helper = self.helper("import json,sys\nr=json.load(sys.stdin)\n"
                             "print(json.dumps({'uid':False,'op':'cd','status':'ok','cwd':r['file']['cwd'],'future':1}))")
        with self.fixture() as f:
            args = qa.parser().parse_args(self.args(helper))
            report = {"samples": []}
            run = qa.Run(args, {"baseline": helper}, f, report)
            run.call("baseline", "cd", 0, dict(op="cd", path=".", cwd=str(f.path)))
            self.assertIn("uid", report["samples"][0]["failures"])
            self.assertIn("reply_fields", report["samples"][0]["failures"])

    def test_malformed_binary_frame_fails_and_socket_thread_retires(self):
        with self.fixture() as f:
            for packet, expected in [(struct.pack("!I", qa.CHUNK + 1), "wire_size"),
                                     (struct.pack("!I", 4) + b"ab", "wire_eof")]:
                exchange = qa.BinaryExchange("download", b"abcd", f, 1)
                exchange.start()
                with socket.create_connection(("127.0.0.1", exchange.port), timeout=1) as client:
                    client.sendall(exchange.key.encode("ascii"))
                    self.assertEqual(b"\x01", client.recv(1))
                    client.sendall(packet)
                exchange.close()
                self.assertIn(expected, exchange.errors)
                self.assertFalse(exchange.thread.is_alive())

    def test_interruption_reports_failure_and_cleans_fixture(self):
        helper = self.helper("raise SystemExit(0)")
        output = io.StringIO()
        with contextlib.redirect_stdout(output), mock.patch.object(qa.Run, "functional", side_effect=KeyboardInterrupt):
            code = qa.main(self.args(helper))
        report = json.loads(output.getvalue())
        self.assertEqual(1, code)
        self.assertEqual("ok", report["cleanup"]["status"])
        self.assertEqual("KeyboardInterrupt", report["failures"][0]["code"])
        self.assertEqual([], list(self.parent.glob("rc-native-qa-*")))

    def test_staging_leak_is_failed_and_retired_before_next_sample(self):
        helper = self.helper("import json,os,sys\nr=json.load(sys.stdin)\n"
                             "open('.rc-file-0000000000000000','wb').write(b'owned stage')\n"
                             "print(json.dumps({'uid':os.getuid(),'op':'cd','status':'ok','cwd':r['file']['cwd']}))")
        with self.fixture() as f:
            args = qa.parser().parse_args(self.args(helper))
            report = {"samples": []}
            run = qa.Run(args, {"baseline": helper}, f, report)
            for index in range(2):
                run.call("baseline", "cd", index, dict(op="cd", path=".", cwd=str(f.path)))
                row = report["samples"][-1]
                self.assertEqual("fail", row["status"])
                self.assertEqual(["staging_leak"], row["failures"])
                self.assertEqual(0, row["preexisting_stage_count"])
                self.assertEqual(1, row["staging_artifacts_cleaned"])
                self.assertEqual([], f.stages())

    def test_nearest_rank_p95_and_success_only_complete_pairs(self):
        self.assertEqual({"n": 4, "median": 2.5, "p95_nearest_rank": 100}, qa.distribution([100, 3, 1, 2]))
        self.assertEqual(None, qa.distribution([])["median"])
        rows = [dict(phase="benchmark", role="baseline", workload="small_read", iteration=0,
                     status="pass", wall_ns=10, child_user_s=0.1, child_system_s=0.2),
                dict(phase="benchmark", role="candidate", workload="small_read", iteration=0,
                     status="pass", wall_ns=12, child_user_s=0.1, child_system_s=0.2),
                dict(phase="benchmark", role="candidate", workload="small_read", iteration=1,
                     status="fail", wall_ns=1000)]
        summary, pairs = qa.summarize(rows)
        self.assertEqual(1, summary["candidate:small_read"]["failed"])
        self.assertEqual(12, summary["candidate:small_read"]["wall_ns_success_only"]["median"])
        self.assertEqual(1, pairs["small_read"]["complete_pairs"])
        self.assertEqual(2, pairs["small_read"]["candidate_minus_baseline_wall_ns"]["median"])


if __name__ == "__main__":
    unittest.main()
