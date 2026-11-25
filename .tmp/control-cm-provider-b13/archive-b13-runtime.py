"""Publish selected child results, never native request keys, proofs, or UI files."""
import hashlib
import json
from pathlib import Path

ROOT = Path('/workspace/control')
PRIVATE = ROOT / '.tmp/.cm-averroes-private'
DEST = ROOT / 'docs/qa/20261124-control-app/e990-cm-undo-runtime-01'
DEST.mkdir(parents=True, exist_ok=True)

def digest(data):
    return hashlib.sha256(data).hexdigest()

def write(name, value):
    (DEST / name).write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n')

records = []
packets = [
    'b13-current-private-receipts.json',
    'b13-terminals-through-resize.json',
    'b13-open-retained-results.json',
    'b13-ui-through-scroll-results.json',
    'b13-toggle-apply-results.json',
    'b13-undo-final-results.json',
]
for name in packets:
    packet = json.loads((PRIVATE / name).read_text())
    for label, value in packet.items():
        if not isinstance(value, dict) or 'process_result' not in value:
            continue
        result = value['process_result']
        body = result.get('text', '')
        record = dict(label=label, private_packet=name,
                      text_bytes=len(body.encode()), text_sha256=digest(body.encode()))
        for key in ('type', 'exit_code', 'running', 'output_closed', 'cursor',
                    'next_cursor', 'lost_before', 'uid'):
            record[key] = result.get(key)
        if body:
            try:
                child = json.loads(body)
            except ValueError:
                child = None
            # Accessibility lists are private. Public child dictionaries contain
            # metadata/check results and artifact descriptors, not XML or PNG.
            if isinstance(child, dict):
                record['child_result'] = child
        records.append(record)
write('terminal-results.json', {'schema': 1, 'records': records,
    'raw_ui_images_xml_native_requests_and_proofs_included': False})

files = []
for path in sorted((ROOT / '.tmp/control-cm-provider-b13').iterdir()):
    if path.is_file() and path.suffix in ('.py', '.json'):
        data = path.read_bytes()
        files.append(dict(path=str(path.relative_to(ROOT)), bytes=len(data), sha256=digest(data)))
submitted = []
for path in sorted(PRIVATE.glob('b13-*exec-submit*.json')):
    packet = json.loads(path.read_text())
    args = packet.get('args', {})
    argv = args.get('argv', [])
    if len(argv) >= 3 and argv[-2] == '-c':
        code = argv[-1].encode()
        response = packet.get('response', packet.get('result', {}))
        submitted.append(dict(private_packet=path.name, code_sha256=digest(code),
            code_bytes=len(code), submission_outcome=response.get('outcome'),
            error_code=response.get('error_code')))
write('source-bindings.json', {'schema': 1, 'files': files,
    'submitted_code_descriptors': submitted,
    'scope': 'One-shot host helpers and retained execution evidence; no app source edits/builds.'})

undo = json.loads((PRIVATE / 'b13-undo-final-results.json').read_text())['b13UndoActual']
apply_packet = json.loads((PRIVATE / 'b13-toggle-apply-results.json').read_text())
applied = json.loads(apply_packet['b13ApplyReadResult']['process_result']['text'])
scroll_packet = json.loads((PRIVATE / 'b13-ui-through-scroll-results.json').read_text())
scroll = json.loads(scroll_packet['b13ScrollReadResult']['process_result']['text'])
assert undo['undo_runtime_checks']['obsolete_pending_footer_absent']
assert undo['hierarchy']['sha256'] == scroll['hierarchy']['sha256']
assert applied['post_apply_ui']['pending_status_observed']
assert all(undo['undo_runtime_checks'][k] for k in
           ('all_three_committed_off', 'apply_disabled', 'undo_control_absent'))
write('outcome.json', {
    'schema': 'control-cm-b13-normal-undo-runtime-v1',
    'device': 'CM amethyst', 'operator': 'Averroes',
    'apk_sha256': 'b13e227f40b9fca124e17b5cf75cc3f5b07f3b436c86fde669db2827186401f4',
    'apk_bytes': 34568537,
    'source_commit': 'e99027b893339fa7bf0bca0d1e8f4221b2294be9',
    'library_commit': 'a0e6cc74e6a5b16e4a4717e614d08aadab02ba88',
    'source_fix_commit': '7c85e46b213ee270ae5d147e799c457ada7f0b2d',
    'old_owned_8866': {'remove_commands': 1, 'immediate_sample_held': True,
        'fresh_reconciliation_absent': True, 'caller_preserved': True,
        'comparison_checks_passed': 12, 'closure_replayed': False},
    'same_key_update': {'terminal_exit_code': 0, 'closed_empty_eof': True,
        'comparison_checks_passed': 12, 'changed_qa_files': [], 'uid': 10716,
        'active_recovery_accepted': False},
    'new_owned_task': {'task': 8867, 'task_token': 'bebffaf', 'activity': '81932169',
        'window': '26894dc', 'uid': 10716, 'pid': 18218},
    'actual_fit': {'display': 0, 'rotation': 0, 'effective_density_dpi': 464,
        'logical_bounds': [64,350,1624,1570], 'physical_frame': [64,350,1156,1204],
        'scale': 0.7, 'normal_same_task_resize_commands': 1,
        'home_and_settings_visually_readable': True,
        'home_png_sha256': '6c1a27cfc029b3541349d9cbaf5db350a7b1e6f6c0d8ba565e2b8cc6e0d6081d'},
    'fixture_identity': scroll['fixture_identity'],
    'normal_ui_sequence': ['All three fixture rows committed OFF; Apply disabled',
        'Toggle only LongDescriptionProvider ON',
        'Apply once; pending-changes message observed, no new consent observed',
        'Undo once; obsolete message absent, all three OFF, Apply disabled'],
    'before_apply_pending_footer': False,
    'after_apply_pending_footer': True,
    'after_undo': undo['undo_runtime_checks'],
    'after_undo_hierarchy_equals_clean_pre_toggle': True,
    'apply_artifacts': {'screenshot': applied['screenshot'], 'hierarchy': applied['hierarchy']},
    'undo_artifacts': {'screenshot': undo['screenshot'], 'hierarchy': undo['hierarchy']},
    'undo_terminal_exit_code': 0, 'undo_closed_empty_eof': True,
    'actual_undo_screenshot_viewed': True,
    'fixture_ledger_reset_or_regrant': False,
    'ledger_limit': 'Earlier normal DENIED state reused with unchanged fixture identity; no private ledger reread or reset. Observed repeated-Apply behavior is consistent with that denial.',
    'original_903_stale_footer_failure_preserved': True,
    'original_direct07_preservation_failure_preserved': True,
    'original_settings_selector_hold_preserved': True,
    'undo_submission_invalid_argument_before_job_preserved': True,
    'tests': {'new_device_test_suite': False, 'new_host_suite': False,
        'prior_updater_8_host_controls_retained_not_rerun': True,
        'actual_retained_caller_selection_control': True},
    'full_mcp_active_recovery_public_edge_or_production_accepted': False,
    'remaining_blocker': 'No genuine connector token; issuer HTTP403 remains separate. No Start, credential seeding, or external-bridge bypass.',
    'clean_endpoint': 'Task8867 wide Settings, all three fixture switches OFF, no pending draft/footer; native CM claim released after all own jobs terminal and EOF drained.',
})
print(json.dumps({'terminal_records': len(records), 'source_files': len(files),
                  'submitted_code_descriptors': len(submitted)}))
