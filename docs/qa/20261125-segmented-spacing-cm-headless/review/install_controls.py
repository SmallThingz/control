#!/usr/bin/env python3
"""Execute only selected installer run/need/Hold AST against an in-memory fake."""
import ast
import hashlib
import json
from pathlib import Path

H = Path(__file__).resolve().parent
S = Path('/workspace/control/.tmp/control-cm-segmented-20261125/install_nativeui_fresh.py')
raw = S.read_bytes()
SHA = 'd162c29e9a4c0a6ca92a5226878368505026b49f7378d6e6ac699c8845672be7'
assert hashlib.sha256(raw).hexdigest() == SHA
tree = ast.parse(raw)
argv = ['/system/bin/pm', 'install', '-R', '--user', '0', '/data/local/.tmp/control-cm-provider-e4-20261124/nativeui-tests-95724a2d.apk']
ns = dict(APK_SHA='95724a2dab228af444f08f47d24592dd14f8b4a8eab25a212abe5ca09c38409a', ARGV=argv)
selected = [n for n in tree.body if (isinstance(n, ast.ClassDef) and n.name == 'Hold') or (isinstance(n, ast.FunctionDef) and n.name in ('need', 'run'))]
exec(compile(ast.Module(body=selected, type_ignores=[]), str(S) + ':run-only', 'exec'), ns)

class Fake:
    def __init__(self, fault=None):
        self.fault = fault; self.events = []; self.saved = {}; self.counts = {}
    def mark(self, name):
        self.events.append(name); self.counts[name] = self.counts.get(name, 0) + 1
        if self.fault == (name, self.counts[name]): raise ns['Hold']('injected_' + name)
    def identity(self): self.mark('identity')
    def snapshot(self):
        self.mark('snapshot'); return dict(qa=dict(uid=10716), production=dict(uid=10700))
    def save(self, name, value):
        self.mark('save:' + name)
        if name in self.saved or self.fault == ('existing', name): raise FileExistsError(name)
        self.saved[name] = value
    def absent(self): self.mark('absent')
    def payload(self): self.mark('payload')
    def command(self, args, name):
        self.mark('command')
        assert args == argv and name == 'install-terminal.json'
        assert self.saved['install-unknown.json']['outcome'] == 'unknown_until_terminal'
        if self.fault == 'unknown_command': raise OSError('synthetic connection failure')
        if self.fault == 'interrupted_command': raise KeyboardInterrupt()
        return dict(exit_code=1 if self.fault == 'pm_nonzero' else 0,
                    stdout='Failure [INSTALL_FAILED_ALREADY_EXISTS]' if self.fault == 'pm_failed_text' else 'Success\n',
                    stderr='diagnostic' if self.fault == 'pm_stderr' else '')
    def installed(self):
        self.mark('installed'); return dict(uid=10716 if self.fault == 'uid_collision' else 10800)
    def compare(self, before, after):
        self.mark('compare'); return dict(checks_passed=self.fault != 'preservation_false', checks={'synthetic': self.fault != 'preservation_false'})

cases = [
    ('check_never_installs', False, None, 'fresh_package_absence_and_device_verified', 0),
    ('success_one_install', True, None, 'fresh_isolated_test_install_verified', 1),
    ('initial_collision_blocks', True, ('absent', 1), 'held', 0),
    ('late_collision_blocks', True, ('absent', 2), 'held', 0),
    ('initial_payload_drift_blocks', True, ('payload', 1), 'held', 0),
    ('late_payload_drift_blocks', True, ('payload', 2), 'held', 0),
    ('late_identity_drift_blocks', True, ('identity', 2), 'held', 0),
    ('existing_before_no_overwrite', True, ('existing', 'before.json'), 'held', 0),
    ('existing_unknown_no_dispatch', True, ('existing', 'install-unknown.json'), 'held', 0),
    ('unknown_once_never_replayed', True, 'unknown_command', 'held', 1),
    ('pm_nonzero_not_success', True, 'pm_nonzero', 'held', 1),
    ('pm_failure_text_not_success', True, 'pm_failed_text', 'held', 1),
    ('pm_stderr_not_success', True, 'pm_stderr', 'held', 1),
    ('installed_identity_error', True, ('installed', 1), 'held', 1),
    ('uid_collision_not_accepted', True, 'uid_collision', 'held', 1),
    ('after_snapshot_error', True, ('snapshot', 2), 'held', 1),
    ('preservation_false_not_accepted', True, 'preservation_false', 'held', 1),
]
rows = []
for name, install, fault, expected, count in cases:
    rt = Fake(fault); result = ns['run'](rt, install)
    checks = dict(status=result['status'] == expected, command_count=rt.counts.get('command', 0) == count,
                  no_retry=result['retry_allowed'] is False, no_test_dispatch=result['test_dispatch_attempted'] is False)
    if count:
        checks['unknown_saved_before_command'] = rt.events.index('save:install-unknown.json') < rt.events.index('command')
        checks['attempted_true'] = result['install_attempted'] is True
    if fault == 'preservation_false': checks['false_comparison_retained'] = rt.saved['comparison.json']['checks_passed'] is False
    if fault == 'unknown_command': checks['no_postwork_after_unknown'] = 'installed' not in rt.events and result['reason'] == 'OSError'
    rows.append(dict(name=name, passed=all(checks.values()), checks=checks, result=result, events=rt.events))
rt = Fake('interrupted_command')
try:
    ns['run'](rt, True)
    interrupted = False
except KeyboardInterrupt:
    interrupted = True
rows.append(dict(name='interrupt_propagates_unknown_preserved_no_replay', passed=interrupted and rt.counts.get('command') == 1 and 'install-unknown.json' in rt.saved, events=rt.events,
                 limit='Fake proves run() does not retry; it does NOT exercise real subprocess.run interruption, streams or child lifecycle.'))

runtime = next(n for n in tree.body if isinstance(n, ast.ClassDef) and n.name == 'Runtime')
save = next(n for n in runtime.body if isinstance(n, ast.FunctionDef) and n.name == 'save')
init = next(n for n in runtime.body if isinstance(n, ast.FunctionDef) and n.name == '__init__')
assert any(isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'open' and n.args and isinstance(n.args[0], ast.Constant) and n.args[0].value == 'x' for n in ast.walk(save))
mkdir = next(n for n in ast.walk(init) if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'mkdir')
assert not any(k.arg == 'exist_ok' for k in mkdir.keywords)
argv_node = next(n.value for n in tree.body if isinstance(n, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'ARGV' for t in n.targets))
actual_argv = eval(compile(ast.Expression(argv_node), str(S) + ':argv-only', 'eval'), dict(APK=Path(argv[-1])))
assert actual_argv == argv and '-r' not in argv and '-t' not in argv
result = dict(status='PASS' if all(r['passed'] for r in rows) else 'FAIL', source=dict(path=str(S), sha256=SHA, bytes=len(raw)),
              tests=len(rows), passed=sum(r['passed'] for r in rows), controls=rows,
              static_checks=['exclusive new attempt mkdir', 'exclusive x evidence files', 'exact pm install -R --user0, no -r/-t'],
              driver_imported=False, runtime_instantiated=False, subprocess_executed=False, device_calls=False)
(H / 'installer-controls-result.json').write_text(json.dumps(result, indent=2) + '\n')
print(json.dumps({k: result[k] for k in ('status', 'tests', 'passed')}, sort_keys=True))
for r in rows: print(('PASS ' if r['passed'] else 'FAIL ') + r['name'])
raise SystemExit(0 if result['status'] == 'PASS' else 1)
