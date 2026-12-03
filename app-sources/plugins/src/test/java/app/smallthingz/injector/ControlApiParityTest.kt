package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ControlApiParityTest {
    private fun call(name: String, args: JSONObject, manage: Boolean = true,
        dispatch: (PluginTool, JSONObject) -> JSONObject?) = JSONObject(handleStatusRpc(
        JSONObject().put("jsonrpc", "2.0").put("id", "parity").put("method", "tools/call")
            .put("params", JSONObject().put("name", name).put("arguments", args)
                .put("_meta", JSONObject().put("io.modelcontextprotocol/protocolVersion", "2026-07-28")
                    .put("io.modelcontextprotocol/clientCapabilities", JSONObject()))).toString(), manage, dispatch))

    @Test fun themeSelectionRequiresExplicitModeRequestAndManagement() {
        var calls = 0
        val dispatch: (PluginTool, JSONObject) -> JSONObject = { tool, args ->
            calls++
            assertEquals(PluginTool.SET_THEME, tool)
            JSONObject().put("status", "succeeded").put("mode", args.getString("mode"))
        }
        for (mode in listOf("system", "light", "dark")) {
            val args = JSONObject().put("request_id", "theme-$mode").put("mode", mode)
            assertEquals(mode, call("set_theme", args, dispatch = dispatch)
                .getJSONObject("result").getJSONObject("structuredContent").getString("mode"))
            assertEquals(-32003, call("set_theme", args, false, dispatch).getJSONObject("error").getInt("code"))
        }
        for (args in listOf(JSONObject().put("mode", "dark"),
            JSONObject().put("request_id", "theme").put("mode", "toggle"),
            JSONObject().put("request_id", "theme").put("mode", "light").put("permission", "root"))) {
            assertEquals(-32602, call("set_theme", args, dispatch = dispatch).getJSONObject("error").getInt("code"))
        }
        assertEquals(3, calls)
    }

    @Test fun applicationDetailsRequiresExactPackageAndCannotExpandReadGrants() {
        var calls = 0
        val args = JSONObject().put("plugin_id", "sensor-blocker").put("package_name", "org.example.app")
        val dispatch: (PluginTool, JSONObject) -> JSONObject = { tool, _ ->
            calls++; assertEquals(PluginTool.APPLICATION_DETAILS, tool); JSONObject().put("status", "loading")
        }
        assertFalse(call("get_plugin_application_details", args, dispatch = dispatch)
            .getJSONObject("result").getBoolean("isError"))
        assertEquals(-32003, call("get_plugin_application_details", args, false, dispatch).getJSONObject("error").getInt("code"))
        for (name in listOf("", "../app", "org.example.*", "app name", "a".repeat(256))) {
            assertEquals(-32602, call("get_plugin_application_details", JSONObject(args.toString()).put("package_name", name),
                dispatch = dispatch).getJSONObject("error").getInt("code"))
        }
        assertEquals(1, calls)
    }

    @Test fun installedPluginPaginationRemainsAvailableToExistingReadGrant() {
        var calls = 0
        val dispatch: (PluginTool, JSONObject) -> JSONObject = { tool, args ->
            calls++; assertEquals(PluginTool.LIST, tool)
            assertEquals(20, args.getInt("offset")); assertEquals(5, args.getInt("limit"))
            JSONObject().put("status", "ready")
        }
        val args = JSONObject().put("offset", 20).put("limit", 5)
        assertTrue(call("list_plugins", args, false, dispatch).has("result"))
        for (invalid in listOf(JSONObject().put("limit", 21), JSONObject().put("offset", -1),
            JSONObject().put("offset", 1.5), JSONObject().put("limit", "5"))) {
            assertEquals(-32602, call("list_plugins", invalid, false, dispatch).getJSONObject("error").getInt("code"))
        }
        assertEquals(1, calls)
    }
}
