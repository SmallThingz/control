"""Schedule-only synthetic controls; attempt/metric processing is not replayed."""
import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import analyze_recordings as ar
from floating_profiles import USB_OBSERVER_PROFILE, USB_V4
import usb_campaign_order as order


class UsbCampaignOrderTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        receipt = self.bind("synthetic.json", {"synthetic_only": True})
        build = {k: "a" * n for k, n in ar.IDENTITY.items()}
        build.update(controlqa_test_sha256=USB_OBSERVER_PROFILE["observer_sha256"], receipt=receipt)
        self.data = dict(schema=ar.SCHEMA, data_kind="synthetic_test",
            protocol=dict(workload_document=receipt, collector_source=receipt),
            builds={r: dict(build) for r in ("baseline", "candidate")},
            floating_window_contract=USB_V4, observer_profile=self.bind("profile.json", USB_OBSERVER_PROFILE),
            campaign_order=order.ORDER, campaign_order_registration=self.bind("order.json", order.registration()),
            attempts=[dict(s, id="synthetic-" + str(s["sequence"]), failures=[]) for s in order.registration()["slots"]])

    def bind(self, name, data):
        raw = (json.dumps(data) + "\n").encode()
        (self.root / name).write_bytes(raw)
        return dict(path=name, sha256=hashlib.sha256(raw).hexdigest())

    def report(self):
        def no_measurements(attempt, *_args):
            # Only order processing is under test. Empty contexts cannot yield metric acceptance.
            return dict(attempt, issues=[], workload_version=ar.WORKLOAD_V3,
                floating_window_contract=USB_V4, recorded_config=dict(reported_hz=60),
                image_policy_outcomes=["synthetic"], process=dict(fingerprint="synthetic", api=36,
                    pid=100 + attempt["sequence"], process_start_elapsed_ms=1000 + attempt["sequence"],
                    uid=1 if attempt["role"] == "baseline" else 2)), {}
        with patch.object(ar, "inspect_attempt", side_effect=no_measurements):
            return ar.analyze_campaign(self.data, self.root)

    def test_exact_registration_global_order_and_legacy_defaults(self):
        expected = [("perf-record", 0, "baseline"), ("perf-record", 0, "candidate")]
        for pair in range(5):
            expected.extend(("perf-active", pair, role) for role in
                            (("candidate", "baseline") if pair % 2 == 0 else ("baseline", "candidate")))
        self.assertEqual(expected, ar.registered_slots(self.data, self.root)[0])
        self.assertEqual(["baseline", "candidate"], [s[2] for s in ar.planned_slots()[:2]])
        legacy = {k: v for k, v in self.data.items() if k not in ("campaign_order", "campaign_order_registration")}
        self.assertEqual((ar.planned_slots(), None), ar.registered_slots(legacy, self.root))
        report = self.report()
        self.assertEqual([], report["campaign_issues"])
        self.assertEqual("insufficient", report["status"])
        self.assertFalse(report["physical_performance_acceptance"])

    def test_registration_requires_selector_hash_and_exact_usb_profile(self):
        original = copy.deepcopy(self.data)
        for fault in ("selector", "registration", "hash", "version", "profile", "unknown"):
            with self.subTest(fault=fault):
                self.data = copy.deepcopy(original)
                if fault == "selector": self.data.pop("campaign_order")
                elif fault == "registration": self.data.pop("campaign_order_registration")
                elif fault == "hash": self.data["campaign_order_registration"]["sha256"] = "0" * 64
                elif fault == "version": self.data["floating_window_contract"] = "external-floating-fresh-v3"
                elif fault == "profile": self.data.pop("observer_profile")
                else: self.data["campaign_order"] = "unregistered"
                with self.assertRaises(ar.Invalid): ar.registered_slots(self.data, self.root)

    def test_coherently_rehashed_wrong_registration_is_rejected(self):
        for fault in ("role", "sequence", "boolean", "mode", "pair", "extra", "schema"):
            with self.subTest(fault=fault):
                registration = order.registration()
                if fault == "role": registration["slots"][2]["role"] = "baseline"
                elif fault == "sequence": registration["slots"][0]["sequence"] = 2
                elif fault == "boolean": registration["slots"][0]["sequence"] = False
                elif fault == "mode": registration["slots"][0]["mode"] = "perf-active"
                elif fault == "pair": registration["slots"][2]["pair_index"] = 1
                elif fault == "extra": registration["slots"][0]["nonce"] = "a" * 32
                else: registration["schema"] = "other"
                self.data["campaign_order_registration"] = self.bind("order.json", registration)
                with self.assertRaises(ar.Invalid): ar.registered_slots(self.data, self.root)

    def test_full_last_cannot_pass_under_full_first_registration(self):
        attempts = self.data["attempts"]
        self.data["attempts"] = attempts[2:] + attempts[:2]
        for i, attempt in enumerate(self.data["attempts"]): attempt["sequence"] = i
        report = self.report()
        self.assertIn("perf-active/perf-record: registered global sequence/order differs", report["campaign_issues"])
        for comparison in report["comparisons"].values():
            self.assertTrue(any("registered global sequence/order" in issue for issue in comparison["issues"]))

    def test_missing_duplicate_and_nonzero_sequence_are_not_normalized(self):
        original = copy.deepcopy(self.data)
        for fault in ("missing", "duplicate_id", "duplicate_sequence", "duplicate_slot", "offset"):
            with self.subTest(fault=fault):
                self.data = copy.deepcopy(original)
                attempts = self.data["attempts"]
                if fault == "missing": attempts.pop()
                elif fault == "duplicate_id": attempts[1]["id"] = attempts[0]["id"]
                elif fault == "duplicate_sequence": attempts[1]["sequence"] = attempts[0]["sequence"]
                elif fault == "duplicate_slot": attempts[1]["role"] = attempts[0]["role"]
                else:
                    for attempt in attempts: attempt["sequence"] += 10
                report = self.report()
                self.assertTrue(report["campaign_issues"])
                self.assertFalse(report["physical_performance_acceptance"])

    def test_declared_failure_survives_invalid_registration(self):
        self.data["attempts"][0]["failures"] = ["original failure must remain"]
        self.data["campaign_order_registration"]["sha256"] = "0" * 64
        report = self.report()
        self.assertEqual("invalid", report["status"])
        self.assertEqual(["original failure must remain"], report["failures"][0]["failures"])


if __name__ == "__main__":
    unittest.main()
