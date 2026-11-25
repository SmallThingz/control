"""New wrapper controls only. Real frozen phase engine; all device I/O is fake."""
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
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
OUTPUT = Path(os.environ["CONTROL_FINAL_TEST_OUTPUT"])
OUTPUT.mkdir(mode=0o700, parents=False, exist_ok=False)
spec = importlib.util.spec_from_file_location("f1_app_update", HERE / "app_update.py")
p = importlib.util.module_from_spec(spec)
spec.loader.exec_module(p)
REAL_MODULE = p.module
PATHS = dict(engine=HERE.parent / "control-usb-e4/usb_stage_install.py",
             updater=HERE.parent / "control-usb-physical/observer-update.py",
             lifecycle=HERE.parent / "control-usb-physical/run_ime.py",
             reader=HERE.parent / "control-usb-e4/launch-floating-usb-v1.py")


class Controls(unittest.TestCase):
    def setUp(self):
        self.stack = contextlib.ExitStack()
        self.addCleanup(self.stack.close)
        self.stack.enter_context(patch.object(socket, "socket", side_effect=AssertionError("device/network forbidden")))
        self.stack.enter_context(patch.object(socket, "create_connection", side_effect=AssertionError("network forbidden")))
        self.root = OUTPUT / self._testMethodName
        self.root.mkdir(mode=0o700)
        mask = os.umask(0o077); self.stack.callback(os.umask, mask)
        self.modules = {k: p.module(v, p.MODULES[k]) for k, v in PATHS.items()}
        self.e, self.u, self.l, self.reader = (self.modules[k] for k in ("engine", "updater", "lifecycle", "reader"))
        self.stack.enter_context(patch.object(p, "module", side_effect=lambda path, digest: self.modules[next(k for k, v in PATHS.items() if v == path)]))
        self.now = 10
        self.stack.enter_context(patch.object(p.time, "time_ns", side_effect=lambda: self.now))
        self.payload = b"synthetic-only-candidate-not-an-apk"
        self.apk = self.root / "synthetic.apk"; self.apk.write_bytes(self.payload)
        self.c = dict(apk_sha256=p.sha(self.payload), apk_bytes=len(self.payload), host_apk=str(self.apk))
        self.state = self.root / "attempt-01"
        self.device = dict(transport=dict(serial="MZONCYTO5DW8Y9S8", usb="3-2", transport_id=7),
                           serial="MZONCYTO5DW8Y9S8", boot_id="synthetic-boot", shell_uid="2000", user="0", sdk="36")
        self.focus = dict(component="synthetic.owner/Activity", task=41)
        self.ime = "synthetic.ime/Service"
        self.profile = dict(schema=p.SCHEMA, source_commit=p.SOURCE, library_commit=p.LIBRARY,
                            predecessor_sha256=p.OLD, observer_sha256=p.OBSERVER,
                            observer_source_commit=p.OBSERVER_SOURCE, observer_library_commit=p.OBSERVER_LIBRARY,
                            geometry=p.GEOMETRY, candidate=self.c,
                            modules={k:dict(path=str(v),sha256=p.MODULES[k]) for k,v in PATHS.items()}, receipts={})
        self.receipts = {
            "signing": dict(source_revision=p.SOURCE, library_revision=p.LIBRARY,
                            signed_sha256=self.c["apk_sha256"], signed_bytes=self.c["apk_bytes"],
                            certificate_sha256=p.CERT, unsigned_payload_entries_unchanged=True,
                            zipalign_16k_pass=True, unsigned_sha256="1" * 64),
            "app_audit": dict(result="pass", mode="preview", apks=[dict(package=p.QA,
                sha256=self.c["apk_sha256"], bytes=self.c["apk_bytes"], certificate_sha256=p.CERT,
                version_code=36, version_name="0.1.0-uiqa.cloud", debuggable=False, test_only=False,
                shell_profileable=True, bootstrap_credential_assets=[])]),
        }
        proof = dict(status="accepted_offline_artifact_identity", offline_artifact_identity_accepted=True,
                     source_commit=p.SOURCE, observer=dict(sha256=p.OBSERVER),
                     apps=dict(candidate=dict(sha256=self.c["apk_sha256"]), baseline=dict(sha256=p.BASELINE)))
        self.receipts["original_symbols"] = proof
        self.receipts["binder"] = dict(copy.deepcopy(proof), mapping_identity_and_original_member_signatures=True,
                                      test_sha256=p.OBSERVER, candidate_sha256=self.c["apk_sha256"], baseline_sha256=p.BASELINE)
        self.receipts["proof_result"] = dict(status="ACCEPTED_OFFLINE_TWO_APP_OBSERVER_IDENTITY",
            target_source_commit=p.SOURCE, library_commit=p.LIBRARY, observer_source_commit=p.OBSERVER_SOURCE,
            observer=dict(sha256=p.OBSERVER), apps=copy.deepcopy(proof["apps"]))
        self.bind()
        self.updated = False; self.samples = 0; self.expected_apps = []
        self.installs = []; self.mutations = []; self.services = []
        self.before_pm = lambda: None
        self.after_pm = lambda: None
        self.drift = lambda _n, _s: None
        self.unknown = False; self.pm_exit = 0; self.pm_stderr = b""
        outer = self

        class Adb:
            def __init__(self): self.selected = copy.deepcopy(outer.device["transport"])
            def shell(self, argv, *, script=False, sinks=None):
                if argv == outer.e.INSTALL: outer.before_pm()
                outer.e.request(None, "shell,v2,raw:" + outer.e.shlex.join(argv))
                if argv == ["/system/bin/stat", "-c", "%F:%u:%a", outer.e.REMOTE_DIR]:
                    return dict(exit_code=0, stdout=b"directory:2000:700\n", stderr=b"")
                outer.mutations.append(argv)
                if argv == outer.e.INSTALL:
                    outer.assertTrue((outer.state / "install-pm.unknown.json").is_file())
                    outer.installs.append(argv); outer.updated = outer.pm_exit == 0
                    sinks[0](b"partial\n" if outer.unknown else b"Success\n" if outer.pm_exit == 0 else b"Failure\n")
                    sinks[1](outer.pm_stderr)
                    outer.after_pm()
                    if outer.unknown: raise OSError("synthetic transport closed before terminal")
                    return dict(exit_code=outer.pm_exit, stdout=b"", stderr=b"")
                outer.assertIn(argv, [["/system/bin/mkdir", "-m", "700", outer.e.REMOTE_DIR],
                                      ["/system/bin/chmod", "600", outer.e.REMOTE_APK]])
                return dict(exit_code=0, stdout=b"", stderr=b"")
            def send(self, source):
                outer.e.request(None, "sync:")
                outer.assertTrue((outer.state / "stage-send.unknown.json").is_file())
                outer.assertEqual(source.read(), outer.payload)
        self.e.Adb = Adb
        self.fake_adb = Adb
        self.e.request = lambda _s, service: self.services.append(service)
        self.e.remote_artifact = lambda _adb: dict(path=self.e.REMOTE_APK,
            sha256=self.c["apk_sha256"], bytes=self.c["apk_bytes"])
        self.l.observe = self.observe
        self.args = argparse.Namespace(operation="check", profile=self.root / "profile.json",
                                       admission=self.root / "admission.json", state_dir=self.state)

    def write(self, name, value):
        path = self.root / name; path.write_text(json.dumps(value)); path.chmod(0o600)
        return dict(path=str(path), sha256=p.sha(path.read_bytes()))

    def bind(self):
        self.profile["receipts"] = {k:self.write(k + ".json", v) for k,v in self.receipts.items()}
        desc = self.write("profile.json", self.profile)
        if hasattr(self, "profile_patch"): self.profile_patch.stop()
        self.profile_patch = patch.object(p, "PROFILE_SHA256", desc["sha256"])
        self.profile_patch.start(); self.addCleanup(self.profile_patch.stop)

    def observe(self, _e, _m, transport):
        self.samples += 1; self.expected_apps.append(self.l.APP)
        actual_sha, actual_size = (self.c["apk_sha256"], self.c["apk_bytes"]) if self.updated else (p.OLD, p.OLD_BYTES)
        p.need(self.l.APP == actual_sha, "lifecycle_actual_app_mismatch")
        row = [dict(package=p.QA, uid=p.UID)]
        s = dict(public=dict(device=copy.deepcopy(self.device), production=dict(uid=11316, identity="stable"),
                  qa=dict(global_registry="present", **{"0_installed":row, "0_including_retained":row})),
                 target=dict(uid=p.UID, apk=dict(sha256=actual_sha, bytes=actual_size,
                             path="/data/app/new/base.apk" if self.updated else "/data/app/old/base.apk")),
                 observer=dict(uid=p.OBSERVER_UID, apk=dict(sha256=p.OBSERVER, bytes=p.OBSERVER_BYTES, path="/data/app/observer/base.apk")),
                 focus=copy.deepcopy(self.focus), ime=self.ime, external_activity_sha256="3" * 64)
        self.drift(self.samples, s)
        return s

    def run_phase(self, operation):
        self.args.operation = operation
        # Use freshly loaded private modules for every CLI-equivalent phase.
        self.modules = {k: REAL_MODULE(v, p.MODULES[k]) for k,v in PATHS.items()}
        self.e, self.u, self.l, self.reader = (self.modules[k] for k in ("engine", "updater", "lifecycle", "reader"))
        self.e.Adb = self.fake_adb
        self.e.request = lambda _s, service: self.services.append(service)
        self.e.remote_artifact = lambda _adb: dict(path=self.e.REMOTE_APK,
            sha256=self.c["apk_sha256"], bytes=self.c["apk_bytes"])
        self.l.observe = self.observe
        admission = dict(schema="control-usb-final-app-admission-v1", allowed=True, operation=operation,
            state_dir=str(self.state), profile_sha256=p.PROFILE_SHA256,
            wrapper_sha256=p.sha((HERE/"app_update.py").read_bytes()),
            checks=dict(exact_signed_audit_and_new_target_proof_reviewed=True, inactive_usb_app_and_observer=True,
                        no_conflicting_input_recording_or_instrumentation=True, production_and_external_state_reviewed=True),
            device=self.device, focus=self.focus, selected_ime=self.ime, external_activity_sha256="3"*64,
            issued_host_wall_ns=0, not_after_host_wall_ns=1000)
        self.write("admission.json", admission)
        return p.run(self.args)

    def seed_priors(self):
        self.state.mkdir(mode=0o700)
        profile = dict(self.profile, binding_sha256=p.PROFILE_SHA256,
                       wrapper_sha256=p.sha((HERE/"app_update.py").read_bytes()))
        art = dict(path="/data/local/tmp/control-usb-final-app-" + self.c["apk_sha256"][:16] + "/control-uiqa.apk",
                   sha256=self.c["apk_sha256"], bytes=self.c["apk_bytes"])
        for phase,status in [("check","readonly_compatible"),("stage","staged")]:
            REAL_MODULE(PATHS["engine"],p.MODULES["engine"]).save(self.state,phase+".final.json",
                dict(status=status,device=self.device,artifact=art,update_profile=profile))

    def test_pending_holds_before_module_state_or_device(self):
        with patch.object(p,"PROFILE_SHA256",None), patch.object(p,"module",side_effect=AssertionError("module forbidden")):
            with self.assertRaisesRegex(ValueError,"actual_signed_profile"):
                self.run_phase("check")
        self.assertFalse(self.state.exists());self.assertEqual(self.services,[])

    def test_bound_exact_signing_audit_and_proof_pass(self):
        self.assertEqual(p.prepare(self.args.profile)["candidate"],self.c)

    def test_stale_proof_source_or_certificate_rejected_before_io(self):
        for key,field,value in [("signing","source_revision","e4"),("signing","certificate_sha256","0"*64),
                                ("original_symbols","source_commit","e4"),("binder","candidate_sha256",p.OLD),
                                ("proof_result","library_commit",p.OBSERVER_LIBRARY)]:
            original=copy.deepcopy(self.receipts[key]);self.receipts[key][field]=value;self.bind()
            with self.subTest(key=key,field=field),self.assertRaises(ValueError):p.prepare(self.args.profile)
            self.receipts[key]=original
        self.assertFalse(self.state.exists());self.assertEqual(self.services,[])

    def test_source_hash_drift_rejected_before_import(self):
        bad=self.root/"changed.py";bad.write_bytes(PATHS["engine"].read_bytes()+b"\n# drift\n")
        self.profile["modules"]["engine"]["path"]=str(bad);self.bind()
        with self.assertRaisesRegex(ValueError,"input_hash_mismatch"):p.prepare(self.args.profile)
        self.assertFalse(self.state.exists())

    def test_normal_app_replacement_uses_r_and_preserves_observer(self):
        self.seed_priors(); result=self.run_phase("install")
        self.assertEqual(result["status"],"replacement_verified")
        self.assertTrue(all(result["checks"].values()))
        self.assertEqual(self.expected_apps,[p.OLD,p.OLD,self.c["apk_sha256"]])
        self.assertEqual(self.installs,[["/system/bin/pm","install","-r","--user","0",self.e.REMOTE_APK]])
        self.assertNotIn("observer",self.e.REMOTE_APK)
        final=json.loads((self.state/"install.final.json").read_text())
        self.assertEqual(final["root_admission"]["operation"],"install")
        self.assertEqual(self.u.OBSERVER,"app.smallthingz.control.uiqa.cloud.test") # old module constants unused
        with self.assertRaises(FileExistsError): self.run_phase("install")
        self.assertEqual(len(self.installs),1)

    def test_check_and_stage_do_not_replace_app(self):
        for operation in ("check","stage"):
            with self.subTest(operation=operation):
                self.state=self.root/operation;self.args.state_dir=self.state
                if operation=="stage":self.seed_priors();(self.state/"stage.final.json").unlink()
                result=self.run_phase(operation)
                self.assertEqual(result["status"],"readonly_compatible" if operation=="check" else "staged")
                self.assertEqual(self.installs,[])

    def test_active_lifecycle_at_admission_blocks_pm(self):
        self.seed_priors()
        def drift(n,s):
            if n==2:raise ValueError("unparsed_or_active_qa_reference")
        self.drift=drift
        result=self.run_phase("install");self.assertEqual(result["status"],"held")
        self.assertEqual(self.installs,[]);self.assertFalse((self.state/"install-pm.unknown.json").exists())

    def test_observer_or_app_uid_drift_blocks_pm(self):
        for field in ("observer","target"):
            with self.subTest(field=field):
                self.state=self.root/field;self.args.state_dir=self.state;self.samples=0;self.seed_priors()
                self.drift=lambda n,s:s[field].update(uid=999) if n==2 else None
                self.assertEqual(self.run_phase("install")["status"],"held");self.assertEqual(self.installs,[])

    def test_production_drift_before_pm_blocks(self):
        self.seed_priors();self.drift=lambda n,s:s["public"]["production"].update(identity="drift") if n==2 else None
        self.assertEqual(self.run_phase("install")["status"],"held");self.assertEqual(self.installs,[])

    def test_production_drift_after_pm_requires_reconciliation(self):
        self.seed_priors();self.drift=lambda n,s:s["public"]["production"].update(identity="drift") if n==3 else None
        result=self.run_phase("install");self.assertEqual(result["status"],"held")
        self.assertTrue(result["requires_root_reconciliation"]);self.assertEqual(len(self.installs),1)

    def test_post_install_observer_drift_is_not_success(self):
        self.seed_priors();self.drift=lambda n,s:s["observer"]["apk"].update(sha256="0"*64) if n==3 else None
        result=self.run_phase("install");self.assertEqual(result["status"],"held")
        self.assertTrue(result["requires_root_reconciliation"]);self.assertEqual(len(self.installs),1)

    def test_expiry_at_service_request_prevents_pm(self):
        self.seed_priors();self.before_pm=lambda:setattr(self,"now",1000)
        result=self.run_phase("install");self.assertEqual(result["status"],"held");self.assertEqual(self.installs,[])

    def test_receipt_drift_at_service_request_prevents_pm(self):
        self.seed_priors();self.before_pm=lambda:(self.root/"binder.json").write_text("{}")
        result=self.run_phase("install");self.assertEqual(result["status"],"held");self.assertEqual(self.installs,[])

    def test_expiry_after_dispatch_does_not_kill_or_relabel_completed_install(self):
        self.seed_priors();self.after_pm=lambda:setattr(self,"now",10000)
        self.assertEqual(self.run_phase("install")["status"],"replacement_verified")

    def test_unknown_keeps_raw_output_and_no_retry(self):
        self.seed_priors();self.unknown=True
        result=self.run_phase("install");self.assertEqual(result["status"],"held")
        self.assertTrue(result["requires_root_reconciliation"])
        self.assertEqual((self.state/"install-pm.stdout").read_bytes(),b"partial\n")
        self.assertFalse((self.state/"install-pm.result.json").exists())
        with self.assertRaises(FileExistsError):self.run_phase("install")
        self.assertEqual(len(self.installs),1)

    def test_pm_error_or_stderr_cannot_be_success(self):
        self.seed_priors();self.pm_stderr=b"synthetic warning\n"
        result=self.run_phase("install");self.assertEqual(result["status"],"held")
        self.assertEqual((self.state/"install-pm.stderr").read_bytes(),self.pm_stderr)

    def test_prior_profile_mismatch_holds_without_sampling(self):
        self.seed_priors();f=self.state/"stage.final.json";d=json.loads(f.read_text());d["update_profile"]["source_commit"]="wrong";f.write_text(json.dumps(d))
        # run_phase deliberately loads a fresh private engine, with its own Hold class.
        with self.assertRaisesRegex(Exception,"matching_successful_prior_phase"):self.run_phase("install")
        self.assertEqual(self.samples,0);self.assertEqual(self.installs,[])

    def test_old_f1_profile_schema_is_rejected(self):
        self.profile['schema']='control-usb-f1-app-replacement-v1';self.bind()
        with self.assertRaisesRegex(ValueError,'profile_identity'):p.prepare(self.args.profile)
        self.assertEqual(self.samples,0);self.assertEqual(self.services,[])

    def test_old_f1_admission_schema_is_rejected(self):
        original=self.write
        def write(name,value):
            if name=='admission.json':value=dict(value,schema='control-usb-f1-app-admission-v1')
            return original(name,value)
        with patch.object(self,'write',side_effect=write):
            with self.assertRaisesRegex(ValueError,'root_admission_required'):self.run_phase('check')
        self.assertFalse(self.state.exists());self.assertEqual(self.samples,0)

    def test_future_06_proof_cannot_authorize_preserved_9b(self):
        for key in ('original_symbols','binder','proof_result'):
            saved=copy.deepcopy(self.receipts[key])
            self.receipts[key]['observer']['sha256']='06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c';self.bind()
            with self.subTest(receipt=key),self.assertRaises(ValueError):p.prepare(self.args.profile)
            self.receipts[key]=saved;self.bind()
        self.assertEqual(self.samples,0);self.assertEqual(self.installs,[])


if __name__ == "__main__":
    unittest.main(verbosity=2)
