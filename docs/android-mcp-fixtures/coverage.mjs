import assert from 'node:assert/strict';

// Independent coverage contract: never derive the required totals from whatever
// a driver happened to report, or from a shortened fixture list.
export const EXPECTED_COUNTS = Object.freeze({
  rust: Object.freeze({
    valid_discovery: 11,
    invalid_mcp_get: 15,
    legacy_static_requests: 5,
    invalid_provider_requests: 7,
    invalid_results: 18,
    legacy_description_compatibility: 4,
    standalone_tools_results: 3,
    workflow_requests: 5,
    receipt_mcp_results: 2,
    numeric_receipt_boundaries: 6,
  }),
  kotlin: Object.freeze({
    descriptions: 16,
    valid_plugin_requests: 11,
    invalid_provider_requests: 7,
    routed_workflow_requests: 4,
    numeric_report_budget: 6,
  }),
});

function caseIds(rows, label, key = 'case') {
  assert(Array.isArray(rows), `${label}: expected a case array`);
  const ids = rows.map(row => row?.[key]);
  assert(ids.every(id => typeof id === 'string' && id.length > 0), `${label}: missing case identity`);
  assert.equal(new Set(ids).size, ids.length, `${label}: duplicate case identity`);
  return ids;
}

export function assertCounts(driver, counts) {
  assert(Object.hasOwn(EXPECTED_COUNTS, driver), `Unknown driver: ${driver}`);
  assert.deepStrictEqual(counts, EXPECTED_COUNTS[driver], `${driver}: fixture group counts must match the complete coverage contract`);
  return counts;
}

export function parseDriverCounts(driver, stdout) {
  return assertCounts(driver, JSON.parse(stdout));
}

export function assertFixtureCoverage({ discovery, descriptions, numeric }) {
  const rust = {};
  for (const group of ['valid_discovery', 'invalid_mcp_get', 'legacy_static_requests',
    'invalid_provider_requests', 'invalid_results', 'legacy_description_compatibility', 'standalone_tools_results']) {
    rust[group] = caseIds(discovery[group], group, group === 'legacy_static_requests' ? 'id' : 'case').length;
  }
  const methods = { mcp: 0, mcp_get: 0 };
  const workflow = Object.values(discovery.workflow_requests);
  for (const request of workflow) {
    const method = request?.params?.name;
    assert(Object.hasOwn(methods, method), `Unexpected workflow method: ${method}`);
    methods[method]++;
  }
  assert.deepStrictEqual(methods, { mcp: 4, mcp_get: 1 }, 'Workflow method counts changed');
  rust.workflow_requests = workflow.length;
  rust.receipt_mcp_results = ['completed_body', 'completed_error_body']
    .filter(key => Object.hasOwn(discovery.receipt_examples[key] ?? {}, 'mcp_result')).length;
  rust.numeric_receipt_boundaries = caseIds(numeric.cases, 'numeric cases').length;
  assertCounts('rust', rust);
  assertCounts('kotlin', {
    descriptions: caseIds(descriptions.cases, 'description cases').length,
    valid_plugin_requests: rust.valid_discovery,
    invalid_provider_requests: rust.invalid_provider_requests,
    routed_workflow_requests: methods.mcp,
    numeric_report_budget: rust.numeric_receipt_boundaries,
  });
  // Retain these requirements without counting them as executed host coverage.
  assert.equal(caseIds(discovery.stable_partition_cases, 'partition scenarios').length, 7);
  assert.equal(caseIds(discovery.stateful_implementation_scenarios, 'stateful scenarios').length, 8);
}

export function markPassed(report, fixtures) {
  assertFixtureCoverage(fixtures);
  assertCounts('rust', report.rust_counts);
  assertCounts('kotlin', report.kotlin_counts);
  const actualIds = caseIds(report.numeric_boundary_results, 'numeric results');
  const expectedIds = fixtures.numeric.cases.map(row => row.case);
  assert.deepStrictEqual(actualIds.toSorted(), expectedIds.toSorted(), 'Numeric result case roster changed');
  // Compare reported measurements to the fixed vectors; production drivers still
  // perform all parsing, normalization, and byte-limit validation.
  for (const row of report.numeric_boundary_results) {
    const expected = fixtures.numeric.cases.find(item => item.case === row.case);
    assert.deepStrictEqual(
      [row.java_utf8_bytes, row.native_utf8_bytes, row.android_helper, row.native_disposition],
      [expected.java_bytes, expected.native_bytes, expected.android_helper, expected.native_receipt],
      `Numeric measurements changed: ${row.case}`,
    );
  }
  report.status = 'passed';
}
