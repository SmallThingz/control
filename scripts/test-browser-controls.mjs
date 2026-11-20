import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';

// Execute the exact fixed WebView script against a small independent DOM contract.
// This checks dispatch and stale-state rules; physical WebView behavior is separate QA.
const source = fs.readFileSync(new URL('../app/src/main/java/dev/aicore/app/phone/browser/BrowserControls.kt', import.meta.url), 'utf8');
const script = source.split('private const val CONTROL_SCRIPT = """')[1]?.split('"""')[0];
assert.ok(script);

function fixture({ password = false, button = false } = {}) {
  let now = 1;
  const listeners = new Map();
  const observers = [];
  let submits = 0, clicks = 0;
  const events = [];
  class Input {
    constructor(type, label, value, index) {
      Object.assign(this, { tagName: 'INPUT', type, label, _value: value, index, isConnected: true, disabled: false,
        readOnly: false, isContentEditable: false, autocomplete: '', labels: [], hidden: false });
      this.form = { requestSubmit() { submits++; } };
    }
    get value() { return this._value; }
    set value(value) { this._value = value; }
    getBoundingClientRect() { return { left: 10, top: 10 + this.index * 60, right: 210, bottom: 50 + this.index * 60, width: 200, height: 40 }; }
    contains(other) { return this === other; }
    closest() { return this.hidden ? {} : null; }
    getAttribute(name) { return name === 'aria-label' ? this.label : null; }
    querySelector() { return null; }
    matches() { return this.disabled || this.ariaDisabled || this.ariaReadonly; }
    dispatchEvent(event) { events.push(event.type); for (const fn of listeners.get(event.type) || []) fn(); }
    click() { clicks++; }
  }
  class TextArea extends Input {}
  Object.defineProperty(TextArea.prototype, 'value', Object.getOwnPropertyDescriptor(Input.prototype, 'value'));
  const field = new Input('text', 'Owned search', 'private existing value', 0);
  const buttonNode = new Input('submit', 'Owned button', 'Go', 1);
  const nodes = [field, ...(button ? [buttonNode] : []), ...(password ? [new Input('password', 'Password', 'never disclose', 2)] : [])];
  const location = { protocol: 'https:', origin: 'https://fixture.example', href: 'https://fixture.example/form' };
  const document = {
    documentElement: {},
    querySelectorAll() { return nodes; },
    elementFromPoint(x, y) { return nodes.find(node => { const r = node.getBoundingClientRect(); return x >= r.left && x <= r.right && y >= r.top && y <= r.bottom; }); },
    addEventListener(type, fn) { const all = listeners.get(type) || new Set(); all.add(fn); listeners.set(type, all); },
    removeEventListener(type, fn) { listeners.get(type)?.delete(fn); },
  };
  const context = vm.createContext({ document, location, innerWidth: 400, innerHeight: 800,
    performance: { now: () => now }, window: {},
    getComputedStyle: () => ({ visibility: 'visible', opacity: '1', pointerEvents: 'auto' }),
    HTMLInputElement: Input, HTMLTextAreaElement: TextArea,
    MutationObserver: class { constructor(fn) { this.fn = fn; observers.push(this); } observe() {} disconnect() { this.off = true; } },
    InputEvent: class { constructor(type) { this.type = type; } },
    Event: class { constructor(type) { this.type = type; } },
  });
  const control = vm.runInContext(`(${script})`, context);
  const run = (token, op, text) => control("fixture-private-channel", token, op, text);
  return { run, field, buttonNode, location, events, counts: () => ({ submits, clicks }),
    advance() { now += 120001; }, mutate() { for (const o of observers) if (!o.off) o.fn(); } };
}

{
  const f = fixture({ button: true });
  const snapshot = f.run('one', null, null);
  assert.equal(snapshot.items.length, 2);
  assert.equal(JSON.stringify(snapshot).includes('private existing value'), false);
  assert.equal(f.run('wrong', 'browser_fill:0', 'changed'), 'unavailable');
  assert.equal(f.field.value, 'private existing value');
  assert.equal(f.run('one', 'browser_click:0', null), 'unavailable');
  assert.equal(f.run('one', 'browser_fill:0', `owned "value"'); throw Error('injection')`), 'completed');
  assert.equal(f.field.value, `owned "value"'); throw Error('injection')`);
  assert.deepEqual(f.events, ['input', 'change']);
  assert.deepEqual(f.counts(), { submits: 0, clicks: 0 });
  assert.equal(f.run('one', 'browser_enter:0', null), 'unavailable');
  f.run('two', null, null);
  assert.equal(f.run('two', 'browser_enter:0', null), 'completed');
  assert.deepEqual(f.counts(), { submits: 1, clicks: 0 });
  f.run('three', null, null);
  assert.equal(f.run('three', 'browser_click:1', null), 'completed');
  assert.deepEqual(f.counts(), { submits: 1, clicks: 1 });
}
for (const invalidate of [
  f => { f.field.value = 'changed by user'; }, f => f.mutate(), f => f.advance(),
  f => { f.location.href = 'https://fixture.example/other'; }, f => { f.field.hidden = true; },
  f => { f.field.type = 'password'; }, f => f.run('replacement', null, null),
]) {
  const f = fixture();
  f.run('old', null, null);
  invalidate(f);
  assert.equal(f.run('old', 'browser_fill:0', 'must not dispatch'), 'unavailable');
  assert.notEqual(f.field.value, 'must not dispatch');
  assert.equal(f.counts().submits, 0);
}
assert.equal(fixture({ password: true }).run('password-window', null, null), null);
{
  const f = fixture({ button: true }); f.buttonNode.label = f.field.label;
  assert.equal(f.run('ambiguous', null, null).items.length, 0);
}
{
  const f = fixture(); f.field.autocomplete = 'one-time-code';
  assert.equal(f.run('sensitive', null, null), null);
}
console.log('Browser controls: text, Enter, click, sensitive-window and stale-reference checks passed.');
