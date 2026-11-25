#!/usr/bin/env python3
"""Exact closeIfOwned extraction plus real contract; tiny JVM Activity/Bundle doubles only."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
OWNED = Path('/dev/shm/codex-outline-floating-20261125')
OUT = OWNED / 'close-once-host-01'
RUNNER = ROOT / 'src/androidTest/java/smallthingz/ui/components/NativeOutlineFloatingRunner.java'
CONTRACT = ROOT / 'src/androidTest/java/smallthingz/ui/components/NativeOutlineFloatingContract.java'
TEMPLATE = ROOT / 'docs/qa/outline-floating-fixture-20261125/close-once-control-source.java'
JDK = Path('/workspace/android-toolchain/jdk')


def sha(data):
    return hashlib.sha256(data).hexdigest()


def describe(path):
    raw = Path(path).read_bytes()
    return dict(path=str(path), bytes=len(raw), sha256=sha(raw))


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--runner-sha256', required=True)
    args = p.parse_args()
    runner, contract, template = RUNNER.read_bytes(), CONTRACT.read_bytes(), TEMPLATE.read_bytes()
    if ROOT != OWNED / 'worktree' or sha(runner) != args.runner_sha256:
        p.error('Wrong worktree or runner changed; coordinate before running')
    text = runner.decode()
    methods = list(re.finditer(r'^    private boolean closeIfOwned\(Activity activity\) \{\n.*?^    \}\n', text, re.M | re.S))
    assert len(methods) == 1
    method = methods[0].group()
    fields = {}
    for name in ('ownedTasks', 'closeRequestedTasks', 'cleanupUnresolved'):
        lines = re.findall(r'^    private [^\n]*\b' + name + r'\b[^\n]*$', text, re.M)
        assert len(lines) == 1 and ';' in lines[0], name
        fields[name] = lines[0]
    assert template.count(b'/*__EXACT_RUNNER_FIELDS__*/') == template.count(b'/*__EXACT_CLOSE_METHOD__*/') == 1
    generated = template.replace(b'/*__EXACT_RUNNER_FIELDS__*/', '\n'.join(fields.values()).encode())
    generated = generated.replace(b'/*__EXACT_CLOSE_METHOD__*/', method.encode())
    os.umask(0o077)
    OUT.mkdir(exist_ok=False)
    for name in ('sources', 'classes', 'scratch'):
        (OUT / name).mkdir()
    (OUT / 'sources/NativeOutlineFloatingRunner.java').write_bytes(runner)
    (OUT / 'sources/NativeOutlineFloatingContract.java').write_bytes(contract)
    (OUT / 'sources/CloseOnceControl.java').write_bytes(generated)
    env = os.environ.copy()
    for key in ('JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'CLASSPATH'):
        env.pop(key, None)
    env.update(TMPDIR=str(OUT / 'scratch'), TMP=str(OUT / 'scratch'), TEMP=str(OUT / 'scratch'), LC_ALL='C')
    result = dict(status='in_progress', runner=describe(RUNNER), runner_sha256_before=sha(runner),
                  contract=describe(CONTRACT), template=describe(TEMPLATE), script=describe(Path(__file__).resolve()),
                  extracted_method=dict(name='closeIfOwned', sha256=sha(method.encode()), bytes=len(method.encode())),
                  extracted_fields={name: dict(source=line, sha256=sha(line.encode())) for name,line in fields.items()},
                  tools=[describe(JDK / name) for name in ('bin/java','bin/javac','release')],
                  operations=[], target_bytecode=17, focused_suite_runs=0, previous_suites_rerun=False,
                  android_runtime=False, device_calls=False, network=False,
                  limits=['Only the exact closeIfOwned method and its three field declarations are extracted; real Contract.canCloseOwnedTask is compiled unchanged.',
                          'Activity dispatch counter/throw, Bundle, requireMain, failureBundle and phase reporting are doubles.',
                          'Unknown-after-dispatch means the synthetic completion flag remains false; a true repeated return denotes authority, not completed cleanup.',
                          'No real Android close request, task removal, main-thread identity, onDestroy observation, final-cleanup loop or terminal receipt is executed.'])

    def save():
        (OUT / 'result.json').write_text(json.dumps(result, indent=2) + '\n')

    def execute(label, command):
        with (OUT / (label + '.stdout.log')).open('xb') as stdout, (OUT / (label + '.stderr.log')).open('xb') as stderr:
            done = subprocess.run([str(a) for a in command], cwd=ROOT, env=env, stdout=stdout, stderr=stderr)
        result['operations'].append(dict(label=label, argv=[str(a) for a in command], exit_code=done.returncode,
                                         stdout=describe(OUT / (label + '.stdout.log')), stderr=describe(OUT / (label + '.stderr.log'))))
        save()
        return done.returncode

    save()
    java = [JDK / 'bin/java', '-XX:-UsePerfData', '-Xmx128m', '-Djava.io.tmpdir=' + str(OUT / 'scratch')]
    code = execute('runtime-version', [*java, '-version'])
    if not code:
        code = execute('compile', [JDK / 'bin/javac', '-J-XX:-UsePerfData', '-J-Djava.io.tmpdir=' + str(OUT / 'scratch'),
                                  '--release', '17', '-d', OUT / 'classes', OUT / 'sources/NativeOutlineFloatingContract.java', OUT / 'sources/CloseOnceControl.java'])
    if not code:
        result['focused_suite_runs'] = 1
        code = execute('controls', [*java, '-cp', OUT / 'classes', 'smallthingz.ui.components.CloseOnceControl'])
        rows = [json.loads(line) for line in (OUT / 'controls.stdout.log').read_text().splitlines()]
        result['controls'], result['summary'] = rows[:-1], rows[-1]
        if not rows[-1].get('summary') or rows[-1]['tests'] != rows[-1]['passed']:
            code = 1
    result.update(status='PASS' if code == 0 else 'FAIL', exit_code=code, runner_sha256_after=sha(RUNNER.read_bytes()),
                  runner_unchanged=RUNNER.read_bytes() == runner, contract_unchanged=CONTRACT.read_bytes() == contract,
                  template_unchanged=TEMPLATE.read_bytes() == template)
    if not all(result[name] for name in ('runner_unchanged','contract_unchanged','template_unchanged')):
        result.update(status='FAIL', reason='source_changed_during_run')
        code = 1
    result['artifacts'] = [describe(path) for path in sorted(OUT.rglob('*')) if path.is_file() and path.name != 'result.json']
    save()
    print(json.dumps({'status': result['status'], 'summary': result.get('summary'), 'result': str(OUT / 'result.json')}))
    return code


if __name__ == '__main__':
    sys.exit(main())
