package dev.aicore.app.phone.qa;

import android.app.Instrumentation;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Strict physical selection first; compose the existing artifact checks without changing them. */
final class ControlPhysicalContract {
    static final String CONTRACT = "control-physical-ime-v1";
    static final String RUNNER = "dev.aicore.app.phone.qa.ControlPhysicalRunner";
    static final String SELECTION = "dev.aicore.app.phone.qa.ControlPhysicalImeSmokeTest";
    static final String PERF_CONTRACT = "control-physical-perf-v2";
    static final String MAJOR_UI_CONTRACT = "control-major-ui-regression-v1";
    static final String MAJOR_UI_MODE = "major-ui-regression";
    static final String MAJOR_UI_SELECTION = "dev.aicore.app.phone.qa.ControlMajorUiRegressionTest"
            + "#launcherDockRoutesAndThemeApplyRestoreAcrossOwnedRecreation";
    static final String GEOMETRY = "controlqa_geometry";
    static final String PERF_SELECTION = "dev.aicore.app.phone.qa.ControlPhysicalPerfTest";
    /** Fixed whole-workload presets only; no caller duration, cycle count or case filter. */
    enum PerfMode {
        FULL("perf-record", 600_000L), ACTIVE("perf-active", 0L);
        static final int CYCLES = 100;
        final String argument;
        final long idleDurationMs;
        PerfMode(String argument, long idleDurationMs) {
            this.argument = argument; this.idleDurationMs = idleDurationMs;
        }
        boolean includesIdle() { return this == FULL; }
        long expectedSnapshots(int idleSamples) {
            if (idleSamples < 0 || (!includesIdle() && idleSamples != 0))
                throw new IllegalArgumentException("Idle samples outside the fixed workload mode");
            // Navigation cycle 0 + 100 returns, 100 edit, 100 theme; full adds idle.0 and periodic samples.
            return 1L + 3L * CYCLES + (includesIdle() ? 1L + idleSamples : 0L);
        }
        static PerfMode fromArgument(String argument) {
            for (PerfMode mode : values()) if (mode.argument.equals(argument)) return mode;
            return null;
        }
    }
    private static final Set<String> KEYS = new HashSet<>(Arrays.asList(
            "class", "controlqa_mode", "controlqa_contract", "controlqa_app_sha256", "controlqa_test_sha256",
            "controlqa_source_revision", "controlqa_library_revision", "disableAnalytics"));

    /** Explicit intended decor/Window size and display rotation; never changes device policy. */
    static int[] geometry(String value) {
        require(value != null && value.matches("[1-9][0-9]{0,4}x[1-9][0-9]{0,4}@[0-3]"),
                "Expected geometry WIDTHxHEIGHT@ROTATION (Surface rotation 0..3)");
        String[] parts = value.split("[x@]");
        return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])};
    }

    /** Routing predicate only; callers must still complete verify before admitting extra geometry. */
    static boolean isMajorUiSelection(Bundle arguments) {
        return arguments != null && MAJOR_UI_CONTRACT.equals(arguments.getString("controlqa_contract"))
                && MAJOR_UI_MODE.equals(arguments.getString("controlqa_mode"))
                && MAJOR_UI_SELECTION.equals(arguments.getString("class"));
    }

    /** Routing only; the full verifier must succeed before the additional perf tuple is parsed. */
    static boolean isPerfSelection(Bundle arguments) {
        return arguments != null && PERF_CONTRACT.equals(arguments.getString("controlqa_contract"))
                && PerfMode.fromArgument(arguments.getString("controlqa_mode")) != null
                && PERF_SELECTION.equals(arguments.getString("class"));
    }

    static boolean isBrowserPreviewSelection(Bundle arguments) {
        return arguments != null && ControlBrowserPreviewGuard.selection(arguments.getString("controlqa_mode"),
                arguments.getString("controlqa_contract"), arguments.getString("class"));
    }

    static boolean isCloudflareSelection(Bundle arguments) {
        return arguments != null && ControlCloudflareGuard.selection(arguments.getString("controlqa_mode"),
                arguments.getString("controlqa_contract"), arguments.getString("class"));
    }

    static Bundle verify(Instrumentation runner, Bundle arguments) throws Exception {
        require(arguments != null, "Physical QA arguments required");
        boolean ime = CONTRACT.equals(arguments.getString("controlqa_contract")) &&
                "ime-smoke".equals(arguments.getString("controlqa_mode")) &&
                SELECTION.equals(arguments.getString("class"));
        boolean perf = PERF_CONTRACT.equals(arguments.getString("controlqa_contract")) &&
                PerfMode.fromArgument(arguments.getString("controlqa_mode")) != null &&
                PERF_SELECTION.equals(arguments.getString("class"));
        boolean majorUi = isMajorUiSelection(arguments);
        boolean browserPreview = isBrowserPreviewSelection(arguments);
        boolean cloudflare = isCloudflareSelection(arguments);
        require(ime || perf || majorUi || browserPreview || cloudflare, "Exact reviewed physical IME, performance or major UI selection required");
        Set<String> expected = new HashSet<>(KEYS);
        if (perf || majorUi || browserPreview || cloudflare) expected.add(GEOMETRY);
        require(arguments.keySet().equals(expected), "Exact physical QA argument set required");
        for (String key : expected) require(arguments.get(key) instanceof String, "Physical arguments must be strings");
        if (perf || majorUi || browserPreview || cloudflare) geometry(arguments.getString(GEOMETRY));
        require(RUNNER.equals(runner.getComponentName().getClassName()), "Wrong physical instrumentation component");
        require(Build.VERSION.SDK_INT >= 30, "Physical IME visibility evidence requires API 30 or newer");
        require(!perf || Build.VERSION.SDK_INT >= 36, "Performance requires public frame timeline IDs (API 36+)");

        // This mapped copy is used ONLY inside the existing identity verifier.
        // It is never submitted to AndroidJUnitRunner or emitted as the physical
        // selection. Every actual physical argument was checked above first.
        Bundle artifactArguments = new Bundle(arguments);
        artifactArguments.remove(GEOMETRY);
        artifactArguments.putString("controlqa_mode", "smoke");
        artifactArguments.putString("class", "dev.aicore.app.phone.qa.ControlAdmissionSmokeTest");
        artifactArguments.putString("controlqa_contract", ControlQaContract.CONTRACT);
        Bundle receipt = ControlQaContract.verify(runner, artifactArguments);
        receipt.putString("qa_contract", arguments.getString("controlqa_contract"));
        receipt.putString("qa_selection", arguments.getString("class"));
        receipt.putString("qa_mode", arguments.getString("controlqa_mode"));
        if (perf || majorUi || browserPreview || cloudflare) receipt.putString(GEOMETRY, arguments.getString(GEOMETRY));
        receipt.putString("qa_artifact_verifier", ControlQaContract.CONTRACT);
        receipt.putString("admitted_existing_ime", currentEnabledIme(runner.getTargetContext()));
        return receipt;
    }

    /** Reads selection/service metadata only; never selects, enables, or configures an IME. */
    static String currentEnabledIme(Context context) {
        String selected = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        require(selected != null && !selected.isEmpty(), "No existing selected IME");
        InputMethodManager manager = context.getSystemService(InputMethodManager.class);
        require(manager != null, "InputMethodManager unavailable");
        for (InputMethodInfo info : manager.getEnabledInputMethodList()) {
            if (!selected.equals(info.getId())) continue;
            return selected;
        }
        throw new IllegalStateException("The existing selected IME is not enabled");
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
