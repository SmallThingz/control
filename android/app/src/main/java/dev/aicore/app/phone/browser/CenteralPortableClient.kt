package dev.aicore.app.phone.browser

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import dev.aicore.app.phone.PhoneBridgeNative
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** The release package alone may bind this account-private Control resource.
 * Provider authority, Android permission, account and runtime generation all
 * precede reads. This is not a general Centeral request or credentials API. */
internal class CenteralPortableClient private constructor(
    private val context: Context,
    val account: String,
    private val generation: String,
    val localDevice: String,
    val activeDevices: Set<String>,
    private val localPlan: (JSONObject)->JSONObject,
) {
    private var retired = false
    private var adopted = false

    enum class WriteOutcome { APPLIED, REJECTED, UNKNOWN }

    companion object {
        const val PERMISSION = "com.smallthingz.centeral.permission.USE_PROVIDER"
        internal const val APP = "app.smallthingz.control"
        private const val PROVIDER_PACKAGE = "com.smallthingz.centeral"
        internal const val RESOURCE = "account-only-v1:control.browser-sync.v1"
        internal const val CHUNK_BYTES = 49_152
        private const val MAX_SEALED = CHUNK_BYTES + 1024
        private const val MAX_WRITERS = 128
        private const val MAX_BLOB_BYTES = 64 * 1024 * 1024
        private val provider = Uri.parse("content://com.smallthingz.centeral.ipc")
        private val identity = Regex("[a-f0-9]{64}")
        private val keyPattern = Regex("writer/([a-f0-9]{64})/(?:index|blob/[a-f0-9]{64}/(?:0|[1-9][0-9]{0,9}))")

        fun available(context: Context) =
            context.packageName == APP && context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

        private fun call(context: Context, owner: Pair<String, String>?, request: JSONObject): JSONObject {
            check(available(context)) { "Centeral permission is required." }
            val extras = Bundle().apply {
                putString("app_id", APP)
                putString("request", request.toString())
                owner?.let { (account, generation) ->
                    putString("expected_account", account)
                    putString("expected_provider_generation", generation)
                }
            }
            // Never render Provider exception text: it can include private IPC data.
            return try {
                val response = context.contentResolver.call(provider,
                    if (owner == null) "request" else "request_for_owner", null, extras)
                    ?.getString("response") ?: error("No Centeral response")
                require(response.length <= 1_000_000)
                JSONObject(response).also {
                    if (owner != null) check(it.getString("provider_generation") == owner.second)
                }
            } catch (_: Exception) {
                error("Centeral unavailable or account changed.")
            }
        }

        /** The desktop creates the seed. Android never registers or recreates a
         * missing app/resource; a missing seed is a retryable setup state. */
        fun connect(context: Context, expectedAccount: String?, localPlan: (JSONObject)->JSONObject = ::plan): CenteralPortableClient {
            val app = context.applicationContext
            val packages = app.packageManager
            val endpoint = packages.resolveContentProvider(checkNotNull(provider.authority), 0)
            check(endpoint?.packageName == PROVIDER_PACKAGE &&
                packages.getPermissionInfo(PERMISSION, 0).packageName == PROVIDER_PACKAGE) { "Centeral is unavailable." }
            val response = call(app, null, JSONObject().put("operation", "get_identity"))
            check(response.getString("result") == "identity")
            val account = response.getJSONObject("data").getString("public_key")
            val generation = response.getString("provider_generation")
            check(identity.matches(account) && identity.matches(generation))
            check(expectedAccount == null || account == expectedAccount) { "Centeral account changed." }
            val owner = account to generation
            val roster = call(app, owner, JSONObject().put("operation", "list_app_data_devices"))
            check(roster.getString("result") == "devices")
            val rows = roster.getJSONArray("data")
            check(rows.length() in 1..MAX_WRITERS)
            val all = mutableSetOf<String>()
            val active = mutableSetOf<String>()
            var current: String? = null
            repeat(rows.length()) { i ->
                val row = rows.getJSONObject(i)
                val id = row.getString("id")
                check(identity.matches(id) && all.add(id))
                val revoked = row.getBoolean("revoked")
                if (!revoked) active += id
                if (row.getBoolean("current")) {
                    check(!revoked && current == null)
                    current = id
                }
            }
            return CenteralPortableClient(app, account, generation, checkNotNull(current), active.toSet(),localPlan)
        }

        internal fun writerFor(key: String): String? {
            val match = keyPattern.matchEntire(key) ?: return null
            if ("/blob/" in key && (key.substringAfterLast('/').toULongOrNull() ?: return null) > UInt.MAX_VALUE.toULong())
                return null
            return match.groupValues[1]
        }

        /** Exact agreed Central helper CCS1 key-binding envelope. */
        internal fun envelope(key: String, payload: ByteArray): ByteArray {
            require(writerFor(key) != null && payload.size <= CHUNK_BYTES)
            val name = key.toByteArray(Charsets.UTF_8)
            return ByteBuffer.allocate(6 + name.size + payload.size)
                .put(byteArrayOf(67, 67, 83, 49)).putShort(name.size.toShort()).put(name).put(payload).array()
        }

        internal fun openEnvelope(key: String, bytes: ByteArray): ByteArray {
            require(writerFor(key) != null && bytes.size in 6..MAX_SEALED)
            val name = key.toByteArray(Charsets.UTF_8)
            val source = ByteBuffer.wrap(bytes)
            val magic = ByteArray(4).also { source.get(it) }
            require(magic.contentEquals(byteArrayOf(67, 67, 83, 49)))
            val count = source.short.toInt() and 0xffff
            require(count == name.size && source.remaining() >= count)
            val actual = ByteArray(count).also { source.get(it) }
            require(actual.contentEquals(name) && source.remaining() <= CHUNK_BYTES)
            return ByteArray(source.remaining()).also { source.get(it) }
        }

        internal fun strictText(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()

        internal fun plan(request: JSONObject): JSONObject {
            val reply = JSONObject(PhoneBridgeNative.portableSyncPlan(request.toString())
                ?: error("Portable sync unavailable."))
            check(!reply.has("error")) { "Portable sync record is invalid or needs review." }
            return reply.getJSONObject("value")
        }

        private fun array(bytes: ByteArray) = JSONArray().apply { bytes.forEach { put(it.toInt() and 255) } }
        private fun byteArray(rows: JSONArray): ByteArray {
            require(rows.length() <= MAX_SEALED)
            return ByteArray(rows.length()) { i ->
                val value = rows.get(i)
                require(value is Number && value.toDouble() == value.toInt().toDouble() && value.toInt() in 0..255)
                value.toInt().toByte()
            }
        }
        private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }

    private fun request(operation: String, extras: JSONObject = JSONObject()): JSONObject {
        check(!retired)
        return call(context, account to generation, extras.put("operation", operation))
    }

    private fun resource(key: String? = null) = JSONObject().put("resource_id", RESOURCE).apply {
        if (key != null) put("key", key)
    }

    fun read(key: String): ByteArray? {
        check(requireNotNull(writerFor(key)) in activeDevices)
        val response = request("kv_get", resource(key))
        if (response.getString("result") != "value") error("Centeral scripts are not available yet.")
        if (response.isNull("data")) return null
        val sealed = byteArray(response.getJSONArray("data"))
        val opened = request("open_app_data", resource().put("value", array(sealed)))
        check(opened.getString("result") == "value")
        return openEnvelope(key, byteArray(opened.getJSONArray("data")))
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
    fun write(key: String, payload: ByteArray): WriteOutcome {
        check(adopted && writerFor(key) == localDevice && payload.size <= CHUNK_BYTES)
        val sealed = try {
            val reply = request("seal_app_data", resource().put("value", array(envelope(key, payload))))
            check(reply.getString("result") == "value")
            byteArray(reply.getJSONArray("data"))
        } catch (_: Exception) { retired = true; return WriteOutcome.REJECTED }
        return try {
            val response = request("kv_put", resource(key).put("value", array(sealed)))
            if (response.getString("result") == "applied") WriteOutcome.APPLIED
            else { retired = true; WriteOutcome.UNKNOWN }
        } catch (_: Exception) { retired = true; WriteOutcome.UNKNOWN }
    }
}
