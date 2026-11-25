"""Focused metadata/role controls. No admissions, engine phases or network."""
import ast
import copy
import hashlib
import importlib.util
import json
from pathlib import Path
import shlex
import socket
import types
import unittest
from unittest.mock import patch

ROOT=Path('/workspace/control')
HERE=Path(__file__).parent
PACKET=HERE/'packet'
RD='/mnt/downloads/dev/ai/control/.tmp/normal-input-app-updates-20261125-v1'
MODULE_PATHS={
 'engine':ROOT/'.tmp/control-usb-e4/usb_stage_install.py',
 'updater':ROOT/'.tmp/control-usb-physical/observer-update.py',
 'lifecycle':ROOT/'.tmp/control-usb-physical/run_ime.py',
 'reader':ROOT/'.tmp/control-usb-e4/launch-floating-usb-v1.py',
}
def sha(b):return hashlib.sha256(b).hexdigest()
def encoded(o):return (json.dumps(o,indent=2,sort_keys=True)+'\n').encode()
def load(direction):
 path=PACKET/direction/'app_update.py'
 spec=importlib.util.spec_from_file_location('bounded_'+direction.replace('-','_'),path)
 m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
 return m
def mapping(profile):
 result={v['path']:MODULE_PATHS[k].resolve() for k,v in profile['modules'].items()}
 for key,d in profile['receipts'].items():
  if d['path'].startswith(RD+'/baseline-metadata/'):
   result[d['path']]=PACKET/'baseline-metadata'/Path(d['path']).name
  else:
   result[d['path']]=(ROOT/'.tmp/control-final-lifecycle-signing-20261125'/Path(d['path']).name).resolve()
 return result

class Controls(unittest.TestCase):
 def setUp(self):
  self.network=patch.object(socket,'socket',side_effect=AssertionError('network forbidden'));self.network.start();self.addCleanup(self.network.stop)
  self.connection=patch.object(socket,'create_connection',side_effect=AssertionError('network forbidden'));self.connection.start();self.addCleanup(self.connection.stop)
  self.m=load('to-baseline');self.p=json.loads((PACKET/'to-baseline/profile.actual.json').read_bytes())
  self.paths=mapping(self.p)
  self.buffers={str(p):p.read_bytes() for p in self.paths.values()}

 def prepare(self,p=None,mutations=None,m=None,direction='to-baseline',expected_pin=None):
  m=m or self.m;p=copy.deepcopy(p or self.p);paths=mapping(p);mutations=mutations or {}
  virtual={}
  for key,change in mutations.items():
   path=paths[p['receipts'][key]['path']];raw=path.read_bytes()
   data=raw.decode() if key=='signer' else json.loads(raw)
   updated=change(data)
   raw=updated.encode() if isinstance(updated,str) else encoded(updated)
   virtual[str(path)]=raw;p['receipts'][key]['sha256']=sha(raw)
  profile_path=PACKET/direction/'profile.actual.json';raw=encoded(p)
  original=m.verified
  def verify(path,digest):
   if path==profile_path:
    m.need(sha(raw)==digest,'input_hash_mismatch:profile');return raw
   actual=paths.get(str(path),path)
   if str(actual) in virtual:
    raw2=virtual[str(actual)];m.need(sha(raw2)==digest,'input_hash_mismatch:fixture');return raw2
   return original(actual,digest)
  with patch.object(m,'PROFILE_SHA256',expected_pin or sha(raw)),patch.object(m,'verified',side_effect=verify),patch.object(m,'module',side_effect=AssertionError('engine import forbidden')):
   return m.prepare(profile_path)

 def test_01_actual_bound_baseline_prepare(self):
  self.assertEqual(self.prepare(expected_pin=self.m.PROFILE_SHA256)['candidate']['apk_sha256'],self.m.BASELINE)
 def test_02_actual_bound_restore_prepare(self):
  m=load('restore-903');p=json.loads((PACKET/'restore-903/profile.actual.json').read_bytes())
  self.assertEqual(self.prepare(p,m=m,direction='restore-903',expected_pin=m.PROFILE_SHA256)['candidate']['apk_sha256'],'903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f')
 def test_03_profile_hash_drift_rejected(self):
  p=copy.deepcopy(self.p);p['candidate']['apk_bytes']+=1
  with self.assertRaisesRegex(ValueError,'input_hash_mismatch'):self.prepare(p,expected_pin=self.m.PROFILE_SHA256)
 def test_04_baseline_identity_hash_source_library_rejected(self):
  for field in ['control-uiqa.apk','control_revision','library_revision']:
   with self.subTest(field=field),self.assertRaisesRegex(ValueError,'baseline_source_identity'):
    self.prepare(mutations={'identity':lambda d:dict(d,**{field:'0'*len(d[field])})})
 def test_05_signer_count_certificate_scheme_and_verifies_rejected(self):
  changes=[lambda s:s.replace('Number of signers: 1','Number of signers: 2'),lambda s:s+'Number of signers: 1\n',lambda s:s.replace(self.m.CERT,'0'*64),lambda s:s.replace('v3): true','v3): false'),lambda s:s.replace('Verifies\n','Does not verify\n',1)]
  for i,change in enumerate(changes):
   with self.subTest(case=i),self.assertRaisesRegex(ValueError,'baseline_signature_verification'):self.prepare(mutations={'signer':change})
 def test_06_audit_package_signer_version_flags_and_size_rejected(self):
  cases={'sha256':'0'*64,'bytes':34339700,'package':'wrong.package','certificate_sha256':'0'*64,'version_code':35,'version_name':'wrong','debuggable':True,'test_only':True,'shell_profileable':False,'bootstrap_credential_assets':['bad']}
  for key,value in cases.items():
   def change(d):d['apks'][0][key]=value;return d
   with self.subTest(field=key),self.assertRaisesRegex(ValueError,'app_packaging_or_certificate'):self.prepare(mutations={'app_audit':change})
 def test_07_audit_status_and_multiple_apks_rejected(self):
  for change in [lambda d:dict(d,result='fail'),lambda d:dict(d,mode='production'),lambda d:dict(d,apks=d['apks']*2)]:
   with self.assertRaisesRegex(ValueError,'app_audit_pass_required'):self.prepare(mutations={'app_audit':change})
 def test_08_retained_signing_failure_rejected(self):
  for value in [1,True,None]:
   def change(d):d['signed_artifacts'][0]['apksigner_exit_code']=value;return d
   with self.subTest(exit=value),self.assertRaisesRegex(ValueError,'baseline_retained_signing_result'):self.prepare(mutations={'provenance':change})
 def test_09_retained_source_failure_rejected(self):
  for key,value in [('source_unchanged_record',False),('commit_mismatches',['bad'])]:
   def change(d):d['source_checks']['baseline_058'][key]=value;return d
   with self.subTest(field=key),self.assertRaisesRegex(ValueError,'baseline_retained_source_result'):self.prepare(mutations={'provenance':change})
 def test_10_old_app_or_observer_cannot_be_destination(self):
  for identity in (self.m.OLD,self.m.OBSERVER):
   p=copy.deepcopy(self.p);p['candidate']['apk_sha256']=identity
   with self.subTest(identity=identity),self.assertRaisesRegex(ValueError,'new_candidate_required'):self.prepare(p)
 def test_11_predecessor_or_preserved_observer_substitution_rejected(self):
  for key in ['predecessor_sha256','observer_sha256','observer_source_commit','observer_library_commit']:
   p=copy.deepcopy(self.p);p[key]='0'*len(p[key])
   with self.subTest(field=key),self.assertRaisesRegex(ValueError,'profile_identity'):self.prepare(p)
 def test_12_historical_receipts_cannot_be_relabelled_modern(self):
  p=copy.deepcopy(self.p);p['receipts']['signing']=p['receipts'].pop('identity')
  with self.assertRaisesRegex(ValueError,'receipt_fields'):self.prepare(p)
 def test_13_phase_roles_and_normal_r_both_directions(self):
  for direction in ('to-baseline','restore-903'):
   m=load(direction);p=json.loads((PACKET/direction/'profile.actual.json').read_bytes());c=p['candidate'];writes=[];fresh=[]
   e=types.SimpleNamespace(LIMITS={},save=lambda *a:writes.append(a),need=m.need,unchanged=lambda b,a:{'production_equal':b['production']==a['production']},request=lambda s,service:None,shlex=shlex)
   u=types.SimpleNamespace();l=types.SimpleNamespace();m.configure(p,e,u,l,None,lambda:fresh.append(True))
   self.assertEqual(e.INSTALL,['/system/bin/pm','install','-r','--user','0',e.REMOTE_APK]);self.assertTrue(e.REMOTE_DIR.startswith('/data/local/tmp/control-usb-normal-input-'+direction+'-'))
   row=[dict(package=m.QA,uid=m.UID)]
   before=dict(target=dict(uid=m.UID,apk=dict(sha256=m.OLD,bytes=m.OLD_BYTES)),observer=dict(uid=m.OBSERVER_UID,apk=dict(sha256=m.OBSERVER,bytes=m.OBSERVER_BYTES)),qa=dict(global_registry='present',**{'0_installed':row,'0_including_retained':row}),production=dict(uid=11316),focus={},ime='stable',external_activity_sha256='stable')
   after=copy.deepcopy(before);after['target']['apk']=dict(sha256=c['apk_sha256'],bytes=c['apk_bytes'])
   u.exact_sample(e,before,c,False);u.exact_sample(e,after,c,True);self.assertTrue(all(u.comparisons(e,before,after,True).values()))
   drift=copy.deepcopy(after);drift['observer']['apk']['sha256']='9'*64
   with self.assertRaisesRegex(ValueError,'observer_06_uid11522_required'):u.exact_sample(e,drift,c,True)
   for sample,name,identity in [(before,'install.before.json',m.OLD),(after,'install.after.json',c['apk_sha256'])]:
    l.observe=lambda engine,reader,transport:dict(sample,public={})
    u.observe(e,None,types.SimpleNamespace(selected={}),None,name);self.assertEqual(l.APP,identity)
   self.assertEqual(fresh,[])
 def test_14_guard_function_ast_unchanged(self):
  report=json.loads((PACKET/'source-delta.json').read_bytes())
  for direction,item in report['directions'].items():
   self.assertEqual(item['changed_functions'],['prepare'] if direction=='to-baseline' else [])
   for name in ['configure','run','observe','exact_sample','comparisons','guarded_request','fresh','admitted_observe']:
    self.assertIn(name,item['normalized_unchanged_functions'])

if __name__=='__main__':unittest.main(verbosity=2)
