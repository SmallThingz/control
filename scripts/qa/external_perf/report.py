#!/usr/bin/env python3
"""External normal-input FrameTimeline descriptions; never performance acceptance."""
import argparse
from collections import Counter, defaultdict
import hashlib
import json
import math
from pathlib import Path
import re

import extract
from extract import PROCESSOR_SHA256, integer, pin

BASELINE = 'eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79'
CANDIDATE = '903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f'
SOURCE = 'bd555487b3c746c65006b606fe1dab2ac7197977'
LIBRARY = 'a0e6cc74e6a5b16e4a4717e614d08aadab02ba88'
BASELINE_SOURCE = '058abc651e8f94963518fcfb81737105f26b9cac'
BASELINE_LIBRARY = '2ad480784da8e6a7724d1081d09b28a095fd9783'
PACKAGE = 'app.smallthingz.control.uiqa.cloud'
ACTUAL = 'android_actual_frame_timeline'
EXPECTED = 'android_expected_frame_timeline'
ROW_KEYS = set('seq event transition_id cycle direction status boottime host_monotonic_ns evidence detail'.split())
EVENTS = set('block_start guard dispatch ack visual settle failure block_end'.split())
GOOD_PRESENT = {'On-time Present', 'Late Present', 'Early Present'}
POLICY = 'external-frame-exact-token-v1'


def strict_json(text):
    def pairs(items):
        result = {}
        for k, v in items:
            if k in result:
                raise ValueError('Duplicate JSON key: ' + k)
            result[k] = v
        return result
    def constant(value):
        raise ValueError('Nonfinite JSON value: ' + value)
    return json.loads(text, object_pairs_hook=pairs, parse_constant=constant)


def bounds(value):
    if not isinstance(value, dict) or set(value) != {'lower_ns', 'upper_ns'}:
        raise ValueError('Missing/unsupported boottime interval')
    a, b = value['lower_ns'], value['upper_ns']
    if type(a) is not int or type(b) is not int or not 0 <= a <= b:
        raise ValueError('Invalid boottime interval')
    return a, b


def digest(value, length=64):
    return isinstance(value, str) and re.fullmatch('[0-9a-f]{' + str(length) + '}', value) is not None


class Findings:
    def __init__(self):
        self.items = []

    def add(self, code, **context):
        self.items.append(dict(code=code, **context))

    def require(self, condition, code, **context):
        if not condition:
            self.add(code, **context)
        return bool(condition)


def validate_ledger(manifest, rows, result, pins, findings):
    """Recompute completion from every row; do not repair a retained prefix."""
    f = findings
    f.require(manifest.get('schema') == 'control-external-navigation-ledger-v1', 'manifest_schema')
    identity = manifest.get('identity', {})
    arm = manifest.get('arm')
    f.require(arm in ('baseline', 'candidate'), 'arm')
    f.require(identity.get('apk_sha256') == (BASELINE if arm == 'baseline' else CANDIDATE), 'target_apk')
    if arm == 'candidate':
        f.require(identity.get('source_revision') == SOURCE and identity.get('library_revision') == LIBRARY, 'candidate_source')
    elif arm == 'baseline':
        f.require(identity.get('source_revision') == BASELINE_SOURCE and identity.get('library_revision') == BASELINE_LIBRARY, 'baseline_source')
    f.require(identity.get('package') == PACKAGE and identity.get('component') == PACKAGE + '/dev.aicore.app.phone.PhoneActivity', 'target_component')
    for key in ('activity', 'window', 'boot_id'):
        f.require(isinstance(identity.get(key), str) and bool(identity[key]), 'identity_field', field=key)
    for key in ('pid', 'uid', 'task'):
        f.require(type(identity.get(key)) is int and identity[key] > 0, 'identity_field', field=key)
    for key in ('source_revision', 'library_revision'):
        f.require(digest(identity.get(key), 40), 'identity_revision', field=key)
    for key in ('controller_sha256', 'profile_sha256', 'admission_sha256'):
        f.require(digest(manifest.get(key)), 'manifest_pin', field=key)
    for key in ('attempt_id', 'pair_id'):
        f.require(isinstance(manifest.get(key), str) and 0 < len(manifest[key]) <= 160, 'manifest_identifier', field=key)
    f.require(manifest.get('performance_acceptance') is False, 'manifest_acceptance')
    f.require(manifest.get('workload') == {'cycles': 100, 'transitions': 200, 'return_settle_ms': 250}, 'workload')
    geometry = manifest.get('geometry', {})
    f.require(geometry.get('rect') == [40, 300, 1040, 1900] and geometry.get('density_dpi') == 421
              and geometry.get('rotation') == 0 and geometry.get('display_id') == 0, 'geometry')
    for key in ('transport', 'caller', 'policy', 'visual'):
        f.require(isinstance(manifest.get(key), dict) and bool(manifest[key]), 'manifest_context', field=key)
    for state in ('home', 'settings'):
        visual = manifest.get('visual', {}).get(state, {})
        point = visual.get('tap', [])
        f.require(isinstance(point, list) and len(point) == 2 and all(type(v) is int for v in point)
                  and 40 <= point[0] < 1040 and 300 <= point[1] < 1900, 'tap_outside_window', state=state)
    f.require(result.get('schema') == 'control-external-navigation-result-v1', 'result_schema')
    for key in ('manifest', 'ledger'):
        f.require(result.get(key + '_sha256') == pins.get(key, {}).get('sha256'), 'result_binding', field=key)
    f.require(result.get('attempt_id') == manifest.get('attempt_id'), 'result_attempt')
    f.require(result.get('ledger_rows') == len(rows), 'result_row_count')
    f.require(result.get('status') == 'complete' and result.get('unknown_outcome') is False
              and result.get('errors') == [] and result.get('retry_allowed') is False
              and result.get('performance_acceptance') is False, 'controller_incomplete')
    states = [defaultdict(list) for _ in range(200)]
    starts, ends, dispatches, intervals = [], [], [], []
    last_host, last_upper, last_tid = -1, -1, -1
    for index, row in enumerate(rows):
        try:
            f.require(isinstance(row, dict) and set(row) == ROW_KEYS, 'ledger_fields', row=index)
            f.require(type(row.get('seq')) is int and row['seq'] == index, 'ledger_sequence', row=index)
            event, tid, detail = row.get('event'), row.get('transition_id'), row.get('detail')
            f.require(event in EVENTS, 'ledger_event', row=index)
            if not isinstance(detail, dict):
                raise ValueError('Detail must be object')
            host = row.get('host_monotonic_ns')
            f.require(type(host) is int and host >= last_host, 'host_order', row=index)
            if type(host) is int:
                last_host = host
            if event == 'dispatch' and row.get('boottime') is None:
                low = high = None  # Intent journal is not an input timestamp.
            else:
                low, high = bounds(row.get('boottime'))
                f.require(high >= last_upper, 'device_interval_order', row=index)
                last_upper = high
                intervals.append((index, low, high))
            f.require(isinstance(row.get('evidence'), list) and (event == 'dispatch' or bool(row['evidence'])), 'event_evidence_missing', row=index)
            want_status = 'unknown' if event == 'dispatch' else 'ok'
            f.require(row.get('status') == want_status, 'event_outcome', row=index)
            if event == 'failure':
                f.add('retained_failure', row=index, detail=detail)
            if event in ('block_start', 'block_end'):
                f.require(tid is None and row.get('cycle') is None and row.get('direction') is None, 'block_identity', row=index)
                (starts if event == 'block_start' else ends).append((index, low, high))
                continue
            if type(tid) is not int or not 0 <= tid < 200:
                raise ValueError('Invalid transition id')
            f.require(tid >= last_tid, 'transition_order', row=index)
            last_tid = tid
            f.require(row.get('cycle') == tid // 2 and row.get('direction') ==
                      ('settings_to_home' if tid % 2 else 'home_to_settings'), 'transition_identity', row=index)
            states[tid][event].append(row)
            if event == 'dispatch':
                dispatches.append(tid)
                argv = detail.get('argv', [])
                # Input's argv is six tokens; retain the coordinates, never execute it.
                f.require(isinstance(argv, list) and len(argv) == 6 and argv[:4] == ['/system/bin/input', '-d', '0', 'tap']
                          and all(type(v) is int or isinstance(v, str) and re.fullmatch(r'\d+', v) for v in argv[4:])
                          and detail.get('submission') == 'may_not_have_started', 'dispatch_contract', row=index)
                point = manifest.get('visual', {}).get('settings' if tid % 2 else 'home', {}).get('tap')
                f.require(isinstance(point, list) and len(point) == 2 and [str(v) for v in point] == [str(v) for v in argv[4:]], 'dispatch_point_binding', row=index)
            elif event == 'ack':
                f.require(detail.get('exit_code') == 0 and type(detail.get('exit_code')) is int
                          and detail.get('drained') is True, 'ack_not_drained', row=index)
            elif event == 'guard':
                f.require(detail.get('stage') in ('before', 'after'), 'guard_stage', row=index)
            elif event == 'visual':
                stage = detail.get('stage')
                destination = 'home' if tid % 2 else 'settings'
                expected_state = destination if stage == 'after' else ('settings' if tid % 2 else 'home')
                f.require(stage in ('before', 'after') and detail.get('state') == expected_state
                          and detail.get('matched') is True, 'visual_not_matched', row=index)
            elif event == 'settle':
                f.require(tid % 2 == 1 and detail.get('requested_ms') == 250
                          and type(detail.get('elapsed_host_ns')) is int and detail['elapsed_host_ns'] >= 250000000,
                          'settle_contract', row=index)
        except (ValueError, TypeError, KeyError) as error:
            f.add('invalid_ledger_row', row=index, error=str(error))
    f.require(dispatches == list(range(200)), 'dispatch_inventory', actual=dispatches)
    acked, completed = 0, 0
    transitions = []
    for tid, events in enumerate(states):
        reasons = []
        dispatch, ack = events['dispatch'], events['ack']
        if len(dispatch) != 1 or len(ack) != 1:
            reasons.append('dispatch_ack_cardinality')
        else:
            d, a = dispatch[0], ack[0]
            if not d['seq'] < a['seq']:
                reasons.append('dispatch_ack_order')
            if a['status'] == 'ok' and a['detail'].get('exit_code') == 0 and a['detail'].get('drained') is True:
                acked += 1
            else:
                reasons.append('ack_incomplete')
            for kind in ('guard', 'visual'):
                before = [r for r in events[kind] if r['detail'].get('stage') == 'before']
                after = [r for r in events[kind] if r['detail'].get('stage') == 'after']
                if not before or not after or any(not d['seq'] < r['seq'] < a['seq'] for r in before) or any(r['seq'] <= a['seq'] for r in after):
                    reasons.append(kind + '_order_or_missing')
            visuals = [r for r in events['visual'] if r['detail'].get('stage') == 'after']
            if not visuals or any(r['status'] != 'ok' or r['detail'].get('matched') is not True
                                  or r['detail'].get('state') != ('home' if tid % 2 else 'settings') for r in visuals):
                reasons.append('destination_not_confirmed')
            settles = events['settle']
            if tid % 2:
                if len(settles) != 1 or not visuals or settles[0]['seq'] <= max(r['seq'] for r in visuals):
                    reasons.append('settle_order_or_missing')
                elif settles[0]['status'] != 'ok' or settles[0]['detail'].get('requested_ms') != 250 or settles[0]['detail'].get('elapsed_host_ns', 0) < 250000000:
                    reasons.append('settle_incomplete')
            elif settles:
                reasons.append('unexpected_settle')
        if events['failure']:
            reasons.append('failure')
        if reasons:
            f.add('transition_incomplete', transition_id=tid, reasons=reasons)
        else:
            completed += 1
        transitions.append({'transition_id': tid, 'row_sequences': sorted(r['seq'] for group in events.values() for r in group),
                            'issues': reasons})
    f.require(result.get('transitions_acked') == acked == 200, 'ack_count', observed=acked)
    f.require(result.get('transitions_completed') == completed == 200, 'completed_count', observed=completed)
    block = None
    if f.require(len(starts) == len(ends) == 1, 'block_cardinality'):
        start, end = starts[0], ends[0]
        f.require(start[0] == 0 and end[0] == len(rows) - 1, 'block_order')
        block = {'start': {'lower_ns': start[1], 'upper_ns': start[2]},
                 'end': {'lower_ns': end[1], 'upper_ns': end[2]}}
        f.require(start[2] <= end[1] and all(start[1] <= a <= b <= end[2] for _, a, b in intervals), 'block_interval')
    return {'block': block, 'transitions_acked': acked, 'transitions_completed': completed, 'transitions': transitions}


def validate_context(extraction, manifest, capture, ownership, pins, block, f):
    identity = manifest.get('identity', {})
    f.require(extraction.get('schema') == 'control-external-frame-extraction-v1' and extraction.get('complete') is True
              and extraction.get('inputs_unchanged') is True and extraction.get('issues') == [], 'extraction_incomplete')
    f.require(extraction.get('processor', {}).get('sha256') == PROCESSOR_SHA256, 'processor_pin')
    f.require(capture.get('schema') == 'control-external-frame-capture-v2', 'capture_schema')
    f.require(ownership.get('schema') == 'control-external-frame-ownership-v1', 'ownership_schema')
    for name, document in (('capture', capture), ('ownership', ownership)):
        f.require(document.get('manifest_sha256') == pins.get('manifest', {}).get('sha256'), 'context_manifest', document=name)
        f.require(document.get('boot_id') == identity.get('boot_id') and bool(identity.get('boot_id')), 'boot_identity', document=name)
        f.require('machine_id' in document, 'machine_missing', document=name)
        f.require(document.get('errors') == [], 'context_errors', document=name)
        f.require(bool(document.get('evidence')), 'context_evidence', document=name)
    trace = extraction.get('trace', {})
    f.require(capture.get('trace', {}).get('sha256') == trace.get('sha256') == ownership.get('trace_sha256')
              and digest(trace.get('sha256')) and capture.get('trace', {}).get('bytes') == trace.get('bytes'), 'trace_binding')
    f.require(type(trace.get('bytes')) is int and trace['bytes'] > 0 and capture.get('truncated') is False, 'trace_truncation_or_empty')
    f.require('max_file_size_bytes' in capture and capture['max_file_size_bytes'] is None
              and 'file_limit_bytes' not in capture, 'capture_file_cap')
    f.require(type(capture.get('buffer_bytes')) is int and capture['buffer_bytes'] > 0, 'capture_buffer_allocation')
    for key in ('start_acknowledged', 'stop_acknowledged', 'flush_succeeded', 'producer_continuity_verified', 'natural_completion'):
        f.require(capture.get(key) is True, 'capture_incomplete', field=key)
    f.require('max_duration_ms' in capture and capture['max_duration_ms'] is None, 'capture_duration_cap')
    f.require(capture.get('trace_clock_id') == 6 and ownership.get('trace_clock_id') == 6, 'receipt_clock')
    f.require(capture.get('machine_id') == ownership.get('machine_id'), 'context_machine')
    clocks = [r for r in extraction.get('metadata', []) if r.get('name') == 'trace_time_clock_id']
    f.require(len(clocks) == 1 and integer(clocks[0].get('int_value')) == 6, 'trace_clock')
    f.require(ownership.get('identity') == identity, 'ownership_identity')
    for key in ('window_to_layer_verified', 'process_birth_verified', 'machine_verified', 'instrumentation_absent'):
        f.require(ownership.get(key) is True, 'ownership_assertion', field=key)
    layer = ownership.get('layer', {})
    f.require(isinstance(layer.get('name'), str) and bool(layer['name']) and isinstance(layer.get('generation'), str)
              and bool(layer['generation']) and bool(layer.get('evidence')), 'layer_binding')
    if block:
        low, high = block['start']['lower_ns'], block['end']['upper_ns']
        start, stop = bounds(capture.get('started_boottime')), bounds(capture.get('stopped_boottime'))
        valid = bounds(layer.get('valid_boottime'))
        f.require(start[1] <= low <= high <= stop[0], 'capture_coverage')
        f.require(valid[0] <= low <= high <= valid[1], 'layer_generation_coverage')
        tb = extraction.get('trace_bounds', [])
        f.require(len(tb) == 1 and integer(tb[0].get('start_ts')) <= low <= high <= integer(tb[0].get('end_ts')), 'trace_coverage')
    processes = extraction.get('process', [])
    for role in ('app_process', 'compositor_process'):
        selected = ownership.get(role, {})
        for key in ('upid', 'pid', 'uid', 'start_ts'):
            f.require(type(selected.get(key)) is int and selected[key] >= 0, 'process_field_type', role=role, field=key)
        for key in ('machine_id', 'end_ts'):
            f.require(key in selected and (selected[key] is None or type(selected[key]) is int and selected[key] >= 0), 'process_field_type', role=role, field=key)
        matches = [r for r in processes if integer(r.get('upid')) == selected.get('upid')]
        if not f.require(len(matches) == 1, 'process_cardinality', role=role):
            continue
        actual = matches[0]
        for key in ('upid', 'pid', 'uid', 'start_ts', 'end_ts', 'machine_id'):
            f.require(key in actual and key in selected and integer(actual[key]) == selected.get(key), 'process_identity', role=role, field=key)
        f.require(selected.get('machine_id') == ownership.get('machine_id'), 'process_machine', role=role)
        birth = selected.get('start_ts')
        f.require(type(birth) is int, 'process_birth_missing', role=role)
        if block and type(birth) is int:
            f.require(birth <= block['start']['lower_ns'] and (selected.get('end_ts') is None
                      or selected['end_ts'] >= block['end']['upper_ns']), 'process_lifetime', role=role)
        if role == 'app_process':
            f.require(selected.get('pid') == identity.get('pid') and selected.get('uid') == identity.get('uid'), 'app_pid_uid')
            bl, bh = bounds(identity.get('process_start_boottime_ns'))
            ticks, rate = identity.get('process_start_ticks'), identity.get('clock_ticks_per_second')
            f.require(type(ticks) is int and ticks >= 0 and type(rate) is int and rate > 0, 'birth_ticks')
            if type(ticks) is int and type(rate) is int and rate > 0:
                f.require(bl == ticks * 1000000000 // rate and bh == ((ticks + 1) * 1000000000 + rate - 1) // rate, 'birth_tick_interval')
            f.require(type(birth) is int and bl <= birth <= bh, 'app_birth')
    f.require(ownership.get('app_process', {}).get('upid') != ownership.get('compositor_process', {}).get('upid'), 'same_process_roles')
    stats = extraction.get('stats', [])
    suspicious = re.compile(r'error|loss|lost|drop|discard|overwrit|unpaired|failed|truncat|invalid|corrupt|parse', re.I)
    for row in stats:
        value = integer(row.get('value'))
        if value != 0 and (row.get('severity') in ('error', 'data_loss') or suspicious.search(row.get('name', ''))):
            f.add('trace_loss_or_error', stat=row)
    flush = [r for r in stats if r.get('name') == 'traced_final_flush_succeeded']
    f.require(bool(flush) and all(integer(r.get('value')) is not None and integer(r['value']) > 0 for r in flush), 'final_flush_evidence')


def membership(start, end, block):
    if block is None or start is None or end is None:
        return 'unknown'
    sl, su = bounds(block['start'])
    el, eu = bounds(block['end'])
    if end < sl or start > eu:
        return 'outside'
    if su <= start <= end <= el:
        return 'definite'
    return 'boundary_ambiguous'


def distribution(samples):
    values = sorted(s['overrun_ns'] for s in samples)
    if not values:
        return {'count': 0, 'min_ns': None, 'p50_ns': None, 'p95_ns': None, 'p99_ns': None, 'max_ns': None, 'positive_overrun_count': 0}
    return {'count': len(values), 'min_ns': values[0], 'max_ns': values[-1],
            **{'p' + str(p) + '_ns': values[math.ceil(len(values) * p / 100) - 1] for p in (50, 95, 99)},
            'positive_overrun_count': sum(v > 0 for v in values)}


def frames(extraction, ownership, block, f):
    """Exact joins only. Preserve every raw row and every group candidate."""
    args = defaultdict(list)
    for index, row in enumerate(extraction.get('args', [])):
        args[integer(row.get('arg_set_id'))].append((index, row))
    records = []
    ids = Counter(integer(r.get('id')) for r in extraction.get('events', []))
    for index, row in enumerate(extraction.get('events', [])):
        kind = row.get('track_type')
        if kind not in (ACTUAL, EXPECTED) and 'frame_timeline' not in str(kind):
            continue
        errors = []
        r = {'raw_index': index, 'row': row, 'args': [a for _, a in args[integer(row.get('arg_set_id'))]],
             'arg_indices': [i for i, _ in args[integer(row.get('arg_set_id'))]], 'issues': errors}
        try:
            r.update(id=integer(row.get('id')), upid=integer(row.get('track_upid')), ts=integer(row.get('ts')), dur=integer(row.get('dur')))
            if r['id'] is None or r['id'] < 0:
                errors.append('invalid_slice_id')
            if ids[r['id']] != 1:
                errors.append('duplicate_slice_id')
            if r['upid'] is None or (row.get('thread_upid') is not None and integer(row['thread_upid']) != r['upid']):
                errors.append('track_process_identity')
            if kind not in (ACTUAL, EXPECTED):
                errors.append('unknown_track_family')
            r['kind'] = 'actual' if kind == ACTUAL else 'expected' if kind == EXPECTED else 'unknown'
            r['end'] = r['ts'] + r['dur'] if r['ts'] is not None and r['dur'] is not None and r['dur'] >= 0 else None
            if r['end'] is None:
                errors.append('unfinished_or_invalid_slice')
            bykey = defaultdict(list)
            for a in r['args']:
                bykey[a.get('key')].append(a)
            for key, aa in bykey.items():
                if len(aa) != 1:
                    errors.append('duplicate_argument:' + str(key))
            def arg(key, numeric=False):
                aa = bykey.get(key, [])
                if len(aa) != 1:
                    return None
                a = aa[0]
                column = 'int_value' if numeric else 'string_value'
                if a.get('value_type') != ('int' if numeric else 'string') or a.get(column) is None or any(
                        a.get(c) is not None for c in ('int_value', 'string_value', 'real_value') if c != column):
                    errors.append('argument_type:' + key)
                    return None
                return integer(a[column]) if numeric else a[column]
            r['surface_token'] = arg('Surface frame token', True)
            r['display_token'] = arg('Display frame token', True)
            r['layer'] = arg('Layer name')
            r['present_type'] = arg('Present type')
            r['prediction_type'] = arg('Prediction type')
            r['shape'] = 'surface' if 'Surface frame token' in bykey else 'display'
            if r['display_token'] is None or r['display_token'] <= 0:
                errors.append('invalid_display_token')
            if r['shape'] == 'surface' and (r['surface_token'] is None or r['surface_token'] <= 0 or not r['layer']):
                errors.append('invalid_surface_identity')
            if r['shape'] == 'display' and 'Layer name' in bykey:
                errors.append('unexpected_display_layer')
            if r['kind'] == 'actual':
                if r['present_type'] not in GOOD_PRESENT:
                    errors.append('dropped_or_unknown_presentation')
                if r['prediction_type'] != 'Valid Prediction':
                    errors.append('invalid_or_expired_prediction')
            r['membership'] = membership(r['ts'], r['end'], block)
        except (ValueError, TypeError) as error:
            errors.append('invalid_row:' + str(error))
            r['membership'] = 'unknown'
        records.append(r)
    app = ownership.get('app_process', {}).get('upid')
    compositor = ownership.get('compositor_process', {}).get('upid')
    layer = ownership.get('layer', {}).get('name')
    surfaces, displays = defaultdict(list), defaultdict(list)
    unowned = []
    for r in records:
        if r.get('upid') == app and r.get('shape') == 'surface' and r.get('layer') == layer:
            surfaces[r.get('surface_token')].append(r)
        elif r.get('upid') == compositor and r.get('shape') == 'display':
            displays[r.get('display_token')].append(r)
        else:
            unowned.append(r['raw_index'])
            if r.get('upid') in (app, compositor) and r.get('membership') != 'outside':
                # Other explicit layers are retained but do not contaminate this exact layer's denominator.
                if r.get('upid') == app and r.get('shape') == 'surface' and r.get('layer') and r.get('layer') != layer and not r['issues']:
                    continue
                f.add('unresolved_owned_frame', raw_index=r['raw_index'], reasons=r['issues'])
            elif r.get('upid') is None and r.get('membership') != 'outside':
                f.add('unknown_frame_ownership', raw_index=r['raw_index'])
    joins, app_samples, display_samples, display_refs = [], [], [], defaultdict(list)
    def joined(group, endpoint, token):
        actual = [r for r in group if r.get('kind') == 'actual']
        expected = [r for r in group if r.get('kind') == 'expected']
        item = {'endpoint': endpoint, 'token': token, 'actual_indices': [r['raw_index'] for r in actual],
                'expected_indices': [r['raw_index'] for r in expected], 'issues': [], 'overrun_ns': None,
                'membership': 'outside' if group and all(r.get('membership') == 'outside' for r in group) else 'unknown'}
        for r in group:
            item['issues'].extend({'raw_index': r['raw_index'], 'reason': x} for x in r['issues'])
        if len(actual) != 1 or len(expected) != 1:
            item['issues'].append({'reason': 'join_cardinality', 'actual': len(actual), 'expected': len(expected)})
        else:
            a, e = actual[0], expected[0]
            if a.get('end') is not None and e.get('end') is not None:
                item['membership'] = membership(min(a['ts'], e['ts']), max(a['end'], e['end']), block)
                if not item['issues']:
                    item['overrun_ns'] = a['end'] - e['end']
                    item.update(actual_end_ns=a['end'], expected_end_ns=e['end'])
        if item['membership'] == 'boundary_ambiguous':
            item['issues'].append({'reason': 'boundary_ambiguous'})
        if item['membership'] != 'outside' and item['issues']:
            f.add('frame_join_incomplete', endpoint=endpoint, token=token, reasons=item['issues'])
        joins.append(item)
        return item, actual, expected
    for token, group in surfaces.items():
        item, actual, expected = joined(group, 'app_completion', token)
        item['join_key'] = [app, layer, token]
        item['actual_display_tokens'] = [r.get('display_token') for r in actual]
        item['expected_display_tokens'] = [r.get('display_token') for r in expected]
        if item['membership'] == 'definite' and not item['issues']:
            app_samples.append(item)
        # Record each actual relation, even duplicates/invalid rows. Never choose a favorable one.
        for r in actual:
            if r.get('membership') != 'outside':
                display_refs[r.get('display_token')].append({'surface_token': token, 'raw_index': r['raw_index']})
    for token, refs in display_refs.items():
        item, _, _ = joined(displays.get(token, []), 'display_presentation', token)
        item['join_key'] = [compositor, token]
        item['surface_references'] = refs
        if item['membership'] == 'definite' and not item['issues']:
            display_samples.append(item)
    f.require(bool(app_samples), 'no_complete_app_samples')
    f.require(bool(display_samples), 'no_complete_display_samples')
    return {'frame_rows': records, 'unowned_frame_indices': unowned, 'joins': joins,
            'unreferenced_display_indices': [r['raw_index'] for token, group in displays.items() if token not in display_refs for r in group],
            'app_completion': {'distribution': distribution(app_samples), 'samples': app_samples},
            'display_presentation': {'distribution': distribution(display_samples), 'samples': display_samples},
            'denominators': {'all_frame_rows': len(records), 'surface_groups': len(surfaces),
                             'referenced_display_tokens': len(display_refs), 'complete_app_samples': len(app_samples),
                             'complete_display_samples': len(display_samples)}}


def analyze(extraction, manifest, ledger, result, capture, ownership, pins, input_issues=()):
    f = Findings()
    f.items.extend(input_issues)
    out = {'schema': 'control-external-frame-report-v1', 'policy': POLICY, 'status': 'INCOMPLETE',
           'performance_acceptance': False, 'campaign_acceptance': False, 'cpu_confidence_satisfied': False,
           'app_causality': False, 'transition_frame_causality': False, 'input_pins': pins,
           'attempt_id': manifest.get('attempt_id'), 'pair_id': manifest.get('pair_id'), 'arm': manifest.get('arm'),
           'manifest': manifest, 'capture': capture, 'ownership': ownership, 'issues': f.items,
           'trust_boundary': 'Hash-bound external receipts assert capture/identity/window-layer facts; this reader checks consistency, not device truth.'}
    try:
        ledger_result = validate_ledger(manifest, ledger, result, pins, f)
        out['controller'] = ledger_result
        validate_context(extraction, manifest, capture, ownership, pins, ledger_result['block'], f)
        out['frames'] = frames(extraction, ownership, ledger_result['block'], f)
        out['trace_stats'] = extraction.get('stats', [])
    except (ValueError, TypeError, KeyError, AttributeError) as error:
        f.add('invalid_input', error=str(error))
    out['status'] = 'DESCRIPTIVE_COMPLETE' if not f.items else 'INCOMPLETE'
    return out


def checked_file(descriptor, base, relative=False):
    if not isinstance(descriptor, dict) or not {'path', 'sha256', 'bytes'} <= set(descriptor):
        raise ValueError('Incomplete file descriptor')
    p = Path(descriptor['path'])
    if relative and (p.is_absolute() or '..' in p.parts):
        raise ValueError('Evidence must be an in-attempt relative path')
    path = p if p.is_absolute() else base / p
    path = path.resolve()
    if relative and not path.is_relative_to(base.resolve()):
        raise ValueError('Evidence escaped attempt')
    actual = pin(path)
    if descriptor['sha256'] != actual['sha256'] or type(descriptor['bytes']) is not int or descriptor['bytes'] != actual['bytes']:
        raise ValueError('File hash/size mismatch: ' + str(path))
    return actual


def load_inputs(envelope_path):
    envelope_pin = pin(envelope_path)
    envelope = strict_json(Path(envelope_path).read_text())
    if envelope.get('schema') != 'control-external-frame-report-inputs-v1':
        raise ValueError('Unsupported inputs schema')
    base = Path(envelope_path).resolve().parent
    pins, documents, issues, observed = {'envelope': envelope_pin}, {}, [], []
    for name in ('manifest', 'ledger', 'result', 'capture', 'ownership', 'extraction'):
        descriptor = checked_file(envelope[name], base)
        pins[name] = descriptor
        observed.append(descriptor)
        raw = Path(descriptor['path']).read_text()
        if name == 'ledger':
            rows = []
            if not raw.endswith('\n'):
                issues.append({'code': 'partial_ledger_line'})
            for index, line in enumerate(raw.splitlines()):
                try:
                    rows.append(strict_json(line))
                except ValueError as error:
                    issues.append({'code': 'malformed_ledger_line', 'line': index, 'error': str(error)})
            documents[name] = rows
        else:
            documents[name] = strict_json(raw)
    for name, rows in (('ledger', documents['ledger']), ('capture', [documents['capture']]),
                       ('ownership', [documents['ownership'], documents['ownership'].get('layer', {})])):
        evidence_base = Path(pins[name]['path']).parent
        for row in rows:
            for evidence in row.get('evidence', []) if isinstance(row, dict) else []:
                try:
                    observed.append(checked_file(evidence, evidence_base, relative=True))
                except (ValueError, OSError) as error:
                    issues.append({'code': 'evidence_binding', 'document': name, 'error': str(error)})
    # Replay only the saved CSV decoding/SQL specification, never the processor.
    # This prevents a hand-edited extraction JSON from replacing original rows.
    raw = documents['extraction']
    try:
        if raw.get('extractor', {}).get('sha256') != pin(extract.__file__)['sha256']:
            raise ValueError('Extraction source differs from this query specification')
        receipts = raw.get('query_receipts', [])
        labels = [r['label'] for r in receipts]
        if len(labels) != len(set(labels)):
            raise ValueError('Duplicate query receipts')
        indexed = {r['label']: r for r in receipts}
        consumed = []
        query_base = Path(pins['extraction']['path']).parent
        def saved_query(label, sql, columns):
            receipt = indexed[label]
            consumed.append(label)
            expected_sql = extract.encoded_sql(sql, columns)
            if receipt.get('exit_code') != 0 or receipt.get('outcome') != 'terminal_observed':
                raise ValueError('Nonterminal or failed query: ' + label)
            argv = receipt.get('argv', [])
            if len(argv) != 4 or argv[1:3] != ['-Q', expected_sql] or argv[0] != raw.get('processor', {}).get('path') or argv[3] != raw.get('trace', {}).get('path'):
                raise ValueError('Query command mismatch: ' + label)
            for name in ('sql', 'stdout', 'stderr'):
                observed.append(checked_file(receipt[name], query_base))
            sql_path, stdout_path = observed[-3]['path'], observed[-2]['path']
            if Path(sql_path).read_text() != expected_sql + ';\n':
                raise ValueError('Saved SQL differs: ' + label)
            return extract.decode_csv(Path(stdout_path).read_text(), columns)
        replayed = extract.queries(saved_query)
        if set(consumed) != set(labels) or any(raw.get(k) != v for k, v in replayed.items()):
            raise ValueError('Extraction differs from saved query rows/labels')
    except (ValueError, OSError, KeyError, TypeError) as error:
        issues.append({'code': 'query_evidence_binding', 'error': str(error)})
    # Rehash the actual trace named by the capture, not a fabricated path alias.
    observed.append(checked_file(documents['capture']['trace'], Path(pins['capture']['path']).parent))
    return documents, pins, issues, observed


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--inputs', required=True)
    parser.add_argument('--output', required=True, help='New .tmp report file, never overwritten')
    a = parser.parse_args()
    output = Path(a.output).absolute()
    if '.tmp' not in output.parts or output.exists():
        parser.error('Use a new output under .tmp')
    try:
        docs, pins, issues, observed = load_inputs(a.inputs)
        out = analyze(docs['extraction'], docs['manifest'], docs['ledger'], docs['result'], docs['capture'], docs['ownership'], pins, issues)
        for descriptor in [pins['envelope']] + observed:
            if pin(descriptor['path']) != descriptor:
                out['issues'].append({'code': 'input_changed', 'path': descriptor['path']})
                out['status'] = 'INCOMPLETE'
        out['observed_evidence'] = observed
        out['reader'] = pin(__file__)
    except (ValueError, OSError, KeyError, TypeError) as error:
        out = {'schema': 'control-external-frame-report-v1', 'status': 'INCOMPLETE', 'performance_acceptance': False,
               'issues': [{'code': 'input_load_failure', 'error': str(error)}]}
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open('x') as f:
        json.dump(out, f, indent=2, allow_nan=False)
        f.write('\n')
    print(json.dumps({'report': pin(output), 'status': out['status'], 'performance_acceptance': False}))
    return 0 if out['status'] == 'DESCRIPTIVE_COMPLETE' else 2


if __name__ == '__main__':
    raise SystemExit(main())
