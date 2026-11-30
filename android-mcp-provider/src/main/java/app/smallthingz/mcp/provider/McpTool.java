package app.smallthingz.mcp.provider;

import android.app.Activity;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A registered tool and the human-readable scope shown for approval. */
public final class McpTool {
    @FunctionalInterface public interface Handler {
        /** Validate the tool's arguments before use. Return content and optional structuredContent/isError. */
        JSONObject call(McpCall call, JSONObject arguments) throws Exception;
    }

    public final String name;
    public final String scope;
    final String descriptor;
    final String fingerprint;
    final Handler handler;

    /** A standard MCP text result. Use structuredContent on the result object when appropriate. */
    public static JSONObject text(String value) throws JSONException {
        return new JSONObject().put("content", new JSONArray().put(new JSONObject().put("type", "text").put("text", value)));
    }

    public static JSONObject error(String value) throws JSONException { return text(value).put("isError", true); }

    /** Signal a tool-specific validation failure before performing an operation. */
    public static final class InvalidArguments extends IllegalArgumentException {
        public InvalidArguments() { super("Invalid tool arguments"); }
    }

    @FunctionalInterface public interface Action {
        JSONObject call(McpCall call, McpInputs.Values arguments) throws Exception;
    }
    @FunctionalInterface public interface UiAction<A extends Activity> {
        JSONObject call(A activity, McpCall call, McpInputs.Values arguments) throws Exception;
    }
    public static JSONObject result(String message, JSONObject structuredContent) throws JSONException {
        return text(message).put("structuredContent", structuredContent);
    }
    public static JSONObject error(String message, String code) throws JSONException {
        return error(message).put("structuredContent", new JSONObject().put("code", code));
    }

    public static McpTool action(String name, String scope, String scopeVersion, McpInputs inputs, Action handler) {
        if (inputs == null || handler == null) throw new IllegalArgumentException("Missing tool handler or inputs");
        try {
            JSONObject descriptor = new JSONObject().put("name", name).put("description", scope).put("inputSchema", inputs.schema());
            return new McpTool(descriptor, scope, scopeVersion, (call, args) -> {
                McpInputs.Values checked = inputs.check(args);
                call.requireAccess();
                return handler.call(call, checked);
            });
        } catch (JSONException invalid) { throw new IllegalArgumentException("Invalid tool descriptor", invalid); }
    }

    public static <A extends Activity> McpTool ui(String name, String scope, String scopeVersion, McpInputs inputs,
            Class<A> exactActivity, UiAction<A> handler) {
        if (exactActivity == null || Activity.class.equals(exactActivity) || McpConsentActivity.class.equals(exactActivity)
                || handler == null) throw new IllegalArgumentException("Register a concrete provider screen and handler");
        try {
            JSONObject descriptor = new JSONObject().put("name", name)
                    .put("description", scope + " Requires the corresponding provider screen to be open and focused.")
                    .put("inputSchema", inputs.schema());
            return new McpTool(descriptor, scope, scopeVersion,
                    (call, args) -> McpUi.run(exactActivity, call, inputs.check(args), handler));
        } catch (JSONException invalid) { throw new IllegalArgumentException("Invalid UI tool descriptor", invalid); }
    }

    /** Change scopeVersion whenever behavior widens without changing the schema or approval copy. */
    public McpTool(JSONObject descriptor, String scope, String scopeVersion, Handler handler) {
        Object n = descriptor.opt("name");
        if (!(n instanceof String) || !((String) n).matches("[A-Za-z0-9_.-]{1,128}")
                || descriptor.optJSONObject("inputSchema") == null || scope == null || scope.trim().isEmpty()
                || scopeVersion == null || scopeVersion.isEmpty() || handler == null)
            throw new IllegalArgumentException("Invalid tool definition");
        name = (String) n;
        this.scope = scope;
        this.handler = handler;
        this.descriptor = Rpc.encode(descriptor);
        Rpc.requirePageable(descriptor, name);
        fingerprint = McpCaller.digest(new org.json.JSONArray().put(scopeVersion).put(scope)
                .put(this.descriptor).toString().getBytes(StandardCharsets.UTF_8));
    }
}
