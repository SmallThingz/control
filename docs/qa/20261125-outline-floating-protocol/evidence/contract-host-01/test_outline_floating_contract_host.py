#!/usr/bin/env python3
"""Compile the real pure-Java contract and focused controls with the retained JDK only."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
OWNED = Path('/dev/shm/codex-outline-floating-20261125')
OUT = OWNED / 'contract-host-01'
SOURCE = ROOT / 'src/androidTest/java/smallthingz/ui/components/NativeOutlineFloatingContract.java'
CONTROL = ROOT / 'docs/qa/outline-floating-fixture-20261125/contract-control-source.java'
JDK = Path('/workspace/android-toolchain/jdk')


def sha(path):
    h = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(chunk)
    return h.hexdigest()


def describe(path):
    return dict(path=str(path), bytes=Path(path).stat().st_size, sha256=sha(path))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source-sha256', required=True, help='Reviewed current real contract SHA-256')
    args = parser.parse_args()
    if ROOT != OWNED / 'worktree':
        parser.error('Restricted to the assigned RAM worktree')
    if sha(SOURCE) != args.source_sha256:
        parser.error('Contract changed; coordinate before running')
    os.umask(0o077)
    OUT.mkdir(exist_ok=False)
    scratch, sources, classes = OUT / 'scratch', OUT / 'sources', OUT / 'classes'
    for path in (scratch, sources, classes):
        path.mkdir()
    source_copy, control_copy = sources / SOURCE.name, sources / 'NativeOutlineFloatingContractControl.java'
    source_copy.write_bytes(SOURCE.read_bytes())
    control_copy.write_bytes(CONTROL.read_bytes())
    assert sha(source_copy) == args.source_sha256
    env = os.environ.copy()
    for key in ('JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'CLASSPATH'):
        env.pop(key, None)
    env.update(TMPDIR=str(scratch), TMP=str(scratch), TEMP=str(scratch), LC_ALL='C')
    result = dict(status='in_progress', source=describe(SOURCE), control_source=describe(CONTROL),
                  script=describe(Path(__file__).resolve()), source_snapshot=describe(source_copy),
                  control_snapshot=describe(control_copy), target_bytecode=17,
                  tools=[describe(JDK / path) for path in ('bin/java', 'bin/javac', 'release', 'lib/modules', 'lib/server/libjvm.so')],
                  operations=[], android_runtime=False, device_calls=False, network=False,
                  focused_suite_runs=0,
                  limits=['Direct real Java contract on host HotSpot; no Android runner/helper or device execution.',
                          'Synthetic binding/receipt values; no real artifact, receipt, task, or nonce admitted.',
                          'Duplicate receipt text and armed/owner admission gates covered; persistent one-use consumption is runner-owned and untested.',
                          'Uninitialized window modes are explicitly provisional; exact geometry/display/focus remain required.',
                          'No device calls, platform behavior, rendering, installation, or integration acceptance claim.'])

    def save():
        (OUT / 'result.json').write_text(json.dumps(result, indent=2) + '\n')

    def execute(label, command):
        with (OUT / (label + '.stdout.log')).open('xb') as stdout, (OUT / (label + '.stderr.log')).open('xb') as stderr:
            completed = subprocess.run([str(x) for x in command], cwd=ROOT, env=env, stdout=stdout, stderr=stderr)
        result['operations'].append(dict(label=label, argv=[str(x) for x in command], exit_code=completed.returncode,
                                         stdout=describe(OUT / (label + '.stdout.log')),
                                         stderr=describe(OUT / (label + '.stderr.log'))))
        save()
        return completed.returncode

    save()
    java = [JDK / 'bin/java', '-XX:-UsePerfData', '-Xmx128m', '-Djava.io.tmpdir=' + str(scratch)]
    code = execute('runtime-version', [*java, '-version'])
    if not code:
        code = execute('compile', [JDK / 'bin/javac', '-J-XX:-UsePerfData', '-J-Djava.io.tmpdir=' + str(scratch),
                                   '--release', '17', '-encoding', 'UTF-8', '-d', classes, source_copy, control_copy])
    if not code:
        result['focused_suite_runs'] = 1
        code = execute('controls', [*java, '-cp', classes, 'smallthingz.ui.components.NativeOutlineFloatingContractControl'])
        rows = [json.loads(line) for line in (OUT / 'controls.stdout.log').read_text().splitlines()]
        result['controls'] = rows[:-1]
        result['summary'] = rows[-1]
        if not rows[-1].get('summary') or rows[-1]['tests'] != rows[-1]['passed']:
            code = 1
    result.update(status='PASS' if code == 0 else 'FAIL', exit_code=code,
                  source_unchanged=sha(SOURCE) == args.source_sha256,
                  controls_unchanged=sha(CONTROL) == result['control_snapshot']['sha256'],
                  classfiles=[describe(p) for p in sorted(classes.rglob('*.class'))])
    if not result['source_unchanged'] or not result['controls_unchanged']:
        result.update(status='FAIL', reason='source_changed_during_run')
        code = 1
    save()
    print(json.dumps({'status': result['status'], 'summary': result.get('summary'), 'result': str(OUT / 'result.json')}))
    return code


if __name__ == '__main__':
    sys.exit(main())
