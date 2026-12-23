#!/usr/bin/env node
/** Read-only isolation/order checks for the geometry-only descendant of exact f2.
 * Does not execute Android admission or rerun legacy controls. Behavioral checks
 * of the pure policy live in ControlPerfFloatingGuardControls.java.
 */
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { readFileSync, realpathSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const BASE = 'f2d8f4b7cbafbea53068a59754f070d4d6608b6e';
const ROOT = resolve(dirname(realpathSync(fileURLToPath(import.meta.url))), '../../..');
const QA = 'app/src/androidTest/java/dev/aicore/app/phone/qa/';
const original = name => execFileSync('git', ['-C', ROOT, 'show', BASE + ':' + name]);
const digest = data => createHash('sha256').update(data).digest('hex');
const decode = data => new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(data);
const readText = name => decode(readFileSync(join(ROOT, name))).replace(/\r\n?/g, '\n');
const count = (source, fragment) => source.split(fragment).length - 1;

// Unlike indexOf, the old source.index failed on missing anchors. Keep that guard.
function index(source, marker, from = 0) {
  const position = source.indexOf(marker, from);
  assert(position !== -1, 'missing source marker: ' + marker);
  return position;
}

function block(source, marker) {
  const start = index(source, marker), opening = index(source, '{', start);
  let depth = 1, end = opening + 1;
  while (depth) {
    assert(end < source.length, 'unterminated source block: ' + marker);
    depth += Number(source[end] === '{') - Number(source[end] === '}');
    end++;
  }
  return source.slice(start, end);
}

function main() {
  const protectedFiles = {
    'ControlPhysicalPerfTest.java': ['f2b48d1f107b6523aabfaad9096222c96394e732fe09141245fce9803837179a', 43895],
    'ControlPerfMetrics.java': ['1a48573b8f0c51318f9b4f3cceeb53e382780e9c160e81525811232322cc851e', 34296],
  };
  for (const name of ['ControlPhysicalPerfTest.java', 'ControlPerfMetrics.java', 'ControlMajorUiFloatingGuard.java',
    'ControlThemeRecreationGuard.java']) {
    const data = readFileSync(join(ROOT, QA, name));
    assert(data.equals(original(QA + name)), name);
    if (Object.hasOwn(protectedFiles, name)) {
      assert.deepEqual([digest(data), data.length], protectedFiles[name], name);
    }
    console.log('BYTE-IDENTICAL', name, digest(data), data.length);
  }
  for (const name of ['ControlThemeRecreationGuardControls.java', 'ControlMajorUiFloatingGuardControls.java']) {
    const path = 'tools/qa/recreation/' + name;
    assert(readFileSync(join(ROOT, path)).equals(original(path)), name);
    console.log('BYTE-IDENTICAL old controls', name);
  }

  const contract = readText(QA + 'ControlPhysicalContract.java');
  const oldContract = decode(original(QA + 'ControlPhysicalContract.java'));
  const predicate = block(contract, '    static boolean isPerfSelection(Bundle arguments)');
  const addition = '    /** Routing only; the full verifier must succeed before the additional perf tuple is parsed. */\n'
    + predicate + '\n\n';
  assert.equal(contract.replace(addition, ''), oldContract, 'only predicate added to contract');
  for (const fragment of ['PERF_CONTRACT.equals(arguments.getString("controlqa_contract"))',
    'PerfMode.fromArgument(arguments.getString("controlqa_mode")) != null',
    'PERF_SELECTION.equals(arguments.getString("class"))']) {
    assert(predicate.includes(fragment), fragment);
    assert(block(contract, '    static Bundle verify(').includes(fragment), fragment);
  }
  assert(contract.includes('require(arguments.keySet().equals(expected)'));
  assert(contract.includes('require(arguments.get(key) instanceof String'));
  console.log('UNCHANGED verifier: whole-class perf selection, exact argument set (extra args rejected), all-string arguments, artifact checks');

  const runner = readText(QA + 'ControlPhysicalRunner.java');
  const oldRunner = decode(original(QA + 'ControlPhysicalRunner.java'));
  const branchStart = index(runner, '            } else if (ControlPhysicalContract.isPerfSelection(selection)) {');
  const branchEnd = index(runner, '            } else {', branchStart);
  const branch = runner.slice(branchStart, branchEnd);
  assert(index(branch, 'ControlPhysicalContract.verify(this, selection)')
    < index(branch, 'ControlPerfFloatingGuard.fromVerifiedReceipt('));
  assert(index(branch, 'ControlPerfFloatingGuard.fromVerifiedReceipt(')
    < index(branch, 'FloatingReference.parseVerifiedPerf('));
  for (const fragment of ['identity.getString("qa_mode")', 'identity.getString("qa_contract")',
    'identity.getString("qa_selection")', 'identity.getString(ControlPhysicalContract.GEOMETRY)']) {
    assert(branch.includes(fragment), fragment);
  }
  assert(index(runner, 'if (ControlPhysicalContract.isMajorUiSelection(selection))') < branchStart);
  const parser = block(runner, '        static FloatingReference parseVerifiedPerf(');
  assert(index(parser, 'try { return parse(raw); }') < index(parser, 'ControlPerfFloatingGuard.additionalReference('));
  assert(!parser.includes('ControlMajorUiFloatingGuard') && !parser.includes('parseVerifiedMajorUi'));
  assert(parser.includes('raw.length() <= 4096'));
  assert(parser.includes('values.put(key, object.get(key))'));
  console.log('SOURCE ORDER: full verify -> verified receipt -> perf parser; legacy parse first; never major fallback');

  const constructor = block(runner, '        private FloatingReference(ControlPerfFloatingGuard.Reference reference)');
  assert(constructor.includes('windowVersion = reference.version;'));
  let normalized = runner.slice(0, branchStart) + runner.slice(branchEnd);
  normalized = normalized.replace('identity.putString("physical_window_contract", floating.windowVersion);',
    'identity.putString("physical_window_contract", FloatingReference.VERSION);');
  normalized = normalized.replace('        private String windowVersion = VERSION; // Legacy and major UI retain v3; only perf constructor overrides.\n', '');
  const newMembers = '        /** Full perf verification precedes this call; never fall back to the major UI parser. */\n'
    + parser + '\n' + constructor + '\n';
  normalized = normalized.replace(newMembers, '');
  assert.equal(normalized, oldRunner, 'no other runner byte changes allowed');
  assert.equal(count(runner, 'windowVersion ='), 2, 'default v3 plus only perf constructor override');
  assert.equal(count(runner, 'putString("physical_window_contract",'), 1);
  console.log('BYTE-IDENTICAL after removing four intended additions/replacement: all legacy/major parsers, runtime guards, phases, lifecycle, actions, counters, cleanup, EOF');
  console.log('PASS focused perf floating source isolation/order checks; no Android/runtime claim');
}

main();
