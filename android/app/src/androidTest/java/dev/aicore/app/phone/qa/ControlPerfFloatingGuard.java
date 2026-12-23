package dev.aicore.app.phone.qa;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Pure policy for the additional perf-only tuple; no workload or Android lifecycle behavior. */
final class ControlPerfFloatingGuard {
    static final String VERSION = "external-floating-perf-wide-short-v1";
    private static final Set<String> KEYS = new HashSet<>(Arrays.asList("version", "nonce", "reference_sha256",
            "content_width_px", "content_height_px", "density_dpi", "rotation", "display_id"));

    /** Build only from the successful full ControlPhysicalContract.verify receipt, never raw arguments. */
    static final class VerifiedSelection {
        final String geometry;
        private VerifiedSelection(String geometry) { this.geometry = geometry; }
    }

    static VerifiedSelection fromVerifiedReceipt(String mode, String contract, String selection, String geometry) {
        require(("perf-active".equals(mode) || "perf-record".equals(mode))
                && "control-physical-perf-v2".equals(contract)
                && "dev.aicore.app.phone.qa.ControlPhysicalPerfTest".equals(selection),
                "Additional floating tuple requires the exact verified whole perf selection");
        require(geometry != null && geometry.matches("[1-9][0-9]{0,4}x[1-9][0-9]{0,4}@[0-3]"),
                "Verified geometry required");
        return new VerifiedSelection(geometry);
    }

    static final class Reference {
        final String version = VERSION;
        final String nonce, referenceSha;
        final int widthPx, heightPx, densityDpi, rotation;
        private Reference(Map<String, Object> values) {
            nonce = text(values, "nonce", "[0-9a-f]{32}");
            referenceSha = text(values, "reference_sha256", "[0-9a-f]{64}");
            widthPx = integer(values, "content_width_px");
            heightPx = integer(values, "content_height_px");
            densityDpi = integer(values, "density_dpi");
            rotation = integer(values, "rotation");
            int display = integer(values, "display_id");
            require(widthPx == 1000 && heightPx == 782 && densityDpi == 421 && rotation == 0 && display == 0,
                    "Only the exact perf-wide-short tuple 1000x782@421/r0/d0 is allowed");
        }
    }

    /** Original JSONObject values only: never coerce numeric strings, booleans, or fractional numbers. */
    static Reference additionalReference(VerifiedSelection verified, Map<String, Object> values) {
        require(verified != null, "Verified whole perf selection required");
        require(values != null && KEYS.equals(values.keySet()) && VERSION.equals(values.get("version")),
                "Exact perf-wide-short reference schema and version required");
        Reference reference = new Reference(values);
        require((reference.widthPx + "x" + reference.heightPx + "@" + reference.rotation).equals(verified.geometry),
                "Perf geometry argument differs from the exact perf-wide-short tuple");
        return reference;
    }

    private static int integer(Map<String, Object> values, String key) {
        Object value = values.get(key);
        require((value instanceof Integer || value instanceof Long)
                && ((Number) value).longValue() >= Integer.MIN_VALUE
                && ((Number) value).longValue() <= Integer.MAX_VALUE, "Exact integer required for " + key);
        return ((Number) value).intValue();
    }

    private static String text(Map<String, Object> values, String key, String regex) {
        Object value = values.get(key);
        require(value instanceof String && ((String) value).matches(regex), "Invalid " + key);
        return (String) value;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
