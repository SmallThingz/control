"""Focused terminal-order controls; selected pure AST only, no driver import."""
import ast
import hashlib
import io
import json
from pathlib import Path

H = Path(__file__).resolve().parent
S = Path('/workspace/control/.tmp/control-cm-segmented-20261125/run_headless_segmented.py')
O = S.with_name('run_headless_segmented_ef52_history.py')
raw, old = S.read_bytes(), O.read_bytes()
SHA = '96f25ccc0f8a3938995d9ba1d89c04178e164d3ec8565f9772f47f652754c7cc'
assert hashlib.sha256(raw).hexdigest() == SHA
assert hashlib.sha256(old).hexdigest() == 'ef52a553565d87df006f0db9a2b5dee88910a82ac8ef5482bac163be5f038e17'
a, b = ast.parse(raw), ast.parse(old)
fn = next(n for n in a.body if isinstance(n, ast.FunctionDef) and n.name == 'validate_stdout')
oldfn = next(n for n in b.body if isinstance(n, ast.FunctionDef) and n.name == 'validate_stdout')
assert ast.dump(ast.Module(body=[n for n in a.body if n is not fn], type_ignores=[]), include_attributes=False) == ast.dump(ast.Module(body=[n for n in b.body if n is not oldfn], type_ignores=[]), include_attributes=False)
ns = {'CLASS': 'smallthingz.ui.components.NativeSegmentedSpacingIntegrationTest',
      'METHODS': frozenset(('providerKeepsTextInsetsWhenCompactReflowedAndRebound', 'themeAlsoKeepsContentReadableAcrossCompactWidths'))}
exec(compile(ast.Module(body=[fn], type_ignores=[]), str(S) + ':pure-parser', 'exec'), ns)
methods = sorted(ns['METHODS'])
def block(method, index, code):
    values = [('class', ns['CLASS']), ('test', method), ('numtests', '2'), ('current', str(index))]
    return ''.join('INSTRUMENTATION_STATUS: ' + k + '=' + v + '\n' for k, v in values) + 'INSTRUMENTATION_STATUS_CODE: ' + str(code) + '\n'
statuses = ''.join(block(m, i, 1) + block(m, i, 0) for i, m in enumerate(methods, 1))
ok = 'OK (2 tests)\n'
terminal = 'INSTRUMENTATION_CODE: -1\n'
good = statuses + ok + terminal
cases = [
    ('positive', good, True),
    ('positive_crlf', good.replace('\n', '\r\n'), True),
    ('blank_lines_after_terminal', good + '\n\n', True),
    ('original_premature_terminal', (H / 'premature_terminal.stdout.txt').read_text(), False),
    ('terminal_before_ok', statuses + terminal + ok, False),
    ('trailing_diagnostic', good + 'unexpected diagnostic\n', False),
    ('trailing_status', good + block(methods[0], 1, 1), False),
    ('duplicate_terminal', good + terminal, False),
]
rows = []
for name, transcript, expected in cases:
    actual = ns['validate_stdout'](io.BytesIO(transcript.encode()), 0)['passed']
    rows.append(dict(name=name, actual=actual, expected=expected, passed=actual == expected))
result = dict(status='PASS' if all(r['passed'] for r in rows) else 'FAIL', source_sha256=SHA, source_bytes=len(raw),
              parent_sha256=hashlib.sha256(old).hexdigest(), only_parser_function_changed=True,
              tests=len(rows), passed=sum(r['passed'] for r in rows), controls=rows,
              old_35_controls_rerun=False, device_calls=False, driver_imported=False)
(H / 'parser-delta-result.json').write_text(json.dumps(result, indent=2) + '\n')
print(json.dumps(result, indent=2))
raise SystemExit(0 if result['status'] == 'PASS' else 1)
