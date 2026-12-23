#!/usr/bin/env node
/** Prepare verbatim production-member JVM controls. Never compiles or runs tests. */
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, realpathSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { inspect, parseArgs } from 'node:util';
import { fixtureInputs as pins } from './fixture-inputs.mjs';

const HERE = dirname(realpathSync(fileURLToPath(import.meta.url)));
const SESSION = 'app/src/main/java/dev/aicore/app/phone/PhoneSession.kt';
const OWNERSHIP = 'app/src/main/java/dev/aicore/app/phone/PhoneSessionOwnership.kt';
const MARKER = '/* INSERT_EXACT_PRODUCTION_MEMBERS */';
const decode = body => new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(body);
const count = (text, fragment) => text.split(fragment).length - 1;
const descriptor = body => ({ bytes: body.length, sha256: createHash('sha256').update(body).digest('hex') });
const git = (repo, ...args) => execFileSync('git', ['-C', repo, ...args]);

function selectMembers(body) {
  const text = decode(body);
  // Keep line endings, including CRLF, so the selected production bytes survive unchanged.
  const consent = (text.match(/[^\n\r\v\f\x1c-\x1e\x85\u2028\u2029]*(?:\r\n|[\n\r\v\f\x1c-\x1e\x85\u2028\u2029]|$)/g) ?? [])
    .filter(line => line.startsWith('    private class IntegrationConsent('));
  assert.equal(consent.length, 1, 'IntegrationConsent anchor changed; review extraction');
  assert.equal(consent[0].trim(),
    'private class IntegrationConsent(val host: Presentation, val active: AtomicBoolean)',
    'IntegrationConsent shape changed; adapt fixture explicitly');
  const members = { IntegrationConsent: consent[0] };
  for (const [name, start, end] of [
    ['integrationHostResumed', '    fun integrationHostResumed(', '    fun cancelShellWhileForegroundOnly('],
    ['respondToIntegration', '    fun respondToIntegration(', '    private fun sessionActive()'],
  ]) {
    assert(count(text, start) === 1 && count(text, end) === 1,
      name + ': ambiguous/missing production anchors');
    const begin = text.indexOf(start), finish = text.indexOf(end);
    assert(begin < finish, name + ': production member order changed');
    members[name] = text.slice(begin, finish);
  }
  return members;
}

function main() {
  const { values: args } = parseArgs({ options: {
    repo: { type: 'string', default: resolve(HERE, '../../..') },
    'candidate-source': { type: 'string', default: SESSION },
    'ownership-source': { type: 'string', default: OWNERSHIP },
    'parent-ref': { type: 'string' },
    out: { type: 'string' },
    help: { type: 'boolean', short: 'h' },
  } });
  if (args.help) {
    console.log('Prepare verbatim production-member JVM controls. Never compiles or runs tests.\n'
      + 'Usage: node prepare.mjs --parent-ref REV --out NEW_DIRECTORY [--repo REPO]\n'
      + '  --candidate-source PATH  Relative to repo, or explicit isolated candidate path\n'
      + '  --ownership-source PATH  Relative to repo, or explicit ownership path\n'
      + '  --parent-ref REV         Git revision for the original production members\n'
      + '  --out NEW_DIRECTORY      New exclusive output directory');
    return;
  }
  assert(args['parent-ref'], '--parent-ref is required');
  assert(args.out, '--out is required');
  const repo = realpathSync(args.repo);
  assert(!existsSync(args.out), 'output already exists; preserve it and select a new path');
  assert.equal(pins.schema, 'INTEGRATION_TIMER_FIXTURE_INPUTS_V1', 'unknown fixture pins');
  const fixture = {};
  for (const name of ['IntegrationApprovalTimerTest.kt', 'subject-scaffold.kt.txt']) {
    fixture[name] = readFileSync(join(HERE, name));
    assert.deepEqual(descriptor(fixture[name]), pins.files[name], name + ': fixture bytes changed');
  }
  const tests = fixture['IntegrationApprovalTimerTest.kt'];
  assert.deepEqual([...decode(tests).matchAll(/@Test fun (\w+)\(/g)].map(match => match[1]), pins.test_methods,
    'test roster changed; review and update fixture-inputs.mjs');
  const scaffold = decode(fixture['subject-scaffold.kt.txt']);
  assert.equal(count(scaffold, MARKER), 1, 'invalid scaffold insertion marker');
  // Resolve an immutable commit before reading any parent blobs.
  const parentCommit = decode(git(repo, 'rev-parse', '--verify', '--end-of-options',
    args['parent-ref'] + '^{commit}')).trim();
  const candidatePath = realpathSync(resolve(repo, args['candidate-source']));
  const ownershipPath = realpathSync(resolve(repo, args['ownership-source']));
  const candidate = readFileSync(candidatePath), ownership = readFileSync(ownershipPath);
  const parent = git(repo, 'show', parentCommit + ':' + SESSION);
  assert(git(repo, 'show', parentCommit + ':' + OWNERSHIP).equals(ownership),
    'ownership differs between lanes; review a paired fixture before proceeding');
  const files = { 'IntegrationApprovalTimerTest.kt': tests, 'PhoneSessionOwnership.kt': ownership };
  const subjects = {};
  for (const [lane, body] of [['parent', parent], ['candidate', candidate]]) {
    const members = selectMembers(body);
    const inserted = Object.values(members).join('\n');
    // A replacement function preserves literal Kotlin dollar signs in the source.
    const generated = Buffer.from(scaffold.replace(MARKER, () => inserted));
    const [prefix, suffix] = scaffold.split(MARKER);
    assert.equal(decode(generated).slice(prefix.length), inserted + suffix, 'member insertion altered bytes');
    for (const [name, member] of Object.entries(members)) {
      assert.equal(count(decode(generated), member), 1, name + ': not verbatim/unique in subject');
    }
    files[lane + '-subject.kt'] = generated;
    subjects[lane] = {
      production_source: descriptor(body),
      members: Object.fromEntries(Object.entries(members).map(([name, value]) => [name, descriptor(Buffer.from(value))])),
      generated_subject: descriptor(generated),
    };
  }
  assert(readFileSync(candidatePath).equals(candidate) && readFileSync(ownershipPath).equals(ownership),
    'source changed during preparation');
  const manifest = {
    schema: 'INTEGRATION_TIMER_JVM_PREPARATION_V1',
    status: 'PREPARED_NOT_COMPILED_OR_EXECUTED',
    parent_commit: parentCommit,
    parent_source: SESSION,
    candidate_source: candidatePath,
    ownership_source: ownershipPath,
    subjects,
    files: Object.fromEntries(Object.entries(files).map(([name, body]) => [name, descriptor(body)])),
    fixture_inputs: descriptor(readFileSync(join(HERE, 'fixture-inputs.mjs'))),
    preparer: descriptor(readFileSync(fileURLToPath(import.meta.url))),
    test_methods: pins.test_methods,
    compile_closure_each_lane: ['<lane>-subject.kt', 'PhoneSessionOwnership.kt', 'IntegrationApprovalTimerTest.kt'],
    scope: 'Verbatim selected production methods and actual pure ownership class; adapted '
      + 'Handler/clock, successful claim dispatcher, JSON collector and Presentation. '
      + 'Not full Android PhoneSession, provider, HTTP, Activity or memory qualification.',
  };
  files['manifest.mjs'] = Buffer.from('// Preparation evidence only; no compilation or test execution.\n'
    + 'export const manifest = ' + inspect(manifest, {
      depth: null, maxArrayLength: null, maxStringLength: null, compact: false, customInspect: false,
    }) + ';\n');
  mkdirSync(dirname(resolve(args.out)), { recursive: true });
  mkdirSync(args.out); // Exclusive even if another preparer raced the initial existence check.
  for (const [name, body] of Object.entries(files)) {
    const output = join(args.out, name);
    writeFileSync(output, body, { flag: 'wx' });
    assert(readFileSync(output).equals(body), name + ': output readback mismatch');
  }
  const receipt = descriptor(files['manifest.mjs']);
  console.log(`manifest: ${join(args.out, 'manifest.mjs')}\nbytes: ${receipt.bytes}\nsha256: ${receipt.sha256}`);
}

main();
