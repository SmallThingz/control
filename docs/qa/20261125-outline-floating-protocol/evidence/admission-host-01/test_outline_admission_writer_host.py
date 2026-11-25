#!/usr/bin/env python3
"""Bounded helper extraction controls: no Android runtime, root operation, or device access."""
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
OUT = OWNED / 'admission-host-01'
HELPER = Path('/workspace/control/.worktree/srgb-cm-headless-prep/docs/qa/20261125-outline-floating-protocol/source/NativeOutlineFloatingLaunch.java')
CONTRACT = ROOT / 'src/androidTest/java/smallthingz/ui/components/NativeOutlineFloatingContract.java'
TEMPLATE = ROOT / 'docs/qa/outline-floating-fixture-20261125/admission-control-source.java'
JDK = Path('/workspace/android-toolchain/jdk')


def sha(data):
    return hashlib.sha256(data).hexdigest()


def describe(path):
    data = Path(path).read_bytes()
    return dict(path=str(path), bytes=len(data), sha256=sha(data))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--helper-sha256', required=True)
    args = parser.parse_args()
    raw, contract, template = HELPER.read_bytes(), CONTRACT.read_bytes(), TEMPLATE.read_bytes()
    if ROOT != OWNED / 'worktree' or sha(raw) != args.helper_sha256:
        parser.error('Wrong worktree or helper hash; coordinate before running')
    # Exact original method spans, not copied/reimplemented predicates. This deliberately
    # narrow extractor accepts the reviewed simple top-level private-static method layout.
    source = raw.decode('utf-8')
    declarations = list(re.finditer(r'^    private static [\w\[\]]+ (\w+)\(', source, re.M))
    selected = {}
    for i, match in enumerate(declarations):
        name = match.group(1)
        if name not in ('admit', 'integer', 'validateParent', 'validateFile', 'digest'):
            continue
        end = declarations[i + 1].start() if i + 1 < len(declarations) else source.rfind('\n}')
        selected[name] = source[match.start():end]
    assert set(selected) == {'admit', 'integer', 'validateParent', 'validateFile', 'digest'}
    marker = b'/*__EXACT_HELPER_METHODS__*/'
    assert template.count(marker) == 1
    rendered = template.replace(marker, '\n'.join(selected.values()).encode())
    os.umask(0o077)
    OUT.mkdir(exist_ok=False)
    for name in ('sources', 'classes', 'scratch', 'cases'):
        (OUT / name).mkdir()
    (OUT / 'sources/NativeOutlineFloatingLaunch.java').write_bytes(raw)
    (OUT / 'sources/NativeOutlineFloatingContract.java').write_bytes(contract)
    (OUT / 'sources/AdmissionControl.java').write_bytes(rendered)
    env = os.environ.copy()
    for key in ('JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'CLASSPATH'):
        env.pop(key, None)
    env.update(TMPDIR=str(OUT / 'scratch'), TMP=str(OUT / 'scratch'), TEMP=str(OUT / 'scratch'), LC_ALL='C')
    result = dict(status='in_progress', helper=describe(HELPER), contract=describe(CONTRACT),
                  template=describe(TEMPLATE), script=describe(Path(__file__).resolve()),
                  selected_methods={name: dict(bytes=len(text.encode()), sha256=sha(text.encode())) for name, text in selected.items()},
                  tools=[describe(JDK / path) for path in ('bin/java', 'bin/javac', 'release')],
                  operations=[], target_bytecode=17, focused_suite_runs=0,
                  substitutions=['DATA shadows contract path with exact owned RAM cases directory.',
                                 'Os/StructStat/OsConstants are tiny host doubles; stat identities/modes are synthetic.',
                                 'common() is a synthetic receipt collector; no Android Process or JSON object is loaded.'],
                  limits=['Exact selected helper method bodies executed, never operational main/probe/launch.',
                          'Java canonical paths, FileOutputStream append/close and same-JVM overlapping FileLock are real host operations.',
                          'No actual Android UID/mode/nlink/dev/ino, O_NOFOLLOW, descriptor identity, fsync durability, SELinux or OEM validation.',
                          'Cross-process tryLock()==null branch and real short-write/disk-full/close-error behavior are not exercised.',
                          'Partial/trailing faults mutate owned RAM after full Java write through fake fsync; not native short writes.',
                          'Root guard, runner consumption and gate notification are not executed; no device acceptance.'],
                  android_runtime=False, device_calls=False, network=False, root_data_writes=False)

    def save():
        (OUT / 'result.json').write_text(json.dumps(result, indent=2) + '\n')

    def execute(label, command):
        with (OUT / (label + '.stdout.log')).open('xb') as stdout, (OUT / (label + '.stderr.log')).open('xb') as stderr:
            completed = subprocess.run([str(a) for a in command], cwd=ROOT, env=env, stdout=stdout, stderr=stderr)
        result['operations'].append(dict(label=label, argv=[str(a) for a in command], exit_code=completed.returncode,
                                         stdout=describe(OUT / (label + '.stdout.log')), stderr=describe(OUT / (label + '.stderr.log'))))
        save()
        return completed.returncode

    save()
    java = [JDK / 'bin/java', '-XX:-UsePerfData', '-Xmx128m', '-Djava.io.tmpdir=' + str(OUT / 'scratch')]
    code = execute('runtime-version', [*java, '-version'])
    if not code:
        code = execute('compile', [JDK / 'bin/javac', '-J-XX:-UsePerfData', '-J-Djava.io.tmpdir=' + str(OUT / 'scratch'),
                                  '--release', '17', '-d', OUT / 'classes', OUT / 'sources/NativeOutlineFloatingContract.java', OUT / 'sources/AdmissionControl.java'])
    if not code:
        result['focused_suite_runs'] = 1
        code = execute('controls', [*java, '-cp', OUT / 'classes', 'AdmissionControl', OUT / 'cases'])
        rows = [json.loads(line) for line in (OUT / 'controls.stdout.log').read_text().splitlines()]
        result['controls'], result['summary'] = rows[:-1], rows[-1]
        if not rows[-1].get('summary') or rows[-1]['tests'] != rows[-1]['passed']:
            code = 1
    result.update(status='PASS' if code == 0 else 'FAIL', exit_code=code,
                  helper_unchanged=HELPER.read_bytes() == raw, contract_unchanged=CONTRACT.read_bytes() == contract,
                  template_unchanged=TEMPLATE.read_bytes() == template)
    if not all(result[k] for k in ('helper_unchanged', 'contract_unchanged', 'template_unchanged')):
        result.update(status='FAIL', reason='source_changed_during_run')
        code = 1
    result['artifacts'] = [describe(p) for p in sorted(OUT.rglob('*')) if p.is_file() and p.name != 'result.json']
    save()
    print(json.dumps({'status': result['status'], 'summary': result.get('summary'), 'result': str(OUT / 'result.json')}))
    return code


if __name__ == '__main__':
    sys.exit(main())
