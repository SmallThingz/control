#!/usr/bin/env python3
"""Launch one new QA floating task from a fresh, explicit physical admission."""
import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time

BASE = Path('/data/local/tmp/control-qa-active-recovery-20261124')
APP = 'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'
HELPER = '3a9b37d638a264ad6885de085af092ab3d44b8a0e8ed72ad1729aa64224a98a7'
RECOVERY = '8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2'

def activity_records(raw, package):
    pattern = (r'ActivityRecord\{([0-9a-f]+) u(\d+) ('+re.escape(package)+
               r'/[A-Za-z0-9_.$]+) t(\d+)(?:[^}]*)\}')
    return sorted(set(re.findall(pattern, raw)))

def main():
    p = argparse.ArgumentParser()
    p.add_argument('--attempt', required=True)
    p.add_argument('--focus-component', required=True)
    p.add_argument('--admitted-until', type=float, required=True)
    p.add_argument('--rotation', type=int, choices=[0, 1, 3], required=True)
    p.add_argument('--rect', type=int, nargs=4, required=True)
    a = p.parse_args()
    assert os.geteuid() == 0 and 0 < a.admitted_until-time.time() <= 120
    assert re.fullmatch(r'final-e4-visible-[a-z0-9-]+', a.attempt)
    assert re.fullmatch(r'[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+', a.focus_component)
    assert hashlib.sha256((BASE/'qa_recovery.py').read_bytes()).hexdigest() == RECOVERY
    import qa_recovery as q
    os.umask(0o077)
    out = BASE/a.attempt
    out.mkdir(mode=0o700)
    jar = BASE/'control-floating-launch-v2.jar'
    assert hashlib.sha256(jar.read_bytes()).hexdigest() == HELPER
    left, top, right, bottom = a.rect
    height = 1952 if a.rotation == 0 else 1830
    assert left >= 0 and top >= 0 and right-left == 1220 and bottom-top == height
    env = dict(os.environ, CLASSPATH=str(jar))
    env.pop('LD_LIBRARY_PATH', None)
    env.pop('LD_PRELOAD', None)

    def save(name, value):
        with (out/name).open('x') as f:
            json.dump(value, f, indent=2)
            f.write('\n')

    def inventory():
        result = {}
        raw = q.command('/system/bin/dumpsys', 'activity', 'activities')
        for b in re.split(r'(?=^\s*\* Task\{)', raw, flags=re.M):
            head = b.splitlines()[0] if b.splitlines() else ''
            if q.QA in head:
                m = re.search(r'#(\d+)', head)
                if m and len(b) > len(result.get(m[1], '')):
                    result[m[1]] = b
        return result, activity_records(raw, q.QA)

    def guard():
        w = q.command('/system/bin/dumpsys', 'window', 'displays')
        focus = [s.strip() for s in w.splitlines() if 'mCurrentFocus=' in s]
        assert len(focus) == 1 and re.fullmatch(
            r'mCurrentFocus=Window\{[0-9a-f]+ u0 '+re.escape(a.focus_component)+r'\}', focus[0]), 'focus_changed'
        rotations = re.findall(r'\bmDisplayRotation=ROTATION_(0|90|180|270)\b', w)
        assert rotations == [str(a.rotation*90)], 'rotation_changed_or_unresolved'
        ime = re.findall(r'(?:^|\s)mInputShown=(true|false)(?=\s|$)',
                         q.command('/system/bin/dumpsys', 'input_method'))
        assert ime == ['false'], 'ime_active_or_unresolved'
        audio = q.command('/system/bin/dumpsys', 'audio')
        current = audio.split('RecordActivityMonitor dump time:', 1)[1].split(
            'Events log: recording activity received', 1)[0]
        assert not any(s.strip() for s in current.splitlines()[1:]), 'recording_active'
        task_map, records = inventory()
        assert not task_map and not records, 'existing_qa_task_or_activity'
        assert time.time() < a.admitted_until, 'admission_expired'
        return dict(utc=datetime.datetime.now(datetime.timezone.utc).isoformat(),
                    focus=focus, rotation=a.rotation, ime_shown=False, recording_active=False)

    before = q.snapshot(APP)
    save('before.json', before)
    assert not before['qa_service']['present'] and not q.port_scope(before, {18765, 18766})
    save('admission.json', guard())
    nonce = os.urandom(16).hex()
    argv = ['/system/bin/app_process', '/system/bin', 'ControlFloatingLaunch',
            'launch', nonce, *map(str, a.rect)]
    save('invocation.json', dict(argv=argv, app_sha256=APP, helper_sha256=HELPER,
         source='e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9',
         library='e17bec64e38a2d4f1758f993dc1199a57b321a1a',
         logical_content_px=[1220, height], requested_rect=a.rect))
    probe_argv = argv.copy()
    probe_argv[3] = 'probe'
    probe = subprocess.run(probe_argv, env=env, text=True, capture_output=True)
    save('probe.json', dict(exit_code=probe.returncode, stdout=probe.stdout, stderr=probe.stderr))
    assert probe.returncode == 0
    value = json.loads(probe.stdout)
    assert value['uid'] == 0 and value['launched'] is False and value['windowing_mode'] == 5 and value['display'] == 0
    save('dispatch-admission.json', guard())
    result = subprocess.run(argv, env=env, text=True, capture_output=True)
    save('launch.json', dict(exit_code=result.returncode, stdout=result.stdout, stderr=result.stderr))
    assert result.returncode == 0 and json.loads(result.stdout)['start_result'] == 0
    deadline = time.monotonic()+5
    samples = []
    while True:
        observed, records = inventory()
        samples.append(dict(monotonic=time.monotonic(), tasks=observed, records=records))
        if observed and any('state=RESUMED' in b and 'mVisibleRequested=true' in b for b in observed.values()):
            break
        if time.monotonic() >= deadline:
            break
        time.sleep(.1)
    save('task-samples.json', samples)
    assert len(observed) == 1, 'new_task_unresolved'
    task_id, block = next(iter(observed.items()))
    save('new-task.json', dict(id=int(task_id), block=block))
    assert 'mode=freeform' in block.splitlines()[0] and 'flg=0x18000000' in block
    assert len(records) == 1, 'qa_activity_identity_not_unique'
    record_id, user, component, record_task = records[0]
    assert user == '0' and component == q.QA+'/dev.aicore.app.phone.PhoneActivity' and record_task == task_id
    assert re.search(r'\* Hist\s+#0: ActivityRecord\{'+re.escape(record_id)+r'\b', block)
    assert len(re.findall(r'\* Hist\s+#\d+: ActivityRecord\{', block)) == 1
    assert 'launchedFromUid=0 launchedFromPackage=com.android.shell launchedFromFeature=null userId=0' in block
    assert 'rootOfTask=true' in block and 'state=RESUMED' in block and 'mVisibleRequested=true' in block
    save('owned-activity.json', dict(record_id=record_id, user=int(user), component=component,
         task_id=int(task_id), root_of_task=True, launcher_uid=0, launcher_package='com.android.shell'))
    for service, args, name in [('window', ['windows'], 'windows.txt'),
                                ('window', ['displays'], 'displays.txt'), ('input', [], 'input.txt')]:
        with (out/name).open('x') as f:
            f.write(q.command('/system/bin/dumpsys', service, *args))
    subprocess.run(['/system/bin/screencap', '-p', str(out/'first-window.png')], env=env, check=True)
    after = q.snapshot(APP)
    save('after.json', after)
    preservation = q.compare(before, after, APP)
    save('preservation.json', preservation)
    assert preservation['checks_passed'], 'preservation_check_failed'
    print(json.dumps(dict(attempt=a.attempt, task_id=int(task_id), image=str(out/'first-window.png'),
          observations=[s.strip() for s in block.splitlines() if any(k in s for k in
           ['Task{', 'mOverrideConfig=', 'mLastReportedActivityWindowInfo=', 'state=', 'Intent {', 'launchedFrom'])][:16],
          no_input_or_geometry_correction=True)), flush=True)

if __name__ == '__main__':
    main()
