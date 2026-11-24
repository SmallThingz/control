"""Offline campaign controls using real f6/f07 transport machinery; network forbidden."""
import copy
import hashlib
import importlib.util
import json
from pathlib import Path
import unittest
from unittest.mock import patch

HERE=Path(__file__).resolve().parent
ROOT=HERE.parent.parent
DRIVER=HERE/'run_paired_campaign.py'
DRIVER_SHA=hashlib.sha256(DRIVER.read_bytes()).hexdigest()
HARNESS=HERE/'test_run_ime.py'
assert hashlib.sha256(HARNESS.read_bytes()).hexdigest()=='065e989a25f13cf6e67c83310aea0df08e367af7a420b208929270a7cc2bb666'

def load(name,path):
    spec=importlib.util.spec_from_file_location(name,path)
    result=importlib.util.module_from_spec(spec);spec.loader.exec_module(result);return result

h=load('paired_transport_fixture',HARNESS)
d=load('paired_under_test',DRIVER)

class CampaignControls(h.RunControls):
    def setUp(self):
        for key,value in (('d',d),('DRIVER',DRIVER),('DRIVER_SHA',DRIVER_SHA)):
            p=patch.object(h,key,value);p.start();self.addCleanup(p.stop)
        super().setUp()
        self.args.campaign_dir=self.base/'slots';self.args.campaign_dir.mkdir(mode=0o700)
        self.args.slot=0
        self.observe.side_effect=lambda *args:copy.deepcopy(self.observation)
        self.registration=dict(schema='control-usb-campaign-order-registration-v1',campaign_order=d.ORDER,slots=d.schedule())
        registration=self.write('registration.json',self.registration)
        proofdir=ROOT/'.tmp/control-usb-observer-e4-20261124'
        builds={}
        for role,identity in (('baseline',d.BASELINE),('candidate',dict(app_sha256=d.APP,source_revision=d.SOURCE,library_revision=d.LIBRARY))):
            link=self.write(role+'-link.json',json.loads((proofdir/(role+'-usb-link.json')).read_text()))
            builds[role]=dict(identity,approved=True,provenance=self.ref(self.write(role+'-provenance.json',dict(synthetic_fixture_only=True,**identity))),link_proof=self.ref(link))
        self.manifest=dict(schema=d.MANIFEST_SCHEMA,campaign_id='synthetic-campaign-only',campaign_order=d.ORDER,
            campaign_order_registration=self.ref(registration),evidence_root=str(ROOT),campaign_dir=str(self.args.campaign_dir),
            purpose=d.PURPOSE,floating_window_contract=d.WINDOW,intended_geometry=d.GEOMETRY,
            observer_profile=self.ref(HERE/'paired-campaign-preparation-01/usb-v4-observer-profile.json'),
            observer_sha256=d.OBSERVER,helper_sha256=d.HELPER,builds=builds,
            proofs={key:self.ref(self.write(key+'.json',json.loads((proofdir/name).read_text()))) for key,name in
                    (('original_symbols','original-symbol-review-usb.json'),('binder','original-symbol-review-usb-binder.json'))},
            protocol={key:self.ref(ROOT/path) for key,path in {
                'workload_document':'docs/qa/20261124-control-app/performance/PHYSICAL_WORKLOAD.md',
                'collector_source':'app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPerfMetrics.java',
                'active_cpu_interpretation':'docs/qa/20261124-control-app/performance/ACTIVE_CPU_INTERPRETATION.md'}.items()},
            fit=self.ref(self.args.fit),slots=[dict(slot,attempt_id='slot-%02d-%s'%(slot['sequence'],'A' if slot['role']=='baseline' else 'B'),nonce='%032x'%(slot['sequence']+1)) for slot in d.schedule()])
        self.args.manifest=self.base/'manifest.json'
        self.args.start_authorization=self.base/'start.json'
        self.readiness=self.ref(self.write('readiness.json',dict(synthetic_fixture_only=True)))
        self.bind()

    def ref(self,path):return dict(path=str(path.relative_to(ROOT)),sha256=hashlib.sha256(path.read_bytes()).hexdigest())

    def bind(self):
        self.write('manifest.json',self.manifest);self.args.manifest_sha256=self.ref(self.args.manifest)['sha256']
        start=dict(schema='control-usb-paired-start-v1',allowed=True,manifest_sha256=self.args.manifest_sha256,
                   driver_sha256=DRIVER_SHA,campaign_order=d.ORDER,campaign_dir=str(self.args.campaign_dir),
                   strict_gates_unchanged=True,candidate_absolute_gates_reviewed_pass=True,candidate_readiness_review=self.readiness)
        self.write('start.json',start)
        slot=self.manifest['slots'][self.args.slot];self.state=self.args.campaign_dir/slot['attempt_id']
        self.profile=d.slot_profile(self.manifest,slot)
        self.observation['target']['apk']['sha256']=self.profile['app_sha256']
        self.observation['observer']['apk']['sha256']=d.OBSERVER
        ad=json.loads(self.args.admission.read_text())
        ad.update(schema=d.ADMISSION_SCHEMA,allowed=True,purpose=d.PURPOSE,mode=slot['mode'],manifest_sha256=self.args.manifest_sha256,
                  start_authorization_sha256=self.ref(self.args.start_authorization)['sha256'],slot=slot,nonce=slot['nonce'],
                  profile_sha256=d.digest(json.dumps(self.profile,sort_keys=True).encode()),fit_sha256=self.ref(self.args.fit)['sha256'],
                  target_uid=self.observation['target']['uid'],observer_uid=self.observation['observer']['uid'],attempt_id=slot['attempt_id'],prior_reviews=[])
        self.write('admission.json',ad)

    def prep(self):return d.prepare(self.args,self.e,self.adapter)

    def test_fixed_global_schedule_and_full_then_active_selection(self):
        self.assertEqual(''.join('A' if x['role']=='baseline' else 'B' for x in d.schedule()),'ABBAABBAABBA')
        self.assertEqual([x['pair_index'] for x in d.schedule()],[0,0,0,0,1,1,2,2,3,3,4,4])
        for slot in self.manifest['slots']:
            profile=d.slot_profile(self.manifest,slot)
            inv=d.interface(profile,self.ref(self.args.fit)['sha256'],h.IME,slot['nonce'])
            self.assertEqual(inv['parameters']['controlqa_mode'],'perf-record' if slot['sequence']<2 else 'perf-active')
            self.assertEqual(inv['parameters']['class'],d.CLASS)
            self.assertEqual(len(inv['parameters']),10)
            self.assertEqual(inv['armed_status']['qa_mode'],slot['mode'])
            self.assertEqual(inv['armed_status']['controlqa_geometry'],'1000x1600@0')
            self.assertEqual(inv['parameters']['controlqa_app_sha256'],self.manifest['builds'][slot['role']]['app_sha256'])
            self.assertFalse(any('timeout' in k or 'cycle' in k or 'duration' in k for k in inv['parameters']))

    def test_wrong_profile_dimensions_hold_before_observation_or_helper(self):
        self.manifest['intended_geometry']='1000x1500@0';self.bind()
        with self.assertRaisesRegex(ValueError,'campaign_artifacts_or_geometry'):self.run_once()
        self.assertFalse(self.observe.called);self.assertFalse(self.state.exists())

    def test_helper_exception_keeps_unknown_consumes_once_and_drains_duplicate_arm(self):
        self.launch_exception=OSError('synthetic uncertain helper');self.duplicate_arm=True
        self.assertEqual(self.run_once(),1);self.assertEqual(len(self.launches),1);self.assert_drained()
        self.assertTrue((self.state/'launch.unknown.json').is_file())
        self.assertFalse((self.state/'launch.terminal.json').exists())
        with self.assertRaisesRegex(ValueError,'campaign_prefix_or_replay'):self.run_once()
        self.assertEqual(len(self.launches),1)

    def test_start_false_and_unreviewed_current_candidate_do_not_observe(self):
        for field in ('allowed','candidate_absolute_gates_reviewed_pass','strict_gates_unchanged'):
            self.bind();start=json.loads(self.args.start_authorization.read_text());start[field]=False;self.write('start.json',start)
            with self.assertRaises(ValueError):self.run_once()
        self.bind();self.manifest['builds']['candidate']['approved']=False;self.bind()
        with self.assertRaisesRegex(ValueError,'build_not_approved'):self.run_once()
        self.assertFalse(self.observe.called);self.assertFalse(self.state.exists())

    def test_no_truthy_false_admission_and_diagnostic_cannot_be_slot(self):
        for change in ({'allowed':False},{'schema':'control-usb-physical-active-diagnostic-admission-v1'},{'nonce':'f'*32},{'slot':dict(self.manifest['slots'][0],mode='perf-active')}):
            self.bind();ad=json.loads(self.args.admission.read_text());ad.update(change);self.write('admission.json',ad)
            with self.assertRaises(ValueError):self.run_once()
        self.assertFalse(self.observe.called);self.assertFalse(self.state.exists())

    def test_duplicate_nonce_reordered_or_mode_override_slots_hold(self):
        original=copy.deepcopy(self.manifest)
        for change in ('nonce','order','mode','extra'):
            self.manifest=copy.deepcopy(original)
            if change=='nonce':self.manifest['slots'][1]['nonce']=self.manifest['slots'][0]['nonce']
            elif change=='order':self.manifest['slots'][2],self.manifest['slots'][3]=self.manifest['slots'][3],self.manifest['slots'][2]
            elif change=='mode':self.manifest['slots'][0]['mode']='perf-active'
            else:self.manifest['slots'][0]['timeout']=1
            self.bind()
            with self.assertRaises(ValueError):self.run_once()
        self.assertFalse(self.observe.called)

    def test_missing_global_predecessor_and_relabelled_diagnostic_hold(self):
        self.args.slot=1;self.bind()
        with self.assertRaisesRegex(ValueError,'campaign_prefix_or_replay'):self.run_once()
        (self.args.campaign_dir/'active-diagnostic-01').mkdir(mode=0o700)
        with self.assertRaisesRegex(ValueError,'campaign_prefix_or_replay'):self.run_once()
        self.assertFalse(self.observe.called)

    def test_proof_bound_candidate_change_needs_all_new_proofs(self):
        candidate=self.manifest['builds']['candidate'];candidate.update(app_sha256='c'*64,source_revision='d'*40,library_revision='e'*40)
        self.bind()
        with self.assertRaisesRegex(ValueError,'exact_link_proof'):self.prep()
        link_path=ROOT/candidate['link_proof']['path'];link=json.loads(link_path.read_text());link['app_sha256']=candidate['app_sha256'];self.write(link_path.name,link);candidate['link_proof']=self.ref(link_path);self.bind()
        with self.assertRaisesRegex(ValueError,'symbol_proof_status_or_source'):self.prep()
        for key,spec in self.manifest['proofs'].items():
            path=ROOT/spec['path'];proof=json.loads(path.read_text());proof['source_commit']=candidate['source_revision'];proof['apps']['candidate']['sha256']=candidate['app_sha256']
            if key=='binder':proof['candidate_sha256']=candidate['app_sha256']
            self.write(path.name,proof);self.manifest['proofs'][key]=self.ref(path)
        # Synthetic newly reviewed bytes; no actual candidate/proof is relabelled.
        prov=ROOT/candidate['provenance']['path'];self.write(prov.name,dict(synthetic_fixture_only=True,**{k:candidate[k] for k in d.BASELINE}));candidate['provenance']=self.ref(prov)
        self.args.slot=1;self.bind();self.add_previous_success()
        self.assertEqual(self.run_once(),0)
        inv=json.loads((self.state/'invocation.json').read_text())
        self.assertEqual(inv['parameters']['controlqa_app_sha256'],'c'*64)
        self.assertEqual(inv['armed_status']['operator_source_revision'],'d'*40)

    def add_previous_success(self):
        slot=self.manifest['slots'][0];prior=self.args.campaign_dir/slot['attempt_id'];prior.mkdir(mode=0o700)
        binding=d.slot_binding(self.args.manifest_sha256,slot)
        for name in ('stdout','stderr'):(prior/('instrument.'+name)).write_bytes(b'synthetic prior '+name.encode())
        terminal=dict(campaign_slot=binding,exit_code=0,outcome='known_shell_exit',launch_consumed=True,errors=[],stdout_sha256=self.ref(prior/'instrument.stdout')['sha256'],stderr_sha256=self.ref(prior/'instrument.stderr')['sha256'])
        self.e.save(prior,'terminal.json',terminal)
        review=dict(schema='control-usb-paired-slot-review-v1',allowed=True,binding=binding,strict_slot_checks_passed=True,terminal_sha256=self.ref(prior/'terminal.json')['sha256'],stdout_sha256=terminal['stdout_sha256'],stderr_sha256=terminal['stderr_sha256'],strict_analysis=self.readiness)
        self.e.save(prior,'slot-review.json',review)
        ad=json.loads(self.args.admission.read_text());ad['prior_reviews']=[self.ref(prior/'slot-review.json')];self.write('admission.json',ad)
        return prior

    def test_completed_prior_exact_bound_review_allows_next_arm(self):
        self.args.slot=1;self.bind();self.add_previous_success()
        self.assertEqual(self.run_once(),0)
        self.assertEqual(len(self.launches),1)
        self.assertEqual(self.terminal()['campaign_slot']['sequence'],1)
        self.assertEqual(self.terminal()['campaign_slot']['role'],'candidate')

    def test_changed_prior_raw_blocks_next_slot(self):
        self.args.slot=1;self.bind();prior=self.add_previous_success()
        (prior/'instrument.stdout').write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError,'prior_raw_hash'):self.run_once()
        self.assertFalse(self.observe.called)

    def test_changed_manifest_after_arm_stops_helper_but_drains(self):
        self.at_arm=lambda:self.args.manifest.write_bytes(self.args.manifest.read_bytes()+b' ')
        self.assertEqual(self.run_once(),1);self.assertFalse(self.launches);self.assert_drained()
        self.assertIn('inputs_changed',' '.join(self.terminal()['errors']))

    def test_invalid_observer_profile_cannot_rebind(self):
        self.manifest['observer_profile']=self.readiness;self.bind()
        with self.assertRaisesRegex(ValueError,'observer_profile_identity'):self.run_once()
        self.assertFalse(self.observe.called)

    def test_failed_prior_terminal_cannot_be_rescued_by_review_boolean(self):
        self.args.slot=1;self.bind();prior=self.add_previous_success()
        terminal=json.loads((prior/'terminal.json').read_text());terminal['errors']=['original failure retained']
        (prior/'terminal.json').write_text(json.dumps(terminal))
        review=json.loads((prior/'slot-review.json').read_text());review['terminal_sha256']=self.ref(prior/'terminal.json')['sha256']
        (prior/'slot-review.json').write_text(json.dumps(review))
        ad=json.loads(self.args.admission.read_text());ad['prior_reviews']=[self.ref(prior/'slot-review.json')];self.write('admission.json',ad)
        with self.assertRaisesRegex(ValueError,'prior_terminal'):self.run_once()
        self.assertFalse(self.observe.called)

    def test_mixed_or_new_observer_requires_explicit_new_driver_and_proof(self):
        self.manifest['observer_sha256']='9'*64;self.bind()
        with self.assertRaisesRegex(ValueError,'campaign_artifacts_or_geometry'):self.run_once()
        self.manifest['observer_sha256']=d.OBSERVER
        path=ROOT/self.manifest['builds']['candidate']['link_proof']['path'];link=json.loads(path.read_text());link['test_sha256']='9'*64
        self.write(path.name,link);self.manifest['builds']['candidate']['link_proof']=self.ref(path);self.bind()
        with self.assertRaisesRegex(ValueError,'exact_link_proof'):self.run_once()
        self.assertFalse(self.observe.called)

    def test_no_protocol_redefinition_or_altered_registration(self):
        self.manifest['protocol']['workload_document']=self.readiness;self.bind()
        with self.assertRaisesRegex(ValueError,'protocol_changed'):self.run_once()
        self.manifest['protocol']['workload_document']=self.ref(ROOT/'docs/qa/20261124-control-app/performance/PHYSICAL_WORKLOAD.md')
        self.registration['slots'][2]['role']='baseline';path=self.write('registration.json',self.registration)
        self.manifest['campaign_order_registration']=self.ref(path);self.bind()
        with self.assertRaisesRegex(ValueError,'schedule_registration'):self.run_once()
        self.assertFalse(self.observe.called)

    def test_private_admission_swap_after_prepare_rejected_before_observation(self):
        original=d.prepare
        def changed(*args):
            result=original(*args);ad=json.loads(self.args.admission.read_text());ad['allowed']=False;self.write('admission.json',ad);return result
        with patch.object(d,'prepare',side_effect=changed):
            with self.assertRaisesRegex(ValueError,'inputs_changed'):self.run_once()
        self.assertFalse(self.observe.called);self.assertFalse(self.state.exists())

class InstalledIdentityControls(h.ObserveControls):
    def setUp(self):
        for key,value in (('d',d),('DRIVER',DRIVER),('DRIVER_SHA',DRIVER_SHA)):
            p=patch.object(h,key,value);p.start();self.addCleanup(p.stop)
        super().setUp()

    def test_new_admitted_uid_is_derived_from_matching_installed_identity(self):
        self.observation['target']['uid']=23001
        observed=d.observe(self.e,self.m,dict(h.TRANSPORT),dict(app_sha256=d.APP),23001)
        self.assertEqual(observed['target']['uid'],23001)

    def test_wrong_installed_uid_or_other_app_arm_rejected(self):
        with self.assertRaisesRegex(ValueError,'target_identity'):
            d.observe(self.e,self.m,dict(h.TRANSPORT),dict(app_sha256=d.APP),23001)
        with self.assertRaisesRegex(ValueError,'target_identity'):
            d.observe(self.e,self.m,dict(h.TRANSPORT),dict(app_sha256=d.BASELINE['app_sha256']),11519)

def load_tests(loader,tests,pattern):
    # Only the two new installed-identity deltas from this parser fixture.
    suite=loader.loadTestsFromTestCase(CampaignControls)
    suite.addTests(InstalledIdentityControls(name) for name in (
        'test_new_admitted_uid_is_derived_from_matching_installed_identity',
        'test_wrong_installed_uid_or_other_app_arm_rejected'))
    return suite

if __name__=='__main__':unittest.main(verbosity=2)
