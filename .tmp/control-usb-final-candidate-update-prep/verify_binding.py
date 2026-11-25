"""Host-only exact binding check; never runs the phase engine or accesses a device."""
import argparse
import contextlib
import hashlib
import importlib.util
import json
from pathlib import Path
import socket
from unittest.mock import patch

ROOT = Path('/workspace/control')
MODULES = dict(engine=ROOT/'.tmp/control-usb-e4/usb_stage_install.py',
    updater=ROOT/'.tmp/control-usb-physical/observer-update.py',
    lifecycle=ROOT/'.tmp/control-usb-physical/run_ime.py',
    reader=ROOT/'.tmp/control-usb-e4/launch-floating-usb-v1.py')
PROOFS = ROOT/'.worktree/physical-ime-attempt2-evidence/.tmp/bd555487-two-app-proof'


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('role', choices=('app', 'observer'))
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    folder = ROOT/('.tmp/control-usb-final-' + args.role + '-update')
    source = folder/(args.role + '_update.py')
    profile = folder/'profile.actual.json'
    binding = json.loads(profile.read_bytes())
    proof_dir = PROOFS/('canonical-9b' if args.role == 'app' else 'canonical-06')
    signing = ROOT/('.tmp/control-final-lifecycle-signing-20261125' if args.role == 'app'
                    else '.tmp/control-usb-composite-observer-20261124')
    paths = {v['path']: MODULES[k] for k, v in binding['modules'].items()}
    for key, value in binding['receipts'].items():
        base = proof_dir if key in ('original_symbols', 'binder', 'proof_result') else signing
        paths[value['path']] = base/Path(value['path']).name
    paths = {bound: local.resolve(strict=True) for bound, local in paths.items()}
    verified_inputs = []
    with contextlib.ExitStack() as stack:
        for name in ('socket', 'create_connection'):
            stack.enter_context(patch.object(socket, name, side_effect=AssertionError('device/network forbidden')))
        spec = importlib.util.spec_from_file_location('final_binding_' + args.role, source)
        wrapper = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(wrapper)
        original_verified, original_module = wrapper.verified, wrapper.module

        def verified(path, expected):
            local = paths.get(str(path), path)
            raw = original_verified(local, expected)
            verified_inputs.append(dict(bound_path=str(path), read_path=str(local),
                                        sha256=expected, bytes=len(raw)))
            return raw

        def module(path, expected):
            value = original_module(path, expected)
            if expected == wrapper.MODULES['updater']:
                original = value.verified_bytes
                value.verified_bytes = lambda path, pin: original(paths.get(str(path), path), pin)
            return value

        stack.enter_context(patch.object(wrapper, 'verified', side_effect=verified))
        stack.enter_context(patch.object(wrapper, 'module', side_effect=module))
        result = wrapper.prepare(profile)
        assert result == binding
    apk = (signing/('control-uiqa.apk' if args.role == 'app' else 'control-usb-observer.apk')).resolve(strict=True)
    candidate = binding['candidate']
    assert digest(apk) == candidate['apk_sha256'] and apk.stat().st_size == candidate['apk_bytes']
    record = dict(schema='control-final-updater-bound-prepare-v1', status='BOUND_PREPARE_PASS_NO_DEVICE',
        role=args.role, source_sha256=digest(source), profile_sha256=digest(profile),
        actual_apk=dict(path=str(apk), sha256=digest(apk), bytes=apk.stat().st_size),
        verified_inputs=verified_inputs, network_forbidden=True, phase_engine_executed=False,
        admission_created=False, independent_rd_read=False,
        limits='Only hash-identical cloud/RAM inputs mapped from declared RD paths; no phase, staging, install, runtime or performance claim.')
    with args.output.open('x') as stream:
        json.dump(record, stream, indent=2)
        stream.write('\n')
    print(json.dumps(dict(path=str(args.output), sha256=digest(args.output), bytes=args.output.stat().st_size)))


if __name__ == '__main__':
    main()
