package dev.aicore.app.phone.qa;

import java.util.HashMap;
import java.util.Map;

/** Focused host controls of the production additional-tuple policy; no Android/build/device dependency. */
public final class ControlMajorUiFloatingGuardControls {
    private static final String MODE = "major-ui-regression", CONTRACT = "control-major-ui-regression-v1";
    private static final String SELECTION = "dev.aicore.app.phone.qa.ControlMajorUiRegressionTest"
            + "#launcherDockRoutesAndThemeApplyRestoreAcrossOwnedRecreation";
    private static final String GEOMETRY = "1560x1220@0";
    private static int checks;
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
    private static void denied(Runnable operation, String message) {
        boolean rejected = false;
        try { operation.run(); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, message);
    }
    private static Map<String, Object> reference() {
        Map<String, Object> values = new HashMap<>();
        values.put("version", "external-floating-fresh-v3");
        values.put("nonce", "0123456789abcdef0123456789abcdef");
        values.put("reference_sha256", "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        values.put("content_width_px", 1560); values.put("content_height_px", 1220);
        values.put("density_dpi", 464); values.put("rotation", 0); values.put("display_id", 0);
        return values;
    }
    private static ControlMajorUiFloatingGuard.VerifiedSelection verified(String geometry) {
        return ControlMajorUiFloatingGuard.fromVerifiedReceipt(MODE, CONTRACT, SELECTION, geometry);
    }
    private static void rejectValue(String key, Object value) {
        Map<String, Object> values = reference(); values.put(key, value);
        denied(() -> ControlMajorUiFloatingGuard.additionalReference(verified(GEOMETRY), values),
                "must reject " + key + " = " + value);
    }
    private static Map<String, Object> profile(int width, int height, int density, int rotation, int display) {
        Map<String, Object> values = reference();
        values.put("content_width_px", width); values.put("content_height_px", height);
        values.put("density_dpi", density); values.put("rotation", rotation); values.put("display_id", display);
        return values;
    }

    private static void exactProfileControls() {
        // Root-confirmed contract fixtures, independent of the production predicate.
        int[][] allowed = {{1560, 1220, 464, 0, 0}, {1560, 1220, 464, 1, 0},
                {1560, 1220, 464, 3, 0}, {1000, 782, 421, 0, 0}};
        java.util.Set<String> fixtures = new java.util.HashSet<>();
        for (int[] tuple : allowed) {
            fixtures.add(java.util.Arrays.toString(tuple));
            String geometry = tuple[0] + "x" + tuple[1] + "@" + tuple[3];
            ControlMajorUiFloatingGuard.Reference admitted = ControlMajorUiFloatingGuard.additionalReference(
                    verified(geometry), profile(tuple[0], tuple[1], tuple[2], tuple[3], tuple[4]));
            check(admitted.widthPx == tuple[0] && admitted.heightPx == tuple[1]
                    && admitted.densityDpi == tuple[2] && admitted.rotation == tuple[3],
                    "retain exact logical dimensions/density/rotation; no swaps or conversion");
            for (int[] other : allowed) {
                if (other == tuple) continue;
                String mismatch = other[0] + "x" + other[1] + "@" + other[3];
                denied(() -> ControlMajorUiFloatingGuard.additionalReference(verified(mismatch),
                        profile(tuple[0], tuple[1], tuple[2], tuple[3], tuple[4])),
                        "each admitted profile requires its own exact geometry argument");
            }
        }
        int accepted = 0;
        // Cross-products catch swapped dimensions, density mixing, nonzero displays, wide r2,
        // USB r1/r2/r3, and accidental generic acceptance. Only the four supplied fixtures pass.
        for (int width : new int[] {1560, 1220, 1000, 782})
            for (int height : new int[] {1560, 1220, 1000, 782})
                for (int density : new int[] {464, 421})
                    for (int rotation : new int[] {0, 1, 2, 3})
                        for (int display : new int[] {0, 1}) {
                            int[] candidate = {width, height, density, rotation, display};
                            boolean admitted = false;
                            try {
                                ControlMajorUiFloatingGuard.additionalReference(
                                        verified(width + "x" + height + "@" + rotation),
                                        profile(width, height, density, rotation, display));
                                admitted = true;
                            } catch (IllegalArgumentException expected) { /* exact-profile rejection */ }
                            check(admitted == fixtures.contains(java.util.Arrays.toString(candidate)),
                                    "exact fixture membership " + java.util.Arrays.toString(candidate));
                            if (admitted) accepted++;
                        }
        check(accepted == 4, "exactly four additional profiles across the full cross-product");
    }

    public static void main(String[] args) {
        ControlMajorUiFloatingGuard.Reference r = ControlMajorUiFloatingGuard.additionalReference(verified(GEOMETRY), reference());
        check(r.widthPx == 1560 && r.heightPx == 1220 && r.densityDpi == 464 && r.rotation == 0,
                "only requested wide tuple admitted");
        check(r.nonce.equals(reference().get("nonce")) && r.referenceSha.equals(reference().get("reference_sha256")),
                "nonce and reference hash retained exactly");
        Map<String, Object> longs = reference();
        for (String key : new String[] {"content_width_px", "content_height_px", "density_dpi", "rotation", "display_id"})
            longs.put(key, ((Integer) longs.get(key)).longValue());
        check(ControlMajorUiFloatingGuard.additionalReference(verified(GEOMETRY), longs).widthPx == 1560,
                "bounded JSON Long remains allowed just as in legacy parsing");
        denied(() -> ControlMajorUiFloatingGuard.additionalReference(null, reference()), "null verified selection");
        for (String mode : new String[] {null, "ime-smoke", "perf-record", "perf-active", "floating-contract", "major-ui-regression "})
            denied(() -> ControlMajorUiFloatingGuard.fromVerifiedReceipt(mode, CONTRACT, SELECTION, GEOMETRY), "wrong mode");
        for (String contract : new String[] {null, "control-physical-ime-v1", "control-physical-perf-v2",
                "control-physical-floating-contract-v2", "control-major-ui-regression-v2"})
            denied(() -> ControlMajorUiFloatingGuard.fromVerifiedReceipt(MODE, contract, SELECTION, GEOMETRY), "wrong contract");
        for (String selection : new String[] {null, "dev.aicore.app.phone.qa.ControlMajorUiRegressionTest",
                SELECTION + "Other", SELECTION + ",other.Test", "dev.aicore.app.phone.qa.ControlPhysicalPerfTest"})
            denied(() -> ControlMajorUiFloatingGuard.fromVerifiedReceipt(MODE, CONTRACT, selection, GEOMETRY), "wrong class/method");
        for (String geometry : new String[] {"1560x1220@1", "1220x1560@0", "1220x1952@0", "1560x1221@0", "1560x1220@3"})
            denied(() -> ControlMajorUiFloatingGuard.additionalReference(verified(geometry), reference()), "geometry argument mismatch");
        for (String geometry : new String[] {null, "", "1560x1220", "1560x1220@4", "01560x1220@0", "1560x1220@0 "})
            denied(() -> verified(geometry), "malformed geometry");
        for (String key : new String[] {"content_width_px", "content_height_px", "density_dpi", "rotation", "display_id"}) {
            Object valid = reference().get(key);
            for (Object wrong : new Object[] {null, valid.toString(), ((Integer) valid).doubleValue(),
                    ((Integer) valid).floatValue(), true, false, Long.MAX_VALUE, Long.MIN_VALUE,
                    ((long) Integer.MAX_VALUE) + 1L, -1, new java.math.BigDecimal(valid.toString())}) rejectValue(key, wrong);
            rejectValue(key, ((Integer) valid) + 1);
        }
        rejectValue("content_width_px", 1220); rejectValue("content_width_px", 421);
        rejectValue("content_height_px", 421); rejectValue("rotation", 3); rejectValue("density_dpi", 421);
        for (int[] legacy : new int[][] {{1220, 1952, 0}, {1220, 1830, 1}, {1220, 1830, 3}}) {
            Map<String, Object> values = reference(); values.put("content_width_px", legacy[0]);
            values.put("content_height_px", legacy[1]); values.put("rotation", legacy[2]);
            denied(() -> ControlMajorUiFloatingGuard.additionalReference(verified(GEOMETRY), values),
                    "additional policy has no generic/legacy fallback; legacy stays in parse(raw)");
        }
        for (String key : reference().keySet()) {
            Map<String, Object> missing = reference(); missing.remove(key);
            denied(() -> ControlMajorUiFloatingGuard.additionalReference(verified(GEOMETRY), missing), "missing schema key " + key);
        }
        Map<String, Object> extra = reference(); extra.put("scale", 1);
        denied(() -> ControlMajorUiFloatingGuard.additionalReference(verified(GEOMETRY), extra), "extra schema key");
        denied(() -> ControlMajorUiFloatingGuard.additionalReference(verified(GEOMETRY), null), "null reference");
        for (Object bad : new Object[] {null, 3, true, "external-floating-fresh-v4"}) rejectValue("version", bad);
        for (String key : new String[] {"nonce", "reference_sha256"}) {
            String valid = (String) reference().get(key);
            for (Object bad : new Object[] {null, 0, true, valid.substring(1), valid + "0", valid.toUpperCase(), "g" + valid.substring(1)})
                rejectValue(key, bad);
        }
        exactProfileControls();
        System.out.println("PASS focused major UI additional floating policy: " + checks
                + " checks; four exact profiles, 256 profile combinations");
    }
}
