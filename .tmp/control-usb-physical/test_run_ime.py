"""Offline integration controls: synthetic inputs, pinned f07 dispatcher, no network.

Run tests mock observe completely. Separate observe tests exercise the real pinned
reader parsers over synthetic dumps, including the observed two-indent structure.
No runtime driver, reader or engine source is modified by these tests.
"""
import argparse
import contextlib
import copy
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import socket
import struct
import unittest
from unittest.mock import patch
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
ENGINE = HERE.parent / "control-usb-e4/usb_stage_install.py"
READER = HERE.parent / "control-usb-e4/launch-floating-usb-v1.py"
ADAPTER = ROOT / "docs/qa/20261124-control-app/performance/campaign2-binding/run_interface.py"
DRIVER = HERE / "run_ime.py"
DRIVER_SHA = hashlib.sha256(DRIVER.read_bytes()).hexdigest()
spec = importlib.util.spec_from_file_location("ime_driver_under_test", DRIVER)
d = importlib.util.module_from_spec(spec)
spec.loader.exec_module(d)
TRANSPORT = dict(serial="MZONCYTO5DW8Y9S8", usb="3-2", transport_id=7)
READER_TRANSPORT = dict(TRANSPORT, usb="usb:3-2")
IME = "synthetic.ime/synthetic.ime.Service"
FOCUS = dict(window="abc", activity="def", component="synthetic.owner/synthetic.owner.Activity", task=41, user=0)


def packet(kind, payload):
    return struct.pack("<BI", kind, len(payload)) + payload


class OfflineFixture(unittest.TestCase):
    def setUp(self):
        self.assertEqual(hashlib.sha256(DRIVER.read_bytes()).hexdigest(), DRIVER_SHA, "driver changed during suite")
        self.stack = contextlib.ExitStack()
        self.addCleanup(self.stack.close)
        self.stack.enter_context(patch.object(socket, "socket", side_effect=AssertionError("network forbidden")))
        self.stack.enter_context(patch.object(socket, "create_connection", side_effect=AssertionError("network forbidden")))
        self.e = d.module(ENGINE, d.ENGINE)
        self.m = d.module(READER, d.READER)
        self.adapter = d.module(ADAPTER, d.ADAPTER)  # Actual f07 ArmedLaunch, never a stand-in.
        self.tmp = self.stack.enter_context(tempfile.TemporaryDirectory(prefix="ime-synthetic-", dir=HERE))
        self.base = Path(self.tmp)
        old_mask = os.umask(0o077)
        self.stack.callback(os.umask, old_mask)
        self.profile = dict(schema="control-usb-physical-ime-profile-v1", app_sha256=d.APP,
                            source_revision=d.SOURCE, library_revision=d.LIBRARY,
                            observer_sha256="a" * 64, helper_sha256="b" * 64,
                            helper_device_path="/data/local/tmp/control-usb-physical-e4-20261124/synthetic.jar",
                            helper_class="SyntheticFloatingLaunch", window_contract=d.WINDOW,
                            dimensions=dict(d.DIMENSIONS), launch_rect=list(d.RECT))
        self.device = dict(transport=dict(TRANSPORT), serial=TRANSPORT["serial"], sdk="36",
                           shell_uid="2000", user="0", boot_id="synthetic-only")
        self.observation = dict(public=dict(device=self.device, production=dict(uid=11316, apk="synthetic-stable")),
                                target=dict(uid=11519, apk=dict(sha256=d.APP)),
                                observer=dict(uid=11522, apk=dict(sha256="a" * 64)),
                                focus=FOCUS, ime=IME, external_activity_sha256="c" * 64)

    def write(self, name, value):
        path = self.base / name
        path.write_text(json.dumps(value))
        path.chmod(0o600)
        return path


class RunControls(OfflineFixture):
    def setUp(self):
        super().setUp()
        self.state = self.base / "attempt-01"
        profile = self.write("profile.json", self.profile)
        fit = self.write("fit.json", dict(synthetic_fixture_only=True))
        sha = lambda p: hashlib.sha256(p.read_bytes()).hexdigest()
        checks = ("manual_home_settings_fit", "onboarding_complete", "unused_empty_editors",
                  "notification_normal_choice", "observer_audit_and_symbol_proof", "helper_reviewed",
                  "no_external_change", "no_conflicting_input_or_recording")
        ad = dict(schema="control-usb-physical-ime-admission-v1", allowed=True,
                  checks=dict.fromkeys(checks, True), profile_sha256=sha(profile), fit_sha256=sha(fit),
                  driver_sha256=DRIVER_SHA, attempt_id=self.state.name,
                  selected_ime=IME, device=self.device, focus=FOCUS, not_after_host_wall_ns=1000)
        admission = self.write("admission.json", ad)
        self.args = argparse.Namespace(engine=ENGINE, reader=READER, adapter=ADAPTER,
                                       profile=profile, fit=fit, admission=admission,
                                       attempt_dir=self.state, profile_sha256=sha(profile))
        self.now = self.stack.enter_context(patch.object(d.time, "time_ns", return_value=10))
        modules = {ENGINE: self.e, READER: self.m, ADAPTER: self.adapter}
        self.stack.enter_context(patch.object(d, "module", side_effect=lambda p, expected: modules[p]))
        self.observe = self.stack.enter_context(patch.object(d, "observe", side_effect=lambda e, m, transport: copy.deepcopy(self.observation)))
        self.transport = dict(TRANSPORT)
        self.instances, self.services, self.launches, self.probes = [], [], [], []
        self.connects = 0
        self.arm_changes = {}
        self.probe_changes = {}
        self.launch_exception = None
        self.duplicate_arm = False
        self.at_arm = lambda: None
        self.after_transport_selection = lambda: None
        self.instrument_drained = False
        self.expected_stdout = b""
        self.stderr = b"synthetic stderr bytes\x80\x00\n"
        outer = self
        original_adb = self.e.Adb

        class FakeAdb(original_adb):
            # Keep f6's real shell/service/parser; replace all physical I/O.
            def __init__(self):
                self.selected = dict(outer.transport)
                outer.instances.append(self)

            def inventory(self):
                return dict(outer.transport)

            def connect(self):
                outer.connects += 1
                return Wire(self, outer.connects)

        class Wire:
            def __init__(self, owner, number):
                self.owner, self.number = owner, number
                self.raw = io.BytesIO()
                self.instrument = False
                self.arm_hook_done = False

            def __enter__(self):
                return self

            def __exit__(self, *args):
                pass

            def sendall(self, raw):
                if raw == struct.pack("<BI", 4, 0):
                    return  # f6 stdin EOF.
                size = int(raw[:4], 16)
                service = raw[4:].decode()
                outer.assertEqual(size, len(raw[4:]))
                outer.services.append(service)
                if service.startswith("host:transport-id:"):
                    outer.assertEqual(service, "host:transport-id:7")
                    self.raw = io.BytesIO(b"OKAY")
                    if self.number == 2:
                        outer.after_transport_selection()
                    return
                invocation = json.loads((outer.state / "invocation.json").read_text())
                outer.assertTrue(service.startswith("shell,v2,raw:"))
                command = service[len("shell,v2,raw:"):]
                if command == outer.e.shlex.join(invocation["instrumentation_argv"]):
                    outer.assertTrue((outer.state / "instrument.unknown.json").is_file())
                    self.instrument = True
                    fields = dict(invocation["armed_status"], **outer.arm_changes)
                    prefix = "".join("INSTRUMENTATION_STATUS: " + k + "=" + v + "\n" for k, v in fields.items()).encode()
                    complete = prefix + b"INSTRUMENTATION_STATUS_CODE: 0\n"
                    suffix = (complete if outer.duplicate_arm else b"") + b"tail fully drained\nINSTRUMENTATION_CODE: -1\n"
                    outer.expected_stdout = complete + suffix
                    # Separate status fields and delimiter: no premature launch.
                    chunks = [prefix[:19], prefix[19:], b"INSTRUMENTATION_STATUS_CODE: 0\n", suffix]
                    self.raw = io.BytesIO(b"OKAY" + b"".join(packet(1, c) for c in chunks)
                                         + packet(2, outer.stderr) + packet(3, b"\x00"))
                else:
                    mode = "probe" if command == outer.e.shlex.join(invocation["probe_argv"]) else "launch"
                    outer.assertEqual(command, outer.e.shlex.join(invocation[mode + "_argv"]))
                    outer.assertTrue((outer.state / (mode + ".unknown.json")).is_file())
                    (outer.probes if mode == "probe" else outer.launches).append(self.owner)
                    if mode == "launch" and outer.launch_exception:
                        raise outer.launch_exception
                    data = dict(uid=2000, nonce=invocation["floating_reference"]["nonce"], mode=mode,
                                display=0, windowing_mode=5, bounds="40 300 1040 1900")
                    data.update(dict(launched=False) if mode == "probe" else dict(start_result=0))
                    if mode == "probe":
                        data.update(outer.probe_changes)
                    self.raw = io.BytesIO(b"OKAY" + packet(1, json.dumps(data).encode()) + packet(3, b"\x00"))

            def recv(self, size):
                raw = self.raw.read(size)
                if self.instrument and b"physical_float_launch_armed" in raw and not self.arm_hook_done:
                    outer.assertFalse(outer.launches)
                    self.arm_hook_done = True
                    outer.at_arm()
                if self.instrument and not raw:
                    outer.instrument_drained = True
                return raw

        self.e.Adb = FakeAdb
        self.e.checked = lambda adb, argv: self.profile["helper_sha256"] + "  " + self.profile["helper_device_path"]

    def run_once(self):
        with contextlib.redirect_stdout(io.StringIO()):
            return d.run(self.args)

    def terminal(self):
        return json.loads((self.state / "terminal.json").read_text())

    def assert_drained(self):
        self.assertTrue(self.instrument_drained)
        self.assertEqual((self.state / "instrument.stdout").read_bytes(), self.expected_stdout)
        self.assertEqual((self.state / "instrument.stderr").read_bytes(), self.stderr)
        self.assertEqual(self.terminal()["outcome"], "known_shell_exit")

    def test_complete_armed_bundle_launches_once_on_same_client_and_drains(self):
        self.assertEqual(self.run_once(), 0)
        self.assertEqual(len(self.instances), 1)
        self.assertEqual(self.probes, self.launches)
        self.assertEqual(len(self.launches), 1)
        self.assertTrue(self.terminal()["launch_consumed"])
        self.assertEqual(self.terminal()["errors"], [])
        self.assert_drained()
        self.assertEqual(self.observe.call_count, 3)
        for call in self.observe.call_args_list:
            self.assertEqual(call.args[2], TRANSPORT)

    def test_wrong_armed_identity_never_launches_and_drains(self):
        self.arm_changes["verified_app_sha256"] = "0" * 64
        self.assertEqual(self.run_once(), 1)
        self.assertFalse(self.launches)
        self.assertFalse((self.state / "launch.unknown.json").exists())
        self.assertIn("armed identity mismatch", " ".join(self.terminal()["errors"]))
        self.assert_drained()

    def test_helper_exception_keeps_unknown_consumes_once_and_drains_duplicate_arm(self):
        self.launch_exception = OSError("synthetic uncertain helper transport")
        self.duplicate_arm = True
        self.assertEqual(self.run_once(), 1)
        self.assertEqual(len(self.launches), 1)
        self.assertTrue(self.terminal()["launch_consumed"])
        self.assertTrue((self.state / "launch.unknown.json").exists())
        self.assertFalse((self.state / "launch.terminal.json").exists())
        self.assert_drained()
        with self.assertRaises(FileExistsError):
            self.run_once()
        self.assertEqual(len(self.launches), 1)

    def test_expiry_after_transport_selection_prevents_instrument_request(self):
        self.after_transport_selection = lambda: setattr(self.now, "return_value", 1000)
        self.assertEqual(self.run_once(), 1)
        self.assertFalse(any("am instrument" in service for service in self.services))
        self.assertFalse(self.launches)
        self.assertEqual(self.terminal()["outcome"], "not_dispatched")
        self.assertTrue((self.state / "instrument.unknown.json").exists())

    def test_reconnect_after_arm_cannot_reselect_a_new_helper_transport(self):
        self.at_arm = lambda: self.transport.update(transport_id=8)
        self.assertEqual(self.run_once(), 1)
        self.assertFalse(self.launches)
        self.assertEqual(len(self.instances), 1)
        self.assertTrue((self.state / "launch.unknown.json").exists())
        self.assertFalse((self.state / "launch.terminal.json").exists())
        self.assertIn("usb_transport_changed", " ".join(self.terminal()["errors"]))
        self.assert_drained()

    def test_wrong_helper_uid_holds_before_instrumentation_or_launch(self):
        self.probe_changes["uid"] = 0
        with self.assertRaisesRegex(ValueError, "helper_identity"):
            self.run_once()
        self.assertEqual(len(self.probes), 1)
        self.assertFalse(self.launches)
        self.assertFalse((self.state / "instrument.unknown.json").exists())

    def test_wrong_profile_dimensions_hold_before_observation_or_helper(self):
        self.profile["dimensions"]["density_dpi"] = 464
        self.write("profile.json", self.profile)
        self.args.profile_sha256 = hashlib.sha256(self.args.profile.read_bytes()).hexdigest()
        ad = json.loads(self.args.admission.read_text())
        ad["profile_sha256"] = self.args.profile_sha256
        self.write("admission.json", ad)
        with self.assertRaisesRegex(ValueError, "profile_geometry"):
            self.run_once()
        self.assertFalse(self.state.exists())
        self.assertFalse(self.observe.called)
        self.assertFalse(self.instances)


class ObserveControls(OfflineFixture):
    def setUp(self):
        super().setUp()
        self.reader_transport = dict(READER_TRANSPORT)
        self.engine_transport = dict(TRANSPORT)
        # Exact field content retained in normal-resume-01/external-after-projection;
        # root's separate read-only raw dump establishes indentation 2 versus 6.
        self.root_config = (
            "  overrideConfig={1.0 ?mcc0mnc [en_AU] ldltr sw410dp w410dp h912dp 421dpi nrml long compactNeeded hdr port night finger -keyb/v/h -nav/h "
            "winConfig={ mBounds=Rect(0, 0 - 1080, 2400) mAppBounds=Rect(0, 0 - 1080, 2400) mMaxBounds=Rect(0, 0 - 1080, 2400) "
            "mDisplayRotation=ROTATION_0 mWindowingMode=fullscreen mActivityType=undefined mAlwaysOnTop=undefined mRotation=ROTATION_0} as.8 s.32615 fontWeightAdjustment=0}\n")
        self.nested_config = (
            "      overrideConfig={0.0 ?mcc0mnc ?localeList ?layoutDir ?swdp ?wdp ?hdp ?density ?lsize ?long ?round ?ldr ?wideColorGamut ?orien ?uimode ?night ?touch ?keyb/?/? ?nav/? "
            "winConfig={ mBounds=Rect(0, 0 - 0, 0) mAppBounds=null mMaxBounds=Rect(0, 0 - 0, 0) mDisplayRotation=undefined mWindowingMode=fullscreen "
            "mActivityType=undefined mAlwaysOnTop=undefined mRotation=undefined} ?fontWeightAdjustment}\n")
        self.raw = dict(
            activities="ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)\n",
            recents="ACTIVITY MANAGER RECENT TASKS (dumpsys activity recents)\n",
            windows="WINDOW MANAGER WINDOWS (dumpsys window windows)\n", input="Input Dispatcher State:\n",
            displays="WINDOW MANAGER DISPLAY CONTENTS\n  Display: mDisplayId=0 (organized)\n" + self.root_config + self.nested_config
                     + "    mCurrentFocus=Window{abc u0 synthetic.owner/synthetic.owner.Activity}\n"
                     + "    mFocusedApp=ActivityRecord{def u0 synthetic.owner/synthetic.owner.Activity t41}\n",
            processes=self.m.PROCESSES_HEADER + "\n  mForceBackgroundCheck=false\n",
            policy="WINDOW MANAGER POLICY STATE\n  KeyguardServiceDelegate\n    showing=false\n    inputRestricted=false\n    secure=true\n",
            audio="RecordActivityMonitor dump time: SYNTHETIC\n\nEvents log: recording activity received\n",
            ime="Input method service state:\n  mInputShown=false\n")
        outer = self

        class ReaderAdb:
            def admit(self):
                self.selected = dict(outer.reader_transport)

        class MetadataAdb:
            def __init__(self):
                self.selected = dict(outer.engine_transport)

        self.m.Adb, self.e.Adb = ReaderAdb, MetadataAdb
        self.m.collect = lambda reader: copy.deepcopy(self.raw)
        self.e.public_sample = lambda adb: copy.deepcopy(self.observation["public"])
        self.e.package_identity = lambda adb, package: copy.deepcopy(self.observation["target" if package == d.QA else "observer"])
        self.e.checked = lambda adb, argv: ("instrumentation:" + d.RUNNER + " (target=" + d.QA + ")\n" if argv[1:3] == ["list", "instrumentation"] else IME)
        self.e.filtered_dump = lambda *args: ("synthetic inactive service sample", {})
        self.e.service_sample = lambda raw: []

    def observe(self):
        return d.observe(self.e, self.m, dict(TRANSPORT))

    def test_real_cross_schema_transport_and_nested_empty_config_pass(self):
        result = self.observe()
        self.assertEqual(result["focus"], FOCUS)
        self.assertEqual(result["ime"], IME)
        self.assertEqual(self.reader_transport["usb"], "usb:3-2")
        self.assertEqual(self.engine_transport["usb"], "3-2")

    def test_reader_reconnect_rejected(self):
        self.reader_transport["transport_id"] = 8
        with self.assertRaisesRegex(ValueError, "reader_transport_changed"):
            self.observe()

    def test_metadata_reconnect_rejected(self):
        self.engine_transport["transport_id"] = 8
        with self.assertRaisesRegex(ValueError, "metadata_transport_changed"):
            self.observe()

    def test_blank_activity_or_recents_inventory_is_unknown(self):
        for key in ("activities", "recents"):
            with self.subTest(key=key):
                original = self.raw[key]
                self.raw[key] = ""
                with self.assertRaisesRegex(ValueError, "activity_inventory_unknown"):
                    self.observe()
                self.raw[key] = original

    def test_unparsed_exact_qa_reference_is_not_absence(self):
        self.raw["activities"] += "UnparsedRecord package=" + d.QA + "\n"
        with self.assertRaisesRegex(ValueError, "unparsed_or_active_qa_reference"):
            self.observe()

    def test_rotation_change_with_same_focus_rejected(self):
        self.raw["displays"] = self.raw["displays"].replace("mDisplayRotation=ROTATION_0", "mDisplayRotation=ROTATION_90")
        with self.assertRaisesRegex(ValueError, "rotation_changed"):
            self.observe()

    def test_density_change_with_same_focus_rejected(self):
        self.raw["displays"] = self.raw["displays"].replace("421dpi", "464dpi")
        with self.assertRaisesRegex(ValueError, "density_changed"):
            self.observe()

    def test_missing_or_multiple_root_config_cannot_use_nested_config(self):
        original = self.raw["displays"]
        for config in ("", self.root_config * 2):
            with self.subTest(config=config):
                self.raw["displays"] = original.replace(self.root_config, config)
                with self.assertRaisesRegex(self.m.Hold, "display_configuration_unknown"):
                    self.observe()


if __name__ == "__main__":
    print("driver_sha256=" + DRIVER_SHA, flush=True)
    print("armed_adapter_sha256=" + d.ADAPTER, flush=True)
    unittest.main(verbosity=2)
