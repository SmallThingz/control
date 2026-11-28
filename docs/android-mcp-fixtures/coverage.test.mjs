import assert from 'node:assert/strict';
import { test } from 'node:test';
import discovery from './plugin-discovery-v1.mjs';
import descriptions from './description-v1.mjs';
import numeric from './numeric-boundaries-v1.mjs';
import { assertFixtureCoverage, parseDriverCounts, markPassed } from './coverage.mjs';

const fixtures = { discovery, descriptions, numeric };
// Model stdout from the existing drivers independently of the coverage constants.
const rust = {
  invalid_mcp_get: 15, invalid_provider_requests: 7, invalid_results: 18,
  legacy_description_compatibility: 4, legacy_static_requests: 5,
  numeric_receipt_boundaries: 6, receipt_mcp_results: 2,
  standalone_tools_results: 3, valid_discovery: 11, workflow_requests: 5,
};
const kotlin = {
  routed_workflow_requests: 4, numeric_report_budget: 6, valid_plugin_requests: 11,
  invalid_provider_requests: 7, descriptions: 16,
};
function completeReport() {
  return {
    status: 'prepared', rust_counts: { ...rust }, kotlin_counts: { ...kotlin },
    numeric_boundary_results: numeric.cases.map(row => ({
      case: row.case, java_utf8_bytes: row.java_bytes, native_utf8_bytes: row.native_bytes,
      android_helper: row.android_helper, native_disposition: row.native_receipt,
    })),
  };
}
function cannotPass(report, inputs = fixtures) {
  assert.throws(() => markPassed(report, inputs));
  assert.notEqual(report.status, 'passed');
}

test('current vectors and complete parsed result groups require 76 Rust and 44 Kotlin evaluations', () => {
  assertFixtureCoverage(fixtures);
  assert.equal(Object.values(parseDriverCounts('rust', JSON.stringify(rust))).reduce((a, b) => a + b), 76);
  assert.equal(Object.values(parseDriverCounts('kotlin', JSON.stringify(kotlin))).reduce((a, b) => a + b), 44);
  const report = completeReport();
  markPassed(report, fixtures);
  assert.equal(report.status, 'passed');
});

for (const [driver, counts] of Object.entries({ rust, kotlin })) {
  test(`${driver}: dropping any reported group or one evaluation cannot pass`, () => {
    for (const key of Object.keys(counts)) {
      for (const mutation of [copy => { delete copy[key]; }, copy => { copy[key]--; }]) {
        const reduced = { ...counts };
        mutation(reduced);
        assert.throws(() => parseDriverCounts(driver, JSON.stringify(reduced)), /fixture group counts/);
        const report = completeReport();
        report[`${driver}_counts`] = reduced;
        cannotPass(report);
      }
    }
  });

  test(`${driver}: preserving the total by moving an evaluation between groups still fails`, () => {
    const shifted = { ...counts };
    const [first, second] = Object.keys(shifted);
    shifted[first]--;
    shifted[second]++;
    assert.throws(() => parseDriverCounts(driver, JSON.stringify(shifted)), /fixture group counts/);
  });

  test(`${driver}: malformed, empty, extra, and non-integer reports are rejected`, () => {
    for (const stdout of ['not JSON', '', 'null', '[]', '{}']) {
      assert.throws(() => parseDriverCounts(driver, stdout));
    }
    assert.throws(() => parseDriverCounts(driver, JSON.stringify({ ...counts, unexpected: 0 })));
    const first = Object.keys(counts)[0];
    for (const value of [String(counts[first]), null, -1, counts[first] + 0.5]) {
      assert.throws(() => parseDriverCounts(driver, JSON.stringify({ ...counts, [first]: value })));
    }
  });
}

for (const group of ['valid_discovery', 'invalid_mcp_get', 'legacy_static_requests',
  'invalid_provider_requests', 'invalid_results', 'legacy_description_compatibility', 'standalone_tools_results']) {
  test(`dropping a ${group} input cannot pass even with the old full reported counts`, () => {
    const reduced = structuredClone(fixtures);
    reduced.discovery[group].pop();
    assert.throws(() => assertFixtureCoverage(reduced), /fixture group counts/);
    cannotPass(completeReport(), reduced);
  });
}

test('description and numeric input drops cannot silently lower the required coverage', () => {
  for (const group of ['descriptions', 'numeric']) {
    const reduced = structuredClone(fixtures);
    reduced[group].cases.pop();
    assert.throws(() => assertFixtureCoverage(reduced), /fixture group counts/);
    cannotPass(completeReport(), reduced);
  }
});

test('missing receipt result and dropped workflow request cannot pass', () => {
  const withoutReceipt = structuredClone(fixtures);
  delete withoutReceipt.discovery.receipt_examples.completed_error_body.mcp_result;
  cannotPass(completeReport(), withoutReceipt);
  const withoutRequest = structuredClone(fixtures);
  delete withoutRequest.discovery.workflow_requests.call_tool;
  cannotPass(completeReport(), withoutRequest);
});

test('workflow method redistribution is rejected even when five requests remain', () => {
  const changed = structuredClone(fixtures);
  changed.discovery.workflow_requests.call_tool.params.name = 'mcp_get';
  assert.throws(() => assertFixtureCoverage(changed), /Workflow method counts/);
  cannotPass(completeReport(), changed);
});

test('substituting a duplicate input does not hide a dropped case at the same count', () => {
  const changed = structuredClone(fixtures);
  changed.discovery.invalid_results[1] = changed.discovery.invalid_results[0];
  assert.throws(() => assertFixtureCoverage(changed), /duplicate case identity/);
  cannotPass(completeReport(), changed);
});

test('missing, duplicate, extra, or unknown numeric results fail despite a reported count of six', () => {
  for (const mutate of [
    rows => rows.pop(),
    rows => { rows[1] = rows[0]; },
    rows => rows.push({ ...rows[0], case: 'extra' }),
    rows => { rows[0].case = 'unknown'; },
  ]) {
    const report = completeReport();
    mutate(report.numeric_boundary_results);
    cannotPass(report);
  }
});

test('a changed numeric measurement cannot pass with otherwise complete results', () => {
  const report = completeReport();
  report.numeric_boundary_results[0].native_utf8_bytes++;
  cannotPass(report);
});
