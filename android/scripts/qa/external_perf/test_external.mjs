/** Synthetic host controls only; no device, real processor, network or JVM. */
import assert from 'node:assert/strict';
import { test, before, after, mock } from 'node:test';
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import net from 'node:net';
import child_process from 'node:child_process';
import { syncBuiltinESMExports } from 'node:module';
import { DatabaseSync } from 'node:sqlite';
import * as X from './extract.mjs';
import * as R from './report.mjs';
import * as P from './pair.mjs';

// Only the focused entry-point controls may launch this Node binary, with invalid
// arguments or import-only code. All analysis/process hooks remain blocked.
const node_cli_spawn = child_process.spawnSync.bind(child_process);
const root = path.resolve(process.env.EXTERNAL_TEST_OUTPUT ?? '/dev/shm/.tmp/external-perf-hosttests');
// Resolve output ancestry before creating even the test root.
X.output_path(path.join(root, `synthetic-${process.pid}-${Date.now()}`));
fs.mkdirSync(root, { recursive: true });
const RUN = fs.mkdtempSync(path.join(root, 'synthetic-'));
console.log('Synthetic retained output:', RUN);
before(() => {
  mock.method(net.Socket.prototype, 'connect', () => { throw Error('network forbidden'); });
  for (const key of ['spawn', 'spawnSync', 'exec', 'execSync', 'execFile', 'execFileSync', 'fork']) mock.method(child_process, key, () => { throw Error('process execution forbidden'); });
  syncBuiltinESMExports();
});
after(() => { mock.restoreAll(); syncBuiltinESMExports(); });
const clone = v => X.strict_json(X.stringify(v));
const descriptor = (p = 'evidence.txt') => ({ path: p, sha256: 'a'.repeat(64), bytes: 4 });
function fixture() {
  const identity = { package: R.PACKAGE, apk_sha256: R.CANDIDATE, source_revision: R.SOURCE, library_revision: R.LIBRARY, boot_id: 'synthetic-boot', uid: 11519, pid: 456, process_start_ticks: 10, clock_ticks_per_second: 100, process_start_boottime_ns: { lower_ns: 100000000, upper_ns: 110000000 }, task: 78, activity: 'activity-token', window: 'window-token', component: R.PACKAGE + '/dev.aicore.app.phone.PhoneActivity' };
  const manifest = { schema: 'control-external-navigation-ledger-v1', attempt_id: 'synthetic-candidate', pair_id: 'synthetic-pair', arm: 'candidate', controller_sha256: 'c'.repeat(64), profile_sha256: 'd'.repeat(64), admission_sha256: 'e'.repeat(64), identity,
    transport: { serial: 'synthetic-usb', usb: '3-2', transport_id: 7 }, caller: { host_uid: 1000, device_uid: 2000, user: 0, sdk: 36, selinux_context: 'synthetic' },
    geometry: { rect: [40, 300, 1040, 1900], density_dpi: 421, rotation: 0, display_id: 0, screenshot_size: [1080, 2400] }, workload: { cycles: 100, transitions: 200, return_settle_ms: 250 }, policy: { retry_allowed: false }, visual: { home: { tap: [80, 400] }, settings: { tap: [80, 500] } }, performance_acceptance: false };
  const ledger = []; let now = 1000000000;
  function row(event, tid, detail, elapsed = 10000000) {
    const low = now; now += elapsed;
    ledger.push({ seq: ledger.length, event, transition_id: tid, cycle: tid === null ? null : Math.floor(tid / 2), direction: tid === null ? null : tid % 2 ? 'settings_to_home' : 'home_to_settings', status: event === 'dispatch' ? 'unknown' : 'ok', boottime: event === 'dispatch' ? null : { lower_ns: low, upper_ns: now }, host_monotonic_ns: now + 900000000000, evidence: event === 'dispatch' ? [] : [descriptor()], detail });
  }
  row('block_start', null, {});
  for (let tid = 0; tid < 200; tid++) {
    const before = now;
    row('dispatch', tid, { argv: ['/system/bin/input', '-d', '0', 'tap', '80', tid % 2 ? '500' : '400'], submission: 'may_not_have_started' });
    row('guard', tid, { stage: 'before' }); row('visual', tid, { stage: 'before', state: tid % 2 ? 'settings' : 'home', matched: true });
    row('ack', tid, { exit_code: 0, drained: true }); ledger.at(-1).boottime.lower_ns = before;
    row('guard', tid, { stage: 'after' }); row('visual', tid, { stage: 'after', state: tid % 2 ? 'home' : 'settings', matched: true });
    if (tid % 2) row('settle', tid, { requested_ms: 250, elapsed_host_ns: 250000000 }, 250000000);
  }
  row('block_end', null, { transitions_completed: 200 });
  const pins = { manifest: descriptor(), ledger: descriptor() };
  const result = { schema: 'control-external-navigation-result-v1', attempt_id: manifest.attempt_id, manifest_sha256: 'a'.repeat(64), ledger_sha256: 'a'.repeat(64), ledger_rows: ledger.length, transitions_acked: 200, transitions_completed: 200, status: 'complete', errors: [], unknown_outcome: false, performance_acceptance: false, retry_allowed: false };
  const trace = descriptor('trace.synthetic');
  const capture = { schema: 'control-external-frame-capture-v2', manifest_sha256: 'a'.repeat(64), trace, boot_id: 'synthetic-boot', machine_id: null, trace_clock_id: 6,
    started_boottime: { lower_ns: 800000000, upper_ns: 900000000 }, stopped_boottime: { lower_ns: now + 10000000, upper_ns: now + 20000000 }, start_acknowledged: true, stop_acknowledged: true, flush_succeeded: true, producer_continuity_verified: true, natural_completion: true, truncated: false, max_file_size_bytes: null, buffer_bytes: 16777216, max_duration_ms: null, errors: [], evidence: [descriptor()] };
  const app = { upid: 71, pid: 456, uid: 11519, start_ts: 105000000, end_ts: null, machine_id: null }, sf = { upid: 72, pid: 234, uid: 1000, start_ts: 20000000, end_ts: null, machine_id: null };
  const ownership = { schema: 'control-external-frame-ownership-v1', manifest_sha256: 'a'.repeat(64), trace_sha256: 'a'.repeat(64), boot_id: 'synthetic-boot', machine_id: null, trace_clock_id: 6, identity: clone(identity), app_process: app, compositor_process: sf,
    layer: { name: 'Exact layer #77', generation: 'synthetic-generation', valid_boottime: { lower_ns: 900000000, upper_ns: now + 10000000 }, evidence: [descriptor()] }, window_to_layer_verified: true, process_birth_verified: true, machine_verified: true, instrumentation_absent: true, errors: [], evidence: [descriptor()] };
  const extraction = { schema: 'control-external-frame-extraction-v1', complete: true, inputs_unchanged: true, issues: [], processor: { path: 'synthetic-v49', sha256: X.PROCESSOR_SHA256 }, trace, events: [], args: [], process: [{ ...app, name: 'app' }, { ...sf, name: 'surfaceflinger' }], metadata: [{ name: 'trace_time_clock_id', int_value: '6', str_value: null }], clock_snapshot: [], trace_bounds: [{ start_ts: '800000000', end_ts: String(now + 20000000) }], stats: [{ name: 'traced_final_flush_succeeded', idx: 0, severity: 'info', source: 'trace', value: '1' }] };
  add_frame(extraction, 1, R.EXPECTED, 71, 1100000000, 10000000, 100, 200, 'Exact layer #77');
  add_frame(extraction, 2, R.ACTUAL, 71, 1100000000, 20000000, 100, 201, 'Exact layer #77');
  add_frame(extraction, 3, R.EXPECTED, 72, 1115000000, 10000000, null, 201);
  add_frame(extraction, 4, R.ACTUAL, 72, 1115000000, 25000000, null, 201);
  return { extraction, manifest, ledger, result, capture, ownership, pins };
}
function add_frame(x, id, family, upid, ts, dur, surface, display, layer = null) {
  x.events.push({ id: String(id), ts: String(ts), dur: String(dur), track_type: family, track_id: String(id), track_name: 'frame', track_upid: String(upid), thread_upid: null, name: String(surface ?? display), arg_set_id: String(id) });
  function arg(key, value) { const numeric = X.isInt(value); x.args.push({ arg_set_id: String(id), key, int_value: numeric ? String(value) : null, string_value: numeric ? null : value, real_value: null, value_type: numeric ? 'int' : 'string' }); }
  if (surface !== null) { arg('Surface frame token', surface); arg('Layer name', layer); }
  arg('Display frame token', display);
  if (family === R.ACTUAL) { arg('Present type', 'Late Present'); arg('Prediction type', 'Valid Prediction'); }
}
const row = (f, event, tid = 0, stage = null) => f.ledger.find(r => r.event === event && r.transition_id === tid && (stage === null || r.detail.stage === stage));
function good(f) { const out = R.analyze(f); assert.deepEqual(out.issues, []); assert.equal(out.status, 'DESCRIPTIVE_COMPLETE'); assert.equal(out.performance_acceptance, false); return out; }
function bad(f, code) { const out = R.analyze(f); assert.equal(out.status, 'INCOMPLETE'); assert.equal(out.performance_acceptance, false); if (code) assert(out.issues.some(i => i.code === code), X.stringify(out.issues)); return out; }
function mutations(name, cases, code) { for (const [label, mutate] of Object.entries(cases)) test(name + ': ' + label, () => { const f = fixture(); mutate(f); bad(f, code); }); }

test('complete 200-transition workload, overlapping ack intervals, independent endpoints and no acceptance', () => {
  const f = fixture(), out = good(f);
  assert.equal(out.controller.transitions_acked, 200); assert.equal(out.controller.transitions_completed, 200);
  assert.equal(out.frames.app_completion.distribution.p95_ns, 10000000); assert.equal(out.frames.display_presentation.distribution.p95_ns, 15000000);
  for (const k of ['performance_acceptance', 'campaign_acceptance', 'cpu_confidence_satisfied', 'app_causality', 'transition_frame_causality']) assert.equal(out[k], false);
  assert.deepEqual(out.frames.joins[0].expected_display_tokens, [200]); assert.deepEqual(out.frames.joins[0].actual_display_tokens, [201]);
  assert.equal(row(f, 'dispatch').boottime, null);
});
test('guard and visual work remains in full-block distribution', () => {
  const f = fixture(), x = f.extraction;
  add_frame(x, 5, R.EXPECTED, 71, 1020000000, 1000000, 101, 202, 'Exact layer #77'); add_frame(x, 6, R.ACTUAL, 71, 1020000000, 2000000, 101, 202, 'Exact layer #77');
  add_frame(x, 7, R.EXPECTED, 72, 1021000000, 1000000, null, 202); add_frame(x, 8, R.ACTUAL, 72, 1021000000, 2000000, null, 202);
  assert.equal(good(f).frames.app_completion.distribution.count, 2);
});
test('shared display counted once with all surface relations', () => {
  const f = fixture(); add_frame(f.extraction, 5, R.EXPECTED, 71, 1101000000, 10000000, 101, 201, 'Exact layer #77'); add_frame(f.extraction, 6, R.ACTUAL, 71, 1101000000, 15000000, 101, 201, 'Exact layer #77');
  const out = good(f); assert.equal(out.frames.app_completion.distribution.count, 2); assert.equal(out.frames.display_presentation.distribution.count, 1); assert.equal(out.frames.display_presentation.samples[0].surface_references.length, 2);
});
test('equal duplicate expected rows are ambiguous, never deduplicated', () => {
  const f = fixture(); add_frame(f.extraction, 5, R.EXPECTED, 71, 1100000000, 10000000, 100, 200, 'Exact layer #77');
  const out = bad(f, 'frame_join_incomplete'); assert.equal(out.frames.app_completion.distribution.count, 0); assert.deepEqual(out.frames.joins[0].expected_indices, [0, 4]);
});
test('duplicate display actual has no favorable selection', () => { const f = fixture(); add_frame(f.extraction, 5, R.ACTUAL, 72, 1115000000, 1, null, 201); assert.equal(bad(f).frames.display_presentation.distribution.count, 0); });
test('duplicate slices and arguments remain visible', () => {
  const f = fixture(); f.extraction.events.push(clone(f.extraction.events[1])); f.extraction.args.push(clone(f.extraction.args[0])); const out = bad(f);
  assert.equal(out.frames.frame_rows.length, 5); assert(out.frames.frame_rows.some(r => r.issues.includes('duplicate_argument:Surface frame token')));
});
test('another layer expected row is not borrowed', () => { const f = fixture(); f.extraction.args[1].string_value = 'Other layer'; assert.equal(bad(f).frames.app_completion.distribution.count, 0); });
mutations('process identity', {
  duplicate: f => f.extraction.process.push(clone(f.extraction.process[0])), missing_birth: f => f.extraction.process[0].start_ts = null,
  wrong_birth: f => f.extraction.process[0].start_ts = 200000000, uid: f => f.extraction.process[0].uid = 999, machine: f => f.extraction.process[0].machine_id = 2,
  boolean: f => f.ownership.app_process.upid = true, tick_interval: f => f.manifest.identity.process_start_boottime_ns.upper_ns++, lifetime: f => f.ownership.app_process.end_ts = 1100000000,
});
mutations('frame omissions and invalid fields', {
  missing_display: f => f.extraction.events.pop(), unfinished: f => f.extraction.events[1].dur = '-1', missing_id: f => f.extraction.events[1].id = null,
  dropped: f => f.extraction.args.find(a => a.arg_set_id === '2' && a.key === 'Present type').string_value = 'Dropped Frame',
  unknown: f => f.extraction.args.find(a => a.arg_set_id === '2' && a.key === 'Present type').string_value = 'Unknown Present',
  expired: f => f.extraction.args.find(a => a.arg_set_id === '2' && a.key === 'Prediction type').string_value = 'Expired Prediction',
  real_token: f => Object.assign(f.extraction.args.find(a => a.arg_set_id === '2' && a.key === 'Surface frame token'), { int_value: null, real_value: '100.0', value_type: 'real' }),
  unknown_owner: f => f.extraction.events[1].track_upid = null,
});
mutations('clock and coverage', {
  clock3: f => f.extraction.metadata[0].int_value = '3', duplicate_clock: f => f.extraction.metadata.push(clone(f.extraction.metadata[0])), boot: f => f.capture.boot_id = 'other',
  missing_machine: f => delete f.ownership.machine_id, generation: f => f.ownership.layer.valid_boottime.upper_ns = 1100000000,
  capture_gap: f => f.capture.started_boottime.upper_ns = 1100000000, trace_gap: f => f.extraction.trace_bounds[0].end_ts = '1100000000',
});
for (const name of ['frame_timeline_event_parser_errors', 'traced_buf_bytes_overwritten', 'traced_final_flush_failed', 'data_dropped', 'unpaired_frame', 'corrupt_packet']) test('retained trace failure: ' + name, () => { const f = fixture(); f.extraction.stats.push({ name, idx: 0, severity: 'info', source: 'trace', value: '1' }); bad(f, 'trace_loss_or_error'); });
mutations('final flush required', { missing: f => f.extraction.stats = [], zero: f => f.extraction.stats[0].value = '0', receipt: f => f.capture.flush_succeeded = false });
test('trace file size is unbounded; truncation still rejected', () => { const f = fixture(); f.extraction.trace.bytes = 16777216 * 9; good(f); f.capture.truncated = true; bad(f, 'trace_truncation_or_empty'); });
mutations('capture allocation and no caps', {
  file_cap: f => f.capture.max_file_size_bytes = 16777216, duration_cap: f => f.capture.max_duration_ms = 15000, missing_cap: f => delete f.capture.max_file_size_bytes,
  missing_duration: f => delete f.capture.max_duration_ms, legacy: f => f.capture.file_limit_bytes = 16777216, old_schema: f => f.capture.schema = 'control-external-frame-capture-v1',
  zero_buffer: f => f.capture.buffer_bytes = 0, bool_buffer: f => f.capture.buffer_bytes = true, missing_buffer: f => delete f.capture.buffer_bytes,
});
test('boundary ambiguity never cropped', () => {
  const f = fixture(); f.ledger[0].boottime.upper_ns = 1105000000; const out = bad(f, 'frame_join_incomplete'); assert.equal(out.frames.joins[0].membership, 'boundary_ambiguous'); assert.equal(out.frames.app_completion.distribution.count, 0);
});
test('membership includes endpoints and retains unknown/outside', () => {
  const block = { start: { lower_ns: 10, upper_ns: 20 }, end: { lower_ns: 80, upper_ns: 90 } };
  assert.equal(R.membership(20, 80, block), 'definite'); assert.equal(R.membership(10, 80, block), 'boundary_ambiguous'); assert.equal(R.membership(0, 9, block), 'outside'); assert.equal(R.membership(null, 80, block), 'unknown');
});
mutations('ledger dispatch inventory', {
  duplicate: f => f.ledger.splice(2, 0, clone(row(f, 'dispatch'))), missing: f => f.ledger.splice(1, 1), after_ack: f => row(f, 'dispatch').seq = row(f, 'ack').seq + 1,
  point: f => row(f, 'dispatch').detail.argv[4] = '81', failure: f => row(f, 'ack').status = 'unknown', host_order: f => row(f, 'ack').host_monotonic_ns = 0,
});
mutations('ack visual guard settle failures', {
  ack: f => row(f, 'ack').detail.drained = false, wrong_destination: f => row(f, 'visual', 0, 'after').detail.state = 'home',
  visual_before_only: f => row(f, 'visual', 0, 'after').detail.stage = 'before', guard_missing: f => f.ledger.splice(f.ledger.indexOf(row(f, 'guard', 0, 'after')), 1),
  short_settle: f => row(f, 'settle', 1).detail.elapsed_host_ns = 249999999, null_ack: f => row(f, 'ack').boottime = null,
});
test('failed prefix and missing end never repaired', () => { const f = fixture(); f.ledger = f.ledger.slice(0, 5); Object.assign(f.result, { status: 'unknown', unknown_outcome: true, errors: ['transport'], ledger_rows: 5 }); assert.equal(bad(f, 'block_cardinality').controller.block, null); });
mutations('manifest workload and result binding', {
  pin: f => f.result.manifest_sha256 = 'f'.repeat(64), count: f => f.result.transitions_completed = 199, candidate: f => f.manifest.identity.apk_sha256 = 'f'.repeat(64), source: f => f.manifest.identity.source_revision = 'f'.repeat(40),
  tap: f => f.manifest.visual.home.tap = [0, 0], workload: f => f.manifest.workload.transitions = 199, settle: f => f.manifest.workload.return_settle_ms = 249, geometry: f => f.manifest.geometry.density_dpi = 420,
});
test('explicit other layers and unreferenced displays retained outside selected denominator', () => {
  const f = fixture(), x = f.extraction;
  add_frame(x, 5, R.EXPECTED, 71, 1100000000, 10000000, 444, 999, 'Other window'); add_frame(x, 6, R.ACTUAL, 71, 1100000000, 20000000, 444, 999, 'Other window'); add_frame(x, 7, R.ACTUAL, 72, 1100000000, 20000000, null, 999);
  const out = good(f); assert.deepEqual(out.frames.unowned_frame_indices, [4, 5]); assert.deepEqual(out.frames.unreferenced_display_indices, [6]); assert.equal(out.frames.app_completion.distribution.count, 1);
});
test('nearest rank retains slow outliers, negative and zero overruns', () => {
  const d = R.distribution([...Array(18).fill(1), 100, 1000].map(overrun_ns => ({ overrun_ns }))); assert.equal(d.p95_ns, 100); assert.equal(d.p99_ns, 1000);
  assert.equal(R.distribution([{ overrun_ns: -1 }, { overrun_ns: 0 }, { overrun_ns: 1 }]).positive_overrun_count, 1); assert.equal(R.distribution([]).p50_ns, null);
});
test('strict JSON rejects duplicate escaped keys, invalid syntax and nonfinite numbers', () => {
  for (const raw of ['{"x":1,"x":1}', '{"x":1,"\\u0078":2}', '{"x":NaN}', '{"x":Infinity}', '{"x":1e999}', '[1,]', '{"x":1,}', '01', '1 2', '"unterminated', '"a\nb"']) assert.throws(() => X.strict_json(raw), undefined, raw);
  const v = X.strict_json('{"__proto__":{"polluted":true},"n":9223372036854775001,"real":1.0,"s":"a\\n\\\"雪"}');
  assert.equal(v.n, 9223372036854775001n); assert.equal({}.polluted, undefined); assert.equal(X.isInt(v.real), false); assert.deepEqual(X.strict_json(X.stringify(v)), v);
  assert.throws(() => R.bounds({ lower_ns: v.real, upper_ns: 2 })); assert.throws(() => X.integer(9007199254740992)); assert.throws(() => X.integer(true)); assert.throws(() => X.integer('1e3'));
});
test('exact int64 frame tokens, timestamps and endpoint subtraction survive JSON', () => {
  const f = fixture(), x = f.extraction, shift = 9223372036854775000n;
  for (const event of x.events) event.ts = String(BigInt(event.ts) + shift);
  for (const a of x.args) if (['Surface frame token', 'Display frame token'].includes(a.key)) a.int_value = String(BigInt(a.int_value) + shift);
  const finding = new R.Findings(), block = { start: { lower_ns: shift, upper_ns: shift }, end: { lower_ns: shift + 2000000000n, upper_ns: shift + 2000000000n } };
  const out = R.frames(x, f.ownership, block, finding); assert.deepEqual(finding.items, []); assert.equal(out.app_completion.distribution.p95_ns, 10000000); assert.equal(out.joins[0].token, shift + 100n); assert.deepEqual(X.strict_json(X.stringify(out)), out);
});
function sql_query(db, sql, columns) {
  const stmt = db.prepare(X.encoded_sql(sql, columns)); stmt.setReadBigInts(true);
  return X.decode_csv(columns.join(',') + '\n' + stmt.all().map(r => columns.map(c => r[c] ?? '[NULL]').join(',') + '\n').join(''), columns);
}
test('SQLite query source preserves every int64, Unicode, newline, duplicate and snapshot', () => {
  const db = new DatabaseSync(':memory:');
  try {
    for (const [table, columns] of Object.entries(X.SCHEMA)) db.exec('CREATE TABLE ' + table + '(' + columns.map(c => '"' + c + '"').join(',') + ')');
    db.prepare('INSERT INTO __intrinsic_track VALUES(1,?,?,71,NULL)').run(R.ACTUAL, 'quoted"\ntrack 雪');
    const big = 9223372036854775001n;
    for (const id of [1, 2]) db.prepare('INSERT INTO slice VALUES(?,?,?,1,?,9)').run(id, big, -1, '"same\nname"');
    for (let i = 0; i < 2; i++) db.prepare('INSERT INTO args VALUES(9,?,?,NULL,NULL,?)').run('Surface frame token', big, 'int');
    db.prepare('INSERT INTO clock_snapshot VALUES(?,6,?,?,1,NULL)').run(big, 'BOOTTIME', big);
    const labels = [], out = X.queries((label, sql, columns) => { labels.push(label); return sql_query(db, sql, columns); });
    assert.deepEqual(out.issues, []); assert.equal(out.events.length, 2); assert.equal(out.args.length, 2); assert.equal(out.events[0].ts, String(big)); assert.equal(out.events[0].track_name, 'quoted"\ntrack 雪'); assert.equal(out.args[0].int_value, String(big)); assert.equal(out.clock_snapshot[0].clock_value, String(big)); assert(labels.includes('stats'));
    const real = sql_query(db, 'SELECT 0.12345678901234567 AS x', ['x']); assert.equal(Number(real[0].x), 0.12345678901234567);
  } finally { db.close(); }
});
test('CSV rejects column/row/hex/UTF-8 damage and preserves empty/null cells', () => {
  for (const raw of ['y\n31\n', 'x,y\n31\n', 'x\n31,32\n', 'x\n1\n', 'x\nGG\n', 'x\nFF\n', 'x\n"31\n']) assert.throws(() => X.decode_csv(raw, ['x']));
  assert.deepEqual(X.decode_csv('"x","y"\r\n"","[NULL]"\r\n', ['x', 'y']), [{ x: '', y: null }]); assert.deepEqual(X.decode_csv('x\n""\n\n', ['x']), [{ x: '' }]); assert.deepEqual(X.decode_csv('x\nEFBBBF61\n', ['x']), [{ x: '\uFEFFa' }]); assert.throws(() => X.encoded_sql('SELECT 1', ['x; DROP']));
});
test('unsupported table schema explicit, never a fallback', () => {
  const calls = [], out = X.queries((label) => { calls.push(label); return label.startsWith('schema_') ? X.SCHEMA[label.slice(7)].filter(c => c !== 'machine_id').map(name => ({ name, type: '' })) : []; });
  assert(out.issues.some(i => i.table === 'process' && i.missing.includes('machine_id'))); assert(!calls.includes('process'));
});
test('failed query retains write-ahead dispatch and raw error, with one call and no timeout', () => {
  const output = fs.mkdtempSync(path.join(RUN, 'failed-query-')); let calls = 0;
  const p = new X.Processor('/synthetic/processor', '/synthetic/trace', output, (binary, args, opts) => {
    calls++; assert.equal(binary, '/synthetic/processor'); assert.equal(args[0], '-Q'); assert(!Object.hasOwn(opts, 'timeout')); assert.equal(X.read_json(path.join(output, 'failure.dispatch.json')).outcome, 'unknown'); fs.writeSync(opts.stdio[2], 'synthetic original failure\n'); return { status: 9 };
  });
  assert.throws(() => p.query('failure', 'SELECT 1 AS x', ['x']), /Query failed/); assert.equal(calls, 1); assert.equal(X.read_json(path.join(output, 'failure.result.json')).exit_code, 9); assert.equal(X.read_text(path.join(output, 'failure.stderr')), 'synthetic original failure\n');
});
function materialize(f = fixture()) {
  const directory = fs.mkdtempSync(path.join(RUN, 'inputs-'));
  fs.writeFileSync(path.join(directory, 'evidence.txt'), 'proof', { flag: 'wx' }); fs.writeFileSync(path.join(directory, 'trace.synthetic'), 'SYNTHETIC ONLY, NOT A PERFETTO TRACE', { flag: 'wx' });
  const evidence = { ...X.pin(path.join(directory, 'evidence.txt')), path: 'evidence.txt' }, trace = { ...X.pin(path.join(directory, 'trace.synthetic')), path: 'trace.synthetic' };
  for (const r of f.ledger) if (r.evidence.length) r.evidence = [evidence];
  f.capture.evidence = [evidence]; f.ownership.evidence = [evidence]; f.ownership.layer.evidence = [evidence]; f.extraction.trace = trace; f.capture.trace = trace; f.ownership.trace_sha256 = trace.sha256;
  const receipts = [];
  const replay = X.queries((label, sql, columns) => {
    let rows = label.startsWith('schema_') ? X.SCHEMA[label.slice(7)].map(name => ({ name, type: '' })) : f.extraction[({ all_slices: 'events', slice_args: 'args' })[label] ?? label];
    rows = rows.map(r => Object.fromEntries(columns.map(c => [c, r[c] === null ? null : String(r[c])])));
    sql = X.encoded_sql(sql, columns);
    const sql_file = path.join(directory, label + '.sql'), csv_file = path.join(directory, label + '.csv'), err_file = path.join(directory, label + '.stderr');
    fs.writeFileSync(sql_file, sql + ';\n', { flag: 'wx' }); fs.writeFileSync(csv_file, columns.join(',') + '\n' + rows.map(r => columns.map(c => r[c] === null ? '[NULL]' : Buffer.from(r[c]).toString('hex').toUpperCase()).join(',') + '\n').join(''), { flag: 'wx' }); fs.writeFileSync(err_file, '', { flag: 'wx' });
    receipts.push({ label, argv: ['synthetic-v49', '-Q', sql, 'trace.synthetic'], exit_code: 0, outcome: 'terminal_observed', sql: X.pin(sql_file), stdout: X.pin(csv_file), stderr: X.pin(err_file) }); return rows;
  });
  Object.assign(f.extraction, replay, { extractor: X.pin(X.SOURCE_FILE), query_receipts: receipts });
  const write = (name, value) => { const file = path.join(directory, name + '.data'); X.write_json(file, value); return X.pin(file); };
  const manifest = write('manifest', f.manifest), ledger = path.join(directory, 'ledger.lines'); fs.writeFileSync(ledger, f.ledger.map(r => X.stringify(r, 0) + '\n').join(''), { flag: 'wx' });
  f.result.manifest_sha256 = manifest.sha256; f.result.ledger_sha256 = X.pin(ledger).sha256; f.capture.manifest_sha256 = manifest.sha256; f.ownership.manifest_sha256 = manifest.sha256;
  const envelope = { schema: 'control-external-frame-report-inputs-v1', manifest, ledger: X.pin(ledger) };
  for (const name of ['result', 'capture', 'ownership', 'extraction']) envelope[name] = write(name, f[name]);
  const file = path.join(directory, 'inputs.data'); X.write_json(file, envelope); return { directory, file, envelope };
}
function rewrite(p, value) { fs.writeFileSync(p, X.stringify(value) + '\n'); }
function rebind(m, name, mutate) { const p = m.envelope[name].path, v = X.read_json(p); mutate(v); rewrite(p, v); m.envelope[name] = X.pin(p); rewrite(m.file, m.envelope); }
function loaded(m) { const { documents, pins, issues } = R.load_inputs(m.file); return R.analyze({ ...documents, pins, input_issues: issues }); }
function quiet(fn) { const original = console.log; console.log = () => {}; try { return fn(); } finally { console.log = original; } }
test('hash-bound report command succeeds and refuses overwrite', () => {
  const m = materialize(), output = path.join(m.directory, 'report.data'), args = ['--inputs', m.file, '--output', output];
  assert.equal(quiet(() => R.main(args)), 0); assert.equal(X.read_json(output).status, 'DESCRIPTIVE_COMPLETE'); assert.throws(() => quiet(() => R.main(args)), /new owned/);
});
test('unterminated and malformed hash-bound ledger lines remain incomplete', () => {
  const m = materialize(); const p = m.envelope.ledger.path;
  fs.writeFileSync(p, X.read_text(p).trimEnd()); m.envelope.ledger = X.pin(p); rewrite(m.file, m.envelope);
  assert(loaded(m).issues.some(i => i.code === 'partial_ledger_line'));
  fs.appendFileSync(p, '\n{"bad":\n'); m.envelope.ledger = X.pin(p); rewrite(m.file, m.envelope); assert(loaded(m).issues.some(i => i.code === 'malformed_ledger_line'));
});
test('evidence hash, size, absolute path, traversal and symlink escape rejected', () => {
  const m = materialize(), p = path.join(m.directory, 'evidence.txt');
  assert.throws(() => R.checked_file(descriptor('../outside'), m.directory, true)); assert.throws(() => R.checked_file(X.pin(p), m.directory, true));
  const outside = path.join(RUN, 'outside.txt'); fs.writeFileSync(outside, 'outside', { flag: 'wx' }); fs.symlinkSync(outside, path.join(m.directory, 'escape'));
  assert.throws(() => R.checked_file({ ...X.pin(outside), path: 'escape' }, m.directory, true), /escaped/);
  assert.throws(() => R.checked_file({ ...X.pin(p), bytes: true }, m.directory)); fs.writeFileSync(p, 'changed'); assert(loaded(m).issues.some(i => i.code === 'evidence_binding'));
});
test('saved query replay rejects edited rows, SQL, source, receipts, argv and CSV hashes', () => {
  const m = materialize(), original = X.read_json(m.envelope.extraction.path);
  const cases = [v => v.events[1].dur = '1', v => v.extractor.sha256 = 'f'.repeat(64), v => v.query_receipts.push(clone(v.query_receipts[0])), v => v.query_receipts.pop(), v => v.query_receipts[0].exit_code = 9, v => v.query_receipts[0].argv[1] = '-q', v => v.query_receipts[0].stdout.sha256 = 'f'.repeat(64)];
  for (const mutate of cases) {
    rewrite(m.envelope.extraction.path, original); rebind(m, 'extraction', mutate); assert(loaded(m).issues.some(i => i.code === 'query_evidence_binding'));
  }
  rewrite(m.envelope.extraction.path, original); rebind(m, 'extraction', v => { const p = v.query_receipts[0].sql.path; fs.appendFileSync(p, '-- changed\n'); v.query_receipts[0].sql = X.pin(p); }); assert(loaded(m).issues.some(i => i.code === 'query_evidence_binding'));
});
test('actual trace digest is checked, not inferred from matching receipt strings', () => {
  const m = materialize(); fs.writeFileSync(path.join(m.directory, 'trace.synthetic'), 'tampered');
  const output = path.join(m.directory, 'failed.data'); assert.equal(quiet(() => R.main(['--inputs', m.file, '--output', output])), 2); assert.equal(X.read_json(output).issues[0].code, 'input_load_failure');
});
test('hashing detects a changed input snapshot', () => {
  const p = path.join(RUN, 'changing.txt'); fs.writeFileSync(p, 'before', { flag: 'wx' }); const original = fs.readSync; let changed = false;
  const mocked = mock.method(fs, 'readSync', (...args) => { const n = original(...args); if (!changed) { changed = true; fs.writeFileSync(p, 'after-extended'); } return n; });
  try { assert.throws(() => X.pin(p), /changed during hashing/); } finally { mocked.mock.restore(); }
});
test('report rehash detects evidence changed after load', () => {
  const m = materialize(), original = fs.statSync; let count = 0;
  const mocked = mock.method(fs, 'statSync', (p, ...args) => { if (String(p) === m.file && ++count === 3) fs.writeFileSync(path.join(m.directory, 'evidence.txt'), 'changed-after-load'); return original(p, ...args); });
  const output = path.join(m.directory, 'changed.data');
  try { assert.equal(quiet(() => R.main(['--inputs', m.file, '--output', output])), 2); assert(X.read_json(output).issues.some(i => i.code === 'input_changed')); } finally { mocked.mock.restore(); }
});
test('output confinement refuses checkout paths, symlink aliases and overwrite', () => {
  assert.throws(() => X.output_path(path.join(X.CHECKOUT, '.tmp', 'forbidden'))); assert.throws(() => X.output_path('/dev/shm/external-perf-no-tmp-output'));
  const alias = path.join(RUN, 'checkout-link'); fs.symlinkSync(X.CHECKOUT, alias); assert.throws(() => X.output_path(path.join(alias, '.tmp', 'forbidden')));
});
function pair_fixture() {
  const candidate = good(fixture()), baseline = clone(candidate); baseline.arm = 'baseline'; baseline.attempt_id = 'synthetic-baseline'; Object.assign(baseline.manifest, { arm: 'baseline', attempt_id: 'synthetic-baseline' }); Object.assign(baseline.manifest.identity, { apk_sha256: R.BASELINE, source_revision: R.BASELINE_SOURCE, library_revision: R.BASELINE_LIBRARY });
  baseline.controller.block = { start: { lower_ns: 1000000, upper_ns: 2000000 }, end: { lower_ns: 800000000, upper_ns: 900000000 } }; baseline.frames.app_completion.distribution.p95_ns = 50000000;
  for (const out of [baseline, candidate]) out.reader = X.pin(R.SOURCE_FILE); return [baseline, candidate];
}
test('pair reports signed percentile delta and separate denominators, never acceptance', () => {
  const [a, b] = pair_fixture(), out = P.compare(a, b); assert.deepEqual(out.issues, []); assert.equal(out.endpoints.app_completion.candidate_minus_baseline_ns.p95_ns, -40000000); assert.equal(out.endpoints.app_completion.baseline.count, 1);
  for (const k of ['performance_acceptance', 'campaign_acceptance', 'cpu_confidence_satisfied', 'app_causality', 'observer_cost_subtraction']) assert.equal(out[k], false);
  a.frames.app_completion.distribution.p99_ns = 9223372036854775000n; b.frames.app_completion.distribution.p99_ns = 9223372036854775001n; assert.equal(P.compare(a, b).endpoints.app_completion.candidate_minus_baseline_ns.p99_ns, 1);
});
for (const [label, mutate] of Object.entries({ order: (a) => a.controller.block.end.upper_ns = 999999999999, equal_boundary: (a, b) => a.controller.block.end.upper_ns = b.controller.block.start.lower_ns, policy: a => a.manifest.policy.retry_allowed = true, partial: (a, b) => b.status = 'INCOMPLETE', target: a => a.manifest.identity.apk_sha256 = R.CANDIDATE, reader: (a, b) => b.reader.sha256 = 'f'.repeat(64), workload: a => a.manifest.workload.transitions = 199, boot: a => a.manifest.identity.boot_id = 'other', missing_boundary: a => delete a.controller.block.end })) test('pair rejects ' + label, () => { const [a, b] = pair_fixture(); mutate(a, b); const out = P.compare(a, b); assert.equal(out.status, 'INCOMPLETE'); assert.equal(out.performance_acceptance, false); });
test('pair command binds both reports and fails closed on changed digest', () => {
  const [baseline, candidate] = pair_fixture(), directory = fs.mkdtempSync(path.join(RUN, 'pair-')), envelope = { schema: 'control-external-frame-pair-inputs-v1' };
  for (const [name, value] of Object.entries({ baseline, candidate })) { const file = path.join(directory, name + '.data'); X.write_json(file, value); envelope[name] = X.pin(file); }
  const file = path.join(directory, 'inputs.data'); X.write_json(file, envelope); const output = path.join(directory, 'pair.data'); assert.equal(quiet(() => P.main(['--inputs', file, '--output', output])), 0); assert.throws(() => P.main(['--inputs', file, '--output', output]));
  fs.appendFileSync(envelope.candidate.path, ' '); const failed = path.join(directory, 'failed.data'); assert.equal(quiet(() => P.main(['--inputs', file, '--output', failed])), 2); assert.equal(X.read_json(failed).issues[0].code, 'pair_load_failure');
});
test('extract command rejects unpinned processor without executing it', () => {
  const processor = path.join(RUN, 'not-processor.txt'), trace = path.join(RUN, 'not-trace.txt'); fs.writeFileSync(processor, 'synthetic', { flag: 'wx' }); fs.writeFileSync(trace, 'synthetic', { flag: 'wx' });
  const output = path.join(RUN, 'rejected-extraction'); assert.equal(quiet(() => X.main(['--processor', processor, '--trace', trace, '--trace-sha256', X.pin(trace).sha256, '--output', output])), 2); const out = X.read_json(path.join(output, 'extraction.json')); assert.equal(out.complete, false); assert.equal(out.performance_acceptance, false); assert.equal(out.issues[0].kind, 'extraction_failure');
});

test('pair rehash detects an input changed after comparison', () => {
  const [baseline, candidate] = pair_fixture(), directory = fs.mkdtempSync(path.join(RUN, 'pair-changing-'));
  const envelope = { schema: 'control-external-frame-pair-inputs-v1' };
  for (const [name, value] of Object.entries({ baseline, candidate })) {
    const p = path.join(directory, name + '.data'); X.write_json(p, value); envelope[name] = X.pin(p);
  }
  const file = path.join(directory, 'inputs.data'); X.write_json(file, envelope);
  const original = fs.statSync; let count = 0;
  const mocked = mock.method(fs, 'statSync', (p, ...args) => {
    if (String(p) === file && ++count === 3) fs.appendFileSync(envelope.baseline.path, ' ');
    return original(p, ...args);
  });
  const output = path.join(directory, 'pair.data');
  try {
    assert.equal(quiet(() => P.main(['--inputs', file, '--output', output])), 2);
    assert(X.read_json(output).issues.some(i => i.code === 'pair_input_changed'));
  } finally { mocked.mock.restore(); }
});
test('successful injected query keeps exact CSV and source digests', () => {
  const output = fs.mkdtempSync(path.join(RUN, 'successful-query-'));
  const runner = new X.Processor('/synthetic/processor', '/synthetic/trace', output, (_, args, opts) => {
    assert.equal(args.length, 3); fs.writeSync(opts.stdio[1], 'x\n39323233333732303336383534373735303031\n');
    return { status: 0 };
  });
  assert.deepEqual(runner.query('success', 'SELECT 9223372036854775001 AS x', ['x']), [{ x: '9223372036854775001' }]);
  const receipt = X.read_json(path.join(output, 'success.result.json'));
  for (const name of ['sql', 'stdout', 'stderr']) assert.deepEqual(receipt[name], X.pin(receipt[name].path));
  assert.equal(receipt.outcome, 'terminal_observed');
});

function node_cli(args) {
  const result = node_cli_spawn(process.execPath, ['--max-old-space-size=64', ...args], {
    cwd: RUN, env: { ...process.env, NODE_OPTIONS: '' }, encoding: 'utf8',
    timeout: 5000, maxBuffer: 64 * 1024,
  });
  assert.equal(result.error, undefined); assert.equal(result.signal, null);
  return result;
}
test('CLI symlinks execute all three entry points with invalid arguments', () => {
  const directory = fs.mkdtempSync(path.join(RUN, 'cli-symlinks-'));
  const checkout = path.join(directory, 'checkout'); fs.symlinkSync(X.CHECKOUT, checkout);
  for (const name of ['extract', 'report', 'pair']) {
    const script = path.join(directory, name + '.mjs');
    fs.symlinkSync(path.join(X.CHECKOUT, 'scripts/qa/external_perf', name + '.mjs'), script);
    for (const entry of [script, path.join(checkout, 'scripts/qa/external_perf', name + '.mjs')]) {
      const result = node_cli([entry, '--invalid-cli-probe']);
      assert.equal(result.status, 2, entry + ': ' + result.stderr);
      assert.equal(result.stdout, ''); assert.match(result.stderr, /^Invalid arguments\s*$/);
    }
  }
});
test('CLI imports stay inert with absent or unresolvable argv1', () => {
  const imports = ['extract', 'report', 'pair'].map(name =>
    'await import(' + JSON.stringify(pathToFileURL(path.join(X.CHECKOUT, 'scripts/qa/external_perf', name + '.mjs')).href) + ');'
  ).join('\n');
  for (const setup of ['delete process.argv[1];', 'process.argv[1] = "missing-cli-entry.mjs";']) {
    const result = node_cli(['--input-type=module', '--eval', setup + '\n' + imports + '\nconsole.log("imports-only");']);
    assert.equal(result.status, 0, result.stderr); assert.equal(result.stdout, 'imports-only\n'); assert.equal(result.stderr, '');
  }
});
