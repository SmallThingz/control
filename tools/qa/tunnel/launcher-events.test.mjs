import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

test('launcher attributes failures and the exec PID without disclosing connector inputs', {
  skip: process.platform !== 'linux',
}, t => {
  const dir = mkdtempSync(join(tmpdir(), 'control-launcher-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  mkdirSync(join(dir, 'android'));
  // Only Android's log sink is substituted. Fork, parent-death protection and exec are real.
  writeFileSync(join(dir, 'android/log.h'), `
#include <stdarg.h>
#include <stdio.h>
enum { ANDROID_LOG_INFO, ANDROID_LOG_WARN };
static int __android_log_print(int priority, const char *tag, const char *format, ...) {
    (void)priority;
    fprintf(stderr, "%s ", tag);
    va_list ap; va_start(ap, format); int n = vfprintf(stderr, format, ap); va_end(ap);
    fputc('\\n', stderr);
    return n;
}
`);
  const source = fileURLToPath(new URL('../../../tunnel/launch-on-android.c', import.meta.url));
  const launcher = join(dir, 'launcher');
  const cc = spawnSync('cc', ['-Wall', '-Wextra', '-Werror', '-I', dir, source, '-o', launcher], { encoding: 'utf8' });
  assert.equal(cc.status, 0, cc.stderr);
  const binary = join(dir, 'librc_openai_tunnel.so');
  symlinkSync('/bin/false', binary);
  const secret = 'fixture-private-value';
  function run(executable, { parent = process.pid, tail = secret } = {}) {
    const r = spawnSync(launcher, [String(parent), executable, secret, tail], {
      env: { FIXTURE_AUTH: secret }, encoding: 'utf8',
    });
    assert.ifError(r.error);
    assert.equal(r.signal, null);
    assert.equal(r.stdout, '');
    return r;
  }
  function line(r, stage, role, errno = 0) {
    return `PhoneTunnel stage=${stage} role=${role} child_pid=${r.pid} parent_pid=${process.pid} errno=${errno}\n`;
  }
  const exited = run(binary);
  assert.equal(exited.status, 1);
  assert.equal(exited.stderr, line(exited, 'launcher_exec_attempt', 'chatgpt'));
  const rejected = run(binary, { parent: 1 });
  assert.equal(rejected.status, 2);
  assert.equal(rejected.stderr, line(rejected, 'launcher_parent_mismatch', 'chatgpt'));
  for (const [file, tail, role] of [
    ['librc_cloudflared.so', 'run', 'cloudflare'],
    ['librc_cloudflared.so', 'login', 'cloudflare_login'],
    [secret, secret, 'other'],
  ]) {
    const missing = run(join(dir, file), { tail });
    assert.equal(missing.status, 126);
    assert.equal(missing.stderr, line(missing, 'launcher_exec_attempt', role) + line(missing, 'launcher_exec_failed', role, 2));
  }
});
