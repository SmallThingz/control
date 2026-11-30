package app.smallthingz.mcp.provider;

import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;
import java.io.IOException;
import java.io.StringReader;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class WireJson {
    static final int LIMIT = 65536;
    static boolean fits(String s, int limit) {
        return s != null && s.length() <= limit && s.getBytes(StandardCharsets.UTF_8).length <= limit;
    }
    static JSONObject parse(String raw) throws IOException, JSONException {
        if (!fits(raw, LIMIT)) throw new IOException("Invalid message size");
        try (JsonReader reader = new JsonReader(new StringReader(raw))) {
            reader.setLenient(false);
            Object value = read(reader, 0);
            if (!(value instanceof JSONObject) || reader.peek() != JsonToken.END_DOCUMENT)
                throw new IOException("Expected one JSON object");
            return (JSONObject) value;
        }
    }

    private static Object read(JsonReader r, int depth) throws IOException, JSONException {
        switch (r.peek()) {
            case BEGIN_OBJECT:
                if (depth >= 64) throw new IOException("JSON nesting limit");
                JSONObject object = new JSONObject();
                r.beginObject();
                while (r.hasNext()) {
                    String name = r.nextName();
                    if (object.has(name)) throw new IOException("Duplicate member");
                    object.put(name, read(r, depth + 1));
                }
                r.endObject();
                return object;
            case BEGIN_ARRAY:
                if (depth >= 64) throw new IOException("JSON nesting limit");
                JSONArray array = new JSONArray();
                r.beginArray();
                while (r.hasNext()) array.put(read(r, depth + 1));
                r.endArray();
                return array;
            case STRING: return r.nextString();
            case NUMBER: return new BigDecimal(r.nextString());
            case BOOLEAN: return r.nextBoolean();
            case NULL: r.nextNull(); return JSONObject.NULL;
            default: throw new IOException("Invalid JSON");
        }
    }

    static String encode(JSONObject value) {
        final StringBuilder out = new StringBuilder();
        Writer bounded = new Writer() {
            @Override public void write(char[] chars, int start, int length) throws IOException {
                if (length > LIMIT - out.length()) throw new IOException("Oversized JSON");
                out.append(chars, start, length);
            }
            @Override public void close() {}
            @Override public void flush() {}
        };
        try (JsonWriter writer = new JsonWriter(bounded)) { write(writer, value, 0); }
        catch (IOException | JSONException ex) { throw new IllegalArgumentException("Invalid JSON output", ex); }
        String result = out.toString();
        if (!fits(result, LIMIT)) throw new IllegalArgumentException("Oversized JSON");
        return result;
    }

    private static void write(JsonWriter w, Object v, int depth) throws JSONException, IOException {
        if (v instanceof JSONObject || v instanceof JSONArray) {
            if (depth >= 64) throw new IOException("JSON nesting limit");
            if (v instanceof JSONObject) {
                JSONObject o = (JSONObject) v;
                w.beginObject();
                for (Iterator<String> it = o.keys(); it.hasNext();) {
                    String k = it.next();
                    if (!fits(k, LIMIT)) throw new IOException("Oversized key");
                    w.name(k);
                    write(w, o.get(k), depth + 1);
                }
                w.endObject();
            } else {
                JSONArray a = (JSONArray) v;
                w.beginArray();
                for (int i = 0; i < a.length(); i++) write(w, a.get(i), depth + 1);
                w.endArray();
            }
        } else if (v == JSONObject.NULL) w.nullValue();
        else if (v instanceof Boolean) w.value((boolean) v);
        else if (v instanceof Number) w.value((Number) v);
        else if (v instanceof String && fits((String) v, LIMIT)) w.value((String) v);
        else throw new IOException("Invalid JSON value");
    }
}
