import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import {
  ROOT, ALIAS, PASSWORD_ENV, SigningError, declaredCoreClasses, privatePath,
  writePrivate, certificate, signingMaterial, publicEnvironment, run,
  parseOptions, inspectStandaloneArchive, auditCommand, publishArtifacts,
} from './sign-preview.mjs';
import { ZipArchive, CONTROL_LIBRARIES, TUNNEL_NOTICES, inspectControlNativePayload, requireCredentialFreeApk } from './release-payload.mjs';

// Only private, synthetic fixtures under /tmp. No real keys, key generation,
// signing commands, repository artifacts, or JSON receipts are used by this suite.
const DER = Buffer.from('synthetic public certificate fixture; not DER');
const DIGEST = createHash('sha256').update(DER).digest('hex');
const PASSWORD = '7'.repeat(64);
function fixture(t, initialized = true) {
  const temporary = fs.mkdtempSync(path.join(fs.realpathSync('/tmp'), 'control-sign-test-'));
  fs.chmodSync(temporary, 0o700);
  t.after(() => fs.rmSync(temporary, { recursive: true, force: true }));
  const directory = path.join(temporary, 'rc/signing');
  const environment = { ...publicEnvironment(), XDG_DATA_HOME: temporary };
  const calls = [];
  const execute = (command, env) => {
    // Deliberately never invoke keytool or apksigner, including generation paths.
    calls.push(command);
    assert.equal(env[PASSWORD_ENV]?.length, 64);
    assert.equal(command.includes(env[PASSWORD_ENV]), false);
    if (command.includes('-genkeypair')) {
      writePrivate(command[command.indexOf('-keystore') + 1], 'synthetic non-key bytes');
      return Buffer.alloc(0);
    }
    assert.ok(command.includes('-exportcert'));
    return DER;
  };
  if (initialized) {
    fs.mkdirSync(directory, { recursive: true, mode: 0o700 });
    writePrivate(path.join(directory, 'preview.p12'), 'synthetic non-key bytes');
    writePrivate(path.join(directory, 'password'), `${PASSWORD}\n`);
    writePrivate(path.join(directory, 'certificate.sha256'), `${DIGEST}\n`);
  }
  return { temporary, directory, environment, execute, calls };
}
const declaration = name => Buffer.from(`  Class descriptor  : '${name}'\n`);

test('modified UTF-8 strings preserve actual owned declarations', () => {
  const dump = Buffer.concat([declaration('Ldev/aicore/app/phone/PhoneAppTools;'), Buffer.from([0xc0, 0x80, 10]),
    declaration('Landroidx/Example;'), declaration('Ldev/aicore/app/BuildConfig;')]);
  assert.deepEqual(declaredCoreClasses(dump), ['Ldev/aicore/app/BuildConfig;', 'Ldev/aicore/app/phone/PhoneAppTools;']);
});
test('modified UTF-8 cannot mask forbidden IPC declarations', () => {
  assert.throws(() => declaredCoreClasses(Buffer.concat([Buffer.from([0xc0, 0x80, 10]), declaration('Ldev/aicore/app/ipc/Forbidden;')])), /Unexpected declared Core or IPC class/);
});
test('string references cannot satisfy the declaration gate', () => {
  assert.throws(() => declaredCoreClasses(Buffer.from('const-string "Ldev/aicore/app/phone/PhoneAppTools;"\n')), /no class declarations/);
});
test('owned generated names, duplicate declarations and surrogate escape match the old contract', () => {
  assert.deepEqual(declaredCoreClasses(Buffer.concat([declaration('Ldev/aicore/app/R$string;'), declaration('Ldev/aicore/app/R;'), declaration('Ldev/aicore/app/R;')])),
    ['Ldev/aicore/app/R$string;', 'Ldev/aicore/app/R;', 'Ldev/aicore/app/R;']);
  const invalid = Buffer.concat([Buffer.from("Class descriptor : 'Ldev/aicore/app/phone/"), Buffer.from([0xff]), Buffer.from(";'\n")]);
  assert.equal(declaredCoreClasses(invalid)[0], 'Ldev/aicore/app/phone/\udcff;');
  assert.deepEqual(declaredCoreClasses(declaration('Lother/Example;')), []);
  assert.throws(() => declaredCoreClasses(Buffer.concat([Buffer.from([0xa0]), declaration('Lother/Example;')])), /no class declarations/);
});

test('private writes are exclusive, mode 600, and reject symlinks', t => {
  const f = fixture(t);
  const target = path.join(f.temporary, 'exclusive');
  writePrivate(target, 'fixture');
  privatePath(target, 0o600);
  assert.throws(() => writePrivate(target, 'replacement'), { code: 'EEXIST' });
  const link = `${target}-link`;
  fs.symlinkSync(target, link);
  assert.throws(() => privatePath(link, 0o600), /non-symlink/);
  assert.throws(() => writePrivate(link, 'replacement'), { code: 'EEXIST' });
  assert.equal(fs.readFileSync(target, 'utf8'), 'fixture');
});
test('existing state preserves identity and never initializes or replaces files', t => {
  const f = fixture(t);
  const before = ['preview.p12', 'password', 'certificate.sha256'].map(name => fs.readFileSync(path.join(f.directory, name)));
  const material = signingMaterial('fixture-keytool', DIGEST, f);
  try {
    assert.equal(material.digest, DIGEST);
    assert.equal(material.env[PASSWORD_ENV], PASSWORD);
    assert.equal(f.calls.length, 1);
    assert.ok(f.calls[0].includes('-exportcert'));
    assert.equal(f.calls[0][f.calls[0].indexOf('-alias') + 1], ALIAS);
  } finally { material.lock.close(); }
  assert.deepEqual(['preview.p12', 'password', 'certificate.sha256'].map(name => fs.readFileSync(path.join(f.directory, name))), before);
});
test('OS lock excludes another process, remains held after utility exits, then releases', t => {
  const f = fixture(t);
  const material = signingMaterial('fixture-keytool', DIGEST, f);
  const lockPath = path.join(f.directory, '.lock');
  const probe = () => spawnSync('flock', ['--nonblock', lockPath, process.execPath, '-e', 'process.exit(0)'], { encoding: 'utf8' });
  try {
    assert.equal(probe().status, 1);
    assert.throws(() => signingMaterial('fixture-keytool', DIGEST, f), /locked/);
  } finally { material.lock.close(); }
  material.lock.close();
  assert.equal(probe().status, 0);
});
test('signer respects locks acquired by another process', t => {
  const f = fixture(t);
  const moduleUrl = new URL('./sign-preview.mjs', import.meta.url).href;
  const program = `import { signingMaterial } from ${JSON.stringify(moduleUrl)}; try { signingMaterial('unused', ${JSON.stringify(DIGEST)}, { execute() { throw Error('must not inspect certificate'); } }); process.exit(2); } catch (error) { process.exit(/locked/.test(error.message) ? 0 : 3); }`;
  const child = spawnSync('flock', [path.join(f.directory, '.lock'), process.execPath, '--input-type=module', '-e', program], { env: f.environment, encoding: 'utf8' });
  assert.equal(child.status, 0, child.stderr);
});
for (const [name, mutate, expected] of [
  ['wrong pin', f => fs.writeFileSync(path.join(f.directory, 'certificate.sha256'), '0'.repeat(64)), /pin does not match/],
  ['malformed password', f => fs.writeFileSync(path.join(f.directory, 'password'), 'invalid'), /unexpected format/],
  ['non-ASCII password', f => fs.writeFileSync(path.join(f.directory, 'password'), `\u00a0${PASSWORD}\u00a0`), /must be ASCII/],
  ['non-ASCII pin', f => fs.writeFileSync(path.join(f.directory, 'certificate.sha256'), `\ufeff${DIGEST}`), /must be ASCII/],
  ['unexpected state', f => writePrivate(path.join(f.directory, 'surprise'), 'fixture'), /incomplete or unexpected/],
  ['incomplete state', f => fs.unlinkSync(path.join(f.directory, 'preview.p12')), /incomplete or unexpected/],
  ['public password', f => fs.chmodSync(path.join(f.directory, 'password'), 0o644), /owned, non-symlink 600/],
  ['public directory', f => fs.chmodSync(f.directory, 0o755), /owned, non-symlink 700/],
  ['public lock', f => { writePrivate(path.join(f.directory, '.lock'), ''); fs.chmodSync(path.join(f.directory, '.lock'), 0o644); }, /owned, non-symlink 600/],
  ['symlink key', f => { const key = path.join(f.directory, 'preview.p12'); fs.renameSync(key, path.join(f.temporary, 'dummy')); fs.symlinkSync(path.join(f.temporary, 'dummy'), key); }, /owned, non-symlink/],
  ['symlink lock', f => fs.symlinkSync(path.join(f.directory, 'password'), path.join(f.directory, '.lock')), /ELOOP/],
]) {
  test(`rejects ${name} without generating or replacing signing state`, t => {
    const f = fixture(t);
    mutate(f);
    assert.throws(() => signingMaterial('fixture-keytool', DIGEST, f), expected);
    assert.equal(f.calls.some(command => command.includes('-genkeypair')), false);
  });
}
test('different expected update certificate fails and releases lock', t => {
  const f = fixture(t);
  assert.throws(() => signingMaterial('fixture-keytool', '1'.repeat(64), f), /required update signer/);
  const material = signingMaterial('fixture-keytool', DIGEST, f);
  material.lock.close();
});
test('expected signer never creates a missing directory', t => {
  const f = fixture(t, false);
  assert.throws(() => signingMaterial('fixture-keytool', DIGEST, f), { code: 'ENOENT' });
  assert.equal(fs.existsSync(path.join(f.temporary, 'rc')), false);
  assert.equal(f.calls.length, 0);
});
test('fresh initialization contract uses env-only passwords and private files with a fake keytool', t => {
  const f = fixture(t, false);
  const material = signingMaterial('fixture-keytool', null, f);
  try {
    privatePath(f.directory, 0o700, true);
    for (const name of ['preview.p12', 'password', 'certificate.sha256', '.lock']) privatePath(path.join(f.directory, name), 0o600);
    assert.equal(material.digest, DIGEST);
    const command = f.calls[0];
    for (const token of ['-genkeypair', 'PKCS12', 'RSA', '3072', '10000', '-storepass:env', '-keypass:env']) assert.ok(command.includes(token));
  } finally { material.lock.close(); }
});
test('interrupted initialization stays incomplete and cannot regenerate', t => {
  const f = fixture(t, false);
  assert.throws(() => signingMaterial('fixture-keytool', null, { ...f, execute() { throw new SigningError('synthetic interruption'); } }), /synthetic interruption/);
  assert.throws(() => signingMaterial('fixture-keytool', null, f), /incomplete or unexpected/);
  assert.equal(f.calls.length, 0);
});
test('relative and repository-resolving signing directories fail before reads or writes', t => {
  const f = fixture(t, false);
  assert.throws(() => signingMaterial('fixture-keytool', null, { ...f, environment: { ...f.environment, XDG_DATA_HOME: 'relative' } }), /must be absolute/);
  assert.throws(() => signingMaterial('fixture-keytool', null, { ...f, root: f.temporary }), /outside the repository/);
  fs.symlinkSync(ROOT, path.join(f.temporary, 'repo-link'));
  assert.throws(() => signingMaterial('fixture-keytool', null, { ...f, environment: { ...f.environment, XDG_DATA_HOME: path.join(f.temporary, 'repo-link') } }), /outside the repository/);
});
test('symlink signing directory is refused', t => {
  const f = fixture(t);
  const moved = path.join(f.temporary, 'moved');
  fs.renameSync(f.directory, moved);
  fs.symlinkSync(moved, f.directory);
  assert.throws(() => signingMaterial('fixture-keytool', DIGEST, f), /owned, non-symlink 700/);
});
test('empty certificate export fails without exposing tool output', () => {
  assert.throws(() => certificate('unused', 'unused', {}, () => Buffer.alloc(0)), /own certificate/);
});
test('tool failure diagnostics and spawn errors never expose fixture secrets', () => {
  const marker = 'synthetic-diagnostic-must-not-appear';
  assert.throws(() => run([process.execPath, '-e', `console.log('${marker}'); console.error('${marker}'); process.exit(9)`]), error => {
    assert.equal(error.message, 'Signing tool failed with exit 9.');
    return true;
  });
  assert.throws(() => run([`/nonexistent/${marker}`]), error => !error.message.includes(marker));
  const clean = publicEnvironment({ PATH: process.env.PATH, [PASSWORD_ENV]: marker });
  assert.equal(Object.hasOwn(clean, PASSWORD_ENV), false);
  assert.equal(run([process.execPath, '-e', `process.stdout.write(String(process.env.${PASSWORD_ENV} === undefined))`], clean).toString(), 'true');
});
test('symlink CLI rejects a missing required option value before accessing signing material', t => {
  const f = fixture(t, false);
  const alias = path.join(f.temporary, 'sign-preview-link.mjs');
  fs.symlinkSync(fileURLToPath(new URL('./sign-preview.mjs', import.meta.url)), alias);
  const result = spawnSync(process.execPath, [alias, '--expected-certificate'], {
    env: f.environment, encoding: 'utf8',
  });
  assert.equal(result.status, 1);
  assert.equal(result.stdout, '');
  assert.match(result.stderr, /control preview signing failed: Invalid signing arguments; use --help for usage\./);
  assert.deepEqual(fs.readdirSync(f.temporary), ['sign-preview-link.mjs']);
});
test('CLI accepts preserved options and rejects invalid expected certificates without echoing values', () => {
  const parsed = parseOptions(['--sdk', '/fixture/sdk', '--keytool', '/fixture/keytool', '--output-dir', '/fixture/output', '--expected-certificate', DIGEST], {});
  assert.equal(parsed['expected-certificate'], DIGEST);
  for (const value of [DIGEST.toUpperCase(), '', 'private-fixture-value', 'a'.repeat(63), 'a'.repeat(65), `${DIGEST}\n`]) {
    assert.throws(() => parseOptions(['--expected-certificate', value]), /lowercase SHA-256/);
  }
  assert.throws(() => parseOptions(['--private-fixture-value']), error => !error.message.includes('private-fixture-value'));
  const help = spawnSync(process.execPath, [fileURLToPath(new URL('./sign-preview.mjs', import.meta.url)), '--help'], { encoding: 'utf8' });
  assert.equal(help.status, 0);
  assert.match(help.stdout, /--expected-certificate/);
});

// Minimal uncompressed ZIP writer for public synthetic APK payload fixtures.
function zip(entries) {
  let offset = 0;
  const locals = [], central = [];
  for (const [name, raw] of entries) {
    const data = Buffer.from(raw), filename = Buffer.from(name);
    let crc = 0xffffffff;
    for (const byte of data) { crc ^= byte; for (let i = 0; i < 8; i++) crc = (crc >>> 1) ^ ((crc & 1) ? 0xedb88320 : 0); }
    crc = (crc ^ 0xffffffff) >>> 0;
    const local = Buffer.alloc(30), directory = Buffer.alloc(46);
    local.writeUInt32LE(0x04034b50); local.writeUInt16LE(20, 4); local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(data.length, 18); local.writeUInt32LE(data.length, 22); local.writeUInt16LE(filename.length, 26);
    directory.writeUInt32LE(0x02014b50); directory.writeUInt16LE(20, 4); directory.writeUInt16LE(20, 6);
    directory.writeUInt32LE(crc, 16); directory.writeUInt32LE(data.length, 20); directory.writeUInt32LE(data.length, 24);
    directory.writeUInt16LE(filename.length, 28); directory.writeUInt32LE(offset, 42);
    locals.push(local, filename, data); central.push(directory, filename);
    offset += local.length + filename.length + data.length;
  }
  const tail = Buffer.alloc(22), directory = Buffer.concat(central);
  tail.writeUInt32LE(0x06054b50); tail.writeUInt16LE(entries.length, 8); tail.writeUInt16LE(entries.length, 10);
  tail.writeUInt32LE(directory.length, 12); tail.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, directory, tail]);
}
const publicEntries = () => [...CONTROL_LIBRARIES, ...TUNNEL_NOTICES].map(name => [name, 'public synthetic fixture']);
test('shared payload module accepts public native fixture and rejects both credential assets', () => {
  const archive = new ZipArchive(zip(publicEntries()));
  requireCredentialFreeApk(archive);
  assert.deepEqual(inspectControlNativePayload(archive), [CONTROL_LIBRARIES, null]);
  for (const name of ['assets/control-mcp', 'assets/control-chatgpt-tunnel']) {
    assert.throws(() => requireCredentialFreeApk(new ZipArchive(zip([...publicEntries(), [name, 'synthetic marker']]))), /credential asset/);
  }
});
test('standalone inspection integrates shared ZIP reader and cleans multidex extraction', t => {
  const f = fixture(t, false);
  const archive = new ZipArchive(zip([...publicEntries(), ['classes.dex', 'synthetic dex'], ['classes2.dex', 'synthetic dex']]));
  const payload = inspectStandaloneArchive(archive, 'fixture-dexdump', f.temporary, inspectControlNativePayload, command => {
    assert.equal(fs.readFileSync(command[1], 'utf8'), 'synthetic dex');
    privatePath(command[1], 0o600);
    return declaration('Ldev/aicore/app/phone/Fixture;');
  });
  assert.deepEqual(payload.nativeLibraries, [...CONTROL_LIBRARIES].sort());
  assert.equal(payload.retainedCoreNamespaceDeclarations.length, 2);
  assert.equal(Object.hasOwn(payload, 'embeddedPython'), false);
  assert.deepEqual(fs.readdirSync(f.temporary), []);
});
test('standalone rejects missing notices, models, and forbidden declarations; cleans failure extraction', t => {
  const f = fixture(t, false);
  const make = entries => new ZipArchive(zip(entries));
  assert.throws(() => inspectStandaloneArchive(make([...CONTROL_LIBRARIES].map(name => [name, 'public'])), '', f.temporary, inspectControlNativePayload), /public notices/);
  for (const name of ['assets/models/fixture', 'assets/model/fixture', 'assets/a.ONNX', 'assets/model-probe-identity.json']) {
    assert.throws(() => inspectStandaloneArchive(make([...publicEntries(), [name, 'public']]), '', f.temporary, inspectControlNativePayload), /model asset/);
  }
  assert.throws(() => inspectStandaloneArchive(make([...publicEntries(), ['classes.dex', 'synthetic']]), '', f.temporary, inspectControlNativePayload,
    () => declaration('Ldev/aicore/app/ipc/Forbidden;')), /Unexpected declared Core/);
  assert.deepEqual(fs.readdirSync(f.temporary), []);
});
test('embedded runtime audit metadata is retained', t => {
  const f = fixture(t, false);
  const runtime = { version: 'fixture' };
  const payload = inspectStandaloneArchive(new ZipArchive(zip(publicEntries())), '', f.temporary, () => [CONTROL_LIBRARIES, runtime]);
  assert.deepEqual(payload.embeddedPython, runtime);
});
test('audit handoff requires native topics and binds source root, identity, ARM64, mapping and relative paths', () => {
  const args = auditCommand('/fixture/release-audit.mjs', '/fixture/sdk', DIGEST, '/fixture/control-arm64-v8a.apk', '/fixture/mapping.gz', '/fixture/receipt');
  assert.deepEqual(args, [process.execPath, '/fixture/release-audit.mjs', '--sdk', '/fixture/sdk', '--package', 'app.smallthingz.control', '--version', '0.1.0',
    '--minimum-version-code', '37', '--expected-certificate', DIGEST, '--expected-abi', 'control-arm64-v8a.apk=arm64-v8a', '--mapping', '/fixture/mapping.gz',
    '--current-control', '--control-generation', 'native-topics-v1', '--control-source-root', ROOT,
    '--relative-paths', '--output', '/fixture/receipt', '/fixture/control-arm64-v8a.apk']);
  assert.equal(args.includes(PASSWORD), false);
});
test('publication replaces artifacts, makes them public and binds receipt last', t => {
  const f = fixture(t, false);
  const stage = path.join(f.temporary, 'stage'), output = path.join(f.temporary, 'output');
  fs.mkdirSync(stage, { mode: 0o700 }); fs.mkdirSync(output, { mode: 0o700 });
  // No JSON test receipts. Plain fixture markers test atomic replacement only.
  const names = ['mapping.gz', 'fixture.apk', 'fixture.sha256', 'receipt'];
  for (const name of names) { writePrivate(path.join(stage, name), `new ${name}`); writePrivate(path.join(output, name), `old ${name}`); }
  publishArtifacts(stage, output, names);
  assert.deepEqual(fs.readdirSync(stage), []);
  for (const name of names) {
    assert.equal(fs.readFileSync(path.join(output, name), 'utf8'), `new ${name}`);
    assert.equal(fs.statSync(path.join(output, name)).mode & 0o777, 0o644);
  }
  writePrivate(path.join(stage, names[0]), 'partial update');
  assert.throws(() => publishArtifacts(stage, output, names), { code: 'ENOENT' });
  assert.equal(fs.readFileSync(path.join(output, 'receipt'), 'utf8'), 'new receipt');
});
