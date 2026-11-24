"""Offline dispatch-boundary regressions; no ADB/device/Gradle operations."""
import copy
import importlib.util
import io
import json
import os
from pathlib import Path
import socket
import struct
import tempfile
import time
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("normal_resume_driver", HERE / "run_normal_resume.py")
d = importlib.util.module_from_spec(spec)
spec.loader.exec_module(d)
ENGINE = HERE.parent / "control-usb-e4" / "usb_stage_install.py"


def packet(kind, data):
    return struct.pack("<BI", kind, len(data)) + data


class Stream:
    def __init__(self, raw):
        self.raw = io.BytesIO(raw)

    def recv(self, size):
        return self.raw.read(min(733, size))


class RuntimeDriverTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="normal-resume-offline-", dir=HERE)
        self.base = Path(self.temp.name)
        self.state = self.base / "attempt-synthetic"
        self.old_umask = os.umask(0o077)
        self.network = patch.object(socket.socket, "connect", side_effect=AssertionError("no network"))
        self.network.start()
        self.engine = d.load_engine(ENGINE)
        self.close = self.base / "root-close.json"
        self.close.write_text('{"synthetic_fixture_only": true}\n')
        self.close.chmod(0o600)
        self.admission = d.description()["admission"]
        self.admission.update(allowed=True, attempt_id=self.state.name,
                              not_after_host_wall_ns=time.time_ns() + 60_000_000_000,
                              closed_task_receipt_sha256=d.sha(self.close.read_bytes()), qa_uid=11519)
        self.admission["device"]["transport"]["transport_id"] = 7
        self.admission["device"]["boot_id"] = "synthetic-boot-not-a-device-observation"
        self.admission["checks"] = dict.fromkeys(d.CHECKS, True)
        self.path = self.base / "root-admission.json"
        self.write_admission()
        self.identity = copy.deepcopy(self.admission["device"])
        self.target = dict(uid=11519, apk=dict(sha256=d.PROFILE["app_sha256"]))
        self.engine.identity = lambda adb: self.identity
        self.engine.package_identity = lambda adb, package: self.target
        self.engine.request = lambda stream, service: None  # Exact service-send boundary.
        self.before_service_request = lambda: None
        self.calls, self.connections = [], []
        self.stdout, self.stderr = b"\x00\xff\n" * 400_000, b"stderr\x80\x00\r\n"
        self.wire = packet(1, self.stdout) + packet(2, self.stderr) + packet(3, b"\x00")
        outer = self

        class FakeAdb:
            def __init__(self):
                outer.connections.append(True)
                self.selected = outer.identity["transport"]

            def shell(self, argv, *, sinks):
                unknown = json.loads((outer.state / "instrument.unknown.json").read_text())
                outer.assertEqual(unknown["outcome"], "unknown")
                outer.assertFalse(unknown["retry_allowed"])
                outer.before_service_request()
                outer.engine.request(None, "shell,v2,raw:" + outer.engine.shlex.join(argv))
                outer.calls.append(argv)
                code = outer.engine.shell_packets(Stream(outer.wire), *sinks)
                return dict(exit_code=code)

        self.engine.Adb = FakeAdb

    def tearDown(self):
        self.network.stop()
        os.umask(self.old_umask)
        self.temp.cleanup()  # Only generated synthetic fixtures, never real receipts.

    def write_admission(self):
        self.path.write_text(json.dumps(self.admission))
        self.path.chmod(0o600)

    def run_once(self):
        return d.run(self.engine, self.state, self.path, self.close)

    def test_binary_sinks_unknown_before_whole_class_dispatch_and_private_retention(self):
        self.assertEqual(self.run_once(), 0)
        self.assertEqual(self.calls, [d.ARGV])
        self.assertEqual(d.ARGV[:6], ["/system/bin/am", "instrument", "-w", "-r", "--user", "0"])
        self.assertEqual(d.ARGV.count("-e"), 8)
        self.assertIn("dev.aicore.app.phone.qa.ControlNormalAppResumeTest", d.ARGV)
        self.assertFalse(any("#" in x for x in d.ARGV))
        self.assertIn(d.PROFILE["test_sha256"], d.ARGV)
        for suffix, expected in (("stdout", self.stdout), ("stderr", self.stderr)):
            self.assertEqual((self.state / ("instrument." + suffix)).read_bytes(), expected)
        for path in self.state.iterdir():
            self.assertEqual(path.stat().st_mode & 0o777, 0o600)
        self.assertEqual(self.state.stat().st_mode & 0o777, 0o700)
        terminal = json.loads((self.state / "instrument.terminal.json").read_text())
        self.assertTrue(terminal["output_drained"])
        self.assertFalse(terminal["production_ready"])
        self.assertEqual(terminal["stdout_sha256"], d.sha(self.stdout))
        self.assertTrue((self.state / "instrument.unknown.json").exists())

    def test_missing_exit_retains_partial_binary_output_and_unknown_without_retry(self):
        self.wire = packet(1, b"partial\xff") + packet(2, b"diagnostic\x00")
        self.assertEqual(self.run_once(), 1)
        self.assertEqual(len(self.calls), 1)
        self.assertEqual((self.state / "instrument.stdout").read_bytes(), b"partial\xff")
        self.assertEqual((self.state / "instrument.stderr").read_bytes(), b"diagnostic\x00")
        self.assertFalse((self.state / "instrument.terminal.json").exists())
        self.assertEqual(json.loads((self.state / "held.json").read_text())["outcome"], "unknown")
        with self.assertRaises(FileExistsError):
            self.run_once()
        self.assertEqual(len(self.calls), 1)

    def test_nonzero_retains_terminal_and_never_retries(self):
        self.wire = packet(1, b"failed") + packet(3, b"\x07")
        self.assertEqual(self.run_once(), 1)
        self.assertEqual(len(self.calls), 1)
        self.assertEqual(json.loads((self.state / "instrument.terminal.json").read_text())["exit_code"], 7)

    def test_packet_after_exit_stays_unknown(self):
        self.wire = packet(3, b"\x00") + packet(1, b"late")
        self.assertEqual(self.run_once(), 1)
        self.assertFalse((self.state / "instrument.terminal.json").exists())

    def test_false_or_truthy_nonboolean_admission_never_connects_or_prepares(self):
        for value in (False, None, 1, "true", "false"):
            with self.subTest(value=value):
                self.admission["allowed"] = value
                self.write_admission()
                with self.assertRaises(self.engine.Hold):
                    self.run_once()
                self.assertFalse(self.connections)
                self.assertFalse(self.state.exists())

    def test_every_fixture_gate_is_strict(self):
        for key in d.CHECKS:
            with self.subTest(key=key):
                self.admission["checks"][key] = "true"
                self.write_admission()
                with self.assertRaises(self.engine.Hold):
                    self.run_once()
                self.admission["checks"][key] = True
        self.assertFalse(self.connections)

    def test_close_receipt_and_attempt_and_source_bindings(self):
        original = copy.deepcopy(self.admission)
        for key, value in (("closed_task_receipt_sha256", "0" * 64), ("attempt_id", "other"),
                           ("driver_sha256", "0" * 64), ("profile", {}), ("qa_uid", True),
                           ("closed_task_id", 8831)):
            with self.subTest(key=key):
                self.admission = dict(original, **{key: value})
                self.write_admission()
                with self.assertRaises(self.engine.Hold):
                    self.run_once()
        self.assertFalse(self.connections)

    def test_changed_transport_is_held_before_instrumentation(self):
        self.identity["transport"]["transport_id"] = 8
        self.assertEqual(self.run_once(), 1)
        self.assertFalse(self.calls)

    def test_changed_dynamic_uid_is_held(self):
        self.target["uid"] = 11520
        self.assertEqual(self.run_once(), 1)
        self.assertFalse(self.calls)

    def test_matching_new_installed_uid_is_supported(self):
        self.admission["qa_uid"] = self.target["uid"] = 11601
        self.write_admission()
        self.assertEqual(self.run_once(), 0)
        self.assertEqual(len(self.calls), 1)

    def test_expiry_after_preflight_is_rechecked(self):
        def expired(adb, package):
            self.admission["not_after_host_wall_ns"] = 0
            self.write_admission()
            return self.target
        self.engine.package_identity = expired
        self.assertEqual(self.run_once(), 1)
        self.assertFalse(self.calls)

    def test_expiry_after_unknown_write_still_never_dispatches(self):
        save = self.engine.save
        with patch.object(d.time, "time_ns", return_value=1) as now:
            def save_then_expire(state, name, value):
                save(state, name, value)
                if name == "instrument.unknown.json":
                    now.return_value = self.admission["not_after_host_wall_ns"]
            self.engine.save = save_then_expire
            self.assertEqual(self.run_once(), 1)
        self.assertFalse(self.calls)
        self.assertTrue((self.state / "instrument.unknown.json").exists())
        self.assertEqual(json.loads((self.state / "held.json").read_text())["outcome"], "not_dispatched")

    def test_engine_change_rejects_before_exec(self):
        changed = self.base / "modified-engine.py"
        changed.write_bytes(ENGINE.read_bytes() + b"\nraise AssertionError('must not execute')\n")
        with self.assertRaisesRegex(ValueError, "frozen_engine_mismatch"):
            d.load_engine(changed)

    def test_expiry_during_transport_selection_prevents_service_request(self):
        with patch.object(d.time, "time_ns", return_value=1) as now:
            self.before_service_request = lambda: setattr(now, "return_value", self.admission["not_after_host_wall_ns"])
            self.assertEqual(self.run_once(), 1)
        self.assertFalse(self.calls)
        self.assertEqual(json.loads((self.state / "held.json").read_text())["outcome"], "not_dispatched")


if __name__ == "__main__":
    unittest.main(verbosity=2)
