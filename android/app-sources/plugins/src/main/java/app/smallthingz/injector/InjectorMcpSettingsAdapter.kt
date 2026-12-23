package app.smallthingz.injector

import android.content.Context
import app.smallthingz.mcp.provider.McpCall
import app.smallthingz.mcp.provider.McpTool
import org.json.JSONObject

/** App settings bridge for the pinned android-mcp-provider public API. */
internal class InjectorMcpSettingsAdapter internal constructor(
    private val read: (PluginTool, JSONObject) -> JSONObject,
) {
    companion object {
        /**
         * Register only settings tools. The supplied dispatcher owns caller-bound durable receipts,
         * including replay/conflict handling and access rechecks before deferred theme effects.
         * Keep the SDK call intact; do not substitute a direct ControlAppSettings.requestTheme call.
         */
        fun create(
            context: Context,
            dispatch: (McpCall, PluginTool, JSONObject) -> JSONObject,
        ): List<McpTool> = InjectorMcpSettingsAdapter(
            ControlAppReads(context.applicationContext)::read,
        ).tools(dispatch)
    }

    // Registration is injectable so descriptor parity can be checked without SDK grants or reflection.
    internal fun tools(
        dispatch: (McpCall, PluginTool, JSONObject) -> JSONObject,
        register: (JSONObject, String, String, McpTool.Handler) -> McpTool = ::McpTool,
    ): List<McpTool> = listOf(
        register(controlToolSchema(PluginTool.SETTINGS), PluginTool.SETTINGS.description, "1",
            McpTool.Handler { call, arguments -> getSettings(arguments, call::requireAccess) }),
        register(controlToolSchema(PluginTool.SET_THEME), PluginTool.SET_THEME.description, "1",
            McpTool.Handler { call, arguments ->
                setTheme(arguments, call::requireAccess) { tool, accepted ->
                    dispatch(call, tool, accepted)
                }
            }),
    )

    // These operation seams test ordering and domain parity, not SDK authorization. Registered
    // handlers always bind requireAccess to the SDK-issued McpCall above.
    internal fun getSettings(arguments: JSONObject, requireAccess: () -> Unit): JSONObject =
        execute(PluginTool.SETTINGS, arguments, requireAccess) {
            read(PluginTool.SETTINGS, arguments)
        }

    internal fun setTheme(
        arguments: JSONObject,
        requireAccess: () -> Unit,
        dispatch: (PluginTool, JSONObject) -> JSONObject,
    ): JSONObject = execute(PluginTool.SET_THEME, arguments, requireAccess) {
        dispatch(PluginTool.SET_THEME, arguments)
    }

    private fun execute(
        tool: PluginTool,
        arguments: JSONObject,
        requireAccess: () -> Unit,
        operation: () -> JSONObject,
    ): JSONObject {
        if (!controlToolAccepts(tool, arguments)) throw McpTool.InvalidArguments()
        requireAccess()
        val snapshot = operation()
        requireAccess()
        // Match handleStatusRpc's tool payload. The SDK owns the surrounding RPC envelope.
        return McpTool.result(snapshot.toString(), snapshot)
            .put("isError", snapshot.optString("status") in
                setOf("failed", "cancelled", "conflict", "unknown", "not_found"))
    }
}
