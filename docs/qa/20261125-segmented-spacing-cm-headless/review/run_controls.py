#!/usr/bin/env python3
"""Host-only selected-AST controls. Never import/execute the device driver."""
import ast
import copy
import hashlib
import io
import json
from pathlib import Path
import re
import sys
from types import SimpleNamespace

H = Path(__file__).resolve().parent
S = Path('/workspace/control/.tmp/control-cm-segmented-20261125/run_headless_segmented.py')
O = Path('/workspace/control/.tmp/onboarding-e17-runtime/run_headless.py')
T = Path('/dev/shm/kotlin-ui-segmented-spacing-halley-20261125/src/androidTest/java/smallthingz/ui/components/NativeSegmentedSpacingIntegrationTest.kt')
SHA = 'ef52a553565d87df006f0db9a2b5dee88910a82ac8ef5482bac163be5f038e17'
OLD = '5fd25c4ffe6f0b26a42eee06065132639a52a410c586434ac6de55787c384fe5'
TEST = '036ab6605825d0bca89a8dcf56c851c737fa3c68892db1aac43188ca87c1d672'

def digest(raw): return hashlib.sha256(raw).hexdigest()
sb, ob, tb = S.read_bytes(), O.read_bytes(), T.read_bytes()
assert digest(sb) == SHA and digest(ob) == OLD and digest(tb) == TEST
s, o = ast.parse(sb), ast.parse(ob)
sf = {n.name: n for n in s.body if isinstance(n, ast.FunctionDef)}
of = {n.name: n for n in o.body if isinstance(n, ast.FunctionDef)}
assert sf.keys() == of.keys()
adump = lambda n: ast.dump(n, include_attributes=False)
unchanged = [n for n in sf if adump(sf[n]) == adump(of[n])]
assert set(sf) - set(unchanged) == {'reserve_attempt', 'execute'}

# Verify that the two changed functions have exactly the declared expression deltas.
reserve = copy.deepcopy(sf['reserve_attempt'])
for n in ast.walk(reserve):
    if isinstance(n, ast.Constant) and n.value == r'segmented-d3-[A-Za-z0-9_-]+':
        n.value = r'onboarding-e17-[A-Za-z0-9_-]+'
assert adump(reserve) == adump(of['reserve_attempt'])
execute = copy.deepcopy(sf['execute'])
argv_new = next(n for n in execute.body if isinstance(n, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'argv' for t in n.targets))
argv_old = next(n for n in of['execute'].body if isinstance(n, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'argv' for t in n.targets))
selector_expr = copy.deepcopy(argv_new.value)
argv_new.value = copy.deepcopy(argv_old.value)
assert adump(execute) == adump(of['execute'])

constants = {}
for n in s.body:
    if isinstance(n, ast.Assign) and len(n.targets) == 1 and isinstance(n.targets[0], ast.Name):
        name = n.targets[0].id
        if name in ('PACKAGE', 'RUNNER', 'CLASS', 'LIBRARY', 'APP_SOURCE', 'TEST_SOURCE_SHA', 'HELPER_SHA'):
            constants[name] = ast.literal_eval(n.value)
        elif name == 'METHODS':
            assert isinstance(n.value, ast.Call) and isinstance(n.value.func, ast.Name) and n.value.func.id == 'frozenset'
            constants[name] = frozenset(ast.literal_eval(n.value.args[0]))
assert constants['LIBRARY'] == 'd3aced695a49d193f32edfb9abb21236c5147bfc'
assert constants['APP_SOURCE'] == '01be3f8e1f87b9a7668b64a2ab84df34ff406583'
assert constants['TEST_SOURCE_SHA'] == TEST
assert constants['PACKAGE'] == 'app.smallthingz.control.nativeui.tests'
assert constants['RUNNER'] == 'androidx.test.runner.AndroidJUnitRunner'
assert constants['HELPER_SHA'] == '8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2'
declared = frozenset(re.findall(r'@Test\s+fun\s+(\w+)\(', tb.decode()))
assert len(declared) == 2 and declared == constants['METHODS']
assert constants['CLASS'] == 'smallthingz.ui.components.NativeSegmentedSpacingIntegrationTest'
main = sf['main']
runner_argument = next(n for n in ast.walk(main) if isinstance(n, ast.Call) and n.args and isinstance(n.args[0], ast.Constant) and n.args[0].value == '--runner')
assert adump(next(k.value for k in runner_argument.keywords if k.arg == 'choices')) == adump(ast.parse('(RUNNER,)', mode='eval').body)

# Execute ONLY the pure transcript parser and fake-backed package identity function.
selected = [n for n in s.body if (isinstance(n, ast.ClassDef) and n.name == 'Refused') or (isinstance(n, ast.FunctionDef) and n.name in ('need', 'test_identity', 'validate_stdout'))]
ns = dict(constants)
exec(compile(ast.Module(body=selected, type_ignores=[]), str(S) + ':selected-pure-functions', 'exec'), ns)
argv = eval(compile(ast.Expression(selector_expr), str(S) + ':argv-expression', 'eval'), dict(constants, args=SimpleNamespace(runner=constants['RUNNER'])))
expected_selector = ','.join(constants['CLASS'] + '#' + method for method in sorted(declared))
expected_argv = ['/system/bin/am', 'instrument', '-w', '-r', '--user', '0', '-e', 'class', expected_selector, '-e', 'disableAnalytics', 'true', constants['PACKAGE'] + '/' + constants['RUNNER']]
assert argv == expected_argv

records = []
def record(name, actual, expected):
    records.append(dict(name=name, actual=actual, expected=expected, passed=(actual == expected)))
record('exact_two_Class_method_selector', argv, expected_argv)
for name, mutate in (
    ('class_only_selector_rejected', lambda a: a.__setitem__(8, constants['CLASS'])),
    ('missing_method_selector_rejected', lambda a: a.__setitem__(8, expected_selector.split(',')[0])),
    ('foreign_package_rejected', lambda a: a.__setitem__(-1, 'foreign.package/' + constants['RUNNER'])),
    ('foreign_runner_rejected', lambda a: a.__setitem__(-1, constants['PACKAGE'] + '/other.Runner')),
):
    changed = list(argv); mutate(changed)
    record(name, changed == expected_argv, False)

cls = constants['CLASS']; methods = sorted(declared)
def block(name, index, code, klass=cls, total='2'):
    return ''.join('INSTRUMENTATION_STATUS: ' + k + '=' + v + '\n' for k, v in [('class', klass), ('test', name), ('numtests', total), ('current', str(index))]) + 'INSTRUMENTATION_STATUS_CODE: ' + str(code) + '\n'
def pair(name, index): return block(name, index, 1) + block(name, index, 0)
tail = 'INSTRUMENTATION_RESULT: stream=\nTime: 0.1\n\nOK (2 tests)\n\nINSTRUMENTATION_CODE: -1\n'
good = pair(methods[0], 1) + pair(methods[1], 2) + tail
cases = {
    'two_named_successes': (good, 0, True),
    'reverse_method_order': (pair(methods[1], 1) + pair(methods[0], 2) + tail, 0, True),
    'crlf_success': (good.replace('\n', '\r\n'), 0, True),
    'command_nonzero': (good, 1, False),
    'wrong_class': (good.replace(cls, cls + 'Other', 1), 0, False),
    'wrong_method': (good.replace(methods[0], 'unselectedMethod', 1), 0, False),
    'wrong_total': (good.replace('numtests=2', 'numtests=3', 1), 0, False),
    'one_method_only': (pair(methods[0], 1) + tail, 0, False),
    'unpaired_success': (good.replace(block(methods[0], 1, 1), '', 1), 0, False),
    'ignored_method': (good.replace(block(methods[0], 1, 0), block(methods[0], 1, -3), 1), 0, False),
    'assumption_skipped': (good.replace(block(methods[0], 1, 0), block(methods[0], 1, -4), 1), 0, False),
    'method_failure': (good.replace(block(methods[0], 1, 0), block(methods[0], 1, -2), 1), 0, False),
    'duplicate_index': (good.replace('current=2', 'current=1'), 0, False),
    'duplicate_method': (good.replace(methods[1], methods[0]), 0, False),
    'extra_third_method': (good.replace(tail, pair('unselectedMethod', 3) + tail), 0, False),
    'duplicate_identity_key': (good.replace('INSTRUMENTATION_STATUS: test=', 'INSTRUMENTATION_STATUS: class=' + cls + '\nINSTRUMENTATION_STATUS: test=', 1), 0, False),
    'missing_terminal': (good.replace('INSTRUMENTATION_CODE: -1\n', ''), 0, False),
    'duplicate_terminal': (good + 'INSTRUMENTATION_CODE: -1\n', 0, False),
    'failed_terminal': (good.replace('INSTRUMENTATION_CODE: -1', 'INSTRUMENTATION_CODE: 0'), 0, False),
    'missing_ok': (good.replace('OK (2 tests)\n', ''), 0, False),
    'duplicate_ok': (good.replace('OK (2 tests)', 'OK (2 tests)\nOK (2 tests)'), 0, False),
    'crash_even_with_ok': (good + 'Process crashed\n', 0, False),
    'truncated_second_status': (pair(methods[0], 1) + block(methods[1], 2, 1), 0, False),
    'premature_terminal': ('INSTRUMENTATION_CODE: -1\n' + good.replace('INSTRUMENTATION_CODE: -1\n', ''), 0, False),
}
for name, (transcript, code, expected) in cases.items():
    actual = ns['validate_stdout'](io.BytesIO(transcript.encode()), code)
    record(name, actual['passed'], expected)
    if actual['passed'] != expected:
        (H / (name + '.stdout.txt')).write_text(transcript)

class FakeQ:
    def __init__(self, entries=None, apk=None, paths=None):
        self.entries = entries
        self.apk = apk or 'a' * 64
        self.paths = paths or ['package:/data/app/exact/base.apk']
        self.calls = []
    def command(self, *args):
        self.calls.append(list(args))
        if args == ('/system/bin/cmd', 'package', 'list', 'packages', '-U', '--user', '0', constants['PACKAGE']): return 'package:' + constants['PACKAGE'] + ' uid:10999'
        if args == ('/system/bin/pm', 'path', '--user', '0', constants['PACKAGE']): return '\n'.join(self.paths)
        if args == ('/system/bin/pm', 'list', 'instrumentation', constants['PACKAGE']): return '\n'.join(self.entries if self.entries is not None else [entry])
        raise AssertionError('unexpected fake command')
    def package_uid(self, text, package):
        assert text == 'package:' + constants['PACKAGE'] + ' uid:10999' and package == constants['PACKAGE']
        return 10999
    def digest_file(self, path):
        assert path == '/data/app/exact/base.apk'
        return dict(sha256=self.apk, bytes=16076509)
entry = 'instrumentation:' + constants['PACKAGE'] + '/' + constants['RUNNER'] + ' (target=' + constants['PACKAGE'] + ')'
for name, fake, expected in (
    ('registered_self_target_runner', FakeQ(), True),
    ('wrong_registered_target', FakeQ(entries=[entry.replace('(target=' + constants['PACKAGE'], '(target=foreign.package')]), False),
    ('extra_registered_runner', FakeQ(entries=[entry, entry]), False),
    ('wrong_registered_runner', FakeQ(entries=[entry.replace(constants['RUNNER'], 'foreign.Runner')]), False),
    ('installed_apk_hash_mismatch', FakeQ(apk='b' * 64), False),
    ('split_apk_paths', FakeQ(paths=['package:/data/app/exact/base.apk', 'package:/data/app/exact/split.apk']), False),
):
    try:
        value = ns['test_identity'](fake, 'a' * 64, constants['RUNNER'])
        actual = value['package'] == constants['PACKAGE'] and value['runner'] == constants['RUNNER']
    except ns['Refused']:
        actual = False
    record(name, actual, expected)

result = dict(status='PASS' if all(r['passed'] for r in records) else 'FAIL',
    source=dict(path=str(S), sha256=SHA, bytes=len(sb)), parent=dict(path=str(O), sha256=OLD, bytes=len(ob)),
    test_source=dict(path=str(T), sha256=TEST, bytes=len(tb)),
    unchanged_function_count=len(unchanged), unchanged_functions=unchanged,
    only_function_deltas=['reserve_attempt: prefix literal', 'execute: argv class selector expression'],
    test_count=len(records), passed=sum(r['passed'] for r in records), failed=sum(not r['passed'] for r in records), controls=records,
    device_calls=False, driver_imported=False, driver_execute_called=False, builds=False,
    limits='Synthetic transcript and selected-AST/fake-package controls only; actual sealed APK manifest/signer/source association and CM execution remain root-owned.')
(H / 'controls-result.json').write_text(json.dumps(result, indent=2) + '\n')
print(json.dumps({k: result[k] for k in ('status', 'test_count', 'passed', 'failed', 'unchanged_function_count')}, sort_keys=True))
for r in records:
    print(('PASS ' if r['passed'] else 'FAIL ') + r['name'])
raise SystemExit(0 if result['status'] == 'PASS' else 1)
