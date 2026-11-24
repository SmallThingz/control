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
    static final String PERF_CONTRACT = "control-physical-perf-v1";
    static final String PERF_SELECTION = "dev.aicore.app.phone.qa.ControlPhysicalPerfTest";
    private static final Set<String> KEYS = new HashSet<>(Arrays.asList(
            "class", "controlqa_mode", "controlqa_contract", "controlqa_app_sha256", "controlqa_test_sha256",
            "controlqa_source_revision", "controlqa_library_revision", "disableAnalytics"));

    static Bundle verify(Instrumentation runner, Bundle arguments) throws Exception {
        require(arguments != null && arguments.keySet().equals(KEYS), "Exact physical QA argument set required");
        for (String key : KEYS) require(arguments.get(key) instanceof String, "Physical arguments must be strings");
        boolean ime = CONTRACT.equals(arguments.getString("controlqa_contract")) &&
                "ime-smoke".equals(arguments.getString("controlqa_mode")) &&
                SELECTION.equals(arguments.getString("class"));
        boolean perf = PERF_CONTRACT.equals(arguments.getString("controlqa_contract")) &&
                "perf-record".equals(arguments.getString("controlqa_mode")) &&
                PERF_SELECTION.equals(arguments.getString("class"));
        require(ime || perf, "Exact reviewed physical IME or performance selection required");
        require(RUNNER.equals(runner.getComponentName().getClassName()), "Wrong physical instrumentation component");
        require(Build.VERSION.SDK_INT >= 30, "Physical IME visibility evidence requires API 30 or newer");
        require(!perf || Build.VERSION.SDK_INT >= 36, "Performance v1 requires public frame timeline IDs (API 36+)");

        // This mapped copy is used ONLY inside the existing identity verifier.
        // It is never submitted to AndroidJUnitRunner or emitted as the physical
        // selection. Every actual physical argument was checked above first.
        Bundle artifactArguments = new Bundle(arguments);
        artifactArguments.putString("controlqa_mode", "smoke");
        artifactArguments.putString("class", "dev.aicore.app.phone.qa.ControlAdmissionSmokeTest");
        artifactArguments.putString("controlqa_contract", ControlQaContract.CONTRACT);
        Bundle receipt = ControlQaContract.verify(runner, artifactArguments);
        receipt.putString("qa_contract", arguments.getString("controlqa_contract"));
        receipt.putString("qa_selection", arguments.getString("class"));
        receipt.putString("qa_mode", arguments.getString("controlqa_mode"));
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
