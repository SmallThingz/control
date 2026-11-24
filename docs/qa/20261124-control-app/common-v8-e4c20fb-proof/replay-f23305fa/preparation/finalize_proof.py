#!/usr/bin/env python3
"""Verify final receipts, retain exact proof metadata, and preserve all earlier failures."""
from datetime import datetime, timezone
import gzip
import hashlib
import json
from pathlib import Path
import shutil
import xml.etree.ElementTree as ET

ROOT=Path('/workspace/control')
HERE=Path(__file__).resolve().parent
APK='f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'
SOURCE='e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIBRARY='e17bec64e38a2d4f1758f993dc1199a57b321a1a'
ACTUAL=ROOT/'.tmp/control-final-e4'
RAW=ACTUAL/'build-evidence'
ADAPTER=ACTUAL/'proof-input-adapter-f23305fa'
ATTEMPT=HERE/('attempt-'+APK)
DEST=ROOT/'docs/qa/20261124-control-app/common-v8-e4c20fb-proof/replay-f23305fa'

def read(p):return json.loads(p.read_text())
def sha(p):
    h=hashlib.sha256()
    with p.open('rb') as f:
        for block in iter(lambda:f.read(1048576),b''):h.update(block)
    return h.hexdigest()
def pin(p):return dict(path=str(p),bytes=p.stat().st_size,sha256=sha(p))
def write(p,j):
    with p.open('x') as f:json.dump(j,f,indent=2);f.write('\n')
def retain(source,target):
    assert not target.exists()
    target.parent.mkdir(parents=True,exist_ok=True)
    shutil.copyfile(source,target)
    assert sha(source)==sha(target)
    return dict(original=pin(source),retained=pin(target))

assert not DEST.exists()
accepted=read(ATTEMPT/'final-v8/accepted.json')
binder=read(ATTEMPT/'final-v8/binder-compatible.json')
validation=read(ATTEMPT/'final-v8/binder-adapter-validation.json')
controls=read(ATTEMPT/'typed/final-v8/controls/validation.json')
assert accepted['offline_artifact_identity_accepted'] and not accepted['final_campaign_acceptance']
assert accepted['source_commit']==SOURCE and accepted['apps']['candidate']['sha256']==APK
assert binder['candidate_sha256']==APK and binder['mapping_identity_and_original_member_signatures'] is True
assert validation['exit_code']==0 and validation['actual_binder_validation']['positive_passed']
assert len(validation['actual_binder_validation']['negative_controls_rejected'])==4
assert all(validation['actual_binder_validation']['negative_controls_rejected'].values())
assert controls['passed'] and controls['tests']==12 and controls['positive']==7 and controls['negative']==5 and not controls['failures']
stage_expected={'base':2,'dependency':0,'typed':2,'combined':0,'typed-controls':0,'acceptance':0,'binder':0,'unit':1,'unit-typed-corrected':0}
stages={}
for name,code in stage_expected.items():
    path=ATTEMPT/(name+'-stage-exit.json');row=read(path);assert row['exit_code']==code and row['outcome']=='terminal_observed';stages[name]=pin(path)
initial_unit=(ATTEMPT/'unit.stderr.log').read_text()
assert initial_unit.count(' ... ok')==15 and "No module named 'typed_review'" in initial_unit
typed_unit=(ATTEMPT/'unit-typed-corrected.stderr.log').read_text()
assert 'Ran 8 tests' in typed_unit and typed_unit.rstrip().endswith('OK')
lock=read(HERE/'procedure-lock.json')
for path,digest in lock['files'].items():assert sha(Path(path))==digest,path
protected=read(ROOT/'docs/qa/20261124-control-app/common-v8-e4c20fb-proof/bindings.pending.json')['protected_previous_results']
for row in protected:assert sha(Path(row['path']))==row['sha256']
snapshot=read(RAW/'snapshot.json');run=snapshot['run_binding']
provenance=read(RAW/'provenance.json');prior=read(RAW/'original-failure-reference.json')
assert sha(RAW/'protected-failure-inputs.json')==provenance['protected_failure_inputs_sha256']
assert prior['preserved'] is True and prior['failed_apk']['qa_stage_exit_code']==1 and prior['failed_apk']['qualified'] is False
jvm=read(RAW/'retained-jvm-results.json')
assert jvm==snapshot['retained_jvm']==read(RAW/'terminal.json')['retained_jvm']
assert jvm['source_commit']==SOURCE and jvm['library_commit']==LIBRARY and jvm['jvm_rerun'] is False
assert jvm['failure_source_after_sha256']==jvm['recovery_source_before_sha256']==run['source_before_sha256']==run['source_after_sha256']
assert sha(RAW/'retained-jvm/jvm-result.json')==jvm['result_sha256']
assert read(RAW/'retained-jvm/jvm-result.json')==jvm['result'] and jvm['result']['exit_code']==0
assert hashlib.sha256(gzip.decompress((RAW/'retained-jvm/jvm.log.gz').read_bytes())).hexdigest()==jvm['result']['log_sha256']
assert sha(RAW/'retained-jvm/unit-test-summary.json')==jvm['summary_sha256']
unit_summary={}
for label in ('app','native-ui'):
    files=sorted((RAW/'unit-results'/label).glob('*.xml'));totals=dict(tests=0,errors=0,failures=0,skipped=0,suites=len(files))
    for p in files:
        tree=ET.parse(p).getroot();assert tree.tag=='testsuite'
        for key in ('tests','errors','failures','skipped'):totals[key]+=int(tree.attrib.get(key,0))
    assert totals==jvm['summary'][label]
    unit_summary[label]=totals
normalization=read(ADAPTER/'normalization-verification.json')
assert normalization['raw_source_files_verified_against_git']==1646 and normalization['raw_library_files_verified_against_git']==924
assert sha(ACTUAL/'control-uiqa.apk')==APK
canonical={}
for original,name in [('accepted.json','original-symbol-review-v8.json'),('binder-compatible.json','original-symbol-review-v8-binder.json')]:
    p=ACTUAL/name;assert not p.exists();shutil.copyfile(ATTEMPT/'final-v8'/original,p)
    assert sha(p)==sha(ATTEMPT/'final-v8'/original);canonical[name]=pin(p)

DEST.mkdir()
retained={}
for p in sorted(HERE.rglob('*')):
    if not p.is_file() or '__pycache__' in p.parts:continue
    relative=p.relative_to(HERE)
    if relative.parts[0]==ATTEMPT.name:relative=Path('attempt').joinpath(*relative.parts[1:])
    else:relative=Path('preparation')/relative
    retained[str(relative)]=retain(p,DEST/relative)
for name in ('packet.json','normalization-verification.json','provenance.json','snapshot.json','signing.json'):
    retained['normalization/'+name]=retain(ADAPTER/name,DEST/'normalization'/name)
for name in ('snapshot.json','transfer-manifest.json','provenance.json','terminal.json','qa-result.json','original-failure-reference.json','protected-failure-inputs.json','retained-jvm-results.json','retained-library-test-reference.json','retained-jvm/jvm-result.json','retained-jvm/unit-test-summary.json','resolved-model/final-shared-jar-proof.json','resolved-model/transfer-receipt.json','resolved-model/module.xml','resolved-model/uiQa.xml','resolved-model/uiQa-artifact-libraries.xml','resolved-model/uiQa-artifact-dependencies.xml','r8-tool.json','r8-version.json'):
    retained['raw-metadata/'+name]=retain(RAW/name,DEST/'raw-metadata'/name)
for p in sorted((ACTUAL/'abi-owned-transfer').iterdir()):
    assert p.suffix!='.b64'
    if p.is_file():retained['transfer/'+p.name]=retain(p,DEST/'transfer'/p.name)
for name in ('signing-receipt.json','signer-verification.txt','signing-exit.json','app-audit.json','app-audit-exit.json','transfer-receipt.json','transfer-spec.json','transfer-resumed-recovery1.json','transfer-paused-qa-failure.json'):
    retained['signing/'+name]=retain(ACTUAL/name,DEST/'signing'/name)
result=dict(schema=1,created_utc=datetime.now(timezone.utc).isoformat(),status='ACCEPTED_OFFLINE_ARTIFACT_IDENTITY',source_commit=SOURCE,library_commit=LIBRARY,candidate_sha256=APK,observer_sha256=accepted['observer']['sha256'],baseline_sha256=accepted['apps']['baseline']['sha256'],accepted_receipt=canonical['original-symbol-review-v8.json'],binder_receipt=canonical['original-symbol-review-v8-binder.json'],binder_validation=pin(ATTEMPT/'final-v8/binder-adapter-validation.json'),identity=accepted['identity'],counts=accepted['counts'],apk_dex=pin(HERE/'apk-dex-f23305fa/receipt.json'),test_results=dict(base_unit_passed=8,dependency_controls_passed=7,typed_unit_passed=8,initial_combined_unit_invocation_exit=1,corrected_typed_unit_exit=0,typed_api_controls=dict(total=12,positive=7,negative=5,failures=0),actual_binder_predicate=validation['actual_binder_validation']),stage_results=stages,raw_packet=dict(archive=pin(ACTUAL/'packet-transfer.tar.gz'),raw_directory=str(RAW),members=231,manifest=pin(RAW/'transfer-manifest.json'),snapshot=pin(RAW/'snapshot.json'),raw_names_and_bytes_preserved=True),source_verification=dict(control_files_matching_frozen_git=1646,library_files_matching_frozen_git=924,source_before_after_equal=True,same_recovery_mapping_config_build_model_association_verified=True),runtime_inventory_boundary=dict(actual_external_runtime_jar_observations=48,retained_original_shared_jars_matched=8,native_ui_actual_capture=normalization['native_ui_actual_capture'],retained_native_ui_payload=normalization['native_ui_runtime'],no_native_ui_payload_copy=True),recovery_provenance=dict(successful_QA_result=pin(RAW/'qa-result.json'),original_failure=pin(RAW/'original-failure-reference.json'),original_failure_reclassified=False,retained_JVM_xml_verified=unit_summary,jvm_rerun=False,new_library_runtime_claim=False),preserved_failures_and_gaps=[dict(stage='original e4 QA attempt',exit_code=1,reason='Captured daemon-stage failure remains failed/unclassified; successful same-source recovery is separate.'),dict(stage='unit invocation',exit_code=1,reason='15 base/dependency controls passed; typed.test_typed_review import failed because its sibling typed_review was absent from module search path. Original log retained; running the unchanged typed/test_typed_review.py directly passed the remaining eight controls.'),dict(stage='base',exit_code=2,reason='Original baseline compiled R8 configuration unavailable; not replaced or waived.'),dict(stage='typed',exit_code=2,reason='22 omitted entries per pairing require separately executed combined structure proof; no unknown fallback accepted.')],historical_lock_files_rehashed_unchanged=len(lock['files']),protected_previous_results_rehashed_unchanged=protected,actions=dict(rd='Narrow owned build-directory filename listing; named recovery receipt/QA-ready/terminal/failure metadata reads; four exact archive chunks. No process/cache inspection or mutation.',cm_access=False,app_gradle_native_build=False,proof_java_reader_compiled=True,large_APK_JAR_archive_copies_for_replay=False,only_new_owned_transport_base64_chunks_removed_after_verification=True),final_campaign_acceptance=False,production_readiness=False,limits=['Offline symbol/declaration identity only; no device, physical UI, workload, recovery or performance acceptance.','Five hidden SDK methods remain unverified.','Original baseline compiled configuration gap remains explicitly retained.','No access/invocation-kind, reflection or constant-behavior guarantee.','Retained JVM and library evidence is identified as prior evidence; no new runtime run claimed.'],retained_files=retained)
write(DEST/'result.json',result)
print(json.dumps(dict(result=pin(DEST/'result.json'),accepted=result['accepted_receipt'],binder=result['binder_receipt'],retained_files=len(retained),metadata_bytes=sum(row['retained']['bytes'] for row in retained.values())),indent=2))
