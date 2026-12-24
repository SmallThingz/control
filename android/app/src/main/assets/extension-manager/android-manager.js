'use strict';

(() => {
 const $ = id => document.getElementById(id);
 const bridge = window.controlAndroid;
 const pending = new Map(), changes = new Set();
 let sequence = 0;
 bridge.onmessage = event => {
  const {id, result, error} = JSON.parse(event.data);
  const job = pending.get(id);
  if (!job) return;
  pending.delete(id);
  clearTimeout(job.timer);
  if (error) job.reject(Error(error.message || String(error)));
  else job.resolve(result);
 };
 function request(method, params = {}) {
  return new Promise((resolve, reject) => {
   const id = ++sequence;
   const timer = setTimeout(() => {
    pending.delete(id);
    reject(Error('Control did not respond. Refresh before trying again.'));
   }, method === 'sync' ? 180000 : 30000);
   pending.set(id, {resolve, reject, timer});
   try { bridge.postMessage(JSON.stringify({id, method, params})); }
   catch (error) { clearTimeout(timer); pending.delete(id); reject(error); }
  });
 }

 // The extension inspector accepts codex-<40 hex> owner IDs. Keep a page-local
 // mapping for Android UUIDs without changing private storage keys on disk.
 const owners = new Map(), aliases = new Map();
 function storageSite({origin, id}) {
  if (!aliases.has(id)) {
   const alias = 'codex-' + aliases.size.toString(16).padStart(40, '0');
   aliases.set(id, alias);
   owners.set(alias, id);
  }
  return {origin, id: aliases.get(id)};
 }
 let snapshot, loading;
 window.androidManager = {readOnly: id => snapshot?.items.some(row => row.id === id && row.synced)};
 async function list() {
  const result = await request('list');
  const items = result.items.map(({id, package: pkg, enabled, synced, sha256, storageSites}) => ({
   ...pkg, id, kind: 'package', enabled, synced, sha256, scope: pkg.origin,
   registered: enabled && result.globalEnabled, targets: [], storageSites: storageSites.map(storageSite)
  }));
  snapshot = {...result, items, available: true};
  return snapshot;
 }
 function read() {
  return loading ??= list().finally(() => { loading = null; });
 }
 async function dispatch({type, op, ...params}) {
  if (type === 'platform-storage' && owners.has(params.id)) {
   return request('storage', {...params, op, id: owners.get(params.id)});
  }
  if (type === 'bridge-platform' && op === 'summary') return {scripts: (snapshot ?? await read()).items.length};
  if (type === 'userscript-manager') {
   if (op === 'list') return read();
   if (op === 'versions') return [];
   const method = {enable: 'setEnabled', global: 'setAutoRun', remove: 'delete', save: 'save'}[op];
   if (method) {
    const result = await request(method, params);
    return {...await list(), ...result};
   }
  }
  throw Error('This action is unavailable on Android.');
 }
 const listeners = set => ({addListener: fn => set.add(fn), removeListener: fn => set.delete(fn)});
 const chrome = window.chrome ??= {};
 chrome.runtime = {
  id: 'control-android', onMessage: listeners(new Set()),
  // Keep the manager's host initials. WebView has no private favicon service.
  getURL: path => path === '/_favicon/' ? 'data:image/svg+xml,%3Csvg%20xmlns=%22http://www.w3.org/2000/svg%22/%3E' : new URL(path, location.href).href,
  async sendMessage(message) {
   try { return {value: await dispatch(message)}; }
   catch (error) { return {error: {message: error.message}}; }
  }
 };
 chrome.tabs = {getCurrent: async () => null};
 chrome.storage = {onChanged: listeners(changes)};

 document.addEventListener('DOMContentLoaded', () => {
  // Android owns Back and Git sync. Keep the editor and its manager bindings.
  document.querySelector('.library-tools').prepend($('global-label'));
  $('global-label').querySelector('strong').textContent = 'Auto-run';
  document.querySelector('.library-head').append($('new'));
  document.querySelectorAll('a[data-view="home"]').forEach(link => link.hidden = true);
  const theme = new URLSearchParams(location.search).get('theme');
  if (theme === 'light' || theme === 'dark') {
   document.documentElement.style.colorScheme = theme;
   // Preserve the desktop palette even if the app overrides Android's system theme.
   function applyTheme(rules) {
    for (const rule of rules) {
     if (rule instanceof CSSImportRule) applyTheme(rule.styleSheet.cssRules);
     if (rule instanceof CSSMediaRule && /^\(prefers-color-scheme:\s*dark\)$/.test(rule.conditionText))
      rule.media.mediaText = theme === 'dark' ? 'all' : 'not all';
    }
   }
   for (const sheet of document.styleSheets) if (sheet.href) applyTheme(sheet.cssRules);
  }
  const origin = new URLSearchParams(location.search).get('origin');
  $('new').addEventListener('click', () => {
   $('input-mode').value = 'hooks';
   $('input-world').value = 'isolated';
   $('input-site').value = origin?.startsWith('https://') ? origin : '';
  });
  $('input-mode').querySelector('[value=typescript]').remove();
  $('input-site').type = 'url';
  $('input-site').pattern = 'https://.+';
  const update = () => {
   const selected = document.querySelector('.script-row[aria-current=true]')?.dataset.id;
   const synced = window.androidManager.readOnly(selected);
   document.body.toggleAttribute('data-synced', !!synced);
   $('run-at').closest('.field').inert = !!synced;
   $('script-site-list').querySelectorAll('input').forEach(field => { field.readOnly = !!selected && selected !== '@new'; });
  };
  const observer = new MutationObserver(update);
  for (const id of ['scripts', 'script-site-list']) observer.observe($(id), {childList: true});
  update();
 });
})();
