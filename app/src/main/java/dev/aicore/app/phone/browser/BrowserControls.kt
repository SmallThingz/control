package dev.aicore.app.phone.browser

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.UUID

/** Fixed, main-document form operations. Existing field values never leave the WebView. */
internal class BrowserControls(
    private val readyPage: () -> WebView?,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val channel = UUID.randomUUID().toString()
    private var generation = 0L
    private var current: BrowserControlPage? = null
    private var cancel: (() -> Unit)? = null
    private var inputDispatched = false

    fun invalidate(): Boolean {
        val unobservedInput = inputDispatched
        generation++
        current = null
        cancel?.invoke()
        inputDispatched = false
        return unobservedInput
    }

    fun snapshot(admitted: () -> Boolean, done: (String, JSONObject?) -> Unit) {
        if (!admitted()) { done("unavailable", null); return }
        invalidate()
        val web = readyPage()
        val url = web?.url
        val origin = url?.let(BrowserAddress::httpsOrigin)
        if (web == null || url == null || origin == null) { done("unavailable", null); return }
        val at = generation
        val token = UUID.randomUUID().toString()
        fun current() = admitted() && generation == at && readyPage() === web && web.url == url
        evaluate(web, token, null, null) { raw ->
            val page = parseBrowserControls(raw, url, origin, token)
            if (page == null || !current()) {
                done("unavailable", null)
                return@evaluate
            }
            dispatchAdmittedBrowserAction<String>(
                admitted = ::current,
                read = { complete -> evaluate(web, token, "check", null, complete) },
                valid = { it == "\"ready\"" },
                unavailable = { done("unavailable", null) },
            ) {
                this.current = page
                done("completed", page.json())
            }
        }
    }

    fun act(action: String, ref: String, text: String?, admitted: () -> Boolean,
        tryDispatchInput: () -> Boolean, done: (String) -> Unit) {
        val page = current
        val item = page?.items?.singleOrNull { it.ref == ref && action in it.actions }
        val web = readyPage()
        if (page == null || item == null || web == null || web.url != page.url || !admitted() || cancel != null ||
            (action == "browser_fill") != (text != null)) { done("unavailable"); return }
        current = null
        val at = generation
        dispatchAdmittedBrowserAction<String>(
            admitted = { admitted() && generation == at && readyPage() === web && web.url == page.url },
            read = { complete -> evaluate(web, page.token, "check", null, complete) },
            valid = { it == "\"ready\"" },
            unavailable = { done("unavailable") },
        ) {
            // Enqueuing the renderer operation is dispatch; losing its reply leaves the effect unknown.
            if (!tryDispatchInput()) { done("unavailable"); return@dispatchAdmittedBrowserAction }
            inputDispatched = true
            evaluate(web, page.token, "$action:${item.index}", text) { raw ->
                inputDispatched = false
                val outcome = runCatching { JSONTokener(raw.orEmpty()).nextValue() as? String }.getOrNull()
                done(outcome?.takeIf { it in setOf("completed", "unavailable", "unknown") } ?: "unknown")
            }
        }
    }

    private fun evaluate(web: WebView, token: String, op: String?, text: String?, done: (String?) -> Unit) {
        var finished = false
        val timeout = Runnable { cancel?.invoke() }
        fun finish(value: String?) {
            if (finished) return
            finished = true
            handler.removeCallbacks(timeout)
            cancel = null
            done(value)
        }
        cancel = { finish(null) }
        handler.postDelayed(timeout, 3000)
        web.evaluateJavascript("($CONTROL_SCRIPT)(${JSONObject.quote(channel)},${JSONObject.quote(token)},${op?.let(JSONObject::quote) ?: "null"},${text?.let(JSONObject::quote) ?: "null"})") {
            finish(it)
        }
    }
}

internal data class BrowserControlItem(val ref: String, val index: Int, val label: String, val actions: Set<String>)
internal data class BrowserControlPage(val url: String, val origin: String, val token: String, val items: List<BrowserControlItem>) {
    fun json(): JSONObject = JSONObject().put("origin", origin).put("items", JSONArray().also { array ->
        items.forEach { array.put(JSONObject().put("ref", it.ref).put("label", it.label).put("actions", JSONArray(it.actions.toList()))) }
    })
}

private val unsafeControlLabel = Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]")

internal fun parseBrowserControls(raw: String?, url: String, origin: String, token: String): BrowserControlPage? {
    return runCatching {
    if (raw == null || raw.length > 16000) return null
    val page = JSONObject(raw)
    if (page.optString("location") != url || page.optString("origin") != origin) return null
    val items = page.getJSONArray("items")
    if (items.length() > 12) return null
    val parsed = (0 until items.length()).map { index ->
        val item = items.getJSONObject(index)
        if (item.getInt("index") != index) return null
        val label = item.getString("label")
        if (label.isBlank() || label.codePointCount(0, label.length) > 100 || unsafeControlLabel.containsMatchIn(label)) return null
        val actions = item.getJSONArray("actions")
        val listed = (0 until actions.length()).map(actions::getString)
        if (listed.isEmpty() || listed.toSet().size != listed.size || listed.any { it !in setOf("browser_click", "browser_fill", "browser_enter") }) return null
        BrowserControlItem(UUID.randomUUID().toString(), index, label, listed.toSet())
    }
    if (parsed.map { it.label }.toSet().size != parsed.size) return null
    BrowserControlPage(url, origin, token, parsed)
    }.getOrNull()
}

// Values are compared privately in the document for stale-input detection, never returned.
// Only a fixed selector set and fixed operations are supported; callers cannot supply script.
private const val CONTROL_SCRIPT = """
function(channel, token, op, text) {
    const key = '__rcControls_' + channel;
    if (!Object.prototype.hasOwnProperty.call(window, key)) {
        const controller = (() => {
            let state = null;
            return function(token, op, text) {

    const fillInputTypes = ['text','search','email','url','tel','number'];
    const implicitBlockingTypes = [...fillInputTypes,'password','date','month','week','time','datetime-local'];
    let implicitForms = null;

    function visible(el) {
        if (!el || !el.isConnected || el.closest('[hidden],[inert],[aria-hidden=true]')) return false;
        const r = el.getBoundingClientRect();
        if (r.width <= 0 || r.height <= 0) return false;
        for (let parent = el; parent; parent = parent.parentElement) {
            const s = getComputedStyle(parent);
            if (s.visibility !== 'visible' || s.opacity === '0' || s.pointerEvents === 'none') return false;
        }
        const x = Math.max(0, r.left), y = Math.max(0, r.top);
        const right = Math.min(innerWidth, r.right), bottom = Math.min(innerHeight, r.bottom);
        return right > x && bottom > y && el.contains(document.elementFromPoint((x + right) / 2, (y + bottom) / 2));
    }
    function sensitive(el) {
        const type = (el.type || '').toLowerCase(), ac = (el.autocomplete || '').toLowerCase();
        return type === 'password' || /(^|\s)(username|webauthn|one-time-code|cc-[^\s]+|current-password|new-password)(\s|$)/.test(ac);
    }
    function safeWindow() {
        const fields = document.querySelectorAll('input,textarea');
        return fields.length <= 1024 && !Array.from(fields).some(el => visible(el) && sensitive(el));
    }
    function implicitSubmission(form) {
        if (!form) return null;
        if (!implicitForms) {
            implicitForms = new Map();
            // The default button is the first in document order, including controls with a form attribute.
            for (const el of document.querySelectorAll('input,button')) {
                const owner = el.form;
                if (!owner) continue;
                const options = implicitForms.get(owner) || {submitter:null, blockers:0};
                if (!options.submitter && (el.type === 'submit' || el.type === 'image')) options.submitter = el;
                if (el.tagName === 'INPUT' && implicitBlockingTypes.includes(el.type)) options.blockers++;
                implicitForms.set(owner, options);
            }
        }
        const options = implicitForms.get(form);
        if (!options) return null;
        const submitter = options.submitter;
        if (submitter) return submitter.matches(':disabled') ? null : () => submitter.click();
        const requestSubmit = HTMLFormElement.prototype.requestSubmit;
        return options.blockers <= 1 && typeof requestSubmit === 'function' ? () => requestSubmit.call(form) : null;
    }
    function describe(el) {
        if (!visible(el) || el.disabled || el.readOnly || el.matches(':disabled,[aria-disabled=true],[aria-readonly=true]') || el.isContentEditable || sensitive(el)) return null;
        const tag = el.tagName.toLowerCase(), type = (el.type || '').toLowerCase();
        const fill = tag === 'textarea' || tag === 'input' && fillInputTypes.includes(type);
        const button = tag === 'button' || tag === 'input' && ['button','submit'].includes(type) || el.getAttribute('role') === 'button';
        if (!fill && !button) return null;
        if (button && (type === 'reset' || el.querySelector('input,textarea,[contenteditable]'))) return null;
        const label = (el.getAttribute('aria-label') || (fill ? Array.from(el.labels || []).map(x => x.innerText).join(' ') || el.getAttribute('placeholder') : el.innerText || el.getAttribute('value')) || '').replace(/[\s\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/gu, ' ').trim();
        if (!label || Array.from(label).length > 100) return null;
        const actions = [];
        if (button) actions.push('browser_click');
        if (fill) actions.push('browser_fill');
        if (fill && tag === 'input' && implicitSubmission(el.form)) actions.push('browser_enter');
        return {label, actions};
    }
    if (location.protocol !== 'https:' || !safeWindow()) return op === null ? null : 'unavailable';
    if (op === null) {
        const old = state; if (old && old.dispose) old.dispose();
        const nodes = [], items = [], labels = new Map(), candidates = [];
        for (const el of Array.from(document.querySelectorAll('input,textarea,button,[role=button]')).slice(0, 1024)) {
            const d = describe(el); if (!d) continue;
            labels.set(d.label, (labels.get(d.label) || 0) + 1); candidates.push({el, d});
        }
        for (const {el, d} of candidates) {
            if (labels.get(d.label) !== 1) continue;
            const index = nodes.length;
            nodes.push({el, descriptor: JSON.stringify(d), value: 'value' in el ? el.value : null});
            items.push({index, label:d.label, actions:d.actions}); if (items.length === 12) break;
        }
        const next = {token, url:location.href, born:performance.now(), invalid:false, nodes};
        const changed = () => { next.invalid = true; };
        const observer = new MutationObserver(changed); observer.observe(document.documentElement, {subtree:true, childList:true, attributes:true, characterData:true});
        document.addEventListener('input', changed, true); document.addEventListener('change', changed, true);
        next.dispose = () => { observer.disconnect(); document.removeEventListener('input', changed, true); document.removeEventListener('change', changed, true); };
        state = next;
        return {location:location.href, origin:location.origin, items};
    }
    if (!state || state.token !== token || state.invalid || state.url !== location.href || performance.now() - state.born > 120000) return 'unavailable';
    function unchanged(entry) {
        return entry && JSON.stringify(describe(entry.el)) === entry.descriptor && (!('value' in entry.el) || entry.el.value === entry.value);
    }
    if (!state.nodes.every(unchanged)) return 'unavailable';
    if (op === 'check') return 'ready';
    const parts = op.split(':'), entry = state.nodes[Number(parts[1])], action = parts[0];
    if (!unchanged(entry) || !JSON.parse(entry.descriptor).actions.includes(action)) return 'unavailable';
    state.invalid = true; state.dispose(); state = null;
    try {
        const el = entry.el;
        if (action === 'browser_fill') {
            if (typeof text !== 'string' || Array.from(text).length > 4096 || /[\u0000-\u0008\u000b-\u001f\u007f]/.test(text) || el.tagName !== 'TEXTAREA' && /[\r\n]/.test(text)) return 'unavailable';
            const isTextarea = el.tagName === 'TEXTAREA';
            const prototype = isTextarea ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
            const {get, set} = Object.getOwnPropertyDescriptor(prototype, 'value');
            // Check the browser's value sanitizer without clearing or rewriting the live control.
            const probe = document.createElement(isTextarea ? 'textarea' : 'input');
            if (!isTextarea) {
                probe.type = el.type;
                probe.multiple = el.multiple;
            }
            set.call(probe, text);
            if (get.call(probe) !== text) return 'unavailable';
            set.call(el, text);
            if (el.value !== text) return 'unknown';
            el.dispatchEvent(new InputEvent('input', {bubbles:true, composed:true, inputType:'insertReplacementText', data:text}));
            el.dispatchEvent(new Event('change', {bubbles:true}));
            return el.isConnected && !sensitive(el) && el.value === text ? 'completed' : 'unknown';
        } else if (action === 'browser_click') el.click();
        else if (action === 'browser_enter') {
            const submit = implicitSubmission(el.form);
            if (!submit) return 'unavailable';
            submit();
        } else return 'unavailable';
        return 'completed';
    } catch (_) { return 'unknown'; }

            };
        })();
        Object.defineProperty(window, key, {value:controller, writable:false, configurable:false});
    }
    return window[key](token, op, text);
}
"""
