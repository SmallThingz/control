import datetime,hashlib,json,os,shutil,subprocess,sys,traceback
from pathlib import Path
R=Path('/mnt/downloads/dev/ai/control/.worktree/outline-coherence-qa-rd')
OLD=Path('/mnt/downloads/dev/ai/control/.worktree/srgb-channel-qa-rd')
E=R/'.tmp/qa-build-outline-coherence-20261125'
APP='c73aef34ddfb4e1be5cac5e36cd4a0a62b79460f'
PARENT='7530138778fd37429fe5d9f00834b32426edfd2e'
LIB='40b5aaf710af213eee30a5b2da619ee18d1e5da7'
OLD_LIB='7e4b0c382d255d4251e60c81306c35a2eeb1977d'
GH=R/'.tmp/gradle-home'
LC=GH/'caches/rc-kotlin-ui'/LIB
OLD_LC=OLD/'.tmp/gradle-home/caches/rc-kotlin-ui'/OLD_LIB
OLD_E=OLD/'.tmp/qa-build-srgb-channel-20261125'
os.umask(0o077)
for n in ['logs','scratch','artifacts','packet']:(E/n).mkdir(mode=0o700)
env=os.environ.copy();env.pop('CARGO_TARGET_DIR',None)
env.update(JAVA_HOME='/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2',ANDROID_HOME='/home/a/.android/sdk',
 ANDROID_SDK_ROOT='/home/a/.android/sdk',ANDROID_NDK_HOME='/home/a/.android/sdk/ndk/29.0.14206865',
 GRADLE_USER_HOME=str(GH),CARGO_NET_OFFLINE='true',PYTHONDONTWRITEBYTECODE='1',TMPDIR=str(E/'scratch'),
 TMP=str(E/'scratch'),TEMP=str(E/'scratch'),JAVA_TOOL_OPTIONS='-Djava.io.tmpdir='+str(E/'scratch'))
env['PATH']=env['JAVA_HOME']+'/bin:/home/a/.rustup/toolchains/stable-x86_64-unknown-linux-gnu/bin:'+env['PATH']
def now():return datetime.datetime.now(datetime.timezone.utc).isoformat()
def sha(p):
 with Path(p).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def rec(p):
 p=Path(p);a=p.stat();h=sha(p);b=p.stat();assert (a.st_ino,a.st_size,a.st_mtime_ns)==(b.st_ino,b.st_size,b.st_mtime_ns)
 return {'path':str(p),'bytes':a.st_size,'sha256':h,'stable_during_hash':True}
def save(n,d):
 p=E/n
 with p.open('x') as f:json.dump(d,f,indent=2,sort_keys=True);f.write('\n');f.flush();os.fsync(f.fileno())
 p.chmod(0o400)
def status(d):
 p=E/'current-status.next'
 with p.open('x') as f:json.dump(d,f,indent=2);f.write('\n');f.flush();os.fsync(f.fileno())
 os.replace(p,E/'current-status.json')
def read(args,root=R):return subprocess.check_output(args,cwd=root,env=env,text=True,stderr=subprocess.STDOUT).strip()
def git(*args,root=R):return read(['git','--no-optional-locks',*args],root)
def sources(root):return {p:sha(root/p) for p in git('ls-files','-z',root=root).split('\0') if p}
def files(root):return sorted(p for p in root.rglob('*') if p.is_file()) if root.exists() else []
terminal={'R':str(R),'E':str(E),'source_commit':APP,'library_commit':LIB,'parent_commit':PARENT,
 'started':now(),'state':'PREFLIGHT','build_started':False,'release_started':False,'device_actions':False,
 'selected_observer_sha256':'06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c',
 'selected_observer_source_commit':'3d8c0c57e83ab33636f6cac4164e55d814f6aa90','new_observer_requested':False}
try:
 status(terminal)
 assert git('rev-parse','HEAD')==APP and git('rev-parse','HEAD^')==PARENT
 assert not git('status','--porcelain','--untracked-files=no')
 freeze=json.loads((E/'source-freeze.json').read_text());assert freeze['source_commit']==APP
 assert git('diff','--name-only',PARENT,APP).splitlines()==list(freeze['changed_paths'])
 initial=sources(R);old_initial=sources(OLD)
 assert {p:initial[p] for p in initial if initial[p]!=old_initial.get(p)}==freeze['changed_paths']
 assert not set(old_initial)-set(initial)
 save('source-hashes.json',initial)
 pin=json.loads((R/'third_party/native-ui/source.json').read_text())
 assert pin['base_commit']==LIB and len(pin['files'])==929
 assert sha(R/'third_party/native-ui/source.json')=='f212c9de5d90d76d31211f801a3ff242070d7d1c4b69781831b030f86ae38d2f'
 assert {p:sha(LC/p) for p in pin['files']}==pin['files']
 oldpin=json.loads((OLD/'third_party/native-ui/source.json').read_text())
 assert {p:sha(OLD_LC/p) for p in oldpin['files']}==oldpin['files']
 assert len(oldpin['files'])==928
 assert {p:{'old':oldpin['files'][p],'new':h} for p,h in pin['files'].items() if p in oldpin['files'] and h!=oldpin['files'][p]}==freeze['library_changed_paths']
 assert {p:h for p,h in pin['files'].items() if p not in oldpin['files']}==freeze['library_added_paths']
 assert not set(oldpin['files'])-set(pin['files'])
 save('library-source-hashes.json',pin['files'])
 save('source-delta.json',{'parent_commit':PARENT,'source_commit':APP,'control_changed':freeze['changed_paths'],'integration_inputs':freeze.get('integration_inputs',[]),'library_commit':LIB,'library_unchanged':False,'library_changed_paths':freeze['library_changed_paths'],'native_build_module_inputs_changed':False})
 save('pin-preparer-verification.json',{'stdout':read(['python3','-B','scripts/prepare-native-ui.py',str(LC)]),'cache':str(LC),'all929_source_hashes_verified':True})
 host=LC/'docs/qa/outline-cache-coherence-20261125/host-01/result.json'
 assert sha(host)=='2b078f256e280c817e3ef1f02d7f44aa7d20781f01a55e569bcb9852c53addbf'
 hd=json.loads(host.read_text());assert hd['status']=='PASS' and hd['source_unchanged']
 assert hd['source']['sha256']==sha(LC/'src/main/kotlin/smallthingz/ui/components/NativeMaterialButtonView.kt')
 assert [(x['name'],x['compile_exit'],x['run_exit']) for x in hd['results']]==[('candidate',0,0),('parent',0,1),('clear_after_callback_mutant',0,1)]
 compiled=LC/'docs/qa/outline-cache-coherence-20261125/compile-01/result.json'
 assert sha(compiled)=='3af7c4d2a27c7d6489bf350322df4a9c1019dd5b68c220ad5cff041c67d0fb0f'
 save('retained-library-host-tests.json',{'original':rec(host),'result':hd,'selected_compile_receipt':rec(compiled),'rerun':False,'limits':'Retained corrected 15-case/70-assertion host evidence and historical API compile only. Original 32+6 evidence remains historical. No mounted fixture build or Android execution in this pipeline.'})
 oldprov=json.loads((OLD_E/'provenance.json').read_text());bundles=oldprov['runtime_bundles']
 for b in bundles.values():assert sha(Path(b['directory'])/b['file'])==b['sha256']
 toolchain=json.loads((OLD_E/'toolchains.json').read_text())
 for k,v in toolchain.items():
  if isinstance(v,dict) and 'path' in v and 'sha256' in v:assert sha(v['path'])==v['sha256'],k
 save('toolchains.json',toolchain)
 protected_paths=[]
 for p in [OLD/'app/build/outputs',OLD_E/'packet',OLD_E/'artifacts',OLD_E/'signing',OLD/'.tmp/release-build-srgb-channel-20261125/artifacts',
  Path('/mnt/downloads/dev/ai/control/.worktree/usb-composite-observer-rd/.tmp/usb-composite-observer-20261124/artifacts')]:protected_paths+=files(p)
 protected={str(p):rec(p) for p in sorted(set(protected_paths))};save('protected-old-inputs-before.json',protected)
 save('historical-jvm-reference.json',{'historical_source_commit':PARENT,'historical_library_commit':OLD_LIB,'original_receipt':rec(OLD_E/'jvm-summary.json'),'new_candidate_jvm_result':False,'note':'Historical753/d3e8 receipt is not candidate validation; new focused combined JVM invocation follows.'})
 assert not (R/'app/build/native/phone-bridge').is_symlink()
 argv=['./gradlew','--offline','--no-daemon','-Dandroid.builder.sdkDownload=false',
  '-Pkotlin.compiler.execution.strategy=in-process','-PrcUiQaInstrumentation=true','-PrcUiQaRunner=physical',
  '-PrcOpenAiRuntimeBundle='+bundles['openai']['directory'],'-PrcCloudflareRuntimeBundle='+bundles['cloudflare']['directory'],
  ':app:lintUiQa',':app:generateUiQaLintReportModel',':app:generateUiQaAndroidTestLintModel',':app:compileUiQaAndroidTestJavaWithJavac',':app:assembleUiQa']
 provenance={'R':str(R),'E':str(E),'source_commit':APP,'parent_commit':PARENT,'library_commit':LIB,
  'library_directory':str(LC),'source_pin_sha256':sha(R/'third_party/native-ui/source.json'),'source_before':rec(E/'source-hashes.json'),
  'source_files':len(initial),'library_files':len(pin['files']),'runtime_bundles':bundles,'toolchains':rec(E/'toolchains.json'),
  'environment':{k:env.get(k) for k in ['JAVA_HOME','ANDROID_HOME','ANDROID_NDK_HOME','GRADLE_USER_HOME','CARGO_TARGET_DIR','CARGO_NET_OFFLINE','TMPDIR','JAVA_TOOL_OPTIONS']},
  'effective_cargo_target':str(R/'app/build/native/phone-bridge'),'argv':argv,'new_observer_requested':False,
  'candidate_test_classes_are_selected_observer':False,'focused_combined_jvm_requested':True,'lint_uiqa_requested':True,'release_requested':True,'device_actions':False}
 save('provenance-start.json',provenance)
 # Focused Settings JVM checks; unchanged native/Rust and unrelated lifecycle suites are not rerun.
 import xml.etree.ElementTree as ET,fnmatch
 filters=['dev.aicore.app.phone.PhoneSettings*','dev.aicore.app.phone.AppControlSettingsVisitTest','dev.aicore.app.phone.ControlSettingsImportTest']
 jargv=argv[:next(i for i,v in enumerate(argv) if v.startswith(':app:'))]+[':app:testUiQaUnitTest']
 for pattern in filters:jargv+=['--tests',pattern]
 jc={'argv':jargv,'cwd':str(R),'source_commit':APP,'library_commit':LIB,'started':now(),'log':str(E/'logs/jvm.log')}
 save('jvm-command.json',jc);terminal.update(state='JVM_RUNNING',build_started=True,command=jc);status(terminal);print('START_JVM '+json.dumps(jc),flush=True)
 with Path(jc['log']).open('xb') as f:
  jrun=subprocess.run(jargv,cwd=R,env=env,stdout=f,stderr=subprocess.STDOUT);f.flush();os.fsync(f.fileno())
 jr=dict(jc,exit_code=jrun.returncode,finished=now(),log_sha256=sha(jc['log']));save('jvm-result.json',jr);terminal['jvm_result']=jr
 assert jrun.returncode==0,'Focused combined JVM failed; QA not dispatched'
 jdir=E/'jvm-results';jdir.mkdir();rows=[];totals={'tests':0,'failures':0,'errors':0,'skipped':0}
 for x in sorted((R/'app/build/test-results/testUiQaUnitTest').glob('TEST-*.xml')):
  root=ET.parse(x).getroot();name=root.attrib['name'];assert any(fnmatch.fnmatchcase(name,p) for p in filters),name
  assert name not in [r['suite'] for r in rows]
  dst=jdir/x.name
  with x.open('rb') as a,dst.open('xb') as b:shutil.copyfileobj(a,b)
  assert sha(x)==sha(dst);dst.chmod(0o400)
  row={'suite':name,'xml':rec(dst)}
  for k in totals:row[k]=int(root.attrib.get(k,0));totals[k]+=row[k]
  rows.append(row)
 required={'dev.aicore.app.phone.PhoneSettingsStatusTest','dev.aicore.app.phone.PhoneSettingsDraftTest','dev.aicore.app.phone.PhoneSettingsApplicationStateTest','dev.aicore.app.phone.AppControlSettingsVisitTest','dev.aicore.app.phone.ControlSettingsImportTest'}
 assert required<={r['suite'] for r in rows} and totals['tests']>0 and totals['failures']==totals['errors']==totals['skipped']==0
 assert next(r for r in rows if r['suite']=='dev.aicore.app.phone.PhoneSettingsStatusTest')['tests']==7
 assert totals['tests']==57
 save('jvm-summary.json',{'source_commit':APP,'library_commit':LIB,'filters':filters,'summary':totals,'suites':rows,'new_candidate_result':True})
 assert sources(R)==initial and {p:sha(LC/p) for p in pin['files']}==pin['files']
 provenance['jvm_result']=jr;provenance['jvm_summary']=rec(E/'jvm-summary.json')
 command={'argv':argv,'cwd':str(R),'source_commit':APP,'library_commit':LIB,'started':now(),'log':str(E/'logs/qa.log')}
 save('qa-command.json',command);terminal.update(state='QA_BUILD_RUNNING',build_started=True,command=command);status(terminal)
 print('START_QA '+json.dumps(command),flush=True)
 with Path(command['log']).open('xb') as f:
  result=subprocess.run(argv,cwd=R,env=env,stdout=f,stderr=subprocess.STDOUT);f.flush();os.fsync(f.fileno())
 qr=dict(command,exit_code=result.returncode,finished=now(),log_sha256=sha(command['log']));save('qa-result.json',qr);terminal['qa_result']=qr
 final=sources(R);save('source-hashes-end.json',final)
 after={p:rec(p) for p in protected};save('protected-old-inputs-after.json',after)
 stable=final==initial and sources(OLD)==old_initial and {p:sha(LC/p) for p in pin['files']}==pin['files'] and {p:sha(OLD_LC/p) for p in oldpin['files']}==oldpin['files']
 save('preservation-check.json',{'source_unchanged':stable,'old_inputs_unchanged':after==protected,'protected_old_files':len(protected),'source_files':len(initial),'library_files':len(pin['files'])})
 assert stable and after==protected
 terminal.update(source_unchanged=True,old_inputs_unchanged=True)
 assert result.returncode==0,'Gradle QA failed; original evidence preserved'
 raw=R/'app/build/outputs/apk/uiQa/app-uiQa-unsigned.apk';dst=E/'artifacts/control-uiqa-unsigned.apk'
 with raw.open('rb') as f,dst.open('xb') as out:shutil.copyfileobj(f,out)
 assert sha(raw)==sha(dst);dst.chmod(0o400);terminal['raw_apk']=rec(raw);terminal['retained_raw_apk']=rec(dst)
 save('raw-apk.json',{'source_commit':APP,'library_commit':LIB,'raw':rec(raw),'retained':rec(dst)})
 provenance.update(source_after=rec(E/'source-hashes-end.json'),source_unchanged=True,old_inputs_unchanged=True,qa_result=qr,finished=now(),raw_apk=rec(dst))
 save('provenance.json',provenance)
 terminal.update(state='QA_BUILD_COMPLETE_CAPTURE_SIGNING_PENDING',exit_code=0)
except BaseException as error:
 terminal.update(state='FAILED_PRESERVED',exit_code=1,error_type=type(error).__name__,error=str(error))
 with (E/'driver-error.log').open('x') as f:traceback.print_exc(file=f)
finally:
 terminal['finished']=now();save('terminal.json',terminal);status(terminal);print(json.dumps(terminal),flush=True)
sys.exit(terminal['exit_code'])
