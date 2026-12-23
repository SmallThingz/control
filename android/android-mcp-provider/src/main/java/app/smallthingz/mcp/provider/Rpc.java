package app.smallthingz.mcp.provider;

import java.io.IOException;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class Rpc {
    static final String VERSION = "2026-07-28";
    interface Admit { McpCall forTool(McpTool tool); }

    static String encode(JSONObject object) { return WireJson.encode(object); }

    static String reply(String message, Map<String, McpTool> tools, Grants.State grant, Admit admit) throws JSONException {
        JSONObject input;
        try { input = WireJson.parse(message); }
        catch (IOException | JSONException | IllegalArgumentException | IllegalStateException e) {
            return error(JSONObject.NULL, -32700, "Invalid JSON");
        }
        Object id = input.opt("id");
        if (!(id instanceof String) || !"2.0".equals(input.opt("jsonrpc")) || !(input.opt("method") instanceof String))
            return error(JSONObject.NULL, -32600, "Invalid request");
        JSONObject params = input.optJSONObject("params");
        JSONObject meta = params == null ? null : params.optJSONObject("_meta");
        if (meta == null || !VERSION.equals(meta.opt("io.modelcontextprotocol/protocolVersion"))
                || meta.optJSONObject("io.modelcontextprotocol/clientCapabilities") == null)
            return error(id, -32602, "Invalid MCP metadata");
        switch (input.getString("method")) {
            case "server/discover":
                return success(id, cache().put("supportedVersions", new JSONArray().put(VERSION))
                        .put("capabilities", new JSONObject().put("tools", new JSONObject())));
            case "tools/list": return list(id, params, tools, grant);
            case "tools/call":
                Object name = params.opt("name");
                JSONObject args = params.has("arguments") ? params.optJSONObject("arguments") : new JSONObject();
                McpTool tool = name instanceof String ? tools.get(name) : null;
                if (args == null || !grant.permits(tool)) return error(id, -32602, "Invalid tool or arguments");
                McpCall call = admit.forTool(tool);
                call.requireAccess();
                JSONObject result;
                try { result = call.invoke(() -> tool.handler.call(call, args)); }
                catch (McpCall.Revoked | McpCall.Unavailable stale) { throw stale; }
                catch (McpTool.InvalidArguments invalid) { return error(id, -32602, "Invalid tool arguments"); }
                catch (Exception failure) { result = McpTool.error("Tool execution failed"); }
                finally { call.finish(); }
                call.requireAccess();
                if (result == null || result.optJSONArray("content") == null
                        || (result.has("isError") && !(result.opt("isError") instanceof Boolean)))
                    return error(id, -32603, "Invalid tool result");
                return success(id, result);
            default: return error(id, -32601, "Unknown method");
        }
    }

    private static JSONObject cache() throws JSONException {
        return new JSONObject().put("ttlMs", 0).put("cacheScope", "private");
    }

    private static String list(Object id, JSONObject params, Map<String, McpTool> tools, Grants.State grants)
            throws JSONException {
        Object cursor = params.opt("cursor");
        if (params.has("cursor") && (!(cursor instanceof String) || !grants.permits(tools.get(cursor))))
            return error(id, -32602, "Invalid cursor");
        JSONArray page = new JSONArray();
        JSONObject result = cache().put("tools", page);
        String previous = null;
        for (McpTool tool : tools.values()) {
            if (!grants.permits(tool) || (cursor != null && tool.name.compareTo((String)cursor) <= 0)) continue;
            page.put(new JSONObject(tool.descriptor));
            result.put("nextCursor", tool.name);
            boolean fits = page.length() <= 32;
            if (fits) {
                try { encode(envelope(id, result)); fits = fitsControlPage(page, tool.name); }
                catch (IllegalArgumentException large) { fits = false; }
            }
            if (!fits) {
                if (previous == null) return error(id, -32603, "Tool descriptor exceeds message limit");
                page.remove(page.length() - 1);
                result.put("nextCursor", previous);
                return success(id, result);
            }
            previous = tool.name;
        }
        result.remove("nextCursor");
        return success(id, result);
    }

    private static boolean fitsControlPage(JSONArray page, String cursor) throws JSONException {
        JSONObject value = new JSONObject().put("resultType", "complete").put("tools", page).put("nextCursor", cursor);
        JSONObject report = new JSONObject().put("op", "tools").put("status", "ok").put("value", value);
        // The standalone Android receipt has a smaller budget than the provider's Binder message.
        return WireJson.fits(report.toString(), 16 * 1024) && WireJson.fits(encode(report), 16 * 1024);
    }

    static void requirePageable(JSONObject descriptor, String name) {
        try {
            if (fitsControlPage(new JSONArray().put(descriptor), name)) return;
        } catch (JSONException invalid) { throw new IllegalArgumentException("Invalid tool descriptor", invalid); }
        throw new IllegalArgumentException("Tool descriptor cannot fit a Control catalog page");
    }

    private static JSONObject envelope(Object id, JSONObject result) throws JSONException {
        return new JSONObject().put("jsonrpc", "2.0").put("id", id)
                .put("result", result.put("resultType", "complete"));
    }
    private static String success(Object id, JSONObject result) throws JSONException {
        try { return encode(envelope(id, result)); }
        catch (IllegalArgumentException invalid) { return error(id, -32603, "Result exceeds transport limits"); }
    }
    private static String error(Object id, int code, String message) throws JSONException {
        return encode(new JSONObject().put("jsonrpc", "2.0").put("id", id)
                .put("error", new JSONObject().put("code", code).put("message", message)));
    }
}
