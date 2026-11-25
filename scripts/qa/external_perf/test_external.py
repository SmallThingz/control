"""Synthetic controls only. No device, trace, processor or network invocation."""
import contextlib
import copy
import csv
import io
import json
import os
from pathlib import Path
import socket
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

import extract as X
import report as R
import pair as P

ROOT = Path(os.environ.get('EXTERNAL_TEST_OUTPUT', '/dev/shm/control-external-parser-pascal-v1/.tmp/host-controls'))
ROOT.mkdir(parents=True, exist_ok=True)
RUN = Path(tempfile.mkdtemp(prefix='synthetic-', dir=ROOT))


def descriptor(path='evidence.txt'):
    return {'path': path, 'sha256': 'a' * 64, 'bytes': 4}


def fixture():
    identity = dict(package='app.smallthingz.control.uiqa.cloud', apk_sha256=R.CANDIDATE,
                    source_revision=R.SOURCE, library_revision=R.LIBRARY, boot_id='synthetic-boot',
                    uid=11519, pid=456, process_start_ticks=10, clock_ticks_per_second=100,
                    process_start_boottime_ns=dict(lower_ns=100000000, upper_ns=110000000),
                    task=78, activity='activity-token', window='window-token', component='app.smallthingz.control.uiqa.cloud/dev.aicore.app.phone.PhoneActivity')
    manifest = dict(schema='control-external-navigation-ledger-v1', attempt_id='synthetic-candidate', pair_id='synthetic-pair',
                    arm='candidate', controller_sha256='c' * 64, profile_sha256='d' * 64, admission_sha256='e' * 64,
                    identity=identity, transport=dict(serial='synthetic-usb', usb='3-2', transport_id=7),
                    caller=dict(host_uid=1000, device_uid=2000, user=0, sdk=36, selinux_context='synthetic'),
                    geometry=dict(rect=[40, 300, 1040, 1900], density_dpi=421, rotation=0, display_id=0, screenshot_size=[1080, 2400]),
                    workload=dict(cycles=100, transitions=200, return_settle_ms=250), policy=dict(retry_allowed=False),
                    visual=dict(home={'tap': [80, 400]}, settings={'tap': [80, 500]}), performance_acceptance=False)
    ledger = []
    now = 1000000000
    def row(event, tid, detail, elapsed=10000000):
        nonlocal now
        low = now
        now += elapsed
        ledger.append(dict(seq=len(ledger), event=event, transition_id=tid, cycle=None if tid is None else tid // 2,
                           direction=None if tid is None else ('settings_to_home' if tid % 2 else 'home_to_settings'),
                           status='unknown' if event == 'dispatch' else 'ok',
                           boottime=None if event == 'dispatch' else dict(lower_ns=low, upper_ns=now),
                           host_monotonic_ns=now + 900000000000, evidence=[] if event == 'dispatch' else [descriptor()], detail=detail))
    row('block_start', None, {})
    for tid in range(200):
        before = now
        row('dispatch', tid, dict(argv=['/system/bin/input', '-d', '0', 'tap', '80', '400' if not tid % 2 else '500'], submission='may_not_have_started'))
        row('guard', tid, dict(stage='before'))
        row('visual', tid, dict(stage='before', state='settings' if tid % 2 else 'home', matched=True))
        row('ack', tid, dict(exit_code=0, drained=True))
        ledger[-1]['boottime']['lower_ns'] = before  # Overlap is deliberate.
        row('guard', tid, dict(stage='after'))
        row('visual', tid, dict(stage='after', state='home' if tid % 2 else 'settings', matched=True))
        if tid % 2:
            row('settle', tid, dict(requested_ms=250, elapsed_host_ns=250000000), 250000000)
    row('block_end', None, dict(transitions_completed=200))
    pins = {'manifest': descriptor(), 'ledger': descriptor()}
    result = dict(schema='control-external-navigation-result-v1', attempt_id=manifest['attempt_id'],
                  manifest_sha256='a' * 64, ledger_sha256='a' * 64, ledger_rows=len(ledger), transitions_acked=200,
                  transitions_completed=200, status='complete', errors=[], unknown_outcome=False,
                  performance_acceptance=False, retry_allowed=False)
    trace = descriptor('trace.synthetic')
    capture = dict(schema='control-external-frame-capture-v2', manifest_sha256='a' * 64, trace=trace,
                   boot_id='synthetic-boot', machine_id=None, trace_clock_id=6,
                   started_boottime=dict(lower_ns=800000000, upper_ns=900000000),
                   stopped_boottime=dict(lower_ns=now+10000000, upper_ns=now+20000000),
                   start_acknowledged=True, stop_acknowledged=True, flush_succeeded=True, producer_continuity_verified=True,
                   natural_completion=True, truncated=False, max_file_size_bytes=None, buffer_bytes=16777216, max_duration_ms=None,
                   errors=[], evidence=[descriptor()])
    app = dict(upid=71, pid=456, uid=11519, start_ts=105000000, end_ts=None, machine_id=None)
    sf = dict(upid=72, pid=234, uid=1000, start_ts=20000000, end_ts=None, machine_id=None)
    ownership = dict(schema='control-external-frame-ownership-v1', manifest_sha256='a' * 64, trace_sha256='a' * 64,
                     boot_id='synthetic-boot', machine_id=None, trace_clock_id=6, identity=copy.deepcopy(identity),
                     app_process=app, compositor_process=sf,
                     layer=dict(name='Exact layer #77', generation='synthetic-generation',
                                valid_boottime=dict(lower_ns=900000000, upper_ns=now+10000000), evidence=[descriptor()]),
                     window_to_layer_verified=True, process_birth_verified=True, machine_verified=True,
                     instrumentation_absent=True, errors=[], evidence=[descriptor()])
    extraction = dict(schema='control-external-frame-extraction-v1', complete=True, inputs_unchanged=True, issues=[],
                      processor={'path': 'synthetic-v49', 'sha256': X.PROCESSOR_SHA256}, trace=trace, events=[], args=[],
                      process=[dict(app, name='app'), dict(sf, name='surfaceflinger')],
                      metadata=[dict(name='trace_time_clock_id', int_value='6', str_value=None)], clock_snapshot=[],
                      trace_bounds=[dict(start_ts='800000000', end_ts=str(now+20000000))],
                      stats=[dict(name='traced_final_flush_succeeded', idx=0, severity='info', source='trace', value='1')])
    add_frame(extraction, 1, R.EXPECTED, 71, 1100000000, 10000000, 100, 200, 'Exact layer #77')
    add_frame(extraction, 2, R.ACTUAL, 71, 1100000000, 20000000, 100, 201, 'Exact layer #77')
    add_frame(extraction, 3, R.EXPECTED, 72, 1115000000, 10000000, None, 201)
    add_frame(extraction, 4, R.ACTUAL, 72, 1115000000, 25000000, None, 201)
    return dict(extraction=extraction, manifest=manifest, ledger=ledger, result=result, capture=capture, ownership=ownership, pins=pins)


def add_frame(x, ident, family, upid, ts, dur, surface, display, layer=None):
    x['events'].append(dict(id=str(ident), ts=str(ts), dur=str(dur), track_type=family, track_id=str(ident),
                            track_name='frame', track_upid=str(upid), thread_upid=None, name=str(surface or display), arg_set_id=str(ident)))
    def arg(key, value):
        numeric = type(value) is int
        x['args'].append(dict(arg_set_id=str(ident), key=key, int_value=str(value) if numeric else None,
                              string_value=None if numeric else value, real_value=None, value_type='int' if numeric else 'string'))
    if surface is not None:
        arg('Surface frame token', surface)
        arg('Layer name', layer)
    arg('Display frame token', display)
    if family == R.ACTUAL:
        arg('Present type', 'Late Present')
        arg('Prediction type', 'Valid Prediction')


class Controls(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.network = patch.object(socket, 'socket', side_effect=AssertionError('network forbidden'))
        cls.network.start()

    @classmethod
    def tearDownClass(cls):
        cls.network.stop()

    def setUp(self):
        self.f = fixture()

    def analyze(self):
        return R.analyze(**self.f)

    def bad(self, code=None):
        out = self.analyze()
        self.assertEqual(out['status'], 'INCOMPLETE', out)
        self.assertFalse(out['performance_acceptance'])
        if code:
            self.assertIn(code, [i['code'] for i in out['issues']], out['issues'])
        return out

    def row(self, event, tid=0, stage=None):
        return next(r for r in self.f['ledger'] if r['event'] == event and r['transition_id'] == tid and (stage is None or r['detail'].get('stage') == stage))

    def test_complete_two_distinct_endpoints_and_no_acceptance(self):
        out = self.analyze()
        self.assertEqual(out['issues'], [])
        self.assertEqual(out['status'], 'DESCRIPTIVE_COMPLETE')
        self.assertEqual(out['frames']['app_completion']['distribution']['p95_ns'], 10000000)
        self.assertEqual(out['frames']['display_presentation']['distribution']['p95_ns'], 15000000)
        self.assertFalse(out['performance_acceptance'])
        self.assertFalse(out['cpu_confidence_satisfied'])
        self.assertFalse(out['transition_frame_causality'])
        join = out['frames']['joins'][0]
        self.assertEqual((join['expected_display_tokens'], join['actual_display_tokens']), ([200], [201]))

    def test_guard_visual_frames_not_trimmed(self):
        # A frame lies in a guard interval, not an input-to-visual interval.
        x = self.f['extraction']
        add_frame(x, 5, R.EXPECTED, 71, 1020000000, 1000000, 101, 202, 'Exact layer #77')
        add_frame(x, 6, R.ACTUAL, 71, 1020000000, 2000000, 101, 202, 'Exact layer #77')
        add_frame(x, 7, R.EXPECTED, 72, 1021000000, 1000000, None, 202)
        add_frame(x, 8, R.ACTUAL, 72, 1021000000, 2000000, None, 202)
        out = self.analyze()
        self.assertEqual(out['issues'], [])
        self.assertEqual(out['frames']['app_completion']['distribution']['count'], 2)

    def test_shared_display_counted_once_references_all_retained(self):
        x = self.f['extraction']
        add_frame(x, 5, R.EXPECTED, 71, 1101000000, 10000000, 101, 201, 'Exact layer #77')
        add_frame(x, 6, R.ACTUAL, 71, 1101000000, 15000000, 101, 201, 'Exact layer #77')
        out = self.analyze()
        self.assertEqual(out['issues'], [])
        self.assertEqual(out['frames']['app_completion']['distribution']['count'], 2)
        self.assertEqual(out['frames']['display_presentation']['distribution']['count'], 1)
        self.assertEqual(len(out['frames']['display_presentation']['samples'][0]['surface_references']), 2)

    def test_duplicate_expected_equal_not_favorable_dedup(self):
        add_frame(self.f['extraction'], 5, R.EXPECTED, 71, 1100000000, 10000000, 100, 200, 'Exact layer #77')
        out = self.bad('frame_join_incomplete')
        self.assertEqual(out['frames']['app_completion']['distribution']['count'], 0)
        self.assertEqual(out['frames']['joins'][0]['expected_indices'], [0, 4])

    def test_duplicate_display_actual_no_selection(self):
        add_frame(self.f['extraction'], 5, R.ACTUAL, 72, 1115000000, 1, None, 201)
        out = self.bad('frame_join_incomplete')
        self.assertEqual(out['frames']['display_presentation']['distribution']['count'], 0)

    def test_duplicate_slice_and_argument_retained(self):
        x = self.f['extraction']
        x['events'].append(copy.deepcopy(x['events'][1]))
        x['args'].append(copy.deepcopy(x['args'][0]))
        out = self.bad('frame_join_incomplete')
        self.assertEqual(len(out['frames']['frame_rows']), 5)
        self.assertTrue(any('duplicate_argument:Surface frame token' in r['issues'] for r in out['frames']['frame_rows']))

    def test_wrong_layer_expected_not_borrowed(self):
        self.f['extraction']['args'][1]['string_value'] = 'Other layer'
        out = self.bad('frame_join_incomplete')
        self.assertEqual(out['frames']['app_completion']['distribution']['count'], 0)

    def test_process_reuse_and_pid_not_identity(self):
        for kind in ('process_duplicate', 'birth_missing', 'birth_wrong', 'uid_wrong', 'machine_wrong'):
            with self.subTest(kind=kind):
                self.f = fixture()
                p = self.f['extraction']['process'][0]
                if kind == 'process_duplicate': self.f['extraction']['process'].append(copy.deepcopy(p))
                if kind == 'birth_missing': p['start_ts'] = None
                if kind == 'birth_wrong': p['start_ts'] = 200000000
                if kind == 'uid_wrong': p['uid'] = 999
                if kind == 'machine_wrong': p['machine_id'] = 2
                self.bad()

    def test_missing_display_dropped_unknown_prediction_and_unfinished(self):
        for kind in ('missing_display', 'dropped', 'unknown', 'expired', 'unfinished', 'real_token'):
            with self.subTest(kind=kind):
                self.f = fixture()
                x = self.f['extraction']
                if kind == 'missing_display': x['events'].pop()
                if kind == 'unfinished': x['events'][1]['dur'] = '-1'
                for a in x['args']:
                    if a['arg_set_id'] == '2':
                        if kind == 'dropped' and a['key'] == 'Present type': a['string_value'] = 'Dropped Frame'
                        if kind == 'unknown' and a['key'] == 'Present type': a['string_value'] = 'Unknown Present'
                        if kind == 'expired' and a['key'] == 'Prediction type': a['string_value'] = 'Expired Prediction'
                        if kind == 'real_token' and a['key'] == 'Surface frame token': a.update(int_value=None, real_value='100.0', value_type='real')
                self.bad()

    def test_clock_boot_generation_and_missing_machine(self):
        for kind in ('clock3', 'clock_duplicate', 'boot', 'machine_missing', 'generation', 'capture_gap'):
            with self.subTest(kind=kind):
                self.f = fixture()
                if kind == 'clock3': self.f['extraction']['metadata'][0]['int_value'] = '3'
                if kind == 'clock_duplicate': self.f['extraction']['metadata'] *= 2
                if kind == 'boot': self.f['capture']['boot_id'] = 'other'
                if kind == 'machine_missing': del self.f['ownership']['machine_id']
                if kind == 'generation': self.f['ownership']['layer']['valid_boottime']['upper_ns'] = 1100000000
                if kind == 'capture_gap': self.f['capture']['started_boottime']['upper_ns'] = 1100000000
                self.bad()

    def test_stats_info_parser_loss_and_final_flush(self):
        for kind in ('frame_timeline_event_parser_errors', 'traced_buf_bytes_overwritten', 'traced_final_flush_failed', 'missing_flush'):
            with self.subTest(kind=kind):
                self.f = fixture()
                if kind == 'missing_flush': self.f['extraction']['stats'] = []
                else: self.f['extraction']['stats'].append(dict(name=kind, idx=0, severity='info', source='trace', value=1))
                self.bad()

    def test_unbounded_file_size_retains_truncation_gate(self):
        self.f['extraction']['trace']['bytes'] = 16777216 * 9
        self.assertEqual(self.analyze()['issues'], [])
        self.f['capture']['truncated'] = True
        self.bad('trace_truncation_or_empty')

    def test_capture_v2_rejects_caps_and_missing_or_invalid_allocation(self):
        for kind in ('file_cap', 'duration_cap', 'missing_cap', 'legacy_field', 'old_schema', 'zero_buffer', 'bool_buffer', 'missing_buffer'):
            with self.subTest(kind=kind):
                self.f = fixture()
                c = self.f['capture']
                if kind == 'file_cap': c['max_file_size_bytes'] = 16777216
                if kind == 'duration_cap': c['max_duration_ms'] = 15000
                if kind == 'missing_cap': del c['max_file_size_bytes']
                if kind == 'legacy_field': c['file_limit_bytes'] = 16777216
                if kind == 'old_schema': c['schema'] = 'control-external-frame-capture-v1'
                if kind == 'zero_buffer': c['buffer_bytes'] = 0
                if kind == 'bool_buffer': c['buffer_bytes'] = True
                if kind == 'missing_buffer': del c['buffer_bytes']
                self.bad()

    def test_boundary_uncertainty_not_cropped(self):
        self.f['ledger'][0]['boottime']['upper_ns'] = 1105000000
        # Later rows' upper bounds precede this synthetic uncertain start too: also explicit.
        out = self.bad('frame_join_incomplete')
        self.assertEqual(out['frames']['joins'][0]['membership'], 'boundary_ambiguous')
        self.assertEqual(out['frames']['app_completion']['distribution']['count'], 0)

    def test_dispatch_writeahead_null_no_timestamp_fabrication(self):
        out = self.analyze()
        self.assertEqual(out['issues'], [])
        self.assertIsNone(self.row('dispatch')['boottime'])

    def test_duplicate_missing_out_of_order_dispatch(self):
        for kind in ('duplicate', 'missing', 'after_ack'):
            with self.subTest(kind=kind):
                self.f = fixture()
                row = self.row('dispatch')
                if kind == 'duplicate': self.f['ledger'].insert(2, copy.deepcopy(row))
                if kind == 'missing': self.f['ledger'].remove(row)
                if kind == 'after_ack': row['seq'] = self.row('ack')['seq'] + 1
                self.bad()

    def test_visual_ack_settle_failures_cannot_complete(self):
        for kind in ('ack_false', 'wrong_destination', 'visual_before_only', 'guard_after_missing', 'short_settle', 'null_ack'):
            with self.subTest(kind=kind):
                self.f = fixture()
                if kind == 'ack_false': self.row('ack')['detail']['drained'] = False
                if kind == 'wrong_destination': self.row('visual', stage='after')['detail']['state'] = 'home'
                if kind == 'visual_before_only': self.row('visual', stage='after')['detail']['stage'] = 'before'
                if kind == 'guard_after_missing': self.f['ledger'].remove(self.row('guard', stage='after'))
                if kind == 'short_settle': self.row('settle', 1)['detail']['elapsed_host_ns'] = 249999999
                if kind == 'null_ack': self.row('ack')['boottime'] = None
                self.bad()

    def test_failed_prefix_and_missing_end_never_repaired(self):
        self.f['ledger'] = self.f['ledger'][:5]
        self.f['result'].update(status='unknown', unknown_outcome=True, errors=['transport'], ledger_rows=5)
        out = self.bad('block_cardinality')
        self.assertIsNone(out['controller']['block'])

    def test_result_pins_counts_and_source_identity(self):
        for kind in ('pin', 'count', 'candidate', 'source', 'observer_instead_target'):
            with self.subTest(kind=kind):
                self.f = fixture()
                if kind == 'pin': self.f['result']['manifest_sha256'] = 'f' * 64
                if kind == 'count': self.f['result']['transitions_completed'] = 199
                if kind in ('candidate', 'observer_instead_target'): self.f['manifest']['identity']['apk_sha256'] = 'f' * 64
                if kind == 'source': self.f['manifest']['identity']['source_revision'] = 'f' * 40
                self.bad()

    def test_unknown_extra_layer_kept_not_in_denominator(self):
        x = self.f['extraction']
        add_frame(x, 5, R.EXPECTED, 71, 1100000000, 10000000, 444, 999, 'Other window')
        add_frame(x, 6, R.ACTUAL, 71, 1100000000, 20000000, 444, 999, 'Other window')
        out = self.analyze()
        self.assertEqual(out['issues'], [])
        self.assertEqual(out['frames']['unowned_frame_indices'], [4, 5])
        self.assertEqual(out['frames']['app_completion']['distribution']['count'], 1)

    def test_percentiles_do_not_remove_slow_outlier(self):
        samples = [{'overrun_ns': x} for x in [1] * 18 + [100, 1000]]
        self.assertEqual(R.distribution(samples)['p95_ns'], 100)
        self.assertEqual(R.distribution(samples)['p99_ns'], 1000)

    def test_strict_json_duplicate_and_nonfinite(self):
        for raw in ('{"x":1,"x":1}', '{"x":NaN}', '{"x":Infinity}'):
            with self.assertRaises(ValueError): R.strict_json(raw)

    def test_sqlite_extractor_preserves_int64_newline_duplicate_rows(self):
        db = sqlite3.connect(':memory:')
        for table, columns in X.SCHEMA.items():
            db.execute('CREATE TABLE ' + table + '(' + ','.join('"' + c + '"' for c in columns) + ')')
        db.execute('INSERT INTO __intrinsic_track VALUES(1,?, ?,71,NULL)', (R.ACTUAL, 'quoted"\ntrack'))
        big = 9223372036854775000
        for ident in (1, 2):
            db.execute('INSERT INTO slice VALUES(?,?,?,1,?,9)', (ident, big, -1, '"same\nname"'))
        for _ in range(2):
            db.execute('INSERT INTO args VALUES(9,?, ?,NULL,NULL,?)', ('Surface frame token', big, 'int'))
        labels = []
        def query(label, sql, columns):
            labels.append(label)
            cursor = db.execute(X.encoded_sql(sql, columns))
            out = io.StringIO()
            writer = csv.writer(out)
            writer.writerow([r[0] for r in cursor.description])
            writer.writerows([[v if v is not None else '[NULL]' for v in row] for row in cursor])
            return X.decode_csv(out.getvalue(), columns)
        out = X.queries(query)
        self.assertEqual(out['issues'], [])
        self.assertEqual(len(out['events']), 2)
        self.assertEqual(len(out['args']), 2)
        self.assertEqual(out['events'][0]['ts'], str(big))
        self.assertEqual(out['events'][0]['track_name'], 'quoted"\ntrack')
        self.assertEqual(out['args'][0]['int_value'], str(big))
        self.assertIn('stats', labels)
        db.close()

    def test_query_failure_dispatch_raw_preserved_no_retry(self):
        output = Path(tempfile.mkdtemp(prefix='failed-query-', dir=RUN))
        p = X.Processor('/synthetic/processor', '/synthetic/trace', output)
        def failure(*args, **kwargs):
            self.assertNotIn('timeout', kwargs)
            kwargs['stderr'].write(b'synthetic original failure\n')
            return type('Failed', (), {'returncode': 9})()
        with patch.object(X.subprocess, 'run', side_effect=failure) as call:
            with self.assertRaises(ValueError): p.query('failure', 'SELECT 1 AS x', ['x'])
            self.assertEqual(call.call_count, 1)
        self.assertEqual(json.loads((output/'failure.dispatch.json').read_text())['outcome'], 'unknown')
        self.assertEqual(json.loads((output/'failure.result.json').read_text())['exit_code'], 9)
        self.assertEqual((output/'failure.stderr').read_bytes(), b'synthetic original failure\n')

    def materialize(self):
        directory = Path(tempfile.mkdtemp(prefix='inputs-', dir=RUN))
        (directory/'evidence.txt').write_bytes(b'proof')
        (directory/'trace.synthetic').write_bytes(b'SYNTHETIC ONLY, NOT A PERFETTO TRACE')
        evidence = X.pin(directory/'evidence.txt'); evidence['path'] = 'evidence.txt'
        trace = X.pin(directory/'trace.synthetic'); trace['path'] = 'trace.synthetic'
        for r in self.f['ledger']:
            if r['evidence']: r['evidence'] = [evidence]
        self.f['capture']['evidence'] = [evidence]
        self.f['ownership']['evidence'] = [evidence]
        self.f['ownership']['layer']['evidence'] = [evidence]
        self.f['extraction']['trace'] = trace
        self.f['capture']['trace'] = trace
        self.f['ownership']['trace_sha256'] = trace['sha256']
        receipts = []
        def saved_query(label, sql, columns):
            if label.startswith('schema_'):
                rows = [{'name': c, 'type': ''} for c in X.SCHEMA[label[len('schema_'):]]]
            else:
                key = {'all_slices': 'events', 'slice_args': 'args'}.get(label, label)
                rows = self.f['extraction'][key]
            rows = [{c: None if row[c] is None else str(row[c]) for c in columns} for row in rows]
            sql = X.encoded_sql(sql, columns)
            sql_file = directory/(label + '.sql'); sql_file.write_text(sql + ';\n')
            csv_file = directory/(label + '.csv')
            with csv_file.open('w') as f:
                writer = csv.writer(f); writer.writerow(columns)
                writer.writerows([[row[c].encode().hex().upper() if row[c] is not None else '[NULL]' for c in columns] for row in rows])
            err_file = directory/(label + '.stderr'); err_file.write_bytes(b'')
            receipts.append(dict(label=label, argv=['synthetic-v49', '-Q', sql, 'trace.synthetic'],
                                 exit_code=0, outcome='terminal_observed', sql=X.pin(sql_file),
                                 stdout=X.pin(csv_file), stderr=X.pin(err_file)))
            return rows
        replay = X.queries(saved_query)
        self.f['extraction'].update(replay, extractor=X.pin(X.__file__), query_receipts=receipts)
        def write(name, value):
            file = directory/(name + '.json')
            file.write_text(json.dumps(value) + '\n')
            return X.pin(file)
        manifest = write('manifest', self.f['manifest'])
        ledger = directory/'ledger.jsonl'
        ledger.write_text(''.join(json.dumps(r) + '\n' for r in self.f['ledger']))
        self.f['result']['manifest_sha256'] = manifest['sha256']
        self.f['result']['ledger_sha256'] = X.pin(ledger)['sha256']
        self.f['capture']['manifest_sha256'] = manifest['sha256']
        self.f['ownership']['manifest_sha256'] = manifest['sha256']
        envelope = dict(schema='control-external-frame-report-inputs-v1', manifest=manifest, ledger=X.pin(ledger))
        for name in ('result', 'capture', 'ownership', 'extraction'): envelope[name] = write(name, self.f[name])
        path = directory/'inputs.json'
        path.write_text(json.dumps(envelope) + '\n')
        return directory, path, envelope

    def test_real_file_binding_cli_positive_then_no_overwrite(self):
        directory, path, _ = self.materialize()
        output = directory/'report.json'
        argv = ['report.py', '--inputs', str(path), '--output', str(output)]
        with patch('sys.argv', argv), contextlib.redirect_stdout(io.StringIO()), patch.object(X.subprocess, 'run', side_effect=AssertionError('no process')):
            self.assertEqual(R.main(), 0)
            with self.assertRaises(SystemExit): R.main()
        out = json.loads(output.read_text())
        self.assertFalse(out['performance_acceptance'])
        self.assertEqual(out['status'], 'DESCRIPTIVE_COMPLETE')

    def test_partial_jsonl_hash_bound_but_incomplete(self):
        directory, path, envelope = self.materialize()
        ledger = directory/'ledger.jsonl'
        ledger.write_bytes(ledger.read_bytes().rstrip(b'\n'))
        envelope['ledger'] = X.pin(ledger)
        path.write_text(json.dumps(envelope))
        docs, pins, issues, _ = R.load_inputs(path)
        out = R.analyze(**docs, pins=pins, input_issues=issues)
        self.assertEqual(out['status'], 'INCOMPLETE')
        self.assertIn('partial_ledger_line', [r['code'] for r in out['issues']])

    def test_evidence_escape_and_actual_hash_mismatch(self):
        directory, path, envelope = self.materialize()
        with self.assertRaises(ValueError): R.checked_file(descriptor('../outside'), directory, relative=True)
        (directory/'evidence.txt').write_bytes(b'changed')
        _, _, issues, _ = R.load_inputs(path)
        self.assertTrue(any(r['code'] == 'evidence_binding' for r in issues))

    def test_edited_extraction_cannot_replace_saved_query_evidence(self):
        directory, path, envelope = self.materialize()
        file = directory/'extraction.json'
        data = json.loads(file.read_text())
        data['events'][1]['dur'] = '1'
        file.write_text(json.dumps(data))
        envelope['extraction'] = X.pin(file)
        path.write_text(json.dumps(envelope))
        _, _, issues, _ = R.load_inputs(path)
        self.assertIn('query_evidence_binding', [r['code'] for r in issues])

    def test_float_args_text_uses_round_trip_precision(self):
        db = sqlite3.connect(':memory:')
        value = 0.12345678901234567
        raw = db.execute(X.encoded_sql('SELECT 0.12345678901234567 AS x', ['x'])).fetchone()[0]
        self.assertEqual(float(bytes.fromhex(raw).decode()), value)
        db.close()

    def pair_fixture(self):
        candidate = self.analyze()
        baseline = copy.deepcopy(candidate)
        baseline.update(arm='baseline', attempt_id='synthetic-baseline')
        baseline['manifest'].update(arm='baseline', attempt_id='synthetic-baseline')
        baseline['manifest']['identity'].update(apk_sha256=R.BASELINE, source_revision=R.BASELINE_SOURCE, library_revision=R.BASELINE_LIBRARY)
        baseline['controller']['block'] = dict(start=dict(lower_ns=1000000, upper_ns=2000000), end=dict(lower_ns=800000000, upper_ns=900000000))
        baseline['frames']['app_completion']['distribution']['p95_ns'] = 50000000
        for out in (baseline, candidate): out['reader'] = X.pin(R.__file__)
        return baseline, candidate

    def test_pair_descriptive_delta_no_acceptance(self):
        a, b = self.pair_fixture()
        out = P.compare(a, b)
        self.assertEqual(out['issues'], [])
        self.assertEqual(out['endpoints']['app_completion']['candidate_minus_baseline_ns']['p95_ns'], -40000000)
        self.assertFalse(out['performance_acceptance'])
        self.assertFalse(out['cpu_confidence_satisfied'])

    def test_pair_order_policy_partial_and_identity_rejected(self):
        for kind in ('order', 'policy', 'partial', 'target', 'reader'):
            with self.subTest(kind=kind):
                a, b = self.pair_fixture()
                if kind == 'order': a['controller']['block']['end']['upper_ns'] = 999999999999
                if kind == 'policy': a['manifest']['policy']['retry_allowed'] = True
                if kind == 'partial': b['status'] = 'INCOMPLETE'
                if kind == 'target': a['manifest']['identity']['apk_sha256'] = R.CANDIDATE
                if kind == 'reader': b['reader']['sha256'] = 'f' * 64
                out = P.compare(a, b)
                self.assertEqual(out['status'], 'INCOMPLETE')
                self.assertFalse(out['performance_acceptance'])

    def test_unsupported_query_schema_explicit_no_fallback(self):
        calls = []
        def query(label, sql, columns):
            calls.append(label)
            if label.startswith('schema_'):
                table = label[len('schema_'):]
                return [{'name': c, 'type': ''} for c in X.SCHEMA[table] if c != 'machine_id']
            return []
        out = X.queries(query)
        self.assertTrue(any(i['table'] == 'process' and 'machine_id' in i['missing'] for i in out['issues']))
        self.assertNotIn('process', calls)

    def test_missing_slice_id_bool_process_and_outside_tap(self):
        for kind in ('slice_id', 'process_bool', 'tap'):
            with self.subTest(kind=kind):
                self.f = fixture()
                if kind == 'slice_id': self.f['extraction']['events'][1]['id'] = None
                if kind == 'process_bool': self.f['ownership']['app_process']['upid'] = True
                if kind == 'tap': self.f['manifest']['visual']['home']['tap'] = [0, 0]
                self.bad()


if __name__ == '__main__':
    print('Synthetic retained output:', RUN)
    unittest.main(verbosity=2)
