#!/usr/bin/env python3
"""Verify the exact private packet and capture provenance; preserve all failures."""
from pathlib import Path, PurePosixPath
import gzip, hashlib, json, os, stat, subprocess, tarfile

HERE = Path(__file__).resolve().parent
ROOT = Path('/workspace/control')
AUDIT = ROOT / '.tmp/control-private-observer-e4-20261124'
RAW = HERE / 'raw'
SOURCE = 'e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIBRARY = 'e17bec64e38a2d4f1758f993dc1199a57b321a1a'
OBSERVER = '2fc8d4c993514f9ad04879a3e6c22752b85c75997812d1c027c0d99a726ce3a1'
TARGET = 'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'

def sha_bytes(b): return hashlib.sha256(b).hexdigest()
def sha(p):
    with Path(p).open('rb') as f: return hashlib.file_digest(f,'sha256').hexdigest()
def read(p): return json.loads(Path(p).read_text())
def pin(p, expected=None):
    p=Path(p).resolve(); before=p.stat()
    assert stat.S_ISREG(before.st_mode)
    digest=sha(p); after=p.stat()
    assert all(getattr(before,k)==getattr(after,k) for k in ('st_dev','st_ino','st_mode','st_size','st_mtime_ns','st_ctime_ns')) and (expected is None or expected==digest), str(p)
    return dict(path=str(p),sha256=digest,bytes=after.st_size)
def write(p,v):
    with Path(p).open('x') as f:json.dump(v,f,indent=2);f.write('\n')
def inventory(repo,revision,files):
    names=sorted(files)
    result=subprocess.run(['git','cat-file','--batch'],cwd=repo,input=''.join(revision+':'+n+'\n' for n in names).encode(),capture_output=True,check=True)
    data=result.stdout; offset=0
    for name in names:
        end=data.index(b'\n',offset); header=data[offset:end].decode().split()
        assert len(header)==3 and header[1]=='blob',name
        size=int(header[2]); start=end+1
        assert sha_bytes(data[start:start+size])==files[name],name
        assert data[start+size:start+size+1]==b'\n'
        offset=start+size+1
    assert offset==len(data)
    return len(names)

def main():
    # An earlier validation failure may leave verified raw bytes; never overwrite them.
    request=read(HERE/'transfer/request.json')
    archive=pin(HERE/'private-observer-proof-packet.tar.gz',request['sha'])
    assert archive['bytes']==request['bytes']==2540264
    with tarfile.open(archive['path']) as t:
        members=t.getmembers(); names=[]; payloads={}
        for m in members:
            q=PurePosixPath(m.name)
            assert m.isfile() and not q.is_absolute() and '..' not in q.parts and str(q)==m.name and m.name not in names
            names.append(m.name); payloads[m.name]=t.extractfile(m).read()
        manifest=json.loads(payloads['transfer-manifest.json'])
        assert sha_bytes(payloads['transfer-manifest.json'])=='243cc0460074262cf802a5eff6b5a50c1635bdebf42ae3d8e035da40ea2ac807'
        assert sha_bytes(payloads['snapshot.json'])=='b3596399402c64a4c8bc39312d292c5e88e38adb99972681aaa6acb7de01776c'
        assert set(names)==set(manifest['files'])|{'transfer-manifest.json'}
        for name,row in manifest['files'].items():
            assert len(payloads[name])==row['bytes'] and sha_bytes(payloads[name])==row['sha256'] and row['stable_during_hash'] is True,name
        snapshot=json.loads(payloads['snapshot.json'])
        for row in snapshot['captures']:
            b=payloads[row['stored_path']]
            assert len(b)==row['stored_bytes'] and sha_bytes(b)==row['stored_sha256']
            original=gzip.decompress(b) if row['compression']=='gzip' else b
            assert len(original)==row['original_bytes'] and sha_bytes(original)==row['original_sha256']
        RAW.mkdir(exist_ok=True)
        for name,b in payloads.items():
            p=RAW/name;p.parent.mkdir(parents=True,exist_ok=True)
            if p.exists(): assert p.read_bytes()==b, 'Previously extracted raw bytes changed'
            else:
                with p.open('xb') as f:f.write(b)
    for row in [manifest,snapshot]:
        assert row['source_commit']==SOURCE and row['library_commit']==LIBRARY
    assert snapshot['target_signed_qa_sha256']==TARGET and snapshot['runner']=='private'
    assert snapshot['missing_model_jar_paths']==[] and snapshot['class_count']==42 and snapshot['model_count']==8
    before,after=read(RAW/'source-before.json'),read(RAW/'source-after.json')
    assert before==after
    source_count=inventory(ROOT,SOURCE,before)
    library=read(RAW/'library-source-hashes.json')
    source_pin=read(RAW/'source/third_party/native-ui/source.json')
    assert source_pin['base_commit']==LIBRARY and source_pin['files']==library
    library_count=inventory(Path('/workspace/kotlin-ui'),LIBRARY,library)
    assert source_count==1646 and library_count==924
    provenance=read(RAW/'provenance.json');build=read(RAW/'build-result.json')
    assert provenance['source_commit']==SOURCE and provenance['library_commit']==LIBRARY
    assert provenance['build_result']==build and build['exit_code']==0
    assert '-PrcUiQaRunner=private' in build['argv'] and ':app:assembleUiQaAndroidTest' in build['argv']
    assert sha_bytes(gzip.decompress((RAW/'logs/observer-build.log.gz').read_bytes()))==build['log_sha256']
    assert provenance['source_unchanged'] is True and provenance['source_changes'] is False
    reconciliation=read(RAW/'preservation-reconciliation.json')
    assert reconciliation['original_protected_files_unchanged'] is True and reconciliation['changed']==[] and reconciliation['removed']==[]
    terminal=read(RAW/'terminal.json')
    audit=read(AUDIT/'signed-observer-audit.json')
    assert audit['artifact_audit_pass'] is True and audit['source_commit']==SOURCE and audit['library_commit']==LIBRARY
    assert audit['runner']=='dev.aicore.app.phone.qa.ControlPrivateDisplayRunner'
    assert audit['target_package']=='app.smallthingz.control.uiqa.cloud' and audit['package']=='app.smallthingz.control.uiqa.cloud.test'
    assert audit['certificate_sha256']=='52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654'
    signed=pin(audit['signed_apk']['path'],OBSERVER);target=pin(audit['target_apk']['path'],TARGET)
    raw=pin(audit['raw_apk']['path'],snapshot['built_observer']['sha256'])
    assert signed['bytes']==832289 and raw['bytes']==823929
    for file,key in [('signer-verification.txt','certificate_verification_sha256'),('manifest.txt','manifest_sha256'),('payload-pairing.json','payload_pairing_sha256')]:pin(AUDIT/file,audit[key])
    audit_refs={n:pin(AUDIT/n) for n in ['completed-handoff.json','signed-observer-audit.json','audit-metadata-reconciliation.json','signing-exit.json','signing.log','sign-driver.log','audit-finish.log','signing-request.json','sign-observer.py','finish-public-audit.py','payload-pairing.json','r8-map-pairing.json','manifest.txt','manifest-result.json','badging.txt','badging-result.json','signer-verification.txt','signer-verification-result.json','target-public-signer.txt','target-public-signer-result.json','zipalign-verification.txt','zipalign-verification-result.json','raw-transfer-receipt.json']}
    report=dict(status='CAPTURE_VERIFIED_NOT_ABI_ACCEPTED',source_commit=SOURCE,library_commit=LIBRARY,observer=signed,target=target,raw_observer=raw,archive=archive,raw_members=len(names),raw_bytes=sum(len(x) for x in payloads.values()),source_entries_matched_to_git=source_count,library_entries_matched_to_git=library_count,source_before_after_equal=True,build_result=build,original_terminal=terminal,preservation_reconciliation=reconciliation,audit_metadata_reconciliation=read(AUDIT/'audit-metadata-reconciliation.json'),public_audit_evidence=audit_refs,source=pin(__file__),runtime_or_abi_acceptance=False)
    write(HERE/'capture-verification.json',report)
    removed=[]
    for c in request['chunks']:
        p=Path(c['path']);assert p.parent==HERE/'transfer' and p.name=='chunk-'+str(c['index'])+'.b64'
        row=pin(p);p.unlink();removed.append(row)
    write(HERE/'transfer/completed.json',dict(archive=archive,members_verified=len(names),readonly_remote_path=request['remote'],chunks=request['chunks'],removed_only_new_base64_chunks=removed,source=pin(__file__)))
    print(json.dumps(dict(capture_verified=True,members=len(names),source_count=source_count,library_count=library_count,original_wrapper_terminal=terminal,free_bytes=os.statvfs(HERE).f_bavail*os.statvfs(HERE).f_frsize)))

if __name__=='__main__':main()
