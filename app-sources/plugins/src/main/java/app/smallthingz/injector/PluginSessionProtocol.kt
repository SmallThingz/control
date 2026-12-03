package app.smallthingz.injector

import java.net.URLEncoder
import java.util.UUID

/** Exact, newline-delimited ASCII protocol. Diagnostics cannot renew a lease. */
internal class PluginSessionProtocol(val id: String) {
    init { require(UUID.fromString(id).toString() == id) { "Invalid session nonce" } }
    var ready = false; private set
    var acknowledged = 0L; private set
    var sent = 0L; private set
    var restored = false; private set

    fun heartbeat(): String {
        check(!restored && sent == acknowledged) { "Heartbeat still awaiting acknowledgement" }
        check(sent < Long.MAX_VALUE)
        sent++
        return "HEARTBEAT $id $sent\n"
    }
    fun stop() = "STOP $id\n"

    fun configure(sequence: Long, values: Map<String, Any>): String = buildString {
        require(sequence > 0) { "Invalid configuration sequence" }
        append("CONFIG ").append(id).append(' ').append(sequence)
        for ((key, value) in values) {
            require(inputId.matches(key)) { "Invalid configuration input ID" }
            require(value is String || value is Boolean || value is Number) { "Invalid configuration value" }
            val raw = value.toString()
            require(raw.length < MAX_CONFIG_BYTES && '\u0000' !in raw) { "Invalid configuration value" }
            append(' ').append(key).append('=').append(URLEncoder.encode(raw, "UTF-8"))
            require(length < MAX_CONFIG_BYTES) { "Configuration frame is too large" }
        }
        append('\n')
    }

    fun isConfigurationReply(line: String): Boolean = when (line.substringBefore(' ')) {
        "CONFIGURED", "REJECTED" -> true
        else -> false
    }

    /** A stale or malformed reply leaves the current request awaiting its own reply. */
    fun configurationReply(line: String, sequence: Long): Boolean? = when (line) {
        "CONFIGURED $id $sequence" -> true
        "REJECTED $id $sequence" -> false
        else -> null
    }

    /** True for protocol lines; all other lines are bounded diagnostic output. */
    fun receive(line: String): Boolean {
        if (line.substringBefore(' ') !in setOf("READY", "ACK", "RESTORED")) return false
        require(line.length <= 256 && line.all { it.code in 32..126 }) { "Malformed session frame" }
        val words = line.split(' ')
        require(words.size >= 2 && words[1] == id) { "Session nonce differs" }
        when (words[0]) {
            "READY" -> {
                require(words.size == 2 && sent == 1L && !ready && !restored) { "Unexpected READY" }
                ready = true
            }
            "ACK" -> {
                require(words.size == 3 && ready && !restored) { "Unexpected ACK" }
                require(words[2] == sent.toString() && sent == acknowledged + 1) { "Unexpected heartbeat sequence" }
                acknowledged = sent
            }
            "RESTORED" -> {
                require(words.size == 2 && !restored) { "Unexpected RESTORED" }
                restored = true
            }
        }
        return true
    }

    private companion object {
        const val MAX_CONFIG_BYTES = 128 * 1024
        val inputId = Regex("[A-Za-z][A-Za-z0-9_]{0,63}")
    }
}
