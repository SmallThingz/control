"""Synthetic contract receipts only; no physical measurements or saved runtime evidence."""
import copy
import json
import unittest
from check_floating_runner import check


class FloatingReceiptTest(unittest.TestCase):
    def setUp(self):
        self.ref = dict(version="external-floating-fresh-v2", nonce="a"*32, reference_sha256="b"*64,
                        content_width_px=1220, content_height_px=1830,
                        density_dpi=464, rotation=3, display_id=0)
        common = dict(physical_window_contract="external-floating-fresh-v2", physical_floating_reference=json.dumps(self.ref))
        self.phases = [dict(common, qa_sequence="1", qa_phase="physical_float_launch_armed"),
                       dict(common, qa_sequence="2", qa_phase="physical_float_before_visible",
                            physical_owned_task_id="9000", physical_observed_logical_bounds="100 200 1320 2030",
                            physical_observed_density_dpi="464", physical_observed_rotation="3", physical_observed_multi_window="true")]
        self.final = {k: "true" for k in ("physical_cleanup_complete", "physical_ime_selection_unchanged",
                                          "physical_launch_contract_complete")}
        self.final["physical_owned_task_id"] = "9000"
        self.final["physical_rejected_creations"] = "0"
        visual = dict(logical_bounds=[100,200,1320,2030], physical_bounds=[10,20,706,1063], scale=.57, coordinate_space="synthetic-display-px")
        self.external = dict(data_kind="synthetic_test", fresh_process_verified=True, starting_preview_fit_verified=True,
            strict_test_passed=True, before=dict(pid=123,start_ticks=456,task_ids=[8787]),
            after=dict(pid=123,start_ticks=456,task_ids=[8787]), expected_visual=visual,
            first_app_frame=dict(visual, task_id=9000,windowing_mode=5,focused=True,focusable=True,
                density_dpi=464,rotation=3,display_id=0))

    def report(self): return check(self.ref, self.phases, self.final, self.external)
    def rejected(self): self.assertEqual("incomplete_or_failed", self.report()["recorded_contract"])

    def portrait_receipts(self):
        self.ref.update(content_height_px=1952, rotation=0)
        for phase in self.phases:
            phase["physical_floating_reference"] = json.dumps(self.ref)
        self.phases[1].update(physical_observed_logical_bounds="100 200 1320 2152", physical_observed_rotation="0")
        # Explicit synthetic visual observations, not a derived phone placement.
        for visual in (self.external["expected_visual"], self.external["first_app_frame"]):
            visual.update(logical_bounds=[100,200,1320,2152], physical_bounds=[10,20,706,1133])
        self.external["first_app_frame"]["rotation"] = 0

    def profile_receipts(self, version, height, rotation):
        """Construct explicitly synthetic, internally matching receipts for a selected profile."""
        if height == 1952:
            self.portrait_receipts()
        self.ref.update(version=version, content_height_px=height, rotation=rotation)
        for phase in self.phases:
            phase.update(physical_window_contract=version, physical_floating_reference=json.dumps(self.ref))
        self.phases[1].update(physical_observed_logical_bounds=f"100 200 1320 {200+height}",
                              physical_observed_rotation=str(rotation))
        for visual in (self.external["expected_visual"], self.external["first_app_frame"]):
            visual["logical_bounds"] = [100,200,1320,200+height]
        self.external["first_app_frame"]["rotation"] = rotation

    def test_version_specific_profiles_remain_insufficient_for_qualification(self):
        for version, profiles in (
                ("external-floating-fresh-v2", ((1952, 0), (1830, 3))),
                ("external-floating-fresh-v3", ((1952, 0), (1830, 1), (1830, 3)))):
            for height, rotation in profiles:
                with self.subTest(version=version, height=height, rotation=rotation):
                    self.setUp()
                    self.profile_receipts(version, height, rotation)
                    report = self.report()
                    self.assertEqual([], report["issues"])
                    self.assertEqual("consistent", report["recorded_contract"])
                    self.assertEqual("insufficient", report["qualification"])
                    self.assertFalse(report["physical_performance_acceptance"])

    def test_rotation1_is_not_reinterpreted_as_v2(self):
        self.profile_receipts("external-floating-fresh-v2", 1830, 1)
        self.assertIn("fixed content contract differs", self.report()["issues"])

    def test_v3_does_not_admit_rotation2_or_cross_profile_geometry(self):
        for height, rotation in ((1830, 2), (1952, 2), (1952, 1), (1952, 3), (1830, 0)):
            with self.subTest(height=height, rotation=rotation):
                self.setUp()
                self.profile_receipts("external-floating-fresh-v3", height, rotation)
                self.assertIn("fixed content contract differs", self.report()["issues"])

    def test_v3_rotation1_still_requires_exact_width_density_and_display(self):
        for key, invalid in (("content_width_px", 1221), ("density_dpi", 465),
                             ("display_id", 1), ("rotation", True), ("rotation", 1.0)):
            with self.subTest(key=key, invalid=invalid):
                self.setUp()
                self.profile_receipts("external-floating-fresh-v3", 1830, 1)
                self.ref[key] = invalid
                for phase in self.phases:
                    phase["physical_floating_reference"] = json.dumps(self.ref)
                self.assertIn("fixed content contract differs", self.report()["issues"])

    def test_mixed_lifecycle_versions_or_references_are_rejected(self):
        for phase_index in (0, 1):
            for mismatch in ("version", "reference"):
                with self.subTest(phase=phase_index, mismatch=mismatch):
                    self.setUp()
                    self.profile_receipts("external-floating-fresh-v3", 1830, 1)
                    phase = self.phases[phase_index]
                    if mismatch == "version":
                        phase["physical_window_contract"] = "external-floating-fresh-v2"
                    else:
                        phase["physical_floating_reference"] = json.dumps(dict(self.ref, rotation=3))
                    self.assertIn("different reference in lifecycle", self.report()["issues"])

    def test_v3_rotation1_preserves_cleanup_focus_and_failure_gates(self):
        for failure in ("cleanup", "focus", "test", "duplicate"):
            with self.subTest(failure=failure):
                self.setUp()
                self.profile_receipts("external-floating-fresh-v3", 1830, 1)
                if failure == "cleanup": self.final["physical_cleanup_complete"] = "false"
                elif failure == "focus": self.external["first_app_frame"]["focused"] = False
                elif failure == "test": self.external["strict_test_passed"] = False
                else: self.phases.append(copy.deepcopy(self.phases[1]))
                self.rejected()

    def test_consistent_receipts_never_claim_qualification(self):
        r = self.report(); self.assertEqual([], r["issues"])
        self.assertFalse(r["physical_performance_acceptance"])
        self.assertEqual("synthetic_test", r["data_kind"])

    def test_unverified_fresh_process_rejected(self):
        self.external["fresh_process_verified"] = False; self.rejected()

    def test_retained_process_contract_not_reinterpreted(self):
        for version in ("external-floating-v1", "external-floating-fresh-v1"):
            with self.subTest(version=version):
                self.ref["version"] = version
                for phase in self.phases:
                    phase.update(physical_window_contract=version, physical_floating_reference=json.dumps(self.ref))
                self.assertIn("wrong reference version", self.report()["issues"])

    def test_portrait_receipts_are_consistent_but_not_qualification(self):
        self.portrait_receipts()
        r = self.report(); self.assertEqual([], r["issues"])
        self.assertEqual("insufficient", r["qualification"])
        self.assertFalse(r["physical_performance_acceptance"])

    def test_invalid_or_coerced_selected_tuple_rejected_even_with_consistent_receipts(self):
        for height, rotation in ((1952, 3), (1830, 0), (1952, 1), (1830, 2), (1952, False), (1830, 3.0)):
            with self.subTest(height=height, rotation=rotation):
                self.setUp()
                self.ref.update(content_height_px=height, rotation=rotation)
                for phase in self.phases:
                    phase["physical_floating_reference"] = json.dumps(self.ref)
                self.phases[1].update(physical_observed_logical_bounds=f"100 200 1320 {200+height}",
                                      physical_observed_rotation=str(int(rotation)))
                self.external["first_app_frame"]["rotation"] = rotation
                for visual in (self.external["expected_visual"], self.external["first_app_frame"]):
                    visual["logical_bounds"] = [100,200,1320,200+height]
                self.assertIn("fixed content contract differs", self.report()["issues"])

    def test_other_allowed_profile_cannot_replace_selected_reference(self):
        landscape = copy.deepcopy(self.ref)
        landscape_phases = copy.deepcopy(self.phases)
        self.portrait_receipts()
        portrait = copy.deepcopy(self.ref)
        for phase in self.phases:
            phase["physical_floating_reference"] = json.dumps(landscape)
        self.ref = landscape
        self.assertIn("previsibility logical size mismatch", self.report()["issues"])
        self.assertIn("previsibility rotation mismatch", self.report()["issues"])
        self.setUp()
        self.ref = portrait
        for phase in landscape_phases:
            phase["physical_floating_reference"] = json.dumps(portrait)
        self.phases = landscape_phases
        self.assertIn("previsibility logical size mismatch", self.report()["issues"])
        self.assertIn("previsibility rotation mismatch", self.report()["issues"])

    def test_existing_task_adoption_rejected(self):
        self.external["before"]["task_ids"].append(9000); self.rejected()

    def test_owned_cleanup_missing_rejected(self):
        self.external["after"]["task_ids"].append(9000); self.rejected()

    def test_mini_and_split_screen_do_not_pass(self):
        self.external["first_app_frame"]["focusable"] = False; self.rejected()
        self.external["first_app_frame"]["focusable"] = True
        self.external["first_app_frame"]["windowing_mode"] = 6; self.rejected()

    def test_small_or_rotated_geometry_rejected(self):
        self.external["first_app_frame"]["logical_bounds"] = [0,0,375,934]; self.rejected()
        self.external["first_app_frame"]["logical_bounds"] = self.external["expected_visual"]["logical_bounds"]
        self.external["first_app_frame"]["rotation"] = 0; self.rejected()

    def test_scale_not_inferred_from_content(self):
        self.external["first_app_frame"]["scale"] = .25; self.rejected()

    def test_unproven_preview_and_failed_test_remain_visible(self):
        self.external["starting_preview_fit_verified"] = False; self.rejected()
        self.external["starting_preview_fit_verified"] = True
        self.external["strict_test_passed"] = False; self.rejected()

    def test_missing_or_duplicate_before_visible_receipt_rejected(self):
        self.phases.append(copy.deepcopy(self.phases[1])); self.rejected()
        self.phases = self.phases[:1]; self.rejected()

    def test_late_creation_is_not_hidden_by_prior_success(self):
        self.final["physical_rejected_creations"] = "1"; self.rejected()


if __name__ == "__main__": unittest.main()
