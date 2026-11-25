#!/usr/bin/env python3
"""Focused host-only parser controls; never import or dispatch the operational driver."""
import argparse
import ast
import hashlib
import io
import json
from pathlib import Path
import re
from types import SimpleNamespace

REVIEW_ROOT = Path('/dev/shm/codex-srgb-cm-review-20261125')
PARENT = Path('/workspace/control/docs/qa/20261125-segmented-spacing-cm-headless/source/run_headless_segmented.py')
PARENT_SHA = 'b60cd2338ef64b6c328569b98c787f144457c30063f047a3ece308651d55fb2a'
FIXTURE = Path('/dev/shm/codex-srgb-channel-table-20261125/worktree/src/androidTest/java/smallthingz/ui/controls/SrgbLuminanceAndroidTest.kt')
FIXTURE_SHA = '2efa7da5c3497a78508858be114be232669b1ca9a4ebee8a20c509a0c796f14f'
CLASS = 'smallthingz.ui.controls.SrgbLuminanceAndroidTest'
PACKAGE = 'app.smallthingz.control.nativeui.tests'
RUNNER = 'androidx.test.runner.AndroidJUnitRunner'


def sha(data):
    return hashlib.sha256(data).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source', type=Path, required=True)
    parser.add_argument('--sha256', required=True)
    parser.add_argument('--attempt', required=True)
    args = parser.parse_args()
    assert re.fullmatch(r'[a-z0-9][a-z0-9_-]*', args.attempt)
    raw, parent, fixture = args.source.read_bytes(), PARENT.read_bytes(), FIXTURE.read_bytes()
    assert sha(raw) == args.sha256 and sha(parent) == PARENT_SHA and sha(fixture) == FIXTURE_SHA
    tree, old = ast.parse(raw), ast.parse(parent)
    constants = {}
    for node in tree.body:
        if not isinstance(node, ast.Assign) or len(node.targets) != 1 or not isinstance(node.targets[0], ast.Name):
            continue
        key = node.targets[0].id
        if key == 'METHODS':
            assert isinstance(node.value, ast.Call) and isinstance(node.value.func, ast.Name) and node.value.func.id == 'frozenset'
            constants[key] = frozenset(ast.literal_eval(node.value.args[0]))
        elif key in ('PACKAGE', 'RUNNER', 'CLASS', 'LIBRARY', 'APP_SOURCE', 'TEST_SOURCE_SHA', 'HELPER_SHA'):
            constants[key] = ast.literal_eval(node.value)
    methods = frozenset(re.findall(r'@Test fun (\w+)\(', fixture.decode()))
    assert len(methods) == 3 and constants['METHODS'] == methods
    assert constants['CLASS'] == CLASS and constants['PACKAGE'] == PACKAGE and constants['RUNNER'] == RUNNER
    assert constants['LIBRARY'] == '7e4b0c382d255d4251e60c81306c35a2eeb1977d'
    assert constants['APP_SOURCE'] == '7530138778fd37429fe5d9f00834b32426edfd2e'
    assert constants['TEST_SOURCE_SHA'] == FIXTURE_SHA
    assert constants['HELPER_SHA'] == '8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2'
    functions = {n.name: n for n in tree.body if isinstance(n, ast.FunctionDef)}
    old_functions = {n.name: n for n in old.body if isinstance(n, ast.FunctionDef)}
    changed = [n for n in functions if n not in old_functions or ast.dump(functions[n], include_attributes=False) != ast.dump(old_functions[n], include_attributes=False)]
    ns = dict(constants)
    # Only this pure parser is executed. No module import, Runtime, helper or process API.
    exec(compile(ast.Module(body=[functions['validate_stdout']], type_ignores=[]), str(args.source) + ':parser-only', 'exec'), ns)
    argv_node = next(n.value for n in functions['execute'].body if isinstance(n, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'argv' for t in n.targets))
    argv = eval(compile(ast.Expression(argv_node), str(args.source) + ':selector-only', 'eval'), dict(constants, args=SimpleNamespace(runner=RUNNER)))
    selector = ','.join(CLASS + '#' + name for name in sorted(methods))
    assert argv == ['/system/bin/am', 'instrument', '-w', '-r', '--user', '0', '-e', 'class', selector, '-e', 'disableAnalytics', 'true', PACKAGE + '/' + RUNNER]

    def pair(name, index):
        fields = ''.join('INSTRUMENTATION_STATUS: ' + k + '=' + v + '\n' for k, v in
                         [('class', CLASS), ('test', name), ('numtests', '3'), ('current', str(index))])
        return fields + 'INSTRUMENTATION_STATUS_CODE: 1\n' + fields + 'INSTRUMENTATION_STATUS_CODE: 0\n'

    names = sorted(methods)
    statuses = ''.join(pair(name, i) for i, name in enumerate(names, 1))
    tail = 'INSTRUMENTATION_RESULT: stream=\nTime: 0.1\n\nOK (3 tests)\n\nINSTRUMENTATION_CODE: -1\n'
    good = statuses + tail
    cases = [
        ('three_named_successes', good, 0, True),
        ('reverse_method_order', ''.join(pair(name, i) for i, name in enumerate(reversed(names), 1)) + tail, 0, True),
        ('crlf', good.replace('\n', '\r\n'), 0, True),
        ('old_two_count_rejected', good.replace('numtests=3', 'numtests=2').replace('OK (3 tests)', 'OK (2 tests)'), 0, False),
        ('missing_third_method', pair(names[0], 1) + pair(names[1], 2) + tail, 0, False),
        ('duplicate_method', good.replace(names[2], names[0]), 0, False),
        ('duplicate_index', good.replace('current=3', 'current=2'), 0, False),
        ('wrong_class', good.replace(CLASS, CLASS + 'Other', 1), 0, False),
        ('extra_method', statuses + pair('unselectedMethod', 4) + tail, 0, False),
        ('failed_third_status', good.replace(pair(names[2], 3), pair(names[2], 3).replace('CODE: 0', 'CODE: -2')), 0, False),
        ('truncated_stream', statuses, 0, False),
        ('unknown_command_terminal', good, None, False),
        ('nonzero_command', good, 1, False),
        ('premature_terminal', 'INSTRUMENTATION_CODE: -1\n' + good, 0, False),
        ('duplicate_terminal', good + 'INSTRUMENTATION_CODE: -1\n', 0, False),
        ('duplicate_ok', good.replace('OK (3 tests)', 'OK (3 tests)\nOK (3 tests)'), 0, False),
        ('trailing_failure', good + 'FAILURES!!!\n', 0, False),
    ]
    rows = []
    for name, transcript, code, expected in cases:
        actual = ns['validate_stdout'](io.BytesIO(transcript.encode()), code)['passed']
        rows.append(dict(name=name, expected=expected, actual=actual, passed=actual == expected))
    out = REVIEW_ROOT / args.attempt
    out.mkdir(mode=0o700, exist_ok=False)
    result = dict(source=str(args.source), source_sha256=sha(raw), parent_sha256=PARENT_SHA,
                  fixture_sha256=FIXTURE_SHA, methods=names, selector=selector,
                  changed_functions_requiring_manual_review=changed, cases=rows,
                  passed=all(r['passed'] for r in rows), driver_imported=False,
                  device_calls=False, subprocess_calls=False, apk_identity_bound=False,
                  limit='Synthetic parser controls only; no ART, transport, install or runtime acceptance.')
    (out / 'result.json').write_text(json.dumps(result, indent=2) + '\n')
    print(json.dumps({'passed': result['passed'], 'cases': len(rows), 'result': str(out / 'result.json')}))
    return 0 if result['passed'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
