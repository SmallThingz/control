"""Synthetic parser/arithmetic regression fixtures ONLY; never measured device evidence.

All fabricated records live in per-test temporary directories and are removed there.
"""
import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest

import analyze_recordings as ar


def encoded(value):
    return (json.dumps(value, separators=(",", ":")) + "\n").encode()


def status(row):
    return "".join(f"INSTRUMENTATION_STATUS: {k}={v}\n" for k, v in row.items()) + "INSTRUMENTATION_STATUS_CODE: 0\n"


class RawFixture:
    def __init__(self, root):
        self.root = root
        receipt = self.write("synthetic-receipt.txt", b"SYNTHETIC TEST ONLY -- NOT ANDROID EVIDENCE\n")
        self.data = {"schema": ar.SCHEMA, "data_kind": "synthetic_test",
                     "protocol": {"collector_source": receipt, "workload_document": receipt}, "builds": {}, "attempts": []}
        for role, digit in (("baseline", "a"), ("candidate", "b")):
            self.data["builds"][role] = {k: digit * n for k, n in ar.IDENTITY.items()}
            self.data["builds"][role]["receipt"] = receipt
        self.inputs = []
        for sequence, (mode, pair, role) in enumerate(ar.planned_slots()):
            attempt = {"id": f"synthetic-{sequence}", "sequence": sequence, "mode": mode, "pair_index": pair,
                       "role": role, "failures": []}
            source = self.capture(sequence, mode, self.data["builds"][role])
            self.data["attempts"].append(attempt)
            self.inputs.append(source)
            self.persist(sequence)

    def write(self, relative, raw):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(raw)
        return {"path": relative, "sha256": hashlib.sha256(raw).hexdigest()}

    def enable_amendment(self):
        here = Path(__file__).resolve().parent
        files = {"active_cpu_interpretation": here / "ACTIVE_CPU_INTERPRETATION.md",
                 "workload_document": here / "PHYSICAL_WORKLOAD.md",
                 "collector_source": here.parents[3] / "app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPerfMetrics.java"}
        for key, path in files.items():
            self.data["protocol"][key] = self.write("registered/" + path.name, path.read_bytes())

    def change_block_cost_and_duration(self, index, label, cpu_delta, scale):
        """Synthetic arithmetic fixture transformation; never adjusts recorded device measurements."""
        source = self.inputs[index]
        run = next(r for r in source["summary"]["runs"] if r["label"] == label)
        start = run["start_ns"]
        run["end_ns"] = start + int((run["end_ns"] - start) * scale)
        run["cpu_end_ms"] = run["cpu_start_ms"] + cpu_delta
        for row in source["rows"]:
            if row.get("run_id") != run["id"]:
                continue
            for key in ("at_ns", "cpu_sample_after_ns", "sample_start_ns", "sample_end_ns"):
                if key in row:
                    row[key] = start + int((row[key] - start) * scale)
            if row["type"] == "frame":
                for key in ("intended_vsync_ns", "vsync_ns"):
                    row["metrics"][key] = start + int((row["metrics"][key] - start) * scale)
            if row["type"] == "end":
                row["cpu_ms"] = run["cpu_end_ms"]
        self.persist(index)

    def capture(self, sequence, mode, build):
        full = mode == "perf-record"
        stamp = (1000 + sequence * 2000) * 10**9
        process = {"pid": 100 + sequence, "uid": 10001, "process_start_uptime_ms": 10,
                   "process_start_elapsed_ms": 10 + sequence, "package": "app.smallthingz.control.uiqa.cloud"}
        header = {"type": "header", "format": "control-perf-raw-v1", "clock": "System.nanoTime",
                  "process_scope": "main_process_only", "process_name": process["package"], "run_id": None,
                  "api": 36, "fingerprint": "SYNTHETIC_NOT_A_DEVICE", "at_ns": stamp - 1000, **process}
        rows = [header, {"type": "window_attach", "run_id": None, "window_id": 1}]
        labels = ["instrumentation-launch", "fixture-admission", "fixture-return", ar.ACTIVE[0],
                  "settings-setup", ar.ACTIVE[1], ar.ACTIVE[2], "return-home"] + ([ar.IDLE] if full else [])
        runs = []
        for identity, label in enumerate(labels, 1):
            start, end = stamp, stamp + (600 if label == ar.IDLE else 20) * 10**9
            stamp = end + 10**9
            owned = [{"type": "begin", "at_ns": start, "label": label, "cpu_ms": identity * 1000,
                      "cpu_sample_after_ns": start + 10}]
            if label in ar.ACTIVE:
                for i in range(1, 101):
                    time = start + i * 100000000
                    owned.append({"type": "frame", "at_ns": time + 10000000, "window_id": 1,
                                  "dropped_since_last_callback": 0,
                                  "metrics": {"intended_vsync_ns": time, "vsync_ns": time, "vsync_id": identity * 1000 + i,
                                              "total_duration_ns": 8000000, "deadline_ns": 16666667, "first_draw_frame": 0}})
                    for prefix in ar.EVENTS[label]:
                        owned.extend({"type": "event", "label": f"{prefix}.{i}.{suffix}", "at_ns": time + delta}
                                     for suffix, delta in (("action", 0), ("draw_state", 1000000)))
            names = {ar.ACTIVE[0]: ["home.cycle.000"] + [f"home.cycle.{i}" for i in range(1, 101)],
                     ar.ACTIVE[1]: [f"settings.cycle.{i}" for i in range(1, 101)],
                     ar.ACTIVE[2]: [f"theme.cycle.{i}" for i in range(1, 101)],
                     ar.IDLE: [f"idle.{i}" for i in range(121)]}.get(label, [])
            for i, name in enumerate(names):
                time = start + (i + 1) * (end - start) // (len(names) + 1)
                owned.append({"type": "snapshot", "at_ns": time, "sample_start_ns": time + 10,
                              "sample_end_ns": time + 20, "label": name, "cpu_ms": identity * 1000,
                              "pss_kib": 10000, "java_used_bytes": 100000, "native_heap_allocated_bytes": 10000})
            owned.append({"type": "end", "at_ns": end, "label": label, "cpu_ms": identity * 1000 + 100,
                          "cpu_sample_after_ns": end + 10})
            for row in owned:
                row["run_id"] = identity
            rows.extend(owned)
            runs.append({"id": identity, "label": label, "start_ns": start, "end_ns": end,
                         "cpu_start_ms": identity * 1000, "cpu_end_ms": identity * 1000 + 100,
                         "counts": {"frames_written": sum(r["type"] == "frame" for r in owned),
                                    "events_written": sum(r["type"] == "event" for r in owned),
                                    "snapshots_written": len(names)}})
        rows.append({"type": "window_detach", "window_id": 1, "run_id": None})
        counts = {key: 0 for key in ar.LOSSES}
        counts.update(records_written=len(rows), frames_written=300, snapshots_completed=422 if full else 301,
                      windows_attached=1, windows_detached=1)
        summary = {"format": "control-perf-raw-v1", "type": "summary", **process, "counts": counts, "runs": runs,
                   "errors": [], "local_recorder_complete": True, "data_synced": True, "frame_worker_joined": True,
                   "writer_joined": True, "listeners_remaining": 0}
        env = {k: 1 for k in ar.CONFIG}
        env.update(reason="synthetic", at_ns=header["at_ns"], mode_id=1, mode_hz=60, reported_hz=60,
                   thermal_status=0, interactive=True, window_bounds=[0, 0, 1080, 2400], system_insets=[0, 50, 0, 50],
                   multi_window=False, picture_in_picture=False, power_save=False, locales="en-US")
        proof = {"format": "control-physical-workload-v2", "data_kind": "synthetic_test", "mode": mode,
                 "workload_complete": True, "navigation_cycles": 100, "edit_cycles": 100, "theme_cycles": 100,
                 "idle_scheduled": full, "idle_samples": 120 if full else 0, "idle_requested_ms": 600000 if full else 0,
                 "idle_status": "completed" if full else "not_scheduled", "idle_completed": full,
                 "physical_display_id": 0, "environment": [env], "environment_overflow": False, "failures": []}
        proof["pictures"] = [{"file": name, "status": "copied", "width": 1080, "height": 2400}
                             for name in ("settings.png", "home.png")]
        proof.update({k: build[k] for k in ar.IDENTITY})
        terminal = {"qa_phase": "perf_capture_finished", "qa_mode": mode, "perf_mode": mode,
                    "perf_workload_version": proof["format"], "perf_workload_complete": "true", "perf_failures_json": "[]",
                    "qa_target_package": process["package"], "verified_app_sha256": build["controlqa_app_sha256"],
                    "verified_test_sha256": build["controlqa_test_sha256"], "operator_source_revision": build["controlqa_source_revision"],
                    "operator_library_revision": build["controlqa_library_revision"]}
        return {"rows": rows, "summary": summary, "proof": proof, "terminal": terminal, "junit": True}

    def persist(self, index):
        source = self.inputs[index]
        attempt = self.data["attempts"][index]
        directory = attempt["id"]
        exports, text = {}, ""
        for name, raw in (("records.jsonl", b"".join(encoded(r) for r in source["rows"])),
                          ("summary.json", encoded(source["summary"])), ("workload.json", encoded(source["proof"]))):
            spec = self.write(directory + "/" + name, raw)
            exports[name] = {"sha256": spec["sha256"], "bytes": len(raw)}
            text += status({"qa_phase": "perf_file_begin", "perf_file": name, "perf_raw_bytes": len(raw),
                            "perf_raw_sha256": spec["sha256"], "perf_session": "synthetic-test-only"})
        text += status(source["terminal"])
        if source["junit"]:
            text += "OK (2 tests)\nINSTRUMENTATION_RESULT: physical_cleanup_complete=true\n"
            text += "INSTRUMENTATION_RESULT: physical_ime_selection_unchanged=true\nINSTRUMENTATION_RESULT: physical_owned_activities=1\n"
        attempt["transcript"] = self.write(directory + "/instrument.txt", text.encode())
        receipt = {"transport_complete": True, "files": exports, "capture_receipt": source["terminal"]}
        attempt["retrieval"] = self.write(directory + "/retrieval.json", encoded(receipt))


class RecorderAnalysisTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)
        self.fixture = RawFixture(self.root)

    def tearDown(self):
        self.temporary.cleanup()

    def report(self):
        return ar.analyze_campaign(self.fixture.data, self.root)

    def comparison(self, report, label=ar.ACTIVE[0], mode="perf-active"):
        return report["comparisons"][mode + ":" + label]

    def test_synthetic_complete_five_pairs_only_narrow_numbers(self):
        report = self.report()
        self.assertEqual("synthetic_test_only", report["status"])
        self.assertFalse(report["physical_performance_acceptance"])
        self.assertTrue(all(not a["issues"] for a in report["attempts"]), report["attempts"][0]["issues"])
        result = self.comparison(report)
        self.assertEqual(5, result["cpu"]["bound"]["pairs"])
        self.assertEqual(31 / 32, result["cpu"]["bound"]["coverage"])
        self.assertEqual("within", result["cpu"]["observed_budget"])
        self.assertEqual("insufficient", result["cpu"]["qualification"])
        self.assertEqual({"baseline": 500, "candidate": 500}, result["nav.home"]["counts"])
        idle = self.comparison(report, ar.IDLE, "perf-record")
        self.assertIsNone(idle["cpu"]["bound"])
        self.assertEqual("insufficient", idle["cpu"]["observed_budget"])
        self.assertIn(ar.ACTIVE[0], report["attempts"][10]["blocks"])
        for label, actions in zip(ar.ACTIVE, (200, 300, 200)):
            work = report["attempts"][0]["blocks"][label]["fixed_work"]
            self.assertEqual(100, work["completed_cycles"])
            self.assertEqual(actions, work["completed_actions"])
            self.assertEqual(1, work["cpu_ms_per_completed_cycle"])
            self.assertEqual(100 / actions, work["cpu_ms_per_completed_action"])

    def test_faster_equal_work_reports_equal_cpu_cost_without_changing_rate_gate(self):
        report = self.report()
        work = report["attempts"][0]["blocks"][ar.ACTIVE[0]]["fixed_work"]
        block = {"seconds": 20, "cpu": 100, "pss": [1000] * 100, "over": [-1] * 100,
                 "latencies": {p: [1] * 100 for p in ar.EVENTS[ar.ACTIVE[0]]}, "work": copy.deepcopy(work)}
        pairs = [{"baseline": copy.deepcopy(block), "candidate": copy.deepcopy(block)} for _ in range(5)]
        for pair in pairs:
            pair["candidate"]["seconds"] = 10
            pair["candidate"]["work"]["wall_ms_per_completed_cycle"] = 100
            pair["candidate"]["work"]["completed_cycles_per_second"] = 10
        compared = ar.compare_block(ar.ACTIVE[0], pairs, 60, [])
        self.assertEqual([2] * 5, compared["cpu"]["ratios"])
        self.assertEqual("insufficient", compared["cpu"]["observed_budget"])
        self.assertEqual("legacy_active_extension_without_bound_amendment", compared["cpu"]["duration_rule_origin"])
        descriptive = compared["fixed_work_descriptive"]
        self.assertEqual("not_declared", descriptive["acceptance_gate"])
        self.assertEqual([1] * 5, [p["candidate_to_baseline_cpu_per_cycle_ratio"] for p in descriptive["pairs"]])
        self.assertEqual([.5] * 5, [p["candidate_to_baseline_wall_per_cycle_ratio"] for p in descriptive["pairs"]])

    def test_partial_cycle_is_counted_but_not_used_as_cpu_denominator(self):
        source = self.fixture.inputs[0]
        event = next(r for r in source["rows"] if r["type"] == "event" and r["label"] == "nav.home.100.draw_state")
        event["label"] = "incomplete.marker"
        self.fixture.persist(0)
        report = self.report()
        work = report["attempts"][0]["blocks"][ar.ACTIVE[0]]["fixed_work"]
        self.assertEqual(99, work["completed_cycles"])
        self.assertEqual(199, work["completed_actions"])
        self.assertEqual(200, work["started_actions"])
        self.assertFalse(work["exact_completed_work"])
        self.assertIsNone(work["cpu_ms_per_completed_cycle"])
        self.assertIsNone(work["cpu_ms_per_completed_action"])
        descriptive = self.comparison(report)["fixed_work_descriptive"]
        self.assertEqual("blocked", descriptive["capture_comparability"])
        self.assertIsNone(descriptive["pairs"][0]["candidate_to_baseline_cpu_per_cycle_ratio"])

    def test_bound_amendment_speedup_higher_rate_lower_cost_is_within_cost_budget(self):
        self.fixture.enable_amendment()
        for index in (1, 2, 5, 6, 9):
            self.fixture.change_block_cost_and_duration(index, ar.ACTIVE[0], 80, .5)
        report = self.report()
        comparison = self.comparison(report)
        self.assertEqual("synthetic_test_only", report["status"])
        self.assertEqual("explicit_hash_bound_protocol", report["cpu_interpretation"]["activation"])
        self.assertEqual("cpu_ms_per_completed_cycle", comparison["cpu"]["metric"])
        self.assertEqual([.8] * 5, comparison["cpu"]["ratios"])
        self.assertEqual(31 / 32, comparison["cpu"]["bound"]["coverage"])
        self.assertEqual("within", comparison["cpu"]["observed_budget"])
        self.assertFalse(comparison["cpu"]["duration_matching_required"])
        self.assertEqual([1.6] * 5, comparison["cpu_rate_descriptive"]["ratios"])
        self.assertEqual("not_applicable", comparison["cpu_rate_descriptive"]["acceptance_gate"])
        self.assertEqual([.5] * 5, [p["candidate_to_baseline_wall_per_cycle_ratio"]
                                  for p in comparison["fixed_work_descriptive"]["pairs"]])
        self.assertFalse(report["physical_performance_acceptance"])
        self.assertEqual("insufficient", comparison["cpu"]["qualification"])
        idle = self.comparison(report, ar.IDLE, "perf-record")
        self.assertEqual("cpu_ms_per_wall_second", idle["cpu"]["metric"])
        self.assertEqual("original_steady_idle_rule", idle["cpu"]["duration_rule_origin"])
        self.assertIsNone(idle["cpu"]["bound"])

    def test_absent_amendment_does_not_activate_new_cost_budget(self):
        for index in (1, 2, 5, 6, 9):
            self.fixture.change_block_cost_and_duration(index, ar.ACTIVE[0], 80, .5)
        report = self.report()
        comparison = self.comparison(report)
        self.assertEqual("absent_amendment_legacy_behavior", report["cpu_interpretation"]["activation"])
        self.assertEqual("cpu_ms_per_wall_second", comparison["cpu"]["metric"])
        self.assertEqual("insufficient", comparison["cpu"]["observed_budget"])
        self.assertNotIn("cpu_rate_descriptive", comparison)

    def test_hash_valid_unapproved_amendment_cannot_activate_gate(self):
        self.fixture.enable_amendment()
        self.fixture.data["protocol"]["active_cpu_interpretation"] = self.fixture.write("wrong-amendment.md", b"UNAPPROVED TEST DOCUMENT\n")
        report = self.report()
        self.assertEqual("invalid", report["status"])
        self.assertTrue(any("unapproved active CPU" in issue for issue in report["campaign_issues"]))

    def test_amendment_also_requires_frozen_original_inputs(self):
        self.fixture.enable_amendment()
        self.fixture.data["protocol"]["workload_document"] = self.fixture.write("wrong-workload.md", b"CHANGED TEST WORKLOAD\n")
        report = self.report()
        self.assertEqual("invalid", report["status"])
        self.assertTrue(any("workload_document" in issue for issue in report["campaign_issues"]))

    def test_amended_cost_increase_is_not_hidden_by_speedup(self):
        self.fixture.enable_amendment()
        self.fixture.change_block_cost_and_duration(1, ar.ACTIVE[0], 120, .5)
        report = self.report()
        self.assertEqual("fail", report["status"])
        comparison = self.comparison(report)
        self.assertEqual(1.2, comparison["cpu"]["bound"]["upper"])
        self.assertEqual("exceeds", comparison["cpu"]["observed_budget"])

    def test_amended_actual_work_mismatch_fails_eligibility(self):
        self.fixture.enable_amendment()
        row = next(r for r in self.fixture.inputs[1]["rows"] if r["type"] == "event" and r["label"] == "nav.home.100.draw_state")
        row["label"] = "missing.completed.work"
        self.fixture.persist(1)
        report = self.report()
        self.assertEqual("fail", report["status"])
        cpu = self.comparison(report)["cpu"]
        self.assertEqual("fail", cpu["eligibility_status"])
        self.assertEqual("insufficient", cpu["observed_budget"])
        self.assertIsNone(cpu["bound"])
        self.assertEqual(99, cpu["work_counts"][0]["candidate"]["cycles"])

    def test_amended_zero_baseline_stays_insufficient(self):
        self.fixture.enable_amendment()
        self.fixture.change_block_cost_and_duration(0, ar.ACTIVE[0], 0, 1)
        cpu = self.comparison(self.report())["cpu"]
        self.assertEqual("insufficient", cpu["observed_budget"])
        self.assertIsNone(cpu["ratios"][0])
        self.assertIsNone(cpu["bound"])

    def test_amended_missing_pair_does_not_gain_acceptance(self):
        self.fixture.enable_amendment()
        self.fixture.data["attempts"].pop(9)
        cpu = self.comparison(self.report())["cpu"]
        self.assertEqual("insufficient", cpu["observed_budget"])
        self.assertIsNone(cpu["bound"])

    def test_amended_configuration_mismatch_still_blocks_cost_gate(self):
        self.fixture.enable_amendment()
        self.fixture.inputs[1]["proof"]["environment"][0]["window_bounds"] = [0, 0, 1000, 2400]
        self.fixture.persist(1)
        compared = self.comparison(self.report())
        self.assertTrue(any("configuration" in issue for issue in compared["issues"]))
        self.assertEqual("insufficient", compared["cpu"]["observed_budget"])
        self.assertIsNone(compared["cpu"]["bound"])

    def test_cpu_regression_not_hidden(self):
        source = self.fixture.inputs[1]
        run = next(r for r in source["summary"]["runs"] if r["label"] == ar.ACTIVE[0])
        run["cpu_end_ms"] += 20
        next(r for r in source["rows"] if r["type"] == "end" and r["run_id"] == run["id"])["cpu_ms"] += 20
        self.fixture.persist(1)
        report = self.report()
        self.assertEqual("fail", report["status"])
        self.assertEqual("exceeds", self.comparison(report)["cpu"]["observed_budget"])

    def test_frame_overrun_and_miss_regression(self):
        for i in (1, 2, 5, 6, 9):
            for row in self.fixture.inputs[i]["rows"]:
                if row["type"] == "frame":
                    row["metrics"]["total_duration_ns"] = 20000000
            self.fixture.persist(i)
        report = self.report()
        self.assertEqual("exceeds", self.comparison(report)["frame_overrun"]["observed_budget"])
        self.assertEqual("exceeds", self.comparison(report)["missed_fraction"]["observed_budget"])

    def test_latency_and_memory_regressions(self):
        for i in (1, 2, 5, 6, 9):
            for row in self.fixture.inputs[i]["rows"]:
                if row["type"] == "event" and row["label"].endswith(".draw_state"):
                    row["at_ns"] += 60000000
                if row["type"] == "snapshot":
                    row["pss_kib"] = 12000
            self.fixture.persist(i)
        comparison = self.comparison(self.report())
        self.assertEqual("exceeds", comparison["nav.home"]["observed_budget"])
        self.assertEqual("exceeds", comparison["sampled_peak_pss"]["observed_budget"])
        self.assertEqual("exceeds", comparison["last20_median_pss"]["observed_budget"])

    def test_full_prefix_never_pooled_into_active_cohort(self):
        source = self.fixture.inputs[11]
        run = next(r for r in source["summary"]["runs"] if r["label"] == ar.ACTIVE[0])
        run["cpu_end_ms"] += 500
        next(r for r in source["rows"] if r["type"] == "end" and r["run_id"] == run["id"])["cpu_ms"] += 500
        for row in source["rows"]:
            if row["type"] == "frame":
                row["metrics"]["total_duration_ns"] = 200000000
        self.fixture.persist(11)
        report = self.report()
        self.assertEqual(1, self.comparison(report)["cpu"]["bound"]["upper"])
        self.assertGreater(report["attempts"][11]["blocks"][ar.ACTIVE[0]]["overrun_p95_ms"], 100)

    def test_missing_marker_and_snapshot_count_are_insufficient(self):
        source = self.fixture.inputs[0]
        event = next(r for r in source["rows"] if r["type"] == "event")
        event["label"] = "unexpected.marker"
        source["summary"]["counts"]["snapshots_completed"] -= 1
        self.fixture.persist(0)
        issues = self.report()["attempts"][0]["issues"]
        self.assertTrue(any("snapshot count mismatch" in e for e in issues))

    def test_duplicate_frame_id_rejected(self):
        frames = [r for r in self.fixture.inputs[0]["rows"] if r["type"] == "frame"]
        frames[1]["metrics"]["vsync_id"] = frames[0]["metrics"]["vsync_id"]
        self.fixture.persist(0)
        self.assertTrue(any("duplicate global frame" in e for e in self.report()["attempts"][0]["issues"]))

    def test_image_allocation_policy_mismatch_keeps_comparison_insufficient(self):
        self.fixture.inputs[0]["proof"]["pictures"][0] = {"file": "settings.png", "status": "unavailable"}
        self.fixture.persist(0)
        self.assertIn("comparison", self.comparison(self.report()))

    def test_missing_pair_no_survivor_cpu_bound(self):
        self.fixture.data["attempts"].pop(9)
        report = self.report()
        self.assertIn("comparison", self.comparison(report))
        self.assertTrue(any("missing/duplicate slot" in e for e in report["campaign_issues"]))

    def test_retry_preserved_but_not_automatically_substituted(self):
        attempt = copy.deepcopy(self.fixture.data["attempts"][0])
        attempt.update(id="synthetic-retry", sequence=12, failures=[{"stage": "previous_attempt_failed"}])
        self.fixture.data["attempts"].append(attempt)
        report = self.report()
        self.assertEqual(13, len(report["attempts"]))
        self.assertTrue(report["failures"])
        self.assertIn("comparison", self.comparison(report))

    def test_wrong_pair_order(self):
        self.fixture.data["attempts"][0]["sequence"], self.fixture.data["attempts"][1]["sequence"] = 1, 0
        self.assertTrue(any("preregistered" in e for e in self.report()["campaign_issues"]))

    def test_malformed_geometry_is_insufficient(self):
        self.fixture.inputs[0]["proof"]["environment"][0]["window_bounds"] = [0, 0, 0, 100]
        self.fixture.persist(0)
        self.assertTrue(any("Window bounds" in e for e in self.report()["attempts"][0]["issues"]))

    def test_bad_artifact_hash(self):
        self.fixture.data["attempts"][0]["retrieval"]["sha256"] = "f" * 64
        self.assertTrue(any("hash mismatch" in e for e in self.report()["attempts"][0]["issues"]))

    def test_symlink_refused(self):
        target = self.root / self.fixture.data["attempts"][0]["retrieval"]["path"]
        target.rename(target.with_suffix(".original"))
        target.symlink_to(target.with_suffix(".original"))
        self.assertTrue(any("symlink" in e for e in self.report()["attempts"][0]["issues"]))

    def test_recorded_failure_survives_build_identity_mismatch(self):
        source = self.fixture.inputs[0]
        source["proof"]["failures"] = [{"stage": "navigation", "class": "AssertionError"}]
        source["proof"]["controlqa_test_sha256"] = "0" * 64
        self.fixture.persist(0)
        report = self.report()
        self.assertTrue(report["failures"])
        self.assertTrue(any("identity mismatch" in e for e in report["attempts"][0]["issues"]))

    def test_manifest_failure_survives_invalid_protocol(self):
        self.fixture.data["attempts"][0]["failures"] = ["synthetic interrupted capture"]
        self.fixture.data["protocol"] = {}
        report = self.report()
        self.assertEqual("invalid", report["status"])
        self.assertTrue(report["failures"])

    def test_incomplete_junit_is_not_complete_capture(self):
        self.fixture.inputs[0]["junit"] = False
        self.fixture.persist(0)
        self.assertFalse(self.report()["attempts"][0]["junit_and_final_cleanup"])

    def test_junit_failure_code_preserved_even_with_terminal_files(self):
        attempt = self.fixture.data["attempts"][0]
        path = self.root / attempt["transcript"]["path"]
        raw = path.read_bytes() + b"INSTRUMENTATION_STATUS_CODE: -2\n"
        attempt["transcript"] = self.fixture.write(attempt["transcript"]["path"], raw)
        self.assertEqual("fail", self.report()["status"])

    def test_partial_status_keeps_available_file_and_failure(self):
        self.fixture.inputs[0]["proof"]["failures"] = ["synthetic interruption"]
        self.fixture.persist(0)
        attempt = self.fixture.data["attempts"][0]
        path = self.root / attempt["transcript"]["path"]
        raw = path.read_bytes() + b"INSTRUMENTATION_STATUS: qa_phase=unfinished\n"
        attempt["transcript"] = self.fixture.write(attempt["transcript"]["path"], raw)
        report = self.report()
        self.assertTrue(report["failures"])
        self.assertIn(ar.ACTIVE[0], report["attempts"][0]["blocks"])
        self.assertTrue(any("partial/invalid" in e for e in report["attempts"][0]["issues"]))

    def test_active_cannot_claim_idle(self):
        self.fixture.inputs[0]["proof"]["idle_samples"] = 1
        self.fixture.persist(0)
        self.assertTrue(any("active mode claims idle" in e for e in self.report()["attempts"][0]["issues"]))

    def test_temperature_and_refresh_drift_not_repaired(self):
        source = self.fixture.inputs[0]
        source["proof"]["environment"].append(dict(source["proof"]["environment"][0], reported_hz=120, thermal_status=1))
        self.fixture.persist(0)
        issues = self.report()["attempts"][0]["issues"]
        self.assertTrue(any("thermal" in e for e in issues))
        self.assertTrue(any("refresh changed" in e for e in issues))

    def test_unsupported_metric_not_silently_dropped(self):
        next(r for r in self.fixture.inputs[0]["rows"] if r["type"] == "frame")["metrics"]["deadline_ns"] = -1
        self.fixture.persist(0)
        report = self.report()
        self.assertEqual(1, report["attempts"][0]["blocks"][ar.ACTIVE[0]]["unsupported_frames"])
        self.assertIn("comparison", self.comparison(report))

    def test_actual_snapshot_time_not_replaced_by_request_time(self):
        source = self.fixture.inputs[0]
        row = next(r for r in source["rows"] if r["type"] == "snapshot")
        row["sample_end_ns"] = 10**18
        self.fixture.persist(0)
        self.assertTrue(any("actual-sample" in e for e in self.report()["attempts"][0]["issues"]))

    def test_queue_loss_blocks_comparison(self):
        self.fixture.inputs[0]["summary"]["counts"]["queue_lost_records"] = 1
        self.fixture.persist(0)
        self.assertIn("comparison", self.comparison(self.report()))

    def test_counter_reset_rejected(self):
        source = self.fixture.inputs[0]
        source["summary"]["runs"][0]["cpu_end_ms"] = 0
        next(r for r in source["rows"] if r["type"] == "end")["cpu_ms"] = 0
        self.fixture.persist(0)
        self.assertTrue(any("CPU counter reset" in e for e in self.report()["attempts"][0]["issues"]))

    def test_unknown_frame_window_rejected(self):
        next(r for r in self.fixture.inputs[0]["rows"] if r["type"] == "frame")["window_id"] = 2
        self.fixture.persist(0)
        self.assertTrue(any("frame/window attachment" in e for e in self.report()["attempts"][0]["issues"]))

    def test_cpu_duration_mismatch_and_zero_baseline_insufficient(self):
        block = {"seconds": 20, "cpu": 100, "pss": [1000] * 100, "over": [-1] * 100,
                 "latencies": {p: [1] * 100 for p in ar.EVENTS[ar.ACTIVE[0]]}}
        pairs = [{"baseline": copy.deepcopy(block), "candidate": copy.deepcopy(block)} for _ in range(5)]
        pairs[0]["candidate"]["seconds"] = 20.1
        result = ar.compare_block(ar.ACTIVE[0], pairs, 60, [])
        self.assertEqual("insufficient", result["cpu"]["observed_budget"])
        pairs[0]["candidate"]["seconds"] = 20
        pairs[0]["baseline"]["cpu"] = 0
        self.assertIsNone(ar.compare_block(ar.ACTIVE[0], pairs, 60, [])["cpu"]["bound"])

    def test_synthetic_cannot_be_relabelled_android(self):
        self.fixture.data["data_kind"] = "android_capture"
        report = self.report()
        self.assertEqual("insufficient", report["status"])
        self.assertTrue(any("data kind mismatch" in e for e in report["attempts"][0]["issues"]))


if __name__ == "__main__":
    unittest.main()
