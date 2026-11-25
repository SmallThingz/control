"""Check compact archival consistency only; no capture decode or analyzer import."""
import ast
import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent
checks = []


def check(name, condition):
    if not condition:
        raise ValueError(name)
    checks.append(name)


def load(name):
    return json.loads((ROOT / name).read_text())


def descriptor(name):
    raw = (ROOT / name).read_bytes()
    return {'bytes': len(raw), 'sha256': hashlib.sha256(raw).hexdigest()}


manifest = load('transfer-manifest.json')
check('transfer_manifest_pin', descriptor('transfer-manifest.json')['sha256'] ==
      '27ec4c11cf097f8d444c0b6e29bfc5f54a77afc56219a593009f1c3fec359f4b')
for name, expected in manifest['files'].items():
    check('original:' + name, descriptor(name) ==
          {key: expected[key] for key in ('bytes', 'sha256')})
check('thirty_exact_originals', len(manifest['files']) == 30)
check('single_decode_and_analysis', manifest['decode_invocations'] ==
      manifest['strict_invocations'] == 1 and manifest['runtime_device_action'] is False)
result = load('analysis/result.json')
root = load('receipts/root-reconciliation-f1-reader-01.json')
terminal = load('receipts/terminal.json')
retrieval = load('decode/retrieval.json')
check('fourteen_endpoint_checks', len(root['checks']) == 14 and
      all(value is True for value in root['checks'].values()) and root['all_checks_passed'] is True)
check('junit_summary', root['junit'] ==
      ['Time: 147.738', 'OK (2 tests)', 'INSTRUMENTATION_CODE: -1'])
check('closed_terminal', type(terminal['exit_code']) is int and terminal['exit_code'] == 0
      and terminal['outcome'] == 'known_shell_exit' and terminal['errors'] == []
      and terminal['launch_consumed'] is True)
raw = manifest['large_retained_only']['instrument.stdout']
check('stdout_identity', raw['bytes'] == root['stdout_bytes'] == 4263337 and
      raw['sha256'] == root['stdout_sha256'] == terminal['stdout_sha256'] ==
      'bf3e420eb2ead21b6ef42c378c0a719839e2c7711dd580faccd6c6f79b11f346')
check('source_transcript_descriptor', result['source_transcript'] == raw)
check('full_strict_descriptor', result['strict_report'] == manifest['large_retained_only'][
      'strict-analysis-f1-2aa1ff-01/strict-attempt.json'])
check('strict_result_pin', descriptor('analysis/result.json')['sha256'] ==
      'b1e6eb5aab12bdfed91b70c77f468f03dc38aa65d32691a2baa6697a54bc230f')
check('structural_result', result['issues'] == result['failures'] == [] and
      result['strict_structural_clean'] is True and result['junit_and_final_cleanup'] is True)
check('not_acceptance', result['qualification'] == 'insufficient' and result['campaign_slots'] == 0
      and all(result[key] is False for key in ('physical_performance_acceptance',
                                             'paired_performance_acceptance', 'production_acceptance')))
check('complete_exports', retrieval['transport_complete'] is True and retrieval['absent'] == []
      and set(retrieval['files']) == {'records.jsonl', 'summary.json', 'workload.json', 'home.png', 'settings.png'})
for name, export in result['exports'].items():
    check('export:' + name, retrieval['files'][name] ==
          {key: export[key] for key in ('bytes', 'sha256')} and export ==
          manifest['large_retained_only']['export-inspection-01/control-perf-export-157m_zou/' + name])
for key in ('perf_functional_work_complete', 'perf_workload_complete', 'perf_tasks_closed', 'perf_recorder_closed'):
    check(key, retrieval['capture_receipt'][key] == 'true')
check('capture_failures_empty', retrieval['capture_receipt']['perf_failures_json'] == '[]')
check('record_counts', sum(result['raw_counts'].values()) == 4529 and
      result['raw_counts']['frame'] == 2800 and result['raw_counts']['snapshot'] == 301 and
      result['raw_counts']['event'] == 1409)
check('all_block_frames_accounted', len(result['blocks']) == 8 and
      sum(block['frames'] for block in result['blocks'].values()) == 2800)
check('frame_identity', result['frame_identity'] == {
    'callbacks': 2800, 'deduplication': 'none', 'dropped_sum': 0,
    'duplicate_callbacks_beyond_first': 0, 'repeated_nonnegative_ids': 0,
    'unattributed_callbacks': 0, 'unknown_ids': 0})
check('loss_counters', result['recorder_losses_all_zero'] is True and all(
    value == 0 for key, value in result['recorder_counts'].items()
    if any(word in key for word in ('lost', 'error', 'dropped'))))
for name, p95 in [('navigation-100', 35.184874), ('settings-edit-100', 9.90696), ('theme-draft-100', 11.101611)]:
    block = result['blocks'][name]
    check('fixed_work:' + name, block['complete'] is True and
          block['fixed_work']['completed_cycles'] == 100 and block['fixed_work']['exact_completed_work'] is True)
    check('failed_p95:' + name, block['overrun_p95_ms'] == p95 and
          result['absolute_frame_budget_observations'][name]['p95_within'] is False)
check('unchanged_absolute_limits', result['absolute_frame_budget_limits']['p95_limit_ms'] == 0 and
      result['absolute_frame_budget_limits']['p99_limit_ms'] == 1000 / 60)
check('single_inspection', result['inspect_attempt_invocations'] == result['decode_invocations_in_attempt'] == 1)
check('before_after_identical', (ROOT / 'analysis/inputs-before.json').read_bytes() ==
      (ROOT / 'analysis/inputs-after.json').read_bytes() and result['all_inputs_unchanged'] is True)
first = load('receipts/root-first-offline-comparison.json')
check('original_failed_comparison_retained', first['initial_assertion_failed'] is True and
      first['initial_raw_public_dictionary_equality'] is False and
      all(value is True for value in first['corrected_semantic_public_checks'].values()))
scan = load('followup/reader-input-json-scan.json')
check('actual_reader_inputs_finite', scan['all_input_json_finite'] is True and
      scan['duplicate_keys'] is False and scan['floating_numeric_tokens'] == 0 and len(scan['inputs']) == 8)
check('scan_not_reexecution', all(scan[key] is False for key in
      ('reader_reexecuted', 'analyzer_reexecuted', 'device_actions')))
for name in ('analysis/run.py', 'source/validate-root-result-f1-ea4f0044.py'):
    ast.parse((ROOT / name).read_text())
    checks.append('source_parse_only:' + name)
print(json.dumps({'schema': 'control-f1-archive-verification-v1', 'passed': len(checks),
                  'checks': checks, 'decode_executed': False, 'analyzer_executed': False,
                  'reader_executed': False, 'device_actions': False}, indent=2, sort_keys=True))
