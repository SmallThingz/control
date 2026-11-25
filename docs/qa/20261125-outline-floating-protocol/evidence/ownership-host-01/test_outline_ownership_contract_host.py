#!/usr/bin/env python3
"""Run only the two added ownership predicates; prove all prior contract bytes unchanged."""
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
OUT = OWNED / 'ownership-host-01'
SOURCE = ROOT / 'src/androidTest/java/smallthingz/ui/components/NativeOutlineFloatingContract.java'
CONTROL = ROOT / 'docs/qa/outline-floating-fixture-20261125/ownership-control-source.java'
OLD = OWNED / 'contract-host-01/sources/NativeOutlineFloatingContract.java'
OLD_RESULT = OWNED / 'contract-host-01/result.json'
OLD_SHA = '863371e63db0d3b4a149426a674eb8eaa48f9baf0309cfe2adf7b037fa84b8f3'
JDK = Path('/workspace/android-toolchain/jdk')


def sha(data):
    return hashlib.sha256(data).hexdigest()


def describe(path):
    data = Path(path).read_bytes()
    return dict(path=str(path), bytes=len(data), sha256=sha(data))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source-sha256', required=True)
    args = parser.parse_args()
    current, old, controls = SOURCE.read_bytes(), OLD.read_bytes(), CONTROL.read_bytes()
    if ROOT != OWNED / 'worktree' or sha(current) != args.source_sha256 or sha(old) != OLD_SHA:
        parser.error('Worktree/current/prior source mismatch; coordinate before running')
    # Remove only the exact two added complete declarations. Everything else, including
    # the earlier Binding, selector, admission, geometry and guardedCreate bodies, must
    # recover the previously tested file byte-for-byte; no AST/text approximation.
    recovered = current.decode()
    added = {}
    for name in ('ownedCreation', 'canCloseOwnedTask'):
        pattern = r'^    public static boolean ' + name + r'\([^)]*\) \{\n.*?^    \}\n\n'
        matches = list(re.finditer(pattern, recovered, re.M | re.S))
        assert len(matches) == 1, name
        fragment = matches[0].group()
        added[name] = dict(bytes=len(fragment.encode()), sha256=sha(fragment.encode()))
        recovered = recovered[:matches[0].start()] + recovered[matches[0].end():]
    assert recovered.encode() == old, 'Changes outside the two new methods; old-body reuse is not established'
    prior = json.loads(OLD_RESULT.read_bytes())
    assert prior['source']['sha256'] == OLD_SHA and prior['summary']['tests'] == prior['summary']['passed'] == 55
    os.umask(0o077)
    OUT.mkdir(exist_ok=False)
    for name in ('sources', 'classes', 'scratch'):
        (OUT / name).mkdir()
    source_copy = OUT / 'sources/NativeOutlineFloatingContract.java'
    control_copy = OUT / 'sources/NativeOutlineOwnershipControl.java'
    source_copy.write_bytes(current)
    control_copy.write_bytes(controls)
    env = os.environ.copy()
    for key in ('JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'CLASSPATH'):
        env.pop(key, None)
    env.update(TMPDIR=str(OUT / 'scratch'), TMP=str(OUT / 'scratch'), TEMP=str(OUT / 'scratch'), LC_ALL='C')
    result = dict(status='in_progress', source=describe(SOURCE), controls_source=describe(CONTROL),
                  script=describe(Path(__file__).resolve()), prior_source=describe(OLD), prior_result=describe(OLD_RESULT),
                  added_methods=added, prior_file_after_removing_two_methods_sha256=sha(recovered.encode()),
                  all_prior_contract_bytes_unchanged=True, previous_55_controls_rerun=False,
                  prior_55_result=dict(tests=55, passed=55), focused_suite_runs=0, target_bytecode=17,
                  tools=[describe(JDK / p) for p in ('bin/java', 'bin/javac', 'release')], operations=[],
                  android_runtime=False, device_calls=False, network=False,
                  limits=['Direct real-class ownership and closure predicates on host HotSpot only.',
                          'Existing-task/nonroot cases compose disposableTask into ownedCreation; no actual tasks are created.',
                          'Runner tracking, cleanupUnresolved/terminal reporting, no-finish behavior and destruction waits are not executed.',
                          'No Android lifecycle, actual cleanup authority, or device acceptance claim.'])

    def save():
        (OUT / 'result.json').write_text(json.dumps(result, indent=2) + '\n')

    def execute(label, command):
        with (OUT / (label + '.stdout.log')).open('xb') as stdout, (OUT / (label + '.stderr.log')).open('xb') as stderr:
            done = subprocess.run([str(v) for v in command], cwd=ROOT, env=env, stdout=stdout, stderr=stderr)
        result['operations'].append(dict(label=label, argv=[str(v) for v in command], exit_code=done.returncode,
                                         stdout=describe(OUT / (label + '.stdout.log')), stderr=describe(OUT / (label + '.stderr.log'))))
        save()
        return done.returncode

    save()
    java = [JDK / 'bin/java', '-XX:-UsePerfData', '-Xmx128m', '-Djava.io.tmpdir=' + str(OUT / 'scratch')]
    code = execute('runtime-version', [*java, '-version'])
    if not code:
        code = execute('compile', [JDK / 'bin/javac', '-J-XX:-UsePerfData', '-J-Djava.io.tmpdir=' + str(OUT / 'scratch'),
                                  '--release', '17', '-d', OUT / 'classes', source_copy, control_copy])
    if not code:
        result['focused_suite_runs'] = 1
        code = execute('controls', [*java, '-cp', OUT / 'classes', 'smallthingz.ui.components.NativeOutlineOwnershipControl'])
        rows = [json.loads(line) for line in (OUT / 'controls.stdout.log').read_text().splitlines()]
        result['controls'], result['summary'] = rows[:-1], rows[-1]
        if not rows[-1].get('summary') or rows[-1]['tests'] != rows[-1]['passed']:
            code = 1
    result.update(status='PASS' if code == 0 else 'FAIL', exit_code=code,
                  source_unchanged=SOURCE.read_bytes() == current, controls_unchanged=CONTROL.read_bytes() == controls)
    if not result['source_unchanged'] or not result['controls_unchanged']:
        result.update(status='FAIL', reason='source_changed_during_run')
        code = 1
    result['artifacts'] = [describe(p) for p in sorted(OUT.rglob('*')) if p.is_file() and p.name != 'result.json']
    save()
    print(json.dumps({'status': result['status'], 'summary': result.get('summary'), 'result': str(OUT / 'result.json')}))
    return code


if __name__ == '__main__':
    sys.exit(main())
