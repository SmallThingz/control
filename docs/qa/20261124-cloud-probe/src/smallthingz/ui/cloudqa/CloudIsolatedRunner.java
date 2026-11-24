package smallthingz.ui.cloudqa;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.UiAutomation;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import androidx.test.runner.AndroidJUnitRunner;
import java.util.List;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/** Disposable test-only launcher: no global key, touch or screenshot injection. */
public final class CloudIsolatedRunner extends AndroidJUnitRunner {
    private static final String QA_PACKAGE = "smallthingz.ui.cloudqa";
    private static final String QA_ACTIVITY = "smallthingz.ui.components.NativeMenuAccessibilityTestActivity";
    private final PrivateFocusDisplay display = new PrivateFocusDisplay();
    private final List<Activity> owned = new CopyOnWriteArrayList<>();
    // Main-thread only; the instrumentation thread queries through runOnMainSync.
    private final Map<Activity, AdmissionRecord> admission = new IdentityHashMap<>();
    private final AtomicLong phaseSequence = new AtomicLong();
    private boolean opened;
    private boolean finished;
    private volatile boolean poisoned;

    @Override public void onCreate(Bundle arguments) {
        String selection = arguments == null ? null : arguments.getString("class");
        if (arguments != null && (arguments.containsKey("testFile") || arguments.containsKey("package"))) {
            throw new IllegalArgumentException("Additional test selection sources are forbidden");
        }
        QaTestSelection.requireAllowed(selection, arguments == null ? null : arguments.getString("cloudqa_mode"),
                arguments == null ? null : arguments.getString("permission_dialog_exclude_ime"),
                arguments == null ? null : arguments.getString("reverb_sensitive_modal_exclude_ime"),
                arguments == null ? null : arguments.getString("reverb_semantic_exclude_ime"));
        super.onCreate(arguments);
    }

    @Override public UiAutomation getUiAutomation() {
        return super.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
                | UiAutomation.FLAG_DONT_USE_ACCESSIBILITY);
    }

    @Override public void callActivityOnCreate(Activity activity, Bundle state) {
        if (!isQaActivity(activity)) throw new IllegalStateException("Unexpected Activity in QA instrumentation");
        owned.add(activity); // Keep the handle even if creation or synchronous launch subsequently fails.
        try {
            if (poisoned || !display.isOwned(activity.getDisplay())) {
                throw new IllegalStateException("Activity creation outside admitted QA display");
            }
            Window window = activity.getWindow();
            View priorDecor = window.peekDecorView();
            if (priorDecor != null && priorDecor.isAttachedToWindow()) {
                throw new IllegalStateException("QA window already attached before policy installation");
            }
            // ActivityThread adds this window AFTER resume. Never repair these flags after launch.
            window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
            window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            window.setSoftInputMode((window.getAttributes().softInputMode
                    & ~WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE)
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            AdmissionRecord record = new AdmissionRecord();
            record.prepared(false, window.getAttributes().flags, window.getAttributes().softInputMode,
                    SystemClock.uptimeMillis());
            admission.put(activity, record);
            phase("prepared_before_onCreate", activity);
        } catch (RuntimeException failure) {
            poisoned = true;
            activity.finishAndRemoveTask();
            throw failure;
        }
        super.callActivityOnCreate(activity, state);
        verifyWindow(activity);
        activity.getWindow().getDecorView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                try {
                    verifyWindow(activity);
                    // These are the decor's submitted window parameters, not just later Window attributes.
                    WindowManager.LayoutParams params = (WindowManager.LayoutParams) view.getLayoutParams();
                    admission.get(activity).attached(params.flags, params.softInputMode, SystemClock.uptimeMillis());
                    phase("first_attach", activity);
                } catch (RuntimeException failure) {
                    poisoned = true;
                    activity.finishAndRemoveTask();
                    throw failure;
                }
            }
            @Override public void onViewDetachedFromWindow(View view) { }
        });
    }

    @Override public void callActivityOnResume(Activity activity) {
        verifyWindow(activity);
        super.callActivityOnResume(activity);
        verifyWindow(activity);
        Window window = activity.getWindow();
        AdmissionRecord record = admission.get(activity);
        boolean firstResume = record.resumedAt < 0;
        try {
            record.resumed(window.getDecorView().isAttachedToWindow(),
                    window.getAttributes().flags, window.getAttributes().softInputMode, SystemClock.uptimeMillis());
        } catch (RuntimeException failure) {
            poisoned = true;
            activity.finishAndRemoveTask();
            throw failure;
        }
        phase(firstResume ? "verified_before_window_add" : "verified_resume", activity);
    }

    private static boolean isQaActivity(Activity activity) {
        return QA_PACKAGE.equals(activity.getPackageName()) && QA_ACTIVITY.equals(activity.getClass().getName());
    }

    private void verifyWindow(Activity activity) {
        if (poisoned || !isQaActivity(activity) || !admission.containsKey(activity)
                || !display.isOwned(activity.getDisplay())) {
            poisoned = true;
            if (isQaActivity(activity)) activity.finishAndRemoveTask();
            throw new IllegalStateException("Unadmitted QA window");
        }
        try {
            WindowManager.LayoutParams params = activity.getWindow().getAttributes();
            AdmissionRecord.requireIsolated(params.flags, params.softInputMode);
        } catch (RuntimeException failure) {
            poisoned = true;
            activity.finishAndRemoveTask();
            throw failure;
        }
    }

    /** Main thread only. The probe must reject a late flag fix even if the current flags look correct. */
    void assertAdmission(Activity activity) {
        verifyWindow(activity);
        if (!admission.get(activity).complete()) throw new IllegalStateException("Incomplete admission evidence");
    }

    void phase(String name, Activity activity) {
        Bundle receipt = new Bundle();
        receipt.putString("qa_phase", name);
        receipt.putLong("qa_sequence", phaseSequence.incrementAndGet());
        receipt.putLong("qa_uptime_ms", SystemClock.uptimeMillis());
        receipt.putLong("qa_elapsed_ms", SystemClock.elapsedRealtime());
        receipt.putLong("qa_wall_ms", System.currentTimeMillis());
        receipt.putInt("owned_display", display.id());
        if (activity != null) {
            WindowManager.LayoutParams params = activity.getWindow().getAttributes();
            receipt.putInt("owned_window_flags", params.flags);
            receipt.putInt("owned_soft_input_mode", params.softInputMode);
        }
        sendStatus(0, receipt);
    }

    @Override public Activity startActivitySync(Intent original) {
        if (poisoned) throw new IllegalStateException("An earlier isolation failure prevents further launches");
        if (original.getComponent() == null
                || !QA_PACKAGE.equals(original.getComponent().getPackageName())
                || !QA_ACTIVITY.equals(original.getComponent().getClassName())) {
            throw new IllegalStateException("Only the owned library fixture may be launched");
        }
        if (!opened) {
            try {
                display.open(this, getTargetContext(), Long.toString(SystemClock.elapsedRealtime()), 320);
            } catch (Throwable failure) {
                poisoned = true;
                try { display.close(); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
                throw new IllegalStateException("Private display allocation failed", failure);
            }
            opened = true;
            Bundle receipt = new Bundle();
            receipt.putInt("owned_display", display.id());
            receipt.putInt("owned_display_flags", display.flags());
            receipt.putInt("owned_uid", display.ownerUid());
            sendStatus(0, receipt);
            phase("display_created", null);
        }
        Intent intent = new Intent(original).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_MULTIPLE_TASK | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        try {
            ActivityManager manager = getTargetContext().getSystemService(ActivityManager.class);
            if (manager == null || !manager.isActivityStartAllowedOnDisplay(getTargetContext(), display.id(), intent)) {
                throw new IllegalStateException("Fixture launch is not admitted to its private display");
            }
            phase("before_launch", null);
            Activity activity = super.startActivitySync(intent,
                    ActivityOptions.makeBasic().setLaunchDisplayId(display.id()).toBundle());
            boolean[] valid = {false};
            runOnMainSync(() -> {
                valid[0] = !poisoned && display.isOwned(activity.getDisplay())
                        && admission.containsKey(activity);
            });
            if (!valid[0]) throw new IllegalStateException("Fixture launched outside the owned display");
            long deadline = SystemClock.uptimeMillis() + 5000;
            boolean[] ready = {false};
            while (!ready[0] && SystemClock.uptimeMillis() < deadline) {
                waitForIdleSync();
                // A synchronous launch/idle can return before the first traversal attaches decor.
                runOnMainSync(() -> ready[0] = !poisoned && display.isOwned(activity.getDisplay())
                        && admission.get(activity).complete()
                        && activity.hasWindowFocus() && activity.getWindow().getDecorView().isShown());
                if (!ready[0]) SystemClock.sleep(20);
            }
            if (!ready[0]) throw new IllegalStateException("Owned fixture did not acquire its private focus");
            phase("launch_ready", null);
            return activity;
        } catch (Throwable failure) {
            poisoned = true;
            try { finishOwnedActivities(); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            try { display.close(); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            throw new IllegalStateException("Owned fixture launch failed", failure);
        }
    }

    private void finishOwnedActivities() {
        runOnMainSync(() -> {
            for (Activity activity : owned) {
                if (isQaActivity(activity) && !activity.isDestroyed()) activity.finishAndRemoveTask();
            }
        });
    }

    @Override public void finish(int resultCode, Bundle results) {
        if (finished) return;
        finished = true;
        Bundle receipt = results == null ? new Bundle() : results;
        phase("before_cleanup", null);
        try {
            try {
                finishOwnedActivities();
                waitForIdleSync();
            } finally {
                display.close();
            }
            int id = display.id();
            long deadline = SystemClock.uptimeMillis() + 3000;
            DisplayManager manager = getTargetContext().getSystemService(DisplayManager.class);
            while (display.idIsStillOwned(manager.getDisplay(id)) && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(20);
            }
            boolean removed = !display.idIsStillOwned(manager.getDisplay(id));
            receipt.putBoolean("owned_display_released", removed);
            receipt.putInt("owned_activities", owned.size());
            if (!removed) throw new IllegalStateException("Owned display still present after release");
            phase("owned_display_released", null);
        } catch (Throwable error) {
            receipt.putString("owned_cleanup_error", error.toString());
            resultCode = 0;
        }
        super.finish(resultCode, receipt);
    }
}
