#!/usr/bin/env python3
"""Bounded offline v49 query reader. Diagnostic candidates only; never a pass."""
import argparse
from collections import Counter, defaultdict
import csv
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess

HERE = Path(__file__).resolve().parent
LIMIT = 20000
HWUI = re.compile(r'^frameTimelineInfo\(frameNumber=(\d+), vsyncId=(-?\d+)(?:, inputEventId=0x[0-9a-fA-F]+)?\)$')
SCHEMA = {
    'slice': ['id', 'ts', 'dur', 'track_id', 'name', 'arg_set_id'],
    '__intrinsic_track': ['id', 'type', 'name', 'upid', 'utid'],
    'thread': ['utid', 'upid'],
    'process': ['upid', 'pid', 'name', 'start_ts'],
    'args': ['arg_set_id', 'key', 'int_value', 'string_value'],
    'stats': ['name', 'idx', 'severity', 'source', 'value'],
    'clock_snapshot': ['ts', 'clock_id', 'clock_value'],
    'trace_bounds': ['start_ts', 'end_ts'],
    'metadata': ['name', 'int_value', 'str_value'],
}


def sha(path):
    h = hashlib.sha256()
    with Path(path).open('rb') as f:
        for b in iter(lambda: f.read(1048576), b''):
            h.update(b)
    return h.hexdigest()


def read(path):
    return json.loads(Path(path).read_text())


def pin(path):
    return {'path': str(Path(path).resolve()), 'bytes': Path(path).stat().st_size, 'sha256': sha(path)}


def integer(value):
    if value is None:
        return None
    if isinstance(value, bool) or not re.fullmatch(r'-?\d+', str(value)):
        raise ValueError('Noninteger identifier/timestamp: ' + str(value))
    return int(value)


def checked(spec):
    if not isinstance(spec, dict) or not isinstance(spec.get('path'), str) or not re.fullmatch(r'[0-9a-f]{64}', str(spec.get('sha256'))):
        raise ValueError('Actual input path/SHA256 binding is pending')
    p = Path(spec['path'])
    if not p.is_file() or p.is_symlink() or sha(p) != spec['sha256']:
        raise ValueError('Input binding mismatch: ' + str(p))
    return p


def encoded_sql(sql, columns):
    # v49 shell CSV does not escape arbitrary quotes inside strings. Encode every
    # value as hex TEXT, retaining SQL NULL separately; IDs never pass via float.
    if not all(re.fullmatch(r'[a-zA-Z_][a-zA-Z_0-9]*', c) for c in columns):
        raise ValueError('Unsafe SQL identifier')
    projection = ','.join(f'CASE WHEN q."{c}" IS NULL THEN NULL ELSE hex(CAST(q."{c}" AS TEXT)) END AS "{c}"' for c in columns)
    return f'SELECT {projection} FROM ({sql}) q LIMIT {LIMIT + 1}'


def decode_csv(text, columns):
    reader = csv.DictReader(io.StringIO(text))
    if reader.fieldnames != columns:
        raise ValueError('Unexpected query headers')
    rows = []
    for row in reader:
        if None in row or any(v is None for v in row.values()):
            raise ValueError('Malformed query CSV')
        rows.append({k: None if v == '[NULL]' else bytes.fromhex(v).decode('utf-8') for k, v in row.items()})
    if len(rows) > LIMIT:
        raise ValueError('Query row cap reached; retained output is incomplete')
    return rows


class Processor:
    def __init__(self, binary, trace, out):
        self.binary, self.trace, self.out = binary, trace, out
        self.queries = []

    def query(self, label, sql, columns):
        query = encoded_sql(sql, columns)
        (self.out / (label + '.sql')).write_text(query + ';\n')
        cmd = [str(self.binary), '-Q', query, str(self.trace)]
        env = dict(os.environ, TMPDIR=str(self.out))
        attempt = {'label': label, 'exit_code': None, 'outcome': 'unknown', 'output_read': 'not_completed'}
        self.queries.append(attempt)
        receipt = self.out / (label + '.outcome.json')
        receipt.write_text(json.dumps(attempt, indent=2) + '\n')
        try:
            with (self.out / (label + '.csv')).open('xb') as stdout, (self.out / (label + '.stderr')).open('xb') as stderr:
                result = subprocess.run(cmd, stdout=stdout, stderr=stderr, env=env)
            attempt.update(exit_code=result.returncode, outcome='terminal_observed')
            if result.returncode:
                raise ValueError('Query failed; raw stdout/stderr retained: ' + label)
            rows = decode_csv((self.out / (label + '.csv')).read_text(), columns)
            attempt['output_read'] = 'complete'
            return rows
        except Exception as error:
            attempt['error'] = type(error).__name__ + ': ' + str(error)
            raise
        finally:
            receipt.write_text(json.dumps(attempt, indent=2) + '\n')


def extract(query):
    result = {'schema': {}, 'issues': [], 'events': [], 'args': []}
    for name, required in SCHEMA.items():
        rows = query('schema_' + name, f"SELECT name,type FROM pragma_table_info('{name}')", ['name', 'type'])
        result['schema'][name] = rows
        missing = sorted(set(required) - {r['name'] for r in rows})
        if missing:
            result['issues'].append('schema unavailable: ' + name + ' ' + ','.join(missing))
    for name in ('stats', 'clock_snapshot', 'trace_bounds', 'metadata', 'process'):
        required = SCHEMA[name]
        if set(required) <= {r['name'] for r in result['schema'][name]}:
            result[name] = query(name, 'SELECT ' + ','.join(required) + ' FROM ' + name, required)
        else:
            result[name] = []
    essential = ('slice', '__intrinsic_track', 'thread', 'args')
    if any(not set(SCHEMA[n]) <= {r['name'] for r in result['schema'][n]} for n in essential):
        return result
    # Types and arg keys are from the pinned v49 importer, not guessed legacy views.
    event_sql = '''SELECT s.id,s.ts,s.dur,s.name,s.arg_set_id,s.track_id,
        t.name AS track_name,t.type AS track_type,COALESCE(t.upid,th.upid) AS upid
        FROM slice s JOIN __intrinsic_track t ON t.id=s.track_id
        LEFT JOIN thread th ON th.utid=t.utid
        WHERE s.name GLOB 'frameTimelineInfo*' OR t.type IN
        ('android_actual_frame_timeline','android_expected_frame_timeline','graphics_frame_event')'''
    columns = ['id', 'ts', 'dur', 'name', 'arg_set_id', 'track_id', 'track_name', 'track_type', 'upid']
    result['events'] = query('events', event_sql, columns)
    arg_sql = f'''SELECT a.arg_set_id,a.key,a.int_value,a.string_value FROM args a
        WHERE a.arg_set_id IN (SELECT arg_set_id FROM ({event_sql}))'''
    result['args'] = query('event_args', arg_sql, SCHEMA['args'])
    return result


def correlate(records, summary, trace, selection, capture, trace_bytes):
    issues = list(trace['issues'])
    headers = [r for r in records if r.get('type') == 'header']
    frames = [(i, r) for i, r in enumerate(records, 1) if r.get('type') == 'frame']
    if len(headers) != 1 or headers[0].get('clock') != 'System.nanoTime':
        issues.append('missing/unsupported recorder header clock')
    header = headers[0] if len(headers) == 1 else {}
    identity_ok = len(headers) == 1 and header.get('clock') == 'System.nanoTime'
    for key in ('pid', 'uid', 'process_start_uptime_ms', 'process_start_elapsed_ms'):
        if selection.get(key) is None or selection[key] != header.get(key):
            issues.append('unbound process identity: ' + key)
            identity_ok = False
    if not selection.get('ownership_evidence_verified'):
        issues.append('owned window/layer/process-birth mapping unverified')
    upid = selection.get('upid')
    process_rows = [r for r in trace['process'] if integer(r['upid']) == upid]
    if len(process_rows) != 1 or integer(process_rows[0]['pid']) != header.get('pid'):
        issues.append('trace process identity missing/mismatched')
        identity_ok = False
    if len(process_rows) == 1 and (process_rows[0]['start_ts'] is None or selection.get('trace_process_start_ns') is None
                                   or integer(process_rows[0]['start_ts']) != selection['trace_process_start_ns']):
        issues.append('trace process birth absent/mismatched; external birth evidence requires review')
        identity_ok = False
    if capture.get('errors') or capture.get('trace_detach_acknowledged') is not True:
        issues.append('trace start/error evidence incomplete')
    if capture.get('session_end_state') not in ('stopped_owned_session', 'not_reattachable', 'not_reattachable_at_stop'):
        issues.append('trace closure unknown')
    if trace_bytes >= 16777216:
        issues.append('trace file reached configured 16MiB cap')
    counters = summary.get('counts', {})
    if not counters:
        issues.append('recorder summary counters absent')
    if summary.get('local_recorder_complete') is not True:
        issues.append('recorder completion not established; original failure retained')
    for key in ('pid', 'uid', 'process_start_uptime_ms', 'process_start_elapsed_ms'):
        if summary.get(key) != header.get(key):
            issues.append('recorder summary identity differs from header: ' + key)
            identity_ok = False
    if summary.get('errors'):
        issues.append('recorder summary errors retained')
    if any(integer(v) > 0 for k, v in counters.items() if any(s in k for s in ('lost', 'dropped', 'error'))):
        issues.append('recorder reports loss/error; strict failure retained')
    if any(r.get('dropped_since_last_callback', 0) > 0 for _, r in frames):
        issues.append('callback dropped-report count positive')
    nonzero_stats = [r for r in trace['stats'] if integer(r['value']) not in (None, 0)]
    suspicious = [r for r in nonzero_stats if r['severity'] in ('error', 'data_loss') or
                  re.search(r'loss|lost|discard|overrun|overwritten|failed|parse_error', r['name'])]
    if suspicious:
        issues.append('trace loss/error/configuration risk stats require review')
    if not any(r['name'] == 'traced_final_flush_succeeded' and integer(r['value']) > 0 for r in trace['stats']):
        issues.append('successful final flush not evidenced; detach/expiry is insufficient')
    # Nonempty rows prove producer observation, not complete startup or continuity.
    issues.append('producer startup/continuity requires review of retained metadata, stats and receipt')
    clocks = [r for r in trace['clock_snapshot'] if integer(r['clock_id']) == 3]
    offsets = {integer(r['ts']) - integer(r['clock_value']) for r in clocks}
    offset = next(iter(offsets)) if len(offsets) == 1 and len(clocks) >= 2 else None
    if offset is None:
        issues.append('monotonic-to-trace mapping missing/changing; no guessed offset')
    args = defaultdict(lambda: defaultdict(list))
    for row in trace['args']:
        args[row['arg_set_id']][row['key']].append(row['int_value'] if row['int_value'] is not None else row['string_value'])
    events = []
    for row in trace['events']:
        event = dict(row, arguments=dict(args[row['arg_set_id']]))
        match = HWUI.fullmatch(row['name'] or '')
        if match:
            event.update(frame_number=int(match[1]), vsync_id=int(match[2]), family='hwui')
        else:
            event['family'] = row['track_type']
        events.append(event)
    families = defaultdict(list)
    for event in events:
        families[event['family']].append(event)
    coverage = {k: {'rows': len(v), 'first_ts': min(integer(x['ts']) for x in v),
                    'last_ts': max(integer(x['ts']) for x in v)} for k, v in families.items()}
    for family in ('hwui', 'android_actual_frame_timeline', 'android_expected_frame_timeline', 'graphics_frame_event'):
        if not families[family]:
            issues.append('producer evidence absent: ' + family)
    def values(event, key):
        return event['arguments'].get(key, [])
    selected = [(i, f) for i, f in frames if f.get('window_id') == selection.get('window_id')]
    repeats = Counter((f.get('window_id'), f['metrics'].get('vsync_id')) for _, f in selected)
    rows = []
    bounds = trace['trace_bounds']
    for index, frame in selected:
        metric = frame['metrics'];token = metric.get('vsync_id');stamp = metric.get('intended_vsync_ns')
        reasons = []
        valid_time = (offset is not None and type(stamp) is int and
                      min(integer(c['clock_value']) for c in clocks) <= stamp <= max(integer(c['clock_value']) for c in clocks)
                      and len(bounds) == 1 and integer(bounds[0]['start_ts']) <= stamp + offset <= integer(bounds[0]['end_ts']))
        if not valid_time:reasons.append('no bracketed clock/trace overlap')
        valid_token = type(token) is int and token > 0
        if not valid_token:reasons.append('missing/nonpositive timeline ID')
        owned = identity_ok and selection.get('ownership_evidence_verified') and upid is not None and bool(selection.get('layer_name'))
        if not owned:reasons.append('owned process/layer mapping missing')
        hw = [e for e in families['hwui'] if valid_time and owned and valid_token
              and e['vsync_id'] == token and integer(e['upid']) == upid]
        sf = [e for e in families['android_actual_frame_timeline'] if valid_time and owned and valid_token
              and integer(e['upid']) == upid and str(token) in values(e, 'Surface frame token')
              and selection['layer_name'] in values(e, 'Layer name')]
        expected = [e for e in families['android_expected_frame_timeline'] if valid_time and owned and valid_token
                    and integer(e['upid']) == upid and str(token) in values(e, 'Surface frame token')
                    and selection['layer_name'] in values(e, 'Layer name')]
        graphics = [e for e in families['graphics_frame_event'] if owned and selection['layer_name'] in values(e, 'layer_name')
                    and any(str(h['frame_number']) in values(e, 'frame_number') for h in hw)]
        display_tokens = [v for e in sf for v in values(e, 'Display frame token')]
        display = [e for e in families['android_actual_frame_timeline'] if not values(e, 'Surface frame token')
                   and any(v in display_tokens for v in values(e, 'Display frame token'))]
        if repeats[(frame.get('window_id'), token)] > 1:reasons.append('repeated callback timeline ID preserved')
        if not hw or not sf or not graphics or not display:reasons.append('missing HWUI/SF/buffer/display candidate')
        if len(hw) != 1 or len(sf) != 1:reasons.append('missing or one-to-many correlation; no selection/deduplication')
        if len({e['track_id'] for e in graphics}) > 1:reasons.append('multiple buffer tracks; phases/generations require review')
        if any(len(v) > 1 for e in hw + sf + graphics + display + expected for v in e['arguments'].values()):
            reasons.append('multiple values for an argument key retained')
        if any(integer(e['dur']) < 0 for e in hw + sf + graphics + display):reasons.append('incomplete trace slice retained')
        rows.append(dict(record_line=index, callback=frame, hwui_candidates=hw, sf_surface_candidates=sf,
                         sf_expected_candidates=expected, graphics_candidates=graphics, sf_display_candidates=display, issues=reasons,
                         classification='inconclusive; public callback has no native buffer identity'))
    if not selected:issues.append('no callbacks for selected owned window')
    if not any(not any('overlap' in reason for reason in row['issues']) for row in rows):
        issues.append('no qualified callback/trace overlap')
    return dict(status='INCONCLUSIVE_DIAGNOSTIC_CANDIDATES', classification='inconclusive',
                campaign_acceptance=False, performance_pass=False, issues=issues,
                producer_observation=coverage, nonzero_stats=nonzero_stats, suspicious_stats=suspicious,
                recorder_summary=summary, trace_bounds=bounds,
                observed_clock_offset_ns=offset, raw_callback_count=len(frames), selected_callback_count=len(rows),
                repeated_timeline_groups=sum(n > 1 for n in repeats.values()), correlations=rows,
                limits=['No deduplication, deadline choice, nearest-time matching or gate relaxation.',
                        'Layer names and native frame numbers are not globally unique; ownership/generation must be reviewed.',
                        'SF tokens, graphics buffer tracks and callback records remain distinct identities.'])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--inputs', required=True, help='Actual input bindings JSON; see inputs.pending.json')
    parser.add_argument('--output', required=True, help='New directory strictly below this analysis directory')
    opts = parser.parse_args();spec = read(opts.inputs)
    out = Path(opts.output).absolute()
    if not out.is_relative_to(HERE) or out == HERE or out.exists() or any(p.is_symlink() for p in (out, *out.parents)):
        raise ValueError('Output must be new and owned, without symlinks')
    os.umask(0o077);out.mkdir(parents=True, mode=0o700)
    report = {'status': 'INCONCLUSIVE', 'performance_pass': False, 'campaign_acceptance': False}
    runner = None
    try:
        required = ('processor', 'trace', 'records', 'summary', 'capture_receipt', 'ownership_evidence')
        paths = {k: checked(spec[k]) for k in required}
        with paths['processor'].open('rb') as f:
            if f.read(4) != b'\x7fELF':raise ValueError('Existing ELF processor required; download wrappers are not executed')
        version = subprocess.run([str(paths['processor']), '--version'], capture_output=True, text=True)
        (out/'processor-version.txt').write_text(version.stdout + version.stderr)
        if version.returncode or not re.search(r'\bv49\.0\b', version.stdout + version.stderr):
            raise ValueError('Processor version differs from reviewed v49.0 profile')
        runner = Processor(paths['processor'], paths['trace'], out)
        trace = extract(runner.query)
        (out/'extracted.json').write_text(json.dumps(trace, indent=2)+'\n')
        records = [json.loads(line) for line in paths['records'].read_text().splitlines()]
        ownership = read(paths['ownership_evidence'])
        owner_ok = (ownership.get('status') == 'root_reviewed' and
                    ownership.get('trace_sha256') == spec['trace']['sha256'] and
                    ownership.get('records_sha256') == spec['records']['sha256'] and
                    ownership.get('selection') == spec['selection'])
        selection = dict(spec['selection'], ownership_evidence_verified=owner_ok)
        capture = read(paths['capture_receipt'])
        trace_binding = capture.get('files', {}).get(paths['trace'].name, {})
        if trace_binding.get('sha256') != spec['trace']['sha256'] or trace_binding.get('bytes') != paths['trace'].stat().st_size:
            raise ValueError('Capture receipt does not bind the exact trace bytes')
        report = correlate(records, read(paths['summary']), trace, selection, capture, paths['trace'].stat().st_size)
        report['ownership_boundary'] = 'Hash-bound external mapping supplied by root; its semantic validity is not inferred from matching names.'
        report['inputs'] = {k: pin(v) for k, v in paths.items()}
        for k in required:checked(spec[k])
    except Exception as error:
        report.update(status='INCONCLUSIVE', error=type(error).__name__+': '+str(error))
    report['queries'] = runner.queries if runner else []
    report['reader'] = pin(__file__)
    (out/'report.json').write_text(json.dumps(report,indent=2)+'\n')
    print(json.dumps({'status': report['status'], 'report': pin(out/'report.json'), 'performance_pass': False}))
    return 2


if __name__ == '__main__':
    raise SystemExit(main())
