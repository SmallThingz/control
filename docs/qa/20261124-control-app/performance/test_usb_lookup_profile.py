"""Focused new-observer identity controls; synthetic inputs, no capture replay."""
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

HERE=Path(__file__).resolve().parent
SCRATCH=HERE.parents[3]/'.tmp/control-usb-physical'

class LookupProfileControls(unittest.TestCase):
    def setUp(self):
        # The retained fixture defaults to tempfile; constrain it to owned .tmp.
        with patch.object(tempfile,'tempdir',str(SCRATCH)):
            self.f=retained.UsbProfileTest();self.f.setUp()
        self.addCleanup(self.f.doCleanups)
        self.old=json.loads((HERE/'usb-v4-observer-profile.json').read_text())
        self.new=json.loads((HERE/'usb-v4-lookup-observer-profile.json').read_text())
        self.select(self.new)

    def select(self,profile):
        self.f.profile=copy.deepcopy(profile);self.f.bind_profile()
        source=self.f.fixture.inputs[0]
        for build in self.f.fixture.data['builds'].values():
            build.update(controlqa_test_sha256=profile['observer_sha256'],controlqa_source_revision='e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9',controlqa_library_revision='e17bec64e38a2d4f1758f993dc1199a57b321a1a')
        source['proof'].update(controlqa_test_sha256=profile['observer_sha256'],controlqa_source_revision='e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9',controlqa_library_revision='e17bec64e38a2d4f1758f993dc1199a57b321a1a')
        for row in (source['terminal'],source['runner_results']):
            row.update(verified_test_sha256=profile['observer_sha256'],operator_source_revision='e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9',operator_library_revision='e17bec64e38a2d4f1758f993dc1199a57b321a1a')

    def test_exact_lookup_single_attempt_preserves_target_and_insufficient_verdict(self):
        self.assertEqual(self.new,profiles.USB_LOOKUP_OBSERVER_PROFILE)
        result,blocks=self.f.inspect()
        self.assertEqual(result['issues'],[])
        self.assertEqual(result['qualification'],'insufficient')
        self.assertEqual(result['observer_profile']['observer_source_commit'],'adffb568dc02518e9e5538bf7fd04a9063756d4e')
        self.assertEqual(result['terminal_receipt']['operator_source_revision'],'e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9')
        self.assertEqual(set(ar.ACTIVE),set(blocks)&set(ar.ACTIVE))

    def test_original_a78_profile_bytes_and_acceptance_remain_unchanged(self):
        self.assertEqual(hashlib.sha256((HERE/'usb-v4-observer-profile.json').read_bytes()).hexdigest(),'20da871436c9941e5e9d7678c68aa65d065b48481b13908dd6f1e729d9f32f61')
        self.assertEqual(self.old,profiles.USB_OBSERVER_PROFILE)
        self.select(self.old);self.assertEqual(self.f.inspect()[0]['issues'],[])

    def test_new_profile_with_old_receipt_and_inverse_both_reject(self):
        for identity,wrong_profile in ((self.new,self.old),(self.old,self.new)):
            self.select(identity);self.f.profile=copy.deepcopy(wrong_profile);self.f.bind_profile()
            self.assertIn('USB observer artifact/profile mismatch',self.f.inspect()[0]['issues'])

    def test_hash_bound_mixed_or_missing_proof_source_audit_is_not_admitted(self):
        for key in ('observer_source_commit','observer_sha256','signed_audit_sha256','two_app_identity_proof_sha256'):
            self.select(self.new);self.f.profile[key]=self.old[key];self.f.bind_profile()
            self.assertIn('missing/unsupported exact USB observer profile',self.f.inspect()[0]['issues'])
        self.select(self.new);self.f.fixture.data.pop('observer_profile')
        self.assertTrue(self.f.inspect()[0]['issues'])
        self.select(self.new);self.f.fixture.data['observer_profile']['sha256']='0'*64
        self.assertTrue(self.f.inspect()[0]['issues'])

    def test_tuple_boolean_float_extra_fields_and_unknown_observer_reject(self):
        for profile in (dict(self.new,geometry=[1000,1600,421,False,0]),
                        dict(self.new,geometry=[1000,1600,421,0.0,0]),
                        dict(self.new,extra='unapproved'),dict(self.new,observer_sha256='c'*64)):
            with self.assertRaises(ar.Invalid):profiles.require_usb_observer(profile)

    def test_metric_loss_duplicate_deadline_and_workload_gates_still_apply(self):
        original=copy.deepcopy(self.f.fixture.inputs[0])
        for fault in ('platform_reports_dropped','queue_lost_records','duplicate','deadline','cycle','snapshot'):
            source=self.f.fixture.inputs[0]=copy.deepcopy(original)
            if fault in ar.LOSSES:source['summary']['counts'][fault]=1
            elif fault=='duplicate':
                frames=[r for r in source['rows'] if r['type']=='frame'];frames[1]['metrics']['vsync_id']=frames[0]['metrics']['vsync_id']
            elif fault=='deadline':next(r for r in source['rows'] if r['type']=='frame')['metrics']['deadline_ns']=-1
            elif fault=='cycle':source['proof']['navigation_cycles']=99
            else:source['summary']['counts']['snapshots_completed']-=1
            result,_=self.f.inspect()
            self.assertTrue(result['issues'],fault)
            self.assertEqual(result['qualification'],'insufficient')

    def test_each_final_and_phase_receipt_must_match_selected_lookup_observer(self):
        f=self.f.floating_receipts()
        self.assertEqual(retained.floating.check(f.ref,f.phases,f.final,f.external,self.new)['issues'],[])
        for row in (*f.phases,f.final):
            previous=row['verified_test_sha256'];row['verified_test_sha256']=self.old['observer_sha256']
            self.assertTrue(retained.floating.check(f.ref,f.phases,f.final,f.external,self.new)['issues'])
            row['verified_test_sha256']=previous

    def test_mixed_observers_cannot_share_campaign_and_schedule_stays_explicit(self):
        self.f.fixture.persist(0)
        data=self.f.fixture.data
        data['builds']['candidate']['controlqa_test_sha256']=self.old['observer_sha256']
        report=ar.analyze_campaign(data,self.f.root)
        self.assertTrue(report['campaign_issues'])
        self.assertTrue(any('same observer' in issue for comparison in report['comparisons'].values() for issue in comparison.get('issues',[])),report['comparisons'])
        self.assertFalse(report['physical_performance_acceptance'])
        self.assertEqual(ar.planned_slots()[0],('perf-active',0,'baseline'))

if __name__=='__main__':unittest.main(verbosity=2)
