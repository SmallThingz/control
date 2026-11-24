"""Fabricated analyzer-unit-test data ONLY. Nothing here was measured on Android."""
import contextlib
import copy
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest

import analyze


def synthetic(kind="steady", pairs=5):
    """Regular synthetic clocks and counters make independent arithmetic assertions possible."""
    receipt = b"SYNTHETIC UNIT TEST RECEIPT -- NOT ANDROID EVIDENCE\n"
    receipt_sha = hashlib.sha256(receipt).hexdigest()
    builds = {}
    for role, digit in (("baseline", "a"), ("candidate", "b")):
        builds[role] = {key: digit * length for key, length in analyze.BUILD_HASHES.items()}
        builds[role].update(package="app.smallthingz.control.uiqa.test" + digit, variant="uiQa",
                            minified=True, debuggable=False, profileable=True,
                            build_receipt="receipt")
        for field in ("app", "test_apk", "signer", "source_manifest", "adaptation"):
            builds[role][field + "_artifact"] = "receipt"
            builds[role][field + "_sha256"] = receipt_sha
    data = {"schema": analyze.SCHEMA, "data_kind": "synthetic_test", "builds": builds,
            "artifacts": {"receipt": {"path": "receipt.txt", "sha256": hashlib.sha256(receipt).hexdigest()}},
            "protocol": {"collector_sha256": receipt_sha, "workload_contract_sha256": receipt_sha,
                         "collector_artifact": "receipt", "workload_contract_artifact": "receipt",
                         "normal_flow": {r: {"status": "pass", "receipt": "receipt"} for r in analyze.ROLES},
                         "workloads": {"test-case": kind}, "plateau_noise_kib": 0,
                         "plateau_calibration_receipt": "receipt"}, "runs": []}
    duration = 600 if kind.startswith("idle_") else 20
    for pair in range(pairs):
        order = "AB" if pair % 2 == 0 else "BA"
        for role in (analyze.ROLES if order == "AB" else tuple(reversed(analyze.ROLES))):
            sequence = len(data["runs"])
            start = int((1 + sequence * (duration + 5)) * 1e9)
            end = start + int(duration * 1e9)
            config = {"device_id_sha256": "f" * 64, "os_fingerprint": "SYNTHETIC/NOT_A_DEVICE",
                      "api": 36, "abi": "arm64-v8a", "display_kind": "physical", "display_px": [1080, 2400],
                      "floating_bounds_px": [40, 200, 1000, 1800], "insets_px": [0, 20, 0, 20],
                      "density_dpi": 420, "font_scale": 1, "orientation": "portrait", "window_mode": "floating",
                      "refresh_hz": 60, "refresh_mode_id": 1, "locale": "en-US", "animator_scale": 1,
                      "webview_version": "SYNTHETIC", "network_mode": "loopback" if kind == "idle_connected" else "disconnected",
                      "fixture_sha256": "0" * 64, "seed": 11, "memory_interval_ms": 1000,
                      "environment_interval_ms": 1000, "thermal_band_c": [25, 30],
                      "input_mode": "synthetic_test_only", "process_scope": "main_process_only", "power_mode": "battery"}
            capture = {key: True for key in ("complete", "workload_verified", "all_owned_windows", "independent_pair",
                       "cold_process_proven", "warm_process_proven", "presentation_correlated", "retirement_observed",
                       "environment_continuous")}
            capture.update(raw_artifact="receipt", proof_artifact="receipt", dropped_records=0,
                           collector_sha256=receipt_sha, workload_contract_sha256=receipt_sha,
                           frame_source="android.view.FrameMetrics", memory_source="android.os.Debug.MemoryInfo",
                           clock="monotonic_ns")
            run = {"id": "synthetic-%d" % sequence, "role": role, "workload": "test-case", "pair_index": pair,
                   "sequence": sequence, "order": order, "start_ns": start, "end_ns": end,
                   "observed_build": copy.deepcopy(builds[role]),
                   "process": {"name": builds[role]["package"], "pid": 100 + (role == "candidate") +
                               (sequence * 10 if kind == "cold_start" else 0), "uid": 10001 + (role == "candidate"),
                               "start_uptime_ms": (start // 1000000 + 1) if kind == "cold_start" else 1},
                   "config": config, "capture": capture,
                   "environment": [{"at_ns": start + i * 1000000000, "refresh_hz": 60,
                                    "mode_id": 1, "thermal_status": 0, "battery_c": 27} for i in range(duration + 1)],
                   "frames": [], "events": [], "memory": [], "failures": [],
                   "cpu": {"source": "android.os.Process.getElapsedCpuTime", "start_ms": 10,
                           "end_ms": 1060 if role == "candidate" else 1010}}
            for i in range(20):
                at = start + i * 1000000000
                run["frames"].append({"window_id": "main", "intended_vsync_ns": at, "vsync_ns": at,
                                      "total_duration_ns": 8000000, "deadline_ns": 16666667, "vsync_id": i + 1,
                                      "first_draw": False, "dropped_since_last_callback": 0})
                if kind == "interaction" or (kind.endswith("start") and i == 0):
                    run["events"].append({"id": "event-%d" % i, "ok": True, "start_ns": at,
                                          "complete_ns": at + (105000000 if role == "candidate" else 100000000),
                                          "feedback": {"source": "surfaceflinger_frame_timeline", "vsync_id": i + 1,
                                                       "window_id": "main", "presented_ns": at + 16666667,
                                                       "opportunities_ns": [at + 16666667]}})
            for i in range(duration):
                sample = {"at_ns": start + (i + 1) * 1000000000, "pss_kib": 105000 if role == "candidate" else 100000,
                          "java_used_bytes": 20000000, "native_heap_bytes": 10000000,
                          "threads": 20, "fds": 30, "windows": 1, "retired_owners": 0, "retired_callbacks": 0}
                if kind == "lifecycle":
                    sample["cycle"] = pair * 20 + i + 1
                run["memory"].append(sample)
            data["runs"].append(run)
    return data, receipt


class AnalyzerTest(unittest.TestCase):
    def setUp(self):
        # All temporary test writes stay in this owned sidecar directory.
        self.temp = tempfile.TemporaryDirectory(dir=Path(__file__).parent)
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def run_data(self, data, receipt):
        (self.root / "receipt.txt").write_bytes(receipt)
        return analyze.analyze(data, self.root)

    def gates(self, report):
        return report["workloads"]["test-case"]["gates"]

    def test_quantiles_and_exact_median_confidence_bound(self):
        self.assertEqual(95, analyze.percentile(list(range(1, 101)), .95))
        self.assertEqual(99, analyze.percentile(list(range(1, 101)), .99))
        self.assertIsNone(analyze.cpu_upper_bound([1] * 4))
        bound = analyze.cpu_upper_bound([1, .9, 1.1, .95, 1.05])
        self.assertEqual(1.1, bound["upper"])
        self.assertEqual(31 / 32, bound["coverage"])

    def test_passing_synthetic_data_never_becomes_runtime_acceptance(self):
        report = self.run_data(*synthetic())
        self.assertEqual("synthetic_test_only", report["status"])
        self.assertEqual("pass", report["budget_status"])
        self.assertAlmostEqual(1.05, self.gates(report)["cpu"]["upper"])
        for key in ("physical_performance_acceptance", "real_ime_acceptance", "whole_app_acceptance"):
            self.assertFalse(report[key])

    def test_all_declared_kinds_have_real_requirements(self):
        for kind in analyze.KINDS:
            with self.subTest(kind=kind):
                report = self.run_data(*synthetic(kind, 20 if kind.endswith("start") else 5))
                self.assertEqual("synthetic_test_only", report["status"], report)

    def test_private_320_by_720_fixture_is_only_diagnostic(self):
        data, receipt = synthetic()
        data["data_kind"] = "android_capture"
        for run in data["runs"]:
            run["config"].update(display_kind="private_virtual", display_px=[320, 720],
                                 floating_bounds_px=[0, 0, 320, 720], density_dpi=160)
        report = self.run_data(data, receipt)
        self.assertEqual("insufficient", report["status"])
        self.assertEqual("pass", report["budget_status"])
        self.assertFalse(report["physical_performance_acceptance"])

    def test_invalid_source_identity_and_failure_are_both_preserved(self):
        data, receipt = synthetic()
        data["runs"][0]["observed_build"]["library_commit"] = "9" * 40
        failure = {"code": "launch_crash", "detail": "synthetic exception"}
        data["runs"][0]["failures"].append(failure)
        report = self.run_data(data, receipt)
        self.assertEqual("invalid", report["status"])
        self.assertEqual(failure, report["failures"][0]["failures"][0])

    def test_unmatched_repeated_and_nonalternating_pairs_are_not_passes(self):
        for mutation in ("missing", "duplicate", "nonalternating"):
            data, receipt = synthetic()
            if mutation == "missing":
                data["runs"].pop()
            elif mutation == "duplicate":
                data["runs"].append(copy.deepcopy(data["runs"][0]))
            else:
                for r in data["runs"][2:4]:
                    r["order"] = "AB"
            report = self.run_data(data, receipt)
            self.assertIn(report["status"], ("invalid", "insufficient"))

    def test_configuration_refresh_thermal_and_process_drift(self):
        for mutation in ("bounds", "refresh", "thermal", "temperature", "cpu_reset", "uid"):
            data, receipt = synthetic()
            run = data["runs"][0]
            if mutation == "bounds":
                run["config"]["floating_bounds_px"][2] -= 1
            elif mutation == "refresh":
                run["environment"][1]["refresh_hz"] = 120
            elif mutation == "thermal":
                run["environment"][1]["thermal_status"] = 1
            elif mutation == "temperature":
                run["environment"][1]["battery_c"] = 40
            elif mutation == "cpu_reset":
                run["cpu"]["end_ms"] = 0
            else:
                run["process"]["uid"] += 1
            with self.subTest(mutation=mutation):
                self.assertIn(self.run_data(data, receipt)["status"], ("invalid", "insufficient"))

    def test_no_receipts_no_normal_flow_and_dropped_frames_are_insufficient(self):
        data, receipt = synthetic()
        self.assertEqual("insufficient", analyze.analyze(data)["status"])
        data["protocol"]["normal_flow"]["candidate"]["status"] = "not_run"
        self.assertEqual("insufficient", self.run_data(data, receipt)["status"])
        data, receipt = synthetic()
        data["runs"][0]["frames"][0]["dropped_since_last_callback"] = 1
        self.assertEqual("insufficient", self.run_data(data, receipt)["status"])

    def test_cpu_failure_and_zero_baseline_are_not_averaged_away(self):
        data, receipt = synthetic()
        next(r for r in data["runs"] if r["role"] == "candidate")["cpu"]["end_ms"] = 1210
        report = self.run_data(data, receipt)
        self.assertEqual("fail", self.gates(report)["cpu"]["status"])
        data["runs"][0]["cpu"]["end_ms"] = 10
        self.assertEqual("insufficient", self.gates(self.run_data(data, receipt))["cpu"]["status"])

    def test_frame_failure_uses_deadline_and_one_percentage_point(self):
        data, receipt = synthetic()
        frames = [f for r in data["runs"] if r["role"] == "candidate" for f in r["frames"]]
        for f in frames[:2]:
            f["total_duration_ns"] = f["deadline_ns"] + 20000000
        gates = self.gates(self.run_data(data, receipt))
        self.assertEqual("fail", gates["frame_overrun"]["status"])
        self.assertEqual(20, gates["frame_overrun"]["candidate_p99_ms"])
        self.assertEqual("fail", gates["missed_fraction"]["status"])
        self.assertEqual(.02, gates["missed_fraction"]["candidate"])

    def test_interaction_latency_feedback_failure_and_failed_samples(self):
        data, receipt = synthetic("interaction")
        for r in data["runs"]:
            if r["role"] == "candidate":
                for e in r["events"]:
                    e["complete_ns"] = e["start_ns"] + 200000000
                    e["feedback"]["opportunities_ns"] = [e["start_ns"] + t for t in (16666667, 33333334, 50000001)]
                    e["feedback"]["presented_ns"] = e["feedback"]["opportunities_ns"][-1]
        data["runs"][0]["events"][0]["ok"] = False
        report = self.run_data(data, receipt)
        self.assertEqual("fail", report["status"])
        self.assertEqual("fail", self.gates(report)["latency"]["status"])
        self.assertEqual("fail", self.gates(report)["feedback"]["status"])
        self.assertEqual(False, report["failures"][0]["event"]["ok"])

    def test_startup_sample_count_and_cold_vs_warm_identity(self):
        data, receipt = synthetic("cold_start", 2)
        self.assertEqual("insufficient", self.run_data(data, receipt)["status"])
        data, receipt = synthetic("cold_start", 20)
        baseline = [r for r in data["runs"] if r["role"] == "baseline"]
        baseline[1]["process"] = copy.deepcopy(baseline[0]["process"])
        self.assertEqual("insufficient", self.run_data(data, receipt)["status"])
        data, receipt = synthetic("warm_start", 20)
        data["runs"][0]["process"]["pid"] += 100
        self.assertEqual("insufficient", self.run_data(data, receipt)["status"])

    def test_memory_and_owner_growth_survive_good_cpu(self):
        data, receipt = synthetic("lifecycle")
        for r in data["runs"]:
            if r["role"] == "candidate" and r["pair_index"] == 4:
                for sample in r["memory"]:
                    sample.update(pss_kib=120000, retired_owners=1, fds=40)
        gates = self.gates(self.run_data(data, receipt))
        for name in ("peak_pss", "retained_pss", "retired_owners", "plateau"):
            self.assertEqual("fail", gates[name]["status"], name)

    def test_plateau_without_calibration_or_retirement_witness_is_insufficient(self):
        data, receipt = synthetic("lifecycle")
        data["protocol"]["plateau_noise_kib"] = None
        data["runs"][0]["capture"]["retirement_observed"] = False
        gates = self.gates(self.run_data(data, receipt))
        self.assertEqual("insufficient", gates["plateau"]["status"])
        self.assertEqual("insufficient", gates["retired_owners"]["status"])

    def test_duplicate_keys_nonfinite_and_boolean_metrics_rejected(self):
        for raw in ('{"x":1,"x":2}', '{"x":NaN}', '{"x":1e999}'):
            with self.assertRaises(analyze.Invalid):
                analyze.strict_json(raw)
        data, receipt = synthetic()
        data["runs"][0]["frames"][0]["total_duration_ns"] = True
        self.assertEqual("invalid", self.run_data(data, receipt)["status"])

    def test_a_bad_memory_pair_cannot_hide_behind_another_baseline_peak(self):
        data, receipt = synthetic()
        for r in data["runs"]:
            if r["role"] == "baseline" and r["pair_index"] == 0:
                for m in r["memory"]:
                    m["pss_kib"] = 200000
            if r["role"] == "candidate" and r["pair_index"] == 4:
                for m in r["memory"]:
                    m["pss_kib"] = 120000
        gates = self.gates(self.run_data(data, receipt))
        self.assertEqual("fail", gates["peak_pss"]["status"])
        self.assertEqual("fail", gates["retained_pss"]["status"])

    def test_artifact_bindings_and_contract_identity_are_checked(self):
        data, receipt = synthetic()
        data["builds"]["candidate"]["app_sha256"] = "0" * 64
        data["runs"][0]["failures"].append({"code": "preserve-despite-invalid-envelope"})
        report = self.run_data(data, receipt)
        self.assertEqual("invalid", report["status"])
        self.assertEqual("preserve-despite-invalid-envelope", report["failures"][0]["failures"][0]["code"])
        data, receipt = synthetic()
        data["runs"][0]["capture"]["collector_sha256"] = "0" * 64
        self.assertEqual("insufficient", self.run_data(data, receipt)["status"])

    def test_equal_counts_of_different_actions_are_not_a_pair(self):
        data, receipt = synthetic("interaction")
        data["runs"][0]["events"][0]["id"] = "different-action"
        self.assertEqual("insufficient", self.run_data(data, receipt)["status"])

    def test_startup_regression_exceeding_one_refresh_period_fails(self):
        data, receipt = synthetic("cold_start", 20)
        for r in data["runs"]:
            if r["role"] == "candidate":
                r["events"][0]["complete_ns"] = r["events"][0]["start_ns"] + 120000000
        report = self.run_data(data, receipt)
        gate = self.gates(report)["latency"]
        self.assertEqual("fail", gate["status"])
        self.assertEqual(20, gate["increase_ms"])
        self.assertAlmostEqual(1000 / 60, gate["allowance_ms"])

    def test_incomplete_template_is_not_capture_evidence(self):
        template = json.loads(Path(__file__).with_name("capture-template.json").read_text())
        report = analyze.analyze(template)
        self.assertEqual("invalid", report["status"])
        self.assertFalse(report["physical_performance_acceptance"])

    def test_malformed_nested_objects_are_reported_without_crashing(self):
        for key in ("capture", "process", "observed_build", "config"):
            data, receipt = synthetic()
            data["runs"][0][key] = []
            self.assertEqual("invalid", self.run_data(data, receipt)["status"])

    def test_failed_normal_flow_cannot_be_hidden_by_good_timings(self):
        data, receipt = synthetic()
        data["protocol"]["normal_flow"]["candidate"]["status"] = "fail"
        report = self.run_data(data, receipt)
        self.assertEqual("fail", report["status"])
        self.assertEqual("fail", report["failures"][0]["normal_flow"]["status"])

    def test_unproven_work_or_startup_presentation_is_insufficient(self):
        for flag in ("workload_verified", "presentation_correlated"):
            data, receipt = synthetic("cold_start", 20)
            data["runs"][0]["capture"][flag] = False
            self.assertEqual("insufficient", self.run_data(data, receipt)["status"])

    def test_artifact_hash_escape_and_symlink_refused(self):
        for mutation in ("hash", "escape", "symlink"):
            data, receipt = synthetic()
            artifact = data["artifacts"]["receipt"]
            if mutation == "hash":
                artifact["sha256"] = "0" * 64
            elif mutation == "escape":
                artifact["path"] = "../receipt.txt"
            else:
                (self.root / "link").symlink_to(self.root / "receipt.txt")
                artifact["path"] = "link"
            self.assertEqual("invalid", self.run_data(data, receipt)["status"])

    def test_cli_preserves_input_bytes_and_reports_raw_hash(self):
        data, receipt = synthetic()
        (self.root / "receipt.txt").write_bytes(receipt)
        raw = json.dumps(data).encode()
        path = self.root / "synthetic.json"
        path.write_bytes(raw)
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            code = analyze.main([str(path), "--evidence-root", str(self.root)])
        self.assertEqual(0, code)
        report = json.loads(output.getvalue())
        self.assertEqual(hashlib.sha256(raw).hexdigest(), report["raw_input_sha256"])
        self.assertEqual(raw, path.read_bytes())


if __name__ == "__main__":
    unittest.main()
