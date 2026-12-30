package dev.aicore.app.phone.browser

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, manifest = Config.NONE, sdk = [35])
class CenteralPortableSyncTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val account = "a".repeat(64)
    private val writer = "b".repeat(64)
    private val other = "c".repeat(64)
    private val digest = "d".repeat(64)

    // CCS1 key-binding/encryption now belongs to the one actual provider
    // mode5 actor. App uses the shared AAR's exact writer grammar only.
    @Test fun sharedPortableWriterGrammarRejectsInvalidKeys() {
        assertEquals(writer,CenteralPortableClient.writerFor("writer/$writer/blob/$digest/4294967295"))
        assertEquals(other,CenteralPortableClient.writerFor("writer/$other/index"))
        assertNull(CenteralPortableClient.writerFor("writer/$writer/blob/$digest/4294967296"))
        assertNull(CenteralPortableClient.writerFor("writer/$writer/blob/$digest/01"))
        assertNull(CenteralPortableClient.writerFor("writer/$writer/blob/$digest/-1"))
        assertNull(CenteralPortableClient.writerFor("writer/$writer/index/extra"))
    }

    private val origin = "https://fixture.invalid"
    private val id = ScriptRepository.siteId(origin,"fixture","Desktop current")
    private fun catalog(source: String) = JSONObject().put("version",1).put("autoRun",true)
        .put("scripts",JSONArray().put(JSONObject().put("id",id).put("enabled",true)
            .put("package",JSONObject().put("origin",origin).put("name","Desktop current")
                .put("namespace","fixture").put("runAt","document_idle").put("allFrames",false)
                .put("entry","main.js").put("files",JSONArray().put(JSONObject().put("path","main.js").put("source",source))))
            .put("assets",JSONObject()).put("factory","(api,preflight)=>({})")))
    private fun refs(value: String) = JSONObject().put("script/$id/package",JSONObject().put("sha256",value))

    @Test fun completeSeedPreservesOldCacheAndRequiresExplicitExactLocalApproval() {
        val store = CenteralScriptSyncStore(context)
        val legacy = java.io.File(context.filesDir,"script-sync.json")
        legacy.writeText(catalog("legacy cache").toString())
        val original=legacy.readBytes()
        store.select(true)
        assertEquals("legacy cache",ScriptRepository(context).selectedCatalog()!!
            .getJSONArray("scripts").getJSONObject(0).getJSONObject("package")
            .getJSONArray("files").getJSONObject(0).getString("source"))
        val revision=store.revision
        store.commit(account,JSONArray(),catalog("desktop current"),refs(digest),0,revision)
        assertArrayEquals(original,legacy.readBytes())
        val row=ScriptRepository(context).entries().getValue(id)
        assertEquals(digest,row.getString("centeralDefinitionDigest"))
        assertTrue(row.getBoolean("enabled")) // portable desired setting, not execution approval
        assertFalse(store.approved(id,digest))
        store.activate(id,digest,true)
        assertTrue(store.approved(id,digest))
        val next="e".repeat(64)
        store.commit(account,JSONArray(),catalog("new remote definition"),refs(next),0,revision)
        assertFalse(store.approved(id,next))
        assertEquals(next,ScriptRepository(context).entries().getValue(id).getString("centeralDefinitionDigest"))
        // Missing metadata cannot fall back to default enabled.
        store.commit(account,JSONArray(),catalog("missing digest"),JSONObject(),0,revision)
        assertEquals("",ScriptRepository(context).entries().getValue(id).getString("centeralDefinitionDigest"))
        assertFalse(store.approved(id,""))
        assertArrayEquals(original,legacy.readBytes())
    }

    @Test fun settledPortableFieldsOverlayOnlyTheirOwnNonPendingValues() {
        val local=JSONObject().put("sharedSettings",JSONObject().put("color","old").put("speed",3)
            .put("password","local-only").put("conflicted","local-draft").toString())
            .put(origin,JSONObject().put("settings","site-only"))
        val remote=JSONObject().put("color","desktop current").put("speed",7)
        val effective=CenteralSettingsOverlay.merge(JSONObject(local.toString()),remote,setOf("speed"))
        val shared=JSONObject(effective.getString("sharedSettings"))
        assertEquals("desktop current",shared.getString("color"))
        assertEquals(3,shared.getInt("speed"))
        assertEquals("local-only",shared.getString("password"))
        assertEquals("local-draft",shared.getString("conflicted"))
        assertEquals("site-only",effective.getJSONObject(origin).getString("settings"))
        assertEquals("old",JSONObject(local.getString("sharedSettings")).getString("color"))
    }

    @Test fun configuredLegacyUpgradePausesBeforeOpeningEncryptedProfileOrNetwork() {
        val profile=java.io.File(context.noBackupFilesDir,"userscript-pull")
        val original=byteArrayOf(12,9,0,-1) // owned synthetic opaque profile; cannot decrypt
        profile.writeBytes(original)
        val legacy=java.io.File(context.filesDir,"script-sync.json")
        legacy.writeText(catalog("legacy cached selection").toString())
        val prior=legacy.readBytes()
        val store=CenteralScriptSyncStore(context)
        assertFalse(store.selected)
        assertFalse(ScriptAutoSync(context).refresh())
        assertTrue(store.selected)
        assertFalse(store.enabled)
        assertTrue(ScriptAutoSync(context).active)
        assertArrayEquals(original,profile.readBytes())
        assertArrayEquals(prior,legacy.readBytes())
        assertFalse(store.prepareMigration(true))
        assertNull(store.snapshot())
    }

    @Test fun conflictArchiveRetainsExactBodiesAndUnavailableMetadata() {
        val journal=CenteralLocalEdits(context)
        val body=ByteArray(CenteralPortableClient.CHUNK_BYTES+3){(it%251).toByte()}
        val hash=java.security.MessageDigest.getInstance("SHA-256").digest(body).joinToString(""){"%02x".format(it)}
        val reference=JSONObject().put("sha256",hash).put("bytes",body.size).put("parts",2)
        val entry=JSONObject().put("clock",JSONObject().put(writer,1)).put("value",JSONObject().put("kind","package").put("value",reference))
        val candidate=JSONObject().put("writer",writer).put("entry",entry)
        val receipt="owned-conflict-receipt"
        val retained=JSONObject(candidate.toString()).put("chunks",JSONObject.NULL)
        val history=JSONObject().put(receipt,JSONObject().put("key","script/$id/package").put("candidates",JSONArray().put(retained)))
        journal.retainConflicts(history,JSONArray().put(receipt))
        assertTrue(journal.hasIncompleteConflictArchive())
        assertTrue(CenteralConflictArchive.candidate(journal.conflictHistory(),receipt,candidate)!!.isNull("chunks"))
        val chunks=JSONArray().put(CenteralLocalEdits.encode(body.copyOfRange(0,CenteralPortableClient.CHUNK_BYTES)))
            .put(CenteralLocalEdits.encode(body.copyOfRange(CenteralPortableClient.CHUNK_BYTES,body.size)))
        retained.put("chunks",chunks)
        journal.retainConflicts(history,JSONArray())
        assertFalse(journal.hasIncompleteConflictArchive())
        val exact=CenteralConflictArchive.candidate(journal.conflictHistory(),receipt,candidate)!!.getJSONArray("chunks")
        assertArrayEquals(body,CenteralConflictArchive.decode(reference,exact))
        val bad=JSONArray(exact.toString()).put(1,CenteralLocalEdits.encode(byteArrayOf(1,2,3)))
        assertThrows(IllegalStateException::class.java){CenteralConflictArchive.decode(reference,bad)}
        val different=JSONObject(candidate.toString()).put("writer",other)
        assertNull(CenteralConflictArchive.candidate(journal.conflictHistory(),receipt,different))
    }

    @Test fun settledLargeJournalSkipsAllThreeOldIdleCopiesWithoutChangingBytes() {
        var copies=0
        var chars=0L
        val journal=CenteralLocalEdits(context) { text ->
            copies++
            chars+=text.length
            JSONObject(text)
        }
        val state=journal.snapshot()
        // A fabricated retained conflict archive. Its body is valid bounded
        // base64 chunks, not a real script, user record or network request.
        val chunks=JSONArray()
        val body=ByteArray(CenteralPortableClient.CHUNK_BYTES){(it%251).toByte()}
        val chunk=CenteralLocalEdits.encode(body)
        repeat((4*1024*1024+chunk.length-1)/chunk.length){chunks.put(chunk)}
        val history=JSONObject().put("fixture",JSONObject().put("candidates",
            JSONArray().put(JSONObject().put("chunks",chunks))))
        state.put("conflictHistory",history).put("localSeedHeld",JSONArray().put("held"))
        journal.save(state)
        val file=java.io.File(context.noBackupFilesDir,"centeral-script-edits-v1.json")
        val before=file.readBytes()
        val modified=file.lastModified()
        copies=0;chars=0
        // Exact old settled publishLocal + unchangedResult journal read
        // sequence, using the real detached snapshot implementation.
        repeat(10) {
            assertNull(journal.snapshot().optJSONObject("pending"))
            assertEquals(0,journal.snapshot().getJSONObject("edits").length())
            assertEquals(1,journal.snapshot().getJSONArray("localSeedHeld").length())
        }
        assertEquals(30,copies)
        assertEquals(30L*before.size,chars)
        copies=0;chars=0
        repeat(10) {
            assertNull(journal.publicationSnapshotOrNull())
            assertEquals(1,journal.heldSeedCount())
        }
        assertEquals(0,copies)
        assertEquals(0L,chars)

        // Exercise the actual receive path (not a simulated copy sequence):
        // previous last-known catalog exists and authenticated writer reads
        // can be absent during replication. Prior rows are retained exactly.
        // The real semantic client seam never opens an installed service here.
        val store=CenteralScriptSyncStore(context)
        store.select(true)
        val prior=JSONObject().put("account",account).put("writer",other).put("sequence",1)
            .put("records",JSONObject().put("auto_run",JSONObject()))
        store.commit(account,JSONArray().put(prior),catalog("fixture settled"),refs(digest),2,store.revision)
        val priorCatalog=store.file.readFully()
        var reads=0;var writes=0;var finishes=0;var closes=0
        val sync=CenteralScriptSync(context,journal) { _, expected ->
            assertEquals(account,expected)
            val lease=object:ControlPortableLease {
                override val account=this@CenteralPortableSyncTest.account
                override val localDevice=writer
                override val activeDevices=setOf(writer,other)
                override fun read(key:String):com.smallthingz.mysync.client.Result<ByteArray> {
                    assertTrue(key=="writer/$writer/index" || key=="writer/$other/index")
                    reads++
                    return com.smallthingz.mysync.client.Result.Absent
                }
                override fun write(key:String,payload:ByteArray):com.smallthingz.mysync.client.Result<Unit> {
                    writes++
                    error("Settled receive must not write")
                }
                override fun finish():com.smallthingz.mysync.client.Result<Unit> {
                    finishes++
                    return com.smallthingz.mysync.client.Result.Ok(Unit)
                }
                override fun close(){closes++}
            }
            CenteralPortableClient(lease) { error("Absent writer receipt must not invoke a native planner") }
        }
        repeat(10) { assertEquals(CenteralScriptSync.Result(false,3,true),sync.receive()) }
        assertEquals(20,reads)
        assertEquals(0,writes)
        assertEquals(10,finishes)
        assertEquals(10,closes)
        assertEquals(0,copies)
        assertEquals(0L,chars)
        assertArrayEquals(priorCatalog,store.file.readFully())
        assertArrayEquals(before,file.readBytes())
        assertEquals(modified,file.lastModified())
    }

    @Test fun pendingAndEditedJournalStillReturnExactDetachedSnapshots() {
        val journal=CenteralLocalEdits(context)
        val state=journal.snapshot()
        val pending=JSONObject().put("index",JSONObject()).put("consumed",JSONObject())
        state.put("pending",pending)
        journal.save(state)
        val observed=journal.publicationSnapshotOrNull()!!
        assertEquals(pending.toString(),observed.getJSONObject("pending").toString())
        observed.remove("pending")
        assertNotNull(CenteralLocalEdits(context).publicationSnapshotOrNull()!!.optJSONObject("pending"))
        // The existing durable finish is the only operation that removes
        // pending. A new explicit edit still requires a detached snapshot.
        journal.finish(journal.snapshot(),JSONObject())
        assertNull(journal.publicationSnapshotOrNull())
        val edited=journal.snapshot()
        val edit=JSONObject().put("kind","auto_run").put("value",true)
        edited.getJSONObject("edits").put("auto_run",edit)
        journal.save(edited)
        val detached=journal.publicationSnapshotOrNull()!!
        detached.getJSONObject("edits").remove("auto_run")
        assertEquals(edit.toString(),journal.publicationSnapshotOrNull()!!
            .getJSONObject("edits").getJSONObject("auto_run").toString())
    }

    @Test fun idleProjectionDoesNotHideMalformedMandatoryEdits() {
        val journal=CenteralLocalEdits(context)
        val file=java.io.File(context.noBackupFilesDir,"centeral-script-edits-v1.json")
        // Persist an owned malformed fixture before this context's first
        // journal access; no production save validation is relaxed.
        file.writeText(JSONObject().put("version",1).toString())
        assertThrows(org.json.JSONException::class.java){journal.publicationSnapshotOrNull()}
    }

    @Test fun retiredModeCannotPublishAnAtomicReplacement() {
        val store=CenteralScriptSyncStore(context)
        store.select(true)
        val revision=store.revision
        store.commit(account,JSONArray(),catalog("qualified"),refs(digest),0,revision)
        val before=store.file.readFully()
        store.select(false)
        assertThrows(IllegalStateException::class.java) {
            store.commit(account,JSONArray(),catalog("stale worker"),refs("e".repeat(64)),0,revision)
        }
        assertArrayEquals(before,store.file.readFully())
    }
}
