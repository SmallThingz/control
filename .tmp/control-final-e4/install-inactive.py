#!/usr/bin/env python3
"""One normal QA replacement; no task removal, data reset, retry or timeout."""
import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import time

BASE = Path('/data/local/tmp/control-qa-active-recovery-20261124')
SOURCE = 'e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
LIBRARY = 'e17bec64e38a2d4f1758f993dc1199a57b321a1a'
PREVIOUS = '090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a'
HELPER = '8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2'

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--sha256', required=True)
    parser.add_argument('--bytes', type=int, required=True)
    parser.add_argument('--admitted-until', type=float, required=True)
    args = parser.parse_args()
    assert re.fullmatch('[0-9a-f]{64}', args.sha256)
    assert 0 < args.admitted_until - time.time() <= 120
    assert os.geteuid() == 0 and not BASE.is_symlink()
    info = BASE.stat()
    assert info.st_uid == 0 and stat.S_IMODE(info.st_mode) == 0o700
    os.umask(0o077)
    assert hashlib.sha256((BASE / 'qa_recovery.py').read_bytes()).hexdigest() == HELPER
    import qa_recovery as q
    apk = BASE / 'control-final-e4-uiqa.apk'
    actual = q.digest_file(apk)
    assert actual['sha256'] == args.sha256 and actual['bytes'] == args.bytes
    out = BASE / 'final-e4-inactive-update-v1'
    out.mkdir(mode=0o700)

    def save(name, value):
        with (out / name).open('x') as stream:
            json.dump(value, stream, indent=2)
            stream.write('\n')

    def activity():
        windows = q.command('/system/bin/dumpsys', 'window', 'displays')
        focus = [line.strip() for line in windows.splitlines() if 'mCurrentFocus=' in line]
        assert len(focus) == 1 and re.fullmatch(
            r'mCurrentFocus=Window\{[0-9a-f]+ u\d+ [A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+\}',
            focus[0]), 'unresolved_focus'
        ime_states = re.findall(r'(?:^|\s)mInputShown=(true|false)(?=\s|$)',
                               q.command('/system/bin/dumpsys', 'input_method'))
        assert len(ime_states) == 1, 'unresolved_ime_state'
        ime = ime_states[0] == 'true'
        audio = q.command('/system/bin/dumpsys', 'audio')
        current = audio.split('RecordActivityMonitor dump time:', 1)[1].split(
            'Events log: recording activity received', 1)[0]
        recording = any(line.strip() for line in current.splitlines()[1:])
        tasks = [line.strip() for line in q.command('/system/bin/dumpsys', 'activity',
                 'activities').splitlines() if '* Task{' in line and q.QA in line]
        return dict(utc=datetime.datetime.now(datetime.timezone.utc).isoformat(),
                    focus=focus, ime_shown=ime, recording_active=recording,
                    qa_tasks=tasks)

    before = q.snapshot(PREVIOUS)
    save('before.json', before)
    state = activity()
    save('activity-before.json', state)
    assert not before['qa_service']['present'] and not q.port_scope(before, {18765, 18766})
    assert not state['ime_shown'] and not state['recording_active'], 'actual_input_conflict'
    assert q.QA not in state['focus'][0], 'qa_currently_focused'
    assert time.time() < args.admitted_until, 'admission_expired_before_install'
    command = ['/system/bin/pm', 'install', '-r', '--user', '0', str(apk)]
    save('dispatch.json', dict(argv=command, source_revision=SOURCE, library_revision=LIBRARY,
                              expected_sha256=args.sha256, started_wall=time.time()))
    env = dict(os.environ)
    env.pop('LD_LIBRARY_PATH', None)
    env.pop('LD_PRELOAD', None)
    result = subprocess.run(command, env=env, text=True, capture_output=True)
    save('install.json', dict(exit_code=result.returncode, stdout=result.stdout, stderr=result.stderr))
    assert result.returncode == 0 and result.stdout.strip() == 'Success'
    after = q.snapshot(args.sha256)
    save('after.json', after)
    save('activity-after.json', activity())
    comparison = q.compare(before, after, args.sha256)
    save('comparison.json', comparison)
    print(json.dumps(comparison), flush=True)
    assert comparison['checks_passed']

if __name__ == '__main__':
    main()
