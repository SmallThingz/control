"""Focused synthetic USB profile controls; no saved Android capture is read."""
import ast
import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest

import analyze_recordings as ar
import check_floating_runner as floating
import floating_profiles as profiles
import test_analyze_recordings as fixtures
import test_floating_runner as floating_fixtures

HERE = Path(__file__).resolve().parent


class UsbProfileTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        # Reuse the unchanged recorder fixture, creating only one bounded attempt.
        f = object.__new__(fixtures.V3RawFixture)
        f.root = self.root
        receipt = f.write("synthetic.txt", b"SYNTHETIC ONLY\n")
        build = {k: "b" * n for k, n in ar.IDENTITY.items()}
        build.update(controlqa_test_sha256=profiles.USB_OBSERVER_PROFILE["observer_sha256"], receipt=receipt)
        attempt = dict(id="synthetic-usb", sequence=0, pair_index=0, role="baseline", mode="perf-active", failures=[])
        f.data = dict(schema=ar.SCHEMA, data_kind="synthetic_test",
                      protocol=dict(collector_source=receipt, workload_document=receipt),
                      builds={role: copy.deepcopy(build) for role in ("baseline", "candidate")},
                      attempts=[attempt], intended_geometry="1000x1600@0", floating_window_contract=profiles.USB_V4)
        f.inputs = [f.capture(0, "perf-active", build)]
        self.fixture = f
        self.set_tuple(1000, 1600, 421, 0, 0)
        self.profile = json.loads((HERE / "usb-v4-observer-profile.json").read_text())
        self.bind_profile()

    def bind_profile(self):
        self.fixture.data["observer_profile"] = self.fixture.write("profile.json", fixtures.encoded(self.profile))

    def set_tuple(self, width, height, density, rotation, display, version=profiles.USB_V4):
        source = self.fixture.inputs[0]
        proof, terminal = source["proof"], source["terminal"]
        intended = f"{width}x{height}@{rotation}"
        self.fixture.data["intended_geometry"] = intended
        proof["intended_geometry"] = proof["geometry_admission"]["intended"] = intended
        terminal["perf_intended_geometry"] = intended
        for row in proof["environment"][2:]:
            row.update(window_bounds=[40, 300, 40 + width, 300 + height], decor_width=width,
                       decor_height=height, density_dpi=density, rotation=rotation, display_id=display)
        reference = json.loads(terminal["physical_floating_reference"])
        reference.update(version=version, content_width_px=width, content_height_px=height,
                         density_dpi=density, rotation=rotation, display_id=display)
        for row in (terminal, source["runner_results"]):
            row.update(physical_window_contract=version, physical_floating_reference=json.dumps(reference))

    def inspect(self):
        f = self.fixture
        f.persist(0)
        return ar.inspect_attempt(f.data["attempts"][0], f.data["builds"]["baseline"], self.root,
                                  "synthetic_test", f.data["intended_geometry"], f.data.get("observer_profile"))

    def test_exact_profile_and_single_attempt_keep_target_source_separate(self):
        self.assertEqual(profiles.USB_OBSERVER_PROFILE, self.profile)
        result, blocks = self.inspect()
        self.assertEqual([], result["issues"])
        self.assertEqual(profiles.USB_V4, result["floating_window_contract"])
        self.assertEqual("insufficient", result["qualification"])
        self.assertEqual(self.profile["observer_source_commit"], result["observer_profile"]["observer_source_commit"])
        self.assertEqual("b" * 40, result["terminal_receipt"]["operator_source_revision"])
        self.assertEqual(set(ar.ACTIVE), set(blocks) & set(ar.ACTIVE))

    def test_coherent_wrong_geometry_rejected(self):
        for values in ((1001, 1600, 421, 0, 0), (1000, 1601, 421, 0, 0), (1000, 1600, 464, 0, 0),
                       (1000, 1600, 421, 1, 0), (1000, 1600, 421, 0, 1), (1220, 1952, 464, 0, 0)):
            with self.subTest(tuple=values):
                self.set_tuple(*values)
                self.assertTrue(self.inspect()[0]["issues"])

    def test_profile_missing_or_hash_mismatch_is_not_implicit_admission(self):
        self.fixture.data.pop("observer_profile")
        self.assertTrue(self.inspect()[0]["issues"])
        self.bind_profile()
        self.fixture.data["observer_profile"]["sha256"] = "0" * 64
        self.assertTrue(self.inspect()[0]["issues"])

    def test_hash_bound_wrong_profile_source_artifact_or_proof_rejected(self):
        original = copy.deepcopy(self.profile)
        for key in ("observer_source_commit", "observer_sha256", "observer_library_commit",
                    "observer_build_target_source_commit", "signed_audit_sha256", "two_app_identity_proof_sha256"):
            with self.subTest(key=key):
                self.profile = dict(original, **{key: "0" * len(original[key])})
                self.bind_profile()
                self.assertIn("missing/unsupported exact USB observer profile", self.inspect()[0]["issues"])
        self.profile = dict(original, geometry=[1000, 1600, 421, False, 0])
        self.bind_profile()
        self.assertTrue(self.inspect()[0]["issues"])

    def test_wrong_observer_even_with_consistent_build_and_transcript_rejected(self):
        source = self.fixture.inputs[0]
        self.fixture.data["builds"]["baseline"]["controlqa_test_sha256"] = "c" * 64
        source["proof"]["controlqa_test_sha256"] = "c" * 64
        for row in (source["terminal"], source["runner_results"]):
            row["verified_test_sha256"] = "c" * 64
        self.assertIn("USB observer artifact/profile mismatch", self.inspect()[0]["issues"])

    def test_campaign_requires_explicit_v4_contract_and_remains_incomplete(self):
        self.fixture.persist(0)
        for declared in (None, "external-floating-fresh-v3", profiles.USB_V4):
            with self.subTest(declared=declared):
                self.fixture.data["floating_window_contract"] = declared
                report = ar.analyze_campaign(self.fixture.data, self.root)
                issues = report["attempts"][0]["issues"]
                if declared == profiles.USB_V4:
                    self.assertEqual([], issues)
                else:
                    self.assertIn("campaign/receipt floating window contract mismatch", issues)
                self.assertTrue(report["campaign_issues"])
                self.assertFalse(report["physical_performance_acceptance"])

    def test_invalid_metrics_and_accounting_still_rejected_after_v4_admission(self):
        original = copy.deepcopy(self.fixture.inputs[0])
        for key in ar.LOSSES:
            with self.subTest(loss=key):
                self.fixture.inputs[0] = copy.deepcopy(original)
                self.fixture.inputs[0]["summary"]["counts"][key] = 1
                self.assertIn("recorder loss/error: " + key, self.inspect()[0]["issues"])
        for fault in ("duplicate", "deadline", "drop", "snapshot", "cycle", "cpu", "pss", "process", "sample_time"):
            with self.subTest(fault=fault):
                self.fixture.inputs[0] = source = copy.deepcopy(original)
                frames = [r for r in source["rows"] if r["type"] == "frame"]
                snapshot = next(r for r in source["rows"] if r["type"] == "snapshot")
                if fault == "duplicate": frames[1]["metrics"]["vsync_id"] = frames[0]["metrics"]["vsync_id"]
                elif fault == "deadline": frames[0]["metrics"]["deadline_ns"] = -1
                elif fault == "drop": frames[0]["dropped_since_last_callback"] = 1
                elif fault == "snapshot": source["summary"]["counts"]["snapshots_completed"] -= 1
                elif fault == "cycle": source["proof"]["navigation_cycles"] = 99
                elif fault == "cpu": source["summary"]["runs"][0]["cpu_end_ms"] = -1
                elif fault == "pss": snapshot["pss_kib"] = -1
                elif fault == "process": source["summary"]["pid"] += 1
                elif fault == "sample_time": snapshot["sample_end_ns"] = snapshot["sample_start_ns"] - 1
                result, _ = self.inspect()
                self.assertEqual(profiles.USB_V4, result["floating_window_contract"])
                self.assertTrue(result["issues"], fault)

    def floating_receipts(self):
        f = floating_fixtures.FloatingReceiptTest()
        f.setUp()
        f.ref.update(version=profiles.USB_V4, content_width_px=1000, content_height_px=1600,
                     density_dpi=421, rotation=0)
        for row in f.phases:
            row.update(physical_window_contract=profiles.USB_V4, physical_floating_reference=json.dumps(f.ref),
                       verified_test_sha256=self.profile["observer_sha256"])
        f.final["verified_test_sha256"] = self.profile["observer_sha256"]
        f.phases[1].update(physical_observed_logical_bounds="40 300 1040 1900",
                           physical_observed_density_dpi="421", physical_observed_rotation="0")
        for visual in (f.external["expected_visual"], f.external["first_app_frame"]):
            visual["logical_bounds"] = [40, 300, 1040, 1900]
        f.external["first_app_frame"].update(density_dpi=421, rotation=0)
        return f

    def test_floating_review_exact_profile_and_wrong_artifact_geometry_controls(self):
        f = self.floating_receipts()
        def review(profile): return floating.check(f.ref, f.phases, f.final, f.external, profile)
        self.assertEqual([], review(self.profile)["issues"])
        self.assertFalse(review(self.profile)["physical_performance_acceptance"])
        self.assertTrue(review(None)["issues"])
        for row in (*f.phases, f.final):
            old = row["verified_test_sha256"]
            row["verified_test_sha256"] = "c" * 64
            self.assertTrue(review(self.profile)["issues"])
            row["verified_test_sha256"] = old
        f.ref["density_dpi"] = 464
        self.assertTrue(review(self.profile)["issues"])

    def test_floating_review_preserves_cleanup_duplicate_and_focus_gates(self):
        for fault in ("cleanup", "duplicate", "focus", "failed"):
            with self.subTest(fault=fault):
                f = self.floating_receipts()
                if fault == "cleanup": f.final["physical_cleanup_complete"] = "false"
                elif fault == "duplicate": f.phases.append(copy.deepcopy(f.phases[1]))
                elif fault == "focus": f.external["first_app_frame"]["focused"] = False
                else: f.external["strict_test_passed"] = False
                self.assertTrue(floating.check(f.ref, f.phases, f.final, f.external, self.profile)["issues"])

    def test_legacy_cm_tuples_remain_unchanged_without_usb_profile(self):
        f = floating_fixtures.FloatingReceiptTest()
        f.test_version_specific_profiles_remain_insufficient_for_qualification()
        for version in ("external-floating-fresh-v2", "external-floating-fresh-v3"):
            for width, height, dpi, rotation, display in profiles.PROFILES[version]:
                with self.subTest(version=version, rotation=rotation):
                    self.set_tuple(width, height, dpi, rotation, display, version)
                    self.fixture.data.pop("observer_profile", None)
                    self.assertEqual([], self.inspect()[0]["issues"])


if __name__ == "__main__":
    unittest.main()
