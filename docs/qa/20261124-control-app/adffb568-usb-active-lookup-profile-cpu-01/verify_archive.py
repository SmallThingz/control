"""Verify stored public archival evidence only; no device or performance analysis."""
import ast
import hashlib
import json
import re
from pathlib import Path

D = Path(__file__).resolve().parent
W = D / 'receipts/active-lookup-profile-cpu-01'
C = D / 'receipts/lookup-cpu-profile-capture-02'
checks = []


def read(p):
    return json.loads(p.read_text())


def sha(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()


def check(name, condition):
    if not condition:
        raise AssertionError(name)
    checks.append(name)


def bound(p, item):
    return p.stat().st_size == item['bytes'] and sha(p) == item['sha256']


m = read(D / 'manifest.json')
files = {str(p.relative_to(D)): p for p in D.rglob('*') if p.is_file()}
check('manifest_members', {x['path'] for x in m['files']} == set(files) - {'manifest.json', 'validation.json'})
for item in m['files']:
    p = D / item['path']
    check('stored_hash:' + item['path'], bound(p, item))
    if p.suffix == '.json':
        read(p)
    if p.suffix == '.py':
        ast.parse(p.read_text())
check('no_large_payload_copied', all(p.name not in ('instrument.stdout', 'perf.data', 'records.jsonl')
      and p.suffix not in ('.png', '.apk', '.jar', '.gz') and p.stat().st_size < 150000 for p in files.values()))
for link in re.findall(r'\]\(([^)]+)\)', (D / 'README.md').read_text()):
    check('readme_link:' + link, (D / link).is_file())
for item in read(D / 'receipt-sources.json'):
    check('initial_exact_copy:' + item['relative'], bound(D / item['relative'], item))
followup = read(D / 'transfer-followup-inventory.json')
for item in followup['files']:
    if 'relative' in item:
        check('transfer_exact_copy:' + item['name'], bound(D / item['relative'], item))
report_sources = D / 'cpu-report-sources.json'
if report_sources.is_file():
    for item in read(report_sources)['files']:
        if 'relative' in item:
            check('report_exact_copy:' + item['name'], bound(D / item['relative'], item))

terminal = read(W / 'terminal.json')
root = read(W / 'root-reconciliation.json')
j = read(D / 'junit-extract.json')
check('workload_exit', terminal['exit_code'] == 0 and terminal['errors'] == []
      and terminal['outcome'] == 'known_shell_exit' and terminal['retry_allowed'] is False)
check('root_15_comparisons', root['all_passed'] and len(root['checks']) == 15 and all(root['checks'].values()))
check('workload_no_acceptance', root['performance_acceptance'] is False)
raw = {x['name']: x for x in read(D / 'source-inventory.json')['directories']['active-lookup-profile-cpu-01']}['instrument.stdout']
check('raw_identity', root['stdout_sha256'] == terminal['stdout_sha256'] == j['source']['sha256'] == raw['sha256']
      == 'bbb1d08bb66d25b50031d977ef184e9b7c38874cc039c49461f200950f4a3781'
      and root['stdout_bytes'] == j['source']['bytes'] == raw['bytes'] == 4261257)
check('instrument_stderr_empty', (W / 'instrument.stderr').stat().st_size == 0
      and sha(W / 'instrument.stderr') == terminal['stderr_sha256'])
check('named_junit_pairs', [(x['fields']['test'], x['status_code']) for x in j['named_status_blocks']] == [
    ('fixedModesRejectFiltersAndKeepSnapshotAccounting', 1), ('fixedModesRejectFiltersAndKeepSnapshotAccounting', 0),
    ('retainedPhysicalAppWorkloadV3', 1), ('retainedPhysicalAppWorkloadV3', 0)])
check('junit_summary', [(x['kind'], x['value']) for x in j['junit_summary']] ==
      [('junit_seconds', 148.022), ('junit_ok_count', 2)])
check('junit_terminal', [x['value'] for x in j['instrumentation_terminal']] == [-1])
final = {k: v['value'] for k, v in j['final_result_fields'].items()}
check('task_cleanup', final['physical_owned_task_id'] == 37147 and final['physical_cleanup_complete'])
check('extract_no_decode', j['metric_chunks_decoded'] is False and j['source']['full_raw_copied'] is False)
check('extract_terminal', read(D / 'junit-extraction-terminal.json')['exit_code'] == 0)
profile = read(W / 'profile.json')
check('profile_identity', profile['observer_sha256'] == '9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f'
      and profile['app_sha256'] == 'f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e')
check('source_library_identity', profile['source_revision'] == 'e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9'
      and profile['library_revision'] == 'e17bec64e38a2d4f1758f993dc1199a57b321a1a')
check('geometry', profile['launch_rect'] == [40, 300, 1040, 1900] and profile['dimensions'] ==
      dict(content_width_px=1000, content_height_px=1600, density_dpi=421, rotation=0, display_id=0))
before, after = [read(W / (x + '.json')) for x in ('before', 'after')]
check('owned_endpoint_comparisons', all(before[k] == after[k] for k in
      ('external_activity_sha256', 'focus', 'ime', 'observer', 'target')))
check('public_endpoint_comparisons', all(before['public'][k] == after['public'][k] for k in ('device', 'production')))

preflight = read(D / 'receipts/lookup-cpu-profile-capture-01/preflight-failure.json')
check('original_preflight_failure', preflight['exit_code'] == 1 and preflight['original_failure_retained']
      and not any(preflight[k] for k in ('record_dispatched', 'phone_directory_created', 'policy_write')))
check('incorrect_path_retained', preflight['incorrect_path'] == '/proc/sys/kernel/perf_event_cpu_time_max_percent')
record = read(C / 'record.unknown.json')
check('bounded_sampler_not_test_timeout', record['profile_seconds'] == 15 and record['test_runtime_cap'] is None
      and record['retry_allowed'] is False)
check('record_target_before', record['target'] == read(C / 'target-before.json')
      and record['target']['pid'] == 6651 and record['target']['start_ticks'] == 91906712
      and record['target']['uid'] == 11519 and record['target']['cmdline'] == 'app.smallthingz.control.uiqa.cloud')
record_terminal = read(C / 'record.terminal.json')
check('recorder_terminal', record_terminal['exit_code'] == 0 and record_terminal['stderr_bytes'] == 415
      and record_terminal['stdout_bytes'] == 0)
stderr = (C / 'record.stderr').read_text()
check('sampler_duration', 'Recorded for 14.9891 seconds.' in stderr)
check('lost_samples_preserved', 'Samples recorded: 3,013. Samples lost: 316 (kernelspace: 316, userspace: 0).' in stderr)
check('parse_errors_preserved', stderr.count('Error parsing trace property: Not a number: false') == 3)
expected_original = dict(cpu_time_max_percent='25', max_sample_rate='100000', mlock_kb='516')
expected_changed = dict(cpu_time_max_percent='25', max_sample_rate='4750', mlock_kb='516')
for name in ('policy-before', 'root-policy-restored', 'root-policy-after-workload'):
    check('policy_original_or_restored:' + name, read(C / (name + '.json')) == expected_original)
for name in ('policy-after', 'root-policy-pre-restore'):
    check('policy_changed:' + name, read(C / (name + '.json')) == expected_changed)
preserved = read(C / 'policy-preservation.json')
check('original_policy_comparison_false', preserved == dict(observed=expected_changed, original=expected_original, unchanged=False))
hold = read(C / 'root-policy-failure-reconciliation.json')
check('wrapper_hold_preserved', hold['wrapper_exit'] == 1 and hold['capture_exit'] == 0
      and hold['wrapper_hold'] == 'unexpected_policy_change_no_restore'
      and hold['expected_wrapper_restore_value'] == '5000' and hold['actual_max_sample_rate'] == '4750'
      and hold['writer_unproven'] and hold['original_policy_preservation_failed'])
restore = read(C / 'root-policy-restore.unknown.json')
check('fresh_restore_guards', restore['expected_before'] == expected_changed
      and restore['expected_after'] == expected_original and restore['retry_allowed'] is False)
check('restore_terminal_zero', read(C / 'root-policy-restore.terminal.json')['exit_code'] == 0)
transfer = read(C / 'transfer.json')
artifact = read(C / 'artifact-before-transfer.json')
perf = next(x for x in followup['files'] if x['name'] == 'perf.data')
check('perf_identity', perf['sha256'] == transfer['sha256'] == artifact['sha256'] ==
      'e27313a097f5b38e9a3885790d956373634f5088f8aadd10c871c0924ff03893'
      and perf['bytes'] == transfer['bytes'] == artifact['bytes'] == 1453743)
check('transfer_terminal_zero', transfer['exit_code'] == 0 and transfer['stderr_bytes'] == 0
      and (C / 'transfer.stderr').stat().st_size == 0)
stat_failure = read(C / 'transfer-stat-reconciliation.json')
check('initial_transfer_guard_preserved', stat_failure['original_guard_exit'] == 1
      and stat_failure['original_guard_expected_file_mode'] == '600' and stat_failure['transfer_started'] is False)
check('actual_original_file_mode_retained', artifact['stat'] == '0:0:644:1:regular file:1453743')
reports = D / 'receipts/cpu-reports'
completion = read(reports / 'completion.json')
binding = read(reports / 'source-binding.json')
check('cpu_reports_complete', completion['all_reports_exit0'] and completion['input_unchanged']
      and completion['tool_unchanged'] and completion['phone_actions'] is False
      and completion['full_workload_metric_reanalysis'] is False)
check('cpu_reports_exact_input', binding['input']['sha256'] == perf['sha256']
      and binding['input']['bytes'] == perf['bytes'])
check('cpu_reports_record_binding', binding['record_stderr_sha256'] == sha(C / 'record.stderr')
      and binding['record_terminal'] == record_terminal and binding['target_before'] == record['target'])
for name, result in zip(('thread-totals', 'self-symbols', 'main-children'), completion['reports']):
    check('cpu_report_result:' + name, result == read(reports / (name + '.result.json')) and result['exit_code'] == 0)
    for stream in ('stdout', 'stderr'):
        p = reports / (name + '.' + stream)
        check('cpu_report_stream:' + name + ':' + stream,
              sha(p) == result[stream + '_sha256'] and p.stat().st_size == result[stream + '_bytes'])
check('no_archival_acceptance', read(D / 'public-receipt.json')['performance_acceptance'] is False)
print(json.dumps({'schema': 'control-lookup-cpu-archive-validation-v1', 'checks_passed': len(checks),
                  'checks': checks, 'scope': 'Local stored-evidence consistency only', 'device_actions': False,
                  'runtime_reruns': False, 'decode_or_performance_analysis': False,
                  'performance_acceptance': False}, sort_keys=True, indent=2))
