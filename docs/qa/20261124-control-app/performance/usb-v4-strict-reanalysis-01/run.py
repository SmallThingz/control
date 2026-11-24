from pathlib import Path
import datetime
import hashlib
import json
import os
import sys

E = Path(__file__).resolve().parent
A = E.parent
D = A / 'export-inspection-01/control-perf-export-ztlabr98'
OLD = A / 'export-inspection-01/strict-attempt.json'
REV = '19c9ca43449233bd70f0f43b301c5589364ca438'
sys.dont_write_bytecode = True
sys.path.insert(0, str(E))


def now():
    return datetime.datetime.now(datetime.timezone.utc).isoformat()


def rec(path):
    path = Path(path)
    a = path.stat()
    with path.open('rb') as f:
        digest = hashlib.file_digest(f, 'sha256').hexdigest()
    b = path.stat()
    assert (a.st_ino, a.st_size, a.st_mtime_ns) == (b.st_ino, b.st_size, b.st_mtime_ns)
    return dict(path=str(path), bytes=a.st_size, sha256=digest, stable_during_hash=True)


def save(name, value):
    p = E / name
    with p.open('x') as f:
        json.dump(value, f, indent=2, sort_keys=True, allow_nan=False)
        f.write('\n')
        f.flush()
        os.fsync(f.fileno())
    p.chmod(0o400)


manifest = json.loads((E / 'code-manifest.json').read_text())
assert manifest['source_commit'] == REV
for name, expected in manifest['files'].items():
    actual = rec(E / name)
    assert all(actual[k] == expected[k] for k in ('sha256', 'bytes'))
assert rec(OLD)['sha256'] == '53eef60794ec0b9b017d1f3e74310857f8e08e50bc2c78e3651ec4b6319f9b74'
assert rec(A / 'instrument.stdout')['sha256'] == '814280c82b54a79aebfced6c6e907913ac82d9e01ef0c97c6e05dd6a0ff9a503'
assert rec(D / 'retrieval.json')['sha256'] == '2d56dc8eca04e0d5b117a75f43b53f813188497d3561fa06306aeeb4686506c6'
inputs = [OLD, A / 'instrument.stdout', D / 'retrieval.json',
          A / 'export-inspection-01/diagnostic-report.json']
inputs += [D / n for n in ('records.jsonl', 'summary.json', 'workload.json', 'home.png', 'settings.png')]
inputs += [E / n for n in manifest['files']] + [E / 'code-manifest.json', E / 'run.py']
before = [rec(p) for p in inputs]
attempt = dict(id='active-diagnostic-01', mode='perf-active',
    transcript=dict(path='instrument.stdout', sha256=rec(A / 'instrument.stdout')['sha256']),
    retrieval=dict(path=str((D / 'retrieval.json').relative_to(A)), sha256=rec(D / 'retrieval.json')['sha256']),
    failures=[])
build = dict(controlqa_app_sha256='f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e',
    controlqa_test_sha256='a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6',
    controlqa_source_revision='e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9',
    controlqa_library_revision='e17bec64e38a2d4f1758f993dc1199a57b321a1a')
profile = dict(path=str((E / 'usb-v4-observer-profile.json').relative_to(A)),
               sha256='20da871436c9941e5e9d7678c68aa65d065b48481b13908dd6f1e729d9f32f61')
invocation = dict(source_commit=REV, argv=sys.argv, executable=sys.executable, cwd=str(Path.cwd()),
    function='analyze_recordings.inspect_attempt', attempt=attempt, expected_target_build=build,
    evidence_root=str(A), data_kind='android_capture', intended_geometry='1000x1600@0',
    observer_profile=profile, started=now(), code_manifest=rec(E / 'code-manifest.json'),
    runner=rec(E / 'run.py'), no_new_campaign_fields=True, expected_invocation_count=1)
save('inputs-before.json', before)
save('invocation.json', invocation)
import analyze_recordings as ar

# The single authorized strict call, against existing original files in place.
strict, blocks = ar.inspect_attempt(attempt, build, A, 'android_capture', '1000x1600@0',
                                    observer_profile=profile)
save('strict-attempt.json', strict)
after = [rec(p) for p in inputs]
save('inputs-after.json', after)
assert before == after
summary = dict(schema='control-usb-strict-profile-reanalysis-v1', source_commit=REV,
    invocation=rec(E / 'invocation.json'), strict_report=rec(E / 'strict-attempt.json'),
    original_strict_report=rec(OLD), original_strict_issues=json.loads(OLD.read_text())['issues'],
    profile_binding=profile, issues=strict['issues'], failures=strict['failures'],
    strict_structural_clean=not strict['issues'] and not strict['failures'],
    qualification=strict['qualification'], junit_and_final_cleanup=strict.get('junit_and_final_cleanup'),
    retrieval_complete=strict.get('retrieval_complete'), recorder_counts=strict.get('recorder_counts'),
    workload_counts=strict.get('workload_counts'), floating_window_contract=strict.get('floating_window_contract'),
    blocks=strict['blocks'], normalized_block_names=list(blocks),
    inputs_before=rec(E / 'inputs-before.json'), inputs_after=rec(E / 'inputs-after.json'),
    all_inputs_unchanged=True, inspect_attempt_calls=1, retrieval_or_decode_calls=0,
    device_actions=False, campaign_or_baseline_run=False, paired_performance_acceptance=False,
    absolute_performance_acceptance=False, production_acceptance=False, finished=now())
save('result.json', summary)
print(json.dumps(dict(result=rec(E / 'result.json'), strict_report=summary['strict_report'],
    issues=summary['issues'], failures=summary['failures'], strict_structural_clean=summary['strict_structural_clean'],
    qualification=summary['qualification'], all_inputs_unchanged=True), sort_keys=True), flush=True)
