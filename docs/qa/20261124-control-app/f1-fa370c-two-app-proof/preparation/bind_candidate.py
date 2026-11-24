"""Bind actual signed F1 candidate and exact retained observer/baseline for replay."""
from pathlib import Path
import hashlib, json, zipfile, shutil
from prepare_rd_inputs_v2 import HERE, OUT as PREP, R, E, P, OBS, SOURCE, LIBRARY, pin, read, write

OUT=HERE/'replay-v1'
APK='e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53'
OBSERVER='9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f'
BASELINE='eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79'

def main():
    signed=pin(E/'artifacts/control-uiqa-signed.apk',APK);assert signed['bytes']==34564441
    raw=pin(E/'artifacts/control-uiqa-unsigned.apk','5e3aa6d321b850189a874d20cbed18d1a5ec15bc6ad12edc3002baa3597ed232');assert raw['bytes']==34547634
    audit_refs={}
    for n,h in [('app-audit.json','94c22486f36cb242250b7a352dda3ec2ca4f2728990ccf3219a5c84899dc620a'),('signing-receipt.json','55f22b30d7991e07dba86a0d05eefaf66ba0ffbe0ff34130bfdb3fc5253fc097'),('manifest.txt','97f1fcfb8479926470de47b675921f5dc16f4a763479b09cd8124a1ea0a28080'),('signer-verification.txt','e269f4db4cd69f6e6eb8197b4f7adf71b9665d2a498b8e73935dcc6243594149'),('signed-r8-pairing.json','01d9427897313e922f9e3870a949b6cb60a3f15e3ea70c1d0c6a5a5b8fb5c269')]:audit_refs[n]=pin(E/'signing'/n,h)
    sign=read(E/'signing/signing-receipt.json');audit=read(E/'signing/app-audit.json')
    assert sign['source_revision']==SOURCE and sign['library_revision']==LIBRARY and sign['signed_sha256']==APK and sign['unsigned_sha256']==raw['sha256']
    assert sign['unsigned_payload_entries_unchanged'] and sign['zipalign_16k_pass']
    cert='52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654'
    assert sign['certificate_sha256']==cert and audit['result']=='pass' and len(audit['apks'])==1
    app=audit['apks'][0];assert app['sha256']==APK and app['bytes']==signed['bytes'] and app['certificate_sha256']==cert
    assert app['package']=='app.smallthingz.control.uiqa.cloud' and app['version_code']==36 and app['debuggable'] is False and app['test_only'] is False and app['shell_profileable'] is True
    assert app['bootstrap_credential_assets']==[]
    for row in app['native_libraries']:
        assert row['abi']=='arm64-v8a' and all(s['alignment']>=16384 for s in row['load_segments'])
    with zipfile.ZipFile(raw['path']) as a,zipfile.ZipFile(signed['path']) as b:
        assert len(a.namelist())==len(set(a.namelist())) and len(b.namelist())==len(set(b.namelist()))
        assert set(b.namelist())-set(a.namelist())==set(sign['added_v1_signature_entries'])
        payload={n:hashlib.sha256(a.read(n)).hexdigest() for n in a.namelist()}
        assert all(hashlib.sha256(b.read(n)).hexdigest()==h for n,h in payload.items())
    observer=pin(OBS/'artifacts/control-usb-observer-signed.apk',OBSERVER);assert observer['bytes']==832289
    baseline=pin('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/control-baseline-eae.apk',BASELINE);assert baseline['bytes']==34339701
    original=read(HERE/'inputs/observer-bindings.json')
    groups={}
    for label in ('baseline','observer'):
        old=original['groups'][label]['artifacts'];art={}
        art['apk']=baseline if label=='baseline' else observer
        for name,suffix in [('mapping','mapping.txt.gz'),('rules','rules.pro'),('compiled_archive','compiled-models.tar.gz'),('source_snapshot','source-snapshot.json')]:
            if label=='observer' and name=='mapping':path=OBS/'proof-packet/mapping/uiQaAndroidTest/mapping.txt.gz'
            else:path=HERE/'inputs'/(label+'-'+suffix)
            art[name]=pin(path,old[name]['sha256'])
        art['abi']=pin(PREP/(label+'-abi-inputs.json'))
        if label=='baseline':art['configuration']=None
        groups[label]=dict(input_role=original['groups'][label]['input_role']+' Retained provenance; only hash-equal runtime/platform path keys relocated to RD.',artifacts=art)
    groups['candidate']=dict(input_role='Actual signed fa370c/a0 candidate; freshly captured runtime models and candidate compiled classes. Not the selected observer; no new observer export.',artifacts=dict(apk=signed,mapping=pin(P/'mapping.txt.gz'),configuration=pin(P/'configuration.txt.gz'),abi=pin(PREP/'candidate-abi-inputs.json'),rules=pin(P/'qa-app-proguard-rules.pro'),compiled_archive=pin(PREP/'candidate-compiled-models.tar.gz'),source_snapshot=pin(PREP/'candidate-source-snapshot.json')))
    bindings=dict(label='Exact F1 fa370c/a0 signed target e047 against baseline eae; retained9b observer adff/e17 built against e4/f233',stage='final_artifacts',helper=pin(HERE/'inputs/qa_shared_abi.py',original['helper']['sha256']),procedure=pin(HERE/'inputs/procedure.md',original['procedure']['sha256']),groups=groups)
    write(OUT/'bindings.json',bindings)
    write(OUT/'proof-input-binding.json',dict(status='BOUND_NOT_PROVEN',target_source_commit=SOURCE,target_library_commit=LIBRARY,observer_source_commit='adffb568dc02518e9e5538bf7fd04a9063756d4e',observer_library_commit='e17bec64e38a2d4f1758f993dc1199a57b321a1a',signed=signed,unsigned=raw,observer=observer,baseline=baseline,audit=audit_refs,payload_sha256=payload,prepared_capture=pin(PREP/'capture-verification.json'),path_adapter=pin(PREP/'path-adapter.json'),bindings=pin(OUT/'bindings.json'),source=pin(__file__),accepted=False))
    constants='from pathlib import Path\nimport json, hashlib\nSOURCE='+repr(SOURCE)+'\nLIBRARY='+repr(LIBRARY)+'\nOBSERVER='+repr(OBSERVER)+'\nBASELINE='+repr(BASELINE)+'\nAPK='+repr(APK)+'\nSOURCE_HASHES='+repr(pin(P/'source-hashes.json')['sha256'])+'\nEVIDENCE=Path('+repr(str(P))+')\n'
    constants+="assert hashlib.sha256((EVIDENCE/'source-hashes.json').read_bytes()).hexdigest()==SOURCE_HASHES\n"
    (OUT/'candidate_inputs.py').write_text(constants)
    # Preserve proof predicates; change only the actual target checkout and provenance descriptors.
    src=HERE/'original-code/assemble_acceptance.py';code=src.read_text()
    code=code.replace("'/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd'",repr(str(R)))
    code=code.replace("('capture-verification.json', 'model-path-adapter.json', 'export-receipt.json', 'candidate_inputs.py')","('proof-input-binding.json', 'proof-tool-path-adapter.json', 'candidate_inputs.py')")
    code=code.replace("'No app/baseline/native rebuild, RD operation or device action by this review.'","'RD host proof only; no app/baseline/native rebuild or device action by this review.'")
    code=code.replace('observer=base[\'artifacts\'][\'observer.apk\'], source_commit=SOURCE,','observer=base[\'artifacts\'][\'observer.apk\'], source_commit=SOURCE, library_commit=LIBRARY, observer_source_commit=\'adffb568dc02518e9e5538bf7fd04a9063756d4e\', observer_library_commit=\'e17bec64e38a2d4f1758f993dc1199a57b321a1a\',')
    (OUT/'assemble_acceptance.py').write_text(code)
    binder=(HERE/'original-code/make_binder_adapter.py').read_text().replace('final-semantic/','final-f1/')
    binder=binder.replace('/workspace/control/docs/qa/20261124-control-app/performance/campaign2-binding/bind.py',str(HERE/'inputs/binder.py'))
    binder=binder.replace('/workspace/control/.worktree/plugin-discovery-docs-v1/.tmp/common-v8-e4c20fb-proof/attempt-f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e/packet.json',str(P/'transfer-manifest.json'))
    (OUT/'make_binder_adapter.py').write_text(binder)
    write(OUT/'target-adapter-source.json',dict(source=pin(__file__),candidate_constants=pin(OUT/'candidate_inputs.py'),assembler=dict(original=pin(src),derived=pin(OUT/'assemble_acceptance.py')),binder=dict(original=pin(HERE/'original-code/make_binder_adapter.py'),derived=pin(OUT/'make_binder_adapter.py')),proof_executed=False))
    print(json.dumps(dict(bound=True,bindings=pin(OUT/'bindings.json'),candidate=signed,accepted=False)))

if __name__=='__main__':main()
