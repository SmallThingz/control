"""Host-only integration: real pinned wrapper, adapter and ArmedLaunch.

Private module dependencies are replaced by synthetic devices/children. No
global subprocess monkeypatch, Android execution, source rewrite or app build.
"""
import copy
import contextlib
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
from types import SimpleNamespace
import unittest

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
BOUND = REPO / "docs/qa/20261124-control-app/performance/campaign2-binding"
spec = importlib.util.spec_from_file_location("driver", HERE / "diagnostic_driver.py")
driver = importlib.util.module_from_spec(spec)
spec.loader.exec_module(driver)
BOOT = "12345678-1234-1234-1234-123456789abc"
FOCUS = "passive.video/Player"


class DriverChecks(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="driver-host-", dir=HERE)
        self.addCleanup(self.temp.cleanup)
        self.out = Path(self.temp.name)
        # Simulate root ownership/UID in this private module only. Bytes, hashes,
        # path safety and file modes remain real; no chmod/chown or global patch.
        real_os = os
        def rooted_info(info):
            fields = ("st_dev", "st_ino", "st_mode", "st_uid", "st_gid", "st_size", "st_mtime_ns", "st_ctime_ns")
            return SimpleNamespace(**dict({k: getattr(info, k) for k in fields}, st_uid=0))
        self.root_os = SimpleNamespace(**dict(vars(os), geteuid=lambda: 0,
                                              fstat=lambda fd: rooted_info(real_os.fstat(fd))))
        previous_os = driver.os
        driver.os = self.root_os
        self.addCleanup(setattr, driver, "os", previous_os)
        self.rw = driver.wrapper_module(BOUND / "root_wrapper.py")
        self.rw.os = self.root_os
        self.clock_offset_ns = 0
        self.rw.time = SimpleNamespace(time_ns=lambda: time.time_ns() + self.clock_offset_ns,
                                       monotonic_ns=lambda: time.monotonic_ns() + self.clock_offset_ns)
        # Local fixture directories belong to the host user; staged-device
        # ownership is independently enforced by the unmodified production API.
        self.rw.owned_directory = lambda path: self.rw.no_symlinks(path)
        raw = self.rw.verified_bytes(BOUND / "run_interface.py", driver.ADAPTER_SHA)
        self.ri = self.rw.module_bytes("private_test_adapter", raw, BOUND / "run_interface.py")
        self.ri.os = self.root_os
        self.events = []
        self.phase = None
        self.instrument_exit = 0
        self.bad_arm = False
        self.adapter_process_error = False
        self.trace_start_error = False
        self.trace_close_error = False
        self.guard_error = False
        self.expire = False
        helper = self.out / "helper.jar"
        helper.write_bytes(b"SYNTHETIC never executed")
        fixture = dict(content_width_px=1220, content_height_px=1952, density_dpi=464,
                       rotation=0, display_id=0, launch_rect=[0, 80, 1220, 2032], helper_sha256=self.ri.sha(helper))
        launch = dict(device_helper_path=str(helper), helper=dict(path="helper.jar", sha256=self.ri.sha(helper)),
                      reference=dict(path="fixture.json", sha256="d" * 64))
        params = dict(zip(driver.IDENTITY_KEYS, driver.CANDIDATE))
        params.update({"class": self.ri.SELECTION, "controlqa_test_sha256": self.rw.OBSERVER_SHA,
                       "controlqa_geometry": "1220x1952@0", "controlqa_mode": "perf-active",
                       "controlqa_contract": "control-physical-perf-v2", "disableAnalytics": "true"})
        attempt = "diagnostic-frame-synthetic"
        item = dict(planned_attempt_id=attempt, planned_sequence=0, mode="perf-active", pair_index=0,
                    role="candidate", raw_transcript_path=".tmp/control-frame-correlation-minimal/raw/" + attempt + ".txt")
        self.interface = self.ri.make_interface(item, params, launch, fixture, "a" * 32, self.ri.WINDOW_V8)
        self.args = SimpleNamespace(mode="run", output_parent=self.out, evidence_dir=self.out / "outer",
                                    trace_dir=self.out / "trace", interface_sha256="1" * 64,
                                    adapter_sha256=driver.ADAPTER_SHA, admission_sha256="2" * 64,
                                    plan_sha256="3" * 64, qualification_sha256="4" * 64)
        now = time.time_ns() // 1000000
        self.admission = dict(boot_id=BOOT, foreground_component=FOCUS, rotation=0,
                              not_before_wall_ms=now - 1000, expires_wall_ms=now + 59000)
        self.qualification = dict(boot_id=BOOT, qa_uid=10842, scope="owned_qa_window",
                                  checks={k: {"passed": True} for k in ("onboarding", "geometry", "ime")})
        self.q = SimpleNamespace(snapshot=self.snapshot, compare=lambda *a, **k: {"checks": {"same": True}, "checks_passed": True},
                                 command=self.command, digest_file=lambda _: {"sha256": self.rw.OBSERVER_SHA, "bytes": 7})
        self.ri.subprocess = SimpleNamespace(run=self.helper, Popen=self.popen,
                                             PIPE=subprocess.PIPE, STDOUT=subprocess.STDOUT)
        # Private capture stand-in for orchestration; capture.py has separate real tests.
        self.cap = SimpleNamespace(OwnedTrace=self.trace_factory)
        self.close_count = 0

    def snapshot(self, expected):
        self.events.append("observe")
        if self.guard_error and self.events.count("observe") == 2:
            raise ValueError("synthetic failed guard")
        return dict(boot_id=BOOT, qa={"uid": 10842, "apk_sha256": expected},
                    qa_service={"present": False}, production={"uid": 10001}, listeners=[])

    def command(self, *argv):
        if argv[:3] == ("/system/bin/pm", "path", "--user"):
            return "package:/data/app/synthetic/base.apk\n"
        if argv == ("/system/bin/dumpsys", "activity", "activities"):
            return "ACTIVITY MANAGER ACTIVITIES\n * Task{abc #77 A=1000:other.app}\n"
        if argv == ("/system/bin/dumpsys", "audio"):
            return "RecordActivityMonitor dump time: synthetic\n\nEvents log: recording activity received"
        if argv == ("/system/bin/dumpsys", "input_method"):
            return "mInputShown=false"
        if argv == ("/system/bin/dumpsys", "window", "displays"):
            return "mDisplayId=0\nmCurrentFocus=Window{a u0 " + FOCUS + "}\nmDisplayRotation=ROTATION_0"
        raise AssertionError("Unexpected device command")

    def helper(self, argv, **kwargs):
        self.assertNotIn("timeout", kwargs)
        self.assertIn(argv, (self.interface["probe_argv"], self.interface["launch_argv"]))
        self.events.append(argv[3])
        return SimpleNamespace(returncode=0, stderr="", stdout=json.dumps(dict(
            nonce="a" * 32, uid=0, mode=argv[3], display=0, windowing_mode=5,
            bounds=" ".join(argv[-4:]), launched=False, start_result=0)))

    def popen(self, argv, **kwargs):
        self.assertNotIn("timeout", kwargs)
        self.assertEqual(argv, self.interface["instrumentation_argv"])
        self.events.append("instrumentation")
        if self.adapter_process_error:
            raise OSError("synthetic child creation failure")
        row = dict(self.interface["armed_status"])
        if self.bad_arm:
            row["verified_app_sha256"] = "0" * 64
        raw = "".join("INSTRUMENTATION_STATUS: %s=%s\n" % pair for pair in row.items())
        raw += "INSTRUMENTATION_STATUS_CODE: 0\nSYNTHETIC unmodified terminal tail\n"
        return SimpleNamespace(stdout=io.StringIO(raw), wait=lambda: self.instrument_exit)

    def trace_factory(self, out, current, facts, *, config_text):
        self.assertEqual(current, self.interface)
        self.assertTrue(all(facts.values()))
        self.events.append("trace_construct")
        def start():
            self.events.append("trace_start")
            if self.expire:
                # Advance only the private wrapper's clocks; leave admission and
                # callback untouched, as if trace startup consumed 61 seconds.
                self.clock_offset_ns += 61_000_000_000
            if self.trace_start_error:
                raise OSError("synthetic trace start failed")
        def close():
            self.close_count += 1
            self.events.append("trace_close")
            if self.trace_close_error:
                raise OSError("synthetic close retention failure")
            return dict(errors=[], trace_detach_acknowledged=not self.trace_start_error,
                        session_end_state="not_reattachable", requires_trace_validation=True)
        return SimpleNamespace(start=start, close=close)

    def operate(self):
        return driver.operate_verified(self.args, self.rw, self.cap, self.ri, self.q,
                                       self.interface, self.admission, self.qualification,
                                       (HERE / "frame-correlation.pbtxt").read_text())

    def adapter_receipt(self):
        return json.loads((self.out / self.interface["planned_attempt_id"] / "orchestration.json").read_text())

    def test_real_wrapper_adapter_success_and_receipt_unchanged(self):
        before_class = self.ri.ArmedLaunch
        before_hash = self.ri.sha(BOUND / "run_interface.py")
        summary, code = self.operate()
        self.assertEqual(code, 0)
        self.assertEqual([e for e in self.events if e != "observe"],
                         ["trace_construct", "trace_start", "probe", "instrumentation", "launch", "trace_close"])
        self.assertEqual(self.events[-1], "observe")
        self.assertIs(self.ri.ArmedLaunch, before_class)
        self.assertEqual(before_hash, driver.ADAPTER_SHA)
        self.assertEqual(self.ri.sha(BOUND / "run_interface.py"), before_hash)
        saved = json.loads((self.args.evidence_dir / "adapter-receipt.json").read_text())
        self.assertEqual(saved, self.adapter_receipt())
        self.assertFalse(summary["physical_performance_acceptance"])
        self.assertTrue(summary["trace_validation_required"])

    def test_failed_guard_does_not_construct_or_start_trace(self):
        self.guard_error = True
        summary, code = self.operate()
        self.assertEqual(code, 1)
        self.assertNotIn("trace_construct", self.events)
        self.assertNotIn("probe", self.events)
        self.assertEqual(self.close_count, 0)
        self.assertEqual(self.adapter_receipt()["terminal_status"], "not_started")

    def test_trace_failure_prevents_probe_and_dispatch_but_closes(self):
        self.trace_start_error = True
        _, code = self.operate()
        self.assertEqual(code, 1)
        self.assertNotIn("probe", self.events)
        self.assertNotIn("instrumentation", self.events)
        self.assertEqual(self.close_count, 1)
        self.assertTrue(self.adapter_receipt()["errors"])

    def test_real_freshness_expiry_after_trace_start_blocks_dispatch(self):
        self.expire = True
        _, code = self.operate()
        self.assertEqual(code, 1)
        self.assertIn("probe", self.events)
        self.assertNotIn("instrumentation", self.events)
        self.assertEqual(self.close_count, 1)
        self.assertIn("admission_expired", " ".join(self.adapter_receipt()["errors"]))

    def test_instrumentation_failure_keeps_original_failure_and_closes(self):
        self.instrument_exit = 1
        _, code = self.operate()
        self.assertEqual(code, 1)
        self.assertEqual(self.adapter_receipt()["instrumentation_exit_code"], 1)
        self.assertTrue(self.adapter_receipt()["transcript_complete"])
        self.assertEqual(self.close_count, 1)

    def test_bad_armed_identity_never_launches(self):
        self.bad_arm = True
        _, code = self.operate()
        self.assertEqual(code, 1)
        self.assertNotIn("launch", self.events)
        self.assertEqual(self.close_count, 1)
        self.assertFalse(self.adapter_receipt()["launch_dispatch_consumed"])

    def test_child_creation_failure_closes_trace_and_preserves_unknown(self):
        self.adapter_process_error = True
        _, code = self.operate()
        self.assertEqual(code, 1)
        self.assertEqual(self.close_count, 1)
        self.assertTrue(self.adapter_receipt()["errors"])

    def test_trace_close_failure_does_not_rewrite_adapter_receipt(self):
        self.trace_close_error = True
        summary, code = self.operate()
        self.assertEqual(code, 1)
        self.assertEqual(self.adapter_receipt()["errors"], [])
        self.assertEqual(summary["status"], "held")
        self.assertTrue(summary["requires_root_reconciliation"])
        outer = json.loads((self.args.evidence_dir / "outer-receipt.json").read_text())
        self.assertEqual(outer["status"], "orchestration_complete")

    def test_preflight_has_no_trace_or_adapter_invocation(self):
        self.args.mode = "preflight"
        summary, code = self.operate()
        self.assertEqual(code, 0)
        self.assertEqual(summary["status"], "preflight_ready")
        self.assertEqual(self.events, ["observe"])
        self.assertFalse(self.args.evidence_dir.exists())

    def test_callback_evidence_and_return_identity_are_preserved(self):
        fresh, receipt = {"original": object()}, {"unchanged": object()}
        freshness = lambda evidence: self.assertIs(evidence, fresh)
        def slot(current, parent, guard, *, dispatch_freshness):
            self.assertIs(dispatch_freshness, freshness)
            self.assertIs(guard(current), fresh)
            dispatch_freshness(fresh)
            return receipt
        trace = SimpleNamespace(start=lambda: None, close=lambda: {"errors": []})
        facade = driver.DiagnosticAdapter(SimpleNamespace(run_slot=slot), lambda *a: trace, lambda *a: None)
        result = facade.run_slot(self.interface, self.out, lambda _: fresh, dispatch_freshness=freshness)
        self.assertIs(result, receipt)
        with self.assertRaises(ValueError):
            facade.run_slot(self.interface, self.out, lambda _: fresh, dispatch_freshness=freshness)

    def test_adapter_exception_preserved_while_closing(self):
        marker = RuntimeError("original adapter error")
        def slot(current, parent, guard, **kw):
            guard(current)
            raise marker
        closed = []
        trace = SimpleNamespace(start=lambda: None, close=lambda: closed.append(True))
        facade = driver.DiagnosticAdapter(SimpleNamespace(run_slot=slot), lambda *a: trace, lambda *a: None)
        with self.assertRaises(RuntimeError) as raised:
            facade.run_slot(self.interface, self.out, lambda _: {}, dispatch_freshness=lambda _: None)
        self.assertIs(raised.exception, marker)
        self.assertEqual(closed, [True])

    def stage_file(self, name, data):
        path = self.out / name
        path.write_text(json.dumps(data))
        return path, hashlib.sha256(path.read_bytes()).hexdigest()

    def ready_inputs(self):
        self.args.interface, self.args.interface_sha256 = self.stage_file("interface.json", self.interface)
        plan = dict(diagnostic_only=True, campaign_acceptance=False, invocations=[{"executed": False}])
        self.args.plan, self.args.plan_sha256 = self.stage_file("plan.json", plan)
        qual = dict(self.qualification, schema="control-frame-diagnostic-qualification-v1", status="ready",
                    plan_sha256=self.args.plan_sha256, interface_sha256=self.args.interface_sha256,
                    fixture_sha256=self.interface["floating_reference"]["reference_sha256"],
                    geometry=self.interface["parameters"]["controlqa_geometry"], app_sha256=driver.CANDIDATE[0],
                    source_revision=driver.CANDIDATE[1], library_revision=driver.CANDIDATE[2],
                    observer_sha256=self.rw.OBSERVER_SHA)
        qual["checks"] = {}
        for name in ("onboarding", "geometry", "ime"):
            path, sha = self.stage_file(name + ".json", {"synthetic_only": True})
            qual["checks"][name] = dict(passed=True, evidence={"path": str(path), "sha256": sha})
        self.args.qualification, self.args.qualification_sha256 = self.stage_file("qualification.json", qual)
        return plan, qual

    def test_actual_pending_template_holds_before_any_observation(self):
        self.args.root_wrapper = BOUND / "root_wrapper.py"
        self.args.qualification = HERE / "qualification.pending.json"
        self.args.qualification_sha256 = self.ri.sha(self.args.qualification)
        with self.assertRaisesRegex(ValueError, "qualification_pending"):
            driver.diagnostic_inputs(self.rw, self.args)
        self.assertEqual(self.events, [])

    def test_diagnostic_inputs_verify_evidence_and_reject_campaign(self):
        plan, qual = self.ready_inputs()
        interface, checked = driver.diagnostic_inputs(self.rw, self.args)
        self.assertEqual(interface, self.interface)
        self.assertEqual(checked, qual)
        plan["diagnostic_only"] = False
        self.args.plan, self.args.plan_sha256 = self.stage_file("plan.json", plan)
        with self.assertRaisesRegex(ValueError, "diagnostic_only"):
            driver.diagnostic_inputs(self.rw, self.args)

    def test_missing_evidence_or_wrong_candidate_holds(self):
        _, qual = self.ready_inputs()
        qual["checks"]["ime"]["passed"] = None
        self.args.qualification, self.args.qualification_sha256 = self.stage_file("qualification.json", qual)
        with self.assertRaisesRegex(ValueError, "qualification_pending_ime"):
            driver.diagnostic_inputs(self.rw, self.args)
        self.interface["parameters"]["controlqa_app_sha256"] = "0" * 64
        self.args.interface, self.args.interface_sha256 = self.stage_file("interface.json", self.interface)
        with self.assertRaisesRegex(ValueError, "107_e17_090"):
            driver.diagnostic_inputs(self.rw, self.args)

    def test_modified_wrapper_rejected_before_execution(self):
        path = self.out / "tampered_wrapper.py"
        path.write_text("raise AssertionError('must not execute')\n")
        with self.assertRaisesRegex(ValueError, "wrapper_hash_mismatch"):
            driver.wrapper_module(path)

    def test_full_cli_with_real_load_bindings_adapter_and_capture(self):
        # The only synthetic external inputs are ownership, observer APK bytes,
        # device observations and process transports. No global subprocess patch.
        plan, qual = self.ready_inputs()
        slot = {k: self.interface[k] for k in ("planned_attempt_id", "planned_sequence", "mode",
                                               "pair_index", "role", "raw_transcript_path")}
        slot.update(executed=False, requires_root_wrapper=True,
                    root_wrapper_run={"sha256": self.args.interface_sha256})
        plan.update(schema="control-perf-planned-invocations-v1", invocations=[slot],
                    root_wrapper_adapter={"sha256": driver.ADAPTER_SHA})
        self.args.plan, self.args.plan_sha256 = self.stage_file("plan.json", plan)
        qual["plan_sha256"] = self.args.plan_sha256
        self.args.qualification, self.args.qualification_sha256 = self.stage_file("qualification.json", qual)
        self.admission.update(schema="control-perf-root-admission-v1", authorized=True,
                              plan_sha256=self.args.plan_sha256, interface_sha256=self.args.interface_sha256,
                              adapter_sha256=driver.ADAPTER_SHA, qa_recovery_sha256=self.rw.QA_SHA,
                              observer_sha256=self.rw.OBSERVER_SHA,
                              fixture_sha256=self.interface["floating_reference"]["reference_sha256"])
        self.args.admission, self.args.admission_sha256 = self.stage_file("admission.json", self.admission)
        observer = self.out / "synthetic-observer.apk"
        real_verify, real_module = self.rw.verified_bytes, self.rw.module_bytes
        def verify(path, expected):
            if path == observer:
                self.assertEqual(expected, self.rw.OBSERVER_SHA)
                return b"SYNTHETIC observer APK boundary"
            return real_verify(path, expected)
        perfetto = []
        def trace_command(argv, **kwargs):
            self.assertEqual(argv[0], "/system/bin/perfetto")
            self.assertNotIn("timeout", kwargs)
            if "--txt" in argv:
                staged = Path(argv[argv.index("-c") + 1]).read_text()
                expected = (HERE / "frame-correlation.pbtxt").read_text()
                self.assertTrue(staged.startswith(expected + '\nunique_session_name: "'))
                self.assertEqual(hashlib.sha256(expected.encode()).hexdigest(), driver.CONFIG_SHA)
            perfetto.append(argv)
            kwargs["stdout"].write(b"SYNTHETIC Perfetto response\n")
            return SimpleNamespace(returncode=0 if "--txt" in argv else 2)
        def module(name, data, path):
            value = real_module(name, data, path)
            if name == "bound_qa_recovery":
                return self.q
            if name == "bound_physical_adapter":
                value.subprocess, value.os = self.ri.subprocess, self.root_os
            if name == "diagnostic_verified_capture":
                value.subprocess = SimpleNamespace(run=trace_command, STDOUT=subprocess.STDOUT)
                value.os = self.root_os
                value.Path = lambda p: SimpleNamespace(is_file=lambda: True) if p == "/system/bin/perfetto" else Path(p)
            return value
        self.rw.verified_bytes, self.rw.module_bytes = verify, module
        # This test's private driver module gets the already hash-verified wrapper.
        original_loader = driver.wrapper_module
        driver.wrapper_module = lambda path: self.rw
        self.addCleanup(setattr, driver, "wrapper_module", original_loader)
        argv = ["run", "--root-wrapper", str(BOUND / "root_wrapper.py"),
                "--adapter", str(BOUND / "run_interface.py"), "--qa-recovery", str(REPO / "scripts/qa_recovery.py"),
                "--observer", str(observer), "--output-parent", str(self.out),
                "--evidence-dir", str(self.args.evidence_dir), "--trace-dir", str(self.args.trace_dir)]
        for name in ("plan", "interface", "admission", "qualification"):
            argv += ["--" + name, str(getattr(self.args, name)), "--" + name + "-sha256",
                     getattr(self.args, name + "_sha256")]
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            code = driver.main(argv)
        summary = json.loads(output.getvalue())
        self.assertEqual((code, summary["status"]), (0, "orchestration_complete"))
        self.assertEqual(len(perfetto), 2)
        self.assertTrue(any(arg.startswith("--is_detached=") for arg in perfetto[1]))
        self.assertTrue(summary["trace_validation_required"])
        receipt = json.loads((self.args.trace_dir / "capture-receipt.json").read_text())
        self.assertEqual(receipt["start_boundary"], "after_original_guard_before_helper_probe")
        self.assertEqual(receipt["session_end_state"], "not_reattachable")
        for directory in (self.args.trace_dir, self.args.evidence_dir, self.out / self.interface["planned_attempt_id"]):
            self.assertEqual(directory.stat().st_mode & 0o777, 0o700)
            for path in directory.iterdir():
                self.assertEqual(path.stat().st_mode & 0o777, 0o600)


if __name__ == "__main__":
    unittest.main(verbosity=2)
