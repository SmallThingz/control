import datetime,gzip,hashlib,json,os,shutil,subprocess,sys,traceback,xml.etree.ElementTree as ET
from pathlib import Path
R=Path('/mnt/downloads/dev/ai/control/.worktree/segmented-spacing-qa-rd')
Q=R/'.tmp/qa-build-segmented-spacing-20261125'
E=R/'.tmp/release-build-segmented-spacing-20261125'
OLD=Path('/mnt/downloads/dev/ai/control/.worktree/plugin-final-rd')
PRIOR=Path('/mnt/downloads/dev/ai/control/.worktree/onboarding-final-rd')
APP='01be3f8e1f87b9a7668b64a2ab84df34ff406583'
LIB='d3aced695a49d193f32edfb9abb21236c5147bfc'
GH=R/'.tmp/gradle-home'
L=GH/'caches/rc-kotlin-ui'/LIB
os.umask(0o077)
for name in ('logs','scratch','preexisting-release','packet','artifacts'):(E/name).mkdir()
env=os.environ.copy();env.pop('CARGO_TARGET_DIR',None)
env.update(JAVA_HOME='/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2',ANDROID_HOME='/home/a/.android/sdk',ANDROID_SDK_ROOT='/home/a/.android/sdk',ANDROID_NDK_HOME='/home/a/.android/sdk/ndk/29.0.14206865',GRADLE_USER_HOME=str(GH),CARGO_NET_OFFLINE='true',PYTHONDONTWRITEBYTECODE='1',TMPDIR=str(E/'scratch'),TMP=str(E/'scratch'),TEMP=str(E/'scratch'),JAVA_TOOL_OPTIONS='-Djava.io.tmpdir='+str(E/'scratch'))
env['PATH']=env['JAVA_HOME']+'/bin:/home/a/.rustup/toolchains/stable-x86_64-unknown-linux-gnu/bin:'+env['PATH']
def now():return datetime.datetime.now(datetime.timezone.utc).isoformat()
def sha(p):
 h=hashlib.sha256()
 with Path(p).open('rb') as f:
  for b in iter(lambda:f.read(1024*1024),b''):h.update(b)
 return h.hexdigest()
def measure(p):
 p=Path(p);a=p.stat();key=(a.st_dev,a.st_ino,a.st_size,a.st_mtime_ns,a.st_ctime_ns);h=sha(p);b=p.stat()
 assert key==(b.st_dev,b.st_ino,b.st_size,b.st_mtime_ns,b.st_ctime_ns),str(p)
 return {'path':str(p),'bytes':b.st_size,'sha256':h,'stable':True}
def save(name,obj):
 p=E/name;p.parent.mkdir(parents=True,exist_ok=True)
 with p.open('x') as f:json.dump(obj,f,sort_keys=True,indent=2);f.write('\n');f.flush();os.fsync(f.fileno())
 p.chmod(0o400)
def status(obj):
 p=E/'current-status.next'
 with p.open('x') as f:json.dump(obj,f,indent=2);f.write('\n');f.flush();os.fsync(f.fileno())
 os.replace(p,E/'current-status.json')
def git(*args):return subprocess.check_output(['git','--no-optional-locks',*args],cwd=R,env=env,text=True).strip()
def sources():return {p:sha(R/p) for p in git('ls-files','-z').split('\0') if p}
def copy(src,dst,compress=False):
 before=measure(src);dst.parent.mkdir(parents=True,exist_ok=True)
 with Path(src).open('rb') as inp,dst.open('xb') as out:
  if compress:
   with gzip.GzipFile(filename='',fileobj=out,mode='wb',mtime=0) as z:shutil.copyfileobj(inp,z,1024*1024)
  else:shutil.copyfileobj(inp,out,1024*1024)
  out.flush();os.fsync(out.fileno())
 assert measure(src)==before
 dst.chmod(0o400);after=measure(dst)
 if not compress:assert before['sha256']==after['sha256']
 else:
  with gzip.open(dst,'rb') as f:assert hashlib.sha256(f.read()).hexdigest()==before['sha256']
 return {'original_path':str(src),'original_bytes':before['bytes'],'original_sha256':before['sha256'],'stored_path':str(dst),'bytes':after['bytes'],'sha256':after['sha256'],'compression':'gzip-mtime-0' if compress else None,'source_unchanged_after_copy':True}
def assert_sources():
 assert git('rev-parse','HEAD')==APP and git('status','--porcelain','--untracked-files=no')==''
 assert sources()==initial and all(sha(L/p)==v for p,v in pin['files'].items())
def check_protected():assert all(sha(Path(p))==h for p,h in protected.items())
terminal={'R':str(R),'source_commit':APP,'library_commit':LIB,'started':now(),'deployed':False,'state':'PREFLIGHT','results':[]}
try:
 status(terminal)
 qa_terminal=json.loads((Q/'terminal.json').read_text());assert qa_terminal['state']=='QA_BUILD_COMPLETE_CAPTURE_SIGNING_PENDING' and qa_terminal['exit_code']==0 and qa_terminal['source_unchanged']
 snapshot=json.loads((Q/'packet/snapshot.json').read_text());assert not snapshot['blockers'] and snapshot['source_commit']==APP and snapshot['library_commit']==LIB
 assert git('rev-parse','HEAD')==APP and git('status','--porcelain','--untracked-files=no')==''
 initial=sources();assert initial==json.loads((Q/'source-hashes.json').read_text())==json.loads((Q/'source-hashes-end.json').read_text())
 pin=json.loads((R/'third_party/native-ui/source.json').read_text());assert pin['base_commit']==LIB
 assert all(sha(L/p)==v for p,v in pin['files'].items())
 assert sha(R/'third_party/native-ui/source.json')=='16011e05fec174469226d2955b65cdc1e0af19dcd5ab641d385ca47a110ed7fc'
 assert not (R/'app/build/native/phone-bridge').is_symlink() and (R/'app/build/native/phone-bridge').resolve().is_relative_to(R)
 save('source-before.json',initial);save('library-source-hashes.json',pin['files'])
 gate={'authority':'Root user explicitly authorized required production release after completed QA, current thread 2026-11-25','build_only':True,'source_commit':APP,'library_commit':LIB,'device_or_runtime_acceptance':False,'production_acceptance':False,'deployed':False,'qa_result':measure(Q/'qa-result.json'),'jvm_summary':measure(Q/'jvm-summary.json')}
 save('root-runtime-gate.json',gate)
 transfer=json.loads((Q/'packet-transfer-receipt.json').read_text())
 assert transfer['source_commit']==APP and transfer['library_commit']==LIB
 assert sha(Q/'packet-transfer.tar.gz')==transfer['sha256']
 assert sha(Q/'packet/snapshot.json')==transfer['snapshot_sha256']
 assert sha(Q/'packet/transfer-manifest.json')==transfer['raw_transfer_manifest_sha256']
 protected={str(Q/'packet'/n):row['sha256'] for n,row in json.loads((Q/'packet/transfer-manifest.json').read_text())['files'].items()}
 for p in [Q/'packet/transfer-manifest.json',Q/'packet-transfer.tar.gz',R/'app/build/outputs/apk/uiQa/app-uiQa-unsigned.apk',R/'app/build/outputs/mapping/uiQa/mapping.txt',R/'app/build/outputs/mapping/uiQa/configuration.txt']:protected[str(p)]=sha(p)
 old_signed=OLD/'.tmp/artifacts/release-67361ac/control-arm64-v8a.apk';assert sha(old_signed)=='d9ed757dc6097fb1773cde825a2f3d852b50e7c7b2f0e767caf01caa83bc3da7';protected[str(old_signed)]=sha(old_signed)
 protected.update({p:row['sha256'] for p,row in json.loads((Q/'protected-old-inputs-after.json').read_text()).items()})
 proof=json.loads((Q/'packet/resolved-model/final-shared-jar-proof.json').read_text())
 for row in proof['model_files'].values():protected[row['path']]=row['sha256']
 for row in proof['runtime_jars']:protected[row['final_runtime_jar_path']]=row['actual_sha256']
 row=proof['native_ui_project_runtime']['observed_runtime_jar'];protected[row['path']]=row['sha256']
 for row in json.loads((Q/'packet/app-test-models-classes.tar.gz.members.json').read_text()).values():protected[row['path']]=row['sha256']
 prior_signed=PRIOR/'.tmp/release-build-1070763-20261124/artifacts/control-arm64-v8a.apk'
 assert sha(prior_signed)=='c8febafa695a0a1de2e1717908cdc81a5c116019044c85b01c88251586270ad1';protected[str(prior_signed)]=sha(prior_signed)
 check_protected();save('protected-inputs.json',protected)
 previous=[]
 for folder in [R/'app/build/outputs/apk/release',R/'app/build/outputs/mapping/release',R/'app/build/intermediates/lint_report_lint_model/release/generateReleaseLintReportModel']:
  if folder.exists():previous.extend(p for p in folder.rglob('*') if p.is_file())
 previous.extend(p for p in (R/'app/build/reports').glob('lint-results-release.*') if p.is_file())
 archive={}
 for p in sorted(set(previous)):
  assert not p.is_symlink()
  rel=p.relative_to(R);row=copy(p,E/'preexisting-release'/rel);old=PRIOR/rel
  row['matching_retained_old_worktree_path']=str(old) if old.is_file() and sha(old)==row['original_sha256'] else None
  archive[rel.as_posix()]=row
 save('preexisting-release-manifest.json',archive)
 tools=json.loads((Q/'toolchains.json').read_text())
 for v in tools.values():
  if isinstance(v,dict) and 'path' in v and 'sha256' in v:assert sha(Path(v['path']))==v['sha256']
 save('toolchains.json',tools)
 bundles=json.loads((Q/'provenance-start.json').read_text())['runtime_bundles']
 for b in bundles.values():assert sha(Path(b['directory'])/b['file'])==b['sha256']
 provenance={'R':str(R),'source_commit':APP,'library_commit':LIB,'started':terminal['started'],'source_files':len(initial),'library_files':len(pin['files']),'source_before_sha256':sha(E/'source-before.json'),'source_pin_sha256':sha(R/'third_party/native-ui/source.json'),'runtime_bundles':bundles,'qa_packet':str(Q/'packet'),'qa_snapshot_sha256':sha(Q/'packet/snapshot.json'),'toolchains_sha256':sha(E/'toolchains.json'),'preexisting_release_manifest_sha256':sha(E/'preexisting-release-manifest.json'),'root_runtime_gate_sha256':sha(E/'root-runtime-gate.json'),'environment':{k:env.get(k) for k in ['JAVA_HOME','ANDROID_HOME','ANDROID_SDK_ROOT','ANDROID_NDK_HOME','GRADLE_USER_HOME','CARGO_TARGET_DIR','CARGO_NET_OFFLINE','TMPDIR','JAVA_TOOL_OPTIONS']},'effective_cargo_target':str(R/'app/build/native/phone-bridge'),'production_acceptance':False,'deployed':False}
 provenance.update(qa_directory=str(Q),combined_jvm_summary=str(Q/'jvm-summary.json'),source_parent='e99027b893339fa7bf0bca0d1e8f4221b2294be9',no_device_acceptance=True,prior_outputs_historical_only=True)
 save('provenance-start.json',provenance)
 argv=['./gradlew','--offline','--no-daemon','-Dandroid.builder.sdkDownload=false','-Pkotlin.compiler.execution.strategy=in-process','-PrcOpenAiRuntimeBundle='+bundles['openai']['directory'],'-PrcCloudflareRuntimeBundle='+bundles['cloudflare']['directory'],':app:lintRelease',':app:assembleRelease']
 rec={'name':'release','argv':argv,'cwd':str(R),'source_commit':APP,'library_commit':LIB,'started':now(),'log':str(E/'logs/release.log')}
 save('release-command.json',rec);status(dict(rec,state='RUNNING'));print('START release',flush=True)
 with Path(rec['log']).open('xb') as log:
  proc=subprocess.run(argv,cwd=R,env=env,stdout=log,stderr=subprocess.STDOUT);log.flush();os.fsync(log.fileno())
 rec.update(exit_code=proc.returncode,finished=now(),log_sha256=sha(Path(rec['log'])));save('release-result.json',rec);terminal['results'].append(rec);print('END release exit='+str(proc.returncode),flush=True)
 if proc.returncode:raise RuntimeError('release_build_failed:'+str(proc.returncode))
 assert_sources();check_protected();save('source-after.json',sources())
 counts={}
 for x in ET.parse(R/'app/build/reports/lint-results-release.xml').getroot().findall('issue'):counts[x.get('severity')]=counts.get(x.get('severity'),0)+1
 save('lint-summary.json',counts);assert not counts.get('Error',0) and not counts.get('Fatal',0)
 packet={}
 for src,name in [(R/'app/build/outputs/mapping/release/mapping.txt','mapping.txt.gz'),(R/'app/build/outputs/mapping/release/configuration.txt','configuration.txt.gz'),(R/'app/build/reports/lint-results-release.xml','lint-results-release.xml.gz'),(E/'logs/release.log','release.log.gz')]:packet[name]=copy(src,E/'packet'/name,True)
 apk=measure(R/'app/build/outputs/apk/release/app-release-unsigned.apk')
 provenance.update(finished=now(),source_after_sha256=sha(E/'source-after.json'),source_unchanged=True,protected_qa_and_original_release_unchanged=True,results=terminal['results'],unsigned_apk=apk,packet=packet)
 save('provenance.json',provenance);terminal.update(state='RELEASE_BUILD_COMPLETE_SIGNING_PENDING',exit_code=0,source_unchanged=True,unsigned_apk=apk,lint=counts)
except BaseException as error:
 terminal.update(state='FAILED_PRESERVED',exit_code=1,error_type=type(error).__name__,error=str(error))
 with (E/'driver-error.log').open('x') as f:traceback.print_exc(file=f)
finally:
 terminal['finished']=now();save('terminal.json',terminal);status(terminal);print(json.dumps(terminal,sort_keys=True),flush=True)
sys.exit(terminal['exit_code'])
