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

    @Test fun exactCrossPlatformEnvelopeRejectsDifferentKeyAndOversizedData() {
        val key = "writer/$writer/blob/$digest/4294967295"
        val payload = byteArrayOf(0, -1, 42, -128)
        val frame = CenteralPortableClient.envelope(key, payload)
        assertArrayEquals("CCS1".toByteArray(), frame.copyOfRange(0,4))
        assertEquals(key.length, (frame[4].toInt() and 255) * 256 + (frame[5].toInt() and 255))
        assertArrayEquals(payload, CenteralPortableClient.openEnvelope(key,frame))
        assertThrows(IllegalArgumentException::class.java) {
            CenteralPortableClient.openEnvelope(key.replace(writer,other),frame)
        }
        assertNull(CenteralPortableClient.writerFor("writer/$writer/blob/$digest/4294967296"))
        assertNull(CenteralPortableClient.writerFor("writer/$writer/blob/$digest/01"))
        assertNull(CenteralPortableClient.writerFor("writer/$writer/blob/$digest/-1"))
        assertThrows(IllegalArgumentException::class.java) {
            CenteralPortableClient.envelope(key,ByteArray(CenteralPortableClient.CHUNK_BYTES+1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CenteralPortableClient.openEnvelope(key,frame.clone().apply { this[0]=0 })
        }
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
