"""Exact selected controller AST; fake Adb only, no import/CLI/device/subprocess."""
import ast
import copy
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import time
import unittest

HERE = Path(__file__).resolve().parent
H = HERE.parent
OLD = (H / 'b13-native-cpu-control-v4.py').read_bytes()
NEW = (H / 'b13-native-cpu-control-v4-abort.py').read_bytes()
assert hashlib.sha256(OLD).hexdigest() == 'b4abbe194cd40d386b6b7472d1f6487c834add0fe3d8d1c3751d33581d907430'
TREE, PREVIOUS = ast.parse(NEW), ast.parse(OLD)
RUN = Path(sys.argv[1]).resolve()
RUN.mkdir(mode=0o700)
RC = json.loads((H / 'oem-host-observation.json').read_text())['readback']['result.json']['values']['init_rc'].encode()
dump = lambda node: ast.dump(node, include_attributes=False)
module = lambda nodes: ast.Module(body=nodes, type_ignores=[])
functions = lambda tree: {n.name: n for n in tree.body if isinstance(n, ast.FunctionDef)}
def phases(tree):
    return {ast.literal_eval(n.test.comparators[0]): n.body for n in ast.walk(tree)
            if isinstance(n, ast.If) and isinstance(n.test, ast.Compare)
            and isinstance(n.test.left, ast.Name) and n.test.left.id == 'phase'
            and len(n.test.ops) == 1 and isinstance(n.test.ops[0], ast.Eq)}
F, OLD_F, P, OLD_P = functions(TREE), functions(PREVIOUS), phases(TREE), phases(PREVIOUS)
CONSTANTS = {}
for name in ('NATIVE_RC_SHA', 'NATIVE_KEYS', 'TRACING_KEYS', 'QA_PACKAGE'):
    n = next(n for n in TREE.body if isinstance(n, ast.Assign)
             and any(isinstance(t, ast.Name) and t.id == name for t in n.targets))
    CONSTANTS[name] = ast.literal_eval(n.value)
CONSTANTS['TRACING_RESTORED'] = dict(zip(CONSTANTS['TRACING_KEYS'], ('false', 'stopped', 'stopped', 'stopped')))
assert hashlib.sha256(RC).hexdigest() == CONSTANTS['NATIVE_RC_SHA']

class Case:
    def __init__(self, name, enable_exit=0, persistent='1', service=''):
        self.root = RUN / name
        self.root.mkdir(mode=0o700)
        self.identity = {'synthetic_fixture': name}
        self.native = dict(zip(CONSTANTS['NATIVE_KEYS'], (service, persistent, '', '1')))
        self.tracing = dict(CONSTANTS['TRACING_RESTORED'])
        self.rc = RC
        self.pid = None
        self.birth = 700
        self.cmdline = b'/system/bin/traced_perf\0'
        self.calls, self.writes = [], []
        self.normalized_service = 'stopped'
        self.hook = None
        self.interrupt_normalize = False
        self.env = dict(CONSTANTS, ROOT=self.root, identity=self.identity, json=json,
                        hashlib=hashlib, Path=Path, re=re, os=os, time=time, a=self)
        exec(compile(module(list(F.values())), 'exact-controller-functions', 'exec'), self.env)
        base = dict(states=dict(zip(CONSTANTS['NATIVE_KEYS'], ('', 'false', '', '1'))), init_rc_sha256=CONSTANTS['NATIVE_RC_SHA'])
        self.put('enable-stage/baseline.json', dict(identity=self.identity, native=base))
        self.put('restore/result.json', dict(restoration_commands_terminal=True, capture_sessions_remaining=0))
        argv = ['/system/bin/setprop', 'persist.traced_perf.enable', '1']
        self.put('native-enable/native-enable.dispatch.json', dict(argv=argv, outcome='unknown'))
        self.put('native-enable/native-enable.json', dict(argv=argv, terminal=True, drained=True, exit_code=enable_exit))
        self.original_dispatch = (self.root / 'native-enable/native-enable.dispatch.json').read_bytes()

    def put(self, rel, value):
        p = self.root / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(json.dumps(value, indent=2) + '\n')

    def read(self, rel):
        return json.loads((self.root / rel).read_text())

    def phase(self, name, suffix=''):
        out = self.root / (name + suffix)
        out.mkdir(mode=0o700)
        self.env['o'] = out
        exec(compile(module(P[name]), 'exact-phase-' + name, 'exec'), self.env)
        return self.read(name + suffix + '/result.json') if (out / 'result.json').exists() else None

    def shell(self, argv, sinks):
        self.calls.append(list(argv))
        if self.hook:
            self.hook(argv)
        out, err, code = b'', b'', 0
        if argv[0] == '/system/bin/getprop':
            key = argv[1]
            value = self.native[key] if key in self.native else self.tracing[key]
            out = (value + '\n').encode()
        elif argv == ['/system/bin/cat', '/system/etc/init/traced_perf.rc']:
            out = self.rc
        elif argv == ['/system/bin/pidof', 'traced_perf']:
            out, code = (b'', 1) if self.pid is None else (str(self.pid).encode() + b'\n', 0)
        elif argv[0] == '/system/bin/cat' and argv[1].startswith('/proc/'):
            assert argv[1].split('/')[2] == str(self.pid)
            if argv[1].endswith('/stat'):
                out = (str(self.pid) + ' (traced_perf) ' + ' '.join(['S'] + ['0'] * 18 + [str(self.birth)])).encode()
            elif argv[1].endswith('/status'):
                out = b'Uid:\t9999\t9999\t9999\t9999\n'
            elif argv[1].endswith('/cmdline'):
                out = self.cmdline
            else:
                raise AssertionError(argv)
        elif argv[0] == '/system/bin/setprop':
            assert argv[1] == 'persist.traced_perf.enable'
            assert argv[2] in ('0', 'false'), 'no enable retry allowed in these controls'
            self.writes.append(list(argv))
            if self.interrupt_normalize:
                sinks[0](b'partial-normalize-output')
                sinks[1](b'partial-normalize-error')
                raise ConnectionResetError('synthetic transport interrupted')
            self.native['persist.traced_perf.enable'] = '' if argv[2] == '0' else 'false'
            if argv[2] == '0':
                self.native['init.svc.traced_perf'] = self.normalized_service
                self.pid = None
        else:
            raise AssertionError('unexpected fake command: ' + repr(argv))
        sinks[0](out)
        sinks[1](err)
        return dict(exit_code=code)

    def aborted_restored(self):
        self.phase('native-abort')
        self.phase('native-stop-check')
        self.phase('native-property-restore')
        return self.phase('restore-check')

class Controls(unittest.TestCase):
    def case(self, **kw):
        return Case(self._testMethodName, **kw)

    def held_without_write(self, c, phase='native-abort'):
        with self.assertRaises((AssertionError, FileNotFoundError, KeyError)):
            c.phase(phase)
        self.assertEqual(c.writes, [])
        self.assertFalse((c.root / phase / 'result.json').exists())
        self.assertEqual((c.root / 'native-enable/native-enable.dispatch.json').read_bytes(), c.original_dispatch)

    def test_protected_functions_and_phases_unchanged(self):
        self.assertEqual(set(F) - set(OLD_F), {'pre_capture_abort_terminal', 'native_cleanup_record', 'native_abort_complete'})
        for name in OLD_F:
            self.assertEqual(dump(F[name]), dump(OLD_F[name]), name)
        changed = {'native-stop-check', 'native-property-restore', 'restore-check'}
        for name in OLD_P:
            if name not in changed:
                self.assertEqual(dump(module(P[name])), dump(module(OLD_P[name])), name)
        self.assertEqual(set(P) - set(OLD_P), {'native-abort'})

    def test_denied_enable_exact_baseline_no_mutation(self):
        c = self.case(enable_exit=1, persistent='false')
        r = c.phase('native-abort')
        self.assertTrue(r['no_effect_restored'])
        self.assertEqual(r['enable_terminal']['exit_code'], 1)
        final = c.phase('restore-check')
        self.assertTrue(final['restoration_confirmed'])
        self.assertTrue(final['pre_capture_abort_complete'])
        self.assertFalse(final['native_lifecycle_complete'])
        self.assertTrue(final['native_restoration']['service_state_byte_equal'])
        self.assertEqual(c.writes, [])

    def test_acknowledged_no_effect_exit_zero(self):
        c = self.case(persistent='false')
        c.phase('native-abort')
        self.assertTrue(c.phase('restore-check')['restoration_confirmed'])
        self.assertEqual(c.writes, [])

    def test_absent_daemon_normalize_restore_initialized_stopped(self):
        c = self.case()
        final = c.aborted_restored()
        self.assertTrue(final['restoration_confirmed'])
        self.assertTrue(final['native_restoration']['owned_initialized_stopped_transition'])
        self.assertFalse(final['native_restoration']['service_state_byte_equal'])
        self.assertFalse(final['native_lifecycle_complete'])
        self.assertEqual([x[2] for x in c.writes], ['0', 'false'])
        self.assertEqual((c.root / 'native-enable/native-enable.dispatch.json').read_bytes(), c.original_dispatch)

    def test_absent_daemon_remains_uninitialized(self):
        c = self.case()
        c.normalized_service = ''
        final = c.aborted_restored()
        self.assertTrue(final['restoration_confirmed'])
        self.assertTrue(final['native_restoration']['service_state_byte_equal'])
        self.assertFalse(final['native_restoration']['owned_initialized_stopped_transition'])

    def test_partial_acknowledged_enable_without_phase_result(self):
        c = self.case(enable_exit=1)
        self.assertFalse((c.root / 'native-enable/result.json').exists())
        self.assertTrue(c.aborted_restored()['restoration_confirmed'])

    def test_unknown_enable_preserved_hold(self):
        c = self.case()
        p = c.read('native-enable/native-enable.json')
        p.update(terminal=False, drained=False, exit_code=None, exception='original unknown')
        c.put('native-enable/native-enable.json', p)
        raw = (c.root / 'native-enable/native-enable.json').read_bytes()
        self.held_without_write(c)
        self.assertEqual((c.root / 'native-enable/native-enable.json').read_bytes(), raw)

    def test_enable_not_drained_hold(self):
        c = self.case()
        p = c.read('native-enable/native-enable.json'); p['drained'] = False
        c.put('native-enable/native-enable.json', p)
        self.held_without_write(c)

    def test_missing_enable_terminal_hold(self):
        c = self.case()
        # Only a generated fake fixture is removed; canonical evidence is never touched.
        (c.root / 'native-enable/native-enable.json').unlink()
        self.held_without_write(c)

    def test_wrong_enable_argv_hold(self):
        c = self.case()
        p = c.read('native-enable/native-enable.json'); p['argv'][-1] = '0'
        c.put('native-enable/native-enable.json', p)
        self.held_without_write(c)

    def test_capture_dispatch_hold(self):
        c = self.case(); c.put('start/start.dispatch.json', {'outcome': 'unknown'})
        self.held_without_write(c)

    def test_capture_ready_hold(self):
        c = self.case(); c.put('start/ready.json', {'owner': 'synthetic'})
        self.held_without_write(c)

    def test_established_dead_or_restarted_owner_hold(self):
        c = self.case(); c.put('native-owner.json', {'owner': {'pid': 40001, 'start_ticks': 1}})
        self.held_without_write(c)

    def test_foreign_process_even_with_stopped_property_hold(self):
        c = self.case(); c.pid = 40002
        self.held_without_write(c)

    def test_running_daemon_without_owner_hold(self):
        c = self.case(service='running'); c.pid = 40001
        self.held_without_write(c)

    def test_lazy_active_hold(self):
        c = self.case(); c.native['traced.lazy.traced_perf'] = '1'
        self.held_without_write(c)

    def test_lsm_changed_hold(self):
        c = self.case(); c.native['sys.init.perf_lsm_hooks'] = ''
        self.held_without_write(c)

    def test_unreviewed_oem_rc_hold(self):
        c = self.case(); c.rc += b'\n# synthetic changed OEM\n'
        self.held_without_write(c)

    def test_general_services_not_restored_hold(self):
        c = self.case(); c.tracing['init.svc.traced'] = 'running'
        self.held_without_write(c)

    def test_restoration_receipt_not_terminal_hold(self):
        c = self.case(); c.put('restore/result.json', dict(restoration_commands_terminal=False, capture_sessions_remaining=0))
        self.held_without_write(c)

    def test_other_trace_session_receipt_hold(self):
        c = self.case(); c.put('restore/result.json', dict(restoration_commands_terminal=True, capture_sessions_remaining=1))
        self.held_without_write(c)

    def test_unrecognized_property_hold(self):
        c = self.case(persistent='0')
        self.held_without_write(c)

    def test_no_effect_requires_exact_baseline(self):
        c = self.case(persistent='false', service='stopped')
        self.held_without_write(c)

    def test_changed_state_between_observations_hold(self):
        c = self.case()
        def hook(argv):
            if argv == ['/system/bin/getprop', 'init.svc.traced_perf'] and c.calls.count(argv) == 2:
                c.native['persist.traced_perf.enable'] = 'false'
        c.hook = hook
        self.held_without_write(c)

    def test_new_process_between_observations_hold(self):
        c = self.case()
        def hook(argv):
            if argv == ['/system/bin/pidof', 'traced_perf'] and c.calls.count(argv) == 2:
                c.pid = 40002
        c.hook = hook
        self.held_without_write(c)

    def test_normalization_unknown_retains_partial_and_no_replay(self):
        c = self.case(); c.interrupt_normalize = True
        with self.assertRaises(ConnectionResetError): c.phase('native-abort')
        self.assertEqual(len(c.writes), 1)
        self.assertFalse((c.root / 'native-abort/result.json').exists())
        r = c.read('native-abort/native-abort-normalize.json')
        self.assertFalse(r['terminal']); self.assertIsNone(r['exit_code'])
        self.assertEqual((c.root / 'native-abort/native-abort-normalize.stdout').read_bytes(), b'partial-normalize-output')
        self.assertEqual((c.root / 'native-abort/native-abort-normalize.stderr').read_bytes(), b'partial-normalize-error')
        with self.assertRaises(FileExistsError): c.phase('native-abort')
        self.assertEqual(len(c.writes), 1)

    def test_process_arrives_before_property_restore_hold(self):
        c = self.case(); c.phase('native-abort'); c.phase('native-stop-check'); c.pid = 40002
        before = copy.deepcopy(c.writes)
        with self.assertRaises(AssertionError): c.phase('native-property-restore')
        self.assertEqual(c.writes, before)

    def test_general_services_restart_before_property_restore_hold(self):
        c = self.case(); c.phase('native-abort'); c.phase('native-stop-check'); c.tracing['init.svc.traced'] = 'running'
        before = copy.deepcopy(c.writes)
        with self.assertRaises(AssertionError): c.phase('native-property-restore')
        self.assertEqual(c.writes, before)

    def test_abort_is_not_exportable_capture(self):
        c = self.case(); c.aborted_restored()
        before = len(c.calls)
        with self.assertRaises(AssertionError): c.phase('export')
        self.assertEqual(len(c.calls), before)
        self.assertFalse((c.root / 'export/result.json').exists())

    def test_no_completion_from_force_dispatch_alone(self):
        c = self.case(persistent='false')
        self.assertFalse(c.phase('restore-check')['restoration_confirmed'])

    def normal_owner(self):
        c = self.case(service='running'); c.pid = 40001
        owner = dict(pid=c.pid, uid=9999, start_ticks=c.birth, cmdline_sha256=hashlib.sha256(c.cmdline).hexdigest(), argv=['/system/bin/traced_perf'])
        c.put('native-owner.json', dict(identity=c.identity, owner=owner))
        c.put('native-enable/result.json', dict(force_enable_terminal=True))
        return c

    def test_normal_owner_lifecycle_still_completes(self):
        c = self.normal_owner(); c.phase('native-stop'); c.phase('native-stop-check'); c.phase('native-property-restore')
        final = c.phase('restore-check')
        self.assertTrue(final['native_lifecycle_complete'])
        self.assertFalse(final['pre_capture_abort_complete'])
        self.assertTrue(final['restoration_confirmed'])
        self.assertEqual([x[2] for x in c.writes], ['0', 'false'])

    def test_normal_owner_restarted_birth_hold(self):
        c = self.normal_owner(); c.birth += 1
        self.held_without_write(c, 'native-stop')

    def test_normal_owner_foreign_pid_hold(self):
        c = self.normal_owner(); c.pid = 40002
        self.held_without_write(c, 'native-stop')

    def test_normal_owner_unset_service_not_settled(self):
        c = self.normal_owner(); c.normalized_service = ''; c.phase('native-stop')
        self.assertFalse(c.phase('native-stop-check')['stopped_and_normalized'])
        self.assertFalse((c.root / 'native-stopped.json').exists())

suite = unittest.defaultTestLoader.loadTestsFromTestCase(Controls)
result = unittest.TextTestRunner(verbosity=2).run(suite)
descriptor = lambda p: dict(path=str(p), bytes=p.stat().st_size, sha256=hashlib.sha256(p.read_bytes()).hexdigest())
report = dict(status='PASS' if result.wasSuccessful() else 'FAIL', controls=result.testsRun,
              failures=len(result.failures), errors=len(result.errors), skipped=len(result.skipped),
              source=descriptor(H / 'b13-native-cpu-control-v4-abort.py'), test=descriptor(Path(__file__)),
              original=descriptor(H / 'b13-native-cpu-control-v4.py'),
              controller_imported=False, device_calls=False, subprocesses=False,
              actual_native_capture=False, limits='Exact selected AST with synthetic Adb responses. No Android service/property permission, race-free exclusivity or runtime restoration proven.')
(RUN / 'result.json').write_text(json.dumps(report, indent=2) + '\n')
raise SystemExit(0 if result.wasSuccessful() else 1)
