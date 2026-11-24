package dev.aicore.app.phone.qa;

import android.app.Activity;
import android.app.ActivityManager;
import java.util.HashSet;
import java.util.Set;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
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
    static final String FLOATING = "controlqa_floating";
    static final String NONCE = "controlqa_floating_nonce";
    static final String CONTRACT_TEST = "dev.aicore.app.phone.qa.ControlPhysicalFloatingContractTest";
    private FloatingReference floating;
    private final Set<Integer> initialTasks = new HashSet<>();
    private final Set<Integer> disposableTasks = new HashSet<>(); // main only, new QA tasks only
    private final CountDownLatch created = new CountDownLatch(1);
    private volatile boolean armed;
    private volatile Throwable launchFailure;
    private Activity primary; // main writes; published by created latch
    private int primaryTaskId = -1; // retained identity after Android destroys the Activity
    private int rejectedCreations;
    private boolean windowFailureRecorded;

    @Override public void onCreate(Bundle arguments) {
        String stage = "physical_contract_verification";
        try {
            ControlPhysicalContract.require(arguments != null && arguments.get(FLOATING) instanceof String,
                    "Explicit fresh-process floating contract required; bare launch disabled");
            floating = FloatingReference.parse(arguments.getString(FLOATING));
            Bundle selection = new Bundle(arguments);
            selection.remove(FLOATING);
            boolean selfTest = CONTRACT_TEST.equals(selection.getString("class"))
                    && "floating-contract".equals(selection.getString("controlqa_mode"))
                    && "control-physical-floating-contract-v2".equals(selection.getString("controlqa_contract"));
            if (selfTest) {
                selection.putString("class", ControlPhysicalContract.SELECTION);
                selection.putString("controlqa_mode", "ime-smoke");
                selection.putString("controlqa_contract", ControlPhysicalContract.CONTRACT);
            }
            identity = ControlPhysicalContract.verify(this, selection);
            if (selfTest) {
                identity.putString("qa_selection", CONTRACT_TEST);
                identity.putString("qa_mode", "floating-contract");
                identity.putString("qa_contract", "control-physical-floating-contract-v2");
            }
            if (ControlPhysicalContract.PerfMode.fromArgument(identity.getString("qa_mode")) != null)
                ControlPhysicalContract.require(floating.geometry().equals(arguments.getString(ControlPhysicalContract.GEOMETRY)),
                        "Performance geometry differs from this fixed floating contract");
            for (ActivityManager.AppTask task : getTargetContext().getSystemService(ActivityManager.class).getAppTasks())
                initialTasks.add(task.getTaskInfo().taskId);
            identity.putString("physical_window_contract", FloatingReference.VERSION);
            identity.putString("physical_floating_reference", arguments.getString(FLOATING));
            identity.putString("physical_launch_scope", "external_new_task_fresh_instrumentation_process");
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
        owned.add(activity); // fresh QA process: all observed QA Activities are cleaned up
        boolean disposable = disposableTask(activity.getTaskId(), initialTasks, activity.isTaskRoot());
        if (disposable) disposableTasks.add(activity.getTaskId());
        boolean admitted = admissibleCreation(armed, primary != null, disposable,
                floating == null ? null : floating.nonce, activity.getIntent().getStringExtra(NONCE),
                activity.getIntent().getFlags());
        lifecycle("create_enter", activity);
        try {
            guardedCreate(() -> activity.setVisible(false), () -> {
                if (!admitted) throw new IllegalStateException("Unarmed, late, duplicate or untagged QA creation");
                verifyWindow(activity, "pre_create");
            }, () -> super.callActivityOnCreate(activity, state), () -> verifyWindow(activity, "post_create"), () -> {
                primary = activity;
                primaryTaskId = activity.getTaskId();
                if (perfMetrics != null) {
                    if (perfAttachment != null) throw new IllegalStateException("Only one measured Window");
                    perfAttachment = perfMetrics.attach(activity.getWindow(), "actual-app");
                }
                phase("physical_float_before_visible", floatingState(activity));
                activity.setVisible(true);
                lifecycle("create_exit", activity);
            }, failure -> {
                rejectedCreations++;
                if (launchFailure == null) launchFailure = failure;
                poisoned = true;
                if (disposable) activity.finishAndRemoveTask(); else activity.finish();
            });
        } finally { created.countDown(); }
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
        super.callActivityOnResume(activity);
        if (activity != primary || activity.isFinishing()) return;
        try { verifyWindow(activity); resumed = activity; lifecycle("resume_exit", activity); }
        catch (Throwable failure) {
            launchFailure = failure; poisoned = true;
            activity.setVisible(false);
            if (disposableTasks.contains(activity.getTaskId())) activity.finishAndRemoveTask(); else activity.finish();
        }
    }

    @Override public void callActivityOnPause(Activity activity) {
        lifecycle("pause_enter", activity);
        if (resumed == activity) resumed = null;
        super.callActivityOnPause(activity);
    }

    @Override public void callActivityOnDestroy(Activity activity) {
        lifecycle("destroy_enter", activity);
        if (activity == primary && perfAttachment != null) { perfAttachment.close(); perfAttachment = null; }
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
        if (poisoned || identity == null || floating == null || "floating-contract".equals(identity.getString("qa_mode"))
                || launched || options != null || component == null
                || original.getExtras() != null || original.getData() != null || original.getClipData() != null
                || original.getSelector() != null || !ControlQaContract.APP_PACKAGE.equals(component.getPackageName())
                || !ControlQaContract.ACTIVITY.equals(component.getClassName())) {
            throw new IllegalStateException("Only one exact physical QA Activity launch is admitted");
        }
        assertImeUnchanged();
        launched = true;
        armed = true;
        phase("physical_float_launch_armed", null);
        try {
            // Individual creation synchronization only. Root launches exactly once through
            // the qualified shell floating route; the runner never starts/resizes a task.
            if (!created.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("External floating creation absent");
            if (launchFailure != null) throw new IllegalStateException("External floating creation rejected", launchFailure);
            if (primary == null || owned.size() != 1) throw new IllegalStateException("One new QA Activity required");
            return primary;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt(); throw new IllegalStateException("Floating launch interrupted", failure);
        } finally { armed = false; }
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
        verifyWindow(activity, "runtime");
    }

    private void verifyWindow(Activity activity, String stage) {
        requireActivity(activity);
        Bundle observed = floatingState(activity);
        boolean modesInitialized = !"pre_create".equals(stage);
        observed.putString("physical_validation_stage", stage);
        observed.putBoolean("physical_observed_modes_initialized", modesInitialized);
        if (!"runtime".equals(stage)) phase("physical_float_window_observed", observed);
        int flags = observed.getInt("physical_observed_window_flags");
        boolean eligible = !poisoned && observed.getBoolean("physical_observed_display_valid")
                && observed.getInt("physical_observed_display_id") == Display.DEFAULT_DISPLAY
                && (flags & (WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)) == 0;
        // Activity.performCreate initializes the public mode flags. Before it, exact
        // geometry/display/flags are required; initialized modes are required before reveal.
        boolean matches = floating.matchesWindow(observed.getInt("physical_observed_width_px"),
                observed.getInt("physical_observed_height_px"), observed.getInt("physical_observed_density_dpi"),
                observed.getInt("physical_observed_rotation"), modesInitialized,
                observed.getBoolean("physical_observed_multi_window"), observed.getBoolean("physical_observed_pip"));
        if (!eligible || !matches) {
            poisoned = true;
            IllegalStateException failure = new IllegalStateException("Floating window rejected at " + stage
                    + "; expected=" + floating.geometry() + "/" + floating.densityDpi + "dpi"
                    + "; actualBounds=" + observed.getString("physical_observed_logical_bounds")
                    + "; density=" + observed.getInt("physical_observed_density_dpi")
                    + "; rotation=" + observed.getInt("physical_observed_rotation")
                    + "; multiWindow=" + observed.getBoolean("physical_observed_multi_window")
                    + "; pip=" + observed.getBoolean("physical_observed_pip")
                    + "; modesInitialized=" + modesInitialized
                    + "; display=" + observed.getInt("physical_observed_display_id")
                    + "; displayValid=" + observed.getBoolean("physical_observed_display_valid")
                    + "; flags=" + flags + "; eligible=" + eligible);
            if (!windowFailureRecorded) {
                windowFailureRecorded = true;
                try { addResults(observed); phase("physical_float_validation_failed", observed); }
                catch (Throwable diagnostic) { failure.addSuppressed(diagnostic); }
            }
            throw failure;
        }
        // Origin and OEM scale require independent qualified-fixture evidence; no resize/flag repair.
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
        armed = false;
        ControlPhysicalUi.main(this, () -> {
            for (Activity activity : owned) {
                if (!activity.isDestroyed()) {
                    if (disposableTasks.contains(activity.getTaskId())) activity.finishAndRemoveTask();
                    else activity.finish();
                }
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
        receipt.putInt("physical_owned_task_id", primaryTaskId);
        receipt.putInt("physical_rejected_creations", rejectedCreations);
        boolean complete = identity != null && launchFailure == null && rejectedCreations == 0
                && ("floating-contract".equals(identity.getString("qa_mode")) || primary != null);
        receipt.putBoolean("physical_launch_contract_complete", complete);
        if (!complete) {
            receipt.putString("shortMsg", "Floating launch contract failed");
            resultCode = Activity.RESULT_CANCELED;
        }
        super.finish(resultCode, receipt);
    }

    private Bundle floatingState(Activity activity) {
        Bundle result = new Bundle();
        android.graphics.Rect bounds = activity.getWindowManager().getCurrentWindowMetrics().getBounds();
        android.content.res.Configuration config = activity.getResources().getConfiguration();
        Display display = activity.getDisplay();
        result.putInt("physical_owned_task_id", activity.getTaskId());
        result.putInt("physical_observed_task_id", activity.getTaskId());
        result.putString("physical_observed_logical_bounds", bounds.flattenToString());
        result.putInt("physical_observed_width_px", bounds.width());
        result.putInt("physical_observed_height_px", bounds.height());
        result.putInt("physical_observed_density_dpi", config.densityDpi);
        result.putInt("physical_observed_config_width_dp", config.screenWidthDp);
        result.putInt("physical_observed_config_height_dp", config.screenHeightDp);
        result.putInt("physical_observed_rotation", display == null ? -1 : display.getRotation());
        result.putInt("physical_observed_display_id", display == null ? -1 : display.getDisplayId());
        result.putBoolean("physical_observed_display_valid", display != null && display.isValid());
        result.putInt("physical_observed_window_flags", activity.getWindow().getAttributes().flags);
        result.putBoolean("physical_observed_poisoned", poisoned);
        result.putBoolean("physical_observed_multi_window", activity.isInMultiWindowMode());
        result.putBoolean("physical_observed_pip", activity.isInPictureInPictureMode());
        result.putBoolean("physical_observed_numeric_windowing_mode_available", false); // No public numeric-mode getter.
        result.putBoolean("physical_visual_scale_independently_verified", false);
        return result;
    }

    static boolean disposableTask(int id, Set<Integer> before, boolean root) {
        return id >= 0 && root && !before.contains(id);
    }

    static boolean admissibleCreation(boolean armed, boolean hasOwner, boolean disposable,
                                      String expected, String supplied, int flags) {
        int required = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK;
        return armed && !hasOwner && disposable && expected != null && expected.equals(supplied)
                && (flags & required) == required;
    }

    /** Never skip real onCreate on a guard failure: ActivityThread checks the Activity's super call. */
    static void guardedCreate(Runnable hide, Runnable validateBefore, Runnable create, Runnable validateAfter, Runnable reveal,
                              java.util.function.Consumer<Throwable> reject) {
        hide.run();
        Throwable admissionFailure = null;
        try { validateBefore.run(); } catch (Throwable failure) { admissionFailure = failure; }
        // performCreate resets mVisibleFromClient. Restore withholding before any post-create checks.
        try { create.run(); }
        catch (Throwable appFailure) {
            try { hide.run(); }
            catch (Throwable hideFailure) {
                if (hideFailure != appFailure) appFailure.addSuppressed(hideFailure);
            }
            throw appFailure;
        }
        hide.run();
        try { validateAfter.run(); } catch (Throwable failure) {
            if (admissionFailure == null) admissionFailure = failure;
            else if (admissionFailure != failure) admissionFailure.addSuppressed(failure);
        }
        try {
            if (admissionFailure != null) throw admissionFailure;
            reveal.run();
        } catch (Throwable failure) { reject.accept(failure); }
    }

    static final class FloatingReference {
        static final String VERSION = "external-floating-fresh-v3";
        final String nonce, referenceSha;
        final int widthPx, heightPx, densityDpi, rotation;
        private FloatingReference(JSONObject o) throws Exception {
            Set<String> keys = new HashSet<>(Arrays.asList("version", "nonce", "reference_sha256",
                    "content_width_px", "content_height_px", "density_dpi", "rotation", "display_id"));
            Set<String> actual = new HashSet<>(); o.keys().forEachRemaining(actual::add);
            check(actual.equals(keys) && VERSION.equals(o.get("version")), "Exact floating reference required");
            nonce = text(o, "nonce", "[0-9a-f]{32}"); referenceSha = text(o, "reference_sha256", "[0-9a-f]{64}");
            widthPx = integer(o, "content_width_px"); heightPx = integer(o, "content_height_px");
            densityDpi = integer(o, "density_dpi"); rotation = integer(o, "rotation");
            check(widthPx == 1220 && densityDpi == 464 && integer(o, "display_id") == 0
                    && ((heightPx == 1952 && rotation == 0)
                        || (heightPx == 1830 && (rotation == 1 || rotation == 3))),
                    "Only the three qualified floating tuples are allowed; bind one before capture");
        }
        String geometry() { return widthPx + "x" + heightPx + "@" + rotation; }
        boolean matchesGeometry(int width, int height, int density, int observedRotation) {
            return width == widthPx && height == heightPx && density == densityDpi && observedRotation == rotation;
        }
        boolean matchesWindow(int width, int height, int density, int observedRotation,
                boolean modesInitialized, boolean multiWindow, boolean pip) {
            return matchesGeometry(width, height, density, observedRotation)
                    && (!modesInitialized || (multiWindow && !pip));
        }
        static FloatingReference parse(String raw) throws Exception {
            check(raw != null && raw.length() <= 4096, "Floating reference bound");
            return new FloatingReference(new JSONObject(raw));
        }
        private static int integer(JSONObject o, String key) throws Exception {
            Object v = o.get(key);
            check((v instanceof Integer || v instanceof Long) && ((Number) v).longValue() >= Integer.MIN_VALUE
                    && ((Number) v).longValue() <= Integer.MAX_VALUE, "Exact integer required for " + key);
            return ((Number) v).intValue();
        }
        private static String text(JSONObject o, String key, String regex) throws Exception {
            Object v = o.get(key); check(v instanceof String && ((String) v).matches(regex), "Invalid " + key); return (String) v;
        }
        private static void check(boolean value, String error) { if (!value) throw new IllegalArgumentException(error); }
    }
}
