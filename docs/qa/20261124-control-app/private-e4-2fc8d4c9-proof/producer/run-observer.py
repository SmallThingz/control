import datetime,hashlib,json,os,shutil,subprocess,sys,traceback,gzip
from pathlib import Path
R=Path('/mnt/downloads/dev/ai/control/.worktree/private-observer-e4c20fb-rd')
OLD=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd')
E=R/'.tmp/private-observer-e4c20fb-20261124'
APP='e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIB='e17bec64e38a2d4f1758f993dc1199a57b321a1a'
GH=Path('/mnt/downloads/dev/ai/control/.worktree/plugin-final-rd/.tmp/gradle-home')
LC=GH/'caches/rc-kotlin-ui'/LIB
os.umask(0o077)
for name in ['logs','scratch','artifacts','preexisting-test-output','packet']: (E/name).mkdir(mode=0o700)
env=os.environ.copy();env.pop('CARGO_TARGET_DIR',None)
env.update(JAVA_HOME='/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2',
 ANDROID_HOME='/home/a/.android/sdk',ANDROID_SDK_ROOT='/home/a/.android/sdk',
 ANDROID_NDK_HOME='/home/a/.android/sdk/ndk/29.0.14206865',GRADLE_USER_HOME=str(GH),
 CARGO_NET_OFFLINE='true',PYTHONDONTWRITEBYTECODE='1',TMPDIR=str(E/'scratch'),
 TMP=str(E/'scratch'),TEMP=str(E/'scratch'),JAVA_TOOL_OPTIONS='-Djava.io.tmpdir='+str(E/'scratch'))
env['PATH']=env['JAVA_HOME']+'/bin:/home/a/.rustup/toolchains/stable-x86_64-unknown-linux-gnu/bin:'+env['PATH']
def now():return datetime.datetime.now(datetime.timezone.utc).isoformat()
def sha(p):
 with Path(p).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def record(p):
 p=Path(p);a=p.stat();h=sha(p);b=p.stat()
 assert (a.st_ino,a.st_size,a.st_mtime_ns)==(b.st_ino,b.st_size,b.st_mtime_ns)
 return {'path':str(p),'bytes':a.st_size,'sha256':h,'stable_during_hash':True}
def save(n,d):
 p=E/n
 with p.open('x') as f:json.dump(d,f,indent=2,sort_keys=True);f.write('\n');f.flush();os.fsync(f.fileno())
 p.chmod(0o400)
def status(s):
 p=E/'current-status.next'
 with p.open('x') as f:json.dump(s,f,indent=2);f.write('\n');f.flush();os.fsync(f.fileno())
 os.replace(p,E/'current-status.json')
def read(args,cwd=R):return subprocess.check_output(args,cwd=cwd,env=env,text=True,stderr=subprocess.STDOUT).strip()
def git(*args):return read(['git','--no-optional-locks',*args])
def source(root):
 names=subprocess.check_output(['git','--no-optional-locks','-C',str(root),'ls-files','-z']).decode().split('\0')
 return {p:sha(root/p) for p in names if p}
def treefiles(p):
 return sorted(x for x in p.rglob('*') if x.is_file()) if p.exists() else []
def protected_paths():
 paths=[]
 for rel in ['app/build/outputs','app/build/intermediates/android_test_lint_model/uiQa','app/build/intermediates/javac/uiQaAndroidTest',
             'build/native-ui/'+LIB+'/outputs','.tmp/usb-qa-e4-20261124']:
  paths+=treefiles(OLD/rel)
 for rel in ['.tmp/qa-build-e4c20fb-20261124/failure-packet','.tmp/qa-build-e4c20fb-20261124-recovery1/packet',
             '.tmp/release-build-e4c20fb-20261124/artifacts']:
  paths+=treefiles(OLD/rel)
 for rel in ['.tmp/qa-build-e4c20fb-20261124/failure-artifacts/app-uiQa-unsigned.apk',
             '.tmp/qa-build-e4c20fb-20261124-recovery1/packet-transfer.tar.gz',
             '.tmp/release-build-e4c20fb-20261124/release-capture-manifest.json']:
  p=OLD/rel
  if p.is_file():paths.append(p)
 return sorted(set(paths))
terminal={'R':str(R),'E':str(E),'source_commit':APP,'library_commit':LIB,'started':now(),
 'state':'PREFLIGHT','build_started':False,'phone_actions':False,'jvm_or_lint_requested':False,'selected_historical_observer_unchanged':True}
try:
 status(terminal)
 assert git('rev-parse','HEAD')==APP
 assert git('status','--porcelain','--untracked-files=no')==''
 initial=source(R)
 expected=json.loads((OLD/'.tmp/qa-build-e4c20fb-20261124-recovery1/source-hashes.json').read_text())
 assert initial==expected==source(OLD)
 save('source-before.json',initial)
 pin=json.loads((R/'third_party/native-ui/source.json').read_text())
 assert pin['base_commit']==LIB
 assert sha(R/'third_party/native-ui/source.json')=='c3592ad24bb6254470bec30307c339e4717ab0173b237a1e77198a7b5f1115ba'
 assert {p:sha(LC/p) for p in pin['files']}==pin['files']
 save('library-source-hashes.json',pin['files'])
 prep=read(['python3','-B','scripts/prepare-native-ui.py',str(LC)])
 save('pin-preparer-verification.json',{'stdout':prep,'source_count':len(pin['files']),'cache':str(LC)})
 protected={str(p):record(p) for p in protected_paths()}
 save('protected-old-inputs-before.json',protected)
 oldtools=json.loads((OLD/'.tmp/qa-build-e4c20fb-20261124-recovery1/toolchains.json').read_text())
 for k,v in oldtools.items():
  if isinstance(v,dict) and 'path' in v and 'sha256' in v:assert sha(v['path'])==v['sha256'],k
 save('toolchains.json',oldtools)
 priorprov=json.loads((OLD/'.tmp/qa-build-e4c20fb-20261124-recovery1/provenance.json').read_text())
 for b in priorprov['runtime_bundles'].values():assert sha(Path(b['directory'])/b['file'])==b['sha256']
 existing=[]
 for rel in ['app/build/outputs/apk/androidTest/uiQa','app/build/outputs/mapping/uiQaAndroidTest']:
  for p in treefiles(R/rel):
   dest=E/'preexisting-test-output'/p.relative_to(R);dest.parent.mkdir(parents=True,exist_ok=True)
   shutil.copy2(p,dest);assert sha(dest)==sha(p)
   existing.append({'original':record(p),'retained':record(dest)})
 save('preexisting-test-outputs.json',existing)
 argv=['./gradlew','--offline','--no-daemon','-Dandroid.builder.sdkDownload=false',
       '-Pkotlin.compiler.execution.strategy=in-process','-PrcUiQaInstrumentation=true','-PrcUiQaRunner=private',
       '-PrcOpenAiRuntimeBundle='+priorprov['runtime_bundles']['openai']['directory'],
       '-PrcCloudflareRuntimeBundle='+priorprov['runtime_bundles']['cloudflare']['directory'],
       ':app:assembleUiQaAndroidTest']
 provenance={'R':str(R),'source_commit':APP,'library_commit':LIB,'source_pin_sha256':sha(R/'third_party/native-ui/source.json'),
  'source_before':record(E/'source-before.json'),'library_source_count':len(pin['files']),'source_count':len(initial),
  'toolchains':record(E/'toolchains.json'),'runtime_bundles':priorprov['runtime_bundles'],
  'retained_app_dependencies':str(OLD/'.tmp/qa-build-e4c20fb-20261124-recovery1/packet/resolved-model'),
  'retained_qa_packet_sha256':sha(OLD/'.tmp/qa-build-e4c20fb-20261124-recovery1/packet-transfer.tar.gz'),
  'environment':{k:env.get(k) for k in ['JAVA_HOME','ANDROID_HOME','ANDROID_SDK_ROOT','ANDROID_NDK_HOME','GRADLE_USER_HOME','CARGO_TARGET_DIR','CARGO_NET_OFFLINE','TMPDIR','JAVA_TOOL_OPTIONS']},
  'effective_cargo_target':str(R/'app/build/native/phone-bridge'),'native_ui_build':str(R/'build/native-ui'/LIB),
  'argv':argv,'source_changes':False,'device_actions':False,'requested_task_only':':app:assembleUiQaAndroidTest'}
 assert not (R/'app/build/native/phone-bridge').is_symlink()
 save('provenance-start.json',provenance)
 command={'argv':argv,'cwd':str(R),'started':now(),'log':str(E/'logs/observer-build.log')}
 save('build-command.json',command)
 terminal.update(state='OBSERVER_BUILD_RUNNING',build_started=True,command=command);status(terminal)
 print('START_OBSERVER '+json.dumps(command),flush=True)
 with Path(command['log']).open('xb') as f:
  proc=subprocess.run(argv,cwd=R,env=env,stdout=f,stderr=subprocess.STDOUT)
  f.flush();os.fsync(f.fileno())
 result=dict(command,finished=now(),exit_code=proc.returncode,log_sha256=sha(command['log']))
 save('build-result.json',result)
 terminal['build_result']=result
 final=source(R);save('source-after.json',final)
 oldfinal=source(OLD)
 after={str(p):record(p) for p in protected_paths()}
 save('protected-old-inputs-after.json',after)
 stable=final==initial==oldfinal and {p:sha(LC/p) for p in pin['files']}==pin['files']
 protected_stable=after==protected
 save('preservation-check.json',{'source_unchanged':stable,'protected_old_inputs_unchanged':protected_stable,
   'old_protected_files':len(protected),'source_files':len(initial),'library_files':len(pin['files'])})
 assert stable and protected_stable
 terminal.update(source_unchanged=True,old_inputs_unchanged=True)
 if proc.returncode:raise RuntimeError('Gradle failed: '+str(proc.returncode))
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
 terminal.update(state='FAILED_PRESERVED',exit_code=1,error_type=type(e).__name__,error=str(e))
 with (E/'driver-error.log').open('x') as f:traceback.print_exc(file=f)
finally:
 terminal['finished']=now();save('terminal.json',terminal);status(terminal)
 print(json.dumps(terminal),flush=True)
sys.exit(terminal['exit_code'])
