"""Focused exact-AST controls. Fake transport only; no controller import/CLI/device."""
import ast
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
SOURCE = H / 'b13-native-cpu-control-v4-init-stop-v2.py'
OLD = H / 'b13-native-cpu-control-v4-abort.py'
assert hashlib.sha256(SOURCE.read_bytes()).hexdigest() == '7f8cb551352ee35cdcec3c0c7a1bd8d178e0298a47ec3c5fb8df023ec4628edb'
assert hashlib.sha256(OLD.read_bytes()).hexdigest() == '9584fafa6b06e24af1076548c0725bf412cb1f7e98bac884461b66a6e3c539ab'
RUN = Path(sys.argv[1]).resolve()
RUN.mkdir(mode=0o700)
dump = lambda n: ast.dump(n, include_attributes=False)
module = lambda ns: ast.Module(body=ns, type_ignores=[])
functions = lambda t: {n.name: n for n in t.body if isinstance(n, ast.FunctionDef)}
def phases(tree):
    return {ast.literal_eval(n.test.comparators[0]): n.body for n in ast.walk(tree)
            if isinstance(n, ast.If) and isinstance(n.test, ast.Compare)
            and isinstance(n.test.left, ast.Name) and n.test.left.id == 'phase'
            and len(n.test.ops) == 1 and isinstance(n.test.ops[0], ast.Eq)}
TREE, PREVIOUS = ast.parse(SOURCE.read_bytes()), ast.parse(OLD.read_bytes())
F, OLD_F, P, OLD_P = functions(TREE), functions(PREVIOUS), phases(TREE), phases(PREVIOUS)
CONSTANTS = {}
for name in ('NATIVE_RC_SHA', 'NATIVE_KEYS', 'TRACING_KEYS', 'QA_PACKAGE'):
    n = next(n for n in TREE.body if isinstance(n, ast.Assign)
             and any(isinstance(t, ast.Name) and t.id == name for t in n.targets))
    CONSTANTS[name] = ast.literal_eval(n.value)
CONSTANTS['TRACING_RESTORED'] = dict(zip(CONSTANTS['TRACING_KEYS'], ('false', 'stopped', 'stopped', 'stopped')))
RC = json.loads((H / 'oem-host-observation.json').read_text())['readback']['result.json']['values']['init_rc'].encode()
fixture = (H / 'abort-recovery-v1/test_abort.py').read_bytes()
assert hashlib.sha256(fixture).hexdigest() == 'f7cc5730cfcc1770da3eb7e2deac6588eb9cd1ffc031b7cb7057a09c1b196bed'
fixture_case = next(n for n in ast.parse(fixture).body if isinstance(n, ast.ClassDef) and n.name == 'Case')
exec(compile(module([fixture_case]), 'retained-fake-transport-case', 'exec'))
BaseCase = Case

class Case(BaseCase):
    def __init__(self, name):
        super().__init__(name, persistent='', service='running')
        self.pid, self.birth, self.uid = 5074, 93890335, 9999
        self.ctl_exit, self.ctl_stderr, self.ctl_interrupt = 0, b'', False
        self.ctl_calls = 0
        owner = dict(pid=self.pid, uid=self.uid, start_ticks=self.birth,
                     cmdline_sha256=hashlib.sha256(self.cmdline).hexdigest(), argv=['/system/bin/traced_perf'])
        ready = dict(ready=True, owner=owner)
        self.put('native-ready/result.json', ready)
        self.put('native-owner.json', dict(identity=self.identity, receipt=str(self.root / 'native-ready/result.json'), **ready))
        self.put('restore/result.json', dict(restoration_commands_terminal=True, capture_sessions_remaining=0,
                                            owned_capture_process_end='absent'))
        self.put('native-stop/result.json', dict(stop_normalize_terminal=True, owner=owner))
        argv = ['/system/bin/setprop', 'persist.traced_perf.enable', '0']
        self.put('native-stop/native-stop-normalize.dispatch.json', dict(argv=argv, outcome='unknown'))
        self.put('native-stop/native-stop-normalize.json', dict(argv=argv, terminal=True, drained=True,
                                                              exit_code=0, stderr=dict(bytes=0)))
        self.owner_samples = 0
        self.change_second = None

    def shell(self, argv, sinks):
        if argv == ['/system/bin/pidof', 'traced_perf']:
            self.owner_samples += 1
            if self.owner_samples == 2 and self.change_second:
                self.change_second(self)
        if argv == ['/system/bin/setprop', 'ctl.stop', 'traced_perf']:
            self.calls.append(list(argv)); self.writes.append(list(argv)); self.ctl_calls += 1
            if self.ctl_interrupt:
                sinks[0](b'partial-out'); sinks[1](b'partial-err')
                raise ConnectionResetError('synthetic interrupted init-control transport')
            sinks[0](b''); sinks[1](self.ctl_stderr)
            if self.ctl_exit == 0 and not self.ctl_stderr:
                self.native['init.svc.traced_perf'] = 'stopped'; self.pid = None
            return dict(exit_code=self.ctl_exit)
        if argv == ['/system/bin/cat', f'/proc/{self.pid}/status'] and self.uid != 9999:
            self.calls.append(list(argv)); sinks[0](('Uid:\t' + '\t'.join([str(self.uid)]*4) + '\n').encode()); sinks[1](b'')
            return dict(exit_code=0)
        return super().shell(argv, sinks)

class Controls(unittest.TestCase):
    def case(self):
        return Case(self._testMethodName)

    def held(self, c):
        with self.assertRaises((AssertionError, FileNotFoundError, KeyError)):
            c.phase('native-init-stop')
        self.assertEqual(c.writes, [])
        self.assertFalse((c.root / 'native-init-stop/result.json').exists())

    def change_json(self, c, name, **change):
        v = c.read(name); v.update(change); c.put(name, v)

    def test_success_once_then_observed_stop_records_actual_mechanism(self):
        c = self.case(); result = c.phase('native-init-stop')
        self.assertTrue(result['settlement_pending']); self.assertEqual(c.owner_samples, 2)
        self.assertEqual(c.writes, [['/system/bin/setprop', 'ctl.stop', 'traced_perf']])
        stopped = c.phase('native-stop-check')
        self.assertTrue(stopped['stopped_and_normalized'])
        self.assertEqual(stopped['cleanup_mechanism'], 'init_ctl_stop')
        self.assertEqual(stopped['init_stop_receipt'], result['command'])
        self.assertEqual(c.native['persist.traced_perf.enable'], '')

    def test_unknown_init_stop_preserves_partial_and_blocks_completion(self):
        c = self.case(); c.ctl_interrupt = True
        with self.assertRaises(ConnectionResetError): c.phase('native-init-stop')
        r = c.read('native-init-stop/init-stop.json')
        self.assertFalse(r['terminal']); self.assertIsNone(r['exit_code'])
        self.assertEqual((c.root/'native-init-stop/init-stop.stdout').read_bytes(), b'partial-out')
        self.assertEqual((c.root/'native-init-stop/init-stop.stderr').read_bytes(), b'partial-err')
        with self.assertRaises(AssertionError): c.phase('native-stop-check')
        self.assertEqual(c.ctl_calls, 1)

    def test_nonzero_init_stop_has_no_success_or_retry(self):
        c = self.case(); c.ctl_exit = 1
        with self.assertRaises(AssertionError): c.phase('native-init-stop')
        self.assertEqual(c.read('native-init-stop/init-stop.json')['exit_code'], 1)
        self.assertFalse((c.root/'native-init-stop/result.json').exists())
        with self.assertRaises(AssertionError): c.phase('native-stop-check')
        self.assertEqual(c.ctl_calls, 1)

    def test_stderr_init_stop_requires_reconciliation(self):
        c = self.case(); c.ctl_stderr = b'error'
        with self.assertRaises(AssertionError): c.phase('native-init-stop')
        with self.assertRaises(AssertionError): c.phase('native-stop-check')
        self.assertEqual(c.ctl_calls, 1)

    def test_unknown_normalization_holds(self):
        c = self.case(); self.change_json(c, 'native-stop/native-stop-normalize.json', terminal=False, exit_code=None); self.held(c)

    def test_failed_normalization_holds(self):
        c = self.case(); self.change_json(c, 'native-stop/native-stop-normalize.json', exit_code=1); self.held(c)

    def test_mismatched_normalization_argv_holds(self):
        c = self.case(); self.change_json(c, 'native-stop/native-stop-normalize.dispatch.json', argv=['different']); self.held(c)

    def test_no_owner_holds(self):
        c = self.case(); (c.root/'native-owner.json').unlink(); self.held(c)

    def test_ready_receipt_mismatch_holds(self):
        c = self.case(); self.change_json(c, 'native-ready/result.json', ready=False); self.held(c)

    def test_foreign_pid_holds(self):
        c = self.case(); c.pid += 1; self.held(c)

    def test_same_pid_new_birth_between_samples_holds(self):
        c = self.case(); c.change_second = lambda x: setattr(x, 'birth', x.birth+1); self.held(c)

    def test_changed_command_between_samples_holds(self):
        c = self.case(); c.change_second = lambda x: setattr(x, 'cmdline', b'/system/bin/foreign\0'); self.held(c)

    def test_wrong_uid_holds(self):
        c = self.case(); c.uid = 2000; self.held(c)

    def test_lazy_activity_holds(self):
        c = self.case(); c.native['traced.lazy.traced_perf'] = '1'; self.held(c)

    def test_lsm_change_holds(self):
        c = self.case(); c.native['sys.init.perf_lsm_hooks'] = '0'; self.held(c)

    def test_not_normalized_holds(self):
        c = self.case(); c.native['persist.traced_perf.enable'] = '1'; self.held(c)

    def test_active_general_tracing_holds(self):
        c = self.case(); c.tracing['init.svc.traced'] = 'running'; self.held(c)

    def test_changed_rc_holds(self):
        c = self.case(); c.rc += b'changed'; self.held(c)

    def test_different_boot_binding_holds(self):
        c = self.case(); self.change_json(c, 'enable-stage/baseline.json', identity={'other_boot': True}); self.held(c)

    def test_active_capture_record_holds(self):
        c = self.case(); self.change_json(c, 'restore/result.json', capture_sessions_remaining=1); self.held(c)

    def test_no_repeat_phase_dispatch(self):
        c = self.case(); c.phase('native-init-stop')
        with self.assertRaises(FileExistsError): c.phase('native-init-stop')
        self.assertEqual(c.ctl_calls, 1)

    def test_property_only_cleanup_stays_distinct(self):
        c = self.case(); c.native['init.svc.traced_perf'] = 'stopped'; c.pid = None
        r = c.phase('native-stop-check')
        self.assertTrue(r['stopped_and_normalized']); self.assertEqual(r['cleanup_mechanism'], 'property_normalization')
        self.assertNotIn('init_stop_receipt', r); self.assertEqual(c.writes, [])

    def test_predispatch_hold_keeps_readonly_reconciliation_available(self):
        c = self.case(); c.native['traced.lazy.traced_perf'] = '1'; self.held(c)
        self.assertFalse((c.root/'native-init-stop/init-stop.dispatch.json').exists())
        c.native['traced.lazy.traced_perf'] = ''; c.native['init.svc.traced_perf'] = 'stopped'; c.pid = None
        r = c.phase('native-stop-check')
        self.assertTrue(r['stopped_and_normalized']); self.assertEqual(r['cleanup_mechanism'], 'property_normalization')
        self.assertEqual(c.writes, [])

    def test_late_lazy_state_change_holds(self):
        c = self.case(); seen = [0]
        def hook(argv):
            if argv == ['/system/bin/getprop', 'init.svc.traced_perf']:
                seen[0] += 1
                if seen[0] == 2: c.native['traced.lazy.traced_perf'] = '1'
        c.hook = hook; self.held(c)

    def test_late_general_state_change_holds(self):
        c = self.case(); seen = [0]
        def hook(argv):
            if argv == ['/system/bin/getprop', 'persist.traced.enable']:
                seen[0] += 1
                if seen[0] == 2: c.tracing['persist.traced.enable'] = '1'
        c.hook = hook; self.held(c)

    def test_all_other_functions_and_phases_unchanged(self):
        self.assertEqual(set(F)-set(OLD_F), {'known_native_normalization', 'native_init_stop_receipt'})
        for name in OLD_F:
            if name != 'native_cleanup_record': self.assertEqual(dump(F[name]), dump(OLD_F[name]), name)
        self.assertEqual(set(P)-set(OLD_P), {'native-init-stop'})
        for name in OLD_P:
            if name != 'native-stop-check': self.assertEqual(dump(module(P[name])), dump(module(OLD_P[name])), name)
        before_node = lambda tree: next(n for n in ast.walk(tree) if isinstance(n, ast.If) and isinstance(n.test, ast.Compare) and isinstance(n.test.left, ast.Name) and n.test.left.id == 'phase' and isinstance(n.test.ops[0], ast.In) and isinstance(n.test.comparators[0], ast.Tuple))
        self.assertEqual(dump(module(before_node(TREE).body)), dump(module(before_node(PREVIOUS).body)))
        self.assertEqual(hashlib.sha256((H/'native-cpu-v4.pending.pbtxt').read_bytes()).hexdigest(), '6d4e47a7f698e582ce83c544f98cc8e12c94df214d99bac7ddf177922d37aeac')

suite = unittest.defaultTestLoader.loadTestsFromTestCase(Controls)
result = unittest.TextTestRunner(verbosity=2).run(suite)
(RUN/'result.json').write_text(json.dumps(dict(source_sha256=hashlib.sha256(SOURCE.read_bytes()).hexdigest(),
    test_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(), tests=result.testsRun,
    failures=len(result.failures), errors=len(result.errors), successful=result.wasSuccessful(),
    scope='exact controller AST and retained fake transport; no import/CLI/device/Android/runtime proof'), indent=2)+'\n')
sys.exit(0 if result.wasSuccessful() else 1)
