import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdtemp, mkdir, readFile, readdir, rm, symlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';
import { receipt, signerPin, tsv } from '../build-support.mjs';

const badging = "package: name='app.smallthingz.control.uiqa.cloud' versionCode='1'\n";
const pin = 'ab'.repeat(32);
const report = (label, hash = pin) => `${label} certificate SHA-256 digest: ${hash}\n`;

test('symlink CLI runs invalid-argument handling while imports stay inert', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'fixture-cli-test-'));
  const moduleUrl = new URL('../build-support.mjs', import.meta.url);
  const modulePath = fileURLToPath(moduleUrl);
  const options = { cwd: dir, encoding: 'utf8', timeout: 5000, maxBuffer: 64 * 1024 };
  try {
    const scriptLink = join(dir, 'script link.mjs');
    const directoryLink = join(dir, 'checkout link');
    await symlink(modulePath, scriptLink);
    await symlink(dirname(modulePath), directoryLink, 'dir');
    for (const entry of [scriptLink, join(directoryLink, 'build-support.mjs')]) {
      const result = spawnSync(process.execPath, [entry, 'invalid-mode'], options);
      assert.ifError(result.error);
      assert.equal(result.status, 1, `CLI must run through ${entry}`);
      assert.equal(result.stdout, '');
      assert.match(result.stderr, /^Usage: build-support\.mjs pin RUN \| receipt RUN QA_APK PIN SOURCE JDK SDK\n$/);
    }
    for (const args of [[], ['--', join(dir, 'missing-entry.mjs')]]) {
      const result = spawnSync(process.execPath,
        ['--input-type=module', '--eval', 'await import(process.env.FIXTURE_TEST_MODULE_URL);', ...args],
        { ...options, env: { ...process.env, FIXTURE_TEST_MODULE_URL: moduleUrl.href } });
      assert.ifError(result.error);
      assert.equal(result.status, 0, 'Import must tolerate absent or unresolvable argv[1]');
      assert.equal(result.stdout, '');
      assert.equal(result.stderr, '');
    }
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test('retains supported verified signer report labels and repeated digest handling', () => {
  for (const label of ['Signer #1', 'Signer #1:', 'V3.0 Signer:']) {
    assert.equal(signerPin(badging, 'Number of signers: 1\n' + report(label, pin.toUpperCase())), pin);
  }
  assert.equal(signerPin(badging, 'Number of signers: 1\n' + report('Signer #1') + report('V3.0 Signer:')), pin);
});

test('retains exact package and single nonzero signer requirements', () => {
  const valid = 'Number of signers: 1\n' + report('Signer #1');
  for (const name of ['app.smallthingz.control', 'app.smallthingz.control.uiqa.cloud.extra']) {
    assert.throws(() => signerPin(badging.replace('app.smallthingz.control.uiqa.cloud', name), valid));
  }
  for (const invalid of [report('Signer #1'), valid.replace('signers: 1', 'signers: 2'),
    valid + 'Number of signers: 1\n', valid + report('Signer #2', 'cd'.repeat(32)),
    'Number of signers: 1\n' + report('Signer #1', '0'.repeat(64)),
    valid.replace(pin, pin.slice(2)), valid.replace(pin, 'z'.repeat(64))]) {
    assert.throws(() => signerPin(badging, invalid));
  }
});

test('TSV preserves path separators, literal escapes, tabs and line breaks', () => {
  assert.equal(tsv([['a\\b\tc\nd\r', 42, false], ['\\n', '', 'é😀']]),
    'a\\\\b\\tc\\nd\\r\t42\tfalse\n\\\\n\t\té😀\n');
});

test('text receipts bind input/output and sorted source bytes, excluding build outputs', async () => {
  // Synthetic byte files only: this test invokes no compiler, SDK, APK tool or device.
  const dir = await mkdtemp(join(tmpdir(), 'fixture-record-test-'));
  try {
    const source = join(dir, 'source');
    const out = join(source, 'build', 'run');
    await mkdir(out, { recursive: true });
    const qa = join(dir, 'qa-input.txt');
    await writeFile(qa, 'qa bytes');
    await writeFile(join(source, 'AndroidManifest.xml'), 'manifest bytes');
    await writeFile(join(source, 'z.txt'), 'é😀');
    await writeFile(join(out, 'control-mcp-provider-fixture.apk'), 'synthetic output bytes');
    await writeFile(join(out, 'fixture-floating-launch.jar'), 'synthetic helper bytes');
    const result = await receipt(out, qa, pin, source, '/jdk with space', '/sdk');
    const manifest = await readFile(join(out, 'source-manifest.tsv'), 'utf8');
    const hash = value => createHash('sha256').update(value).digest('hex');
    assert.equal(manifest, tsv([['path', 'bytes', 'sha256'],
      ['AndroidManifest.xml', 14, hash('manifest bytes')], ['z.txt', 6, hash('é😀')]]));
    const rows = new Map(result.trimEnd().split('\n').slice(1).map(line => {
      const [key, ...cells] = line.split('\t');
      return [key, cells];
    }));
    assert.deepEqual(rows.get('qa_input'), [qa, '8', hash('qa bytes')]);
    assert.deepEqual(rows.get('source_manifest'), [join(out, 'source-manifest.tsv'), String(Buffer.byteLength(manifest)), hash(manifest)]);
    assert.deepEqual(rows.get('apk'), [join(out, 'control-mcp-provider-fixture.apk'), '22', hash('synthetic output bytes')]);
    assert.equal(rows.get('pinned_qa_cert_sha256')[0], pin);
    assert.equal(rows.get('device_qualified')[0], 'false');
    assert.equal(await readFile(join(out, 'build-receipt.tsv'), 'utf8'), result);
    assert.equal((await readdir(out)).some(name => /\.(json|py)$/.test(name)), false);
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});
