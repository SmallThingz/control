import datetime, hashlib, json, os, shutil, subprocess, sys
from pathlib import Path

os.umask(0o077)
S = Path('/mnt/downloads/dev/ai/control/.tmp/srgb-channel-build-prep-20261125')
F = json.loads((S / 'source-freeze.json').read_text())
R, E = Path(F['R']), Path(F['E'])
SEED = Path('/mnt/downloads/dev/ai/control/.worktree/hidden-controller-qa-rd')

def digest(p):
    with Path(p).open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()

def run(args, cwd=S):
    print('COMMAND ' + json.dumps(args), flush=True)
    subprocess.run(args, cwd=cwd, check=True)

def git(*args, cwd=R):
    return subprocess.check_output(['git', '--no-optional-locks', *args], cwd=cwd, text=True).strip()

def save(name, value):
    with (E / name).open('x') as f:
        json.dump(value, f, indent=2, sort_keys=True)
        f.write('\n')

assert not R.exists(), 'Existing destination requires reconciliation, never automatic reuse'
assert git('rev-parse', 'HEAD', cwd=SEED) == F['parent_commit']
assert not git('status', '--porcelain', '--untracked-files=no', cwd=SEED)
bundle = S / 'candidate.bundle'
assert digest(bundle) == F['bundle']['sha256'] and bundle.stat().st_size == F['bundle']['bytes']
run(['git', 'clone', '--no-hardlinks', '--no-checkout', str(SEED), str(R)])
run(['git', 'bundle', 'verify', str(bundle)], R)
run(['git', 'fetch', '--no-tags', str(bundle), F['branch']], R)
run(['git', 'checkout', '--detach', F['source_commit']], R)
assert git('rev-parse', 'HEAD') == F['source_commit']
assert git('rev-parse', 'HEAD^') == F['parent_commit']
assert git('diff', '--name-only', F['parent_commit'], F['source_commit']).splitlines() == list(F['changed_paths'])
assert {p: digest(R / p) for p in F['changed_paths']} == F['changed_paths']
assert digest(R / 'third_party/native-ui/source.json') == F['source_pin_sha256']
E.mkdir(parents=True)
for name in ['source-freeze.json', 'run-build.py', 'capture-build.py', 'pack-transfer.py', 'library-test.init.gradle', 'run-library-test-build.py']:
    with (S / name).open('rb') as src, (E / name).open('xb') as dst:
        shutil.copyfileobj(src, dst)
    assert digest(S / name) == digest(E / name)
save('source-import-receipt.json', {'source_commit': F['source_commit'], 'parent_commit': F['parent_commit'], 'bundle_sha256': digest(bundle), 'changed_path_hashes': F['changed_paths'], 'clean': not git('status', '--porcelain', '--untracked-files=no'), 'source_pin_sha256': F['source_pin_sha256'], 'network_fetch': False})
copies = []
old_gh=SEED/'.tmp/gradle-home'
new_gh=R/'.tmp/gradle-home'
assert not new_gh.exists()
run(['cp','-a','--reflink=auto',str(old_gh),str(new_gh)])
# Preserve old cache: all subsequent Gradle and pin verification use this private copy.
save('cache-copy-receipt.json',{'source':str(old_gh),'destination':str(new_gh),'method':'cp -a --reflink=auto','source_mutated':False,'hardlink_copy_option':False})
oldlib=F['old_library_commit']
new_lc=new_gh/'caches/rc-kotlin-ui'/F['library_commit']
old_lc=new_gh/'caches/rc-kotlin-ui'/oldlib
assert not new_lc.exists()
run(['git','clone','--no-hardlinks','--no-checkout',str(old_lc),str(new_lc)])
library_bundle=S/'library.bundle'
assert digest(library_bundle)==F['library_bundle']['sha256']
run(['git','bundle','verify',str(library_bundle)],new_lc)
run(['git','fetch','--no-tags',str(library_bundle),F['library_branch']],new_lc)
run(['git','checkout','--detach',F['library_commit']],new_lc)
run(['git','remote','set-url','origin','https://github.com/SmallThingz/kotlin-ui.git'],new_lc)
pin=json.loads((R/'third_party/native-ui/source.json').read_text())
assert git('rev-parse','HEAD',cwd=new_lc)==F['library_commit'] and not git('status','--porcelain','--untracked-files=all',cwd=new_lc)
assert len(pin['files'])==928 and all(digest(new_lc/p)==h for p,h in pin['files'].items())
save('library-import-receipt.json',{'source':str(old_gh/'caches/rc-kotlin-ui'/oldlib),'destination':str(new_lc),'library_commit':F['library_commit'],'cache_copied':True,'bundle':str(library_bundle),'bundle_sha256':digest(library_bundle),'network_fetch':False,'all928_hashes_verified':True,'clean':True,'new_library_build_requested':True})
for name in ['app/build', '.gradle', 'ui-ownership-lint/build', 'build/native-ui/' + oldlib]:
    src=SEED/name
    target_name=name.replace('build/native-ui/'+oldlib,'build/native-ui/'+F['library_commit'])
    dst=R/target_name
    assert src.is_dir() and not src.is_symlink() and not dst.exists(), name
    dst.parent.mkdir(parents=True, exist_ok=True)
    run(['cp', '-a', '--reflink=auto', str(src), str(dst)])
    count = 0
    for original in src.rglob('*'):
        if original.is_file() and not original.is_symlink():
            copied = dst / original.relative_to(src)
            a, b = original.stat(), copied.stat()
            assert (a.st_dev, a.st_ino) != (b.st_dev, b.st_ino), str(original)
            assert a.st_size == b.st_size
            count += 1
    copies.append({'source': str(src), 'destination': str(dst), 'regular_files': count, 'independent_inodes': True})
seed_outputs = {}
for p in sorted((R / 'app/build/outputs').rglob('*')):
    if p.is_file():
        seed_outputs[p.relative_to(R).as_posix()] = {'bytes': p.stat().st_size, 'sha256': digest(p)}
save('seed-output-inventory.json', {'origin': str(SEED), 'source_commit': F['parent_commit'], 'historical_only': True, 'files': seed_outputs, 'originals_remain_in_seed': True})
save('setup-receipt.json', {'R': str(R), 'E': str(E), 'source_commit': F['source_commit'], 'library_commit': F['library_commit'], 'copies': copies, 'source_clean': not git('status', '--porcelain', '--untracked-files=no'), 'finished': datetime.datetime.now(datetime.timezone.utc).isoformat(), 'no_hardlinks': True, 'main_checkout_mutated': False})
with (E / 'driver.log').open('xb') as log:
    result = subprocess.run(['python3', '-B', str(E / 'run-build.py')], cwd=R, stdout=log, stderr=subprocess.STDOUT)
print('BUILD_DRIVER_TERMINAL', result.returncode, flush=True)
if result.returncode:sys.exit(result.returncode)
assert (S/'dispatch.json').is_file(), 'Actual dispatch receipt must be retained before capture'
shutil.copyfile(S/'dispatch.json',E/'dispatch.json')
RE=R/'.tmp/release-build-srgb-channel-20261125';RE.mkdir()
for name in ['run-release.py','sign-release.py']:shutil.copyfile(S/name,RE/name)
for label,script,log in [('capture',E/'capture-build.py',E/'capture-build.py.log'),('packet',E/'pack-transfer.py',E/'pack-transfer.py.log'),('library-test',E/'run-library-test-build.py',E/'library-test-driver.log'),('release',RE/'run-release.py',RE/'release-driver.log'),('release-sign-audit',RE/'sign-release.py',RE/'release-sign-audit-driver.log')]:
 print('START',label,datetime.datetime.now(datetime.timezone.utc).isoformat(),flush=True)
 with log.open('xb') as f:p=subprocess.run(['python3','-B',str(script)],cwd=R,stdout=f,stderr=subprocess.STDOUT)
 print('END',label,p.returncode,flush=True)
 if p.returncode:sys.exit(p.returncode)

