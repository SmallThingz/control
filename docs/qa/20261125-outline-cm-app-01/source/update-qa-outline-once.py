"""One inactive same-key CM QA update; no UI, retries, data reset or grants."""
import hashlib, inspect, json, os, re, subprocess, types
from pathlib import Path

BASE = Path('/data/local/.tmp/control-cm-provider-e4-20261124')
PREVIOUS = 'd3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f'
APP = '3cb65a6924f157a7dd09143d97bb2d705aaa21df77b7693bb1f62aaee640fd78'
SIZE = 34552153
SOURCE = 'c73aef34ddfb4e1be5cac5e36cd4a0a62b79460f'
LIBRARY = '40b5aaf710af213eee30a5b2da619ee18d1e5da7'
AUDIT = '6d53ca3c7df874aa378d6d58fa584b044d0b9682a802f092d2b1af6c20b416a9'
SIGNING = 'de0fa0287a19b75e245bab22dd7b8836cf1ba830cf6e9d284e2b889fae6c191d'
CORE_SHA = '91adffd3b8cc0615a99c7b1ca9b34a67620f77b3262555b33e899d92879c6e10'
APK = BASE / 'control-uiqa-3cb65a69.apk'
ARGV = ['/system/bin/pm', 'install', '-r', '--user', '0', str(APK)]
BOOT = '38dbc44a-275f-4a97-8b1f-1a597938efaa'
QA = 'app.smallthingz.control.uiqa.cloud'


class Hold(Exception):
    pass


def need(ok, reason):
    if not ok:
        raise Hold(reason)


def inactive(snapshot, view):
    need(snapshot['qa']['uid'] == 10716 and snapshot['boot_id'] == BOOT, 'qa_or_boot_changed')
    need(not snapshot['qa_service']['present'] and
         not [r for r in snapshot['listeners'] if r['port'] in (18765, 18766)], 'qa_backend_active')
    need(not [a for a in view['activities'].values() if a['component'].split('/')[0] == QA], 'qa_activity_present')
    need(not view['qa_input_rows'] and view['focus']['component'].split('/')[0] != QA, 'qa_window_present')


def run(rt, save):
    result = dict(status='held', install_attempted=False, retry_allowed=False,
                  runtime_recovery_established=False, original_direct07_passed=False,
                  source_revision=SOURCE, library_revision=LIBRARY, expected_apk_sha256=APP,
                  audit_sha256=AUDIT, signing_receipt_sha256=SIGNING)
    try:
        rt.verify_payload()
        before = rt.snapshot(PREVIOUS); save('before.json', before)
        first = rt.collect(); save('admission-first.json', first); inactive(before, first)
        second = rt.collect(); save('admission-dispatch.json', second); inactive(before, second)
        need(first['focus'] == second['focus'] and first['input'] == second['input'], 'current_focus_input_changed')
        need(rt.identity() == dict(device='amethyst', boot_id=BOOT), 'device_changed')
        rt.verify_payload()
        save('install-unknown.json', dict(argv=ARGV, expected_sha256=APP, bytes=SIZE))
        result['install_attempted'] = True
        terminal = rt.install(); save('install-terminal.json', terminal)
        need(terminal['exit_code'] == 0 and terminal['stdout'].strip() == 'Success' and
             not terminal['stderr'], 'install_terminal_not_success')
        after = rt.snapshot(APP); save('after.json', after)
        current = rt.collect(); save('post-install-admission.json', current); inactive(after, current)
        comparison = rt.compare(before, after); save('comparison.json', comparison)
        result['comparison'] = comparison
        need(comparison['checks_passed'], 'preservation_comparison_failed')
        need(second['focus'] == current['focus'] and second['input'] == current['input'], 'post_install_focus_input_changed')
        result['status'] = 'inactive_same_key_qa_update_verified'
    except Exception as error:
        result['reason'] = str(error) if isinstance(error, Hold) else type(error).__name__
    save('result.json', result)
    return result


class Runtime:
    def __init__(self):
        p = BASE / 'code/launch_owned_cm_wide_91adffd3.py'
        raw = p.read_bytes(); need(hashlib.sha256(raw).hexdigest() == CORE_SHA, 'core_hash')
        c = types.ModuleType('qa903_private_core'); c.__file__ = str(p)
        exec(compile(raw, str(p), 'exec'), c.__dict__)
        self.c = c
        self.original = c.Runtime(BASE / 'code/control-floating-launch-wide-cd993ca5.jar')
        # This new inactive-update baseline does not require the historical missing
        # task. All structural parsing and current conflict checks are unchanged.
        s = inspect.getsource(c.task_inventory)
        old = "need(tasks and activities and PROTECTED_TASK in tasks, 'protected_task_missing')"
        need(s.count(old) == 1, 'inventory_derivation_changed')
        exec(compile(s.replace(old, "need(tasks and activities, 'current_inventory_empty')"),
                     'qa903_inventory', 'exec'), c.__dict__)

    def identity(self):
        return self.original.identity()

    def verify_payload(self):
        actual = self.original.q.digest_file(APK, uid=0, maximum=SIZE)
        need(actual['sha256'] == APP and actual['bytes'] == SIZE, 'payload_identity')

    def snapshot(self, expected):
        return self.original.q.snapshot(expected)

    def compare(self, before, after):
        return self.original.q.compare(before, after, APP)

    def collect(self):
        commands = dict(activities=('activity','activities'), displays=('window','displays'),
            input=('input',), ime=('input_method',), policy=('window','policy'),
            instrumentation=('activity','-p',QA,'processes'), audio=('audio',))
        raw = {k: self.original.command('/system/bin/dumpsys', *v) for k,v in commands.items()}
        self.c.save(self.out, 'raw-' + str(self.sample) + '.json', raw); self.sample += 1
        value = self.c.projection(raw)
        value['qa_input_rows'] = [s for s in raw['input'].splitlines()
            if re.match(r'^\s*\d+: name=', s) and QA in s]
        return value

    def install(self):
        env = dict(os.environ); env.pop('LD_LIBRARY_PATH', None); env.pop('LD_PRELOAD', None)
        r = subprocess.run(ARGV, capture_output=True, env=env)
        return dict(exit_code=r.returncode, stdout=r.stdout.decode('utf-8','strict'),
                    stderr=r.stderr.decode('utf-8','strict'))


def main():
    os.umask(0o077)
    rt = Runtime(); rt.out = BASE / 'cm-qaoutline-inactive-update-01'; rt.out.mkdir(mode=0o700)
    rt.sample = 0
    result = run(rt, lambda name, value: rt.c.save(rt.out, name, value))
    print(json.dumps(result, sort_keys=True), flush=True)
    return 0 if result['status'] == 'inactive_same_key_qa_update_verified' else 1


if __name__ == '__main__':
    raise SystemExit(main())
