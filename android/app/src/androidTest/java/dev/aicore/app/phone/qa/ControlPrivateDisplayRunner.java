package dev.aicore.app.phone.qa;

import android.app.Activity;
import android.content.ComponentName;
import android.view.inspector.WindowInspector;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.UiAutomation;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Looper;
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
public final class ControlPrivateDisplayRunner extends AndroidJUnitRunner {
    private static final String QA_PACKAGE = ControlQaContract.APP_PACKAGE;
    private static final String QA_ACTIVITY = ControlQaContract.ACTIVITY;
    private final ControlPrivateDisplay display = new ControlPrivateDisplay();
    private final List<Activity> owned = new CopyOnWriteArrayList<>();
    // Main-thread only; the instrumentation thread queries through runOnMainSync.
    private final Map<Activity, AdmissionRecord> admission = new IdentityHashMap<>();
    private final Map<View, AdmissionRecord> windowOwners = new IdentityHashMap<>();
    private final AtomicLong phaseSequence = new AtomicLong();
    private boolean opened;
    private boolean finished;
    private volatile boolean poisoned;
    private final Object poisonLock = new Object();
    private String firstPoisonReason;
    private long firstPoisonUptimeMs = -1;
    private volatile Activity resumed;
    private Bundle identity;

    @Override public void onCreate(Bundle arguments) {
        String stage = "contract_verification";
        try {
            identity = ControlQaContract.verify(this, arguments);
            // AndroidJUnitRunner.onCreate starts the test thread and can fail while linking
            // shared dependencies. Report the verified identity before either can happen.
            stage = "verified_identity_status";
            Bundle receipt = new Bundle(identity);
            receipt.putString("qa_phase", "artifact_identity_verified");
            sendStatus(0, receipt);
            stage = "androidx_on_create";
            super.onCreate(arguments);
        } catch (Throwable failure) {
            poisonAndReport(stage, null);
            reportStartupFailure(stage, failure);
            if (failure instanceof Error) throw (Error) failure;
            throw new IllegalStateException("Control QA startup failed at " + stage, failure);
        }
    }

    private void reportStartupFailure(String stage, Throwable failure) {
        try {
            // No arguments, exception messages, stack traces or app contents in this receipt.
            Bundle receipt = new Bundle();
            receipt.putString("qa_phase", "startup_failed");
            receipt.putString("qa_startup_stage", stage);
            receipt.putString("qa_failure_class", failure.getClass().getName());
            receipt.putBoolean("qa_identity_verified", identity != null);
            receipt.putInt("owned_display", display.id());
            // Platform Instrumentation.addResults does not call AndroidX Trace. Save the
            // diagnostic before attempting AndroidJUnitRunner.sendStatus, which does.
            try { addResults(receipt); } catch (Throwable ignored) { }
            try { sendStatus(-1, receipt); } catch (Throwable ignored) { }
        } catch (Throwable ignored) {
            // Even receipt construction must not replace the original startup failure.
        }
    }

    /** Preserve the original poison sites; diagnostics cannot authorize, repair, or throw.
     * Display fields are observations after failure, not an atomic re-evaluation of its guard.
     */
    private void poisonAndReport(String reason, Activity activity) {
        try {
            Bundle receipt;
            synchronized (poisonLock) {
                boolean previouslyPoisoned = poisoned;
                poisoned = true;
                if (!previouslyPoisoned) {
                    firstPoisonReason = reason;
                    firstPoisonUptimeMs = SystemClock.uptimeMillis();
                }
                receipt = new Bundle();
                receipt.putBoolean("qa_poisoned_before_failure", previouslyPoisoned);
                receipt.putBoolean("qa_first_poison_recorded", firstPoisonReason != null && firstPoisonUptimeMs >= 0);
                receipt.putString("qa_first_poison_reason", firstPoisonReason);
                receipt.putLong("qa_first_poison_uptime_ms", firstPoisonUptimeMs);
            }
            receipt.putString("qa_phase", "admission_failure_diagnostic");
            receipt.putString("qa_failure_stage", reason);
            receipt.putLong("qa_failure_observed_uptime_ms", SystemClock.uptimeMillis());
            display.appendHandleDiagnostics(receipt);
            receipt.putBoolean("qa_activity_present", activity != null);
            if (activity != null) {
                receipt.putBoolean("qa_task_read_complete", false);
                try {
                    receipt.putInt("qa_task_id", activity.getTaskId());
                    receipt.putBoolean("qa_task_read_complete", true);
                } catch (Throwable ignored) { }
                receipt.putBoolean("qa_activity_display_read_complete", false);
                try {
                    display.appendDisplayDiagnostics(receipt, "qa_activity_display", activity.getDisplay());
                } catch (Throwable ignored) { }
                receipt.putBoolean("qa_decor_read_complete", false);
                try {
                    Window window = activity.getWindow();
                    View decor = window == null ? null : window.peekDecorView();
                    receipt.putBoolean("qa_decor_present", decor != null);
                    if (decor != null) {
                        receipt.putBoolean("qa_decor_attached", decor.isAttachedToWindow());
                        receipt.putBoolean("qa_decor_display_read_complete", false);
                        display.appendDisplayDiagnostics(receipt, "qa_decor_display", decor.getDisplay());
                        if (Looper.myLooper() == Looper.getMainLooper()) {
                            AdmissionRecord owner = windowOwners.get(decor);
                            receipt.putBoolean("qa_decor_owner_record_present", owner != null);
                            if (owner != null) receipt.putInt("qa_decor_owner_generation", owner.generation);
                        }
                    }
                    receipt.putBoolean("qa_decor_read_complete", true);
                } catch (Throwable ignored) { }
                // Never marshal to main during a failure, or inspect its identity map off-thread.
                receipt.putBoolean("qa_generation_read_complete", false);
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    AdmissionRecord record = admission.get(activity);
                    receipt.putBoolean("qa_admission_record_present", record != null);
                    // A create-display rejection precedes admission. Do not invent its generation;
                    // the preserved decor's previous owner, when present, is reported separately.
                    if (record != null) receipt.putInt("qa_window_generation", record.generation);
                    receipt.putBoolean("qa_generation_read_complete", true);
                }
            }
            try { addResults(receipt); } catch (Throwable ignored) { }
            try { sendStatus(0, receipt); } catch (Throwable ignored) { }
        } catch (Throwable ignored) {
            poisoned = true;
        }
    }

    @Override public UiAutomation getUiAutomation() {
        return getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
                | UiAutomation.FLAG_DONT_USE_ACCESSIBILITY);
    }

    @Override public UiAutomation getUiAutomation(int flags) {
        int required = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES | UiAutomation.FLAG_DONT_USE_ACCESSIBILITY;
        if (flags != required) throw new IllegalArgumentException("This runner never connects an accessibility UI service");
        return super.getUiAutomation(flags);
    }

    @Override public void callActivityOnCreate(Activity activity, Bundle state) {
        if (!isQaActivity(activity)) throw new IllegalStateException("Unexpected Activity in QA instrumentation");
        owned.add(activity); // Keep the handle even if creation or synchronous launch subsequently fails.
        String stage = "create_display_admission";
        try {
            if (poisoned || !display.isOwned(activity.getDisplay())) {
                throw new IllegalStateException("Activity creation outside admitted QA display");
            }
            stage = "create_window_preparation";
            Window window = activity.getWindow();
            View priorDecor = window.peekDecorView();
            boolean preserved = priorDecor != null && priorDecor.isAttachedToWindow();
            AdmissionRecord.AttachedWindow before = null;
            AdmissionRecord record;
            if (preserved) {
                before = submittedWindow(activity, priorDecor);
                record = AdmissionRecord.inherit(windowOwners.get(priorDecor), activity, window,
                        before, SystemClock.uptimeMillis());
                // AOSP builds a NEW PhoneWindow around the old decor. Its attributes
                // have not been submitted yet. Never mutate the live root's parameters.
                if (window.getAttributes() == priorDecor.getLayoutParams())
                    throw new IllegalStateException("Replacement attributes already alias the submitted window");
                windowOwners.put(priorDecor, record); // The one existing listener now observes this owner.
            } else {
                record = new AdmissionRecord(activity, window);
            }
            admission.put(activity, record);
            // Initial submission (or replacement-wrapper update) occurs AFTER resume.
            // The live preserved root was checked above; unsafe live flags are never repaired.
            window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
            // Preserve transfer-time security before onCreate; later app policy may clear it.
            if (before != null) window.addFlags(before.flags & WindowManager.LayoutParams.FLAG_SECURE);
            window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            window.setSoftInputMode((window.getAttributes().softInputMode
                    & ~WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE)
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            if (preserved) {
                AdmissionRecord.AttachedWindow after = submittedWindow(activity, priorDecor);
                record.requireAttached(after);
                AdmissionRecord.requireUnchangedSubmission(before, after);
            }
            record.prepared(preserved, window.getAttributes().flags, window.getAttributes().softInputMode,
                    SystemClock.uptimeMillis());
            phase(preserved ? "preserved_window_inherited_before_onCreate" : "prepared_before_onCreate", activity);
            stage = "activity_on_create";
            super.callActivityOnCreate(activity, state);
            stage = "create_window_verification";
            verifyWindow(activity);
            if (preserved) {
                phase("preserved_window_verified_after_onCreate", activity);
            } else {
                observeFirstAttachment(activity);
            }
        } catch (RuntimeException failure) {
            poisonAndReport(stage, activity);
            activity.finishAndRemoveTask();
            throw failure;
        }
    }

    private void observeFirstAttachment(Activity activity) {
        View decor = activity.getWindow().getDecorView();
        if (decor.isAttachedToWindow() || windowOwners.containsKey(decor))
            throw new IllegalStateException("Unobserved or already owned first attachment");
        windowOwners.put(decor, admission.get(activity));
        decor.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                AdmissionRecord record = windowOwners.get(view);
                Activity owner = record == null ? null : (Activity) record.activity;
                try {
                    if (record == null) throw new IllegalStateException("Attachment without owned record");
                    // These are the decor's submitted window parameters, not just later Window attributes.
                    record.attached(submittedWindow(owner, view), SystemClock.uptimeMillis());
                    verifyWindow(owner);
                    phase("first_attach", owner);
                } catch (RuntimeException failure) {
                    poisonAndReport("first_attachment", owner);
                    if (owner != null) owner.finishAndRemoveTask();
                    throw failure;
                }
            }
            @Override public void onViewDetachedFromWindow(View view) {
                AdmissionRecord record = windowOwners.remove(view);
                if (record != null) record.detached();
                view.removeOnAttachStateChangeListener(this);
            }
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
            poisonAndReport("resume_record", activity);
            activity.finishAndRemoveTask();
            throw failure;
        }
        resumed = activity;
        phase(firstResume ? (record.inheritedAt >= 0 ? "preserved_window_verified_resume"
                : "verified_before_window_add") : "verified_resume", activity);
    }

    @Override public void callActivityOnPause(Activity activity) {
        if (resumed == activity) resumed = null;
        super.callActivityOnPause(activity);
    }

    @Override public void callActivityOnDestroy(Activity activity) {
        if (resumed == activity) resumed = null;
        AdmissionRecord record = admission.get(activity);
        boolean preserve = !poisoned && record != null
                && activity.isChangingConfigurations() && !activity.isFinishing();
        try {
            if (preserve) assertAdmission(activity);
            super.callActivityOnDestroy(activity);
            if (preserve) {
                verifyWindow(activity);
                record.retireForRecreation(submittedWindow(activity, activity.getWindow().getDecorView()),
                        activity.isDestroyed(), activity.isChangingConfigurations(), activity.isFinishing(),
                        SystemClock.uptimeMillis());
                phase("preserved_window_retired_for_recreation", activity);
            } else if (record != null) {
                record.retire();
                windowOwners.remove(activity.getWindow().peekDecorView(), record);
            }
        } catch (RuntimeException failure) {
            poisonAndReport("destroy_recreation", activity);
            if (record != null) record.retire();
            throw failure;
        }
    }

    Activity launch() {
        return startActivitySync(Intent.makeMainActivity(new ComponentName(QA_PACKAGE, QA_ACTIVITY)));
    }

    /** Main-thread query; recreation is admitted through the same create/resume/attach hooks. */
    Activity readyActivity() {
        Activity activity = resumed;
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return null;
        AdmissionRecord record = admission.get(activity);
        return !poisoned && record != null && record.complete() && display.isOwned(activity.getDisplay()) &&
                activity.hasWindowFocus() && activity.getWindow().getDecorView().isShown() ? activity : null;
    }

    /** These batches admit one base Activity window only, never a popup/dialog. */
    void assertOnlyBaseWindow(Activity activity) {
        assertAdmission(activity);
        View decor = activity.getWindow().getDecorView();
        for (View root : WindowInspector.getGlobalWindowViews()) {
            if (root.isAttachedToWindow() && root.getWindowVisibility() == View.VISIBLE && root.isShown() && root != decor) {
                poisonAndReport("additional_visible_window", activity);
                throw new IllegalStateException("Unexpected additional window in Control QA process");
            }
        }
    }

    void finishActivities() {
        finishOwnedActivities();
        long deadline = SystemClock.uptimeMillis() + 5000;
        boolean[] done = {false};
        do {
            runOnMainSync(() -> done[0] = owned.stream().allMatch(Activity::isDestroyed));
            if (!done[0]) SystemClock.sleep(20);
        } while (!done[0] && SystemClock.uptimeMillis() < deadline);
        if (!done[0]) throw new IllegalStateException("Owned Control Activities did not finish");
    }

    private static boolean isQaActivity(Activity activity) {
        return QA_PACKAGE.equals(activity.getPackageName()) && QA_ACTIVITY.equals(activity.getClass().getName());
    }

    private void verifyWindow(Activity activity) {
        if (poisoned || !isQaActivity(activity) || !admission.containsKey(activity)
                || !display.isOwned(activity.getDisplay())) {
            poisonAndReport("window_identity_guard", activity);
            if (isQaActivity(activity)) activity.finishAndRemoveTask();
            throw new IllegalStateException("Unadmitted QA window");
        }
        try {
            AdmissionRecord record = admission.get(activity);
            record.requireOwner(activity, activity.getWindow());
            WindowManager.LayoutParams params = activity.getWindow().getAttributes();
            AdmissionRecord.requireIsolated(params.flags, params.softInputMode);
            View decor = activity.getWindow().peekDecorView();
            if (decor != null && decor.isAttachedToWindow()) {
                if (windowOwners.get(decor) != record) throw new IllegalStateException("Wrong attached window owner");
                record.requireAttached(submittedWindow(activity, decor));
            } else if (record.inheritedAt >= 0) {
                throw new IllegalStateException("Preserved window detached during replacement");
            }
        } catch (RuntimeException failure) {
            poisonAndReport("window_admission", activity);
            activity.finishAndRemoveTask();
            throw failure;
        }
    }

    private AdmissionRecord.AttachedWindow submittedWindow(Activity activity, View decor) {
        if (decor != activity.getWindow().peekDecorView() || !decor.isAttachedToWindow()
                || !display.isOwned(activity.getDisplay()) || !display.isOwned(decor.getDisplay())
                || !(decor.getLayoutParams() instanceof WindowManager.LayoutParams))
            throw new IllegalStateException("No attached base window on the owned display");
        WindowManager.LayoutParams params = (WindowManager.LayoutParams) decor.getLayoutParams();
        if (activity.getWindow().getAttributes().token != params.token)
            throw new IllegalStateException("Replacement application token changed");
        return new AdmissionRecord.AttachedWindow(decor, decor.getParent(), decor.getWindowToken(), params.token,
                activity.getTaskId(), decor.getDisplay().getDisplayId(), params.flags, params.softInputMode);
    }

    /** Main thread only. The probe must reject a late flag fix even if the current flags look correct. */
    void assertAdmission(Activity activity) {
        verifyWindow(activity);
        if (!admission.get(activity).complete()) throw new IllegalStateException("Incomplete admission evidence");
    }

    void phase(String name, Activity activity) {
        Bundle receipt = identity == null ? new Bundle() : new Bundle(identity);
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
            AdmissionRecord record = admission.get(activity);
            if (record != null) {
                receipt.putInt("owned_window_generation", record.generation);
                receipt.putLong("owned_first_attachment_uptime_ms", record.firstAttachedAt);
                receipt.putLong("owned_inherited_uptime_ms", record.inheritedAt);
            }
        }
        sendStatus(0, receipt);
    }

    @Override public Activity startActivitySync(Intent original) {
        if (poisoned) throw new IllegalStateException("An earlier isolation failure prevents further launches");
        if (original.getExtras() != null || original.getData() != null || original.getClipData() != null
                || original.getSelector() != null || original.getComponent() == null
                || !QA_PACKAGE.equals(original.getComponent().getPackageName())
                || !QA_ACTIVITY.equals(original.getComponent().getClassName())) {
            throw new IllegalStateException("Only the exact Control QA Activity may be launched");
        }
        if (!opened) {
            try {
                display.open(this, getTargetContext(), Long.toString(SystemClock.elapsedRealtime()), 320);
            } catch (Throwable failure) {
                poisonAndReport("display_allocation", null);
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
                throw new IllegalStateException("Control QA launch is not admitted to its private display");
            }
            phase("before_launch", null);
            Activity activity = super.startActivitySync(intent,
                    ActivityOptions.makeBasic().setLaunchDisplayId(display.id()).toBundle());
            boolean[] valid = {false};
            runOnMainSync(() -> {
                valid[0] = !poisoned && display.isOwned(activity.getDisplay())
                        && admission.containsKey(activity);
            });
            if (!valid[0]) throw new IllegalStateException("Control QA launched outside the owned display");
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
            if (!ready[0]) throw new IllegalStateException("Owned Control Activity did not acquire its private focus");
            phase("launch_ready", null);
            return activity;
        } catch (Throwable failure) {
            poisonAndReport("launch", null);
            try { finishOwnedActivities(); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            try { display.close(); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            throw new IllegalStateException("Owned Control Activity launch failed", failure);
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
        if (identity != null) receipt.putAll(identity);
        if (identity != null) phase("before_cleanup", null);
        try {
            try {
                finishActivities();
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
            if (identity != null) phase("owned_display_released", null);
        } catch (Throwable error) {
            receipt.putString("owned_cleanup_error", error.getClass().getSimpleName());
            receipt.putString("shortMsg", "Control QA owned-resource cleanup failed");
            resultCode = Activity.RESULT_CANCELED;
        }
        super.finish(resultCode, receipt);
    }
}
