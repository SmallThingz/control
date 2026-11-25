"""Host-only exact binding check; no engine import, phase or admission."""
import hashlib
import importlib.util
import json
from pathlib import Path
import socket

HERE=Path(__file__).resolve().parent
def forbidden(*a,**k):raise AssertionError('network/device forbidden')
socket.socket=forbidden
socket.create_connection=forbidden
def sha(b):return hashlib.sha256(b).hexdigest()
manifest=json.loads((HERE/'transfer-manifest.json').read_bytes())
for name,d in manifest['files'].items():
 p=HERE/name
 assert p.is_file() and not p.is_symlink() and p.stat().st_size==d['bytes']
 assert sha(p.read_bytes())==d['sha256'],name
binding=json.loads((HERE/'binding.json').read_bytes())
prepared={}
for direction in ('to-baseline','restore-903'):
 path=HERE/direction/'app_update.py'
 spec=importlib.util.spec_from_file_location('host_only_'+direction.replace('-','_'),path)
 m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
 m.module=forbidden
 p=m.prepare(HERE/direction/'profile.actual.json')
 prepared[direction]=dict(wrapper_sha256=sha(path.read_bytes()),profile_sha256=m.PROFILE_SHA256,
                          predecessor_sha256=m.OLD,candidate=p['candidate'],observer_sha256=m.OBSERVER,
                          target_uid=m.UID,observer_uid=m.OBSERVER_UID)
artifacts={}
for role,d in binding['artifacts'].items():
 path=Path(d['rd_path']);h=hashlib.sha256();n=0
 with path.open('rb') as f:
  before=path.stat()
  for block in iter(lambda:f.read(1024*1024),b''):h.update(block);n+=len(block)
  after=path.stat()
 assert (before.st_ino,before.st_size,before.st_mtime_ns)==(after.st_ino,after.st_size,after.st_mtime_ns)
 assert h.hexdigest()==d['sha256'] and n==d['bytes']
 artifacts[role]=dict(path=str(path),sha256=h.hexdigest(),bytes=n)
proofs={}
for name,d in binding['proofs'].items():
 raw=Path(d['rd_path']).read_bytes()
 assert len(raw)==d['bytes'] and sha(raw)==d['sha256'],name
 proofs[name]=dict(path=d['rd_path'],sha256=sha(raw),bytes=len(raw))
result=dict(status='HOST_BINDING_READY_NO_DEVICE',manifest_sha256=sha((HERE/'transfer-manifest.json').read_bytes()),
            prepared=prepared,artifacts=artifacts,existing_proofs=proofs,network_forbidden=True,
            engine_imported=False,engine_phases_executed=False,admissions_generated=False,
            device_actions=False,build_sign_or_proof_replay=False)
out=HERE/'host-readback.json'
with out.open('x') as f:f.write(json.dumps(result,indent=2,sort_keys=True)+'\n')
out.chmod(0o600)
print(json.dumps(dict(path=str(out),bytes=out.stat().st_size,sha256=sha(out.read_bytes()),status=result['status'],result=result),sort_keys=True))
