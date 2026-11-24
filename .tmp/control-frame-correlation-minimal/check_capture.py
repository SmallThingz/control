"""Host-only command-mocked ownership/failure checks. No Android commands run."""
import importlib.util
import json
from pathlib import Path
import subprocess
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("capture", ROOT / "capture.py")
capture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(capture)


class ConfigurationChecks(unittest.TestCase):
    def setUp(self):
        self.config = capture.CONFIG.read_text()
        self.probe = ROOT.parent / "control-performance-campaign/diagnostic-continuation/perfetto-query.txt"
        self.fixture = tempfile.TemporaryDirectory(prefix="config-check-", dir=ROOT)
        self.addCleanup(self.fixture.cleanup)

    def check_text(self, text):
        path = Path(self.fixture.name) / "capture.pbtxt"
        path.write_text(text)
        with patch.object(capture, "CONFIG", path):
            return capture.check(self.probe)

    def test_retained_probe_supports_on_demand_profile(self):
        result = capture.check(self.probe)
        self.assertIn("linux.process_stats", result["sources"])
        self.assertEqual(result["process_metadata_scope"], "session_ftrace_observed_pids_not_qa_only")
        self.assertTrue(result["global_metadata_private"])
        self.assertEqual(result["snapshot_interval_ms"], 1000)
        self.assertFalse(result["device_executed"])

    def test_all_process_scan_and_polling_are_rejected(self):
        for before, after in (("scan_all_processes_on_start: false", "scan_all_processes_on_start: true"),
                              ("proc_stats_poll_ms: 0", "proc_stats_poll_ms: 1000")):
            with self.subTest(after=after), self.assertRaisesRegex(ValueError, "process_stats_config"):
                self.check_text(self.config.replace(before, after))

    def test_birth_capture_and_on_demand_path_cannot_be_disabled(self):
        for replacement in ("", "record_process_age: false",
                            "record_process_age: true\n    quirks: DISABLE_ON_DEMAND"):
            with self.subTest(replacement=replacement), self.assertRaisesRegex(ValueError, "process_stats_config"):
                self.check_text(self.config.replace("record_process_age: true", replacement))

    def test_extra_process_collectors_and_duplicate_settings_are_rejected(self):
        for extra in ("resolve_process_fds: true", "scan_smaps_rollup: true",
                      "record_process_runtime: true", "scan_all_processes_on_start: true"):
            with self.subTest(extra=extra), self.assertRaisesRegex(ValueError, "process_stats_config"):
                self.check_text(self.config.replace("record_process_age: true", "record_process_age: true\n    " + extra))

    def test_snapshot_cadence_and_default_trace_clock_are_fixed(self):
        for replacement in ("", "snapshot_interval_ms: 0", "snapshot_interval_ms: 10000",
                            "snapshot_interval_ms: 1000 primary_trace_clock: BUILTIN_CLOCK_MONOTONIC"):
            with self.subTest(replacement=replacement), self.assertRaisesRegex(ValueError, "builtin_data_sources"):
                self.check_text(self.config.replace("snapshot_interval_ms: 1000", replacement))

    def test_source_expansion_and_duplicate_blocks_are_rejected(self):
        for extra in ('data_sources { config { name: "linux.sys_stats" } }',
                      'data_sources { config { name: "linux.process_stats" } }',
                      'process_stats_config { record_process_age: true }',
                      'builtin_data_sources { snapshot_interval_ms: 1000 }'):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                self.check_text(self.config + "\n" + extra)

    def test_changed_retained_probe_is_rejected(self):
        path = Path(self.fixture.name) / "probe.txt"
        path.write_text(self.probe.read_text().replace("linux.process_stats", "unavailable.process_stats"))
        with self.assertRaisesRegex(ValueError, "retained probe hash mismatch"):
            capture.check(path)


class CaptureChecks(unittest.TestCase):
    def setUp(self):
        self.fixture = tempfile.TemporaryDirectory(prefix="host-check-", dir=ROOT)
        self.addCleanup(self.fixture.cleanup)
        self.out = Path(self.fixture.name) / "attempt"
        self.binding = {
            "planned_attempt_id": "diagnostic-frame-host-check",
            "parameters": {"class": capture.SELECTION, "controlqa_mode": "perf-active",
                           "controlqa_contract": "control-physical-perf-v2",
                           "controlqa_app_sha256": "1" * 64, "controlqa_test_sha256": "2" * 64,
                           "controlqa_source_revision": "3" * 40, "controlqa_library_revision": "4" * 40},
            "armed_status": {"qa_target_package": capture.PACKAGE},
            "launch_argv": ["synthetic-owned-launch"],
        }
        self.guard = dict(onboarding_complete=True, owned_qa_window_scope=True,
                          focus_input_conflict_guard_passed=True)
        self.commands = []
        self.codes = [0, 0, 0]
        # Replace ONLY this private module's dependency, not global subprocess.
        self.mock = patch.object(capture, "subprocess",
                                 SimpleNamespace(run=self.command, STDOUT=subprocess.STDOUT)).start()
        self.addCleanup(patch.stopall)
        patch.object(capture, "os", SimpleNamespace(**dict(vars(capture.os), geteuid=lambda: 0))).start()

    def command(self, argv, **kwargs):
        self.assertEqual(argv[0], "/system/bin/perfetto")
        self.assertNotIn("timeout", kwargs)
        self.assertNotIn("shell", kwargs)
        self.commands.append(argv)
        kwargs["stdout"].write(b"synthetic command output\n")
        return subprocess.CompletedProcess(argv, self.codes.pop(0))

    def start(self, owner):
        # Only the runtime CM binary existence check is bypassed; no process runs.
        def path(value):
            return SimpleNamespace(is_file=lambda: True) if value == "/system/bin/perfetto" else Path(value)
        with patch.object(capture, "Path", side_effect=path):
            return owner.start()

    def test_exact_session_start_before_launch_and_stop(self):
        owner = capture.OwnedTrace(self.out, self.binding, self.guard)
        self.start(owner)
        self.assertEqual(len(self.commands), 1)
        receipt = owner.close()
        self.assertIn("--detach=" + owner.key, self.commands[0])
        self.assertEqual(self.commands[1], ["/system/bin/perfetto", "--is_detached=" + owner.key])
        self.assertEqual(self.commands[2], ["/system/bin/perfetto", "--attach=" + owner.key, "--stop"])
        self.assertTrue(receipt["stop_confirmed"])
        self.assertFalse(receipt["campaign_acceptance"])
        self.assertTrue(receipt["requires_trace_validation"])

    def test_failed_start_preserves_failure_never_launches(self):
        self.codes = [1, 2]
        owner = capture.OwnedTrace(self.out, self.binding, self.guard)
        with self.assertRaises(ValueError):
            self.start(owner)
        receipt = owner.close()
        self.assertEqual(receipt["start_exit"], 1)
        self.assertFalse(receipt["trace_detach_acknowledged"])
        self.assertEqual(receipt["session_end_state"], "not_reattachable")
        self.assertIn("trace detach/start failed", receipt["errors"])
        self.assertEqual(len(self.commands), 2)
        self.assertEqual(json.loads((self.out / "capture-receipt.json").read_text()), receipt)

    def test_bounded_expiry_skips_stop_without_claiming_trace_success(self):
        self.codes = [0, 2]
        owner = capture.OwnedTrace(self.out, self.binding, self.guard)
        self.start(owner)
        owner.receipt["detach_ack_monotonic_ns"] = capture.time.monotonic_ns() - 16_000_000_000
        receipt = owner.close()
        self.assertEqual(receipt["session_end_state"], "not_reattachable")
        self.assertTrue(receipt["duration_elapsed_after_detach_ack"])
        self.assertNotIn("stop_exit", receipt)
        self.assertFalse(receipt["errors"])
        self.assertTrue(receipt["requires_trace_validation"])

    def test_status_error_stays_unknown_without_stop(self):
        self.codes = [0, 1]
        owner = capture.OwnedTrace(self.out, self.binding, self.guard)
        self.start(owner)
        receipt = owner.close()
        self.assertEqual(receipt["session_end_state"], "unknown")
        self.assertNotIn("stop_exit", receipt)
        self.assertTrue(receipt["errors"])

    def test_expiry_racing_status_is_distinct_from_generic_stop_error(self):
        self.codes = [0, 0, 2]
        owner = capture.OwnedTrace(self.out, self.binding, self.guard)
        self.start(owner)
        receipt = owner.close()
        self.assertEqual(receipt["session_end_state"], "not_reattachable_at_stop")
        self.assertEqual(receipt["stop_exit"], 2)
        self.assertFalse(receipt["errors"])

    def test_generic_stop_error_remains_unknown(self):
        self.codes = [0, 0, 1]
        owner = capture.OwnedTrace(self.out, self.binding, self.guard)
        self.start(owner)
        receipt = owner.close()
        self.assertEqual(receipt["session_end_state"], "unknown")
        self.assertTrue(receipt["errors"])

    def test_no_arm_no_process_and_no_replay(self):
        owner = capture.OwnedTrace(self.out, self.binding, self.guard)
        receipt = owner.close()
        self.assertFalse(receipt["trace_start_attempted"])
        self.assertEqual(self.commands, [])
        with self.assertRaises(FileExistsError):
            capture.OwnedTrace(self.out, self.binding, self.guard)

    def test_campaign_and_unadmitted_scope_refused(self):
        self.binding["planned_attempt_id"] = "replacement-01-candidate"
        with self.assertRaises(ValueError):
            capture.OwnedTrace(self.out, self.binding, self.guard)
        self.binding["planned_attempt_id"] = "diagnostic-frame-check"
        self.guard["focus_input_conflict_guard_passed"] = False
        with self.assertRaises(ValueError):
            capture.OwnedTrace(self.out, self.binding, self.guard)
        self.assertEqual(self.commands, [])

    def test_busy_phone_with_owned_window_is_admitted(self):
        self.guard.update(phone_idle=False, background_video=True)
        owner = capture.OwnedTrace(self.out, self.binding, self.guard)
        self.assertEqual(owner.close()["session_end_state"], "not_started")

    def test_start_only_one_shot(self):
        owner = capture.OwnedTrace(self.out, self.binding, self.guard)
        self.assertEqual(self.commands, [])
        self.start(owner)
        self.assertEqual(owner.receipt["start_boundary"], "after_original_guard_before_helper_probe")
        self.assertFalse(hasattr(owner, "launch"))
        with self.assertRaises(ValueError):
            self.start(owner)
        owner.close()


if __name__ == "__main__":
    unittest.main(verbosity=2)
