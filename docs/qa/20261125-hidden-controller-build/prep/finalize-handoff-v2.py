"""Seal completed artifacts; no build, signing, tests, or device action."""
from pathlib import Path
import collections, datetime, hashlib, json, re, subprocess, zipfile
import xml.etree.ElementTree as ET

R=Path('/mnt/downloads/dev/ai/control/.worktree/hidden-controller-qa-rd')
Q=R/'.tmp/qa-build-hidden-controller-20261125'
E=R/'.tmp/release-build-hidden-controller-20261125'
T=Path('/mnt/downloads/dev/ai/control/.worktree/segmented-spacing-qa-rd/.tmp/library-androidtest-segmented-spacing-20261125')
B=Path('/mnt/downloads/dev/ai/control/.worktree/segmented-spacing-qa-rd')
F=json.loads((Q/'source-freeze.json').read_text())
APP=F['source_commit'];LIB=F['library_commit']
def sha(p):
    with Path(p).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def rec(p):
    p=Path(p);a=p.stat();h=sha(p);b=p.stat()
    assert (a.st_ino,a.st_size,a.st_mtime_ns)==(b.st_ino,b.st_size,b.st_mtime_ns)
    return {'path':str(p),'bytes':a.st_size,'sha256':h}
def load(p):return json.loads(Path(p).read_text())
def save(p,d):
    with Path(p).open('x') as f:json.dump(d,f,indent=2,sort_keys=True);f.write('\n')
def payload(p):
    with zipfile.ZipFile(p) as z:
        names=z.namelist();assert len(names)==len(set(names))
        return {n:{'bytes':len(v),'sha256':hashlib.sha256(v).hexdigest()} for n in names for v in [z.read(n)]}

assert load(Q/'terminal.json')['exit_code']==0
assert load(E/'signing-terminal.json')['exit_code']==0
assert load(T/'audit-reconciled-terminal.json')['exit_code']==0
initial=load(Q/'source-hashes.json');assert initial==load(Q/'source-hashes-end.json')
assert all(sha(R/p)==h for p,h in initial.items())
pin=load(R/'third_party/native-ui/source.json');L=R/'.tmp/gradle-home/caches/rc-kotlin-ui'/LIB
assert pin['base_commit']==LIB and len(pin['files'])==926
assert all(sha(L/p)==h for p,h in pin['files'].items())
raw=Q/'artifacts/control-uiqa-unsigned.apk';signed=Q/'artifacts/control-uiqa-signed.apk'
sign=load(Q/'signing/signing-receipt.json');audit=load(Q/'signing/app-audit.json')
assert sha(raw)==sign['unsigned_sha256'] and sha(signed)==sign['signed_sha256']
assert audit['result']=='pass' and audit['apks'][0]['sha256']==sha(signed)
before,after=payload(raw),payload(signed)
assert all(after.get(n)==v for n,v in before.items())
extra=sorted(set(after)-set(before));assert extra==sign['added_v1_signature_entries']
save(Q/'signing/payload-pairing.json',{'source_commit':APP,'library_commit':LIB,'raw':rec(raw),'signed':rec(signed),'unsigned_entries':before,'added_signature_entries':extra,'all_original_entries_unchanged':True})
unsigned=load(Q/'packet/unsigned-qa-apk.json')
with zipfile.ZipFile(signed) as z:
    ids=sorted(set(v.decode() for n in z.namelist() if re.fullmatch(r'classes\d*\.dex',n) for v in re.findall(rb'"pg-map-id":"([0-9a-f]+)"',z.read(n))))
assert ids==unsigned['actual_mapping_ids']==unsigned['actual_dex_ids']
save(Q/'signing/signed-r8-pairing.json',{'source_commit':APP,'library_commit':LIB,'mapping_sha256':sha(R/'app/build/outputs/mapping/uiQa/mapping.txt'),'compiled_configuration_sha256':sha(R/'app/build/outputs/mapping/uiQa/configuration.txt'),'snapshot_sha256':sha(Q/'packet/snapshot.json'),'signed_apk_sha256':sha(signed),'actual_dex_map_ids':ids,'matches_completed_build_mapping':True})
with (Q/'signing/manifest.txt').open('xb') as f:
    result=subprocess.run(['/home/a/.android/sdk/build-tools/37.0.0/aapt2','dump','xmltree',str(signed),'--file','AndroidManifest.xml'],stdout=f,stderr=subprocess.STDOUT)
assert result.returncode==0
save(Q/'signing/manifest-command.json',{'exit_code':0,'signed_apk':rec(signed),'manifest':rec(Q/'signing/manifest.txt')})

def lint(root,variant):
    p=root/'app/build/reports'/('lint-results-'+variant+'.xml');doc=ET.parse(p).getroot()
    rows=[];counts=collections.Counter()
    for issue in doc.findall('issue'):
        counts[issue.get('severity')]+=1;loc=[]
        for x in issue.findall('location'):
            f=x.get('file','').replace(str(root)+'/', '')
            f=re.sub(r'caches/rc-kotlin-ui/[0-9a-f]{40}/','caches/rc-kotlin-ui/<library>/',f)
            loc.append(f)
        rows.append((issue.get('id'),issue.get('severity'),issue.get('message'),tuple(loc)))
    return rec(p),counts,collections.Counter(rows)
for variant,dest in [('uiQa',Q),('release',E)]:
    report,counts,a=lint(R,variant);baseline,oldcounts,b=lint(B,variant)
    save(dest/'lint-baseline-comparison.json',{'source_commit':APP,'baseline_source_commit':'01be3f8e1f87b9a7668b64a2ab84df34ff406583','variant':variant,'report':report,'baseline':baseline,'counts':dict(counts),'baseline_counts':dict(oldcounts),'signatures_identical':a==b,'normalization':'id,severity,message,source-relative locations; excludes line/column shifts; library checkout commit normalized','added':list((a-b).elements()),'removed':list((b-a).elements())})

release_provenance=load(E/'provenance.json')
save(E/'release-capture-manifest.json',{'source_commit':APP,'library_commit':LIB,'provenance_sha256':sha(E/'provenance.json'),'files':release_provenance['packet'],'signed_receipt':rec(E/'signed-release-source-receipt.json')})
assert sha(T/'artifacts/control-nativeui-tests.apk')=='95724a2dab228af444f08f47d24592dd14f8b4a8eab25a212abe5ca09c38409a'
old_payload=payload(B/'.tmp/qa-build-segmented-spacing-20261125/artifacts/control-uiqa-signed.apk')
native={n:v for n,v in after.items() if n.startswith('lib/') and n.endswith('.so')}
assert native=={n:v for n,v in old_payload.items() if n.startswith('lib/') and n.endswith('.so')}
save(Q/'signing/native-payload-preservation.json',{'source_commit':APP,'baseline_source_commit':'01be3f8e1f87b9a7668b64a2ab84df34ff406583','all_native_payloads_identical':True,'entries':native})
capture=load(Q/'packet-transfer-receipt.json');assert sha(Q/'packet-transfer.tar.gz')==capture['sha256']
snapshot=load(Q/'packet/snapshot.json');assert not snapshot['blockers']
assert sha(Q/'packet/snapshot.json')==capture['snapshot_sha256']
assert sha(Q/'packet/transfer-manifest.json')==capture['raw_transfer_manifest_sha256']
jar=load(Q/'packet/native-ui-compiled-delta.json')
handoff={'schema':1,'R':str(R),'E':str(Q),'source_commit':APP,'parent_commit':F['parent_commit'],'library_commit':LIB,'library_files':926,'source_files':len(initial),'source_pin':rec(R/'third_party/native-ui/source.json'),'source_freeze':rec(Q/'source-freeze.json'),'source_before':rec(Q/'source-hashes.json'),'source_after':rec(Q/'source-hashes-end.json'),'source_unchanged':True,'full_tree':F['tree'],'raw_apk':rec(raw),'signed_apk':rec(signed),'certificate_sha256':sign['certificate_sha256'],'signing':{n:rec(Q/'signing'/n) for n in ['signing-receipt.json','app-audit.json','signer-verification.txt','manifest.txt','payload-pairing.json','signed-r8-pairing.json']},'qa_build_result':rec(Q/'qa-result.json'),'jvm_summary':rec(Q/'jvm-summary.json'),'qa_lint':rec(Q/'lint-baseline-comparison.json'),'capture':capture,'capture_execution':{'original_collector':rec(Q/'capture-build.py'),'executed_continuation':rec(Q/'capture-build-resume.py'),'failure':rec(Q/'capture-01-failure.json'),'reconciliation':rec(Q/'capture-reconciliation.json'),'dispatch_receipt':rec(Q/'dispatch.json'),'original_transfer_schema_unchanged':True},'mapping':rec(R/'app/build/outputs/mapping/uiQa/mapping.txt'),'configuration':rec(R/'app/build/outputs/mapping/uiQa/configuration.txt'),'mapping_gzip':rec(Q/'packet/mapping.txt.gz'),'configuration_gzip':rec(Q/'packet/configuration.txt.gz'),'model_directory':str(R/'app/build/intermediates/lint_report_lint_model/uiQa/generateUiQaLintReportModel'),'observed_jar_proof':rec(Q/'packet/resolved-model/final-shared-jar-proof.json'),'native_ui_jar':rec(Q/'runtime-jars/native-ui-release-runtime.jar'),'native_ui_compiled_delta':rec(Q/'packet/native-ui-compiled-delta.json'),'native_ui_changed_classes':list(jar['changed_classes']),'candidate_test_classes_are_selected_observer':False,'library_androidtest':{'reused_without_rebuild':True,'actual_fixture_source_commit':'01be3f8e1f87b9a7668b64a2ab84df34ff406583','receipt':rec(T/'library-test-apk-receipt.json'),'apk':rec(T/'artifacts/control-nativeui-tests.apk'),'audit_reconciliation':rec(T/'audit-reconciled-terminal.json'),'original_wrapper_failure':rec(T/'terminal.json'),'first_reconciliation_failure':rec(T/'audit-reconcile-01-outcome.json'),'android_execution':False},'release':{'E':str(E),'signed_apk':rec(E/'artifacts/control-arm64-v8a.apk'),'source_receipt':rec(E/'signed-release-source-receipt.json'),'manifest':rec(E/'release-capture-manifest.json'),'lint':rec(E/'lint-baseline-comparison.json')},'parent_3c16_and_old_canonical_inputs_preserved':True,'device_actions':False,'runtime_acceptance':False,'production_acceptance':False,'completed':datetime.datetime.now(datetime.timezone.utc).isoformat()}
save(Q/'completed-handoff.json',handoff)
print(json.dumps({'handoff':rec(Q/'completed-handoff.json'),'qa':handoff['signed_apk'],'release':handoff['release']['signed_apk'],'fixture':handoff['library_androidtest']['apk'],'lint_uiQa':load(Q/'lint-baseline-comparison.json')['signatures_identical'],'lint_release':load(E/'lint-baseline-comparison.json')['signatures_identical']}))
