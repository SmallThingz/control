package app.smallthingz.injector

import android.app.Application
import android.content.res.Configuration
import app.smallthingz.mcp.provider.McpTool
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import smallthingz.ui.components.NativeThemeMode

/** Domain/adapter tests only: no SDK call, caller, grant, or consent is manufactured. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class InjectorMcpSettingsAdapterTest {
    @Test fun registersOnlySettingsToolsWithUnchangedDescriptorsAndApprovalCopy() {
        val descriptors = mutableListOf<JSONObject>()
        val scopes = mutableListOf<String>()
        val versions = mutableListOf<String>()
        val adapter = InjectorMcpSettingsAdapter { _, _ -> error("Registration must not read") }
        val tools = adapter.tools(
            dispatch = { _, _, _ -> error("Registration must not dispatch") },
            register = { descriptor, scope, version, handler ->
                descriptors += descriptor
                scopes += scope
                versions += version
                McpTool(descriptor, scope, version, handler)
            },
        )
        val expected = listOf(PluginTool.SETTINGS, PluginTool.SET_THEME)
        assertEquals(expected.map { it.wireName }, tools.map { it.name })
        assertEquals(expected.map { it.description }, scopes)
        assertEquals(scopes, tools.map { it.scope })
        assertEquals(listOf("1", "1"), versions)
        expected.zip(descriptors).forEach { (tool, descriptor) ->
            assertJsonEquals(controlToolSchema(tool), descriptor)
        }
        assertEquals(0, descriptors[0].getJSONObject("inputSchema").getJSONArray("required").length())
        assertFalse(descriptors[0].getJSONObject("inputSchema").getBoolean("additionalProperties"))
        assertTrue(descriptors[0].getJSONObject("annotations").getBoolean("readOnlyHint"))
        assertFalse(descriptors[1].getJSONObject("annotations").getBoolean("readOnlyHint"))
    }

    @Test fun readMatchesDomainAndLegacyRpcForEveryModeAndSystemAppearanceWithoutWriting() {
        for (mode in NativeThemeMode.entries) {
            val controller = controller(mode)
            for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
                val args = JSONObject()
                val events = mutableListOf<String>()
                val snapshot = ControlAppSettings.read(controller, night)
                val adapter = InjectorMcpSettingsAdapter { tool, accepted ->
                    events += "read"
                    assertEquals(PluginTool.SETTINGS, tool)
                    assertSame(args, accepted)
                    snapshot
                }
                val result = adapter.getSettings(args) { events += "access" }
                assertEquals(listOf("access", "read", "access"), events)
                assertSame(snapshot, result.getJSONObject("structuredContent"))
                assertLegacyPayload(PluginTool.SETTINGS, args, snapshot, result)
                val theme = result.getJSONObject("structuredContent").getJSONObject("theme")
                assertEquals(mode.name.lowercase(), theme.getString("mode"))
                assertEquals(mode.name.lowercase(), theme.getString("saved_mode"))
                assertTrue(theme.getBoolean("persistence_confirmed"))
                assertEquals(if (InjectorThemePreferences.isDark(mode, night)) "dark" else "light",
                    theme.getString("effective"))
                assertEquals(listOf("system", "light", "dark"), jsonValue(theme.getJSONArray("available_modes")))
            }
        }
    }

    @Test fun readPreservesPendingSelectionAndUnconfirmedPersistence() {
        val work = mutableListOf<() -> Unit>()
        val delivery = mutableListOf<() -> Unit>()
        val controller = InjectorThemeController(NativeThemeMode.LIGHT,
            persist = { _, _ -> InjectorThemeWriteResult.Failed(null, false) },
            mirror = { error("Failed write must not mirror") },
            execute = { work += it }, dispatch = { delivery += it })
        val adapter = InjectorMcpSettingsAdapter { tool, _ ->
            assertEquals(PluginTool.SETTINGS, tool)
            ControlAppSettings.read(controller, Configuration.UI_MODE_NIGHT_NO)
        }
        controller.select(NativeThemeMode.DARK)
        val pending = adapter.getSettings(JSONObject()) {}.getJSONObject("structuredContent").getJSONObject("theme")
        assertEquals("dark", pending.getString("mode"))
        assertEquals("light", pending.getString("saved_mode"))
        assertTrue(pending.getBoolean("persistence_confirmed"))
        work.removeAt(0).invoke()
        delivery.removeAt(0).invoke()
        val uncertain = adapter.getSettings(JSONObject()) {}.getJSONObject("structuredContent").getJSONObject("theme")
        assertEquals("light", uncertain.getString("mode"))
        assertEquals("light", uncertain.getString("saved_mode"))
        assertFalse(uncertain.getBoolean("persistence_confirmed"))
        assertTrue(work.isEmpty())
        assertTrue(delivery.isEmpty())
    }

    @Test fun validThemeArgumentsReachDomainExactlyOnceAndReceiptPayloadMatchesLegacy() {
        val adapter = InjectorMcpSettingsAdapter { _, _ -> error("Mutation must use supplied dispatcher") }
        for (mode in listOf("system", "light", "dark")) {
            for (status in listOf("succeeded", "pending", "failed", "cancelled", "conflict", "unknown", "not_found")) {
                val args = themeArgs(mode, "request-${mode}_1.2")
                val snapshot = JSONObject().put("request_id", args.getString("request_id"))
                    .put("status", status).put("requested_mode", mode).put("persisted", status == "succeeded")
                    .put("message", "Domain receipt\nPreserve its details.").put("revision", 7)
                val events = mutableListOf<String>()
                val result = adapter.setTheme(args, { events += "access" }) { tool, accepted ->
                    events += "dispatch"
                    assertEquals(PluginTool.SET_THEME, tool)
                    assertSame(args, accepted)
                    snapshot
                }
                assertEquals(listOf("access", "dispatch", "access"), events)
                assertSame(snapshot, result.getJSONObject("structuredContent"))
                assertLegacyPayload(PluginTool.SET_THEME, args, snapshot, result)
                assertEquals(status in setOf("failed", "cancelled", "conflict", "unknown", "not_found"),
                    result.getBoolean("isError"))
            }
        }
        // Boundary-length request IDs are forwarded intact, not normalized or replaced.
        val args = themeArgs(requestId = "a".repeat(128))
        adapter.setTheme(args, {}) { _, accepted ->
            assertSame(args, accepted)
            JSONObject().put("status", "unknown")
        }
    }

    @Test fun invalidArgumentsMatchLegacyRejectionBeforeAccessReadOrDispatch() {
        val adapter = InjectorMcpSettingsAdapter { _, _ -> error("Invalid arguments read settings") }
        val invalidSettings = listOf(
            JSONObject().put("mode", "dark"), JSONObject().put("request_id", "read-1"),
            JSONObject().put("extra", JSONObject.NULL), JSONObject().put("_meta", JSONObject()),
        )
        val invalidThemes = mutableListOf(
            JSONObject(), JSONObject().put("mode", "dark"), JSONObject().put("request_id", "theme-1"),
            themeArgs().put("extra", true),
        )
        for (mode in listOf("", "Dark", "DARK", " dark", "dark ", "auto", true, 1, JSONObject.NULL,
            JSONObject(), JSONArray())) invalidThemes += themeArgs().put("mode", mode)
        for (id in listOf("", " ", "a b", "a/b", "a".repeat(129), "é", true, 1,
            JSONObject.NULL, JSONObject(), JSONArray())) invalidThemes += themeArgs().put("request_id", id)
        for ((tool, arguments) in listOf(PluginTool.SETTINGS to invalidSettings, PluginTool.SET_THEME to invalidThemes)) {
            for (args in arguments) {
                assertFalse(controlToolAccepts(tool, args))
                assertThrows(McpTool.InvalidArguments::class.java) {
                    if (tool == PluginTool.SETTINGS) adapter.getSettings(args) { error("Invalid arguments checked access") }
                    else adapter.setTheme(args, { error("Invalid arguments checked access") }) { _, _ ->
                        error("Invalid arguments dispatched")
                    }
                }
                val legacy = JSONObject(handleStatusRpc(request(tool, args), true) { _, _ ->
                    error("Legacy invalid arguments dispatched")
                })
                assertEquals(-32602, legacy.getJSONObject("error").getInt("code"))
            }
        }
    }

    @Test fun malformedUnicodeIsRejectedAtDomainBoundaryBeforeDispatch() {
        // Raw wire parsers can reject these earlier as parse errors; exercise decoded arguments here.
        val adapter = InjectorMcpSettingsAdapter { _, _ -> error("Mutation must not read") }
        for (field in listOf("mode", "request_id")) {
            val args = themeArgs().put(field, "\uD800")
            assertFalse(controlToolAccepts(PluginTool.SET_THEME, args))
            assertThrows(McpTool.InvalidArguments::class.java) {
                adapter.setTheme(args, { error("Invalid arguments checked access") }) { _, _ ->
                    error("Invalid arguments dispatched")
                }
            }
        }
    }

    @Test fun failedAccessChecksBlockDomainOrWithholdResultWithoutRetrying() {
        for (tool in listOf(PluginTool.SETTINGS, PluginTool.SET_THEME)) {
            for (failAt in listOf(1, 2)) {
                var checks = 0
                var operations = 0
                val failure = SecurityException("Access check seam failure")
                val requireAccess = { checks++; if (checks == failAt) throw failure }
                val domain: (PluginTool, JSONObject) -> JSONObject = { actual, _ ->
                    assertEquals(tool, actual)
                    operations++
                    JSONObject().put("status", "unknown")
                }
                val adapter = InjectorMcpSettingsAdapter(domain)
                val thrown = assertThrows(SecurityException::class.java) {
                    if (tool == PluginTool.SETTINGS) adapter.getSettings(JSONObject(), requireAccess)
                    else adapter.setTheme(themeArgs(), requireAccess, domain)
                }
                assertSame(failure, thrown)
                assertEquals(failAt, checks)
                assertEquals(failAt - 1, operations)
            }
        }
    }

    @Test fun domainFailurePropagatesToSdkWithoutReplayOrInventedReceipt() {
        for (tool in listOf(PluginTool.SETTINGS, PluginTool.SET_THEME)) {
            var checks = 0
            var operations = 0
            val failure = IllegalStateException("Domain unavailable")
            val domain: (PluginTool, JSONObject) -> JSONObject = { _, _ -> operations++; throw failure }
            val adapter = InjectorMcpSettingsAdapter(domain)
            val thrown = assertThrows(IllegalStateException::class.java) {
                if (tool == PluginTool.SETTINGS) adapter.getSettings(JSONObject()) { checks++ }
                else adapter.setTheme(themeArgs(), { checks++ }, domain)
            }
            assertSame(failure, thrown)
            assertEquals(1, checks)
            assertEquals(1, operations)
        }
    }

    private fun controller(mode: NativeThemeMode) = InjectorThemeController(mode,
        persist = { _, _ -> error("Read must not persist") }, mirror = { error("Read must not mirror") },
        execute = { error("Read must not enqueue") }, dispatch = { error("Read must not dispatch") })

    private fun themeArgs(mode: String = "dark", requestId: String = "theme-1") =
        JSONObject().put("mode", mode).put("request_id", requestId)

    private fun request(tool: PluginTool, arguments: JSONObject): String = JSONObject()
        .put("jsonrpc", "2.0").put("id", "adapter-test").put("method", "tools/call")
        .put("params", JSONObject().put("name", tool.wireName).put("arguments", arguments)
            .put("_meta", JSONObject().put("io.modelcontextprotocol/protocolVersion", "2026-07-28")
                .put("io.modelcontextprotocol/clientCapabilities", JSONObject())))
        .toString()

    private fun assertLegacyPayload(tool: PluginTool, arguments: JSONObject, snapshot: JSONObject, actual: JSONObject) {
        val legacy = JSONObject(handleStatusRpc(request(tool, arguments), true) { acceptedTool, _ ->
            assertEquals(tool, acceptedTool)
            snapshot
        }).getJSONObject("result")
        assertEquals(setOf("content", "structuredContent", "isError"), actual.keys().asSequence().toSet())
        for (key in listOf("content", "structuredContent", "isError")) {
            assertEquals(key, jsonValue(legacy.get(key)), jsonValue(actual.get(key)))
        }
        val content = actual.getJSONArray("content")
        assertEquals(1, content.length())
        assertEquals("text", content.getJSONObject(0).getString("type"))
        assertJsonEquals(snapshot, JSONObject(content.getJSONObject(0).getString("text")))
    }

    private fun assertJsonEquals(expected: JSONObject, actual: JSONObject) =
        assertEquals(jsonValue(expected), jsonValue(actual))

    private fun jsonValue(value: Any?): Any? = when (value) {
        is JSONObject -> value.keys().asSequence().associateWith { jsonValue(value.get(it)) }
        is JSONArray -> (0 until value.length()).map { jsonValue(value.get(it)) }
        is Number -> value.toString()
        JSONObject.NULL -> null
        else -> value
    }
}
