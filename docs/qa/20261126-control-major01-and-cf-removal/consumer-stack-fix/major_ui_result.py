"""Pure major-UI wire evaluator. No process, network, device or cleanup actions.

Caller must retain both raw streams and supply real terminal/EOF observations.
A pass here is transcript evidence only, never custody/geometry/endpoint clearance.
Actual pair/profile remains unbound until PROFILE_SHA is separately reviewed.
"""
import hashlib
import json
from pathlib import Path
import re

import artwork_export as artwork

PROFILE_SHA = 'cab33c7f19337ac62eb09c238b1e303041b3768d6a217ec803a6098f904befbb'
SOURCE = '26fbff6d896cd2ed2464f6bc63ff3c16d93ddc57'
LIBRARY = '8a1784e2a700e6a4b8daece65cc34e9a7d884987'
CLASS = 'dev.aicore.app.phone.qa.ControlMajorUiRegressionTest'
METHOD = 'launcherDockRoutesAndThemeApplyRestoreAcrossOwnedRecreation'
SELECTION = CLASS + '#' + METHOD
MODE = 'major-ui-regression'
CONTRACT = 'control-major-ui-regression-v1'
APP = 'app.smallthingz.control.uiqa.cloud'
TEST = APP + '.test'
RUNNER = 'dev.aicore.app.phone.qa.ControlPhysicalRunner'
CERT = '52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654'
INITIAL_MANUAL = '4b4397986b347e5d7185783aae8eb39d1678689944768675c0f40269450c8c8e'
LEGACY_PAIR_APP = '06b8e8ce96a2c0636caf64df59383c058294f1543dc08f6b5661b07bd6dc510b'
NEGATIVE = frozenset(('physical_theme_recreation_failed', 'physical_float_validation_failed',
                      'physical_startup_failed', 'major_ui_theme_restoration_required'))
NORMAL = frozenset(('physical_artifacts_verified', 'physical_float_launch_armed',
                    'physical_float_window_observed', 'physical_float_before_visible',
                    'physical_theme_recreation_armed', 'major_ui_theme_restoration'))
ZERO = ('physical_recreation_rejected_creations', 'physical_recreation_unowned',
        'physical_recreation_unowned_cleanup_debt')
FINAL = {
    'physical_recreation_requested': '3', 'physical_recreation_consumed': '3',
    'physical_recreation_pending': '0', 'physical_recreation_actual_creations': '4',
    'physical_recreation_actual_destructions': '4', 'physical_recreation_owned_generations': '4',
    'physical_owned_activities': '4', 'physical_recreation_close_requests': '1',
    'physical_recreation_close_dispatch_returned': 'true', 'physical_recreation_same_task': 'true',
    'physical_recreation_poisoned': 'false', 'physical_recreation_cleanup_started': 'true',
    'physical_recreation_complete': 'true', 'physical_cleanup_complete': 'true',
    'physical_launch_contract_complete': 'true', 'physical_ime_selection_unchanged': 'true',
    'physical_rejected_creations': '0', **dict.fromkeys(ZERO, '0')}
THEME = ('original_choice', 'current_choice', 'last_verified_current_choice', 'current_observation',
         'original_observed', 'normal_restore_verified', 'campaign_body_succeeded',
         'theme_edit_attempted', 'apply_ticket_attempted', 'restoration_required',
         'root_fresh_safe_restore_hold', 'restoration_action')


class Hold(ValueError):
    pass


def need(condition, reason):
    if not condition:
        raise Hold(reason)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def load_profile(path):
    # No caller hash override; pending source cannot admit an arbitrary actual pair.
    need(PROFILE_SHA is not None, 'actual_pair_profile_unbound')
    raw = Path(path).read_bytes()
    need(sha(raw) == PROFILE_SHA, 'profile_hash')
    return json.loads(raw)


def exact_int(value, minimum=0):
    return type(value) is int and value >= minimum


def expected_identity(binding):
    need(SOURCE is not None and LIBRARY is not None, 'artwork_descendant_unbound')
    need(type(binding) is dict, 'binding_shape')
    for key in ('app_sha256', 'test_sha256'):
        need(type(binding.get(key)) is str and re.fullmatch('[0-9a-f]{64}', binding[key]), 'pair_unbound')
    need(binding['app_sha256'] not in (INITIAL_MANUAL, LEGACY_PAIR_APP) and binding['app_sha256'] != binding['test_sha256'],
         'wrong_pair')
    need(binding.get('source_revision') == SOURCE and binding.get('library_revision') == LIBRARY
         and binding.get('certificate_sha256') == CERT, 'source_or_certificate')
    need(exact_int(binding.get('target_uid'), 10000) and binding['target_uid'] < 100000, 'target_uid')
    need(exact_int(binding.get('owned_task_id'), 1) and binding['owned_task_id'] != 8901, 'owned_task')
    need(type(binding.get('admitted_existing_ime')) is str and bool(binding['admitted_existing_ime']), 'ime_binding')
    raw = binding.get('floating_reference')
    need(type(raw) is str and len(raw) <= 4096, 'floating_reference')
    def unique(pairs):
        out = {}
        for key, val in pairs:
            need(key not in out, 'duplicate_reference_key')
            out[key] = val
        return out
    f = json.loads(raw, object_pairs_hook=unique)
    need(type(f) is dict and set(f) == {'version', 'nonce', 'reference_sha256', 'content_width_px',
         'content_height_px', 'density_dpi', 'rotation', 'display_id'}, 'floating_keys')
    need(f['version'] == 'external-floating-fresh-v3', 'floating_version')
    for key, size in [('nonce', 32), ('reference_sha256', 64)]:
        need(type(f[key]) is str and re.fullmatch('[0-9a-f]{' + str(size) + '}', f[key]), 'floating_hex')
    for key in ('content_width_px', 'content_height_px', 'density_dpi', 'rotation', 'display_id'):
        need(exact_int(f[key]), 'floating_integer')
    profile = tuple(f[k] for k in ('content_width_px', 'content_height_px', 'density_dpi', 'rotation', 'display_id'))
    # Exact major-UI evaluator only. CM dimensions remain UNSWAPPED at r1/r3.
    need(profile in ((1220, 1952, 464, 0, 0), (1220, 1830, 464, 1, 0), (1220, 1830, 464, 3, 0),
                     (1560, 1220, 464, 0, 0), (1560, 1220, 464, 1, 0), (1560, 1220, 464, 3, 0),
                     (1000, 782, 421, 0, 0)), 'unqualified_geometry')
    geometry = f"{f['content_width_px']}x{f['content_height_px']}@{f['rotation']}"
    need(binding.get('geometry') == geometry, 'geometry_binding')
    return {'qa_contract': CONTRACT, 'qa_selection': SELECTION, 'qa_mode': MODE,
            'qa_target_package': APP, 'qa_test_package': TEST, 'qa_target_uid': str(binding['target_uid']),
            'verified_app_sha256': binding['app_sha256'], 'verified_test_sha256': binding['test_sha256'],
            'verified_certificate_sha256': CERT, 'operator_source_revision': SOURCE,
            'operator_library_revision': LIBRARY, 'controlqa_geometry': geometry,
            'admitted_existing_ime': binding['admitted_existing_ime'],
            'physical_window_contract': 'external-floating-fresh-v3', 'physical_floating_reference': raw,
            'physical_launch_scope': 'external_new_task_fresh_instrumentation_process'}


def frames(raw):
    """Strict framing; bounded selected failed-JUnit stack is diagnostic only."""
    need(type(raw) is bytes and raw.endswith(b'\n'), 'partial_stdout')
    need(len(raw) <= 8*1024*1024, 'stdout_bound')
    out, fields, kind, last = [], {}, None, None
    terminal = False
    stack_bytes = stack_lines = 0
    for line in raw.decode('utf-8', 'strict').splitlines():
        need(not terminal or not line.strip(), 'data_after_terminal')
        prefix = next((p for p in ('INSTRUMENTATION_STATUS: ', 'INSTRUMENTATION_RESULT: ')
                       if line.startswith(p)), None)
        if prefix:
            new = 'status' if prefix == 'INSTRUMENTATION_STATUS: ' else 'result'
            need(kind in (None, new), 'mixed_bundle')
            kind = new
            key, sep, value = line[len(prefix):].partition('=')
            need(sep and re.fullmatch('[A-Za-z0-9_]+', key) and key not in fields, 'duplicate_or_bad_field')
            if key == 'stack':
                need(kind == 'status' and not any(k.startswith(('qa_', 'physical_', 'artwork_'))
                     or k in THEME for k in fields), 'stack_outside_ordinary_junit')
                need(bool(value.strip()), 'empty_junit_stack')
                stack_bytes, stack_lines = len(value.encode('utf-8')), 1
                need(stack_bytes <= 65536, 'junit_stack_bound')
            fields[key], last = value, key
        elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
            need(kind == 'status' and fields, 'status_without_bundle')
            code = line[len('INSTRUMENTATION_STATUS_CODE: '):]
            need(re.fullmatch('-?[0-9]+', code), 'status_code')
            if 'stack' in fields:
                # Fields may arrive in normal Bundle order; validate the whole record.
                required = {'class', 'test', 'current', 'numtests', 'id', 'stack'}
                need(required <= set(fields) <= required | {'stream'}
                     and all(fields.get(k) == v for k, v in {
                         'class': CLASS, 'test': METHOD, 'current': '1', 'numtests': '1',
                         'id': 'AndroidJUnitRunner'}.items())
                     and code in ('-1', '-2', '-3', '-4'), 'stack_requires_selected_junit_failure')
            out.append((kind, fields, code)); fields, kind, last = {}, None, None
            stack_bytes = stack_lines = 0
        elif line.startswith('INSTRUMENTATION_CODE: '):
            need(kind == 'result' and fields, 'terminal_without_result')
            code = line[len('INSTRUMENTATION_CODE: '):]
            need(re.fullmatch('-?[0-9]+', code), 'result_code')
            out.append((kind, fields, code)); fields, kind, last = {}, None, None
            terminal = True
        elif kind and last == 'stream' and not line.startswith('INSTRUMENTATION_'):
            fields['stream'] += '\n' + line
        elif kind == 'status' and last == 'stack' and not line.startswith('INSTRUMENTATION_'):
            need(not any(k.startswith(('qa_', 'physical_', 'artwork_')) or k in THEME for k in fields),
                 'stack_outside_ordinary_junit')
            need(not line.strip() or re.fullmatch(
                r'\s*(?:at .+|\.\.\. [0-9]+ (?:more|trimmed)|(?:Caused by:|Suppressed:).*)', line),
                'unexpected_junit_stack_continuation')
            stack_bytes += 1 + len(line.encode('utf-8')); stack_lines += 1
            need(stack_bytes <= 65536 and stack_lines <= 512, 'junit_stack_bound')
            fields['stack'] += '\n' + line
        elif not line.strip() and kind is None:
            continue
        else:
            raise Hold('unframed_or_nonstream_continuation')
    need(terminal and kind is None, 'incomplete_stream')
    return out


def same_fields(values, expected, reason):
    need(all(values.get(k) == v for k, v in expected.items()), reason)


def theme(values):
    choice = values.get('original_choice')
    need(choice in ('LIGHT', 'DARK', 'SYSTEM') and values.get('current_choice') == choice
         and values.get('last_verified_current_choice') == choice, 'theme_not_restored')
    same_fields(values, dict.fromkeys(('original_observed', 'normal_restore_verified',
                'campaign_body_succeeded', 'theme_edit_attempted', 'apply_ticket_attempted'), 'true'), 'theme_success')
    same_fields(values, {'current_observation': 'READY_OWNED_ACTIVITY', 'restoration_required': 'false',
                'root_fresh_safe_restore_hold': 'false', 'restoration_action': 'ORIGINAL_VERIFIED'}, 'theme_debt')


def evaluate(stdout, stderr, terminal, binding):
    """No Android action. EOF flags must come from real collector reads, not exit inference."""
    result = {'schema': 'major-ui-wire-result-v1', 'passed': False,
              'scope': 'transcript only; fresh external admission, launch and endpoint evidence separate',
              'external_endpoint_accepted': False, 'source_revision': SOURCE,
              'stdout_sha256': sha(stdout), 'stderr_sha256': sha(stderr)}
    diagnostic = artwork.inspect(stdout, stderr, terminal, binding, type('WireApi', (), dict(expected_identity=staticmethod(expected_identity), frames=staticmethod(frames), NORMAL=NORMAL, NEGATIVE=NEGATIVE, CLASS=CLASS, METHOD=METHOD)))
    result['artwork'] = artwork.public_result(diagnostic)
    text = stdout.decode('utf-8', errors='replace')
    # Record negative/debt evidence even when it appears after terminal or is malformed.
    result['negative_phases'] = re.findall(r'^INSTRUMENTATION_(?:STATUS|RESULT): qa_phase=([^\r\n]+)', text, re.M)
    result['negative_phases'] = [p for p in result['negative_phases'] if p in NEGATIVE]
    try:
        identity = expected_identity(binding)
        need(diagnostic['transport_valid'], 'artwork_transport:' + diagnostic.get('reason', 'invalid'))
        need(type(terminal) is dict and terminal.get('signal', 'missing') is None
             and type(terminal.get('exit_code')) is int and terminal['exit_code'] == 0, 'terminal_unknown_or_failed')
        for channel, raw in [('stdout', stdout), ('stderr', stderr)]:
            need(terminal.get(channel + '_closed') is True and terminal.get(channel + '_eof_observed') is True,
                 channel + '_eof_missing')
            need(type(terminal.get(channel + '_lost_bytes')) is int and terminal[channel + '_lost_bytes'] == 0,
                 channel + '_lost')
            need(type(terminal.get(channel + '_bytes')) is int and terminal[channel + '_bytes'] == len(raw)
                 and terminal.get(channel + '_sha256') == sha(raw), channel + '_receipt_mismatch')
        need(stderr == b'', 'stderr_nonempty')
        need(not result['negative_phases'], 'negative_phase_anywhere')
        need(not any(x in text for x in ('INSTRUMENTATION_FAILED:', 'INSTRUMENTATION_ABORTED:',
             'FAILURES!!!', 'Process crashed', 'shortMsg=', 'qa_failure_class=', 'physical_cleanup_failure_class=')),
             'failure_evidence')
        need(not diagnostic['present'], 'failure_only_artwork_cannot_accept_campaign')
        parsed = frames(stdout)
        need(parsed[-1][0] == 'result' and parsed[-1][2] == '-1', 'instrumentation_not_success')
        active, started, ended = False, False, False
        armed, artifacts, restored = False, False, None
        seqs, creates, tickets, stage = set(), 0, 0, None
        task = str(binding['owned_task_id'])
        fref = json.loads(binding['floating_reference'])
        for kind, v, code in parsed:
            if kind == 'result':
                need(ended and not active and restored is not None, 'premature_result')
                same_fields(v, identity, 'final_identity')
                same_fields(v, FINAL, 'final_counters')
                same_fields(v, {'physical_owned_task_id': task, 'physical_recreation_task_id': task}, 'final_task')
                theme(v)
                same_fields(v, {k: restored[k] for k in THEME}, 'theme_status_result_disagreement')
                need('qa_phase' not in v, 'phase_in_success_result')
                summary = v.get('stream', '')
                need(len(re.findall(r'^OK \(1 test\)\s*$', summary, re.M)) == 1
                     and not re.search(r'^OK \((?!1 test\))', summary, re.M), 'junit_summary')
                continue
            if 'qa_phase' not in v:
                need(not any(k.startswith(('qa_', 'physical_')) or k in THEME for k in v), 'unphased_status')
                same_fields(v, {'class': CLASS, 'test': METHOD, 'numtests': '1', 'current': '1'}, 'junit_selection')
                if code == '1':
                    need(artifacts and not started and not active and not ended, 'junit_start')
                    started, active = True, True
                elif code == '0':
                    need(active and not ended and restored is not None and creates == 4 and tickets == 3
                         and stage is None, 'junit_end')
                    active, ended = False, True
                else:
                    raise Hold('junit_failed_or_skipped')
                continue
            name = v['qa_phase']
            need(name in NORMAL and code == '0', 'unknown_or_failed_phase')
            need(not any(k in v for k in ('class', 'test', 'current', 'numtests', 'stream')), 'mixed_phase_junit')
            same_fields(v, identity, 'phase_identity')
            need(re.fullmatch('[1-9][0-9]*', v.get('qa_sequence', '')) and v['qa_sequence'] not in seqs, 'phase_sequence')
            seqs.add(v['qa_sequence'])  # No total count or clock/sequence-order assumption.
            for key in ('qa_uptime_ms', 'qa_elapsed_ms', 'qa_wall_ms'):
                need(re.fullmatch('[0-9]+', v.get(key, '')), 'phase_clock_shape')
            same_fields(v, {'physical_display': '0', 'physical_recreation_poisoned': 'false',
                           **dict.fromkeys(ZERO, '0')}, 'phase_debt_or_display')
            if name == 'physical_artifacts_verified':
                need(not artifacts and not started, 'artifacts_order')
                artifacts = True
                same_fields(v, dict.fromkeys(('physical_recreation_requested', 'physical_recreation_consumed',
                    'physical_recreation_pending', 'physical_recreation_actual_creations',
                    'physical_recreation_actual_destructions', 'physical_recreation_owned_generations',
                    'physical_recreation_close_requests'), '0'), 'startup_ledger_not_empty')
                continue
            need(active and not ended and restored is None, 'phase_outside_test')
            if name == 'physical_float_launch_armed':
                need(not armed and creates == 0 and tickets == 0, 'launch_not_once')
                armed = True
            elif name == 'physical_theme_recreation_armed':
                need(armed and stage is None and creates == tickets + 1 and tickets < 3, 'ticket_order')
                tickets += 1
                same_fields(v, {'physical_recreation_requested': str(tickets),
                    'physical_recreation_consumed': str(tickets - 1), 'physical_recreation_pending': '1',
                    'physical_recreation_task_id': task}, 'ticket_counters')
            elif name in ('physical_float_window_observed', 'physical_float_before_visible'):
                need(armed and creates == tickets and creates < 4, 'generation_order')
                same_fields(v, {'physical_owned_task_id': task, 'physical_observed_task_id': task,
                    'physical_recreation_task_id': task, 'physical_observed_width_px': str(fref['content_width_px']),
                    'physical_observed_height_px': str(fref['content_height_px']),
                    'physical_observed_density_dpi': str(fref['density_dpi']),
                    'physical_observed_rotation': str(fref['rotation']), 'physical_observed_display_id': '0',
                    'physical_observed_display_valid': 'true', 'physical_observed_poisoned': 'false'}, 'observed_owner_geometry')
                same_fields(v, {'physical_recreation_actual_creations': str(creates + 1),
                    'physical_recreation_owned_generations': str(creates + 1),
                    'physical_recreation_consumed': str(tickets), 'physical_recreation_pending': '0'}, 'generation_counters')
                if name == 'physical_float_window_observed':
                    next_stage = v.get('physical_validation_stage')
                    need((stage, next_stage) in ((None, 'pre_create'), ('pre_create', 'post_create')), 'creation_stage')
                    stage = next_stage
                else:
                    need(stage == 'post_create', 'visible_before_creation')
                    creates += 1
                    stage = None
            elif name == 'major_ui_theme_restoration':
                need(creates == 4 and tickets == 3 and stage is None, 'restoration_before_generations')
                theme(v)
                restored = v
        need(started and ended and restored is not None, 'junit_missing')
        result.update(passed=True, completed_method=SELECTION, original_choice=restored['original_choice'],
                      final_choice=restored['current_choice'], theme_restoration_verified=True,
                      generation_count=creates, apply_ticket_count=tickets)
    except (Hold, ValueError, TypeError, KeyError) as error:
        result['reason'] = str(error)
    return result
