#!/usr/bin/env node
/** Pinned v49 query reader. No capture/control operations. */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { isDeepStrictEqual } from 'node:util';

export const SOURCE_FILE = fileURLToPath(import.meta.url);
export const CHECKOUT = path.resolve(path.dirname(SOURCE_FILE), '../../..');
export const PROCESSOR_SHA256 = '6af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b';
export const SCHEMA = {
  slice: ['id', 'ts', 'dur', 'track_id', 'name', 'arg_set_id'],
  __intrinsic_track: ['id', 'type', 'name', 'upid', 'utid'],
  thread: ['utid', 'upid'],
  process: ['upid', 'pid', 'uid', 'name', 'start_ts', 'end_ts', 'machine_id'],
  args: ['arg_set_id', 'key', 'int_value', 'string_value', 'real_value', 'value_type'],
  stats: ['name', 'idx', 'severity', 'source', 'value'],
  metadata: ['name', 'int_value', 'str_value'],
  clock_snapshot: ['ts', 'clock_id', 'clock_name', 'clock_value', 'snapshot_id', 'machine_id'],
  trace_bounds: ['start_ts', 'end_ts'],
};
export const EVENT_COLUMNS = ['id', 'ts', 'dur', 'name', 'arg_set_id', 'track_id', 'track_name', 'track_type', 'track_upid', 'thread_upid'];
export const equal = isDeepStrictEqual;
export const isInt = v => typeof v === 'bigint' || Number.isSafeInteger(v);
export const exact = v => v >= BigInt(Number.MIN_SAFE_INTEGER) && v <= BigInt(Number.MAX_SAFE_INTEGER) ? Number(v) : v;
export function integer(v) {
  if (v === null || v === undefined) return null;
  if (!(isInt(v) || typeof v === 'string' && /^-?\d+$/.test(v))) throw Error('Not an exact integer: ' + String(v));
  return exact(BigInt(v));
}
export const add = (a, b) => exact(BigInt(a) + BigInt(b));
export const sub = (a, b) => exact(BigInt(a) - BigInt(b));
export const object = v => v !== null && typeof v === 'object' && !Array.isArray(v) && !(v instanceof Number);

// JSON.parse loses int64 bits and duplicate keys. Parse tokens before conversion;
// boxed decimal/exponent numbers remain distinguishable from JSON integers.
export function strict_json(text) {
  let i = 0;
  const ws = () => { while (/[\x20\t\n\r]/.test(text[i] ?? '\0')) i++; };
  const fail = () => { throw Error('Invalid JSON at offset ' + i); };
  function string() {
    const start = i++;
    while (i < text.length) {
      if (text[i] === '\\') { i += 2; continue; }
      if (text[i++] === '"') return JSON.parse(text.slice(start, i));
    }
    fail();
  }
  function value() {
    ws(); const c = text[i];
    if (c === '"') return string();
    if (c === '{') {
      i++; ws(); const out = {};
      if (text[i] === '}') { i++; return out; }
      while (true) {
        ws(); if (text[i] !== '"') fail();
        const k = string(); ws(); if (text[i++] !== ':') fail();
        if (Object.hasOwn(out, k)) throw Error('Duplicate JSON key: ' + k);
        Object.defineProperty(out, k, { value: value(), enumerable: true, writable: true, configurable: true });
        ws(); const end = text[i++]; if (end === '}') return out; if (end !== ',') fail();
      }
    }
    if (c === '[') {
      i++; ws(); const out = []; if (text[i] === ']') { i++; return out; }
      while (true) { out.push(value()); ws(); const end = text[i++]; if (end === ']') return out; if (end !== ',') fail(); }
    }
    for (const [s, v] of [['true', true], ['false', false], ['null', null]]) if (text.startsWith(s, i)) { i += s.length; return v; }
    const m = text.slice(i).match(/^-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?/);
    if (!m) fail(); i += m[0].length;
    if (!/[.eE]/.test(m[0])) return exact(BigInt(m[0]));
    const n = Number(m[0]); if (!Number.isFinite(n)) throw Error('Nonfinite JSON value');
    return new Number(n);
  }
  const out = value(); ws(); if (i !== text.length) fail(); return out;
}
export function stringify(value, space = 2) {
  return JSON.stringify(value, (_, v) => {
    if (typeof v === 'bigint') return JSON.rawJSON(v.toString());
    if (typeof v === 'number' && !Number.isFinite(v)) throw Error('Nonfinite JSON value');
    // Preserve the integer/REAL distinction on round trip.
    if (v instanceof Number) {
      if (!Number.isFinite(Number(v))) throw Error('Nonfinite JSON value');
      return JSON.rawJSON(Number.isInteger(Number(v)) ? `${v}.0` : String(v));
    }
    return v;
  }, space);
}
export const read_text = p => new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(fs.readFileSync(p));
export const read_json = p => strict_json(read_text(p));
export const write_json = (p, v) => fs.writeFileSync(p, stringify(v) + '\n', { flag: 'wx' });
export function pin(p) {
  const before = fs.statSync(p, { bigint: true });
  const fd = fs.openSync(p, 'r'); const h = createHash('sha256'); const buf = Buffer.alloc(64 * 1024);
  try { let n; while ((n = fs.readSync(fd, buf, 0, buf.length, null))) h.update(buf.subarray(0, n)); }
  finally { fs.closeSync(fd); }
  const after = fs.statSync(p, { bigint: true });
  if (['dev', 'ino', 'size', 'mtimeNs', 'ctimeNs'].some(k => before[k] !== after[k])) throw Error('Input changed during hashing: ' + p);
  return { path: fs.realpathSync(p), bytes: exact(after.size), sha256: h.digest('hex') };
}
export function output_path(p) {
  p = path.resolve(p);
  let ancestor = p; const tail = [];
  while (!fs.existsSync(ancestor)) { tail.unshift(path.basename(ancestor)); ancestor = path.dirname(ancestor); }
  const resolved = path.join(fs.realpathSync(ancestor), ...tail);
  if (!resolved.split(path.sep).includes('.tmp') || resolved === CHECKOUT || resolved.startsWith(CHECKOUT + path.sep) || fs.existsSync(p))
    throw Error('Use a new owned .tmp output outside the checkout');
  return resolved;
}
export function cli_args(argv, names) {
  const out = {};
  if (argv.length === 1 && ['-h', '--help'].includes(argv[0])) return null;
  for (let i = 0; i < argv.length; i += 2) {
    const key = argv[i].replace(/^--/, '');
    if (!argv[i].startsWith('--') || !names.includes(key) || key in out || argv[i + 1] === undefined) throw Error('Invalid arguments');
    out[key] = argv[i + 1];
  }
  if (names.some(k => !(k in out))) throw Error('Required: ' + names.map(k => '--' + k).join(' '));
  return out;
}
export function encoded_sql(sql, columns) {
  if (columns.some(c => !/^[A-Za-z_][A-Za-z_0-9]*$/.test(c))) throw Error('Unsafe SQL column');
  const projection = columns.map(c => `CASE WHEN q."${c}" IS NULL THEN NULL ELSE hex(CASE WHEN typeof(q."${c}") = 'real'\n        THEN printf('%!.17g', q."${c}") ELSE CAST(q."${c}" AS TEXT) END) END AS "${c}"`).join(',');
  return `SELECT ${projection} FROM (${sql}) q`;
}
function csv_rows(text) {
  const rows = []; let row = [], cell = '', quoted = false, closed = false;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (quoted) { if (c === '"') { if (text[i + 1] === '"') { cell += '"'; i++; } else { quoted = false; closed = true; } } else cell += c; continue; }
    if (c === '"' && !cell && !closed) { quoted = true; continue; }
    if (c === ',' || c === '\n' || c === '\r') {
      const blank = row.length === 0 && cell === '' && !closed;
      row.push(cell); cell = ''; closed = false;
      if (c !== ',') { if (!blank) rows.push(row); row = []; if (c === '\r' && text[i + 1] === '\n') i++; }
    } else { if (closed || c === '"') throw Error('Malformed CSV quoting'); cell += c; }
  }
  if (quoted) throw Error('Unterminated CSV quote');
  if (row.length || cell || closed) { row.push(cell); rows.push(row); }
  return rows;
}
export function decode_csv(text, columns) {
  const rows = csv_rows(text);
  if (!equal(rows.shift(), columns)) throw Error('Unexpected query columns');
  return rows.map(row => {
    if (row.length !== columns.length) throw Error('Malformed query row');
    return Object.fromEntries(row.map((v, i) => {
      if (v === '[NULL]') return [columns[i], null];
      if (!/^(?:[0-9a-fA-F]{2})*$/.test(v)) throw Error('Invalid query hex');
      return [columns[i], new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(Buffer.from(v, 'hex'))];
    }));
  });
}
export function queries(query) {
  const result = { schema: 'control-external-frame-extraction-v1', table_schema: {}, issues: [], events: [], args: [] };
  for (const [name, columns] of Object.entries(SCHEMA)) {
    const rows = query('schema_' + name, `SELECT name,type FROM pragma_table_info('${name}')`, ['name', 'type']);
    result.table_schema[name] = rows;
    const missing = columns.filter(c => !rows.some(r => r.name === c)).sort();
    if (missing.length) result.issues.push({ kind: 'unsupported_schema', table: name, missing });
  }
  const supported = n => SCHEMA[n].every(c => result.table_schema[n].some(r => r.name === c));
  for (const name of ['process', 'stats', 'metadata', 'clock_snapshot', 'trace_bounds'])
    result[name] = supported(name) ? query(name, 'SELECT ' + SCHEMA[name].join(',') + ' FROM ' + name, SCHEMA[name]) : [];
  if (!['slice', '__intrinsic_track', 'thread', 'args'].every(supported)) return result;
  const sql = `SELECT s.id,s.ts,s.dur,s.name,s.arg_set_id,s.track_id,
        t.name AS track_name,t.type AS track_type,t.upid AS track_upid,
        th.upid AS thread_upid FROM slice s
        LEFT JOIN __intrinsic_track t ON t.id=s.track_id
        LEFT JOIN thread th ON th.utid=t.utid`;
  result.events = query('all_slices', sql, EVENT_COLUMNS);
  result.args = query('slice_args', 'SELECT ' + SCHEMA.args.join(',') + ' FROM args WHERE arg_set_id IN (SELECT arg_set_id FROM slice)', SCHEMA.args);
  return result;
}
export class Processor {
  constructor(binary, trace, output, run = spawnSync) { this.binary = path.resolve(binary); this.trace = path.resolve(trace); this.output = output; this.run = run; this.receipts = []; }
  query(label, sql, columns) {
    if (!/^[A-Za-z_][A-Za-z_0-9]*$/.test(label)) throw Error('Unsafe query label');
    sql = encoded_sql(sql, columns);
    const p = suffix => path.join(this.output, label + suffix);
    fs.writeFileSync(p('.sql'), sql + ';\n', { flag: 'wx' });
    const argv = [this.binary, '-Q', sql, this.trace];
    const receipt = { label, argv, exit_code: null, outcome: 'unknown', sql: pin(p('.sql')) };
    this.receipts.push(receipt); write_json(p('.dispatch.json'), receipt);
    let out, err, proc;
    try {
      out = fs.openSync(p('.csv'), 'wx'); err = fs.openSync(p('.stderr'), 'wx');
      proc = this.run(argv[0], argv.slice(1), { stdio: ['ignore', out, err], env: { ...process.env, TMPDIR: this.output } });
    } finally { if (out !== undefined) fs.closeSync(out); if (err !== undefined) fs.closeSync(err); }
    Object.assign(receipt, { exit_code: proc.status, outcome: 'terminal_observed', stdout: pin(p('.csv')), stderr: pin(p('.stderr')) });
    if (proc.error) receipt.error = proc.error.message;
    if (proc.signal) receipt.signal = proc.signal;
    write_json(p('.result.json'), receipt);
    if (proc.status !== 0 || proc.error || proc.signal) throw Error('Query failed, raw output preserved: ' + label);
    return decode_csv(read_text(p('.csv')), columns);
  }
}
export function main(argv = process.argv.slice(2)) {
  const a = cli_args(argv, ['processor', 'trace', 'trace-sha256', 'output']);
  if (!a) { console.log('node extract.mjs --processor PATH --trace PATH --trace-sha256 SHA256 --output NEW_EXTERNAL/.tmp/DIR'); return 0; }
  const output = output_path(a.output); fs.mkdirSync(path.dirname(output), { recursive: true }); fs.mkdirSync(output);
  const report = { schema: 'control-external-frame-extraction-v1', issues: [], complete: false, performance_acceptance: false, extractor: pin(SOURCE_FILE) };
  let runner;
  try {
    const binary = pin(a.processor), trace = pin(a.trace); Object.assign(report, { processor: binary, trace });
    if (binary.sha256 !== PROCESSOR_SHA256 || trace.sha256 !== a['trace-sha256']) throw Error('Pinned processor or trace hash mismatch');
    runner = new Processor(a.processor, a.trace, output);
    Object.assign(report, queries(runner.query.bind(runner)), { query_receipts: runner.receipts });
    if (!equal(pin(a.processor), binary) || !equal(pin(a.trace), trace)) throw Error('Input changed during extraction');
    report.complete = !report.issues.length; report.inputs_unchanged = true;
  } catch (error) { report.issues.push({ kind: 'extraction_failure', error: error.message }); if (runner) report.query_receipts = runner.receipts; }
  const target = path.join(output, 'extraction.json'); write_json(target, report);
  console.log(stringify({ extraction: pin(target), complete: report.complete, performance_acceptance: false }, 0));
  return report.complete ? 0 : 2;
}
export function run_cli(fn) { try { process.exitCode = fn(); } catch (e) { console.error(e.message); process.exitCode = 2; } }
export function is_main(module_url, entry = process.argv[1]) {
  if (!entry) return false;
  // Node canonicalizes module URLs; argv[1] can still name a symlink. Imports
  // from eval, test runners or a vanished entry must remain side-effect free.
  try { return fs.realpathSync(entry) === fs.realpathSync(fileURLToPath(module_url)); }
  catch { return false; }
}
if (is_main(import.meta.url)) run_cli(main);
