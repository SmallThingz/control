"""Fresh-only isolated native test APK installation; no replacement or test dispatch."""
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
APK = BASE / 'nativeui-tests-95724a2d.apk'
APK_SHA = '95724a2dab228af444f08f47d24592dd14f8b4a8eab25a212abe5ca09c38409a'
APK_BYTES = 16076509
QA_SHA = 'b13e227f40b9fca124e17b5cf75cc3f5b07f3b436c86fde669db2827186401f4'
BOOT = '38dbc44a-275f-4a97-8b1f-1a597938efaa'
RUNNER = 'androidx.test.runner.AndroidJUnitRunner'
HELPER_SHA = '8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2'
ARGV = ['/system/bin/pm', 'install', '-R', '--user', '0', str(APK)]

class Hold(Exception):
    pass

def need(ok, reason):
    if not ok:
        raise Hold(reason)

def run(rt, install):
    result = {'status': 'held', 'install_attempted': False, 'retry_allowed': False,
              'test_dispatch_attempted': False, 'expected_apk_sha256': APK_SHA}
    try:
        rt.identity()
        before = rt.snapshot(); rt.save('before.json', before)
        rt.absent()
        if not install:
            result.update(status='fresh_package_absence_and_device_verified')
            return result
        rt.payload()
        rt.identity(); rt.absent(); rt.payload()
        rt.save('install-unknown.json', {'argv': ARGV, 'outcome': 'unknown_until_terminal'})
        result['install_attempted'] = True
        terminal = rt.command(ARGV, 'install-terminal.json')
        need(terminal['exit_code'] == 0 and terminal['stdout'].strip() == 'Success'
             and not terminal['stderr'], 'install_terminal_not_success')
        installed = rt.installed(); rt.save('installed-identity.json', installed)
        after = rt.snapshot(); rt.save('after.json', after)
        need(installed['uid'] not in (after['qa']['uid'], after['production']['uid']), 'uid_not_isolated')
        comparison = rt.compare(before, after); rt.save('comparison.json', comparison)
        result.update(installed=installed, comparison=comparison)
        need(comparison['checks_passed'], 'preservation_checks_failed')
        result['status'] = 'fresh_isolated_test_install_verified'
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

    def absent(self):
        # Global registry avoids a protected-profile enumeration. -R remains authoritative.
        need(self.text(['/system/bin/dumpsys', 'package', PACKAGE]) ==
             'Unable to find package: ' + PACKAGE + '\n', 'global_package_collision_or_unknown')
        need(self.text(['/system/bin/cmd', 'package', 'list', 'packages', '-U', '-u',
                        '--user', '0', PACKAGE]).strip() == '', 'user0_retained_collision_or_unknown')

    def payload(self):
        d = self.q.digest_file(APK, uid=0, maximum=APK_BYTES)
        need(d['sha256'] == APK_SHA and d['bytes'] == APK_BYTES, 'apk_payload_changed')

    def installed(self):
        uid = self.q.package_uid(self.text(['/system/bin/cmd', 'package', 'list', 'packages',
                                           '-U', '--user', '0', PACKAGE]), PACKAGE)
        paths = self.text(['/system/bin/pm', 'path', '--user', '0', PACKAGE]).splitlines()
        need(len(paths) == 1 and paths[0].startswith('package:/data/app/') and paths[0].endswith('/base.apk'), 'apk_path_unknown')
        apk = self.q.digest_file(paths[0][8:])
        need(apk['sha256'] == APK_SHA and apk['bytes'] == APK_BYTES, 'installed_apk_changed')
        expected = 'instrumentation:' + PACKAGE + '/' + RUNNER + ' (target=' + PACKAGE + ')'
        need(self.text(['/system/bin/pm', 'list', 'instrumentation', PACKAGE]).splitlines() == [expected], 'self_runner_changed')
        return dict(package=PACKAGE, uid=uid, apk_sha256=apk['sha256'], apk_bytes=apk['bytes'], runner=RUNNER)

    def snapshot(self):
        value = self.q.snapshot(QA_SHA)
        need(value['qa']['uid'] == 10716 and value['boot_id'] == BOOT, 'qa_identity_changed')
        return value

    def compare(self, before, after):
        return self.q.compare(before, after, QA_SHA)

def main():
    p = argparse.ArgumentParser()
    p.add_argument('operation', choices=('check', 'install'))
    args = p.parse_args()
    rt = Runtime('cm-nativeui-segmented-' + args.operation + '-01')
    result = run(rt, args.operation == 'install')
    rt.save('result.json', result); print(json.dumps(result), flush=True)
    return 0 if result['status'] in ('fresh_package_absence_and_device_verified', 'fresh_isolated_test_install_verified') else 1

if __name__ == '__main__':
    raise SystemExit(main())
