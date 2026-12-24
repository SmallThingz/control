package dev.aicore.app.phone.browser

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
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
        val keys = rows.keys().asSequence().toList()
        val limit = 4 * 1024 * 1024
        if (op == "usage") return out.put("entries", keys.size).put("maxEntries", JSONObject.NULL)
            .put("bytes", keys.sumOf { rows.getJSONObject(it).getInt("bytes") }).put("maxBytes", limit)
        val area = a.getString("area")
        require(area in setOf("kv","files","indexedDB"))
        val bucket = a.optString("collection", "")
        require(area == "indexedDB" || !a.has("collection"))
        if (op == "list") {
            val n = a.optInt("limit", 25).coerceAtMost(256)
            require(n > 0)
            val cursor = if (a.has("cursor")) JSONArray(a.getString("cursor")) else null
            val list = keys.filter { k ->
                val parts = JSONArray(k)
                parts.getString(0) == area && (bucket.isEmpty() || parts.getString(1) == bucket)
            }.map { JSONObject(rows.getJSONObject(it).toString()).apply { remove("value") } }
            val order = compareBy<JSONObject>({ it.optString("collection", "") }, { it.getString("key") })
            val after = cursor?.let { JSONObject().put("collection", it.getString(0)).put("key", it.getString(1)) }
            val found = list.filter { after == null || order.compare(it, after) > 0 }.sortedWith(order)
            val items = found.take(n)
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

internal class BrowserUserscripts(private val context: Context) {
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

    fun show(origin: String?, refresh: () -> Unit) {
        if (!supported) return message("Update Android System WebView to use isolated userscripts.")
        val items = entries().toList().sortedBy { it.second.optString("name") }
        val labels = items.map { (id,s) -> (if (enabled(id,s)) "✓ " else "") + s.getString("name") + "  ·  " + s.getString("origin") }
        val actions = if (origin == null) emptyList() else listOf("Add for current site")
        AlertDialog.Builder(context).setTitle(R.string.control_userscripts)
            .setItems((labels + actions + context.getString(R.string.control_pull_scripts)).toTypedArray()) { _, index ->
            if (index == items.size + actions.size) return@setItems pull(refresh)
            val row = items.getOrNull(index)
            if (row != null && row.second.has("factory")) {
                val active = enabled(row.first,row.second)
                AlertDialog.Builder(context).setTitle(row.second.getString("name"))
                    .setMessage(row.second.getJSONArray("origins").let { a -> List(a.length()) { a.getString(it) }.joinToString("\n") })
                    .setPositiveButton(if (active) "Disable" else "Enable") { _,_ ->
                        prefs.edit().putBoolean(row.first,!active).apply()
                        refresh()
                    }.setNegativeButton(android.R.string.cancel,null).show()
                return@setItems
            }
            val site = row?.second?.getString("origin") ?: origin
            if (site == null || !site.startsWith("https://")) message("Open a verified HTTPS page first.")
            else edit(row?.first ?: UUID.randomUUID().toString(),site,row?.second,refresh)
        }.setNegativeButton(android.R.string.cancel,null).show()
    }

    fun pull(refresh: () -> Unit) {
        val fields = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val gap = (20*resources.displayMetrics.density).toInt()
            setPadding(gap,0,gap,0)
        }
        fun field(label: String, key: String) = EditText(context).apply {
            hint = label
            setSingleLine()
            setText(prefs.getString(key,null))
            fields.addView(this)
        }
        val repo = field("owner/control-scripts","repo")
        val token = field("Read token for private repos","token").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val include = android.widget.CheckBox(context).apply {
            text = "I know what I’m doing. Import settings and stored data."
            fields.addView(this)
        }
        val dataRepo = field("Data repo (blank for same)","dataRepo").apply { visibility = android.view.View.GONE }
        include.setOnCheckedChangeListener { _, checked -> dataRepo.visibility = if (checked) android.view.View.VISIBLE else android.view.View.GONE }
        AlertDialog.Builder(context).setTitle("Pull userscripts")
            .setMessage("Only trust repositories you control. Scripts can read and change matching pages. Pull replaces synced scripts and overwrites matching imported keys.")
            .setView(fields).setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton("Pull") { _,_ ->
                val name = repo.text.toString().trim()
                val secret = token.text.toString().trim()
                val destination = if (include.isChecked) dataRepo.text.toString().trim().ifEmpty { name } else null
                worker.execute {
                    val result = runCatching { repository.sync(name,destination,secret) }
                    main.post {
                        result.onSuccess { message("Pulled $it userscripts"); refresh() }
                            .onFailure { message(it.message ?: "Could not pull scripts") }
                    }
                }
            }.show()
    }

    private fun edit(id: String, origin: String, old: JSONObject?, refresh: () -> Unit) {
        val fields = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val name = EditText(context).apply { hint="Name"; setSingleLine(); setText(old?.getString("name")); fields.addView(this) }
        val code = EditText(context).apply {
            hint="Paste JavaScript or a Control package (JSON)"
            minLines=4; maxLines=10; setText(old?.getString("input")); fields.addView(this)
        }
        fun apply(value: JSONObject?) {
            scripts.edit().apply { if (value == null) remove(id) else putString(id,value.toString()) }.apply()
            if (value == null) worker.execute { data.edit().remove(id).commit() }
            refresh()
        }
        val dialog = AlertDialog.Builder(context).setTitle(origin).setMessage("Only run trusted scripts. They can read and change this site. Saving reloads open browser tabs.")
            .setView(fields).setPositiveButton("Save and enable",null).setNegativeButton(android.R.string.cancel,null)
        if (old != null) dialog.setNeutralButton("Manage") { _,_ ->
            val enabled = old.getBoolean("enabled")
            AlertDialog.Builder(context).setTitle(old.getString("name"))
                .setItems(arrayOf(if (enabled) "Disable" else "Enable","Delete script and data")) { _,index ->
                    if (index==0) apply(old.put("enabled",!enabled))
                    else AlertDialog.Builder(context).setMessage("Delete this script and its stored data?")
                        .setPositiveButton("Delete") { _,_ -> apply(null) }.setNegativeButton(android.R.string.cancel,null).show()
                }.show()
        }
        val editor = dialog.show()
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val script = runCatching { parseScript(origin,name.text.toString(),code.text.toString()) }
                .getOrElse { code.error="Use JavaScript or a matching single-site JS package."; return@setOnClickListener }
            editor.dismiss()
            apply(script)
        }
    }
    private fun message(value:String) = Toast.makeText(context,value,Toast.LENGTH_LONG).show()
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
