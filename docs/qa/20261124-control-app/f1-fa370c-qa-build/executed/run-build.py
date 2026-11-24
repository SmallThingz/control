import datetime,hashlib,json,os,shutil,subprocess,sys,traceback
from pathlib import Path
R=Path('/mnt/downloads/dev/ai/control/.worktree/f1-icon-density-qa-rd')
OLD=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd')
E=R/'.tmp/qa-build-f1-icon-density-20261124'
APP='fa370c215c4c441ea05ada59a601b2ed08c8e484'
PARENT='e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIB='a0e6cc74e6a5b16e4a4717e614d08aadab02ba88'
OLD_LIB='e17bec64e38a2d4f1758f993dc1199a57b321a1a'
GH=Path('/mnt/downloads/dev/ai/control/.worktree/plugin-final-rd/.tmp/gradle-home')
LC=GH/'caches/rc-kotlin-ui'/LIB
OLD_LC=GH/'caches/rc-kotlin-ui'/OLD_LIB
OLD_E=OLD/'.tmp/qa-build-e4c20fb-20261124-recovery1'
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
 'selected_observer_sha256':'9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f',
 'selected_observer_source_commit':'adffb568dc02518e9e5538bf7fd04a9063756d4e','new_observer_requested':False}
try:
 status(terminal)
 assert git('rev-parse','HEAD')==APP and git('rev-parse','HEAD^')==PARENT
 assert not git('status','--porcelain','--untracked-files=no')
 assert git('diff','--name-only',PARENT,APP).splitlines()==['third_party/native-ui/source.json']
 initial=sources(R);old_initial=sources(OLD)
 assert initial.keys()==old_initial.keys()
 assert [p for p in initial if initial[p]!=old_initial[p]]==['third_party/native-ui/source.json']
 save('source-hashes.json',initial)
 pin=json.loads((R/'third_party/native-ui/source.json').read_text())
 assert pin['base_commit']==LIB and len(pin['files'])==925
 assert sha(R/'third_party/native-ui/source.json')=='f174d9df28b7cc5006d2358b6cb95c776b3e869350946c0b6755632cd5acd7e4'
 assert {p:sha(LC/p) for p in pin['files']}==pin['files']
 oldpin=json.loads((OLD/'third_party/native-ui/source.json').read_text())
 assert {p:sha(OLD_LC/p) for p in oldpin['files']}==oldpin['files']
 save('library-source-hashes.json',pin['files'])
 save('source-delta.json',{'parent_commit':PARENT,'source_commit':APP,'control_changed':['third_party/native-ui/source.json'],
  'library_parent':OLD_LIB,'library_commit':LIB,'changed_library_paths':{p:{'old':oldpin['files'].get(p),'new':h} for p,h in pin['files'].items() if h!=oldpin['files'].get(p)},
  'removed_library_paths':sorted(set(oldpin['files'])-set(pin['files']))})
 save('pin-preparer-verification.json',{'stdout':read(['python3','-B','scripts/prepare-native-ui.py',str(LC)]),'cache':str(LC),'all925_source_hashes_verified':True})
 host=LC/'docs/qa/e17-icon-density-guard-host-result.json';assert sha(host)=='bee26adaeb8c07408677bb4bc6eaeef8e512386790ec5f3012f9f24439138e58'
 hd=json.loads(host.read_text());assert hd['all_controls_passed']
 save('retained-changed-library-host-tests.json',{'original':rec(host),'result':hd,'rerun':False,'limits':'Host method doubles only; no Android behavior or performance qualification.'})
 oldprov=json.loads((OLD_E/'provenance.json').read_text());bundles=oldprov['runtime_bundles']
 for b in bundles.values():assert sha(Path(b['directory'])/b['file'])==b['sha256']
 toolchain=json.loads((OLD_E/'toolchains.json').read_text())
 for k,v in toolchain.items():
  if isinstance(v,dict) and 'path' in v and 'sha256' in v:assert sha(v['path'])==v['sha256'],k
 save('toolchains.json',toolchain)
 protected_paths=[]
 for p in [OLD/'app/build/outputs',OLD_E/'packet',OLD/'.tmp/qa-build-e4c20fb-20261124/failure-packet',
  Path('/mnt/downloads/dev/ai/control/.worktree/usb-lookup-observer-rd/.tmp/usb-lookup-observer-20261124/artifacts')]:protected_paths+=files(p)
 protected={str(p):rec(p) for p in sorted(set(protected_paths))};save('protected-old-inputs-before.json',protected)
 oldjvm=json.loads((OLD_E/'retained-jvm-results.json').read_text())
 save('historical-jvm-reference.json',{'historical_source_commit':PARENT,'historical_library_commit':OLD_LIB,
  'original_receipt':rec(OLD_E/'retained-jvm-results.json'),'historical_summary':oldjvm['summary'],
  'new_candidate_jvm_result':False,'rerun':False,'reason':'Pin-only target; changed bind method has retained6positive+4mutant checks. Full unrelated suites not requested.'})
 assert not (R/'app/build/native/phone-bridge').is_symlink()
 argv=['./gradlew','--offline','--no-daemon','-Dandroid.builder.sdkDownload=false',
  '-Pkotlin.compiler.execution.strategy=in-process','-PrcUiQaInstrumentation=true','-PrcUiQaRunner=physical',
  '-PrcOpenAiRuntimeBundle='+bundles['openai']['directory'],'-PrcCloudflareRuntimeBundle='+bundles['cloudflare']['directory'],
  ':app:generateUiQaLintReportModel',':app:generateUiQaAndroidTestLintModel',':app:compileUiQaAndroidTestJavaWithJavac',':app:assembleUiQa']
 provenance={'R':str(R),'E':str(E),'source_commit':APP,'parent_commit':PARENT,'library_commit':LIB,
  'library_directory':str(LC),'source_pin_sha256':sha(R/'third_party/native-ui/source.json'),'source_before':rec(E/'source-hashes.json'),
  'source_files':len(initial),'library_files':len(pin['files']),'runtime_bundles':bundles,'toolchains':rec(E/'toolchains.json'),
  'environment':{k:env.get(k) for k in ['JAVA_HOME','ANDROID_HOME','ANDROID_NDK_HOME','GRADLE_USER_HOME','CARGO_TARGET_DIR','CARGO_NET_OFFLINE','TMPDIR','JAVA_TOOL_OPTIONS']},
  'effective_cargo_target':str(R/'app/build/native/phone-bridge'),'argv':argv,'new_observer_requested':False,
  'candidate_test_classes_are_selected_observer':False,'full_jvm_or_lint_suite_requested':False,'release_requested':False,'device_actions':False}
 save('provenance-start.json',provenance)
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
