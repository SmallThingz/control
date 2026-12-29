package dev.aicore.app.phone.browser

import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.widget.LinearLayout
import dev.aicore.app.phone.PhoneStyle
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.WeakHashMap
import dev.aicore.app.phone.newIdleSerialWorker
import dev.aicore.app.phone.phoneActionUnlocked

/** All access is serialized. Keys and virtual file paths never become filesystem paths. */
internal class ScriptRows(private val rows: JSONObject, private val save: (String) -> Boolean) {
    fun request(a: JSONObject): JSONObject {
        val op = a.getString("op")
        val out = JSONObject()
        val limit = 4 * 1024 * 1024
        if (op == "usage") return out.put("entries", rows.length()).put("maxEntries", JSONObject.NULL)
            .put("bytes", rows.keys().asSequence().sumOf { rows.getJSONObject(it).getInt("bytes") }).put("maxBytes", limit)
        val area = a.getString("area")
        require(area in setOf("kv","files","indexedDB"))
        val bucket = a.optString("collection", "")
        require(area == "indexedDB" || !a.has("collection"))
        if (op == "list") {
            val n = a.optInt("limit", 25).coerceAtMost(256)
            require(n > 0)
            val cursor = if (a.has("cursor")) JSONArray(a.getString("cursor")) else null
            val list = rows.keys().asSequence().filter { k ->
                val parts = JSONArray(k)
                parts.getString(0) == area && (bucket.isEmpty() || parts.getString(1) == bucket)
            }.map { rows.getJSONObject(it) }
            val order = compareBy<JSONObject>({ it.optString("collection", "") }, { it.getString("key") })
            val after = cursor?.let { JSONObject().put("collection", it.getString(0)).put("key", it.getString(1)) }
            val found = list.filter { after == null || order.compare(it, after) > 0 }.sortedWith(order).take(n + 1).toList()
            val items = found.take(n).map { row ->
                JSONObject().apply {
                    row.keys().forEach { key -> if (key != "value") put(key, row.get(key)) }
                }
            }
            val next = if (found.size > n) items.last().let {
                JSONArray().put(it.optString("collection", "")).put(it.getString("key")).toString()
            } else JSONObject.NULL
            return out.put("items", JSONArray(items)).put("nextCursor", next)
        }
        val key = a.getString("key")
        val pk = JSONArray().put(area).put(bucket).put(key).toString()
        when (op) {
            "get" -> return out.put("found", rows.has(pk)).put("item", rows.optJSONObject(pk))
            "delete" -> out.put("deleted", rows.remove(pk) != null)
            "put" -> {
                val value = a.getString("value")
                val encoding = a.optString("encoding","utf8")
                val bytes = if (area == "files" && encoding == "base64")
                    java.util.Base64.getDecoder().decode(value).size else value.toByteArray().size
                val item = JSONObject().put("key",key).put("bytes",bytes).put("updatedAt",System.currentTimeMillis())
                if (area == "files") item.put("encoding",encoding)
                if (area == "indexedDB") item.put("collection",bucket)
                out.put("item",item)
                rows.put(pk,JSONObject(item.toString()).put("value",value))
            }
            else -> error("Unsupported operation")
        }
        val data = rows.toString()
        require(data.toByteArray().size <= limit && save(data))
        return out
    }
}

/** Main-thread-only ownership for a non-reusable WebView renderer. */
internal class UserscriptRendererRetirement {
    var retired = false
        private set
    private var destroyed = false

    fun retire(): Boolean {
        if (retired) return false
        retired = true
        return true
    }

    // A crash can precede a queued detach disposal. Whichever reaches
    // destruction first owns it; the other must never touch the WebView.
    fun claimDestroy(): Boolean {
        if (!retired || destroyed) return false
        destroyed = true
        return true
    }
}

internal class BrowserUserscripts(private val context: Context, private val style: PhoneStyle, private val anchor: View) {
    private val scripts = context.getSharedPreferences("browser-userscripts", Context.MODE_PRIVATE)
    private val data = context.getSharedPreferences("browser-userscript-data", Context.MODE_PRIVATE)
    private val runtime by lazy { context.assets.open("userscripts.js").bufferedReader().use { it.readText() } }
    private data class Subscription(val owner: String, val revision: Any)
    private val listeners = WeakHashMap<JavaScriptReplyProxy, Subscription>()
    private val main = Handler(Looper.getMainLooper())
    private val supported get() = WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD)
    private val repository = ScriptRepository(context)
    private val prefs = repository.preferences
    private fun entries(): Map<String, JSONObject> {
        val local = scripts.all.mapValues { JSONObject(it.value as String) }
        val synced = runCatching { repository.entries() }.getOrElse {
            android.util.Log.e("ControlScripts", "Cannot read synced userscripts", it)
            emptyMap()
        }
        // A mobile-authored UUID script keeps its code and private storage
        // owner. If the desktop has the same canonical script identity,
        // retain both sources but never run the mirrored copy a second time.
        if (!centeralStore.selected) return local + synced
        val localCanonical = local.values.mapNotNull {
            runCatching { ExtensionManager.localCanonicalId(it) }.getOrNull()
        }.toSet()
        val manager=ExtensionManager(context)
        val effectiveLocal=local.mapValues { (id,script) -> manager.localSyncView(id,script,synced) }
        return effectiveLocal + synced.filterKeys { it !in localCanonical }
    }
    // Each proxy addresses one isolated world in one frame. Never fall back to
    // evaluateJavascript or look for a matching script on another tab.
    private class LiveScript(
        val origin: String,
        val reply: JavaScriptReplyProxy,
        val current: () -> Boolean,
    ) {
        val documentId = java.util.UUID.randomUUID().toString()
        val pending = mutableMapOf<String, (JSONObject?) -> Unit>()
    }
    private val running = WeakHashMap<WebView, MutableMap<String, LiveScript>>()

    fun navigationStarted(web: WebView) {
        running.remove(web)
    }

    fun runningScripts(web: WebView, origin: String): Set<String> = buildSet {
        running[web]?.forEach { (id, script) ->
            if (script.origin == origin && script.current()) add(id)
        }
    }

    private fun liveEvent(web: WebView, id: String, origin: String, reply: JavaScriptReplyProxy,
                          text: String, current: () -> Boolean) {
        if (text.length > 65536) return
        val event = runCatching { JSONObject(text) }.getOrNull() ?: return
        val active = running[web]?.get(id)
        if (event.opt("running") == true) {
            if (active?.reply !== reply) running.getOrPut(web) { mutableMapOf() }[id] = LiveScript(origin, reply, current)
        } else if (active != null && active.reply === reply && active.origin == origin) {
            if (event.opt("running") == false) running[web]?.remove(id)
            else active.pending.remove(event.optString("token"))?.invoke(event)
        }
    }

    fun sendLive(web: WebView, origin: String, request: JSONObject, stillCurrent: () -> Boolean,
                 done: (JSONArray?, String?) -> Unit) {
        val id = request.optString("id")
        val active = running[web]?.get(id)
        if (active == null || active.origin != origin || !stillCurrent() || !active.current())
            return done(null, "Refresh the website to load this script.")
        val frame = request.opt("frameId")
        if ((frame != null && frame !== JSONObject.NULL && frame != 0) ||
            (request.has("documentId") && (frame === JSONObject.NULL || request.opt("documentId") != active.documentId)))
            return done(null, "The requested frame is unavailable.")
        val message = request.opt("message") ?: JSONObject.NULL
        if (JSONArray().put(message).toString().length > 16386) return done(null, "Message too large.")
        if (active.pending.size >= 16) return done(null, "Too many pending messages.")
        val token = java.util.UUID.randomUUID().toString()
        val timeout = Runnable { active.pending.remove(token)?.invoke(null) }
        active.pending[token] = { response ->
            main.removeCallbacks(timeout)
            if (!stillCurrent() || running[web]?.get(id) !== active || !active.current()) {
                done(null, "The current website changed.")
            } else {
                val result = JSONObject().put("frameId", 0).put("documentId", active.documentId)
                if (response != null && response.has("value") &&
                    JSONArray().put(response.get("value")).toString().length <= 16386) {
                    result.put("ok", true).put("value", response.get("value"))
                } else result.put("ok", false).put("error", "Live handler unavailable. Refresh the page if needed.")
                done(JSONArray().put(result), null)
            }
        }
        main.postDelayed(timeout, 5000L)
        runCatching {
            active.reply.postMessage(JSONObject().put("token", token).put("message", message).toString())
        }.onFailure { timeout.run() }
    }

    fun install(web: WebView) {
        if (!supported || !prefs.getBoolean("autoRun", true)) return
        val manager = ExtensionManager(context)
        for ((id, script) in entries()) {
            val overrides = manager.overrides(id,script)
            val mappedPortable=script.optString("centeralPortableId").takeIf(String::isNotEmpty)
            val centralDigest=script.optString("centeralDefinitionDigest").takeIf(String::isNotEmpty)
            if (script.has("centeralDefinitionDigest") && !centeralStore.approved(id,centralDigest)) continue
            val enabled = prefs.getBoolean(id, script.getBoolean("enabled"))
            if (!enabled && overrides.keys().asSequence().none { overrides.optJSONObject(it)?.optBoolean("enabled") == true }) continue
            val origin = script.getString("origin")
            val sites = script.optJSONArray("origins") ?: JSONArray().put(origin)
            val scopes = List(sites.length()) { sites.getString(it) }
            val frames = script.optBoolean("allFrames")
            val source = if (script.has("factory")) script.getString("factory") else """
                (api, preflight) => {
                    if (preflight) return;
                    ${script.getString("source")}
                    return {load:typeof load==='function'?load:null, unload:typeof unload==='function'?unload:()=>{},
                        canUnload:typeof canUnload==='function'?canUnload:undefined};
                }
            """.trimIndent()
            val digest = MessageDigest.getInstance("SHA-256").digest(source.toByteArray()).joinToString("") { "%02x".format(it) }
            val def = JSONObject().put("id",id).put("sha256",digest)
                .put("assets",script.getJSONObject("assets")).put("runAt",script.getString("runAt"))
            val code = """
                (makeFactory => {
                if (!$frames && window !== top) return;
                $runtime
                if (!${sites}.some(site=>webViewSiteMatches(site,location.origin))) return;
                const overrides=JSON.parse(${JSONObject.quote(overrides.toString())});
                const site=overrides[location.origin];
                if (!(site?.enabled ?? $enabled)) return;
                const def=JSON.parse(${JSONObject.quote(def.toString())});
                def.origin=location.origin;
                const settings=site?.settings ?? overrides.sharedSettings;
                if (typeof settings==='string') def.assets['ui/settings.json']=settings;
                webViewUserscript(def,makeFactory(),globalThis.controlStorage,window===top);
                })(() => ($source));
            """.trimIndent()
            val world = WebViewCompat.getExecutionWorld(web, "control-$id")
            val allowed = if (scopes.any { it == "all-websites" || '*' in it }) setOf("*") else scopes.toSet()
            val synced = script.has("factory")
            val expected = if (synced) null else (scripts.getString(id,null) ?: continue)
            WebViewCompat.addWebMessageListener(web,"controlStorage",allowed,world) { view, msg, site, top, reply ->
                val actual = site.toString().trimEnd('/')
                fun current(): Boolean {
                    val default = prefs.getBoolean(id, script.getBoolean("enabled"))
                    val saved = manager.overrides(id,script)
                    val override = saved.optJSONObject(actual)
                    return (!script.has("centeralDefinitionDigest") || centeralStore.approved(id,centralDigest)) &&
                        prefs.getBoolean("autoRun", true) && (override?.optBoolean("enabled", default) ?: default) &&
                        override?.opt("settings") == overrides.optJSONObject(actual)?.opt("settings") &&
                        saved.opt("sharedSettings") == overrides.opt("sharedSettings") &&
                        if (synced) repository.isCurrent(id,script) else scripts.getString(id,null) == expected &&
                            (mappedPortable==null || repository.entries()[mappedPortable]?.optJSONObject("centeralResolvedSettings")?.toString()==
                                script.optJSONObject("centeralResolvedSettings")?.toString())
                }
                if ((frames || top) && current()) {
                    val scope = scopes.firstOrNull { ScriptRepository.matches(it,actual) } ?: return@addWebMessageListener
                    val owner = script.optJSONObject("storageIds")?.getString(scope) ?: id
                    val subscription = Subscription(owner, expected ?: script)
                    val text = msg.data ?: return@addWebMessageListener
                    if (text.startsWith("live:")) {
                        if (top) liveEvent(view, id, actual, reply, text.substring(5), ::current)
                        return@addWebMessageListener
                    }
                    if (text.length > 6_000_000) return@addWebMessageListener
                    listeners[reply] = subscription
                    worker.execute {
                        if (!current()) return@execute
                        val response = JSONObject()
                        var changed = false
                        try {
                            val input = JSONObject(text)
                            response.put("id",input.getLong("id"))
                            val args = input.getJSONObject("args")
                            val store = ScriptRows(JSONObject(data.getString(owner,"{}")!!)) {
                                current() && data.edit().putString(owner,it).commit()
                            }
                            response.put("value",store.request(args))
                            changed = args.getString("op") == "put" || response.getJSONObject("value").optBoolean("deleted")
                        } catch (_: Exception) {
                            response.put("error",JSONObject().put("code","invalid_request").put("message","Invalid storage request or quota exceeded"))
                        }
                        main.post {
                            if (!current()) return@post
                            runCatching { reply.postMessage(response.toString()) }
                            if (changed) listeners.filterValues { it == subscription }.keys.forEach {
                                runCatching { it.postMessage("""{"changed":true}""") }
                            }
                        }
                    }
                }
            }
            val event = if (script.getString("runAt") == "document_start") WebViewCompat.INJECTION_EVENT_DOCUMENT_START
                else WebViewCompat.INJECTION_EVENT_DOCUMENT_END
            WebViewCompat.addJavaScriptOnEvent(web,code,event,allowed,world)
        }
    }

    private fun field(value: String? = null) = style.input().apply {
        setSingleLine()
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        filterTouchesWhenObscured = true
        setText(value.orEmpty())
    }

    class SiteSession(val page: WebView, val origin: String, val current: () -> Boolean,
        val openManager: (JSONObject) -> Unit, val reload: () -> Unit)

    fun managerView(origin: String?, refresh: () -> Unit, onRendererLost: () -> Unit): WebView =
        extensionView(origin, null, null, refresh, onRendererLost)

    /** Only bundled files may execute in the manager. Never attach this bridge to a browsing tab. */
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    fun extensionView(origin: String?, site: SiteSession?, selection: JSONObject?, refresh: () -> Unit,
        onRendererLost: () -> Unit): WebView {
        val web = WebView(context)
        val lifetime = UserscriptRendererRetirement()
        var dirty = false
        lateinit var detachListener: View.OnAttachStateChangeListener
        fun retire(): Boolean {
            if (!lifetime.retire()) return false
            web.removeOnAttachStateChangeListener(detachListener)
            return true
        }
        fun dispose() {
            if (!lifetime.claimDestroy()) return
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
        fun refreshDirty() {
            if (dirty) {
                dirty = false
                if (anchor.isAttachedToWindow) refresh()
            }
        }
        detachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                if (!retire()) return
                main.post {
                    dispose()
                    refreshDirty()
                }
            }
        }
        web.addOnAttachStateChangeListener(detachListener)
        val backend = ExtensionManager(context)
        val entry = if (site == null) "manager.html" else "site.html"
        val address = android.net.Uri.parse("https://control.invalid/$entry").buildUpon()
            .appendQueryParameter("view", "scripts")
            .appendQueryParameter("theme", if (style.dark) "dark" else "light").apply {
                if (origin != null) appendQueryParameter("origin", origin)
                if (selection != null) {
                    if (!selection.isNull("id")) appendQueryParameter("script_id", selection.getString("id"))
                    if (!selection.isNull("file")) appendQueryParameter("file", selection.getString("file"))
                }
            }.build()
        smallthingz.ui.reverb.ReverbEmbeddedPage.prepare(web, style.reverbTheme)
        web.settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            javaScriptEnabled = true
            domStorageEnabled = true
            blockNetworkLoads = true
            cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        }
        web.webViewClient = object : android.webkit.WebViewClient() {
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view !== web) return false
                // Android requires the dead view to be removed and destroyed.
                // Retire message admission synchronously, including when no
                // bridge feature or a detached view has pending disposal.
                val wasActive = retire()
                dispose()
                if (wasActive) onRendererLost()
                refreshDirty()
                return true
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest) =
                request.isForMainFrame || site == null ||
                    request.url.toString() != "https://control.invalid/userscript-ui-sandbox.html"
            override fun shouldInterceptRequest(view: WebView, request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse {
                val uri = request.url
                val path = uri.path.orEmpty().removePrefix("/")
                fun blocked() = android.webkit.WebResourceResponse("text/plain", "UTF-8", 403, "Blocked",
                    emptyMap(), java.io.ByteArrayInputStream(byteArrayOf()))
                if (uri.scheme != "https" || uri.authority != "control.invalid" || request.method != "GET" ||
                    path.split('/').any { it.isBlank() || it == ".." || it == "." } ||
                    (request.isForMainFrame && uri != address)) return blocked()
                val stream = try { context.assets.open("extension-manager/$path") }
                    catch (_: java.io.IOException) { return blocked() }
                val type = when (path.substringAfterLast('.')) {
                    "js", "mjs" -> "text/javascript"
                    "html" -> "text/html"
                    "css" -> "text/css"
                    "svg" -> "image/svg+xml"
                    "woff2" -> "font/woff2"
                    "png" -> "image/png"
                    else -> "application/octet-stream"
                }
                // Only the opaque package frame can execute package code.
                val sandbox = path == "userscript-ui-sandbox.html"
                val frames = if (site != null) "https://control.invalid/userscript-ui-sandbox.html" else "'none'"
                return android.webkit.WebResourceResponse(type, "UTF-8", 200, "OK", mapOf(
                    "Content-Security-Policy" to if (sandbox)
                        "sandbox allow-scripts allow-forms; default-src 'none'; script-src https://control.invalid/userscript-ui-sandbox.js 'unsafe-eval'; style-src 'unsafe-inline'; img-src data: blob:; base-uri 'none'; form-action 'none'"
                    else "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data:; connect-src 'none'; object-src 'none'; frame-src $frames; base-uri 'none'; form-action 'none'",
                    "Cache-Control" to "no-store"
                ), stream)
            }
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            web.loadDataWithBaseURL(address.toString(),
                smallthingz.ui.reverb.ReverbEmbeddedPage.notice(style.dark, "Update Android System WebView to manage userscripts."),
                "text/html", "UTF-8", null)
            return web
        }
        WebViewCompat.addWebMessageListener(web, "controlAndroid", setOf("https://control.invalid")) { _, msg, _, top, reply ->
            val raw = msg.data ?: return@addWebMessageListener
            if (!top || lifetime.retired || raw.length > 6000000) return@addWebMessageListener
            val request = runCatching { JSONObject(raw) }.getOrNull() ?: return@addWebMessageListener
            val method = request.optString("method")
            val params = request.optJSONObject("params") ?: JSONObject()
            val response = JSONObject().put("id", request.opt("id"))
            fun active() = !lifetime.retired && (site == null || site.current())
            fun respond() {
                if (!lifetime.retired) runCatching { reply.postMessage(response.toString()) }
            }
            if (!active()) {
                response.put("error", "Page changed")
                respond()
                return@addWebMessageListener
            }
            if (site != null && method == "openManager") {
                response.put("result", JSONObject())
                respond()
                site.openManager(params)
                return@addWebMessageListener
            }
            val running = if (site == null) emptySet() else runningScripts(site.page, site.origin)
            val ui = if (method == "siteUI") params.optString("op") else ""
            worker.execute {
                var changed = false
                try {
                    val result = if (site == null) backend.request(method, params)
                        else backend.siteRequest(method, params, site.origin, running)
                    response.put("result", result)
                    changed = method in setOf("setEnabled", "setAutoRun", "save", "delete", "sync", "siteEnable") ||
                        ui == "save"
                } catch (e: Exception) {
                    response.put("error", e.message ?: "Manager request failed")
                }
                main.post {
                    if (changed) {
                        if (lifetime.retired && anchor.isAttachedToWindow) refresh() else dirty = true
                        if (method in setOf("setEnabled", "setAutoRun", "save") || ui == "save")
                            (context as? dev.aicore.app.phone.PhoneActivity)?.requestCenteralScriptRefresh()
                    }
                    if (!active()) {
                        response.put("error", "Page changed")
                        respond()
                    } else if (site != null && ui == "message" && !response.has("error")) {
                        sendLive(site.page, site.origin, params, ::active) { value, error ->
                            if (error != null) response.put("error", error)
                            else response.put("result", JSONObject().put("value", value))
                            respond()
                        }
                    } else {
                        respond()
                        if (site != null && !response.has("error") && (method == "siteReload" || ui == "reload")) {
                            dirty = false
                            site.reload()
                        }
                    }
                }
            }
        }
        web.loadUrl(address.toString())
        return web
    }

    private fun repositoryField(key: String) = field().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        textDirection = View.TEXT_DIRECTION_LTR
        val saved = prefs.getString(key, null).orEmpty()
        setText(if (saved.matches(Regex("[-a-zA-Z0-9]+/[a-zA-Z0-9_.-]+"))) "https://github.com/$saved" else saved)
        setSelection(0)
    }

    private val automatic by lazy { ScriptAutoSync(context.applicationContext) }
    private val centeralStore by lazy { CenteralScriptSyncStore(context.applicationContext) }
    private val centeralSync by lazy { CenteralScriptSync(context.applicationContext) }
    private var centeralStatus: String? = null
    private var centeralBusy = false
    private var centeralConflictCount = 0
    private val foregroundCenteral=CenteralForegroundRefresh({task,delay->main.postDelayed(task,delay)},{main.removeCallbacks(it)})
    private var syncing = false
    private var updateSync: (() -> Unit)? = null

    fun ensureCenteralForeground(refresh: () -> Unit, admitted: ()->Boolean) {
        foregroundCenteral.resume(
            { admitted() && centeralStore.enabled && CenteralPortableClient.available(context) },
            { refreshCenteral(refresh) },
        )
    }

    fun onPause() = foregroundCenteral.pause()

    fun localCenteralEdit(refresh: ()->Unit) = refreshCenteral(refresh)

    fun onResume(refresh: () -> Unit, admitted: ()->Boolean) {
        if(centeralStore.prepareMigration(automatic.active)) centeralStatus="GitHub paused. Enable Centeral to sync."
        ensureCenteralForeground(refresh,admitted)
        if (centeralStore.selected) {
            if (centeralStore.enabled) refreshCenteral(refresh)
            return
        }
        if (syncing || !automatic.active) return
        worker.execute {
            val changed = runCatching { automatic.refresh() }.getOrElse {
                android.util.Log.w("ControlScripts", "Automatic sync failed: ${it.javaClass.simpleName}")
                false
            }
            if (changed) main.post { if (anchor.isAttachedToWindow) refresh() }
        }
    }

    fun centeralPermissionResult(granted: Boolean, refresh: () -> Unit) {
        foregroundCenteral.reconcile()
        if (!centeralStore.enabled) return
        if (granted) refreshCenteral(refresh)
        else { centeralStatus = "Centeral permission required"; updateSync?.invoke() }
    }

    private fun currentCenteralWork(ticket: Long): Boolean =
        foregroundCenteral.current(ticket) && centeralStore.enabled &&
            context.applicationContext.phoneActionUnlocked() &&
            CenteralPortableClient.available(context.applicationContext) && foregroundCenteral.current(ticket)

    private fun refreshCenteral(refresh: () -> Unit, choice: CenteralScriptSync.Choice? = null) {
        if (!centeralStore.enabled || centeralBusy) return
        if (!CenteralPortableClient.available(context)) {
            centeralStatus = "Centeral permission required"
            updateSync?.invoke()
            return
        }
        val ticket=foregroundCenteral.ticket() ?: return
        centeralBusy = true
        centeralStatus = null
        updateSync?.invoke()
        worker.execute {
            val result = if(currentCenteralWork(ticket)) runCatching { centeralSync.receive(choice) } else null
            main.post {
                centeralBusy = false
                if(!foregroundCenteral.current(ticket)||result==null){
                    // An already-started original operation may settle. A
                    // replacement foreground owner starts only its own read.
                    if(foregroundCenteral.ticket()!=null)refreshCenteral(refresh)
                    return@post
                }
                result.getOrNull()?.let { centeralConflictCount=it.conflicts }
                centeralStatus = result.fold(
                    onSuccess = { if (!it.ready) "Waiting for your desktop" else if (it.conflicts > 0) "Changes need review" else null },
                    onFailure = { "Centeral unavailable or needs review" },
                )
                if (centeralStore.selected && result.getOrNull()?.changed == true && anchor.isAttachedToWindow) refresh()
                updateSync?.invoke()
                if (result.getOrNull()?.followUp == true) refreshCenteral(refresh)
            }
        }
    }

    fun syncView(refresh: () -> Unit): View {
        if(centeralStore.prepareMigration(automatic.active)) centeralStatus="GitHub paused. Enable Centeral to sync."
        val body = smallthingz.ui.reverb.ReverbColumn(context)
        val legacy = smallthingz.ui.reverb.ReverbColumn(context)
        val centralNotice = style.text(secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        val central = style.toggle("Centeral sync") { enabled ->
            centeralStore.select(enabled)
            foregroundCenteral.reconcile()
            centeralStatus = null
            if (enabled && !CenteralPortableClient.available(context)) {
                val activity = context as? dev.aicore.app.phone.PhoneActivity
                if (activity?.requestCenteralScriptSyncPermission() != true)
                    centeralStatus = "Centeral permission required"
            } else if (enabled) refreshCenteral(refresh)
            updateSync?.invoke()
        }
        val centralReview=smallthingz.ui.reverb.ReverbColumn(context)
        val centralRefresh=style.button("Sync now") { refreshCenteral(refresh) }
        val centralReviewButton=style.button("Review changes") {
            val ticket=foregroundCenteral.ticket()
            if(!centeralBusy&&ticket!=null){
                centeralBusy=true;updateSync?.invoke()
                worker.execute {
                    val result=if(currentCenteralWork(ticket))runCatching { centeralSync.review() } else null
                    main.post {
                        centeralBusy=false
                        if(!foregroundCenteral.current(ticket)||result==null){
                            if(foregroundCenteral.ticket()!=null)updateSync?.invoke()
                            return@post
                        }
                        centralReview.removeAllViews()
                        if(centralReview.isAttachedToWindow){
                            result.onSuccess { conflicts ->
                                if(conflicts.isEmpty())centralReview.addView(style.text("Local definitions need review.",secondary=true))
                                conflicts.forEach { conflict ->
                                    val title=if(conflict.key.endsWith("/package"))"Script definition" else if(conflict.key.endsWith("/enabled"))"Auto-run preference" else "Setting"
                                    centralReview.addView(style.text(title,heading=true))
                                    conflict.candidates.forEach { candidate ->
                                        centralReview.addView(style.text("Device "+candidate.writer.take(8),secondary=true))
                                        centralReview.addView(style.text(candidate.detail))
                                        centralReview.addView(style.button("Keep this version") {
                                            centralReview.removeAllViews()
                                            refreshCenteral(refresh,CenteralScriptSync.Choice(conflict.key,conflict.receipt,candidate.writer))
                                        }.apply { isEnabled=candidate.selectable })
                                    }
                                }
                            }.onFailure { centralReview.addView(style.text("Changes unavailable. Sync and try again.",secondary=true)) }
                        }
                        updateSync?.invoke()
                    }
                }
            }
        }
        val repo = repositoryField("repo")
        val token = field().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val dataRepo = repositoryField("dataRepo")
        val destination = style.labeledInput("Data URL (optional)", dataRepo)
        val status = style.text(secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        var include = automatic.active && prefs.getBoolean("syncData", false)
        lateinit var bind: () -> Unit
        val consent = style.toggle(style.text("I know what I’m doing"), style.text("Replace local data", secondary = true)) {
            include = it
            bind()
        }
        val auto = style.toggle("Auto-sync") { enable ->
            if (syncing || centeralStore.selected) return@toggle
            val name = repo.text.toString().trim()
            val secret = token.text.toString().trim()
            val data = if (include) dataRepo.text.toString().trim().ifEmpty { name } else null
            token.setText("")
            syncing = true
            status.visibility = View.GONE
            bind()
            worker.execute {
                val result = runCatching {
                    if (enable) automatic.configure(name, data, secret) else automatic.disable()
                    prefs.edit().putBoolean("syncData", enable && data != null).apply()
                }
                main.post {
                    syncing = false
                    if (result.isSuccess && enable && anchor.isAttachedToWindow) refresh()
                    result.onFailure {
                        status.text = when {
                            it.message?.contains("401") == true -> "Check your token"
                            it is IllegalArgumentException -> "Check repository URLs"
                            else -> "Check repository access"
                        }
                        status.visibility = View.VISIBLE
                    }
                    updateSync?.invoke()
                }
            }
        }
        val credentials = style.joinedInputs("Repository URL" to repo, "Access token (optional)" to token)
        bind = {
            legacy.visibility = if (centeralStore.selected) View.GONE else View.VISIBLE
            style.bindToggle(central, centeralStore.enabled, !centeralBusy)
            centralNotice.text = centeralStatus.orEmpty()
            centralNotice.visibility = if (centeralStatus != null) View.VISIBLE else View.GONE
            centralRefresh.visibility=if(centeralStore.selected) View.VISIBLE else View.GONE
            centralRefresh.isEnabled=centeralStore.enabled&&!centeralBusy
            centralReviewButton.visibility=if(centeralStore.selected&&centeralConflictCount>0) View.VISIBLE else View.GONE
            centralReviewButton.isEnabled=centeralStore.enabled&&!centeralBusy
            centralReview.visibility=if(centeralStore.selected&&centeralConflictCount>0) View.VISIBLE else View.GONE
            val active = automatic.active
            val editable = !active && !syncing
            repo.isEnabled = editable
            token.isEnabled = editable
            dataRepo.isEnabled = editable
            destination.visibility = if (include) View.VISIBLE else View.GONE
            style.bindToggle(consent, include, editable)
            style.bindToggle(auto, active, !syncing)
        }
        body.addView(central)
        body.addView(centralNotice)
        body.addView(centralRefresh)
        body.addView(centralReviewButton)
        body.addView(centralReview)
        legacy.addView(credentials)
        legacy.addView(consent)
        legacy.addView(destination)
        legacy.addView(auto)
        legacy.addView(status)
        body.addView(legacy)
        updateSync = bind
        bind()
        body.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                token.setText("")
                if (updateSync === bind) updateSync = null
            }
        })
        return body
    }

    companion object { internal val worker = newIdleSerialWorker() }
}

internal fun parseScript(origin:String, title:String, input:String):JSONObject {
    require(input.isNotBlank() && input.length <= 1_000_000)
    val pkg = if (input.trimStart().startsWith("{")) runCatching { JSONObject(input) }.getOrNull()?.takeIf { it.has("files") } else null
    val assets = JSONObject()
    val source = if (pkg == null) input else {
        require(pkg.getString("origin") == origin && !pkg.optBoolean("allFrames") && !pkg.has("origins"))
        val files = pkg.getJSONArray("files")
        val js = mutableListOf<String>()
        repeat(files.length()) { i ->
            val f = files.getJSONObject(i)
            val path = f.getString("path")
            require(ExtensionManager.supportedLocalFile(path))
            if (path.endsWith(".js")) js.add(f.getString("source")) else assets.put(path,f.getString("source"))
        }
        require(js.isNotEmpty())
        js.joinToString("\n;\n")
    }
    val timing = pkg?.optString("runAt","document_end") ?: "document_end"
    require(timing in setOf("document_start","document_end","document_idle"))
    return JSONObject().put("origin",origin).put("name",title.trim().ifEmpty { pkg?.optString("name") ?: origin })
        .put("source",source).put("input",input).put("assets",assets).put("enabled",true).put("runAt",timing)
}
