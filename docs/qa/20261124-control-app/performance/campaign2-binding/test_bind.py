"""Synthetic binding/integrity tests only; never APK, device or measurement evidence."""
import copy
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch
from types import SimpleNamespace

import bind
import run_interface as ri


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
        self.inputs.update(intended_geometry="1220x1952@0", geometry_evidence=self.put("geometry.txt", "SYNTHETIC"))
        helper = self.put("helper.jar", "SYNTHETIC not an executable helper")
        self.fixture = dict(content_width_px=1220, content_height_px=1952, density_dpi=464, rotation=0, display_id=0,
                            launch_rect=[0, 250, 1220, 2202], helper_sha256=helper["sha256"], data_kind="synthetic_test")
        self.inputs["floating_launch"] = dict(helper=helper, reference=self.put("fixture.json", self.fixture),
                                               device_helper_path=str(self.root / "helper.jar"))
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
        self.assertIn("supports workload-v2 and workload-v3", supplement["strict_report_limit"])
        updated = bind.read(self.root / campaign["planned_invocations"]["path"])
        nonces = set()
        for old, new in zip(self.plan["invocations"], updated["invocations"]):
            for key in ("planned_sequence", "mode", "pair_index", "role", "planned_attempt_id", "raw_transcript_path", "executed"):
                self.assertEqual(old[key], new[key])
            self.assertNotIn("android_shell_argv", new)
            self.assertNotIn("android_shell_command", new)
            self.assertTrue(new["requires_root_wrapper"])
            interface = bind.read(bind.artifact(self.root, new["root_wrapper_run"]))
            values = interface["parameters"]
            self.assertEqual(values["controlqa_test_sha256"], self.inputs["observer"]["apk"]["sha256"])
            self.assertEqual(values["controlqa_contract"], "control-physical-perf-v2")
            self.assertEqual(values["controlqa_geometry"], "1220x1952@0")
            self.assertEqual(len(values), 10)
            floating = json.loads(values["controlqa_floating"])
            self.assertRegex(floating["nonce"], r"^[0-9a-f]{32}$")
            self.assertNotIn(floating["nonce"], nonces)
            nonces.add(floating["nonce"])
            self.assertEqual(floating["reference_sha256"], self.inputs["floating_launch"]["reference"]["sha256"])
            self.assertEqual(interface["launch_argv"], ["/system/bin/app_process", "/system/bin", "ControlFloatingLaunch",
                                                       "launch", floating["nonce"], "0", "250", "1220", "2202"])
            self.assertEqual(interface["environment"]["set"], {"CLASSPATH": self.inputs["floating_launch"]["device_helper_path"]})
            self.assertEqual(interface["instrumentation_argv"][:6], ["/system/bin/am", "instrument", "-w", "-r", "--user", "0"])
        self.assertEqual(len(nonces), 12)
        self.assertEqual(bind.digest(bind.artifact(self.root, updated["root_wrapper_adapter"])),
                         bind.digest(Path(ri.__file__)))

    def interface(self):
        result = bind.bind(self.root, self.inputs, "bound")
        campaign = bind.read(self.root / result["path"])
        plan = bind.read(self.root / campaign["planned_invocations"]["path"])
        return bind.read(self.root / plan["invocations"][0]["root_wrapper_run"]["path"])

    def enable_v8(self):
        """Synthetic source/APK hashes stand in for separately reviewed immutable artifacts."""
        prior = copy.deepcopy(self.inputs["observer"])
        runner = "app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPhysicalRunner.java"
        old_source = self.put("archived-v7-runner.java", "SYNTHETIC old v7 source")
        old_inventory = bind.read(self.root/prior["source_inventory"]["path"])
        old_inventory["files"][runner] = old_source["sha256"]
        prior["source_inventory"] = self.put("archived-v7-inventory.json", old_inventory)
        new_source = self.put(runner, "SYNTHETIC new v8 source with explicit third profile")
        self.inputs["observer_protocol_sources"]["physical_runner_source"] = new_source
        observer = self.inputs["observer"]
        observer["apk"] = self.put("observer-v8.apk", "SYNTHETIC v8; not an APK")
        observer["source_revision"] = "8"*40
        observer["source_inventory"] = self.put("inventory-v8.json", {
            "revision": observer["source_revision"],
            "files": {v["path"]: v["sha256"] for v in self.inputs["observer_protocol_sources"].values()}})
        for role in ("baseline", "candidate"):
            abi = bind.read(self.root/self.inputs[role]["abi_check"]["path"])
            abi["test_sha256"] = observer["apk"]["sha256"]
            self.inputs[role]["abi_check"] = self.put(role+"-v8-abi.json", abi)
        symbols = bind.read(self.root/self.inputs["original_symbol_review"]["path"])
        symbols["test_sha256"] = observer["apk"]["sha256"]
        self.inputs["original_symbol_review"] = self.put("symbols-v8.json", symbols)
        self.inputs["floating_window_contract"] = ri.WINDOW_V8
        self.inputs["observer_transition"] = dict(previous_observer=prior,
            declaration=self.put("v8-transition.md", "SYNTHETIC prospective transition; original gates unchanged"))
        pins = patch.multiple(bind, V7_APK_SHA256=prior["apk"]["sha256"], V7_SOURCE=prior["source_revision"],
                              V7_RUNNER_SHA256=old_source["sha256"], V8_RUNNER_SHA256=new_source["sha256"])
        pins.start()
        self.addCleanup(pins.stop)

    def test_v8_three_profiles_preserve_v7_archive_and_original_plan(self):
        self.enable_v8()
        prior = self.inputs["observer_transition"]["previous_observer"]
        before = {key: (self.root/prior[key]["path"]).read_bytes()
                  for key in ("apk", "source_inventory", "build_result", "signer_verification")}
        for height, rotation in ((1952, 0), (1830, 1), (1830, 3)):
            self.inputs["intended_geometry"] = f"1220x{height}@{rotation}"
            fixture = dict(self.fixture, content_height_px=height, rotation=rotation,
                           launch_rect=[1020, 80, 2240, 80+height])
            self.inputs["floating_launch"]["reference"] = self.put(f"fixture-v8-{rotation}.json", fixture)
            result = bind.bind(self.root, self.inputs, f"v8-{rotation}")
            campaign = bind.read(self.root/result["path"])
            self.assertEqual(campaign["floating_window_contract"], ri.WINDOW_V8)
            self.assertTrue(campaign["planned_invocations"]["path"].endswith("planned-invocations-v8.json"))
            plan = bind.read(self.root/campaign["planned_invocations"]["path"])
            self.assertEqual(len(plan["invocations"]), 12)
            for old, new in zip(self.plan["invocations"], plan["invocations"]):
                for key in ("planned_attempt_id", "planned_sequence", "mode", "pair_index", "role", "raw_transcript_path"):
                    self.assertEqual(old[key], new[key])
                interface = bind.read(self.root/new["root_wrapper_run"]["path"])
                self.assertEqual(interface["floating_reference"]["version"], ri.WINDOW_V8)
                self.assertEqual(interface["floating_reference"]["rotation"], rotation)
                self.assertEqual(interface["armed_status"]["physical_window_contract"], ri.WINDOW_V8)
            supplement = bind.read(self.root/campaign["pre_capture_binding"]["path"])
            self.assertEqual(supplement["unchanged_contract"], self.contract)
        for key, data in before.items():
            self.assertEqual((self.root/prior[key]["path"]).read_bytes(), data)

    def test_v7_cannot_admit_rotation_one_or_be_relabelled_v8(self):
        self.inputs["intended_geometry"] = "1220x1830@1"
        self.fixture.update(content_height_px=1830, rotation=1, launch_rect=[1020, 80, 2240, 1910])
        self.inputs["floating_launch"]["reference"] = self.put("fixture.json", self.fixture)
        with self.assertRaisesRegex(ValueError, "unsupported floating geometry"):
            bind.bind(self.root, self.inputs, "held")
        self.inputs["floating_window_contract"] = ri.WINDOW_V8
        with self.assertRaisesRegex(ValueError, "transition declaration"):
            bind.bind(self.root, self.inputs, "held")
        self.enable_v8()
        self.inputs["observer"]["apk"] = self.inputs["observer_transition"]["previous_observer"]["apk"]
        with self.assertRaisesRegex(ValueError, "v7 APK cannot be relabeled"):
            bind.bind(self.root, self.inputs, "held")
        self.assertFalse((self.root/"held").exists())

    def test_v8_rejects_cross_profiles_and_unreviewed_runner_source(self):
        self.enable_v8()
        self.inputs["intended_geometry"] = "1220x1830@1"
        for height, rotation, density in ((1830, 3, 464), (1952, 1, 464), (1830, 1, 463)):
            self.inputs["floating_launch"]["reference"] = self.put("bad-fixture.json", dict(self.fixture,
                content_height_px=height, rotation=rotation, density_dpi=density, launch_rect=[1020, 80, 2240, 80+height]))
            with self.assertRaisesRegex(ValueError, "fixture/declared geometry mismatch"):
                bind.bind(self.root, self.inputs, "held")
        with patch.object(bind, "V8_RUNNER_SHA256", "f"*64), self.assertRaisesRegex(ValueError, "reviewed expanded-profile runner"):
            bind.bind(self.root, self.inputs, "held")
        self.assertFalse((self.root/"held").exists())

    def test_v7_abi_receipt_cannot_qualify_new_v8_observer(self):
        self.enable_v8()
        self.inputs["baseline"]["abi_check"] = bind.reference(self.root, self.root/"baseline-abi.json")
        with self.assertRaisesRegex(ValueError, "exact common-observer ABI check"):
            bind.bind(self.root, self.inputs, "held")
        self.assertFalse((self.root/"held").exists())

    def status(self, interface, changes=None, code=0):
        row = dict(interface["armed_status"], **(changes or {}))
        return "".join(f"INSTRUMENTATION_STATUS: {k}={v}\n" for k, v in row.items()) + f"INSTRUMENTATION_STATUS_CODE: {code}\n"

    def test_invalid_or_unbound_floating_inputs_hold_before_output(self):
        original = copy.deepcopy(self.inputs)
        for key, value in (("content_width_px", 900), ("density_dpi", 320), ("rotation", 3),
                           ("display_id", True), ("launch_rect", [0, 250, 1220, 2201]), ("helper_sha256", "0"*64)):
            with self.subTest(key=key):
                changed = copy.deepcopy(original)
                changed["floating_launch"]["reference"] = self.put("bad-fixture.json", dict(self.fixture, **{key: value}))
                with self.assertRaises(ValueError):
                    bind.bind(self.root, changed, "held")
                self.assertFalse((self.root / "held").exists())
        changed = copy.deepcopy(original)
        changed["floating_launch"]["reference"] = {"path": None, "sha256": None}
        with self.assertRaises(ValueError):
            bind.bind(self.root, changed, "held")
        with patch.object(bind.secrets, "token_hex", return_value="a"*32), self.assertRaisesRegex(ValueError, "nonce collision"):
            bind.bind(self.root, original, "held")
        self.assertFalse((self.root / "held").exists())

    def test_landscape_profile_binds_without_inventing_origin(self):
        self.inputs["intended_geometry"] = "1220x1830@3"
        self.fixture.update(content_height_px=1830, rotation=3, launch_rect=[1020, 80, 2240, 1910])
        self.inputs["floating_launch"]["reference"] = self.put("fixture.json", self.fixture)
        interface = self.interface()
        self.assertEqual(interface["floating_reference"]["rotation"], 3)
        self.assertEqual(interface["launch_argv"][-4:], ["1020", "80", "2240", "1910"])

    def test_complete_matching_status_only_dispatches_once(self):
        interface = self.interface()
        launch = Mock()
        gate = ri.ArmedLaunch(interface)
        lines = self.status(interface).splitlines(keepends=True)
        gate.feed("ordinary text qa_phase=physical_float_launch_armed\n", launch)
        for line in lines[:-1]:
            gate.feed(line, launch)
            launch.assert_not_called()
        gate.feed(lines[-1], launch)
        launch.assert_called_once_with(interface["launch_argv"])
        gate.finish()
        with self.assertRaisesRegex(ValueError, "duplicate launch"):
            for line in lines:
                gate.feed(line, launch)
        launch.assert_called_once()

    def test_wrong_arm_mode_geometry_or_nonce_never_launches(self):
        interface = self.interface()
        wrong_reference = dict(interface["floating_reference"], nonce="0"*32)
        for key, value in (("verified_app_sha256", "0"*64), ("verified_test_sha256", "0"*64),
                           ("operator_source_revision", "0"*40), ("qa_mode", "perf-record"),
                           ("qa_contract", "control-physical-perf-v1"), ("qa_selection", "Other"),
                           ("controlqa_geometry", "1220x1830@3"),
                           ("physical_floating_reference", json.dumps(wrong_reference))):
            with self.subTest(key=key):
                launch = Mock()
                gate = ri.ArmedLaunch(interface)
                with self.assertRaises(ValueError):
                    for line in self.status(interface, {key: value}).splitlines(keepends=True):
                        gate.feed(line, launch)
                launch.assert_not_called()
                with self.assertRaises(ValueError):
                    gate.feed("INSTRUMENTATION_STATUS_CODE: 0\n", launch)

    def test_truncated_duplicate_key_and_nonzero_status_do_not_launch(self):
        interface = self.interface()
        for text in (self.status(interface).rsplit("INSTRUMENTATION_STATUS_CODE:", 1)[0],
                     "INSTRUMENTATION_STATUS: qa_mode=bad\n"+self.status(interface),
                     self.status(interface, code=-2), self.status(interface, code=1)):
            gate, launch = ri.ArmedLaunch(interface), Mock()
            with self.assertRaises(ValueError):
                for line in text.splitlines(keepends=True):
                    gate.feed(line, launch)
                gate.finish()
            launch.assert_not_called()

    def test_helper_failure_consumes_launch_before_callback(self):
        interface = self.interface()
        gate = ri.ArmedLaunch(interface)
        def ambiguous(_):
            self.assertTrue(gate.consumed)
            raise OSError("SYNTHETIC ambiguous transport")
        launch = Mock(side_effect=ambiguous)
        with self.assertRaises(OSError):
            for line in self.status(interface).splitlines(keepends=True):
                gate.feed(line, launch)
        self.assertTrue(gate.consumed)
        with self.assertRaisesRegex(ValueError, "retry/resume forbidden"):
            gate.feed("INSTRUMENTATION_STATUS_CODE: 0\n", launch)
        launch.assert_called_once()

    def test_root_wrapper_guard_hash_probe_then_armed_launch_and_replay_refusal(self):
        self.check_wrapper_roundtrip()

    def test_v8_rotation_one_root_wrapper_roundtrip(self):
        self.enable_v8()
        self.inputs["intended_geometry"] = "1220x1830@1"
        self.fixture.update(content_height_px=1830, rotation=1, launch_rect=[1020, 80, 2240, 1910])
        self.inputs["floating_launch"]["reference"] = self.put("fixture-v8.json", self.fixture)
        self.check_wrapper_roundtrip()

    def check_wrapper_roundtrip(self):
        interface = self.interface()
        events = []
        def helper(argv, **kwargs):
            events.append(argv[3])
            self.assertNotIn("LD_LIBRARY_PATH", kwargs["env"])
            self.assertNotIn("LD_PRELOAD", kwargs["env"])
            self.assertEqual(kwargs["env"]["CLASSPATH"], interface["floating_launch"]["device_helper_path"])
            data = dict(nonce=interface["floating_reference"]["nonce"], uid=0, mode=argv[3])
            data.update(display=0, windowing_mode=5, bounds=" ".join(argv[-4:]))
            data.update(launched=False) if argv[3] == "probe" else data.update(start_result=0)
            return SimpleNamespace(returncode=0, stdout=json.dumps(data), stderr="")
        def start(argv, **kwargs):
            events.append("instrumentation")
            self.assertEqual(argv, interface["instrumentation_argv"])
            return SimpleNamespace(stdout=io.StringIO(self.status(interface)+"OK (2 tests)\n"), wait=lambda: 0)
        def guard(value):
            self.assertEqual(value, interface)
            events.append("guard")
            return {"data_kind": "synthetic_test"}
        def dispatch_freshness(preflight):
            self.assertEqual(preflight, {"data_kind": "synthetic_test"})
            self.assertTrue((self.root/interface["planned_attempt_id"]/"probe.json").is_file())
            self.assertTrue((self.root/interface["planned_attempt_id"]/"stdout.txt").is_file())
            events.append("dispatch_freshness")
        with patch.object(ri.os, "geteuid", return_value=0), patch.object(ri.subprocess, "run", side_effect=helper), \
                patch.object(ri.subprocess, "Popen", side_effect=start):
            receipt = ri.run_slot(interface, self.root, guard, dispatch_freshness=dispatch_freshness)
            self.assertEqual(events, ["guard", "probe", "dispatch_freshness", "instrumentation", "launch"])
            self.assertEqual(receipt["errors"], [])
            self.assertTrue(receipt["launch_dispatch_consumed"])
            self.assertFalse(receipt["physical_performance_acceptance"])
            with self.assertRaises(FileExistsError):
                ri.run_slot(interface, self.root, guard, dispatch_freshness=dispatch_freshness)

    def test_dispatch_freshness_callback_is_required_before_attempt_creation(self):
        interface = self.interface()
        with patch.object(ri.os, "geteuid", return_value=0), patch.object(ri.subprocess, "run") as helper, \
                patch.object(ri.subprocess, "Popen") as start:
            with self.assertRaises(TypeError):
                ri.run_slot(interface, self.root, lambda _: {"synthetic": True})
            with self.assertRaisesRegex(ValueError, "dispatch freshness check required"):
                ri.run_slot(interface, self.root, lambda _: {"synthetic": True}, dispatch_freshness=None)
            helper.assert_not_called()
            start.assert_not_called()
            self.assertFalse((self.root/interface["planned_attempt_id"]).exists())

    def test_probe_failure_and_nonroot_never_start_instrumentation(self):
        interface = self.interface()
        with patch.object(ri.os, "geteuid", return_value=2000), patch.object(ri.subprocess, "Popen") as start:
            with self.assertRaisesRegex(ValueError, "UID 0"):
                ri.run_slot(interface, self.root, lambda _: {}, dispatch_freshness=lambda _: None)
            start.assert_not_called()
        with patch.object(ri.os, "geteuid", return_value=0), patch.object(ri.subprocess, "run", return_value=
                SimpleNamespace(returncode=1, stdout="", stderr="SYNTHETIC probe failed")), \
                patch.object(ri.subprocess, "Popen") as start:
            receipt = ri.run_slot(interface, self.root, lambda _: {"data_kind": "synthetic_test"},
                                  dispatch_freshness=lambda _: None)
            self.assertTrue(receipt["errors"])
            self.assertFalse(receipt["launch_dispatch_consumed"])
            start.assert_not_called()

    def test_reference_json_duplicate_keys_and_wrong_numeric_types_refused(self):
        interface = self.interface()
        original = interface["floating_reference"]
        for value in (json.dumps(dict(original, display_id=False)),
                      json.dumps(original)[:-1] + ',"display_id":0}'):
            gate, launch = ri.ArmedLaunch(interface), Mock()
            with self.assertRaises(ValueError):
                for line in self.status(interface, {"physical_floating_reference": value}).splitlines(keepends=True):
                    gate.feed(line, launch)
            launch.assert_not_called()

    def test_guard_or_changed_staged_helper_fails_before_probe(self):
        interface = self.interface()
        for kind in ("guard", "hash"):
            parent = self.root / kind
            parent.mkdir()
            guard = Mock(side_effect=ValueError("SYNTHETIC failed guard")) if kind == "guard" else Mock(return_value={"synthetic": True})
            if kind == "hash":
                (self.root/"helper.jar").write_text("SYNTHETIC changed helper")
            with patch.object(ri.os, "geteuid", return_value=0), patch.object(ri.subprocess, "run") as helper, \
                    patch.object(ri.subprocess, "Popen") as start:
                receipt = ri.run_slot(interface, parent, guard, dispatch_freshness=lambda _: None)
                self.assertTrue(receipt["errors"])
                helper.assert_not_called()
                start.assert_not_called()

    def test_ambiguous_launch_preserves_transcript_tail_without_retry(self):
        interface = self.interface()
        calls = []
        def helper(argv, **_):
            calls.append(argv[3])
            if argv[3] == "launch":
                raise OSError("SYNTHETIC ambiguous launch transport")
            return SimpleNamespace(returncode=0, stderr="", stdout=json.dumps(dict(
                nonce=interface["floating_reference"]["nonce"], uid=0, mode="probe", launched=False,
                display=0, windowing_mode=5, bounds=" ".join(argv[-4:]))))
        raw = self.status(interface)+self.status(interface)+"SYNTHETIC failed transcript tail\n"
        process = SimpleNamespace(stdout=io.StringIO(raw), wait=lambda: 1)
        with patch.object(ri.os, "geteuid", return_value=0), patch.object(ri.subprocess, "run", side_effect=helper), \
                patch.object(ri.subprocess, "Popen", return_value=process):
            receipt = ri.run_slot(interface, self.root, lambda _: {"synthetic": True}, dispatch_freshness=lambda _: None)
        self.assertEqual(calls, ["probe", "launch"])
        self.assertTrue(receipt["errors"])
        self.assertTrue(receipt["launch_dispatch_consumed"])
        self.assertEqual((self.root/interface["planned_attempt_id"]/"stdout.txt").read_text(), raw)

    def test_post_launch_stream_failure_retains_consumed_and_terminal_unknown(self):
        interface = self.interface()
        def stream():
            yield from self.status(interface).splitlines(keepends=True)
            raise OSError("SYNTHETIC post-launch read failure")
        process = SimpleNamespace(stdout=stream(), wait=Mock(return_value=0), poll=Mock(return_value=None))
        calls = []
        def helper(argv, **_):
            calls.append(argv[3])
            return SimpleNamespace(returncode=0, stderr="", stdout=json.dumps(dict(
                nonce=interface["floating_reference"]["nonce"], uid=0, mode=argv[3], launched=False, start_result=0,
                display=0, windowing_mode=5, bounds=" ".join(argv[-4:]))))
        with patch.object(ri.os, "geteuid", return_value=0), patch.object(ri.subprocess, "run", side_effect=helper), \
                patch.object(ri.subprocess, "Popen", return_value=process):
            receipt = ri.run_slot(interface, self.root, lambda _: {"synthetic": True}, dispatch_freshness=lambda _: None)
        self.assertEqual(calls, ["probe", "launch"])
        self.assertTrue(receipt["launch_dispatch_consumed"])
        self.assertEqual(receipt["terminal_status"], "unknown")
        self.assertTrue(receipt["requires_root_reconciliation"])
        self.assertFalse(receipt["transcript_complete"])
        self.assertTrue(receipt["errors"])
        process.wait.assert_not_called()  # Never block on an undrained, possibly full pipe.
        process.poll.assert_called_once()

    def test_post_launch_write_failure_stops_dispatch_drains_and_waits(self):
        interface = self.interface()
        text = self.status(interface)+"SYNTHETIC write failure\n"+self.status(interface)+"SYNTHETIC tail\n"
        process = SimpleNamespace(stdout=io.StringIO(text), wait=Mock(return_value=0), poll=Mock(return_value=0))
        original_open, calls = Path.open, []
        class FailingWriter:
            def __init__(self, file): self.file = file
            def __enter__(self): return self
            def __exit__(self, *args): self.file.close()
            def write(self, line):
                if line == "SYNTHETIC write failure\n": raise OSError("SYNTHETIC disk full")
                return self.file.write(line)
            def flush(self): self.file.flush()
        def opened(path, *args, **kwargs):
            file = original_open(path, *args, **kwargs)
            return FailingWriter(file) if path.name == "stdout.txt" and args == ("x",) else file
        def helper(argv, **_):
            calls.append(argv[3])
            return SimpleNamespace(returncode=0, stderr="", stdout=json.dumps(dict(
                nonce=interface["floating_reference"]["nonce"], uid=0, mode=argv[3], launched=False, start_result=0,
                display=0, windowing_mode=5, bounds=" ".join(argv[-4:]))))
        with patch.object(ri.os, "geteuid", return_value=0), patch.object(ri.subprocess, "run", side_effect=helper), \
                patch.object(ri.subprocess, "Popen", return_value=process), patch.object(Path, "open", opened):
            receipt = ri.run_slot(interface, self.root, lambda _: {"synthetic": True}, dispatch_freshness=lambda _: None)
        self.assertEqual(calls, ["probe", "launch"])
        self.assertTrue(receipt["launch_dispatch_consumed"])
        self.assertEqual(receipt["terminal_status"], "known_exit")
        self.assertFalse(receipt["transcript_complete"])
        self.assertTrue(receipt["transcript_retention_failed"])
        self.assertGreater(receipt["retention_bytes_at_risk"], 0)
        self.assertTrue(receipt["requires_root_reconciliation"])
        process.wait.assert_called_once()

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
