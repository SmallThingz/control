import datetime,gzip,hashlib,json,os,shutil,subprocess,sys,traceback
from pathlib import Path
R=Path('/mnt/downloads/dev/ai/control/.worktree/usb-lookup-observer-rd')
OLD=Path('/mnt/downloads/dev/ai/control/.worktree/usb-observer-e4-rd')
QA=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd')
E=R/'.tmp/usb-lookup-observer-20261124'
OLD_E=OLD/'.tmp/usb-observer-e4-1000x1600-421-r0-20261124'
PARENT='dd3080a48a7a317eb1b7935ba13021ab46a8fe1a'
METRICS_SOURCE='app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPerfMetrics.java'
METRICS_SHA='1a48573b8f0c51318f9b4f3cceeb53e382780e9c160e81525811232322cc851e'
APP='e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIB='e17bec64e38a2d4f1758f993dc1199a57b321a1a'
GH=Path('/mnt/downloads/dev/ai/control/.worktree/plugin-final-rd/.tmp/gradle-home')
LC=GH/'caches/rc-kotlin-ui'/LIB
freeze=json.loads((E/'observer-freeze.json').read_text())
OBSERVER=freeze['observer_source_commit']
assert freeze['target_source_commit']==APP and freeze['library_commit']==LIB
assert freeze['geometry']=={'content_width_px':1000,'content_height_px':1600,'density_dpi':421,'rotation':0,'display_id':0}
ALLOWED={'app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPhysicalPerfTest.java'}
assert freeze['parent_commit']==PARENT
assert freeze['source_review_clear'] and freeze['focused_tests_passed']
assert freeze['patch_after_files'][next(iter(ALLOWED))]=='3d46e187977a15039999dec942a086839ec2e47f38a74f42687a6a216ffd3524'
assert set(freeze['patch_after_files'])==ALLOWED
os.umask(0o077)
for n in ['logs','scratch','artifacts','packet','preexisting-test-output']:(E/n).mkdir(mode=0o700)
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
def files(p):return sorted(x for x in p.rglob('*') if x.is_file()) if p.exists() else []
def protected_paths():
 paths=[]
 for root in [OLD,QA]:
  for rel in ['app/build/outputs','app/build/intermediates/javac/uiQaAndroidTest','build/native-ui/'+LIB+'/outputs']:
   paths+=files(root/rel)
 paths+=files(OLD_E)
 for rel in ['.tmp/qa-build-e4c20fb-20261124-recovery1/packet','.tmp/qa-build-e4c20fb-20261124/failure-packet',
             '.tmp/release-build-e4c20fb-20261124/artifacts']:
  paths+=files(QA/rel)
 return sorted(set(paths))
def protected_classes(root):
 d=root/'app/build/intermediates/javac/uiQaAndroidTest/compileUiQaAndroidTestJavaWithJavac/classes/dev/aicore/app/phone/qa'
 chosen=[]
 for stem in ['ControlPerfMetrics','ControlPhysicalContract','ControlPhysicalPerfTest']:
  chosen += [p for p in d.glob(stem+'*.class') if p.name==stem+'.class' or p.name.startswith(stem+'$')]
 return {p.name:sha(p) for p in sorted(chosen)}
terminal={'R':str(R),'E':str(E),'source_commit':OBSERVER,'target_source_commit':APP,'library_commit':LIB,
 'geometry':freeze['geometry'],'runner':'physical','started':now(),'state':'PREFLIGHT','build_started':False,
 'phone_actions':False,'jvm_or_lint_requested':False,'historical_observers_unchanged':True}
try:
 status(terminal)
 assert git('rev-parse','HEAD')==OBSERVER
 assert git('status','--porcelain','--untracked-files=no')==''
 assert git('rev-parse','HEAD^')==PARENT
 assert set(git('diff','--name-only',PARENT,OBSERVER).splitlines())==ALLOWED
 initial=source(R);baseline=json.loads((OLD_E/'source-before.json').read_text())
 assert initial.keys()==baseline.keys()
 assert {p for p in initial if initial[p]!=baseline[p]}==ALLOWED
 assert all(initial[p]==h for p,h in freeze['patch_after_files'].items())
 assert read(['git','rev-parse','HEAD'],OLD)==PARENT
 assert read(['git','rev-parse','HEAD'],QA)==APP
 assert source(OLD)==baseline
 qa_initial=source(QA)
 assert initial[METRICS_SOURCE]==baseline[METRICS_SOURCE]==METRICS_SHA
 delta={p:{'parent_sha256':baseline[p],'observer_sha256':initial[p]} for p in initial if initial[p]!=baseline[p]}
 save('source-delta-vs-parent.json',{'parent_commit':PARENT,'observer_source_commit':OBSERVER,'target_source_commit':APP,'changed_files':delta,'target_differences':{p:{'target_sha256':qa_initial.get(p),'observer_sha256':initial[p]} for p in initial if initial[p]!=qa_initial.get(p)}})
 save('source-before.json',initial)
 pin=json.loads((R/'third_party/native-ui/source.json').read_text());assert pin['base_commit']==LIB
 assert sha(R/'third_party/native-ui/source.json')=='c3592ad24bb6254470bec30307c339e4717ab0173b237a1e77198a7b5f1115ba'
 assert {p:sha(LC/p) for p in pin['files']}==pin['files']
 save('library-source-hashes.json',pin['files'])
 prep=read(['python3','-B','scripts/prepare-native-ui.py',str(LC)])
 save('pin-preparer-verification.json',{'stdout':prep,'source_count':len(pin['files']),'cache':str(LC)})
 protected={str(p):record(p) for p in protected_paths()};save('protected-old-inputs-before.json',protected)
 beforeclasses=protected_classes(OLD)
 beforemetrics={n:h for n,h in beforeclasses.items() if n.startswith('ControlPerfMetrics')}
 assert len(beforemetrics)==13
 save('metrics-compiled-classes-before.json',beforemetrics)
 save('protected-compiled-classes-before.json',beforeclasses)
 oldtools=json.loads((OLD_E/'toolchains.json').read_text())
 for k,v in oldtools.items():
  if isinstance(v,dict) and 'path' in v and 'sha256' in v:assert sha(v['path'])==v['sha256'],k
 save('toolchains.json',oldtools)
 priorprov=json.loads((OLD_E/'provenance.json').read_text())
 for b in priorprov['runtime_bundles'].values():assert sha(Path(b['directory'])/b['file'])==b['sha256']
 existing=[]
 for rel in ['app/build/outputs/apk/androidTest/uiQa','app/build/outputs/mapping/uiQaAndroidTest']:
  for p in files(R/rel):
   dest=E/'preexisting-test-output'/p.relative_to(R);dest.parent.mkdir(parents=True,exist_ok=True)
   shutil.copy2(p,dest);assert sha(dest)==sha(p)
   existing.append({'original':record(p),'retained':record(dest)})
 save('preexisting-test-outputs.json',existing)
 argv=['./gradlew','--offline','--no-daemon','-Dandroid.builder.sdkDownload=false',
       '-Pkotlin.compiler.execution.strategy=in-process','-PrcUiQaInstrumentation=true','-PrcUiQaRunner=physical',
       '-PrcOpenAiRuntimeBundle='+priorprov['runtime_bundles']['openai']['directory'],
       '-PrcCloudflareRuntimeBundle='+priorprov['runtime_bundles']['cloudflare']['directory'],
       ':app:assembleUiQaAndroidTest']
 provenance={'R':str(R),'source_commit':OBSERVER,'target_source_commit':APP,'library_commit':LIB,
  'observer_freeze':record(E/'observer-freeze.json'),'geometry':freeze['geometry'],
  'source_pin_sha256':sha(R/'third_party/native-ui/source.json'),'source_before':record(E/'source-before.json'),
  'library_source_count':len(pin['files']),'source_count':len(initial),'toolchains':record(E/'toolchains.json'),
  'runtime_bundles':priorprov['runtime_bundles'],'retained_app_dependencies':str(QA/'.tmp/qa-build-e4c20fb-20261124-recovery1/packet/resolved-model'),
  'retained_qa_packet_sha256':sha(QA/'.tmp/qa-build-e4c20fb-20261124-recovery1/packet-transfer.tar.gz'),
  'environment':{k:env.get(k) for k in ['JAVA_HOME','ANDROID_HOME','ANDROID_SDK_ROOT','ANDROID_NDK_HOME','GRADLE_USER_HOME','CARGO_TARGET_DIR','CARGO_NET_OFFLINE','TMPDIR','JAVA_TOOL_OPTIONS']},
  'effective_cargo_target':str(R/'app/build/native/phone-bridge'),'native_ui_build':str(R/'build/native-ui'/LIB),
  'argv':argv,'source_parent_commit':PARENT,'only_source_changes_vs_declared_parent':sorted(ALLOWED),'source_delta':record(E/'source-delta-vs-parent.json'),'device_actions':False,
  'requested_task_only':':app:assembleUiQaAndroidTest'}
 assert not (R/'app/build/native/phone-bridge').is_symlink()
 save('provenance-start.json',provenance)
 command={'argv':argv,'cwd':str(R),'started':now(),'log':str(E/'logs/observer-build.log')}
 save('build-command.json',command)
 terminal.update(state='OBSERVER_BUILD_RUNNING',build_started=True,command=command);status(terminal)
 print('START_OBSERVER '+json.dumps(command),flush=True)
 with Path(command['log']).open('xb') as f:
  proc=subprocess.run(argv,cwd=R,env=env,stdout=f,stderr=subprocess.STDOUT);f.flush();os.fsync(f.fileno())
 result=dict(command,finished=now(),exit_code=proc.returncode,log_sha256=sha(command['log']))
 save('build-result.json',result);terminal['build_result']=result
 final=source(R);save('source-after.json',final)
 after={p:record(p) for p in protected};save('protected-old-inputs-after.json',after)
 stable=final==initial and source(OLD)==baseline and source(QA)==qa_initial and {p:sha(LC/p) for p in pin['files']}==pin['files']
 protected_stable=after==protected
 save('preservation-check.json',{'source_unchanged':stable,'protected_old_inputs_unchanged':protected_stable,
  'old_protected_files':len(protected),'source_files':len(initial),'library_files':len(pin['files']),
  'comparison_scope':'All exact original protected paths; independent added files are not treated as changes to originals.'})
 assert stable and protected_stable
 terminal.update(source_unchanged=True,old_inputs_unchanged=True)
 if proc.returncode:raise RuntimeError('Gradle failed: '+str(proc.returncode))
 afterclasses=protected_classes(R)
 save('protected-compiled-classes-after.json',afterclasses)
 aftermetrics={n:h for n,h in afterclasses.items() if n.startswith('ControlPerfMetrics')}
 save('metrics-compiled-classes-after.json',aftermetrics)
 assert aftermetrics==beforemetrics
 save('compiled-metrics-preservation.json',{'before':record(E/'metrics-compiled-classes-before.json'),
  'after':record(E/'metrics-compiled-classes-after.json'),'metrics_classes_identical':True,'metrics_classes':len(aftermetrics),
  'metrics_source_sha256':final[METRICS_SOURCE],'intentional_PerfTest_changes_permitted':True,
  'changed_selected_classes':{n:{'parent_sha256':beforeclasses.get(n),'observer_sha256':afterclasses.get(n)} for n in sorted(set(beforeclasses)|set(afterclasses)) if beforeclasses.get(n)!=afterclasses.get(n)},
  'old_canonical_class_evidence_preserved_separately':protected_stable})
 apks=sorted((R/'app/build/outputs/apk/androidTest/uiQa').glob('*.apk'));assert len(apks)==1
 raw=apks[0];dst=E/'artifacts/control-usb-observer-gradle.apk';shutil.copy2(raw,dst);assert sha(raw)==sha(dst)
 terminal['raw_apk']=record(raw);terminal['retained_raw_apk']=record(dst)
 save('raw-apk.json',{'raw':record(raw),'retained':record(dst),'source_commit':OBSERVER,
 'target_source_commit':APP,'library_commit':LIB,'runner':'physical','geometry':freeze['geometry']})
 print('RAW_APK '+json.dumps(terminal['raw_apk']),flush=True)
 bt=Path(env['ANDROID_HOME'])/'build-tools/37.0.0'
 for name,args in [('manifest',[str(bt/'aapt2'),'dump','xmltree',str(dst),'--file','AndroidManifest.xml']),
                   ('badging',[str(bt/'aapt2'),'dump','badging',str(dst)]),
                   ('raw-signature',[str(bt/'apksigner'),'verify','--verbose','--print-certs',str(dst)])]:
  with (E/'logs'/(name+'.txt')).open('xb') as f:r=subprocess.run(args,env=env,stdout=f,stderr=subprocess.STDOUT)
  save(name+'-result.json',{'argv':args,'exit_code':r.returncode,'output':record(E/'logs'/(name+'.txt'))})
  if name!='raw-signature':assert r.returncode==0
 manifest=(E/'logs/manifest.txt').read_text()
 assert 'dev.aicore.app.phone.qa.ControlPhysicalRunner' in manifest
 assert 'app.smallthingz.control.uiqa.cloud.test' in manifest and 'app.smallthingz.control.uiqa.cloud"' in manifest
 assert 'dev.aicore.app.phone.qa.ControlPrivateDisplayRunner' not in manifest
 capture=[]
 for rel in ['app/build/outputs/mapping/uiQaAndroidTest','app/build/intermediates/merged_manifests/uiQaAndroidTest']:
  for p in files(R/rel):
   dest=E/'packet'/p.relative_to(R);dest.parent.mkdir(parents=True,exist_ok=True);packed=dest.with_suffix(dest.suffix+'.gz')
   with p.open('rb') as src,packed.open('xb') as f:
    with gzip.GzipFile(filename='',fileobj=f,mode='wb',mtime=0) as z:shutil.copyfileobj(src,z)
   with gzip.open(packed,'rb') as f:assert hashlib.sha256(f.read()).hexdigest()==sha(p)
   capture.append({'original':record(p),'compressed':record(packed)})
 save('raw-capture-manifest.json',capture)
 provenance.update(finished=now(),build_result=result,source_after=record(E/'source-after.json'),
  source_unchanged=True,old_inputs_unchanged=True,raw_apk=record(dst),
  metrics_compiled_classes_unchanged=True,old_canonical_compiled_evidence_unchanged=True,signing_state='CLOUD_52E_SIGNING_PENDING')
 save('provenance.json',provenance)
 terminal.update(state='OBSERVER_BUILD_COMPLETE_SIGNING_PENDING',exit_code=0,metrics_compiled_classes_unchanged=True,old_canonical_compiled_evidence_unchanged=True)
except BaseException as e:
 terminal.update(state='FAILED_PRESERVED',exit_code=1,error_type=type(e).__name__,error=str(e))
 with (E/'driver-error.log').open('x') as f:traceback.print_exc(file=f)
finally:
 terminal['finished']=now();save('terminal.json',terminal);status(terminal)
 print(json.dumps(terminal),flush=True)
sys.exit(terminal['exit_code'])

