#!/usr/bin/env python3
"""One USB/root invocation of the unchanged Android provider flow. Import performs no I/O."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import stat
import types

ENGINE = 'f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6'
FLOW = 'edd45d8106a3e886ae98d2eb4b0ce8c5ba0ec612f7b161d395bf7bc3b53cceef'
SCRIPTS = {
    'feature_flow.py': FLOW,
    'qa_recovery.py': '8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2',
    'qa_recovery_mcp.py': '4563b022aca5530b4dd76eb19d1117af11a081215f23ac81ed3848173f8887b8',
}
APP = 'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'
SOURCE = 'e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIBRARY = 'e17bec64e38a2d4f1758f993dc1199a57b321a1a'
SERIAL = 'MZONCYTO5DW8Y9S8'
QA = 'app.smallthingz.control.uiqa.cloud'
FIXTURE = 'app.smallthingz.control.qa.mcpprovider'
SU = '/vendor/xbin/su'
DEVICE_BASE = '/data/local/.tmp/control-usb-provider-e4-20261124'
GEOMETRY = dict(bounds=[40, 300, 1040, 1900], width=1000, height=1600,
                density_dpi=421, rotation=0, display_id=0)
POSITIVE = ('baseline', 'request-enable', 'resume-enable', 'active', 'call-status', 'call-echo', 'revoked', 'finish')
NEGATIVE = ('baseline', 'request-enable', 'resume-denial', 'denied-inactive', 'finish')
SCENARIOS = ('control-decline', 'provider-decline', 'positive')
RECEIPTS = ('root_capability_receipt_sha256', 'backend_staging_receipt_sha256',
            'fresh_issuance_receipt_sha256', 'normal_start_receipt_sha256', 'fixture_fit_receipt_sha256')


class Hold(Exception):
    pass


def need(ok, reason):
    if not ok:
        raise Hold(reason)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def pairs(items):
    result = {}
    for key, value in items:
        need(key not in result, 'duplicate_json_key')
        result[key] = value
    return result


def read_host(path, private=False):
    need(path.is_absolute() and '..' not in path.parts and
         not any(p.is_symlink() for p in (path, *path.parents)), 'host_path')
    with open(path, 'rb', opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW)) as stream:
        info = os.fstat(stream.fileno())
        need(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_size <= 131072, 'host_file')
        if private:
            need(info.st_uid == os.geteuid() and stat.S_IMODE(info.st_mode) == 0o600, 'host_private_file')
        else:
            need(info.st_uid in (0, os.geteuid()) and info.st_mode & 0o022 == 0, 'host_code_owner_mode')
        return stream.read(131073)


def module(path):
    raw = read_host(path)
    need(digest(raw) == ENGINE, 'engine_hash')
    value = types.ModuleType('provider_usb_transport')
    value.__file__ = str(path)
    exec(compile(raw, str(path), 'exec'), value.__dict__)
    return value


def profile(raw):
    value = json.loads(raw, object_pairs_hook=pairs)
    keys = {'schema', 'serial', 'source_commit', 'library_commit', 'qa_apk_sha256', 'qa_uid',
            'qa_first_install_time', 'fixture_uid', 'fixture_first_install_time', 'transport_id',
            'boot_id', 'geometry', 'su_path', 'python_path', 'python_sha256', 'script_dir',
            'state_dir', 'after_performance', *RECEIPTS}
    need(isinstance(value, dict) and set(value) == keys, 'profile_fields')
    need(value['schema'] == 'control-usb-provider-root-v1' and value['serial'] == SERIAL and
         value['source_commit'] == SOURCE and value['library_commit'] == LIBRARY and
         value['qa_apk_sha256'] == APP and value['qa_uid'] == 11519 and type(value['qa_uid']) is int,
         'profile_target')
    need(value['geometry'] == GEOMETRY and
         all(type(value['geometry'][k]) is int for k in GEOMETRY if k != 'bounds') and
         all(type(x) is int for x in value['geometry']['bounds']), 'profile_geometry')
    need(value['after_performance'] is True, 'performance_not_released')
    need(value['su_path'] == SU, 'root_path')
    need(type(value['transport_id']) is int and value['transport_id'] > 0, 'transport_pending')
    need(isinstance(value['boot_id'], str) and
         re.fullmatch(r'[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}', value['boot_id']), 'boot_pending')
    need(type(value['fixture_uid']) is int and value['fixture_uid'] >= 10000 and
         value['fixture_uid'] != 11519, 'fixture_uid_pending')
    for key in ('qa_first_install_time', 'fixture_first_install_time'):
        need(isinstance(value[key], str) and re.fullmatch(r'\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}', value[key]), 'installation_pending')
    for key in (*RECEIPTS, 'python_sha256'):
        need(isinstance(value[key], str) and re.fullmatch('[0-9a-f]{64}', value[key]), 'receipt_or_python_pending')
    python = value['python_path']
    need(isinstance(python, str) and re.fullmatch(r'/[A-Za-z0-9_./+-]+', python) and
         '..' not in Path(python).parts and Path(python).name.startswith('python'), 'python_pending')
    need(value['script_dir'] == DEVICE_BASE + '/code' and value['state_dir'] == DEVICE_BASE + '/state', 'device_namespace_pending')
    return value


def root_command(argv):
    # A single quoted command argument. No interpolated credentials, scripts, redirects or operators.
    return [SU, '-c', shlex.join(argv)]


def invocation(p, scenario, phase):
    need(scenario in SCENARIOS and phase in (POSITIVE if scenario == 'positive' else NEGATIVE), 'phase_scenario')
    leaf = 'usb-e4-f233-' + scenario + '-long-01.json'
    return root_command([p['python_path'], '-B', p['script_dir'] + '/feature_flow.py', phase,
        '--qa-scripts-dir', p['script_dir'], '--state', p['state_dir'] + '/' + leaf,
        '--expected-qa-sha256', APP, '--expected-script-sha256', FLOW,
        '--variant', 'long', '--scenario', scenario])


def preflight(e, b, p):
    device = e.identity(b)
    need(device['transport'] == dict(serial=SERIAL, usb='3-2', transport_id=p['transport_id']) and
         device['boot_id'] == p['boot_id'], 'device_changed')
    def checked(argv):
        return e.checked(b, root_command(argv))
    need(checked(['/system/bin/id', '-u']) == '0\n', 'root_uid_not_zero')
    for package, uid_key, install_key in ((QA, 'qa_uid', 'qa_first_install_time'),
                                         (FIXTURE, 'fixture_uid', 'fixture_first_install_time')):
        listing = checked(['/system/bin/cmd', 'package', 'list', 'packages', '-U', '--user', '0', package])
        rows = e.package_rows(listing)
        need(rows == [dict(package=package, uid=p[uid_key])], 'package_uid_changed')
        details = checked(['/system/bin/dumpsys', 'package', package])
        installs = re.findall(r'\bfirstInstallTime=([^\r\n]+)', details)
        need(len(installs) == 1 and installs[0].strip() == p[install_key], 'first_install_changed')
    # Original flow subsequently rechecks hashes, dedicated UIDs, unstopped status and all private/proc guards.
    for name, sha in SCRIPTS.items():
        path = p['script_dir'] + '/' + name
        need(checked(['/system/bin/sha256sum', path]) == sha + '  ' + path + '\n', 'staged_script_hash')
    python = p['python_path']
    need(checked(['/system/bin/sha256sum', python]) == p['python_sha256'] + '  ' + python + '\n', 'python_hash')
    probe = ('import fcntl,hashlib,http.client,json,os,pathlib,re,secrets,stat,sys,types;'
             'assert os.getuid()==0;print("control-provider-root-python-v1")')
    need(checked([python, '-B', '-c', probe]) == 'control-provider-root-python-v1\n', 'python_capability')
    return device


def run(args):
    need(digest(read_host(Path(__file__).absolute())) == args.driver_sha256, 'driver_hash')
    raw = read_host(args.profile, private=True)
    need(digest(raw) == args.profile_sha256, 'profile_hash')
    p = profile(raw)
    argv = invocation(p, args.scenario, args.phase)
    e = module(args.engine)
    e.no_symlinks(args.attempt_dir)
    args.attempt_dir.mkdir(mode=0o700)
    e.private_directory(args.attempt_dir)
    e.save(args.attempt_dir, 'inputs.json', dict(profile=p, profile_sha256=digest(raw),
        driver_sha256=args.driver_sha256, engine_sha256=ENGINE, scripts=SCRIPTS, argv=argv))
    attempted, terminal, payload, error = False, None, None, None
    with open(args.attempt_dir / 'backend.stdout', 'xb', opener=lambda p,f: os.open(p,f,0o600)) as out, \
         open(args.attempt_dir / 'backend.stderr', 'xb', opener=lambda p,f: os.open(p,f,0o600)) as err:
        try:
            b = e.Adb()
            e.save(args.attempt_dir, 'device.json', preflight(e, b, p))
            need(read_host(args.profile, private=True) == raw, 'profile_changed')
            e.save(args.attempt_dir, 'dispatch.unknown.json', dict(outcome='unknown', argv=argv, retry_allowed=False))
            attempted = True
            terminal = b.shell(argv, sinks=(out.write, err.write))
            out.flush(); err.flush()
            need((args.attempt_dir / 'backend.stderr').stat().st_size == 0, 'backend_stderr')
            stdout = (args.attempt_dir / 'backend.stdout').read_bytes()
            need(len(stdout) <= 16384, 'backend_result_size')
            payload = json.loads(stdout, object_pairs_hook=pairs)
            need(isinstance(payload, dict) and payload.get('phase') == args.phase and
                 type(payload.get('passed')) is bool, 'backend_result_shape')
            if payload['passed'] or payload.get('status') == 'pending_repeat_same_phase':
                need(payload.get('scenario') == args.scenario and payload.get('variant') == 'long' and
                     payload.get('qa_uid') == 11519 and payload.get('fixture_uid') == p['fixture_uid'] and
                     payload.get('submission_replay_allowed') is False and
                     payload.get('phone_ui_automated') is False, 'backend_result_binding')
                need(payload.get('status') in ('complete', 'already_complete', 'pending_repeat_same_phase'), 'backend_status')
                need(payload['passed'] == (payload['status'] != 'pending_repeat_same_phase'), 'backend_pass_status')
                need(terminal['exit_code'] == 0, 'backend_exit_conflict')
        except (Exception, KeyboardInterrupt) as failure:
            error = str(failure) if isinstance(failure, Hold) else type(failure).__name__
        finally:
            for stream in (out, err):
                stream.flush(); os.fsync(stream.fileno())
    fields = payload if isinstance(payload, dict) else {}
    result = dict(schema='control-usb-provider-root-result-v1', phase=args.phase, scenario=args.scenario,
        outcome='known_shell_exit' if terminal is not None else 'unknown' if attempted else 'not_dispatched',
        backend_exit_code=None if terminal is None else terminal['exit_code'], error=error,
        phase_passed=error is None and fields.get('passed') is True,
        backend_status=fields.get('status'),
        flow_complete=fields.get('flow_complete'),
        stdout_sha256=digest((args.attempt_dir / 'backend.stdout').read_bytes()),
        stderr_sha256=digest((args.attempt_dir / 'backend.stderr').read_bytes()),
        automatic_retry_allowed=False, manual_phase_repeat='only pending_repeat_same_phase reads its saved receipt',
        phone_ui_automated=False, physical_qualification_claim=False)
    e.save(args.attempt_dir, 'result.json', result)
    print(json.dumps(result, sort_keys=True))
    return 0 if error is None and terminal is not None and terminal['exit_code'] == 0 and payload is not None and (
        result['phase_passed'] or result['backend_status'] == 'pending_repeat_same_phase') else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ('engine', 'profile', 'attempt-dir'):
        parser.add_argument('--' + key, type=Path, required=True)
    for key in ('profile-sha256', 'driver-sha256'):
        parser.add_argument('--' + key, required=True)
    parser.add_argument('--scenario', choices=SCENARIOS, required=True)
    parser.add_argument('--phase', choices=tuple(dict.fromkeys(POSITIVE + NEGATIVE)), required=True)
    args = parser.parse_args()
    os.umask(0o077)
    try:
        return run(args)
    except (Exception, KeyboardInterrupt) as failure:
        print(json.dumps(dict(outcome='held', error=str(failure) if isinstance(failure, Hold) else type(failure).__name__,
                              automatic_retry_allowed=False)))
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
