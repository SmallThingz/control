package app.smallthingz.control.qa.mcpprovider;

import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

public final class FixtureProtocolTest {
    private static int checks;
    private static long calls;
    private static final FixtureProtocol.Counters counters = new FixtureProtocol.Counters() {
        public long generation() { return 7; }
        public long recordCall() { return ++calls; }
    };
    private static void check(boolean value) { checks++; if (!value) throw new AssertionError("check " + checks); }
    private static JSONObject request(String method) throws Exception {
        return new JSONObject().put("jsonrpc", "2.0").put("id", "fixture-1").put("method", method)
                .put("params", new JSONObject().put("_meta", new JSONObject()
                        .put("io.modelcontextprotocol/protocolVersion", FixtureProtocol.VERSION)
                        .put("io.modelcontextprotocol/clientCapabilities", new JSONObject())
                        .put("io.modelcontextprotocol/clientInfo", new JSONObject().put("name", "control").put("version", "1"))));
    }
    private static JSONObject reply(String raw) throws Exception {
        String response = FixtureProtocol.reply(raw, "long", counters);
        check(response.getBytes(StandardCharsets.UTF_8).length <= FixtureProtocol.MAX_BYTES);
        JSONObject json = new JSONObject(response);
        check(json.getString("jsonrpc").equals("2.0") && json.has("result") != json.has("error"));
        return json;
    }
    private static void rejects(String raw, int code) throws Exception {
        long before = calls;
        check(reply(raw).getJSONObject("error").getInt("code") == code);
        check(calls == before);
    }
    private static JSONObject call(String name, JSONObject arguments) throws Exception {
        JSONObject request = request("tools/call");
        request.getJSONObject("params").put("name", name).put("arguments", arguments);
        return request;
    }
    public static void main(String[] args) throws Exception {
        JSONObject discovery = reply(request("server/discover").toString()).getJSONObject("result");
        check(discovery.getString("resultType").equals("complete"));
        check(discovery.getJSONArray("supportedVersions").getString(0).equals(FixtureProtocol.VERSION));
        check(discovery.getJSONObject("capabilities").has("tools"));
        check(discovery.getInt("ttlMs") == 0 && discovery.getString("cacheScope").equals("private"));
        JSONObject listing = reply(request("tools/list").toString()).getJSONObject("result");
        check(listing.getJSONArray("tools").length() == 2);
        check(listing.getJSONArray("tools").getJSONObject(0).getString("name").equals("fixture_status"));
        check(listing.getJSONArray("tools").getJSONObject(1).getString("name").equals("fixture_echo"));
        check(listing.getString("cacheScope").equals("private") && listing.getInt("ttlMs") == 0);
        check(!listing.has("nextCursor") && calls == 0);
        JSONObject status = reply(call("fixture_status", new JSONObject()).toString()).getJSONObject("result");
        check(!status.getBoolean("isError") && status.getJSONObject("structuredContent").getLong("generation") == 7);
        check(status.getJSONObject("structuredContent").getLong("tool_calls") == 1 && calls == 1);
        String unicode = "😀".repeat(32);
        JSONObject echo = reply(call("fixture_echo", new JSONObject().put("text", unicode)).toString()).getJSONObject("result");
        check(echo.getJSONObject("structuredContent").getString("text").equals(unicode));
        check(echo.getJSONArray("content").getJSONObject(0).getString("type").equals("text"));
        check(calls == 2);
        rejects(call("fixture_echo", new JSONObject().put("text", unicode + "a")).toString(), -32602);
        rejects(call("fixture_echo", new JSONObject().put("text", "\ud800")).toString(), -32602);
        rejects(call("fixture_echo", new JSONObject().put("text", 5)).toString(), -32602);
        rejects(call("fixture_echo", new JSONObject().put("text", "x").put("extra", true)).toString(), -32602);
        rejects(call("fixture_status", new JSONObject().put("extra", true)).toString(), -32602);
        rejects(call("unapproved_tool", new JSONObject()).toString(), -32602);
        JSONObject cursor = request("tools/list"); cursor.getJSONObject("params").put("cursor", "stale");
        rejects(cursor.toString(), -32602);
        JSONObject badVersion = request("tools/list");
        badVersion.getJSONObject("params").getJSONObject("_meta").put("io.modelcontextprotocol/protocolVersion", "old");
        rejects(badVersion.toString(), -32602);
        JSONObject noMeta = request("tools/list"); noMeta.getJSONObject("params").remove("_meta");
        rejects(noMeta.toString(), -32602);
        rejects(request("unknown").toString(), -32601);
        rejects(request("tools/list").put("id", 1).toString(), -32600);
        rejects(request("tools/list").put("id", "é".repeat(65)).toString(), -32600);
        rejects(request("tools/list").toString() + "{}", -32600);
        rejects(" ".repeat(8193), -32600);
        rejects("[".repeat(17) + "]".repeat(17), -32600);
        rejects("{\"bad\":\"raw\nnewline\"}", -32600);
        rejects(null, -32600);
        System.out.println("FixtureProtocolTest: " + checks + " checks passed (host org.json, no Binder runtime)");
    }
}
