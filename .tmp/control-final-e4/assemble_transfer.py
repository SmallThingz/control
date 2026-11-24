import base64
import datetime
import hashlib
import json
import os
from pathlib import Path

stage=Path(__file__).resolve().parent
spec=json.loads((stage/'transfer-spec.json').read_text())
target=Path(spec['local'])
assert target.parent==stage and not target.exists()
partial=target.with_name(target.name+'.transfer-partial')
pieces=[]
digest=hashlib.sha256()
with partial.open('xb') as output:
    for index,offset in enumerate(range(0,spec['bytes'],spec['chunk'])):
        path=Path(str(target)+'.part-'+str(index).zfill(3)+'.b64')
        raw=path.read_bytes()
        data=base64.b64decode(raw.strip(),validate=True)
        assert len(data)==min(spec['chunk'],spec['bytes']-offset)
        output.write(data)
        digest.update(data)
        pieces.append(dict(index=index,path=str(path),bytes=len(data),
                           base64_sha256=hashlib.sha256(raw).hexdigest()))
    output.flush()
    os.fsync(output.fileno())
assert partial.stat().st_size==spec['bytes'] and digest.hexdigest()==spec['sha256']
os.link(partial,target)
partial.unlink()
receipt=dict(source=spec['remote'],bytes=spec['bytes'],sha256=spec['sha256'],chunks=pieces,
             verified_utc=datetime.datetime.now(datetime.timezone.utc).isoformat(),
             generated_base64_chunks_removed_after_verification=False)
with (stage/'transfer-receipt.json').open('x') as stream:
    json.dump(receipt,stream,indent=2);stream.write('\n')
for piece in pieces:
    path=Path(piece['path'])
    assert hashlib.sha256(path.read_bytes()).hexdigest()==piece['base64_sha256']
    path.unlink()
with (stage/'generated-chunk-removal.json').open('x') as stream:
    json.dump(dict(removed=len(pieces),scope='verified generated base64 transport chunks only',
                   canonical_apk_preserved=True),stream,indent=2);stream.write('\n')
print(json.dumps(dict(bytes=spec['bytes'],sha256=spec['sha256'],chunks=len(pieces))))
