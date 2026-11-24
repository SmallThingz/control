"""Focused replacement controls; all device boundaries are synthetic, no network."""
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
ENGINE = HERE.parent / "control-usb-e4/usb_stage_install.py"
spec = importlib.util.spec_from_file_location("observer_update", HERE / "observer-update.py")
p = importlib.util.module_from_spec(spec)
spec.loader.exec_module(p)
C = dict(apk_sha256="a" * 64, apk_bytes=17, audit_sha256="b" * 64,
         manifest_sha256="c" * 64, signer_sha256="d" * 64,
         runner="dev.aicore.app.phone.qa.SyntheticPhysicalRunner")


class FakeAdb:
    selected = dict(serial="synthetic-usb", transport_id=7)
    def __init__(self, state, engine):
        self.state, self.e = state, engine
        self.updated, self.installs, self.stages, self.calls = False, [], [], 0
        self.fail, self.unknown = False, False
        self.target_drift, self.observer_drift, self.production_drift = set(), set(), set()

    def target(self):
        return dict(package=p.TARGET, uid=11518 if self.calls in self.target_drift else p.TARGET_UID,
                    apk=dict(path="/data/app/target/base.apk", sha256=p.TARGET_SHA, bytes=p.TARGET_BYTES))

    def observer(self):
        return dict(package=p.OBSERVER, uid=p.OBSERVER_UID,
                    apk=dict(path="/data/app/new/base.apk" if self.updated else "/data/app/old/base.apk",
                             sha256="0" * 64 if self.calls in self.observer_drift else C["apk_sha256"] if self.updated else p.OLD_SHA,
                             bytes=C["apk_bytes"] if self.updated else p.OLD_BYTES))

    def sample(self):
        self.calls += 1
        row = [dict(package=p.OBSERVER, uid=p.OBSERVER_UID)]
        return dict(device=dict(serial="synthetic-usb", boot_id="synthetic-boot"),
                    production=dict(uid=11316, apk_sha256="drift" if self.calls in self.production_drift else "stable"),
                    qa=dict(global_registry="present", **{"0_installed": row, "0_including_retained": row}))

    def shell(self, argv, *, sinks=None, script=False):
        assert script is False
        if argv == ["/system/bin/pm", "list", "instrumentation", p.TARGET]:
            runner = C["runner"] if self.updated else p.OLD_RUNNER
            return dict(exit_code=0, stdout=f"instrumentation:{p.OBSERVER}/{runner} (target={p.TARGET})\n".encode(), stderr=b"")
        if argv == ["/system/bin/stat", "-c", "%F:%u:%a", self.e.REMOTE_DIR]:
            return dict(exit_code=0, stdout=b"directory:2000:700\n", stderr=b"")
        if argv == self.e.INSTALL:
            assert json.loads((self.state / "install-pm.unknown.json").read_text())["outcome"] == "unknown"
            self.installs.append(argv)
            if self.unknown:
                self.updated = True
                sinks[0](b"partial\n")
                raise OSError("synthetic uncertain transport")
            self.updated = not self.fail
            sinks[0](b"Failure\n" if self.fail else b"Success\n")
            return dict(exit_code=1 if self.fail else 0, stdout=b"", stderr=b"")
        assert argv in (["/system/bin/mkdir", "-m", "700", self.e.REMOTE_DIR],
                        ["/system/bin/chmod", "600", self.e.REMOTE_APK])
        self.stages.append(argv)
        return dict(exit_code=0, stdout=b"", stderr=b"")

    def send(self, source):
        assert (self.state / "stage-send.unknown.json").exists()
        self.stages.append(["synthetic-send", source.read().decode()])


class ReplacementChecks(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="update-offline-", dir=HERE)
        self.root = Path(self.temp.name)
        self.state = self.root / "state"
        self.mask = os.umask(0o077)
        self.net = patch.object(socket.socket, "connect", side_effect=AssertionError("no network in host tests"))
        self.net.start()

    def tearDown(self):
        self.net.stop()
        os.umask(self.mask)
        self.temp.cleanup()  # Only this test's owned synthetic fixtures.

    def setup_operation(self, operation="install"):
        e, reader = p.engines(ENGINE)
        profile = p.configure(e, C)
        fake = FakeAdb(self.state, e)
        e.public_sample = lambda adb: fake.sample()
        e.package_identity = lambda adb, package: fake.observer()
        reader.package_identity = lambda adb, package: fake.target()
        @contextlib.contextmanager
        def host(): yield io.BytesIO(b"synthetic payload")
        e.host_apk = host
        artifact = dict(path=e.REMOTE_APK, sha256=C["apk_sha256"], bytes=C["apk_bytes"])
        e.remote_artifact = lambda adb: artifact
        if operation != "check":
            self.state.mkdir(mode=0o700)
            device = dict(serial="synthetic-usb", boot_id="synthetic-boot")
            e.save(self.state, "check.final.json", dict(status="readonly_compatible", device=device))
            if operation == "install":
                e.save(self.state, "stage.final.json", dict(status="staged", device=device, artifact=artifact))
        run = lambda: p.execute(e, reader, C, profile, operation, self.state, lambda: fake)
        return e, fake, run

    def test_unbound_pins_hold_before_engine_state_or_network(self):
        with patch.object(p, "CANDIDATE", None), patch.object(p, "engines", side_effect=AssertionError("must not load")), contextlib.redirect_stdout(io.StringIO()) as out:
            code = p.main(["check", "--state-dir", str(self.state), "--engine", str(ENGINE), "--audit-dir", str(self.root)])
        self.assertEqual(code, 1)
        self.assertIn("actual_signed_candidate_audit_pending", out.getvalue())
        self.assertFalse(self.state.exists())

    def audit_fixture(self, *, cert=p.CERT, test_only=False, version=False, corrupt_manifest=False,
                      source=p.OBSERVER_SOURCE, target_source=p.TARGET_SOURCE):
        manifest = "E: manifest (line=2)\n" + ("    A: android:versionCode(0x0101021b)=(type 0x10)0x1\n" if version else "")
        signer = "Verifies\nNumber of signers: 1\nV3.0 Signer: certificate SHA-256 digest: " + cert + "\n"
        digest = lambda s: hashlib.sha256(s.encode()).hexdigest()
        c = dict(C, manifest_sha256=digest(manifest), signer_sha256=digest(signer))
        audit = dict(artifact_audit_pass=True, test_only_flag=test_only, package=p.OBSERVER, target_package=p.TARGET,
                     runner=c["runner"], certificate_sha256=cert, source_commit=source,
                     target_source_commit=target_source, library_commit=p.LIBRARY,
                     manifest_sha256=c["manifest_sha256"], certificate_verification_sha256=digest(signer),
                     signed_apk=dict(sha256=c["apk_sha256"], bytes=c["apk_bytes"]), target_apk=dict(sha256=p.TARGET_SHA, unchanged=True))
        raw = json.dumps(audit)
        c["audit_sha256"] = digest(raw)
        for name, value in (("signed-observer-audit.json", raw), ("manifest.txt", manifest + ("changed" if corrupt_manifest else "")),
                            ("signer-verification.txt", signer)):
            (self.root / name).write_text(value)
        return c

    def test_candidate_requires_bound_audit_cert_manifest_and_same_version(self):
        with patch.object(p, "CANDIDATE", self.audit_fixture()): self.assertEqual(p.candidate(self.root)["apk_sha256"], C["apk_sha256"])
        for changes in (dict(cert="0" * 64), dict(test_only=True), dict(version=True), dict(corrupt_manifest=True)):
            with self.subTest(changes=changes), patch.object(p, "CANDIDATE", self.audit_fixture(**changes)):
                with self.assertRaises(ValueError): p.candidate(self.root)

    def test_distinct_observer_and_target_revisions_required(self):
        for changes in (dict(source=p.TARGET_SOURCE), dict(target_source=p.OBSERVER_SOURCE), dict(target_source=None)):
            with self.subTest(changes=changes), patch.object(p, "CANDIDATE", self.audit_fixture(**changes)):
                with self.assertRaisesRegex(ValueError, "candidate_audit_identity_mismatch"):
                    p.candidate(self.root)

    def test_actual_candidate_pins_and_split_provenance(self):
        actual = HERE.parent / "control-usb-observer-e4-20261124"
        c = p.candidate(actual)
        self.assertEqual(c, p.CANDIDATE)
        apk = (actual / "control-usb-observer.apk").read_bytes()
        self.assertEqual(hashlib.sha256(apk).hexdigest(), c["apk_sha256"])
        self.assertEqual(len(apk), c["apk_bytes"])
        e, reader = p.engines(ENGINE)
        profile = p.configure(e, c)
        self.assertEqual(profile["observer_source_commit"], "dd3080a48a7a317eb1b7935ba13021ab46a8fe1a")
        self.assertEqual(profile["target_source_commit"], "e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9")
        self.assertEqual(profile["library_commit"], "e17bec64e38a2d4f1758f993dc1199a57b321a1a")
        self.assertEqual(e.HOST_APK.name, "control-physical-observer-a78a1dfa20f3.apk")
        self.assertEqual(e.REMOTE_DIR, "/data/local/tmp/control-usb-physical-observer-a78a1dfa20f3")
        self.assertEqual(e.INSTALL, ["/system/bin/pm", "install", "-r", "--user", "0", e.REMOTE_APK])
        self.assertEqual(reader.QA, p.TARGET)
        self.assertEqual(hashlib.sha256(ENGINE.read_bytes()).hexdigest(), p.ENGINE_SHA)
        self.assertFalse(self.state.exists())

    def test_corrupt_engine_does_not_execute(self):
        f = self.root / "engine.py"
        f.write_bytes(ENGINE.read_bytes() + b"\nraise AssertionError('must not execute')\n")
        with self.assertRaisesRegex(ValueError, "input_hash_mismatch"): p.engines(f)

    def test_success_exact_replacement_preserves_uid_and_is_not_replayable(self):
        e, fake, run = self.setup_operation()
        self.assertEqual(run()["status"], "replacement_verified")
        self.assertEqual(fake.installs, [["/system/bin/pm", "install", "-r", "--user", "0", e.REMOTE_APK]])
        with self.assertRaises(FileExistsError): run()
        self.assertEqual(len(fake.installs), 1)
        self.assertEqual(hashlib.sha256(ENGINE.read_bytes()).hexdigest(), p.ENGINE_SHA)

    def test_check_and_stage_keep_installed_predecessor(self):
        for operation in ("check", "stage"):
            with self.subTest(operation=operation):
                self.state = self.root / operation
                e, fake, run = self.setup_operation(operation)
                self.assertEqual(run()["status"], {"check": "readonly_compatible", "stage": "staged"}[operation])
                self.assertFalse(fake.updated)
                self.assertEqual(fake.installs, [])
                self.assertEqual(len(fake.stages), 3 if operation == "stage" else 0)

    def test_predecessor_or_target_before_blocks_mutation_and_retains_observation(self):
        for attr in ("observer_drift", "target_drift"):
            with self.subTest(attr=attr):
                self.state = self.root / attr
                e, fake, run = self.setup_operation()
                setattr(fake, attr, {1})
                self.assertEqual(run()["status"], "held")
                self.assertEqual(fake.installs, [])
                self.assertTrue((self.state / "install.before.json").exists())

    def test_admission_drift_holds_before_unknown_or_pm(self):
        for attr in ("observer_drift", "target_drift", "production_drift"):
            with self.subTest(attr=attr):
                self.state = self.root / attr
                e, fake, run = self.setup_operation()
                setattr(fake, attr, {2})
                self.assertEqual(run()["status"], "held")
                self.assertEqual(fake.installs, [])
                self.assertFalse((self.state / "install-pm.unknown.json").exists())
                self.assertTrue((self.state / "install.admission.json").exists())

    def test_after_target_or_production_drift_holds_and_requires_reconciliation(self):
        for attr in ("target_drift", "production_drift"):
            with self.subTest(attr=attr):
                self.state = self.root / attr
                e, fake, run = self.setup_operation()
                setattr(fake, attr, {3})
                result = run()
                self.assertEqual(result["status"], "held")
                self.assertTrue(result["requires_root_reconciliation"])
                self.assertEqual(len(fake.installs), 1)

    def test_nonzero_and_uncertain_dispatch_remain_held_without_retry(self):
        for attr in ("fail", "unknown"):
            with self.subTest(attr=attr):
                self.state = self.root / attr
                e, fake, run = self.setup_operation()
                setattr(fake, attr, True)
                result = run()
                self.assertEqual(result["status"], "held")
                self.assertTrue(result["requires_root_reconciliation"])
                self.assertEqual(len(fake.installs), 1)
                self.assertTrue((self.state / "install-pm.unknown.json").exists())
                self.assertEqual((self.state / "install-pm.result.json").exists(), attr == "fail")

    def test_cross_profile_receipt_rejected_before_phase_reservation(self):
        e, fake, run = self.setup_operation()
        f = self.state / "check.final.json"
        value = json.loads(f.read_text()); value["update_profile"]["old_sha256"] = "0" * 64
        f.write_text(json.dumps(value))
        with self.assertRaises(e.Hold): run()
        self.assertFalse((self.state / "install.start.json").exists())
        self.assertEqual(fake.calls, 0)


if __name__ == "__main__":
    unittest.main(verbosity=2)
