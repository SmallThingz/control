#!/usr/bin/env python3
"""Content-only AMS inventory parser; deliberately independent of transport.

Pure API after ordinary module import: parse_inventory(stdout: bytes) -> dict.
CLI: python3 -B parse-process-inventory.py --stdout PRIVATE_LOCAL_FILE
     [--output NEW_SUMMARY_JSON]

This reuses only check_stdout from the sibling validator, leaving its streaming
receipt schema unchanged. No receipt adaptation, CM calls, subprocess, network,
remote file access, stdin synthesis, or fake stream pages are implemented.

CONTENT_PARSED means the supplied bytes match the retained text-shape guards.
It does NOT prove that these are the entire original stdout. In particular,
zero listed entries is never converted here into ABSENT_AT_SAMPLE.

For a file capture, the root must separately bind the actual unfiltered command,
known successful terminal, actual stdout/stderr/exit files and their size/SHA,
and complete immutable-hash/offset file-read receipts to the local bytes. This
module does not validate or assert any of those predicates. Do not turn file-read
receipts into synthetic process_result streaming pages. An earlier lossy stream
remains inconclusive even if a later, distinct file capture becomes complete.

Outputs contain counts, hashes and fixed codes only, never raw lines/IDs/paths.
CLI exit0 means content parsed (whether entries are present or absent in supplied
bytes); exit2 means content/read failure. Neither authorizes a device action.
"""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import sys

sys.dont_write_bytecode = True
_spec = importlib.util.spec_from_file_location(
    '_retained_process_observation', Path(__file__).with_name('validate-process-observation.py'))
_shared = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_shared)


def parse_inventory(stdout):
    """Pure content inspection. Never certify command, transport or absence."""
    result = {
        'schema': 'control-process-inventory-content-v1',
        'status': 'CONTENT_INCONCLUSIVE',
        'content_shape_valid': False,
        'listed_entry_count': None,
        'listed_instrumentation_in_supplied_content': None,
        'inventory_absent': None,
        'capture_transport_validated': False,
        'command_and_terminal_validated': False,
        'stderr_validated': False,
        'safe_session_proven': False,
        'mutation_admitted': False,
        'limit': 'Content-only parse; completeness, provenance and live absence require separate actual evidence.'
    }
    if type(stdout) is not bytes:
        result['reason'] = 'stdout_type'
        return result
    result['stdout'] = {'bytes': len(stdout), 'sha256': hashlib.sha256(stdout).hexdigest()}
    try:
        content = _shared.check_stdout(stdout)
        result.update(status='CONTENT_PARSED', content_shape_valid=True,
                      listed_entry_count=content['listed_entry_count'],
                      listed_instrumentation_in_supplied_content=content['listed_entry_count'] > 0)
    except _shared.Invalid as exc:
        result['reason'] = str(exc)  # Fixed validator code, never raw data.
    except Exception:
        result['reason'] = 'content_parse_failed'
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--stdout', required=True)
    parser.add_argument('--output', help='Create a new summary only; never overwrite.')
    args = parser.parse_args()
    try:
        result = parse_inventory(_shared.read_stable(args.stdout))
    except Exception:
        result = parse_inventory(None)
        result['reason'] = 'input_read_failed'
    encoded = json.dumps(result, sort_keys=True, indent=2) + '\n'
    if args.output:
        try:
            fd = os.open(args.output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, 'w') as stream:
                stream.write(encoded)
                stream.flush()
                os.fsync(stream.fileno())
        except OSError:
            print('{"status":"CONTENT_INCONCLUSIVE","reason":"summary_write_failed"}')
            return 2
    else:
        print(encoded, end='')
    return 0 if result['status'] == 'CONTENT_PARSED' else 2


if __name__ == '__main__':
    raise SystemExit(main())
