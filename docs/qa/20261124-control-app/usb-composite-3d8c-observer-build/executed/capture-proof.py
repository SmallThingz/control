import datetime,gzip,hashlib,json,os,re,shutil,tarfile,zipfile,xml.etree.ElementTree as ET
from pathlib import Path
R=Path('/mnt/downloads/dev/ai/control/.worktree/usb-composite-observer-rd')
OLD=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd')
E=R/'.tmp/usb-composite-observer-20261124'
P=E/'proof-packet'
APP=json.loads((E/'observer-freeze.json').read_text())['observer_source_commit']
TARGET='e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIB='e17bec64e38a2d4f1758f993dc1199a57b321a1a'
def sha(p):
 with Path(p).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def rec(p):
 p=Path(p);a=p.stat();h=sha(p);b=p.stat()
 assert (a.st_ino,a.st_size,a.st_mtime_ns)==(b.st_ino,b.st_size,b.st_mtime_ns)
 return {'path':str(p),'bytes':a.st_size,'sha256':h,'stable_during_hash':True}
def write(p,d):
 with p.open('x') as f:json.dump(d,f,indent=2,sort_keys=True);f.write('\n')
def add(src,rel,compress=False):
 src=Path(src);before=rec(src);dst=P/rel;dst.parent.mkdir(parents=True,exist_ok=True)
 if compress:
  with src.open('rb') as f,dst.open('xb') as out:
   with gzip.GzipFile(filename='',fileobj=out,mode='wb',mtime=0) as z:shutil.copyfileobj(f,z)
  with gzip.open(dst,'rb') as f:assert hashlib.sha256(f.read()).hexdigest()==before['sha256']
 else:
  with src.open('rb') as f,dst.open('xb') as out:shutil.copyfileobj(f,out)
  assert sha(dst)==before['sha256']
 assert before==rec(src)
 captures.append({'original_path':str(src),'original_bytes':before['bytes'],'original_sha256':before['sha256'],
    'stored_path':str(dst.relative_to(P)),'stored_bytes':dst.stat().st_size,'stored_sha256':sha(dst),'compression':'gzip' if compress else None})
terminal=json.loads((E/'terminal.json').read_text())
assert terminal['exit_code']==0 and terminal['source_unchanged'] and terminal['old_inputs_unchanged']
assert terminal['source_commit']==APP and terminal['target_source_commit']==TARGET
assert terminal['metrics_compiled_classes_unchanged'] and terminal['old_canonical_compiled_evidence_unchanged']
P.mkdir(mode=0o700)
captures=[]
for n in ['setup-receipt.json','run-observer.py','host-controls-result.json','source-host-review.json','observer-source.bundle','source-before.json','source-after.json','library-source-hashes.json',
          'pin-preparer-verification.json','toolchains.json','protected-old-inputs-before.json','protected-old-inputs-after.json',
          'preexisting-test-outputs.json','provenance-start.json','build-command.json','build-result.json','preservation-check.json',
          'observer-freeze.json','source-import-receipt.json','protected-compiled-classes-before.json','protected-compiled-classes-after.json','compiled-metrics-preservation.json','metrics-compiled-classes-before.json','metrics-compiled-classes-after.json','source-delta-vs-parent.json','raw-apk.json','raw-capture-manifest.json','provenance.json','terminal.json','manifest-result.json','badging-result.json','raw-signature-result.json']:
 add(E/n,n)
for p in sorted((E/'logs').iterdir()):
 if p.is_file():add(p,'logs/'+p.name+'.gz',True)
for n in ['third_party/native-ui/source.json','app/qa-app-proguard-rules.pro','app/qa-test-proguard-rules.pro','app/build.gradle.kts','build.gradle.kts']:
 add(R/n,'source/'+n)
mapping=[]
for variant in ['uiQa','uiQaAndroidTest']:
 for n in ['mapping.txt','configuration.txt','seeds.txt','usage.txt']:
  p=R/'app/build/outputs/mapping'/variant/n
  if p.is_file():
   add(p,'mapping/'+variant+'/'+n+'.gz',True)
   mapping.append({'variant':variant,'file':n,**rec(p),'same_as_retained_qa':(OLD/p.relative_to(R)).is_file() and sha(OLD/p.relative_to(R))==sha(p)})
write(P/'mapping-observations.json',mapping)
testmap=R/'app/build/outputs/mapping/uiQaAndroidTest/mapping.txt'
map_ids=re.findall(r'^# pg_map_id: ([0-9a-f]+)$',testmap.read_text(),re.MULTILINE)
assert len(map_ids)==1
dexrows=[]
with zipfile.ZipFile(terminal['raw_apk']['path']) as apk:
 for name in apk.namelist():
  if re.fullmatch(r'classes[0-9]*\.dex',name):
   data=apk.read(name)
   ids=sorted(set(x.decode() for x in re.findall(rb'"pg-map-id":"([0-9a-f]+)"',data)))
   assert ids==map_ids,(name,ids,map_ids)
   dexrows.append({'entry':name,'bytes':len(data),'sha256':hashlib.sha256(data).hexdigest(),'pg_map_ids':ids})
assert dexrows
write(P/'dex-map-pairing.json',{'source_commit':APP,'target_source_commit':TARGET,'raw_apk':terminal['raw_apk'],
 'test_mapping':rec(testmap),'pg_map_id':map_ids[0],'dex_entries':dexrows,'all_dex_map_ids_match':True})
models={
 'app':'app/build/intermediates/lint_report_lint_model/uiQa/generateUiQaLintReportModel',
 'test':'app/build/intermediates/android_test_lint_model/uiQa/generateUiQaAndroidTestLintModel'}
modelobs=[];jarrows=[];members=[]
for label,rel in models.items():
 d=R/rel
 for name in ['module.xml','uiQa.xml','uiQa-artifact-dependencies.xml','uiQa-artifact-libraries.xml']:
  p=d/name;add(p,'models/'+label+'/'+name);members.append(p)
  old=OLD/rel/name
  modelobs.append({'model':label,'file':name,'observed':rec(p),'retained_original':rec(old),
    'byte_identical_to_retained_qa_model':sha(p)==sha(old),
    'origin':'Copied from successful e4 QA recovery; this assembly did not request model generation.',
    'module_paths_preserved_verbatim':True})
 dependencies=ET.parse(d/'uiQa-artifact-dependencies.xml').getroot()
 membership={}
 for section in list(dependencies):
  names=set(section.get('roots','').split(','))
  for node in section.iter():
   for key in ['name','library']:
    if node.get(key):names.add(node.get(key))
  membership[section.tag]=names
 libraries=ET.parse(d/'uiQa-artifact-libraries.xml').getroot()
 for lib in libraries.findall('library'):
  name=lib.get('name');sections=[k for k,names in membership.items() if name in names]
  if not sections:continue
  jars=lib.get('jars','')
  for path in jars.split(':') if jars else []:
   p=Path(path)
   row={'model':label,'library_name':name,'resolved_coordinate':lib.get('resolved'),
        'model_membership':sections,'provided':lib.get('provided'),'exact_model_path':path}
   if p.is_file():row.update(rec(p))
   else:row.update(missing_local=True)
   jarrows.append(row)
assert len(modelobs)==8 and all(r['byte_identical_to_retained_qa_model'] for r in modelobs)
assert not any(r.get('missing_local') for r in jarrows)
write(P/'model-origin.json',modelobs)
write(P/'observed-model-jar-hashes.json',jarrows)
projectjars=[]
for rel in ['build/native-ui/'+LIB+'/intermediates/runtime_library_classes_jar/release/bundleLibRuntimeToJarRelease/classes.jar',
            'build/native-ui/'+LIB+'/intermediates/compile_library_classes_jar/release/bundleLibCompileToJarRelease/classes.jar',
            'app/build/intermediates/compile_app_classes_jar/uiQa/bundleUiQaClassesToCompileJar/classes.jar']:
 p=R/rel
 if p.is_file():
  old=OLD/rel
  projectjars.append({'current':rec(p),'retained':rec(old) if old.is_file() else None,
    'same_hash_as_retained':old.is_file() and sha(old)==sha(p)})
write(P/'project-jar-observations.json',projectjars)
classdir=R/'app/build/intermediates/javac/uiQaAndroidTest/compileUiQaAndroidTestJavaWithJavac/classes'
classes=sorted(classdir.rglob('*.class'));assert classes
assert any(p.name=='ControlPhysicalPerfTest.class' for p in classes)
write(P/'compiled-class-inventory.json',[dict(rec(p),member_name=str(p.relative_to(R))) for p in classes])
assert any(p.name=='ControlNormalAppResumeTest.class' for p in classes)
members+=classes
archive=P/'compiled-models.tar.gz'
memberrows=[]
with archive.open('xb') as out:
 with gzip.GzipFile(filename='',fileobj=out,mode='wb',mtime=0) as z:
  with tarfile.open(fileobj=z,mode='w') as tar:
   for p in sorted(members):
    a=rec(p);name=str(p.relative_to(R));tar.add(p,arcname=name,recursive=False)
    assert a==rec(p);memberrows.append(dict(a,member_name=name))
write(P/'compiled-models.members.json',memberrows)
ruleobs=[]
for rel in ['app/build/intermediates/aapt_proguard_file/uiQaAndroidTest','app/build/intermediates/generated_proguard_file/uiQaAndroidTest',
            'app/build/intermediates/aapt_proguard_file/uiQa','app/build/intermediates/merged_manifests/uiQaAndroidTest',
            'app/build/intermediates/merged_manifest/uiQaAndroidTest']:
 p=R/rel
 if p.exists():
  for f in sorted(p.rglob('*')):
   if f.is_file():add(f,'generated/'+str(f.relative_to(R)),False);ruleobs.append(rec(f))
write(P/'generated-inputs-observations.json',{'observed_files':ruleobs,
 'external_shared_abi_generator_rerun':False,'note':'Only outputs of the requested Gradle assembly and copied retained models captured; no additional Gradle task or external ABI generator was invoked.'})
prior=OLD/'.tmp/qa-build-e4c20fb-20261124-recovery1/packet/resolved-model/final-shared-jar-proof.json'
add(prior,'retained-e4-final-shared-jar-proof.json')
tasklog=(E/'logs/observer-build.log').read_text()
tasks=[line for line in tasklog.splitlines() if line.startswith('> Task ')]
write(P/'executed-task-lines.json',tasks)
snapshot={'schema':1,'R':str(R),'E':str(E),'source_commit':APP,'target_source_commit':TARGET,'library_commit':LIB,'runner':'physical',
 'observer_freeze':json.loads((E/'observer-freeze.json').read_text()),'target_signed_qa_sha256':'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e',
 'target_rebuilt_or_resigned_for_pairing':False,'built_observer':terminal['raw_apk'],
 'capture_finished':datetime.datetime.now(datetime.timezone.utc).isoformat(),'captures':captures,
 'raw_apk_in_archive':False,'compiled_model_archive':rec(archive),'class_count':len(classes),
 'model_count':len(modelobs),'observed_jar_rows':len(jarrows),'missing_model_jar_paths':[r for r in jarrows if r.get('missing_local')],
 'jar_payloads_included':False,'jvm_rerun_requested':False,'lint_rerun_requested':False,
 'model_generation_requested':False,'runtime_or_abi_acceptance':False}
write(P/'snapshot.json',snapshot)
manifest={'schema':1,'source_commit':APP,'target_source_commit':TARGET,'library_commit':LIB,'R':str(R),'files':{str(p.relative_to(P)):rec(p) for p in sorted(P.rglob('*')) if p.is_file()}}
write(P/'transfer-manifest.json',manifest)
out=E/'usb-observer-proof-packet.tar.gz'
with out.open('xb') as f:
 with gzip.GzipFile(filename='',fileobj=f,mode='wb',mtime=0) as z:
  with tarfile.open(fileobj=z,mode='w') as tar:
   for p in sorted(P.rglob('*')):
    if p.is_file():tar.add(p,arcname=str(p.relative_to(P)),recursive=False)
for p in P.rglob('*'):
 if p.is_file():p.chmod(0o400)
out.chmod(0o400)
receipt={'source_commit':APP,'target_source_commit':TARGET,'library_commit':LIB,'R':str(R),'packet':rec(out),
 'snapshot':rec(P/'snapshot.json'),'manifest':rec(P/'transfer-manifest.json'),'class_count':len(classes),
 'model_count':len(modelobs),'observed_jar_rows':len(jarrows),'raw_apk':terminal['raw_apk'],
 'signed_observer_pending':True,'target_qa_sha256':snapshot['target_signed_qa_sha256'],
 'model_origin':'Retained exact successful e4 QA models; no model-generation task requested',
 'no_device_actions':True,'runtime_or_abi_acceptance':False}
write(E/'usb-observer-proof-packet-receipt.json',receipt)
print(json.dumps(receipt),flush=True)

