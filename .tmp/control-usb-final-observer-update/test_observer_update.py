"""Exact composite updater controls. Real f6/bdd; only device boundary is mocked."""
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
spec = importlib.util.spec_from_file_location('composite_update', HERE/'observer_update.py')
p = importlib.util.module_from_spec(spec); spec.loader.exec_module(p)
REAL_VERIFIED, REAL_MODULE = p.verified, p.module
ACTUAL = json.loads((HERE/'profile.actual.json').read_text())
ROOT = HERE.parent.parent
PROOFS = ROOT/'.worktree/physical-ime-attempt2-evidence/.tmp/bd555487-two-app-proof/canonical-06'
SIGNED = ROOT/'.tmp/control-usb-composite-observer-20261124'
LOCAL_MODULES = dict(engine=ROOT/'.tmp/control-usb-e4/usb_stage_install.py',
    updater=ROOT/'.tmp/control-usb-physical/observer-update.py',
    lifecycle=ROOT/'.tmp/control-usb-physical/run_ime.py', reader=ROOT/'.tmp/control-usb-e4/launch-floating-usb-v1.py')
MAP = {v['path']:LOCAL_MODULES[k] for k,v in ACTUAL['modules'].items()}
MAP.update({v['path']:(SIGNED if k in ('observer_audit','manifest','signer') else PROOFS)/Path(v['path']).name for k,v in ACTUAL['receipts'].items()})
OUTPUT = Path(os.environ['CONTROL_FINAL_TEST_OUTPUT'])
OUTPUT.mkdir(mode=0o700,parents=False,exist_ok=False)
APK = (SIGNED/'control-usb-observer.apk').resolve(strict=True)
assert p.sha(APK.read_bytes()) == p.NEW and APK.stat().st_size == p.NEW_BYTES

class Controls(unittest.TestCase):
    def setUp(self):
        self.stack=contextlib.ExitStack(); self.addCleanup(self.stack.close)
        for method in ('socket','create_connection'):
            self.stack.enter_context(patch.object(socket,method,side_effect=AssertionError('device/network forbidden')))
        self.root=OUTPUT/self._testMethodName;self.root.mkdir(mode=0o700)
        self.now=10;self.stack.enter_context(patch.object(p.time,'time_ns',side_effect=lambda:self.now))
        self.profile=copy.deepcopy(ACTUAL);self.docs={k:MAP[v['path']].read_bytes() for k,v in ACTUAL['receipts'].items()}
        self.modules={};self.samples=0;self.updated=False;self.installs=[];self.services=[];self.expected_apps=[]
        self.unknown=False;self.pm_exit=0;self.pm_stderr=b'';self.active_observer=False
        self.before_pm=lambda:None;self.after_pm=lambda:None;self.drift=lambda n,s:None
        self.device=dict(transport=dict(serial='MZONCYTO5DW8Y9S8',usb='3-2',transport_id=7),serial='MZONCYTO5DW8Y9S8',boot_id='synthetic-boot',shell_uid='2000',user='0',sdk='36')
        self.focus=dict(component='synthetic.owner/Activity',task=41);self.ime='synthetic.ime/Service'
        self.state=self.root/'attempt';self.args=argparse.Namespace(operation='check',profile=self.root/'profile.json',admission=self.root/'admission.json',state_dir=self.state)
        self.map=dict(MAP);self.bind()
        def verified(path,pin):return REAL_VERIFIED(self.map.get(str(path),path),pin)
        self.stack.enter_context(patch.object(p,'verified',side_effect=verified))
        def module(path,pin):
            m=REAL_MODULE(path,pin)
            if pin==p.MODULES['updater']:
                raw_verified=m.verified_bytes
                m.verified_bytes=lambda path,expected:raw_verified(self.map.get(str(path),path),expected)
            self.modules[next(k for k,v in p.MODULES.items() if v==pin)]=m
            return m
        self.stack.enter_context(patch.object(p,'module',side_effect=module))
        self.original_configure=p.configure
        def configure(profile,e,u,l,r,fresh):
            self.e,self.u,self.l,self.reader=e,u,l,r
            self.install_fake_boundary()
            return self.original_configure(profile,e,u,l,r,fresh)
        self.stack.enter_context(patch.object(p,'configure',side_effect=configure))

    def write(self,path,raw):
        path.write_bytes(raw);path.chmod(0o600);return p.sha(raw)
    def bind(self):
        for k,raw in self.docs.items():
            f=self.root/(k+Path(ACTUAL['receipts'][k]['path']).suffix);pin=self.write(f,raw)
            self.profile['receipts'][k]['sha256']=pin;self.map[ACTUAL['receipts'][k]['path']]=f
        pin=self.write(self.args.profile,(json.dumps(self.profile,indent=2)+'\n').encode())
        p.PROFILE_SHA256=pin
    def admission(self,operation):
        return dict(schema='control-usb-composite-observer-final-admission-v1',allowed=True,operation=operation,
            state_dir=str(self.state),profile_sha256=p.PROFILE_SHA256,wrapper_sha256=p.sha((HERE/'observer_update.py').read_bytes()),
            checks=dict(exact_signed_observer_audit_and_final_two_app_proof_reviewed=True,f1_with_9b_measurement_complete=True,
                inactive_usb_app_and_observer=True,no_conflicting_input_recording_or_instrumentation=True,production_and_external_state_reviewed=True),
            device=self.device,focus=self.focus,selected_ime=self.ime,external_activity_sha256='3'*64,
            issued_host_wall_ns=0,not_after_host_wall_ns=1000)
    def run_phase(self,operation,change_admission=None):
        self.args.operation=operation;ad=self.admission(operation)
        if change_admission:change_admission(ad)
        self.write(self.args.admission,json.dumps(ad).encode())
        return p.run(self.args)
    def seed(self):
        self.assertEqual(self.run_phase('check')['status'],'readonly_compatible')
        self.assertEqual(self.run_phase('stage')['status'],'staged')
        self.samples=0;self.expected_apps.clear()
    def inventory(self,package,uid):
        row=[dict(package=package,uid=uid)]
        return dict(global_registry='present',**{'0_installed':row,'0_including_retained':copy.deepcopy(row)})
    def observe(self,e,r,transport):
        self.samples+=1;self.expected_apps.append(self.l.APP)
        self.assertEqual(self.l.APP,p.TARGET);self.assertEqual(e.QA,p.QA)
        sha,size=(p.NEW,p.NEW_BYTES) if self.updated else (p.OLD,p.OLD_BYTES)
        s=dict(public=dict(device=copy.deepcopy(self.device),production=dict(uid=11316,identity='stable'),qa=self.inventory(p.QA,p.TARGET_UID)),
            target=dict(uid=p.TARGET_UID,apk=dict(sha256=p.TARGET,bytes=p.TARGET_BYTES,path='/data/app/target/base.apk')),
            observer=dict(uid=p.OBSERVER_UID,apk=dict(sha256=sha,bytes=size,path='/data/app/new/base.apk' if self.updated else '/data/app/old/base.apk')),
            focus=copy.deepcopy(self.focus),ime=self.ime,external_activity_sha256='3'*64)
        self.drift(self.samples,s);return s
    def install_fake_boundary(self):
        e=self.e;outer=self
        class Adb:
            def __init__(self):self.selected=copy.deepcopy(outer.device['transport'])
            def shell(self,argv,*,script=False,sinks=None):
                if argv==e.INSTALL:outer.before_pm()
                e.request(None,'shell,v2,raw:'+e.shlex.join(argv))
                if argv==['/system/bin/stat','-c','%F:%u:%a',e.REMOTE_DIR]:return dict(exit_code=0,stdout=b'directory:2000:700\n',stderr=b'')
                if argv==e.INSTALL:
                    outer.assertTrue((outer.state/'install-pm.unknown.json').exists());outer.installs.append(argv)
                    outer.updated=outer.pm_exit==0
                    sinks[0](b'partial\n' if outer.unknown else b'Success\n' if outer.pm_exit==0 else b'Failure\n');sinks[1](outer.pm_stderr)
                    outer.after_pm()
                    if outer.unknown:raise OSError('synthetic incomplete shell terminal')
                    return dict(exit_code=outer.pm_exit,stdout=b'',stderr=b'')
                outer.assertIn(argv,[['/system/bin/mkdir','-m','700',e.REMOTE_DIR],['/system/bin/chmod','600',e.REMOTE_APK]])
                return dict(exit_code=0,stdout=b'',stderr=b'')
            def send(self,source):
                e.request(None,'sync:');outer.assertTrue((outer.state/'stage-send.unknown.json').exists())
                outer.assertEqual(hashlib.sha256(source.read()).hexdigest(),p.NEW)
        e.Adb=Adb;e.request=lambda sock,service:self.services.append(service)
        e.remote_artifact=lambda adb:dict(path=e.REMOTE_APK,sha256=p.NEW,bytes=p.NEW_BYTES)
        original=e.host_apk
        @contextlib.contextmanager
        def local_host_apk():
            with patch.object(e,'HOST_APK',APK):
                with original() as f:yield f
        e.host_apk=local_host_apk
        def inventory(adb):self.assertEqual(e.QA,p.OBSERVER_PACKAGE);return self.inventory(p.OBSERVER_PACKAGE,p.OBSERVER_UID)
        e.qa_inventory=inventory
        def filtered(adb,argv,kind):
            self.assertEqual(e.PRODUCTION,p.OBSERVER_PACKAGE);self.assertEqual(argv,['/system/bin/dumpsys','activity','services',p.OBSERVER_PACKAGE]);self.assertEqual(kind,'services')
            return 'synthetic observer service scope',{}
        e.filtered_dump=filtered;e.service_sample=lambda raw:[{'active':True}] if self.active_observer else []
        self.l.observe=self.observe

    def test_actual_profile_audit_manifest_signer_and_final_proofs(self):
        self.assertEqual(p.prepare(self.args.profile),self.profile);self.assertFalse(self.state.exists())
    def test_pending_holds_before_import_or_state(self):
        with patch.object(p,'PROFILE_SHA256',None),patch.object(p,'module',side_effect=AssertionError('import forbidden')):
            with self.assertRaisesRegex(ValueError,'actual_signed_profile'):p.prepare(self.args.profile)
        self.assertFalse(self.state.exists())
    def test_old_proof_build_relabel_and_binder_drift_rejected(self):
        for key,field,value in [('observer_audit','target_source_commit',p.TARGET_SOURCE),('observer_audit','source_commit','adff'),('original_symbols','source_commit',p.BUILD_TARGET_SOURCE),('original_symbols','observer_source_commit','adff'),('binder','test_sha256',p.OLD),('proof_result','library_commit',p.LIBRARY)]:
            with self.subTest(key=key,field=field):
                old=self.docs[key];d=json.loads(old);d[field]=value;self.docs[key]=json.dumps(d).encode();self.bind()
                with self.assertRaises(ValueError):p.prepare(self.args.profile)
                self.docs[key]=old;self.bind()
    def test_wrong_candidate_and_boolean_geometry_rejected(self):
        for key,value in [('apk_sha256',p.OLD),('apk_bytes',832289),('runner','WrongRunner')]:
            old=self.profile['candidate'][key];self.profile['candidate'][key]=value;self.bind()
            with self.assertRaises(ValueError):p.prepare(self.args.profile)
            self.profile['candidate'][key]=old
        self.profile['geometry']['display_id']=False;self.bind()
        with self.assertRaisesRegex(ValueError,'geometry'):p.prepare(self.args.profile)
    def test_module_drift_rejected_before_state(self):
        path=self.root/'engine.py';path.write_bytes(LOCAL_MODULES['engine'].read_bytes()+b'\n# drift\n');self.map[ACTUAL['modules']['engine']['path']]=path
        with self.assertRaisesRegex(ValueError,'input_hash_mismatch'):p.prepare(self.args.profile)
        self.assertFalse(self.state.exists())
    def test_check_stage_then_one_observer_install_preserves_final_target(self):
        self.seed();result=self.run_phase('install');self.assertEqual(result['status'],'replacement_verified')
        self.assertTrue(all(result['checks'].values()));self.assertEqual(self.expected_apps,[p.TARGET]*3)
        self.assertEqual(self.installs,[['/system/bin/pm','install','-r','--user','0',self.e.REMOTE_APK]])
        self.assertEqual(self.e.QA,p.OBSERVER_PACKAGE);self.assertEqual(self.e.PRODUCTION,'app.smallthingz.control')
        self.assertEqual(self.e.APK_SHA,p.NEW);self.assertEqual(self.e.APK_BYTES,p.NEW_BYTES)
        with self.assertRaises(FileExistsError):self.run_phase('install')
        self.assertEqual(len(self.installs),1)
    def test_preinstall_target_or_observer_drift_prevents_pm(self):
        self.seed();self.drift=lambda n,s:s['target'].update(uid=99) if n==2 else None
        self.assertEqual(self.run_phase('install')['status'],'held');self.assertEqual(self.installs,[])
    def test_preinstall_observer_hash_drift_prevents_pm(self):
        self.seed();self.drift=lambda n,s:s['observer']['apk'].update(sha256=p.NEW) if n==2 else None
        self.assertEqual(self.run_phase('install')['status'],'held');self.assertEqual(self.installs,[])
    def test_preinstall_observer_uid_drift_prevents_pm(self):
        self.seed();self.drift=lambda n,s:s['observer'].update(uid=99) if n==2 else None
        self.assertEqual(self.run_phase('install')['status'],'held');self.assertEqual(self.installs,[])
    def test_postinstall_target_change_is_not_success(self):
        self.seed();self.drift=lambda n,s:s['target']['apk'].update(path='/data/app/changed/base.apk') if n==3 else None
        result=self.run_phase('install');self.assertEqual(result['status'],'held');self.assertTrue(result['requires_root_reconciliation'])
    def test_postinstall_wrong_observer_size_is_not_success(self):
        self.seed();self.drift=lambda n,s:s['observer']['apk'].update(bytes=p.OLD_BYTES) if n==3 else None
        result=self.run_phase('install');self.assertEqual(result['status'],'held');self.assertTrue(result['requires_root_reconciliation'])
    def test_production_change_blocks_pm(self):
        self.seed();self.drift=lambda n,s:s['public']['production'].update(identity='changed') if n==2 else None
        self.assertEqual(self.run_phase('install')['status'],'held');self.assertEqual(self.installs,[])
    def test_observer_services_hold_without_pm(self):
        self.seed();self.active_observer=True
        self.assertEqual(self.run_phase('install')['status'],'held');self.assertEqual(self.installs,[])
        self.assertEqual(self.e.PRODUCTION,'app.smallthingz.control');self.assertEqual(self.e.QA,p.OBSERVER_PACKAGE)
    def test_lifecycle_failure_restores_engine_role(self):
        def drift(n,s):raise ValueError('active instrumentation or QA reference')
        self.drift=drift;self.assertEqual(self.run_phase('check')['status'],'held')
        self.assertEqual(self.e.QA,p.OBSERVER_PACKAGE);self.assertEqual(self.installs,[])
    def test_expiry_before_pm_prevents_dispatch(self):
        self.seed();self.before_pm=lambda:setattr(self,'now',1000)
        self.assertEqual(self.run_phase('install')['status'],'held');self.assertEqual(self.installs,[])
    def test_expiry_after_dispatch_does_not_cap_install(self):
        self.seed();self.after_pm=lambda:setattr(self,'now',10000)
        self.assertEqual(self.run_phase('install')['status'],'replacement_verified')
    def test_unknown_preserves_output_and_no_replay(self):
        self.seed();self.unknown=True;result=self.run_phase('install')
        self.assertEqual(result['status'],'held');self.assertTrue(result['requires_root_reconciliation'])
        self.assertEqual((self.state/'install-pm.stdout').read_bytes(),b'partial\n')
        self.assertFalse((self.state/'install-pm.result.json').exists())
        with self.assertRaises(FileExistsError):self.run_phase('install')
        self.assertEqual(len(self.installs),1)
    def test_pm_nonzero_is_not_success(self):
        self.seed();self.pm_exit=1;self.assertEqual(self.run_phase('install')['status'],'held')
        self.assertEqual(len(self.installs),1)
    def test_pm_stderr_is_not_success(self):
        self.seed();self.pm_stderr=b'synthetic warning\n';self.assertEqual(self.run_phase('install')['status'],'held')
        self.assertEqual((self.state/'install-pm.stderr').read_bytes(),self.pm_stderr)
    def test_false_admission_and_unmeasured_9b_block_before_adb(self):
        for edit in (lambda ad:ad.update(allowed=False),lambda ad:ad['checks'].update(f1_with_9b_measurement_complete=False)):
            with self.assertRaises(ValueError):self.run_phase('check',edit)
            self.assertFalse(self.state.exists());self.assertEqual(self.services,[])
    def test_prior_profile_mismatch_blocks_before_samples(self):
        self.seed();f=self.state/'stage.final.json';d=json.loads(f.read_text());d['update_profile']['predecessor_sha256']='wrong';f.write_text(json.dumps(d))
        with self.assertRaisesRegex(Exception,'matching_successful_prior_phase'):self.run_phase('install')
        self.assertEqual(self.samples,0);self.assertEqual(self.installs,[])

    def test_old_f1_profile_schema_is_rejected(self):
        self.profile['schema']='control-usb-composite-observer-f1-replacement-v1';self.bind()
        with self.assertRaisesRegex(ValueError,'profile_identity'):p.prepare(self.args.profile)
        self.assertEqual(self.samples,0);self.assertEqual(self.services,[])

    def test_old_f1_admission_schema_is_rejected(self):
        with self.assertRaisesRegex(ValueError,'root_admission_required'):
            self.run_phase('check',lambda ad:ad.update(schema='control-usb-composite-observer-f1-admission-v1'))
        self.assertFalse(self.state.exists());self.assertEqual(self.samples,0)

    def test_old_9b_or_f1_proof_cannot_authorize_new_pair(self):
        for key in ('original_symbols','binder','proof_result'):
            saved=self.docs[key]
            for role,value in [('observer',p.OLD),('candidate','e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53')]:
                data=json.loads(saved)
                item=data['observer'] if role=='observer' else data['apps']['candidate']
                item['sha256']=value;self.docs[key]=json.dumps(data).encode();self.bind()
                with self.subTest(receipt=key,role=role),self.assertRaises(ValueError):p.prepare(self.args.profile)
            self.docs[key]=saved;self.bind()
        self.assertEqual(self.samples,0);self.assertEqual(self.installs,[])

if __name__=='__main__':unittest.main(verbosity=2)
