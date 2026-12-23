package dev.aicore.app.phone.qa;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Pure additional-tuple policy. Artifact verification belongs to ControlPhysicalContract. */
final class ControlMajorUiFloatingGuard {
    private static final Set<String> KEYS = new HashSet<>(Arrays.asList("version", "nonce", "reference_sha256",
            "content_width_px", "content_height_px", "density_dpi", "rotation", "display_id"));

    /** Construct only from the receipt returned by full ControlPhysicalContract.verify, never raw args. */
    static final class VerifiedSelection {
        final String geometry;
        private VerifiedSelection(String geometry) { this.geometry = geometry; }
    }

    static VerifiedSelection fromVerifiedReceipt(String mode, String contract, String selection, String geometry) {
        require("major-ui-regression".equals(mode)
                && "control-major-ui-regression-v1".equals(contract)
                && ("dev.aicore.app.phone.qa.ControlMajorUiRegressionTest"
                    + "#launcherDockRoutesAndThemeApplyRestoreAcrossOwnedRecreation").equals(selection),
                "Additional floating tuple requires the exact verified major UI selection");
        require(geometry != null && geometry.matches("[1-9][0-9]{0,4}x[1-9][0-9]{0,4}@[0-3]"),
                "Verified geometry required");
        return new VerifiedSelection(geometry);
    }

    static final class Reference {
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
            // These are logical user-window dimensions, unchanged at r1/r3; never rotate or resize.
            boolean cmWide = widthPx == 1560 && heightPx == 1220 && densityDpi == 464
                    && (rotation == 0 || rotation == 1 || rotation == 3);
            boolean usbFallback = widthPx == 1000 && heightPx == 782 && densityDpi == 421 && rotation == 0;
            require(display == 0 && (cmWide || usbFallback),
                    "Only the explicit additional major UI CM-wide or USB-fallback profiles are allowed");
        }
    }

    /** Values are the original JSONObject values, without numeric coercion or string conversion. */
    static Reference additionalReference(VerifiedSelection verified, Map<String, Object> values) {
        require(verified != null, "Verified major UI selection required");
        require(values != null && KEYS.equals(values.keySet())
                && "external-floating-fresh-v3".equals(values.get("version")), "Exact floating reference required");
        Reference reference = new Reference(values);
        require((reference.widthPx + "x" + reference.heightPx + "@" + reference.rotation).equals(verified.geometry),
                "Major UI geometry argument differs from the additional exact floating tuple");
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
