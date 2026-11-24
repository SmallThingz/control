"""Local archive consistency only. Never imports or executes archived drivers."""
import ast
import hashlib
import json
import re
from pathlib import Path

D = Path(__file__).resolve().parent
U = D.with_name('adffb568-usb-semantic-observer-update-01')
checks = []


def check(name, value):
    if not value:
        raise AssertionError(name)
    checks.append(name)


def read(path):
    return json.loads(path.read_text())


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def bound(path, entry):
    return path.stat().st_size == entry['bytes'] and digest(path) == entry['sha256']


for packet in (U, D):
    manifest = read(packet / 'manifest.json')
    files = {str(p.relative_to(packet)): p for p in packet.rglob('*') if p.is_file()}
    expected = {x['path'] for x in manifest['files']}
    check(packet.name + ':manifest_members',
          expected == set(files) - {'manifest.json', 'validation.json'})
    for item in manifest['files']:
        p = packet / item['path']
        check(packet.name + ':hash:' + item['path'], bound(p, item))
        if p.suffix == '.json':
            read(p)
        if p.suffix == '.py':
            ast.parse(p.read_text())
    for item in read(packet / 'receipt-sources.json'):
        check(packet.name + ':rd_copy:' + item['name'],
              bound(packet / 'receipts' / item['name'], item))
    for href in re.findall(r'\]\(([^)]+)\)', (packet / 'README.md').read_text()):
        check(packet.name + ':link:' + href, (packet / href).is_file())
    check(packet.name + ':no_large_payloads',
          all(p.stat().st_size < 100000 and p.suffix not in ('.apk', '.jar', '.png', '.gz')
              and p.name not in ('instrument.stdout', 'records.jsonl', 'workload.json',
                                 'strict-attempt.json', 'perf.data') for p in files.values()))

for source_file in ('local-binding-sources.json',):
    for item in read(U / source_file):
        check('local_update_binding:' + item['relative'], bound(U / item['relative'], item))
for source_file in ('export-receipt-sources.json', 'exploratory-component-sources.json'):
    for item in read(D / source_file):
        check('local_diagnostic_binding:' + item['relative'], bound(D / item['relative'], item))
for item in read(D / 'exploratory-component-recovery-sources.json')['files']:
    check('recovered_output:' + item['relative'], bound(D / item['relative'], item))
correction_source = read(D / 'report-label-correction-source.json')
check('label_addendum_hash', bound(D / correction_source['relative'], correction_source))

uf = read(U / 'receipts/install.final.json')
up = uf['update_profile']
check('wrapper_identity', digest(U / 'bindings/observer_update.py') == up['wrapper_sha256'])
check('profile_identity', digest(U / 'bindings/profile.actual.json') == up['binding_sha256'])
for p in (U / 'receipts').glob('*.json'):
    value = read(p)
    if 'update_profile' in value:
        check('same_update_profile:' + p.name, value['update_profile'] == up)
for phase, status, count in [('check', 'readonly_compatible', 5), ('stage', 'staged', 5),
                             ('install', 'replacement_verified', 4)]:
    value = read(U / f'receipts/{phase}.final.json')
    check(phase + ':status', value['status'] == status)
    check(phase + ':comparisons', len(value['checks']) == count and all(value['checks'].values()))
check('stage_binds_check', read(U / 'receipts/stage.final.json')['check_receipt_sha256']
      == digest(U / 'receipts/check.final.json'))
check('install_binds_check', uf['check_receipt_sha256'] == digest(U / 'receipts/check.final.json'))
check('install_binds_stage', uf['stage_receipt_sha256'] == digest(U / 'receipts/stage.final.json'))
before, after = [read(U / ('receipts/install.' + x + '.json')) for x in ('before', 'after')]
check('observer_replacement', before['observer']['apk']['sha256'] == up['old_sha256']
      and after['observer']['apk']['sha256'] == up['candidate']['apk_sha256'])
check('observer_uid_preserved', before['observer']['uid'] == after['observer']['uid'] == 11522)
check('target_identity_preserved', before['target'] == after['target']
      and after['target']['uid'] == 11519 and after['target']['apk']['sha256'] == up['target_sha256'])
check('production_samples_equal', before['production'] == after['production'])
pm = read(U / 'receipts/install-pm.result.json')
check('pm_known_success', pm['exit_code'] == 0 and pm['outcome'] == 'known_exit' and pm['output_drained'])
check('pm_stdout_success', (U / 'receipts/install-pm.stdout').read_bytes() == b'Success\n')
check('pm_stderr_empty', (U / 'receipts/install-pm.stderr').stat().st_size == 0)
for stream in ('stdout', 'stderr'):
    check('pm_stream_hash:' + stream, digest(U / ('receipts/install-pm.' + stream)) == pm[stream + '_sha256'])
check('update_not_qualification', uf['physical_qualification'] is False and uf['production_ready'] is False)

r = read(D / 'receipts/analysis/result.json')
j = read(D / 'junit-extract.json')
terminal = read(D / 'receipts/terminal.json')
root = read(D / 'receipts/root-reconciliation.json')
profile = read(D / 'receipts/profile.json')
check('runtime_terminal', terminal['exit_code'] == 0 and terminal['errors'] == [] and terminal['retry_allowed'] is False)
check('root_14_comparisons', len(root['checks']) == 14 and all(root['checks'].values()))
check('raw_identity', j['source']['sha256'] == root['stdout_sha256'] == terminal['stdout_sha256']
      == '40a5dfa280cd6b02409228ec13c23e3ef1b4290c30587ad889f4208446412ca5'
      and j['source']['bytes'] == root['stdout_bytes'] == 4261789)
inventory = {x['name']: x for x in read(D / 'source-inventory.json')['files']}
check('raw_inventory', inventory['instrument.stdout']['sha256'] == j['source']['sha256']
      and inventory['instrument.stdout']['bytes'] == j['source']['bytes'])
check('raw_stderr_empty', (D / 'receipts/instrument.stderr').stat().st_size == 0)
check('junit_named_pairs', [(x['fields']['test'], x['status_code']) for x in j['named_status_blocks']] == [
    ('fixedModesRejectFiltersAndKeepSnapshotAccounting', 1),
    ('fixedModesRejectFiltersAndKeepSnapshotAccounting', 0),
    ('retainedPhysicalAppWorkloadV3', 1), ('retainedPhysicalAppWorkloadV3', 0)])
check('junit_summary', [(x['kind'], x['value']) for x in j['junit_summary']]
      == [('junit_seconds', 147.619), ('junit_ok_count', 2)])
check('instrumentation_terminal', [x['value'] for x in j['instrumentation_terminal']] == [-1])
final = {k: v['value'] for k, v in j['final_result_fields'].items()}
check('owned_task_cleaned', final['physical_owned_task_id'] == 37134 and final['physical_cleanup_complete'])
check('exact_observer_target', profile['observer_sha256'] == root['observer_sha256'] == up['candidate']['apk_sha256']
      and profile['app_sha256'] == up['target_sha256'])
check('separate_source_provenance', profile['source_revision'] == up['target_source_commit']
      and profile['library_revision'] == up['library_commit']
      and up['observer_source_commit'] == 'adffb568dc02518e9e5538bf7fd04a9063756d4e'
      and up['observer_source_commit'] != up['target_source_commit'])
check('physical_geometry', profile['dimensions'] == dict(content_height_px=1600, content_width_px=1000,
      density_dpi=421, display_id=0, rotation=0) and profile['launch_rect'] == [40, 300, 1040, 1900])
before, after = [read(D / ('receipts/' + x + '.json')) for x in ('before', 'after')]
check('diagnostic_owned_endpoints_equal', all(before[k] == after[k] for k in
      ('external_activity_sha256', 'focus', 'ime', 'observer', 'target')))
check('diagnostic_public_identity_endpoints_equal', all(before['public'][k] == after['public'][k]
      for k in ('device', 'production')))
# Collection clocks, full registry hashes and raw dump sizes describe different
# samples; they are retained but are not the root's public identity comparisons.

for lane, out in [('decode', 'retrieve'), ('analysis', 'invocation')]:
    t = read(D / f'receipts/{lane}/terminal.json')
    check(lane + ':terminal_zero', t['exit_code'] == 0)
    for stream in ('stdout', 'stderr'):
        check(lane + ':' + stream + '_hash', digest(D / f'receipts/{lane}/{out}.{stream}') == t[stream + '_sha256'])
check('single_decode_single_analysis', r['decode_invocations_in_attempt'] == r['inspect_attempt_invocations'] == 1)
check('analysis_inputs_unchanged', r['all_inputs_unchanged'] and
      (D / 'receipts/analysis/inputs-before.json').read_bytes() == (D / 'receipts/analysis/inputs-after.json').read_bytes())
for when in ('before', 'after'):
    check('analysis_input_binding:' + when, bound(D / f'receipts/analysis/inputs-{when}.json', r['inputs_' + when]))
retrieval = read(D / 'receipts/exports/retrieval.json')
exports_inventory = {x['path']: x for a in read(D / 'export-source-inventory.json')['directories'].values() for x in a}
check('all_five_exports', retrieval['transport_complete'] and retrieval['absent'] == [] and len(retrieval['files']) == 5)
for name, entry in r['exports'].items():
    inv = exports_inventory[entry['path']]
    check('export_binding:' + name, (entry['sha256'], entry['bytes']) ==
          (inv['sha256'], inv['bytes']) == (retrieval['files'][name]['sha256'], retrieval['files'][name]['bytes']))
check('full_strict_rd_binding', r['strict_report'] == {k: exports_inventory[r['strict_report']['path']][k]
      for k in ('path', 'bytes', 'sha256')})
check('raw_record_accounting', sum(r['raw_counts'].values()) == r['recorder_counts']['records_written'] == 4522)
check('global_frames', r['raw_counts']['frame'] == r['frame_identity']['callbacks'] == 2793)
check('unassigned_frames_retained', sum(x['frames'] for x in r['blocks'].values()) == 2791
      and r['frame_identity']['unattributed_callbacks'] == 2)
check('no_loss_dedup_or_unknown', r['recorder_losses_all_zero'] and all(r['frame_identity'][k] == 0
      for k in ('dropped_sum', 'duplicate_callbacks_beyond_first', 'repeated_nonnegative_ids', 'unknown_ids')))
check('workload_300_cycles', all(r['workload_counts'][k] == 100
      for k in ('navigation_cycles', 'edit_cycles', 'theme_cycles')) and r['raw_counts']['snapshot'] == 301)
check('qualification_stays_insufficient', r['qualification'] == 'insufficient' and r['issues'] == r['failures'] == [])
for name, p95, p99, within in [('navigation-100', 35.696122, 44.709916, False),
                              ('settings-edit-100', 9.217706, 14.240383, True),
                              ('theme-draft-100', 10.00728, 23.475171, False)]:
    value = r['absolute_frame_budget_observations'][name]
    check('failed_p95_retained:' + name, value['p95_ms'] == p95 and value['p95_within'] is False)
    check('p99_retained:' + name, value['p99_ms'] == p99 and value['p99_within'] is within)
check('no_acceptance', not any(r[k] for k in ('paired_performance_acceptance',
      'physical_performance_acceptance', 'production_acceptance')) and r['campaign_slots'] == 0)
correction = read(D / 'receipts/analysis/report-label-correction.json')
check('label_correction_binds_original', correction['result_sha256'] == digest(D / 'receipts/analysis/result.json')
      and correction['correct_function'] == 'analyze_recordings.compare_block'
      and correction['analysis_rerun'] is False and correction['original_result_unchanged'])
check('original_wrong_label_preserved', 'compare_observations' in r['absolute_frame_budget_limits']['origin'])

cp = D / 'receipts/exploratory-components'
component = read(cp / 'lookup-01-components.json')
check('component_accounting', component['global_frame_accounting'] == dict(declared_run_frames=2791,
      original_all_frames_in_runs_assertion=False, outside_declared_runs=2, raw_frames=2793))
check('both_outside_owners_null', [x['run_id'] for x in component['outside_declared_runs']] == [None, None])
for run in component['runs']:
    block = r['blocks'][run['label']]
    check('component_strict_consistency:' + run['label'], run['all_frames'] == block['frames']
          and run['overrun']['p95_ms'] == block['overrun_p95_ms']
          and run['overrun']['p99_ms'] == block['overrun_p99_ms'])
check('original_failure_preserved', read(cp / 'lookup-components-attempt-01.failure.json')['exit_code'] == 1)
check('recovered_terminal', read(cp / 'lookup-components-attempt-02.terminal.json')['exit_code'] == 0)
old, new = [ast.parse((cp / n).read_text()) for n in
            ('analyze_lookup_components.py', 'analyze_lookup_components_accounted.py')]
for kind in (ast.FunctionDef, ast.For):
    check('component_ast_unchanged:' + kind.__name__,
          [ast.dump(n) for n in old.body if isinstance(n, kind)] ==
          [ast.dump(n) for n in new.body if isinstance(n, kind)])
print(json.dumps({'schema': 'control-compact-archive-consistency-v1', 'scope': 'Local stored evidence consistency only',
                  'checks_passed': len(checks), 'checks': checks, 'device_actions': False,
                  'runtime_tests_rerun': False, 'decode_or_analysis_rerun': False,
                  'performance_acceptance': False}, sort_keys=True, indent=2))
