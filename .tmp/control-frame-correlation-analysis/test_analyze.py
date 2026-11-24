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
                    'int_value', 'idx', 'value', 'clock_id', 'clock_value', 'start_ts', 'end_ts',
                    'snapshot_id', 'machine_id'}
        for table, columns in a.SCHEMA.items():
            fields = ','.join(f'"{c}" {"INTEGER" if c in integers else "TEXT"}' for c in columns)
            self.db.execute(f'CREATE TABLE "{table}" ({fields})')
        self.put('process', upid=10, pid=42, name='synthetic.qa', start_ts=1, machine_id=None)
        self.put('thread', utid=20, upid=10)
        self.put('trace_bounds', start_ts=1000, end_ts=2000)
        self.snapshot(1, 100, 1000)
        self.snapshot(2, 1100, 2000)
        self.put('metadata', name='trace_time_clock_id', int_value=6, str_value=None)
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

    def snapshot(self, snapshot_id, mono, trace, machine_id=None, target_value=None):
        self.put('clock_snapshot', ts=trace, clock_id=3, clock_name='MONOTONIC', clock_value=mono,
                 snapshot_id=snapshot_id, machine_id=machine_id)
        self.put('clock_snapshot', ts=trace, clock_id=6, clock_name='BOOTTIME',
                 clock_value=trace if target_value is None else target_value,
                 snapshot_id=snapshot_id, machine_id=machine_id)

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
        self.assertFalse(result['owned_causality'])
        for row in result['correlations']:
            self.assertFalse(row['owned_causality'])
            self.assertIn('not temporally qualified', row['candidate_basis'])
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
        self.assertEqual(result['unselected_callbacks'][0]['callback'], other)
        self.assertEqual(result['unselected_callbacks'][0]['record_line'], 4)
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

    def test_missing_clock_coverage_preserves_unqualified_exact_id_candidates(self):
        self.f.db.execute('DELETE FROM clock_snapshot WHERE ts=2000')
        row = self.f.report()['correlations'][0]
        self.assertEqual(len(row['hwui_candidates']), 1)
        self.assertIsNone(row['clock_projections']['intended_vsync_ns']['projected_trace_ns'])
        self.assertFalse(row['owned_causality'])

    def test_outside_trace_or_clock_bracket_does_not_erase_exact_ids(self):
        self.f.records[1]['metrics']['intended_vsync_ns'] = 2000
        row = self.f.report()['correlations'][0]
        self.assertEqual(len(row['hwui_candidates']), 1)
        self.assertIsNone(row['clock_projections']['intended_vsync_ns']['projected_trace_ns'])
        self.f.records[1]['metrics']['intended_vsync_ns'] = 500
        self.f.db.execute('UPDATE trace_bounds SET start_ts=1900')
        row = self.f.report()['correlations'][0]
        self.assertEqual(len(row['hwui_candidates']), 1)
        projection = row['clock_projections']['intended_vsync_ns']
        self.assertEqual(projection['projected_trace_ns'], 1400)
        self.assertFalse(projection['within_trace_bounds'])

    def test_differing_offsets_project_from_preceding_anchor_without_interpolation(self):
        self.f.db.execute('UPDATE clock_snapshot SET clock_value=1000 WHERE snapshot_id=2 AND clock_id=3')
        result = self.f.report()
        row = result['correlations'][0]
        projection = row['clock_projections']['intended_vsync_ns']
        self.assertEqual(projection['projected_trace_ns'], 1400)
        self.assertEqual((projection['lower_offset_ns'], projection['upper_offset_ns'], projection['offset_change_ns']),
                         (900, 1000, 100))
        self.assertEqual(projection['lower_anchor']['snapshot_id'], 1)
        self.assertEqual(projection['upper_anchor']['snapshot_id'], 2)
        self.assertEqual(row['clock_projections']['callback_at_ns']['projected_trace_ns'], 1500)
        self.assertEqual(projection['temporal_qualification'], 'inconclusive')
        self.assertIsNone(projection['projection_error_bound_ns'])
        self.assertEqual(len(row['hwui_candidates']), 1)
        self.assertFalse(result['performance_pass'])

    def test_adjacent_anchor_selection_uses_source_time_and_not_query_row_order(self):
        self.f.db.execute('DELETE FROM clock_snapshot')
        self.f.snapshot(3, 1100, 2300)
        self.f.snapshot(1, 100, 1000)
        self.f.snapshot(2, 600, 1700)
        for stamp, expected in ((600, 1700), (700, 1800)):
            self.f.records[1]['metrics']['intended_vsync_ns'] = stamp
            projection = self.f.report()['correlations'][0]['clock_projections']['intended_vsync_ns']
            self.assertEqual(projection['projected_trace_ns'], expected)
            self.assertEqual(projection['lower_anchor']['snapshot_id'], 2)
            self.assertEqual(projection['upper_anchor']['snapshot_id'], 3)

    def test_no_extrapolation_before_first_or_at_or_after_last_anchor(self):
        for stamp in (99, 1100, 1101):
            with self.subTest(stamp=stamp):
                self.f.records[1]['metrics']['intended_vsync_ns'] = stamp
                row = self.f.report()['correlations'][0]
                self.assertIsNone(row['clock_projections']['intended_vsync_ns']['projected_trace_ns'])
                self.assertEqual(len(row['sf_surface_candidates']), 1)
                self.assertFalse(row['owned_causality'])

    def test_actual_process_machine_selects_pairs_and_retains_other_machines(self):
        self.f.snapshot(1, 100, 10000, machine_id=7, target_value=20000)
        self.f.snapshot(2, 1100, 11000, machine_id=7, target_value=21000)
        host = self.f.report()
        self.assertIsNone(host['clock_mapping']['selected_machine_id'])
        self.assertEqual(host['correlations'][0]['clock_projections']['intended_vsync_ns']['projected_trace_ns'], 1400)
        self.f.db.execute('UPDATE process SET machine_id=7 WHERE upid=10')
        self.f.selection['machine_id'] = 99  # Never substitute a caller-supplied machine or assume the host.
        remote = self.f.report()
        self.assertEqual(remote['clock_mapping']['selected_machine_id'], 7)
        self.assertEqual(len(remote['clock_mapping']['snapshot_sets']), 4)
        projection = remote['correlations'][0]['clock_projections']['intended_vsync_ns']
        self.assertEqual(projection['projected_trace_ns'], 10400)  # Converted trace ts, not raw BOOTTIME 20400.
        self.assertEqual(projection['lower_anchor']['target_clock_value_ns'], 20000)
        self.assertFalse(projection['within_trace_bounds'])

    def test_process_machine_column_missing_has_no_host_fallback(self):
        self.f.db.execute('ALTER TABLE process RENAME COLUMN machine_id TO unsupported_machine')
        result = self.f.report()
        self.assertIn('schema unavailable: process machine_id', result['issues'])
        self.assertFalse(result['clock_mapping']['machine_identity_available'])
        self.assertFalse(result['correlations'][0]['hwui_candidates'])

    def test_target_clock_cannot_pair_across_snapshot_or_machine(self):
        for change in ('snapshot_id=snapshot_id+10', 'machine_id=9'):
            with self.subTest(change=change):
                self.f.db.execute('SAVEPOINT mismatch')
                self.f.db.execute('UPDATE clock_snapshot SET '+change+' WHERE clock_id=6')
                result = self.f.report()
                self.assertEqual(result['clock_mapping']['anchors'], [])
                self.assertIsNone(result['correlations'][0]['clock_projections']['intended_vsync_ns']['projected_trace_ns'])
                self.assertEqual(len(result['correlations'][0]['hwui_candidates']), 1)
                self.f.db.execute('ROLLBACK TO mismatch')
                self.f.db.execute('RELEASE mismatch')

    def test_complete_snapshot_sets_and_clock_names_are_extracted(self):
        for snapshot, ts, value in ((1, 1000, 80), (2, 2000, 1080)):
            self.f.put('clock_snapshot', ts=ts, clock_id=5, clock_name='MONOTONIC_RAW', clock_value=value,
                       snapshot_id=snapshot, machine_id=None)
        trace = a.extract(self.f.query)
        self.assertEqual(len(trace['clock_snapshot']), 6)
        self.assertEqual(trace['metadata'][0]['int_value'], '6')
        model = self.f.report()['clock_mapping']
        self.assertEqual([g['clock_ids'] for g in model['snapshot_sets']], [[3, 5, 6], [3, 5, 6]])
        self.assertEqual([len(g['rows']) for g in model['snapshot_sets']], [3, 3])
        self.assertFalse(model['issues'])

    def test_missing_duplicate_or_unsupported_clock_metadata_never_defaults_to_boottime(self):
        for values in ([], [(1, None)], [(None, '6')], [(6, None), (6, None)], [(None, None)]):
            with self.subTest(values=values):
                self.f.db.execute('DELETE FROM metadata')
                for value, text in values:
                    self.f.put('metadata', name='trace_time_clock_id', int_value=value, str_value=text)
                result = self.f.report()
                self.assertIsNone(result['clock_mapping']['trace_clock_id'])
                self.assertEqual(len(result['clock_mapping']['trace_clock_metadata_rows']), len(values))
                self.assertEqual(len(result['correlations'][0]['hwui_candidates']), 1)
                self.assertIsNone(result['correlations'][0]['clock_projections']['intended_vsync_ns']['projected_trace_ns'])

    def test_explicit_monotonic_trace_clock_uses_same_clock_anchors(self):
        self.f.db.execute('UPDATE metadata SET int_value=3')
        self.f.db.execute('DELETE FROM clock_snapshot WHERE clock_id=6')
        self.f.db.execute('UPDATE clock_snapshot SET ts=clock_value')
        projection = self.f.report()['correlations'][0]['clock_projections']['intended_vsync_ns']
        self.assertEqual(projection['projected_trace_ns'], 500)
        self.assertEqual(projection['offset_change_ns'], 0)
        self.assertIsNone(projection['projection_error_bound_ns'])

    def test_duplicate_clock_rows_are_retained_and_not_selected(self):
        self.f.put('clock_snapshot', ts=1000, clock_id=3, clock_name='MONOTONIC', clock_value=101,
                   snapshot_id=1, machine_id=None)
        result = self.f.report()
        self.assertEqual(len(result['clock_mapping']['snapshot_sets'][0]['rows']), 3)
        self.assertTrue(any('duplicate clock' in issue for issue in result['clock_mapping']['issues']))
        self.assertIsNone(result['correlations'][0]['clock_projections']['intended_vsync_ns']['projected_trace_ns'])

    def test_duplicate_and_backward_anchor_times_are_not_reordered_or_deduplicated(self):
        for value in (100, 99):
            with self.subTest(value=value):
                self.f.db.execute('UPDATE clock_snapshot SET clock_value=? WHERE snapshot_id=2 AND clock_id=3', (value,))
                result = self.f.report()
                self.assertEqual(len(result['clock_mapping']['anchors']), 2)
                self.assertTrue(any('nonincreasing' in issue for issue in result['clock_mapping']['issues']))
                self.assertIsNone(result['correlations'][0]['clock_projections']['intended_vsync_ns']['projected_trace_ns'])

    def test_inconsistent_trace_anchor_and_mixed_clock_sets_are_unqualified(self):
        for change in ('trace_timestamp', 'clock_set'):
            with self.subTest(change=change):
                self.f.db.execute('SAVEPOINT ambiguous')
                if change == 'trace_timestamp':
                    self.f.db.execute('UPDATE clock_snapshot SET ts=1001 WHERE snapshot_id=1 AND clock_id=3')
                else:
                    self.f.put('clock_snapshot', ts=1000, clock_id=1, clock_name='REALTIME', clock_value=9999,
                               snapshot_id=1, machine_id=None)
                result = self.f.report()
                self.assertTrue(result['clock_mapping']['issues'])
                self.assertIsNone(result['correlations'][0]['clock_projections']['intended_vsync_ns']['projected_trace_ns'])
                self.f.db.execute('ROLLBACK TO ambiguous')
                self.f.db.execute('RELEASE ambiguous')

    def test_large_offset_jump_is_not_interpolated_or_classified_as_suspend_or_jitter(self):
        self.f.db.execute('UPDATE clock_snapshot SET ts=1000000000 WHERE snapshot_id=2')
        self.f.db.execute('UPDATE clock_snapshot SET clock_value=1000000000 WHERE snapshot_id=2 AND clock_id=6')
        projection = self.f.report()['correlations'][0]['clock_projections']['intended_vsync_ns']
        self.assertEqual(projection['projected_trace_ns'], 1400)
        self.assertEqual(projection['offset_change_ns'], 999998000)
        self.assertEqual(projection['temporal_qualification'], 'inconclusive')
        self.assertIsNone(projection['projection_error_bound_ns'])
        self.assertTrue(any('cause unclassified' in issue for issue in projection['issues']))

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
