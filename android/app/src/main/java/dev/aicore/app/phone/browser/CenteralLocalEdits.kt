package dev.aicore.app.phone.browser

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/** Only explicit manager edits are journaled; old GitHub cache/defaults are
 * never emitted as new Android writes. The existing serial script worker owns
 * this journal and its exact original pending publication. */
internal class CenteralLocalEdits(private val context: Context,
    private val parseSnapshot: (String) -> JSONObject = ::JSONObject,
) {
    private val store = CenteralScriptSyncStore(context)
    private val file = AtomicFile(File(context.noBackupFilesDir, "centeral-script-edits-v1.json"))

    private val cacheKey = file.baseFile.absolutePath
    private fun loadLocked(): JSONObject = journalCache.getOrPut(cacheKey) {
        if (file.baseFile.exists()) JSONObject(CenteralPortableClient.strictText(file.readFully())).also { require(it.getInt("version") == 1) }
        else JSONObject().put("version",1).put("edits",JSONObject()).put("contexts",JSONObject()).put("payloads",JSONObject())
    }
    private fun detached(state: JSONObject): JSONObject = parseSnapshot(state.toString())
    fun snapshot(): JSONObject = synchronized(journalLock) { detached(loadLocked()) }

    /** Settled journals can retain substantial conflict bodies. Read the work
     * predicate under the same lock without cloning that history. Pending
     * publication still needs reconciliation even when no edits remain. */
    fun publicationSnapshotOrNull(): JSONObject? = synchronized(journalLock) {
        val state=loadLocked()
        if(state.optJSONObject("pending")==null && state.getJSONObject("edits").length()==0) null
        else detached(state)
    }

    fun heldSeedCount(): Int = synchronized(journalLock) {
        loadLocked().optJSONArray("localSeedHeld")?.length() ?: 0
    }

    fun save(state: JSONObject) = synchronized(journalLock) {
        val stream = file.startWrite()
        try {
            stream.write(state.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(stream)
            journalCache[cacheKey]=JSONObject(state.toString())
            pendingSettings[cacheKey]=projectPending(state)
        } catch (failure: Throwable) { file.failWrite(stream); throw failure }
    }

    /** Hot runtime paths use the retained journal, not a Provider or disk read
     * per WebView message. Only explicitly pending fields shadow settled data. */
    fun ownedPortableId(id: String): String? = synchronized(journalLock) {
        loadLocked().optJSONObject("localOwners")?.optString(id)?.takeIf(String::isNotEmpty)
    }
    fun pendingSettingNames(id: String): Set<String> = synchronized(journalLock) {
        pendingSettings.getOrPut(cacheKey) { projectPending(loadLocked()) }[id].orEmpty()
    }
    private fun projectPending(state: JSONObject): Map<String,Set<String>> {
        val result=mutableMapOf<String,MutableSet<String>>()
        for(key in state.getJSONObject("edits").keys()) {
            val parts=key.split('/')
            if(parts.size!=4 || parts[0]!="script" || parts[2]!="setting")continue
            val hex=parts[3]
            val name=CenteralPortableClient.strictText(ByteArray(hex.length/2){ at -> hex.substring(at*2,at*2+2).toInt(16).toByte() })
            result.getOrPut(parts[1]){mutableSetOf()} += name
        }
        return result
    }

    private fun rememberContexts(state: JSONObject, records: JSONObject) {
        val contexts=state.optJSONObject("contexts") ?: JSONObject().also { state.put("contexts",it) }
        val prior=store.snapshot()
        val resolved=prior?.let {
            CenteralPortableClient.plan(JSONObject().put("op","merge").put("account",it.getString("account"))
                .put("indexes",it.getJSONArray("indexes")))
        }
        for(key in records.keys()) if(!contexts.has(key)) {
            contexts.put(key,resolved?.optJSONObject(key)?.optJSONObject("resolution") ?: JSONObject.NULL)
        }
    }

    private fun queue(records: JSONObject, blobs: JSONObject = JSONObject()) {
        if (!store.selected) return
        val state = snapshot()
        val edits = state.getJSONObject("edits")
        val payloads = state.getJSONObject("payloads")
        rememberContexts(state,records)
        records.keys().forEach { edits.put(it, records.get(it)); state.optJSONObject("choices")?.remove(it) }
        blobs.keys().forEach { payloads.put(it, blobs.get(it)) }
        save(state)
    }

    fun autoRun(enabled: Boolean) = queue(JSONObject().put("auto_run",
        JSONObject().put("kind","auto_run").put("value",enabled)))

    private fun portableId(id: String): String? =
        id.takeIf { Regex("codex-[a-f0-9]{40}").matches(it) }
            ?: ownedPortableId(id)

    fun enabled(id: String, enabled: Boolean) {
        if (!store.selected) return
        val portable = portableId(id) ?: return
        queue(JSONObject().put("script/$portable/enabled",JSONObject().put("kind","enabled").put("value",enabled)))
    }

    /** Per-site overrides stay local. An exact shared-settings edit is portable
     * only for the known synced script, with credential-like fields filtered
     * through the shared native schema. */
    fun sharedSettings(id: String, before: String?, after: String?) {
        if (!store.selected || before == after || after == null) return
        val portable = portableId(id) ?: return
        val previous = before?.let(::JSONObject) ?: JSONObject()
        val current = JSONObject(after)
        val changed = JSONObject()
        current.keys().forEach { key ->
            val value = current.get(key)
            if (!previous.has(key) || previous.get(key).toString() != value.toString()) changed.put(key,value)
        }
        if (changed.length() == 0) return
        val projected = CenteralPortableClient.plan(JSONObject().put("op","settings").put("id",portable).put("settings",changed))
        queue(projected.getJSONObject("records"),projected.getJSONObject("blobs"))
    }

    /** A locally authored UUID remains the Android storage owner. Publish a
     * normalized portable copy only after a deliberate local save, not a bulk
     * scan or a collision with a different desktop package. */
    fun authored(localId: String, script: JSONObject, repository: ScriptRepository): Boolean {
        if (!store.selected) return false
        val pkg = ExtensionManager.localPackage(script)
        val id = ExtensionManager.localCanonicalId(script)
        val state = snapshot()
        val localOwners = state.optJSONObject("localOwners") ?: JSONObject()
        val prior = localOwners.optString(localId).takeIf(String::isNotEmpty)
        if (prior != null && prior != id) return false // identity migration requires review
        if (prior == null && repository.entries().containsKey(id)) return false // keep both; explicit review required
        val files = pkg.getJSONArray("files")
        val settings = JSONObject()
        repeat(files.length()) { i ->
            val row=files.getJSONObject(i)
            if (row.getString("path")=="ui/settings.json") {
                val parsed=JSONObject(row.getString("source"))
                parsed.keys().forEach { settings.put(it,parsed.get(it)) }
                row.put("source","{}")
            }
        }
        val assets=JSONObject(script.getJSONObject("assets").toString())
        if(assets.has("ui/settings.json")) assets.put("ui/settings.json","{}")
        val factory = """(api, preflight) => {
            if (preflight) return;
            ${script.getString("source")}
            return {load:typeof load==='function'?load:null, unload:typeof unload==='function'?unload:()=>{},
                canUnload:typeof canUnload==='function'?canUnload:undefined};
        }""".trimIndent()
        val portable=JSONObject().put("id",id).put("package",pkg).put("assets",assets).put("factory",factory)
        val text=portable.toString();val bytes=text.toByteArray(Charsets.UTF_8)
        val hash=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val reference=JSONObject().put("sha256",hash).put("bytes",bytes.size)
            .put("parts",(bytes.size+CenteralPortableClient.CHUNK_BYTES-1)/CenteralPortableClient.CHUNK_BYTES)
        val projected=CenteralPortableClient.plan(JSONObject().put("op","settings").put("id",id).put("settings",settings))
        val records=projected.getJSONObject("records")
            .put("script/$id/package",JSONObject().put("kind","package").put("value",reference))
            .put("script/$id/enabled",JSONObject().put("kind","enabled").put("value",script.getBoolean("enabled")))
        val blobs=projected.getJSONObject("blobs").put(hash,text)
        val edits=state.getJSONObject("edits")
        val payloads=state.getJSONObject("payloads")
        rememberContexts(state,records)
        records.keys().forEach { edits.put(it,records.get(it)); state.optJSONObject("choices")?.remove(it) }
        blobs.keys().forEach { payloads.put(it,blobs.get(it)) }
        localOwners.put(localId,id);state.put("localOwners",localOwners)
        save(state)
        return true
    }

    /** Existing local UUID scripts are not stale repository data. Seed only
     * those unique portable identities after the desktop catalog is actually
     * committed. Never migrate existing storage ownership. */
    fun seedUniqueLocalScripts(repository: ScriptRepository): Boolean {
        if (!store.selected || snapshot().optBoolean("localSeeded")) return false
        val local=context.getSharedPreferences("browser-userscripts",Context.MODE_PRIVATE)
        var queued = false
        val held = JSONArray()
        for ((id,raw) in local.all) {
            val script=runCatching { JSONObject(raw as String) }.getOrNull()
            if (script == null || !runCatching { authored(id,script,repository) }.getOrDefault(false)) held.put(id)
            else queued = true
        }
        val state=snapshot();state.put("localSeeded",true).put("localSeedHeld", held);save(state)
        return queued
    }

    fun conflictHistory(): JSONObject = synchronized(journalLock) {
        JSONObject(loadLocked().optJSONObject("conflictHistory")?.toString() ?: "{}")
    }
    fun hasIncompleteConflictArchive(): Boolean = synchronized(journalLock) {
        (loadLocked().optJSONArray("incompleteConflictReceipts")?.length() ?: 0) > 0
    }
    fun retainConflicts(history: JSONObject, incomplete: JSONArray) {
        val state=snapshot()
        if((state.optJSONObject("conflictHistory")?.toString() ?: "{}")==history.toString() &&
            (state.optJSONArray("incompleteConflictReceipts")?.toString() ?: "[]")==incomplete.toString()) return
        state.put("conflictHistory",history).put("incompleteConflictReceipts",incomplete)
        save(state)
    }

    /** An explicitly reviewed choice joins exactly the displayed candidates;
     * preserve both original version receipts and bytes before any mutation. */
    fun stageChoice(key: String, receipt: String, resolution: JSONObject, chosen: JSONObject,
                    history: JSONArray, payload: String?) {
        val state=snapshot()
        check(state.optJSONObject("pending")==null)
        val edits=state.getJSONObject("edits")
        check(!edits.has(key)) { "Save the new local change before resolving this conflict." }
        val contexts=state.getJSONObject("contexts")
        val choices=state.optJSONObject("choices") ?: JSONObject().also { state.put("choices",it) }
        val retained=state.optJSONObject("conflictHistory") ?: JSONObject().also { state.put("conflictHistory",it) }
        retained.put(receipt,JSONObject().put("key",key).put("candidates",history))
        edits.put(key,chosen);contexts.put(key,resolution);choices.put(key,true)
        if(payload!=null)state.getJSONObject("payloads").put(chosen.getJSONObject("value").getString("sha256"),payload)
        save(state)
    }

    /** Retain the exact old publication before the first Provider mutation. */
    fun stage(state: JSONObject, index: JSONObject, head: String, writes: JSONArray, consumed: JSONObject) {
        state.put("pending",JSONObject().put("index",index).put("head",head).put("writes",writes).put("consumed",consumed))
        save(state)
    }

    fun finish(state: JSONObject, consumed: JSONObject) {
        val edits=state.getJSONObject("edits")
        consumed.keys().forEach { key ->
            if (edits.optJSONObject(key)?.toString() == consumed.getJSONObject(key).toString()) {
                edits.remove(key);state.optJSONObject("contexts")?.remove(key);state.optJSONObject("choices")?.remove(key)
            }
        }
        state.remove("pending")
        val referenced=mutableSetOf<String>()
        edits.keys().forEach { key ->
            val record=edits.getJSONObject(key)
            if (record.optString("kind") in setOf("package","setting_blob"))
                referenced += record.getJSONObject("value").getString("sha256")
        }
        val blobs=state.getJSONObject("payloads")
        blobs.keys().asSequence().filterNot { it in referenced }.toList().forEach(blobs::remove)
        save(state)
    }

    companion object {
        private val journalLock=Any()
        private val journalCache=mutableMapOf<String,JSONObject>()
        private val pendingSettings=mutableMapOf<String,Map<String,Set<String>>>()
        fun encode(bytes: ByteArray)=Base64.getEncoder().encodeToString(bytes)
        fun decode(text: String)=Base64.getDecoder().decode(text)
    }
}
