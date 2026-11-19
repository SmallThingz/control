package dev.aicore.app.phone

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

/** Exercises the same authenticated MCP endpoint as an external client, without queuing a device action. */
internal object PhoneMcpCheck {
    private const val version = "2025-11-25"
    private val endpoint = URL("http://127.0.0.1:8766/mcp")

    fun check(token: String): String {
        val client = Client(token)
        try {
            val start = client.call(1, "initialize", JSONObject().apply {
                put("protocolVersion", version)
                put("capabilities", JSONObject())
                put("clientInfo", JSONObject().put("name", "rc-connection-check").put("version", "1"))
            })
            check(client.session != null && start.getString("protocolVersion") == version)
            check(start.getJSONObject("serverInfo").getString("name") == "rc")
            client.call(null, "notifications/initialized")
            val tools = client.call(2, "tools/list").getJSONArray("tools")
            val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
            check(names.containsAll(listOf("status", "select", "invoke", "android_cua", "request_status", "cancel")))
            val result = client.call(3, "tools/call", JSONObject().put("name", "status").put("arguments", JSONObject()))
            check(!result.optBoolean("isError"))
            val status = JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"))
            check(status.getBoolean("connected"))
            return "Local MCP connected. ${names.size} tools available."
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
                    check(conn.responseCode == 202)
                    return JSONObject()
                }
                check(conn.responseCode == 200)
                if (method == "initialize") {
                    session = conn.getHeaderField("Mcp-Session-Id")?.takeIf {
                        it.isNotEmpty() && it.length <= 256 && it.all { ch -> ch.code in 33..126 }
                    }
                }
                val raw = conn.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(2048)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        check(output.size() + count <= 32768)
                        output.write(buffer, 0, count)
                    }
                    output.toString("UTF-8")
                }
                val json = if (conn.contentType?.substringBefore(';') == "text/event-stream") {
                    raw.lineSequence().filter { it.startsWith("data:") }.map { it.substring(5).trim() }
                        .filter { it.isNotEmpty() }.single()
                } else raw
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
