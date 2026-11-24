package dev.aicore.app.phone.qa;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.UiAutomation;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Display;
import android.view.View;
import android.view.WindowManager;
import android.view.inspector.WindowInspector;
import androidx.test.runner.AndroidJUnitRunner;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/** Separate physical entry point. No display allocation, shell execution, permission adoption or global input. */
public final class ControlPhysicalRunner extends AndroidJUnitRunner {
    private final List<Activity> owned = new CopyOnWriteArrayList<>();
    private final AtomicLong sequence = new AtomicLong();
    private volatile Activity resumed;
    private volatile boolean poisoned;
    private boolean launched;
    private boolean finished;
    private Bundle identity;

    @Override public void onCreate(Bundle arguments) {
        String stage = "physical_contract_verification";
        try {
            identity = ControlPhysicalContract.verify(this, arguments);
            stage = "physical_identity_status";
            phase("physical_artifacts_verified", null);
            stage = "androidx_on_create";
            // Pass the original, strictly checked PHYSICAL selection, never the
            // mapped artifact-verification copy, to the actual test runner.
            super.onCreate(arguments);
        } catch (Throwable failure) {
            poisoned = true;
            Bundle receipt = new Bundle();
            receipt.putString("qa_phase", "physical_startup_failed");
            receipt.putString("qa_startup_stage", stage);
            receipt.putString("qa_failure_class", failure.getClass().getName());
            receipt.putBoolean("qa_identity_verified", identity != null);
            try { addResults(receipt); } catch (Throwable diagnostic) { failure.addSuppressed(diagnostic); }
            try { sendStatus(-1, receipt); } catch (Throwable diagnostic) { failure.addSuppressed(diagnostic); }
            if (failure instanceof Error) throw (Error) failure;
            throw new IllegalStateException("Physical QA startup failed at " + stage, failure);
        }
    }

    @Override public UiAutomation getUiAutomation() {
        return getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
                | UiAutomation.FLAG_DONT_USE_ACCESSIBILITY);
    }

    @Override public UiAutomation getUiAutomation(int flags) {
        int admitted = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
                | UiAutomation.FLAG_DONT_USE_ACCESSIBILITY;
        if (flags != admitted) throw new IllegalArgumentException("Existing accessibility services must be preserved");
        return super.getUiAutomation(flags);
    }

    @Override public void callActivityOnCreate(Activity activity, Bundle state) {
        requireActivity(activity);
        owned.add(activity);
        verifyWindow(activity);
        super.callActivityOnCreate(activity, state);
        verifyWindow(activity);
    }

    @Override public void callActivityOnResume(Activity activity) {
        verifyWindow(activity);
        super.callActivityOnResume(activity);
        verifyWindow(activity);
        resumed = activity;
    }

    @Override public void callActivityOnPause(Activity activity) {
        if (resumed == activity) resumed = null;
        super.callActivityOnPause(activity);
    }

    @Override public void callActivityOnDestroy(Activity activity) {
        if (resumed == activity) resumed = null;
        super.callActivityOnDestroy(activity);
    }

    Activity launch() {
        return startActivitySync(Intent.makeMainActivity(new ComponentName(
                ControlQaContract.APP_PACKAGE, ControlQaContract.ACTIVITY)));
    }

    @Override public Activity startActivitySync(Intent original) {
        return startActivitySync(original, null);
    }

    @Override public Activity startActivitySync(Intent original, Bundle options) {
        ComponentName component = original.getComponent();
        if (poisoned || identity == null || launched || options != null || component == null
                || original.getExtras() != null || original.getData() != null || original.getClipData() != null
                || original.getSelector() != null || !ControlQaContract.APP_PACKAGE.equals(component.getPackageName())
                || !ControlQaContract.ACTIVITY.equals(component.getClassName())) {
            throw new IllegalStateException("Only one exact physical QA Activity launch is admitted");
        }
        assertImeUnchanged();
        launched = true;
        Intent intent = Intent.makeMainActivity(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_MULTIPLE_TASK | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        phase("physical_before_launch", null);
        return super.startActivitySync(intent, ActivityOptions.makeBasic()
                .setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle());
    }

    /** Main thread only. Focus is a present-tense input precondition, not a human-activity detector. */
    Activity readyActivity() {
        Activity activity = resumed;
        if (poisoned || activity == null || activity.isFinishing() || activity.isDestroyed()) return null;
        verifyWindow(activity);
        View decor = activity.getWindow().getDecorView();
        return owned.contains(activity) && decor.isAttachedToWindow() && decor.isShown()
                && activity.hasWindowFocus() ? activity : null;
    }

    void assertOnlyBaseWindow(Activity activity) {
        if (readyActivity() != activity) throw new IllegalStateException("Physical QA Activity lost ownership/focus");
        View decor = activity.getWindow().getDecorView();
        for (View root : WindowInspector.getGlobalWindowViews()) {
            if (root != decor && root.isAttachedToWindow() && root.isShown() && root.getWindowVisibility() == View.VISIBLE)
                throw new IllegalStateException("Additional window in the QA process");
        }
    }

    private void requireActivity(Activity activity) {
        if (!ControlQaContract.APP_PACKAGE.equals(activity.getPackageName())
                || !ControlQaContract.ACTIVITY.equals(activity.getClass().getName())) {
            poisoned = true;
            throw new IllegalStateException("Unexpected Activity in physical QA instrumentation");
        }
    }

    private void verifyWindow(Activity activity) {
        requireActivity(activity);
        int flags = activity.getWindow().getAttributes().flags;
        if (poisoned || activity.getDisplay() == null || !activity.getDisplay().isValid()
                || activity.getDisplay().getDisplayId() != Display.DEFAULT_DISPLAY
                || (flags & (WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)) != 0) {
            poisoned = true;
            throw new IllegalStateException("QA Activity is not an eligible physical IME window");
        }
        // No window flag/soft-input-policy repair: exercise the actual app configuration.
    }

    void assertImeUnchanged() {
        if (identity == null || !identity.getString("admitted_existing_ime")
                .equals(ControlPhysicalContract.currentEnabledIme(getTargetContext())))
            throw new IllegalStateException("Selected enabled IME changed during physical QA");
    }

    void phase(String name, Bundle evidence) {
        Bundle receipt = identity == null ? new Bundle() : new Bundle(identity);
        if (evidence != null) receipt.putAll(evidence);
        receipt.putString("qa_phase", name);
        receipt.putLong("qa_sequence", sequence.incrementAndGet());
        receipt.putLong("qa_uptime_ms", SystemClock.uptimeMillis());
        receipt.putLong("qa_elapsed_ms", SystemClock.elapsedRealtime());
        receipt.putLong("qa_wall_ms", System.currentTimeMillis());
        receipt.putInt("physical_display", Display.DEFAULT_DISPLAY);
        sendStatus(0, receipt);
    }

    void finishOwnedActivities() {
        ControlPhysicalUi.main(this, () -> {
            for (Activity activity : owned) {
                if (!activity.isDestroyed()) activity.finishAndRemoveTask();
            }
            return null;
        });
        ControlPhysicalUi.await(this, "owned Activity destruction",
                () -> owned.stream().allMatch(Activity::isDestroyed));
    }

    @Override public void finish(int resultCode, Bundle results) {
        if (finished) return;
        finished = true;
        Bundle receipt = results == null ? new Bundle() : new Bundle(results);
        if (identity != null) receipt.putAll(identity);
        try {
            finishOwnedActivities();
            if (identity != null) assertImeUnchanged();
            receipt.putBoolean("physical_cleanup_complete", true);
            receipt.putBoolean("physical_ime_selection_unchanged", identity != null);
        } catch (Throwable failure) {
            receipt.putBoolean("physical_cleanup_complete", false);
            receipt.putString("physical_cleanup_failure_class", failure.getClass().getName());
            receipt.putString("shortMsg", "Physical QA owned-resource cleanup failed");
            resultCode = Activity.RESULT_CANCELED;
        }
        receipt.putInt("physical_owned_activities", owned.size());
        super.finish(resultCode, receipt);
    }
}
