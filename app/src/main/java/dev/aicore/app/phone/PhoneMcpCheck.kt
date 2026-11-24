package dev.aicore.app.phone

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

/** Exercises the same authenticated MCP endpoint as an external client, without queuing a device action. */
internal object PhoneMcpCheck {
    private const val version = "2025-11-25"
    private val endpoint = URL(PhoneRuntimeEndpoints.current.mcpUrl)

    fun check(token: String): String {
        val client = Client(token)
        try {
            val start = client.call(1, "initialize", JSONObject().apply {
                put("protocolVersion", version)
                put("capabilities", JSONObject())
                put("clientInfo", JSONObject().put("name", "rc-connection-check").put("version", "1"))
            })
            check(client.session != null && start.getString("protocolVersion") == version) {
                "Local MCP initialization did not establish the expected protocol session."
            }
            check(start.getJSONObject("serverInfo").getString("name") == "rc") { "Unexpected local MCP server." }
            client.call(null, "notifications/initialized")
            val tools = client.call(2, "tools/list").getJSONArray("tools")
            val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
            val required = setOf("mode", "cd", "context", "exec", "interact", "read", "write", "patch", "mcp_get", "mcp", "job")
            check(names.toSet().size == names.size && names.containsAll(required)) {
                "Local MCP tool catalog is incomplete."
            }
            val result = client.call(3, "tools/call", JSONObject().put("name", "mode").put("arguments", JSONObject()))
            check(!result.optBoolean("isError"))
            val status = JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"))
            val active = status.getBoolean("connected")
            return "Authenticated local MCP ready. ${names.size} tools available. " +
                (if (active) "Phone session active." else "Phone session stopped.") +
                " ChatGPT connector access is not tested by this check."
        } finally {
            client.close()
        }
    }

    private class Client(private val token: String) {
        var session: String? = null
            private set

        private fun connection(method: String) = (endpoint.openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 2000
            readTimeout = 3000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json, text/event-stream")
            session?.let {
                setRequestProperty("Mcp-Session-Id", it)
                setRequestProperty("MCP-Protocol-Version", version)
            }
        }

        fun call(id: Int?, method: String, params: JSONObject = JSONObject()): JSONObject {
            val data = JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params)
            if (id != null) data.put("id", id)
            val payload = data.toString().toByteArray(Charsets.UTF_8)
            val conn = connection("POST")
            try {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(payload.size)
                conn.outputStream.use { it.write(payload) }
                if (id == null) {
                    check(conn.responseCode == 202) { "Local MCP initialization acknowledgement failed (HTTP ${conn.responseCode})." }
                    return JSONObject()
                }
                check(conn.responseCode == 200) { "Local MCP request failed (HTTP ${conn.responseCode})." }
                if (method == "initialize") {
                    session = conn.getHeaderField("Mcp-Session-Id")?.takeIf {
                        it.isNotEmpty() && it.length <= 256 && it.all { ch -> ch.code in 33..126 }
                    }
                }
                val deadline = System.nanoTime() + 3_000_000_000L
                val json = conn.inputStream.use { input ->
                    readMcpCheckReply(input, conn.contentType?.substringBefore(';')?.trim() == "text/event-stream",
                        accepts = { text ->
                            val reply = JSONObject(text)
                            reply.opt("id") == id && reply.optString("jsonrpc") == "2.0"
                        }, expired = { System.nanoTime() >= deadline })
                }
                val response = JSONObject(json)
                check(response.getString("jsonrpc") == "2.0" && response.getInt("id") == id)
                return response.getJSONObject("result")
            } finally {
                conn.disconnect()
            }
        }

        fun close() {
            if (session == null) return
            val conn = connection("DELETE")
            try { runCatching { conn.responseCode } } finally { conn.disconnect() }
        }
    }
}

/** Stop at the matching SSE event: a healthy stream need not close after its reply. */
internal fun readMcpCheckReply(input: InputStream, events: Boolean, accepts: (String) -> Boolean,
    expired: () -> Boolean = { false }): String {
    val bytes = ByteArrayOutputStream()
    val data = StringBuilder()
    var count = 0
    fun event(): String? {
        val text = data.toString()
        data.setLength(0)
        return text.takeIf { it.isNotBlank() && accepts(it) }
    }
    val buffered = input.buffered()
    while (count < 32768 && !expired()) {
        val value = buffered.read()
        check(!expired()) { "Local MCP response timed out." }
        if (value < 0) {
            if (!events) return bytes.toString("UTF-8").also {
                check(accepts(it)) { "Local MCP returned an unexpected response." }
            }
            break
        }
        count++
        if (!events || value != 10) {
            bytes.write(value)
            continue
        }
        val line = bytes.toString("UTF-8").removeSuffix("\r")
        bytes.reset()
        if (line.isEmpty()) {
            event()?.let { return it }
        } else if (line.startsWith("data:")) {
            if (data.isNotEmpty()) data.append('\n')
            data.append(line.substring(5).removePrefix(" "))
        }
    }
    error("Local MCP response was incomplete or exceeded its limit.")
}
