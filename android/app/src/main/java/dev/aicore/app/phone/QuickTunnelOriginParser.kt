package dev.aicore.app.phone

import org.json.JSONObject
import org.json.JSONTokener
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Reads the pinned cloudflared 2026.10.7 quick-tunnel announcement, never arbitrary log URLs.
 * The connector selects --output json. Input is bounded and is never persisted or logged.
 * An origin is discovery evidence only: it does not activate authentication or prove readiness.
 * One instance belongs to one child and is fed by its single output reader.
 */
internal class QuickTunnelOriginParser {
    enum class Failure { LINE_TOO_LONG, OUTPUT_LIMIT, INVALID_RECORD, INVALID_ORIGIN, CONFLICTING_ORIGIN, NO_ORIGIN, RATE_LIMITED }

    var origin: String? = null
        private set
    var failure: Failure? = null
        private set

    private val line = ByteArray(MAX_LINE_BYTES)
    private var length = 0
    private var scanned = 0
    private var expectingOrigin = false
    private var finished = false

    fun accept(bytes: ByteArray, count: Int = bytes.size) {
        require(count in 0..bytes.size)
        if (finished || failure != null) return
        for (index in 0 until count) {
            if (scanned == MAX_DISCOVERY_BYTES) {
                if (origin == null) failure = Failure.OUTPUT_LIMIT
                // Continue draining the child outside this parser without retaining more log data.
                finished = true
                line.fill(0)
                length = 0
                return
            }
            scanned++
            val byte = bytes[index]
            if (byte == 10.toByte()) {
                consumeLine()
                line.fill(0, 0, length)
                length = 0
                if (failure != null) return
            } else {
                if (length == line.size) {
                    failure = Failure.LINE_TOO_LONG
                    line.fill(0)
                    length = 0
                    return
                }
                line[length++] = byte
            }
        }
    }

    fun finish() {
        // EOF can terminate a provisioning diagnostic, but cannot establish an endpoint.
        if (!finished && origin == null && failure == null && length > 0) consumeLine(terminated = false)
        if (origin == null && failure == null) failure = Failure.NO_ORIGIN
        line.fill(0)
        length = 0
        finished = true
    }

    private fun consumeLine(terminated: Boolean = true) {
        val size = if (length > 0 && line[length - 1] == 13.toByte()) length - 1 else length
        if (size == 0) return
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(line, 0, size)).toString()
        } catch (_: Exception) {
            if (terminated) failure = Failure.INVALID_RECORD
            return
        }
        if (origin == null && rateLimitLine.matches(text)) {
            failure = Failure.RATE_LIMITED
            return
        }
        // Non-JSON runtime diagnostics are not endpoint evidence. Never pass them to a callback.
        if (!terminated || !text.startsWith('{')) return
        val record = try {
            val parser = JSONTokener(text)
            val value = parser.nextValue() as? JSONObject ?: return
            if (parser.nextClean() != '\u0000') return
            value
        } catch (_: Exception) {
            failure = Failure.INVALID_RECORD
            return
        }
        if (record.opt("level") != "info") return
        val message = record.opt("message") as? String ?: return
        // LogTable pads the generated announcement and URL inside separate ASCII box rows.
        if (message.length < 2 || message.any { it.code !in 32..126 } || !message.startsWith('|') || !message.endsWith('|')) return
        val body = message.substring(1, message.length - 1).trim()
        if (body == ANNOUNCEMENT) {
            expectingOrigin = true
            return
        }
        if (!expectingOrigin) return
        expectingOrigin = false
        val candidate = canonicalOrigin(body)
        if (candidate == null) {
            failure = Failure.INVALID_ORIGIN
        } else if (origin != null && origin != candidate) {
            failure = Failure.CONFLICTING_ORIGIN
        } else {
            origin = candidate
        }
    }

    companion object {
        private val rateLimitLine = Regex("""quick tunnel provisioning failed with status 429(?:: .+)?""")
        const val MAX_LINE_BYTES = 4096
        const val MAX_DISCOVERY_BYTES = 256 * 1024
        private const val ANNOUNCEMENT = "Your quick Tunnel has been created! Visit it at (it may take some time to be reachable):"
        private val originPattern = Regex("https://[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.trycloudflare\\.com")

        /** Exactly one lowercase DNS label; no port, path, credentials, suffix tricks or normalization. */
        fun canonicalOrigin(value: String): String? = value.takeIf(originPattern::matches)
    }
}
