#!/usr/bin/env node
/** Offline regression oracles: node --max-old-space-size=256 --test scripts/test_qa_shared_abi.mjs
 * Ports all eleven Python oracles; no compiler, JVM, device, network or receipts.
 * Temporary binary/XML fixtures extend the original in-memory fixture layouts.
 */
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { spawnSync } from 'node:child_process';
import { deflateRawSync } from 'node:zlib';
import test from 'node:test';
import { Definition, TupleSet, allowed_diagnostic, apk, classfile, dex, inheritance_access_errors,
  package_access_pins, resolves, read_zip, write_zip, jar_definitions, runtime_model, check, generate,
  HIDDEN_METHODS, HIDDEN_OWNER, VM_METADATA, HEADER, sha, trace_diagnostics } from './qa_shared_abi.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const SCRATCH = path.join(ROOT, '.tmp');
const TOOL = path.join(ROOT, 'scripts/qa_shared_abi.mjs');
function temporary(fn) {
  fs.mkdirSync(SCRATCH, { recursive: true });
  const dir = fs.mkdtempSync(path.join(SCRATCH, 'qa-abi-regression-'));
  try { return fn(dir); } finally { fs.rmSync(dir, { recursive: true, force: true }); }
}
function capture(fn) {
  const lines = [], original = console.log;
  console.log = line => lines.push(line);
  try { return { value: fn(), lines }; } finally { console.log = original; }
}
function record(widths, values, endian = 'LE') {
  const result = Buffer.alloc(widths.reduce((a, b) => a + b, 0));
  let p = 0;
  widths.forEach((w, i) => { result['writeUInt' + endian](values[i], p, w); p += w; });
  return result;
}
function fixture_dex(owner = 'Lfixture/Child;', parent = 'Ljava/lang/Object;', access_flags = 1, reference = 'missing') {
  // Original fixture: declared constructor/field, UNDEFINED method-table reference.
  const strings = [owner, parent, 'V', 'I', '<init>', reference, 'value'];
  let data = Buffer.alloc(112);
  data.write('dex\n039\0'); data.writeUInt32LE(0x12345678, 40);
  const table = (header, records, widths) => {
    const offset = data.length;
    data.writeUInt32LE(records.length, header); data.writeUInt32LE(offset, header + 4);
    data = Buffer.concat([data, ...records.map(r => record(widths, r))]);
    return offset;
  };
  const string_table = table(56, strings.map(() => [0]), [4]);
  table(64, [0, 1, 2, 3].map(i => [i]), [4]); table(72, [[2, 2, 0]], [4, 4, 4]);
  table(80, [[0, 3, 6]], [2, 2, 4]); table(88, [[0, 0, 4], [0, 0, 5]], [2, 2, 4]);
  const classes = table(96, [[0, access_flags, 1, 0, 0xffffffff, 0, 0, 0]], Array(8).fill(4));
  strings.forEach((value, i) => {
    data.writeUInt32LE(data.length, string_table + i * 4);
    data = Buffer.concat([data, Buffer.from([value.length]), Buffer.from(value), Buffer.from([0])]);
  });
  data.writeUInt32LE(data.length, classes + 24);
  return Buffer.concat([data, Buffer.from([0, 1, 1, 0, 0, 1, 0, 1, 0])]);
}
function fixture_class(owner = 'fixture/Child', parent = 'java/lang/Object', flags = 1, reference = 'Lkotlin/ReplaceWith;') {
  // Same constant pool and minimal declarations as the original classfile oracle.
  const constants = [owner, parent, reference].map(s => Buffer.concat([Buffer.from([1]), record([2], [Buffer.byteLength(s)], 'BE'), Buffer.from(s)]));
  constants.push(Buffer.from([7, 0, 1]), Buffer.from([7, 0, 2]));
  return Buffer.concat([Buffer.from('cafebabe', 'hex'), record([2, 2, 2], [0, 52, 6], 'BE'), ...constants,
    record(Array(7).fill(2), [flags, 4, owner === 'java/lang/Object' ? 0 : 5, 0, 0, 0, 0], 'BE')]);
}
const definitions = entries => new Map(Object.entries(entries));

test('package pins include collapsible intermediates and stop at public boundary', () => {
  const defs = definitions({ 'Lp/Abi;': new Definition([], { access_flags: 0 }),
    'Lp/Middle;': new Definition(['Lp/Abi;'], { access_flags: 0 }),
    'Lp/Leaf;': new Definition(['Lp/Middle;'], { access_flags: 0 }),
    'Lp/Public;': new Definition(['Lp/Leaf;']), 'Lother/BelowPublic;': new Definition(['Lp/Public;']),
    'Lp/Unrelated;': new Definition([], { access_flags: 0 }) });
  assert.deepEqual(package_access_pins(defs, new Set(['Lp/Abi;'])), ['Lp/Leaf;', 'Lp/Middle;', 'Lp/Public;']);
  assert.deepEqual(package_access_pins(defs, new Set(['Lp/Abi;', 'Lp/Public;'])), ['Lp/Leaf;', 'Lp/Middle;']);
  assert.deepEqual(package_access_pins(defs, new Set(['Lp/Public;'])), []);
});
test('package pins cover nonpublic interfaces and reject invalid original edges', () => {
  const defs = definitions({ 'Lp/Api;': new Definition([], { access_flags: 0x600 }),
    'Lp/Impl;': new Definition(['Ljava/lang/Object;', 'Lp/Api;']) });
  assert.deepEqual(package_access_pins(defs, new Set(['Lp/Api;'])), ['Lp/Impl;']);
  defs.set('Lwrong/Impl;', new Definition(['Lp/Api;']));
  assert.throws(() => package_access_pins(defs, new Set(['Lp/Api;'])), /inaccessible parent/);
});
test('relocated child cannot extend package-private ABI parent', () => {
  const parent = 'Lkotlin/collections/CollectionsKt__IterablesKt;';
  const defs = new Map([...dex(fixture_dex('Lqd;', parent, 0x401))[0], ...dex(fixture_dex(parent, undefined, 0))[0]]);
  assert.deepEqual(inheritance_access_errors(defs, defs), [{ child: 'Lqd;', parent, child_access_flags: 0x401, parent_access_flags: 0 }]);
  assert.equal(defs.get(parent).access_flags, 0);
});
test('parent access allows same package or public parent only', () => {
  const parent = 'Lcollections/Base;';
  for (const [child, flags, allowed] of [['Lcollections/Child;', 0, true], ['Lother/Child;', 1, true], ['Lother/Child;', 0, false]]) {
    const defs = new Map([...dex(fixture_dex(child, parent))[0], ...dex(fixture_dex(parent, undefined, flags))[0]]);
    assert.equal(inheritance_access_errors(defs, defs).length === 0, allowed);
  }
});
test('parent access checks interfaces and APP as well as TEST classes', () => {
  const parent = 'Lhidden/Interface;';
  const defs = definitions({ [parent]: new Definition([], { access_flags: 0x600 }),
    'Lapp/Child;': new Definition(['Ljava/lang/Object;', parent]), 'Ltests/Child;': new Definition([parent]) });
  assert.deepEqual(new Set(inheritance_access_errors(defs, defs).map(e => e.child)), new Set(['Lapp/Child;', 'Ltests/Child;']));
});
test('DEX references are not mistaken for definitions', () => {
  const [defs, types, methods, fields] = dex(fixture_dex());
  assert(methods.has(['Lfixture/Child;', 'missing', '()V']));
  assert(!defs.get('Lfixture/Child;').methods.has(['missing', '()V']));
  assert(defs.get('Lfixture/Child;').fields.has(['value', 'I']));
  assert(fields.has(['Lfixture/Child;', 'value', 'I'])); assert(types.has('Ljava/lang/Object;'));
});
test('inherited lookup checks full descriptors and does not inherit constructors', () => {
  const defs = definitions({ 'LParent;': new Definition([], { methods: [['call', '(I)V'], ['<init>', '()V'], ['<clinit>', '()V']], fields: [['value', 'I']] }),
    'LChild;': new Definition(['LParent;']) });
  assert(resolves(defs, 'LChild;', ['call', '(I)V'], 'methods'));
  assert(!resolves(defs, 'LChild;', ['call', '(J)V'], 'methods'));
  assert(!resolves(defs, 'LChild;', ['<init>', '()V'], 'methods'));
  assert(!resolves(defs, 'LChild;', ['<clinit>', '()V'], 'methods'));
  assert(resolves(defs, 'LChild;', ['value', 'I'], 'fields'));
  assert(!resolves(defs, 'LChild;', ['value', 'J'], 'fields'));
  assert(!resolves(defs, 'LMissing;', ['call', '(I)V'], 'methods'));
  defs.get('LParent;').parents.push('LChild;');
  assert(!resolves(defs, 'LChild;', ['missing', '()V'], 'methods'));
});
test('multidex includes classes10 and rejects duplicate definitions', () => temporary(dir => {
  const p = path.join(dir, 'fixture.apk');
  write_zip(p, [['classes.dex', fixture_dex()], ['classes10.dex', fixture_dex('Lfixture/Tenth;')],
    ['classes1.dex', fixture_dex()], ['classes01.dex', fixture_dex()], ['assets/classes.dex', fixture_dex()]]);
  assert.equal(apk(p)[0].size, 2);
  write_zip(p, [['classes.dex', fixture_dex()], ['classes2.dex', fixture_dex()]]);
  assert.throws(() => apk(p), /Duplicate/);
}));
test('empty APK, unknown DEX version, byte order and malformed ULEB fail closed', () => temporary(dir => {
  const p = path.join(dir, 'empty.apk'); write_zip(p, []);
  assert.throws(() => apk(p), /no DEX/);
  const data = fixture_dex(); data.write('041', 4);
  assert.throws(() => dex(data), /version/);
  data.write('039', 4); data.writeUInt32LE(0x78563412, 40);
  assert.throws(() => dex(data), /byte order/);
  data.writeUInt32LE(0x12345678, 40);
  const at = data.readUInt32LE(data.readUInt32LE(60)); data.fill(0xff, at, at + 5);
  assert.throws(() => dex(data), /ULEB128/);
}));
test('classfile annotation descriptor is a symbolic type reference', () => {
  const [name, definition, refs] = classfile(fixture_class());
  assert.equal(name, 'Lfixture/Child;'); assert.deepEqual(definition.parents, ['Ljava/lang/Object;']);
  assert.equal(definition.access_flags, 1); assert(refs.has('Lkotlin/ReplaceWith;'));
  assert.equal(classfile(fixture_class(undefined, undefined, 0))[1].access_flags, 0);
  assert.throws(() => classfile(Buffer.from('not a class')), /Not a classfile/);
});
test('missing runtime dependency is never accepted; hidden exemptions are exact', () => {
  for (const name of ['kotlin.jvm.internal.Lambda', 'androidx.tracing.Trace', 'com.google.errorprone.annotations.Other']) {
    assert(!allowed_diagnostic('Missing class ' + name));
  }
  for (const name of ['CanIgnoreReturnValue', 'MustBeClosed', 'InlineMe']) assert(allowed_diagnostic('Missing class com.google.errorprone.annotations.' + name));
  assert(allowed_diagnostic('Missing class java.lang.invoke.StringConcatFactory'));
  const prefix = 'Missing method android.app.Instrumentation$ActivityResult androidx.test.internal.runner.hidden.ExposedInstrumentationApi.execStartActivity(android.content.Context, android.os.IBinder, android.os.IBinder, ';
  for (const tail of ['android.app.Activity, android.content.Intent, int', 'android.app.Activity, android.content.Intent, int, android.os.Bundle',
    'android.app.Activity, android.content.Intent, int, android.os.Bundle, android.os.UserHandle', 'android.app.Fragment, android.content.Intent, int, android.os.Bundle',
    'java.lang.String, android.content.Intent, int, android.os.Bundle']) {
    assert(allowed_diagnostic(prefix + tail + ')')); assert(!allowed_diagnostic(prefix + tail + ', int)'));
  }
  assert.equal(HIDDEN_METHODS.size, 5);
  for (const m of HIDDEN_METHODS) {
    assert.equal(m[0], HIDDEN_OWNER); assert.equal(m[1], 'execStartActivity');
    assert(!HIDDEN_METHODS.has([m[0], m[1], m[2].replace(')Landroid/', 'I)Landroid/')]));
  }
  assert.equal(VM_METADATA.size, 9); assert(!VM_METADATA.has('Ldalvik/annotation/Other;'));
});

test('ZIP/JAR reader rejects conflicts, ignores META-INF classes, validates CRC and deflate', () => temporary(dir => {
  const p = path.join(dir, 'fixture.jar'), q = path.join(dir, 'other.jar');
  write_zip(p, [['fixture/Child.class', fixture_class()], ['META-INF/versions/9/fixture/Child.class', fixture_class(undefined, undefined, 0)]]);
  write_zip(q, [['fixture/Child.class', fixture_class()]]);
  assert.equal(jar_definitions([p, q])[0].size, 1);
  write_zip(q, [['fixture/Child.class', fixture_class(undefined, undefined, 0)]]);
  assert.throws(() => jar_definitions([p, q]), /Conflicting class/);
  write_zip(q, [['fixture/Child.class', fixture_class()]]);
  const original = fs.readFileSync(q), nameLength = original.readUInt16LE(26), start = 30 + nameLength;
  const packed = deflateRawSync(fixture_class()), centralStart = start + fixture_class().length;
  const local = Buffer.from(original.subarray(0, start)), central = Buffer.from(original.subarray(centralStart, -22)), end = Buffer.from(original.subarray(-22));
  local.writeUInt16LE(8, 8); local.writeUInt32LE(packed.length, 18);
  central.writeUInt16LE(8, 10); central.writeUInt32LE(packed.length, 20); end.writeUInt32LE(start + packed.length, 16);
  fs.writeFileSync(q, Buffer.concat([local, packed, central, end]));
  assert.deepEqual(read_zip(q)[0].read(), fixture_class());
  const broken = Buffer.from(original); broken[start] ^= 1; fs.writeFileSync(q, broken);
  assert.throws(() => read_zip(q)[0].read(), /Corrupt ZIP/);
}));
function model(dir, libs, roots, compileRoots = '') {
  fs.mkdirSync(dir, { recursive: true });
  fs.writeFileSync(path.join(dir, 'uiQa-artifact-libraries.xml'), '<libraries>' + libs + '</libraries>');
  fs.writeFileSync(path.join(dir, 'uiQa-artifact-dependencies.xml'), `<dependencies><compile roots="${compileRoots}"/><package roots="${roots}"/></dependencies>`);
}
test('ZIP entry boundaries reject local-name disagreement and overlaps', () => temporary(dir => {
  const p = path.join(dir, 'fixture.jar');
  write_zip(p, [['First.class', fixture_class()], ['Other.class', fixture_class('fixture/Other')]]);
  const original = fs.readFileSync(p), end = original.length - 22;
  const central = original.readUInt32LE(end + 16);
  const second = central + 46 + original.readUInt16LE(central + 28);
  const otherLocal = original.readUInt32LE(second + 42);
  const read = (data, index = 0) => { fs.writeFileSync(p, data); return read_zip(p)[index].read(); };
  const renamed = Buffer.from(original); renamed[30] = 'X'.charCodeAt(0);
  assert.throws(() => read(renamed), /local filename disagrees/);
  const crossesNext = Buffer.from(original);
  crossesNext.writeUInt32LE(otherLocal, central + 20);
  assert.throws(() => read(crossesNext), /Overlapping ZIP/);
  const crossesDirectory = Buffer.from(original);
  crossesDirectory.writeUInt32LE(original.length - central, second + 20);
  assert.throws(() => read(crossesDirectory, 1), /Overlapping ZIP/);
  const extraCrossesNext = Buffer.from(original);
  extraCrossesNext.writeUInt16LE(otherLocal, 28);
  assert.throws(() => read(extraCrossesNext), /Overlapping ZIP/);
  const repeatedOffset = Buffer.from(original); repeatedOffset.writeUInt32LE(0, second + 42);
  assert.throws(() => read(repeatedOffset), /Overlapping ZIP/);
  // Central records need not follow physical order; both valid entries survive.
  const reordered = Buffer.concat([original.subarray(0, central), original.subarray(second, end),
    original.subarray(central, second), original.subarray(end)]);
  assert.deepEqual(read(reordered), fixture_class('fixture/Other'));
  assert.deepEqual(read(reordered, 1), fixture_class());
}));
test('runtime model uses only package roots, empty project jars, XML entities and path lists', () => temporary(dir => {
  model(dir, '<library name="runtime&amp;one" jars="/a&amp;b.jar:/two.jar"/><library name="compile" jars="/ignored.jar"/><library name="project"/>', 'project,runtime&amp;one', 'compile');
  assert.deepEqual(runtime_model(dir), new Map([['runtime&one', ['/a&b.jar', '/two.jar']]]));
  fs.writeFileSync(path.join(dir, 'uiQa-artifact-dependencies.xml'), '<dependencies><package roots="absent"/></dependencies>');
  assert.throws(() => runtime_model(dir), /Unknown runtime/);
  fs.writeFileSync(path.join(dir, 'uiQa-artifact-dependencies.xml'), '<dependencies><package roots="project"></dependencies>');
  assert.throws(() => runtime_model(dir), /Mismatched/);
}));
function platform(dir) {
  fs.mkdirSync(path.join(dir, 'optional'), { recursive: true });
  const android = path.join(dir, 'android.jar');
  write_zip(android, [['java/lang/Object.class', fixture_class('java/lang/Object')]]);
  for (const name of ['base', 'runner']) write_zip(path.join(dir, 'optional/android.test.' + name + '.jar'), []);
  return android;
}
test('check report and CLI retain exact success/failure summaries; APP + TEST access fails', () => temporary(dir => {
  const args = { android_jar: platform(dir), app_apk: path.join(dir, 'app.apk'), test_apk: path.join(dir, 'test.apk'), output: '/dev/null' };
  const parent = 'Lhidden/Parent;';
  write_zip(args.app_apk, [['classes.dex', fixture_dex(parent, undefined, 0)], ['classes2.dex', fixture_dex('Lapp/Child;', parent)]]);
  write_zip(args.test_apk, [['classes.dex', fixture_dex('Ltests/Child;', parent, 1, '<init>')]]);
  let report;
  const result = capture(() => check(args, { write_report: (_, r) => { report = r; } }));
  assert.equal(result.value, 1);
  assert.deepEqual(result.lines, ['{"inaccessible_parents": 2, "missing_fields": 0, "missing_methods": 0, "missing_types": 0}']);
  assert.deepEqual(report.inaccessible_parents.map(e => e.child), ['Lapp/Child;', 'Ltests/Child;']); assert.equal(report.passed, false);
  write_zip(args.app_apk, [['classes.dex', fixture_dex(parent, undefined, 1)], ['classes2.dex', fixture_dex('Lapp/Child;', parent)]]);
  const success = capture(() => check(args, { write_report: (_, r) => { report = r; } }));
  assert.equal(success.value, 0); assert.equal(report.passed, true);
  assert.equal(report.app_classes, 2); assert.equal(report.test_classes, 1);
  assert.deepEqual(report.missing_methods, []); assert.deepEqual(report.missing_fields, []); assert.deepEqual(report.missing_types, []);
  const cli = spawnSync(process.execPath, ['--max-old-space-size=128', TOOL, 'check', ...Object.entries(args).flatMap(([k, v]) => ['--' + k.replaceAll('_', '-'), v])], { encoding: 'utf8', timeout: 10000 });
  assert.equal(cli.status, 0, cli.stderr); assert.equal(cli.stdout, success.lines[0] + '\n'); assert.equal(cli.stderr, '');
  write_zip(args.test_apk, [['classes.dex', fixture_dex('Ltests/Child;', parent)]]);
  assert.equal(capture(() => check(args, { write_report: (_, r) => { report = r; } })).value, 1);
  assert.deepEqual(report.missing_methods, [['Ltests/Child;', 'missing', '()V']]);
  write_zip(args.test_apk, [['classes.dex', fixture_dex(parent)]]);
  assert.throws(() => check(args), /App\/test DEX define duplicate/);
}));
function generation_fixture(dir) {
  const args = { app_model: path.join(dir, 'app-model'), test_model: path.join(dir, 'test-model'), test_classes: path.join(dir, 'classes'),
    android_jar: platform(dir), trace_jar: path.join(dir, 'trace.jar'), java: '/unused/java', output: path.join(dir, 'output'), target_jar: [] };
  fs.mkdirSync(args.test_classes); fs.writeFileSync(path.join(args.test_classes, 'Source.class'), fixture_class('tests/Source', 'p/Abi', 1, 'Lp/Anno;'));
  const target = path.join(dir, 'target.jar'), extra = path.join(dir, 'explicit.jar'), source = path.join(dir, 'support.jar');
  write_zip(target, [['p/Abi.class', fixture_class('p/Abi', undefined, 0, '')],
    ['p/Middle.class', fixture_class('p/Middle', 'p/Abi', 0, '')], ['p/Public.class', fixture_class('p/Public', 'p/Middle', 1, '')],
    ['other/BelowPublic.class', fixture_class('other/BelowPublic', 'p/Public', 1, '')],
    ['p/Anno.class', fixture_class('p/Anno', undefined, 0x2601, '')]]);
  write_zip(extra, []); write_zip(source, []); write_zip(args.trace_jar, []);
  args.target_jar = [extra, extra];
  model(args.app_model, `<library name="shared" jars="${target}"/><library name="project"/>`, 'shared,project');
  model(args.test_model, `<library name="shared" jars="${target}"/><library name="support" jars="${source}"/><library name="compile" jars="/must-not-be-read.jar"/>`, 'shared,support', 'compile');
  return { args, target, extra, source };
}
const TRACED_RULES = '-keep class p.Abi {\n  public void exact(int);\n}\n';
const EXPECTED_RULE_BODY = TRACED_RULES + '-keep @interface p.Anno {\n}\n' +
  '# Same-package descendants of non-public ABI ancestors; no members retained.\n' +
  '-keep,allowshrinking class p.Middle {\n}\n-keep,allowshrinking class p.Public {\n}\n';
test('generate preserves exact TraceReferences invocation, rule body, annotation supplement and access pins', () => temporary(dir => {
  const { args, target, extra, source } = generation_fixture(dir);
  let report, sourceJar;
  const result = capture(() => generate(args, {
    run_trace(command) {
      sourceJar = command[command.indexOf('--source') + 1];
      assert.deepEqual(command, [args.java, '-Xmx1g', '-cp', args.trace_jar, 'com.android.tools.r8.tracereferences.TraceReferences',
        '--keep-rules', '--map-diagnostics:MissingDefinitionsDiagnostic', 'error', 'warning',
        '--lib', args.android_jar, '--lib', path.join(dir, 'optional/android.test.base.jar'), '--lib', path.join(dir, 'optional/android.test.runner.jar'),
        '--source', sourceJar, '--source', source, '--target', extra, '--target', target, '--output', path.join(args.output, 'trace.pro')]);
      assert.deepEqual(read_zip(sourceJar).map(e => e.name), ['Source.class']);
      fs.writeFileSync(path.join(args.output, 'trace.pro'), TRACED_RULES);
      return { status: 0, stdout: '', stderr: '' };
    }, write_report(p, r) { assert.equal(p, path.join(args.output, 'inputs.json')); report = r; },
  }));
  assert.equal(result.value, 0); assert.deepEqual(result.lines, ['{"kept_types": 4, "supplemental_types": ["Lp/Anno;"]}']);
  // Normalize ONLY the generator header .py -> .mjs; every rule byte must match.
  const legacyGolden = HEADER.replace('qa_shared_abi.mjs', 'qa_shared_abi.py') + EXPECTED_RULE_BODY;
  const normalizedHeaderOnly = legacyGolden.replace(/^# Generated by scripts\/qa_shared_abi\.py generate\./, '# Generated by scripts/qa_shared_abi.mjs generate.');
  assert.equal(fs.readFileSync(path.join(args.output, 'rules.pro'), 'utf8'), normalizedHeaderOnly);
  assert.deepEqual(report.package_access_pins, ['Lp/Middle;', 'Lp/Public;']); assert.deepEqual(report.supplemental_types, ['Lp/Anno;']);
  assert.equal(report.referenced_abi_types, 2); assert.equal(report.kept_types, 4);
  assert.equal(report.source_classfiles, 1); assert.deepEqual(report.source_dependencies, ['support']);
  assert.equal(report.rules_sha256, sha(path.join(args.output, 'rules.pro')));
  assert.equal(report.script_sha256, sha(TOOL)); assert.deepEqual(report.explicit_target_jars, { [extra]: sha(extra) });
  assert(!fs.existsSync(sourceJar)); assert(!fs.existsSync(path.join(args.output, 'inputs.json')));
}));
test('generate fails closed on missing, unexpected and failed TraceReferences diagnostics', () => temporary(dir => {
  const { args } = generation_fixture(dir);
  const accepted = 'Warning: Missing class com.google.errorprone.annotations.InlineMe (referenced from: tests.Source)\n';
  for (const [diagnostic, status, expected] of [
    [accepted, 0, null],
    ['Warning: Missing class kotlin.jvm.internal.Lambda (referenced from: tests.Source)\n', 0, /Unresolved/],
    [accepted + 'Warning: unrelated warning\n', 0, /Unexpected/],
    [accepted + 'Missing class kotlin.jvm.internal.Lambda\n', 0, /Unexpected/],
    [accepted + 'Warning: Missing class kotlin.jvm.internal.Lambda\n', 0, /Unexpected/],
    [accepted + 'Missing class com.google.errorprone.annotations.InlineMe\n', 0, /Unexpected/],
    [accepted + 'Missing field unknown.Owner.value\n', 0, /Unexpected/],
    [accepted.trimEnd() + ' trailing text\n', 0, /Unexpected/],
    [accepted + 'Missing class kotlin.jvm.internal.Lambda (referenced from: tests.Source)\n', 0, /Unresolved/],
    ['Warning: unrelated warning\n', 0, /Unexpected/],
    ['', 1, /Unresolved/], [accepted, null, /Unresolved/],
  ]) {
    let reported = false, scratch;
    const run = () => capture(() => generate(args, { run_trace(command) {
      scratch = path.dirname(command[command.indexOf('--source') + 1]);
      fs.writeFileSync(path.join(args.output, 'trace.pro'), TRACED_RULES);
      return { status, stdout: diagnostic, stderr: '' };
    }, write_report(_, report) { reported = true; assert.deepEqual(report.accepted_non_runtime_diagnostics, ['Missing class com.google.errorprone.annotations.InlineMe']); } }));
    if (expected) { assert.throws(run, expected); assert(!reported); } else { assert.equal(run().value, 0); assert(reported); }
    assert(!fs.existsSync(scratch)); assert.equal(fs.readFileSync(path.join(args.output, 'trace.log'), 'utf8'), diagnostic);
  }
}));
test('TraceReferences diagnostic parser preserves known context formats and exact allowances', () => {
  const inline = 'Missing class com.google.errorprone.annotations.InlineMe';
  const concat = 'Missing class java.lang.invoke.StringConcatFactory';
  const log = 'Warning: ' + inline + ' (referenced from: android.os.Bundle androidx.test.InstrumentationRegistry.getArguments() and 2 other contexts)\r\n' +
    concat + ' (referenced from: void androidx.test.core.app.InstrumentationActivityInvoker.startActivity(android.content.Intent, android.os.Bundle) and 102 other contexts)\r\n\r\n';
  assert.deepEqual(trace_diagnostics(log), [inline, concat]);
  assert.deepEqual(trace_diagnostics(' \n\t\r\n'), []);
  for (const line of [inline, inline + ' (referenced from: )', inline + ' (referenced from: tests.Source',
    'Missing field unknown.Owner.value', 'Warning: Missing anything unparsed']) {
    assert.throws(() => trace_diagnostics(log + line + '\n'), /Unexpected TraceReferences/);
  }
});
test('retained R8 diagnostic log passes complete-line validation', {
  skip: !process.env.QA_ABI_TRACE_GIT_REF,
}, () => {
  const saved = spawnSync('git', ['show', process.env.QA_ABI_TRACE_GIT_REF], { cwd: ROOT, timeout: 10000, maxBuffer: 1024 * 1024, encoding: 'utf8' });
  assert.equal(saved.status, 0, saved.stderr);
  const messages = trace_diagnostics(saved.stdout);
  assert.equal(messages.length, 10);
  assert.equal(messages.filter(m => m.startsWith('Missing method android.app.Instrumentation$ActivityResult ')).length, 5);
  assert.equal(messages.filter(m => m.startsWith('Missing class com.google.errorprone.annotations.')).length, 3);
  assert(messages.includes('Missing class java.lang.invoke.StringConcatFactory'));
  assert(messages.some(m => m.startsWith('Missing method java.lang.invoke.CallSite java.lang.invoke.StringConcatFactory.makeConcatWithConstants(')));
});
test('generate validates explicit targets, compiled inputs and source/target overlap before tracing', () => temporary(dir => {
  const { args, target } = generation_fixture(dir);
  const options = { run_trace() { assert.fail('TraceReferences must not run'); }, write_report() { assert.fail('No report on failure'); } };
  args.target_jar.push(dir); assert.throws(() => generate(args, options), /existing class JAR/); args.target_jar.pop();
  args.target_jar.push(path.join(args.test_classes, 'Source.class')); assert.throws(() => generate(args, options), /existing class JAR/); args.target_jar.pop();
  fs.renameSync(args.test_classes, args.test_classes + '-saved');
  assert.throws(() => generate(args, options), /No compiled test/); fs.renameSync(args.test_classes + '-saved', args.test_classes);
  write_zip(target, [['tests/Source.class', fs.readFileSync(path.join(args.test_classes, 'Source.class'))]]);
  assert.throws(() => generate(args, options), /Overlapping test-only/);
}));
test('CLI help and usage errors keep exit semantics', () => {
  for (const [args, status, match] of [[['--help'], 0, /generate,check/], [['generate', '--help'], 0, /repeatable/],
    [[], 2, /required: mode/], [['other'], 2, /invalid choice/], [['check'], 2, /--app-apk/],
    [['check', '--app-apk'], 2, /expected one argument/], [['check', '--unknown', 'x'], 2, /unrecognized arguments/]]) {
    const result = spawnSync(process.execPath, ['--max-old-space-size=128', TOOL, ...args], { encoding: 'utf8', timeout: 10000 });
    assert.equal(result.status, status, result.stderr); assert.match(result.stdout + result.stderr, match);
  }
});

test('symlink CLI runs main for file and checkout links while imports stay inert', () => temporary(dir => {
  const fileLink = path.join(dir, 'abi.mjs'), checkoutLink = path.join(dir, 'checkout');
  fs.symlinkSync(TOOL, fileLink);
  fs.symlinkSync(ROOT, checkoutLink, 'dir');
  for (const entry of [fileLink, path.join(checkoutLink, 'scripts/qa_shared_abi.mjs')]) {
    const result = spawnSync(process.execPath, ['--max-old-space-size=128', entry, 'check'], { encoding: 'utf8', timeout: 10000 });
    assert.equal(result.status, 2, result.stderr);
    assert.equal(result.stdout, '');
    assert.match(result.stderr, /the following arguments are required: --app-apk, --test-apk, --android-jar, --output/);
  }
  const source = `await import(${JSON.stringify(pathToFileURL(fileLink).href)}); process.stdout.write('import-only');`;
  for (const argv of [[], ['nonexistent-entrypoint']]) {
    const result = spawnSync(process.execPath, ['--max-old-space-size=128', '--input-type=module', '--eval', source, ...argv], { encoding: 'utf8', timeout: 10000 });
    assert.equal(result.status, 0, result.stderr);
    assert.equal(result.stdout, 'import-only'); assert.equal(result.stderr, '');
  }
}));

test('DEX accepts precisely versions 035 through 040', () => {
  for (let version = 35; version <= 40; version++) {
    const data = fixture_dex(); data.write(String(version).padStart(3, '0'), 4);
    assert.equal(dex(data)[0].size, 1);
  }
});
test('ZIP central directory supports data descriptors and ZIP64 sizes/offsets', () => temporary(dir => {
  const p = path.join(dir, 'fixture.jar'), bytes = fixture_class();
  write_zip(p, [['Child.class', bytes]]);
  const raw = fs.readFileSync(p), start = 30 + raw.readUInt16LE(26), directory = start + bytes.length;
  const local = Buffer.from(raw.subarray(0, start)), central = Buffer.from(raw.subarray(directory, -22)), end = Buffer.from(raw.subarray(-22));
  local.writeUInt16LE(8, 6); local.fill(0, 14, 26); central.writeUInt16LE(8, 8);
  const descriptor = record([4, 4, 4, 4], [0x08074b50, raw.readUInt32LE(14), bytes.length, bytes.length]);
  end.writeUInt32LE(directory + descriptor.length, 16);
  fs.writeFileSync(p, Buffer.concat([local, bytes, descriptor, central, end]));
  assert.deepEqual(read_zip(p)[0].read(), bytes);
  const extra = Buffer.alloc(28); extra.writeUInt16LE(1); extra.writeUInt16LE(24, 2);
  extra.writeBigUInt64LE(BigInt(bytes.length), 4); extra.writeBigUInt64LE(BigInt(bytes.length), 12); extra.writeBigUInt64LE(0n, 20);
  central.writeUInt32LE(0xffffffff, 20); central.writeUInt32LE(0xffffffff, 24); central.writeUInt32LE(0xffffffff, 42); central.writeUInt16LE(extra.length, 30);
  const centralAt = directory + descriptor.length, centralSize = central.length + extra.length;
  const zip64 = Buffer.alloc(56); zip64.writeUInt32LE(0x06064b50); zip64.writeBigUInt64LE(44n, 4);
  zip64.writeUInt16LE(45, 12); zip64.writeUInt16LE(45, 14);
  zip64.writeBigUInt64LE(1n, 24); zip64.writeBigUInt64LE(1n, 32);
  zip64.writeBigUInt64LE(BigInt(centralSize), 40); zip64.writeBigUInt64LE(BigInt(centralAt), 48);
  const locator = Buffer.alloc(20); locator.writeUInt32LE(0x07064b50); locator.writeBigUInt64LE(BigInt(centralAt + centralSize), 8); locator.writeUInt32LE(1, 16);
  end.writeUInt16LE(0xffff, 8); end.writeUInt16LE(0xffff, 10); end.writeUInt32LE(0xffffffff, 12); end.writeUInt32LE(0xffffffff, 16);
  fs.writeFileSync(p, Buffer.concat([local, bytes, descriptor, central, extra, zip64, locator, end]));
  assert.deepEqual(read_zip(p)[0].read(), bytes);
}));
test('check reports missing descriptor types and undeclared fields', () => temporary(dir => {
  const args = { android_jar: platform(dir), app_apk: path.join(dir, 'app.apk'), test_apk: path.join(dir, 'test.apk'), output: '/dev/null' };
  write_zip(args.app_apk, [['classes.dex', fixture_dex('Lapp/Main;')]]);
  const data = fixture_dex('Ltests/Child;', 'Lmissing/Parent;', 1, '<init>');
  const classData = data.readUInt32LE(data.readUInt32LE(100) + 24);
  // Keep the reference table but omit the field declaration in class_data.
  const noField = Buffer.concat([data.subarray(0, classData), Buffer.from([0, 0, 1, 0, 0, 1, 0])]);
  write_zip(args.test_apk, [['classes.dex', noField]]);
  let report;
  assert.equal(capture(() => check(args, { write_report: (_, r) => { report = r; } })).value, 1);
  assert.deepEqual(report.missing_types, ['Lmissing/Parent;']); assert.deepEqual(report.missing_fields, [['Ltests/Child;', 'value', 'I']]);
  assert.deepEqual(report.missing_methods, []);
}));

// Optional real-fixture parity, kept out of the default bounded unit run.
// Set QA_ABI_APP_APK, QA_ABI_TEST_APK, QA_ABI_ANDROID_JAR and optionally
// QA_ABI_REPORT_GIT_REF (revision:path to an existing report, never materialized).
const external = ['QA_ABI_APP_APK', 'QA_ABI_TEST_APK', 'QA_ABI_ANDROID_JAR'];
test('external APK fixture preserves historical results and checks both inheritance graphs', {
  skip: !external.every(key => process.env[key]), timeout: 45000,
}, async () => {
  let report;
  const result = capture(() => check({ app_apk: process.env.QA_ABI_APP_APK, test_apk: process.env.QA_ABI_TEST_APK,
    android_jar: process.env.QA_ABI_ANDROID_JAR, output: '/dev/null' }, { write_report: (_, r) => { report = r; } }));
  assert.equal(result.value, 0); assert.deepEqual(report.inaccessible_parents, []);
  if (process.env.QA_ABI_REPORT_GIT_REF) {
    const ref = process.env.QA_ABI_REPORT_GIT_REF;
    const saved = spawnSync('git', ['show', ref], { cwd: ROOT, timeout: 10000, maxBuffer: 8 * 1024 * 1024 });
    assert.equal(saved.status, 0, saved.stderr.toString());
    const { gunzipSync } = await import('node:zlib');
    const expected = JSON.parse((ref.endsWith('.gz') ? gunzipSync(saved.stdout) : saved.stdout).toString());
    for (const [key, value] of Object.entries(expected)) {
      // Older receipts predate parent-access checking: retain the NEW stronger
      // scope explicitly, while comparing every other historical field exactly.
      if (key === 'scope' && !Object.hasOwn(expected, 'inaccessible_parents')) continue;
      assert.deepEqual(report[key], value, key);
    }
    assert.match(report.scope, /direct parent package access/);
  }
});
