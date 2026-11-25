"""Focused synthetic lifecycle target/profile controls; no retained capture replay."""
import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import analyze_recordings as ar
import floating_profiles as profiles
import test_usb_v4_profile as retained

HERE = Path(__file__).resolve().parent
SCRATCH = HERE
APP = '903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f'
SOURCE = 'bd555487b3c746c65006b606fe1dab2ac7197977'
LIBRARY = 'a0e6cc74e6a5b16e4a4717e614d08aadab02ba88'


class LifecycleProfileControls(unittest.TestCase):
    def setUp(self):
        with patch.object(tempfile, 'tempdir', str(SCRATCH)):
            self.f = retained.UsbProfileTest()
            self.f.setUp()
        self.addCleanup(self.f.doCleanups)
        self.profile = json.loads((HERE / 'analyzer/usb-v4-lifecycle-observer-profile.json').read_text())
        self.select(self.profile, APP, SOURCE, LIBRARY)
        self.f.fixture.data['attempts'][0] = dict(id='synthetic-lifecycle-diagnostic', mode='perf-active', failures=[])

    def select(self, profile, app, source, library):
        self.f.profile = copy.deepcopy(profile)
        self.f.bind_profile()
        capture = self.f.fixture.inputs[0]
        identity = dict(controlqa_app_sha256=app, controlqa_test_sha256=profile['observer_sha256'],
                        controlqa_source_revision=source, controlqa_library_revision=library)
        for build in self.f.fixture.data['builds'].values():
            build.update(identity)
        capture['proof'].update(identity)
        for row in (capture['terminal'], capture['runner_results']):
            row.update(verified_app_sha256=app, verified_test_sha256=profile['observer_sha256'],
                       operator_source_revision=source, operator_library_revision=library)

    def test_exact_lifecycle_target_is_distinct_from_observer_build_and_not_a_campaign_slot(self):
        self.assertEqual(self.profile, profiles.USB_LIFECYCLE_OBSERVER_PROFILE)
        result, blocks = self.f.inspect()
        self.assertEqual(result['issues'], [])
        self.assertEqual(result['qualification'], 'insufficient')
        self.assertEqual(len(blocks), 8)
        self.assertEqual(result['terminal_receipt']['operator_source_revision'], SOURCE)
        self.assertEqual(result['observer_profile']['observer_source_commit'], self.profile['observer_source_commit'])
        self.assertNotEqual(self.profile['observer_build_target_source_commit'], SOURCE)
        self.assertNotEqual(self.profile['observer_library_commit'], LIBRARY)
        self.assertNotEqual(self.profile['observer_build_target_sha256'], APP)
        self.assertFalse({'sequence', 'pair_index', 'role'} & self.f.fixture.data['attempts'][0].keys())

    def test_mixed_target_workload_and_terminal_identities_reject(self):
        original = copy.deepcopy(self.f.fixture.inputs[0])
        for kind, keys in (('proof', ('controlqa_app_sha256', 'controlqa_source_revision', 'controlqa_library_revision')),
                           ('terminal', ('verified_app_sha256', 'operator_source_revision', 'operator_library_revision')),
                           ('runner_results', ('verified_app_sha256', 'operator_source_revision', 'operator_library_revision'))):
            for key in keys:
                with self.subTest(kind=kind, key=key):
                    capture = self.f.fixture.inputs[0] = copy.deepcopy(original)
                    capture[kind][key] = '0' * len(capture[kind][key])
                    self.assertTrue(self.f.inspect()[0]['issues'])

    def test_retargeted_observer_provenance_or_unknown_proof_is_not_approved(self):
        replacements = dict(observer_source_commit=SOURCE, observer_library_commit=LIBRARY,
                            observer_build_target_source_commit=SOURCE, observer_build_target_sha256=APP,
                            two_app_identity_proof_sha256='0' * 64)
        for key, value in replacements.items():
            with self.subTest(key=key):
                self.f.profile = dict(self.profile, **{key: value})
                self.f.bind_profile()
                self.assertIn('missing/unsupported exact USB observer profile', self.f.inspect()[0]['issues'])

    def test_four_historical_profiles_remain_byte_exact_and_supported(self):
        for name, expected in (
                ('usb-v4-observer-profile.json', '20da871436c9941e5e9d7678c68aa65d065b48481b13908dd6f1e729d9f32f61'),
                ('usb-v4-lookup-observer-profile.json', '9777227e47da035701cab6d056b33a9cf9e2400aa5358f16f98c1b10d8ec5a9d'),
                ('usb-v4-f1-observer-profile.json', '308e4dee297d50ecf97226dd3fc43fb08bafc9f1140385a3fdeb31ac4a792d06')):
            raw = (retained.HERE / name).read_bytes()
            self.assertEqual(hashlib.sha256(raw).hexdigest(), expected)
            profile = json.loads(raw)
            if name == 'usb-v4-f1-observer-profile.json':
                self.select(profile, 'e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53',
                            'fa370c215c4c441ea05ada59a601b2ed08c8e484', LIBRARY)
            else:
                self.select(profile, profile['observer_build_target_sha256'],
                            profile['observer_build_target_source_commit'], profile['observer_library_commit'])
            self.assertEqual(self.f.inspect()[0]['issues'], [])
        raw = (HERE.parent / 'control-usb-composite-diagnostic/analyzer/usb-v4-composite-f1-observer-profile.json').read_bytes()
        self.assertEqual(hashlib.sha256(raw).hexdigest(), '82ab41f2d8545acfc651d9b9a4022dfe6f7f0ca14301bad4145fa01647fbe273')
        old = json.loads(raw)
        self.assertEqual(old, profiles.USB_COMPOSITE_F1_OBSERVER_PROFILE)
        self.select(old, 'e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53',
                    'fa370c215c4c441ea05ada59a601b2ed08c8e484', LIBRARY)
        self.assertEqual(self.f.inspect()[0]['issues'], [])
        self.assertEqual(ar.planned_slots()[0], ('perf-active', 0, 'baseline'))

    def test_wrong_observer_rejects_even_with_consistent_target_receipts(self):
        for wrong in (profiles.USB_OBSERVER_PROFILE['observer_sha256'], profiles.USB_F1_OBSERVER_PROFILE['observer_sha256'], 'c' * 64):
            self.select(dict(self.profile, observer_sha256=wrong), APP, SOURCE, LIBRARY)
            self.f.profile = copy.deepcopy(self.profile)
            self.f.bind_profile()
            self.assertIn('USB observer artifact/profile mismatch', self.f.inspect()[0]['issues'])

    def test_missing_hash_mismatch_and_unapproved_profile_shapes_reject(self):
        self.f.fixture.data.pop('observer_profile')
        self.assertTrue(self.f.inspect()[0]['issues'])
        self.f.bind_profile()
        self.f.fixture.data['observer_profile']['sha256'] = '0' * 64
        self.assertTrue(self.f.inspect()[0]['issues'])
        for profile in (dict(self.profile, extra='unapproved'),
                        dict(self.profile, geometry=[1000, 1600, 421, False, 0]),
                        dict(self.profile, geometry=[1000, 1600, 421, 0.0, 0])):
            with self.assertRaises(ar.Invalid):
                profiles.require_usb_observer(profile)

    def test_losses_duplicate_deadline_workload_and_snapshot_gates_remain_strict(self):
        original = copy.deepcopy(self.f.fixture.inputs[0])
        for fault in (*ar.LOSSES, 'duplicate', 'deadline', 'cycle', 'snapshot'):
            with self.subTest(fault=fault):
                capture = self.f.fixture.inputs[0] = copy.deepcopy(original)
                if fault in ar.LOSSES:
                    capture['summary']['counts'][fault] = 1
                elif fault == 'duplicate':
                    frames = [r for r in capture['rows'] if r['type'] == 'frame']
                    frames[1]['metrics']['vsync_id'] = frames[0]['metrics']['vsync_id']
                elif fault == 'deadline':
                    next(r for r in capture['rows'] if r['type'] == 'frame')['metrics']['deadline_ns'] = -1
                elif fault == 'cycle':
                    capture['proof']['navigation_cycles'] = 99
                else:
                    capture['summary']['counts']['snapshots_completed'] -= 1
                result, _ = self.f.inspect()
                self.assertTrue(result['issues'])
                self.assertEqual(result['qualification'], 'insufficient')

    def test_each_phase_final_identity_and_cleanup_still_guard_floating_review(self):
        f = self.f.floating_receipts()
        review = lambda: retained.floating.check(f.ref, f.phases, f.final, f.external, self.profile)
        self.assertEqual(review()['issues'], [])
        for row in (*f.phases, f.final):
            previous = row['verified_test_sha256']
            row['verified_test_sha256'] = 'c' * 64
            self.assertTrue(review()['issues'])
            row['verified_test_sha256'] = previous
        f.final['physical_cleanup_complete'] = 'false'
        self.assertTrue(review()['issues'])


    def test_wrong_observer_proofs_cannot_be_spliced_into_lifecycle_profile(self):
        for old in (profiles.USB_OBSERVER_PROFILE, profiles.USB_LOOKUP_OBSERVER_PROFILE,
                    profiles.USB_F1_OBSERVER_PROFILE):
            with self.subTest(proof=old['two_app_identity_proof_sha256']):
                self.f.profile = dict(self.profile, two_app_identity_proof_sha256=old['two_app_identity_proof_sha256'])
                self.f.bind_profile()
                self.assertIn('missing/unsupported exact USB observer profile', self.f.inspect()[0]['issues'])

    def test_current_target_proof_bound_and_other_observer_target_proof_rejected(self):
        binding = json.loads((HERE / 'proof-input-binding.json').read_text())
        self.assertEqual(binding['candidate_sha256'], APP)
        self.assertEqual(binding['target_source_commit'], SOURCE)
        self.assertEqual(binding['target_library_commit'], LIBRARY)
        self.assertEqual(binding['observer_sha256'], self.profile['observer_sha256'])
        self.assertEqual(binding['accepted']['sha256'], self.profile['two_app_identity_proof_sha256'])
        self.assertEqual(binding['accepted']['sha256'], '4972d15b8e03e04debdd672ac0ffe633dc89d893699ac9666c211925aaacd41f')
        self.f.profile = dict(self.profile, two_app_identity_proof_sha256='6cb6a1c5a1a2de40e1f2d29f01379f849dbf0066d1fe449bfbbdd5efe2af4e2c')
        self.f.bind_profile()
        self.assertIn('missing/unsupported exact USB observer profile', self.f.inspect()[0]['issues'])

if __name__ == '__main__':
    unittest.main(verbosity=2)
