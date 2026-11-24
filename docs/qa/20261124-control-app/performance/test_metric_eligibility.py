"""Synthetic parser/arithmetic fixtures only; no fabricated physical evidence is saved."""
import copy
from pathlib import Path
import tempfile
import unittest

import analyze_metric_eligibility as me
import analyze_recordings as ar
from test_analyze_recordings import RawFixture


class MetricEligibilityTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.f = RawFixture(self.root)
        self.f.enable_amendment()
        self.f.data["builds"]["candidate"]["controlqa_test_sha256"] = self.f.data["builds"]["baseline"]["controlqa_test_sha256"]
        here = Path(__file__).resolve().parent
        repo = here.parents[3]
        for key, path in {
            "metric_specific_eligibility": here / "METRIC_ELIGIBILITY.md",
            "physical_workload_source": repo / "app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPhysicalPerfTest.java",
            "physical_contract_source": repo / "app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPhysicalContract.java",
        }.items():
            self.f.data["protocol"][key] = self.f.write("registered/" + path.name, path.read_bytes())
        self.f.data["intended_geometry"] = "1080x2400@0"
        for i, source in enumerate(self.f.inputs):
            p, t = source["proof"], source["terminal"]
            p.update(format="control-physical-workload-v3", functional_work_complete=True,
                     intended_geometry="1080x2400@0", recorder_closed=True, tasks_closed=True)
            p["controlqa_test_sha256"] = self.f.data["builds"]["baseline"]["controlqa_test_sha256"]
            t["verified_test_sha256"] = p["controlqa_test_sha256"]
            t.update(perf_workload_version=p["format"], perf_functional_work_complete="true",
                     perf_intended_geometry=p["intended_geometry"], perf_recorder_closed="true", perf_tasks_closed="true")
            stamp = source["summary"]["runs"][0]["end_ns"]
            p["geometry_admission"] = dict(complete=True, intended=p["intended_geometry"], admitted_ns=stamp,
                draw_ns=stamp-30, first_frame_ns=stamp-20, last_frame_ns=stamp-10, stable_frame_opportunities=2)
            env = p["environment"][0]
            env.update(at_ns=stamp-1, reason="geometry_admitted", rotation=0, focused=True,
                       ime_visible=False, decor_width=1080, decor_height=2400)
            for prefix, label in zip(("navigation", "edit", "theme"), ar.ACTIVE):
                run = next(r for r in source["summary"]["runs"] if r["label"] == label)
                p["environment"].extend(dict(env, at_ns=run["start_ns"]+n, reason=f"{prefix}_{n}") for n in range(1,101))
            p["environment"].append(dict(env, at_ns=source["summary"]["runs"][-1]["end_ns"], reason="before_cleanup"))
            self.f.persist(i)

    def tearDown(self):
        self.tmp.cleanup()

    def report(self):
        return me.analyze(self.f.data, self.root)

    def drop_only(self, i):
        s = self.f.inputs[i]
        frame = next(r for r in s["rows"] if r["type"] == "frame")
        frame["dropped_since_last_callback"] = 1
        s["summary"]["counts"]["platform_reports_dropped"] = 1
        s["summary"]["local_recorder_complete"] = False
        s["proof"]["workload_complete"] = False
        s["proof"]["recorder_closed"] = False
        s["proof"]["failures"] = [me.CLOSE_FAILURE.copy()]
        s["terminal"].update(perf_workload_complete="false",
            perf_recorder_closed="false",
            perf_failures_json='[{"stage":"recorder_close","class":"java.io.IOException"}]')
        s["junit"] = False
        self.f.persist(i)
        attempt = self.f.data["attempts"][i]
        path = self.root / attempt["transcript"]["path"]
        raw = path.read_bytes() + b'INSTRUMENTATION_STATUS_CODE: -2\nTests run: 2,  Failures: 1\n'
        raw += b'INSTRUMENTATION_RESULT: physical_cleanup_complete=true\nINSTRUMENTATION_RESULT: physical_ime_selection_unchanged=true\nINSTRUMENTATION_RESULT: physical_owned_activities=1\n'
        attempt["transcript"] = self.f.write(attempt["transcript"]["path"], raw)

    def test_complete_observations_never_qualify_app(self):
        r = self.report()
        self.assertTrue(all(a["eligible"] for a in r["attempts"]), [a["issues"] for a in r["attempts"]])
        self.assertEqual("within", r["comparisons"][ar.ACTIVE[0]]["cpu"]["observed_budget"])
        self.assertFalse(r["whole_app_acceptance"])

    def test_drop_only_retains_failure_but_cpu_pss_eligible(self):
        self.drop_only(1)
        r = self.report()
        self.assertTrue(r["attempts"][1]["eligible"], r["attempts"][1])
        self.assertTrue(r["attempts"][1]["strict_failures"])
        self.assertEqual("insufficient", r["attempts"][1]["frame_qualification"])
        self.assertEqual("within", r["comparisons"][ar.ACTIVE[0]]["cpu"]["observed_budget"])

    def test_duplicate_conflicting_deadlines_are_preserved_not_selected(self):
        s = self.f.inputs[1]
        frames = [r for r in s["rows"] if r["type"] == "frame"]
        frames[1]["metrics"]["vsync_id"] = frames[0]["metrics"]["vsync_id"]
        frames[1]["metrics"]["deadline_ns"] *= 2
        self.f.persist(1)
        r = self.report()
        self.assertTrue(r["attempts"][1]["eligible"])
        self.assertEqual(1, r["attempts"][1]["frame_quality"]["repeated_nonnegative_ids"])
        self.assertEqual("none", r["attempts"][1]["frame_quality"]["deduplication"])

    def test_partial_work_does_not_gain_cost_eligibility(self):
        self.f.inputs[1]["proof"]["navigation_cycles"] = 99
        self.f.persist(1)
        r = self.report()
        self.assertFalse(r["attempts"][1]["eligible"])
        self.assertEqual("insufficient", r["comparisons"][ar.ACTIVE[0]]["cpu"]["observed_budget"])

    def test_geometry_change_after_admission_blocks_comparison(self):
        self.f.inputs[1]["proof"]["environment"][-1]["orientation"] = 2
        self.f.persist(1)
        self.assertFalse(self.report()["attempts"][1]["eligible"])

    def test_pre_admission_transition_retained_but_not_active_config(self):
        p = self.f.inputs[1]["proof"]
        p["environment"].insert(0, dict(p["environment"][0], reason="launch_ready",
            at_ns=p["geometry_admission"]["admitted_ns"]-100, orientation=2))
        self.f.persist(1)
        self.assertTrue(self.report()["attempts"][1]["eligible"])

    def test_write_loss_cannot_be_frame_waiver(self):
        self.drop_only(1)
        self.f.inputs[1]["summary"]["counts"]["write_lost_records"] = 1
        self.drop_only(1)
        self.assertFalse(self.report()["attempts"][1]["eligible"])

    def test_focus_loss_cannot_be_frame_waiver(self):
        self.f.inputs[1]["proof"]["environment"][-1]["focused"] = False
        self.drop_only(1)
        self.assertFalse(self.report()["attempts"][1]["eligible"])

    def test_source_binding_and_v2_do_not_retrovalidate(self):
        self.f.inputs[1]["proof"]["format"] = "control-physical-workload-v2"
        self.f.persist(1)
        self.assertFalse(self.report()["attempts"][1]["eligible"])
        self.f.data["protocol"]["metric_specific_eligibility"]["sha256"] = "f" * 64
        self.assertEqual("invalid_or_insufficient", self.report()["status"])

    def test_excess_cost_and_pss_remain_excess(self):
        for i, attempt in enumerate(self.f.data["attempts"]):
            if attempt["role"] != "candidate": continue
            self.f.change_block_cost_and_duration(i, ar.ACTIVE[0], 120, 1)
            for row in self.f.inputs[i]["rows"]:
                if row["type"] == "snapshot": row["pss_kib"] = 12000
            self.f.persist(i)
        r = self.report()["comparisons"][ar.ACTIVE[0]]
        self.assertEqual("exceeds", r["cpu"]["observed_budget"])
        self.assertEqual("exceeds", r["sampled_peak_pss"]["observed_budget"])

    def test_missing_pair_and_diagnostic_attempt_never_pool(self):
        self.f.data["attempts"][1]["matched_pair_eligible"] = False
        self.assertFalse(self.report()["attempts"][1]["eligible"])
        self.f.data["attempts"].pop(1)
        self.assertEqual("invalid_or_insufficient", self.report()["status"])


if __name__ == "__main__":
    unittest.main()
