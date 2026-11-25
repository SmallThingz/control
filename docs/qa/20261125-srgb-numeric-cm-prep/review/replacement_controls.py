#!/usr/bin/env python3
"""Source-bound replacement delta controls; selected AST and in-memory fakes only."""
import argparse
import ast
import contextlib
import copy
import hashlib
import json
from pathlib import Path
import re
import traceback

PARENT = Path('/workspace/control/docs/qa/20261125-segmented-spacing-cm-headless/source/install_nativeui_fresh.py')
PARENT_SHA = 'f78f028fc89deed6af92eafb2928303e7f57b84e8be05fb82e9dbd15f2dda379'
TRANSPORT = PARENT.parent.parent / 'review/command-delta-result.json'
OUT = Path('/dev/shm/codex-srgb-cm-review-20261125')
BINDINGS = ('APK', 'APK_SHA', 'APK_BYTES', 'QA_SHA', 'AUDITED_CERTIFICATE_SHA',
            'SEALED_HANDOFF_SHA', 'ARTIFACT_RECEIPT_SHA')


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def exercise(source, expected_sha):
    raw, parent_raw, transport_raw = source.read_bytes(), PARENT.read_bytes(), TRANSPORT.read_bytes()
    assert sha(raw) == expected_sha, 'source hash mismatch'
    assert sha(parent_raw) == PARENT_SHA, 'parent hash mismatch'
    tree, parent = ast.parse(raw), ast.parse(parent_raw)
    dump = lambda n: ast.dump(n, include_attributes=False)

    def functions(t):
        return {n.name: n for n in t.body if isinstance(n, ast.FunctionDef)}

    def methods(t):
        return functions(next(n for n in t.body if isinstance(n, ast.ClassDef) and n.name == 'Runtime'))

    fn, method, old_method = functions(tree), methods(tree), methods(parent)
    unchanged = {name: dump(method[name]) == dump(old_method[name])
                 for name in ('command', 'save', '__init__', 'payload', 'snapshot', 'compare')}
    assert all(unchanged.values()), 'Inherited transport/preservation method changed; cannot reuse evidence'
    transport = json.loads(transport_raw)
    assert transport['source_sha256'] == PARENT_SHA and transport['status'] == 'PASS'
    assert transport['tests'] == transport['passed'] == 5 and transport['actual_subprocesses'] == 0
    assert all(c['passed'] for c in transport['controls'])
    # Prove main validates before even constructing Runtime; never execute main or Runtime.
    validation_guard = next(i for i, n in enumerate(fn['main'].body) if isinstance(n, ast.Try))
    construction = next(i for i, n in enumerate(fn['main'].body) if isinstance(n, ast.Assign)
                        and isinstance(n.value, ast.Call) and isinstance(n.value.func, ast.Name)
                        and n.value.func.id == 'Runtime')
    guard = fn['main'].body[validation_guard]
    assert isinstance(guard.body[0], ast.Expr) and isinstance(guard.body[0].value, ast.Call)
    assert guard.body[0].value.func.id == 'validate_bindings' and validation_guard < construction
    assert any(isinstance(n, ast.Return) for h in guard.handlers for n in ast.walk(h))
    assert any(isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'open'
               and n.args and isinstance(n.args[0], ast.Constant) and n.args[0].value == 'x'
               for n in ast.walk(method['save']))

    constants = {}
    for n in tree.body:
        if not isinstance(n, ast.Assign) or len(n.targets) != 1 or not isinstance(n.targets[0], ast.Name):
            continue
        key = n.targets[0].id
        if key == 'BASE':
            assert isinstance(n.value, ast.Call) and isinstance(n.value.func, ast.Name) and n.value.func.id == 'Path'
            assert len(n.value.args) == 1 and not n.value.keywords
            constants[key] = Path(ast.literal_eval(n.value.args[0]))
        else:
            constants[key] = ast.literal_eval(n.value)
    assert all(constants[k] is None for k in BINDINGS), 'Actual source must remain unbound'
    assert constants['TEST_UID'] == 10743
    selected = [n for n in tree.body if isinstance(n, ast.ClassDef) and n.name == 'Hold']
    selected += [fn[n] for n in ('need', 'validate_bindings', 'install_argv', 'run')]
    selected += [method['installed']]
    ns = dict(constants, Path=Path, re=re)
    exec(compile(ast.Module(body=selected, type_ignores=[]), str(source) + ':selected-only', 'exec'), ns)
    # No real payload/certificate/hash is asserted by these fixtures. Override both old/new
    # identities only in this isolated globals dictionary, never in the operational source.
    synthetic = lambda label: sha(('SYNTHETIC ONLY; NO APK: ' + label).encode())
    bound = dict(constants, OLD_APK_SHA=synthetic('old'), OLD_APK_BYTES=101,
                 CERTIFICATE_SHA=synthetic('certificate'), APK_SHA=synthetic('new'), APK_BYTES=202,
                 QA_SHA=synthetic('qa'), AUDITED_CERTIFICATE_SHA=synthetic('certificate'),
                 SEALED_HANDOFF_SHA=synthetic('handoff'), ARTIFACT_RECEIPT_SHA=synthetic('receipt'))
    bound['APK'] = bound['BASE'] / ('nativeui-tests-srgb-' + bound['APK_SHA'][:8] + '.apk')
    rows = []

    def record(name, test):
        try:
            detail = test()
            row = dict(name=name, passed=True, **(detail or {}))
        except Exception as error:
            row = dict(name=name, passed=False, error=type(error).__name__, detail=str(error))
            traceback.print_exc()
        rows.append(row)
        print(('PASS ' if row['passed'] else 'FAIL ') + name)

    class Fake:
        def __init__(self, fault=None):
            self.fault, self.events, self.saved, self.counts = fault, [], {}, {}
            self.current = None
            self.q = self
            if isinstance(fault, tuple) and fault[0] == 'existing':
                self.saved[fault[1]] = {'synthetic_original_receipt': True}

        def mark(self, name):
            self.events.append(name)
            self.counts[name] = self.counts.get(name, 0) + 1
            if self.fault == (name, self.counts[name]):
                raise ns['Hold']('synthetic_' + name + '_drift')

        def identity(self):
            self.mark('identity')

        def snapshot(self):
            self.mark('snapshot')
            value = {'qa': {'uid': 10716}, 'production': {'uid': 10700}}
            if isinstance(self.fault, tuple) and self.fault[:2] == ('isolation', self.counts['snapshot']):
                value[self.fault[2]]['uid'] = 10743
            return value

        def save(self, name, value):
            self.mark('save:' + name)
            if name in self.saved:
                raise FileExistsError(name)
            self.saved[name] = copy.deepcopy(value)

        def payload(self):
            self.mark('payload')
            # Source payload() is AST-identical to the archived method. Its failure is
            # injected at either invocation here; no filesystem digest/helper is executed.

        def installed(self, expected_sha, expected_bytes):
            self.mark('installed')
            index = self.counts['installed']
            expected = (bound['OLD_APK_SHA'], 101) if index <= 2 else (bound['APK_SHA'], 202)
            assert (expected_sha, expected_bytes) == expected
            self.current = dict(uid=10743, sha256=expected_sha, bytes=expected_bytes,
                                paths='package:/data/app/clearly-synthetic/base.apk\n',
                                runner='instrumentation:' + ns['PACKAGE'] + '/' + ns['RUNNER'] + ' (target=' + ns['PACKAGE'] + ')\n')
            if isinstance(self.fault, tuple) and self.fault[:2] == ('installed', index):
                key = self.fault[2]
                self.current[key] = {'uid': 10744, 'sha256': synthetic('drift'), 'bytes': 999,
                                     'runner': 'instrumentation:synthetic/other (target=synthetic)\n',
                                     'paths': 'package:/data/app/synthetic/base.apk\npackage:/data/app/synthetic/split.apk\n'}[key]
            value = ns['installed'](self, expected_sha, expected_bytes)
            if self.fault == 'admission_record_drift' and index == 2:
                value['synthetic_extra_identity'] = 'changed'
            return value

        def text(self, argv):
            # Text requests are matched as lists and answered in memory; never dispatched.
            self.mark('fake_metadata')
            if argv == ['/system/bin/cmd', 'package', 'list', 'packages', '-U', '--user', '0', ns['PACKAGE']]:
                return 'synthetic package UID text'
            if argv == ['/system/bin/pm', 'path', '--user', '0', ns['PACKAGE']]:
                return self.current['paths']
            assert argv == ['/system/bin/pm', 'list', 'instrumentation', ns['PACKAGE']]
            return self.current['runner']

        def package_uid(self, text, package):
            assert text == 'synthetic package UID text' and package == ns['PACKAGE']
            return self.current['uid']

        def digest_file(self, path):
            assert path == '/data/app/clearly-synthetic/base.apk'
            return {'sha256': self.current['sha256'], 'bytes': self.current['bytes']}

        def command(self, argv, name):
            self.mark('command')
            assert argv == ['/system/bin/pm', 'install', '-r', '--user', '0', str(bound['APK'])]
            assert not set(argv) & {'-R', '-t', '-d', '--downgrade', 'uninstall', 'clear'}
            assert name == 'install-terminal.json'
            assert self.saved['install-unknown.json']['outcome'] == 'unknown_until_terminal'
            assert self.saved['install-unknown.json']['retry_allowed'] is False
            if self.fault == 'unknown':
                raise OSError('synthetic unknown terminal')
            if self.fault == 'interrupt':
                raise KeyboardInterrupt('synthetic interruption')
            return dict(exit_code=1 if self.fault == 'exit' else (None if self.fault == 'unknown_code' else 0),
                        stdout='Failure [SYNTHETIC]' if self.fault == 'stdout' else 'Success\n',
                        stderr='synthetic diagnostic' if self.fault == 'stderr' else '')

        def compare(self, before, after):
            self.mark('compare')
            assert before == self.saved['before.json'] and after == self.saved['after.json']
            return {'checks_passed': self.fault != 'comparison', 'checks': {'synthetic': self.fault != 'comparison'}}

    def case(install=True, fault=None, status='held', commands=0, reason=None, bindings=None):
        ns.update(bound if bindings is None else bindings)
        rt, result, interrupted = Fake(fault), None, False
        try:
            result = ns['run'](rt, install)
        except KeyboardInterrupt:
            interrupted = True
        assert rt.counts.get('command', 0) == commands, rt.events
        if fault == 'interrupt':
            assert interrupted and result is None
        else:
            assert not interrupted and result['status'] == status, result
            assert result['retry_allowed'] is False and result['test_dispatch_attempted'] is False
            assert result['install_attempted'] is (commands == 1)
            if reason:
                assert result.get('reason') == reason, result
        if bindings is not None:
            assert not rt.events, rt.events
        if commands:
            assert rt.events.index('save:install-unknown.json') < rt.events.index('command')
        if fault in ('unknown', 'interrupt', 'exit', 'stdout', 'stderr', 'unknown_code'):
            assert rt.events[-1] == 'command' and rt.counts['installed'] == 2, rt.events
            assert 'install-unknown.json' in rt.saved and 'installed-identity.json' not in rt.saved
        if fault == 'comparison':
            assert result['comparison']['checks_passed'] is False
            assert rt.saved['comparison.json']['checks_passed'] is False
        if isinstance(fault, tuple) and fault[0] == 'existing':
            assert rt.saved[fault[1]] == {'synthetic_original_receipt': True}
        if status == 'same_key_replacement_verified':
            assert rt.counts['identity'] == 2 and rt.counts['payload'] == 2 and rt.counts['installed'] == 3
            assert rt.counts['snapshot'] == 2 and rt.counts['compare'] == 1
            assert result['installed']['uid'] == 10743
        if status == 'preserving_replacement_preflight_verified':
            assert rt.counts['identity'] == rt.counts['snapshot'] == rt.counts['installed'] == rt.counts['payload'] == 1
        return {'commands': rt.counts.get('command', 0), 'reason': None if result is None else result.get('reason')}

    for install in (False, True):
        record('unbound_' + ('replace' if install else 'check') + '_zero_operations',
               lambda install=install: case(install=install, bindings=constants, reason='artifact_bindings_pending_or_invalid'))
    for key in BINDINGS:
        record('missing_' + key + '_zero_operations', lambda key=key: case(bindings=dict(bound, **{key: None})))
    invalid = [('bad_hash', {'APK_SHA': 'NOT_A_SHA256'}), ('wrong_payload_path', {'APK': bound['BASE'] / 'synthetic-wrong.apk'}),
               ('bool_payload_size', {'APK_BYTES': True}), ('not_new_payload', {'APK_SHA': bound['OLD_APK_SHA'],
                'APK': bound['BASE'] / ('nativeui-tests-srgb-' + bound['OLD_APK_SHA'][:8] + '.apk')}),
               ('wrong_certificate_audit', {'AUDITED_CERTIFICATE_SHA': synthetic('wrong-certificate')})]
    for name, changes in invalid:
        record(name + '_zero_operations', lambda changes=changes: case(bindings=dict(bound, **changes)))
    record('check_zero_commands', lambda: case(install=False, status='preserving_replacement_preflight_verified'))
    record('replacement_exactly_one_preserving_pm', lambda: case(status='same_key_replacement_verified', commands=1))
    for index, label in ((1, 'initial'), (2, 'late')):
        record(label + '_device_identity_drift', lambda index=index: case(fault=('identity', index)))
        record(label + '_new_payload_drift', lambda index=index: case(fault=('payload', index)))
        for key in ('uid', 'sha256', 'bytes', 'runner'):
            record(label + '_old_' + key + '_drift', lambda index=index, key=key: case(fault=('installed', index, key)))
    record('late_old_record_equality_guard', lambda: case(fault='admission_record_drift', reason='old_test_identity_changed_before_replace'))
    record('old_split_payload_refused', lambda: case(fault=('installed', 1, 'paths'), reason='apk_path_unknown'))
    for key in ('uid', 'sha256'):
        record('post_' + key + '_drift_not_success', lambda key=key: case(fault=('installed', 3, key), commands=1))
    for index, label in ((1, 'pre'), (2, 'post')):
        for package in ('qa', 'production'):
            record(label + '_' + package + '_uid_isolation', lambda index=index, package=package: case(
                fault=('isolation', index, package), commands=0 if index == 1 else 1))
    record('false_comparison_saved_and_returned', lambda: case(fault='comparison', commands=1, reason='preservation_checks_failed'))
    for receipt, commands in (('before.json', 0), ('install-unknown.json', 0), ('installed-identity.json', 1)):
        record('existing_' + receipt + '_preserved', lambda receipt=receipt, commands=commands: case(
            fault=('existing', receipt), commands=commands, reason='FileExistsError'))
    for fault in ('exit', 'stdout', 'stderr', 'unknown_code'):
        record('terminal_' + fault + '_not_success_no_postwork', lambda fault=fault: case(
            fault=fault, commands=1, reason='install_terminal_not_success'))
    record('unknown_once_no_postwork_or_replay', lambda: case(fault='unknown', commands=1, reason='OSError'))
    record('interrupt_once_propagates_no_postwork_or_replay', lambda: case(fault='interrupt', commands=1))
    assert source.read_bytes() == raw, 'source changed during controls'
    return dict(status='PASS' if all(r['passed'] for r in rows) else 'FAIL', tests=len(rows),
                passed=sum(r['passed'] for r in rows), controls=rows, source=str(source), source_sha256=sha(raw),
                controls_sha256=sha(Path(__file__).read_bytes()), parent_sha256=PARENT_SHA,
                inherited_methods_ast_identical=unchanged,
                reused_transport=dict(path=str(TRANSPORT), sha256=sha(transport_raw), tests=5, passed=5, rerun=False),
                source_binding_globals_all_none=True, main_validation_precedes_runtime=True,
                selected_ast=['Hold', 'need', 'validate_bindings', 'install_argv', 'run', 'Runtime.installed'],
                synthetic_identity_scheme='sha256("SYNTHETIC ONLY; NO APK: " + label); old/new bytes 101/202',
                driver_imported=False, runtime_instantiated=False, subprocess_calls=0, device_calls=False,
                apk_identity_bound=False, source_unchanged=True,
                limits=['In-memory replacement control flow and installed identity parsing only.',
                        'Transport evidence reused by exact parent hash and command AST equality; no Popen controls rerun.',
                        'Payload drift is injected; unchanged payload/snapshot/compare helpers and real metadata are not executed.',
                        'No APK, certificate, device, install, preservation, ART, or runtime acceptance claim.'])


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--source', type=Path, required=True)
    p.add_argument('--sha256', required=True)
    p.add_argument('--attempt', required=True)
    args = p.parse_args()
    assert re.fullmatch(r'[a-z0-9][a-z0-9_-]*', args.attempt)
    out = OUT / args.attempt
    out.mkdir(mode=0o700, exist_ok=False)
    with (out / 'replacement-controls.stdout.log').open('x') as stdout, (out / 'replacement-controls.stderr.log').open('x') as stderr:
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            try:
                result = exercise(args.source, args.sha256)
            except Exception as error:
                traceback.print_exc()
                result = dict(status='FAIL', fatal=type(error).__name__, reason=str(error), source_sha256=args.sha256)
            with (out / 'replacement-controls-result.json').open('x') as stream:
                json.dump(result, stream, indent=2)
                stream.write('\n')
    print(json.dumps({'status': result['status'], 'tests': result.get('tests'), 'passed': result.get('passed'), 'output': str(out)}))
    return 0 if result['status'] == 'PASS' else 1


if __name__ == '__main__':
    raise SystemExit(main())
