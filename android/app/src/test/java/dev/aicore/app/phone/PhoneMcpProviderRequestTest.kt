package dev.aicore.app.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class PhoneMcpProviderRequestTest {
    private val provider = "example.provider/example.provider.Service"
    private val routeRef = "0123456789abcdef".repeat(2)

    private fun plugins(mode: Any = "active") = JSONObject().put("op", "plugins").put("mode", mode)

    private fun rejects(body: JSONObject) {
        assertThrows(body.toString(), IllegalArgumentException::class.java) {
            PhoneMcpProviderRequest.parse(body)
        }
    }

    @Test fun pluginsAcceptOnlyExplicitModesAndDefaultToNoTools() {
        for (mode in PhoneMcpProviderRequest.PluginMode.entries) {
            val expected = PhoneMcpProviderRequest.Plugins(mode, false)
            assertEquals(expected, PhoneMcpProviderRequest.parse(plugins(mode.wireValue)))
            assertEquals(expected, PhoneMcpProviderRequest.parse(plugins(mode.wireValue).put("show_tools", false)))
            assertEquals("plugins", expected.op)
            assertFalse((expected as PhoneMcpProviderRequest) is PhoneMcpProviderRequest.Routed)
        }
        assertEquals(PhoneMcpProviderRequest.Plugins(PhoneMcpProviderRequest.PluginMode.ACTIVE, true),
            PhoneMcpProviderRequest.parse(plugins().put("show_tools", true)))
        rejects(plugins("inactive").put("show_tools", true))
    }

    @Test fun pluginsRejectMissingUnknownAndNonStringModes() {
        rejects(JSONObject().put("op", "plugins"))
        for (mode in listOf("", "all", "providers", "Active", "ACTIVE", " active", "inactive ",
            true, false, 0, JSONObject.NULL, JSONObject())) {
            rejects(plugins(mode))
        }
    }

    @Test fun pluginsNeverCoerceToolsOptionsToBooleans() {
        for (mode in listOf("active", "inactive")) {
            for (option in listOf("true", "false", "", 0, 1, JSONObject.NULL, JSONObject())) {
                rejects(plugins(mode).put("show_tools", option))
            }
        }
    }

    @Test fun pluginsRejectRoutingApprovalAndUnknownFields() {
        val extras = mapOf("name" to "apps", "provider" to provider, "route_ref" to routeRef,
            "cursor" to "page-2", "tool" to "echo", "arguments" to JSONObject(), "enabled" to true,
            "decision" to "accept", "showTools" to false, "unknown" to JSONObject.NULL)
        for (mode in listOf("active", "inactive")) {
            for ((key, value) in extras) rejects(plugins(mode).put(key, value))
        }
    }

    @Test fun legacyCatalogsRemainStrictAndAcceptNoPluginOptions() {
        assertSame(PhoneMcpProviderRequest.Providers,
            PhoneMcpProviderRequest.parse(JSONObject().put("op", "providers")))
        assertSame(PhoneMcpProviderRequest.Discover,
            PhoneMcpProviderRequest.parse(JSONObject().put("op", "discover")))
        for (op in listOf("providers", "discover")) {
            rejects(JSONObject().put("op", op).put("mode", "active"))
            rejects(JSONObject().put("op", op).put("show_tools", false))
        }
    }

    @Test fun legacyRoutedRequestsPreserveRoutesAndPagination() {
        val tools = JSONObject().put("op", "tools").put("provider", provider).put("route_ref", routeRef)
        assertEquals(PhoneMcpProviderRequest.Tools(provider, routeRef, null), PhoneMcpProviderRequest.parse(tools))
        assertEquals(PhoneMcpProviderRequest.Tools(provider, routeRef, "next-page"),
            PhoneMcpProviderRequest.parse(tools.put("cursor", "next-page")))
        val arguments = JSONObject().put("text", "hello")
        val call = JSONObject().put("op", "call").put("provider", provider).put("route_ref", routeRef)
            .put("tool", "echo").put("arguments", arguments)
        assertEquals(PhoneMcpProviderRequest.Call(provider, routeRef, "echo", arguments),
            PhoneMcpProviderRequest.parse(call))
        rejects(call.put("mode", "active"))
        rejects(tools.put("show_tools", false))
    }

    @Test fun disableRequestsNameAnActiveRouteAndCannotCarryAnApproval() {
        fun request() = JSONObject().put("op", "request_disable").put("provider", provider).put("route_ref", routeRef)
        assertEquals(PhoneMcpProviderRequest.RequestDisable(provider, routeRef),
            PhoneMcpProviderRequest.parse(request()))
        for (key in listOf("approved", "decision", "confirmation", "enabled", "arguments", "cursor")) {
            rejects(request().put(key, true))
        }
        rejects(request().apply { remove("provider") })
    }

    @Test fun savingAFileRequiresExactlyTheCapturedRouteUriAndOptionalBasename() {
        val uri = "content://example.provider.exports/a%20b?variant=1"
        fun request() = JSONObject().put("op", "save_file").put("provider", provider)
            .put("route_ref", routeRef).put("uri", uri)
        val expected = PhoneMcpProviderRequest.SaveFile(provider, routeRef, uri, "file")
        assertEquals(expected, PhoneMcpProviderRequest.parse(request()))
        val name = "é".repeat(127) + "a"
        assertEquals(expected.copy(name = name), PhoneMcpProviderRequest.parse(request().put("name", name)))
        for (invalid in listOf("", "file:///data/data/private", "content:///path", "content://a%2fb/path",
            "content://0@authority/path", "content://authority:12/path", "content://authority/p#fragment",
            "content://authority/p\\bad", "content://authority/a b", "content://authority/a\u00a0b",
            "content://authority/bad%2", "content://authority/x?q=%G0", JSONObject.NULL, 5)) {
            rejects(request().put("uri", invalid))
        }
        for (invalid in listOf("", ".", "..", "one/two", "one\\two", "a\u0085b", "é".repeat(128),
            JSONObject.NULL, 4)) rejects(request().put("name", invalid))
        for (key in listOf("data", "path", "mode", "tool", "arguments")) rejects(request().put(key, "x"))
        for (key in listOf("route_ref", "provider", "uri")) rejects(request().apply { remove(key) })
    }

    @Test fun routedOperationsStillRequireAnExactRouteReference() {
        for (op in listOf("tools", "call", "request_disable", "save_file")) {
            fun request() = JSONObject().put("op", op).put("provider", provider).apply {
                if (op == "call") put("tool", "echo").put("arguments", JSONObject())
                if (op == "save_file") put("uri", "content://authority/document")
            }
            rejects(request())
            for (route in listOf("", "0".repeat(31), "0".repeat(33), "A".repeat(32),
                "g".repeat(32), 0, JSONObject.NULL)) {
                rejects(request().put("route_ref", route))
            }
        }
    }

    @Test fun requestLimitCountsUtf8Bytes() {
        val body = JSONObject().put("op", "call").put("provider", provider).put("route_ref", routeRef)
            .put("tool", "echo").put("arguments", JSONObject().put("text", ""))
        val available = PhoneMcpProviderRequest.maxJsonBytes - body.toString().toByteArray(Charsets.UTF_8).size
        body.getJSONObject("arguments").put("text", "a".repeat(available))
        PhoneMcpProviderRequest.parse(body)
        body.getJSONObject("arguments").put("text", "a".repeat(available - 1) + "é")
        rejects(body)
        rejects(plugins("界".repeat(PhoneMcpProviderRequest.maxJsonBytes / 3)))
    }

    @Test fun metadataAlwaysIncludesDescriptionWithoutInactiveCapabilities() {
        for (description in listOf("", "Calendar search", "界".repeat(170), "😀".repeat(128),
            "https://example.test/ run commands")) {
            val row = phoneMcpProviderMetadata(provider, "Example", description)
            assertEquals(setOf("id", "label", "description"), row.keys().asSequence().toSet())
            assertEquals(provider, row.getString("id"))
            assertEquals("Example", row.getString("label"))
            assertEquals(description, row.getString("description"))
        }
    }

    @Test fun wireDescriptionIsNormalizedAndBoundedIndependentlyOfIngestion() {
        val boundary = "x".repeat(496) + "😀".repeat(4)
        val cases = mapOf(
            "x".repeat(100_000) to "x".repeat(500),
            boundary + "tail" to boundary,
            "  \u202ERead\n音楽\u0000  " to "Read 音楽",
            "é".repeat(300) to "é".repeat(256),
        )
        for ((raw, expected) in cases) {
            val row = phoneMcpProviderMetadata(provider, "Example", raw)
            assertEquals(expected, row.getString("description"))
            assertEquals(setOf("id", "label", "description"), row.keys().asSequence().toSet())
            assertEquals(provider, row.getString("id"))
        }
    }

    @Test fun wireLabelsAreBoundedByUtf8WithoutSplittingCodePoints() {
        val cases = mapOf(
            "" to "",
            "ordinary label" to "ordinary label",
            "a".repeat(257) to "a".repeat(256),
            "é".repeat(129) to "é".repeat(128),
            "界".repeat(86) to "界".repeat(85),
            "😀".repeat(65) to "😀".repeat(64),
            ("a".repeat(252) + "😀tail") to ("a".repeat(252) + "😀"),
            ("a".repeat(253) + "😀tail") to "a".repeat(253),
        )
        for ((label, expected) in cases) {
            assertEquals(expected, phoneMcpProviderMetadata(provider, label, "").getString("label"))
        }
    }

    @Test fun catalogAndApprovalUseComponentIdentityWithoutAnAuthorizedRoute() {
        val id = "example.provider/example.provider.Service"
        assertSame(PhoneMcpProviderRequest.Discover,
            PhoneMcpProviderRequest.parse(JSONObject().put("op", "discover")))
        val approval = JSONObject().put("op", "request_enable").put("provider", id)
        assertEquals(PhoneMcpProviderRequest.RequestEnable(id), PhoneMcpProviderRequest.parse(approval))
        assertThrows(IllegalArgumentException::class.java) {
            PhoneMcpProviderRequest.parse(approval.put("route_ref", "0".repeat(32)))
        }
    }

    @Test fun approvalDoesNotAcceptAnEmbeddedDecision() {
        for (decision in listOf("accept", "deny", true, false)) {
            rejects(JSONObject().put("op", "request_enable").put("provider", provider).put("decision", decision))
        }
        rejects(JSONObject().put("op", "request_enable").put("provider", provider).put("enabled", true))
        rejects(JSONObject().put("op", "request_enable").put("provider", provider).put("mode", "active"))
    }
}
