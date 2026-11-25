"""Capture compact public receipts from this completed run; no builds or device access."""
from pathlib import Path
import datetime, gzip, hashlib, io, json, tarfile

R=Path('/mnt/downloads/dev/ai/control/.worktree/srgb-channel-qa-rd')
Q=R/'.tmp/qa-build-srgb-channel-20261125'
E=R/'.tmp/release-build-srgb-channel-20261125'
S=Path('/mnt/downloads/dev/ai/control/.tmp/srgb-channel-build-prep-20261125')
APP='7530138778fd37429fe5d9f00834b32426edfd2e'
LIB='7e4b0c382d255d4251e60c81306c35a2eeb1977d'
def sha(b): return hashlib.sha256(b).hexdigest()
def stable(p):
    a=p.stat(); b=p.read_bytes(); c=p.stat()
    assert (a.st_ino,a.st_size,a.st_mtime_ns)==(c.st_ino,c.st_size,c.st_mtime_ns)
    return b
assert json.loads((Q/'completed-handoff.json').read_text())['source_commit']==APP
assert json.loads((E/'signing-terminal.json').read_text())['exit_code']==0
files={}; rows=[]
def add(name,p,compress=False):
    b=stable(p); original=sha(b)
    if compress:b=gzip.compress(b,mtime=0)
    assert name not in files
    files[name]=b
    rows.append({'name':name,'original_path':str(p),'original_bytes':p.stat().st_size,'original_sha256':original,'bytes':len(b),'sha256':sha(b),'lossless_gzip':compress})
for name in ['run-build.py','run-release.py','sign-release.py','setup-and-build.py','source-freeze.json','prepared-scripts.json','publication.json','finalize-handoff.py','finalize-handoff-v2.py','reconcile-library-audit.py','archive-build.py']:
    add('prep/'+name,S/name)
for name in ['source-freeze.json','source-delta.json','source-import-receipt.json','setup-receipt.json','cache-copy-receipt.json','library-import-receipt.json','jvm-command.json','jvm-result.json','jvm-summary.json','qa-command.json','qa-result.json','terminal.json','preservation-check.json','provenance.json','toolchains.json','completed-handoff.json','lint-baseline-comparison.json','packet-transfer-receipt.json','capture-build.py','pack-transfer.py','packet/candidate-test-inventory.json','packet/native-ui-compiled-delta.json','packet/resolved-model/transfer-receipt.json','dispatch.json']:
    add('qa/'+name,Q/name)
for p in sorted((Q/'jvm-results').glob('*.xml')):add('qa/jvm-results/'+p.name,p)
for name in ['signing-request.json','signing-exit.json','signing-receipt.json','app-audit.json','app-audit-exit.json','signer-verification.txt','zipalign-verification.txt','manifest.txt','manifest-command.json','payload-pairing.json','signed-r8-pairing.json','native-payload-preservation.json']:
    add('qa/signing/'+name,Q/'signing'/name)
for name in ['provenance.json','release-command.json','release-result.json','root-runtime-gate.json','lint-summary.json','lint-baseline-comparison.json','signed-payload-pairing.json','signed-release-source-receipt.json','signing-terminal.json','release-capture-manifest.json','artifacts/control-arm64-v8a-current-audit.json','logs/public-manifest.log','logs/public-signer.log','logs/zipalign.log']:
    add('release/'+name,E/name)
for name,p in [('qa/logs/jvm.log.gz',Q/'logs/jvm.log'),('qa/logs/qa.log.gz',Q/'logs/qa.log'),('release/logs/release.log.gz',E/'logs/release.log'),('prep/setup.log.gz',S/'setup.log'),('qa/capture-build.py.log.gz',Q/'capture-build.py.log'),('qa/finalize-handoff-v2.log.gz',Q/'finalize-handoff-v2.log')]:add(name,p,True)
T=R/'.tmp/library-androidtest-srgb-channel-20261125'
for name in ['audit-reconciled-terminal.json','failure.log','library-test-apk-receipt.json','library-test-build-command.json','library-test-build-result.json','terminal.json','library-test.init.gradle','effective-config.json','public-signer-command.json','public-signer-result.json','manifest-xml-command.json','manifest-xml-result.json','test-class-javap-command.json','test-class-javap-result.json','protected-qa.json']:
    add('library-test/'+name,T/name)
for name in ['library-test-build','public-signer','manifest-badging','manifest-xml','test-class-javap']:
    add('library-test/logs/'+name+'.log.gz',T/'logs'/(name+'.log'),True)
add('qa/retained-library-host-tests.json',Q/'retained-library-host-tests.json')
for p in sorted(S.glob('resource-release*.json')):add('prep/'+p.name,p)
for p in sorted(Q.glob('*failure*.json')):add('qa/'+p.name,p)
index={'source_commit':APP,'library_commit':LIB,'R':str(R),'E':str(Q),'files':rows,'device_actions':False,'captured':datetime.datetime.now(datetime.timezone.utc).isoformat()}
files['archive-index.json']=(json.dumps(index,indent=2,sort_keys=True)+'\n').encode()
dest=Q/'public-build-archive.tar.gz'
with dest.open('xb') as raw:
    with gzip.GzipFile(fileobj=raw,mode='wb',mtime=0) as gz:
        with tarfile.open(fileobj=gz,mode='w') as t:
            for n,b in sorted(files.items()):
                i=tarfile.TarInfo(n);i.size=len(b);i.mode=0o644;i.mtime=0;t.addfile(i,io.BytesIO(b))
receipt={'path':str(dest),'bytes':dest.stat().st_size,'sha256':sha(stable(dest)),'members':len(files),'source_commit':APP,'library_commit':LIB}
with (Q/'public-build-archive-receipt.json').open('x') as f:json.dump(receipt,f,indent=2);f.write('\n')
print(json.dumps(receipt))
