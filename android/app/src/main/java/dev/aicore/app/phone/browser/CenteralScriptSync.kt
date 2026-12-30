package dev.aicore.app.phone.browser

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Centeral owns replicated opaque data; Control keeps one atomic last-known
 * complete catalog and its validated per-writer causal indexes. The original
 * repository cache and local authored scripts are never removed or overwritten.
 */
internal class CenteralScriptSyncStore(context: Context) {
    private val prefs = context.getSharedPreferences("control-centeral-script-sync", Context.MODE_PRIVATE)
    internal val file = AtomicFile(File(context.noBackupFilesDir, "centeral-userscripts-v1.json"))
    val selected: Boolean get() = prefs.getBoolean("selected", false)
    val enabled: Boolean get() = selected && prefs.getBoolean("enabled", true)
    val revision: Long get() = prefs.getLong("revision", 0L)
    fun select(enabled: Boolean) = synchronized(modeLock) {
        // Turning sync off keeps the last Central catalog and does not
        // silently resume the former GitHub network adapter.
        check(prefs.edit().putBoolean("selected", true).putBoolean("enabled", enabled)
            .putLong("revision", revision + 1).commit())
    }

    /** Existing configured auto-sync is retired before any legacy network
     * request on upgrade. Retain its encrypted profile and read-only cache;
     * Centeral stays off until the user chooses it and grants permission. */
    fun prepareMigration(legacyConfigured: Boolean): Boolean = synchronized(modeLock) {
        if (selected || !legacyConfigured) return@synchronized false
        check(prefs.edit().putBoolean("selected",true).putBoolean("enabled",false)
            .putLong("revision",revision+1).commit())
        true
    }

    fun snapshot(): JSONObject? = if (file.baseFile.exists()) {
        JSONObject(CenteralPortableClient.strictText(file.readFully())).also { require(it.getInt("version") == 1) }
    } else null

    /** Do not change the active catalog until the entire exact result is
     * validated; the index + catalog move together or neither does. */
    fun commit(account: String, indexes: JSONArray, catalog: JSONObject, refs: JSONObject, conflicts: Int,
               expectedRevision: Long) {
        ScriptRepository.decode(catalog)
        val state = JSONObject().put("version", 1).put("account", account)
            .put("indexes", indexes).put("catalog", catalog).put("refs", refs).put("conflicts", conflicts)
        val stream = file.startWrite()
        try {
            stream.write(state.toString().toByteArray(Charsets.UTF_8))
            synchronized(modeLock) {
                check(enabled && revision == expectedRevision) { "Central synchronization retired." }
                file.finishWrite(stream)
            }
        } catch (failure: Throwable) {
            file.failWrite(stream)
            throw failure
        }
    }

    fun catalog(): JSONObject? = if (selected) snapshot()?.getJSONObject("catalog") else null

    /** Runtime activation is a local user action for this exact definition;
     * a remote enabled preference or a changed revision is not approval. */
    fun approved(id: String, digest: String?): Boolean =
        digest != null && digest.matches(Regex("[a-f0-9]{64}")) &&
            prefs.getString("activation.$id", null) == digest
    fun activate(id: String, digest: String?, enabled: Boolean) {
        require(id.matches(Regex("codex-[a-f0-9]{40}")))
        val edit=prefs.edit()
        if (enabled) {
            require(digest != null && digest.matches(Regex("[a-f0-9]{64}")))
            edit.putString("activation.$id",digest)
        } else edit.remove("activation.$id")
        check(edit.commit())
    }

    companion object { private val modeLock = Any() }
}

/** Receive the desktop seed and subsequent same-account writer updates.
 * This owner runs on the existing BrowserUserscripts serial worker. Initial
 * stale GitHub packages are cache, not fresh local edits. No GitHub call,
 * app/resource registration, credential extraction or deletion is performed. */
internal class CenteralScriptSync(private val context: Context,
    private val localEdits: CenteralLocalEdits = CenteralLocalEdits(context),
    private val openClient: (Context, String?) -> CenteralPortableClient =
        { app, account -> CenteralPortableClient.connect(app,account) },
) {
    private val store = CenteralScriptSyncStore(context)
    data class Result(val changed: Boolean, val conflicts: Int, val ready: Boolean, val followUp: Boolean = false)
    private fun plan(op: String, extras: JSONObject = JSONObject()) =
        CenteralPortableClient.plan(extras.put("op", op))

    private fun rows(array: JSONArray): List<JSONObject> = List(array.length()) { array.getJSONObject(it) }

    data class Choice(val key: String,val receipt: String,val writer: String)
    data class CandidateReview(val writer: String,val detail: String,val selectable: Boolean)
    data class ConflictReview(val key: String,val receipt: String,val candidates: List<CandidateReview>)

    fun receive(choice: Choice? = null): Result {
        if (!store.enabled) return Result(false, 0, false)
        val admittedRevision = store.revision
        val previous = store.snapshot()
        val account = previous?.getString("account")
        return openClient(context, account).use { client ->
            val old = previous?.getJSONArray("indexes")?.let(::rows).orEmpty().associateBy { it.getString("writer") }
            val indexes = linkedMapOf<String, JSONObject>().apply { old.toSortedMap().forEach { (id, index) -> put(id, index) } }
            // Keep validated prior rows when replication has not delivered a
            // replacement. A missing value is never a tombstone or delete.
            for (writer in client.activeDevices.sorted()) {
                val current = client.readIndex(writer)
                val prior = old[writer]
                if (current == null) {
                    if (prior != null) indexes[writer] = prior
                    continue
                }
                if (prior != null) plan("accept_index", JSONObject().put("previous", prior).put("next", current))
                indexes[writer] = current
            }
            // First activation is a genuine remote seed, not our outdated cache.
            if (previous == null && indexes.values.none {
                    it.getString("writer") != client.localDevice && it.getLong("sequence") > 0 &&
                        it.getJSONObject("records").has("auto_run")
                }) return@use Result(false, 0, false)
            if(choice!=null){
                check(previous!=null && store.enabled && store.revision==admittedRevision)
                stageChoice(client,indexes,choice)
            }
            if (previous != null) publishLocal(client, indexes, admittedRevision)
            val indexArray = JSONArray().apply { indexes.values.forEach { put(it) } }
            val unchanged = previous != null && previous.getJSONArray("indexes").toString() == indexArray.toString()
            if (unchanged && !localEdits.hasIncompleteConflictArchive())
                return@use unchangedResult(checkNotNull(previous))
            val merged = plan("merge", JSONObject().put("account", client.account).put("indexes", indexArray))
            archiveConflicts(client,merged)
            if(unchanged) return@use unchangedResult(checkNotNull(previous))
            val refs = previous?.optJSONObject("refs")?.let { JSONObject(it.toString()) } ?: JSONObject()
            val catalog = buildCatalog(client, merged, previous?.getJSONObject("catalog"), refs)
            // Check the full merged catalog before changing the active local cache.
            val localIds = context.getSharedPreferences("browser-userscripts", Context.MODE_PRIVATE).all.values
                .mapNotNull { raw -> runCatching { ExtensionManager.localCanonicalId(JSONObject(raw as String)) }.getOrNull() }.toSet()
            val collisions = rows(catalog.getJSONArray("scripts")).count { it.getString("id") in localIds }
            val conflicts = merged.keys().asSequence().count { merged.getJSONObject(it).isNull("value") } + collisions
            store.commit(client.account, indexArray, catalog, refs, conflicts, admittedRevision)
            val followUp = previous == null && localEdits.seedUniqueLocalScripts(ScriptRepository(context))
            val held = localEdits.heldSeedCount()
            Result(true, conflicts + held, true, followUp)
        }
    }

    private fun unchangedResult(previous: JSONObject) = Result(false,previous.getInt("conflicts")+
        localEdits.heldSeedCount(),true)

    private fun merged(client: CenteralPortableClient,indexes: Map<String,JSONObject>): JSONObject =
        plan("merge",JSONObject().put("account",client.account).put("indexes",JSONArray(indexes.values.toList())))

    // Each choice is pinned to the exact conflict displayed from a fresh
    // account-bound roster and writer indexes, not a label or list position.
    private fun receipt(key: String,resolution: JSONObject)=
        ExtensionManager.digest(JSONObject().put("key",key).put("resolution",resolution).toString())

    private fun candidateBody(client: CenteralPortableClient,candidate: JSONObject,
                              history: JSONObject,receipt: String): ByteArray? {
        val value=candidate.getJSONObject("entry").getJSONObject("value")
        if(value.getString("kind") !in setOf("package","setting_blob"))return null
        val reference=value.getJSONObject("value")
        val archived=CenteralConflictArchive.candidate(history,receipt,candidate)?.optJSONArray("chunks")
        if(archived!=null)return CenteralConflictArchive.decode(reference,archived)
        check(candidate.getString("writer") in client.activeDevices) { "Retained version unavailable." }
        return client.readBlob(candidate.getString("writer"),reference)
    }

    /** Conflict-only persistence. A missing/revoked body keeps its exact
     * metadata and is not treated as deletion or a fabricated winner. */
    private fun archiveConflicts(client: CenteralPortableClient,merged: JSONObject) {
        val history=localEdits.conflictHistory()
        val incomplete=JSONArray()
        for(key in merged.keys()){
            val row=merged.getJSONObject(key)
            if(!row.isNull("value"))continue
            val resolution=row.getJSONObject("resolution")
            val receipt=receipt(key,resolution)
            val candidates=JSONArray()
            var missing=false
            for(candidate in rows(resolution.getJSONArray("candidates"))){
                val existing=CenteralConflictArchive.candidate(history,receipt,candidate)
                if(existing?.optJSONArray("chunks")!=null){candidates.put(existing);continue}
                val chunks=JSONArray()
                var available=true
                try{
                    val body=candidateBody(client,candidate,history,receipt)
                    if(body!=null)for(at in body.indices step CenteralPortableClient.CHUNK_BYTES)
                        chunks.put(CenteralLocalEdits.encode(body.copyOfRange(at,minOf(body.size,at+CenteralPortableClient.CHUNK_BYTES))))
                }catch(_:Exception){available=false;missing=true}
                candidates.put(JSONObject().put("writer",candidate.getString("writer"))
                    .put("entry",candidate.getJSONObject("entry")).put("chunks",if(available)chunks else JSONObject.NULL))
            }
            history.put(receipt,JSONObject().put("key",key).put("candidates",candidates))
            if(missing)incomplete.put(receipt)
        }
        localEdits.retainConflicts(history,incomplete)
    }

    fun review(): List<ConflictReview> {
        check(store.enabled)
        val previous=checkNotNull(store.snapshot())
        return CenteralPortableClient.connect(context,previous.getString("account")).use { client ->
            val indexes=rows(previous.getJSONArray("indexes")).associateBy{it.getString("writer")}.toMutableMap()
            for(writer in client.activeDevices){
                val current=client.readIndex(writer) ?: continue
                indexes[writer]?.let { plan("accept_index",JSONObject().put("previous",it).put("next",current)) }
                indexes[writer]=current
            }
            val merged=merged(client,indexes)
            val history=localEdits.conflictHistory()
            merged.keys().asSequence().filter{merged.getJSONObject(it).isNull("value")}.map{key ->
                val resolution=merged.getJSONObject(key).getJSONObject("resolution")
                val receipt=receipt(key,resolution)
                var complete=true
                val reviews=rows(resolution.getJSONArray("candidates")).map candidateReview@{candidate ->
                    val value=candidate.getJSONObject("entry").getJSONObject("value")
                    val result=runCatching{candidateBody(client,candidate,history,receipt)}
                    if(result.isFailure){complete=false;return@candidateReview CandidateReview(candidate.getString("writer"),"Version unavailable.",false)}
                    val body=result.getOrNull()
                    val detail=if(body==null)value.opt("value")?.toString().orEmpty() else if(body.size>256*1024)
                        "Large definition: "+value.getJSONObject("value").getString("sha256")
                    else if(value.getString("kind")=="package")
                        JSONObject(CenteralPortableClient.strictText(body)).getJSONObject("package").toString(2)
                    else CenteralPortableClient.strictText(body)
                    CandidateReview(candidate.getString("writer"),detail,value.getString("kind")!="tombstone")
                }
                ConflictReview(key,receipt,if(complete)reviews else reviews.map{it.copy(selectable=false)})
            }.toList()
        }
    }

    private fun stageChoice(client: CenteralPortableClient,indexes: Map<String,JSONObject>,choice: Choice) {
        val row=merged(client,indexes).getJSONObject(choice.key)
        check(row.isNull("value"))
        val resolution=row.getJSONObject("resolution")
        check(receipt(choice.key,resolution)==choice.receipt) { "Conflict changed. Refresh first." }
        val candidates=rows(resolution.getJSONArray("candidates"))
        val selected=candidates.single{it.getString("writer")==choice.writer}
        val value=selected.getJSONObject("entry").getJSONObject("value")
        check(value.getString("kind")!="tombstone")
        val retained=localEdits.conflictHistory()
        val history=JSONArray()
        var payload: String?=null
        candidates.forEach { candidate ->
            val body=candidateBody(client,candidate,retained,choice.receipt)
            val chunks=JSONArray()
            if(body!=null){
                for(at in body.indices step CenteralPortableClient.CHUNK_BYTES)
                    chunks.put(CenteralLocalEdits.encode(body.copyOfRange(at,minOf(body.size,at+CenteralPortableClient.CHUNK_BYTES))))
                if(candidate===selected)payload=CenteralPortableClient.strictText(body)
            }
            history.put(JSONObject().put("writer",candidate.getString("writer")).put("entry",candidate.getJSONObject("entry")).put("chunks",chunks))
        }
        localEdits.stageChoice(choice.key,choice.receipt,resolution,value,history,payload)
    }

    private fun publishLocal(client: CenteralPortableClient, indexes: MutableMap<String, JSONObject>, admittedRevision: Long) {
        val state = localEdits.publicationSnapshotOrNull() ?: return
        val pending = state.optJSONObject("pending")
        if (pending != null) {
            val actual = indexes[client.localDevice] ?: error("Previous Centeral write needs reconciliation.")
            val unchanged = plan("accept_index", JSONObject().put("previous", pending.getJSONObject("index"))
                .put("next", actual)).getBoolean("changed") == false
            check(unchanged) { "Previous Centeral write needs reconciliation." }
            localEdits.finish(state,pending.getJSONObject("consumed"))
        }
        val staged = localEdits.snapshot()
        val edits = staged.getJSONObject("edits")
        if (edits.length() == 0) return
        val seed = indexes.values.firstOrNull {
            it.getString("writer") != client.localDevice && it.getString("writer") in client.activeDevices &&
                it.getLong("sequence") > 0L && it.getJSONObject("records").has("auto_run")
        } ?: return
        // One exact seed recheck per publication session, not per record.
        if (!client.adoptDesktopSeed(seed.getString("writer"),seed)) return
        val own = indexes[client.localDevice] ?: plan("empty", JSONObject().put("account",client.account)
            .put("writer",client.localDevice))
        val journal = JSONObject()
        val contexts = staged.optJSONObject("contexts") ?: JSONObject()
        for (key in edits.keys()) journal.put(key,JSONObject().put("value",edits.get(key))
            .put("observed",contexts.opt(key) ?: JSONObject.NULL)
            .put("explicit_conflict_choice",staged.optJSONObject("choices")?.optBoolean(key) == true))
        val authored = plan("author_journal",JSONObject().put("index",own).put("edits",journal))
        val blocked = authored.getJSONArray("conflicts").let { array -> (0 until array.length()).map(array::getString).toSet() }
        val consumed = JSONObject()
        edits.keys().asSequence().filterNot { it in blocked }.forEach { consumed.put(it,edits.get(it)) }
        if (!authored.getBoolean("changed")) { localEdits.finish(staged,consumed);return }
        val index = authored.getJSONObject("index")
        val writes = JSONArray()
        val uploaded = mutableSetOf<String>()
        val previous = own.getJSONObject("records")
        val next = index.getJSONObject("records")
        fun stageBlob(reference: JSONObject, payload: ByteArray) {
            val hash=reference.getString("sha256")
            val bytes=reference.getInt("bytes")
            val parts=reference.getInt("parts")
            check(payload.size==bytes && parts==(bytes+CenteralPortableClient.CHUNK_BYTES-1)/CenteralPortableClient.CHUNK_BYTES)
            val actual=java.security.MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
            check(actual==hash)
            if (!uploaded.add(hash)) return
            repeat(parts) { part ->
                val from=part*CenteralPortableClient.CHUNK_BYTES
                val chunk=payload.copyOfRange(from,minOf(payload.size,from+CenteralPortableClient.CHUNK_BYTES))
                writes.put(JSONObject().put("key","writer/${client.localDevice}/blob/$hash/$part").put("data",CenteralLocalEdits.encode(chunk)))
            }
        }
        for (key in next.keys()) {
            val value=next.getJSONObject(key).getJSONObject("value")
            if(value.getString("kind") !in setOf("package","setting_blob"))continue
            val reference=value.getJSONObject("value")
            val prior=previous.optJSONObject(key)?.optJSONObject("value")?.optJSONObject("value")
            if(prior?.optString("sha256")==reference.getString("sha256"))continue
            val text=staged.getJSONObject("payloads").getString(reference.getString("sha256"))
            stageBlob(reference,text.toByteArray(Charsets.UTF_8))
        }
        val encoded=plan("encode_index",JSONObject().put("index",index))
        if(!encoded.isNull("blob")){
            val text=encoded.getString("blob")
            val head=JSONObject(encoded.getString("head"))
            stageBlob(head.getJSONObject("body").getJSONObject("value"),text.toByteArray(Charsets.UTF_8))
        }
        writes.put(JSONObject().put("key","writer/${client.localDevice}/index")
            .put("data",CenteralLocalEdits.encode(encoded.getString("head").toByteArray(Charsets.UTF_8))))
        localEdits.stage(staged,index,encoded.getString("head"),writes,consumed)
        for (row in rows(writes)) {
            check(store.enabled && store.revision == admittedRevision) { "Central synchronization retired." }
            check(client.write(row.getString("key"),CenteralLocalEdits.decode(row.getString("data"))) ==
                CenteralPortableClient.WriteOutcome.APPLIED) { "Centeral write needs reconciliation." }
        }
        val actual=checkNotNull(client.readIndex(client.localDevice))
        check(!plan("accept_index",JSONObject().put("previous",index).put("next",actual)).getBoolean("changed"))
        indexes[client.localDevice]=actual
        localEdits.finish(staged,consumed)
    }

    private fun buildCatalog(client: CenteralPortableClient, merged: JSONObject, prior: JSONObject?, refs: JSONObject): JSONObject {
        val oldScripts = prior?.getJSONArray("scripts")?.let(::rows).orEmpty().associateBy { it.getString("id") }
        val oldSettings = prior?.optJSONObject("data")?.optJSONObject("settings")
            ?: if(prior==null) ScriptRepository(context).legacyLocalSettings() else null
        val scripts = JSONArray()
        val settings = JSONObject()
        val resolvedSettings = JSONObject()
        val keys = merged.keys().asSequence().toList()
        val packageIds = keys.mapNotNull { key ->
            val parts = key.split('/')
            parts.getOrNull(1)?.takeIf { parts.size == 3 && parts[0] == "script" && parts[2] == "package" }
        }.toSet() + oldScripts.keys

        fun value(key: String) = merged.optJSONObject(key)?.optJSONObject("value")
        fun sameReference(left: JSONObject?, right: JSONObject): Boolean = left != null &&
            left.optString("sha256") == right.getString("sha256") && left.optInt("bytes", -1) == right.getInt("bytes") &&
            left.optInt("parts", -1) == right.getInt("parts")
        fun body(key: String, reference: JSONObject): ByteArray {
            // Equal-valued concurrent heads are interchangeable. An unavailable
            // chunk on one writer may be read from another admitted equal head.
            val candidates = merged.getJSONObject(key).getJSONObject("resolution").getJSONArray("candidates")
            for (candidate in rows(candidates)) {
                if (!sameReference(candidate.getJSONObject("entry").getJSONObject("value").optJSONObject("value"), reference))
                    continue
                if (candidate.getString("writer") !in client.activeDevices) continue
                try { return client.readBlob(candidate.getString("writer"), reference) } catch (_: Exception) { /* uncommitted */ }
            }
            error("Centeral script payload is pending.")
        }

        for (id in packageIds.sorted()) {
            val key = "script/$id/package"
            val record = value(key)
            // Conflict/tombstone: retain the previous local verified package.
            // There is no implicit deletion or forced conflict winner.
            val row = if (record?.optString("kind") == "package") {
                val reference = record.getJSONObject("value")
                val existing = oldScripts[id]
                if (existing != null && sameReference(refs.optJSONObject(key), reference)) JSONObject(existing.toString())
                else JSONObject(CenteralPortableClient.strictText(body(key, reference))).also {
                    require(it.getString("id") == id && it.has("package") && it.has("assets") && it.has("factory"))
                    refs.put(key, reference)
                }
            } else oldScripts[id]?.let { JSONObject(it.toString()) } ?: continue
            val enabled = value("script/$id/enabled")
                ?.takeIf { it.optString("kind") == "enabled" }?.getBoolean("value")
            row.put("enabled", enabled ?: oldScripts[id]?.optBoolean("enabled") ?: false)
            scripts.put(row)
            val priorSettings = oldSettings?.optString(id)?.takeIf { it.isNotBlank() }
            val combined = priorSettings?.let(::JSONObject) ?: JSONObject()
            val resolved = JSONObject()
            val prefix = "script/$id/setting/"
            for (settingKey in keys.filter { it.startsWith(prefix) }) {
                val setting = value(settingKey) ?: continue // conflict stays local
                val hex = settingKey.removePrefix(prefix)
                val bytes = ByteArray(hex.length / 2) { i -> hex.substring(i*2,i*2+2).toInt(16).toByte() }
                val name = CenteralPortableClient.strictText(bytes)
                when (setting.getString("kind")) {
                    "setting" -> {
                        combined.put(name, setting.get("value"))
                        resolved.put(name,setting.get("value"))
                        refs.remove(settingKey)
                    }
                    "setting_blob" -> {
                        val reference = setting.getJSONObject("value")
                        if (!combined.has(name) || !sameReference(refs.optJSONObject(settingKey), reference)) {
                            val decoded = plan("read_setting_blob", JSONObject().put("reference", reference)
                                .put("text", CenteralPortableClient.strictText(body(settingKey,reference))))
                            combined.put(name, decoded.get("value"))
                            refs.put(settingKey, reference)
                        }
                        resolved.put(name,combined.get(name))
                    }
                    // Do not remove pending local settings on a remote
                    // tombstone without an explicit conflict/deletion review.
                    "tombstone" -> Unit
                }
            }
            if (combined.length() > 0) settings.put(id,combined.toString())
            if (resolved.length() > 0) resolvedSettings.put(id,resolved)
        }
        val auto = value("auto_run")?.takeIf { it.optString("kind") == "auto_run" }?.getBoolean("value")
            ?: prior?.optBoolean("autoRun") ?: false
        return JSONObject().put("version",1).put("autoRun",auto).put("scripts",scripts)
            .put("data",JSONObject().put("settings",settings).put("centeralResolvedSettings",resolvedSettings))
    }
}
