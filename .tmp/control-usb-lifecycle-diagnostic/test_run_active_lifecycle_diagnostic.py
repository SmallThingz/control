"""Combined bd555487-only offline controls over the pinned real transport/arming fixture."""
import hashlib
import importlib.util
import json
from pathlib import Path
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
RETAINED = HERE.parent / 'control-usb-physical'
DRIVER = HERE / 'run_active_lifecycle_diagnostic.py'
DRIVER_SHA = '86fb2372d9fe9793280997296ecf1ceaf115c56ac8e6b1ab09a8c02b7c6df786'
HARNESS = RETAINED / 'test_run_active_diagnostic.py'
assert hashlib.sha256(DRIVER.read_bytes()).hexdigest() == DRIVER_SHA
assert hashlib.sha256(HARNESS.read_bytes()).hexdigest() == '1b34dc894dc22db153ab3ff255c7707be1b21643ef44baaca3f43031345d51b6'


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    result = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(result)
    return result


a = load('retained_active_fixture_for_f1', HARNESS)
d = load('f1_driver_under_test', DRIVER)


class LifecycleDiagnosticControls(a.ActiveDiagnosticControls):
    # Inherited integration controls exercise only this new driver. The fixture
    # uses real f6 shell parsing/f07 ArmedLaunch and forbids socket creation.
    def setUp(self):
        for key, value in (('d', d), ('DRIVER', DRIVER), ('DRIVER_SHA', DRIVER_SHA)):
            replacement = patch.object(a, key, value)
            replacement.start()
            self.addCleanup(replacement.stop)
        super().setUp()
        self.profile = json.loads((HERE / 'active-lifecycle-profile.json').read_text())
        self.bind_profile()

    def test_actual_bd555487_target_uses_exact_composite_observer(self):
        self.assertEqual(self.run_once(), 0)
        invocation = json.loads((self.state / 'invocation.json').read_text())
        pairs = invocation['parameters']
        self.assertEqual(pairs['controlqa_app_sha256'], '903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f')
        self.assertEqual(pairs['controlqa_source_revision'], 'bd555487b3c746c65006b606fe1dab2ac7197977')
        self.assertEqual(pairs['controlqa_library_revision'], 'a0e6cc74e6a5b16e4a4717e614d08aadab02ba88')
        self.assertEqual(pairs['controlqa_test_sha256'], '06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c')
        self.assertEqual(invocation['armed_status']['operator_source_revision'], pairs['controlqa_source_revision'])
        self.assertEqual(invocation['armed_status']['operator_library_revision'], pairs['controlqa_library_revision'])
        self.assertNotIn('3d8c0c57e83ab33636f6cac4164e55d814f6aa90', invocation['instrumentation_argv'])
        self.assert_drained()

    def test_old_target_or_mixed_target_source_library_profile_holds_before_observe(self):
        original = dict(self.profile)
        for key, value in (
            ('app_sha256', 'e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53'),
            ('source_revision', 'fa370c215c4c441ea05ada59a601b2ed08c8e484'),
            ('library_revision', 'e17bec64e38a2d4f1758f993dc1199a57b321a1a'),
        ):
            with self.subTest(key=key):
                self.profile = dict(original, **{key: value})
                self.bind_profile()
                with self.assertRaisesRegex(ValueError, 'profile_app'):
                    self.run_once()
                self.assertFalse(self.state.exists())
        self.assertFalse(self.observe.called)
        self.assertFalse(self.instances)

    def test_old_composite_f1_profile_schema_or_purpose_cannot_authorize_f1(self):
        original = dict(self.profile)
        for key, value in (
            ('schema', 'control-usb-physical-active-composite-f1-diagnostic-profile-v1'),
            ('purpose', 'candidate-usb-composite-f1-perf-active-diagnostic'),
        ):
            self.profile = dict(original, **{key: value})
            self.bind_profile()
            with self.assertRaises(ValueError):
                self.run_once()
            self.assertFalse(self.state.exists())
        self.assertFalse(self.observe.called)

    def test_pending_or_old_composite_f1_admission_never_dispatches(self):
        original = json.loads(self.args.admission.read_text())
        for changes in ({'allowed': False},
                        {'schema': 'control-usb-physical-active-composite-f1-diagnostic-admission-v1'}):
            self.write('admission.json', dict(original, **changes))
            with self.assertRaisesRegex(ValueError, 'admission'):
                self.run_once()
            self.assertFalse(self.state.exists())
        self.assertFalse(self.observe.called)
        self.assertFalse(self.instances)

    def reject_armed(self, key, value):
        self.arm_changes[key] = value
        self.assertEqual(self.run_once(), 1)
        self.assertFalse(self.launches)
        self.assertIn(key, ' '.join(self.terminal()['errors']))
        self.assert_drained()

    def test_old_app_armed_identity_rejects_without_launch_and_drains(self):
        self.reject_armed('verified_app_sha256', 'e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53')

    def test_old_target_source_armed_identity_rejects_without_launch_and_drains(self):
        self.reject_armed('operator_source_revision', 'fa370c215c4c441ea05ada59a601b2ed08c8e484')

    def test_old_library_armed_identity_rejects_without_launch_and_drains(self):
        self.reject_armed('operator_library_revision', 'e17bec64e38a2d4f1758f993dc1199a57b321a1a')


    def test_9b_f1_profile_or_admission_cannot_authorize_composite(self):
        original = dict(self.profile)
        for key, value in (
            ('schema', 'control-usb-physical-active-f1-diagnostic-profile-v1'),
            ('purpose', 'candidate-usb-f1-perf-active-diagnostic'),
            ('observer_sha256', '9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f'),
        ):
            with self.subTest(key=key):
                self.profile = dict(original, **{key: value})
                self.bind_profile()
                with self.assertRaises(ValueError):
                    self.run_once()
                self.assertFalse(self.state.exists())
        self.profile = original
        self.bind_profile()
        ad = json.loads(self.args.admission.read_text())
        ad['schema'] = 'control-usb-physical-active-f1-diagnostic-admission-v1'
        self.write('admission.json', ad)
        with self.assertRaisesRegex(ValueError, 'admission'):
            self.run_once()
        self.assertFalse(self.observe.called)
        self.assertFalse(self.instances)

    def test_9b_armed_observer_rejects_launch_and_drains(self):
        self.reject_armed('verified_test_sha256', '9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f')

    def test_9b_still_installed_rejects_before_helper_or_instrumentation(self):
        self.observation['observer']['apk']['sha256'] = '9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f'
        with self.assertRaisesRegex(ValueError, 'observer_identity'):
            self.run_once()
        self.assertFalse(self.launches)
        self.assertFalse(self.instances)
        self.assertFalse((self.state / 'instrument.unknown.json').exists())

if __name__ == '__main__':
    unittest.main(verbosity=2)
