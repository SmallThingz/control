'use strict';

(() => {
 const $ = id => document.getElementById(id);
 const bridge = window.controlAndroid, pending = new Map();
 let serial = 0;
 bridge.onmessage = ({data}) => {
  const {id, result, error} = JSON.parse(data);
  const task = pending.get(id);
  if (!task) return;
  pending.delete(id);
  clearTimeout(task.timer);
  if (error) task.reject(Error(error.message || String(error)));
  else task.resolve(result);
 };
 function request(method, params = {}) {
  return new Promise((resolve, reject) => {
   const id = ++serial;
   const timer = setTimeout(() => {
    pending.delete(id);
    reject(Error('Control did not respond. Reopen userscripts to try again.'));
   }, 30000);
   pending.set(id, {resolve, reject, timer});
   try { bridge.postMessage(JSON.stringify({id, method, params})); }
   catch (error) { clearTimeout(timer); pending.delete(id); reject(error); }
  });
 }

 const theme = new URLSearchParams(location.search).get('theme');
 if (theme === 'dark' || theme === 'light') {
  document.documentElement.style.colorScheme = theme;
  // popup.css imports the desktop palette. Match the app's theme override.
  const palette = Array.from(document.styleSheets[0].cssRules).find(rule => rule instanceof CSSImportRule);
  for (const rule of palette?.styleSheet?.cssRules ?? []) {
   if (rule instanceof CSSMediaRule && /^\(prefers-color-scheme:\s*dark\)$/.test(rule.conditionText))
    rule.media.mediaText = theme === 'dark' ? 'all' : 'not all';
  }
 }

 function notice(id, text = '') {
  $(id).textContent = text;
  $(id).hidden = !text;
 }
 const warn = error => notice('popup-error', error?.message);
 const list = $('site-scripts'), settings = $('settings');
 let current, surface, savedScroll, focusGear;

 // In the extension, the sender URL identifies the surface. Both surfaces
 // share this WebView, and only the host can reach the native bridge.
 const chrome = window.chrome ??= {};
 chrome.runtime = {
  getURL: path => new URL(path, location.href).href,
  async sendMessage(message) {
   const result = await request('siteUI', {...message, surface});
   if (message.op === 'read' && (theme === 'dark' || theme === 'light')) {
    // WebView's system preference can differ from Control's chosen theme.
    result.value.css = result.value.css.replace(
     /@media\s*\(\s*prefers-color-scheme\s*:\s*(light|dark)\s*\)\s*\{/gi,
     (_, scheme) => scheme.toLowerCase() === theme ? '@media all {' : '@media not all {'
    );
    result.value.css += '\n:root { color-scheme: ' + theme + '; }';
   }
   return result;
  }
 };
 const listeners = new Set();
 chrome.storage = {onChanged: {
  addListener: fn => listeners.add(fn), removeListener: fn => listeners.delete(fn)
 }};
 window.openUserscriptUIPage = (id, site) => show(id, site, 'page');
 async function show(id, site, view) {
  if (settings.hidden) savedScroll = scrollY;
  current?.close();
  current = null;
  surface = view;
  warn();
  $('scripts').hidden = true;
  settings.hidden = false;
  const mount = document.createElement('div');
  mount.textContent = 'Loading settings…';
  settings.replaceChildren(mount);
  window.scrollTo(0, 0);
  try {
   const ui = await mountUserscriptUI(mount, id, site, view, {
    back: window.controlSiteBack, refresh: () => show(id, site, view)
   });
   if (mount.isConnected) current = ui;
   else ui.close();
  } catch (error) {
   if (!mount.isConnected) return;
   mount.replaceChildren();
   warn(error);
  }
 }
 window.controlSiteBack = () => {
  if (settings.hidden) return false;
  current?.close();
  current = null;
  settings.replaceChildren();
  settings.hidden = true;
  $('scripts').hidden = false;
  window.scrollTo(0, savedScroll);
  warn();
  void refresh();
  return true;
 };

 function manager(id, file) {
  request('openManager', {id, file}).catch(warn);
 }
 $('manager').onclick = () => manager();

 function filePanel(row, item) {
  const panel = row.querySelector('.details'), open = row.querySelector('.script-open');
  const files = panel.querySelector('.script-file-list');
  const edit = panel.querySelector('.edit'), options = panel.querySelector('.script-settings');
  edit.onclick = () => manager(item.id);
  options.setAttribute('aria-label', 'Settings for ' + item.name);
  options.onclick = () => manager(item.id, '@settings');
  open.onclick = () => {
   const expand = panel.inert;
   for (const other of list.querySelectorAll('.details:not([inert])')) {
    other.inert = true;
    other.parentElement.querySelector('.script-open').setAttribute('aria-expanded', 'false');
   }
   if (!expand) return;
   if (!files.childElementCount) {
    for (const {path} of item.files ?? []) {
     const button = document.createElement('button');
     button.className = 'script-file';
     button.textContent = path;
     button.onclick = () => manager(item.id, path);
     files.append(button);
    }
   }
   panel.inert = false;
   open.setAttribute('aria-expanded', 'true');
  };
 }

 function scriptRow(item, data) {
  const row = $('script').content.firstElementChild.cloneNode(true);
  const {id, name, sha256, ui} = item;
  row.querySelector('.script-name').textContent = name;
  const icon = row.querySelector('.popup-site-icon');
  icon.textContent = name.charAt(0).toUpperCase();
  if (item.icon?.startsWith('data:image/png;base64,')) {
   const image = new Image();
   image.alt = '';
   image.onload = () => icon.replaceChildren(image);
   image.src = item.icon;
  }
  filePanel(row, item);
  const toggle = row.querySelector('.switch'), reload = row.querySelector('.script-reload');
  toggle.setAttribute('aria-label', 'Auto-run ' + name);
  toggle.setAttribute('aria-checked', String(item.enabled));
  reload.setAttribute('aria-label', 'Reload ' + name);
  reload.disabled = data.globalEnabled === false || item.reloadable === false;
  if (ui?.popup || ui?.page) {
   const gear = userscriptGear(name);
   gear.onclick = () => {
    focusGear = id;
    void show(id, data.origin, ui.popup ? 'popup' : 'page');
   };
   toggle.before(gear);
   if (focusGear === id) gear.dataset.restoreFocus = '';
  }
  async function change(method, params) {
   warn();
   notice('script-state');
   row.inert = true;
   try {
    await request(method, {id, sha256, ...params});
    if (method === 'siteEnable') {
     item.enabled = params.enabled;
     toggle.setAttribute('aria-checked', String(item.enabled));
    } else notice('script-state', 'Reloaded ' + name);
   } catch (error) { warn(error); }
   finally { row.inert = false; }
  }
  toggle.onclick = () => change('siteEnable', {enabled: !item.enabled});
  reload.onclick = () => change('siteReload');
  return row;
 }

 async function refresh() {
  list.inert = true;
  notice('script-state');
  try {
   const data = await request('siteList');
   const rows = [];
   for (const running of [true, false]) {
    const items = data.items.filter(item => Boolean(item.running) === running);
    if (!items.length) continue;
    const heading = document.createElement('li');
    heading.className = 'site-group';
    heading.setAttribute('role', 'presentation');
    heading.textContent = running ? 'Running' : 'Not running';
    rows.push(heading, ...items.map(item => scriptRow(item, data)));
   }
   list.replaceChildren(...rows);
   list.hidden = !data.items.length;
   notice('site-empty', list.hidden ? 'No matching userscripts' :
    data.globalEnabled === false ? 'Auto-run paused' : '');
  } catch (error) {
   notice('site-empty');
   warn(error);
  } finally {
   list.inert = false;
   list.querySelector('[data-restore-focus]')?.focus({preventScroll:true});
   focusGear = null;
  }
 }
 void refresh();
})();
