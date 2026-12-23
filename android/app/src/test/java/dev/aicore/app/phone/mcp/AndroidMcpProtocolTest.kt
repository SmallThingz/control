package dev.aicore.app.phone.mcp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class AndroidMcpProtocolTest {
    @Test fun requestUsesThePinnedMcpRevisionAndExplicitClientMetadata() {
        val params = AndroidMcpProtocol.callParams("get_tweak_status", JSONObject())
        val request = JSONObject(AndroidMcpProtocol.request("tools/call", "fixture-1", "0.1.0", params))
        assertEquals("2.0", request.getString("jsonrpc"))
        assertEquals("fixture-1", request.getString("id"))
        assertEquals("tools/call", request.getString("method"))
        assertEquals("get_tweak_status", request.getJSONObject("params").getString("name"))
        val meta = request.getJSONObject("params").getJSONObject("_meta")
        assertEquals("2026-07-28", meta.getString("io.modelcontextprotocol/protocolVersion"))
        assertEquals(0, meta.getJSONObject("io.modelcontextprotocol/clientCapabilities").length())
        assertEquals("control", meta.getJSONObject("io.modelcontextprotocol/clientInfo").getString("name"))
    }

    @Test fun injectorStatusFixturePreservesToolContentWithoutProviderMetadata() {
        val tweaks = JSONArray()
            .put(JSONObject().put("id", "screen_timeout_seconds").put("value", 30).put("management_state", "active"))
            .put(JSONObject().put("id", "touch_haptics").put("value", JSONObject.NULL)
                .put("management_state", "unavailable"))
        val structured = JSONObject().put("tweaks", tweaks)
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", structured.toString()))
        val providerResult = JSONObject()
            .put("resultType", "complete")
            .put("content", content)
            .put("structuredContent", structured)
            .put("isError", false)
            .put("_meta", JSONObject().put("extra", "not in the bridge result"))

        val call = AndroidMcpProtocol.callResult(AndroidMcpProtocol.response(reply(providerResult), "fixture-1"))
        assertEquals("complete", call.getString("resultType"))
        assertEquals(30, call.getJSONObject("structuredContent").getJSONArray("tweaks").getJSONObject(0).getInt("value"))
        assertFalse(call.getBoolean("isError"))
        assertFalse(call.has("_meta"))
    }

    @Test fun acceptsAnyStructuredJsonInACompleteResult() {
        val structured = JSONArray().put(true)
        val providerResult = JSONObject().put("resultType", "complete")
            .put("content", JSONArray()).put("structuredContent", structured)
        val call = AndroidMcpProtocol.callResult(AndroidMcpProtocol.response(reply(providerResult), "fixture-1"))
        assertEquals("complete", call.getString("resultType"))
        assertEquals(true, call.getJSONArray("structuredContent").getBoolean(0))
    }

    @Test fun rejectsUnexpectedIdsAndUnsupportedResultPatterns() {
        val wrongId = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.response(reply(JSONObject().put("resultType", "complete")), "different-id")
        }
        val missingResultType = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.response(reply(JSONObject()), "fixture-1")
        }
        val unsupported = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.response(reply(JSONObject().put("resultType", "input_required")), "fixture-1")
        }
        assertEquals("provider_protocol_error", wrongId.code)
        assertEquals("provider_protocol_error", missingResultType.code)
        assertEquals("provider_protocol_error", unsupported.code)
    }

    @Test fun discoveryAndToolListsRequireCacheHints() {
        val discovery = JSONObject()
            .put("supportedVersions", JSONArray().put("2026-07-28"))
            .put("capabilities", JSONObject().put("tools", JSONObject()))
        val missingTtl = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.requireToolsCapability(discovery.put("cacheScope", "private"))
        }
        assertEquals("provider_protocol_error", missingTtl.code)
        AndroidMcpProtocol.requireToolsCapability(discovery.put("ttlMs", 0))

        val tools = JSONArray().put(JSONObject().put("name", "get_tweak_status")
            .put("inputSchema", JSONObject().put("type", "object")))
        val list = JSONObject().put("tools", tools).put("ttlMs", 0)
        val missingScope = assertThrows(AndroidMcpException::class.java) { AndroidMcpProtocol.toolsResult(list) }
        assertEquals("provider_protocol_error", missingScope.code)

        list.put("cacheScope", "private")
        val fractionalTtl = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.toolsResult(list.put("ttlMs", 1.25))
        }
        assertEquals("provider_protocol_error", fractionalTtl.code)

        val result = AndroidMcpProtocol.toolsResult(list.put("ttlMs", -1).put("nextCursor", "next"))
        assertEquals("get_tweak_status", result.getJSONArray("tools").getJSONObject(0).getString("name"))
        assertEquals("next", result.getString("nextCursor"))
        assertFalse(result.has("ttlMs"))
        assertFalse(result.has("cacheScope"))
    }

    @Test fun toolListsAllowAbsentCursorOrOneTo4096Utf8Bytes() {
        val list = JSONObject().put("tools", JSONArray()).put("ttlMs", 0).put("cacheScope", "private")
        assertFalse(AndroidMcpProtocol.toolsResult(list).has("nextCursor"))

        for (cursor in listOf("x", "x".repeat(4096), "é".repeat(2048),
            "界".repeat(1365) + "a", "😀".repeat(1024))) {
            val result = AndroidMcpProtocol.toolsResult(list.put("nextCursor", cursor))
            assertEquals(cursor, result.getString("nextCursor"))
            assertEquals(0, result.getJSONArray("tools").length())
        }
    }

    @Test fun toolListsRejectEmptyOrOversizedCursorAsProviderProtocolError() {
        val list = JSONObject().put("tools", JSONArray()).put("ttlMs", 0).put("cacheScope", "private")
        for (cursor in listOf("", "x".repeat(4097), "é".repeat(2048) + "a",
            "界".repeat(1365) + "é", "😀".repeat(1024) + "a")) {
            val failure = assertThrows(AndroidMcpException::class.java) {
                AndroidMcpProtocol.toolsResult(list.put("nextCursor", cursor))
            }
            assertEquals("provider_protocol_error", failure.code)
        }
    }

    @Test fun jsonRpcErrorsRequireIntegerCodes() {
        for (code in listOf("-32602", "-32602.000", "-3.2602e4")) {
            val signedInteger = assertThrows(AndroidMcpException::class.java) {
                AndroidMcpProtocol.response(errorReply(code), "fixture-1")
            }
            assertEquals("provider_rejected", signedInteger.code)
        }

        for (code in listOf("-32602.25", "-32602.00000000000000001", "\"-32602\"")) {
            val malformed = assertThrows(AndroidMcpException::class.java) {
                AndroidMcpProtocol.response(errorReply(code), "fixture-1")
            }
            assertEquals("provider_protocol_error", malformed.code)
        }
    }

    @Test fun exactErrorCodeSurvivesAndroidDoubleRoundingAndDecoys() {
        val fraction = "-32602.00000000000000001"
        assertEquals(-32602.0, fraction.toDouble(), 0.0)

        fun replyWithCode(code: String, nestedCode: String): String = """
            {"jsonrpc":"2.0","id":"fixture-1","other":{"error":{"code":$nestedCode}},
             "error":{"data":{"code":$nestedCode},"message":"quoted \"code\": -32602","co\u0064e":$code}}
        """.trimIndent()

        val malformed = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.response(replyWithCode(fraction, "-32602"), "fixture-1")
        }
        assertEquals("provider_protocol_error", malformed.code)

        val rejected = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.response(replyWithCode("-32602", fraction), "fixture-1")
        }
        assertEquals("provider_rejected", rejected.code)
    }

    @Test fun deeplyNestedReplyIsRejectedBeforeDecoding() {
        val nesting = "[".repeat(100) + "0" + "]".repeat(100)
        val body = """{"jsonrpc":"2.0","id":"fixture-1","result":{"resultType":"complete","nested":$nesting}}"""
        val failure = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.response(body, "fixture-1")
        }
        assertEquals("provider_protocol_error", failure.code)
    }

    @Test fun messageCapAppliesToUtf8Bytes() {
        val args = JSONObject().put("text", "é".repeat(33_000))
        val params = AndroidMcpProtocol.callParams("get_tweak_status", args)
        val failure = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.request("tools/call", "fixture-1", "0.1.0", params)
        }
        assertEquals("invalid_request", failure.code)
    }

    private fun errorReply(code: String): String =
        """{"jsonrpc":"2.0","id":"fixture-1","error":{"code":$code,"message":"Test error"}}"""

    private fun reply(result: JSONObject): String = JSONObject()
        .put("jsonrpc", "2.0").put("id", "fixture-1").put("result", result).toString()
}
