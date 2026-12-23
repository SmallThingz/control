package dev.aicore.app.phone.mcp

import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal object AndroidMcpProtocol {
    const val DISCOVERY_ACTION = "app.smallthingz.mcp.android.BIND_PROVIDER_V1"
    const val MCP_VERSION = "2026-07-28"
    const val MESSAGE_BYTES = 65_536
    const val CURSOR_BYTES = 4_096
    const val OK = 0
    const val CONSENT_REQUIRED = 1
    const val DENIED = 2
    const val UNAVAILABLE = 3
    const val ACCESS_CONTROL_METADATA = "app.smallthingz.mcp.android.v1.ACCESS_CONTROL_VERSION"
    const val ACCESS_CONTROL_VERSION = 2

    fun supportsAccessControl(serviceMetadataValue: Any?): Boolean =
        serviceMetadataValue is Int && serviceMetadataValue == ACCESS_CONTROL_VERSION

    data class AccessState(val revision: Long, val revokedThrough: Long, val granted: Boolean)

    /** Binder access-control payloads use decimal strings to avoid cross-language rounding. */
    fun accessState(message: String): AccessState {
        if (!fits(message, 4_096) || !hasSafeNesting(message)) malformed()
        val value = try {
            val tokens = JSONTokener(message)
            if (tokens.nextClean() != '{') malformed()
            val parsed = JSONObject()
            while (true) {
                val key = tokens.nextValue() as? String ?: malformed()
                if (key !in setOf("revision", "revoked_through", "granted") || parsed.has(key) ||
                    tokens.nextClean() != ':') malformed()
                parsed.put(key, tokens.nextValue())
                when (tokens.nextClean()) {
                    '}' -> break
                    ',' -> if (parsed.length() >= 3) malformed()
                    else -> malformed()
                }
            }
            if (tokens.nextClean() != '\u0000') malformed()
            parsed
        } catch (_: JSONException) {
            malformed()
        }
        if (value.keys().asSequence().toSet() != setOf("revision", "revoked_through", "granted")) malformed()
        fun revision(key: String): Long {
            val text = value.opt(key) as? String ?: malformed()
            if (!Regex("0|[1-9][0-9]{0,18}").matches(text)) malformed()
            return text.toLongOrNull() ?: malformed()
        }
        val current = revision("revision")
        val revoked = revision("revoked_through")
        val granted = value.opt("granted") as? Boolean ?: malformed()
        if (revoked > current || (granted && revoked == current)) malformed()
        return AccessState(current, revoked, granted)
    }

    private val toolName = Regex("[A-Za-z0-9_.-]{1,128}")
    private val jsonNumber = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")

    fun request(method: String, id: String, clientVersion: String, params: JSONObject): String {
        params.put(
            "_meta",
            JSONObject()
                .put("io.modelcontextprotocol/protocolVersion", MCP_VERSION)
                .put("io.modelcontextprotocol/clientCapabilities", JSONObject())
                .put(
                    "io.modelcontextprotocol/clientInfo",
                    JSONObject().put("name", "control").put("version", clientVersion),
                ),
        )
        val message = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("method", method)
            .put("params", params)
            .toString()
        if (!fits(message, MESSAGE_BYTES)) throw AndroidMcpException("invalid_request")
        return message
    }

    fun response(message: String, id: String): JSONObject {
        if (!fits(message, MESSAGE_BYTES) || !hasSafeNesting(message)) malformed()
        val json = try {
            val tokens = JSONTokener(message)
            val parsed = tokens.nextValue() as? JSONObject ?: malformed()
            if (tokens.nextClean() != '\u0000') malformed()
            parsed
        } catch (_: JSONException) {
            malformed()
        }
        if (json.opt("jsonrpc") != "2.0" || json.opt("id") != id ||
            json.has("result") == json.has("error")
        ) {
            malformed()
        }
        if (json.has("error")) {
            val error = json.optJSONObject("error") ?: malformed()
            if (error.opt("code") !is Number || error.opt("message") !is String) malformed()
            val literal = errorCodeLiteral(message)
            if (!jsonNumber.matches(literal) || !isIntegralLiteral(literal)) malformed()
            throw AndroidMcpException("provider_rejected")
        }
        val result = json.optJSONObject("result") ?: malformed()
        if (result.opt("resultType") != "complete") malformed()
        return result
    }

    fun requireToolsCapability(result: JSONObject) {
        requireCacheHints(result)
        val versions = result.optJSONArray("supportedVersions") ?: malformed()
        val capabilities = result.optJSONObject("capabilities") ?: malformed()
        if ((0 until versions.length()).none { versions.opt(it) == MCP_VERSION } ||
            capabilities.optJSONObject("tools") == null
        ) {
            malformed()
        }
    }

    fun toolsParams(cursor: String?): JSONObject = JSONObject().apply {
        if (cursor != null) {
            if (!fits(cursor, CURSOR_BYTES)) throw AndroidMcpException("invalid_request")
            put("cursor", cursor)
        }
    }

    fun callParams(tool: String, arguments: JSONObject): JSONObject {
        if (!toolName.matches(tool)) throw AndroidMcpException("invalid_request")
        return JSONObject().put("name", tool).put("arguments", arguments)
    }

    fun toolsResult(result: JSONObject): JSONObject {
        requireCacheHints(result)
        val tools = result.optJSONArray("tools") ?: malformed()
        for (index in 0 until tools.length()) {
            val tool = tools.optJSONObject(index) ?: malformed()
            val name = tool.opt("name") as? String ?: malformed()
            if (!toolName.matches(name) || tool.optJSONObject("inputSchema") == null) malformed()
        }
        return JSONObject().put("resultType", "complete").put("tools", tools).apply {
            if (result.has("nextCursor")) {
                val cursor = result.opt("nextCursor") as? String ?: malformed()
                if (cursor.isEmpty() || !fits(cursor, CURSOR_BYTES)) malformed()
                put("nextCursor", cursor)
            }
        }
    }

    fun callResult(result: JSONObject): JSONObject {
        val content = result.optJSONArray("content") ?: malformed()
        return JSONObject().put("resultType", "complete").put("content", content).apply {
            if (result.has("isError")) {
                val isError = result.opt("isError") as? Boolean ?: malformed()
                put("isError", isError)
            }
            if (result.has("structuredContent")) {
                put("structuredContent", result.get("structuredContent"))
            }
        }
    }

    private fun requireCacheHints(result: JSONObject) {
        if (!isFiniteInteger(result.opt("ttlMs"))) malformed()
        when (result.opt("cacheScope")) {
            "public", "private" -> Unit
            else -> malformed()
        }
        // Results are always fetched live. A negative hint is immediately stale.
    }

    private fun isFiniteInteger(value: Any?): Boolean =
        (value as? Number)?.let { isIntegralLiteral(it.toString()) } == true

    private fun isIntegralLiteral(literal: String): Boolean {
        val decimal = literal.toBigDecimalOrNull() ?: return false
        return decimal.scale() <= 0 || decimal.stripTrailingZeros().scale() <= 0
    }

    // Android's JSONTokener rounds decimal numbers through Double in nextValue().
    private fun errorCodeLiteral(message: String): String = try {
        JSONTokener(message).readObjectMember("error") {
            readObjectMember("code") {
                val first = nextClean()
                if (first != '-' && first !in '0'..'9') malformed()
                back()
                nextTo(",} \t\r\n")
            }
        }
    } catch (_: JSONException) {
        malformed()
    }

    private fun JSONTokener.readObjectMember(name: String, read: JSONTokener.() -> String): String {
        if (nextClean() != '{') malformed()
        var value: String? = null
        while (nextClean() == '"') {
            val key = nextString('"')
            if (nextClean() != ':') malformed()
            if (key == name) {
                if (value != null) malformed()
                value = read()
            } else {
                nextValue()
            }
            when (nextClean()) {
                '}' -> return value ?: malformed()
                ',' -> Unit
                else -> malformed()
            }
        }
        malformed()
    }

    private fun hasSafeNesting(message: String): Boolean {
        var depth = 0
        var quoted = false
        var escaped = false
        for (character in message) {
            if (character < ' ' && (quoted || character !in "\t\n\r")) return false
            if (quoted) {
                when {
                    escaped -> escaped = false
                    character == '\\' -> escaped = true
                    character == '"' -> quoted = false
                }
            } else {
                when (character) {
                    '"' -> quoted = true
                    '[', '{' -> if (++depth > 64) return false
                    ']', '}' -> if (--depth < 0) return false
                    '\'', '/', '#' -> return false
                }
            }
        }
        return depth == 0 && !quoted
    }

    private fun fits(message: String, limit: Int): Boolean =
        message.length <= limit && message.toByteArray(Charsets.UTF_8).size <= limit

    private fun malformed(): Nothing = throw AndroidMcpException("provider_protocol_error")
}
