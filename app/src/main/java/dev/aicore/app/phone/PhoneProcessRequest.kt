package dev.aicore.app.phone

import org.json.JSONObject

internal sealed interface PhoneProcessRequest {
    data class Start(val command: ShellCommand, val yieldMillis: Int, val limit: Int) : PhoneProcessRequest
    data class Io(val runnerId: String, val op: String, val frame: JSONObject) : PhoneProcessRequest

    companion object {
        private val id = Regex("[0-9a-f]{32}")

        fun parse(action: String, body: JSONObject): PhoneProcessRequest = when (action) {
            "process_start" -> {
                require(body.fields() == setOf("executable", "argv", "cwd", "yield_ms", "limit"))
                val command = JSONObject().put("executable", body.get("executable"))
                    .put("argv", body.get("argv")).put("cwd", body.get("cwd"))
                Start(ShellCommand.parse(command), body.number("yield_ms", 0L..5000L).toInt(),
                    body.number("limit", 4L..16384L).toInt())
            }
            "process_io" -> {
                val runnerId = (body.get("runner_id") as? String)?.takeIf(id::matches)
                    ?: throw IllegalArgumentException("Invalid runner ID")
                val op = body.get("op") as? String ?: throw IllegalArgumentException("Invalid process operation")
                val frame = JSONObject().put("op", op)
                val fields = when (op) {
                    "read" -> {
                        frame.put("cursor", body.number("cursor"))
                        if (body.has("limit")) {
                            frame.put("limit", body.number("limit", 4L..16384L))
                            setOf("cursor", "limit")
                        } else setOf("cursor")
                    }
                    "write" -> {
                        val text = body.get("text") as? String ?: throw IllegalArgumentException("Invalid process input")
                        require(text.codePoints().noneMatch { it in 0xd800..0xdfff } && text.toByteArray(Charsets.UTF_8).size <= 16384)
                        frame.put("seq", body.number("seq")).put("text", text)
                        setOf("seq", "text")
                    }
                    "eof" -> {
                        frame.put("seq", body.number("seq"))
                        setOf("seq")
                    }
                    "stop" -> emptySet()
                    else -> throw IllegalArgumentException("Unknown process operation")
                }
                require(body.fields() == fields + setOf("runner_id", "op"))
                Io(runnerId, op, frame)
            }
            else -> throw IllegalArgumentException("Unknown process action")
        }

        private fun JSONObject.fields(): Set<String> = keys().asSequence().toSet()

        private fun JSONObject.number(name: String, range: LongRange = 0L..Long.MAX_VALUE): Long = when (val value = get(name)) {
            is Int -> value.toLong()
            is Long -> value
            else -> throw IllegalArgumentException("Expected an integer")
        }.also { require(it in range) }
    }
}
