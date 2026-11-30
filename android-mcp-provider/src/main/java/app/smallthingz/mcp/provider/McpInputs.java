package app.smallthingz.mcp.provider;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Small immutable builder for required, typed arguments. Extra fields are rejected before dispatch. */
public final class McpInputs {
    private static final class Field {
        final String type, description;
        Field(String type, String description) { this.type = type; this.description = description; }
    }

    private final Map<String, Field> fields;
    private McpInputs(Map<String, Field> fields) { this.fields = fields; }
    public static McpInputs none() { return new McpInputs(new LinkedHashMap<>()); }
    public McpInputs string(String name, String description) { return field(name, "string", description); }
    public McpInputs bool(String name, String description) { return field(name, "boolean", description); }
    public McpInputs integer(String name, String description) { return field(name, "integer", description); }

    private McpInputs field(String name, String type, String description) {
        if (name == null || name.isEmpty() || fields.containsKey(name) || description == null)
            throw new IllegalArgumentException("Invalid input field");
        Map<String, Field> next = new LinkedHashMap<>(fields);
        next.put(name, new Field(type, description));
        return new McpInputs(next);
    }

    JSONObject schema() throws JSONException {
        JSONObject properties = new JSONObject();
        JSONArray required = new JSONArray();
        for (Map.Entry<String, Field> e : fields.entrySet()) {
            JSONObject definition = new JSONObject().put("type", e.getValue().type).put("description", e.getValue().description);
            if ("integer".equals(e.getValue().type)) definition.put("minimum", Long.MIN_VALUE).put("maximum", Long.MAX_VALUE);
            properties.put(e.getKey(), definition);
            required.put(e.getKey());
        }
        return new JSONObject().put("type", "object").put("properties", properties)
                .put("required", required).put("additionalProperties", false);
    }

    Values check(JSONObject args) {
        if (args.length() != fields.size()) throw new McpTool.InvalidArguments();
        Map<String, Object> checked = new LinkedHashMap<>();
        for (Map.Entry<String, Field> e : fields.entrySet()) {
            Object value = args.opt(e.getKey());
            switch (e.getValue().type) {
                case "string": if (!(value instanceof String)) throw new McpTool.InvalidArguments(); break;
                case "boolean": if (!(value instanceof Boolean)) throw new McpTool.InvalidArguments(); break;
                case "integer":
                    if (!(value instanceof Number)) throw new McpTool.InvalidArguments();
                    try { value = new BigDecimal(value.toString()).longValueExact(); }
                    catch (ArithmeticException ex) { throw new McpTool.InvalidArguments(); }
                    break;
                default: throw new AssertionError();
            }
            checked.put(e.getKey(), value);
        }
        return new Values(checked);
    }

    public static final class Values {
        private final Map<String, Object> values;
        private Values(Map<String, Object> values) { this.values = values; }
        public String string(String name) { return String.class.cast(required(name)); }
        public boolean bool(String name) { return Boolean.class.cast(required(name)); }
        public long integer(String name) { return Long.class.cast(required(name)); }
        private Object required(String name) {
            if (!values.containsKey(name)) throw new IllegalArgumentException("Unknown input field");
            return values.get(name);
        }
    }
}
