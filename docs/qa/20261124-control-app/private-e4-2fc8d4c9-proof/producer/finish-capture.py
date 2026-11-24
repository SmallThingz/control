import datetime,hashlib,json,os,shutil,subprocess,gzip,traceback
from pathlib import Path
R=Path('/mnt/downloads/dev/ai/control/.worktree/private-observer-e4c20fb-rd')
OLD=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd')
E=R/'.tmp/private-observer-e4c20fb-20261124'
APP='e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIB='e17bec64e38a2d4f1758f993dc1199a57b321a1a'
LC=Path('/mnt/downloads/dev/ai/control/.worktree/plugin-final-rd/.tmp/gradle-home/caches/rc-kotlin-ui')/LIB
env=dict(os.environ,JAVA_HOME='/home/a/.gradle/jdbrains_s_r_o_-21-amd64-linux.2',ANDROID_HOME='/home/a/.android/sdk')
env['JAVA_HOME']='/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2'
env['PATH']=env['JAVA_HOME']+'/bin:'+env['PATH']
env['TMPDIR']=str(E/'scratch');env['JAVA_TOOL_OPTIONS']='-Djava.io.tmpdir='+str(E/'scratch')
def now():return datetime.datetime.now(datetime.timezone.utc).isoformat()
def sha(p):
 with Path(p).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def record(p):
 p=Path(p);a=p.stat();h=sha(p);b=p.stat()
 assert (a.st_ino,a.st_size,a.st_mtime_ns)==(b.st_ino,b.st_size,b.st_mtime_ns)
 return {'path':str(p),'bytes':a.st_size,'sha256':h,'stable_during_hash':True}
def save(n,d):
 p=E/n
 with p.open('x') as f:json.dump(d,f,indent=2,sort_keys=True);f.write('\n')
 p.chmod(0o400)
def treefiles(p):return sorted(x for x in p.rglob('*') if x.is_file()) if p.exists() else []
oldterminal=json.loads((E/'terminal.json').read_text())
result=json.loads((E/'build-result.json').read_text())
assert result['exit_code']==0 and oldterminal['exit_code']==1
before=json.loads((E/'protected-old-inputs-before.json').read_text())
after=json.loads((E/'protected-old-inputs-after.json').read_text())
added=sorted(after.keys()-before.keys())
expected_addition=str(OLD/'.tmp/usb-qa-e4-20261124/public-readonly-preflight-v1.py')
assert added==[expected_addition]
assert not before.keys()-after.keys()
assert all(before[p]==after[p]==record(p) for p in before)
initial=json.loads((E/'source-before.json').read_text())
assert initial==json.loads((E/'source-after.json').read_text())
for root in [R,OLD]:
 assert subprocess.check_output(['git','-C',str(root),'rev-parse','HEAD'],text=True).strip()==APP
 assert subprocess.check_output(['git','-C',str(root),'status','--porcelain','--untracked-files=no'],text=True).strip()==''
 assert all(sha(root/p)==h for p,h in initial.items())
pin=json.loads((R/'third_party/native-ui/source.json').read_text())
assert all(sha(LC/p)==h for p,h in pin['files'].items())
reconcile={'original_driver_terminal':record(E/'terminal.json'),'original_preservation_check':record(E/'preservation-check.json'),
 'successful_gradle_result':record(E/'build-result.json'),'original_protected_files':len(before),
 'original_protected_files_unchanged':True,'source_files_unchanged':len(initial),'library_files_unchanged':len(pin['files']),
 'additions':added,'removed':[],'changed':[],
 'interpretation':'Original exact-set assertion failed because an independent host preflight script was added to the root-owned USB staging directory. No protected original changed. Original failure is retained.',
 'gradle_rerun':False,'reconciled_utc':now()}
save('preservation-reconciliation.json',reconcile)
provenance=json.loads((E/'provenance-start.json').read_text())
terminal={'R':str(R),'E':str(E),'source_commit':APP,'library_commit':LIB,'source_unchanged':True,'old_inputs_unchanged':True,
 'build_result':result,'original_driver_exit_code':1,'preservation_reconciliation':record(E/'preservation-reconciliation.json'),
 'phone_actions':False,'build_rerun':False}
try:
 apks=sorted((R/'app/build/outputs/apk/androidTest/uiQa').glob('*.apk'))
 assert len(apks)==1,[str(p) for p in apks]
 raw=apks[0];dst=E/'artifacts/control-private-observer-gradle.apk'
 shutil.copy2(raw,dst);assert sha(raw)==sha(dst)
 terminal['raw_apk']=record(raw);terminal['retained_raw_apk']=record(dst)
 save('raw-apk.json',{'raw':record(raw),'retained':record(dst),'source_commit':APP,'library_commit':LIB,'runner':'private'})
 print('RAW_APK '+json.dumps(terminal['raw_apk']),flush=True)
 bt=Path(env['ANDROID_HOME'])/'build-tools/37.0.0'
 for name,args in [('manifest',[str(bt/'aapt2'),'dump','xmltree',str(dst),'--file','AndroidManifest.xml']),
                   ('badging',[str(bt/'aapt2'),'dump','badging',str(dst)]),
                   ('raw-signature',[str(bt/'apksigner'),'verify','--verbose','--print-certs',str(dst)])]:
  with (E/'logs'/(name+'.txt')).open('xb') as f:r=subprocess.run(args,env=env,stdout=f,stderr=subprocess.STDOUT)
  save(name+'-result.json',{'argv':args,'exit_code':r.returncode,'output':record(E/'logs'/(name+'.txt'))})
  if name!='raw-signature':assert r.returncode==0
 manifest=(E/'logs/manifest.txt').read_text()
 assert 'dev.aicore.app.phone.qa.ControlPrivateDisplayRunner' in manifest
 assert 'app.smallthingz.control.uiqa.cloud.test' in manifest
 assert 'app.smallthingz.control.uiqa.cloud"' in manifest
 assert 'dev.aicore.app.phone.qa.ControlPhysicalRunner' not in manifest
 capture=[]
 for rel in ['app/build/outputs/mapping/uiQaAndroidTest','app/build/intermediates/merged_manifests/uiQaAndroidTest']:
  for p in treefiles(R/rel):
   dest=E/'packet'/p.relative_to(R);dest.parent.mkdir(parents=True,exist_ok=True)
   with p.open('rb') as src,dest.with_suffix(dest.suffix+'.gz').open('xb') as f:
    with gzip.GzipFile(filename='',fileobj=f,mode='wb',mtime=0) as z:shutil.copyfileobj(src,z)
   packed=dest.with_suffix(dest.suffix+'.gz')
   with gzip.open(packed,'rb') as f:assert hashlib.sha256(f.read()).hexdigest()==sha(p)
   capture.append({'original':record(p),'compressed':record(packed)})
 save('raw-capture-manifest.json',capture)
 provenance.update(finished=now(),build_result=result,source_after=record(E/'source-after.json'),
   source_unchanged=True,old_inputs_unchanged=True,raw_apk=record(dst),signing_state='CLOUD_52E_SIGNING_PENDING')
 save('provenance.json',provenance)
 terminal.update(state='OBSERVER_BUILD_COMPLETE_SIGNING_PENDING',exit_code=0)
except BaseException as e:
 terminal.update(state='CAPTURE_FAILED_PRESERVED',exit_code=1,error=str(e))
 with (E/'capture-error.log').open('x') as f:traceback.print_exc(file=f)
finally:
 terminal['finished']=now();save('capture-terminal.json',terminal)
 print(json.dumps(terminal),flush=True)
raise SystemExit(terminal['exit_code'])
