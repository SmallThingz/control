from pathlib import Path
import ctypes,datetime,hashlib,json,os,shutil,stat,subprocess,traceback

RAM=Path('/dev/shm/control-native-cache-relocation-20261124-234340/.tmp')
PUBLIC=Path('/workspace/control/.tmp/control-native-cache-relocation-20261124-234340')
SOURCES=[(Path('/workspace/control/app/build/native/phone-bridge/release/build'),'host-release-build'),(Path('/workspace/control/app/build/native/phone-bridge/aarch64-linux-android/release/build/rmcp'),'arm64-release-rmcp')]
for p in [RAM.parent,RAM]:p.chmod(0o700)
os.umask(0o077)
def now():return datetime.datetime.now(datetime.timezone.utc).isoformat()
def save(p,value):
 with p.open('x') as f:json.dump(value,f,indent=2,sort_keys=True);f.write('\n');f.flush();os.fsync(f.fileno())
def digest(p):
 with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def no_writers():
 for name in ['cargo','rustc','rustdoc','sccache']:
  r=subprocess.run(['pgrep','-x',name],capture_output=True,text=True)
  assert r.returncode==1 and not r.stdout.strip(),('cloud writer present',name,r.stdout)
 lines=Path('/proc/locks').read_text().splitlines()
 for p in [SOURCES[0][0].parent/'.cargo-lock',SOURCES[1][0].parents[1]/'.cargo-lock']:
  if p.exists():
   s=p.stat();key=f'{os.major(s.st_dev):02x}:{os.minor(s.st_dev):02x}:{s.st_ino}'
   assert not [l for l in lines if key in l.split()],str(p)
 return now()
def snapshot(root):
 assert root.is_dir() and not root.is_symlink(),str(root)
 result={}
 for p in [root]+sorted(root.rglob('*')):
  a=p.lstat();assert stat.S_ISDIR(a.st_mode) or stat.S_ISREG(a.st_mode),str(p)
  row={'kind':'file' if stat.S_ISREG(a.st_mode) else 'directory','mode':stat.S_IMODE(a.st_mode),'uid':a.st_uid,'gid':a.st_gid,'mtime_ns':a.st_mtime_ns}
  attrs={n:hashlib.sha256(os.getxattr(p,n,follow_symlinks=False)).hexdigest() for n in sorted(os.listxattr(p,follow_symlinks=False))};row['xattrs_sha256']=attrs
  if row['kind']=='file':
   assert a.st_nlink==1 and p.suffix.lower() not in ['.apk','.aab'],str(p)
   row.update(bytes=a.st_size,sha256=digest(p))
  b=p.lstat();assert(a.st_dev,a.st_ino,a.st_size,a.st_mode,a.st_mtime_ns,a.st_ctime_ns)==(b.st_dev,b.st_ino,b.st_size,b.st_mode,b.st_mtime_ns,b.st_ctime_ns),str(p)
  result[str(p.relative_to(root))]=row
 return result
libc=ctypes.CDLL(None,use_errno=True)
renameat2=libc.renameat2
renameat2.argtypes=[ctypes.c_int,ctypes.c_char_p,ctypes.c_int,ctypes.c_char_p,ctypes.c_uint]
renameat2.restype=ctypes.c_int
assert shutil.rmtree.avoids_symlink_attacks
receipt={'schema':'control-authorized-cache-ram-relocation-v1','started_utc':now(),'scope':'exact two authorized regenerable Cargo cache directories only','root_authorized':True,'records':[],'moves_complete':False,'before_storage':{str(p):dict(zip(['total','used','free'],shutil.disk_usage(p))) for p in [Path('/workspace'),Path('/dev/shm')]}}
save(RAM/'start.json',receipt)
try:
 for source,name in SOURCES:
  dest=RAM/name;swap=source.parent/('.'+source.name+'-verified-relocation-20261124-234340')
  assert not dest.exists() and not swap.exists() and not swap.is_symlink()
  checked=no_writers();origin=source.lstat();before=snapshot(source)
  save(RAM/(name+'-before.json'),before)
  with (RAM/(name+'-copy.log')).open('xb') as f:r=subprocess.run(['cp','-a','--no-dereference',str(source),str(dest)],stdout=f,stderr=subprocess.STDOUT)
  assert r.returncode==0,(name,'copy failed')
  assert snapshot(dest)==before and snapshot(source)==before
  copied=now();checked=no_writers()
  save(RAM/(name+'-copy-verified.json'),{'source':str(source),'destination':str(dest),'source_identity':[origin.st_dev,origin.st_ino],'inventory':str(RAM/(name+'-before.json')),'inventory_sha256':digest(RAM/(name+'-before.json')),'file_hashes_permissions_ownership_mtime_xattrs_equal':True,'last_cloud_writer_check_utc':checked,'copy_verified_utc':copied})
  os.symlink(str(dest),swap)
  save(RAM/(name+'-exchange-dispatch.json'),{'source':str(source),'staged_symlink':str(swap),'destination':str(dest),'dispatch_utc':now(),'operation':'renameat2 RENAME_EXCHANGE, same-parent atomic directory/symlink exchange'})
  code=renameat2(-100,os.fsencode(source),-100,os.fsencode(swap),2)
  if code:raise OSError(ctypes.get_errno(),os.strerror(ctypes.get_errno()))
  assert source.is_symlink() and os.readlink(source)==str(dest) and source.resolve(strict=True)==dest
  old=swap.lstat();assert(old.st_dev,old.st_ino)==(origin.st_dev,origin.st_ino)
  assert snapshot(swap)==before and snapshot(dest)==before and snapshot(source.resolve(strict=True))==before
  save(RAM/(name+'-exchange-verified.json'),{'original_path':str(source),'RAM_destination':str(dest),'original_copy_pending_removal':str(swap),'original_copy_hashes_and_permissions_verified':True,'resolved_original_path_hashes_and_permissions_verified':True,'verified_utc':now()})
  no_writers()
  assert swap.is_dir() and not swap.is_symlink() and(swap.stat().st_dev,swap.stat().st_ino)==(origin.st_dev,origin.st_ino)
  shutil.rmtree(swap)
  assert not swap.exists() and source.is_symlink() and snapshot(dest)==before
  row={'original_path':str(source),'RAM_destination':str(dest),'original_is_symlink':True,'verified_regular_files':sum(v['kind']=='file' for v in before.values()),'verified_directories':sum(v['kind']=='directory' for v in before.values()),'logical_file_bytes':sum(v.get('bytes',0) for v in before.values()),'manifest_path':str(RAM/(name+'-before.json')),'manifest_sha256':digest(RAM/(name+'-before.json')),'full_sha256_permissions_ownership_mtime_xattrs_verified':True,'only_verified_original_cache_copy_removed':True,'last_cloud_writer_check_utc':checked,'finished_utc':now()}
  save(RAM/(name+'-complete.json'),row);receipt['records'].append(row)
 receipt.update(moves_complete=True,finished_utc=now(),after_storage={str(p):dict(zip(['total','used','free'],shutil.disk_usage(p))) for p in [Path('/workspace'),Path('/dev/shm')]})
 receipt['observed_overlay_free_change']=receipt['after_storage']['/workspace']['free']-receipt['before_storage']['/workspace']['free']
 receipt['space_measurement_note']='Observed before/after filesystem space includes concurrent unrelated writes.'
 save(RAM/'receipt.json',receipt)
 PUBLIC.mkdir(mode=0o700)
 with (PUBLIC/'receipt.json').open('xb') as f:f.write((RAM/'receipt.json').read_bytes())
 assert digest(PUBLIC/'receipt.json')==digest(RAM/'receipt.json')
 print(json.dumps({'status':'COMPLETE','receipt':str(PUBLIC/'receipt.json'),'receipt_sha256':digest(PUBLIC/'receipt.json'),'records':receipt['records'],'observed_overlay_free_change':receipt['observed_overlay_free_change'],'overlay_free_after':receipt['after_storage']['/workspace']['free']},indent=2))
except BaseException as e:
 receipt.update(error_type=type(e).__name__,error=str(e),failed_utc=now())
 save(RAM/'failure.json',receipt)
 traceback.print_exc()
 raise
