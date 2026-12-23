package dev.aicore.app.phone

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.net.URL

/** Exercises the same authenticated MCP endpoint as an external client, without queuing a device action. */
internal object PhoneMcpCheck {
    private const val version = "2026-07-28"

    fun check(token: String, endpoint: URL = URI(PhoneRuntimeEndpoints.current.mcpUrl).toURL()): String {
        val client = Client(token, endpoint)
        val discovery = client.call(1, "server/discover")
        val versions = discovery.getJSONArray("supportedVersions")
        check((0 until versions.length()).any { versions.getString(it) == version }) {
            "Local MCP server does not support the expected protocol."
        }
        val info = discovery.getJSONObject("_meta").getJSONObject("io.modelcontextprotocol/serverInfo")
        check(info.getString("name") == "rc") { "Unexpected local MCP server." }
        val tools = client.call(2, "tools/list").getJSONArray("tools")
        val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
        val required = setOf("mode", "cd", "context", "exec", "interact", "read", "write", "patch", "mcp_get", "mcp", "job", "js")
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
    }

    private class Client(private val token: String, private val endpoint: URL) {
        fun call(id: Int, method: String, params: JSONObject = JSONObject()): JSONObject {
            params.put("_meta", JSONObject()
                .put("io.modelcontextprotocol/protocolVersion", version)
                .put("io.modelcontextprotocol/clientCapabilities", JSONObject())
                .put("io.modelcontextprotocol/clientInfo", JSONObject().put("name", "rc-connection-check").put("version", "0.1.0")))
            val payload = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method)
                .put("params", params).toString().toByteArray(Charsets.UTF_8)
            val conn = endpoint.openConnection(Proxy.NO_PROXY) as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.connectTimeout = 2000
                conn.readTimeout = 3000
                conn.doOutput = true
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("Accept", "application/json, text/event-stream")
                conn.setRequestProperty("MCP-Protocol-Version", version)
                conn.setRequestProperty("Mcp-Method", method)
                if (method == "tools/call") conn.setRequestProperty("Mcp-Name", params.getString("name"))
                conn.setFixedLengthStreamingMode(payload.size)
                conn.outputStream.use { it.write(payload) }
                check(conn.responseCode == 200) { "Local MCP request failed (HTTP ${conn.responseCode})." }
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
    var afterCarriageReturn = false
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
        // Dispatch on CR immediately: an open stream need not send another byte.
        if (afterCarriageReturn && value == '\n'.code) {
            afterCarriageReturn = false
            continue
        }
        afterCarriageReturn = events && value == '\r'.code
        if (!afterCarriageReturn && (!events || value != '\n'.code)) {
            bytes.write(value)
            continue
        }
        val line = bytes.toString("UTF-8")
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
