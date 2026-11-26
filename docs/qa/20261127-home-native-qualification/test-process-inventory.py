#!/usr/bin/env python3
"""Focused synthetic API controls; no real dumps/receipts or device access."""
import hashlib
import importlib.util
import json
from pathlib import Path
import sys

sys.dont_write_bytecode = True
HERE = Path(__file__).resolve().parent
SOURCE = HERE / 'parse-process-inventory.py'
OLD = HERE / 'validate-process-observation.py'
OLD_SHA = 'd7169d8fa98a8cd69b219915e67b7a9e3aae6f75f260f803f5e9850619fceb9a'
spec = importlib.util.spec_from_file_location('inventory_content', SOURCE)
v = importlib.util.module_from_spec(spec)
spec.loader.exec_module(v)


def main():
    assert hashlib.sha256(OLD.read_bytes()).hexdigest() == OLD_SHA
    header = b'ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)\n'
    footer = b'  mForceBackgroundCheck=false\n'
    private = b'  synthetic=PRIVATE_CONTENT_SENTINEL\n'
    entry = (b'  Active instrumentation:\n'
             b'    Instrumentation #0: ActiveInstrumentation{abc {private.test/.Runner} 1 procs}\n')
    cases = [
        ('zero_entries_is_content_only', header + private + footer, True, 0),
        ('listed_entries_is_content_only', header + private + entry + footer, True, 1),
        ('finished_still_counted', header + entry.replace(b' 1 procs}', b' FINISHED 1 procs}') + footer, True, 1),
        ('missing_prefix_partial', private + footer, False, None),
        ('missing_tail_partial', header + private, False, None),
        ('denial', header + b'Permission Denial: PRIVATE_CONTENT_SENTINEL\n' + footer, False, None),
        ('timeout', header + b'DUMP TIMEOUT\n' + footer, False, None),
        ('oem_tail_unrecognized', header + footer + b'  mCastPid = 1\n', False, None),
        ('invalid_utf8', header + b'\xff\n' + footer, False, None),
        ('wrong_type', 'PRIVATE_CONTENT_SENTINEL', False, None),
        # A syntactically valid fragment cannot be distinguished from a full
        # capture by this API. It must STILL leave transport/absence unproved.
        ('syntactically_valid_unverified_fragment', header + footer, True, 0),
    ]
    records = []
    for name, raw, valid, count in cases:
        result = v.parse_inventory(raw)
        assert result['content_shape_valid'] is valid, name
        assert result['listed_entry_count'] == count, name
        assert result['inventory_absent'] is None, name
        assert result['capture_transport_validated'] is False, name
        assert result['command_and_terminal_validated'] is False, name
        assert result['stderr_validated'] is False, name
        assert result['safe_session_proven'] is False and result['mutation_admitted'] is False, name
        serialized = json.dumps(result)
        assert 'PRIVATE_CONTENT_SENTINEL' not in serialized and 'private.test' not in serialized, name
        assert 'ABSENT_AT_SAMPLE' not in serialized, name
        assert v.parse_inventory(raw) == result, name
        records.append(dict(name=name, passed=True, status=result['status']))
    assert hashlib.sha256(OLD.read_bytes()).hexdigest() == OLD_SHA
    report = dict(status='PASS_CONTENT_ONLY_SYNTHETIC_CONTROLS', count=len(records), cases=records,
                  parser_sha256=hashlib.sha256(SOURCE.read_bytes()).hexdigest(),
                  existing_validator_sha256=OLD_SHA, existing_validator_unchanged=True,
                  fake_stream_receipts_created=False, file_transport_validator_created=False,
                  provided_alternative='Pure parse_inventory(bytes) API independent of transport.',
                  actual_phone_or_capture_reads=0,
                  prior_loss={'source':'root user report, not newly verified',
                              'stdout_bytes':602588,'lost_before':537052,
                              'status':'INCONCLUSIVE_RETAINED_PARTIAL'},
                  file_capture_boundary='Root must validate actual command/terminal/file size+SHA and immutable-hash offset pages separately. No file receipt is converted to stream evidence.')
    with (HERE / 'parse-process-inventory-controls.json').open('x') as f:
        json.dump(report, f, indent=2); f.write('\n')
    print(json.dumps({'status':report['status'],'count':len(records)}))


if __name__ == '__main__':
    main()
