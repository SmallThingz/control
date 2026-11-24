package app.smallthingz.control.qa.mcpprovider;

import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Deliberately small read-only tool surface using Control's existing Android MCP v1 profile. */
final class FixtureProtocol {
    static final String VERSION = "2026-07-28";
    static final int MAX_BYTES = 8192;

    interface Counters {
        long generation();
        long recordCall();
    }

    static String reply(String raw, String variant, Counters counters) throws Exception {
        Object id = JSONObject.NULL;
        try {
            if (!safeJson(raw)) throw new Invalid(-32600);
            JSONTokener tokens = new JSONTokener(raw);
            Object parsed = tokens.nextValue();
            if (!(parsed instanceof JSONObject) || tokens.nextClean() != 0) throw new Invalid(-32600);
            JSONObject request = (JSONObject) parsed;
            if (!(request.opt("id") instanceof String)) throw new Invalid(-32600);
            String requestId = request.getString("id");
            if (requestId.isEmpty() || !validText(requestId)) throw new Invalid(-32600);
            id = requestId;
            if (!"2.0".equals(request.opt("jsonrpc"))) throw new Invalid(-32600);
            JSONObject params = request.optJSONObject("params");
            JSONObject meta = params == null ? null : params.optJSONObject("_meta");
            if (meta == null || !VERSION.equals(meta.opt("io.modelcontextprotocol/protocolVersion"))
                    || meta.optJSONObject("io.modelcontextprotocol/clientCapabilities") == null
                    || meta.optJSONObject("io.modelcontextprotocol/clientInfo") == null) throw new Invalid(-32602);
            JSONObject result = new JSONObject().put("resultType", "complete");
            Object method = request.opt("method");
            if ("server/discover".equals(method)) {
                result.put("supportedVersions", new JSONArray().put(VERSION))
                        .put("capabilities", new JSONObject().put("tools", new JSONObject()))
                        .put("_meta", new JSONObject().put("io.modelcontextprotocol/serverInfo",
                                new JSONObject().put("name", "control-qa-fixture").put("version", "1")));
                cache(result);
            } else if ("tools/list".equals(method)) {
                if (params.has("cursor")) throw new Invalid(-32602);
                result.put("tools", new JSONArray()
                        .put(tool("fixture_status", "Read this synthetic provider's state and counters.", false))
                        .put(tool("fixture_echo", "Return at most 128 UTF-8 bytes of synthetic text unchanged.", true)));
                cache(result);
            } else if ("tools/call".equals(method)) {
                JSONObject args = params.optJSONObject("arguments");
                if (args == null) throw new Invalid(-32602);
                JSONObject data;
                if ("fixture_status".equals(params.opt("name"))) {
                    if (args.length() != 0) throw new Invalid(-32602);
                    data = new JSONObject().put("fixture", "control-qa").put("variant", variant)
                            .put("generation", counters.generation());
                } else if ("fixture_echo".equals(params.opt("name"))) {
                    if (args.length() != 1 || !(args.opt("text") instanceof String)
                            || !validText(args.getString("text")))
                        throw new Invalid(-32602);
                    data = new JSONObject().put("text", args.getString("text")).put("variant", variant);
                } else throw new Invalid(-32602);
                data.put("tool_calls", counters.recordCall());
                result.put("content", new JSONArray().put(new JSONObject().put("type", "text").put("text", data.toString())))
                        .put("structuredContent", data).put("isError", false);
            } else throw new Invalid(-32601);
            String response = new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString();
            if (response.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) throw new IllegalStateException("Response bound");
            return response;
        } catch (Invalid invalid) { return error(id, invalid.code); }
        catch (org.json.JSONException malformed) { return error(id, -32600); }
    }

    private static boolean validText(String text) {
        if (text.getBytes(StandardCharsets.UTF_8).length > 128) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i == text.length() || !Character.isLowSurrogate(text.charAt(i))) return false;
            } else if (Character.isLowSurrogate(c)) return false;
        }
        return true;
    }

    private static void cache(JSONObject result) throws Exception { result.put("ttlMs", 0).put("cacheScope", "private"); }

    private static JSONObject tool(String name, String description, boolean echo) throws Exception {
        JSONObject properties = new JSONObject();
        if (echo) properties.put("text", new JSONObject().put("type", "string").put("maxLength", 128));
        JSONObject schema = new JSONObject().put("type", "object").put("properties", properties)
                .put("additionalProperties", false);
        if (echo) schema.put("required", new JSONArray().put("text"));
        return new JSONObject().put("name", name).put("description", description).put("inputSchema", schema)
                .put("annotations", new JSONObject().put("readOnlyHint", true).put("destructiveHint", false));
    }

    private static String error(Object id, int code) throws Exception {
        return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("error",
                new JSONObject().put("code", code).put("message", "Invalid fixture request")).toString();
    }

    private static boolean safeJson(String raw) {
        if (raw == null || raw.length() > MAX_BYTES || raw.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) return false;
        int depth = 0; boolean quoted = false, escaped = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < ' ' && (quoted || "\t\n\r".indexOf(c) < 0)) return false;
            if (quoted) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') quoted = false;
            } else if (c == '"') quoted = true;
            else if (c == '[' || c == '{') { if (++depth > 16) return false; }
            else if (c == ']' || c == '}') { if (--depth < 0) return false; }
            else if (c == '\'' || c == '/' || c == '#') return false;
        }
        return depth == 0 && !quoted;
    }

    private static final class Invalid extends Exception {
        final int code;
        Invalid(int code) { this.code = code; }
    }
}
