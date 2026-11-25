"""Pure c338 whole-stream evaluator and exact argv/receipt constructors.

No device, process, file-writer, launch, deadline or cleanup implementation.
The caller retains raw streams and supplies observed terminals, actual admission
bytes and fresh endpoint evidence. This is not an executable phone operator.
"""
import hashlib
import io
import json
from pathlib import Path
import re

from five_method_result import validate_stdout

API_SHA = 'bdd0cee0b084c851cc1cdac26d2ff8b1b7afc89c29c767f54c2d4dc5fe4bfa32'
JUNIT_SHA = '7eb58b9f64fa9852d03e9ced51ecc60ce3a487dfb0f90849939c4f5c41d9a922'
SOURCE = 'c3382c5cb49400093544aa3df84760286e4cb8d6'
PRODUCTION = '40b5aaf710af213eee30a5b2da619ee18d1e5da7'
VERSION = 'nativeui-outline-floating-v1'
PACKAGE = 'app.smallthingz.control.nativeui.tests'
RUNNER = 'smallthingz.ui.components.NativeOutlineFloatingRunner'
NEGATIVE = frozenset(('outline_startup_failed', 'outline_admission_failed',
                     'outline_unowned_cleanup_required', 'outline_late_owned_cleanup_required'))


class Hold(ValueError):
    pass


def need(value, reason):
    if not value:
        raise Hold(reason)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def api():
    p = Path(__file__).parent
    data = (p / 'API.c338.json').read_bytes()
    need(sha(data) == API_SHA, 'api_source_changed')
    need(sha((p / 'five_method_result.py').read_bytes()) == JUNIT_SHA, 'junit_source_changed')
    return json.loads(data)


def hex_value(value, count):
    need(type(value) is str and re.fullmatch('[0-9a-f]{' + str(count) + '}', value), 'binding_hex')
    return value


def integer(value, label, minimum=0):
    need(type(value) is int and value >= minimum, label)
    return value


def arguments(binding):
    a = api()
    need(binding.get('test_revision') == SOURCE and binding.get('production_revision') == PRODUCTION,
         'source_binding_changed')
    for field, count in [('fixture_sha256', 64), ('nonce', 32), ('reference_sha256', 64)]:
        hex_value(binding.get(field), count)
    for field in ('left', 'top'):
        integer(binding.get(field), 'binding_coordinate')
        need(binding[field] <= 999999, 'binding_coordinate')
    values = dict(a['required_string_arguments'])
    for key, field in [('outline_fixture_sha256', 'fixture_sha256'), ('outline_nonce', 'nonce'),
                       ('outline_reference_sha256', 'reference_sha256'), ('outline_left', 'left'),
                       ('outline_top', 'top')]:
        values[key] = str(binding[field])
    need(len(values) == 11 and all(type(v) is str for v in values.values()), 'argument_schema')
    return values


def instrumentation_argv(binding):
    values = arguments(binding)
    argv = ['/system/bin/am', 'instrument', '-w', '-r', '--user', '0']
    for key, value in values.items():
        argv.extend(['-e', key, value])
    return argv + [PACKAGE + '/' + RUNNER]


def admission_record(binding, decision, task, evidence_sha, *, launch_state):
    arguments(binding)
    need(decision in ('proceed', 'abort'), 'decision_unknown')
    integer(task, 'task_invalid', -1)
    need(task <= 2147483647, 'task_invalid')
    hex_value(evidence_sha, 64)
    # A claimed elapsed gap is not evidence that an uncertain launch never happened.
    need(launch_state in ('not_dispatched', 'known_owned'), 'launch_requires_reconciliation')
    if task == -1:
        need(decision == 'abort' and launch_state == 'not_dispatched', 'abort_minus_one_requires_no_dispatch')
    else:
        need(launch_state == 'known_owned', 'known_owned_task_required')
    return ('\n'.join((VERSION, decision, binding['nonce'], binding['fixture_sha256'],
                      binding['reference_sha256'], str(task), evidence_sha)) + '\n').encode('ascii')


def admit_argv(binding, decision, task, evidence_sha, inode, *, launch_state):
    admission_record(binding, decision, task, evidence_sha, launch_state=launch_state)
    uid = integer(inode.get('uid'), 'inode_uid', 10000)
    need(uid < 100000, 'inode_uid')
    for name in ('parent_dev', 'parent_ino', 'file_dev', 'file_ino'):
        integer(inode.get(name), 'inode_missing')
        need(inode[name] <= 9223372036854775807, 'inode_overflow')
    return ['admit', binding['nonce'], binding['fixture_sha256'], binding['reference_sha256'],
            str(task), evidence_sha, decision, str(uid)] + [str(inode[k]) for k in
                ('parent_dev', 'parent_ino', 'file_dev', 'file_ino')]


def frames(raw):
    """Parse Android am text bundles, including only stream-key continuation lines.

    Result fields are not status frames. Only actual outline STATUS bundles may
    later be removed from the JUnit view. The final RESULT bundle is always kept.
    """
    need(type(raw) is bytes and raw.endswith(b'\n'), 'partial_stdout')
    text = raw.decode('utf-8', 'strict')
    out, fields, lines, kind, previous_key = [], {}, [], None, None
    terminal = False
    for line in text.splitlines(keepends=True):
        value = line.rstrip('\r\n')
        need(not terminal or not value.strip(), 'data_after_terminal')
        prefix = next((p for p in ('INSTRUMENTATION_STATUS: ', 'INSTRUMENTATION_RESULT: ')
                       if value.startswith(p)), None)
        if prefix:
            new_kind = 'status' if prefix == 'INSTRUMENTATION_STATUS: ' else 'result'
            need(kind in (None, new_kind), 'mixed_unclosed_bundle')
            kind = new_kind
            key, sep, val = value[len(prefix):].partition('=')
            need(sep and key and key not in fields, 'duplicate_or_malformed_field')
            fields[key] = val
            previous_key = key
            lines.append(line)
        elif value.startswith('INSTRUMENTATION_STATUS_CODE: '):
            need(kind == 'status' and fields, 'status_without_bundle')
            code = value.removeprefix('INSTRUMENTATION_STATUS_CODE: ')
            need(re.fullmatch('-?[0-9]+', code), 'status_code_shape')
            lines.append(line)
            out.append(dict(kind=kind, fields=fields, code=code, raw=''.join(lines)))
            fields, lines, kind, previous_key = {}, [], None, None
        elif value.startswith('INSTRUMENTATION_CODE: '):
            need(kind == 'result' and fields, 'terminal_without_result')
            code = value.removeprefix('INSTRUMENTATION_CODE: ')
            lines.append(line)
            out.append(dict(kind=kind, fields=fields, code=code, raw=''.join(lines)))
            fields, lines, kind, previous_key = {}, [], None, None
            terminal = True
        elif kind and previous_key == 'stream' and not value.startswith('INSTRUMENTATION_'):
            fields['stream'] += '\n' + value
            lines.append(line)
        elif not value.strip() and kind is None:
            continue
        else:
            raise Hold('unframed_stdout_or_nonstream_continuation')
    need(terminal and kind is None and not fields, 'terminal_or_bundle_incomplete')
    return out


def known_terminal(terminal, label):
    need(type(terminal) is dict and 'signal' in terminal and type(terminal.get('exit_code')) is int
         and terminal['exit_code'] == 0 and terminal.get('signal') is None,
         label + '_terminal_unknown_or_failed')
    need(terminal.get('stdout_closed') is True and terminal.get('stderr_closed') is True
         and type(terminal.get('stdout_lost_bytes')) is int and terminal['stdout_lost_bytes'] == 0
         and type(terminal.get('stderr_lost_bytes')) is int and terminal['stderr_lost_bytes'] == 0,
         label + '_not_fully_drained')


def helper_receipt(terminal, mode, binding):
    known_terminal(terminal, mode)
    need(terminal.get('helper_sha256') == hex_value(binding.get('helper_sha256'), 64), 'helper_artifact_mismatch')
    need(terminal.get('stderr') == '', mode + '_stderr')
    result = json.loads(terminal['stdout'])
    need(result.get('schema') == VERSION and result.get('mode') == mode
         and type(result.get('uid')) is int and result['uid'] == 0
         and result.get('nonce') == binding['nonce'], mode + '_identity')
    return result


def evaluate(stdout, stderr, terminal, binding, helpers, admission_bytes):
    """Return protocol/JUnit evidence only; fresh external final endpoint is separate."""
    result = dict(schema='outline-e8d8-terminal-evaluation-v1', passed=False,
                  source_revision=SOURCE, raw_stdout_sha256=sha(stdout),
                  raw_stderr_sha256=sha(stderr), external_endpoint_accepted=False)
    # Retain explicit debt even if the frame is after the instrument terminal or malformed.
    text = stdout.decode('utf-8', errors='replace')
    result['negative_phases'] = [x for x in re.findall(
        r'^INSTRUMENTATION_STATUS: outline_phase=([^\r\n]+)', text, re.M) if x in NEGATIVE]
    try:
        a = api()
        args = arguments(binding)
        known_terminal(terminal, 'instrumentation')
        need(stderr == b'', 'instrumentation_stderr')
        need(not result['negative_phases'], 'negative_phase_in_complete_stream')
        need(not any(s in text for s in ('INSTRUMENTATION_FAILED:', 'INSTRUMENTATION_ABORTED:',
                                        'FAILURES!!!', 'Process crashed', 'shortMsg=')), 'failure_in_complete_stream')
        parsed = frames(stdout)
        need(parsed[-1]['kind'] == 'result' and parsed[-1]['code'] == '-1', 'instrument_result_not_success')
        phases, junit_raw = [], []
        active_test, junit_starts, junit_finishes = None, 0, 0
        fixture_owner = None
        per_method = {name: 0 for name in a['methods']}
        expected_per_method = {name: 4 if name == 'privateFontAndRtlContextsKeepLayoutClippingActionsAndRole'
                               else 1 for name in a['methods']}
        for f in parsed:
            values = f['fields']
            if f['kind'] == 'status' and 'outline_phase' in values:
                need(f['code'] == '0', 'phase_status_code')
                need(not any(k in values for k in ('class', 'test', 'current', 'numtests')), 'phase_junit_mixed')
                phase_name = values['outline_phase']
                if phase_name == 'outline_artifacts_verified':
                    need(junit_starts == 0 and active_test is None, 'artifacts_after_junit')
                elif phase_name in ('outline_cleanup_requested', 'outline_cleanup_terminal'):
                    need(active_test is None and junit_starts == 5 and junit_finishes == 5,
                         'cleanup_before_junit_completion')
                else:
                    need(active_test is not None, 'host_or_fixture_outside_active_junit')
                if phase_name == 'outline_fixture_begin':
                    need(fixture_owner is None and active_test[0] in per_method, 'fixture_method_or_overlap')
                    fixture_owner = active_test
                    per_method[active_test[0]] += 1
                    need(per_method[active_test[0]] <= expected_per_method[active_test[0]], 'fixture_method_count')
                elif phase_name == 'outline_fixture_closed':
                    need(fixture_owner is not None and fixture_owner == active_test, 'fixture_crossed_junit_method')
                    fixture_owner = None
                phases.append(values)
            else:
                if f['kind'] == 'status':
                    need(not any(k.startswith('outline_') for k in values), 'outline_status_missing_phase')
                    if 'test' in values:
                        if f['code'] == '1':
                            need(active_test is None and phases, 'junit_started_before_artifacts_or_overlapping')
                            active_test = (values['test'], values.get('current'))
                            junit_starts += 1
                        elif f['code'] == '0':
                            need(active_test == (values['test'], values.get('current')), 'junit_pair_context')
                            need(fixture_owner is None, 'junit_finished_with_active_fixture')
                            need(active_test[0] in per_method and per_method[active_test[0]] == expected_per_method[active_test[0]],
                                 'fixture_method_count')
                            active_test = None
                            junit_finishes += 1
                junit_raw.append(f['raw'])  # Final RESULT retained, even with outline_* fields.
        names = ['outline_artifacts_verified', 'outline_launch_armed', 'outline_host_before_visible',
                 'outline_host_waiting_fit', 'outline_fit_admitted']
        names += [n for _ in range(8) for n in ('outline_fixture_begin', 'outline_fixture_closed')]
        names += ['outline_cleanup_requested', 'outline_cleanup_terminal']
        need([p['outline_phase'] for p in phases] == names, 'phase_order_or_count')
        uid = integer(binding.get('fixture_uid'), 'fixture_uid', 10000)
        need(uid < 100000, 'fixture_uid')
        task = integer(binding.get('task_id'), 'owned_task')
        evidence = hex_value(binding.get('fit_evidence_sha256'), 64)
        expected_admission = admission_record(binding, 'proceed', task, evidence, launch_state='known_owned')
        need(admission_bytes == expected_admission, 'actual_admission_bytes_mismatch')
        admission_sha = sha(admission_bytes)
        identity = dict(outline_contract=VERSION, outline_package=PACKAGE, outline_runner=RUNNER,
                        outline_selection=args['class'], outline_uid=str(uid), outline_nonce=binding['nonce'],
                        outline_fixture_sha256=binding['fixture_sha256'], outline_test_revision=SOURCE,
                        outline_production_revision=PRODUCTION, outline_reference_sha256=binding['reference_sha256'])
        post = dict(outline_admission_sha256=admission_sha, outline_fit_evidence_sha256=evidence)
        elapsed = []
        for i, p in enumerate(phases, 1):
            need(all(p.get(k) == v for k, v in identity.items()), 'phase_identity_mismatch')
            need(p.get('outline_sequence') == str(i), 'phase_sequence')
            stamp = p.get('outline_elapsed_ns', '')
            need(re.fullmatch('[1-9][0-9]*', stamp), 'phase_clock')
            elapsed.append(int(stamp))
            need(i == 1 or elapsed[-1] > elapsed[-2], 'phase_clock_order')
            need(not any(k in p for k in ('outline_failure_class', 'outline_cleanup_failure', 'shortMsg')), 'phase_failure')
            if i >= 5:
                need(all(p.get(k) == v for k, v in post.items()), 'admission_identity_mismatch')
            else:
                need(not any(k in p for k in post), 'premature_admission_identity')
        inode = {k: phases[0].get(k) for k in a['admission_inode_fields']}
        need(inode['outline_admission_path'] == '/data/user/0/' + PACKAGE + '/files/outline-floating-'
             + binding['nonce'] + '/admission.txt' and inode['outline_admission_uid'] == str(uid), 'admission_path_uid')
        for k, val in inode.items():
            if k not in ('outline_admission_path', 'outline_admission_uid'):
                need(type(val) is str and re.fullmatch('0|[1-9][0-9]*', val), 'admission_inode_missing')
        for p in (phases[1], phases[3], phases[4]):
            need(all(p.get(k) == val for k, val in inode.items()), 'admission_inode_changed')
        bounds = ' '.join(map(str, (binding['left'], binding['top'], binding['left'] + 1560, binding['top'] + 1220)))
        window = dict(outline_task_id=str(task), outline_bounds=bounds, outline_density_dpi='464',
                      outline_display_id='0', outline_rotation='0', outline_multi_window='true',
                      outline_pip='false', outline_external_mode_scale_fit_verified_by_runner='false')
        for p in phases[2:5]:
            need(all(p.get(k) == val for k, val in window.items()), 'window_identity_geometry')
            need(p.get('outline_focused') in ('true', 'false'), 'window_focus_missing')
        # before-visible/await-fit observations can precede actual focus; external admission proves fit.
        for n in range(8):
            for p, closed, active in ((phases[5 + n * 2], n, 'true'), (phases[6 + n * 2], n + 1, 'false')):
                need(p.get('outline_fixtures_started') == str(n + 1)
                     and p.get('outline_fixtures_closed') == str(closed)
                     and p.get('outline_fixture_active') == active, 'fixture_pair_count_or_overlap')
        cleanup = phases[-1]
        final = parsed[-1]['fields']
        need(type(cleanup.get('stream')) is str and cleanup['stream'] == final.get('stream'),
             'cleanup_result_summary_copy_mismatch')
        need(per_method == expected_per_method and fixture_owner is None, 'fixture_method_coverage')
        required = {k: str(v).lower() for k, v in a['normal_cleanup_required_values'].items()}
        required.update(identity); required.update(post); required['outline_task_id'] = str(task)
        for p in (cleanup, final):
            need(all(p.get(k) == val for k, val in required.items()), 'cleanup_or_final_identity')
            need(not any(k in p for k in ('outline_cleanup_failure', 'outline_failure_class', 'shortMsg')), 'cleanup_failure')
        need('outline_phase' not in final and 'outline_sequence' not in final and 'outline_elapsed_ns' not in final,
             'final_result_phase_contamination')
        snapshot = cleanup.get('outline_cleanup_snapshot_elapsed_ns', '')
        need(re.fullmatch('[1-9][0-9]*', snapshot) and final.get('outline_cleanup_snapshot_elapsed_ns') == snapshot,
             'cleanup_snapshot_missing_or_changed')
        need(elapsed[-2] <= int(snapshot) <= elapsed[-1], 'cleanup_snapshot_clock_order')
        need(set(helpers) == {'probe', 'launch', 'admit'}, 'helper_set')
        for mode in ('probe', 'launch'):
            receipt = helper_receipt(helpers[mode], mode, binding)
            need(receipt.get('bounds') == bounds and receipt.get('display') == 0
                 and receipt.get('windowing_mode') == 5 and receipt.get('target_package') == PACKAGE
                 and receipt.get('target_activity') == a['activity'], 'helper_launch_geometry')
            need(receipt.get('launched') is False if mode == 'probe' else
                 type(receipt.get('start_result')) is int and receipt['start_result'] == 0, 'helper_launch_terminal')
        receipt = helper_receipt(helpers['admit'], 'admit', binding)
        for k, val in dict(decision='proceed', task_id=task, fixture_sha256=binding['fixture_sha256'],
                           reference_sha256=binding['reference_sha256'], evidence_sha256=evidence,
                           admission_path=inode['outline_admission_path'], admission_sha256=admission_sha,
                           bytes=len(admission_bytes), fixture_uid=uid).items():
            need(type(receipt.get(k)) is type(val) and receipt[k] == val, 'helper_admission_identity')
        for k, source in [('parent_dev', 'outline_admission_parent_dev'), ('parent_ino', 'outline_admission_parent_ino'),
                          ('file_dev', 'outline_admission_dev'), ('file_ino', 'outline_admission_ino')]:
            need(type(receipt.get(k)) is int and str(receipt[k]) == inode[source], 'helper_inode_mismatch')
        junit = validate_stdout(io.BytesIO(''.join(junit_raw).encode()), terminal['exit_code'])
        result['junit'] = junit
        need(junit['passed'], 'five_junit_methods_not_passed')
        result.update(passed=True, phases=names, fixtures_started=8, fixtures_closed=8,
                      owned_close_requests=1, owned_activities=1, cleanup_unresolved=False,
                      owned_all_destroyed=True, primary_close_requested=True,
                      cleanup_snapshot_elapsed_ns=int(snapshot), admission_sha256=admission_sha,
                      fixtures_by_method=per_method,
                      whole_stream_through_final_terminal_and_eof=True)
    except (Hold, ValueError, KeyError, TypeError, UnicodeError) as error:
        result['reason'] = str(error) if isinstance(error, Hold) else type(error).__name__
    return result
