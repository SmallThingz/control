// SPDX-License-Identifier: MIT
package dev.aicore.app.phone.browser

import android.content.Context
import com.smallthingz.mysync.client.Call
import com.smallthingz.mysync.client.ControlPortableSession
import com.smallthingz.mysync.client.MySyncClient
import com.smallthingz.mysync.client.ProviderTrust
import com.smallthingz.mysync.client.Result as SyncResult
import dev.aicore.app.phone.PhoneBridgeNative
import org.json.JSONObject
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** The app's single semantic test seam. Production is exclusively the
 * installed-service AAR; no alternate transport is selected by the app. */
internal interface ControlPortableLease:Closeable {
    val account:String
    val localDevice:String
    val activeDevices:Set<String>
    fun read(key:String):SyncResult<ByteArray>
    fun write(key:String,payload:ByteArray):SyncResult<Unit>
    fun finish():SyncResult<Unit>
}
private class InstalledControlPortableLease(private val session:ControlPortableSession,
    private val awaitUnit:(Call<Unit>)->SyncResult<Unit>,private val awaitBytes:(Call<ByteArray>)->SyncResult<ByteArray>):ControlPortableLease {
    override val account=session.identity.account
    override val localDevice=session.identity.local
    override val activeDevices=session.activeDevices.toSet()
    override fun read(key:String)=awaitBytes(session.read(key))
    override fun write(key:String,payload:ByteArray)=awaitUnit(session.write(key,payload))
    override fun finish()=awaitUnit(session.finish(5_000))
    override fun close()=session.close()
}

/** One retained installed MySync service connection for the exact historical
 * Control portable resource. Provider owns framing/sealing/roster; the app
 * only keeps its shared merge/seed-adoption model. No legacy ContentResolver
 * requests, caller app ID, separate tunnel, or generic-mode fallback. */
internal class CenteralPortableClient internal constructor(
    private val session:ControlPortableLease,
    private val localPlan:(JSONObject)->JSONObject,
):Closeable {
    val account=session.account
    val localDevice=session.localDevice
    val activeDevices=session.activeDevices
    private var retired=false
    private var adopted=false
    enum class WriteOutcome { APPLIED, REJECTED, UNKNOWN }
    companion object {
        const val PERMISSION=MySyncClient.OWN_DATA_PERMISSION
        internal const val APP="app.smallthingz.control"
        internal const val CHUNK_BYTES=ControlPortableSession.CHUNK_BYTES
        private const val MAX_BLOB_BYTES=64*1024*1024
        private val identity=Regex("[a-f0-9]{64}")
        // Independently verified actual installed MySync17 current public
        // certificate (v2/v3 leaf and Android PM current signature match).
        private val trust=ProviderTrust("com.smallthingz.centeral","3866bc43d3dd58bc0cfa9c716a93aaa6f34abdfaa7315a3b924079397d1decfe")
        fun available(context:Context)=context.packageName==APP && MySyncClient.available(context,trust)
        private fun <T> await(call:Call<T>):SyncResult<T> = try {
            call.completion.toCompletableFuture().get()
        } catch (_:InterruptedException) {
            call.cancel(); Thread.currentThread().interrupt(); SyncResult.Unknown
        } catch (_:Exception) { call.cancel(); SyncResult.Unknown }
        fun connect(context:Context,expectedAccount:String?,localPlan:(JSONObject)->JSONObject=::plan):CenteralPortableClient {
            check(available(context)){"MySync service unavailable."}
            val app=context.applicationContext
            val observed=await(MySyncClient.inspect(app,trust))
            val actual=(observed as? SyncResult.Ok)?.value ?: error("MySync account unavailable.")
            check(expectedAccount==null||actual.account==expectedAccount){"MySync account changed."}
            val opened=await(ControlPortableSession.open(app,trust,actual))
            val retained=(opened as? SyncResult.Ok)?.value ?: error("MySync portable seed unavailable or owner changed.")
            return CenteralPortableClient(InstalledControlPortableLease(retained,::await,::await),localPlan)
        }
        internal fun writerFor(key:String):String?=ControlPortableSession.writerFor(key)
        internal fun strictText(bytes:ByteArray):String=Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
        internal fun plan(request:JSONObject):JSONObject {
            val reply=JSONObject(PhoneBridgeNative.portableSyncPlan(request.toString()) ?: error("Portable sync unavailable."))
            check(!reply.has("error")){"Portable sync record is invalid or needs review."}
            return reply.getJSONObject("value")
        }
        private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    }
    private fun retire(){if(!retired){retired=true;session.close()}}
    override fun close(){
        if(retired)return
        try { session.finish() } finally { retire() }
    }
    fun read(key:String):ByteArray? {
        check(!retired && requireNotNull(writerFor(key)) in activeDevices)
        return when(val reply=session.read(key)){
            is SyncResult.Ok->reply.value
            SyncResult.Absent->null
            else->{retire();error("MySync original portable read unavailable.")}
        }
    }

    fun readBlob(writer: String, reference: JSONObject): ByteArray {
        check(writer in activeDevices)
        val digest = reference.getString("sha256")
        val bytes = reference.getInt("bytes")
        val parts = reference.getInt("parts")
        require(identity.matches(digest) && bytes in 1..MAX_BLOB_BYTES &&
            parts == (bytes + CHUNK_BYTES - 1) / CHUNK_BYTES)
        val result = ByteArray(bytes)
        repeat(parts) { part ->
            val start = part * CHUNK_BYTES
            val chunk = read("writer/$writer/blob/$digest/$part") ?: error("Portable payload pending.")
            check(chunk.size == minOf(CHUNK_BYTES, bytes - start))
            chunk.copyInto(result, start)
        }
        check(sha(result) == digest) { "Portable payload changed." }
        return result
    }

    fun readIndex(writer: String): JSONObject? {
        val headBytes = read("writer/$writer/index") ?: return null
        val head = localPlan(JSONObject().put("op", "decode_head").put("account", account)
            .put("writer", writer).put("text", strictText(headBytes)))
        val body = head.getJSONObject("body")
        return when (body.getString("kind")) {
            "inline" -> body.getJSONObject("value")
            "blob" -> localPlan(JSONObject().put("op", "open_index").put("head", head)
                .put("text", strictText(readBlob(writer, body.getJSONObject("value")))))
            else -> error("Portable writer index invalid.")
        }
    }

    /** At least one real replicated desktop seed must first be verified.
     * Account-private sealed read and shared index decoding verify its exact
     * account/app/resource/roster context without RegisterApp/RegisterResource. */
    fun adoptDesktopSeed(writer: String, acceptedIndex: JSONObject): Boolean {
        require(writer != localDevice && writer in activeDevices)
        val current = readIndex(writer) ?: return false
        if (current.getString("account") != account || current.getString("writer") != writer ||
            current.getLong("sequence") <= 0L || !current.getJSONObject("records").has("auto_run")) return false
        // The shared merge layer validates monotonicity and the approved index;
        // equality of the exact JSON value is checked through that same model.
        val unchanged = localPlan(JSONObject().put("op", "accept_index").put("previous", acceptedIndex)
            .put("next", current)).getBoolean("changed") == false
        if (!unchanged) return false
        adopted = true
        return true
    }

    /** The caller first durably retains its original intended record. A lost
     * response after dispatch is Unknown and retires this session; no replay. */
    fun write(key:String,payload:ByteArray):WriteOutcome {
        check(!retired&&adopted&&writerFor(key)==localDevice&&payload.size<=CHUNK_BYTES)
        return when(session.write(key,payload)){
            is SyncResult.Ok->WriteOutcome.APPLIED
            SyncResult.Rejected->{retire();WriteOutcome.REJECTED}
            else->{retire();WriteOutcome.UNKNOWN}
        }
    }
}
