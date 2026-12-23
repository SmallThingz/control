/* Control's Advanced Actions layout adapter.
 * Loaded as readable source, without bundling or minification.
 * Placement, navigation visibility, and styling only; the managed actions package is separate.
 */
(() => {
  /** Style and position the existing Advanced Actions UI. */
  const HOST = 'codex-advanced-actions';
  const STYLE = 'codex-aa-native-appearance';
  const FLAG = 'data-codex-aa-native';
  const LAUNCH_SLOT = 'data-codex-aa-launch-slot';
  const RAIL = 'nav[data-app-navigation-rail], nav[class~="group/sidebar-rail"]';
  const SIDEBAR = '#app-shell-sidebar, aside[data-app-shell-left-panel-appearance]';
  const SIDEBAR_TRIGGER = 'button[data-app-shell-sidebar-trigger][aria-controls]';
  const TITLEBAR = '[data-app-shell-titlebar], header#page-header, header[data-testid="thread-header"]';
  const INTERACTIVE = 'button,a[href],input,select,[role="button"],[role="menuitem"],[tabindex="0"]';
  const USAGE = ':is(button,a[href],[role="button"])[aria-label="Usage" i]';
  const SIDEBAR_FOOTER = 'footer,[data-app-shell-sidebar-footer],[data-app-navigation-footer]';
  const OPENER = [
      '[data-app-shell-titlebar] button[aria-label="Show sidebar" i][aria-expanded="false"][aria-controls="browser-sidebar-popover"]',
      'button[data-testid="open-sidebar-button"]',
      'button[aria-label="Open sidebar" i]',
      'button[title="Open sidebar" i]',
      'header[data-app-shell-titlebar] button[aria-label="Toggle sidebar" i][aria-expanded="false"]',
  ].join(',');
  const TITLE_BUTTON = 'header[data-app-shell-titlebar] button.conversation-header-control[aria-haspopup="menu"]';
  const TITLE_BUTTON_FALLBACK = '[data-app-shell-titlebar] button[aria-haspopup="menu"]:not([data-app-shell-sidebar-trigger],[data-thread-summary-panel-toggle])';
  const PRIMARY_BUTTON = 'button:is([data-testid="send-button"],[data-variant="primary"]):not(:disabled,[aria-disabled="true"],[hidden])';
  const TOOLBAR_BUTTON = 'header[data-app-shell-titlebar] button.button-toolbar';
  const TOOLBAR_BUTTON_FALLBACK = '[data-app-shell-titlebar] button[data-thread-summary-panel-toggle]';
  const nativeKeys = ['--aa-site-action-radius', '--aa-site-action-weight', '--aa-site-primary-radius', '--aa-site-primary-weight', '--aa-site-icon-radius'];
  const keys = ['--aa-width', '--aa-height', '--aa-color', '--aa-radius', '--aa-left', '--aa-top', '--aa-launch-left', '--aa-launch-top'];
  const rules = `
  :host([data-theme]) {
    --base: var(--color-surface-elevated, light-dark(#fff, #212121));
    --surface: var(--color-background-secondary-soft, light-dark(#f0f0f0, #303030));
    --ink: var(--color-text-primary, light-dark(#0d0d0d, #ececec));
    --muted: var(--color-text-tertiary, light-dark(#666, #a3a3a3));
    --line: var(--color-token-border-default, light-dark(#dedede, #424242));
    --accent: var(--color-background-primary-solid, light-dark(#171717, #ececec));
    --on-accent: var(--color-text-primary-solid, light-dark(#fff, #171717));
    --hover: var(--color-background-secondary-ghost-hover, light-dark(#e8e8e8, #383838));
    --danger: var(--color-text-danger-soft-alpha, light-dark(#b42318, #ffc0b5));
    --error-bg: var(--color-background-danger-soft-alpha, light-dark(#fff0ee, #392821));
    --aa-focus: var(--color-ring, var(--accent));
    --aa-control-radius: var(--radius-lg, 8px);
    font-family: var(--font-sans, var(--native-font, system-ui, sans-serif));
  }
  :host-context(html[data-theme="light"]) { color-scheme: light; }
  :host-context(html[data-theme="dark"]) { color-scheme: dark; }
  .panel {
    border-radius: var(--radius-2xl, 16px);
    box-shadow: 0 8px 28px light-dark(#0002, #0005);
  }
  .panel header { gap: 6px; padding: 7px 10px 4px; }
  .panel h2 { font-size: 15px; font-weight: var(--aa-site-action-weight, 600); letter-spacing: -.02em; }
  .panel header button { min-block-size: 28px; min-inline-size: 28px; padding: 4px; border-radius: var(--aa-site-icon-radius, var(--aa-control-radius)); }
  .panel header button:hover { background: var(--hover); }
  .panel .context { padding: 0 10px 4px; }
  .panel nav { padding: 0 8px 5px; }
  .panel nav button { min-block-size: 28px; padding: 4px 7px; gap: 4px; border-radius: var(--aa-site-action-radius, var(--aa-control-radius)); }
  .panel nav button[aria-selected=true] { color: var(--ink); }
  .panel .body { padding: 1px 10px 8px; scrollbar-color: var(--line) transparent; }
  .panel .body::-webkit-scrollbar-thumb { background: var(--line); }
  .panel :is(.stack, .row, .icon-row) { gap: 6px; }
  .panel label.field { gap: 3px; }
  .panel :is(input, select, textarea) { padding: 5px 7px; border-radius: var(--aa-control-radius); }
  .panel :is(input, select, .action) { min-block-size: 28px; }
  .panel select { padding-inline-end: 24px; }
  .panel .action { padding: 5px 8px; gap: 5px; border-radius: var(--aa-site-action-radius, var(--aa-control-radius)); }
  .panel .action:not(.quiet,.danger) {
    border-radius: var(--aa-site-primary-radius, var(--aa-site-action-radius, var(--aa-control-radius)));
    font-weight: var(--aa-site-primary-weight, var(--aa-site-action-weight, 600));
  }
  .panel .action:not(.quiet,.danger):hover:not(:disabled) { background: var(--color-background-primary-solid-hover, var(--accent)); }
  .panel :is(.quiet, nav button):hover:not(:disabled) { background: var(--hover); }
  .panel .quiet { font-weight: var(--aa-site-action-weight, var(--font-text-sm-weight, 400)); }
  .panel .icon-action { inline-size: 32px; block-size: 32px; padding: 6px; border-radius: var(--aa-site-icon-radius, var(--aa-control-radius)); }
  .panel .toggle-row { padding-block: 3px; gap: 8px; }
  .panel .note { padding: 6px 8px; }
  .panel .note:not(.error) { color: var(--ink); }
  .panel :is(.danger, .error) { background: var(--error-bg); color: var(--danger); }
  .panel .repair-controls { padding-block-end: 8px; margin-block-end: 2px; }
  .panel :is(.environment-picker, .environment-card) { padding: 6px; }
  .panel footer { padding: 4px 10px; min-block-size: 24px; }
  .panel :is(button, a, input, select, textarea, summary):focus-visible { outline: 2px solid var(--aa-focus); outline-offset: 1px; }
  @media (pointer: coarse) {
    .panel :is(input, select, .action, nav button, header button) { min-block-size: 36px; }
    .panel :is(.icon-action, header button) { min-inline-size: 36px; }
  }
  :host([data-codex-aa-native]) button.launch {
    position: fixed; inset: auto; left: var(--aa-launch-left); top: var(--aa-launch-top);
    inline-size: var(--aa-width); block-size: var(--aa-height);
    border: 0; border-radius: var(--aa-radius,8px); background: transparent;
    box-shadow: none; color: var(--color-text-tertiary,var(--aa-color));
  }
  :host([data-codex-aa-native]) button.launch:is(:hover,[aria-expanded=true]) {
    color: var(--color-text-emphasis,var(--aa-color));
    background: var(--color-interactive-bg-secondary-hover,color-mix(in srgb,currentColor 10%,transparent));
  }
  :host([data-codex-aa-native]) button.launch:focus-visible {
    outline: 2px solid var(--color-ring,currentColor); outline-offset: -2px;
  }
  :host([data-codex-aa-native="header"]) button.launch {
    background: var(--base);
  }
  :host([data-codex-aa-native="usage"]) button.launch { transform: none; }
  :host([data-codex-aa-native]) section.panel {
    top: var(--aa-top,8px); left: var(--aa-left,8px); right: auto;
    max-inline-size: calc(100vw - 16px); max-block-size: calc(100dvh - 16px);
    box-sizing: border-box;
  }
  :host([data-codex-aa-native="header"]) section.panel {
    max-block-size: calc(100dvh - var(--aa-top,8px) - 8px);
  }`;
  function label(e) {
      return (e.getAttribute('aria-label') || e.innerText || e.getAttribute('title') || '').trim();
  }
  function visible(control, view, placeholder = false, maskedUsage = false) {
      const { left, right, top, bottom, width, height } = control.getBoundingClientRect();
      if (width < 24 || height < 24 || left < -1 || top < -1 || right > view.innerWidth + 1 || bottom > view.innerHeight + 1 ||
          (placeholder ? control.parentElement : control)?.closest('[aria-hidden="true"],[inert]') ||
          !control.checkVisibility({ checkOpacity: true, checkVisibilityCSS: !maskedUsage }))
          return false;
      // Hidden overflow can clip a translated rail while its controls still have layout boxes.
      for (let parent = control.parentElement; parent; parent = parent.parentElement) {
          const { overflowX, overflowY, visibility } = view.getComputedStyle(parent);
          if (maskedUsage && visibility !== 'visible')
              return false;
          if (overflowX === 'visible' && overflowY === 'visible')
              continue;
          const box = parent.getBoundingClientRect();
          if ((overflowX !== 'visible' && (left < box.left - 1 || right > box.right + 1)) ||
              (overflowY !== 'visible' && (top < box.top - 1 || bottom > box.bottom + 1)))
              return false;
      }
      return true;
  }
  function locateUsage(doc, view, masked) {
      const railItems = [], footerItems = [];
      for (const control of doc.querySelectorAll(USAGE)) {
          const rail = control.closest(RAIL);
          const footer = control.closest(SIDEBAR_FOOTER);
          const sidebar = (rail ?? footer)?.closest(SIDEBAR) ?? undefined;
          if ((!rail && !sidebar) || !visible(control, view, false, control === masked))
              continue;
          const { width, height } = control.getBoundingClientRect();
          if (width > 56 || height > 56)
              continue;
          (rail ? railItems : footerItems).push({ control, rail: rail ?? undefined, sidebar, usage: true });
      }
      // Ignore hidden React duplicates; leave two visible same-priority controls alone.
      const selected = railItems.length ? railItems : footerItems;
      return selected.length === 1 ? selected[0] : undefined;
  }
  function locateRail(doc, view) {
      for (const rail of doc.querySelectorAll(RAIL)) {
          const controls = [...rail.querySelectorAll('button,[role="button"],a')];
          const candidates = controls.filter(c => /^codex$/i.test(label(c)) && visible(c, view));
          if (!controls.some(c => /^home$/i.test(label(c))) || candidates.length !== 1)
              continue;
          const control = candidates[0];
          let row = control;
          // Reserve a slot as a direct rail child, outside the native scroller.
          while (row && row.parentElement !== rail)
              row = row.parentElement;
          const { width, height } = control.getBoundingClientRect();
          if (!row || width < 24 || width > 56 || height < 24 || height > 56)
              continue;
          return { rail, row, control };
      }
  }
  function locateOpener(doc, view) {
      for (const control of doc.querySelectorAll(SIDEBAR_TRIGGER)) {
          if (control.getAttribute('aria-expanded') === 'false' && controlledSidebar(doc, control) && visible(control, view))
              return { control };
      }
      for (const control of doc.querySelectorAll(OPENER)) {
          if (visible(control, view))
              return { control };
      }
  }
  function controlledSidebar(doc, control) {
      const id = control.getAttribute('aria-controls');
      const sidebar = id && doc.getElementById(id);
      return sidebar && sidebar.matches(SIDEBAR) ? sidebar : undefined;
  }
  function locateSidebar(doc, view) {
      for (const control of doc.querySelectorAll(SIDEBAR_TRIGGER)) {
          const sidebar = controlledSidebar(doc, control);
          if (!sidebar?.contains(control) || control.getAttribute('aria-expanded') !== 'true' || !visible(control, view))
              continue;
          const bounds = control.getBoundingClientRect(), aside = sidebar.getBoundingClientRect();
          if (bounds.top - aside.top > 80 || bounds.left < aside.left || bounds.right > aside.right)
              continue;
          // A single button wrapper may not include the neighboring actions.
          // Find the widest ancestor on this line, not the full scrollable sidebar.
          let line;
          for (let el = control.parentElement; el && el !== sidebar; el = el.parentElement) {
              if (el.clientHeight > Math.max(72, bounds.height * 2))
                  break;
              if (el.clientWidth && el.clientHeight)
                  line = el;
          }
          if (!line)
              continue;
          const width = Math.min(bounds.width, 36), height = Math.min(bounds.height, 36);
          const top = bounds.top + (bounds.height - height) / 2;
          const leftBound = Math.max(4, aside.left + 4), rightBound = Math.min(view.innerWidth - 4, aside.right - 4);
          const occupied = [...line.querySelectorAll(INTERACTIVE)]
              .filter(el => el.checkVisibility({ checkVisibilityCSS: true }))
              .map(el => el.getBoundingClientRect())
              .filter(r => r.width > 0 && r.height > 0 && r.top < top + height && r.bottom > top)
              .sort((a, b) => a.left - b.left);
          const ideal = bounds.left - width - 4;
          let best;
          let start = leftBound;
          const gap = (end) => {
              if (end - start < width)
                  return;
              const left = clamp(ideal, start, end - width);
              if (!best || Math.abs(left - ideal) < Math.abs(best.left - ideal))
                  best = { left, top };
          };
          for (const r of occupied) {
              if (r.right <= leftBound || r.left >= rightBound)
                  continue;
              gap(r.left - 4);
              start = Math.max(start, r.right + 4);
          }
          gap(rightBound);
          if (best)
              return { control, sidebar, line, point: best };
      }
  }
  function locateTitlebar(doc, view) {
      // When the new sidebar is full, use the conversation's native header rather
      // than floating over the right-hand Share/Summary and output controls.
      for (const header of doc.querySelectorAll(TITLEBAR)) {
          for (const control of header.querySelectorAll('button,a[href],[role="button"]')) {
              if (visible(control, view))
                  return { control };
          }
      }
  }
  function locateHost(doc) {
      const host = doc.getElementById(HOST), root = host?.shadowRoot;
      if (!host || !root || root.getElementById(STYLE))
          return;
      const launcher = root.querySelector('button.launch:is([aria-label="Advanced actions" i],[aria-label="Options" i])');
      const panel = root.querySelector('section.panel');
      if (launcher && panel)
          return { host, root, launcher, panel };
  }
  function set(el, key, value) {
      if (el.style.getPropertyValue(key) !== value)
          el.style.setProperty(key, value);
  }
  const px = (n) => Math.round(n) + 'px';
  const clamp = (n, low, high) => Math.max(low, Math.min(high, n));
  function positionNearOpener(view, control, width, height) {
      const bounds = control.getBoundingClientRect();
      const header = control.closest(`${TITLEBAR},header,[role="banner"]`);
      const row = header ?? control.parentElement;
      const line = header?.getBoundingClientRect();
      const leftBound = Math.max(4, line?.left ?? 4);
      const rightBound = Math.min(view.innerWidth - 4, line?.right ?? view.innerWidth - 4);
      const top = bounds.top + (bounds.height - height) / 2;
      const occupied = [...(row?.querySelectorAll(INTERACTIVE) ?? [])]
          .filter(el => el !== control && !control.contains(el) && el.checkVisibility({ checkVisibilityCSS: true }))
          .map(el => el.getBoundingClientRect());
      for (const left of [bounds.right + 4, bounds.left - width - 4]) {
          if (left < leftBound || left + width > rightBound)
              continue;
          if (!occupied.some(r => left < r.right + 2 && left + width > r.left - 2 && top < r.bottom && top + height > r.top))
              return { left, top };
      }
      // A dense titlebar has no adjacent slot. Keep its native controls unobstructed.
      const bottom = Math.max(bounds.bottom, line?.bottom ?? bounds.bottom);
      return {
          left: clamp(bounds.left + (bounds.width - width) / 2, leftBound, Math.max(leftBound, rightBound - width)),
          top: clamp(bottom + 4, 4, view.innerHeight - height - 4),
      };
  }
  // Presentation only. This never changes native thread data or app state.
  function createCodexThreadVisibility(doc = document, view = window) {
    const sidebar = '#app-shell-sidebar, aside[data-app-shell-left-panel-appearance], nav[data-app-navigation-rail]';
    const shell = sidebar + ', [data-app-shell-titlebar], header#page-header';
    const railSelection = 'nav[data-app-navigation-rail] [data-sidebar-destination]';
    const threadLink = 'a[data-interactive-row-link][href]';
    const row = '[data-app-action-sidebar-thread-row][role="group"]';
    const marker = 'data-codex-aa-hide-codex-thread';
    const codexThread = /^\/local\/[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}\/?$/i;
    const marked = new Set();
    let stylesheet = null;
    let closed = false;

    function modeName(value) {
      const label = value?.trim().toLowerCase().replace(/^builtin:/, '');
      if (label === 'codex') return 'codex';
      if (['chatgpt', 'chat', 'chats', 'work', 'space', 'spaces'].includes(label)) return 'other';
      return null;
    }

    function shown(element) {
      const rect = element.getBoundingClientRect();
      return rect.width > 0 && rect.height > 0 && rect.right > 0 && rect.bottom > 0 &&
        rect.left < view.innerWidth && rect.top < view.innerHeight &&
        !element.closest('[hidden], [inert], [aria-hidden="true"]') &&
        (element.checkVisibility?.({ checkVisibilityCSS: true, checkOpacity: true }) ?? true);
    }

    function readMode() {
      // Ignore parked copies of the header. The visible native product switch
      // settles mode changes ahead of the URL when the app is transitioning.
      const labels = new Set();
      for (const button of doc.querySelectorAll('button[aria-label^="Switch mode, current mode:" i]')) {
        const match = /^Switch mode, current mode:\s*(.+)$/i.exec(button.getAttribute('aria-label'));
        if (!match || !button.closest(shell) || !shown(button)) continue;
        labels.add(modeName(match[1]) || 'other');
      }
      if (labels.size) return labels.size === 1 ? labels.values().next().value : null;

      const selected = new Set();
      for (const button of doc.querySelectorAll(railSelection)) {
        const data = button.getAttribute('data-selected');
        if (!shown(button) || !(data === 'true' || data === '' ||
            button.getAttribute('aria-selected') === 'true' ||
            button.getAttribute('aria-current') === 'page')) continue;
        const product = button.getAttribute('data-slate-sidebar-peek-product-mode');
        const mode = (product ? modeName(product) || 'other' : null) ||
          modeName(button.getAttribute('data-sidebar-destination'));
        if (mode) selected.add(mode);
      }
      if (selected.size) return selected.size === 1 ? selected.values().next().value : null;

      const path = view.location.pathname;
      if (/^\/(?:local|codex)(?:\/|$)/i.test(path)) return 'codex';
      return null;
    }

    function isCodexThread(link) {
      try {
        const url = new URL(link.getAttribute('href'), view.location.href);
        return url.origin === view.location.origin && !url.username && !url.password &&
          codexThread.test(url.pathname);
      } catch {
        return false;
      }
    }

    function ownedRow(link, pane) {
      const candidate = link.closest(row);
      if (!candidate || candidate === pane || !pane.contains(candidate)) return link;
      // Never hide a wrapper that also owns a different entry.
      const entries = candidate.querySelectorAll(threadLink);
      return entries.length === 1 && entries[0] === link ? candidate : link;
    }

    function reset() {
      for (const element of marked) element.removeAttribute(marker);
      marked.clear();
      // A native virtualized row may have cloned a decoration before changing
      // href. Clear our copied marks as well as the original nodes.
      for (const element of doc.querySelectorAll(`[${marker}]`)) element.removeAttribute(marker);
      stylesheet?.remove();
      stylesheet = null;
    }

    function update(active = true) {
      if (closed) return;
      if (!active || readMode() === 'codex') {
        reset();
        return;
      }
      const wanted = new Set();
      for (const link of doc.querySelectorAll(`:is(${sidebar}) ${threadLink}`)) {
        if (isCodexThread(link)) wanted.add(ownedRow(link, link.closest(sidebar)));
      }
      for (const element of marked) {
        if (wanted.has(element)) continue;
        element.removeAttribute(marker);
        marked.delete(element);
      }
      if (!wanted.size) {
        reset();
        return;
      }
      for (const element of doc.querySelectorAll(`[${marker}]`)) {
        if (!wanted.has(element)) element.removeAttribute(marker);
      }
      if (!stylesheet?.isConnected) {
        stylesheet = doc.createElement('style');
        stylesheet.textContent = `[${marker}] { display: none !important; }`;
        (doc.head || doc.documentElement).append(stylesheet);
      }
      for (const element of wanted) {
        if (element.getAttribute(marker) !== '') element.setAttribute(marker, '');
        marked.add(element);
      }
    }

    return {
      update,
      close() {
        if (closed) return;
        closed = true;
        reset();
      }
    };
  }

  function installAdvancedActionsAppearance(doc = document, view = window) {
      let item, frame = 0, active = true;
      const threadVisibility = createCodexThreadVisibility(doc, view);
      let threadHost, navigationDirty = true;
      let nativeDirty = true;
      let lastNative = [];
      // Page selectors stop at the shadow root. Read the native controls' rendered shape and type.
      function syncNativeControls(i, anchor) {
          const locate = (selector) => [...doc.querySelectorAll(selector)]
              .find(control => control.checkVisibility({ checkOpacity: true, checkVisibilityCSS: true }));
          const title = locate(TITLE_BUTTON) ?? locate(TITLE_BUTTON_FALLBACK);
          const primary = locate(PRIMARY_BUTTON);
          const icon = locate(TOOLBAR_BUTTON) ?? locate(TOOLBAR_BUTTON_FALLBACK) ?? anchor?.control;
          const refs = [title, primary, icon];
          if (!nativeDirty && refs.every((ref, index) => ref === lastNative[index]))
              return;
          nativeDirty = false;
          lastNative = refs;
          const [titleStyle, primaryStyle, iconStyle] = refs.map(ref => ref && view.getComputedStyle(ref));
          const values = [titleStyle?.borderRadius, titleStyle?.fontWeight, primaryStyle?.borderRadius,
              primaryStyle?.fontWeight, iconStyle?.borderRadius];
          nativeKeys.forEach((key, index) => {
              const value = values[index];
              if (value)
                  set(i.host, key, value);
              else
                  i.host.style.removeProperty(key);
          });
      }
      function clearPlacement(i) {
          resize.disconnect();
          restoreUsage(i);
          i.slot?.remove();
          i.slot = undefined;
          i.host.removeAttribute(FLAG);
          for (const key of keys)
              i.host.style.removeProperty(key);
          i.anchor = undefined;
      }
      function restoreAttr(el, name, value) {
          if (value === null)
              el.removeAttribute(name);
          else
              el.setAttribute(name, value);
      }
      function restoreUsage(i) {
          const usage = i.usage;
          if (!usage)
              return;
          i.usage = undefined;
          const { control } = usage;
          if (control.getAttribute('style') === usage.maskedStyle)
              restoreAttr(control, 'style', usage.style);
          else if (control.style.getPropertyValue('visibility') === 'hidden' && control.style.getPropertyPriority('visibility') === 'important') {
              // Do not undo unrelated native inline style updates.
              if (usage.visibility)
                  control.style.setProperty('visibility', usage.visibility, usage.priority);
              else
                  control.style.removeProperty('visibility');
          }
          if (i.launcher.getAttribute('aria-label') === 'Options')
              restoreAttr(i.launcher, 'aria-label', usage.label);
          if (i.launcher.getAttribute('title') === 'Options')
              restoreAttr(i.launcher, 'title', usage.title);
      }
      function hideUsage(i, control) {
          if (i.usage?.control === control &&
              control.style.getPropertyValue('visibility') === 'hidden' &&
              control.style.getPropertyPriority('visibility') === 'important')
              return;
          const previous = i.usage?.control === control ? i.usage : undefined;
          if (!previous && i.usage)
              restoreUsage(i);
          const style = control.getAttribute('style');
          const visibility = control.style.getPropertyValue('visibility');
          const priority = control.style.getPropertyPriority('visibility');
          const hadFocus = control.contains(doc.activeElement);
          // Visibility preserves the measured slot but removes the native control
          // from hit testing, keyboard order and the accessibility tree.
          control.style.setProperty('visibility', 'hidden', 'important');
          i.usage = {
              control, style, maskedStyle: control.getAttribute('style'), visibility, priority,
              label: previous ? previous.label : i.launcher.getAttribute('aria-label'),
              title: previous ? previous.title : i.launcher.getAttribute('title'),
          };
          i.launcher.setAttribute('aria-label', 'Options');
          i.launcher.setAttribute('title', 'Options');
          if (hadFocus)
              i.launcher.focus({ preventScroll: true });
      }
      function unmount(i) {
          clearPlacement(i);
          for (const key of nativeKeys)
              i.host.style.removeProperty(key);
          nativeDirty = true;
          lastNative = [];
          i.style?.remove();
          i.style = undefined;
      }
      function position(i, anchor) {
          const r = anchor.control.getBoundingClientRect(), c = view.getComputedStyle(anchor.control);
          const width = anchor.rail || anchor.usage ? r.width : Math.min(r.width, 36);
          const height = anchor.rail || anchor.usage ? r.height : Math.min(r.height, 36);
          set(i.host, '--aa-width', px(width));
          set(i.host, '--aa-height', px(height));
          set(i.host, '--aa-color', c.color);
          set(i.host, '--aa-radius', c.borderRadius);
          if (anchor.usage) {
              hideUsage(i, anchor.control);
              set(i.host, '--aa-launch-left', px(r.left));
              set(i.host, '--aa-launch-top', px(r.top));
          }
          else if (i.slot) {
              if (i.slot.style.width !== px(width))
                  i.slot.style.width = px(width);
              if (i.slot.style.height !== px(height))
                  i.slot.style.height = px(height);
              if (!visible(i.slot, view, true)) {
                  i.host.removeAttribute(FLAG);
                  return;
              }
              const slot = i.slot.getBoundingClientRect();
              set(i.host, '--aa-launch-left', px(slot.left));
              set(i.host, '--aa-launch-top', px(slot.top));
          }
          else {
              const { left, top } = anchor.point ?? positionNearOpener(view, anchor.control, width, height);
              set(i.host, '--aa-launch-left', px(left));
              set(i.host, '--aa-launch-top', px(top));
          }
          const placement = anchor.usage ? 'usage' : anchor.rail ? 'rail' : anchor.sidebar ? 'sidebar' : 'header';
          if (i.host.getAttribute(FLAG) !== placement)
              i.host.setAttribute(FLAG, placement);
          const b = i.launcher.getBoundingClientRect(), p = i.panel.getBoundingClientRect();
          const w = Math.min(p.width || 360, view.innerWidth - 16);
          const h = Math.min(p.height || 240, view.innerHeight - 16);
          const sidebar = anchor.sidebar ?? anchor.rail?.closest(SIDEBAR) ?? anchor.rail;
          const right = Math.max(b.right, sidebar?.getBoundingClientRect().right ?? b.right) + 8;
          const opposite = b.left - w - 8;
          const left = sidebar ? (right + w > view.innerWidth - 8 && opposite >= 8 ? opposite : right) : b.left;
          set(i.host, '--aa-left', px(clamp(left, 8, view.innerWidth - w - 8)));
          set(i.host, '--aa-top', px(sidebar
              ? clamp(b.top, 8, view.innerHeight - h - 8)
              : clamp(b.bottom + 8, 8, view.innerHeight - 52)));
      }
      function refresh() {
          frame = 0;
          if (!active)
              return;
          if (item && !item.host.isConnected) {
              unmount(item);
              item = undefined;
          }
          item ??= locateHost(doc);
          if (navigationDirty || threadHost !== item?.host) {
              navigationDirty = false;
              threadHost = item?.host;
              threadVisibility.update(!!item);
          }
          if (!item)
              return;
          if (!item.style) {
              const style = doc.createElement('style');
              style.id = STYLE;
              style.textContent = rules;
              item.root.append(style);
              item.style = style;
          }
          const existing = item.anchor;
          const anchor = locateUsage(doc, view, item.usage?.control) ?? locateRail(doc, view) ??
              locateSidebar(doc, view) ?? locateOpener(doc, view) ?? locateTitlebar(doc, view);
          syncNativeControls(item, anchor);
          if (anchor && existing?.control === anchor.control && existing.row === anchor.row && existing.line === anchor.line &&
              existing.usage === anchor.usage &&
              (!anchor.row || anchor.row.nextElementSibling === item.slot)) {
              position(item, anchor);
              return;
          }
          if (existing)
              clearPlacement(item);
          if (!anchor)
              return;
          const i = item;
          item.anchor = anchor;
          if (anchor.row) {
              // Keep the live launcher and panel in the page root, outside the rail's paint containment.
              const slot = doc.createElement('span');
              slot.setAttribute(LAUNCH_SLOT, '');
              slot.setAttribute('aria-hidden', 'true');
              slot.style.cssText = 'display:block;flex:none;align-self:center;pointer-events:none';
              i.slot = slot;
              anchor.row.after(slot);
              resize.observe(slot);
          }
          resize.observe(anchor.control);
          const sidebar = anchor.sidebar ?? anchor.rail?.closest(SIDEBAR) ?? anchor.rail;
          if (sidebar)
              resize.observe(sidebar);
          if (anchor.line && anchor.line !== sidebar)
              resize.observe(anchor.line);
          resize.observe(item.panel);
          position(item, anchor);
      }
      const schedule = () => {
          if (active && !frame)
              frame = view.requestAnimationFrame(refresh);
      };
      const scheduleNavigation = () => {
          navigationDirty = true;
          schedule();
      };
      const resize = new ResizeObserver(schedule);
      const controls = `${TITLE_BUTTON},${TITLE_BUTTON_FALLBACK},${PRIMARY_BUTTON},${TOOLBAR_BUTTON},${TOOLBAR_BUTTON_FALLBACK}`;
      const selectors = `${RAIL},${OPENER},${SIDEBAR},${SIDEBAR_TRIGGER},${TITLEBAR},${USAGE},${controls}`;
      const sidebarTree = `${SIDEBAR},${RAIL},${TITLEBAR}`;
      const changes = new MutationObserver(records => {
          for (const { target, addedNodes, removedNodes } of records) {
              if (target === doc.documentElement || target instanceof Element && target.closest(sidebarTree) ||
                  [...addedNodes, ...removedNodes].some(node => node instanceof Element &&
                      (node.matches(sidebarTree) || node.querySelector(sidebarTree)))) {
                  navigationDirty = true;
                  schedule();
                  break;
              }
          }
          if (records.some(({ target }) => target === doc.documentElement || target === doc.head ||
              lastNative.includes(target)))
              nativeDirty = true;
          if (records.some(({ type, target }) => type === 'childList' || target instanceof Element && target !== item?.host &&
              (target === doc.documentElement || target === item?.anchor?.control || lastNative.includes(target) ||
                  item?.anchor?.line?.contains(target) || target.matches(selectors) || target.querySelector(selectors))))
              schedule();
      });
      changes.observe(doc, { childList: true, subtree: true, attributes: true,
          attributeFilter: ['class', 'style', 'id', 'role', 'title', 'hidden', 'disabled', 'inert', 'aria-hidden', 'aria-label',
              'aria-expanded', 'aria-disabled', 'aria-controls', 'aria-haspopup', 'data-state', 'data-theme', 'data-testid',
              'data-app-navigation-rail', 'data-app-shell-sidebar-trigger', 'data-app-shell-titlebar', 'data-thread-summary-panel-toggle',
              'href', 'aria-current', 'aria-selected', 'data-sidebar-destination', 'data-slate-sidebar-peek-product-mode',
              'data-selected', 'data-interactive-row-link', 'data-app-action-sidebar-thread-row'] });
      view.addEventListener('resize', scheduleNavigation, { passive: true });
      view.addEventListener('popstate', scheduleNavigation);
      view.navigation?.addEventListener('currententrychange', scheduleNavigation);
      view.addEventListener('scroll', schedule, { capture: true, passive: true });
      doc.addEventListener('transitionend', schedule);
      refresh();
      return () => {
          active = false;
          if (frame)
              view.cancelAnimationFrame(frame);
          changes.disconnect();
          resize.disconnect();
          view.removeEventListener('resize', scheduleNavigation);
          view.removeEventListener('popstate', scheduleNavigation);
          view.navigation?.removeEventListener('currententrychange', scheduleNavigation);
          threadVisibility.close();
          view.removeEventListener('scroll', schedule, true);
          doc.removeEventListener('transitionend', schedule);
          if (item)
              unmount(item);
      };
  }
  // Static appearance feature only. It does not expose a Bridge command or a
  // general userscript entry point on this protected origin.
  if (location.origin === 'https://chatgpt.com' && window === window.top) {
      installAdvancedActionsAppearance();
  }
})();
