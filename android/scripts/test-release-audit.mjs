import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync, rmSync, symlinkSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, basename } from 'node:path';
import { spawnSync } from 'node:child_process';
import * as audit from './release-audit.mjs';
import { digestBytes, CONTROL_LIBRARIES } from './release-payload.mjs';
import { elf, zip, OLD, NEW, OTHER, profile, VERIFY, lineageSigner, LINEAGE, SINGLE, MANIFEST } from './test-release-fixtures.mjs';

const parse = (verify = VERIFY, lineage = LINEAGE) => audit.rotationIdentity(verify, lineage, NEW, OLD);
const APK = '/public/actual.apk', SIGNER = '/sdk/build-tools/37.0.0/apksigner';

test('rotation accepts actual tool format, order, capabilities and API bounds', () => {
  const result = parse();
  assert.deepEqual(result.lineage.map(item => item.certificate_sha256), [OLD, NEW]);
  assert.equal(result.lineage[0].capabilities['installed data'], true);
  assert.equal(result.lineage[0].capabilities.rollback, false);
  assert.deepEqual(result.profiles, [
    { scheme: 'V3.0', min_sdk: 24, max_sdk: 32, certificate_sha256: OLD },
    { scheme: 'V3.1', min_sdk: 33, max_sdk: 2147483647, certificate_sha256: NEW },
  ]);
  parse(VERIFY.replaceAll('minSdkVersion=24', 'minSdkVersion=28'));
});
test('rotation rejects forged lineage order, missing/extra signers and wrong certificates', () => {
  for (const lineage of [
    lineageSigner(1, NEW) + lineageSigner(2, OLD), lineageSigner(2, OLD) + lineageSigner(1, NEW),
    lineageSigner(1, OLD), LINEAGE + lineageSigner(3, OTHER), LINEAGE.replace(OLD, OTHER), LINEAGE.replace(NEW, OTHER),
  ]) assert.throws(() => parse(VERIFY, lineage));
});
test('rotation requires unambiguous complete installed-data capabilities', () => {
  for (const lineage of [
    LINEAGE.replace('Has installed data capability: true\n', ''),
    LINEAGE.replace('Has installed data capability: true', 'Has installed data capability: false'),
    LINEAGE.replace('Has installed data capability: true', 'Has installed data capability: true\nHas installed data capability: false'),
    'Has installed data capability: true\n' + LINEAGE,
    LINEAGE.replace('Has installed data capability: true', 'Has installed data capability: TRUE'),
    LINEAGE.replace('Has auth capability          : true\n', ''),
  ]) assert.throws(() => parse(VERIFY, lineage));
});
test('rotation rejects extra profiles, signers and certificate records', () => {
  for (const extra of [
    profile('V3.1', 36, 2147483647, OTHER), profile('V3.0', 24, 32, OLD),
    `Signer #2 certificate SHA-256 digest: ${OTHER}\n`, `certificate SHA-256 digest: ${OTHER}\n`,
    'Number of signers: 1\n', 'Number of signers: 2\n',
  ]) assert.throws(() => parse(VERIFY + extra));
});
test('rotation rejects unknown or duplicate lineage certificate fields', () => {
  for (const extra of [
    `Signer #2 in lineage certificate SHA-256 digest: ${NEW}\n`,
    `Signer #2 in lineage unexpected certificate: ${OTHER}\n`,
    `Signer #1 in lineage certificate SHA-256 digest: ${OLD}\n`,
  ]) assert.throws(() => parse(VERIFY, LINEAGE + extra));
});
test('rotation binds each expected digest to its correct SDK profile', () => {
  const swapped = VERIFY.replaceAll(NEW, OTHER).replaceAll(OLD, NEW).replaceAll(OTHER, OLD);
  for (const verify of [swapped, VERIFY.replaceAll(OLD, OTHER), VERIFY.replaceAll(NEW, OLD)]) assert.throws(() => parse(verify));
});
test('rotation rejects SDK gaps, overlap and nonmaximal current profile', () => {
  for (const [before, after] of [
    ['minSdkVersion=33', 'minSdkVersion=32'], ['minSdkVersion=33', 'minSdkVersion=34'],
    ['maxSdkVersion=2147483647', 'maxSdkVersion=36'], ['maxSdkVersion=32', 'maxSdkVersion=33'],
    ['maxSdkVersion=32', 'maxSdkVersion=31'], ['minSdkVersion=24', 'minSdkVersion=29'], ['minSdkVersion=24', 'minSdkVersion=0'],
  ]) assert.throws(() => parse(VERIFY.replaceAll(before, after)));
});
test('rotation rejects unverified, duplicated or unexpected valid signature schemes', () => {
  for (const verify of [
    VERIFY.replace('Verifies\n', ''), VERIFY.replace('Number of signers: 1', 'Number of signers: 2'),
    VERIFY.replace('Scheme v3): true', 'Scheme v3): false'), VERIFY.replace('Scheme v3.1): true', 'Scheme v3.1): false'),
    VERIFY.replace('Scheme v3.2): false', 'Scheme v3.2): true'), VERIFY + 'Verified using v3 scheme (APK Signature Scheme v3): true\n',
  ]) assert.throws(() => parse(verify));
  for (const expected of [null, OLD]) assert.throws(() => audit.rotationIdentity(VERIFY, LINEAGE, expected, OLD), /distinct/);
});
test('default signing rejects rotated APKs without reading lineage', () => {
  const calls = [];
  assert.throws(() => audit.signingIdentity(SIGNER, APK, NEW, null, command => { calls.push(command); return VERIFY; }), /exactly one verified signing certificate/);
  assert.equal(calls.length, 1);
});
test('single signing certificate behavior is preserved', () => {
  assert.deepEqual(audit.signingIdentity(SIGNER, APK, NEW, null, () => SINGLE), [NEW, ['CN=Release'], null]);
  assert.equal(audit.signingIdentity(SIGNER, APK, null, null, () => SINGLE)[0], NEW);
  assert.throws(() => audit.signingIdentity(SIGNER, APK, OLD, null, () => SINGLE), /does not match/);
});
test('explicit rotation verifies then reads cryptographic lineage from the same APK', () => {
  const calls = [];
  const [digest, , rotation] = audit.signingIdentity(SIGNER, APK, NEW, OLD, command => {
    calls.push(command); return calls.length === 1 ? VERIFY : LINEAGE;
  });
  assert.equal(digest, NEW); assert.ok(rotation);
  assert.deepEqual(calls, [
    [SIGNER, 'verify', '--verbose', '--print-certs', APK], [SIGNER, 'lineage', '--in', APK, '--print-certs'],
  ]);
});
test('nonzero verify or lineage exit cannot be replaced by valid-looking output', () => {
  for (const failAt of [0, 1]) {
    let calls = 0;
    const run = command => audit.tool(command, () => {
      const index = calls++;
      return { status: index === failAt ? 1 : 0, stdout: index === 0 ? VERIFY : LINEAGE, stderr: 'synthetic-secret' };
    });
    assert.throws(() => audit.signingIdentity(SIGNER, APK, NEW, OLD, run), error => /failed with exit 1/.test(error.message) && !error.message.includes('synthetic-secret'));
    assert.equal(calls, failAt + 1);
  }
  assert.throws(() => audit.tool([SIGNER], () => ({ error: { code: 'ENOENT', message: 'private' } })), /could not run \(ENOENT\)/);
});
test('real subprocess failure is sanitized and uses no shell', () => {
  assert.throws(() => audit.tool([process.execPath, '-e', 'process.stdout.write("private"); process.stderr.write("private"); process.exit(3)']), error => /failed with exit 3/.test(error.message) && !error.message.includes('private'));
  assert.equal(audit.tool([process.execPath, '-e', 'process.stdout.write(process.argv[1])', 'literal;$(false)']), 'literal;$(false)');
});
test('certificate normalization and invalid digest handling match the CLI contract', () => {
  assert.equal(audit.certificateDigest(' AA:'.repeat(32)), OLD);
  for (const value of ['', 'a'.repeat(63), 'g'.repeat(64)]) assert.throws(() => audit.certificateDigest(value), /SHA-256 digest/);
});

function invoke(argv, inspect = path => ({ path, certificate_sha256: NEW, version_code: 104, shell_profileable: true, native_libraries: [{ abi: 'arm64-v8a' }] })) {
  let stdout = '', stderr = ''; const calls = [], writes = [];
  const code = audit.main(argv, {
    audit: (...args) => { calls.push(args); return inspect(...args); },
    stdout: value => { stdout += value; }, stderr: value => { stderr += value; },
    writeOutput: (path, value) => { writes.push([path, value]); },
  });
  return { code, stdout, stderr, calls, writes };
}
test('CLI rejects rotation without a distinct current digest before auditing', () => {
  for (const args of [
    ['--expected-previous-certificate', OLD],
    ['--expected-previous-certificate', OLD, '--expected-certificate', OLD], ['--production'],
    ['--expected-certificate', 'invalid'], ['--minimum-version-code', '1.5'], ['--unknown'],
  ]) {
    const result = invoke([APK, ...args]); assert.equal(result.code, 2); assert.equal(result.calls.length, 0);
  }
});
test('CLI normalizes and forwards explicit previous certificate', () => {
  const result = invoke([APK, '--expected-certificate', NEW.toUpperCase(), '--expected-previous-certificate', Array(32).fill('aa').join(':')]);
  assert.equal(result.code, 0); assert.equal(result.calls[0][2], NEW); assert.equal(result.calls[0].at(-1), OLD);
});
test('CLI defaults to the product version and accepts an explicit historical version', () => {
  assert.equal(invoke([APK]).calls[0][5], '0.1.0');
  assert.equal(invoke([APK, '--version', '0.1.1']).calls[0][5], '0.1.1');
});
test('CLI exact ABI filename bindings cover every APK once', () => {
  assert.equal(invoke([APK, '--expected-abi', 'actual.apk=arm64-v8a']).code, 0);
  for (const args of [
    ['--expected-abi', ''], ['--expected-abi', '=arm64-v8a'], ['--expected-abi', 'actual.apk='],
    ['--expected-abi', 'actual.apk=arm64-v8a', '--expected-abi', 'actual.apk=arm64-v8a'],
    ['--expected-abi', 'other.apk=arm64-v8a'], ['--expected-abi', 'actual.apk=x86_64'],
    ['--expected-abi', 'actual.apk=arm64-v8a,x86_64'], ['/other/actual.apk', '--expected-abi', 'actual.apk=arm64-v8a'],
    ['/public/other.apk', '--expected-abi', 'actual.apk=arm64-v8a'],
  ]) assert.equal(invoke([APK, ...args]).code, 1);
});
test('CLI enforces update floor, profileability and matching certificates', () => {
  assert.equal(invoke([APK, '--minimum-version-code', '104', '--require-profileable']).code, 0);
  for (const floor of ['0', '-1', '105']) assert.equal(invoke([APK, '--minimum-version-code', floor]).code, 1);
  assert.match(invoke([APK, '--require-profileable'], path => ({ path, certificate_sha256: NEW, shell_profileable: false })).stderr, /not shell-profileable/);
  assert.match(invoke([APK, '/public/other.apk'], path => ({ path, certificate_sha256: path === APK ? NEW : OLD })).stderr, /certificates differ/);
});
test('CLI report schema, mapping hashes and relative-path rules are preserved without receipt files', () => {
  const directory = mkdtempSync(join(tmpdir(), 'release-audit-'));
  try {
    const apk = join(directory, 'fixture.zip'), mapping = join(directory, 'mapping.txt'), output = join(directory, 'report.json');
    writeFileSync(apk, zip({})); writeFileSync(mapping, 'synthetic R8 mapping');
    const result = invoke([apk, '--mapping', mapping, '--relative-paths', '--output', output, '--production', '--expected-certificate', NEW]);
    assert.equal(result.code, 0); assert.equal(result.stdout, ''); assert.equal(result.writes.length, 1);
    const report = JSON.parse(result.writes[0][1]);
    assert.equal(report.result, 'pass'); assert.equal(report.mode, 'production'); assert.equal(report.apks[0].path, 'fixture.zip');
    assert.deepEqual(report.r8_mapping, { path: 'mapping.txt', bytes: 20, sha256: digestBytes('synthetic R8 mapping') });
    assert.match(invoke([apk, '--relative-paths']).stderr, /requires --output/);
    assert.match(invoke([apk, '--relative-paths', '--output', join(directory, 'nested/report.json')]).stderr, /beside the output/);
    writeFileSync(mapping, ''); assert.match(invoke([apk, '--mapping', mapping]).stderr, /mapping is empty/);
    const outsideLink = join(directory, 'outside.zip'); symlinkSync('/elsewhere/not-present.zip', outsideLink);
    // Existing artifact symlinks must resolve to the actual artifact directory.
    const second = mkdtempSync(join(tmpdir(), 'release-audit-other-'));
    try {
      const other = join(second, 'fixture.zip'); writeFileSync(other, zip({}));
      const link = join(directory, 'linked.zip'); symlinkSync(other, link);
      assert.match(invoke([link, '--relative-paths', '--output', output]).stderr, /beside the output/);
    } finally { rmSync(second, { recursive: true, force: true }); }
  } finally { rmSync(directory, { recursive: true, force: true }); }
});
test('CLI entrypoint provides help and parse errors without SDK or artifact access', () => {
  const script = new URL('./release-audit.mjs', import.meta.url).pathname;
  const help = spawnSync(process.execPath, [script, '--help'], { encoding: 'utf8' });
  assert.equal(help.status, 0); assert.match(help.stdout, /--current-control/);
  const invalid = spawnSync(process.execPath, [script, APK, '--production'], { encoding: 'utf8' });
  assert.equal(invalid.status, 2); assert.match(invalid.stderr, /requires --expected-certificate/);
});

test('ELF32/64 and both endiannesses preserve PT_LOAD metadata', () => {
  for (const bits of [32, 64]) for (const endian of ['LE', 'BE']) {
    assert.deepEqual(audit.elfLoadSegments(elf({ bits, endian })), [{ offset: 0, address: 0, alignment: 16384 }]);
  }
  assert.deepEqual(audit.elfLoadSegments(elf({ offset: 1n, address: 16385n, alignment: 32768n })), [{ offset: 1, address: 16385, alignment: 32768 }]);
  assert.match(JSON.stringify(audit.elfLoadSegments(elf({ address: 0xffffffffffffc000n }))), /18446744073709535232/);
});
test('ELF rejects malformed headers, missing segments and every 16 KiB alignment violation', () => {
  for (const value of [Buffer.alloc(10), Buffer.alloc(64), elf({ alignment: 4096n }), elf({ alignment: 24576n }), elf({ offset: 1n }), elf({ type: 2 })]) assert.throws(() => audit.elfLoadSegments(value));
  for (const mutate of [data => { data[4] = 3; }, data => { data[5] = 3; }, data => data.writeBigUInt64LE(500n, 32), data => data.writeUInt16LE(1, 54), data => data.writeUInt16LE(0, 56)]) {
    const data = elf(); mutate(data); assert.throws(() => audit.elfLoadSegments(data));
  }
});
test('native inventory validates stored ZIP alignment and compressed libraries across all ABIs', () => {
  for (const [abi, bits, machine] of [['arm64-v8a', 64, 183], ['x86_64', 64, 62], ['armeabi-v7a', 32, 40], ['x86', 32, 3]]) {
    for (const options of [{ align: 16384 }, { method: 8 }]) {
      const name = `lib/${abi}/libsample.so`, data = elf({ bits, machine });
      const [row] = audit.nativeInventory(zip({ [name]: data }, options));
      assert.equal(row.path, name); assert.equal(row.abi, abi); assert.equal(row.elf_machine, machine); assert.equal(row.bytes, data.length);
      assert.equal(row.zip_method, options.method || 0); if (!options.method) assert.equal(row.zip_data_offset % 16384, 0);
    }
  }
  assert.throws(() => audit.nativeInventory(zip({ 'lib/arm64-v8a/libsample.so': elf() })), /ZIP aligned/);
  assert.throws(() => audit.nativeInventory(zip({ 'lib/x86_64/libsample.so': elf() }, { method: 8 })), /architecture/);
  assert.throws(() => audit.nativeInventory(zip({ 'lib/unknown/libsample.so': elf() }, { method: 8 })), /architecture/);
  assert.throws(() => audit.nativeInventory(zip([['duplicate', 'a'], ['duplicate', 'b']])), /duplicate ZIP/);
  const oversized = zip({ 'lib/arm64-v8a/libsample.so': elf() }, { method: 8 });
  oversized.writeUInt32LE(256 * 1024 * 1024 + 1, oversized.indexOf(Buffer.from([80, 75, 1, 2])) + 24);
  assert.throws(() => audit.nativeInventory(oversized), /memory bound/);
});
test('manifest flags fail closed on duplicate and noninteger typed values', () => {
  assert.equal(audit.manifestBoolean('', 'debuggable'), false);
  assert.equal(audit.manifestBoolean('A: android:debuggable(0x1)=(type 0x12)0x0', 'debuggable'), false);
  assert.equal(audit.manifestBoolean('A: android:debuggable(0x1)=(type 0x12)0xffffffff', 'debuggable'), true);
  assert.equal(audit.manifestBoolean('A: android:debuggable=(type 0x10)0x1', 'debuggable'), true);
  for (const text of ['A: android:debuggable=true', 'A: android:debuggable=(type 0x03)0x1', 'A: android:debuggable=(type 0x12)0x0\nA: android:debuggable=(type 0x12)0x0']) assert.throws(() => audit.manifestBoolean(text, 'debuggable'));
});
test('shell-profileable requires one direct application child without nested elements', () => {
  assert.equal(audit.shellProfileable(MANIFEST), true); assert.equal(audit.shellProfileable('E: manifest\n  E: application'), false);
  assert.equal(audit.shellProfileable(MANIFEST + '      A: android:enabled=(type 0x12)0x0\n'), false);
  assert.equal(audit.shellProfileable(MANIFEST.replace('0xffffffff', '0x0')), false);
  for (const text of [MANIFEST + '    E: profileable\n', MANIFEST + '      E: child\n', MANIFEST.replace('  E: application\n', ''), MANIFEST.replace('    E: profileable', '    E: activity\n      E: profileable')]) assert.throws(() => audit.shellProfileable(text));
});

function mockTool({ verify = SINGLE, lineage = LINEAGE, manifest = MANIFEST, badging = "package: name='app.smallthingz.control' versionCode='104' versionName='0.1.0'", failZipalign = false } = {}, calls = []) {
  return command => {
    calls.push(command);
    if (command[1] === 'verify') return verify;
    if (command[1] === 'lineage') return lineage;
    if (command[2] === 'badging') return badging;
    if (command[2] === 'xmltree') return manifest;
    if (basename(command[0]) === 'zipalign') {
      if (failZipalign) throw new Error('zipalign failed with exit 1');
      return '';
    }
    throw new Error('Unexpected tool invocation');
  };
}
test('audit composes signature, AndroidManifest, zipalign, native inventory and SHA checks', () => {
  const directory = mkdtempSync(join(tmpdir(), 'release-audit-'));
  try {
    const path = join(directory, 'fixture.zip'), bytes = zip({ 'lib/arm64-v8a/libsample.so': elf() }, { align: 16384 });
    writeFileSync(path, bytes); const calls = [];
    const row = audit.audit(path, '/sdk', NEW, true, 'app.smallthingz.control', '0.1.0', null, mockTool({}, calls));
    assert.equal(row.sha256, digestBytes(bytes)); assert.equal(row.bytes, bytes.length); assert.equal(row.version_code, 104);
    assert.equal(row.shell_profileable, true); assert.deepEqual(row.bootstrap_credential_assets, []);
    assert.equal(row.native_libraries[0].abi, 'arm64-v8a'); assert.equal(row.signing_rotation, undefined);
    assert.deepEqual(calls.at(-1), ['/sdk/build-tools/37.0.0/zipalign', '-c', '-P', '16', '4', path]);
    const rotation = audit.audit(path, '/sdk', NEW, true, null, '0.1.0', OLD, mockTool({ verify: VERIFY }));
    assert.deepEqual(rotation.signing_rotation, parse());
    for (const options of [
      { verify: SINGLE.replace('CN=Release', 'CN=Android Debug') }, { verify: VERIFY.replaceAll('CN=Release', 'CN=Android Debug') },
      { badging: "package: name='other' versionCode='104' versionName='0.1.0'" },
      { badging: "package: name='app.smallthingz.control' versionCode='104' versionName='0.2.0'" },
      { badging: "package: name='app.smallthingz.control' versionName='0.1.0'" },
      { badging: "package: name='app.smallthingz.control' versionCode='104' versionName='0.1.0'\napplication-debuggable" },
      { manifest: MANIFEST + '  A: android:debuggable=(type 0x12)0x1' },
      { manifest: MANIFEST + '  A: android:testOnly=(type 0x12)0x1' }, { failZipalign: true },
    ]) {
      const previous = options.verify === VERIFY.replaceAll('CN=Release', 'CN=Android Debug') ? OLD : null;
      assert.throws(() => audit.audit(path, '/sdk', NEW, true, 'app.smallthingz.control', '0.1.0', previous, mockTool(options)));
    }
    const forbidden = join(directory, 'forbidden.zip'); writeFileSync(forbidden, zip({ 'assets/control-mcp': 'synthetic-private' }));
    const forbiddenCalls = [];
    assert.throws(() => audit.audit(forbidden, '/sdk', NEW, true, null, '0.1.0', null, mockTool({}, forbiddenCalls)), /bundled credential/);
    assert.equal(forbiddenCalls.length, 0);
    writeFileSync(path, zip(Object.fromEntries([...CONTROL_LIBRARIES].map(name => [name, elf()])), { align: 16384 }));
    assert.match(invoke([path, '--current-control', '--control-generation', 'embedded-python-v1']).stderr, /requires the embedded Python/);
    const composed = invoke([path, '--expected-certificate', NEW, '--package', 'app.smallthingz.control', '--minimum-version-code', '104', '--expected-abi', 'fixture.zip=arm64-v8a', '--require-profileable'], (...args) => audit.audit(...args, mockTool()));
    assert.equal(composed.code, 0); assert.equal(JSON.parse(composed.stdout).apks[0].native_libraries.length, 6);
  } finally { rmSync(directory, { recursive: true, force: true }); }
});

test('symlink CLI entrypoint really validates arguments and imports remain inert', () => {
  const directory = mkdtempSync(join(tmpdir(), 'release-audit-symlink-'));
  try {
    const target = new URL('./release-audit.mjs', import.meta.url);
    const link = join(directory, 'audit-link.mjs');
    symlinkSync(target.pathname, link);
    const result = spawnSync(process.execPath, [link, APK, '--production'], { encoding: 'utf8' });
    assert.equal(result.status, 2); assert.match(result.stderr, /requires --expected-certificate/);
    const imported = spawnSync(process.execPath, ['--input-type=module', '-e', 'await import(process.argv[1])', target.href], { encoding: 'utf8' });
    assert.equal(imported.status, 0); assert.equal(imported.stdout, ''); assert.equal(imported.stderr, '');
  } finally { rmSync(directory, { recursive: true, force: true }); }
});
