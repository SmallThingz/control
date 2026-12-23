package dev.aicore.app.phone

import dev.aicore.app.phone.mcp.AndroidMcpException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneMcpProviderBudgetTest {
    private val limit = PhoneMcpProviderRequest.maxJsonBytes

    private fun catalog(count: Int = 1, description: String = "") = JSONObject()
        .put("mode", "active").put("providers", JSONArray().apply {
            repeat(count) { index ->
                put(phoneMcpProviderMetadata("example/Service$index", "Example", description)
                    .put("route_ref", "0".repeat(32)))
            }
        })

    private fun tools(description: String = "", cursor: String? = null) = JSONObject()
        .put("resultType", "complete")
        .put("tools", JSONArray().put(JSONObject().put("name", "echo")
            .put("description", description).put("inputSchema", JSONObject()))).apply {
            if (cursor != null) put("nextCursor", cursor)
        }

    // Independent serialization of the exact on-wire envelope; never budget just the value or raw strings.
    private fun envelope(value: JSONObject) = JSONObject()
        .put("op", "plugins").put("status", "ok").put("value", value)

    private fun bytes(value: JSONObject) = value.toString().toByteArray(Charsets.UTF_8).size

    private fun tooLarge(work: () -> Unit) {
        val failure = assertThrows(AndroidMcpException::class.java, work)
        assertEquals("provider_result_too_large", failure.code)
    }

    @Test fun metadataOverBudgetDoesNotFetchAnyTools() {
        val value = catalog(32, "x".repeat(512))
        assertTrue(bytes(envelope(value)) > limit)
        var calls = 0
        tooLarge { phoneMcpPluginTools(value) { calls++; tools() } }
        assertEquals(0, calls)
        assertFalse(value.getJSONArray("providers").getJSONObject(0).has("tools"))
    }

    @Test fun firstOversizedToolStopsBeforeTheSecondProvider() {
        val value = catalog(2)
        val reply = tools("x".repeat(limit))
        assertTrue(bytes(reply) < 64 * 1024)
        val calls = mutableListOf<Int>()
        tooLarge { phoneMcpPluginTools(value) { index -> calls += index; reply } }
        assertEquals(listOf(0), calls)
        assertFalse(value.getJSONArray("providers").getJSONObject(1).has("tools"))
    }

    @Test fun accumulatedToolsStopBeforeTheNextProvider() {
        val value = catalog(3)
        val calls = mutableListOf<Int>()
        tooLarge {
            phoneMcpPluginTools(value) { index -> calls += index; tools("x".repeat(limit / 2)) }
        }
        assertEquals(listOf(0, 1), calls)
        assertFalse(value.getJSONArray("providers").getJSONObject(2).has("tools"))
    }

    @Test fun exactEnvelopeLimitIsAcceptedAndOneMoreByteIsRejected() {
        val value = catalog()
        val remaining = limit - bytes(envelope(value))
        value.getJSONArray("providers").getJSONObject(0).put("description", "x".repeat(remaining))
        assertEquals(limit, bytes(envelope(value)))
        assertEquals(limit, bytes(phoneMcpProviderReport("plugins", value)))

        value.getJSONArray("providers").getJSONObject(0).put("description", "x".repeat(remaining + 1))
        assertEquals(limit + 1, bytes(envelope(value)))
        assertTrue(bytes(value) < limit)
        var calls = 0
        tooLarge { phoneMcpPluginTools(value) { calls++; tools() } }
        assertEquals(0, calls)
    }

    @Test fun metadataBudgetCountsMultibyteTextAndJsonEscaping() {
        for (text in listOf("界", "😀", "\"", "\\")) {
            val repeats = minOf(256, 512 / text.toByteArray(Charsets.UTF_8).size)
            val value = catalog(32, text.repeat(repeats))
            assertTrue(text, bytes(envelope(value)) > limit)
            var calls = 0
            tooLarge { phoneMcpPluginTools(value) { calls++; tools() } }
            assertEquals(text, 0, calls)
        }
    }

    @Test fun exactToolsBudgetCountsMultibyteTextAndJsonEscaping() {
        for (text in listOf("é", "界", "😀", "\"", "\\", "\n", "\u0001")) {
            val expected = catalog()
            val expectedTools = JSONObject().put("tools", tools().getJSONArray("tools"))
                .put("nextCursor", "page-2")
            expected.getJSONArray("providers").getJSONObject(0).put("tools", expectedTools)
            val available = limit - bytes(envelope(expected))
            val encodedUnitBytes = bytes(JSONObject().put("text", text)) - bytes(JSONObject().put("text", ""))
            val description = text.repeat(available / encodedUnitBytes) + "x".repeat(available % encodedUnitBytes)
            expectedTools.getJSONArray("tools").getJSONObject(0).put("description", description)
            assertEquals(limit, bytes(envelope(expected)))

            val value = catalog()
            var calls = 0
            phoneMcpPluginTools(value) { calls++; tools(description, "page-2") }
            assertEquals(1, calls)
            assertEquals(limit, bytes(phoneMcpProviderReport("plugins", value)))
            assertEquals(expected.toString(), value.toString())
            assertFalse(value.getJSONArray("providers").getJSONObject(0).getJSONObject("tools").has("resultType"))

            calls = 0
            tooLarge { phoneMcpPluginTools(catalog()) { calls++; tools(description + "x", "page-2") } }
            assertEquals(1, calls)
        }
    }
}
