#!/usr/bin/env node
/** External normal-input FrameTimeline descriptions; never acceptance. */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import * as X from './extract.mjs';
const { integer, isInt, equal, object, add, sub, pin, read_text, read_json, write_json, strict_json } = X;
export { strict_json };
export const SOURCE_FILE = fileURLToPath(import.meta.url);
export const BASELINE = 'eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79';
export const CANDIDATE = '903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f';
export const SOURCE = 'bd555487b3c746c65006b606fe1dab2ac7197977';
export const LIBRARY = 'a0e6cc74e6a5b16e4a4717e614d08aadab02ba88';
export const BASELINE_SOURCE = '058abc651e8f94963518fcfb81737105f26b9cac';
export const BASELINE_LIBRARY = '2ad480784da8e6a7724d1081d09b28a095fd9783';
export const PACKAGE = 'app.smallthingz.control.uiqa.cloud';
export const ACTUAL = 'android_actual_frame_timeline';
export const EXPECTED = 'android_expected_frame_timeline';
export const POLICY = 'external-frame-exact-token-v1';
const ROW_KEYS = 'seq event transition_id cycle direction status boottime host_monotonic_ns evidence detail'.split(' ').sort();
const EVENTS = 'block_start guard dispatch ack visual settle failure block_end'.split(' ');
const GOOD_PRESENT = ['On-time Present', 'Late Present', 'Early Present'];
const nonempty = v => typeof v === 'string' && v.length > 0;
const evidence = v => Array.isArray(v) && v.length > 0;
const min = (a, b) => a < b ? a : b;
const max = (a, b) => a > b ? a : b;
function push(map, key, value) { if (!map.has(key)) map.set(key, []); map.get(key).push(value); }
export function bounds(v) {
  if (!object(v) || !equal(Object.keys(v).sort(), ['lower_ns', 'upper_ns'])) throw Error('Missing/unsupported boottime interval');
  const a = v.lower_ns, b = v.upper_ns;
  if (!isInt(a) || !isInt(b) || a < 0 || a > b) throw Error('Invalid boottime interval');
  return [a, b];
}
export const digest = (v, length = 64) => typeof v === 'string' && new RegExp('^[0-9a-f]{' + length + '}$').test(v);
export class Findings {
  constructor() { this.items = []; }
  add(code, context = {}) { this.items.push({ code, ...context }); }
  require(condition, code, context = {}) { if (!condition) this.add(code, context); return Boolean(condition); }
}
export function validate_ledger(manifest, rows, result, pins, f) {
  f.require(manifest.schema === 'control-external-navigation-ledger-v1', 'manifest_schema');
  const identity = manifest.identity ?? {}, arm = manifest.arm;
  f.require(['baseline', 'candidate'].includes(arm), 'arm');
  f.require(identity.apk_sha256 === (arm === 'baseline' ? BASELINE : CANDIDATE), 'target_apk');
  if (arm === 'candidate') f.require(identity.source_revision === SOURCE && identity.library_revision === LIBRARY, 'candidate_source');
  if (arm === 'baseline') f.require(identity.source_revision === BASELINE_SOURCE && identity.library_revision === BASELINE_LIBRARY, 'baseline_source');
  f.require(identity.package === PACKAGE && identity.component === PACKAGE + '/dev.aicore.app.phone.PhoneActivity', 'target_component');
  for (const key of ['activity', 'window', 'boot_id']) f.require(nonempty(identity[key]), 'identity_field', { field: key });
  for (const key of ['pid', 'uid', 'task']) f.require(isInt(identity[key]) && identity[key] > 0, 'identity_field', { field: key });
  for (const key of ['source_revision', 'library_revision']) f.require(digest(identity[key], 40), 'identity_revision', { field: key });
  for (const key of ['controller_sha256', 'profile_sha256', 'admission_sha256']) f.require(digest(manifest[key]), 'manifest_pin', { field: key });
  for (const key of ['attempt_id', 'pair_id']) f.require(nonempty(manifest[key]) && manifest[key].length <= 160, 'manifest_identifier', { field: key });
  f.require(manifest.performance_acceptance === false, 'manifest_acceptance');
  f.require(equal(manifest.workload, { cycles: 100, transitions: 200, return_settle_ms: 250 }), 'workload');
  const geometry = manifest.geometry ?? {};
  f.require(equal(geometry.rect, [40, 300, 1040, 1900]) && geometry.density_dpi === 421 && geometry.rotation === 0 && geometry.display_id === 0, 'geometry');
  for (const key of ['transport', 'caller', 'policy', 'visual']) f.require(object(manifest[key]) && Object.keys(manifest[key]).length > 0, 'manifest_context', { field: key });
  for (const state of ['home', 'settings']) {
    const point = manifest.visual?.[state]?.tap;
    f.require(Array.isArray(point) && point.length === 2 && point.every(isInt) && point[0] >= 40 && point[0] < 1040 && point[1] >= 300 && point[1] < 1900, 'tap_outside_window', { state });
  }
  f.require(result.schema === 'control-external-navigation-result-v1', 'result_schema');
  for (const key of ['manifest', 'ledger']) f.require(result[key + '_sha256'] === pins[key]?.sha256, 'result_binding', { field: key });
  f.require(result.attempt_id === manifest.attempt_id, 'result_attempt');
  f.require(result.ledger_rows === rows.length, 'result_row_count');
  f.require(result.status === 'complete' && result.unknown_outcome === false && equal(result.errors, []) && result.retry_allowed === false && result.performance_acceptance === false, 'controller_incomplete');
  const states = Array.from({ length: 200 }, () => Object.fromEntries(EVENTS.map(k => [k, []])));
  const starts = [], ends = [], dispatches = [], intervals = [];
  let last_host = -1, last_upper = -1, last_tid = -1;
  for (const [index, row] of rows.entries()) {
    try {
      f.require(object(row) && equal(Object.keys(row).sort(), ROW_KEYS), 'ledger_fields', { row: index });
      f.require(isInt(row.seq) && row.seq === index, 'ledger_sequence', { row: index });
      const event = row.event, tid = row.transition_id, detail = row.detail;
      f.require(EVENTS.includes(event), 'ledger_event', { row: index });
      if (!object(detail)) throw Error('Detail must be object');
      const host = row.host_monotonic_ns;
      f.require(isInt(host) && host >= last_host, 'host_order', { row: index });
      if (isInt(host)) last_host = host;
      let low = null, high = null;
      if (!(event === 'dispatch' && row.boottime === null)) {
        [low, high] = bounds(row.boottime);
        f.require(high >= last_upper, 'device_interval_order', { row: index }); last_upper = high; intervals.push([index, low, high]);
      }
      f.require(Array.isArray(row.evidence) && (event === 'dispatch' || row.evidence.length > 0), 'event_evidence_missing', { row: index });
      f.require(row.status === (event === 'dispatch' ? 'unknown' : 'ok'), 'event_outcome', { row: index });
      if (event === 'failure') f.add('retained_failure', { row: index, detail });
      if (['block_start', 'block_end'].includes(event)) {
        f.require(tid === null && row.cycle === null && row.direction === null, 'block_identity', { row: index });
        (event === 'block_start' ? starts : ends).push([index, low, high]); continue;
      }
      if (!isInt(tid) || tid < 0 || tid >= 200) throw Error('Invalid transition id');
      f.require(tid >= last_tid, 'transition_order', { row: index }); last_tid = tid;
      f.require(row.cycle === Math.floor(Number(tid) / 2) && row.direction === (Number(tid) % 2 ? 'settings_to_home' : 'home_to_settings'), 'transition_identity', { row: index });
      if (!states[tid][event]) throw Error('Invalid ledger event');
      states[tid][event].push(row);
      if (event === 'dispatch') {
        dispatches.push(tid); const argv = detail.argv ?? [];
        f.require(Array.isArray(argv) && argv.length === 6 && equal(argv.slice(0, 4), ['/system/bin/input', '-d', '0', 'tap']) && argv.slice(4).every(v => isInt(v) || typeof v === 'string' && /^\d+$/.test(v)) && detail.submission === 'may_not_have_started', 'dispatch_contract', { row: index });
        const point = manifest.visual?.[Number(tid) % 2 ? 'settings' : 'home']?.tap;
        f.require(Array.isArray(point) && point.length === 2 && Array.isArray(argv) && equal(point.map(String), argv.slice(4).map(String)), 'dispatch_point_binding', { row: index });
      } else if (event === 'ack') f.require(detail.exit_code === 0 && detail.drained === true, 'ack_not_drained', { row: index });
      else if (event === 'guard') f.require(['before', 'after'].includes(detail.stage), 'guard_stage', { row: index });
      else if (event === 'visual') {
        const destination = Number(tid) % 2 ? 'home' : 'settings';
        const expected = detail.stage === 'after' ? destination : Number(tid) % 2 ? 'settings' : 'home';
        f.require(['before', 'after'].includes(detail.stage) && detail.state === expected && detail.matched === true, 'visual_not_matched', { row: index });
      } else if (event === 'settle') f.require(Number(tid) % 2 === 1 && detail.requested_ms === 250 && isInt(detail.elapsed_host_ns) && detail.elapsed_host_ns >= 250000000, 'settle_contract', { row: index });
    } catch (error) { f.add('invalid_ledger_row', { row: index, error: error.message }); }
  }
  f.require(equal(dispatches, Array.from({ length: 200 }, (_, i) => i)), 'dispatch_inventory', { actual: dispatches });
  let acked = 0, completed = 0; const transitions = [];
  for (const [tid, events] of states.entries()) {
    const reasons = [], dispatch = events.dispatch, ack = events.ack;
    if (dispatch.length !== 1 || ack.length !== 1) reasons.push('dispatch_ack_cardinality');
    else {
      const d = dispatch[0], a = ack[0];
      if (!(d.seq < a.seq)) reasons.push('dispatch_ack_order');
      if (a.status === 'ok' && a.detail.exit_code === 0 && a.detail.drained === true) acked++; else reasons.push('ack_incomplete');
      for (const kind of ['guard', 'visual']) {
        const before = events[kind].filter(r => r.detail.stage === 'before'), after = events[kind].filter(r => r.detail.stage === 'after');
        if (!before.length || !after.length || before.some(r => !(d.seq < r.seq && r.seq < a.seq)) || after.some(r => r.seq <= a.seq)) reasons.push(kind + '_order_or_missing');
      }
      const visuals = events.visual.filter(r => r.detail.stage === 'after');
      if (!visuals.length || visuals.some(r => r.status !== 'ok' || r.detail.matched !== true || r.detail.state !== (tid % 2 ? 'home' : 'settings'))) reasons.push('destination_not_confirmed');
      const settles = events.settle;
      if (tid % 2) {
        if (settles.length !== 1 || !visuals.length || settles[0].seq <= visuals.reduce((n, r) => max(n, r.seq), -1)) reasons.push('settle_order_or_missing');
        else if (settles[0].status !== 'ok' || settles[0].detail.requested_ms !== 250 || (settles[0].detail.elapsed_host_ns ?? 0) < 250000000) reasons.push('settle_incomplete');
      } else if (settles.length) reasons.push('unexpected_settle');
    }
    if (events.failure.length) reasons.push('failure');
    if (reasons.length) f.add('transition_incomplete', { transition_id: tid, reasons }); else completed++;
    transitions.push({ transition_id: tid, row_sequences: Object.values(events).flat().map(r => r.seq).sort((a, b) => a < b ? -1 : a > b ? 1 : 0), issues: reasons });
  }
  f.require(result.transitions_acked === acked && acked === 200, 'ack_count', { observed: acked });
  f.require(result.transitions_completed === completed && completed === 200, 'completed_count', { observed: completed });
  let block = null;
  if (f.require(starts.length === 1 && ends.length === 1, 'block_cardinality')) {
    const start = starts[0], end = ends[0];
    f.require(start[0] === 0 && end[0] === rows.length - 1, 'block_order');
    block = { start: { lower_ns: start[1], upper_ns: start[2] }, end: { lower_ns: end[1], upper_ns: end[2] } };
    f.require(start[2] <= end[1] && intervals.every(([, a, b]) => start[1] <= a && a <= b && b <= end[2]), 'block_interval');
  }
  return { block, transitions_acked: acked, transitions_completed: completed, transitions };
}

export function validate_context(extraction, manifest, capture, ownership, pins, block, f) {
  const identity = manifest.identity ?? {};
  f.require(extraction.schema === 'control-external-frame-extraction-v1' && extraction.complete === true && extraction.inputs_unchanged === true && equal(extraction.issues, []), 'extraction_incomplete');
  f.require(extraction.processor?.sha256 === X.PROCESSOR_SHA256, 'processor_pin');
  f.require(capture.schema === 'control-external-frame-capture-v2', 'capture_schema');
  f.require(ownership.schema === 'control-external-frame-ownership-v1', 'ownership_schema');
  for (const [name, document] of [['capture', capture], ['ownership', ownership]]) {
    f.require(document.manifest_sha256 === pins.manifest?.sha256, 'context_manifest', { document: name });
    f.require(document.boot_id === identity.boot_id && Boolean(identity.boot_id), 'boot_identity', { document: name });
    f.require(Object.hasOwn(document, 'machine_id'), 'machine_missing', { document: name });
    f.require(equal(document.errors, []), 'context_errors', { document: name });
    f.require(evidence(document.evidence), 'context_evidence', { document: name });
  }
  const trace = extraction.trace ?? {};
  f.require(capture.trace?.sha256 === trace.sha256 && trace.sha256 === ownership.trace_sha256 && digest(trace.sha256) && capture.trace?.bytes === trace.bytes, 'trace_binding');
  f.require(isInt(trace.bytes) && trace.bytes > 0 && capture.truncated === false, 'trace_truncation_or_empty');
  f.require(capture.max_file_size_bytes === null && !Object.hasOwn(capture, 'file_limit_bytes'), 'capture_file_cap');
  f.require(isInt(capture.buffer_bytes) && capture.buffer_bytes > 0, 'capture_buffer_allocation');
  for (const key of ['start_acknowledged', 'stop_acknowledged', 'flush_succeeded', 'producer_continuity_verified', 'natural_completion']) f.require(capture[key] === true, 'capture_incomplete', { field: key });
  f.require(capture.max_duration_ms === null, 'capture_duration_cap');
  f.require(capture.trace_clock_id === 6 && ownership.trace_clock_id === 6, 'receipt_clock');
  f.require(capture.machine_id === ownership.machine_id, 'context_machine');
  const clocks = (extraction.metadata ?? []).filter(r => r.name === 'trace_time_clock_id');
  f.require(clocks.length === 1 && integer(clocks[0].int_value) === 6, 'trace_clock');
  f.require(equal(ownership.identity, identity), 'ownership_identity');
  for (const key of ['window_to_layer_verified', 'process_birth_verified', 'machine_verified', 'instrumentation_absent']) f.require(ownership[key] === true, 'ownership_assertion', { field: key });
  const layer = ownership.layer ?? {};
  f.require(nonempty(layer.name) && nonempty(layer.generation) && evidence(layer.evidence), 'layer_binding');
  if (block) {
    const low = block.start.lower_ns, high = block.end.upper_ns;
    const start = bounds(capture.started_boottime), stop = bounds(capture.stopped_boottime), valid = bounds(layer.valid_boottime);
    f.require(start[1] <= low && low <= high && high <= stop[0], 'capture_coverage');
    f.require(valid[0] <= low && low <= high && high <= valid[1], 'layer_generation_coverage');
    const tb = extraction.trace_bounds ?? [];
    f.require(tb.length === 1 && integer(tb[0].start_ts) !== null && integer(tb[0].end_ts) !== null && integer(tb[0].start_ts) <= low && low <= high && high <= integer(tb[0].end_ts), 'trace_coverage');
  }
  const processes = extraction.process ?? [];
  for (const role of ['app_process', 'compositor_process']) {
    const selected = ownership[role] ?? {};
    for (const key of ['upid', 'pid', 'uid', 'start_ts']) f.require(isInt(selected[key]) && selected[key] >= 0, 'process_field_type', { role, field: key });
    for (const key of ['machine_id', 'end_ts']) f.require(Object.hasOwn(selected, key) && (selected[key] === null || isInt(selected[key]) && selected[key] >= 0), 'process_field_type', { role, field: key });
    const matches = processes.filter(r => integer(r.upid) === selected.upid);
    if (!f.require(matches.length === 1, 'process_cardinality', { role })) continue;
    const actual = matches[0];
    for (const key of ['upid', 'pid', 'uid', 'start_ts', 'end_ts', 'machine_id']) f.require(Object.hasOwn(actual, key) && Object.hasOwn(selected, key) && integer(actual[key]) === selected[key], 'process_identity', { role, field: key });
    f.require(selected.machine_id === ownership.machine_id, 'process_machine', { role });
    const birth = selected.start_ts;
    f.require(isInt(birth), 'process_birth_missing', { role });
    if (block && isInt(birth)) f.require(birth <= block.start.lower_ns && (selected.end_ts === null || selected.end_ts >= block.end.upper_ns), 'process_lifetime', { role });
    if (role === 'app_process') {
      f.require(selected.pid === identity.pid && selected.uid === identity.uid, 'app_pid_uid');
      const [bl, bh] = bounds(identity.process_start_boottime_ns), ticks = identity.process_start_ticks, rate = identity.clock_ticks_per_second;
      f.require(isInt(ticks) && ticks >= 0 && isInt(rate) && rate > 0, 'birth_ticks');
      if (isInt(ticks) && isInt(rate) && rate > 0) f.require(BigInt(bl) === BigInt(ticks) * 1000000000n / BigInt(rate) && BigInt(bh) === ((BigInt(ticks) + 1n) * 1000000000n + BigInt(rate) - 1n) / BigInt(rate), 'birth_tick_interval');
      f.require(isInt(birth) && bl <= birth && birth <= bh, 'app_birth');
    }
  }
  f.require(ownership.app_process?.upid !== ownership.compositor_process?.upid, 'same_process_roles');
  const stats = extraction.stats ?? [];
  for (const row of stats) {
    const value = integer(row.value);
    if (value !== 0 && (['error', 'data_loss'].includes(row.severity) || /error|loss|lost|drop|discard|overwrit|unpaired|failed|truncat|invalid|corrupt|parse/i.test(row.name ?? ''))) f.add('trace_loss_or_error', { stat: row });
  }
  const flush = stats.filter(r => r.name === 'traced_final_flush_succeeded');
  f.require(flush.length > 0 && flush.every(r => integer(r.value) !== null && integer(r.value) > 0), 'final_flush_evidence');
}
export function membership(start, end, block) {
  if (block == null || start == null || end == null) return 'unknown';
  const [sl, su] = bounds(block.start), [el, eu] = bounds(block.end);
  if (end < sl || start > eu) return 'outside';
  if (su <= start && start <= end && end <= el) return 'definite';
  return 'boundary_ambiguous';
}
export function distribution(samples) {
  const values = samples.map(s => s.overrun_ns).sort((a, b) => a < b ? -1 : a > b ? 1 : 0);
  if (!values.length) return { count: 0, min_ns: null, p50_ns: null, p95_ns: null, p99_ns: null, max_ns: null, positive_overrun_count: 0 };
  return { count: values.length, min_ns: values[0], max_ns: values.at(-1), ...Object.fromEntries([50, 95, 99].map(p => ['p' + p + '_ns', values[Math.ceil(values.length * p / 100) - 1]])), positive_overrun_count: values.filter(v => v > 0).length };
}
export function frames(extraction, ownership, block, f) {
  const args = new Map(), ids = new Map(), records = [];
  for (const [index, row] of (extraction.args ?? []).entries()) push(args, integer(row.arg_set_id), [index, row]);
  for (const r of extraction.events ?? []) { const id = integer(r.id); ids.set(id, (ids.get(id) ?? 0) + 1); }
  for (const [index, row] of (extraction.events ?? []).entries()) {
    const kind = row.track_type;
    if (![ACTUAL, EXPECTED].includes(kind) && !String(kind).includes('frame_timeline')) continue;
    const errors = [], aa = args.get(integer(row.arg_set_id)) ?? [];
    const r = { raw_index: index, row, args: aa.map(([, a]) => a), arg_indices: aa.map(([i]) => i), issues: errors };
    try {
      Object.assign(r, { id: integer(row.id), upid: integer(row.track_upid), ts: integer(row.ts), dur: integer(row.dur) });
      if (r.id === null || r.id < 0) errors.push('invalid_slice_id');
      if (ids.get(r.id) !== 1) errors.push('duplicate_slice_id');
      if (r.upid === null || row.thread_upid != null && integer(row.thread_upid) !== r.upid) errors.push('track_process_identity');
      if (![ACTUAL, EXPECTED].includes(kind)) errors.push('unknown_track_family');
      r.kind = kind === ACTUAL ? 'actual' : kind === EXPECTED ? 'expected' : 'unknown';
      r.end = r.ts !== null && r.dur !== null && r.dur >= 0 ? add(r.ts, r.dur) : null;
      if (r.end === null) errors.push('unfinished_or_invalid_slice');
      const bykey = new Map();
      for (const a of r.args) push(bykey, a.key, a);
      for (const [key, group] of bykey) if (group.length !== 1) errors.push('duplicate_argument:' + key);
      function arg(key, numeric = false) {
        const group = bykey.get(key) ?? []; if (group.length !== 1) return null;
        const a = group[0], column = numeric ? 'int_value' : 'string_value';
        if (a.value_type !== (numeric ? 'int' : 'string') || a[column] == null || ['int_value', 'string_value', 'real_value'].some(c => c !== column && a[c] != null)) { errors.push('argument_type:' + key); return null; }
        return numeric ? integer(a[column]) : a[column];
      }
      r.surface_token = arg('Surface frame token', true); r.display_token = arg('Display frame token', true);
      r.layer = arg('Layer name'); r.present_type = arg('Present type'); r.prediction_type = arg('Prediction type');
      r.shape = bykey.has('Surface frame token') ? 'surface' : 'display';
      if (r.display_token === null || r.display_token <= 0) errors.push('invalid_display_token');
      if (r.shape === 'surface' && (r.surface_token === null || r.surface_token <= 0 || !r.layer)) errors.push('invalid_surface_identity');
      if (r.shape === 'display' && bykey.has('Layer name')) errors.push('unexpected_display_layer');
      if (r.kind === 'actual') {
        if (!GOOD_PRESENT.includes(r.present_type)) errors.push('dropped_or_unknown_presentation');
        if (r.prediction_type !== 'Valid Prediction') errors.push('invalid_or_expired_prediction');
      }
      r.membership = membership(r.ts, r.end, block);
    } catch (error) { errors.push('invalid_row:' + error.message); r.membership = 'unknown'; }
    records.push(r);
  }
  const app = ownership.app_process?.upid, compositor = ownership.compositor_process?.upid, layer = ownership.layer?.name;
  const surfaces = new Map(), displays = new Map(), unowned = [];
  for (const r of records) {
    if (r.upid === app && r.shape === 'surface' && r.layer === layer) push(surfaces, r.surface_token, r);
    else if (r.upid === compositor && r.shape === 'display') push(displays, r.display_token, r);
    else {
      unowned.push(r.raw_index);
      if ([app, compositor].includes(r.upid) && r.membership !== 'outside') {
        if (r.upid === app && r.shape === 'surface' && r.layer && r.layer !== layer && !r.issues.length) continue;
        f.add('unresolved_owned_frame', { raw_index: r.raw_index, reasons: r.issues });
      } else if (r.upid == null && r.membership !== 'outside') f.add('unknown_frame_ownership', { raw_index: r.raw_index });
    }
  }
  const joins = [], app_samples = [], display_samples = [], display_refs = new Map();
  function joined(group, endpoint, token) {
    const actual = group.filter(r => r.kind === 'actual'), expected = group.filter(r => r.kind === 'expected');
    const item = { endpoint, token: token ?? null, actual_indices: actual.map(r => r.raw_index), expected_indices: expected.map(r => r.raw_index), issues: [], overrun_ns: null, membership: group.length && group.every(r => r.membership === 'outside') ? 'outside' : 'unknown' };
    for (const r of group) item.issues.push(...r.issues.map(reason => ({ raw_index: r.raw_index, reason })));
    if (actual.length !== 1 || expected.length !== 1) item.issues.push({ reason: 'join_cardinality', actual: actual.length, expected: expected.length });
    else {
      const a = actual[0], e = expected[0];
      if (a.end != null && e.end != null) {
        item.membership = membership(min(a.ts, e.ts), max(a.end, e.end), block);
        if (!item.issues.length) Object.assign(item, { overrun_ns: sub(a.end, e.end), actual_end_ns: a.end, expected_end_ns: e.end });
      }
    }
    if (item.membership === 'boundary_ambiguous') item.issues.push({ reason: 'boundary_ambiguous' });
    if (item.membership !== 'outside' && item.issues.length) f.add('frame_join_incomplete', { endpoint, token: token ?? null, reasons: item.issues });
    joins.push(item); return [item, actual, expected];
  }
  for (const [token, group] of surfaces) {
    const [item, actual, expected] = joined(group, 'app_completion', token);
    item.join_key = [app, layer, token]; item.actual_display_tokens = actual.map(r => r.display_token ?? null); item.expected_display_tokens = expected.map(r => r.display_token ?? null);
    if (item.membership === 'definite' && !item.issues.length) app_samples.push(item);
    for (const r of actual) if (r.membership !== 'outside') push(display_refs, r.display_token, { surface_token: token ?? null, raw_index: r.raw_index });
  }
  for (const [token, refs] of display_refs) {
    const [item] = joined(displays.get(token) ?? [], 'display_presentation', token);
    item.join_key = [compositor, token]; item.surface_references = refs;
    if (item.membership === 'definite' && !item.issues.length) display_samples.push(item);
  }
  f.require(app_samples.length > 0, 'no_complete_app_samples'); f.require(display_samples.length > 0, 'no_complete_display_samples');
  return { frame_rows: records, unowned_frame_indices: unowned, joins,
    unreferenced_display_indices: [...displays].filter(([token]) => !display_refs.has(token)).flatMap(([, group]) => group.map(r => r.raw_index)),
    app_completion: { distribution: distribution(app_samples), samples: app_samples }, display_presentation: { distribution: distribution(display_samples), samples: display_samples },
    denominators: { all_frame_rows: records.length, surface_groups: surfaces.size, referenced_display_tokens: display_refs.size, complete_app_samples: app_samples.length, complete_display_samples: display_samples.length } };
}
export function analyze({ extraction, manifest, ledger, result, capture, ownership, pins, input_issues = [] }) {
  const f = new Findings(); f.items.push(...input_issues);
  const out = { schema: 'control-external-frame-report-v1', policy: POLICY, status: 'INCOMPLETE', performance_acceptance: false, campaign_acceptance: false, cpu_confidence_satisfied: false, app_causality: false, transition_frame_causality: false, input_pins: pins,
    attempt_id: manifest?.attempt_id, pair_id: manifest?.pair_id, arm: manifest?.arm, manifest, capture, ownership, issues: f.items,
    trust_boundary: 'Hash-bound external receipts assert capture/identity/window-layer facts; this reader checks consistency, not device truth.' };
  try {
    const controller = validate_ledger(manifest, ledger, result, pins, f); out.controller = controller;
    validate_context(extraction, manifest, capture, ownership, pins, controller.block, f);
    out.frames = frames(extraction, ownership, controller.block, f); out.trace_stats = extraction.stats ?? [];
  } catch (error) { f.add('invalid_input', { error: error.message }); }
  out.status = f.items.length ? 'INCOMPLETE' : 'DESCRIPTIVE_COMPLETE'; return out;
}
export function checked_file(descriptor, base, relative = false) {
  if (!object(descriptor) || !['path', 'sha256', 'bytes'].every(k => Object.hasOwn(descriptor, k)) || typeof descriptor.path !== 'string') throw Error('Incomplete file descriptor');
  const p = descriptor.path;
  if (relative && (path.isAbsolute(p) || p.split(path.sep).includes('..'))) throw Error('Evidence must be an in-attempt relative path');
  const resolved = fs.realpathSync(path.resolve(base, p)), root = fs.realpathSync(base);
  if (relative && resolved !== root && !resolved.startsWith(root + path.sep)) throw Error('Evidence escaped attempt');
  const actual = pin(resolved);
  if (descriptor.sha256 !== actual.sha256 || !isInt(descriptor.bytes) || descriptor.bytes !== actual.bytes) throw Error('File hash/size mismatch: ' + resolved);
  return actual;
}
export function load_inputs(envelope_path) {
  const envelope_pin = pin(envelope_path), envelope = read_json(envelope_path);
  if (envelope.schema !== 'control-external-frame-report-inputs-v1') throw Error('Unsupported inputs schema');
  const base = path.dirname(fs.realpathSync(envelope_path)), pins = { envelope: envelope_pin }, documents = {}, issues = [], observed = [];
  for (const name of ['manifest', 'ledger', 'result', 'capture', 'ownership', 'extraction']) {
    const descriptor = checked_file(envelope[name], base); pins[name] = descriptor; observed.push(descriptor);
    const raw = read_text(descriptor.path);
    if (name === 'ledger') {
      const rows = []; if (!raw.endsWith('\n')) issues.push({ code: 'partial_ledger_line' });
      const lines = raw.split(/\r\n|\n|\r/); if (lines.at(-1) === '') lines.pop();
      for (const [index, line] of lines.entries()) {
        try { rows.push(strict_json(line)); } catch (error) { issues.push({ code: 'malformed_ledger_line', line: index, error: error.message }); }
      }
      documents[name] = rows;
    } else documents[name] = strict_json(raw);
  }
  for (const [name, rows] of [['ledger', documents.ledger], ['capture', [documents.capture]], ['ownership', [documents.ownership, documents.ownership.layer ?? {}]]]) {
    const evidence_base = path.dirname(pins[name].path);
    for (const row of rows) {
      if (object(row) && Object.hasOwn(row, 'evidence') && !Array.isArray(row.evidence)) { issues.push({ code: 'evidence_binding', document: name, error: 'Evidence must be an array' }); continue; }
      for (const item of object(row) ? row.evidence ?? [] : []) {
        try { observed.push(checked_file(item, evidence_base, true)); } catch (error) { issues.push({ code: 'evidence_binding', document: name, error: error.message }); }
      }
    }
  }
  const raw = documents.extraction;
  try {
    if (raw.extractor?.sha256 !== pin(X.SOURCE_FILE).sha256) throw Error('Extraction source differs from this query specification');
    const receipts = raw.query_receipts ?? [], labels = receipts.map(r => r.label);
    if (new Set(labels).size !== labels.length) throw Error('Duplicate query receipts');
    const indexed = new Map(receipts.map(r => [r.label, r])), consumed = [], query_base = path.dirname(pins.extraction.path);
    const replayed = X.queries((label, sql, columns) => {
      const receipt = indexed.get(label); consumed.push(label); const expected_sql = X.encoded_sql(sql, columns);
      if (receipt?.exit_code !== 0 || receipt.outcome !== 'terminal_observed') throw Error('Nonterminal or failed query: ' + label);
      const argv = receipt.argv ?? [];
      if (argv.length !== 4 || !equal(argv.slice(1, 3), ['-Q', expected_sql]) || argv[0] !== raw.processor?.path || argv[3] !== raw.trace?.path) throw Error('Query command mismatch: ' + label);
      for (const name of ['sql', 'stdout', 'stderr']) observed.push(checked_file(receipt[name], query_base));
      if (read_text(observed.at(-3).path) !== expected_sql + ';\n') throw Error('Saved SQL differs: ' + label);
      return X.decode_csv(read_text(observed.at(-2).path), columns);
    });
    if (!equal([...consumed].sort(), [...labels].sort()) || Object.entries(replayed).some(([k, v]) => !equal(raw[k], v))) throw Error('Extraction differs from saved query rows/labels');
  } catch (error) { issues.push({ code: 'query_evidence_binding', error: error.message }); }
  observed.push(checked_file(documents.capture.trace, path.dirname(pins.capture.path)));
  return { documents, pins, issues, observed };
}
export function main(argv = process.argv.slice(2)) {
  const a = X.cli_args(argv, ['inputs', 'output']);
  if (!a) { console.log('node report.mjs --inputs PATH --output NEW_EXTERNAL/.tmp/REPORT'); return 0; }
  const output = X.output_path(a.output); let out;
  try {
    const { documents, pins, issues, observed } = load_inputs(a.inputs);
    out = analyze({ ...documents, pins, input_issues: issues });
    for (const descriptor of [pins.envelope, ...observed]) if (!equal(pin(descriptor.path), descriptor)) { out.issues.push({ code: 'input_changed', path: descriptor.path }); out.status = 'INCOMPLETE'; }
    out.observed_evidence = observed; out.reader = pin(SOURCE_FILE);
  } catch (error) { out = { schema: 'control-external-frame-report-v1', status: 'INCOMPLETE', performance_acceptance: false, issues: [{ code: 'input_load_failure', error: error.message }] }; }
  fs.mkdirSync(path.dirname(output), { recursive: true }); write_json(output, out);
  console.log(X.stringify({ report: pin(output), status: out.status, performance_acceptance: false }, 0)); return out.status === 'DESCRIPTIVE_COMPLETE' ? 0 : 2;
}
if (X.is_main(import.meta.url)) X.run_cli(main);
