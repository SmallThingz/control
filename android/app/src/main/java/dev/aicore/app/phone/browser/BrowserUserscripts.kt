package dev.aicore.app.phone.browser

import android.text.InputType
import android.view.View
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.widget.LinearLayout
import dev.aicore.app.phone.PhoneStyle
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeButtonRecipe
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeMergedActionLayout
import smallthingz.ui.components.NativeToggleRow
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.aicore.app.R
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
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
    private fun enabled(id: String, script: JSONObject) = prefs.getBoolean(id, script.getBoolean("enabled"))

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

    private var activeSheet: NativeActionSheet? = null
    private var pulling = false
    private var pullFinished: ((Result<Int>) -> Unit)? = null

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    // Give the shared ripple, paint and pointer layer the same measured surface.
    // Merged actions wrap vertically when a pair cannot fit the available width.
    private fun button(
        label: String,
        recipe: NativeButtonRecipe = style.appearance.buttons.neutralText,
        action: () -> Unit,
    ): NativeMaterialButtonView {
        val height = maxOf(56, recipe.surface.minimumHeightDp, recipe.minimumTouchTargetDp)
        val full = recipe.copy(surface = recipe.surface.copy(minimumHeightDp = height),
            minimumTouchTargetDp = height)
        return NativeMaterialButtonView(context, full, style.textDensity, style.fontResolver, onClick = action).apply {
            filterTouchesWhenObscured = true
            style.bindButton(this, enabled = true, primary = true, label = label)
        }
    }

    private fun actions(vararg buttons: NativeMaterialButtonView) =
        NativeMergedActionLayout(context, buttons.toList(), style.colors, 14f, true)

    private fun sheet(
        title: String,
        content: (NativeActionSheet, LinearLayout) -> View,
    ) {
        if (!anchor.isAttachedToWindow) return
        activeSheet?.dismiss()
        pullFinished = null
        lateinit var dialog: NativeActionSheet
        dialog = style.informationalSheet(anchor, title) { dialog.dismiss() }
        val body = column()
        val choices = content(dialog, body)
        val footer = if (choices is NativeMaterialButtonView) actions(choices) else choices
        dialog.setContentWithPinnedActions(body, footer, emptyList(), emptyList())
        dialog.setTitle(title)
        androidx.core.view.ViewCompat.setAccessibilityPaneTitle(dialog.contentView, title)
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) = dialog.dismiss()
        }
        dialog.setOnDismissListener {
            anchor.removeOnAttachStateChangeListener(listener)
            if (activeSheet === dialog) {
                activeSheet = null
                pullFinished = null
            }
        }
        activeSheet = dialog
        anchor.addOnAttachStateChangeListener(listener)
        try { dialog.show() } catch (_: android.view.WindowManager.BadTokenException) {
            anchor.removeOnAttachStateChangeListener(listener)
            activeSheet = null
            dialog.dismiss()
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

    private fun toggle(label: String, detail: String, checked: Boolean, change: (Boolean) -> Unit): NativeToggleRow {
        lateinit var row: NativeToggleRow
        row = style.toggle(style.text(label), style.text(detail, secondary = true)) { next ->
            style.bindToggle(row, next)
            change(next)
        }
        style.bindToggle(row, checked)
        return row
    }

    fun show(origin: String?, refresh: () -> Unit) {
        sheet(context.getString(R.string.control_userscripts)) { dialog, body ->
            if (!supported) {
                body.addView(style.text("Update Android System WebView to run userscripts."))
                return@sheet button(context.getString(android.R.string.ok)) { dialog.dismiss() }
            }
            val items = entries().toList().sortedBy { it.second.getString("name").lowercase() }
            if (items.isEmpty()) body.addView(style.text("No userscripts installed", secondary = true))
            for ((id, script) in items) {
                val name = script.getString("name")
                val site = script.getString("origin")
                val synced = script.has("factory")
                val sites = script.optJSONArray("origins")
                val summary = when {
                    site == "all-websites" -> "All websites"
                    sites != null && sites.length() > 1 -> "${sites.length()} sites"
                    else -> site
                }
                val row = LinearLayout(context).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
                val control = toggle(name, summary, enabled(id, script)) { checked ->
                    if (synced) prefs.edit().putBoolean(id, checked).apply()
                    else scripts.edit().putString(id, script.put("enabled", checked).toString()).apply()
                    refresh()
                }
                row.addView(control, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                val options = button("", style.appearance.buttons.largeRaisedIcon) {
                    if (synced) {
                        sheet(name) { _, details ->
                            val targets = sites ?: JSONArray().put(site)
                            repeat(targets.length()) { i -> details.addView(style.text(targets.getString(i))) }
                            button(context.getString(android.R.string.ok)) { show(origin, refresh) }
                        }
                    } else edit(id, site, script, refresh)
                }.apply {
                    contentDescription = "$name options"
                    tooltipText = contentDescription
                    setLeadingIcon(context.getDrawable(R.drawable.rc_material_more_vert)?.mutate())
                }
                row.addView(options, LinearLayout.LayoutParams(style.dp(56), LinearLayout.LayoutParams.MATCH_PARENT))
                body.addView(row)
            }
            val pull = button("Git sync") { pull(refresh) }
            if (origin?.startsWith("https://") == true) actions(pull, button("Add for site", style.appearance.buttons.filled) {
                edit(UUID.randomUUID().toString(), origin, null, refresh)
            }) else pull
        }
    }

    private fun repositoryField(key: String) = field().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        textDirection = View.TEXT_DIRECTION_LTR
        val saved = prefs.getString(key, null).orEmpty()
        setText(if (saved.matches(Regex("[-a-zA-Z0-9]+/[a-zA-Z0-9_.-]+"))) "https://github.com/$saved" else saved)
        setSelection(0)
    }

    fun pull(refresh: () -> Unit) {
        sheet("Sync userscripts") { dialog, body ->
            val repo = repositoryField("repo")
            val token = field().apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            val dataRepo = repositoryField("dataRepo")
            var include = false
            val share = toggle("I know what I’m doing", "Import settings and overwrite matching data", false) {
                include = it
                dataRepo.isEnabled = it && !pulling
            }
            body.addView(style.text("Pull trusted scripts from GitHub, GitLab or Codeberg.", secondary = true))
            body.addView(style.joinedInputs("Git repository URL" to repo, "Access token (optional)" to token))
            body.addView(share)
            body.addView(style.labeledInput("Data URL (blank for same repo)", dataRepo))
            val status = style.text(secondary = true).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                visibility = View.GONE
            }
            body.addView(status)
            lateinit var submit: NativeMaterialButtonView
            fun bind(busy: Boolean) {
                repo.isEnabled = !busy
                token.isEnabled = !busy
                dataRepo.isEnabled = include && !busy
                style.bindToggle(share, include, !busy)
                style.bindButton(submit, !busy, primary = true, label = if (busy) "Pulling…" else "Pull")
            }
            submit = button("Pull", style.appearance.buttons.filled) {
                if (pulling) return@button
                val name = repo.text.toString().trim()
                if (name.isEmpty()) {
                    status.text = "Enter a Git repository URL."
                    status.visibility = View.VISIBLE
                    repo.requestFocus()
                    return@button
                }
                val secret = token.text.toString().trim()
                val source = if (include) dataRepo.text.toString().trim().ifEmpty { name } else null
                token.setText("")
                pulling = true
                bind(true)
                status.visibility = View.GONE
                worker.execute {
                    val result = runCatching { repository.sync(name, source, secret) }
                    main.post {
                        pulling = false
                        if (anchor.isAttachedToWindow && result.isSuccess) refresh()
                        pullFinished?.invoke(result)
                    }
                }
            }
            pullFinished = { result ->
                if (activeSheet === dialog && dialog.isShowing) {
                    result.onSuccess { dialog.dismiss() }.onFailure {
                        bind(false)
                        status.text = it.message ?: "Could not pull userscripts"
                        status.visibility = View.VISIBLE
                    }
                }
            }
            bind(pulling)
            actions(button(context.getString(android.R.string.cancel)) { dialog.dismiss() }, submit)
        }
    }

    private fun edit(id: String, origin: String, old: JSONObject?, refresh: () -> Unit) {
        sheet(origin) { dialog, body ->
            val name = field(old?.getString("name"))
            val code = field(old?.getString("input")).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setSingleLine(false)
                minLines = 4
                maxLines = 10
                isVerticalScrollBarEnabled = false
                gravity = android.view.Gravity.TOP or android.view.Gravity.START
            }
            body.addView(style.text("Trusted scripts only. Saving reloads open tabs.", secondary = true))
            body.addView(style.labeledInput("Name", name))
            body.addView(style.labeledInput("JavaScript or Control package", code))
            val error = style.text("Use JavaScript or a matching single-site package.", secondary = true).apply {
                visibility = View.GONE
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            body.addView(error)
            val save = button("Save and enable", style.appearance.buttons.filled) {
                val script = runCatching { parseScript(origin, name.text.toString(), code.text.toString()) }
                    .getOrElse { error.visibility = View.VISIBLE; return@button }
                scripts.edit().putString(id, script.toString()).apply()
                dialog.dismiss()
                refresh()
            }
            val cancel = button(context.getString(android.R.string.cancel)) { dialog.dismiss() }
            if (old != null) {
                val remove = button("Delete script and data", style.appearance.buttons.destructiveText) {
                    val draft = JSONObject(old.toString()).put("name", name.text.toString()).put("input", code.text.toString())
                    sheet("Delete userscript?") { confirmation, details ->
                        details.addView(style.text("Remove ${old.getString("name")} and its stored data?"))
                        actions(button(context.getString(android.R.string.cancel)) {
                            edit(id, origin, draft, refresh)
                        }, button("Delete", style.appearance.buttons.destructive) {
                            scripts.edit().remove(id).apply()
                            worker.execute { data.edit().remove(id).commit() }
                            confirmation.dismiss()
                            refresh()
                        })
                    }
                }
                body.addView(actions(remove))
            }
            actions(cancel, save)
        }
    }
    companion object { private val worker = Executors.newSingleThreadExecutor() }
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
