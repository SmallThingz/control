package dev.aicore.app.phone

import dev.aicore.app.phone.PhoneMcpProviderRequest.Batch
import dev.aicore.app.phone.mcp.AndroidMcpException
import dev.aicore.app.phone.mcp.AndroidMcpState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneMcpBatchTest {
    private val provider = "example/Service"
    private val reference = "a".repeat(32)
    private val limit = PhoneMcpProviderRequest.maxJsonBytes

    private fun step(tool: String = "echo") = JSONObject().put("tool", tool)
    private fun binding(from: Any, vararg path: Any) = JSONObject().put("from", from).put("path", JSONArray(path.toList()))
    private fun bound(ref: Any) = step().put("bindings", JSONObject().put("x", ref))
    private fun body(vararg steps: Any) = JSONObject().put("provider", provider).put("route_ref", reference)
        .put("op", "batch").put("calls", JSONArray(steps.toList()))
    private fun parse(input: JSONObject) = PhoneMcpProviderRequest.parse(input) as Batch
    private fun result(text: String = "") = JSONObject().put("resultType", "complete")
        .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
    private fun bytes(json: JSONObject) = json.toString().toByteArray(Charsets.UTF_8).size
    private fun envelope(value: JSONObject) = JSONObject().put("op", "batch").put("status", "ok").put("value", value)

    private fun assertFailed(value: JSONObject, index: Int, code: String) {
        assertEquals(setOf("failed", "results"), value.keys().asSequence().toSet())
        assertEquals(index, value.getJSONArray("results").length())
        val failure = value.getJSONObject("failed")
        assertEquals(setOf("index", "error"), failure.keys().asSequence().toSet())
        assertEquals(index, failure.get("index"))
        assertEquals(code, failure.get("error"))
        assertTrue(bytes(envelope(value)) <= limit)
    }

    @Test fun callsUseEarlierNormalizedResultsAndPreserveJsonTypes() {
        val opaque = """{"run":"ignored()","id":"dynamic"}"""
        val first = result(opaque).put("structuredContent", JSONObject().put("0", JSONObject.NULL))
        val second = result("intermediate").put("isError", false)
        val batch = parse(body(step("lookup"), step("save").put("arguments", JSONObject().put("literal", 4))
            .put("bindings", JSONObject().put("text", binding(0, "content", 0, "text"))
                .put("", binding(0, "structuredContent", "0"))),
            step("finish").put("bindings", JSONObject().put("whole", binding(0))
                .put("flag", binding(1, "isError")))))
        val dispatched = mutableListOf<String>()
        val value = executePhoneMcpBatch(batch, { true }) { tool, args ->
            dispatched += tool
            when (tool) {
                "lookup" -> first.also { assertEquals(0, args.length()) }
                "save" -> second.also {
                    assertEquals(opaque, args.get("text"))
                    assertSame(JSONObject.NULL, args.get(""))
                    assertEquals(4, args.get("literal"))
                }
                else -> result().also {
                    assertSame(first, args.get("whole"))
                    assertEquals(false, args.get("flag"))
                }
            }
        }
        assertEquals(listOf("lookup", "save", "finish"), dispatched)
        assertEquals(3, value.getJSONArray("results").length())
        assertSame(second, value.getJSONArray("results").getJSONObject(1))
        assertFalse(value.has("failed"))
        assertFalse(batch.calls[1].arguments.has("text"))
    }

    @Test fun malformedLastStepRejectsEntireBatchBeforeFirstDispatch() {
        val invalid = mutableListOf(body(), body(*Array(33) { step() }), body(JSONObject.NULL),
            body(step()).put("tool", "outer"), body(step()).put("route_ref", "a"),
            body(step()).put("calls", JSONObject()), body(bound(binding(0))),
            body(step(), step("bad tool")), body(step(), step().put("extra", true)),
            body(step(), step().put("tool", 3)), body(step(), bound("bad ref")),
            body(step(), bound(binding(0).put("extra", true))), body(step(), bound(JSONObject().put("from", 0))),
            body(step(), bound(binding(0).put("path", "content"))),
            body(step(), bound(binding(0)).put("arguments", JSONObject().put("x", JSONObject.NULL))),
            body(step(), bound(binding(0, *Array(17) { "k" }))))
        for (field in listOf("bindings", "arguments")) {
            invalid += body(step(), step().put(field, JSONObject.NULL))
            invalid += body(step(), step().put(field, JSONArray()))
        }
        for (from in listOf(-1, 1, 2, 0.0, "0", true, JSONObject.NULL, 1L shl 32)) {
            invalid += body(step(), bound(binding(from)))
        }
        for (segment in listOf(-1, 1L shl 31, 0.5, false, JSONObject(), JSONArray(), JSONObject.NULL)) {
            invalid += body(step(), bound(binding(0, segment)))
        }
        for (input in invalid) {
            assertThrows(input.toString(), IllegalArgumentException::class.java) {
                executePhoneMcpBatch(parse(input), { true }) { _, _ -> error("Unexpected dispatch") }
            }
        }
        assertEquals(32, parse(body(*Array(32) { step() })).calls.size)
        assertEquals(16, parse(body(step(), bound(binding(0, *Array(16) { "" })))).calls[1].bindings.getValue("x").path.size)
    }

    @Test fun invalidPathsNeverCoerceKeysIndexesOrJsonText() {
        val first = result("""{"inside":42}""")
        for (ref in listOf(binding(0, "content", "0"), binding(0, 0), binding(0, "missing"),
            binding(0, "content", Int.MAX_VALUE), binding(0, "content", 0, "text", "inside"))) {
            val calls = mutableListOf<String>()
            val value = executePhoneMcpBatch(parse(body(step("first"), bound(ref), step("later"))), { true }) { tool, _ ->
                calls += tool
                first
            }
            assertEquals(listOf("first"), calls)
            assertFailed(value, 1, "invalid_binding")
            assertSame(first, value.getJSONArray("results").get(0))
        }
    }

    @Test fun firstToolOrProviderErrorReturnsOnlySuccessfulPrefixAndNeverRetries() {
        val batch = parse(body(step("first"), step("second"), step("third")))
        for (code in listOf("provider_rejected", "tool_error", "provider_unavailable")) {
            val calls = mutableListOf<String>()
            val value = executePhoneMcpBatch(batch, { true }) { tool, _ ->
                calls += tool
                when {
                    tool == "first" -> result("ok")
                    code == "tool_error" -> result("error payload").put("isError", true)
                    code == "provider_unavailable" -> throw IllegalStateException()
                    else -> throw AndroidMcpException(code)
                }
            }
            assertEquals(listOf("first", "second"), calls)
            assertFailed(value, 1, code)
        }
        var attempts = 0
        val unknown = assertThrows(AndroidMcpException::class.java) {
            executePhoneMcpBatch(batch, { true }) { _, _ -> attempts++; throw AndroidMcpException("provider_outcome_unknown") }
        }
        assertEquals("provider_outcome_unknown", unknown.code)
        assertEquals(1, attempts)
    }

    @Test fun deadlineAndCapturedRouteRevocationStopLaterDispatch() {
        val batch = parse(body(step("first"), step("second")))
        var allowed = true
        val expired = executePhoneMcpBatch(batch, { allowed }) { tool, _ ->
            assertEquals("first", tool)
            allowed = false
            result()
        }
        assertFailed(expired, 1, "provider_forbidden")

        var stored: String? = null
        val state = AndroidMcpState({ stored }, { _, identity -> stored = identity; true }, { reference })
        assertTrue(state.completeEnable(state.beginEnable(provider, "identity")))
        val route = requireNotNull(state.capture(provider))
        val sent = mutableListOf<String>()
        val revoked = executePhoneMcpBatch(batch, { true }) { tool, _ ->
            state.dispatch(route) { sent += tool; result() }.also { state.beginDisable(provider, "identity") }
        }
        assertFalse(state.isCurrent(route))
        assertEquals(listOf("first"), sent)
        assertFailed(revoked, 1, "provider_disabled")
    }

    @Test fun expandedCallIncludesRoutingAndEscapedMembersInExactWireBudget() {
        val ref = binding(0, "content", 0, "text")
        val batch = parse(body(step("first"), step("consume").put("arguments", JSONObject().put("literal", 2))
            .put("bindings", JSONObject().put("a", ref).put("界\"", ref))))
        val args = JSONObject().put("a", "").put("界\"", "").put("literal", 2)
        val overhead = bytes(JSONObject().put("op", "call").put("provider", provider).put("route_ref", reference)
            .put("tool", "consume").put("arguments", args))
        val unit = "😀\"\n"
        val unitBytes = bytes(JSONObject().put("x", unit)) - bytes(JSONObject().put("x", ""))
        val half = (limit - overhead) / 2
        val padding = unit.repeat(half / unitBytes) + "x".repeat(half % unitBytes)
        for (extra in listOf("", "x")) {
            val sent = mutableListOf<String>()
            val value = executePhoneMcpBatch(batch, { true }) { tool, received ->
                sent += tool
                if (tool == "first") result(padding + extra) else result().also {
                    assertEquals(padding, received.get("界\""))
                }
            }
            if (extra.isEmpty()) {
                assertEquals(listOf("first", "consume"), sent)
                assertFalse(value.has("failed"))
            } else {
                assertEquals(listOf("first"), sent)
                assertFailed(value, 1, "invalid_request")
            }
        }
    }

    @Test fun receiptBudgetAllowsExactFinalResultAndReservesRoomForFailure() {
        val empty = result()
        val one = JSONObject().put("results", JSONArray().put(empty))
        val padding = "x".repeat(limit - bytes(envelope(one)))
        val batch = parse(body(step()))
        val exact = executePhoneMcpBatch(batch, { true }) { _, _ -> result(padding) }
        assertEquals(limit, bytes(envelope(exact)))
        assertFalse(exact.has("failed"))
        assertFailed(executePhoneMcpBatch(batch, { true }) { _, _ -> result(padding + "x") }, 0, "provider_result_too_large")

        val more = parse(body(step("first"), step("second"), step("last")))
        for (oversizedIndex in 0..1) {
            val calls = mutableListOf<String>()
            val value = executePhoneMcpBatch(more, { true }) { tool, _ ->
                calls += tool
                if (calls.lastIndex == oversizedIndex) result(padding) else empty
            }
            assertEquals(listOf("first", "second").take(oversizedIndex + 1), calls)
            assertFailed(value, oversizedIndex, "provider_result_too_large")
        }
    }

    @Test fun noDispatchWhenEvenAnEmptyNextResultCannotFitWithFailureMetadata() {
        val fullFailure = JSONObject().put("results", JSONArray().put(result()))
            .put("failed", JSONObject().put("index", 1).put("error", "provider_revoke_unsupported"))
        val prefix = result("x".repeat(limit - bytes(envelope(fullFailure))))
        val sent = mutableListOf<String>()
        val batch = parse(body(step("first"), step("second"), step("last")))
        val value = executePhoneMcpBatch(batch, { true }) { tool, _ ->
            sent += tool
            prefix
        }
        assertEquals(listOf("first"), sent)
        assertFailed(value, 1, "provider_result_too_large")
        assertSame(prefix, value.getJSONArray("results").get(0))
    }
}
