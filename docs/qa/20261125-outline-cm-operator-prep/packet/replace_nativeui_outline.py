"""One same-key native fixture replacement by Averroes; no test dispatch or replay.

UNBOUND preparation: actual new APK, custom runner, source and audit pins pending.
The QA update must complete before this profile is used.
No uninstall, clear, downgrade, fresh-install fallback, or source credential.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import types

BASE = Path('/data/local/.tmp/control-cm-provider-e4-20261124')
PACKAGE = 'app.smallthingz.control.nativeui.tests'
OLD_APK_SHA = 'e0553260f86e55eafe368d03bed1e6e2f531a58451dc5af7e70617b69b8f985c'
OLD_APK_BYTES = 16080553
TEST_UID = 10743
CERTIFICATE_SHA = '8f5ae8eba6876572b86c6838f395e74402e1b79d1ff2fbef4cc279fa28455825'
APK = None
APK_SHA = None
APK_BYTES = None
QA_SHA = None
AUDITED_CERTIFICATE_SHA = None
SEALED_HANDOFF_SHA = None
ARTIFACT_RECEIPT_SHA = None
LIBRARY = None
APP_SOURCE = None
TEST_SOURCE_SHA = None
BOOT = '38dbc44a-275f-4a97-8b1f-1a597938efaa'
OLD_RUNNER = 'androidx.test.runner.AndroidJUnitRunner'
NEW_RUNNER = 'smallthingz.ui.components.NativeOutlineFloatingRunner'
HELPER_SHA = '8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2'

def install_argv():
    return ['/system/bin/pm', 'install', '-r', '--user', '0', str(APK)]

class Hold(Exception):
    pass

def need(ok, reason):
    if not ok:
        raise Hold(reason)

def validate_bindings():
    for value in (APK_SHA, QA_SHA, SEALED_HANDOFF_SHA, ARTIFACT_RECEIPT_SHA, TEST_SOURCE_SHA):
        need(isinstance(value, str) and re.fullmatch(r'[0-9a-f]{64}', value), 'artifact_bindings_pending_or_invalid')
    need(isinstance(APK, Path) and APK.parent == BASE
         and APK.name == 'nativeui-tests-outline-' + APK_SHA[:8] + '.apk', 'exact_new_payload_path_required')
    need(type(APK_BYTES) is int and APK_BYTES > 0 and APK_SHA != OLD_APK_SHA, 'new_payload_identity_required')
    need(AUDITED_CERTIFICATE_SHA == CERTIFICATE_SHA, 'same_certificate_audit_required')
    need(isinstance(NEW_RUNNER, str) and re.fullmatch(r'[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)+', NEW_RUNNER)
         and NEW_RUNNER != OLD_RUNNER, 'audited_custom_runner_required')
    need(all(isinstance(v, str) and re.fullmatch(r'[0-9a-f]{40}', v) for v in (APP_SOURCE, LIBRARY)),
         'honest_source_provenance_required')

def run(rt, install):
    result = {'status': 'held', 'install_attempted': False, 'retry_allowed': False,
              'test_dispatch_attempted': False, 'expected_apk_sha256': APK_SHA,
              'expected_old_apk_sha256': OLD_APK_SHA, 'expected_uid': TEST_UID,
              'sealed_handoff_sha256': SEALED_HANDOFF_SHA, 'artifact_receipt_sha256': ARTIFACT_RECEIPT_SHA,
              'audited_certificate_sha256': AUDITED_CERTIFICATE_SHA,
              'library_source': LIBRARY, 'app_source': APP_SOURCE, 'test_source_sha256': TEST_SOURCE_SHA}
    try:
        validate_bindings()
        rt.identity()
        before = rt.snapshot(); rt.save('before.json', before)
        prior = rt.installed(OLD_APK_SHA, OLD_APK_BYTES); rt.save('test-before.json', prior)
        need(prior['uid'] == TEST_UID and prior['uid'] not in (before['qa']['uid'], before['production']['uid']), 'old_uid_not_isolated')
        rt.payload()
        if not install:
            result.update(status='preserving_replacement_preflight_verified')
            return result
        rt.identity()
        admission = rt.installed(OLD_APK_SHA, OLD_APK_BYTES); rt.save('test-admission.json', admission)
        need(admission == prior, 'old_test_identity_changed_before_replace')
        rt.payload()
        argv = install_argv()
        rt.save('install-unknown.json', {'argv': argv, 'outcome': 'unknown_until_terminal', 'retry_allowed': False})
        result['install_attempted'] = True
        terminal = rt.command(argv, 'install-terminal.json')
        need(terminal['exit_code'] == 0 and terminal['stdout'].strip() == 'Success'
             and not terminal['stderr'], 'install_terminal_not_success')
        installed = rt.installed(APK_SHA, APK_BYTES); rt.save('installed-identity.json', installed)
        after = rt.snapshot(); rt.save('after.json', after)
        need(installed['uid'] == prior['uid'] == TEST_UID
             and installed['uid'] not in (after['qa']['uid'], after['production']['uid']), 'replacement_uid_not_preserved')
        comparison = rt.compare(before, after); rt.save('comparison.json', comparison)
        result.update(installed=installed, comparison=comparison)
        need(comparison['checks_passed'], 'preservation_checks_failed')
        result['status'] = 'same_key_replacement_verified'
    except Exception as error:
        result['reason'] = str(error) if isinstance(error, Hold) else type(error).__name__
    return result

class Runtime:
    def __init__(self, attempt):
        os.umask(0o077)
        self.out = BASE / attempt
        self.out.mkdir(mode=0o700)
        p = BASE / 'code/qa_recovery.py'; data = p.read_bytes()
        need(hashlib.sha256(data).hexdigest() == HELPER_SHA, 'metadata_helper_hash')
        self.q = types.ModuleType('frozen_qa_metadata')
        exec(compile(data, str(p), 'exec'), self.q.__dict__)
        self.sequence = 0

    def save(self, name, value):
        with (self.out / name).open('x') as stream:
            json.dump(value, stream, sort_keys=True); stream.write('\n')
            stream.flush(); os.fsync(stream.fileno())

    def command(self, argv, name=None):
        env = dict(os.environ); env.pop('LD_LIBRARY_PATH', None); env.pop('LD_PRELOAD', None)
        self.sequence += 1
        name = name or ('command-%02d.json' % self.sequence)
        stem = name.removesuffix('.json')
        stdout_path, stderr_path = self.out / (stem + '.stdout'), self.out / (stem + '.stderr')
        process = None
        with stdout_path.open('xb') as stdout, stderr_path.open('xb') as stderr:
            self.save(stem + '-unknown.json', dict(argv=argv, outcome='unknown_until_terminal'))
            try:
                process = subprocess.Popen(argv, stdout=stdout, stderr=stderr, env=env)
                code = process.wait()  # No timeout, context-manager kill, signal or replay.
            except BaseException as error:
                self.save(stem + '-unknown-exit.json', dict(known=False,
                    dispatcher_pid=None if process is None else process.pid,
                    error=type(error).__name__, retry_allowed=False))
                raise
            stdout.flush(); stderr.flush()
            os.fsync(stdout.fileno()); os.fsync(stderr.fileno())
        result = dict(argv=argv, exit_code=code,
                      stdout=stdout_path.read_bytes().decode('utf-8', 'strict'),
                      stderr=stderr_path.read_bytes().decode('utf-8', 'strict'))
        self.save(name, result)
        return result

    def text(self, argv):
        r = self.command(argv)
        need(r['exit_code'] == 0 and not r['stderr'], 'metadata_command_failed')
        need(len(r['stdout'].encode()) <= 1024 * 1024, 'metadata_too_large')
        need(not re.search(r'DUMP TIMEOUT|Permission Denial|SecurityException|Error:', r['stdout']), 'metadata_diagnostic')
        return r['stdout']

    def identity(self):
        need(os.geteuid() == 0, 'root_required')
        need(self.text(['/system/bin/getprop', 'ro.product.device']).strip() == 'amethyst', 'wrong_device')
        need(Path('/proc/sys/kernel/random/boot_id').read_text().strip() == BOOT, 'boot_changed')

    def payload(self):
        d = self.q.digest_file(APK, uid=0, maximum=APK_BYTES)
        need(d['sha256'] == APK_SHA and d['bytes'] == APK_BYTES, 'apk_payload_changed')

    def installed(self, expected_sha, expected_bytes):
        if (expected_sha, expected_bytes) == (OLD_APK_SHA, OLD_APK_BYTES):
            runner = OLD_RUNNER
        elif (expected_sha, expected_bytes) == (APK_SHA, APK_BYTES):
            runner = NEW_RUNNER
        else:
            raise Hold('unknown_installed_identity_phase')
        uid = self.q.package_uid(self.text(['/system/bin/cmd', 'package', 'list', 'packages',
                                           '-U', '--user', '0', PACKAGE]), PACKAGE)
        need(uid == TEST_UID, 'existing_test_uid_changed')
        paths = self.text(['/system/bin/pm', 'path', '--user', '0', PACKAGE]).splitlines()
        need(len(paths) == 1 and paths[0].startswith('package:/data/app/') and paths[0].endswith('/base.apk'), 'apk_path_unknown')
        apk = self.q.digest_file(paths[0][8:])
        need(apk['sha256'] == expected_sha and apk['bytes'] == expected_bytes, 'installed_apk_changed')
        expected = 'instrumentation:' + PACKAGE + '/' + runner + ' (target=' + PACKAGE + ')'
        need(self.text(['/system/bin/pm', 'list', 'instrumentation', PACKAGE]).splitlines() == [expected], 'self_runner_changed')
        return dict(package=PACKAGE, uid=uid, apk_sha256=apk['sha256'], apk_bytes=apk['bytes'], runner=runner)

    def snapshot(self):
        value = self.q.snapshot(QA_SHA)
        need(value['qa']['uid'] == 10716 and value['boot_id'] == BOOT, 'qa_identity_changed')
        return value

    def compare(self, before, after):
        return self.q.compare(before, after, QA_SHA)

def main():
    p = argparse.ArgumentParser()
    p.add_argument('operation', choices=('check', 'replace'))
    p.add_argument('--attempt', required=True)
    args = p.parse_args()
    try:
        validate_bindings()
        need(re.fullmatch('cm-nativeui-outline-' + args.operation + r'-[A-Za-z0-9_-]+', args.attempt), 'new_named_attempt_required')
    except Hold as error:
        print(json.dumps(dict(status='held', reason=str(error), install_attempted=False, retry_allowed=False)))
        return 2
    rt = Runtime(args.attempt)
    result = run(rt, args.operation == 'replace')
    rt.save('result.json', result); print(json.dumps(result), flush=True)
    return 0 if result['status'] in ('preserving_replacement_preflight_verified', 'same_key_replacement_verified') else 1

if __name__ == '__main__':
    raise SystemExit(main())
