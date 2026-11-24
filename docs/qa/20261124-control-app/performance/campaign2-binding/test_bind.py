"""Synthetic binding/integrity tests only; never APK, device or measurement evidence."""
import copy
import json
from pathlib import Path
import tempfile
import unittest

import bind


class BindingTest(unittest.TestCase):
    def setUp(self):
        owned = Path(__file__).resolve().parents[5] / ".tmp" / "campaign2-binding-tests"
        owned.mkdir(parents=True, exist_ok=True)
        self.temp = tempfile.TemporaryDirectory(dir=owned)
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.inputs = {"strict_gate_documents": {"gates": self.put("gates.md", "SYNTHETIC gates")}}
        self.inputs["observer_protocol_sources"] = {
            key: self.put("source/" + key + ".java", "SYNTHETIC " + key)
            for key in ("collector_source", "physical_workload_source", "physical_contract_source")
        }
        sources = self.inputs["observer_protocol_sources"]
        observer = {
            "apk": self.put("observer.apk", "SYNTHETIC observer, not an APK"),
            "source_revision": "a" * 40,
            "source_inventory": self.put("inventory.json", {
                "revision": "a" * 40, "files": {v["path"]: v["sha256"] for v in sources.values()}
            }),
            "build_result": self.put("build.json", {"exit_code": 0, "source_unchanged": True}),
            "signer_verification": self.put("signer.txt", "SYNTHETIC signer"),
        }
        self.inputs["observer"] = observer
        builds = {}
        for index, role in enumerate(("baseline", "candidate")):
            app = self.put(role + ".apk", "SYNTHETIC " + role + ", not an APK")
            self.inputs[role] = {
                "app": app, "source_revision": str(index + 1) * 40, "library_revision": str(index + 3) * 40,
                "provenance": self.put(role + "-provenance.json", {"data_kind": "synthetic_test"}),
                "abi_check": self.put(role + "-abi.json", {
                    "app_sha256": app["sha256"], "test_sha256": observer["apk"]["sha256"],
                    "passed": True, "missing_types": [], "missing_methods": [], "missing_fields": [],
                }),
            }
            builds[role] = dict(controlqa_app_sha256=app["sha256"], controlqa_test_sha256="0" * 64,
                                controlqa_source_revision=self.inputs[role]["source_revision"],
                                controlqa_library_revision=self.inputs[role]["library_revision"])
        self.inputs["original_symbol_review"] = self.put("symbols.json", {
            "test_sha256": observer["apk"]["sha256"],
            "baseline_sha256": self.inputs["baseline"]["app"]["sha256"],
            "candidate_sha256": self.inputs["candidate"]["app"]["sha256"],
            "mapping_identity_and_original_member_signatures": True,
        })
        self.inputs.update(intended_geometry="100x200@0", geometry_evidence=self.put("geometry.txt", "SYNTHETIC"))
        self.inputs["final_predecessor"] = {
            "campaign": self.put("failed.json", {"attempts": [{"failures": ["synthetic failure"]}] * 2}),
            "archive_manifest": self.put("archive.json", {"data_kind": "synthetic_test"}),
        }
        protocol = {"collector_source": sources["collector_source"],
                    "workload_document": self.put("workload.md", "SYNTHETIC workload"),
                    "active_cpu_interpretation": self.put("cpu.md", "SYNTHETIC CPU interpretation")}
        self.contract = {"active_order": ["AB", "BA", "AB", "BA", "AB"], "full_mode_order": "AB",
                         "active_cycles_per_case": 100, "full_idle_ms_per_arm": 600000,
                         "active_cpu_upper_confidence_ratio_limit": 1.10}
        declaration = self.put("declaration.json", {"protocol": protocol, "unchanged_contract": self.contract})
        slots = [("perf-active", i, role) for i in range(5)
                 for role in (("baseline", "candidate") if i % 2 == 0 else ("candidate", "baseline"))]
        slots += [("perf-record", 0, "baseline"), ("perf-record", 0, "candidate")]
        self.plan = {"invocations": []}
        for sequence, (mode, pair, role) in enumerate(slots):
            parameters = {"class": "dev.aicore.app.phone.qa.ControlPhysicalPerfTest", "controlqa_mode": mode,
                          "controlqa_contract": "control-physical-perf-v1", **builds[role], "disableAnalytics": "true"}
            argv = ["am", "instrument", "-w", "-r"]
            for key, value in parameters.items():
                argv.extend(["-e", key, value])
            argv.append("app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPhysicalRunner")
            self.plan["invocations"].append(dict(planned_sequence=sequence, mode=mode, pair_index=pair, role=role,
                                                 planned_attempt_id=f"synthetic-{sequence}", executed=False,
                                                 raw_transcript_path=f"raw/{sequence}.txt", android_shell_argv=argv))
        self.original = dict(campaign_id="control-b264-physical-replacement-01", attempts=[], protocol=protocol,
                             data_kind="synthetic_test", replacement_declaration=declaration, builds=builds,
                             planned_invocations=self.put("plan.json", self.plan))
        for key in ("pre_capture_registration", "pre_capture_binding", "predecessor_observed_manifest"):
            self.original[key] = self.put(key + ".json", {"data_kind": "synthetic_test"})
        self.refresh()

    def put(self, name, value):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(value if isinstance(value, str) else json.dumps(value))
        return bind.reference(self.root, path)

    def refresh(self):
        self.inputs["prepared_campaign"] = self.put("prepared.json", self.original)

    def test_bind_preserves_protocol_slots_and_preparation(self):
        before = (self.root / "prepared.json").read_bytes()
        result = bind.bind(self.root, self.inputs, "binding-v7")
        campaign = bind.read(self.root / result["path"])
        self.assertEqual(before, (self.root / "prepared.json").read_bytes())
        self.assertEqual(campaign["protocol"], self.original["protocol"])
        self.assertEqual(campaign["attempts"], [])
        self.assertIsNone(campaign["start_review"])
        self.assertEqual(campaign["state"], "bound_pending_root_start_review")
        supplement = bind.read(self.root / campaign["pre_capture_binding"]["path"])
        self.assertEqual(supplement["unchanged_contract"], self.contract)
        self.assertFalse(supplement["start_authorized"])
        updated = bind.read(self.root / campaign["planned_invocations"]["path"])
        for old, new in zip(self.plan["invocations"], updated["invocations"]):
            for key in ("planned_sequence", "mode", "pair_index", "role", "planned_attempt_id", "raw_transcript_path", "executed"):
                self.assertEqual(old[key], new[key])
            values = bind.selection(new["android_shell_argv"])
            self.assertEqual(values["controlqa_test_sha256"], self.inputs["observer"]["apk"]["sha256"])
            self.assertEqual(values["controlqa_contract"], "control-physical-perf-v2")
            self.assertEqual(values["controlqa_geometry"], "100x200@0")
            self.assertEqual(len(values), 9)

    def test_missing_evidence_and_wrong_app_abi_fail_before_output(self):
        for key in ("app", "abi_check", "provenance"):
            changed = copy.deepcopy(self.inputs)
            changed["candidate"][key] = {"path": None, "sha256": None}
            with self.assertRaises(ValueError):
                bind.bind(self.root, changed, "held")
            self.assertFalse((self.root / "held").exists())
        changed = copy.deepcopy(self.inputs)
        changed["candidate"]["abi_check"] = changed["baseline"]["abi_check"]
        with self.assertRaisesRegex(ValueError, "exact common-observer ABI"):
            bind.bind(self.root, changed, "held")

    def test_order_change_and_extra_runner_option_are_rejected(self):
        original_plan = copy.deepcopy(self.plan)
        for mutation in ("order", "filter"):
            self.plan = copy.deepcopy(original_plan)
            if mutation == "order":
                self.plan["invocations"][0]["role"] = "candidate"
            else:
                self.plan["invocations"][0]["android_shell_argv"][-1:-1] = ["-e", "filter", "one-case"]
            self.original["planned_invocations"] = self.put("plan.json", self.plan)
            self.refresh()
            with self.assertRaises(ValueError):
                bind.bind(self.root, self.inputs, "held")

    def test_prior_output_or_capture_is_never_overwritten(self):
        (self.root / "prior").mkdir()
        sentinel = self.root / "prior" / "keep.txt"
        sentinel.write_text("retained")
        with self.assertRaisesRegex(ValueError, "output already exists"):
            bind.bind(self.root, self.inputs, "prior")
        self.assertEqual(sentinel.read_text(), "retained")
        self.put("raw/0.txt", "existing attempted capture")
        with self.assertRaisesRegex(ValueError, "transcript already exists"):
            bind.bind(self.root, self.inputs, "held")

    def test_tampered_gate_document_and_symlink_fail_closed(self):
        self.put("gates.md", "changed")
        with self.assertRaisesRegex(ValueError, "changed artifact"):
            bind.bind(self.root, self.inputs, "held")
        (self.root / "alias").symlink_to(self.root, target_is_directory=True)
        with self.assertRaisesRegex(ValueError, "symlink"):
            bind.bind(self.root, self.inputs, "alias/output")


if __name__ == "__main__":
    unittest.main()
