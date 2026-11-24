package dev.aicore.app.phone.qa;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.UiAutomation;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.View;
import android.view.WindowManager;
import android.view.inspector.WindowInspector;
import androidx.test.runner.AndroidJUnitRunner;
import java.util.List;
import java.util.ArrayDeque;
import java.util.ArrayList;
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
    private volatile ControlPerfMetrics perfMetrics;
    private ControlPerfMetrics.Attachment perfAttachment; // main-thread only; weak Window token
    private final ArrayDeque<String> lifecycle = new ArrayDeque<>(); // main-thread only, bounded
    private long lifecycleSequence;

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
        lifecycle("create_enter", activity);
        verifyWindow(activity);
        super.callActivityOnCreate(activity, state);
        verifyWindow(activity);
        if (perfMetrics != null) {
            if (perfAttachment != null || owned.size() != 1)
                throw new IllegalStateException("Performance v1 admits one retained Activity/window only");
            perfAttachment = perfMetrics.attach(activity.getWindow(), "actual-app");
        }
        lifecycle("create_exit", activity);
    }

    @Override public void callActivityOnStart(Activity activity) {
        super.callActivityOnStart(activity);
        lifecycle("start_exit", activity);
    }

    @Override public void callActivityOnStop(Activity activity) {
        lifecycle("stop_enter", activity);
        super.callActivityOnStop(activity);
    }

    @Override public void callActivityOnResume(Activity activity) {
        verifyWindow(activity);
        super.callActivityOnResume(activity);
        verifyWindow(activity);
        resumed = activity;
        lifecycle("resume_exit", activity);
    }

    @Override public void callActivityOnPause(Activity activity) {
        lifecycle("pause_enter", activity);
        if (resumed == activity) resumed = null;
        super.callActivityOnPause(activity);
    }

    @Override public void callActivityOnDestroy(Activity activity) {
        lifecycle("destroy_enter", activity);
        if (perfAttachment != null) { perfAttachment.close(); perfAttachment = null; }
        if (resumed == activity) resumed = null;
        super.callActivityOnDestroy(activity);
        lifecycle("destroy_exit", activity);
    }

    /** Install from the instrumentation thread before the single launch; no Activity is retained here. */
    void installPerfMetrics(ControlPerfMetrics recorder) {
        if (identity == null || ControlPhysicalContract.PerfMode.fromArgument(identity.getString("qa_mode")) == null
                || launched || perfMetrics != null || recorder == null)
            throw new IllegalStateException("Recorder installation requires admitted unlaunched perf mode");
        perfMetrics = recorder;
    }

    /** Main thread. Called before recorder close, also safe after Activity destruction. */
    void releasePerfMetrics() {
        requireMain();
        if (perfAttachment != null) { perfAttachment.close(); perfAttachment = null; }
        perfMetrics = null;
    }

    /** Public-to-this-package diagnostics of OWN lifecycle only; no external task queries or input. */
    Bundle ownLifecycleDiagnostics() {
        requireMain();
        Bundle result = new Bundle();
        result.putLong("physical_diagnostic_ns", System.nanoTime());
        result.putStringArrayList("physical_lifecycle_tail", new ArrayList<>(lifecycle));
        result.putInt("physical_owned_count", owned.size());
        result.putBoolean("physical_has_resumed_owner", resumed != null);
        result.putBoolean("physical_poisoned", poisoned);
        for (int i = 0; i < owned.size(); i++) {
            Activity a = owned.get(i);
            View d = a.getWindow().peekDecorView();
            String p = "physical_owner_" + i + "_";
            result.putBoolean(p + "resumed", resumed == a);
            result.putBoolean(p + "focused", a.hasWindowFocus());
            result.putBoolean(p + "finishing", a.isFinishing());
            result.putBoolean(p + "destroyed", a.isDestroyed());
            result.putBoolean(p + "attached", d != null && d.isAttachedToWindow());
            result.putBoolean(p + "shown", d != null && d.isShown());
            result.putInt(p + "visibility", d == null ? -1 : d.getWindowVisibility());
            result.putInt(p + "display", a.getDisplay() == null ? -1 : a.getDisplay().getDisplayId());
        }
        return result;
    }

    private void lifecycle(String event, Activity activity) {
        requireMain();
        if (lifecycle.size() == 32) lifecycle.removeFirst();
        lifecycle.addLast((++lifecycleSequence) + ":" + System.nanoTime() + ":" + event
                + ":owner=" + owned.indexOf(activity) + ":focus=" + activity.hasWindowFocus());
    }

    private static void requireMain() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Main thread required");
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
