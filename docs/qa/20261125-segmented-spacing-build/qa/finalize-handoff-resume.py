"""Seal completed artifacts; no build, signing, tests, or device action."""
from pathlib import Path
import collections, datetime, hashlib, json, re, subprocess, zipfile
import xml.etree.ElementTree as ET

R=Path('/mnt/downloads/dev/ai/control/.worktree/segmented-spacing-qa-rd')
Q=R/'.tmp/qa-build-segmented-spacing-20261125'
E=R/'.tmp/release-build-segmented-spacing-20261125'
T=R/'.tmp/library-androidtest-segmented-spacing-20261125'
B=Path('/mnt/downloads/dev/ai/control/.worktree/settings-status-qa-rd')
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


initial=load(Q/'source-hashes.json');raw=Q/'artifacts/control-uiqa-unsigned.apk';signed=Q/'artifacts/control-uiqa-signed.apk';sign=load(Q/'signing/signing-receipt.json')
assert initial==load(Q/'source-hashes-end.json') and all(sha(R/p)==h for p,h in initial.items())
assert sha(signed)==sign['signed_sha256']
assert load(Q/'signing/signed-r8-pairing.json')['matches_completed_build_mapping']
capture=load(Q/'packet-transfer-receipt.json');assert sha(Q/'packet-transfer.tar.gz')==capture['sha256']
snapshot=load(Q/'packet/snapshot.json');assert not snapshot['blockers']
assert sha(Q/'packet/snapshot.json')==capture['snapshot_sha256']
assert sha(Q/'packet/transfer-manifest.json')==capture['raw_transfer_manifest_sha256']
jar=load(Q/'packet/native-ui-compiled-delta.json')
handoff={'schema':1,'R':str(R),'E':str(Q),'source_commit':APP,'parent_commit':F['parent_commit'],'library_commit':LIB,'library_files':926,'source_files':len(initial),'source_pin':rec(R/'third_party/native-ui/source.json'),'source_freeze':rec(Q/'source-freeze.json'),'source_before':rec(Q/'source-hashes.json'),'source_after':rec(Q/'source-hashes-end.json'),'source_unchanged':True,'root_alternate_commit':'344a4d8cbcd2442a01c18047a6e0662c0050a2c9','alternate_full_tree_identical':True,'actual_build_commit_not_relabelled':True,'full_tree':'c9337bf95d05b87da47c21c12d0a5d7edde63723','raw_apk':rec(raw),'signed_apk':rec(signed),'certificate_sha256':sign['certificate_sha256'],'signing':{n:rec(Q/'signing'/n) for n in ['signing-receipt.json','app-audit.json','signer-verification.txt','manifest.txt','payload-pairing.json','signed-r8-pairing.json']},'qa_build_result':rec(Q/'qa-result.json'),'jvm_summary':rec(Q/'jvm-summary.json'),'qa_lint':rec(Q/'lint-baseline-comparison.json'),'capture':capture,'mapping':rec(R/'app/build/outputs/mapping/uiQa/mapping.txt'),'configuration':rec(R/'app/build/outputs/mapping/uiQa/configuration.txt'),'mapping_gzip':rec(Q/'packet/mapping.txt.gz'),'configuration_gzip':rec(Q/'packet/configuration.txt.gz'),'model_directory':str(R/'app/build/intermediates/lint_report_lint_model/uiQa/generateUiQaLintReportModel'),'observed_jar_proof':rec(Q/'packet/resolved-model/final-shared-jar-proof.json'),'native_ui_jar':rec(Q/'runtime-jars/native-ui-release-runtime.jar'),'native_ui_compiled_delta':rec(Q/'packet/native-ui-compiled-delta.json'),'native_ui_changed_classes':list(jar['changed_classes']),'candidate_test_classes_are_selected_observer':False,'library_androidtest':{'receipt':rec(T/'library-test-apk-receipt.json'),'apk':rec(T/'artifacts/control-nativeui-tests.apk'),'audit_reconciliation':rec(T/'audit-reconciled-terminal.json'),'original_wrapper_failure':rec(T/'terminal.json'),'first_reconciliation_failure':rec(T/'audit-reconcile-01-outcome.json'),'android_execution':False},'release':{'E':str(E),'signed_apk':rec(E/'artifacts/control-arm64-v8a.apk'),'source_receipt':rec(E/'signed-release-source-receipt.json'),'manifest':rec(E/'release-capture-manifest.json'),'lint':rec(E/'lint-baseline-comparison.json')},'b13_and_old_canonical_inputs_preserved':True,'device_actions':False,'runtime_acceptance':False,'production_acceptance':False,'completed':datetime.datetime.now(datetime.timezone.utc).isoformat()}
save(Q/'completed-handoff.json',handoff)
print(json.dumps({'handoff':rec(Q/'completed-handoff.json'),'qa':handoff['signed_apk'],'release':handoff['release']['signed_apk'],'fixture':handoff['library_androidtest']['apk'],'lint_uiQa':load(Q/'lint-baseline-comparison.json')['signatures_identical'],'lint_release':load(E/'lint-baseline-comparison.json')['signatures_identical']}))
