"""Run only the declared binding/role controls; retain every attempt in owned RAM."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import time

ROOT = Path('/workspace/control')
RAM = Path('/dev/shm/control-final-update-controls-20261125/.tmp')


def pin(path):
    raw = path.read_bytes()
    return dict(path=str(path), bytes=len(raw), sha256=hashlib.sha256(raw).hexdigest())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('role', choices=('app', 'observer'))
    parser.add_argument('--attempt', required=True)
    args = parser.parse_args()
    assert args.attempt.isalnum(), 'simple unique attempt identifier required'
    folder = ROOT/('.tmp/control-usb-final-' + args.role + '-update')
    spec_path = folder/'host-controls-spec.json'
    spec = json.loads(spec_path.read_bytes())
    test = folder/('test_' + args.role + '_update.py')
    assert pin(test)['sha256'] == spec['test_sha256']
    profile = folder/'profile.actual.json'
    actual_profile_used = profile.exists()
    if not actual_profile_used:
        assert args.role == 'app', 'observer controls require actual sealed proof inputs'
        profile = folder/'profile.pending.json'  # App-phase fixtures bind their explicit synthetic receipts.
    paths = [folder/(args.role + '_update.py'), profile, test, spec_path,
        ROOT/'.tmp/control-usb-e4/usb_stage_install.py', ROOT/'.tmp/control-usb-physical/observer-update.py',
        ROOT/'.tmp/control-usb-physical/run_ime.py', ROOT/'.tmp/control-usb-e4/launch-floating-usb-v1.py']
    before = [pin(path) for path in paths]
    RAM.mkdir(mode=0o700, parents=True, exist_ok=True)
    attempt = RAM/(args.role + '-' + args.attempt)
    attempt.mkdir(mode=0o700, exist_ok=False)
    for path in paths[:4]:
        (attempt/path.name).write_bytes(path.read_bytes())
    command = [sys.executable, '-B', str(test), *spec['selected_tests']]
    env = dict(os.environ, CONTROL_FINAL_TEST_OUTPUT=str(attempt/'cases'), PYTHONDONTWRITEBYTECODE='1',
               TMPDIR=str(RAM))
    started = time.time_ns()
    with (attempt/'stdout').open('xb') as out, (attempt/'stderr').open('xb') as err:
        completed = subprocess.run(command, cwd=ROOT, env=env, stdout=out, stderr=err)
    after = [pin(path) for path in paths]
    result = dict(schema='control-final-updater-host-control-result-v1', role=args.role,
        command=command, exit_code=completed.returncode, selected_tests=spec['selected_tests'],
        elapsed_seconds=(time.time_ns()-started)/1e9, source_before=before, source_after=after,
        sources_unchanged=before == after, actual_profile_used=actual_profile_used,
        stdout=pin(attempt/'stdout'), stderr=pin(attempt/'stderr'),
        fixture_output=str(attempt/'cases'), sockets_forbidden_in_each_test=True,
        limits='Only selected host binding and mock-device phase controls; no device/build/proof/runtime acceptance.')
    with (attempt/'result.json').open('x') as stream:
        json.dump(result, stream, indent=2)
        stream.write('\n')
    print(json.dumps(pin(attempt/'result.json')))
    return completed.returncode or (0 if before == after else 1)


if __name__ == '__main__':
    raise SystemExit(main())
