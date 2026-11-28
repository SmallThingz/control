import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import * as real from './release-payload.mjs';
import { elf, zip } from './test-release-fixtures.mjs';

const ARM64 = elf(), TOPICS = Buffer.from('synthetic topics contract fixture'), NOTICE = Buffer.from('synthetic public runtime notice');
// Only this isolated in-memory module gets synthetic digest pins. Production has
// no CLI/environment/test override, and no source/JSON fixture is written to disk.
let source = readFileSync(new URL('./release-payload.mjs', import.meta.url), 'utf8');
for (const [digest, replacement] of [
  [real.SQLITE_SHA256, real.digestBytes(ARM64)], [real.TOPICS_SHA256, real.digestBytes(TOPICS)],
  ...Object.values(real.PYTHON_NOTICES).map(digest => [digest, real.digestBytes(NOTICE)]),
  ...Object.values(real.TUNNEL_BINARIES).map(digest => [digest, real.digestBytes(ARM64)]),
]) source = source.replaceAll(digest, replacement);
source += '\n//# sourceURL=release-payload-test-fixture.mjs\n';
const payload = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));
const historical = () => Object.fromEntries([...real.CONTROL_LIBRARIES].map(name => [name, ARM64]));
const sources = () => Object.fromEntries([...real.PYTHON_APP_FILES].map(name => [name, name === 'topics.py' ? TOPICS : Buffer.from('synthetic adapter')]));
function entries() {
  return {
    ...Object.fromEntries([...real.CONTROL_LIBRARIES, ...real.PYTHON_LIBRARIES].map(name => [name, ARM64])),
    ...Object.fromEntries([...real.PYTHON_REQUIRED_ASSETS].map(name => [name, 'synthetic build asset'])),
    [real.PYTHON_ASSETS + 'build.json']: JSON.stringify({ python_version: '3.13' }),
    [real.PYTHON_APP]: zip(sources(), { method: 8 }),
    [real.PYTHON_STDLIB]: zip({ [real.SQLITE_EXTENSION]: ARM64 }, { method: 8 }),
    ...Object.fromEntries(Object.keys(real.PYTHON_NOTICES).map(name => [name, NOTICE])),
    ...Object.fromEntries([...real.TUNNEL_NOTICES].map(name => [name, NOTICE])),
  };
}
const inspect = value => payload.inspectControlNativePayload(zip(value));
const current = value => payload.inspectLegacyEmbeddedControlPayload(zip(value));

test('historical exact Control payload is supported, but cannot qualify as current', () => {
  const [libs, info] = real.inspectControlNativePayload(zip(historical()));
  assert.deepEqual(libs, real.CONTROL_LIBRARIES); assert.equal(info, null);
  assert.throws(() => real.inspectLegacyEmbeddedControlPayload(zip(historical())), /requires the embedded Python/);
});
test('embedded runtime shape and metadata preserve the contract', () => {
  const [libs, info] = inspect(entries());
  assert.deepEqual(libs, new Set([...real.CONTROL_LIBRARIES, ...real.PYTHON_LIBRARIES]));
  assert.deepEqual(info, { version: '3.13.16', topicsSha256: payload.TOPICS_SHA256, sqliteExtension: real.SQLITE_EXTENSION, publicNotices: Object.keys(real.PYTHON_NOTICES).sort() });
  const result = current(entries());
  assert.deepEqual(result.embedded_python, info); assert.deepEqual(result.tunnel_binaries, payload.TUNNEL_BINARIES);
  assert.deepEqual(Object.keys(result.tunnel_notices), [...real.TUNNEL_NOTICES].sort());
  const alternate = entries(); alternate[real.PYTHON_ASSETS + 'build.json'] = JSON.stringify({ python_version: '3.13.16' }); inspect(alternate);
});
test('production pins are enforced without test overrides', () => {
  assert.throws(() => real.inspectControlNativePayload(zip(entries())), /notice changed/);
  assert.equal(real.SQLITE_SHA256, '962445ae677bb3ed18360dee871dbf23fcc094772acb1e7daeb4c0ad58704f65');
  assert.equal(real.TOPICS_SHA256, 'bc52b8bca1a3dcfba3dfbabfcc60f1f97cd03303746dd3202c1002c740f2fb68');
});
test('current qualification pins both tunnel binaries and requires nonempty notices', () => {
  for (const name of Object.keys(real.TUNNEL_BINARIES)) assert.throws(() => current({ ...entries(), [name]: Buffer.concat([ARM64, Buffer.from('changed')]) }), /packaging pin/);
  for (const name of real.TUNNEL_NOTICES) {
    const missing = entries(); delete missing[name];
    assert.throws(() => current(missing), /Missing required/);
    assert.throws(() => current({ ...entries(), [name]: '' }), /Unexpected size/);
  }
});
test('credential assets fail before content is read, without leaking their contents', () => {
  for (const name of real.CREDENTIAL_ASSETS) {
    const bytes = zip({ ...entries(), [name]: 'synthetic-secret-do-not-emit' });
    for (const check of [real.requireCredentialFreeApk, payload.inspectLegacyEmbeddedControlPayload]) {
      assert.throws(() => check(bytes), error => /bundled credential/.test(error.message) && !error.message.includes('synthetic-secret'));
    }
  }
  real.requireCredentialFreeApk(zip(historical()));
});
test('rejects unknown, missing, duplicate and wrong-ABI native libraries', () => {
  const changed = entries(), name = 'lib/arm64-v8a/libpython3.13.so';
  changed['lib/x86_64/libpython3.13.so'] = changed[name]; delete changed[name];
  for (const value of [changed, { ...entries(), 'lib/arm64-v8a/libunexpected.so': ARM64 }]) assert.throws(() => inspect(value), /Unexpected native/);
  const missing = entries(); delete missing[name]; assert.throws(() => inspect(missing), /Unexpected native/);
  assert.throws(() => inspect({ ...entries(), [name]: elf({ machine: 62 }) }), /AArch64 ELF/);
  assert.throws(() => inspect({ ...entries(), [name]: Buffer.alloc(10) }), /AArch64 ELF/);
  assert.throws(() => inspect([...Object.entries(entries()), [name, ARM64]]), /duplicate native/);
});
test('required runtime assets and notice entries are exact and pinned', () => {
  for (const name of real.PYTHON_REQUIRED_ASSETS) {
    const missing = entries(); delete missing[name]; assert.throws(() => inspect(missing), /missing required embedded/);
    assert.throws(() => inspect([...Object.entries(entries()), [name, 'duplicate']]), /requires one/);
  }
  for (const name of Object.keys(real.PYTHON_NOTICES)) {
    const missing = entries(); delete missing[name]; assert.throws(() => inspect(missing), /requires one/);
    assert.throws(() => inspect({ ...entries(), [name]: 'changed' }), /notice changed/);
    assert.throws(() => inspect({ ...entries(), [name]: '' }), /Unexpected size/);
  }
  for (const metadata of ['null', '[]', '"3.13"', '{', '{"python_version":"3.12"}', '']) {
    assert.throws(() => inspect({ ...entries(), [real.PYTHON_ASSETS + 'build.json']: metadata }), /runtime|metadata|Unexpected size/);
  }
});
test('nested app sources and SQLite extension cannot change, disappear or duplicate', () => {
  const changed = sources(); changed['topics.py'] = Buffer.concat([TOPICS, Buffer.from('changed')]);
  assert.throws(() => inspect({ ...entries(), [real.PYTHON_APP]: zip(changed) }), /pinned Control engine/);
  for (const app of [{ ...sources(), 'extra.py': 'extra' }, [['topics.py', TOPICS]], [...Object.entries(sources()), ['topics.py', TOPICS]]]) {
    assert.throws(() => inspect({ ...entries(), [real.PYTHON_APP]: zip(app) }), /Unexpected embedded Python app/);
  }
  assert.throws(() => inspect({ ...entries(), [real.PYTHON_STDLIB]: zip({ [real.SQLITE_EXTENSION]: Buffer.concat([ARM64, Buffer.from('changed')]) }) }), /pinned ARM64 runtime/);
  for (const sqlite of [{}, [[real.SQLITE_EXTENSION, ARM64], [real.SQLITE_EXTENSION, ARM64]]]) {
    assert.throws(() => inspect({ ...entries(), [real.PYTHON_STDLIB]: zip(sqlite) }), /exactly one ARM64 SQLite/);
  }
});
test('current qualification rejects duplicates of any entry', () => {
  assert.throws(() => current([...Object.entries(entries()), ['extra', 'one'], ['extra', 'two']]), /duplicate entries/);
});
test('ZIP supports deflate, stored, data descriptors, comments, prefixes and ZIP64', () => {
  for (const options of [{}, { method: 8 }, { method: 8, descriptor: true }, { comment: 'comment' }, { prefix: Buffer.from('prefix') }, { zip64: true }, { zip64: true, method: 8, prefix: Buffer.from('prefix') }]) {
    const archive = new real.ZipArchive(zip({ 'entry.txt': 'contents', 'empty/': '' }, options));
    assert.deepEqual(archive.namelist(), ['entry.txt', 'empty/']);
    assert.equal(archive.read('entry.txt').toString(), 'contents'); assert.equal(archive.read('empty/').length, 0);
    assert.throws(() => archive.read('entry.txt', 1), /Unexpected size/);
  }
});
test('ZIP rejects corrupt CRC, truncated directory, header disagreement and inflated size lies', () => {
  const original = zip({ 'entry.txt': 'contents' });
  const corrupt = Buffer.from(original); corrupt[30 + 'entry.txt'.length] ^= 1;
  assert.throws(() => new real.ZipArchive(corrupt).read('entry.txt'), /CRC/);
  const mismatch = Buffer.from(original); mismatch[30] ^= 1;
  assert.throws(() => new real.ZipArchive(mismatch).read('entry.txt'), /disagrees/);
  assert.throws(() => new real.ZipArchive(original.subarray(0, original.length - 1)), /ZIP/);
  const bomb = zip({ x: 'longer than advertised' }, { method: 8 });
  const central = bomb.indexOf(Buffer.from([80, 75, 1, 2])); bomb.writeUInt32LE(1, central + 24);
  assert.throws(() => new real.ZipArchive(bomb).read('x'));
});
test('all public inspectors accept buffers, archive instances and filesystem paths', () => {
  const bytes = zip(historical()), directory = mkdtempSync(join(tmpdir(), 'release-payload-'));
  try {
    const path = join(directory, 'fixture.zip'); writeFileSync(path, bytes);
    for (const input of [bytes, new real.ZipArchive(bytes), path]) {
      real.requireCredentialFreeApk(input); assert.equal(real.inspectControlNativePayload(input)[1], null);
      assert.throws(() => real.inspectLegacyEmbeddedControlPayload(input), /requires the embedded Python/);
    }
  } finally { rmSync(directory, { recursive: true, force: true }); }
});

test('ZIP rejects overlapping entries and runtime metadata rejects malformed UTF-8', () => {
  const overlapping = zip({ first: 'one', second: 'two' });
  const central = overlapping.indexOf(Buffer.from([80, 75, 1, 2]));
  overlapping.writeUInt32LE(100, central + 20);
  assert.throws(() => new real.ZipArchive(overlapping).read('first'), /Overlapping ZIP/);
  const invalid = Buffer.concat([Buffer.from('{"python_version":"3.13","extra":"'), Buffer.from([0xff]), Buffer.from('"}')]);
  assert.throws(() => inspect({ ...entries(), [real.PYTHON_ASSETS + 'build.json']: invalid }), /metadata/);
});
