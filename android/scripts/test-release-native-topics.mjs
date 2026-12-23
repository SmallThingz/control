import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdtempSync, mkdirSync, rmSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { tmpdir } from 'node:os';
import { gzipSync } from 'node:zlib';
import * as real from './release-payload.mjs';
import { main } from './release-audit.mjs';
import { elf, zip, dexFixture } from './test-release-fixtures.mjs';

const ARM = elf(), KOTLIN = Buffer.from('// Synthetic Kotlin source fixture; production pins are never overridden.\n');
let source = readFileSync(new URL('./release-payload.mjs', import.meta.url), 'utf8');
for (const digest of Object.values(real.TUNNEL_BINARIES)) source = source.replaceAll(digest, real.digestBytes(ARM));
for (const digest of Object.values(real.NATIVE_TOPICS_SOURCE_SHA256)) source = source.replaceAll(digest, real.digestBytes(KOTLIN));
source += '\n//# sourceURL=release-native-topics-test-fixture.mjs\n';
const payload = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));
const methods = real.NATIVE_TOPICS_METHODS;
const type = value => ({ void: 'V', boolean: 'Z' }[value] || 'L' + value.replaceAll('.', '/') + ';');
const descriptor = method => '(' + method.args.split(',').filter(Boolean).map(type).join('') + ')' + type(method.result);
function fixture({ obfuscate = false, inline = false, missing = null, abstract = null, wrongPrototype = null } = {}) {
  const owners = [...new Set(methods.map(method => method.owner))];
  const mappedOwner = owner => obfuscate && owner !== methods[0].owner ? 'a.' + owners.indexOf(owner) : owner;
  let mapping = '', definitions = [], references = [];
  if (inline) {
    mapping = methods[0].owner + ' -> ' + methods[0].owner + ':\n';
    for (const method of [...methods.slice(1), methods[0]]) {
      if (method.name === missing) continue;
      mapping += `    1:1:${method.result} ${method.owner}.${method.name}(${method.args}):1 -> dispatchTopics\n`;
    }
    definitions.push({ owner: type(methods[0].owner), name: methods[0].name, descriptor: descriptor(methods[0]) });
  } else {
    for (const owner of owners) {
      mapping += `${owner} -> ${mappedOwner(owner)}:\n`;
      for (const [index, method] of methods.entries()) {
        if (method.owner !== owner) continue;
        const name = obfuscate && index !== 0 ? 'm' + index : method.name;
        mapping += `    ${method.result} ${method.name}(${method.args}) -> ${name}\n`;
        const declaration = { owner: type(mappedOwner(owner)), name, descriptor: method.name === wrongPrototype ? '()V' : descriptor(method), abstract: method.name === abstract };
        (method.name === missing ? references : definitions).push(declaration);
      }
    }
  }
  return { mapping: Buffer.from(mapping), dex: dexFixture(definitions, references), definitions };
}
function entries(dex) {
  return {
    ...Object.fromEntries([...real.CONTROL_LIBRARIES].map(name => [name, ARM])),
    ...Object.fromEntries([...real.TUNNEL_NOTICES].map(name => [name, 'public tunnel notice'])),
    ...(dex ? { 'classes.dex': dex } : {}),
  };
}
function temporary(fn) {
  const root = mkdtempSync(join(tmpdir(), 'release-native-topics-'));
  try {
    for (const name of Object.keys(real.NATIVE_TOPICS_SOURCE_SHA256)) {
      const path = join(root, name); mkdirSync(dirname(path), { recursive: true }); writeFileSync(path, KOTLIN);
    }
    return fn(root);
  } finally { rmSync(root, { recursive: true, force: true }); }
}
const inspect = (root, value, options = {}) => payload.inspectCurrentControlPayload(zip(entries(value.dex)), { sourceRoot: root, mapping: value.mapping, ...options });

test('native topics frozen source pins match the owner files read-only', () => {
  for (const [name, digest] of Object.entries(real.NATIVE_TOPICS_SOURCE_SHA256)) assert.equal(real.digestBytes(readFileSync(new URL('../' + name, import.meta.url))), digest, name);
});
test('native topics requires exact six libraries, existing notices, pins and credential absence', () => temporary(root => {
  const value = fixture(), base = entries(value.dex), options = { sourceRoot: root, mapping: value.mapping };
  const result = payload.inspectCurrentControlPayload(zip(base), options);
  assert.equal(result.native_topics.generation, 'native-topics-v1'); assert.equal(result.embedded_python, undefined);
  assert.equal(result.native_topics.implementations.length, 6);
  assert.equal(result.native_topics.mapping_artifact_sha256, real.digestBytes(value.mapping));
  assert.equal(result.native_topics.dex_entries[0].sha256, real.digestBytes(value.dex));
  for (const name of real.CONTROL_LIBRARIES) {
    const absent = { ...base }; delete absent[name]; assert.throws(() => payload.inspectCurrentControlPayload(zip(absent), options), /exactly the six/);
  }
  for (const name of real.TUNNEL_NOTICES) {
    const absent = { ...base }; delete absent[name]; assert.throws(() => payload.inspectCurrentControlPayload(zip(absent), options), /Missing required/);
  }
  for (const name of Object.keys(real.TUNNEL_BINARIES)) assert.throws(() => payload.inspectCurrentControlPayload(zip({ ...base, [name]: Buffer.concat([ARM, Buffer.from('changed')]) }), options), /packaging pin/);
  for (const name of ['assets/chaquopy/app.imy', 'assets/chaquopy', 'assets/control-mcp', 'lib/x86_64/libextra.so']) assert.throws(() => payload.inspectCurrentControlPayload(zip({ ...base, [name]: 'forbidden' }), options), /Chaquopy|credential|exactly the six/);
  assert.throws(() => payload.inspectCurrentControlPayload(zip([...Object.entries(base), ['classes.dex', value.dex]]), options), /duplicate entries/);
}));
test('native topics accepts mapped obfuscation, inline frames and gzip mapping without name keep rules', () => temporary(root => {
  for (const options of [{}, { obfuscate: true }, { inline: true }]) {
    const value = fixture(options), result = inspect(root, value, { mapping: gzipSync(value.mapping) });
    assert.equal(result.native_topics.mapping_sha256, real.digestBytes(value.mapping));
    if (options.inline) assert.ok(result.native_topics.implementations.every(item => item.residual_methods[0].inlined));
    if (options.obfuscate) assert.equal(result.native_topics.implementations[1].residual_methods[0].owner, 'La/1;');
  }
}));
test('native topics never mistakes references, strings, abstracts or wrong prototypes for engine code', () => temporary(root => {
  for (const method of methods) {
    for (const failure of ['missing', 'abstract', 'wrongPrototype']) assert.throws(() => inspect(root, fixture({ [failure]: method.name })), /dispatchTopics DEX declaration|absent from mapped DEX definitions/);
  }
  const value = fixture();
  assert.throws(() => payload.inspectCurrentControlPayload(zip(entries()), { sourceRoot: root, mapping: value.mapping }), /no primary DEX/);
  assert.throws(() => payload.inspectCurrentControlPayload(zip(entries(value.dex)), { sourceRoot: root }), /matching R8 mapping/);
  assert.throws(() => inspect(root, fixture({ inline: true, missing: 'dispatch' })), /absent from mapped DEX/);
  assert.throws(() => inspect(root, value, { generation: 'anything' }), /Unknown Control/);
  // Historical shape remains explicit, never promoted to a current engine.
  assert.equal(payload.inspectLegacyControlNativePayload(zip(entries()))[1], null);
  assert.throws(() => payload.inspectCurrentControlPayload(zip(entries()), { sourceRoot: root, mapping: value.mapping }), /no primary DEX/);
}));
test('native topics rejects stale sources, Chaquopy mappings and retained Chaquopy DEX types', () => temporary(root => {
  const value = fixture();
  const chaquopyMap = Buffer.concat([value.mapping, Buffer.from('com.chaquo.python.Python -> q:\n')]);
  assert.throws(() => inspect(root, value, { mapping: chaquopyMap }), /Chaquopy classes/);
  const dex = dexFixture(value.definitions, [{ owner: 'Lcom/chaquo/python/Python;', name: 'getInstance', descriptor: '()V' }]);
  assert.throws(() => inspect(root, { ...value, dex }), /Chaquopy types/);
  const name = Object.keys(real.NATIVE_TOPICS_SOURCE_SHA256)[0]; writeFileSync(join(root, name), '// changed source\n');
  assert.throws(() => inspect(root, value), /differs from the qualified source snapshot/);
}));
test('native topics supports multidex and rejects duplicate class declarations and corruption', () => temporary(root => {
  const value = fixture(), declarations = value.definitions;
  const base = entries(dexFixture(declarations.slice(0, 2))); base['classes2.dex'] = dexFixture(declarations.slice(2));
  const options = { sourceRoot: root, mapping: value.mapping };
  assert.equal(payload.inspectCurrentControlPayload(zip(base), options).native_topics.dex_entries.length, 2);
  assert.throws(() => payload.inspectCurrentControlPayload(zip({ ...base, 'classes3.dex': base['classes.dex'] }), options), /Duplicate DEX class/);
  const corrupt = Buffer.from(value.dex); corrupt[corrupt.length - 1] ^= 1;
  assert.throws(() => inspect(root, { ...value, dex: corrupt }), /DEX signature/);
  assert.throws(() => payload.inspectCurrentControlPayload(zip({ ...base, 'assets/hidden.dex': value.dex }), options), /Unexpected DEX entry/);
}));
test('native topics handles residual method signatures and ignores unrelated field signature metadata', () => temporary(root => {
  const value = fixture({ obfuscate: true });
  value.mapping = Buffer.from(value.mapping.toString().replace('    org.json.JSONObject dispatch(java.lang.String,java.lang.Object) -> m1', '    org.json.JSONObject dispatch(java.lang.String,java.lang.Object) -> m1\n    # {"id":"com.android.tools.r8.residualsignature","signature":"()V"}'));
  value.definitions[1].descriptor = '()V'; value.dex = dexFixture(value.definitions);
  const result = inspect(root, value); assert.equal(result.native_topics.implementations[1].residual_methods[0].descriptor, '()V');
  value.mapping = Buffer.concat([value.mapping, Buffer.from('    java.lang.Object field -> a\n    # {"id":"com.android.tools.r8.residualsignature","signature":"Ljava/lang/String;"}\n')]);
  inspect(root, value);
}));
test('native topics CLI requires explicit mapping and keeps legacy generation separate', () => {
  const invoke = args => { let error = ''; const code = main(args, { audit: () => { throw new Error('auditor reached'); }, stdout() {}, stderr: text => { error += text; } }); return { code, error }; };
  assert.match(invoke(['fixture.apk', '--current-control']).error, /requires --mapping/);
  assert.equal(invoke(['fixture.apk', '--current-control']).code, 2);
  assert.match(invoke(['fixture.apk', '--current-control', '--control-generation', 'embedded-python-v1']).error, /auditor reached/);
  assert.match(invoke(['fixture.apk', '--control-generation', 'unknown']).error, /Unknown Control/);
  assert.match(invoke(['fixture.apk', '--control-source-root', '/source']).error, /require --current-control/);
});
