#!/usr/bin/env python3
"""Prospective root-only 090/107/e17/common-v8 physical IME invocation.

No install, task removal, credential filling, timeout, signal or retry. Root must
finish normal onboarding/manual fit, then normally close the owned QA task first.
The test itself requires unused empty QA editors and exercises synthetic app IC
operations; it neither grants permissions nor applies/persists credentials.

Required CLI paths are private direct children of the established phone staging
directory. Stage the existing pinned headless driver as --private-io, campaign2
root_wrapper.py as --root-wrapper and run_interface.py as --run-interface.
Only their private I/O, observation/admission and complete armed-bundle helpers
are reused; the performance-only run_slot/make_interface are NOT invoked.

--fixture JSON exact fields: schema=control-107-ime-fixture-v1, app_sha256,
source_revision, library_revision, observer_sha256, helper_sha256,
content_width_px, content_height_px, density_dpi, rotation, display_id,
launch_rect=[left,top,right,bottom], manual_reference_path,
manual_reference_sha256. The reference is root's actual new090 fit evidence.
--admission JSON exact fields: schema=control-107-ime-admission-v1, authorized,
manual_fit_verified, onboarding_complete_verified, empty_editors_verified,
attempt_name, fixture_sha256, app_sha256, observer_sha256, boot_id,
foreground_component, selected_ime, rotation, not_before_wall_ms, expires_wall_ms.
All four approvals must explicitly be true. Admission lasts at most 60 seconds
and must cover preflight and dispatch; it is NOT an instrumentation time limit.
No historical geometry, focus, UID or admission is reused. Each nonce is fresh.

Outputs are exclusive0600 in a fresh root-owned0700 attempt directory. Exit0
means one named JUnit pass plus runner/cleanup/preservation checks; independent
visual fit and physical-keyboard interaction remain separate qualifications.
Exit1 is a known failed/incomplete run, 2 is a pre-dispatch hold, 3 is unknown.
Never replay an unknown attempt; root reconciles it without automated cleanup.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys
import time
import types

sys.dont_write_bytecode = True
BASE = Path('/data/local/tmp/control-qa-active-recovery-20261124')
APP = '090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a'
SOURCE = '10707630765ddbe92544a5a4858d6809295f4015'
LIBRARY = 'e17bec64e38a2d4f1758f993dc1199a57b321a1a'
OBSERVER = 'bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb'
JAR_SHA = '3a9b37d638a264ad6885de085af092ab3d44b8a0e8ed72ad1729aa64224a98a7'
IO_SHA = '5fd25c4ffe6f0b26a42eee06065132639a52a410c586434ac6de55787c384fe5'
WRAPPER_SHA = '3d9d79bfdad22577d50716e648bc742840449b39b971c4028695b306729b6264'
ADAPTER_SHA = 'f07dfda6c5a4a8818d23d78dd5f72c4a27df266fef8dfcfcdd7451e4aecdadad'
PACKAGE = 'app.smallthingz.control.uiqa.cloud'
CLASS = 'dev.aicore.app.phone.qa.ControlPhysicalImeSmokeTest'
METHOD = 'actualEmptySettingsEditorBindsExistingImeOnPhysicalDisplay'
RUNNER = PACKAGE + '.test/dev.aicore.app.phone.qa.ControlPhysicalRunner'


class Hold(ValueError):
    """Fixed nonsecret rejection codes."""


def need(value, code):
    if not value:
        raise Hold(code)


def sha_arg(value):
    if not re.fullmatch(r'[0-9a-f]{64}', value):
        raise argparse.ArgumentTypeError('full lowercase SHA-256 required')
    return value


def private_bytes(path, expected):
    path = Path(path)
    need(path.parent == BASE and not path.is_symlink(), 'staged_direct_file_required')
    for part in (BASE, *BASE.parents):
        need(not part.is_symlink(), 'symlink_path')
    s = BASE.stat()
    need(s.st_uid == 0 and stat.S_IMODE(s.st_mode) == 0o700, 'staging_not_owned_0700')
    with open(path, 'rb', opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW | os.O_NONBLOCK)) as stream:
        before = os.fstat(stream.fileno())
        need(stat.S_ISREG(before.st_mode) and before.st_uid == 0 and before.st_nlink == 1
             and stat.S_IMODE(before.st_mode) in (0o400, 0o600)
             and before.st_size <= 8 * 1024 * 1024, 'private_regular_file_required')
        raw = stream.read()
        after = os.fstat(stream.fileno())
        fields = ('st_dev', 'st_ino', 'st_mode', 'st_uid', 'st_nlink', 'st_size', 'st_mtime_ns', 'st_ctime_ns')
        need(all(getattr(before, k) == getattr(after, k) for k in fields), 'input_changed_during_read')
    need(hashlib.sha256(raw).hexdigest() == expected, 'staged_hash_mismatch')
    return raw


def module(path, expected):
    raw = private_bytes(path, expected)
    result = types.ModuleType('pinned_' + Path(path).stem)
    result.__file__ = str(path)
    exec(compile(raw, str(path), 'exec'), result.__dict__)
    return result


def bindings(fixture, admission, args, adapter):
    identity = dict(app_sha256=APP, source_revision=SOURCE, library_revision=LIBRARY,
                    observer_sha256=OBSERVER, helper_sha256=JAR_SHA)
    dims = adapter.floating_tuple(args.geometry, adapter.WINDOW_V8)
    need(set(fixture) == {'schema', 'launch_rect', 'manual_reference_path',
                         'manual_reference_sha256'} | set(identity) | set(dims), 'fixture_fields')
    need(fixture['schema'] == 'control-107-ime-fixture-v1'
         and all(fixture[k] == v for k, v in identity.items()), 'fixture_identity')
    need(all(type(fixture[k]) is int and fixture[k] == v for k, v in dims.items()), 'fixture_geometry')
    rect = fixture['launch_rect']
    need(isinstance(rect, list) and len(rect) == 4
         and all(type(v) is int and 0 <= v < 2**31 for v in rect)
         and rect[2] - rect[0] == dims['content_width_px']
         and rect[3] - rect[1] == dims['content_height_px'], 'fixture_rectangle')
    sha_arg(fixture['manual_reference_sha256'])
    keys = {'schema', 'authorized', 'manual_fit_verified', 'onboarding_complete_verified',
            'empty_editors_verified', 'attempt_name', 'fixture_sha256', 'app_sha256',
            'observer_sha256', 'boot_id', 'foreground_component', 'selected_ime', 'rotation',
            'not_before_wall_ms', 'expires_wall_ms'}
    need(set(admission) == keys and admission['schema'] == 'control-107-ime-admission-v1', 'admission_fields')
    need(all(admission[k] is True for k in ('authorized', 'manual_fit_verified',
             'onboarding_complete_verified', 'empty_editors_verified')), 'explicit_root_admission_required')
    need(admission['attempt_name'] == args.attempt_dir.name
         and admission['fixture_sha256'] == args.fixture_sha256
         and admission['app_sha256'] == APP and admission['observer_sha256'] == OBSERVER,
         'admission_identity')
    need(type(admission['rotation']) is int and admission['rotation'] == dims['rotation'], 'admission_rotation')
    need(re.fullmatch(r'[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}', admission['boot_id']), 'admission_boot')
    for field in ('foreground_component', 'selected_ime'):
        need(re.fullmatch(r'[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+', admission[field]), 'admission_component')
    need(all(type(admission[k]) is int for k in ('not_before_wall_ms', 'expires_wall_ms'))
         and 0 <= admission['not_before_wall_ms'] < admission['expires_wall_ms']
         <= admission['not_before_wall_ms'] + 60000, 'admission_time')
    return dims


def interface(fixture, dims, fixture_sha, nonce, selected_ime):
    floating = dict(version='external-floating-fresh-v3', nonce=nonce, reference_sha256=fixture_sha, **dims)
    params = {'class': CLASS, 'controlqa_mode': 'ime-smoke', 'controlqa_contract': 'control-physical-ime-v1',
              'controlqa_app_sha256': APP, 'controlqa_test_sha256': OBSERVER,
              'controlqa_source_revision': SOURCE, 'controlqa_library_revision': LIBRARY,
              'disableAnalytics': 'true', 'controlqa_floating': json.dumps(floating, separators=(',', ':'))}
    argv = ['/system/bin/am', 'instrument', '-w', '-r', '--user', '0']
    for key, value in params.items():
        argv += ['-e', key, value]
    helper = ['/system/bin/app_process', '/system/bin', 'ControlFloatingLaunch']
    tail = [nonce, *map(str, fixture['launch_rect'])]
    armed = dict(qa_phase='physical_float_launch_armed', qa_mode='ime-smoke', qa_selection=CLASS,
                 qa_contract='control-physical-ime-v1', qa_target_package=PACKAGE,
                 physical_window_contract='external-floating-fresh-v3',
                 physical_launch_scope='external_new_task_fresh_instrumentation_process',
                 physical_floating_reference=params['controlqa_floating'], verified_app_sha256=APP,
                 verified_test_sha256=OBSERVER, operator_source_revision=SOURCE, operator_library_revision=LIBRARY,
                 admitted_existing_ime=selected_ime)
    # IME does not accept/emit the performance-only controlqa_geometry argument.
    return dict(parameters=params, floating_reference=floating, armed_status=armed,
                instrumentation_argv=argv + [RUNNER], probe_argv=helper + ['probe'] + tail,
                launch_argv=helper + ['launch'] + tail)


def observe(wrapper, q, invocation):
    uid = q.package_uid(q.command('/system/bin/cmd', 'package', 'list', 'packages', '-U',
                                  '--user', '0', PACKAGE + '.test'), PACKAGE + '.test')
    entries = q.command('/system/bin/pm', 'list', 'instrumentation', PACKAGE).splitlines()
    need(entries.count('instrumentation:' + RUNNER + ' (target=' + PACKAGE + ')') == 1, 'registered_runner')
    selected_ime = q.command('/system/bin/settings', '--user', '0', 'get', 'secure', 'default_input_method').strip()
    result = wrapper.observe(q, invocation)  # Hashes/UID/task inventory, then current physical state.
    result.update(observer_uid=uid, selected_ime=selected_ime)
    need(not result['errors'], 'observation_failed')
    need(uid not in (result['snapshot']['qa']['uid'], result['snapshot']['production']['uid']), 'observer_uid_not_isolated')
    return result


def admit(wrapper, observation, admission):
    wrapper.admit(observation, admission)  # Includes empty QA tasks, absent service/listeners, physical admission.
    need(observation['selected_ime'] == admission['selected_ime'], 'selected_ime_changed')


def result_checks(raw, code):
    block, active, completed, terminal, ok = {}, False, False, [], 0
    valid = True
    for line in raw.splitlines():
        if any(s in line for s in ('FAILURES!!!', 'INSTRUMENTATION_FAILED', 'INSTRUMENTATION_ABORTED', 'shortMsg=', 'Process crashed')):
            valid = False
        ok += line == 'OK (1 test)'
        if line.startswith('INSTRUMENTATION_STATUS: '):
            k, sep, v = line[len('INSTRUMENTATION_STATUS: '):].partition('=')
            if sep and k in ('class', 'test', 'current', 'numtests'):
                valid &= k not in block
                block[k] = v
        elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
            status = line.partition(':')[2].strip()
            if 'test' in block:
                valid &= block == dict(test=METHOD, **{'class': CLASS, 'current': '1', 'numtests': '1'})
                if status == '1':
                    valid &= not active and not completed
                    active = True
                elif status == '0':
                    valid &= active and not completed
                    active, completed = False, True
                else:
                    valid = False
            elif status != '0':
                valid = False
            block = {}
        elif line.startswith('INSTRUMENTATION_CODE: '):
            terminal.append(line.partition(':')[2].strip())
    return dict(named_junit_pass=bool(valid and not block and not active and completed and ok == 1
                                    and terminal == ['-1'] and code == 0),
                cleanup=re.findall(r'^INSTRUMENTATION_RESULT: physical_cleanup_complete=(.*)$', raw, re.M) == ['true'],
                launch_contract=re.findall(r'^INSTRUMENTATION_RESULT: physical_launch_contract_complete=(.*)$', raw, re.M) == ['true'],
                ime_bound_visible=raw.splitlines().count('INSTRUMENTATION_STATUS: qa_phase=physical_actual_editor_ime_bound_visible') == 1,
                app_input_connection_verified=raw.splitlines().count('INSTRUMENTATION_STATUS: qa_phase=physical_app_input_connection_protocol_verified') == 1)


def execute(args, io, wrapper, adapter, q, fd):
    save = lambda name, value: io.save(fd, name, value)
    process, code, dispatched, drained = None, None, False, False
    errors, dispatcher, before, helpers = [], None, None, {}
    def diagnostic(error):
        return str(error) if isinstance(error, (Hold, wrapper.Hold, q.Failure)) else type(error).__name__
    try:
        fixture = wrapper.strict_json(private_bytes(args.fixture, args.fixture_sha256))
        admission = wrapper.strict_json(private_bytes(args.admission, args.admission_sha256))
        dims = bindings(fixture, admission, args, adapter)
        private_bytes(fixture['manual_reference_path'], fixture['manual_reference_sha256'])
        jar = BASE / 'control-floating-launch-v2.jar'
        private_bytes(jar, JAR_SHA)
        invocation = interface(fixture, dims, args.fixture_sha256, os.urandom(16).hex(), admission['selected_ime'])
        save('fixture.json', fixture); save('admission.json', admission); save('command.json', invocation)
        env = dict(os.environ)
        for key in ('LD_LIBRARY_PATH', 'LD_PRELOAD'):
            env.pop(key, None)
        env['CLASSPATH'] = str(jar)

        def helper(argv, name, streams=None):
            # No subprocess.run context: an interrupted launch must not implicitly kill its child.
            out, err = streams or (io.output(fd, name + '-stdout.txt'), io.output(fd, name + '-stderr.txt'))
            helpers[name] = dict(dispatched=False, known=False, exit_code=None, pid=None)
            try:
                helpers[name]['dispatched'] = True
                child = subprocess.Popen(argv, env=env, stdout=out, stderr=err)
                helpers[name]['pid'] = child.pid
                status = child.wait()
                helpers[name].update(known=True, exit_code=status)
                out.flush(); err.flush(); os.fsync(out.fileno()); os.fsync(err.fileno())
            finally:
                out.close(); err.close()
            data = (args.attempt_dir / (name + '-stdout.txt')).read_text()
            save(name + '.json', dict(argv=argv, exit_code=status))
            need(status == 0, 'helper_exit')
            receipt = wrapper.strict_json(data)
            need(receipt.get('nonce') == invocation['floating_reference']['nonce'] and receipt.get('uid') == 0
                 and receipt.get('mode') == argv[3] and receipt.get('display') == 0
                 and receipt.get('windowing_mode') == 5 and receipt.get('bounds') == ' '.join(argv[-4:]), 'helper_identity')
            need(receipt.get('launched') is False if name == 'probe' else receipt.get('start_result') == 0, 'helper_result')

        before = observe(wrapper, q, invocation)
        save('before.json', before); admit(wrapper, before, admission)
        helper(invocation['probe_argv'], 'probe')
        fresh = observe(wrapper, q, invocation)
        save('pre-dispatch.json', fresh); admit(wrapper, fresh, admission)
        preservation = wrapper.preservation(q, before, fresh, invocation)
        save('pre-dispatch-preservation.json', preservation)
        need(preservation['checks_passed'] and before['observer_uid'] == fresh['observer_uid'], 'pre_dispatch_changed')
        dispatcher = adapter.ArmedLaunch(invocation)
        with io.output(fd, 'launch-stdout.txt') as launch_out, io.output(fd, 'launch-stderr.txt') as launch_err, \
                io.output(fd, 'stdout.txt') as raw, io.output(fd, 'stderr.txt') as err:
            save('dispatch.json', dict(argv=invocation['instrumentation_argv'], wall_ms=time.time_ns() // 1000000))
            admit(wrapper, fresh, admission)  # Saved values and clocks ONLY; no further Android reads.
            dispatched = True  # Any exception during Popen is an unknown submission, never retried.
            process = subprocess.Popen(invocation['instrumentation_argv'], env=env, stdout=subprocess.PIPE, stderr=err)
            def launch(argv):
                admit(wrapper, fresh, admission)  # No renewed guard/hash/probe on the armed path.
                helper(argv, 'launch', (launch_out, launch_err))  # Outputs already reserved; dispatch immediately.
            retention_failed = False
            for line in iter(process.stdout.readline, b''):
                if not retention_failed:
                    try:
                        raw.write(line); raw.flush()
                    except Exception:
                        retention_failed = True
                        dispatcher.failed = True
                        errors.append('transcript_retention_failed')
                if not dispatcher.failed:
                    try:
                        dispatcher.feed(line.decode('utf-8', errors='strict'), launch)
                    except Exception as error:
                        dispatcher.failed = True
                        errors.append(diagnostic(error))
            drained = not retention_failed
            code = process.wait()  # No timeout; never kill or retry.
            raw.flush(); err.flush(); os.fsync(raw.fileno()); os.fsync(err.fileno())
        dispatcher.finish()
    except BaseException as error:
        errors.append(diagnostic(error))
    unknown = (dispatched and code is None) or any(v['dispatched'] and not v['known'] for v in helpers.values())
    save('helper-exits.json', helpers)
    save('exit.json', dict(exit_code=code, dispatched=dispatched, known=not unknown,
                          stdout_complete=drained, pid=process.pid if process else None, errors=errors))
    checks, after = {}, None
    if before is not None:
        try:
            after = observe(wrapper, q, invocation)
            save('after.json', after)
            preserve = wrapper.preservation(q, before, after, invocation)
            save('preservation.json', preserve)
            checks['preservation'] = preserve['checks_passed']
            checks['observer_uid_preserved'] = before['observer_uid'] == after['observer_uid']
            checks['selected_ime_preserved'] = before['selected_ime'] == after['selected_ime']
        except BaseException as error:
            errors.append('after_' + type(error).__name__)
    if code is not None and drained:
        checks.update(result_checks((args.attempt_dir / 'stdout.txt').read_text(), code))
    passed = bool(dispatched and not unknown and code == 0 and not errors and after is not None
                  and checks and all(checks.values()) and dispatcher and dispatcher.consumed)
    status = 3 if unknown else 0 if passed else 1 if dispatched else 2
    evidence = {}
    for name in ('stdout.txt', 'stderr.txt'):
        path = args.attempt_dir / name
        if path.exists():
            evidence[name] = dict(q.digest_file(path), mode=oct(stat.S_IMODE(path.stat().st_mode)))
    save('summary.json', dict(exit_code=status, checks=checks, errors=errors, files=evidence,
         launch_consumed=bool(dispatcher and dispatcher.consumed), unknown=unknown,
         root_reconciliation_required=bool(unknown or (dispatched and not passed)),
         independent_visual_acceptance=False, continuous_isolation=False,
         scope='Actual IME binding plus synthetic app InputConnection checks; no performance or physical-key injection acceptance.'))
    return status


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ('private-io', 'root-wrapper', 'run-interface', 'fixture', 'admission', 'attempt-dir'):
        parser.add_argument('--' + name, required=True, type=Path)
    for name in ('fixture-sha256', 'admission-sha256'):
        parser.add_argument('--' + name, required=True, type=sha_arg)
    parser.add_argument('--geometry', required=True, choices=('1220x1952@0', '1220x1830@1', '1220x1830@3'))
    args = parser.parse_args(argv)
    fd = None
    os.umask(0o077)
    try:
        need(os.geteuid() == 0 and Path('/system/bin/am').is_file(), 'android_root_required')
        io = module(args.private_io, IO_SHA)
        wrapper = module(args.root_wrapper, WRAPPER_SHA)
        adapter = module(args.run_interface, ADAPTER_SHA)
        need(args.attempt_dir.parent == BASE and re.fullmatch(r'final-107-physical-ime-v8-[A-Za-z0-9_-]+',
             args.attempt_dir.name), 'fresh_named_attempt_required')
        parent = io.open_directory(BASE)
        try:
            io.private_directory(parent)
            os.mkdir(args.attempt_dir.name, 0o700, dir_fd=parent)
            os.fsync(parent)
            fd = os.open(args.attempt_dir.name, os.O_RDONLY | os.O_DIRECTORY | io.FLAGS, dir_fd=parent)
            io.private_directory(fd)
        finally:
            os.close(parent)
        q = io.load_helper()
        return execute(args, io, wrapper, adapter, q, fd)
    except BaseException as error:
        if fd is not None:
            io.save(fd, 'driver-error.json', {'error': type(error).__name__, 'outcome': 'reconcile_if_dispatch_record_exists'})
        print(json.dumps({'error': type(error).__name__, 'requires_root_review': True}))
        return 3 if fd is not None else 2
    finally:
        if fd is not None:
            os.close(fd)


if __name__ == '__main__':
    raise SystemExit(main())
