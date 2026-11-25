"""Import corrected pin/source in the lane's idle private worktree and preserve predecessor outputs."""
import datetime,hashlib,json,pathlib,shutil,subprocess
S=pathlib.Path(__file__).resolve().parent;F=json.loads((S/'source-freeze.json').read_text());R=pathlib.Path(F['R']);E=pathlib.Path(F['E'])
OLD=R/'.tmp/library-androidtest-outline-floating-20261125'
def sha(p):
    with pathlib.Path(p).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def git(*a,cwd=R):return subprocess.check_output(['git','--no-optional-locks',*a],cwd=cwd,text=True).strip()
def run(a,cwd=R):print(json.dumps(a),flush=True);subprocess.run(a,cwd=cwd,check=True)
def save(n,d):
    with (E/n).open('x') as f:json.dump(d,f,indent=2,sort_keys=True);f.write('\n')
assert json.loads((OLD/'terminal.json').read_text())['state']=='FAILED_PRESERVED'
assert json.loads((OLD/'library-test-build-result.json').read_text())['exit_code']==0
historical=json.loads((OLD/'historical-e8-artifacts.json').read_text())
assert all(sha(row['path'])==row['sha256'] for row in historical['files'].values())
assert git('rev-parse','HEAD')==F['parent_commit'] and not git('status','--porcelain','--untracked-files=no')
assert not E.exists();E.mkdir()
for name,key in [('candidate.bundle','bundle'),('library.bundle','library_bundle')]:assert sha(S/name)==F[key]['sha256']
run(['git','bundle','verify',str(S/'candidate.bundle')]);run(['git','fetch','--no-tags',str(S/'candidate.bundle'),F['branch']]);run(['git','checkout','--detach',F['source_commit']])
assert git('rev-parse','HEAD^')==F['parent_commit'] and git('rev-parse','HEAD^{tree}')==F['tree']
assert git('diff','--name-only',F['parent_commit'],F['source_commit'])=='third_party/native-ui/source.json'
assert sha(R/'third_party/native-ui/source.json')==F['source_pin_sha256']
G=R/'.tmp/gradle-home';oldlib=G/'caches/rc-kotlin-ui'/F['old_library_commit'];lib=G/'caches/rc-kotlin-ui'/F['library_commit']
assert not lib.exists();run(['git','clone','--no-hardlinks','--no-checkout',str(oldlib),str(lib)]);run(['git','bundle','verify',str(S/'library.bundle')],lib);run(['git','fetch','--no-tags',str(S/'library.bundle'),F['library_branch']],lib);run(['git','checkout','--detach',F['library_commit']],lib);run(['git','remote','set-url','origin','https://github.com/SmallThingz/kotlin-ui.git'],lib)
pin=json.loads((R/'third_party/native-ui/source.json').read_text());assert len(pin['files'])==931 and all(sha(lib/n)==h for n,h in pin['files'].items())
assert git('rev-parse','HEAD',cwd=lib)==F['library_commit'] and not git('status','--porcelain','--untracked-files=all',cwd=lib)
source=R/'build/native-ui'/F['old_library_commit'];dest=R/'build/native-ui'/F['library_commit'];assert source.is_dir() and not dest.exists()
run(['cp','-a','--reflink=auto',str(source),str(dest)])
count=0
for a in source.rglob('*'):
    if a.is_file() and not a.is_symlink():
        b=dest/a.relative_to(source);sa=a.stat();sb=b.stat();assert (sa.st_dev,sa.st_ino)!=(sb.st_dev,sb.st_ino) and sa.st_size==sb.st_size;count+=1
assert all(sha(row['path'])==row['sha256'] for row in historical['files'].values())
shutil.copy2(S/'source-freeze.json',E/'source-freeze.json')
save('setup-receipt.json',dict(source_commit=F['source_commit'],library_commit=F['library_commit'],source_pin_sha256=F['source_pin_sha256'],source_clean=not git('status','--porcelain','--untracked-files=no'),all931_hashes_verified=True,cache_copy_from=str(source),cache_copy_to=str(dest),copied_regular_files=count,independent_inodes=True,private_gradle_home_reused=str(G),e8_historical_hashes_unchanged=True,prior_terminal=str(OLD/'terminal.json'),no_build_dispatched=True,device_actions=False,finished=datetime.datetime.now(datetime.timezone.utc).isoformat()))
print('SETUP_COMPLETE_NO_BUILD_DISPATCH',flush=True)
