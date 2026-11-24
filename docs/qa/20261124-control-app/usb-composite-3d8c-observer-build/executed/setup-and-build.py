import datetime,hashlib,json,os,shutil,subprocess,sys,tarfile,traceback
from pathlib import Path,PurePosixPath
ROOT=Path('/mnt/downloads/dev/ai/control')
OLD=ROOT/'.worktree/usb-lookup-observer-rd'
R=ROOT/'.worktree/usb-composite-observer-rd'
E=R/'.tmp/usb-composite-observer-20261124'
PACK=ROOT/'.tmp/usb-composite-observer-launch-20261124.tar.gz'
C='3d8c0c57e83ab33636f6cac4164e55d814f6aa90'
PARENT='adffb568dc02518e9e5538bf7fd04a9063756d4e'
os.umask(0o077)
def sha(p):return hashlib.sha256(Path(p).read_bytes()).hexdigest()
def run(args,cwd,log):
 with log.open('xb') as f:r=subprocess.run(args,cwd=cwd,stdout=f,stderr=subprocess.STDOUT)
 assert r.returncode==0,(args[0],r.returncode,str(log))
def save(p,j):
 with p.open('x') as f:json.dump(j,f,indent=2);f.write('\n')
def git(*a,cwd=OLD):return subprocess.check_output(['git','--no-optional-locks',*a],cwd=cwd,text=True).strip()
assert not R.exists()
assert git('rev-parse','HEAD')==PARENT and git('status','--porcelain','--untracked-files=no')==''
pre=ROOT/'.tmp/usb-composite-observer-setup-20261124';pre.mkdir()
print('SETUP_BEGIN '+str(R),flush=True)
run(['git','clone','--no-hardlinks','--no-checkout',str(OLD),str(R)],ROOT,pre/'clone.log')
E.mkdir(parents=True)
with tarfile.open(PACK,'r:gz') as t:
 members=t.getmembers();assert len(members)==len({x.name for x in members})
 for m in members:
  assert m.isfile() and not PurePosixPath(m.name).is_absolute() and '..' not in PurePosixPath(m.name).parts
  p=E/m.name;p.parent.mkdir(parents=True,exist_ok=True)
  with p.open('xb') as f:f.write(t.extractfile(m).read())
manifest=json.loads((E/'launch-pack-manifest.json').read_text())
for n,v in manifest.items():assert (E/n).stat().st_size==v['bytes'] and sha(E/n)==v['sha256'],n
freeze=json.loads((E/'observer-freeze.json').read_text());assert freeze['observer_source_commit']==C and freeze['parent_commit']==PARENT
run(['git','bundle','verify',str(E/'observer-source.bundle')],R,E/'bundle-verify.log')
run(['git','fetch',str(E/'observer-source.bundle'),'refs/heads/codex/usb-observer-composite-lookups-v2'],R,E/'bundle-import.log')
run(['git','checkout','--detach',C],R,E/'checkout.log')
assert git('rev-parse','HEAD',cwd=R)==C and git('rev-parse','HEAD^',cwd=R)==PARENT
assert git('status','--porcelain','--untracked-files=no',cwd=R)==''
assert git('diff','--name-only',PARENT,C,cwd=R).splitlines()==list(freeze['patch_after_files'])
assert all(sha(R/n)==h for n,h in freeze['patch_after_files'].items())
run(['git','fsck','--connectivity-only'],R,E/'fsck.log')
save(E/'source-import-receipt.json',{'source_commit':C,'parent_commit':PARENT,'exact_bundle_sha256':sha(E/'observer-source.bundle'),'bundle_verify_exit':0,'fetch_local_bundle_exit':0,'checkout_exit':0,'fsck_exit':0,'source_clean':True,'no_network_fetch':True,'created_utc':datetime.datetime.now(datetime.timezone.utc).isoformat()})
copies=[]
for rel in ['app/build','build/native-ui','.gradle','ui-ownership-lint/build']:
 src=OLD/rel;dst=R/rel;assert src.is_dir() and not dst.exists();dst.parent.mkdir(parents=True,exist_ok=True)
 run(['cp','-a','--reflink=auto',str(src),str(dst)],R,E/('copy-'+rel.replace('/','_').replace('.','')+'.log'))
 count=0
 for p in src.rglob('*'):
  if p.is_file() and not p.is_symlink():
   q=dst/p.relative_to(src);a=p.stat();b=q.stat();assert(a.st_dev,a.st_ino)!=(b.st_dev,b.st_ino);count+=1
 copies.append({'source':str(src),'destination':str(dst),'method':'cp -a --reflink=auto; no hardlinks introduced','exit_code':0,'independent_inodes_verified':count})
if (OLD/'local.properties').exists():shutil.copy2(OLD/'local.properties',R/'local.properties')
assert git('status','--porcelain','--untracked-files=no',cwd=R)=='' and git('rev-parse','HEAD')==PARENT
save(E/'setup-receipt.json',{'R':str(R),'source_commit':C,'parent_commit':PARENT,'predecessor':str(OLD),'copies':copies,'source_clean':True,'created_utc':datetime.datetime.now(datetime.timezone.utc).isoformat()})
print('SETUP_COMPLETE '+str(E),flush=True)
with (E/'driver.stdout').open('xb') as f:
 result=subprocess.run(['python3','-B','-u',str(E/'run-observer.py')],cwd=R,stdout=f,stderr=subprocess.STDOUT)
print('DRIVER_TERMINAL '+str(result.returncode),flush=True)
sys.exit(result.returncode)
