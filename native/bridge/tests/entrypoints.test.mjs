/** Entry-point checks only: no bridge process, server, or network requests. */
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, rmSync, symlinkSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import test from 'node:test';

function node(args) {
  const result = spawnSync(process.execPath, args, {
    encoding: 'utf8', timeout: 5000, maxBuffer: 64 * 1024,
  });
  assert.ifError(result.error);
  assert.equal(result.signal, null);
  return result;
}

for (const [script, exported] of [
  ['transport.mjs', 'runTransport'], ['cli_ports.mjs', 'runCliPorts'],
]) {
  test(`${script}: direct and symlinked CLI invocations reject missing arguments`, t => {
    const temporary = mkdtempSync(join(tmpdir(), 'bridge-entrypoints-'));
    t.after(() => rmSync(temporary, { recursive: true, force: true }));
    const direct = fileURLToPath(new URL(script, import.meta.url));
    const checkout = join(temporary, 'checkout');
    symlinkSync(fileURLToPath(new URL('../../../', import.meta.url)), checkout, 'dir');
    const throughCheckout = join(checkout, 'native', 'bridge', 'tests', script);
    const fileLink = join(temporary, script);
    symlinkSync(direct, fileLink);
    for (const path of [direct, throughCheckout, fileLink]) {
      for (const flags of [[], ['--preserve-symlinks-main']]) {
        const result = node([...flags, path]);
        assert.equal(result.status, 1, `${path}: CLI must execute its argument assertion`);
        assert.match(result.stderr, /ERR_ASSERTION/);
        assert(result.stderr.includes(`Usage: node ${script}`), result.stderr);
      }
    }
  });

  test(`${script}: imports tolerate absent, stdin, and nonexistent argv[1]`, () => {
    const url = pathToFileURL(fileURLToPath(new URL(script, import.meta.url))).href;
    for (const argv1 of [undefined, '-', '/nonexistent-bridge-entrypoint/runner.mjs']) {
      const source = `
        process.argv = [process.execPath];
        ${argv1 === undefined ? '' : `process.argv.push(${JSON.stringify(argv1)});`}
        const imported = await import(${JSON.stringify(url)});
        if (typeof imported[${JSON.stringify(exported)}] !== 'function') throw new Error('Missing export');
        console.log('imported');
      `;
      const result = node(['--input-type=module', '--eval', source]);
      assert.equal(result.status, 0, result.stderr);
      assert.equal(result.stdout, 'imported\n');
      assert.equal(result.stderr, '');
    }
  });
}
