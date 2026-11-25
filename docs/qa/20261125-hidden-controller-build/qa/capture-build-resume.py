"""Capture only the completed frozen build; no Gradle, signing or device actions."""
import datetime,gzip,hashlib,json,os,re,shutil,subprocess,tarfile,xml.etree.ElementTree as ET,zipfile
from pathlib import Path
R=Path('/mnt/downloads/dev/ai/control/.worktree/hidden-controller-qa-rd')
OLD=Path('/mnt/downloads/dev/ai/control/.worktree/segmented-spacing-qa-rd')
OLD_LIB='d3aced695a49d193f32edfb9abb21236c5147bfc'
OLD_E=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/qa-build-e4c20fb-20261124-recovery1')
E=R/'.tmp/qa-build-hidden-controller-20261125'
P=E/'packet'
APP='b4d1fae436b01b18ee74a29929b34837977dbbaa'
LIB='d3aced695a49d193f32edfb9abb21236c5147bfc'
GH=R/'.tmp/gradle-home'
L=GH/'caches/rc-kotlin-ui'/LIB
LB=R/'build/native-ui'/LIB
JAVA='/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2/bin/java'
SDK=Path('/home/a/.android/sdk')
manifest={}
def now():return datetime.datetime.now(datetime.timezone.utc).isoformat()
def sha(p):
 h=hashlib.sha256()
 with Path(p).open('rb') as f:
  for b in iter(lambda:f.read(1024*1024),b''):h.update(b)
 return h.hexdigest()
def statkey(p):
 s=Path(p).stat();return [s.st_dev,s.st_ino,s.st_size,s.st_mtime_ns,s.st_ctime_ns]
def measured(p):
 p=Path(p);before=statkey(p);digest=sha(p);after=statkey(p)
 assert before==after,str(p)
 return {'path':str(p),'bytes':before[2],'sha256':digest,'before':before,'after':after,'unchanged_during_capture':True}
def save(name,v):
 p=P/name;p.parent.mkdir(mode=0o700,parents=True,exist_ok=True)
 with p.open('x') as f:json.dump(v,f,indent=2,sort_keys=True);f.write('\n');f.flush();os.fsync(f.fileno())
 p.chmod(0o400)
 return measured(p)
def capture(src,name,compress=False):
 src=Path(src);original=measured(src);dst=P/name
 dst.parent.mkdir(mode=0o700,parents=True,exist_ok=True)
 with src.open('rb') as source,dst.open('xb') as out:
  if compress:
   with gzip.GzipFile(filename='',fileobj=out,mode='wb',mtime=0) as z:shutil.copyfileobj(source,z,1024*1024)
  else:shutil.copyfileobj(source,out,1024*1024)
  out.flush();os.fsync(out.fileno())
 assert measured(src)==original
 dst.chmod(0o400)
 stored=measured(dst)
 row={'original_path':str(src),'original_bytes':original['bytes'],'original_sha256':original['sha256'],
      'bytes':stored['bytes'],'sha256':stored['sha256'],'stored_path':str(dst),
      'compression':'gzip-mtime-0' if compress else None,'unchanged_during_capture':True}
 if compress:
  with gzip.open(dst,'rb') as f:
   h=hashlib.sha256()
   for b in iter(lambda:f.read(1024*1024),b''):h.update(b)
  assert h.hexdigest()==original['sha256']
 else:assert stored['sha256']==original['sha256']
 manifest[name]=row
 return row
def archive(name,paths,root):
 rows={}
 target=P/name
 with target.open('xb') as out,gzip.GzipFile(filename='',fileobj=out,mode='wb',mtime=0) as gz,tarfile.open(fileobj=gz,mode='w|') as tar:
  for p in sorted(paths):
   assert p.is_file() and not p.is_symlink()
   row=measured(p);member=p.relative_to(root).as_posix()
   tar.add(p,arcname=member,recursive=False)
   assert measured(p)==row
   rows[member]=row
 target.chmod(0o400)
 save(name+'.members.json',rows)
 manifest[name]={'stored_path':str(target),**measured(target),'members':len(rows),'member_manifest':name+'.members.json'}
 return rows
def command(label,argv):
 env=os.environ.copy();env.update(TMPDIR=str(E/'scratch'),TMP=str(E/'scratch'),TEMP=str(E/'scratch'),JAVA_TOOL_OPTIONS='-Djava.io.tmpdir='+str(E/'scratch'),JAVA_HOME=str(Path(JAVA).parent.parent))
 env['PATH']=str(Path(JAVA).parent)+':'+env['PATH']
 p=subprocess.run(argv,cwd=R,env=env,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
 out=P/(label+'.txt')
 with out.open('xb') as f:f.write(p.stdout)
 out.chmod(0o400)
 row={'argv':argv,'exit_code':p.returncode,'output':measured(out)}
 save(label+'.json',row)
 return p,row
# Metadata-only continuation: never overwrite partial capture; verify every reused byte.
_original_save, _original_capture, _original_archive = save, capture, archive
def save(name,v):
 p=P/name
 if not p.exists():return _original_save(name,v)
 assert json.loads(p.read_text())==v, ('existing receipt differs',name)
 return measured(p)
def capture(src,name,compress=False):
 src=Path(src);dst=P/name
 if not dst.exists():return _original_capture(src,name,compress)
 original=measured(src);stored=measured(dst)
 reader=gzip.open if compress else open
 with reader(dst,'rb') as f:
  h=hashlib.sha256()
  for b in iter(lambda:f.read(1024*1024),b''):h.update(b)
 assert h.hexdigest()==original['sha256'], ('partial capture differs',name)
 assert measured(src)==original and measured(dst)==stored
 row={'original_path':str(src),'original_bytes':original['bytes'],'original_sha256':original['sha256'],'bytes':stored['bytes'],'sha256':stored['sha256'],'stored_path':str(dst),'compression':'gzip-mtime-0' if compress else None,'unchanged_during_capture':True}
 manifest[name]=row
 return row
def archive(name,paths,root):
 target=P/name
 if not target.exists():return _original_archive(name,paths,root)
 rows=json.loads((P/(name+'.members.json')).read_text())
 assert set(rows)=={p.relative_to(root).as_posix() for p in paths}
 with tarfile.open(target,'r:gz') as t:
  assert set(t.getnames())==set(rows)
  for p in paths:
   member=p.relative_to(root).as_posix();assert measured(p)==rows[member]
   assert hashlib.sha256(t.extractfile(member).read()).hexdigest()==rows[member]['sha256']
 manifest[name]={'stored_path':str(target),**measured(target),'members':len(rows),'member_manifest':name+'.members.json'}
 return rows
started=json.loads((P/'capture-start.json').read_text())['started']
terminal=json.loads((E/'terminal.json').read_text())
assert terminal['state']=='QA_BUILD_COMPLETE_CAPTURE_SIGNING_PENDING' and terminal['exit_code']==0
assert terminal['source_commit']==APP and terminal['library_commit']==LIB
assert subprocess.check_output(['git','--no-optional-locks','rev-parse','HEAD'],cwd=R,text=True).strip()==APP
initial=json.loads((E/'source-hashes.json').read_text())
end=json.loads((E/'source-hashes-end.json').read_text())
assert initial==end and all(sha(R/p)==v for p,v in initial.items())
pin=json.loads((R/'third_party/native-ui/source.json').read_text())
assert pin['base_commit']==LIB and all(sha(L/p)==v for p,v in pin['files'].items())
save('capture-start.json',{'R':str(R),'source_commit':APP,'library_commit':LIB,'started':started})
for name in ['source-hashes.json','source-hashes-end.json','library-source-hashes.json','provenance.json','provenance-start.json','toolchains.json','terminal.json','run-build.py','pin-preparer-verification.json','setup-receipt.json','source-import-receipt.json','source-freeze.json','source-delta.json','retained-library-focused-compile.json','historical-jvm-reference.json','retained-source-host-controls.json','jvm-summary.json','jvm-command.json','qa-command.json','seed-output-inventory.json','library-import-receipt.json','cache-copy-receipt.json','preservation-check.json','capture-build.py']:
 capture(E/name,name)
shared_request_path=OLD_E/'retained-final-shared-jar-request.json'
capture(shared_request_path,'retained-final-shared-jar-request.json')
for stage in ['jvm','qa']:
 result=json.loads((E/(stage+'-result.json')).read_text());assert result['exit_code']==0
 capture(E/(stage+'-result.json'),stage+'-result.json')
 capture(E/'logs'/(stage+'.log'),'logs/'+stage+'.log.gz',True)
retained_jvm=json.loads((E/'historical-jvm-reference.json').read_text())
assert retained_jvm['new_candidate_jvm_result'] is False
new_jvm=json.loads((E/'jvm-summary.json').read_text())
assert new_jvm['new_candidate_result'] and new_jvm['summary']['tests']>0 and new_jvm['summary']['failures']==new_jvm['summary']['errors']==new_jvm['summary']['skipped']==0
archive('focused-jvm-results.tar.gz',list((E/'jvm-results').glob('*.xml')),E)
capture(R/'app/qa-app-proguard-rules.pro','qa-app-proguard-rules.pro')
capture(R/'third_party/native-ui/source.json','native-ui-source.json')
capture(R/'app/build/outputs/mapping/uiQa/mapping.txt','mapping.txt.gz',True)
capture(R/'app/build/outputs/mapping/uiQa/configuration.txt','configuration.txt.gz',True)
run_binding={'run_directory':str(E),'build_session_id':json.loads((E/'dispatch.json').read_text())['session_id'],
 'source_pin_sha256':sha(R/'third_party/native-ui/source.json'),
 'source_before_sha256':sha(E/'source-hashes.json'),'source_after_sha256':sha(E/'source-hashes-end.json'),
 'completed_qa_result_sha256':sha(E/'qa-result.json'),
 'mapping_sha256':manifest['mapping.txt.gz']['original_sha256'],
 'configuration_sha256':manifest['configuration.txt.gz']['original_sha256']}
save('lint-scope.json',{'lint_uiqa_requested':True,'models_regenerated':True,'actual_completed_result':measured(E/'qa-result.json')})
capture(R/'app/build/reports/lint-results-uiQa.xml','lint-results-uiQa.xml')
capture(R/'app/build/reports/lint-results-uiQa.txt','lint-results-uiQa.txt.gz',True)
model=R/'app/build/intermediates/lint_report_lint_model/uiQa/generateUiQaLintReportModel'
model_files={}
for name in ['module.xml','uiQa.xml','uiQa-artifact-libraries.xml','uiQa-artifact-dependencies.xml']:
 row=capture(model/name,'resolved-model/'+name);model_files[name]={'path':str(model/name),'bytes':row['original_bytes'],'sha256':row['original_sha256'],'stability':measured(model/name)}
module=ET.parse(model/'module.xml').getroot();variant=ET.parse(model/'uiQa.xml').getroot()
assert module.get('type')=='APP' and module.get('dir')==str(R/'app')
assert variant.get('name')=='uiQa' and variant.get('shrinking')=='true'
assert variant.find('artifact').get('type')=='MAIN' and variant.find('artifact').get('applicationId')=='app.smallthingz.control.uiqa.cloud'
libraries={x.get('name'):x.attrib for x in ET.parse(model/'uiQa-artifact-libraries.xml').getroot()}
package=ET.parse(model/'uiQa-artifact-dependencies.xml').getroot().find('package')
roots=list(dict.fromkeys(package.get('roots').split(',')))
request=json.loads(shared_request_path.read_text())
expected=request['expected_original_shared_jars']
rows=[];project_refs=[];shared=[];blockers=[]
for name in roots:
 attributes=libraries[name]
 jars=[x for x in attributes.get('jars','').split(os.pathsep) if x]
 if not jars:
  project_refs.append({'library_name':name,'attributes':attributes,'member_of_final_package_dependency_model':True})
 for j in jars:
  path=Path(j);assert path.is_absolute()
  m=measured(path)
  row={'library_name':name,'library_resolved':attributes.get('resolved'),'library_xml_jars_attribute':attributes.get('jars'),
       'final_runtime_jar_path':str(path),'bytes':m['bytes'],'actual_sha256':m['sha256'],
       'jar_unchanged_after_hash':True,'member_of_final_package_dependency_model':True,'stability':m,
       'retained_payload_path':str(path),'payload_retention':'original content-addressed resolved artifact; no duplicate tree'}
  rows.append(row)
for item in expected:
 matches=[row for row in rows if row['actual_sha256']==item['sha256']]
 if len(matches)!=1:
  blockers.append({'scope':'shared-original','expected_cloud_original_path':item['cloud_original_path'],'matching_runtime_rows':len(matches)})
  continue
 row=dict(matches[0])
 with zipfile.ZipFile(row['final_runtime_jar_path']) as z:names=set(z.namelist())
 row.update(expected_cloud_original_path=item['cloud_original_path'],expected_sha256=item['sha256'],
            requested_types_present={t:t[1:-1]+'.class' in names for t in item['provides_types']})
 if not all(row['requested_types_present'].values()):blockers.append({'scope':'shared-original-types','library':row['library_name']})
 shared.append(row)
# A project dependency can have no jars attribute in AGP's app model. Keep that
# distinction explicit and retain its actual release task output separately.
native_refs=[x for x in project_refs if x['attributes'].get('project')==':native-ui']
nativejar=LB/'intermediates/runtime_library_classes_jar/release/bundleLibRuntimeToJarRelease/classes.jar'
native=None
if native_refs and nativejar.is_file():
 native={'model_membership':native_refs,'source_pin_sha256':sha(R/'third_party/native-ui/source.json'),
         'library_commit':LIB,'project_directory':str(L),'build_directory':str(LB),'task':':native-ui:bundleLibRuntimeToJarRelease',
         'observed_runtime_jar':measured(nativejar),
         'resolution_kind':'project release runtime task output; app XML has no jars attribute'}
 runtime_store=E/'runtime-jars';runtime_store.mkdir(mode=0o700)
 retainedjar=runtime_store/'native-ui-release-runtime.jar'
 with nativejar.open('rb') as src,retainedjar.open('xb') as out:shutil.copyfileobj(src,out)
 retainedjar.chmod(0o400)
 native['retained_payload']=measured(retainedjar)
 assert native['retained_payload']['sha256']==native['observed_runtime_jar']['sha256']
 native['payload_retention']='new actual bytes retained immutably on RD outside compact transfer packet; no old NativeUI hash substitution'
 native['payload_in_compact_packet']=False
 oldjar=OLD/'build/native-ui'/OLD_LIB/'intermediates/runtime_library_classes_jar/release/bundleLibRuntimeToJarRelease/classes.jar'
 oldrec=measured(oldjar)
 def class_inventory(path):
  with zipfile.ZipFile(path) as z:
   return {n:{'bytes':z.getinfo(n).file_size,'sha256':hashlib.sha256(z.read(n)).hexdigest()} for n in z.namelist() if n.endswith('.class')}
 oldclasses=class_inventory(oldjar);newclasses=class_inventory(retainedjar)
 family_prefix='smallthingz/ui/components/NativeSegmentedStyle'
 family_names={n for n in set(oldclasses)|set(newclasses) if n==family_prefix+'.class' or n.startswith(family_prefix+'$')}
 changed={n:{'old':oldclasses.get(n),'new':newclasses.get(n)} for n in sorted(set(oldclasses)|set(newclasses)) if oldclasses.get(n)!=newclasses.get(n)}
 delta={'source_commit':APP,'library_commit':LIB,'comparison_library_commit':OLD_LIB,'old_runtime_jar':oldrec,'new_runtime_jar':measured(retainedjar),
  'old_class_count':len(oldclasses),'new_class_count':len(newclasses),'changed_classes':changed,
  'family':{n:{'old':oldclasses.get(n),'new':newclasses.get(n)} for n in sorted(family_names)},
  'changed_outside_family':sorted(set(changed)-family_names),'only_one_changed_class_assumed':False,
  'includes_debug_line_metadata_changes':True,'new_observer_classes':False}
 assert measured(oldjar)==oldrec and measured(nativejar)['sha256']==native['observed_runtime_jar']['sha256']
 assert not changed, 'Unchanged library compiled-class difference requires investigation'
 save('native-ui-compiled-delta.json',delta)
 native['compiled_delta_receipt']=measured(P/'native-ui-compiled-delta.json')
 # Retain the corresponding project model when generated by the same lint run.
 lm=LB/'intermediates/lint_report_lint_model/release/generateReleaseLintReportModel'
 native['project_model_files']=[]
 if lm.is_dir():
  for p in sorted(lm.glob('*.xml')):
   capture(p,'native-ui-model/'+p.name);native['project_model_files'].append(p.name)
 native['acceptance_claim']=False
else:blockers.append({'scope':'native-ui-runtime','reason':'project runtime JAR or model membership unavailable'})
proof={'schema':2,'source_commit':APP,'library_commit':LIB,'source_worktree':str(R),'R':str(R),'run_binding':run_binding,
       'model_directory':str(model),'model_files':model_files,'model_files_unchanged_during_capture':True,
       'captured_utc':now(),'runtime_section':'package/@roots','runtime_dependency_name_count':len({x.get('name') for x in package}),
       'runtime_roots':roots,'runtime_jars':rows,'project_references_without_jars_attribute':project_refs,
       'native_ui_project_runtime':native,'shared_jars':shared,'comparison_request_sha256':sha(shared_request_path),
       'all_eight_expected_hashes_match':len(shared)==8 and not any(x['scope'].startswith('shared-original') for x in blockers),
       'all_eight_runtime_members_confirmed':len(shared)==8,'all_requested_types_present':len(shared)==8 and all(all(r['requested_types_present'].values()) for r in shared),
       'blockers':blockers,'acceptance':False}
for name,row in model_files.items():assert measured(model/name)['sha256']==row['sha256']
save('resolved-model/final-shared-jar-proof.json',proof)
save('resolved-model/transfer-receipt.json',{'schema':1,'source_commit':APP,'library_commit':LIB,
 'R':str(R),'run_binding':run_binding,'actual_transfer_performed':False,
 'capture_only':True,'proof_sha256':sha(P/'resolved-model/final-shared-jar-proof.json'),
 'files':{name:manifest['resolved-model/'+name] for name in model_files}})
appapk=R/'app/build/outputs/apk/uiQa/app-uiQa-unsigned.apk'
apk=measured(appapk)
with zipfile.ZipFile(appapk) as z:
 entries={i.filename:{'bytes':i.file_size,'sha256':hashlib.sha256(z.read(i)).hexdigest()} for i in z.infolist() if not i.is_dir()}
 markers=[]
 for i in z.infolist():
  if re.fullmatch(r'classes(?:[0-9]+)?\.dex',i.filename):
   for match in re.findall(rb'~~R8\{[^\x00]*?\}',z.read(i)):
    markers.append({'dex':i.filename,'marker':match.decode('utf-8',errors='strict')})
mapping=(R/'app/build/outputs/mapping/uiQa/mapping.txt').read_text()
header={line[2:].split(':',1)[0]:line.split(':',1)[1].strip() for line in mapping.splitlines()[:20] if line.startswith('# ') and ':' in line}
map_ids=set(re.findall(r'^# pg_map_id: ([0-9a-f]+)$',mapping,re.M))
dex_ids={json.loads(m['marker'][4:])['pg-map-id'] for m in markers if 'pg-map-id' in json.loads(m['marker'][4:])}
assert len(map_ids)==1 and dex_ids==map_ids,(map_ids,dex_ids)
save('unsigned-qa-apk.json',{'R':str(R),'source_commit':APP,'library_commit':LIB,'artifact':apk,'zip_payload_entries':entries,
 'r8_markers':markers,'mapping_header':header,'signed_apk':None,'payload_pairing_status':'awaiting root signing output',
 'map_id_present_in_dex':True,'actual_mapping_ids':sorted(map_ids),'actual_dex_ids':sorted(dex_ids)})
assert measured(appapk)==apk
command('unsigned-qa-manifest',[str(SDK/'build-tools/37.0.0/aapt2'),'dump','badging',str(appapk)])
builder=GH/'caches/modules-2/files-2.1/com.android.tools.build/builder/9.5.0/a4c80a399819c3b217c52608a7d9efe96a1e937b/builder-9.5.0.jar'
r8tool=measured(builder)
version,result=command('r8-version',[JAVA,'-cp',str(builder),'com.android.tools.r8.R8','--version'])
assert result['exit_code']==0
save('r8-tool.json',{'builder_jar':r8tool,'version_output':version.stdout.decode(errors='replace'),'mapping_header':header,
                    'expected_previous_builder_sha256':'9345243b3461be7aa4778d064689f279d7ec3133d79c98820e6516a4571a099b',
                    'matches_previous_qualified_builder':r8tool['sha256']=='9345243b3461be7aa4778d064689f279d7ec3133d79c98820e6516a4571a099b'})
testmodel=R/'app/build/intermediates/android_test_lint_model/uiQa/generateUiQaAndroidTestLintModel'
classes=R/'app/build/intermediates/javac/uiQaAndroidTest/compileUiQaAndroidTestJavaWithJavac/classes'
paths=list(testmodel.glob('*'))+list(classes.rglob('*.class'))
archive('app-test-models-classes.tar.gz',[p for p in paths if p.is_file()],R)
save('candidate-test-inventory.json',{'source_commit':APP,'library_commit':LIB,'class_count':len(list(classes.rglob('*.class'))),
 'candidate_test_classes_are_selected_observer':False,'selected_observer_sha256':'06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c',
 'selected_observer_source_commit':'3d8c0c57e83ab33636f6cac4164e55d814f6aa90','new_observer_assembly_or_export_requested':False,
 'models_generated_in_current_build':True,'selected_observer_library_commit':'e17bec64e38a2d4f1758f993dc1199a57b321a1a'})
libapks=[]
retained_library_test=measured(OLD/'.tmp/library-androidtest-segmented-spacing-20261125/library-test-apk-receipt.json')
assert all(sha(R/p)==v for p,v in initial.items())
assert all(sha(L/p)==v for p,v in pin['files'].items())
for p in P.rglob('*'):
 if p.is_file() and p.relative_to(P).as_posix() not in manifest:
  manifest[p.relative_to(P).as_posix()]={'stored_path':str(p),**measured(p)}
snapshot={'schema':2,'source_commit':APP,'library_commit':LIB,'source_worktree':str(R),'R':str(R),
 'run_binding':run_binding,'retained_jvm':retained_jvm,'new_candidate_jvm':new_jvm,'jvm_rerun':True,
 'started':started,'finished':now(),'manifest':manifest,'source_unchanged':True,'model_files_unchanged_during_capture':True,
 'source_before_sha256':sha(E/'source-hashes.json'),'source_after_sha256':sha(E/'source-hashes-end.json'),
 'source_pin_sha256':sha(R/'third_party/native-ui/source.json'),'unsigned_qa':apk,'signed_qa':None,'library_test_apks':libapks,'retained_library_test_reference':retained_library_test,
 'blockers':blockers,'production_acceptance':False,'runtime_acceptance':False,'signed_apk_status':'52e signing pending; large canonical artifacts remain RD','candidate_test_classes_are_selected_observer':False,'model_generation_current_run':True}
save('snapshot.json',snapshot)
save('transfer-manifest.json',{'schema':1,'R':str(R),'source_commit':APP,'library_commit':LIB,
 'run_binding':run_binding,
 'files':{p.relative_to(P).as_posix():{'bytes':p.stat().st_size,'sha256':sha(p)} for p in P.rglob('*') if p.is_file()},
 'actual_transfer_performed':False})
print(json.dumps({'packet':str(P),'snapshot_sha256':sha(P/'snapshot.json'),'unsigned_qa':apk,'library_test_apks':libapks,'blockers':blockers},sort_keys=True))

