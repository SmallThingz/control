"""Exact lookup-observer controls over the retained offline transport fixture."""
import hashlib
import importlib.util
import json
from pathlib import Path
import unittest
from unittest.mock import patch

HERE=Path(__file__).resolve().parent
DRIVER=HERE/'run_active_lookup_diagnostic.py'
DRIVER_SHA=hashlib.sha256(DRIVER.read_bytes()).hexdigest()
HARNESS=HERE/'test_run_active_diagnostic.py'
assert hashlib.sha256(HARNESS.read_bytes()).hexdigest()=='1b34dc894dc22db153ab3ff255c7707be1b21643ef44baaca3f43031345d51b6'

def load(name,path):
    spec=importlib.util.spec_from_file_location(name,path)
    result=importlib.util.module_from_spec(spec);spec.loader.exec_module(result);return result

a=load('frozen_active_fixture',HARNESS)
d=load('lookup_under_test',DRIVER)

class LookupDiagnosticControls(a.ActiveDiagnosticControls):
    # Inherited controls exercise this new driver only; no old suite/device rerun.
    def setUp(self):
        for key,value in (('d',d),('DRIVER',DRIVER),('DRIVER_SHA',DRIVER_SHA)):
            p=patch.object(a,key,value);p.start();self.addCleanup(p.stop)
        super().setUp()
        self.profile=json.loads((HERE/'active-lookup-profile.json').read_text())
        self.bind_profile()

    def test_old_a78_profile_cannot_be_relabelled_into_new_diagnostic(self):
        original=dict(self.profile)
        for key,value in (('schema','control-usb-physical-active-diagnostic-profile-v1'),
                          ('purpose','candidate-usb-perf-active-diagnostic'),
                          ('observer_sha256','a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6')):
            with self.subTest(key=key):
                self.profile=dict(original,**{key:value});self.bind_profile()
                with self.assertRaises(ValueError):self.run_once()
                self.assertFalse(self.state.exists())
        self.assertFalse(self.observe.called);self.assertFalse(self.instances)

    def test_old_diagnostic_admission_cannot_authorize_lookup_run(self):
        ad=json.loads(self.args.admission.read_text());ad['schema']='control-usb-physical-active-diagnostic-admission-v1'
        self.write('admission.json',ad)
        with self.assertRaisesRegex(ValueError,'admission'):self.run_once()
        self.assertFalse(self.observe.called);self.assertFalse(self.state.exists())

    def test_old_armed_observer_identity_rejects_launch_and_drains(self):
        self.arm_changes['verified_test_sha256']='a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6'
        self.assertEqual(self.run_once(),1);self.assertFalse(self.launches);self.assert_drained()
        self.assertIn('verified_test_sha256',' '.join(self.terminal()['errors']))

    def test_new_observer_keeps_operator_target_source_e4(self):
        self.assertEqual(self.run_once(),0)
        inv=json.loads((self.state/'invocation.json').read_text())
        self.assertEqual(inv['parameters']['controlqa_test_sha256'],'9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f')
        self.assertEqual(inv['parameters']['controlqa_source_revision'],'e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9')
        self.assertEqual(inv['armed_status']['operator_source_revision'],'e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9')
        self.assertNotIn('adffb568dc02518e9e5538bf7fd04a9063756d4e',inv['instrumentation_argv'])

if __name__=='__main__':unittest.main(verbosity=2)
