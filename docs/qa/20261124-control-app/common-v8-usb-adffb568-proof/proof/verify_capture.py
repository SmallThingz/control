"""Bind actual USB observer capture to adffb568 (parent dd3080) and unchanged target e4/e17."""
from pathlib import Path
import gzip,hashlib,json,stat,subprocess,zipfile
HERE=Path(__file__).resolve().parent
ROOT=Path('/workspace/control')
AUDIT=ROOT/'.tmp/control-usb-lookup-observer-20261124'
RAW=HERE/'raw'
SOURCE='adffb568dc02518e9e5538bf7fd04a9063756d4e'
TARGET_SOURCE='e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIBRARY='e17bec64e38a2d4f1758f993dc1199a57b321a1a'
OBSERVER='9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f'
TARGET='f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'
CERT='52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654'
def sha_bytes(b):return hashlib.sha256(b).hexdigest()
def sha(p):
    with Path(p).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def read(p):return json.loads(Path(p).read_text())
def write(p,v):
    with Path(p).open('x') as f:json.dump(v,f,indent=2);f.write('\n')
def pin(p,expected=None):
    p=Path(p).absolute();assert not any(q.is_symlink() for q in (p,*p.parents))
    before=p.stat();assert stat.S_ISREG(before.st_mode)
    digest=sha(p);after=p.stat()
    assert all(getattr(before,k)==getattr(after,k) for k in ('st_dev','st_ino','st_mode','st_size','st_mtime_ns','st_ctime_ns')) and (expected is None or expected==digest),str(p)
    return dict(path=str(p),sha256=digest,bytes=after.st_size)
def inventory(repo,revision,files):
    names=sorted(files)
    result=subprocess.run(['git','cat-file','--batch'],cwd=repo,input=''.join(revision+':'+n+'\n' for n in names).encode(),capture_output=True,check=True)
    data=result.stdout;offset=0
    for name in names:
        end=data.index(b'\n',offset);header=data[offset:end].decode().split()
        assert len(header)==3 and header[1]=='blob',name
        size=int(header[2]);start=end+1
        assert sha_bytes(data[start:start+size])==files[name],name
        assert data[start+size:start+size+1]==b'\n';offset=start+size+1
    assert offset==len(data);return len(names)
def main():
    transfer=read(HERE/'transfer/completed.json');request=read(HERE/'transfer/request.json')
    archive=pin(transfer['archive']['path'],request['sha']);assert archive['bytes']==request['bytes']==2575044
    pin(RAW/'transfer-manifest.json',request['manifest_sha256']);pin(RAW/'snapshot.json',request['snapshot_sha256'])
    manifest=read(RAW/'transfer-manifest.json');snapshot=read(RAW/'snapshot.json')
    for name,row in manifest['files'].items():assert pin(RAW/name,row['sha256'])['bytes']==row['bytes']
    for row in snapshot['captures']:
        b=(RAW/row['stored_path']).read_bytes();assert len(b)==row['stored_bytes'] and sha_bytes(b)==row['stored_sha256']
        original=gzip.decompress(b) if row['compression']=='gzip' else b
        assert len(original)==row['original_bytes'] and sha_bytes(original)==row['original_sha256']
    for row in (manifest,snapshot):
        assert row['source_commit']==SOURCE and row['target_source_commit']==TARGET_SOURCE and row['library_commit']==LIBRARY
    assert snapshot['target_signed_qa_sha256']==TARGET and snapshot['runner']=='physical'
    assert snapshot['missing_model_jar_paths']==[] and snapshot['class_count']==len(read(RAW/'compiled-class-inventory.json')) and snapshot['model_count']==8
    assert snapshot['model_generation_requested'] is False and snapshot['observed_jar_rows']==101
    before,after=read(RAW/'source-before.json'),read(RAW/'source-after.json');assert before==after
    assert sha(RAW/'source-before.json')=='9a860db1bf9c40d175bcc4069a22071c24021470b09b6bb126dd8298bd10f5b8'
    source_count=inventory(ROOT,SOURCE,before)
    library=read(RAW/'library-source-hashes.json');source_pin=read(RAW/'source/third_party/native-ui/source.json')
    assert source_pin['base_commit']==LIBRARY and source_pin['files']==library
    library_count=inventory(Path('/workspace/kotlin-ui'),LIBRARY,library);assert source_count==1646 and library_count==924
    assert subprocess.check_output(['git','rev-parse',SOURCE+'^'],cwd=ROOT,text=True).strip()=='dd3080a48a7a317eb1b7935ba13021ab46a8fe1a'
    delta=subprocess.check_output(['git','diff','--name-only','dd3080a48a7a317eb1b7935ba13021ab46a8fe1a',SOURCE],cwd=ROOT,text=True).splitlines()
    assert delta==['app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPhysicalPerfTest.java']
    expected=read(HERE/'expected.json')
    for p,h in expected['source_blob_sha256'].items():assert before[p]==h
    provenance=read(RAW/'provenance.json');build=read(RAW/'build-result.json');terminal=read(RAW/'terminal.json')
    assert provenance['source_commit']==SOURCE and provenance['target_source_commit']==TARGET_SOURCE and provenance['library_commit']==LIBRARY
    assert provenance['build_result']==build and build['exit_code']==terminal['exit_code']==0
    assert '-PrcUiQaRunner=physical' in build['argv'] and [x for x in build['argv'] if x.startswith(':')]==[':app:assembleUiQaAndroidTest']
    assert sha_bytes(gzip.decompress((RAW/'logs/observer-build.log.gz').read_bytes()))==build['log_sha256']
    assert provenance['source_unchanged'] is True and provenance['old_inputs_unchanged'] is True
    old=read(RAW/'protected-old-inputs-before.json');new=read(RAW/'protected-old-inputs-after.json')
    assert len(old)==726 and all(p in new and (r['bytes'],r['sha256'])==(new[p]['bytes'],new[p]['sha256']) for p,r in old.items())
    protected=read(RAW/'metrics-compiled-classes-before.json');assert protected==read(RAW/'metrics-compiled-classes-after.json') and len(protected)==13
    assert provenance['old_canonical_compiled_evidence_unchanged'] is True
    assert read(RAW/'compiled-metrics-preservation.json')['metrics_classes_identical'] is True
    audit_ref=pin(AUDIT/'signed-observer-audit.json','3a8e694093670b1ef0f23102c8ef05e16bd375aa095b62c3c625147792ed2838')
    audit=read(audit_ref['path'])
    assert audit['artifact_audit_pass'] is True and audit['source_commit']==SOURCE and audit['target_source_commit']==TARGET_SOURCE and audit['library_commit']==LIBRARY
    assert audit['runner']=='dev.aicore.app.phone.qa.ControlPhysicalRunner' and audit['certificate_sha256']==CERT
    assert audit['target_package']=='app.smallthingz.control.uiqa.cloud' and audit['package']=='app.smallthingz.control.uiqa.cloud.test'
    assert audit['geometry']=={k:v for k,v in expected['geometry'].items() if k!='window_contract'}
    assert audit['test_only_flag'] is False and audit['debuggable'] is False and audit['zipalign_16k_pass'] is True
    signed=pin(audit['signed_apk']['path'],OBSERVER);target=pin(audit['target_apk']['path'],TARGET)
    raw=pin(audit['raw_apk']['path'],snapshot['built_observer']['sha256'])
    assert signed['bytes']==832289 and raw['bytes']==825325
    for name,key in [('manifest.txt','manifest_sha256'),('signer-verification.txt','certificate_verification_sha256'),('payload-pairing.json','payload_pairing_sha256')]:pin(AUDIT/name,audit[key])
    signer=(AUDIT/'signer-verification.txt').read_text();assert 'Verifies' in signer.splitlines() and 'Number of signers: 1' in signer.splitlines() and 'certificate SHA-256 digest: '+CERT in signer
    assert read(AUDIT/'signing-exit.json')['exit_code']==0
    pairing=read(AUDIT/'payload-pairing.json')
    for label,ref in [('raw',raw),('signed',signed)]:
        with zipfile.ZipFile(ref['path']) as z:
            names=z.namelist();assert len(names)==len(set(names))
            entries={n:sha_bytes(z.read(n)) for n in names}
        assert entries==pairing[label+'_entries'] and pairing[label+'_sha256']==ref['sha256']
    assert pairing['non_signature_entries_unchanged'] is True
    audit_refs={p.name:pin(p) for p in AUDIT.iterdir() if p.is_file() and p.suffix not in ('.apk','.idsig')}
    report=dict(status='CAPTURE_VERIFIED_NOT_ABI_ACCEPTED',source_commit=SOURCE,target_source_commit=TARGET_SOURCE,library_commit=LIBRARY,observer=signed,target=target,raw_observer=raw,archive=archive,raw_members=transfer['members'],raw_bytes=transfer['expanded_bytes'],source_entries_matched_to_git=source_count,library_entries_matched_to_git=library_count,source_before_after_equal=True,source_delta=delta,build_result=build,original_terminal=terminal,protected_original_files=len(old),protected_classfiles=len(protected),public_audit_evidence=audit_refs,source=pin(__file__),runtime_or_abi_acceptance=False)
    write(HERE/'capture-verification.json',report);print(json.dumps({'capture_verified':True,'source_count':source_count,'library_count':library_count,'observer':signed,'runtime_or_abi_acceptance':False}))
if __name__=='__main__':main()
