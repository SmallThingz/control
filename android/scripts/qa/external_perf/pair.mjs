#!/usr/bin/env node
/** One ordered A-to-B descriptive comparison. No campaign/CPU acceptance. */
import fs from 'node:fs';
import path from 'node:path';
import * as X from './extract.mjs';
import { checked_file, Findings, POLICY, BASELINE, CANDIDATE } from './report.mjs';
export function compare(baseline, candidate) {
  const f = new Findings();
  for (const [arm, report, apk] of [['baseline', baseline, BASELINE], ['candidate', candidate, CANDIDATE]]) {
    f.require(report.schema === 'control-external-frame-report-v1' && report.policy === POLICY, 'report_schema', { arm });
    f.require(report.arm === arm && report.manifest?.identity?.apk_sha256 === apk, 'arm_identity', { arm });
    f.require(report.status === 'DESCRIPTIVE_COMPLETE' && X.equal(report.issues, []), 'arm_incomplete', { arm });
    f.require(report.performance_acceptance === false, 'unexpected_acceptance', { arm });
  }
  const a = baseline.manifest ?? {}, b = candidate.manifest ?? {};
  for (const key of ['pair_id', 'controller_sha256', 'transport', 'caller', 'geometry', 'workload', 'policy']) f.require(Object.hasOwn(a, key) && Object.hasOwn(b, key) && X.equal(a[key], b[key]), 'pair_context', { field: key });
  f.require(a.attempt_id !== b.attempt_id, 'same_attempt');
  f.require(a.identity?.boot_id === b.identity?.boot_id, 'pair_boot');
  f.require(baseline.reader?.sha256 === candidate.reader?.sha256 && Boolean(baseline.reader?.sha256), 'reader_source');
  const end = baseline.controller?.block?.end?.upper_ns, start = candidate.controller?.block?.start?.lower_ns;
  if (!X.isInt(end) || !X.isInt(start)) f.add('pair_boundary_missing'); else f.require(end < start, 'not_a_then_b');
  const endpoints = {};
  for (const name of ['app_completion', 'display_presentation']) {
    const ad = baseline.frames?.[name]?.distribution ?? {}, bd = candidate.frames?.[name]?.distribution ?? {};
    endpoints[name] = { baseline: ad, candidate: bd, candidate_minus_baseline_ns: {} };
    for (const key of ['p50_ns', 'p95_ns', 'p99_ns']) endpoints[name].candidate_minus_baseline_ns[key] = X.isInt(ad[key]) && X.isInt(bd[key]) ? X.sub(bd[key], ad[key]) : null;
  }
  return { schema: 'control-external-frame-pair-v1', policy: POLICY, status: f.items.length ? 'INCOMPLETE' : 'DESCRIPTIVE_COMPLETE', issues: f.items,
    performance_acceptance: false, campaign_acceptance: false, cpu_confidence_satisfied: false, app_causality: false, observer_cost_subtraction: false, endpoints,
    limits: ['Single A-to-B pair has order/load confounding.', 'Separate endpoint definitions; no FrameMetrics equivalence or old-gate replacement.', 'Partial/ambiguous arms remain incomplete even when a descriptive subset is available.'] };
}
export function main(argv = process.argv.slice(2)) {
  const a = X.cli_args(argv, ['inputs', 'output']);
  if (!a) { console.log('node pair.mjs --inputs PATH --output NEW_EXTERNAL/.tmp/REPORT'); return 0; }
  const output = X.output_path(a.output); let out;
  try {
    const envelope_pin = X.pin(a.inputs), inputs = X.read_json(a.inputs);
    if (inputs.schema !== 'control-external-frame-pair-inputs-v1') throw Error('Unsupported pair input schema');
    const base = path.dirname(fs.realpathSync(a.inputs));
    const pins = Object.fromEntries(['baseline', 'candidate'].map(arm => [arm, checked_file(inputs[arm], base)]));
    out = compare(X.read_json(pins.baseline.path), X.read_json(pins.candidate.path));
    for (const desc of [envelope_pin, ...Object.values(pins)]) if (!X.equal(X.pin(desc.path), desc)) { out.issues.push({ code: 'pair_input_changed', path: desc.path }); out.status = 'INCOMPLETE'; }
    out.input_pins = { envelope: envelope_pin, ...pins };
  } catch (error) { out = { schema: 'control-external-frame-pair-v1', status: 'INCOMPLETE', performance_acceptance: false, issues: [{ code: 'pair_load_failure', error: error.message }] }; }
  fs.mkdirSync(path.dirname(output), { recursive: true }); X.write_json(output, out);
  console.log(X.stringify({ report: X.pin(output), status: out.status, performance_acceptance: false }, 0)); return out.status === 'DESCRIPTIVE_COMPLETE' ? 0 : 2;
}
if (X.is_main(import.meta.url)) X.run_cli(main);
