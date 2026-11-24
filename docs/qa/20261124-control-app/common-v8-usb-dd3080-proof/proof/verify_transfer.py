"""Verify exact read-only transfer, safe raw members, then remove only new b64 chunks."""
from pathlib import Path, PurePosixPath
import base64, hashlib, json, stat, tarfile
HERE=Path(__file__).resolve().parent
def digest(b): return hashlib.sha256(b).hexdigest()
def write(p,v):
    with p.open('x') as f: json.dump(v,f,indent=2);f.write('\n')
def main():
    request=json.loads((HERE/'transfer/request.json').read_text())
    archive=HERE/'usb-observer-proof-packet.tar.gz'
    chunks=[]
    with archive.open('xb') as out:
        for c in request['chunks']:
            p=Path(c['path'])
            assert p.parent==HERE/'transfer' and p.name=='chunk-'+str(c['index'])+'.b64'
            assert not p.is_symlink() and stat.S_ISREG(p.stat().st_mode)
            raw=p.read_bytes();encoded=raw.strip()
            assert len(encoded)==4*((c['bytes']+2)//3)
            decoded=base64.b64decode(encoded,validate=True);assert len(decoded)==c['bytes']
            out.write(decoded);chunks.append(dict(path=str(p),sha256=digest(raw),bytes=len(raw),decoded_bytes=len(decoded)))
    raw=archive.read_bytes()
    assert len(raw)==request['bytes'] and digest(raw)==request['sha']
    with tarfile.open(archive) as t:
        payloads={}
        for m in t:
            p=PurePosixPath(m.name)
            assert m.isfile() and not p.is_absolute() and '..' not in p.parts and str(p)==m.name and m.name not in payloads
            assert m.size<=10000000
            payloads[m.name]=t.extractfile(m).read()
        assert sum(map(len,payloads.values()))<16000000
    assert digest(payloads['transfer-manifest.json'])==request['manifest_sha256']
    assert digest(payloads['snapshot.json'])==request['snapshot_sha256']
    manifest=json.loads(payloads['transfer-manifest.json'])
    assert set(payloads)==set(manifest['files'])|{'transfer-manifest.json'}
    for name,row in manifest['files'].items():
        assert len(payloads[name])==row['bytes'] and digest(payloads[name])==row['sha256'] and row['stable_during_hash'] is True,name
    destination=HERE/'raw';destination.mkdir()
    for name,b in payloads.items():
        p=destination/name;p.parent.mkdir(parents=True,exist_ok=True)
        with p.open('xb') as f:f.write(b)
    for c in chunks:
        p=Path(c['path']);assert digest(p.read_bytes())==c['sha256'];p.unlink()
    report=dict(status='TRANSFER_VERIFIED_NOT_ABI_ACCEPTED',archive=dict(path=str(archive),sha256=digest(raw),bytes=len(raw)),members=len(payloads),expanded_bytes=sum(map(len,payloads.values())),manifest_sha256=request['manifest_sha256'],snapshot_sha256=request['snapshot_sha256'],raw_names_preserved=True,readonly_remote_path=request['remote'],removed_only_new_base64_chunks=chunks,source_sha256=digest(Path(__file__).read_bytes()))
    write(HERE/'transfer/completed.json',report);print(json.dumps(report))
if __name__=='__main__':main()
