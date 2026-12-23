package app.smallthingz.mcp.provider;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProviderRpcTest extends ProviderTestFixture {
    private final Map<String, McpTool> tools = new TreeMap<>();
    private String service;
    private final AtomicInteger actions = new AtomicInteger();

    private McpTool register(String name, String scope, String version, McpInputs inputs, McpTool.Action action) {
        McpTool tool = McpTool.action(name, scope, version, inputs, action);
        tools.put(name, tool);
        return tool;
    }

    private void grant(String... names) throws Exception {
        service = initialize(ProviderGrantTest.Notes.class, tools.values());
        Grants.Pending p = issue(service, caller, tools.values());
        grants.approve(p, Arrays.asList(names), app);
    }

    private JSONObject reply(String method, JSONObject params) throws Exception {
        String raw = Rpc.reply(request(method, params), tools, grants.read(service, caller), tool -> liveCall());
        assertTrue(raw.getBytes(StandardCharsets.UTF_8).length <= 65536);
        JSONObject response = new JSONObject(raw);
        assertEquals("fixture-1", response.getString("id"));
        return response;
    }

    private JSONObject call(String name, Object args) throws Exception {
        return reply("tools/call", params().put("name", name).put("arguments", args));
    }

    private void invalid(JSONObject response) throws Exception {
        assertEquals(-32602, response.getJSONObject("error").getInt("code"));
        assertFalse(response.has("result"));
    }

    @Test public void typedArgumentsAndExactApprovedDescriptorGateDispatch() throws Exception {
        McpInputs inputs = McpInputs.none().string("text", "Text").bool("pin", "Pin").integer("count", "Count");
        McpTool.Action record = (call, args) -> {
            actions.incrementAndGet();
            return McpTool.result(args.string("text"), new JSONObject()
                    .put("pin", args.bool("pin")).put("count", args.integer("count")));
        };
        register("edit", "Edit one note", "v1", inputs, record);
        register("erase", "Erase all notes", "v1", inputs, record);
        grant("edit");
        JSONObject good = new JSONObject().put("text", "新").put("pin", false).put("count", Long.MAX_VALUE);
        JSONObject result = call("edit", good).getJSONObject("result");
        assertEquals("新", result.getJSONArray("content").getJSONObject(0).getString("text"));
        assertEquals(Long.MAX_VALUE, result.getJSONObject("structuredContent").getLong("count"));
        assertFalse(result.getJSONObject("structuredContent").getBoolean("pin"));
        invalid(call("erase", good));
        invalid(call("Edit", good));
        invalid(call("edit", new JSONObject(good.toString()).put("pin", "false")));
        invalid(call("edit", new JSONObject(good.toString()).put("count", "3")));
        invalid(call("edit", new JSONObject(good.toString()).put("count", 1.5)));
        invalid(call("edit", new JSONObject(good.toString()).put("text", JSONObject.NULL)));
        invalid(call("edit", new JSONObject(good.toString()).put("extra", true)));
        invalid(call("edit", new JSONObject().put("text", "missing fields")));
        invalid(call("edit", new JSONArray()));
        register("edit", "Edit one note", "v2", inputs, record);
        invalid(call("edit", good));
        assertEquals(1, actions.get());
    }

    @Test public void malformedMetadataAndUnknownMethodsDoNotDispatch() throws Exception {
        register("read", "Read", "1", McpInputs.none(), (call, args) -> {
            actions.incrementAndGet(); return McpTool.text("ok");
        });
        grant("read");
        invalid(reply("tools/call", new JSONObject().put("name", "read")));
        for (String key : new String[]{"io.modelcontextprotocol/protocolVersion",
                "io.modelcontextprotocol/clientCapabilities"}) {
            JSONObject p = params().put("name", "read");
            p.getJSONObject("_meta").put(key, "unsupported");
            invalid(reply("tools/call", p));
        }
        assertEquals(-32601, reply("read", params()).getJSONObject("error").getInt("code"));
        assertEquals(0, actions.get());
    }

    @Test public void handlerExceptionsAreToolErrorsAndKeepGrantUsable() throws Exception {
        register("read", "Read", "1", McpInputs.none(), (call, args) -> {
            switch (actions.incrementAndGet()) {
                case 1: throw new SecurityException("Private backend failure");
                case 2: throw new IllegalArgumentException("Private handler failure");
                default: return McpTool.text("restored");
            }
        });
        grant("read");
        for (int i = 0; i < 2; i++) {
            JSONObject response = call("read", new JSONObject());
            JSONObject result = response.getJSONObject("result");
            assertTrue(result.getBoolean("isError"));
            assertFalse(response.toString().contains("Private"));
            assertTrue(grants.read(service, caller).permits(tools.get("read")));
        }
        assertEquals("restored", call("read", new JSONObject()).getJSONObject("result")
                .getJSONArray("content").getJSONObject(0).getString("text"));
    }

    @Test public void unicodeCatalogPagesFitControlReceiptAndResumeAtLastPermittedTool() throws Exception {
        String description = "界".repeat(2100);
        for (String name : Arrays.asList("a", "b", "hidden", "x", "z"))
            register(name, description, "1", McpInputs.none(), (call, args) -> McpTool.text("ok"));
        grant("a", "b", "x", "z");
        List<String> seen = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            assertTrue("pagination must make progress", ++pages <= 4);
            JSONObject p = params();
            if (cursor != null) p.put("cursor", cursor);
            JSONObject result = reply("tools/list", p).getJSONObject("result");
            JSONArray rows = result.getJSONArray("tools");
            assertTrue(rows.length() > 0);
            JSONObject value = new JSONObject().put("resultType", "complete").put("tools", rows);
            for (int i = 0; i < rows.length(); i++) {
                JSONObject tool = rows.getJSONObject(i);
                seen.add(tool.getString("name"));
                assertEquals(description, tool.getString("description"));
            }
            cursor = result.has("nextCursor") ? result.getString("nextCursor") : null;
            if (cursor != null) {
                assertEquals(seen.get(seen.size() - 1), cursor);
                value.put("nextCursor", cursor);
            }
            JSONObject receipt = new JSONObject().put("op", "tools").put("status", "ok").put("value", value);
            assertTrue(receipt.toString().getBytes(StandardCharsets.UTF_8).length <= 16 * 1024);
        } while (cursor != null);
        assertTrue(pages > 1);
        assertEquals(Arrays.asList("a", "b", "x", "z"), seen);
        invalid(reply("tools/list", params().put("cursor", "hidden")));
        assertThrows(IllegalArgumentException.class, () -> register("oversize", "界".repeat(6000), "1",
                McpInputs.none(), (call, args) -> McpTool.text("ok")));
    }
}
