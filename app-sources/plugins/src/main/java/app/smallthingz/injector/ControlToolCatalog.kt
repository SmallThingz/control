package app.smallthingz.injector

import android.content.Context
import app.smallthingz.mcp.provider.McpCall
import app.smallthingz.mcp.provider.McpTool
import org.json.JSONObject
import java.util.Collections

/** Reuses the complete production schema/validator, including staged ZIP reads and numeric types. */
internal object ControlToolCatalog {
    private fun request(method: String, params: JSONObject): String = JSONObject()
        .put("jsonrpc", "2.0").put("id", 1).put("method", method)
        .put("params", params.put("_meta", JSONObject()
            .put("io.modelcontextprotocol/protocolVersion", "2026-07-28")
            .put("io.modelcontextprotocol/clientCapabilities", JSONObject())))
        .toString()

    fun descriptors(): List<JSONObject> {
        val result = mutableListOf<JSONObject>()
        var cursor: String? = null
        do {
            val params = JSONObject().apply { cursor?.let { put("cursor", it) } }
            val page = JSONObject(handleStatusRpc(request("tools/list", params), true) { _, _ ->
                error("Catalog enumeration cannot execute a tool")
            }).getJSONObject("result")
            val tools = page.getJSONArray("tools")
            for (index in 0 until tools.length()) result += tools.getJSONObject(index)
            cursor = page.optString("nextCursor").takeIf { it.isNotEmpty() }
        } while (cursor != null)
        check(result.map { it.getString("name") }.toSet() == PluginTool.entries.map { it.wireName }.toSet())
        return result
    }

    internal fun validate(tool: PluginTool, args: JSONObject, readStage: (String) -> ByteArray): JSONObject {
        var checked: JSONObject? = null
        handleStatusRpc(request("tools/call", JSONObject().put("name", tool.wireName).put("arguments", args)),
            true, readStage) { dispatched, accepted ->
            check(dispatched == tool)
            checked = accepted
            JSONObject()
        }
        return checked ?: throw McpTool.InvalidArguments()
    }

    fun create(context: Context, dispatch: (McpCall, PluginTool, JSONObject) -> JSONObject?): List<McpTool> =
        Collections.unmodifiableList(descriptors().map { descriptor ->
            val tool = PluginTool.entries.single { it.wireName == descriptor.getString("name") }
            McpTool(descriptor, tool.description, "1") { call, args ->
                call.requireAccess()
                val checked = validate(tool, args) { digest ->
                    call.requireAccess() // Inspection does not acquire durable effect authority.
                    LocalMiuiStagedZip.read(context.cacheDir, digest)
                }
                call.requireAccess()
                val snapshot = dispatch(call, tool, checked) ?: throw SecurityException("Access revoked")
                // SDK owns the final deadline and revision check, including an already-finished effect.
                val result = McpTool.result(snapshot.toString(), snapshot).put("isError", snapshot.optString("status") in
                    setOf("failed", "cancelled", "conflict", "unknown", "not_found"))
                // Preserve the input projection's compact-text fallback, leaving envelope room
                // for the SDK while keeping every value in structuredContent.
                if (tool == PluginTool.GET_INPUTS && result.toString().toByteArray(Charsets.UTF_8).size > 60 * 1024)
                    result.put("content", McpTool.text("Requested input data is in structuredContent.").getJSONArray("content"))
                result
            }
        })
}
