"""Seal already-built fixture/helper artifacts and archive public build evidence only."""
import datetime,hashlib,json,pathlib,tarfile,sys
S=pathlib.Path(__file__).resolve().parent; B=json.loads(pathlib.Path(sys.argv[1]).read_text());T=pathlib.Path(B['T']);H=T/'helper';R=pathlib.Path(B['R'])
def rec(p):
    p=pathlib.Path(p);a=p.stat()
    with p.open('rb') as f:h=hashlib.file_digest(f,'sha256').hexdigest()
    b=p.stat();assert (a.st_ino,a.st_size,a.st_mtime_ns)==(b.st_ino,b.st_size,b.st_mtime_ns)
    return dict(path=str(p),bytes=a.st_size,sha256=h)
def load(p):return json.loads(p.read_text())
def save(p,d):
    with p.open('x') as f:json.dump(d,f,indent=2,sort_keys=True);f.write('\n')
f=load(T/'library-test-apk-receipt.json');h=load(H/'helper-package-receipt.json');ft=load(T/'terminal.json');ht=load(H/'audit-reconciliation-terminal.json')
assert ft['state']=='LIBRARY_TEST_APK_AUDITED_NOT_RUN' and ht['state']=='HELPER_PACKAGED_AUDITED_NOT_RUN'
assert ft['exit_code']==ht['exit_code']==0
assert f['source_commit']=='40d39e7b4bc5524c1f12303c35bc62cc472c0cce' and f['library_commit']==h['source_commit']=='c3382c5cb49400093544aa3df84760286e4cb8d6'
assert f['qa_unchanged'] and f['source_unchanged'] and not f['android_test_execution'] and not h['helper_execution']
assert f['certificate_sha256']=='8f5ae8eba6876572b86c6838f395e74402e1b79d1ff2fbef4cc279fa28455825'
prod=load(T/'production-class-equivalence.json');src=load(T/'production-source-equivalence.json')
assert prod['all_class_bytes_identical'] and prod['baseline_class_count']==prod['release_class_count']==prod['fixture_runtime_class_count']==2005
assert src['all_production_source_bytes_identical'] and src['main_source_files']==782
assert h['contract_classes_equal_to_fixture'] and not h['runner_or_androidx_classes_in_helper']
apk=f['apk']['retained'];jar=h['jar'];assert rec(apk['path'])==apk and rec(jar['path'])==jar
api=S/'producer/API.json';run=S/'producer/RUN.md'
assert rec(api)['sha256']=='7c02532c2e37d4ee1383e1d033afea3137059ec69d98a2b25d9f22e0d9ed742d'
assert rec(run)['sha256']=='62e7d4a6be4898e7418cf702330273e61d3ddc292ff021b6f5ac65e2fb745991'
evidence=[T/n for n in ['library-test-apk-receipt.json','terminal.json','dispatch.json','library-test-build-command.json','library-test-build-result.json','effective-config.json','production-source-equivalence.json','production-class-equivalence.json','custom-runner-manifest-audit.json','packaged-class-presence.json','corrected-source-binding.json','source-before.json','source-after.json','protected-qa.json','public-signer-result.json','logs/public-signer.log','logs/manifest-xml.log','logs/manifest-badging.log']]
evidence += [H/n for n in ['helper-package-receipt.json','terminal.json','audit-reconciliation-terminal.json','javac-command.json','javac-result.json','d8-command.json','d8-result.json','dexdump-result.json']]
evidence += [S/n for n in ['binding.json','source-freeze.json','root-source-clearance.json','adaptation.json','producer/source-freeze.json','producer/source-manifest.json','producer/production-inventory.json','producer/API.json','producer/RUN.md','producer/NativeOutlineFloatingLaunch.java','run-library-test-build.py','fixture_audit.py','library-test.init.gradle','build-helper.py','seal-fixture.py']]
evidence += [S/n for n in ['fixture_audit_byte_descriptors.py','run-fixture-audit-only.py','binding-audit-reconciliation.json','build-helper-reconciled.py','seal-fixture-reconciled.py','reconcile-helper-package.py','seal-fixture-final.py']]
seal=dict(schema='control-outline-floating-built-artifact-handoff-v1',sealed_at=datetime.datetime.now(datetime.timezone.utc).isoformat(),state='SIGNED_AUDITED_BUILD_ONLY',helper_terminal=rec(H/'audit-reconciliation-terminal.json'),helper_original_failure=rec(H/'terminal.json'),helper_compiler_rerun=False,source_commit=f['source_commit'],source_tree='c33a0292c427045175d2bd589ccafb99470eb1ae',source_parent='9770f3c27a2a4711a30e252a2b9805e5290bdf8a',test_library_commit=f['library_commit'],test_library_tree='0a938e80dd12a8221b70a7ca0c27e87aa66065fc',production_library_commit='40b5aaf710af213eee30a5b2da619ee18d1e5da7',source_pin=rec(R/'third_party/native-ui/source.json'),apk=apk,helper_jar=jar,helper_main=h['main_class'],certificate_sha256=f['certificate_sha256'],package=f['actual_package'],target_package=f['actual_target_package'],runner=f['actual_runner'],private_activity=f['manifest_contract']['private_activity'],private_activity_exported=False,test_class=f['filter_class'],methods=f['expected_methods'],fixture_lifetimes=8,production_source_count=782,production_classes_count=2005,all_production_source_and_compiled_class_bytes_equal_to_sealed40=True,actual40_runtime_jar=prod['baseline'],qa_unchanged=True,production_release_undeployed=True,obsolete407_built=False,android_methods_status='COMPILED_NOT_RUN',android_execution=False,helper_execution=False,device_actions=False,operator_protocol_api=rec(api),operator_protocol_run=rec(run),role_correction=rec(S/'producer/ROLE-CORRECTION.md'),predecessor_e8_execution_prohibited=True,fresh_operator_admission_required=True,operator_runtime_fields_unset=True,fixture_build_dispatch=load(T/'dispatch.json'),evidence=[rec(p) for p in evidence])
save(T/'artifact-handoff.json',seal)
paths={}
for p in T.glob('*.json'):paths['build/'+p.name]=p
for p in (T/'logs').glob('*.log'):
    if not p.name.startswith('packaged-'):paths['build/logs/'+p.name]=p
for p in H.glob('*.json'):paths['helper/'+p.name]=p
for p in (H/'logs').glob('*.log'):
    if p.name!='dexdump.log':paths['helper/logs/'+p.name]=p
paths['helper/native-outline-floating-launch.jar']=pathlib.Path(jar['path'])
for n in ['binding.json','source-freeze.json','root-source-clearance.json','adaptation.json','run-library-test-build.py','fixture_audit.py','library-test.init.gradle','build-helper.py','seal-fixture.py','setup-only.py','setup-only.log','fixture_audit_byte_descriptors.py','run-fixture-audit-only.py','binding-audit-reconciliation.json','build-helper-reconciled.py','seal-fixture-reconciled.py','reconcile-helper-package.py','seal-fixture-final.py']:
    paths['prep/'+n]=S/n
for p in (S/'producer').iterdir():
    if p.is_file():paths['producer/'+p.name]=p
manifest={n:rec(p) for n,p in sorted(paths.items())};save(T/'public-archive-manifest.json',manifest)
paths['manifest.json']=T/'public-archive-manifest.json'
archive=T/'public-fixture-archive.tar.gz'
with tarfile.open(archive,'x:gz') as out:
    for n,p in sorted(paths.items()):out.add(p,arcname=n)
save(T/'public-archive-receipt.json',dict(archive=rec(archive),member_count=len(paths),manifest=rec(T/'public-archive-manifest.json'),artifact_handoff=rec(T/'artifact-handoff.json'),apk_in_archive=False,helper_jar_in_archive=True))
print(json.dumps(dict(handoff=rec(T/'artifact-handoff.json'),apk=apk,helper_jar=jar,archive=rec(archive),member_count=len(paths)),indent=2))
