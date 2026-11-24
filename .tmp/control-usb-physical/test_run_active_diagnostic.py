"""Candidate-only host controls; pinned transport harness, no device or JVM run."""
import contextlib
import copy
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
DRIVER = HERE / "run_active_diagnostic.py"
DRIVER_SHA = hashlib.sha256(DRIVER.read_bytes()).hexdigest()
HARNESS = HERE / "test_run_ime.py"
HARNESS_SHA = "065e989a25f13cf6e67c83310aea0df08e367af7a420b208929270a7cc2bb666"


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    result = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(result)
    return result


assert hashlib.sha256(HARNESS.read_bytes()).hexdigest() == HARNESS_SHA
h = load("pinned_ime_transport_harness", HARNESS)
d = load("active_diagnostic_under_test", DRIVER)


class ActiveDiagnosticControls(h.RunControls):
    # Inherited integration cases exercise THIS candidate, not the IME driver.
    # They use the real f07 ArmedLaunch/f6 parser and forbid socket creation.
    def setUp(self):
        for key, value in (("d", d), ("DRIVER", DRIVER), ("DRIVER_SHA", DRIVER_SHA)):
            p = patch.object(h, key, value)
            p.start()
            self.addCleanup(p.stop)
        super().setUp()
        self.profile = json.loads((HERE / "active-diagnostic-profile-a78-8ad.json").read_text())
        self.observation["observer"]["apk"]["sha256"] = d.OBSERVER
        self.write("profile.json", self.profile)
        ad = json.loads(self.args.admission.read_text())
        ad.update(schema=d.ADMISSION_SCHEMA, purpose=d.PURPOSE, mode=d.MODE)
        self.write("admission.json", ad)
        self.bind_profile()

    def bind_profile(self):
        self.write("profile.json", self.profile)
        self.args.profile_sha256 = hashlib.sha256(self.args.profile.read_bytes()).hexdigest()
        ad = json.loads(self.args.admission.read_text())
        ad["profile_sha256"] = self.args.profile_sha256
        self.write("admission.json", ad)

    def test_whole_two_test_selection_has_exact_ten_arguments_and_armed_geometry(self):
        self.assertEqual(self.run_once(), 0)
        invocation = json.loads((self.state / "invocation.json").read_text())
        argv = invocation["instrumentation_argv"]
        self.assertEqual(argv[:6], ["/system/bin/am", "instrument", "-w", "-r", "--user", "0"])
        self.assertEqual(argv.count("-e"), 10)
        pairs = dict(zip(argv[7:-1:3], argv[8:-1:3]))
        self.assertEqual(set(pairs), {"class", "controlqa_mode", "controlqa_contract", "controlqa_geometry",
                                     "controlqa_app_sha256", "controlqa_test_sha256", "controlqa_source_revision",
                                     "controlqa_library_revision", "disableAnalytics", "controlqa_floating"})
        self.assertEqual(pairs["class"], "dev.aicore.app.phone.qa.ControlPhysicalPerfTest")
        self.assertEqual(pairs["controlqa_mode"], "perf-active")
        self.assertEqual(pairs["controlqa_contract"], "control-physical-perf-v2")
        self.assertEqual(pairs["controlqa_geometry"], "1000x1600@0")
        self.assertEqual(pairs["controlqa_test_sha256"], d.OBSERVER)
        self.assertEqual(invocation["armed_status"]["controlqa_geometry"], pairs["controlqa_geometry"])
        self.assertEqual(invocation["armed_status"]["qa_mode"], pairs["controlqa_mode"])
        self.assertEqual(invocation["purpose"], d.PURPOSE)
        self.assertEqual(json.loads(pairs["controlqa_floating"])["version"], "external-floating-fresh-v4")
        self.assertEqual(argv[-1], d.RUNNER)
        self.assertFalse(any("#" in value for value in argv))
        self.assert_drained()

    def test_wrong_profile_mode_or_purpose_holds_before_any_observation(self):
        for key, value in (("mode", "perf-record"), ("mode", "ime-smoke"), ("mode", "perf-active:20"),
                           ("purpose", "campaign-slot")):
            with self.subTest(key=key, value=value):
                original = self.profile[key]
                self.profile[key] = value
                self.bind_profile()
                with self.assertRaisesRegex(ValueError, "diagnostic_purpose_or_mode"):
                    self.run_once()
                self.assertFalse(self.state.exists())
                self.profile[key] = original
        self.assertFalse(self.observe.called)
        self.assertFalse(self.instances)

    def test_ime_or_campaign_admission_cannot_authorize_diagnostic(self):
        original = json.loads(self.args.admission.read_text())
        for key, value in (("schema", "control-usb-physical-ime-admission-v1"),
                           ("mode", "perf-record"), ("purpose", "campaign-slot")):
            with self.subTest(key=key):
                self.write("admission.json", dict(original, **{key: value}))
                with self.assertRaisesRegex(ValueError, "admission"):
                    self.run_once()
                self.assertFalse(self.state.exists())
        self.assertFalse(self.observe.called)

    def test_extra_workload_filter_or_runtime_arguments_rejected(self):
        for key, value in (("controlqa_cycles", "1"), ("arguments", {"class": d.CLASS + "#retainedPhysicalAppWorkloadV3"}),
                           ("timeout", 1), ("planned_sequence", 1)):
            with self.subTest(key=key):
                self.profile[key] = value
                self.bind_profile()
                with self.assertRaisesRegex(ValueError, "profile_fields"):
                    self.run_once()
                self.assertFalse(self.state.exists())
                del self.profile[key]
        self.assertFalse(self.instances)

    def test_wrong_artifact_cannot_replace_exact_observer_or_helper(self):
        for key in ("observer_sha256", "helper_sha256"):
            with self.subTest(key=key):
                original = self.profile[key]
                self.profile[key] = "0" * 64
                self.bind_profile()
                with self.assertRaisesRegex(ValueError, "exact_diagnostic_artifacts"):
                    self.run_once()
                self.profile[key] = original
        self.assertFalse(self.instances)

    def test_wrong_armed_perf_mode_prevents_launch_and_drains(self):
        self.arm_changes["qa_mode"] = "perf-record"
        self.assertEqual(self.run_once(), 1)
        self.assertFalse(self.launches)
        self.assertIn("qa_mode", " ".join(self.terminal()["errors"]))
        self.assert_drained()

    def test_wrong_armed_geometry_prevents_launch_and_drains(self):
        self.arm_changes["controlqa_geometry"] = "1000x1600@1"
        self.assertEqual(self.run_once(), 1)
        self.assertFalse(self.launches)
        self.assertIn("controlqa_geometry", " ".join(self.terminal()["errors"]))
        self.assert_drained()

    def test_repeated_opaque_frame_records_remain_exact_without_verdict(self):
        repeated = '{"frame_id":7,"callback_ns":123,"duration":-1}'
        self.arm_changes["synthetic_metric_echo"] = "fixture\n" + repeated + "\n" + repeated
        self.assertEqual(self.run_once(), 0)
        self.assert_drained()
        self.assertEqual((self.state / "instrument.stdout").read_text().count(repeated), 2)
        terminal = self.terminal()
        self.assertTrue(terminal["diagnostic_only"])
        self.assertEqual(terminal["runtime_acceptance"], "not_assessed_diagnostic_only")
        self.assertNotIn("performance_pass", terminal)
        self.assertNotIn("production_ready", terminal)

    def test_cli_cannot_override_fixed_mode(self):
        argv = [str(DRIVER)]
        for key in ("engine", "reader", "adapter", "profile", "fit", "admission", "attempt_dir", "profile_sha256"):
            argv.extend(["--" + key.replace("_", "-"), str(getattr(self.args, key))])
        argv.extend(["--mode", "perf-record"])
        with patch.object(sys, "argv", argv), patch.object(d, "run") as run, contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as stopped:
                d.main()
        self.assertEqual(stopped.exception.code, 2)
        run.assert_not_called()


if __name__ == "__main__":
    print("candidate_driver_sha256=" + DRIVER_SHA, flush=True)
    print("transport_test_harness_sha256=" + HARNESS_SHA, flush=True)
    print("armed_adapter_sha256=" + d.ADAPTER, flush=True)
    unittest.main(verbosity=2)
