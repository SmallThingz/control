#!/usr/bin/env python3
"""Focused synthetic controls only. Never reads a real dump or calls a device."""
import copy
import hashlib
import importlib.util
import json
from pathlib import Path
import sys

sys.dont_write_bytecode = True
HERE = Path(__file__).resolve().parent
SOURCE = HERE / 'validate-process-observation.py'
spec = importlib.util.spec_from_file_location('observation_validator', SOURCE)
v = importlib.util.module_from_spec(spec)
spec.loader.exec_module(v)


def page(text, cursor, *, first=False, running=False, closed=True):
    return dict(type='started' if first else 'read', text=text, cursor=cursor,
                next_cursor=cursor + len(text.encode('utf-8')), lost_before=0,
                runner_id='synthetic-runner', uid=2000, running=running,
                output_closed=closed, exit_code=None if running else 0,
                signal=None, input_error=None, accepted_seq=None, delivered_seq=None)


def receipt(raw):
    text = raw.decode('utf-8')
    return dict(schema=v.SCHEMA, request=dict(executable='/system/bin/dumpsys',
                argv=['activity', 'processes']),
                pages=[page(text, 0, first=True), page('', len(raw))])


def main():
    absent = (v.HEADER + '\n  Synthetic section:\n    opaque=PRIVATE_SENTINEL_7b2f\n'
              '  mForceBackgroundCheck=false\n').encode()
    present = (v.HEADER + '\n  Active instrumentation:\n'
               '    Instrumentation #0: ActiveInstrumentation{abcd {private.test/.Runner} 1 procs}\n'
               '      mClass=ComponentInfo{private.test/.Runner} mFinished=false\n'
               '      mArguments=PRIVATE_SENTINEL_7b2f\n'
               '  mForceBackgroundCheck=false\n').encode()
    records = []

    def check(name, raw=absent, envelope=None, expected='INCONCLUSIVE', stderr=None):
        if envelope is None:
            envelope = receipt(raw)
        before = copy.deepcopy(envelope)
        result = v.validate(raw, envelope, stderr)
        assert result['status'] == expected, (name, result['status'], result.get('reason'))
        assert result['inventory_absent'] is (True if expected == 'ABSENT_AT_SAMPLE'
                                               else False if expected == 'PRESENT_AT_SAMPLE' else None), name
        assert not result['safe_session_proven'] and not result['mutation_admitted'], name
        assert envelope == before, name + ': input mutated'
        output = json.dumps(result)
        assert 'PRIVATE_SENTINEL' not in output and 'private.test' not in output, name
        assert 'synthetic-runner' not in output, name
        records.append(dict(name=name, expected=expected, actual=result['status'], passed=True))

    check('complete_absence', expected='ABSENT_AT_SAMPLE')
    check('separate_empty_stderr', expected='ABSENT_AT_SAMPLE', stderr=b'')
    check('complete_presence', present, expected='PRESENT_AT_SAMPLE')
    check('finished_entry_is_still_present', present.replace(b' 1 procs}', b' FINISHED 1 procs}')
          .replace(b'mFinished=false', b'mFinished=true'), expected='PRESENT_AT_SAMPLE')
    check('utf8_cursor_counts_bytes', absent.replace(b'opaque=', 'opaque=\u03bb'.encode()),
          expected='ABSENT_AT_SAMPLE')
    text = absent.decode()
    r = receipt(absent)
    cut = len(v.HEADER) + 1
    r['pages'] = [page(text[:cut], 0, first=True, running=True, closed=False),
                  page(text[cut:], cut), page('', len(absent))]
    check('multiple_pages_terminal_then_empty_eof', envelope=r, expected='ABSENT_AT_SAMPLE')
    for name, raw in [
        ('empty', b''), ('header_only', (v.HEADER + '\n').encode()),
        ('wrong_header', absent.replace(b'RUNNING', b'STOPPED')),
        ('prefix_rejected', b'[dump_debug] unknown\n' + absent),
        ('duplicate_header', (v.HEADER + '\n').encode() + absent),
        ('footer_removed', absent.replace(b'  mForceBackgroundCheck=false\n', b'')),
        ('footer_wrong_type', absent.replace(b'=false\n', b'=0\n')),
        ('footer_duplicate', absent + b'  mForceBackgroundCheck=false\n'),
        ('unknown_oem_tail', absent + b'  mCastPid = 1\n'),
        ('footer_followed_by_content', absent + b'other\n'),
        ('nul', absent.replace(b'opaque=', b'opaque=\x00')),
        ('carriage_return', absent.replace(b'\n', b'\r\n')),
        ('heading_without_entry', absent.replace(b'  Synthetic section:', b'  Active instrumentation:')),
        ('heading_wrong_indent', present.replace(b'  Active instrumentation:', b' Active instrumentation:')),
        ('orphan_entry', present.replace(b'  Active instrumentation:\n', b'')),
        ('entry_index_gap', present.replace(b'Instrumentation #0', b'Instrumentation #1')),
        ('entry_index_unbounded', present.replace(b'Instrumentation #0', b'Instrumentation #' + b'9' * 5000)),
        ('entry_bad_type', present.replace(b' 1 procs}', b' true procs}')),
    ]:
        check(name, raw)
    for n, diagnostic in enumerate([
        'Permission Denial: blocked', 'Permission denied', 'DUMP TIMEOUT',
        '*** SERVICE activity DUMP TIMEOUT EXPIRED ***', 'DUMP SERVICE TIMEOUT',
        'Error: invalid', 'Unknown argument: invalid', 'Bad activity command, invalid',
        'Error dumping service', "Can't find service: activity", 'FAILED BINDER TRANSACTION',
        'java.lang.SecurityException: denied', 'Exception occurred while dumping:',
        '/system/bin/printf: Argument list too long', '/system/bin/sh: failure',
    ]):
        check('diagnostic_' + str(n), absent.replace(b'  Synthetic section:', diagnostic.encode()))
    check('nonempty_separate_stderr', stderr=b'PRIVATE_SENTINEL_7b2f')
    for field, value in [('exit_code', False), ('exit_code', 1), ('exit_code', None),
                         ('running', 0), ('output_closed', 1), ('lost_before', False),
                         ('lost_before', 1), ('cursor', False), ('cursor', 1),
                         ('next_cursor', True), ('uid', True), ('uid', '2000'),
                         ('signal', 15), ('input_error', 'private'),
                         ('accepted_seq', 0), ('delivered_seq', 0), ('type', 'write'),
                         ('runner_id', 'other')]:
        r = receipt(absent)
        r['pages'][-1][field] = value
        check('receipt_' + field + '_' + str(value), envelope=r)
    for field in ('signal', 'input_error', 'accepted_seq', 'delivered_seq', 'exit_code'):
        r = receipt(absent); del r['pages'][-1][field]
        check('missing_' + field, envelope=r)
    r = receipt(absent); r['pages'] = r['pages'][:1]
    check('missing_separate_eof', envelope=r)
    r = receipt(absent); r['pages'][-1]['output_closed'] = False
    check('open_final_page', envelope=r)
    r = receipt(absent); r['pages'][-1] = page('x', len(absent))
    check('nonempty_final_page', envelope=r)
    r = receipt(absent); r['pages'][0]['text'] = r['pages'][0]['text'].replace('7b2f', '7b2e')
    check('same_length_receipt_content_mismatch', envelope=r)
    r = receipt(absent); r['request']['argv'].append('private.test')
    check('package_filter_not_unfiltered', envelope=r)
    r = receipt(absent); r['request']['executable'] = '/system/bin/sh'
    check('different_executable', envelope=r)
    check('wrong_receipt_type', envelope=[])
    check('wrong_raw_type', raw='private', envelope=receipt(absent))
    # Malformed UTF-8 cannot agree with valid CM text; it must never pass.
    check('invalid_utf8', raw=absent + b'\xff', envelope=receipt(absent))
    r = receipt(absent); r['pages'][0]['text'] = '\ud800'
    check('invalid_page_unicode', envelope=r)
    r = receipt(absent); r['pages'][0]['output_closed'] = False
    r['pages'].insert(1, page('', len(absent), running=True, closed=False))
    check('running_after_terminal', envelope=r)
    duplicate_rejected = False
    try:
        json.loads('{"x":0,"x":1}', object_pairs_hook=v.unique_object)
    except v.Invalid:
        duplicate_rejected = True
    assert duplicate_rejected
    records.append(dict(name='duplicate_json_key_rejected', expected=True, actual=True, passed=True))
    result = dict(status='PASS_SYNTHETIC_CONTROLS', count=len(records), cases=records,
                  validator_sha256=hashlib.sha256(SOURCE.read_bytes()).hexdigest(),
                  real_dump_read=False, device_calls=0, builds=0,
                  invocation=['python3', '-B', str(SOURCE), '--stdout', 'PRIVATE_RAW_FILE',
                              '--receipt', 'PRIVATE_RECEIPT_JSON', '--output', 'NEW_SUMMARY_JSON'],
                  receipt_contract='See validator module docstring; actual process_result pages, not reconstructed evidence.',
                  limits='Synthetic controls verify validator behavior, not a live observation or native CM admission.')
    out = HERE / 'validate-process-observation-controls-final.json'
    with out.open('x') as f:
        json.dump(result, f, indent=2); f.write('\n')
    print(json.dumps({'status': result['status'], 'count': result['count']}))


if __name__ == '__main__':
    main()
