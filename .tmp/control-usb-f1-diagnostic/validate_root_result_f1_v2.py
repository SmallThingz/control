"""Read retained F1/9b files after root confirms terminal and EOF; never use ADB.

New source maps the retained f27 result's fourteen checks. The original executed
root-validator command was not retained, so this is not claimed as its exact diff.
"""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re

APP = 'e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53'
OBSERVER = '9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f'
DRIVER = '7db40f891b190b20e2fd9b0522227c2b233aa6493cf4b5542a686b4d21be1797'
PROFILE = 'f749bb42c7fe55100d10d72194812612d327d0f52a7f0b05f2dc033c40001105'
SOURCE = 'fa370c215c4c441ea05ada59a601b2ed08c8e484'
LIBRARY = 'a0e6cc74e6a5b16e4a4717e614d08aadab02ba88'
PURPOSE = 'candidate-usb-f1-perf-active-diagnostic'
QA = 'app.smallthingz.control.uiqa.cloud'


def need(value, reason):
    if not value:
        raise ValueError(reason)


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def pairs(items):
    result = {}
    for key, value in items:
        need(key not in result, 'duplicate_json_key')
        result[key] = value
    return result


def read(path):
    need(path.is_absolute() and '..' not in path.parts and not any(p.is_symlink() for p in (path, *path.parents)), 'noncanonical_path')
    return path.read_bytes()


def finite_float(value):
    parsed = float(value)
    need(math.isfinite(parsed), 'nonfinite_json')
    return parsed


def load(path):
    value = json.loads(read(path), object_pairs_hook=pairs, parse_float=finite_float,
                       parse_constant=lambda value: (_ for _ in ()).throw(ValueError('nonfinite_json')))
    need(isinstance(value, dict), 'json_object_required')
    return value


def validate(attempt, driver, profile_path, closed_stdout_sha256):
    need(re.fullmatch('[0-9a-f]{64}', closed_stdout_sha256), 'closed_stdout_hash_required')
    need(sha(read(driver)) == DRIVER and sha(read(profile_path)) == PROFILE, 'source_profile_pin')
    t, b = load(attempt / 'terminal.json'), load(attempt / 'before.json')
    ad, invocation = load(attempt / 'admission.json'), load(attempt / 'invocation.json')
    unknown = load(attempt / 'instrument.unknown.json')
    need(ad['driver_sha256'] == DRIVER and ad['profile_sha256'] == PROFILE
         and ad['attempt_id'] == attempt.name and ad['allowed'] is True, 'admission_binding')
    need(ad['schema'] == 'control-usb-physical-active-f1-diagnostic-admission-v1'
         and ad['purpose'] == PURPOSE and ad['mode'] == 'perf-active', 'admission_identity')
    need(load(attempt / 'profile.json') == load(profile_path), 'saved_profile_changed')
    need(invocation['purpose'] == unknown['purpose'] == t['purpose'] == PURPOSE
         and invocation['instrumentation_argv'] == unknown['argv'], 'invocation_binding')
    params = invocation['parameters']
    for key, expected in dict(controlqa_app_sha256=APP, controlqa_test_sha256=OBSERVER,
                              controlqa_source_revision=SOURCE, controlqa_library_revision=LIBRARY,
                              controlqa_mode='perf-active', controlqa_contract='control-physical-perf-v2',
                              controlqa_geometry='1000x1600@0').items():
        need(params[key] == expected, 'invocation_identity:' + key)
    need(params['class'] == 'dev.aicore.app.phone.qa.ControlPhysicalPerfTest', 'whole_class_required')
    need(b['target']['package'] == QA and b['target']['uid'] == 11519
         and b['target']['apk']['sha256'] == APP and b['observer']['apk']['sha256'] == OBSERVER, 'observed_identity')
    raw, err = read(attempt / 'instrument.stdout'), read(attempt / 'instrument.stderr')
    need(sha(raw) == closed_stdout_sha256, 'root_closed_stream_changed')
    lines = raw.decode('utf-8', errors='strict').splitlines()
    after_ok = (attempt / 'after.json').is_file() and not (attempt / 'after-held.json').exists()
    a = load(attempt / 'after.json') if after_ok else None
    # The two public comparisons are exactly f6 unchanged()'s expressions.
    checks = dict(after_observation_passed=after_ok,
        device_identity_equal=bool(a is not None and b['public']['device'] == a['public']['device']),
        driver_errors_empty=t['errors'] == [],
        external_activity_sha256_equal=bool(a is not None and b['external_activity_sha256'] == a['external_activity_sha256']),
        focus_equal=bool(a is not None and b['focus'] == a['focus']),
        ime_equal=bool(a is not None and b['ime'] == a['ime']),
        launch_consumed=t['launch_consumed'] is True,
        observer_equal=bool(a is not None and b['observer'] == a['observer']),
        production_public_samples_equal=bool(a is not None and b['public']['production'] == a['public']['production']),
        raw_stderr_empty=err == b'' and t['stderr_sha256'] == sha(err),
        raw_stdout_hash_matches=t['stdout_sha256'] == sha(raw),
        shell_exit_zero=t['outcome'] == 'known_shell_exit' and type(t['exit_code']) is int and t['exit_code'] == 0,
        target_equal=bool(a is not None and b['target'] == a['target']),
        two_junit_tests_passed=lines.count('OK (2 tests)') == 1 and lines.count('INSTRUMENTATION_CODE: -1') == 1
            and not any(line.startswith(('FAILURES!!!', 'INSTRUMENTATION_FAILED:', 'INSTRUMENTATION_ABORTED:')) for line in lines))
    return dict(schema='control-usb-active-f1-root-reconciliation-v1', checks=checks,
        all_checks_passed=all(checks.values()), qualified_app_sha256=APP, observer_sha256=OBSERVER,
        driver_sha256=DRIVER, source_provenance='new reader mapped to retained f27 fourteen-check receipt; original validator source unavailable',
        stdout_sha256=sha(raw), stdout_bytes=len(raw),
        junit=[line for line in lines if line.startswith(('Time: ', 'OK (', 'INSTRUMENTATION_CODE:'))],
        performance_accepted=False, paired_campaign_slot=False)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for name in ('attempt-dir', 'driver', 'profile', 'output'):
        p.add_argument('--' + name, type=Path, required=True)
    p.add_argument('--closed-stdout-sha256', required=True)
    args = p.parse_args()
    result = validate(args.attempt_dir, args.driver, args.profile, args.closed_stdout_sha256)
    need(args.output.parent == args.attempt_dir and not args.output.exists(), 'new_attempt_local_output_required')
    with open(args.output, 'x', encoding='utf-8', opener=lambda path, flags: os.open(path, flags | os.O_NOFOLLOW, 0o600)) as stream:
        json.dump(result, stream, indent=2, sort_keys=True)
        stream.write('\n'); stream.flush(); os.fsync(stream.fileno())
    print(json.dumps(result))
    return 0 if result['all_checks_passed'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
