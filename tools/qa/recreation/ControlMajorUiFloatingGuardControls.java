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
        System.out.println("PASS focused major UI additional floating policy: " + checks + " checks");
    }
}
