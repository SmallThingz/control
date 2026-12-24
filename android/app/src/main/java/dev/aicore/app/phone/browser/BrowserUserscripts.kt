package dev.aicore.app.phone.browser

import android.text.InputType
import android.view.View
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
import java.util.concurrent.Executors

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
    private fun entries() = scripts.all.mapValues { JSONObject(it.value as String) } +
        runCatching { repository.entries() }.getOrElse {
            android.util.Log.e("ControlScripts", "Cannot read synced userscripts", it)
            emptyMap()
        }
    private fun enabled(id: String, script: JSONObject) = prefs.getBoolean("autoRun", true) && prefs.getBoolean(id, script.getBoolean("enabled"))

    fun install(web: WebView) {
        if (!supported) return
        for ((id, script) in entries()) {
            if (!enabled(id, script)) continue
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
                (() => {
                if (!$frames && window !== top) return;
                $runtime
                if (!${sites}.some(site=>webViewSiteMatches(site,location.origin))) return;
                const def=JSON.parse(${JSONObject.quote(def.toString())});
                def.origin=location.origin;
                webViewUserscript(def, $source,globalThis.controlStorage);
                })();
            """.trimIndent()
            val world = WebViewCompat.getExecutionWorld(web, "control-$id")
            val allowed = if (scopes.any { it == "all-websites" || '*' in it }) setOf("*") else scopes.toSet()
            val synced = script.has("factory")
            val expected = if (synced) null else (scripts.getString(id,null) ?: continue)
            fun current() = enabled(id,script) && if (synced) repository.isCurrent(id,script)
                else scripts.getString(id,null) == expected
            WebViewCompat.addWebMessageListener(web,"controlStorage",allowed,world) { _, msg, site, top, reply ->
                if ((frames || top) && current()) {
                    val actual = site.toString().trimEnd('/')
                    val scope = scopes.firstOrNull { ScriptRepository.matches(it,actual) } ?: return@addWebMessageListener
                    val owner = script.optJSONObject("storageIds")?.getString(scope) ?: id
                    val subscription = Subscription(owner, expected ?: script)
                    val text = msg.data ?: return@addWebMessageListener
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

    /** Only bundled files may execute in the manager. Never attach this bridge to a browsing tab. */
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    fun managerView(origin: String?, refresh: () -> Unit): WebView {
        val web = WebView(context)
        val backend = ExtensionManager(context)
        val address = android.net.Uri.parse("https://control.invalid/manager.html").buildUpon()
            .appendQueryParameter("view", "scripts")
            .appendQueryParameter("theme", if (style.dark) "dark" else "light").apply {
                if (origin != null) appendQueryParameter("origin", origin)
            }.build()
        web.background = style.background()
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        web.settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            javaScriptEnabled = true
            domStorageEnabled = true
            blockNetworkLoads = true
            cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        }
        web.webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest) = true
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
                return android.webkit.WebResourceResponse(type, "UTF-8", 200, "OK", mapOf(
                    "Content-Security-Policy" to "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data:; connect-src 'none'; object-src 'none'; frame-src 'none'; base-uri 'none'; form-action 'none'",
                    "Cache-Control" to "no-store"
                ), stream)
            }
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            val scheme = if (style.dark) "dark" else "light"
            web.loadDataWithBaseURL(address.toString(),
                """<meta name="viewport" content="width=device-width"><meta name="color-scheme" content="$scheme">
                   <p style="font:1rem system-ui;padding:1rem">Update Android System WebView to manage userscripts.</p>""",
                "text/html", "UTF-8", null)
            return web
        }
        var retired = false
        var dirty = false
        WebViewCompat.addWebMessageListener(web, "controlAndroid", setOf("https://control.invalid")) { _, msg, _, top, reply ->
            val raw = msg.data ?: return@addWebMessageListener
            if (!top || retired || raw.length > 6000000) return@addWebMessageListener
            worker.execute {
                val response = JSONObject()
                var changed = false
                try {
                    val request = JSONObject(raw)
                    response.put("id", request.get("id"))
                    val method = request.getString("method")
                    response.put("result", backend.request(method, request.optJSONObject("params") ?: JSONObject()))
                    changed = method in setOf("setEnabled", "setAutoRun", "save", "delete", "sync")
                } catch (e: Exception) {
                    response.put("error", e.message ?: "Manager request failed")
                }
                main.post {
                    if (!retired) {
                        dirty = dirty || changed
                        reply.postMessage(response.toString())
                    } else if (changed && anchor.isAttachedToWindow) refresh()
                }
            }
        }
        web.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                retired = true
                web.removeOnAttachStateChangeListener(this)
                main.post {
                    web.destroy()
                    if (dirty && anchor.isAttachedToWindow) refresh()
                }
            }
        })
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
    private var syncing = false
    private var updateSync: (() -> Unit)? = null

    fun onResume(refresh: () -> Unit) {
        if (syncing || !automatic.active) return
        worker.execute {
            val changed = runCatching { automatic.refresh() }.getOrElse {
                android.util.Log.w("ControlScripts", "Automatic sync failed: ${it.javaClass.simpleName}")
                false
            }
            if (changed) main.post { if (anchor.isAttachedToWindow) refresh() }
        }
    }

    fun syncView(refresh: () -> Unit): View {
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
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
            if (syncing) return@toggle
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
            val active = automatic.active
            val editable = !active && !syncing
            repo.isEnabled = editable
            token.isEnabled = editable
            dataRepo.isEnabled = editable
            destination.visibility = if (include) View.VISIBLE else View.GONE
            style.bindToggle(consent, include, editable)
            style.bindToggle(auto, active, !syncing)
        }
        body.addView(credentials)
        body.addView(consent)
        body.addView(destination)
        body.addView(auto)
        body.addView(status)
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

    companion object { internal val worker = Executors.newSingleThreadExecutor() }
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
            require(!path.endsWith(".ts") && !path.endsWith(".mjs"))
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
