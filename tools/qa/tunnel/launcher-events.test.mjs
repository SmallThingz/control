import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, symlinkSync, writeFileSync } from 'node:fs';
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
  const trace = join(dir, 'private');
  mkdirSync(trace, { mode: 0o700 });
  function run(executable, { parent = process.pid, tail = secret, directory = trace } = {}) {
    const r = spawnSync(launcher, [String(parent), executable, secret, tail], {
      env: { FIXTURE_AUTH: secret, RC_TUNNEL_DIAGNOSTICS_DIR: directory }, encoding: 'utf8',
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
  const events = join(trace, 'launcher.log');
  const withoutTimestamp = () => readFileSync(events, 'utf8').replace(/^time_ms=\d+ /gm, '');
  assert.equal(withoutTimestamp(), exited.stderr.replace('PhoneTunnel ', ''));
  assert.equal(statSync(events).mode & 0o777, 0o600);
  const full = 'x'.repeat(16384);
  writeFileSync(events, full);
  const rejected = run(binary, { parent: 1 });
  assert.equal(rejected.status, 2);
  assert.equal(rejected.stderr, line(rejected, 'launcher_parent_mismatch', 'chatgpt'));
  assert.equal(readFileSync(join(trace, 'launcher.previous.log'), 'utf8'), full);
  assert.equal(withoutTimestamp(), rejected.stderr.replace('PhoneTunnel ', ''));
  for (const [file, tail, role] of [
    ['librc_cloudflared.so', 'run', 'cloudflare'],
    ['librc_cloudflared.so', 'login', 'cloudflare_login'],
    [secret, secret, 'other'],
  ]) {
    const missing = run(join(dir, file), { tail });
    assert.equal(missing.status, 126);
    assert.equal(missing.stderr, line(missing, 'launcher_exec_attempt', role) + line(missing, 'launcher_exec_failed', role, 2));
  }
  assert.equal(readFileSync(events, 'utf8').includes(secret), false);
  const cantWrite = run(binary, { directory: join(dir, 'missing') });
  assert.equal(cantWrite.status, 1);
  assert.equal(cantWrite.stderr, line(cantWrite, 'launcher_exec_attempt', 'chatgpt'));
});
