from pathlib import Path
import json,ast,hashlib
H=Path('/workspace/control/.worktree/plugin-discovery-docs-v1/.tmp/usb-dd3080-proof'); P=Path('.')
source='adffb568dc02518e9e5538bf7fd04a9063756d4e'; parent='dd3080a48a7a317eb1b7935ba13021ab46a8fe1a'; observer='9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f'
def replace(s,a,b):
 assert s.count(a)==1,(a,s.count(a));return s.replace(a,b)
s=(H/'verify_capture.py').read_text()
for a,b in [('SOURCE=\''+parent+'\'',"SOURCE='"+source+"'"),('control-usb-observer-e4-20261124','control-usb-lookup-observer-20261124'),('a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6',observer),('==2559898','==2575044'),("snapshot['class_count']==42","snapshot['class_count']==len(read(RAW/'compiled-class-inventory.json'))"),('d6ec6d3000b93c7e1623ab29039742d44ec3b8377539bd553e7d11e073b6d1d6','9a860db1bf9c40d175bcc4069a22071c24021470b09b6bb126dd8298bd10f5b8'),(".strip()==TARGET_SOURCE",".strip()=='"+parent+"'"),("['git','diff','--name-only',TARGET_SOURCE,SOURCE]","['git','diff','--name-only','"+parent+"',SOURCE]"),("assert delta==['app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPhysicalFloatingContractTest.java','app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPhysicalRunner.java']","assert delta==['app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPhysicalPerfTest.java']"),('len(old)==716','len(old)==726'),("protected=read(RAW/'protected-compiled-classes-before.json');assert protected==read(RAW/'protected-compiled-classes-after.json') and len(protected)==19","protected=read(RAW/'metrics-compiled-classes-before.json');assert protected==read(RAW/'metrics-compiled-classes-after.json') and len(protected)==13\n    assert provenance['old_canonical_compiled_evidence_unchanged'] is True\n    assert read(RAW/'compiled-metrics-preservation.json')['metrics_classes_identical'] is True"),('2a981122915728486a4f47af7acddca74e0e27da72b24efcbeca556b63d2d389','3a8e694093670b1ef0f23102c8ef05e16bd375aa095b62c3c625147792ed2838'),("raw['bytes']==823773","raw['bytes']==825325")]:s=replace(s,a,b)
s=s.replace('to dd3080','to adffb568 (parent dd3080)'); ast.parse(s);(P/'verify_capture.py').write_text(s)
e=json.loads((H/'expected.json').read_text());e.update(state='ACTUAL_BUILD_SIGN_AUDIT_PACKET_BOUND_PROOF_PENDING',source_commit=source,source_parent=parent);e['source_blob_sha256']['app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPhysicalPerfTest.java']='3d46e187977a15039999dec942a086839ec2e47f38a74f42687a6a216ffd3524';e.pop('reported_raw_observer');e.pop('reported_sourcepack');(P/'expected.json').write_text(json.dumps(e,indent=2)+'\n')
s=(H/'prepare_export.py').read_text()
s=replace(s,"HISTORY=HERE.parent/'common-v7-symbol-review'","HISTORY=Path('/workspace/control/.worktree/plugin-discovery-docs-v1/.tmp/common-v7-symbol-review')")
s=replace(s,"OLD=HERE.parent/'common-v8-e4c20fb-proof'/'attempt-f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'","OLD=Path('/workspace/control/.worktree/plugin-discovery-docs-v1/.tmp/common-v8-e4c20fb-proof/attempt-f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e')")
s=replace(s,'d7f47765fa8868b93a1150067188d062ccba2c7fbc097c279c226bdee3c9bd42','3b381507143ec6e644874826f50451131b5929a053f2b13977df55f554eac31b')
s=s.replace('USB observer a78a1dfa built dd3080/e17','USB semantic observer 9b752d1c built adffb568/e17').replace('Actual USB dd3080 observer','Actual USB adffb568 observer')
s=replace(s,"        p=HERE/name;p.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(OLD/name,p)","        p=HERE/name;assert p.is_file()  # Already pinned derivation; preserve reviewed no-build typed adapter.")
s=s.replace('final-usb','final-semantic')
ast.parse(s);(P/'prepare_export.py').write_text(s)
s=(H/'make_binder_adapter.py').read_text().replace('final-usb','final-semantic');ast.parse(s);(P/'make_binder_adapter.py').write_text(s)
print('Derived capture/export/binder with actual measurements; no proof execution')
print('class inventory type/len',type(json.loads((P/'raw/compiled-class-inventory.json').read_text())).__name__,len(json.loads((P/'raw/compiled-class-inventory.json').read_text())))
