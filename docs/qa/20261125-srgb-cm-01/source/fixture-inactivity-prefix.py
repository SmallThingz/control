"""Operator read-only admission before one separately pinned fixture phase.

The caller supplies ADMISSION_NAME. No fixture command is dispatched here.
"""
import hashlib, json, os, re, subprocess, types
from pathlib import Path

B = Path('/data/local/.tmp/control-cm-provider-e4-20261124')
PKG = 'app.smallthingz.control.nativeui.tests'
os.umask(0o077)
assert os.geteuid() == 0
assert re.fullmatch(r'cm-nativeui-srgb-admission-[a-z]+-01', ADMISSION_NAME)
out = B / ADMISSION_NAME
out.mkdir(mode=0o700)

def save(name, value):
    with (out / name).open('x') as f:
        json.dump(value, f, sort_keys=True); f.write('\n')
        f.flush(); os.fsync(f.fileno())

argv = ['/system/bin/dumpsys', 'activity', '-p', PKG, 'processes']
save('request.json', {'argv': argv, 'operation': 'read_only', 'prior_owned_fixture_jobs_terminal': True})
r = subprocess.run(argv, capture_output=True)
(out / 'stdout.txt').write_bytes(r.stdout)
(out / 'stderr.txt').write_bytes(r.stderr)
save('terminal.json', {'exit_code': r.returncode, 'stdout_sha256': hashlib.sha256(r.stdout).hexdigest(),
                      'stdout_bytes': len(r.stdout), 'stderr_bytes': len(r.stderr)})
assert r.returncode == 0 and not r.stderr, 'fixture_process_metadata_command_failed'
assert len(r.stdout) <= 1024 * 1024, 'fixture_metadata_too_large'
s = r.stdout.decode('utf-8', 'strict')
assert not re.search(r'DUMP TIMEOUT|Permission Denial|SecurityException|Error:|Exception', s), 'fixture_metadata_diagnostic'
lines = s.rstrip().splitlines()
prefix = '[dump_debug] dumpAppId:10743, dumpPackage:' + PKG
if lines and lines[0] == prefix:
    lines = lines[1:]
assert lines and lines[0] == 'ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)', 'fixture_metadata_header_unknown'
markers = re.findall(r'^  mForceBackgroundCheck=(?:true|false)$', s, re.M)
assert len(markers) == 1, 'fixture_metadata_completion_unknown'
assert re.fullmatch(r'  mForceBackgroundCheck=(?:true|false)|  mCastPid = -?\d+', lines[-1]), 'fixture_metadata_tail_unknown'
assert not re.search(r'^\s*Active instrumentation:', s, re.M), 'fixture_instrumentation_active'
save('result.json', {'status': 'scoped_fixture_instrumentation_absent', 'fixture_uid': 10743,
                    'prior_owned_fixture_jobs_known_terminal': True,
                    'limits': 'Fresh scoped point sample; no whole-phone idle or continuous-isolation claim.'})
