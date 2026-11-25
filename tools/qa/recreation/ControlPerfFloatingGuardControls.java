package dev.aicore.app.phone.qa;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

/** Focused host controls against the production perf policy; no Android or existing workload tests. */
public final class ControlPerfFloatingGuardControls {
    private static final String CONTRACT = "control-physical-perf-v2";
    private static final String SELECTION = "dev.aicore.app.phone.qa.ControlPhysicalPerfTest";
    private static final String VERSION = "external-floating-perf-wide-short-v1";
    private static final String GEOMETRY = "1000x782@0";
    private static int checks;

    private static void check(boolean value, String label) {
        checks++;
        if (!value) throw new AssertionError(label);
    }
    private static void denied(Runnable action, String label) {
        boolean rejected = false;
        try { action.run(); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, label);
    }
    private static Map<String, Object> reference() {
        Map<String, Object> values = new HashMap<>();
        values.put("version", VERSION);
        values.put("nonce", "0123456789abcdef0123456789abcdef");
        values.put("reference_sha256", "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        values.put("content_width_px", 1000); values.put("content_height_px", 782);
        values.put("density_dpi", 421); values.put("rotation", 0); values.put("display_id", 0);
        return values;
    }
    private static ControlPerfFloatingGuard.VerifiedSelection verified(String mode, String geometry) {
        return ControlPerfFloatingGuard.fromVerifiedReceipt(mode, CONTRACT, SELECTION, geometry);
    }
    private static void changedValue(String mode, String key, Object wrong) {
        Map<String, Object> values = reference(); values.put(key, wrong);
        denied(() -> ControlPerfFloatingGuard.additionalReference(verified(mode, GEOMETRY), values),
                "reject field " + key + "=" + wrong + " in " + mode);
    }
    public static void main(String[] args) {
        for (String mode : new String[] {"perf-active", "perf-record"}) {
            ControlPerfFloatingGuard.Reference result = ControlPerfFloatingGuard.additionalReference(verified(mode, GEOMETRY), reference());
            check(result.widthPx == 1000 && result.heightPx == 782 && result.densityDpi == 421 && result.rotation == 0,
                    "only exact perf tuple admitted in " + mode);
            check(result.version.equals(VERSION) && !result.version.equals("external-floating-fresh-v3"),
                    "receipt source carries distinct new version");
            check(result.nonce.equals(reference().get("nonce")) && result.referenceSha.equals(reference().get("reference_sha256")),
                    "nonce/source-reference hash preserved without repair");
            Map<String, Object> longs = reference();
            String[] numericKeys = {"content_width_px", "content_height_px", "density_dpi", "rotation", "display_id"};
            for (String key : numericKeys) longs.put(key, ((Integer) longs.get(key)).longValue());
            check(ControlPerfFloatingGuard.additionalReference(verified(mode, GEOMETRY), longs).widthPx == 1000,
                    "exact bounded Long JSON values admitted");
            for (String contract : new String[] {null, "control-physical-perf-v1", "control-physical-perf-v2 ",
                    "control-major-ui-regression-v1", "control-physical-ime-v1", "control-physical-floating-contract-v2"})
                denied(() -> ControlPerfFloatingGuard.fromVerifiedReceipt(mode, contract, SELECTION, GEOMETRY), "contract alias/leak");
            for (String selection : new String[] {null, "ControlPhysicalPerfTest", SELECTION + "#workload", SELECTION + ",other.Test",
                    SELECTION + " ", "dev.aicore.app.phone.qa.ControlPhysicalImeSmokeTest",
                    "dev.aicore.app.phone.qa.ControlPhysicalFloatingContractTest",
                    "dev.aicore.app.phone.qa.ControlMajorUiRegressionTest#launcherDockRoutesAndThemeApplyRestoreAcrossOwnedRecreation"})
                denied(() -> ControlPerfFloatingGuard.fromVerifiedReceipt(mode, CONTRACT, selection, GEOMETRY), "whole-class-only/no alias");
            for (String geometry : new String[] {null, "", "1000x782", "01000x782@0", "1000x782@4", "1000x782@0 "})
                denied(() -> verified(mode, geometry), "malformed geometry");
            for (String geometry : new String[] {"1000x782@1", "1000x782@3", "782x1000@0", "1001x782@0", "1000x783@0", "1220x1952@0"})
                denied(() -> ControlPerfFloatingGuard.additionalReference(verified(mode, geometry), reference()), "geometry mismatch");
            for (String key : numericKeys) {
                Integer valid = (Integer) reference().get(key);
                for (Object wrong : new Object[] {null, valid.toString(), valid.doubleValue(), valid.floatValue(), new BigDecimal(valid),
                        true, false, -1, valid + 1, Long.MAX_VALUE, Long.MIN_VALUE, 2147483648L, -2147483649L})
                    changedValue(mode, key, wrong);
            }
            for (Object wrong : new Object[] {null, 1, true, "external-floating-fresh-v3", "external-floating-perf-wide-short-v2", VERSION + " "})
                changedValue(mode, "version", wrong);
            for (String key : new String[] {"nonce", "reference_sha256"}) {
                String valid = (String) reference().get(key);
                for (Object wrong : new Object[] {null, 1, true, valid.substring(1), valid + "0", valid.toUpperCase(), "g" + valid.substring(1)})
                    changedValue(mode, key, wrong);
            }
            for (String key : reference().keySet()) {
                Map<String, Object> values = reference(); values.remove(key);
                denied(() -> ControlPerfFloatingGuard.additionalReference(verified(mode, GEOMETRY), values), "missing schema key");
            }
            for (String extra : new String[] {"scale", "controlqa_duration", "cycles", "class", "controlqa_mode", "source_revision"}) {
                Map<String, Object> values = reference(); values.put(extra, "unexpected");
                denied(() -> ControlPerfFloatingGuard.additionalReference(verified(mode, GEOMETRY), values), "extra reference argument/key");
            }
            denied(() -> ControlPerfFloatingGuard.additionalReference(verified(mode, GEOMETRY), null), "null reference");
            // Other admitted modes' profiles never enter this additional policy, under either version.
            for (int[] tuple : new int[][] {{1220, 1952, 464, 0}, {1220, 1830, 464, 1}, {1220, 1830, 464, 3},
                    {1560, 1220, 464, 0}, {1560, 1220, 464, 1}, {1560, 1220, 464, 3}}) {
                for (String version : new String[] {VERSION, "external-floating-fresh-v3"}) {
                    Map<String, Object> values = reference(); values.put("version", version);
                    values.put("content_width_px", tuple[0]); values.put("content_height_px", tuple[1]);
                    values.put("density_dpi", tuple[2]); values.put("rotation", tuple[3]);
                    String geometry = tuple[0] + "x" + tuple[1] + "@" + tuple[3];
                    denied(() -> ControlPerfFloatingGuard.additionalReference(verified(mode, geometry), values), "legacy/major tuple isolation");
                }
            }
            int accepted = 0;
            for (int width : new int[] {1000, 782, 1220, 1560})
                for (int height : new int[] {782, 1000, 1220})
                    for (int density : new int[] {421, 464})
                        for (int rotation : new int[] {0, 1, 2, 3})
                            for (int display : new int[] {0, 1}) {
                                Map<String, Object> values = reference();
                                values.put("content_width_px", width); values.put("content_height_px", height);
                                values.put("density_dpi", density); values.put("rotation", rotation); values.put("display_id", display);
                                boolean admitted = false;
                                try { ControlPerfFloatingGuard.additionalReference(verified(mode, width + "x" + height + "@" + rotation), values); admitted = true; }
                                catch (IllegalArgumentException expected) { /* closed tuple */ }
                                if (admitted) {
                                    accepted++;
                                    check(java.util.Arrays.equals(new int[] {width, height, density, rotation, display}, new int[] {1000, 782, 421, 0, 0}),
                                            "no swapped, major, display, density or orientation variants");
                                }
                            }
            check(accepted == 1, "exactly one profile per perf mode across 192 combinations");
        }
        for (String mode : new String[] {null, "perf", "active", "record", "perf-active ", "PERF-ACTIVE",
                "major-ui-regression", "ime-smoke", "floating-contract", "perf-record#case"})
            denied(() -> verified(mode, GEOMETRY), "exact perf modes only");
        denied(() -> ControlPerfFloatingGuard.additionalReference(null, reference()), "unverified caller");
        System.out.println("PASS focused perf floating guard: " + checks + " checks; 384 profile combinations; both whole-test modes");
    }
}
