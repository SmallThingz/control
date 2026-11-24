#!/usr/bin/env python3
"""Retained offline regressions for armed IME binding and unknown helper outcomes.

All Android observations, child processes and driver output files are simulated
in memory. Only this harness writes the requested exclusive local report packet.
Run from any directory with Python -B; --driver-revision can read the original
78c31a7 Git blob to preserve the failures. No app compilation or device action.
"""
import argparse
import copy
import hashlib
import io
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys
import time
import types
import unittest
from unittest.mock import patch

sys.dont_write_bytecode = True
HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
DRIVER = '.tmp/control-final-107/run-ime-v8.py'
PACKET = {}
MODULES = {}


def module(name, data):
    result = types.ModuleType(name)
    exec(compile(data, name, 'exec'), result.__dict__)
    return result


class MemoryStream(io.BytesIO):
    def close(self):
        self.flush()  # Preserve bytes for the assertions and retained packet.

    def fileno(self):
        return 999999  # fsync is mocked; never a real descriptor.


def scenario(kind):
    m, wrapper, adapter = (MODULES[k] for k in ('driver', 'wrapper', 'adapter'))
    files, saved, events = {}, {}, []

    class MemoryPath:
        def __init__(self, name):
            self.name = name

        def __truediv__(self, name):
            return MemoryPath(name)

        def read_text(self):
            return files[self.name].getvalue().decode()

        def exists(self):
            return self.name in files

        def stat(self):
            return types.SimpleNamespace(st_mode=stat.S_IFREG | 0o600)

    def output(fd, name):
        if name in files:
            raise FileExistsError(name)
        files[name] = MemoryStream()
        events.append('reserve:' + name)
        return files[name]

    def save(fd, name, value):
        if name in saved:
            raise FileExistsError(name)
        saved[name] = copy.deepcopy(value)
        events.append('save:' + name)

    args = types.SimpleNamespace(geometry='1220x1830@1',
        attempt_dir=MemoryPath('final-107-physical-ime-v8-synthetic'),
        fixture=Path('/synthetic-fixture'), admission=Path('/synthetic-admission'),
        fixture_sha256='a' * 64, admission_sha256='b' * 64)
    now = time.time_ns() // 1000000
    fixture = dict(schema='control-107-ime-fixture-v1', app_sha256=m.APP, source_revision=m.SOURCE,
        library_revision=m.LIBRARY, observer_sha256=m.OBSERVER, helper_sha256=m.JAR_SHA,
        **adapter.floating_tuple(args.geometry, adapter.WINDOW_V8), launch_rect=[0, 0, 1220, 1830],
        manual_reference_path=str(m.BASE / 'synthetic-reference'), manual_reference_sha256='c' * 64)
    admission = dict(schema='control-107-ime-admission-v1', authorized=True, manual_fit_verified=True,
        onboarding_complete_verified=True, empty_editors_verified=True, attempt_name=args.attempt_dir.name,
        fixture_sha256=args.fixture_sha256, app_sha256=m.APP, observer_sha256=m.OBSERVER,
        boot_id='12345678-1234-1234-1234-123456789abc', foreground_component='example/.Activity',
        selected_ime='example.ime/.A', rotation=1, not_before_wall_ms=now - 1000, expires_wall_ms=now + 59000)
    observation = dict(errors=[], started_wall_ms=now - 500, finished_wall_ms=now,
        started_monotonic_ns=time.monotonic_ns(), snapshot=dict(boot_id=admission['boot_id'],
            qa_service={'present': False}, qa={'uid': 10720}, listeners=[]), qa_tasks=[],
        physical=dict(recording=False, ime_shown=False, foreground_component=admission['foreground_component'],
            rotation=1, display_id=0), observer_uid=10710, selected_ime=admission['selected_ime'])

    def observe(*unused):
        events.append('observe:A')
        # Return to A in after-samples too: A->B->A must still fail at arming.
        return copy.deepcopy(observation)

    def private_bytes(path, expected):
        if path == args.fixture:
            return json.dumps(fixture).encode()
        if path == args.admission:
            return json.dumps(admission).encode()
        return b'synthetic-private-artifact'

    def transcript():
        armed = dict(saved['command.json']['armed_status'])
        # Model the pinned runner's independently observed field, not the driver's
        # expectation. Missing this expectation was the original A->B escape.
        armed.pop('admitted_existing_ime', None)
        if kind != 'missing_armed_ime':
            armed['admitted_existing_ime'] = 'example.ime/.B' if kind == 'changed_armed_ime' else 'example.ime/.A'
        value = ''.join('INSTRUMENTATION_STATUS: ' + k + '=' + v + '\n' for k, v in armed.items())
        value += 'INSTRUMENTATION_STATUS_CODE: 0\n'
        for code in ('1', '0'):
            for key, item in (('class', m.CLASS), ('test', m.METHOD), ('numtests', '1'), ('current', '1')):
                value += 'INSTRUMENTATION_STATUS: ' + key + '=' + item + '\n'
            value += 'INSTRUMENTATION_STATUS_CODE: ' + code + '\n'
        for phase in ('physical_actual_editor_ime_bound_visible', 'physical_app_input_connection_protocol_verified'):
            value += 'INSTRUMENTATION_STATUS: qa_phase=' + phase + '\nINSTRUMENTATION_STATUS_CODE: 0\n'
        return (value + 'INSTRUMENTATION_RESULT: physical_cleanup_complete=true\n'
                'INSTRUMENTATION_RESULT: physical_launch_contract_complete=true\n'
                'OK (1 test)\nINSTRUMENTATION_CODE: -1\n').encode()

    def interrupted_wait():
        raise KeyboardInterrupt('synthetic unknown probe outcome')

    def popen(argv, **kwargs):
        assert 'timeout' not in kwargs
        assert not {'LD_LIBRARY_PATH', 'LD_PRELOAD'} & kwargs['env'].keys()
        if argv[0] == '/system/bin/am':
            events.append('instrumentation')
            assert 'launch-stdout.txt' in files and 'launch-stderr.txt' in files
            return types.SimpleNamespace(pid=100, stdout=io.BytesIO(transcript()), wait=lambda: 0)
        assert argv[:3] == ['/system/bin/app_process', '/system/bin', 'ControlFloatingLaunch']
        mode = argv[3]
        assert mode in ('probe', 'launch')
        events.append(mode)
        if mode == 'probe' and kind == 'probe_spawn_unknown':
            raise OSError('synthetic ambiguous probe submission')
        receipt = dict(nonce=argv[4], uid=0, mode=mode, display=0, windowing_mode=5, bounds=' '.join(argv[-4:]))
        receipt.update(launched=False) if mode == 'probe' else receipt.update(start_result=0)
        kwargs['stdout'].write(json.dumps(receipt).encode())
        wait = interrupted_wait if mode == 'probe' and kind == 'probe_wait_unknown' else lambda: 0
        return types.SimpleNamespace(pid=101, wait=wait)

    q = types.SimpleNamespace(Failure=type('SyntheticQaFailure', (Exception,), {}),
        digest_file=lambda p: dict(sha256=hashlib.sha256(files[p.name].getvalue()).hexdigest(),
                                   bytes=len(files[p.name].getvalue())))
    outputs = types.SimpleNamespace(output=output, save=save)
    with patch.object(m, 'private_bytes', side_effect=private_bytes), \
            patch.object(m, 'observe', side_effect=observe), \
            patch.object(wrapper, 'preservation', return_value={'checks_passed': True}), \
            patch.object(m.subprocess, 'Popen', side_effect=popen), patch.object(m.os, 'fsync'):
        code = m.execute(args, outputs, wrapper, adapter, q, 123)
    packet = dict(exit_code=code, events=events, receipts=saved,
                  synthetic_outputs={k: v.getvalue().decode() for k, v in files.items()})
    PACKET[kind] = packet
    return packet


class ImeDriverGuardsTest(unittest.TestCase):
    def assert_no_retry(self, result):
        for event in ('probe', 'instrumentation', 'launch'):
            self.assertLessEqual(result['events'].count(event), 1)

    def test_matching_armed_ime_launches_once(self):
        result = scenario('matching_armed_ime')
        self.assertEqual(0, result['exit_code'])
        self.assertEqual(1, result['events'].count('launch'))
        self.assertFalse(result['receipts']['summary.json']['root_reconciliation_required'])
        self.assert_no_retry(result)

    def test_changed_armed_ime_blocks_launch_even_when_after_sample_returns_to_A(self):
        result = scenario('changed_armed_ime')
        self.assertEqual(1, result['exit_code'])
        self.assertNotIn('launch', result['events'])
        self.assertTrue(result['receipts']['summary.json']['root_reconciliation_required'])
        self.assert_no_retry(result)

    def test_missing_armed_ime_blocks_launch(self):
        result = scenario('missing_armed_ime')
        self.assertEqual(1, result['exit_code'])
        self.assertNotIn('launch', result['events'])
        self.assert_no_retry(result)

    def check_unknown_probe(self, kind):
        result = scenario(kind)
        self.assertEqual(3, result['exit_code'])
        self.assertTrue(result['receipts']['summary.json']['unknown'])
        self.assertFalse(result['receipts']['exit.json']['dispatched'])
        self.assertTrue(result['receipts']['summary.json']['root_reconciliation_required'])
        self.assertNotIn('instrumentation', result['events'])
        self.assertNotIn('launch', result['events'])
        self.assert_no_retry(result)

    def test_unknown_probe_wait_requires_reconciliation_before_instrumentation(self):
        self.check_unknown_probe('probe_wait_unknown')

    def test_unknown_probe_spawn_requires_reconciliation_before_instrumentation(self):
        self.check_unknown_probe('probe_spawn_unknown')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--driver-revision')
    args = parser.parse_args()
    output = args.output.absolute()
    if output.parent != HERE or not re.fullmatch(r'ime-driver-regression-[A-Za-z0-9_-]+', output.name):
        parser.error('output must be a new ime-driver-regression-* directory beside this harness')
    if args.driver_revision and not re.fullmatch(r'[0-9a-f]{40}', args.driver_revision):
        parser.error('driver revision must be an exact full Git commit')
    os.umask(0o077)
    output.mkdir(mode=0o700, exist_ok=False)
    raw = subprocess.check_output(['git', 'show', args.driver_revision + ':' + DRIVER], cwd=ROOT) \
        if args.driver_revision else (ROOT / DRIVER).read_bytes()
    MODULES['driver'] = module('driver_under_test', raw)
    bindings = {'driver': hashlib.sha256(raw).hexdigest(), 'harness': hashlib.sha256(Path(__file__).read_bytes()).hexdigest()}
    for name, filename, expected in (
            ('wrapper', 'root_wrapper.py', MODULES['driver'].WRAPPER_SHA),
            ('adapter', 'run_interface.py', MODULES['driver'].ADAPTER_SHA)):
        data = (ROOT / 'docs/qa/20261124-control-app/performance/campaign2-binding' / filename).read_bytes()
        assert hashlib.sha256(data).hexdigest() == expected, 'pinned helper changed'
        MODULES[name] = module(name, data)
        bindings[name] = expected
    log = io.StringIO()
    result = unittest.TextTestRunner(stream=log, verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(ImeDriverGuardsTest))
    report = dict(schema='control-107-ime-driver-guard-regressions-v1', hashes=bindings,
        driver_revision=args.driver_revision, tests_run=result.testsRun,
        failures=len(result.failures), errors=len(result.errors), passed=result.wasSuccessful(),
        scope='Offline mocks only; no Android calls/child processes, app builds or runtime acceptance. Baseline lookup uses local Git.',
        fixtures=PACKET)
    for name, data in (('report.json', (json.dumps(report, indent=2, sort_keys=True) + '\n').encode()),
                       ('unittest.log', log.getvalue().encode())):
        fd = os.open(output / name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
        with os.fdopen(fd, 'wb') as stream:
            stream.write(data); stream.flush(); os.fsync(stream.fileno())
    print(json.dumps(dict(output=str(output), tests_run=result.testsRun, failures=len(result.failures),
                         errors=len(result.errors), passed=result.wasSuccessful(), hashes=bindings)))
    return 0 if result.wasSuccessful() else 1


if __name__ == '__main__':
    raise SystemExit(main())
