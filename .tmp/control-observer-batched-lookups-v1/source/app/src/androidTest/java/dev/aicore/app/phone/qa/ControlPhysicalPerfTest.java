package dev.aicore.app.phone.qa;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.util.Base64;
import android.view.Display;
import android.view.Choreographer;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.zip.GZIPOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Actual retained app UI, public actions and raw metrics. This test issues no performance verdict. */
@RunWith(AndroidJUnit4.class)
public final class ControlPhysicalPerfTest {
    private static final String VERSION = "control-physical-workload-v3";
    private static final int CYCLES = ControlPhysicalContract.PerfMode.CYCLES;
    private static final long SAMPLE_MS = 5_000;
    // Individual UI synchronization only, never an overall instrumentation watchdog.
    private static final long CONDITION_MS = 15_000;
    private static final String ID = "rc_tunnel_chatgpt_id", KEY = "rc_tunnel_chatgpt_key";
    private static final String APPLY = "rc_settings_apply", UNDO = "rc_settings_undo";
    private static final String SYNTHETIC_ID = "tunnel_control_qa_synthetic";
    private static final String SYNTHETIC_KEY = "control-qa-synthetic-not-a-credential";
    private static final String[] THEMES = {"native_theme_system", "native_theme_light", "native_theme_dark"};
    private static final String[] FILES = {"records.jsonl", "summary.json", "workload.json", "home.png", "settings.png"};
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<JSONObject> environment = new ArrayList<>(); // accessed only on main
    private final List<JSONObject> pictures = new ArrayList<>(); // instrumentation thread
    private final List<JSONObject> failures = new ArrayList<>();
    private ControlPhysicalRunner runner;
    private ControlPhysicalContract.PerfMode mode;
    private ControlPerfMetrics metrics;
    private Activity activity;
    private View decor;
    private long activeRun;
    private int navigationCycles, editCycles, themeCycles, idleSamples;
    private boolean idleCompleted, environmentOverflow, displayRegistered, thermalRegistered;
    private DisplayManager displays;
    private PowerManager power;
    private String stage = "initialize";
    private String intendedGeometry;
    private int[] intended;
    private JSONObject geometryAdmission;
    private String admittedGeometry;
    private boolean functionalWorkComplete;
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { if (id == Display.DEFAULT_DISPLAY) sampleEnvironment("display_added"); }
        @Override public void onDisplayRemoved(int id) { if (id == Display.DEFAULT_DISPLAY) sampleEnvironment("display_removed"); }
        @Override public void onDisplayChanged(int id) { if (id == Display.DEFAULT_DISPLAY) sampleEnvironment("display_changed"); }
    };
    private final PowerManager.OnThermalStatusChangedListener thermalListener = status -> sampleEnvironment("thermal_changed");

    @Test public void fixedModesRejectFiltersAndKeepSnapshotAccounting() {
        ControlPhysicalContract.PerfMode full = ControlPhysicalContract.PerfMode.FULL;
        ControlPhysicalContract.PerfMode active = ControlPhysicalContract.PerfMode.ACTIVE;
        check(ControlPhysicalContract.PerfMode.values().length == 2, "Only the two documented perf presets are admitted");
        check(ControlPhysicalContract.PerfMode.fromArgument("perf-record") == full
                && ControlPhysicalContract.PerfMode.fromArgument("perf-active") == active, "Exact preset admission");
        for (String rejected : new String[] {null, "", "ime-smoke", "perf", "PERF-ACTIVE", "perf-active ",
                "perf-idle", "perf-active:20", "perf-record#navigation"})
            check(ControlPhysicalContract.PerfMode.fromArgument(rejected) == null, "Unexpected preset alias/filter");
        check(CYCLES == 100 && full.includesIdle() && full.idleDurationMs == 600_000
                && !active.includesIdle() && active.idleDurationMs == 0, "Fixed preset workload changed");
        check(active.expectedSnapshots(0) == 301 && full.expectedSnapshots(0) == 302
                && full.expectedSnapshots(120) == 422, "Active/full snapshot accounting changed");
        for (ControlPhysicalContract.PerfMode selected : ControlPhysicalContract.PerfMode.values()) {
            boolean rejected = false;
            try { selected.expectedSnapshots(-1); } catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, "Negative sample counts admitted");
        }
        boolean rejected = false;
        try { active.expectedSnapshots(1); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "Active mode must reject any idle samples");
        check(Arrays.equals(ControlPhysicalContract.geometry("1220x2712@0"), new int[] {1220, 2712, 0}),
                "Explicit geometry parse");
        for (String invalid : new String[] {null, "", "0x2712@0", "1220x2712@4", "1220x2712", " 1220x2712@0"}) {
            boolean refused = false;
            try { ControlPhysicalContract.geometry(invalid); } catch (IllegalStateException expected) { refused = true; }
            check(refused, "Invalid intended geometry admitted");
        }
    }

    @Test public void retainedPhysicalAppWorkloadV3() throws Exception {
        check(InstrumentationRegistry.getInstrumentation() instanceof ControlPhysicalRunner, "Physical runner required");
        runner = (ControlPhysicalRunner) InstrumentationRegistry.getInstrumentation();
        mode = ControlPhysicalContract.PerfMode.fromArgument(InstrumentationRegistry.getArguments().getString("controlqa_mode"));
        check(mode != null, "Exact fixed performance mode required");
        intendedGeometry = InstrumentationRegistry.getArguments().getString(ControlPhysicalContract.GEOMETRY);
        intended = ControlPhysicalContract.geometry(intendedGeometry);
        Throwable failed = null;
        boolean recorderClosed = false, tasksClosed = false;
        try {
            metrics = ControlPerfMetrics.open(runner.getTargetContext());
            runner.installPerfMetrics(metrics);
            runner.phase("perf_output_created", bundle("perf_directory", metrics.outputDirectory().getAbsolutePath()));
            main(() -> {
                displays = runner.getTargetContext().getSystemService(DisplayManager.class);
                power = runner.getTargetContext().getSystemService(PowerManager.class);
                check(displays != null && power != null, "Environment services unavailable");
                displays.registerDisplayListener(displayListener, mainHandler); displayRegistered = true;
                power.addThermalStatusListener(runner.getTargetContext().getMainExecutor(), thermalListener);
                thermalRegistered = true;
                sampleEnvironment("before_launch");
                return null;
            });
            begin("instrumentation-launch"); // process already exists; includes Activity construction, not process startup
            activity = runner.launch();
            await("focused Home", () -> runner.readyActivity() == activity && home());
            main(() -> { decor = activity.getWindow().getDecorView(); owned(); return null; });
            marker("home.logical_ready");
            end();
            sample("launch_ready");

            // Observe before these existing, real setup draws; never force an extra render to satisfy the gate.
            awaitIntendedGeometry(() -> {
                begin("fixture-admission");
                click("rc_settings_title", "admit.settings", this::emptySettings);
                main(() -> { check(emptySettings(), "Requires unused empty ChatGPT fields and no draft"); return null; });
                end();
                picture("settings.png");
                begin("fixture-return");
                click("rc_back_to_control", "admit.home", this::home);
                end();
                picture("home.png");
                return null;
            });

            begin("navigation-100");
            metrics.snapshot(activeRun, "home.cycle.000");
            for (int i = 1; i <= CYCLES; i++) {
                click("rc_settings_title", "nav.settings." + i, this::emptySettings);
                click("rc_back_to_control", "nav.home." + i, this::home);
                // Fixed settling policy, not a presentation/animation completion claim.
                SystemClock.sleep(250);
                assertHome();
                sample("navigation_" + i);
                metrics.snapshot(activeRun, "home.cycle." + i);
                navigationCycles = i;
            }
            end();

            begin("settings-setup");
            click("rc_settings_title", "settings.open", this::emptySettings);
            end();
            begin("settings-edit-100");
            for (int i = 1; i <= CYCLES; i++) {
                setText(ID, SYNTHETIC_ID, "edit.id." + i);
                setText(KEY, SYNTHETIC_KEY, "edit.key." + i);
                main(() -> { owned(); check(enabled(find(APPLY, false)) && enabled(find(UNDO, false)),
                        "Synthetic settings draft was not actionable"); return null; });
                click(UNDO, "edit.undo." + i, this::emptySettings);
                SystemClock.sleep(250);
                sample("edit_" + i);
                metrics.snapshot(activeRun, "settings.cycle." + i);
                editCycles = i;
            }
            end();

            String initialTheme = main(this::selectedTheme);
            String alternative = initialTheme.equals(THEMES[2]) ? THEMES[1] : THEMES[2];
            begin("theme-draft-100");
            for (int i = 1; i <= CYCLES; i++) {
                click(alternative, "theme.select." + i,
                        () -> selected(alternative) && enabled(find(APPLY, false)));
                click(UNDO, "theme.undo." + i,
                        () -> selected(initialTheme) && emptySettings());
                SystemClock.sleep(250);
                sample("theme_" + i);
                metrics.snapshot(activeRun, "theme.cycle." + i);
                themeCycles = i;
            }
            end();
            begin("return-home");
            click("rc_back_to_control", "finish.home", this::home);
            end();

            if (mode.includesIdle()) {
                begin("idle-no-session-ui-10min");
                long started = SystemClock.uptimeMillis();
                metrics.snapshot(activeRun, "idle.0");
                while (SystemClock.uptimeMillis() - started < mode.idleDurationMs) {
                    // Workload duration/cadence only. No wake lock, keep-screen-on flag or policy repair.
                    SystemClock.sleep(Math.max(0, Math.min(SAMPLE_MS, mode.idleDurationMs - (SystemClock.uptimeMillis() - started))));
                    assertHome();
                    runner.assertImeUnchanged();
                    sample("idle_" + (++idleSamples));
                    metrics.snapshot(activeRun, "idle." + idleSamples);
                }
                idleCompleted = true;
                marker("idle.logical_complete");
                end();
            }
            check(navigationCycles == CYCLES && editCycles == CYCLES && themeCycles == CYCLES,
                    "Incomplete workload counts");
            check(!environmentOverflow, "Environment metadata buffer overflow");
            runner.assertImeUnchanged();
            functionalWorkComplete = true;
        } catch (Throwable failure) {
            failed = failure; failure(stage, failure);
            try { runner.phase("perf_failure_owned_state", main(runner::ownLifecycleDiagnostics)); }
            catch (Throwable diagnostic) { failed.addSuppressed(diagnostic); failure("failure_diagnostic", diagnostic); }
        } finally {
            if (metrics != null) {
                if (activeRun != 0) try { marker("workload.failed"); end(); }
                catch (Throwable error) { failed = merge(failed, "end_after_failure", error); }
                try {
                    main(() -> {
                        if (thermalRegistered) power.removeThermalStatusListener(thermalListener);
                        if (displayRegistered) displays.unregisterDisplayListener(displayListener);
                        thermalRegistered = displayRegistered = false;
                        sampleEnvironment("before_cleanup");
                        return null;
                    });
                } catch (Throwable error) { failed = merge(failed, "environment_close", error); }
                try { runner.finishOwnedActivities(); tasksClosed = true; }
                catch (Throwable error) { failed = merge(failed, "task_cleanup", error); }
                try { main(() -> { runner.releasePerfMetrics(); return null; }); }
                catch (Throwable error) { failed = merge(failed, "listener_release", error); }
                try { metrics.close(); recorderClosed = true; }
                catch (Throwable error) { failed = merge(failed, "recorder_close", error); }
                if (recorderClosed && failed == null) try { validateCaptureCounts(); }
                catch (Throwable error) { failed = merge(failed, "capture_counts", error); }
                // The test has one intentional live Activity reference. This is not retired-owner leak proof.
                activity = null; decor = null;
                try { writeProof(failed == null, recorderClosed, tasksClosed); }
                catch (Throwable error) { failed = merge(failed, "proof_write", error); }
                // Export complete OR partial data after all measured intervals and worker draining.
                for (String name : FILES) try {
                    File file = new File(metrics.outputDirectory(), name);
                    if (file.exists()) export(file);
                    else runner.phase("perf_file_absent", bundle("perf_file", name));
                } catch (Throwable error) { failed = merge(failed, "export_" + name, error); }
                Bundle result = bundle("perf_workload_version", VERSION);
                result.putString("perf_mode", mode.argument);
                result.putString("perf_idle_status", idleStatus());
                result.putBoolean("perf_workload_complete", failed == null);
                result.putBoolean("perf_functional_work_complete", functionalWorkComplete);
                result.putString("perf_intended_geometry", intendedGeometry);
                result.putBoolean("perf_recorder_closed", recorderClosed);
                result.putBoolean("perf_tasks_closed", tasksClosed);
                result.putBoolean("physical_performance_acceptance", false);
                result.putString("perf_failures_json", new JSONArray(failures).toString());
                runner.phase("perf_capture_finished", result);
            }
        }
        if (failed instanceof Error) throw (Error) failed;
        if (failed instanceof Exception) throw (Exception) failed;
        if (failed != null) throw new AssertionError(failed);
    }

    private void begin(String label) { stage = label; activeRun = metrics.begin(label); }
    private void end() { metrics.end(activeRun); activeRun = 0; }
    private void marker(String label) { check(metrics.event(activeRun, label), "Recorder marker lost"); }
    private void assertHome() { main(() -> { owned(); check(home(), "Home/no-session UI changed"); return null; }); }
    private void sample(String reason) { main(() -> { owned(); sampleEnvironment(reason); return null; }); }

    /** No polling/forced invalidation is called a presented frame: fence a real app draw and public state. */
    private void action(String label, Runnable input, BooleanSupplier expected) throws Exception {
        CountDownLatch drawn = new CountDownLatch(1);
        AtomicReference<Throwable> failed = new AtomicReference<>();
        AtomicBoolean posted = new AtomicBoolean(), armed = new AtomicBoolean();
        ViewTreeObserver.OnDrawListener listener = () -> {
            if (!armed.get() || drawn.getCount() == 0 || !posted.compareAndSet(false, true)) return;
            mainHandler.post(() -> {
                posted.set(false);
                if (!armed.get() || drawn.getCount() == 0) return;
                try {
                    owned();
                    if (expected.getAsBoolean()) { marker(label + ".draw_state"); drawn.countDown(); }
                } catch (Throwable error) { failed.set(error); drawn.countDown(); }
            });
        };
        try {
            main(() -> {
                owned();
                decor.getViewTreeObserver().addOnDrawListener(listener);
                marker(label + ".action");
                armed.set(true);
                input.run(); // own focus is rechecked immediately before each action below
                return null;
            });
            check(drawn.await(CONDITION_MS, TimeUnit.MILLISECONDS), "No real app draw/state for " + label);
            if (failed.get() != null) throw new AssertionError("Draw/state failed: " + label, failed.get());
        } finally {
            main(() -> { armed.set(false); decor.getViewTreeObserver().removeOnDrawListener(listener); return null; });
        }
    }

    private void click(String resource, String label, BooleanSupplier expected) throws Exception {
        View target = reveal(resource, false);
        action(label, () -> {
            ownedView(target); check(enabled(target), "Action disabled: " + resource);
            check(target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null), "Action rejected: " + resource);
        }, expected);
    }

    private void setText(String resource, String value, String label) throws Exception {
        EditText target = (EditText) reveal(resource, true);
        action(label, () -> {
            ownedView(target); check(enabled(target), "Editor disabled");
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
            check(target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args), "Local set-text rejected");
        }, () -> value.contentEquals(target.getText())); // synthetic equality only; never exported
    }

    private View reveal(String resource, boolean editor) {
        AtomicReference<View> result = new AtomicReference<>();
        await("semantic control " + resource, () -> { owned(); result.set(find(resource, editor)); return result.get() != null; });
        View view = result.get();
        main(() -> { ownedView(view); view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true); return null; });
        await("visible control " + resource, () -> {
            ownedView(view);
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node == null) return false;
            try { return node.isVisibleToUser() && view.getGlobalVisibleRect(new Rect()); }
            finally { node.recycle(); }
        });
        return view;
    }

    private boolean home() {
        SemanticSnapshot snapshot = new SemanticSnapshot();
        return snapshot.find("rc_settings_title", false) != null && snapshot.find("rc_home_start", false) != null;
    }
    private boolean emptySettings() {
        SemanticSnapshot snapshot = new SemanticSnapshot();
        View id = snapshot.find(ID, true), key = snapshot.find(KEY, true), apply = snapshot.find(APPLY, false);
        return id != null && key != null && apply != null && enabled(id) && enabled(key)
                && ((EditText) id).length() == 0 && ((EditText) key).length() == 0 && !enabled(apply)
                && snapshot.find(UNDO, false) == null;
    }
    private String selectedTheme() {
        SemanticSnapshot snapshot = new SemanticSnapshot();
        String selected = null;
        for (String label : THEMES) {
            View view = snapshot.find(label, false);
            if (view == null) continue;
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            check(node != null, "Missing theme semantics");
            boolean current;
            try { current = node.isSelected(); } finally { node.recycle(); }
            if (current) { check(selected == null, "Ambiguous theme selection"); selected = label; }
        }
        check(selected != null, "No selected theme semantics");
        return selected;
    }
    private boolean selected(String label) {
        View view = find(label, false);
        if (view == null) return false;
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        check(node != null, "Missing theme semantics");
        try { return node.isSelected(); } finally { node.recycle(); }
    }
    private View find(String resource, boolean editor) {
        int id = activity.getResources().getIdentifier(resource, "string", ControlQaContract.APP_PACKAGE);
        check(id != 0, "Actual app resource missing: " + resource);
        String label = activity.getString(id);
        List<View> matches = new ArrayList<>();
        findIn(activity.getWindow().getDecorView(), label, editor, matches);
        check(matches.size() <= 1, "Ambiguous semantic control: " + resource);
        return matches.isEmpty() ? null : matches.get(0);
    }
    private void findIn(View view, String label, boolean editor, List<View> matches) {
        if (!view.isAttachedToWindow() || !view.isShown()) return;
        // An impossible View type cannot match, but its children still must be searched.
        if (editor == (view instanceof EditText)) {
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node != null) try {
                if (editor ? view instanceof EditText && same(label, node.getHintText())
                        : !(view instanceof EditText) && (node.isClickable() || view.isClickable())
                        && (same(label, node.getText()) || same(label, node.getContentDescription()))) matches.add(view);
            } finally { node.recycle(); }
        }
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++)
            findIn(((ViewGroup) view).getChildAt(i), label, editor, matches);
    }
    /** One read-only main-turn predicate only; never retained across an action, draw or poll. */
    private final class SemanticSnapshot {
        private List<SemanticNode> nodes;

        View find(String resource, boolean editor) {
            // Resolve and validate only the query actually reached by the original predicate.
            int id = activity.getResources().getIdentifier(resource, "string", ControlQaContract.APP_PACKAGE);
            check(id != 0, "Actual app resource missing: " + resource);
            String label = activity.getString(id);
            if (nodes == null) {
                nodes = new ArrayList<>();
                collect(activity.getWindow().getDecorView());
            }
            View found = null;
            for (SemanticNode node : nodes) {
                if (editor ? node.view instanceof EditText && same(label, node.hint)
                        : !(node.view instanceof EditText) && node.clickable
                        && (same(label, node.text) || same(label, node.description))) {
                    check(found == null, "Ambiguous semantic control: " + resource);
                    found = node.view;
                }
            }
            return found;
        }

        private void collect(View view) {
            if (!view.isAttachedToWindow() || !view.isShown()) return;
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node != null) try { nodes.add(new SemanticNode(view, node)); }
            finally { node.recycle(); }
            // Null semantics do not hide descendants; no visible-rect or clickability pruning.
            if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++)
                collect(((ViewGroup) view).getChildAt(i));
        }
    }

    private static final class SemanticNode {
        final View view;
        final String hint, text, description;
        final boolean clickable;
        SemanticNode(View view, AccessibilityNodeInfo node) {
            this.view = view;
            boolean editor = view instanceof EditText;
            hint = editor ? copy(node.getHintText()) : null;
            clickable = !editor && (node.isClickable() || view.isClickable());
            text = clickable ? copy(node.getText()) : null;
            description = clickable ? copy(node.getContentDescription()) : null;
        }
        private static String copy(CharSequence value) { return value == null ? null : value.toString(); }
    }

    private void owned() {
        check(activity != null && runner.readyActivity() == activity, "Owned Activity lost focus/lifecycle");
        runner.assertOnlyBaseWindow(activity);
        check(activity.getWindow().getDecorView() == decor, "Retained Window/decor changed");
        WindowInsets insets = decor.getRootWindowInsets();
        check(insets != null && !insets.isVisible(WindowInsets.Type.ime()), "Perf v1 requires IME hidden; it never hides another input owner");
        if (admittedGeometry != null) check(admittedGeometry.equals(geometryKey()), "Admitted geometry changed");
    }

    /** Main only. Includes insets/configuration, not transient content/layout work within the fixed Window. */
    private String geometryKey() {
        WindowInsets insets = decor.getRootWindowInsets();
        Rect bounds = activity.getWindowManager().getCurrentWindowMetrics().getBounds();
        android.content.res.Configuration c = activity.getResources().getConfiguration();
        Display display = activity.getDisplay();
        if (display == null || insets == null) return null;
        android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        return bounds.toShortString() + ":" + decor.getWidth() + "x" + decor.getHeight()
                + ":" + display.getRotation() + ":" + display.getMode().getModeId() + ":" + display.getRefreshRate()
                + ":" + bars.toString() + ":" + c.densityDpi + ":" + c.fontScale + ":" + c.uiMode
                + ":" + c.orientation + ":" + c.getLocales().toLanguageTags() + ":" + decor.getLayoutDirection();
    }

    /** Observe an actual draw at the declared size, then two distinct frame opportunities with no pending layout.
     * No forced invalidate, sleep, rotation change, focus repair or presentation claim. */
    private void awaitIntendedGeometry(Callable<Void> fixtureSetup) throws Exception {
        CountDownLatch settled = new CountDownLatch(1);
        AtomicReference<Throwable> failed = new AtomicReference<>();
        final class Gate implements Choreographer.FrameCallback, ViewTreeObserver.OnDrawListener {
            boolean live = true;
            String drawnKey, previousKey;
            long drawNs, previousFrameNs, firstFrameNs;
            int stableFrames;
            @Override public void onDraw() { drawnKey = geometryKey(); drawNs = System.nanoTime(); }
            @Override public void doFrame(long frameNs) {
                if (!live) return;
                try {
                    owned();
                    Rect bounds = activity.getWindowManager().getCurrentWindowMetrics().getBounds();
                    String key = geometryKey();
                    boolean target = bounds.width() == intended[0] && bounds.height() == intended[1]
                            && decor.getWidth() == intended[0] && decor.getHeight() == intended[1]
                            && activity.getDisplay().getRotation() == intended[2]
                            && !decor.isLayoutRequested() && key != null && key.equals(drawnKey);
                    if (!target || !key.equals(previousKey)) { stableFrames = 0; firstFrameNs = frameNs; }
                    if (target && stableFrames == 0) firstFrameNs = frameNs;
                    if (target && frameNs > previousFrameNs && ++stableFrames >= 2) {
                        admittedGeometry = key;
                        sampleEnvironment("geometry_admitted");
                        geometryAdmission = json("complete", true, "intended", intendedGeometry,
                                "admitted_ns", System.nanoTime(), "draw_ns", drawNs,
                                "first_frame_ns", firstFrameNs, "last_frame_ns", frameNs,
                                "stable_frame_opportunities", stableFrames, "presentation_proof", false);
                        live = false; settled.countDown(); return;
                    }
                    previousKey = key; previousFrameNs = frameNs;
                    Choreographer.getInstance().postFrameCallback(this);
                } catch (Throwable error) { failed.set(error); live = false; settled.countDown(); }
            }
        }
        Gate gate = new Gate();
        try {
            main(() -> {
                owned(); decor.getViewTreeObserver().addOnDrawListener(gate);
                Choreographer.getInstance().postFrameCallback(gate); return null;
            });
            fixtureSetup.call();
            check(settled.await(CONDITION_MS, TimeUnit.MILLISECONDS), "Declared geometry did not settle after actual draw");
            if (failed.get() != null) throw new AssertionError("Geometry admission failed", failed.get());
            main(() -> { owned(); check(admittedGeometry != null, "Missing geometry admission"); return null; });
        } finally {
            main(() -> {
                gate.live = false; Choreographer.getInstance().removeFrameCallback(gate);
                decor.getViewTreeObserver().removeOnDrawListener(gate); return null;
            });
        }
    }
    private void ownedView(View view) {
        owned();
        check(view != null && view.getRootView() == decor && view.isAttachedToWindow() && view.isShown()
                && view.hasWindowFocus(), "Control lost owned focused Window");
    }
    private static boolean enabled(View view) {
        if (view == null) return false;
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        if (node == null) return false;
        try { return node.isEnabled(); } finally { node.recycle(); }
    }
    private static boolean same(String label, CharSequence value) { return value != null && label.contentEquals(value); }
    private void await(String label, BooleanSupplier condition) {
        long start = SystemClock.uptimeMillis();
        do {
            if (main(condition::getAsBoolean)) return;
            SystemClock.sleep(20);
        } while (SystemClock.uptimeMillis() - start < CONDITION_MS);
        throw new AssertionError("Condition not established: " + label);
    }
    private <T> T main(Supplier<T> operation) {
        if (Looper.myLooper() == Looper.getMainLooper()) return operation.get();
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failed = new AtomicReference<>();
        runner.runOnMainSync(() -> { try { result.set(operation.get()); } catch (Throwable error) { failed.set(error); } });
        if (failed.get() != null) throw new AssertionError("Own main-thread operation failed", failed.get());
        return result.get();
    }

    private void sampleEnvironment(String reason) {
        if (environment.size() == 4096) { environmentOverflow = true; return; }
        JSONObject row = json("reason", reason, "at_ns", System.nanoTime(), "elapsed_ns", SystemClock.elapsedRealtimeNanos(),
                "thermal_status", power.getCurrentThermalStatus(), "power_save", power.isPowerSaveMode(),
                "interactive", power.isInteractive());
        Display display = displays.getDisplay(Display.DEFAULT_DISPLAY);
        if (display != null) {
            Display.Mode mode = display.getMode();
            put(row, "display_id", display.getDisplayId(), "display_valid", display.isValid(), "display_state", display.getState(),
                    "rotation", display.getRotation(),
                    "mode_id", mode.getModeId(), "mode_width", mode.getPhysicalWidth(), "mode_height", mode.getPhysicalHeight(),
                    "mode_hz", mode.getRefreshRate(), "reported_hz", display.getRefreshRate());
        }
        if (activity != null) {
            View view = activity.getWindow().peekDecorView();
            Rect bounds = activity.getWindowManager().getCurrentWindowMetrics().getBounds();
            android.content.res.Configuration config = activity.getResources().getConfiguration();
            put(row, "focused", activity.hasWindowFocus(), "destroyed", activity.isDestroyed(),
                    "multi_window", activity.isInMultiWindowMode(), "picture_in_picture", activity.isInPictureInPictureMode(),
                    "window_bounds", new JSONArray(Arrays.asList(bounds.left, bounds.top, bounds.right, bounds.bottom)),
                    "density_dpi", config.densityDpi, "font_scale", config.fontScale, "ui_mode", config.uiMode,
                    "orientation", config.orientation, "locales", config.getLocales().toLanguageTags());
            if (view != null) {
                put(row, "decor_width", view.getWidth(), "decor_height", view.getHeight(), "layout_direction", view.getLayoutDirection());
                WindowInsets insets = view.getRootWindowInsets();
                if (insets != null) {
                    android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    put(row, "ime_visible", insets.isVisible(WindowInsets.Type.ime()), "system_insets",
                            new JSONArray(Arrays.asList(bars.left, bars.top, bars.right, bars.bottom)));
                }
            }
        }
        environment.add(row);
    }

    /** Optional visual evidence of this app Window only, no screen capture or measured interval. */
    private void picture(String name) {
        check(activeRun == 0, "PixelCopy must be outside measured intervals");
        Bitmap bitmap = null;
        try {
            check(name.equals("home.png") || name.equals("settings.png"), "Fixed image filename required");
            int[] size = main(() -> { owned(); return new int[] {decor.getWidth(), decor.getHeight()}; });
            check(size[0] > 0 && size[1] > 0 && (long) size[0] * size[1] <= 8_000_000, "Window bitmap bound");
            bitmap = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888);
            Bitmap destination = bitmap;
            CountDownLatch copied = new CountDownLatch(1);
            int[] result = {-1};
            long requested = System.nanoTime();
            main(() -> {
                owned();
                PixelCopy.request(activity.getWindow(), destination, code -> { result[0] = code; copied.countDown(); }, mainHandler);
                return null;
            });
            // Drain the callback before recycling the Bitmap; no unsafe timeout/reuse while PixelCopy owns it.
            boolean interrupted = false;
            for (;;) try { copied.await(); break; } catch (InterruptedException e) { interrupted = true; }
            if (interrupted) Thread.currentThread().interrupt();
            check(result[0] == PixelCopy.SUCCESS, "Window PixelCopy failed with code " + result[0]);
            main(() -> { owned(); return null; });
            File file = new File(metrics.outputDirectory(), name);
            check(file.createNewFile(), "Exclusive image required");
            Os.chmod(file.getPath(), 0600);
            try (FileOutputStream out = new FileOutputStream(file)) {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out), "PNG encoding failed");
                out.getFD().sync();
            }
            pictures.add(json("file", name, "status", "copied", "requested_ns", requested, "completed_ns", System.nanoTime(),
                    "width", size[0], "height", size[1], "scope", "owned_app_window_only", "presentation_proof", false));
        } catch (Throwable error) {
            pictures.add(json("file", name, "status", "unavailable", "failure_class", error.getClass().getName()));
        } finally { if (bitmap != null) bitmap.recycle(); }
    }

    private void writeProof(boolean complete, boolean closed, boolean tasksClosed) throws Exception {
        JSONObject proof = json("format", VERSION, "data_kind", "android_capture", "workload_complete", complete,
                "functional_work_complete", functionalWorkComplete, "intended_geometry", intendedGeometry,
                "geometry_admission", geometryAdmission == null ? JSONObject.NULL : geometryAdmission,
                "mode", mode.argument, "idle_scheduled", mode.includesIdle(), "idle_status", idleStatus(),
                "recorder_closed", closed, "tasks_closed", tasksClosed, "physical_display_id", 0,
                "launch_scope", "instrumentation_activity_launch_existing_process", "input_scope", "owned_public_accessibility_actions",
                "theme_scope", "unapplied_draft_and_undo", "navigation_cycles", navigationCycles, "edit_cycles", editCycles,
                "theme_cycles", themeCycles, "idle_samples", idleSamples, "idle_completed", idleCompleted,
                "idle_requested_ms", mode.idleDurationMs, "expected_snapshots_on_completion", mode.expectedSnapshots(idleSamples),
                "environment_overflow", environmentOverflow,
                "environment", main(() -> new JSONArray(environment)), "pictures", new JSONArray(pictures), "failures", new JSONArray(failures),
                "presentation_proof", false, "cold_start_proof", false, "retired_owner_proof", false,
                "connected_idle_proof", false, "physical_performance_acceptance", false);
        Bundle args = InstrumentationRegistry.getArguments();
        for (String key : new String[] {"controlqa_app_sha256", "controlqa_test_sha256", "controlqa_source_revision", "controlqa_library_revision"})
            put(proof, key, args.getString(key)); // verified APK hashes, operator source labels
        File file = new File(metrics.outputDirectory(), "workload.json");
        check(file.createNewFile(), "Exclusive proof required");
        Os.chmod(file.getPath(), 0600);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write((proof.toString() + "\n").getBytes(StandardCharsets.UTF_8)); out.getFD().sync();
        }
    }

    private String idleStatus() {
        return !mode.includesIdle() ? "not_scheduled" : idleCompleted ? "completed" : "incomplete";
    }

    private void validateCaptureCounts() throws Exception {
        File file = new File(metrics.outputDirectory(), "summary.json");
        check(file.length() <= 1024 * 1024, "Unexpected summary size");
        JSONObject summary = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        check(summary.getBoolean("local_recorder_complete") && summary.getBoolean("frame_worker_joined")
                && summary.getBoolean("writer_joined") && summary.getInt("listeners_remaining") == 0,
                "Recorder did not complete/drain");
        JSONObject counts = summary.getJSONObject("counts");
        check(counts.getLong("windows_attached") == 1 && counts.getLong("windows_detached") == 1,
                "Expected exactly one retained Window attachment");
        check(idleCompleted == mode.includesIdle() && (!mode.includesIdle() || idleSamples > 0),
                "Idle completion does not match the admitted preset");
        check(counts.getLong("snapshots_completed") == mode.expectedSnapshots(idleSamples), "Snapshot count mismatch");
        JSONArray runs = summary.getJSONArray("runs");
        int idleRuns = 0;
        for (int i = 0; i < runs.length(); i++)
            if ("idle-no-session-ui-10min".equals(runs.getJSONObject(i).getString("label"))) idleRuns++;
        check(idleRuns == (mode.includesIdle() ? 1 : 0), "Unexpected/missing idle block for preset");
        for (String name : new String[] {"navigation-100", "settings-edit-100", "theme-draft-100"}) {
            JSONObject found = null;
            for (int i = 0; i < runs.length(); i++) if (name.equals(runs.getJSONObject(i).getString("label"))) {
                check(found == null, "Duplicate measured block"); found = runs.getJSONObject(i);
            }
            check(found != null && !found.isNull("end_ns")
                    && found.getJSONObject("counts").getLong("frames_written") >= CYCLES,
                    "Insufficient actual FrameMetrics samples for " + name);
        }
    }

    /** Bounded, post-measurement public status export; no external destination or broad file reader. */
    private void export(File file) throws Exception {
        check(Arrays.asList(FILES).contains(file.getName()) && file.getCanonicalFile().getParentFile().equals(metrics.outputDirectory()),
                "Only exact owned recorder files may be exported");
        android.system.StructStat stat = Os.lstat(file.getPath());
        check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == android.os.Process.myUid()
                && stat.st_size <= 64L * 1024 * 1024, "Export file identity/size mismatch");
        MessageDigest raw = MessageDigest.getInstance("SHA-256");
        long bytes = 0;
        byte[] buffer = new byte[16384];
        try (FileInputStream in = new FileInputStream(file)) {
            for (int n; (n = in.read(buffer)) != -1;) {
                raw.update(buffer, 0, n); bytes += n; check(bytes <= stat.st_size, "Export grew while hashing");
            }
        }
        check(bytes == stat.st_size, "Export size changed");
        String expected = hex(raw.digest());
        Bundle start = fileBundle(file);
        start.putLong("perf_raw_bytes", bytes); start.putString("perf_raw_sha256", expected);
        start.putString("perf_encoding", "gzip-base64-chunks-v1"); runner.phase("perf_file_begin", start);
        ChunkOutput chunks = new ChunkOutput(file);
        raw.reset();
        long copied = 0;
        try (FileInputStream in = new FileInputStream(file); GZIPOutputStream gzip = new GZIPOutputStream(chunks, 16384)) {
            for (int n; (n = in.read(buffer)) != -1;) {
                copied += n; check(copied <= stat.st_size, "Export grew");
                raw.update(buffer, 0, n); gzip.write(buffer, 0, n);
            }
        }
        check(copied == bytes && expected.equals(hex(raw.digest())), "Export content changed");
        Bundle finish = fileBundle(file);
        finish.putInt("perf_chunk_count", chunks.index); finish.putLong("perf_gzip_bytes", chunks.total);
        finish.putString("perf_gzip_sha256", hex(chunks.hash.digest())); finish.putString("perf_raw_sha256", expected);
        finish.putBoolean("perf_transfer_complete", true); runner.phase("perf_file_end", finish);
    }
    private final class ChunkOutput extends OutputStream {
        final File file;
        final byte[] bytes = new byte[8192];
        final MessageDigest hash;
        int used, index;
        long total;
        ChunkOutput(File file) throws Exception { this.file = file; hash = MessageDigest.getInstance("SHA-256"); }
        @Override public void write(int value) { bytes[used++] = (byte) value; if (used == bytes.length) emit(); }
        @Override public void write(byte[] value, int offset, int length) {
            while (length > 0) {
                int n = Math.min(length, bytes.length - used);
                System.arraycopy(value, offset, bytes, used, n); used += n; offset += n; length -= n;
                if (used == bytes.length) emit();
            }
        }
        void emit() {
            if (used == 0) return;
            hash.update(bytes, 0, used); total += used;
            Bundle row = fileBundle(file); row.putInt("perf_chunk_index", index++);
            row.putString("perf_chunk_base64", Base64.encodeToString(bytes, 0, used, Base64.NO_WRAP));
            runner.phase("perf_file_chunk", row); used = 0;
        }
        @Override public void close() { emit(); }
    }
    private Bundle fileBundle(File file) {
        Bundle result = bundle("perf_session", metrics.outputDirectory().getName());
        result.putString("perf_file", file.getName()); return result;
    }
    private void failure(String where, Throwable error) { failures.add(json("stage", where, "class", error.getClass().getName())); }
    private Throwable merge(Throwable primary, String where, Throwable error) {
        failure(where, error); if (primary == null) return error; if (primary != error) primary.addSuppressed(error); return primary;
    }
    private static Bundle bundle(String key, String value) { Bundle b = new Bundle(); b.putString(key, value); return b; }
    private static JSONObject json(Object... pairs) { JSONObject j = new JSONObject(); put(j, pairs); return j; }
    private static void put(JSONObject j, Object... pairs) {
        try { for (int i = 0; i < pairs.length; i += 2) j.put((String) pairs[i], pairs[i + 1]); }
        catch (org.json.JSONException e) { throw new AssertionError("Evidence serialization failed", e); }
    }
    private static String hex(byte[] values) {
        StringBuilder out = new StringBuilder();
        for (byte value : values) out.append(Character.forDigit((value & 255) >>> 4, 16)).append(Character.forDigit(value & 15, 16));
        return out.toString();
    }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
