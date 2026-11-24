#!/usr/bin/env python3
"""Synthetic v49 SQL/profile fixtures, not a real capture or processor test."""
import copy
import csv
import io
import ast
import json
from pathlib import Path
import sqlite3
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import analyze as a


class Fixture:
    def __init__(self):
        self.db = sqlite3.connect(':memory:')
        integers = {'id', 'ts', 'dur', 'track_id', 'arg_set_id', 'upid', 'utid', 'pid', 'start_ts',
                    'int_value', 'idx', 'value', 'clock_id', 'clock_value', 'start_ts', 'end_ts'}
        for table, columns in a.SCHEMA.items():
            fields = ','.join(f'"{c}" {"INTEGER" if c in integers else "TEXT"}' for c in columns)
            self.db.execute(f'CREATE TABLE "{table}" ({fields})')
        self.put('process', upid=10, pid=42, name='synthetic.qa', start_ts=1)
        self.put('thread', utid=20, upid=10)
        self.put('trace_bounds', start_ts=1000, end_ts=2000)
        self.put('clock_snapshot', ts=1000, clock_id=3, clock_value=100)
        self.put('clock_snapshot', ts=2000, clock_id=3, clock_value=1100)
        self.put('stats', name='traced_final_flush_succeeded', idx=None, severity='info', source='trace', value=1)
        self.event(1, 'thread_execution', 'frameTimelineInfo(frameNumber=8, vsyncId=17, inputEventId=0x0)', 10, {})
        self.event(2, 'android_actual_frame_timeline', '17', 10,
                   {'Surface frame token': 17, 'Display frame token': 29, 'Layer name': 'owned-layer'})
        self.event(3, 'graphics_frame_event', 'Queue', None, {'frame_number': 8, 'layer_name': 'owned-layer'})
        self.event(4, 'android_actual_frame_timeline', '29', 11, {'Display frame token': 29})
        self.event(5, 'android_expected_frame_timeline', '17', 10,
                   {'Surface frame token': 17, 'Display frame token': 29, 'Layer name': 'owned-layer'})
        self.records = [dict(type='header', clock='System.nanoTime', pid=42, uid=123,
                             process_start_uptime_ms=1, process_start_elapsed_ms=2)]
        self.records += [dict(type='frame', window_id=7, at_ns=600, dropped_since_last_callback=0,
                              metrics=dict(vsync_id=17, intended_vsync_ns=500, deadline_ns=d)) for d in (11, 22)]
        self.summary = dict(self.records[0], local_recorder_complete=True, counts={'frames_received': 2, 'errors': 0})
        self.selection = dict(pid=42, uid=123, process_start_uptime_ms=1, process_start_elapsed_ms=2,
                              upid=10, trace_process_start_ns=1, window_id=7, layer_name='owned-layer',
                              ownership_evidence_verified=True)
        self.capture = dict(errors=[], trace_detach_acknowledged=True, session_end_state='not_reattachable')
        self.bytes = 4096

    def put(self, table, **values):
        columns = list(values)
        self.db.execute(f'INSERT INTO "{table}" ({",".join(columns)}) VALUES ({",".join("?" for _ in columns)})', list(values.values()))

    def event(self, id, family, name, upid, args):
        self.put('__intrinsic_track', id=id, type=family, name=f'synthetic-{id}',
                 upid=None if family == 'thread_execution' else upid, utid=20 if family == 'thread_execution' else None)
        self.put('slice', id=id, ts=1400, dur=10, track_id=id, name=name, arg_set_id=id)
        for k, v in args.items():
            self.put('args', arg_set_id=id, key=k, int_value=v if type(v) is int else None,
                     string_value=v if type(v) is str else None)

    def query(self, label, sql, columns):
        result = self.db.execute(a.encoded_sql(sql, columns))
        stream = io.StringIO();writer = csv.writer(stream)
        writer.writerow([r[0] for r in result.description])
        writer.writerows(['[NULL]' if x is None else x for x in row] for row in result)
        return a.decode_csv(stream.getvalue(), columns)

    def report(self):
        return a.correlate(self.records, self.summary, a.extract(self.query), self.selection, self.capture, self.bytes)


class Tests(unittest.TestCase):
    def setUp(self):
        self.f = Fixture()

    def tearDown(self):
        self.f.db.close()

    def test_real_sql_hex_csv_exact_int64_and_arbitrary_strings(self):
        sql = "SELECT 9007199254740993 AS id, 'comma,quote\"line' || char(10) || 'two' AS name, NULL AS missing"
        row = self.f.query('roundtrip', sql, ['id', 'name', 'missing'])[0]
        self.assertEqual(a.integer(row['id']), 9007199254740993)
        self.assertEqual(row['name'], 'comma,quote"line\ntwo')
        self.assertIsNone(row['missing'])

    def test_bad_csv_and_noninteger_identifiers_rejected(self):
        for value in ('1.0', True, 'NaN'):
            with self.assertRaises(ValueError):a.integer(value)
        with self.assertRaises(ValueError):a.decode_csv('bad\n00\n', ['id'])

    def test_query_cap_never_silent_truncation(self):
        with patch.object(a, 'LIMIT', 1), self.assertRaisesRegex(ValueError, 'cap reached'):
            self.f.query('cap', 'SELECT 1 AS id UNION ALL SELECT 2', ['id'])

    def test_schema_discovery_missing_column_has_no_guessed_join(self):
        self.f.db.execute('ALTER TABLE args RENAME COLUMN int_value TO unsupported_value')
        result = a.extract(self.f.query)
        self.assertEqual(result['events'], [])
        self.assertIn('schema unavailable: args int_value', result['issues'])

    def test_duplicate_callbacks_and_deadlines_retained_with_all_candidate_families(self):
        result = self.f.report()
        self.assertEqual(result['selected_callback_count'], 2)
        self.assertEqual(result['repeated_timeline_groups'], 1)
        self.assertEqual([r['callback']['metrics']['deadline_ns'] for r in result['correlations']], [11, 22])
        for r in result['correlations']:
            for key in ('hwui_candidates', 'sf_surface_candidates', 'sf_expected_candidates', 'graphics_candidates', 'sf_display_candidates'):
                self.assertEqual(len(r[key]), 1, key)
        self.assertFalse(result['performance_pass'])
        self.assertFalse(result['campaign_acceptance'])
        self.assertEqual(result['classification'], 'inconclusive')
        self.assertTrue(any('startup/continuity' in s for s in result['issues']))

    def test_one_to_many_native_frames_and_argument_values_preserved(self):
        self.f.event(6, 'thread_execution', 'frameTimelineInfo(frameNumber=9, vsyncId=17)', 10, {})
        self.f.put('args', arg_set_id=2, key='Layer name', int_value=None, string_value='second-layer')
        row = self.f.report()['correlations'][0]
        self.assertEqual([r['frame_number'] for r in row['hwui_candidates']], [8, 9])
        self.assertTrue(any('one-to-many' in s for s in row['issues']))
        self.assertEqual(row['sf_surface_candidates'][0]['arguments']['Layer name'], ['owned-layer', 'second-layer'])
        self.assertTrue(any('multiple values' in s for s in row['issues']))

    def test_other_pid_layer_and_window_do_not_join(self):
        self.f.event(6, 'android_actual_frame_timeline', '17', 12, {'Surface frame token': 17, 'Layer name': 'owned-layer'})
        self.f.event(7, 'android_actual_frame_timeline', '17', 10, {'Surface frame token': 17, 'Layer name': 'other-layer'})
        other = copy.deepcopy(self.f.records[1]);other['window_id'] = 8;self.f.records.append(other)
        result = self.f.report()
        self.assertEqual(result['raw_callback_count'], 3)
        self.assertEqual(result['selected_callback_count'], 2)
        self.assertEqual(len(result['correlations'][0]['sf_surface_candidates']), 1)

    def test_process_birth_and_ownership_missing_do_not_join(self):
        for field in ('trace_process_start_ns', 'ownership_evidence_verified', 'uid'):
            with self.subTest(field=field):
                old = self.f.selection.pop(field)
                self.assertFalse(self.f.report()['correlations'][0]['hwui_candidates'])
                self.f.selection[field] = old

    def test_summary_identity_mismatch_does_not_join(self):
        self.f.summary['uid'] = 456
        self.assertFalse(self.f.report()['correlations'][0]['hwui_candidates'])

    def test_missing_and_changing_clocks_do_not_guess_offset(self):
        self.f.db.execute('DELETE FROM clock_snapshot WHERE ts=2000')
        self.assertFalse(self.f.report()['correlations'][0]['hwui_candidates'])
        self.f.put('clock_snapshot', ts=2000, clock_id=3, clock_value=1000)
        self.assertFalse(self.f.report()['correlations'][0]['hwui_candidates'])

    def test_outside_trace_or_clock_bracket_does_not_join(self):
        self.f.records[1]['metrics']['intended_vsync_ns'] = 2000
        self.assertFalse(self.f.report()['correlations'][0]['hwui_candidates'])
        self.f.records[1]['metrics']['intended_vsync_ns'] = 500
        self.f.db.execute('UPDATE trace_bounds SET start_ts=1900')
        self.assertFalse(self.f.report()['correlations'][0]['hwui_candidates'])

    def test_nonpositive_token_does_not_join(self):
        self.f.records[1]['metrics']['vsync_id'] = -1
        self.assertFalse(self.f.report()['correlations'][0]['hwui_candidates'])

    def test_loss_configuration_risks_and_original_failure_retained(self):
        self.f.summary['local_recorder_complete'] = False
        self.f.summary['counts']['platform_reports_dropped'] = 1
        self.f.records[1]['dropped_since_last_callback'] = 1
        self.f.put('stats', name='config_write_into_file_discard', idx=None, severity='data_loss', source='analysis', value=1)
        result = self.f.report()
        self.assertEqual(len(result['suspicious_stats']), 1)
        for text in ('completion not established', 'recorder reports loss', 'callback dropped', 'configuration risk'):
            self.assertTrue(any(text in s for s in result['issues']))
        self.assertFalse(result['performance_pass'])

    def test_expiry_alone_does_not_prove_flush_and_file_cap_preserved(self):
        self.f.db.execute('DELETE FROM stats')
        self.f.bytes = 16777216
        result = self.f.report()
        self.assertTrue(any('final flush not evidenced' in s for s in result['issues']))
        self.assertTrue(any('16MiB cap' in s for s in result['issues']))

    def test_missing_producer_and_incomplete_slice_inconclusive(self):
        self.f.db.execute('DELETE FROM slice WHERE id=3')
        self.f.db.execute('UPDATE slice SET dur=-1 WHERE id=2')
        result = self.f.report()
        self.assertIn('producer evidence absent: graphics_frame_event', result['issues'])
        self.assertIn('incomplete trace slice retained', result['correlations'][0]['issues'])
        self.assertEqual(result['classification'], 'inconclusive')

    def test_all_subprocess_calls_have_no_timeout_watchdog(self):
        tree = ast.parse(Path(a.__file__).read_text())
        calls = [n for n in ast.walk(tree) if isinstance(n, ast.Call)
                 and isinstance(n.func, ast.Attribute) and isinstance(n.func.value, ast.Name)
                 and n.func.value.id == 'subprocess']
        self.assertEqual(len(calls), 2)  # query and version discovery
        for call in calls:
            self.assertEqual(call.func.attr, 'run')
            self.assertNotIn('timeout', [k.arg for k in call.keywords])

    def test_query_retains_success_without_timeout(self):
        def run(cmd, **kwargs):
            self.assertNotIn('timeout', kwargs)
            kwargs['stdout'].write(b'"id"\n"3137"\n')
            return subprocess.CompletedProcess(cmd, 0)
        with tempfile.TemporaryDirectory(prefix='.fixture-', dir=a.HERE) as directory:
            processor = a.Processor('synthetic-not-executed', 'synthetic-trace', Path(directory))
            with patch.object(a.subprocess, 'run', side_effect=run) as invoke:
                self.assertEqual(processor.query('success', 'SELECT 17 AS id', ['id']), [{'id': '17'}])
                self.assertEqual(invoke.call_count, 1)
            receipt = json.loads((Path(directory)/'success.outcome.json').read_text())
            self.assertEqual(receipt['outcome'], 'terminal_observed')
            self.assertEqual(receipt['output_read'], 'complete')

    def test_query_unknown_failure_and_read_error_retained_without_retry(self):
        for mode in ('unknown', 'nonzero', 'bad_csv', 'read_error'):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory(prefix='.fixture-', dir=a.HERE) as directory:
                out = Path(directory)
                def run(cmd, **kwargs):
                    self.assertNotIn('timeout', kwargs)
                    if mode == 'unknown':raise OSError('synthetic terminal outcome unavailable')
                    kwargs['stdout'].write(b'bad\n00\n' if mode == 'bad_csv' else b'"id"\n"3137"\n')
                    return subprocess.CompletedProcess(cmd, 7 if mode == 'nonzero' else 0)
                original_read = Path.read_text
                def read(path, *args, **kwargs):
                    if mode == 'read_error' and path.suffix == '.csv':raise OSError('synthetic read error')
                    return original_read(path, *args, **kwargs)
                processor = a.Processor('synthetic-not-executed', 'synthetic-trace', out)
                with patch.object(a.subprocess, 'run', side_effect=run) as invoke, patch.object(Path, 'read_text', read):
                    with self.assertRaises((OSError, ValueError)):processor.query(mode, 'SELECT 17 AS id', ['id'])
                    self.assertEqual(invoke.call_count, 1)
                receipt = json.loads((out/(mode+'.outcome.json')).read_text())
                self.assertEqual(receipt['outcome'], 'unknown' if mode == 'unknown' else 'terminal_observed')
                self.assertEqual(receipt['exit_code'], None if mode == 'unknown' else 7 if mode == 'nonzero' else 0)
                self.assertEqual(receipt['output_read'], 'not_completed')
                self.assertIn('error', receipt)
                self.assertTrue((out/(mode+'.csv')).exists())
                self.assertTrue((out/(mode+'.stderr')).exists())


if __name__ == '__main__':
    unittest.main(verbosity=2)
