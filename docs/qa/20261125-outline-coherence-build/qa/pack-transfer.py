import datetime,gzip,hashlib,json,os,tarfile
from pathlib import Path
R=Path('/mnt/downloads/dev/ai/control/.worktree/outline-coherence-qa-rd')
E=R/'.tmp/qa-build-outline-coherence-20261125'
P=E/'packet'
APP='c73aef34ddfb4e1be5cac5e36cd4a0a62b79460f'
LIB='40b5aaf710af213eee30a5b2da619ee18d1e5da7'
os.umask(0o077)
def sha(p):
 h=hashlib.sha256()
 with Path(p).open('rb') as f:
  for b in iter(lambda:f.read(1048576),b''):h.update(b)
 return h.hexdigest()
snapshot=json.loads((P/'snapshot.json').read_text())
assert snapshot['source_commit']==APP and snapshot['library_commit']==LIB and snapshot['source_unchanged'] and not snapshot['blockers']
assert snapshot['R']==str(R) and snapshot['run_binding']['run_directory']==str(E)
assert snapshot['jvm_rerun'] is True and snapshot['new_candidate_jvm']['new_candidate_result']
raw=json.loads((P/'transfer-manifest.json').read_text())
assert raw['R']==str(R) and raw['source_commit']==APP and raw['library_commit']==LIB
files={}
for p in sorted(P.rglob('*')):
 if p.is_file():
  assert not p.is_symlink()
  name=p.relative_to(P).as_posix();files[name]={'bytes':p.stat().st_size,'sha256':sha(p)}
assert set(raw['files'])==set(files)-{'transfer-manifest.json'}
for name,row in raw['files'].items():assert row==files[name]
target=E/'packet-transfer.tar.gz'
with target.open('xb') as out,gzip.GzipFile(filename='',fileobj=out,mode='wb',mtime=0) as gz,tarfile.open(fileobj=gz,mode='w|') as tar:
 for name,row in files.items():
  p=P/name;tar.add(p,arcname=name,recursive=False)
  assert sha(p)==row['sha256'] and p.stat().st_size==row['bytes']
target.chmod(0o400)
seen={}
with tarfile.open(target,'r:gz') as tar:
 for member in tar:
  assert member.isfile()
  f=tar.extractfile(member);h=hashlib.sha256()
  for b in iter(lambda:f.read(1048576),b''):h.update(b)
  seen[member.name]={'bytes':member.size,'sha256':h.hexdigest()}
assert seen==files
receipt={'schema':1,'R':str(R),'source_commit':APP,'library_commit':LIB,'run_binding':snapshot['run_binding'],
 'archive_path':str(target),'bytes':target.stat().st_size,'sha256':sha(target),'members':len(files),
 'raw_packet':str(P),'member_paths':'relative to raw packet; no renaming','raw_packet_unchanged':True,
 'snapshot_sha256':sha(P/'snapshot.json'),'raw_transfer_manifest_sha256':sha(P/'transfer-manifest.json'),
 'capture_script_sha256':sha(E/'capture-build.py'),'archive_script_sha256':sha(E/'pack-transfer.py'),
 'actual_transfer_performed':False,'round_trip_member_hashes_verified':True,'jvm_rerun':True,
 'created_utc':datetime.datetime.now(datetime.timezone.utc).isoformat()}
p=E/'packet-transfer-receipt.json'
with p.open('x') as f:json.dump(receipt,f,sort_keys=True,indent=2);f.write('\n');f.flush();os.fsync(f.fileno())
p.chmod(0o400)
print(json.dumps(receipt,sort_keys=True))

