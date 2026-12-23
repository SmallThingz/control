import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import { createOutput } from './validate.mjs';

const checkout = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
function sandbox(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'plugin-fixture-output-test-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

test('default output is unique, private, and outside the checkout', t => {
  const first = createOutput();
  const second = createOutput();
  t.after(() => { for (const dir of [first, second]) fs.rmSync(dir, { recursive: true }); });
  assert.notEqual(first, second);
  for (const dir of [first, second]) {
    assert.equal(path.dirname(dir), path.resolve(os.tmpdir()));
    assert(!dir.startsWith(checkout + path.sep));
    assert.equal(fs.statSync(dir).mode & 0o777, 0o700);
    assert.deepEqual(fs.readdirSync(dir), []);
  }
});

test('explicit output creates a private new external directory and parents', t => {
  const dir = path.join(sandbox(t), 'new-parent', 'result');
  assert.equal(createOutput(dir), dir);
  assert.equal(fs.statSync(dir).mode & 0o777, 0o700);
  assert.equal(fs.statSync(path.dirname(dir)).mode & 0o777, 0o700);
});

test('relative and in-checkout paths are rejected without creating anything', () => {
  for (const dir of ['relative-output', '.tmp/new-output', checkout, path.join(checkout, '.tmp/new-output')]) {
    assert.throws(() => createOutput(dir), /absolute path|outside the checkout/);
  }
});

test('an in-checkout system temp directory is rejected', () => {
  const previous = process.env.TMPDIR;
  try {
    process.env.TMPDIR = checkout;
    assert.throws(() => createOutput(), /outside the checkout/);
  } finally {
    if (previous === undefined) delete process.env.TMPDIR;
    else process.env.TMPDIR = previous;
  }
});

test('existing directories and files are never overwritten', t => {
  const dir = sandbox(t);
  const file = path.join(dir, 'sentinel');
  fs.writeFileSync(file, 'keep');
  assert.throws(() => createOutput(dir), /EEXIST/);
  assert.throws(() => createOutput(file), /EEXIST/);
  assert.equal(fs.readFileSync(file, 'utf8'), 'keep');
});

test('existing output symlinks, including dangling ones, are rejected', t => {
  const dir = sandbox(t);
  for (const [name, target] of [['live', dir], ['dangling', path.join(dir, 'absent')]]) {
    const link = path.join(dir, name);
    fs.symlinkSync(target, link);
    assert.throws(() => createOutput(link), /EEXIST/);
    assert(fs.lstatSync(link).isSymbolicLink());
  }
});

test('symlink ancestors cannot redirect output into the checkout or elsewhere', t => {
  const dir = sandbox(t);
  for (const [name, target] of [['checkout', checkout], ['external', dir], ['dangling', path.join(dir, 'absent')]]) {
    const link = path.join(dir, name);
    fs.symlinkSync(target, link);
    assert.throws(() => createOutput(path.join(link, 'missing-parent', 'result')), /without symlinks/);
  }
  assert(!fs.existsSync(path.join(dir, 'missing-parent')));
});

test('non-sticky shared writable ancestors are rejected', t => {
  const dir = sandbox(t);
  fs.chmodSync(dir, 0o777);
  assert.throws(() => createOutput(path.join(dir, 'result')), /shared writable/);
  assert.deepEqual(fs.readdirSync(dir), []);
});
