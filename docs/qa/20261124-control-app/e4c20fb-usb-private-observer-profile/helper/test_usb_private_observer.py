"""Focused fixed-profile tests. No real socket, phone, install or UI execution."""
import contextlib
import copy
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import socket
import tempfile
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
ENGINE = HERE / "usb_stage_install.py"
spec = importlib.util.spec_from_file_location("observer_profile_tested", HERE / "usb_private_observer.py")
p = importlib.util.module_from_spec(spec); spec.loader.exec_module(p)


def target():
    return dict(package=p.TARGET, uid=p.TARGET_UID,
                apk=dict(path="/data/app/target/base.apk", sha256=p.TARGET_SHA, bytes=34564441))


def sample(installed=False):
    return dict(device=dict(serial="synthetic-usb", boot_id="synthetic-boot"),
                qa=dict(global_registry="present" if installed else "exact_absent",
                        **{"0_installed": [dict(package=p.OBSERVER, uid=11520)] if installed else [],
                           "0_including_retained": []}),
                production=dict(package="app.smallthingz.control", uid=11316))


class FakeAdb:
    selected = dict(serial="synthetic-usb", transport_id=1)
    def __init__(self, state, runner=p.RUNNER, target_package=p.TARGET):
        self.state, self.runner, self.target_package = state, runner, target_package
        self.installed, self.installs = False, []

    def shell(self, argv, *, sinks=None, script=False):
        if argv[:3] == ["/system/bin/pm", "list", "instrumentation"]:
            assert argv[-1] == p.TARGET
            output = (f"instrumentation:{p.OBSERVER}/{self.runner} (target={self.target_package})\n"
                      if self.installed else "")
            return dict(exit_code=0, stdout=output.encode(), stderr=b"")
        assert argv[:5] == ["/system/bin/pm", "install", "-R", "--user", "0"]
        assert json.loads((self.state / "install-pm.unknown.json").read_text())["outcome"] == "unknown"
        self.installs.append(argv); self.installed = True
        sinks[0](b"Success\n")
        return dict(exit_code=0, stdout=b"", stderr=b"")


class ProfileChecks(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="profile-offline-", dir=HERE)
        self.state = Path(self.temp.name) / "private-state"
        self.state.mkdir(mode=0o700)
        self.umask = os.umask(0o077)
        self.net = patch.object(socket.socket, "connect", side_effect=AssertionError("offline network forbidden"))
        self.net.start()

    def tearDown(self):
        self.net.stop(); os.umask(self.umask)
        self.temp.cleanup()  # Only this test's owned synthetic files.

    def setup_install(self, targets=None, runner=p.RUNNER, target_package=p.TARGET):
        engine, reader = p.load_engine(ENGINE)
        fake = FakeAdb(self.state, runner, target_package)
        engine.public_sample = lambda adb: sample(fake.installed)  # device metadata boundary only
        observed = iter(targets or [target(), target(), target()])
        reader.package_identity = lambda adb, package: copy.deepcopy(next(observed))
        engine = p.configure(engine, reader, self.state, "install")
        artifact = dict(path=engine.REMOTE_APK, sha256=p.OBSERVER_SHA, bytes=832289)
        engine.identity = lambda adb: sample()["device"]
        engine.qa_inventory = lambda adb: sample()["qa"]
        engine.remote_artifact = lambda adb: artifact
        engine.package_identity = lambda adb, package: dict(package=p.OBSERVER, uid=11520, apk=artifact)
        engine.save(self.state, "check.final.json", dict(status="readonly_compatible", device=sample()["device"]))
        engine.save(self.state, "stage.final.json", dict(status="staged", device=sample()["device"], artifact=artifact))
        return engine, fake

    def test_actual_audit_manifest_and_fixed_profile(self):
        audit_dir = HERE.parent / "control-private-observer-e4-20261124"
        raw = (audit_dir / "signed-observer-audit.json").read_bytes()
        self.assertEqual(hashlib.sha256(raw).hexdigest(), p.AUDIT_SHA)
        audit = json.loads(raw)
        self.assertIs(audit["test_only_flag"], False)
        self.assertEqual(audit["runner"], p.RUNNER)
        self.assertEqual(audit["target_package"], p.TARGET)
        self.assertEqual(hashlib.sha256((audit_dir / "manifest.txt").read_bytes()).hexdigest(), audit["manifest_sha256"])
        apk = audit_dir / "control-private-observer.apk"
        self.assertEqual(apk.stat().st_size, 832289)
        self.assertEqual(hashlib.sha256(apk.read_bytes()).hexdigest(), p.OBSERVER_SHA)
        engine, reader = p.load_engine(ENGINE)
        p.configure(engine, reader, self.state, "check")
        self.assertEqual(engine.QA, p.OBSERVER); self.assertEqual(reader.QA, p.TARGET)
        self.assertEqual(engine.HOST_APK.name, "control-private-observer-2fc8.apk")
        self.assertEqual(engine.REMOTE_DIR, "/data/local/tmp/control-usb-private-e4-20261124")
        self.assertEqual(engine.INSTALL, ["/system/bin/pm", "install", "-R", "--user", "0", engine.REMOTE_APK])
        self.assertEqual(hashlib.sha256(ENGINE.read_bytes()).hexdigest(), p.ENGINE_SHA)

    def test_corrupt_engine_rejected_before_execution(self):
        changed = Path(self.temp.name) / "changed.py"
        changed.write_bytes(ENGINE.read_bytes() + b"\nraise AssertionError('must not execute')\n")
        with self.assertRaisesRegex(ValueError, "frozen_engine_hash_mismatch"):
            p.load_engine(changed)

    def test_old_f233_state_rejected_before_reservation(self):
        engine, _ = p.load_engine(ENGINE)
        engine.save(self.state, "check.final.json", dict(status="readonly_compatible"))
        with contextlib.redirect_stdout(io.StringIO()):
            code = p.main(["stage", "--engine", str(ENGINE), "--state-dir", str(self.state)])
        self.assertEqual(code, 1)
        self.assertFalse((self.state / "stage.start.json").exists())

    def test_real_engine_install_hooks_verify_before_admission_after_and_private_runner(self):
        engine, fake = self.setup_install()
        result = engine.execute("install", self.state, lambda: fake)
        self.assertEqual(result["status"], "fresh_install_verified")
        self.assertEqual(len(fake.installs), 1)
        self.assertTrue(result["checks"]["target_public_identity_equal"])
        self.assertEqual(len(list(self.state.glob("install.profile-target-*.json"))), 3)
        after = json.loads((self.state / "install.after.json").read_text())
        self.assertEqual(after["target"]["uid"], 11519)
        self.assertEqual(after["private_instrumentation"][0]["runner"], p.RUNNER)
        self.assertEqual(after["install_profile"], p.PROFILE)
        with self.assertRaises(FileExistsError): engine.execute("install", self.state, lambda: fake)

    def test_wrong_target_before_blocks_install_and_retains_observation(self):
        wrong = target(); wrong["uid"] = 11518
        engine, fake = self.setup_install(targets=[wrong])
        result = engine.execute("install", self.state, lambda: fake)
        self.assertEqual(result["status"], "held"); self.assertEqual(fake.installs, [])
        self.assertEqual(result["error"], "installed_f233_uid11519_target_required")
        self.assertTrue((self.state / "install.profile-target-01.json").exists())

    def test_target_changed_at_dispatch_blocks_install(self):
        wrong = target(); wrong["apk"]["sha256"] = "0" * 64
        engine, fake = self.setup_install(targets=[target(), wrong, target()])
        result = engine.execute("install", self.state, lambda: fake)
        self.assertEqual(result["status"], "held"); self.assertEqual(fake.installs, [])
        self.assertFalse((self.state / "install-pm.unknown.json").exists())

    def test_target_changed_after_install_holds_without_retry(self):
        wrong = target(); wrong["uid"] = 11518
        engine, fake = self.setup_install(targets=[target(), target(), wrong])
        result = engine.execute("install", self.state, lambda: fake)
        self.assertEqual(result["status"], "held"); self.assertEqual(len(fake.installs), 1)
        self.assertTrue(result["requires_root_reconciliation"])
        self.assertEqual(result["after_error"], "installed_f233_uid11519_target_required")

    def test_wrong_installed_runner_holds_and_keeps_mismatch(self):
        engine, fake = self.setup_install(runner="dev.aicore.app.phone.qa.ControlPhysicalRunner")
        result = engine.execute("install", self.state, lambda: fake)
        self.assertEqual(result["status"], "held"); self.assertEqual(len(fake.installs), 1)
        observed = json.loads((self.state / "install.profile-instrumentation-03.json").read_text())
        self.assertIs(observed["matches_expected"], False)

    def test_wrong_instrumentation_target_holds(self):
        engine, fake = self.setup_install(target_package="app.smallthingz.control")
        result = engine.execute("install", self.state, lambda: fake)
        self.assertEqual(result["status"], "held")
        self.assertEqual(result["after_error"], "instrumentation_list_unrecognized")


if __name__ == "__main__":
    unittest.main(verbosity=2)
