package app.smallthingz.mcp.provider;

import java.nio.charset.StandardCharsets;
import org.json.JSONArray;

/** One app-owned resource (for example an account). Use a new opaque ID for each enrollment. */
public final class McpResourceScope {
    static final String PREFIX = "resource:";
    public final String id;
    public final String label;
    final String fingerprint;

    public McpResourceScope(String id, String label, String scopeVersion) {
        if (id == null || !id.matches("[A-Za-z0-9_.-]{1,128}") || label == null
                || label.trim().isEmpty() || label.length() > 512 || scopeVersion == null
                || scopeVersion.isEmpty() || scopeVersion.length() > 128)
            throw new IllegalArgumentException("Invalid resource scope");
        // Do not allow a provider-supplied label to hide/reshape the consent rows.
        for (int i = 0; i < label.length();) {
            int cp = label.codePointAt(i);
            if (Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT
                    || cp == 0x2028 || cp == 0x2029)
                throw new IllegalArgumentException("Invalid resource label");
            i += Character.charCount(cp);
        }
        this.id = id;
        this.label = label;
        fingerprint = McpCaller.digest(new JSONArray().put(PREFIX).put(id).put(label)
                .put(scopeVersion).toString().getBytes(StandardCharsets.UTF_8));
    }

    static boolean isResource(String key) { return key.startsWith(PREFIX); }
    static String key(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_.-]{1,128}")) throw new IllegalArgumentException("Invalid resource ID");
        return PREFIX + id;
    }
}
