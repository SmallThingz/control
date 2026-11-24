#!/usr/bin/env python3
"""Root-authorized explicit loose-object packing; no gc, ref rewrite or unreachable pruning."""
from pathlib import Path
import hashlib,json,os,re,subprocess,time,zlib
ROOT=Path('/workspace/control')
OUT=ROOT/'.tmp/control-git-object-packing-20261124'
COMMON=ROOT/'.git'
OBJECTS=COMMON/'objects'
BATCH='batch-06'
def sha(raw):return hashlib.sha256(raw).hexdigest()
def free():s=os.statvfs(ROOT);return s.f_bavail*s.f_frsize
def run(argv,**kw):return subprocess.run(argv,cwd=ROOT,capture_output=True,**kw)
def save(name,value):
 with (OUT/name).open('x') as f:json.dump(value,f,sort_keys=True,indent=2);f.write('\n')
def refs():
 p=run(['git','for-each-ref','--format=%(refname) %(objectname)'])
 assert p.returncode==0
 return sha(p.stdout)
assert not (OUT/(BATCH+'.json')).exists() and not (OUT/(BATCH+'.started.json')).exists()
assert run(['git','rev-parse','--git-common-dir']).stdout.strip()==b'.git'
before_free=free()
before_refs=refs()
before_head=run(['git','rev-parse','HEAD']).stdout.decode().strip()
index_sha=sha((COMMON/'index').read_bytes())
old_packs={p.name:{'bytes':p.stat().st_size,'sha256':sha(p.read_bytes())} for p in (OBJECTS/'pack').iterdir() if p.is_file()}
rows=[]
for directory in OBJECTS.iterdir():
 if directory.is_dir() and re.fullmatch('[0-9a-f]{2}',directory.name):
  for f in directory.iterdir():
   if not f.is_symlink() and f.is_file() and re.fullmatch('[0-9a-f]{38}',f.name):
    oid=directory.name+f.name;raw=zlib.decompress(f.read_bytes())
    assert hashlib.sha1(raw).hexdigest()==oid,oid
    header,body=raw.split(b'\0',1);kind,size=header.decode().split(' ')
    assert kind in ('blob','tree','commit','tag') and len(body)==int(size)
    st=f.stat();rows.append({'oid':oid,'type':kind,'bytes':int(size),'loose_bytes':st.st_size,'allocated_bytes':st.st_blocks*512})
rows.sort(key=lambda x:x['oid'])
assert rows
ids=''.join(x['oid']+'\n' for x in rows).encode()
inventory=OUT/(BATCH+'.objects.json')
save(inventory.name,rows)
with (OUT/(BATCH+'.oids')).open('xb') as f:f.write(ids)
save(BATCH+'.started.json',{'time_ns':time.time_ns(),'free_before':before_free,'object_count':len(rows),'inventory_sha256':sha(inventory.read_bytes()),'object_ids_sha256':sha(ids),'refs_sha256':before_refs,'head':before_head,'index_sha256':index_sha,'scope':'Only explicit current loose objects; old pack files and canonical worktree files preserved.'})
receipt={'schema':'control-explicit-loose-object-pack-v1','repo':str(ROOT),'objects':len(rows),'loose_compressed_bytes':sum(x['loose_bytes'] for x in rows),'loose_allocated_bytes':sum(x['allocated_bytes'] for x in rows),'free_before':before_free,'inventory':{'path':str(inventory),'sha256':sha(inventory.read_bytes())},'object_ids_sha256':sha(ids),'head_before':before_head,'refs_before_sha256':before_refs,'index_before_sha256':index_sha,'old_pack_files':old_packs,'scope':'No gc, unreachable prune, history/ref/index rewrite, cache or canonical artifact removal. Standard prune-packed removes redundant loose copies only after pack verification.'}
try:
 argv=['git','pack-objects','--threads=1','--compression=9','--window=10','--depth=50',str(OBJECTS/'pack/pack')]
 result=run(argv,input=ids)
 receipt['pack_command']=argv;receipt['pack_exit_code']=result.returncode;receipt['pack_stderr_sha256']=sha(result.stderr)
 (OUT/(BATCH+'.pack.stderr')).write_bytes(result.stderr)
 assert result.returncode==0,result.stderr.decode(errors='replace')
 pack_id=result.stdout.decode().strip();assert re.fullmatch('[0-9a-f]{40}',pack_id)
 receipt['pack_hash']=pack_id
 pack=OBJECTS/'pack'/('pack-'+pack_id+'.pack');idx=pack.with_suffix('.idx')
 receipt['pack_bytes']=pack.stat().st_size;receipt['pack_sha256']=sha(pack.read_bytes())
 receipt['index_bytes']=idx.stat().st_size;receipt['index_sha256']=sha(idx.read_bytes())
 verify=run(['git','verify-pack','-v',str(idx)])
 (OUT/(BATCH+'.verify.stdout')).write_bytes(verify.stdout)
 (OUT/(BATCH+'.verify.stderr')).write_bytes(verify.stderr)
 receipt['verify_exit_code']=verify.returncode;receipt['verify_stdout_sha256']=sha(verify.stdout);receipt['verify_stderr_sha256']=sha(verify.stderr)
 assert verify.returncode==0,verify.stderr.decode(errors='replace')
 verified=[]
 for line in verify.stdout.decode().splitlines():
  parts=line.split()
  if parts and re.fullmatch('[0-9a-f]{40}',parts[0]):
   assert len(parts)>=5 and parts[1] in ('blob','tree','commit','tag')
   verified.append(parts[0])
 assert len(verified)==len(rows) and set(verified)=={r['oid'] for r in rows}
 receipt['pack_contains_exact_inventory']=True
 for name,desc in old_packs.items():
  f=OBJECTS/'pack'/name
  assert f.is_file() and f.stat().st_size==desc['bytes'] and sha(f.read_bytes())==desc['sha256'],name
 receipt['prior_pack_files_unchanged_before_prune']=True
 prune=run(['git','prune-packed'])
 receipt['prune_packed_command']=['git','prune-packed'];receipt['prune_packed_exit_code']=prune.returncode
 receipt['prune_stdout_sha256']=sha(prune.stdout);receipt['prune_stderr_sha256']=sha(prune.stderr)
 assert prune.returncode==0,prune.stderr.decode(errors='replace')
 # Read content for every original object after redundant loose copies are removed.
 cat=run(['git','cat-file','--batch'],input=ids)
 receipt['object_readback_exit_code']=cat.returncode;assert cat.returncode==0
 pos=0;verified_content=0
 for row in rows:
  end=cat.stdout.index(b'\n',pos);parts=cat.stdout[pos:end].decode().split(' ');pos=end+1
  assert parts==[row['oid'],row['type'],str(row['bytes'])],parts
  body=cat.stdout[pos:pos+row['bytes']];pos+=row['bytes']
  assert len(body)==row['bytes'] and cat.stdout[pos:pos+1]==b'\n';pos+=1
  header=(row['type']+' '+str(row['bytes'])).encode()+b'\0'
  assert hashlib.sha1(header+body).hexdigest()==row['oid'];verified_content+=1
 assert pos==len(cat.stdout)
 receipt['objects_full_content_readback_sha1_verified']=verified_content
 receipt['cat_file_stdout_sha256']=sha(cat.stdout)
 receipt['original_loose_copies_remaining']=sum((OBJECTS/r['oid'][:2]/r['oid'][2:]).exists() for r in rows)
 receipt['refs_after_sha256']=refs();receipt['head_after']=run(['git','rev-parse','HEAD']).stdout.decode().strip()
 receipt['index_after_sha256']=sha((COMMON/'index').read_bytes())
 receipt['refs_unchanged']=receipt['refs_after_sha256']==before_refs
 receipt['head_unchanged']=receipt['head_after']==before_head
 receipt['index_unchanged']=receipt['index_after_sha256']==index_sha
 receipt['prior_pack_files_unchanged_after']=all((OBJECTS/'pack'/n).is_file() and sha((OBJECTS/'pack'/n).read_bytes())==v['sha256'] for n,v in old_packs.items())
 assert receipt['prior_pack_files_unchanged_after']
 receipt['status']='PACK_VERIFIED_REDUNDANT_LOOSE_PRUNED_ALL_ORIGINAL_CONTENT_READBACK'
except BaseException as error:
 receipt['status']='FAILED_PRESERVED';receipt['failure_type']=type(error).__name__;receipt['failure']=str(error)
 raise
finally:
 receipt['free_after']=free();receipt['space_gained_bytes']=receipt['free_after']-before_free
 receipt['completed_ns']=time.time_ns()
 save(BATCH+'.json',receipt)
 print(json.dumps({'receipt':str(OUT/(BATCH+'.json')),'receipt_sha256':sha((OUT/(BATCH+'.json')).read_bytes()),'status':receipt['status'],'objects':len(rows),'free_before':before_free,'free_after':receipt['free_after'],'space_gained_bytes':receipt['space_gained_bytes'],'pack_hash':receipt.get('pack_hash'),'pack_bytes':receipt.get('pack_bytes'),'readback':receipt.get('objects_full_content_readback_sha1_verified'),'refs_unchanged':receipt.get('refs_unchanged'),'index_unchanged':receipt.get('index_unchanged')}))
