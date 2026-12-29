package dev.aicore.app.phone.browser

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal object CenteralConflictArchive {
    fun candidate(history: JSONObject, receipt: String, candidate: JSONObject): JSONObject? {
        val rows=history.optJSONObject(receipt)?.optJSONArray("candidates") ?: return null
        return (0 until rows.length()).asSequence().map(rows::getJSONObject).firstOrNull {
            it.getString("writer")==candidate.getString("writer") &&
                it.getJSONObject("entry").toString()==candidate.getJSONObject("entry").toString()
        }
    }

    fun decode(reference: JSONObject, chunks: JSONArray): ByteArray {
        val size=reference.getInt("bytes");val parts=reference.getInt("parts")
        require(size in 1..64*1024*1024 && chunks.length()==parts &&
            parts==(size+CenteralPortableClient.CHUNK_BYTES-1)/CenteralPortableClient.CHUNK_BYTES)
        val bytes=ByteArray(size)
        repeat(parts){ part ->
            val from=part*CenteralPortableClient.CHUNK_BYTES
            val raw=CenteralLocalEdits.decode(chunks.getString(part))
            require(raw.size==minOf(CenteralPortableClient.CHUNK_BYTES,size-from))
            raw.copyInto(bytes,from)
        }
        val actual=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        check(actual==reference.getString("sha256"))
        return bytes
    }
}
