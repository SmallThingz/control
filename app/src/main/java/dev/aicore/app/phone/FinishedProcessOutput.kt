package dev.aicore.app.phone

import java.security.MessageDigest
import org.json.JSONObject

internal enum class ProcessOutputEnd(val wire: String) {
    EOF("eof"),
    READ_ERROR("read_error");

    companion object {
        fun parse(frame: JSONObject): ProcessOutputEnd? {
            if (!frame.has("output_end")) return null
            val value = frame.opt("output_end")
            return entries.firstOrNull { it.wire == value } ?: error("Invalid process output end")
        }
    }
}

internal fun processResultForBridge(report: JSONObject?, outputEndSupported: Boolean): JSONObject? =
    if (!outputEndSupported && report?.has("output_end") == true)
        JSONObject(report.toString()).apply { remove("output_end") }
    else report

/** Bounded output transferred from a reaped worker before it releases its sockets. */
internal class FinishedProcessOutput private constructor(
    private val text: String,
    private val replacementWidths: String,
    private val lostBefore: Long,
    val outputEnd: ProcessOutputEnd?,
    private val acceptedSeq: Long?,
    private val deliveredSeq: Long?,
    private val inputError: JSONObject?,
    private val lastInputDigest: ByteArray?,
    private val termination: PhoneProcesses.Termination,
) {
    fun reply(frame: JSONObject): JSONObject = when (frame.getString("op")) {
        "read" -> read(frame.getLong("cursor"), frame.optInt("limit", 8192))
        "stop" -> JSONObject().put("type", "stopped").putExit()
        else -> input(frame)
    }

    private fun read(requested: Long, limit: Int): JSONObject {
        val cursor = maxOf(requested, lostBefore)
        var offset = lostBefore
        var replacement = 0
        var index = 0
        var encodedBytes = 0
        var pageStart = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val rawBytes = if (codePoint == 0xfffd) replacementWidths[replacement++].digitToInt()
                else utf8Width(codePoint)
            val next = offset + rawBytes
            if (offset < cursor) {
                if (next > cursor) return error("invalid_cursor")
                pageStart = index + Character.charCount(codePoint)
            } else {
                val cost = when (codePoint) {
                    '"'.code, '\\'.code, '/'.code, 8, 9, 10, 12, 13 -> 2
                    in 0..31 -> 6
                    else -> utf8Width(codePoint)
                }
                if (next - cursor > limit || encodedBytes + cost > maxEncodedTextBytes) break
                encodedBytes += cost
            }
            offset = next
            index += Character.charCount(codePoint)
        }
        if (offset < cursor) return error("invalid_cursor")
        return JSONObject().put("type", "read").put("text", text.substring(pageStart, index))
            .put("cursor", cursor).put("next_cursor", offset).put("lost_before", lostBefore)
            .put("running", false).put("output_closed", true)
            .put("output_end", outputEnd?.wire)
            .put("accepted_seq", acceptedSeq ?: JSONObject.NULL)
            .put("delivered_seq", deliveredSeq ?: JSONObject.NULL)
            .put("input_error", inputError ?: JSONObject.NULL)
            .putExit()
    }

    private fun input(frame: JSONObject): JSONObject {
        val seq = frame.getLong("seq")
        val digest = if (frame.getString("op") == "write") {
            MessageDigest.getInstance("SHA-256").digest(frame.getString("text").toByteArray(Charsets.UTF_8))
        } else null
        if (seq == acceptedSeq && when {
                digest == null -> lastInputDigest == null
                lastInputDigest == null -> false
                else -> MessageDigest.isEqual(digest, lastInputDigest)
            }) return JSONObject().put("type", "ack").put("seq", seq)
        return error(if (seq == (acceptedSeq ?: -1) + 1) "input_closed" else "invalid_sequence")
    }

    private fun JSONObject.putExit() =
        put("exit_code", termination.exitCode ?: JSONObject.NULL)
            .put("signal", termination.signal ?: JSONObject.NULL)

    private fun error(reason: String) = JSONObject().put("type", "error").put("error", reason)

    companion object {
        private const val maxRetainedBytes = 64 * 1024
        private const val maxRawOffset = (1L shl 53) - 1
        private const val maxEncodedTextBytes = 28 * 1024 - 512

        fun parse(frame: JSONObject, termination: PhoneProcesses.Termination): FinishedProcessOutput {
            check(frame.getString("type") == "snapshot")
            check(frame.nullableOffset("exit_code") == termination.exitCode?.toLong())
            check(frame.nullableOffset("signal") == termination.signal?.toLong())
            val text = frame.getString("text")
            val outputEnd = ProcessOutputEnd.parse(frame)
            val widths = frame.getString("replacement_widths")
            check(widths.length <= maxRetainedBytes && widths.all { it in '1'..'3' })
            check(widths.length == text.count { it == '\ufffd' })
            val retainedBytes = text.toByteArray(Charsets.UTF_8).size - 3 * widths.length +
                widths.sumOf { it.digitToInt() }
            val lost = checkNotNull(frame.nullableOffset("lost_before"))
            check(retainedBytes in 0..maxRetainedBytes && lost + retainedBytes <= maxRawOffset)
            val accepted = frame.nullableOffset("accepted_seq")
            val delivered = frame.nullableOffset("delivered_seq")
            check(delivered == null || accepted != null && delivered <= accepted)
            val inputError = if (frame.isNull("input_error")) null else frame.getJSONObject("input_error")
            if (inputError != null) {
                val errorSeq = checkNotNull(inputError.nullableOffset("seq"))
                check(inputError.getString("error") == "write_failed" &&
                    accepted != null && errorSeq <= accepted && (delivered == null || delivered < errorSeq))
            }
            val digest = if (frame.isNull("last_input_sha256")) null else {
                val bytes = frame.getJSONArray("last_input_sha256")
                check(accepted != null && bytes.length() == 32)
                ByteArray(bytes.length()) { index ->
                    val byte = bytes.getInt(index)
                    check(byte in 0..255)
                    byte.toByte()
                }
            }
            return FinishedProcessOutput(text, widths, lost, outputEnd, accepted, delivered, inputError, digest, termination)
        }

        private fun JSONObject.nullableOffset(name: String): Long? = when (val value = get(name)) {
            JSONObject.NULL -> null
            is Int -> value.toLong()
            is Long -> value
            else -> error("Invalid worker snapshot")
        }?.also { check(it in 0..maxRawOffset) }

        private fun utf8Width(codePoint: Int): Int = when {
            codePoint <= 0x7f -> 1
            codePoint <= 0x7ff -> 2
            codePoint <= 0xffff -> 3
            else -> 4
        }
    }
}
