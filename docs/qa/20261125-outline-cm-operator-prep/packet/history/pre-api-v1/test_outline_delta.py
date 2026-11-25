"""Focused offline controls for the new five-count and old/new-runner delta."""
import ast
import contextlib
import hashlib
import io
import json
from pathlib import Path
import socket
import subprocess
import sys
import types
import unittest
from unittest.mock import patch

B = Path(__file__).parent

def load(name):
    p = B / name
    m = types.ModuleType(name); m.__file__ = str(p)
    exec(compile(p.read_bytes(), str(p), 'exec'), m.__dict__)
    return m

p = load('five_method_result.py')
r = load('replace_nativeui_outline.py')
e = load('operator_endpoints.py')

def pair(name, index, count=5):
    fields = ''.join('INSTRUMENTATION_STATUS: ' + k + '=' + str(v) + '\n'
                     for k, v in [('class', p.CLASS), ('test', name),
                                  ('numtests', count), ('current', index)])
    return fields + 'INSTRUMENTATION_STATUS_CODE: 1\n' + fields + 'INSTRUMENTATION_STATUS_CODE: 0\n'

NAMES = sorted(p.METHODS)
GOOD = ''.join(pair(n, i) for i, n in enumerate(NAMES, 1)) + 'OK (5 tests)\nINSTRUMENTATION_CODE: -1\n'

class OutlineDelta(unittest.TestCase):
    def test_exact_five(self):
        self.assertTrue(p.validate_stdout(io.BytesIO(GOOD.encode()), 0)['passed'])

    def test_reordered_five(self):
        s = ''.join(pair(n, i) for i, n in enumerate(reversed(NAMES), 1)) + 'OK (5 tests)\nINSTRUMENTATION_CODE: -1\n'
        self.assertTrue(p.validate_stdout(io.BytesIO(s.encode()), 0)['passed'])

    def test_old_three_total_holds(self):
        s = GOOD.replace('numtests=5', 'numtests=3').replace('OK (5 tests)', 'OK (3 tests)')
        self.assertFalse(p.validate_stdout(io.BytesIO(s.encode()), 0)['passed'])

    def test_fifth_missing_holds(self):
        s = GOOD.replace(pair(NAMES[-1], 5), '')
        self.assertFalse(p.validate_stdout(io.BytesIO(s.encode()), 0)['passed'])

    def test_duplicate_index_holds(self):
        self.assertFalse(p.validate_stdout(io.BytesIO(GOOD.replace('current=5', 'current=4').encode()), 0)['passed'])

    def test_duplicate_method_holds(self):
        self.assertFalse(p.validate_stdout(io.BytesIO(GOOD.replace(NAMES[-1], NAMES[0]).encode()), 0)['passed'])

    def test_old_numeric_method_holds(self):
        s = GOOD.replace(NAMES[-1], 'everyRuntimeTableEntryMatchesTheOriginalChannelBits')
        self.assertFalse(p.validate_stdout(io.BytesIO(s.encode()), 0)['passed'])

    def test_skipped_fifth_holds(self):
        s = GOOD.replace(pair(NAMES[-1], 5), pair(NAMES[-1], 5).replace('CODE: 0', 'CODE: -3'))
        self.assertFalse(p.validate_stdout(io.BytesIO(s.encode()), 0)['passed'])

    def test_trailing_failure_holds(self):
        self.assertFalse(p.validate_stdout(io.BytesIO((GOOD + 'FAILURES!!!\n').encode()), 0)['passed'])

    def test_nonzero_or_unknown_terminal_holds(self):
        for code in (1, None):
            self.assertFalse(p.validate_stdout(io.BytesIO(GOOD.encode()), code)['passed'])

    def runtime(self, expected_sha, expected_bytes, registered, uid=10743):
        rt = r.Runtime.__new__(r.Runtime)
        rt.q = types.SimpleNamespace(package_uid=lambda text, pkg: uid,
                                    digest_file=lambda path: dict(sha256=expected_sha, bytes=expected_bytes))
        def text(argv):
            if argv[1:3] == ['list', 'instrumentation']:
                return registered
            if argv[1] == 'path':
                return 'package:/data/app/fixture/base.apk\n'
            return 'package:' + r.PACKAGE + ' uid:' + str(uid) + '\n'
        rt.text = text
        return rt

    def registration(self, runner):
        return 'instrumentation:' + r.PACKAGE + '/' + runner + ' (target=' + r.PACKAGE + ')\n'

    def test_old_standard_runner_accepted(self):
        rt = self.runtime(r.OLD_APK_SHA, r.OLD_APK_BYTES, self.registration(r.OLD_RUNNER))
        self.assertEqual(rt.installed(r.OLD_APK_SHA, r.OLD_APK_BYTES)['runner'], r.OLD_RUNNER)

    def test_old_custom_runner_rejected(self):
        rt = self.runtime(r.OLD_APK_SHA, r.OLD_APK_BYTES, self.registration(r.NEW_RUNNER))
        with self.assertRaisesRegex(r.Hold, 'self_runner_changed'):
            rt.installed(r.OLD_APK_SHA, r.OLD_APK_BYTES)

    def test_new_custom_runner_accepted(self):
        with patch.object(r, 'APK_SHA', 'a' * 64), patch.object(r, 'APK_BYTES', 123):
            rt = self.runtime(r.APK_SHA, r.APK_BYTES, self.registration(r.NEW_RUNNER))
            self.assertEqual(rt.installed(r.APK_SHA, r.APK_BYTES)['runner'], r.NEW_RUNNER)

    def test_new_standard_or_extra_runner_rejected(self):
        with patch.object(r, 'APK_SHA', 'a' * 64), patch.object(r, 'APK_BYTES', 123):
            for registered in [self.registration(r.OLD_RUNNER), self.registration(r.NEW_RUNNER) + self.registration(r.OLD_RUNNER)]:
                with self.assertRaisesRegex(r.Hold, 'self_runner_changed'):
                    self.runtime(r.APK_SHA, r.APK_BYTES, registered).installed(r.APK_SHA, r.APK_BYTES)

    def test_unknown_expected_identity_holds_before_metadata(self):
        rt = r.Runtime.__new__(r.Runtime)
        with self.assertRaisesRegex(r.Hold, 'unknown_installed_identity_phase'):
            rt.installed('b' * 64, 4)

    def test_old_uid_drift_holds(self):
        rt = self.runtime(r.OLD_APK_SHA, r.OLD_APK_BYTES, self.registration(r.OLD_RUNNER), 10744)
        with self.assertRaisesRegex(r.Hold, 'existing_test_uid_changed'):
            rt.installed(r.OLD_APK_SHA, r.OLD_APK_BYTES)

    def test_pending_holds_before_runtime_or_state(self):
        with patch.object(r, 'Runtime', side_effect=AssertionError('Runtime entered')), \
             patch.object(sys, 'argv', ['outline', 'replace', '--attempt', 'cm-nativeui-outline-replace-01']), \
             contextlib.redirect_stdout(io.StringIO()) as out:
            self.assertEqual(r.main(), 2)
        self.assertFalse(json.loads(out.getvalue())['install_attempted'])

    def test_no_transport_or_run_behavior_change(self):
        parent = Path('/workspace/control/docs/qa/20261125-srgb-cm-01/source/newton-replace_nativeui_srgb.py')
        raw = parent.read_bytes()
        self.assertEqual(hashlib.sha256(raw).hexdigest(), '68bc2a64c694a08f140f24caf73b3f5b2076ab521cd77197f4c038de4ad703e2')
        def methods(tree):
            return {n.name: ast.dump(n) for n in ast.walk(tree) if isinstance(n, ast.FunctionDef)}
        old, new = methods(ast.parse(raw)), methods(ast.parse((B/'replace_nativeui_outline.py').read_bytes()))
        for name in old:
            if name not in ('validate_bindings', 'installed', 'main'):
                self.assertEqual(old[name], new[name], name)

    def test_junit_not_sufficient_for_protocol_acceptance(self):
        checks = {n + '_samples_equal': True for n in ('size', 'density', 'font_scale', 'focus', 'boot')}
        self.assertFalse(e.complete({'passed': True}, checks, None))
        self.assertFalse(e.complete({'passed': True}, checks, False))
        self.assertTrue(e.complete({'passed': True}, checks, True))
        checks['focus_samples_equal'] = False
        self.assertFalse(e.complete({'passed': True}, checks, True))

    def test_endpoint_missing_or_truthy_value_is_not_success(self):
        self.assertFalse(e.complete({'passed': True}, {}, True))
        checks = {n + '_samples_equal': 1 for n in ('size', 'density', 'font_scale', 'focus', 'boot')}
        self.assertFalse(e.complete({'passed': True}, checks, True))

if __name__ == '__main__':
    with patch.object(socket, 'socket', side_effect=AssertionError('network forbidden')), \
         patch.object(subprocess, 'Popen', side_effect=AssertionError('subprocess forbidden')):
        unittest.main(verbosity=2)
