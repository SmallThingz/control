"""Compile only the test-only runner/fixture and standalone helper with retained tools.

No Gradle, D8/APK packaging, Android execution, dependency download or runtime cap.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess

os.umask(0o077)
ROOT = Path(__file__).resolve().parents[1]
BASE = '40b5aaf710af213eee30a5b2da619ee18d1e5da7'
parser = argparse.ArgumentParser()
parser.add_argument('--out', type=Path, required=True)
parser.add_argument('--helper', type=Path, required=True)
args = parser.parse_args()
args.out.mkdir(parents=True, exist_ok=False)
for name in ('java', 'kotlin', 'scratch'):
    (args.out/name).mkdir()


def desc(path):
    path = Path(path)
    with path.open('rb') as stream:
        sha = hashlib.file_digest(stream, 'sha256').hexdigest()
    return dict(path=str(path), bytes=path.stat().st_size, sha256=sha)


origin = Path('/dev/shm/kotlin-ui-owned-outline-halley-20261125/.tmp/outline-layout-review/compile-02/result.json')
prior = json.loads(origin.read_bytes())
for group in ('dependencies', 'compiler_inputs'):
    for path, sha in prior[group].items():
        assert desc(path)['sha256'] == sha, path
assert desc(prior['java']['path']) == prior['java']
assert subprocess.check_output(['git', 'diff', BASE, '--', 'src/main', 'build.gradle', 'gradle.properties'], cwd=ROOT) == b''
java = prior['java']['path']
javac = str(Path(java).with_name('javac'))
classpath = ':'.join(prior['dependencies'])
sources = [ROOT/'src/androidTest/java/smallthingz/ui/components'/name for name in (
    'NativeOutlineFloatingContract.java', 'NativeOutlineFloatingRunner.java',
    'NativeButtonOutlineLayoutIntegrationTest.kt', 'NativeMenuAccessibilityIntegrationTest.kt')]
sources.append(args.helper)
receipt = dict(state='running', production_base=BASE, sources=[desc(p) for p in sources],
               runner=desc(__file__), tools_origin=desc(origin), java=prior['java'], javac=desc(javac),
               dependencies=prior['dependencies'], compiler_inputs=prior['compiler_inputs'], results=[],
               device_actions=False, android_tests_executed=False, apk_build=False, timeout=None)
target = args.out/'result.json'


def save():
    target.write_text(json.dumps(receipt, indent=2)+'\n')


def run(name, argv):
    entry = dict(name=name, argv=argv, state='unknown')
    receipt['results'].append(entry); save()
    with (args.out/(name+'.stdout')).open('xb') as stdout, (args.out/(name+'.stderr')).open('xb') as stderr:
        done = subprocess.run(argv, stdout=stdout, stderr=stderr)
    entry.update(state='terminal', exit_code=done.returncode,
                 stdout=desc(args.out/(name+'.stdout')), stderr=desc(args.out/(name+'.stderr')))
    save()
    if done.returncode:
        receipt['state'] = 'terminal'; receipt['status'] = 'FAIL'; save()
        raise SystemExit(done.returncode)


save()
run('javac', [javac, '-J-XX:-UsePerfData', '-J-Djava.io.tmpdir='+str(args.out/'scratch'), '--release', '17',
              '-cp', classpath, '-d', str(args.out/'java'), str(sources[0]), str(sources[1]), str(args.helper)])
native = '/workspace/control/.tmp/control-final-107/build-evidence/native-ui-release-runtime.jar'
compiler = prior['argv'][prior['argv'].index('-cp')+1]
run('kotlin', [java, '-XX:-UsePerfData', '-Xmx512m', '-Djava.io.tmpdir='+str(args.out/'scratch'), '-cp', compiler,
               'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17',
               '-Xfriend-paths='+native, '-classpath', str(args.out/'java')+':'+classpath,
               '-d', str(args.out/'kotlin'), str(ROOT/'src/main/kotlin/smallthingz/ui/components/NativeMaterialButtonView.kt'),
               str(sources[2]), str(sources[3])])
receipt.update(state='terminal', status='PASS', sources_unchanged=[desc(p) for p in sources]==receipt['sources'],
               classfiles=[desc(p) for p in sorted(args.out.rglob('*.class'))],
               limits='Selected test sources compile against retained historical e17 APIs; no full library build or Android execution.')
save()
print(json.dumps(dict(status=receipt['status'], receipt=desc(target), results=[(r['name'],r['exit_code']) for r in receipt['results']])))
