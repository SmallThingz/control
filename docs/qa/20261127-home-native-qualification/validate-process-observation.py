#!/usr/bin/env python3
"""Validate retained CM child output only; no device, subprocess or network IO.

CLI: python3 -B validate-process-observation.py --stdout PRIVATE_RAW_FILE
     --receipt PRIVATE_RECEIPT_JSON [--output NEW_PUBLIC_SUMMARY_JSON]

Receipt shape (keep private: pages contain the original child output):
  {"schema":"control-process-observation-cm-v1",
   "request":{"executable":"/system/bin/dumpsys",
              "argv":["activity","processes"]},
   "pages":[PROCESS_RESULT_FROM_INITIAL_EXEC, ..., FINAL_EMPTY_PROCESS_RESULT]}

Each page is the actual process_result object, not its job wrapper. Preserve all
pages in delivery order, including the separate closed-empty final read. Do not
reconstruct missing pages or turn a refusal into this envelope. CM text is treated
as combined child output: separate stderr emptiness is NOT claimed. A separately
retained nonempty stderr, if any, is rejected via --stderr. No raw content, private
IDs, paths or exception messages are emitted. Only summaries/hashes leave inputs.

Exit: 0 ABSENT_AT_SAMPLE, 1 PRESENT_AT_SAMPLE, 2 INCONCLUSIVE. Absence is solely
the AMS list at this sample; never safe-session/ownership/install admission.
Import has no IO. validate(stdout, receipt, stderr=None) is a pure function.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat

SCHEMA = 'control-process-observation-cm-v1'
HEADER = 'ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)'
HEADING = '  Active instrumentation:'
FOOTER = re.compile(r'  mForceBackgroundCheck=(?:true|false)')
ENTRY = re.compile(r'    Instrumentation #([0-9]+): ActiveInstrumentation\{[0-9a-f]+ .+ [0-9]+ procs\}')
ERROR = re.compile(
    r'Permission (?:Denial|denied)|\bDUMP(?: SERVICE)? TIMEOUT\b|'
    r'FAILED BINDER TRANSACTION|Error dumping service|Can[\x27\u2019]t find service|'
    r'^\s*(?:\*+\s*)?(?:Error:|Unknown argument:|Bad activity command,|'
    r'(?:[\w.$]+\.)?(?:SecurityException|\w*Exception)(?::|\s|$)|'
    r'Exception occurred while dumping|/system/bin/(?:sh|printf):)',
    re.IGNORECASE | re.MULTILINE)
LIMIT = ('AMS inventory point sample only; no continuous inactivity, safe-session, '
         'ownership, lease, install or instrumentation-run admission.')


def sha(data):
    return hashlib.sha256(data).hexdigest()


class Invalid(Exception):
    pass


def need(ok, code):
    if not ok:
        raise Invalid(code)


def integer(value):
    # bool is an int subclass and is deliberately not accepted as a counter/code.
    return type(value) is int


def check_transport(raw, receipt):
    need(type(receipt) is dict and receipt.get('schema') == SCHEMA, 'receipt_schema')
    req = receipt.get('request')
    need(type(req) is dict and req.get('executable') == '/system/bin/dumpsys'
         and req.get('argv') == ['activity', 'processes'], 'exact_unfiltered_request')
    pages = receipt.get('pages')
    need(type(pages) is list and len(pages) >= 2, 'separate_eof_receipt_required')
    cursor = 0
    chunks = []
    runner = None
    uid = None
    closed_seen = False
    terminal_exit = None
    for index, p in enumerate(pages):
        need(type(p) is dict, 'page_type')
        need(p.get('type') == ('started' if index == 0 else 'read'), 'page_operation')
        need(type(p.get('runner_id')) is str and bool(p['runner_id']), 'runner_identity_type')
        need(integer(p.get('uid')) and p['uid'] >= 0, 'uid_type')
        if index == 0:
            runner, uid = p['runner_id'], p['uid']
        need(p['runner_id'] == runner and p['uid'] == uid, 'runner_identity_changed')
        for k in ('cursor', 'next_cursor', 'lost_before'):
            need(integer(p.get(k)) and p[k] >= 0, 'cursor_type')
        need(p['lost_before'] == 0, 'transport_loss')
        need(p['cursor'] == cursor, 'noncontiguous_capture')
        need(type(p.get('text')) is str, 'page_text_type')
        try:
            chunk = p['text'].encode('utf-8', errors='strict')
        except UnicodeError:
            raise Invalid('page_text_encoding') from None
        need(p['next_cursor'] == cursor + len(chunk), 'cursor_byte_length')
        need(type(p.get('running')) is bool and type(p.get('output_closed')) is bool,
             'terminal_boolean_type')
        need('signal' in p and p['signal'] is None, 'process_signal')
        need('input_error' in p and p['input_error'] is None, 'input_error')
        for k in ('accepted_seq', 'delivered_seq'):
            need(k in p and p[k] is None, 'input_acknowledgement_present')
        need('exit_code' in p, 'exit_code_missing')
        if p['running']:
            need(terminal_exit is None, 'running_after_terminal')
            need(p['exit_code'] is None and not p['output_closed'], 'running_result_conflict')
        else:
            need(integer(p['exit_code']) and p['exit_code'] == 0, 'process_exit')
            terminal_exit = p['exit_code']
        need(not (closed_seen and (p['running'] or not p['output_closed'] or chunk)),
             'output_after_closed')
        closed_seen = closed_seen or p['output_closed']
        chunks.append(chunk)
        cursor = p['next_cursor']
    final = pages[-1]
    need(final['type'] == 'read' and final['running'] is False
         and final['output_closed'] is True and final['text'] == ''
         and terminal_exit == 0, 'closed_empty_eof_required')
    need(b''.join(chunks) == raw and cursor == len(raw), 'raw_receipt_bytes_differ')
    return {'page_count': len(pages), 'capture_bytes': cursor, 'exit_code': 0,
            'closed_empty_eof': True, 'lost_before': 0,
            'stream_mode': 'cm_combined_child_text', 'separate_stderr_proven_empty': False}


def check_stdout(raw):
    try:
        text = raw.decode('utf-8', errors='strict')
    except UnicodeError:
        raise Invalid('stdout_not_utf8') from None
    # No newline/indent normalization: unknown prefixes and OEM suffixes hold.
    need(not any(ord(c) < 32 and c not in '\n\t' for c in text), 'stdout_control_character')
    need(not ERROR.search(text), 'diagnostic_in_capture')
    lines = text.split('\n')
    need(lines and lines[0] == HEADER, 'header_missing_or_prefix')
    need(sum('ACTIVITY MANAGER RUNNING PROCESSES' in x for x in lines) == 1,
         'header_duplicate_or_ambiguous')
    nonempty = [x for x in lines if x != '']
    need(len(nonempty) >= 2 and FOOTER.fullmatch(nonempty[-1]) is not None,
         'footer_missing_or_unknown_tail')
    need(sum('mForceBackgroundCheck=' in x for x in lines) == 1, 'footer_duplicate_or_ambiguous')
    heading_like = [i for i, x in enumerate(lines) if 'active instrumentation' in x.lower()]
    need(all(lines[i] == HEADING for i in heading_like) and len(heading_like) <= 1,
         'instrumentation_heading_unknown')
    matches = [(i, ENTRY.fullmatch(x)) for i, x in enumerate(lines) if 'Instrumentation #' in x]
    need(all(m is not None for _, m in matches), 'instrumentation_entry_unknown')
    if not heading_like:
        need(not matches and 'ActiveInstrumentation{' not in text, 'orphan_instrumentation_record')
        return {'status': 'ABSENT_AT_SAMPLE', 'listed_entry_count': 0}
    need(bool(matches), 'instrumentation_heading_without_entries')
    need(all(i > heading_like[0] for i, _ in matches), 'instrumentation_entry_before_heading')
    need(all(m[1] == str(n) for n, (_, m) in enumerate(matches)), 'instrumentation_indices')
    # FINISHED entries remain PRESENT. Never emit their component/arguments.
    return {'status': 'PRESENT_AT_SAMPLE', 'listed_entry_count': len(matches)}


def validate(stdout, receipt, stderr=None):
    result = {'schema': 'control-process-observation-validation-v1',
              'status': 'INCONCLUSIVE', 'inventory_absent': None,
              'safe_session_proven': False, 'mutation_admitted': False, 'limit': LIMIT,
              'provenance_limit': 'Validates supplied transcript consistency; does not authenticate tool receipts or establish current device identity.'}
    try:
        need(type(stdout) is bytes, 'stdout_type')
        result['stdout'] = {'bytes': len(stdout), 'sha256': sha(stdout)}
        need(stderr is None or type(stderr) is bytes, 'stderr_type')
        if stderr is not None:
            result['stderr'] = {'bytes': len(stderr), 'sha256': sha(stderr)}
            need(stderr == b'', 'stderr_nonempty')
        result['transport'] = check_transport(stdout, receipt)
        result['transport']['separate_stderr_proven_empty'] = stderr == b''
        result.update(check_stdout(stdout))
        result['inventory_absent'] = result['status'] == 'ABSENT_AT_SAMPLE'
        result['contract'] = 'AOSP android-16.0.0_r1 text process dump; OEM equivalence not inferred'
    except Invalid as exc:
        # Only fixed codes raised above, never the input or exception traceback.
        result['reason'] = str(exc)
    return result


def read_stable(path):
    with Path(path).open('rb') as f:
        before = os.fstat(f.fileno())
        need(stat.S_ISREG(before.st_mode), 'input_not_regular')
        data = f.read()
        after = os.fstat(f.fileno())
    ident = lambda s: (s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns, s.st_ctime_ns)
    need(ident(before) == ident(after) == ident(Path(path).stat()), 'input_changed')
    return data


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        need(key not in result, 'duplicate_json_key')
        result[key] = value
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--stdout', required=True)
    parser.add_argument('--receipt', required=True)
    parser.add_argument('--stderr')
    parser.add_argument('--output', help='Create only; never overwrite retained evidence.')
    args = parser.parse_args()
    try:
        receipt_bytes = read_stable(args.receipt)
        receipt = json.loads(receipt_bytes, object_pairs_hook=unique_object)
        result = validate(read_stable(args.stdout), receipt,
                          read_stable(args.stderr) if args.stderr else None)
        result['receipt'] = {'bytes': len(receipt_bytes), 'sha256': sha(receipt_bytes)}
    except Exception:
        result = {'schema': 'control-process-observation-validation-v1', 'status': 'INCONCLUSIVE',
                  'inventory_absent': None, 'reason': 'input_read_or_json_failed',
                  'safe_session_proven': False, 'mutation_admitted': False, 'limit': LIMIT}
    encoded = json.dumps(result, sort_keys=True, indent=2) + '\n'
    if args.output:
        try:
            fd = os.open(args.output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, 'w') as f:
                f.write(encoded)
                f.flush()
                os.fsync(f.fileno())
        except OSError:
            print('{"status":"INCONCLUSIVE","reason":"summary_write_failed"}')
            return 2
    else:
        print(encoded, end='')
    return {'ABSENT_AT_SAMPLE': 0, 'PRESENT_AT_SAMPLE': 1, 'INCONCLUSIVE': 2}[result['status']]


if __name__ == '__main__':
    raise SystemExit(main())
