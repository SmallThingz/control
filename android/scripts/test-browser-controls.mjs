import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';

// Execute the exact fixed WebView script against a small independent DOM contract.
// This checks dispatch and stale-state rules; physical WebView behavior is separate QA.
const source = fs.readFileSync(new URL('../app/src/main/java/dev/aicore/app/phone/browser/BrowserControls.kt', import.meta.url), 'utf8');
const script = source.split('private const val CONTROL_SCRIPT = """')[1]?.split('"""')[0];
assert.ok(script);

function fixture({ password = false, button = false, pageText = [], link = false } = {}) {
  let now = 1, scrollOffset = 0;
  const listeners = new Map();
  const observers = [], timers = new Map();
  let nextTimer = 1;
  let submits = 0, clicks = 0;
  const events = [], dispatched = [];
  class Form {
    submitters = [];
    valid = true;
    get elements() { return nodes.filter(node => node.form === this); }
    requestSubmit(submitter = null) {
      this.submitters.push(submitter);
      if (this.valid) submits++;
    }
  }
  const form = new Form(), otherForm = new Form();
  class Input {
    constructor(type, label, value, index) {
      Object.assign(this, { tagName: 'INPUT', type, label, _value: value, index, isConnected: true, disabled: false,
        readOnly: false, isContentEditable: false, autocomplete: '', labels: [], hidden: false });
      this.form = null;
    }
    get value() { return this._value; }
    set value(value) {
      this._value = this.type === 'number' && value && !/^-?\d+(\.\d+)?$/.test(value) ? '' : value;
    }
    getBoundingClientRect() { return { left: 10, top: 10 + this.index * 60, right: 210, bottom: 50 + this.index * 60, width: 200, height: 40 }; }
    contains(other) { return this === other; }
    closest() { return this.hidden ? {} : null; }
    getAttribute(name) { return name === 'aria-label' ? this.label : null; }
    querySelector() { return null; }
    matches() { return this.disabled || this.ariaDisabled || this.ariaReadonly; }
    dispatchEvent(event) {
      events.push(event.type);
      dispatched.push(event);
      for (const fn of listeners.get(event.type) || []) fn();
    }
    click() {
      clicks++;
      if (['submit', 'image'].includes(this.type)) this.form?.requestSubmit(this);
    }
  }
  class TextArea extends Input {}
  Object.defineProperty(TextArea.prototype, 'value', Object.getOwnPropertyDescriptor(Input.prototype, 'value'));
  const field = new Input('text', 'Owned search', 'private existing value', 0);
  const buttonNode = new Input('submit', 'Owned button', 'Go', 1);
  const nodes = [field, ...(button ? [buttonNode] : []), ...(password ? [new Input('password', 'Password', 'never disclose', 2)] : [])];
  field.form = form;
  const anchor = new Input('', 'Ordinary page link', '', nodes.length);
  anchor.tagName = 'A';
  anchor.href = 'https://fixture.example/next';
  anchor.hasAttribute = () => false;
  if (link) nodes.push(anchor);
  const textNodes = pageText.map(({data, excluded, wrap}, offset) => {
    const parentElement = new Input('', '', '', nodes.length + offset);
    parentElement.tagName = 'P';
    parentElement.closest = selector => excluded && selector.startsWith('script,') ? {} : null;
    if (wrap) {
      const base = parentElement.getBoundingClientRect();
      parentElement.getBoundingClientRect = () => {
        const top = base.top - scrollOffset, height = Math.ceil(data.length / wrap) * 24;
        return {...base, top, bottom: top + height, height};
      };
    }
    return { data, length: data.length, parentElement, wrap };
  });
  const location = { protocol: 'https:', origin: 'https://fixture.example', href: 'https://fixture.example/form' };
  const document = {
    documentElement: {},
    body: {},
    createTreeWalker() {
      let index = 0;
      return { nextNode: () => textNodes[index++] };
    },
    createRange() {
      let node, start, end;
      function bounds() {
        const rect = node.parentElement.getBoundingClientRect();
        if (!node.wrap) return rect;
        const top = rect.top + Math.floor(start / node.wrap) * 24;
        const bottom = rect.top + Math.ceil(end / node.wrap) * 24;
        return {...rect, top, bottom, height: bottom - top};
      }
      return {
        setStart(value, offset) { node = value; start = offset; },
        setEnd(_, offset) { end = offset; },
        getBoundingClientRect: bounds,
        getClientRects: () => [bounds()],
      };
    },
    createElement(tag) { return tag === 'textarea' ? new TextArea('', '', '', -1) : new Input('text', '', '', -1); },
    querySelectorAll(selector) {
      return nodes.filter(node => node.tagName !== 'A' || selector.includes('a[href]'));
    },
    querySelector() { return null; },
    elementFromPoint(x, y) { return [...nodes, ...textNodes.map(node => node.parentElement)].find(node => { const r = node.getBoundingClientRect(); return x >= r.left && x <= r.right && y >= r.top && y <= r.bottom; }); },
    addEventListener(type, fn) { const all = listeners.get(type) || new Set(); all.add(fn); listeners.set(type, all); },
    removeEventListener(type, fn) { listeners.get(type)?.delete(fn); },
  };
  const context = vm.createContext({ document, location, URL, NodeFilter: { SHOW_TEXT: 4 },
    innerWidth: 400, innerHeight: 800,
    performance: { now: () => now }, window: {},
    setTimeout(fn) { const id = nextTimer++; timers.set(id, fn); return id; },
    clearTimeout(id) { timers.delete(id); },
    getComputedStyle: () => ({ visibility: 'visible', opacity: '1', pointerEvents: 'auto' }),
    HTMLInputElement: Input, HTMLTextAreaElement: TextArea, HTMLFormElement: Form,
    MutationObserver: class { constructor(fn) { this.fn = fn; observers.push(this); } observe() {} disconnect() { this.off = true; } },
    InputEvent: class { constructor(type, options) { Object.assign(this, { type }, options); } },
    Event: class { constructor(type, options) { Object.assign(this, { type }, options); } },
  });
  const control = vm.runInContext(`(${script})`, context);
  const run = (token, op, text, external = false) => control("fixture-private-channel", token, op, text, external);
  return { run, field, buttonNode, form, otherForm, location, events, dispatched, counts: () => ({ submits, clicks }),
    on: (type, listener) => document.addEventListener(type, listener),
    addField(type, label) {
      const node = new Input(type, label, '', nodes.length);
      node.form = form;
      nodes.push(node);
      return node;
    },
    scroll(offset) { scrollOffset = offset; },
    liveObservers() { return observers.filter(observer => !observer.off).length; },
    advance() { now += 120001; for (const fn of [...timers.values()]) fn(); }, mutate() { for (const o of observers) if (!o.off) o.fn(); } };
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
  assert.equal(f.dispatched[0].bubbles, true);
  assert.equal(f.dispatched[0].composed, true);
  assert.equal(f.dispatched[0].inputType, 'insertReplacementText');
  assert.equal(f.dispatched[1].bubbles, true);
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
for (const external of [false, true]) {
  {
    const f = fixture({button: true});
    f.buttonNode.form = f.form;
    const secret = f.addField('password', 'Offscreen password');
    secret.index = 30;
    // A form= association counts even where the control is not a DOM descendant.
    assert.equal(secret.parentElement, undefined);
    assert.deepEqual(JSON.parse(JSON.stringify(f.run('protected', null, null, external).items)),
      [{index: 0, label: 'Owned search', actions: ['browser_fill']}]);
    assert.equal(f.run('protected', 'browser_enter:0', null, external), 'unavailable');
    assert.deepEqual(f.counts(), {submits: 0, clicks: 0});
  }
  for (const action of ['browser_click:1', 'browser_enter:0']) {
    const f = fixture({button: true});
    f.buttonNode.form = f.form;
    const secret = f.addField('text', 'Offscreen associated control');
    secret.index = 30;
    const snapshot = f.run('ordinary', null, null, external);
    assert.ok(snapshot.items[Number(action.split(':')[1])].actions.includes(action.split(':')[0]));
    // Change the sensitive field without delivering the observer, to exercise mutation-time checks.
    secret.autocomplete = 'section-login current-password';
    assert.equal(f.run('ordinary', action, null, external), 'unavailable');
    assert.deepEqual(f.counts(), {submits: 0, clicks: 0});
  }
  {
    const f = fixture();
    const secret = f.addField('text', 'Hidden associated code');
    secret.tagName = 'TEXTAREA';
    secret.hidden = true;
    const snapshot = f.run('without-button', null, null, external);
    assert.ok(snapshot.items[0].actions.includes('browser_enter'));
    secret.autocomplete = 'one-time-code';
    assert.equal(f.run('without-button', 'browser_enter:0', null, external), 'unavailable');
    assert.deepEqual(f.counts(), {submits: 0, clicks: 0});
  }
  {
    const f = fixture({button: true});
    f.buttonNode.tagName = 'BUTTON';
    f.buttonNode.form = f.form;
    const secret = f.addField('password', 'Different form password');
    secret.hidden = true;
    secret.form = f.otherForm;
    const snapshot = f.run('before-reassociation', null, null, external);
    assert.ok(snapshot.items[1].actions.includes('browser_click'));
    f.buttonNode.form = f.otherForm;
    assert.equal(f.run('before-reassociation', 'browser_click:1', null, external), 'unavailable');
    assert.deepEqual(f.counts(), {submits: 0, clicks: 0});
  }
  for (const action of ['browser_click:1', 'browser_enter:0']) {
    const f = fixture({button: true});
    f.buttonNode.form = f.form;
    const secret = f.addField('password', 'Other form credential');
    secret.form = f.otherForm;
    secret.hidden = true;
    f.run('unrelated', null, null, external);
    assert.equal(f.run('unrelated', action, null, external), 'completed');
    assert.deepEqual(f.counts(), {submits: 1, clicks: 1});
  }
}

{
  const f = fixture({ button: true }); f.buttonNode.label = f.field.label;
  assert.equal(f.run('ambiguous', null, null).items.length, 0);
}
for (const autocomplete of ['one-time-code', 'username', 'section-login email webauthn']) {
  const f = fixture();
  f.field.autocomplete = autocomplete;
  assert.equal(f.run('sensitive', null, null), null);
}
{
  const f = fixture({ button: true });
  f.field.type = 'number';
  f.field.value = '42';
  f.run('invalid-number', null, null);
  const invalid = f.run('invalid-number', 'browser_fill:0', 'not a number');
  assert.equal(f.field.value, '42');
  assert.equal(invalid, 'unavailable');
  assert.deepEqual(f.events, []);
  assert.deepEqual(f.counts(), { submits: 0, clicks: 0 });
  f.run('valid-number', null, null);
  assert.equal(f.run('valid-number', 'browser_fill:0', '43'), 'completed');
  assert.equal(f.field.value, '43');
  assert.deepEqual(f.events, ['input', 'change']);
  assert.deepEqual(f.counts(), { submits: 0, clicks: 0 });
}
for (const type of ['input', 'change']) {
  const f = fixture();
  f.on(type, () => { f.field.value = f.field.value.toUpperCase(); });
  f.run('normalized', null, null);
  assert.equal(f.run('normalized', 'browser_fill:0', 'ordinary text'), 'unknown');
  assert.equal(f.field.value, 'ORDINARY TEXT');
  assert.deepEqual(f.events, ['input', 'change']);
}
{
  const f = fixture();
  f.on('change', () => { f.form.requestSubmit(); });
  f.run('auto-submit', null, null);
  assert.equal(f.run('auto-submit', 'browser_fill:0', 'ordinary text'), 'completed');
  assert.equal(f.counts().submits, 1);
}
{
  const f = fixture({ button: true });
  f.buttonNode.form = f.form;
  f.addField('submit', 'Secondary submit button');
  f.form.valid = false;
  f.run('default-submit', null, null);
  assert.equal(f.run('default-submit', 'browser_enter:0', null), 'completed');
  assert.deepEqual(f.form.submitters, [f.buttonNode]);
  assert.deepEqual(f.counts(), { submits: 0, clicks: 1 });
}
{
  const f = fixture({ button: true });
  f.buttonNode.form = f.form;
  f.buttonNode.disabled = true;
  f.addField('submit', 'Secondary submit button');
  assert.equal(f.run('disabled-submit', null, null).items[0].actions.includes('browser_enter'), false);
}
{
  const f = fixture();
  f.addField('search', 'Second search');
  assert.equal(f.run('no-default', null, null).items.some(item => item.actions.includes('browser_enter')), false);
}
{
  const f = fixture({ link: true, pageText: [
    {data: ' Visible  heading '},
    {data: 'hidden or input text', excluded: true},
    {data: '😀'.repeat(2048)},
  ] });
  const snapshot = f.run('external-world', null, null, true);
  assert.equal(snapshot.truncated, true);
  assert.ok(Array.from(snapshot.visibleText).length <= 2048);
  assert.ok(Array.from(snapshot.visibleText).length > 2040);
  const emoji = fixture({pageText: [{data: '😀'.repeat(2048)}]});
  assert.equal(Array.from(emoji.run('emoji', null, null, true).visibleText).length, 2048);
  assert.ok(snapshot.visibleText.startsWith('Visible heading '));
  assert.equal(snapshot.visibleText.includes('hidden or input text'), false);
  assert.equal(snapshot.visibleText.includes('private existing value'), false);
  assert.equal(snapshot.items[1].label, 'Ordinary page link');
  assert.equal(f.run('external-world', 'check', null, true), 'ready');
  assert.equal(f.run('external-world', 'browser_click:1', null, true), 'completed');
}
{
  const previous = fixture(), replacement = fixture();
  previous.run('document-one', null, null, true);
  assert.equal(replacement.run('document-one', 'browser_fill:0', 'wrong document', true), 'unavailable');
  assert.equal(replacement.field.value, 'private existing value');
  previous.field.type = 'password';
  assert.equal(previous.run('document-one', 'browser_fill:0', 'sensitive', true), 'unavailable');
  assert.equal(previous.field.value, 'private existing value');
}
{
  const pageText = [{data: 'first '.repeat(75) + 'middle '.repeat(75) + 'last '.repeat(75), wrap: 15}];
  const f = fixture({pageText});
  const first = f.run('before-scroll', null, null, true);
  assert.ok(first.visibleText.includes('first'));
  f.scroll(1510);
  const last = f.run('after-scroll', null, null, true);
  assert.ok(last.visibleText.includes('last'));
  assert.notEqual(last.visibleText, first.visibleText);
  assert.equal(f.liveObservers(), 1);
  assert.equal(f.run('before-scroll', 'check', null, true), 'unavailable');
  assert.equal(f.run('after-scroll', 'dispose', null, true), null);
  assert.equal(f.liveObservers(), 0);
  f.run('expires', null, null, true);
  assert.equal(f.liveObservers(), 1);
  f.advance();
  assert.equal(f.liveObservers(), 0);
}
console.log('Browser controls: text, Enter, click, sensitive-window and stale-reference checks passed.');
