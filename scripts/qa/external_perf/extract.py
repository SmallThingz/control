#!/usr/bin/env python3
"""Read a pinned v49 trace into lossless, external-only query records."""
import argparse
import csv
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess

PROCESSOR_SHA256 = '6af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b'
SCHEMA = {
    'slice': ['id', 'ts', 'dur', 'track_id', 'name', 'arg_set_id'],
    '__intrinsic_track': ['id', 'type', 'name', 'upid', 'utid'],
    'thread': ['utid', 'upid'],
    'process': ['upid', 'pid', 'uid', 'name', 'start_ts', 'end_ts', 'machine_id'],
    'args': ['arg_set_id', 'key', 'int_value', 'string_value', 'real_value', 'value_type'],
    'stats': ['name', 'idx', 'severity', 'source', 'value'],
    'metadata': ['name', 'int_value', 'str_value'],
    'clock_snapshot': ['ts', 'clock_id', 'clock_name', 'clock_value', 'snapshot_id', 'machine_id'],
    'trace_bounds': ['start_ts', 'end_ts'],
}
EVENT_COLUMNS = ['id', 'ts', 'dur', 'name', 'arg_set_id', 'track_id',
                 'track_name', 'track_type', 'track_upid', 'thread_upid']


def pin(path):
    path = Path(path)
    before = path.stat()
    with path.open('rb') as f:
        digest = hashlib.file_digest(f, 'sha256').hexdigest()
    after = path.stat()
    fields = ('st_dev', 'st_ino', 'st_size', 'st_mtime_ns', 'st_ctime_ns')
    if any(getattr(before, k) != getattr(after, k) for k in fields):
        raise ValueError('Input changed during hashing: ' + str(path))
    return {'path': str(path.resolve()), 'bytes': after.st_size, 'sha256': digest}


def integer(value):
    if value is None:
        return None
    if isinstance(value, bool) or not re.fullmatch(r'-?\d+', str(value)):
        raise ValueError('Not an exact integer: ' + repr(value))
    return int(value)


def encoded_sql(sql, columns):
    # The v49 shell's CSV string quoting is insufficient for arbitrary names.
    # Hex TEXT preserves strings, NULL and int64 identifiers without floats.
    if any(not re.fullmatch(r'[A-Za-z_][A-Za-z_0-9]*', c) for c in columns):
        raise ValueError('Unsafe SQL column')
    projection = ','.join(
        f'''CASE WHEN q."{c}" IS NULL THEN NULL ELSE hex(CASE WHEN typeof(q."{c}") = 'real'
        THEN printf('%!.17g', q."{c}") ELSE CAST(q."{c}" AS TEXT) END) END AS "{c}"'''
        for c in columns)
    return f'SELECT {projection} FROM ({sql}) q'


def decode_csv(text, columns):
    rows = csv.DictReader(io.StringIO(text))
    if rows.fieldnames != columns:
        raise ValueError('Unexpected query columns')
    decoded = []
    for row in rows:
        if None in row or any(v is None for v in row.values()):
            raise ValueError('Malformed query row')
        decoded.append({k: None if v == '[NULL]' else bytes.fromhex(v).decode('utf-8')
                        for k, v in row.items()})
    return decoded


def queries(query):
    result = {'schema': 'control-external-frame-extraction-v1',
              'table_schema': {}, 'issues': [], 'events': [], 'args': []}
    for name, columns in SCHEMA.items():
        rows = query('schema_' + name,
                     f"SELECT name,type FROM pragma_table_info('{name}')", ['name', 'type'])
        result['table_schema'][name] = rows
        missing = sorted(set(columns) - {r['name'] for r in rows})
        if missing:
            result['issues'].append({'kind': 'unsupported_schema', 'table': name, 'missing': missing})
    for name in ('process', 'stats', 'metadata', 'clock_snapshot', 'trace_bounds'):
        columns = SCHEMA[name]
        if set(columns) <= {r['name'] for r in result['table_schema'][name]}:
            result[name] = query(name, 'SELECT ' + ','.join(columns) + ' FROM ' + name, columns)
        else:
            result[name] = []
    essential = ('slice', '__intrinsic_track', 'thread', 'args')
    if any(not set(SCHEMA[n]) <= {r['name'] for r in result['table_schema'][n]} for n in essential):
        return result
    # Keep every slice, including unknown tracks. No identity/time filtering,
    # row cap, DISTINCT, aggregation or favorable duplicate selection occurs here.
    sql = '''SELECT s.id,s.ts,s.dur,s.name,s.arg_set_id,s.track_id,
        t.name AS track_name,t.type AS track_type,t.upid AS track_upid,
        th.upid AS thread_upid FROM slice s
        LEFT JOIN __intrinsic_track t ON t.id=s.track_id
        LEFT JOIN thread th ON th.utid=t.utid'''
    result['events'] = query('all_slices', sql, EVENT_COLUMNS)
    columns = SCHEMA['args']
    result['args'] = query('slice_args', 'SELECT ' + ','.join(columns) +
                          ' FROM args WHERE arg_set_id IN (SELECT arg_set_id FROM slice)', columns)
    return result


class Processor:
    def __init__(self, binary, trace, output):
        self.binary, self.trace, self.output = Path(binary).resolve(), Path(trace).resolve(), Path(output)
        self.receipts = []

    def query(self, label, sql, columns):
        sql = encoded_sql(sql, columns)
        with (self.output / (label + '.sql')).open('x') as f:
            f.write(sql + ';\n')
        argv = [str(self.binary), '-Q', sql, str(self.trace)]
        receipt = {'label': label, 'argv': argv, 'exit_code': None, 'outcome': 'unknown'}
        receipt['sql'] = pin(self.output / (label + '.sql'))
        self.receipts.append(receipt)
        path = self.output / (label + '.dispatch.json')
        with path.open('x') as f:
            f.write(json.dumps(receipt, indent=2) + '\n')
        with (self.output / (label + '.csv')).open('xb') as out, \
             (self.output / (label + '.stderr')).open('xb') as err:
            proc = subprocess.run(argv, stdout=out, stderr=err,
                                  env=dict(os.environ, TMPDIR=str(self.output)))
        receipt.update(exit_code=proc.returncode, outcome='terminal_observed',
                       stdout=pin(self.output / (label + '.csv')),
                       stderr=pin(self.output / (label + '.stderr')))
        with (self.output / (label + '.result.json')).open('x') as f:
            f.write(json.dumps(receipt, indent=2) + '\n')
        if proc.returncode:
            raise ValueError('Query failed, raw output preserved: ' + label)
        return decode_csv((self.output / (label + '.csv')).read_text(), columns)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--processor', required=True)
    p.add_argument('--trace', required=True)
    p.add_argument('--trace-sha256', required=True)
    p.add_argument('--output', required=True, help='New directory under .tmp; never overwritten')
    a = p.parse_args()
    output = Path(a.output).absolute()
    if '.tmp' not in output.parts:
        p.error('Output must be an owned .tmp directory')
    output.mkdir(parents=True, exist_ok=False)
    report = {'schema': 'control-external-frame-extraction-v1', 'issues': [],
              'complete': False, 'performance_acceptance': False, 'extractor': pin(__file__)}
    runner = None
    try:
        binary, trace = pin(a.processor), pin(a.trace)
        report.update(processor=binary, trace=trace)
        if binary['sha256'] != PROCESSOR_SHA256 or trace['sha256'] != a.trace_sha256:
            raise ValueError('Pinned processor or trace hash mismatch')
        runner = Processor(a.processor, a.trace, output)
        data = queries(runner.query)
        report.update(data, query_receipts=runner.receipts)
        if pin(a.processor) != binary or pin(a.trace) != trace:
            raise ValueError('Input changed during extraction')
        report['complete'] = not report['issues']
        report['inputs_unchanged'] = True
    except Exception as error:
        report['issues'].append({'kind': 'extraction_failure', 'error': str(error)})
        if runner is not None:
            report['query_receipts'] = runner.receipts
    with (output / 'extraction.json').open('x') as f:
        json.dump(report, f, indent=2, allow_nan=False)
        f.write('\n')
    print(json.dumps({'extraction': pin(output / 'extraction.json'), 'complete': report['complete'],
                      'performance_acceptance': False}))
    return 0 if report['complete'] else 2


if __name__ == '__main__':
    raise SystemExit(main())
