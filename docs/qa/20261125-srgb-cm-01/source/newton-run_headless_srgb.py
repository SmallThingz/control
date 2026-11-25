#!/usr/bin/env python3
"""One Averroes-operated headless ART run; no install, input, window launch or retry.

Stage beside frozen qa_recovery.py under the existing root-private provider code directory.
This fixed profile selects exactly three sRGB numeric methods; old driver remains unchanged.
Averroes must first review the actual APK manifest/signer and exclusive package ownership.
Example (PUBLIC audited hashes, never credentials):
  python -B run_headless_srgb.py --apk-sha256 HEX64 \
    --runner androidx.test.runner.AndroidJUnitRunner \
    --attempt-dir /data/local/.tmp/control-cm-provider-e4-20261124/code/srgb-7e-01 \
    --app-sha256 OPTIONAL_UIQA_HEX64
Omit --app-sha256 to omit the independent public QA/production samples.
Exit: 0 = three tests passed with complete evidence; 1 = JUnit/command failure;
2 = preflight/evidence failure; 3 = unknown dispatch outcome. Never replay an
unknown run. A reserved attempt directory is never reused or deleted here.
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
STAGING = Path('/data/local/.tmp/control-cm-provider-e4-20261124/code')
PACKAGE = 'app.smallthingz.control.nativeui.tests'
RUNNER = 'androidx.test.runner.AndroidJUnitRunner'
CLASS = 'smallthingz.ui.controls.SrgbLuminanceAndroidTest'
METHODS = frozenset(('everyRuntimeTableEntryMatchesTheOriginalChannelBits',
                     'fullArgbLuminanceMatchesOriginalBitsAcrossRepresentativeColors',
                     'alphaIsIgnoredForEveryPrefixAcrossRepresentativeRgb'))
LIBRARY = '7e4b0c382d255d4251e60c81306c35a2eeb1977d'
APP_SOURCE = '7530138778fd37429fe5d9f00834b32426edfd2e'
TEST_SOURCE_SHA = '2efa7da5c3497a78508858be114be232669b1ca9a4ebee8a20c509a0c796f14f'
HELPER_SHA = '8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2'
OWNER = 0
FLAGS = os.O_NOFOLLOW | os.O_CLOEXEC


class Refused(Exception):
    """Fixed, nonsecret diagnostic codes only."""


def need(condition, code):
    if not condition:
        raise Refused(code)


def sha_arg(value):
    if not re.fullmatch(r'[0-9a-f]{64}', value):
        raise argparse.ArgumentTypeError('full lowercase SHA-256 required')
    return value


def error_code(error):
    return str(error) if isinstance(error, Refused) else type(error).__name__


def open_directory(path):
    """Reject symlinks in every component; return a held directory descriptor."""
    need(path.is_absolute() and '..' not in path.parts, 'absolute_directory_required')
    fd = os.open('/', os.O_RDONLY | os.O_DIRECTORY | FLAGS)
    try:
        for part in path.parts[1:]:
            child = os.open(part, os.O_RDONLY | os.O_DIRECTORY | FLAGS, dir_fd=fd)
            os.close(fd)
            fd = child
        return fd
    except BaseException:
        os.close(fd)
        raise


def private_directory(fd):
    s = os.fstat(fd)
    need(s.st_uid == OWNER and stat.S_IMODE(s.st_mode) == 0o700, 'owned_0700_directory_required')


def reserve_attempt(path):
    need(path.parent == STAGING and re.fullmatch(r'srgb-7e-[A-Za-z0-9_-]+', path.name),
         'attempt_must_be_new_named_child_of_established_staging')
    parent = open_directory(STAGING)
    try:
        private_directory(parent)
        os.mkdir(path.name, 0o700, dir_fd=parent)
        os.fsync(parent)  # Preserve the reservation even if a later step fails.
        fd = os.open(path.name, os.O_RDONLY | os.O_DIRECTORY | FLAGS, dir_fd=parent)
        try:
            private_directory(fd)
        except BaseException:
            os.close(fd)
            raise
        return fd
    finally:
        os.close(parent)


def output(fd, name):
    descriptor = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | FLAGS, 0o600, dir_fd=fd)
    stream = os.fdopen(descriptor, 'wb')
    try:
        os.fchmod(descriptor, 0o600)
        os.fsync(fd)
        return stream
    except BaseException:
        stream.close()
        raise


def save(fd, name, value):
    with output(fd, name) as stream:
        stream.write((json.dumps(value, sort_keys=True, allow_nan=False) + '\n').encode())
        stream.flush()
        os.fsync(stream.fileno())
    os.fsync(fd)


def load_helper():
    parent = open_directory(STAGING)
    try:
        descriptor = os.open('qa_recovery.py', os.O_RDONLY | FLAGS | os.O_NONBLOCK, dir_fd=parent)
        with os.fdopen(descriptor, 'rb') as stream:
            s = os.fstat(stream.fileno())
            need(stat.S_ISREG(s.st_mode) and s.st_uid == OWNER and s.st_nlink == 1
                 and stat.S_IMODE(s.st_mode) in (0o400, 0o600), 'helper_not_private_regular_file')
            data = stream.read(65537)
        need(hashlib.sha256(data).hexdigest() == HELPER_SHA, 'helper_hash_mismatch')
    finally:
        os.close(parent)
    module = types.ModuleType('qa_recovery_frozen')
    # Execute the exact hashed bytes, never reopen a potentially changed module.
    exec(compile(data, str(STAGING / 'qa_recovery.py'), 'exec'), module.__dict__)
    return module


def test_identity(q, expected, runner):
    component = PACKAGE + '/' + runner
    uid = q.package_uid(q.command('/system/bin/cmd', 'package', 'list', 'packages',
                                  '-U', '--user', '0', PACKAGE), PACKAGE)
    paths = q.command('/system/bin/pm', 'path', '--user', '0', PACKAGE).splitlines()
    need(len(paths) == 1 and paths[0].startswith('package:/data/app/')
         and paths[0].endswith('/base.apk'), 'test_monolithic_apk_required')
    apk = q.digest_file(paths[0][8:])
    need(apk['sha256'] == expected, 'installed_test_apk_hash_mismatch')
    entries = q.command('/system/bin/pm', 'list', 'instrumentation', PACKAGE).splitlines()
    need(entries == ['instrumentation:' + component + ' (target=' + PACKAGE + ')'],
         'exact_self_targeting_registered_runner_required')
    return {'package': PACKAGE, 'uid': uid, 'apk_sha256': apk['sha256'],
            'apk_bytes': apk['bytes'], 'runner': runner, 'component': component}


def public_sample(q, expected_app):
    """Public metadata only: intentionally do NOT call q.snapshot/qa_files."""
    qa, production = q.package_snapshot(q.QA), q.package_snapshot(q.PRODUCTION)
    return {'sample_wall_ms': time.time_ns() // 1000000, 'qa': qa, 'production': production,
            'listeners': q.listeners(), 'qa_expected_hash_matches': qa['apk_sha256'] == expected_app,
            'qa_production_uids_distinct': qa['uid'] != production['uid'],
            'limits': 'Independent public point sample; no idle gate or causal/continuous-isolation claim.'}


def sampled(fd, name, operation):
    try:
        result = {'available': True, 'value': operation()}
    except Exception as error:
        result = {'available': False, 'error': error_code(error)}
    save(fd, name, result)
    return result


def validate_stdout(stream, exit_code):
    """Require three paired named successes, exact total, one OK3 and terminal -1."""
    block, active, completed, indices, terminal = {}, None, set(), set(), []
    ok_count = 0
    valid = True
    for raw in stream:
        line = raw.decode('utf-8', errors='replace').rstrip('\r\n')
        if terminal and line.strip():
            valid = False  # Terminal must follow all statuses and be the final nonempty line.
        if any(x in line for x in ('FAILURES!!!', 'INSTRUMENTATION_FAILED:',
                                   'INSTRUMENTATION_ABORTED:', 'Process crashed', 'shortMsg=')):
            valid = False
        if line == 'OK (3 tests)':
            ok_count += 1
        if line.startswith('INSTRUMENTATION_STATUS: '):
            key, sep, value = line[len('INSTRUMENTATION_STATUS: '):].partition('=')
            if sep and key in ('class', 'test', 'numtests', 'current'):
                if key in block:
                    valid = False
                block[key] = value
        elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
            code = line[len('INSTRUMENTATION_STATUS_CODE: '):]
            name = block.get('test')
            if name is not None:
                identity = (name, block.get('current'))
                valid &= (block.get('class') == CLASS and name in METHODS
                          and block.get('numtests') == '3' and identity[1] in ('1', '2', '3'))
                if code == '1':
                    valid &= active is None and name not in completed and identity[1] not in indices
                    active = identity
                elif code == '0':
                    valid &= active == identity and name not in completed
                    completed.add(name)
                    indices.add(identity[1])
                    active = None
                else:
                    valid = False  # Includes errors, ignored and assumption-skipped cases.
            elif code != '0':
                valid = False
            block = {}
        elif line.startswith('INSTRUMENTATION_CODE: '):
            valid &= (not block and active is None and completed == METHODS
                      and indices == {'1', '2', '3'} and ok_count == 1 and not terminal)
            terminal.append(line[len('INSTRUMENTATION_CODE: '):])
    passed = bool(valid and not block and active is None and completed == METHODS
                  and indices == {'1', '2', '3'} and terminal == ['-1'] and ok_count == 1 and exit_code == 0)
    return {'passed': passed, 'completed_methods': sorted(completed), 'expected_methods': sorted(METHODS),
            'ok_3_count': ok_count, 'terminal_codes': terminal, 'command_exit_code': exit_code,
            'scope': 'Headless Android numeric equivalence only; no rendered-pixel or performance proof.'}


def retained(fd, name):
    descriptor = os.open(name, os.O_RDONLY | FLAGS, dir_fd=fd)
    with os.fdopen(descriptor, 'rb') as stream:
        s = os.fstat(stream.fileno())
        need(stat.S_ISREG(s.st_mode) and s.st_uid == OWNER and s.st_nlink == 1
             and stat.S_IMODE(s.st_mode) == 0o600, 'evidence_mode_or_owner_changed')
        sha = hashlib.file_digest(stream, 'sha256').hexdigest()
        return {'bytes': s.st_size, 'sha256': sha, 'mode': '0600'}


def execute(args, fd):
    q = load_helper()
    argv = ['/system/bin/am', 'instrument', '-w', '-r', '--user', '0',
            '-e', 'class', ','.join(CLASS + '#' + method for method in sorted(METHODS)), '-e', 'disableAnalytics', 'true', PACKAGE + '/' + args.runner]
    save(fd, 'request.json', {'argv': argv, 'expected_test_apk_sha256': args.apk_sha256,
         'expected_uiqa_sha256': args.app_sha256, 'library_source': LIBRARY, 'app_source': APP_SOURCE,
         'test_source_sha256': TEST_SOURCE_SHA, 'helper_sha256': HELPER_SHA,
         'source_binding': 'Root binds the supplied audited APK hash to this source; not verified from dex.',
         'retry_allowed': False})
    before = sampled(fd, 'test-before.json', lambda: test_identity(q, args.apk_sha256, args.runner))
    need(before['available'], 'test_identity_preflight_failed')
    public_before = None
    if args.app_sha256:
        public_before = sampled(fd, 'public-before.json', lambda: public_sample(q, args.app_sha256))
        need(public_before['available'], 'public_preflight_unavailable')
        value = public_before['value']
        need(value['qa_expected_hash_matches'] and value['qa_production_uids_distinct']
             and before['value']['uid'] not in (value['qa']['uid'], value['production']['uid']),
             'public_hash_or_uid_admission_failed')
    # Re-resolve the package's UID/hash/runner immediately before dispatch.
    admission = sampled(fd, 'test-admission.json', lambda: test_identity(q, args.apk_sha256, args.runner))
    need(admission == before, 'test_identity_changed_before_dispatch')
    env = dict(os.environ)
    env.pop('LD_LIBRARY_PATH', None)
    env.pop('LD_PRELOAD', None)
    with output(fd, 'stdout.txt') as stdout, output(fd, 'stderr.txt') as stderr:
        save(fd, 'dispatch.json', {'argv': argv, 'test_identity': admission['value'],
             'dispatch_wall_ms': time.time_ns() // 1000000, 'outcome': 'unknown_until_exit_receipt'})
        process = None
        try:
            # No subprocess.run/context manager: interruption must not kill the child.
            process = subprocess.Popen(argv, env=env, stdout=stdout, stderr=stderr)
            code = process.wait()  # No timeout, polling monitor, signal or retry.
        except BaseException as error:
            save(fd, 'exit.json', {'known': False, 'error': error_code(error),
                 'dispatcher_pid': None if process is None else process.pid,
                 'stdout_complete': False, 'stderr_complete': False, 'retry_allowed': False})
            return {'outcome': 'unknown', 'junit': None, 'exit_code': 3, 'retry_allowed': False}
        os.fsync(stdout.fileno())
        os.fsync(stderr.fileno())
        save(fd, 'exit.json', {'known': True, 'code': code, 'dispatcher_pid': process.pid,
             'stdout_complete': True, 'stderr_complete': True, 'exit_wall_ms': time.time_ns() // 1000000})
    # Post-sample failures remain separate from the retained JUnit transcript/result.
    after = sampled(fd, 'test-after.json', lambda: test_identity(q, args.apk_sha256, args.runner))
    public_after = sampled(fd, 'public-after.json', lambda: public_sample(q, args.app_sha256)) if args.app_sha256 else None
    descriptor = os.open('stdout.txt', os.O_RDONLY | FLAGS, dir_fd=fd)
    with os.fdopen(descriptor, 'rb') as stream:
        junit = validate_stdout(stream, code)
    identity_equal = after == before
    complete = identity_equal and (public_after is None or public_after['available'])
    observations = None
    if public_after and public_after['available']:
        observations = {key + '_samples_equal': public_before['value'][key] == public_after['value'][key]
                        for key in ('qa', 'production', 'listeners')}
        observations.update(qa_expected_hash_matches_after=public_after['value']['qa_expected_hash_matches'],
                            attribution='not_established', continuous_isolation='not_established')
    return {'outcome': 'complete' if complete else 'evidence_incomplete', 'junit': junit,
            'exit_code': (0 if junit['passed'] else 1) if complete else 2,
            'test_identity_samples_equal': identity_equal, 'public_samples_requested': bool(args.app_sha256),
            'public_observations': observations, 'stdout': retained(fd, 'stdout.txt'),
            'stderr': retained(fd, 'stderr.txt'), 'physical_render_qualified': False,
            'retry_allowed': False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apk-sha256', required=True, type=sha_arg)
    parser.add_argument('--runner', required=True, choices=(RUNNER,))
    parser.add_argument('--attempt-dir', required=True, type=Path)
    parser.add_argument('--app-sha256', type=sha_arg)
    args = parser.parse_args()
    fd = None
    os.umask(0o077)
    try:
        need(os.geteuid() == OWNER and Path('/system/bin/am').is_file(), 'android_root_required')
        fd = reserve_attempt(args.attempt_dir)
        result = execute(args, fd)
    except BaseException as error:
        result = {'outcome': 'blocked_or_incomplete', 'error': error_code(error),
                  'exit_code': 2, 'retry_allowed': False}
    if fd is not None:
        try:
            save(fd, 'summary.json', result)
        except BaseException:
            result = {'outcome': 'summary_write_failed', 'exit_code': 2, 'retry_allowed': False}
        finally:
            os.close(fd)
    print(json.dumps({'attempt_dir': str(args.attempt_dir), **result}, sort_keys=True))
    return result['exit_code']


if __name__ == '__main__':
    raise SystemExit(main())
