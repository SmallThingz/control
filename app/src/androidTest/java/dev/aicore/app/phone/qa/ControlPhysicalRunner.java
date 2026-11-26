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
    private boolean cloudflareMode;
    private volatile boolean cloudflareStopVerified, cloudflareCleanupUnresolved;
    private ControlBrowserPreviewGuard.Owner browserPreview; // exact single-owner network case only
    private ControlThemeRecreationGuard recreation; // new mode only; synchronized pure ledger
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
            Bundle selection = new Bundle(arguments);
            selection.remove(FLOATING);
            if (ControlPhysicalContract.isMajorUiSelection(selection)) {
                // Raw selection only routes verification; it does NOT authorize an extra tuple.
                // This must return after strict selection, argument, runner and artifact checks.
                identity = ControlPhysicalContract.verify(this, selection);
                ControlMajorUiFloatingGuard.VerifiedSelection verified = verifiedMajorUiGeometryV2();
                floating = FloatingReference.parseVerifiedMajorUi(arguments.getString(FLOATING), verified);
            } else if (ControlPhysicalContract.isCloudflareSelection(selection)) {
                identity = ControlPhysicalContract.verify(this, selection);
                floating = FloatingReference.parseVerifiedCloudflare(arguments.getString(FLOATING), identity);
                cloudflareMode = true;
                browserPreview = new ControlBrowserPreviewGuard.Owner(floating.nonce);
            } else if (ControlPhysicalContract.isBrowserPreviewSelection(selection)) {
                identity = ControlPhysicalContract.verify(this, selection);
                floating = FloatingReference.parseVerifiedBrowser(arguments.getString(FLOATING), identity);
                browserPreview = new ControlBrowserPreviewGuard.Owner(floating.nonce);
            } else if (ControlPhysicalContract.isPerfSelection(selection)) {
                // Routing is not admission: verify exact arguments/artifacts before either perf parser.
                identity = ControlPhysicalContract.verify(this, selection);
                ControlPerfFloatingGuard.VerifiedSelection verified = ControlPerfFloatingGuard.fromVerifiedReceipt(
                        identity.getString("qa_mode"), identity.getString("qa_contract"),
                        identity.getString("qa_selection"), identity.getString(ControlPhysicalContract.GEOMETRY));
                floating = FloatingReference.parseVerifiedPerf(arguments.getString(FLOATING), verified);
            } else {
                floating = FloatingReference.parse(arguments.getString(FLOATING));
            }
            boolean selfTest = CONTRACT_TEST.equals(selection.getString("class"))
                    && "floating-contract".equals(selection.getString("controlqa_mode"))
                    && "control-physical-floating-contract-v2".equals(selection.getString("controlqa_contract"));
            if (selfTest) {
                selection.putString("class", ControlPhysicalContract.SELECTION);
                selection.putString("controlqa_mode", "ime-smoke");
                selection.putString("controlqa_contract", ControlPhysicalContract.CONTRACT);
            }
            if (identity == null) identity = ControlPhysicalContract.verify(this, selection);
            if (selfTest) {
                identity.putString("qa_selection", CONTRACT_TEST);
                identity.putString("qa_mode", "floating-contract");
                identity.putString("qa_contract", "control-physical-floating-contract-v2");
            }
            if (ControlPhysicalContract.MAJOR_UI_MODE.equals(identity.getString("qa_mode")))
                recreation = new ControlThemeRecreationGuard(ControlQaContract.ACTIVITY, floating.nonce, 0);
            if (ControlPhysicalContract.PerfMode.fromArgument(identity.getString("qa_mode")) != null || recreation != null || browserPreview != null)
                ControlPhysicalContract.require(floating.geometry().equals(arguments.getString(ControlPhysicalContract.GEOMETRY)),
                        "Performance geometry differs from this fixed floating contract");
            for (ActivityManager.AppTask task : getTargetContext().getSystemService(ActivityManager.class).getAppTasks())
                initialTasks.add(task.getTaskInfo().taskId);
            identity.putString("physical_window_contract", floating.windowVersion);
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
            if (recreation != null) { recreation.poison(); receipt.putAll(recreationEvidence()); }
            try { addResults(receipt); } catch (Throwable diagnostic) { failure.addSuppressed(diagnostic); }
            try { sendStatus(-1, receipt); } catch (Throwable diagnostic) { failure.addSuppressed(diagnostic); }
            if (failure instanceof Error) throw (Error) failure;
            throw new IllegalStateException("Physical QA startup failed at " + stage, failure);
        }
    }

    /**
     * Only full exact v2 verification can reach this private adapter. The retained pure guard
     * stores geometry only; its fixed legacy names select that unchanged geometry policy,
     * not a v1 test or lifecycle. Never rewrite actual arguments or the emitted v2 identity.
     */
    private ControlMajorUiFloatingGuard.VerifiedSelection verifiedMajorUiGeometryV2() {
        ControlPhysicalContract.require(identity != null
                && ControlPhysicalContract.MAJOR_UI_MODE.equals(identity.getString("qa_mode"))
                && ControlPhysicalContract.MAJOR_UI_CONTRACT.equals(identity.getString("qa_contract"))
                && ControlPhysicalContract.MAJOR_UI_SELECTION.equals(identity.getString("qa_selection")),
                "Exact verified in-place v2 receipt required for geometry policy");
        return ControlMajorUiFloatingGuard.fromVerifiedReceipt("major-ui-regression",
                "control-major-ui-regression-v1", "dev.aicore.app.phone.qa.ControlMajorUiRegressionTest"
                    + "#launcherDockRoutesAndThemeApplyRestoreAcrossOwnedRecreation",
                identity.getString(ControlPhysicalContract.GEOMETRY));
    }

    @Override protected boolean shouldWaitForActivitiesToComplete() {
        // AndroidX's per-method ActivityFinisher must not bypass the new case's exact-owner cleanup.
        return browserPreview == null && super.shouldWaitForActivitiesToComplete();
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
        if (browserPreview != null) { createBrowserOwner(activity, state); return; }
        if (recreation != null) { createThemeGeneration(activity, state); return; }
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
        if (recreation != null) recreation.transition(activity);
        super.callActivityOnStop(activity);
    }

    @Override public void callActivityOnResume(Activity activity) {
        super.callActivityOnResume(activity);
        if (browserPreview != null) {
            try { browserPreview.resumed(activity); requireBrowserIdentity(activity); verifyWindow(activity); resumed = activity; }
            catch (Throwable failure) { activity.setVisible(false); rejectBrowser(failure); }
            return;
        }
        if (recreation != null) { resumeThemeGeneration(activity); return; }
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
        if (recreation != null) recreation.transition(activity);
        if (resumed == activity) resumed = null;
        super.callActivityOnPause(activity);
    }

    @Override public void callActivityOnDestroy(Activity activity) {
        lifecycle("destroy_enter", activity);
        if (activity == primary && perfAttachment != null) { perfAttachment.close(); perfAttachment = null; }
        if (resumed == activity) resumed = null;
        super.callActivityOnDestroy(activity);
        lifecycle("destroy_exit", activity);
        if (browserPreview != null) {
            try { browserPreview.destroyed(activity); }
            catch (Throwable failure) { rejectBrowser(failure); }
        }
        if (recreation != null) {
            try { recreation.destroyed(activity, activity.isChangingConfigurations()); }
            catch (Throwable failure) { rejectThemeGeneration(failure); }
        }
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

    public Activity launch() {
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
            IllegalStateException failure = new IllegalStateException("Only one exact physical QA Activity launch is admitted");
            if (recreation != null) rejectThemeGeneration(failure);
            throw failure;
        }
        assertImeUnchanged();
        launched = true;
        armed = true;
        phase("physical_float_launch_armed", null);
        try {
            // Individual creation synchronization only. Root launches exactly once through
            // the qualified shell floating route; the runner never starts/resizes a task.
            if (browserPreview != null) created.await(); // new case has no copied launch deadline or restart
            else if (!created.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("External floating creation absent");
            if (launchFailure != null) throw new IllegalStateException("External floating creation rejected", launchFailure);
            if (primary == null || owned.size() != 1) throw new IllegalStateException("One new QA Activity required");
            return primary;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt(); throw new IllegalStateException("Floating launch interrupted", failure);
        } finally { armed = false; }
    }

    /** Main thread only. Focus is a present-tense input precondition, not a human-activity detector. */
    public Activity readyActivity() {
        if (browserPreview != null) {
            Activity current = resumed;
            if (poisoned || current == null || !browserPreview.eligible(current) || current.isFinishing() || current.isDestroyed()) return null;
            try { requireBrowserIdentity(current); verifyWindow(current); }
            catch (Throwable failure) { rejectBrowser(failure); return null; }
            View decor = current.getWindow().getDecorView();
            return decor.isAttachedToWindow() && decor.isShown() && current.hasWindowFocus() ? current : null;
        }
        if (recreation != null) return readyThemeActivity();
        Activity activity = resumed;
        if (poisoned || activity == null || activity.isFinishing() || activity.isDestroyed()) return null;
        verifyWindow(activity);
        View decor = activity.getWindow().getDecorView();
        return owned.contains(activity) && decor.isAttachedToWindow() && decor.isShown()
                && activity.hasWindowFocus() ? activity : null;
    }

    /**
     * Retained API for detecting obsolete recreation callers. Live v2 has a zero-ticket ledger:
     * any call fails and poisons the run. Apply/preview/Undo must keep the same ready Activity.
     */
    public void armThemeApplyRecreation(Activity current) {
        requireMain();
        if (recreation == null) throw new IllegalStateException("Major UI recreation mode required");
        try {
            boolean ready = current != null && readyThemeActivity() == current;
            if (!ready) throw new IllegalStateException("Current ready focused owner required");
            recreation.arm(current, true, current.getTaskId(), current.isTaskRoot(),
                    !initialTasks.contains(current.getTaskId()), current.getClass().getName(),
                    current.getIntent().getStringExtra(NONCE));
            resumed = null;
            phase("physical_theme_recreation_armed", null);
        } catch (Throwable failure) {
            rejectThemeGeneration(failure);
            throw new IllegalStateException("Theme recreation arm rejected", failure);
        }
    }

    /** Main thread; returns only the ready owned generation's verified task nonce. */
    public String taskNonce(Activity current) {
        requireMain();
        if (recreation == null || current == null || readyThemeActivity() != current)
            throw new IllegalStateException("Ready major UI owner required for nonce");
        return current.getIntent().getStringExtra(NONCE);
    }

    private Activity readyThemeActivity() {
        requireMain();
        Activity activity = resumed;
        if (poisoned || activity == null || !recreation.eligible(activity)
                || activity.isFinishing() || activity.isDestroyed()) return null;
        try {
            requireThemeIdentity(activity);
            verifyWindow(activity);
            View decor = activity.getWindow().getDecorView();
            return owned.contains(activity) && decor.isAttachedToWindow() && decor.isShown()
                    && activity.hasWindowFocus() && recreation.ready(activity) ? activity : null;
        } catch (Throwable failure) {
            rejectThemeGeneration(failure);
            throw new IllegalStateException("Theme generation readiness rejected", failure);
        }
    }

    private void requireThemeIdentity(Activity activity) {
        requireActivity(activity);
        ComponentName component = activity.getIntent().getComponent();
        ControlPhysicalContract.require(component != null
                && ControlQaContract.APP_PACKAGE.equals(component.getPackageName())
                && ControlQaContract.ACTIVITY.equals(component.getClassName())
                && activity.getTaskId() == primaryTaskId && activity.isTaskRoot()
                && disposableTasks.contains(activity.getTaskId()) && !initialTasks.contains(activity.getTaskId())
                && floating.nonce.equals(activity.getIntent().getStringExtra(NONCE)),
                "Theme generation lost exact component/nonce/fresh owned root task");
    }

    private void createThemeGeneration(Activity activity, Bundle state) {
        requireMain();
        Throwable admissionFailure = null;
        try {
            ComponentName component = activity.getIntent().getComponent();
            boolean exactComponent = component != null
                    && ControlQaContract.APP_PACKAGE.equals(component.getPackageName())
                    && ControlQaContract.ACTIVITY.equals(component.getClassName())
                    && ControlQaContract.APP_PACKAGE.equals(activity.getPackageName());
            // Recreation inherits the original Intent flags. Require equality in the ledger;
            // flags alone cannot distinguish a relaunch from a new task. Task identity must match.
            recreation.create(activity, activity.getTaskId(), activity.isTaskRoot(),
                    !initialTasks.contains(activity.getTaskId()),
                    exactComponent ? activity.getClass().getName() : null,
                    activity.getIntent().getStringExtra(NONCE), activity.getIntent().getFlags(), armed,
                    Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            owned.add(activity);
            disposableTasks.add(activity.getTaskId());
        } catch (Throwable failure) { admissionFailure = failure; }
        final Throwable beforeFailure = admissionFailure;
        lifecycle("create_enter", activity);
        try {
            guardedCreate(() -> activity.setVisible(false), () -> {
                if (beforeFailure != null) throw new IllegalStateException("Theme generation admission rejected", beforeFailure);
                verifyWindow(activity, "pre_create");
            }, () -> super.callActivityOnCreate(activity, state), () -> verifyWindow(activity, "post_create"), () -> {
                primary = activity;
                primaryTaskId = activity.getTaskId();
                requireThemeIdentity(activity);
                phase("physical_float_before_visible", floatingState(activity));
                activity.setVisible(true);
                lifecycle("create_exit", activity);
            }, failure -> {
                rejectedCreations++;
                rejectThemeGeneration(failure);
                closeThemeTask(activity); // unknown generations stay hidden; never finish them
            });
        } catch (Throwable failure) {
            rejectThemeGeneration(failure);
            if (failure instanceof Error) throw (Error) failure;
            throw new IllegalStateException("Theme generation creation failed", failure);
        } finally { created.countDown(); }
    }

    /** Emit on every rejection, even if a successful-looking cleanup snapshot already escaped. */
    private void rejectThemeGeneration(Throwable failure) {
        poisoned = true;
        recreation.poison();
        if (launchFailure == null) launchFailure = failure;
        Bundle receipt = identity == null ? new Bundle() : new Bundle(identity);
        receipt.putAll(recreationEvidence());
        receipt.putString("qa_phase", "physical_theme_recreation_failed");
        receipt.putString("qa_failure_class", failure.getClass().getName());
        receipt.putLong("qa_sequence", sequence.incrementAndGet());
        receipt.putBoolean("physical_launch_contract_complete", false);
        try { addResults(receipt); } catch (Throwable diagnostic) { failure.addSuppressed(diagnostic); }
        try { sendStatus(-1, receipt); } catch (Throwable diagnostic) { failure.addSuppressed(diagnostic); }
    }

    private Bundle recreationEvidence() {
        ControlThemeRecreationGuard.Snapshot s = recreation.snapshot();
        Bundle b = new Bundle();
        b.putInt("physical_recreation_required", s.requiredRecreations);
        b.putInt("physical_recreation_requested", s.requested);
        b.putInt("physical_recreation_consumed", s.consumed);
        b.putInt("physical_recreation_pending", s.pending);
        b.putInt("physical_recreation_actual_creations", s.creations);
        b.putInt("physical_recreation_actual_destructions", s.destructions);
        b.putInt("physical_recreation_owned_generations", s.owned);
        b.putInt("physical_recreation_rejected_creations", s.rejected);
        b.putInt("physical_recreation_unowned", s.unowned);
        b.putInt("physical_recreation_task_id", s.taskId);
        b.putInt("physical_recreation_close_requests", s.closeRequests);
        b.putInt("physical_recreation_unowned_cleanup_debt", s.unownedCleanupDebt);
        b.putBoolean("physical_recreation_close_dispatch_returned", s.closeDispatchReturned);
        b.putBoolean("physical_recreation_same_task", s.sameTask);
        b.putBoolean("physical_recreation_poisoned", s.poisoned);
        b.putBoolean("physical_recreation_cleanup_started", s.cleanup);
        b.putBoolean("physical_recreation_complete", s.complete);
        return b;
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
        if (recreation != null) receipt.putAll(recreationEvidence());
        if (browserPreview != null) receipt.putAll(browserEvidence());
        sendStatus(0, receipt);
    }

    void finishOwnedActivities() {
        if (browserPreview != null) { finishBrowserOwner(); return; }
        if (recreation != null) { finishThemeActivities(); return; }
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
        if (browserPreview != null) { finishBrowserRun(resultCode, results); return; }
        if (recreation != null) { finishThemeRun(resultCode, results); return; }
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

    private boolean browserIdentity(Activity activity) {
        Intent intent = activity.getIntent();
        ComponentName component = intent == null ? null : intent.getComponent();
        return component != null && ControlQaContract.APP_PACKAGE.equals(activity.getPackageName())
                && ControlQaContract.APP_PACKAGE.equals(component.getPackageName())
                && ControlQaContract.ACTIVITY.equals(component.getClassName())
                && ControlQaContract.ACTIVITY.equals(activity.getClass().getName());
    }

    private void requireBrowserIdentity(Activity activity) {
        ControlPhysicalContract.require(browserPreview.owns(activity) && browserIdentity(activity)
                && activity.getTaskId() == primaryTaskId && activity.isTaskRoot()
                && disposableTasks.contains(primaryTaskId) && !initialTasks.contains(primaryTaskId)
                && floating.nonce.equals(activity.getIntent().getStringExtra(NONCE)), "Exact Browser owner changed");
    }

    private void createBrowserOwner(Activity activity, Bundle state) {
        try {
            guardedCreate(() -> activity.setVisible(false), () -> {
                boolean fresh = disposableTask(activity.getTaskId(), initialTasks, activity.isTaskRoot());
                Intent intent = activity.getIntent();
                int required = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK;
                browserPreview.create(activity, activity.getTaskId(), fresh, armed,
                        intent != null && (intent.getFlags() & required) == required,
                        intent == null ? null : intent.getStringExtra(NONCE), browserIdentity(activity));
                // Record positive cleanup authority before actual onCreate, even if production throws.
                primary = activity; primaryTaskId = activity.getTaskId();
                owned.add(activity); disposableTasks.add(primaryTaskId);
                verifyWindow(activity, "pre_create");
            }, () -> super.callActivityOnCreate(activity, state), () -> {
                requireBrowserIdentity(activity); verifyWindow(activity, "post_create");
            }, () -> {
                phase("physical_float_before_visible", floatingState(activity));
                activity.setVisible(true);
            }, this::rejectBrowser);
        } catch (Throwable failure) {
            rejectBrowser(failure);
            if (failure instanceof Error) throw (Error) failure;
            throw new IllegalStateException("Browser creation failed", failure);
        } finally { created.countDown(); }
    }

    void browserFailure(Throwable failure) { rejectBrowser(failure); }

    void requireCloudflareCase() { ControlPhysicalContract.require(cloudflareMode, "CF_EXACT_CASE"); }
    void cloudflareStopVerified(boolean verified) { requireCloudflareCase(); cloudflareStopVerified = verified; }
    void cloudflareFailure() { requireCloudflareCase(); rejectBrowser(new IllegalStateException("CF_CASE_FAILED")); }
    void cloudflareOwnerPresent(Activity activity) { requireCloudflareCase(); assertBrowserAwaitingReady(activity); }
    private String singleOwnerFailurePhase() { return cloudflareMode ? "physical_cloudflare_failed" : "physical_browser_preview_failed"; }


    private void rejectBrowser(Throwable failure) {
        poisoned = true; browserPreview.poison();
        if (launchFailure == null) launchFailure = failure;
        Bundle b = browserEvidence(); b.putString("qa_failure_class", failure.getClass().getName());
        b.putString("qa_phase", singleOwnerFailurePhase());
        try { addResults(b); } catch (Throwable diagnostic) { failure.addSuppressed(diagnostic); }
        try { phase(singleOwnerFailurePhase(), b); } catch (Throwable diagnostic) { failure.addSuppressed(diagnostic); }
        // Never finish an unowned object. Every negative remains visible even after final snapshot.
    }

    void assertBrowserAwaitingReady(Activity activity) {
        requireMain(); requireBrowserIdentity(activity);
        ControlPhysicalContract.require(!poisoned && launchFailure == null && !activity.isFinishing()
                && !activity.isDestroyed() && !browserPreview.snapshot().cleanup, "Initial Browser owner lost");
    }

    String browserNonce(Activity activity) {
        requireMain(); requireBrowserIdentity(activity);
        return floating.nonce;
    }

    private Bundle browserEvidence() {
        ControlBrowserPreviewGuard.Snapshot s = browserPreview.snapshot();
        Bundle b = new Bundle();
        b.putInt("browser_owned", s.owned ? 1 : 0); b.putInt("browser_task_id", s.task);
        b.putInt("browser_created", s.owned ? 1 : 0); b.putInt("browser_destroyed", s.destroyed ? 1 : 0);
        b.putBoolean("browser_ready_seen", s.ready); b.putBoolean("browser_cleanup_started", s.cleanup);
        b.putBoolean("browser_poisoned", s.poisoned); b.putInt("browser_close_requests", s.closeRequested ? 1 : 0);
        b.putBoolean("browser_close_returned", s.closeReturned); b.putInt("browser_rejected", s.rejected);
        b.putInt("browser_unowned_debt", s.debt); b.putBoolean("browser_owner_complete", s.complete);
        if (cloudflareMode) {
            b.putBoolean("cloudflare_session_stopped", cloudflareStopVerified);
            b.putBoolean("cloudflare_cleanup_debt", cloudflareCleanupUnresolved);
        }
        return b;
    }

    private void finishBrowserOwner() {
        ControlPhysicalContract.require(Looper.myLooper() != Looper.getMainLooper(), "Browser cleanup must await off main");
        if (cloudflareMode && !cloudflareStopVerified) cloudflareCleanupUnresolved = true;
        ControlPhysicalContract.require(!cloudflareMode || cloudflareStopVerified, "CF_STOP_UNVERIFIED_NO_TASK_CLOSE");
        armed = false;
        ControlPhysicalUi.main(this, () -> {
            browserPreview.beginCleanup(); resumed = null;
            ControlBrowserPreviewGuard.Snapshot priorClose = browserPreview.snapshot();
            // finish() may follow the test's cleanup. Do not re-query a destroyed Activity's task identity.
            if (primary != null && !priorClose.closeRequested && !priorClose.destroyed) {
                try {
                    browserPreview.requestClose(primary, primary.getTaskId(), primary.isTaskRoot()
                                    && disposableTasks.contains(primary.getTaskId()) && !initialTasks.contains(primary.getTaskId()),
                            primary.getIntent().getStringExtra(NONCE), browserIdentity(primary), primary::finishAndRemoveTask);
                } catch (Throwable failure) { rejectBrowser(failure); }
            }
            return null;
        });
        while (primary != null && !ControlPhysicalUi.main(this, primary::isDestroyed)) {
            if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("Owned destruction wait interrupted; cleanup unresolved");
            ControlBrowserPreviewGuard.Snapshot s = browserPreview.snapshot();
            if (!s.closeRequested || !s.closeReturned) throw new IllegalStateException("Owned close unresolved; no replay");
            SystemClock.sleep(20); // wait for actual owned destruction, no deadline or foreign input
        }
    }

    private void finishBrowserRun(int resultCode, Bundle results) {
        if (finished) return;
        finished = true;
        Bundle receipt = results == null ? new Bundle() : new Bundle(results);
        if (identity != null) receipt.putAll(identity);
        try { finishBrowserOwner(); assertImeUnchanged(); receipt.putBoolean("physical_cleanup_complete", true); }
        catch (Throwable failure) { rejectBrowser(failure); receipt.putBoolean("physical_cleanup_complete", false); }
        receipt.putAll(browserEvidence());
        boolean complete = identity != null && !poisoned && launchFailure == null && browserPreview.snapshot().complete;
        receipt.putBoolean("physical_launch_contract_complete", complete);
        receipt.putBoolean("physical_ime_selection_unchanged", complete);
        if (!complete) { receipt.putString("qa_phase", singleOwnerFailurePhase()); sendStatus(-1, receipt); }
        receipt.putAll(browserEvidence()); // live ledger immediately before terminal; late negatives still invalidate
        super.finish(complete && browserPreview.snapshot().complete ? resultCode : Activity.RESULT_CANCELED, receipt);
    }

    private void resumeThemeGeneration(Activity activity) {
        try {
            // New mode must consult the ledger before the legacy primary/finishing early return.
            // Old/unowned/after-cleanup resumes are negative events, including after EOF snapshots.
            recreation.resumed(activity);
            requireThemeIdentity(activity);
            ControlPhysicalContract.require(activity == primary && !activity.isFinishing() && !activity.isDestroyed(),
                    "Resume requires the live primary generation");
            verifyWindow(activity);
            resumed = activity;
            lifecycle("resume_exit", activity);
        } catch (Throwable failure) {
            rejectThemeGeneration(failure);
            activity.setVisible(false);
            closeThemeTask(activity);
        }
    }

    /** The sole new-mode cleanup action; task identity alone never authorizes an unknown object. */
    private void closeThemeTask(Activity activity) {
        requireMain();
        boolean identityRead = false;
        try {
            Intent intent = activity.getIntent();
            ComponentName component = intent == null ? null : intent.getComponent();
            boolean exactComponent = component != null
                    && ControlQaContract.APP_PACKAGE.equals(component.getPackageName())
                    && ControlQaContract.ACTIVITY.equals(component.getClassName())
                    && ControlQaContract.APP_PACKAGE.equals(activity.getPackageName());
            int taskId = activity.getTaskId();
            boolean root = activity.isTaskRoot();
            boolean freshTask = disposableTasks.contains(taskId) && !initialTasks.contains(taskId);
            String className = exactComponent ? activity.getClass().getName() : null;
            String nonce = intent == null ? null : intent.getStringExtra(NONCE);
            identityRead = true;
            boolean authorized = recreation.requestTaskClose(activity, taskId, root, freshTask,
                    className, nonce, activity::finishAndRemoveTask);
            if (!authorized) rejectThemeGeneration(new IllegalStateException("Unowned cleanup withheld; debt retained"));
        } catch (Throwable failure) {
            // A dispatch exception leaves its marked request intact (unknown outcome, no retry).
            // Identity-read failures also cannot authorize cleanup.
            if (!identityRead) recreation.denyCleanup(activity);
            rejectThemeGeneration(failure);
        }
    }

    private void finishThemeActivities() {
        armed = false;
        ControlPhysicalUi.main(this, () -> {
            recreation.beginCleanup(); // irrevocable; pending ticket is retained as failure evidence
            resumed = null;
            for (Activity activity : owned) {
                if (!activity.isDestroyed()) closeThemeTask(activity);
            }
            return null;
        });
        ControlPhysicalUi.await(this, "owned Activity destruction",
                () -> owned.stream().allMatch(Activity::isDestroyed));
        ControlPhysicalContract.require(recreation.snapshot().unownedCleanupDebt == 0,
                "Unowned cleanup debt remains; unknown Activity/task was not finished");
    }

    private void finishThemeRun(int resultCode, Bundle results) {
        if (finished) return;
        finished = true;
        Bundle receipt = results == null ? new Bundle() : new Bundle(results);
        if (identity != null) receipt.putAll(identity);
        try {
            finishThemeActivities();
            assertImeUnchanged();
            receipt.putBoolean("physical_cleanup_complete", true);
            receipt.putBoolean("physical_ime_selection_unchanged", true);
        } catch (Throwable failure) {
            rejectThemeGeneration(failure);
            receipt.putBoolean("physical_cleanup_complete", false);
            receipt.putString("physical_cleanup_failure_class", failure.getClass().getName());
            resultCode = Activity.RESULT_CANCELED;
        }
        final int requestedResult = resultCode;
        // Read the live ledger after cleanup. Keep AndroidJUnitRunner.finish on its caller
        // thread: its own Activity-finisher may synchronize with main. Late callbacks remain
        // fail-closed and publish negative status/addResults even after this cleanup snapshot.
        boolean complete = ControlPhysicalUi.main(this, () -> {
            receipt.putAll(recreationEvidence());
            receipt.putInt("physical_owned_activities", owned.size());
            receipt.putInt("physical_owned_task_id", primaryTaskId);
            receipt.putInt("physical_rejected_creations", rejectedCreations);
            boolean valid = identity != null && !poisoned && launchFailure == null
                    && rejectedCreations == 0 && receipt.getBoolean("physical_cleanup_complete")
                    && receipt.getBoolean("physical_recreation_complete");
            receipt.putBoolean("physical_launch_contract_complete", valid);
            if (!valid) {
                receipt.putString("shortMsg", "Major UI recreation contract failed");
                receipt.putString("qa_phase", "physical_theme_recreation_failed");
                sendStatus(-1, receipt);
            }
            return valid;
        });
        // Re-read the synchronized ledger rather than accepting an earlier successful snapshot.
        receipt.putAll(recreationEvidence());
        complete = complete && !poisoned && receipt.getBoolean("physical_recreation_complete");
        receipt.putBoolean("physical_launch_contract_complete", complete);
        super.finish(complete ? requestedResult : Activity.RESULT_CANCELED, receipt);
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
        private String windowVersion = VERSION; // Legacy and major UI retain v3; only perf constructor overrides.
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
        /** Legacy parse(raw) stays closed to the extra tuple for IME/perf/self-test callers. */
        static FloatingReference parseVerifiedMajorUi(String raw,
                ControlMajorUiFloatingGuard.VerifiedSelection verified) throws Exception {
            check(verified != null, "Verified major UI selection required");
            try { return parse(raw); }
            catch (IllegalArgumentException legacyFailure) {
                check(raw != null && raw.length() <= 4096, "Floating reference bound");
                JSONObject object = new JSONObject(raw);
                java.util.Map<String, Object> values = new java.util.HashMap<>();
                java.util.Iterator<String> keys = object.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    values.put(key, object.get(key)); // preserve original types; no optInt/coercion
                }
                return new FloatingReference(ControlMajorUiFloatingGuard.additionalReference(verified, values));
            }
        }
        private FloatingReference(ControlMajorUiFloatingGuard.Reference reference) {
            nonce = reference.nonce; referenceSha = reference.referenceSha;
            widthPx = reference.widthPx; heightPx = reference.heightPx;
            densityDpi = reference.densityDpi; rotation = reference.rotation;
            // No origin/scale qualification is inferred. Fresh reference + current Window checks remain required.
        }
        /** Full perf verification precedes this call; never fall back to the major UI parser. */
        static FloatingReference parseVerifiedPerf(String raw,
                ControlPerfFloatingGuard.VerifiedSelection verified) throws Exception {
            check(verified != null, "Verified whole perf selection required");
            try { return parse(raw); }
            catch (IllegalArgumentException legacyFailure) {
                check(raw != null && raw.length() <= 4096, "Floating reference bound");
                JSONObject object = new JSONObject(raw);
                java.util.Map<String, Object> values = new java.util.HashMap<>();
                java.util.Iterator<String> keys = object.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    values.put(key, object.get(key)); // preserve strict original JSON value types
                }
                return new FloatingReference(ControlPerfFloatingGuard.additionalReference(verified, values));
            }
        }
        private FloatingReference(ControlPerfFloatingGuard.Reference reference) {
            nonce = reference.nonce; referenceSha = reference.referenceSha;
            widthPx = reference.widthPx; heightPx = reference.heightPx;
            densityDpi = reference.densityDpi; rotation = reference.rotation;
            windowVersion = reference.version;
            // Policy admission only; current Window/display/mode checks and independent scale proof remain required.
        }
        static FloatingReference parseVerifiedCloudflare(String raw, Bundle verified) throws Exception {
            check(raw != null && raw.length() <= 4096, "CF_FLOATING_BOUND");
            JSONObject object = new JSONObject(raw);
            java.util.Map<String,Object> values = new java.util.HashMap<>();
            java.util.Iterator<String> keys = object.keys();
            while (keys.hasNext()) { String key=keys.next(); values.put(key,object.get(key)); }
            return new FloatingReference(ControlCloudflareGuard.reference(verified.getString("qa_mode"),
                    verified.getString("qa_contract"), verified.getString("qa_selection"),
                    verified.getString(ControlPhysicalContract.GEOMETRY), values));
        }
        static FloatingReference parseVerifiedBrowser(String raw, Bundle verified) throws Exception {
            check(raw != null && raw.length() <= 4096, "Floating reference bound");
            JSONObject object = new JSONObject(raw);
            java.util.Map<String,Object> values = new java.util.HashMap<>();
            java.util.Iterator<String> keys = object.keys();
            while (keys.hasNext()) { String key = keys.next(); values.put(key,object.get(key)); }
            return new FloatingReference(ControlBrowserPreviewGuard.reference(verified.getString("qa_mode"),
                    verified.getString("qa_contract"), verified.getString("qa_selection"),
                    verified.getString(ControlPhysicalContract.GEOMETRY), values));
        }
        private FloatingReference(ControlBrowserPreviewGuard.Reference reference) {
            nonce=reference.nonce; referenceSha=reference.sha; widthPx=reference.width; heightPx=reference.height;
            densityDpi=reference.density; rotation=reference.rotation;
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
