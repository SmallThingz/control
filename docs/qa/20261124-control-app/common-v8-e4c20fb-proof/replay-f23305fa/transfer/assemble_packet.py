#!/usr/bin/env python3
"""Decode four exact owned chunks, verify archive, and safely retain raw names."""
import base64
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import stat
import tarfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
EXPECTED = '53ed4f71796aced8deda05cdf04354043ef17e85b8086730a551eafb3e8b0441'
BYTES = 2056809

def sha(p):
    h = hashlib.sha256()
    with p.open('rb') as stream:
        for block in iter(lambda: stream.read(1048576), b''):h.update(block)
    return h.hexdigest()

def pin(p):
    s=p.lstat()
    assert stat.S_ISREG(s.st_mode) and not p.is_symlink()
    return dict(path=str(p),bytes=s.st_size,sha256=sha(p),device=s.st_dev,inode=s.st_ino)

os.umask(0o077)
archive=ROOT/'packet-transfer.tar.gz';raw=ROOT/'build-evidence'
assert not archive.exists() and not raw.exists()
chunks=[]
with archive.open('xb') as stream:
    for i in range(4):
        p=HERE/f'packet-{i}.b64';record=pin(p);encoded=p.read_bytes().strip()
        count=min(524288,BYTES-i*524288)
        assert len(encoded)==4*((count+2)//3)
        data=base64.b64decode(encoded,validate=True);assert len(data)==count
        stream.write(data);record.update(index=i,decoded_bytes=count);chunks.append(record)
assert archive.stat().st_size==BYTES and sha(archive)==EXPECTED
with tarfile.open(archive,'r:gz') as tar:
    members=tar.getmembers();assert len(members)==231
    names=set();total=0
    for member in members:
        p=PurePosixPath(member.name)
        assert member.isfile() and not p.is_absolute() and '..' not in p.parts
        assert str(p)==member.name and member.name not in names
        names.add(member.name);total+=member.size
    assert total<20000000
    raw.mkdir(mode=0o700)
    for member in members:
        p=raw/member.name;p.parent.mkdir(parents=True,exist_ok=True,mode=0o700)
        assert not any(x.is_symlink() for x in (p,*p.parents))
        source=tar.extractfile(member);assert source is not None
        with p.open('xb') as target:
            for block in iter(lambda:source.read(1048576),b''):target.write(block)
        assert p.stat().st_size==member.size
manifest=raw/'transfer-manifest.json';snapshot=raw/'snapshot.json'
assert sha(manifest)=='aec7ec76988365d0120f62453cf53bb3b5f82828e67401d2d43d7769b739c69d'
assert sha(snapshot)=='5627261c99cda771e8bc0f653a6f4e1a1be8fab6c8493ac69fc4aaa36a51e6d5'
files=json.loads(manifest.read_text())['files']
assert names==set(files)|{'transfer-manifest.json'}
for name,binding in files.items():
    p=raw/name;assert p.stat().st_size==binding['bytes'] and sha(p)==binding['sha256'],name
report=dict(status='EXACT_RAW_PACKET_TRANSFER_VERIFIED',archive=pin(archive),raw_manifest=pin(manifest),snapshot=pin(snapshot),members=len(members),extracted_bytes=total,all_raw_member_hashes_match=True,raw_names_preserved=True,chunks=chunks,remote_scope='Read-only receipt and four exact archive byte ranges in owned e4 recovery directory; no process/cache/mutation operation',new_candidate_acceptance=False)
with (HERE/'transfer-verification.json').open('x') as out:json.dump(report,out,indent=2);out.write('\n')
removed=[]
for record in chunks:
    p=Path(record['path']);assert pin(p)=={k:record[k] for k in ('path','bytes','sha256','device','inode')}
    p.unlink();removed.append(record)
with (HERE/'generated-chunk-removal.json').open('x') as out:json.dump(dict(reason='Only these four newly generated transport chunks, after archive/member verification',archive=pin(archive),removed=removed),out,indent=2);out.write('\n')
print(json.dumps({k:report[k] for k in ('status','archive','members','extracted_bytes')},indent=2))
