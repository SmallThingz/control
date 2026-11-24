package dev.aicore.app.phone.qa;

import android.app.Activity;
import android.app.Application;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inspector.WindowInspector;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Actual-app smoke: guarded input, own-lifecycle diagnostics, and explicitly synthetic IC checks. */
final class ControlPhysicalUi implements AutoCloseable {
    // Synchronization bound for individual conditions, not an overall run limit or performance gate.
    private static final long CONDITION_WAIT_MS = 15000;
    private final ControlPhysicalRunner runner;
    private final OwnLifecycle lifecycle = new OwnLifecycle();
    private Activity activity;
    private EditText editor;
    private EditText nextEditor;
    private View apply;
    private View operationView;
    private boolean failed;

    ControlPhysicalUi(ControlPhysicalRunner runner) { this.runner = runner; }

    void launchAndOpenSettings() {
        onMain("observe_before_launch", () -> { lifecycle.start(); return null; });
        try { activity = runner.launch(); }
        catch (RuntimeException | Error failure) {
            main(runner, () -> { recordFailure("launch", failure); return null; });
            throw failure;
        }
        onMain("observe_launched_window", () -> { lifecycle.watchWindow(); return null; });
        awaitOwned("initial_focus", () -> runner.readyActivity() == activity);
        // Readiness used to mean one instantaneous focus sample. Wait for actual geometry,
        // but do not retry a focus/ownership loss after that first admitted sample.
        awaitOwned("initial_layout", () -> laidOut(ownedActivity().getWindow().getDecorView()));
        runner.phase("physical_app_window_ready", onMain("publish_window_ready", () -> {
            ownedActivity();
            return ownState();
        }));
        View settings = find("rc_settings_title", false);
        reveal(settings, "settings");
        onMain("click_settings", () -> {
            ownedView(settings);
            require(enabled(settings) && settings.performAccessibilityAction(
                    AccessibilityNodeInfo.ACTION_CLICK, null), "Actual Settings action was unavailable");
            return null;
        });
        editor = (EditText) find("rc_tunnel_chatgpt_id", true);
        nextEditor = (EditText) find("rc_tunnel_chatgpt_key", true);
        apply = find("rc_settings_apply", false);
        awaitOwned("loaded_empty_editors", () -> {
            ownedView(editor);
            ownedView(nextEditor);
            ownedView(apply);
            return enabled(editor) && enabled(nextEditor) && !enabled(apply);
        });
        onMain("admit_empty_editors", () -> {
            // Read only lengths. Nonempty QA fields fail admission; existing contents
            // are never logged, revealed, cleared, replaced, applied or persisted.
            require(editor.length() == 0 && nextEditor.length() == 0, "Physical IME smoke requires unused empty QA ChatGPT fields");
            return null;
        });
        reveal(editor, "editor");
        runner.phase("physical_actual_settings_editor_ready", null);
    }

    void showImeAndVerifyBinding() {
        onMain("verify_ime_selection_before_show", () -> { runner.assertImeUnchanged(); return null; });
        onMain("request_editor_focus", () -> {
            ownedView(editor);
            require(editor.isEnabled() && editor.length() == 0, "Actual QA editor admission changed");
            require(editor.requestFocus(), "Actual QA editor rejected focus");
            return null;
        });
        awaitOwned("editor_focus", () -> {
            ownedView(editor);
            return editor.hasFocus() && editor.hasWindowFocus();
        });
        onMain("request_ime", () -> {
            InputMethodManager manager = activity.getSystemService(InputMethodManager.class);
            require(manager != null, "InputMethodManager unavailable");
            // This is the real editor's public IME request. A returned boolean
            // is not accepted as visibility or binding evidence.
            focusedEditable(editor);
            manager.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT);
            require(editor.getWindowInsetsController() != null, "Owned window insets controller unavailable");
            focusedEditable(editor);
            editor.getWindowInsetsController().show(WindowInsets.Type.ime());
            return null;
        });
        awaitOwned("ime_binding_visibility", () -> {
            Bundle evidence = evidence();
            return evidence.getBoolean("physical_ime_served_editor") && evidence.getBoolean("physical_ime_visible");
        });
        onMain("verify_ime_selection_after_show", () -> { runner.assertImeUnchanged(); return null; });
        Bundle proof = onMain("publish_ime_binding", this::evidence);
        require(proof.getBoolean("physical_ime_served_editor") && proof.getBoolean("physical_ime_visible"),
                "IME evidence changed before publication");
        runner.phase("physical_actual_editor_ime_bound_visible", proof);
    }

    /** Direct app InputConnection protocol; this is NOT keyboard-driven composition evidence. */
    void verifyAppInputConnectionEditingAndActions() {
        onMain("app_input_connection_editing", () -> {
            focusedEditable(editor);
            ownedView(nextEditor);
            ownedView(apply);
            require(editor.length() == 0 && nextEditor.length() == 0 && !enabled(apply),
                    "Direct input-connection check requires an unchanged empty QA draft");
            EditorInfo info = new EditorInfo();
            InputConnection connection = editor.onCreateInputConnection(info);
            require(connection != null, "Actual QA editor did not expose an InputConnection");
            try {
                require((info.imeOptions & EditorInfo.IME_MASK_ACTION) == EditorInfo.IME_ACTION_NEXT,
                        "First actual credential editor did not advertise NEXT");
                require((info.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0,
                        "Actual credential editor lost its no-learning option");
                focusedEditable(editor);
                require(connection.setComposingText("qa", 1), "Composing insertion rejected");
                assertEditorState("qa", 2, 2, 0, 2);
                require(enabled(apply), "Composing edit did not reach the actual app draft");
                focusedEditable(editor);
                require(connection.setComposingText("qa-local", 1), "Composing replacement rejected");
                assertEditorState("qa-local", 8, 8, 0, 8);
                focusedEditable(editor);
                require(connection.finishComposingText(), "Finishing composition rejected");
                assertEditorState("qa-local", 8, 8, -1, -1);
                focusedEditable(editor);
                require(connection.setSelection(3, 8), "App InputConnection selection rejected");
                assertEditorState("qa-local", 3, 8, -1, -1);
                focusedEditable(editor);
                require(connection.commitText("id", 1), "Selected text replacement rejected");
                assertEditorState("qa-id", 5, 5, -1, -1);
                focusedEditable(editor);
                require(connection.deleteSurroundingText(1, 0), "Surrounding deletion rejected");
                assertEditorState("qa-i", 4, 4, -1, -1);
                focusedEditable(editor);
                require(connection.setSelection(0, 4), "Synthetic draft selection rejected");
                focusedEditable(editor);
                require(connection.commitText("", 1), "Synthetic draft removal rejected");
                assertEditorState("", 0, 0, -1, -1);
                require(nextEditor.length() == 0 && !enabled(apply), "Synthetic edit did not restore the empty app draft");
                focusedEditable(editor);
                require(connection.performEditorAction(EditorInfo.IME_ACTION_NEXT), "App NEXT action rejected");
                focusedEditable(nextEditor);
            } finally { connection.closeConnection(); }
            return null;
        });
        awaitOwned("next_editor_binding_visibility", () -> imeBoundAndVisible(nextEditor));
        onMain("app_input_connection_done", () -> {
            focusedEditable(nextEditor);
            require(editor.length() == 0 && nextEditor.length() == 0 && !enabled(apply),
                    "Actual app draft changed before DONE");
            EditorInfo info = new EditorInfo();
            InputConnection connection = nextEditor.onCreateInputConnection(info);
            require(connection != null, "Next actual QA editor did not expose an InputConnection");
            try {
                require((info.imeOptions & EditorInfo.IME_MASK_ACTION) == EditorInfo.IME_ACTION_DONE,
                        "Last actual credential editor did not advertise DONE");
                // Recheck on this turn: an earlier visible sample cannot prove DONE hid the IME.
                require(imeBoundAndVisible(nextEditor), "Next actual QA editor lost IME binding or visibility before DONE");
                focusedEditable(nextEditor);
                require(connection.performEditorAction(EditorInfo.IME_ACTION_DONE), "App DONE action rejected");
            } finally { connection.closeConnection(); }
            return null;
        });
        awaitOwned("app_done_ime_hidden", () -> {
            ownedView(nextEditor);
            ownedView(editor);
            ownedView(apply);
            require(editor.length() == 0 && nextEditor.length() == 0 && !enabled(apply),
                    "DONE changed the app draft or submitted Settings");
            WindowInsets insets = nextEditor.getRootWindowInsets();
            return insets != null && !insets.isVisible(WindowInsets.Type.ime());
        });
        onMain("verify_ime_selection_after_app_protocol", () -> { runner.assertImeUnchanged(); return null; });
        onMain("publish_app_input_connection", () -> {
            ownedView(nextEditor);
            ownedView(editor);
            ownedView(apply);
            WindowInsets insets = nextEditor.getRootWindowInsets();
            require(editor.length() == 0 && nextEditor.length() == 0 && !enabled(apply)
                            && insets != null && !insets.isVisible(WindowInsets.Type.ime()),
                    "Direct app InputConnection evidence changed before publication");
            Bundle proof = new Bundle();
            proof.putLong("physical_observation_uptime_ms", SystemClock.uptimeMillis());
            proof.putString("physical_evidence_scope", "direct_app_input_connection_protocol");
            proof.putBoolean("physical_app_composing_replacement_verified", true);
            proof.putBoolean("physical_app_selection_commit_delete_verified", true);
            proof.putBoolean("physical_app_next_focus_verified", true);
            proof.putBoolean("physical_app_done_hide_verified", true);
            proof.putBoolean("physical_synthetic_draft_restored_empty", true);
            proof.putBoolean("physical_real_ime_composition_exercised", false);
            runner.phase("physical_app_input_connection_protocol_verified", proof);
            return null;
        });
    }

    private void focusedEditable(EditText view) {
        ownedView(view);
        require(view.hasFocus() && view.hasWindowFocus() && enabled(view) && view.getKeyListener() != null,
                "Actual QA editor is not admitted for focused input");
    }

    private boolean imeBoundAndVisible(EditText view) {
        focusedEditable(view);
        InputMethodManager manager = activity.getSystemService(InputMethodManager.class);
        require(manager != null, "InputMethodManager unavailable");
        WindowInsets insets = view.getRootWindowInsets();
        return manager.isActive(view) && insets != null && insets.isVisible(WindowInsets.Type.ime());
    }

    private void assertEditorState(String synthetic, int start, int end, int composingStart, int composingEnd) {
        focusedEditable(editor);
        require(synthetic.contentEquals(editor.getText()), "App InputConnection edit was not lossless");
        require(editor.getSelectionStart() == start && editor.getSelectionEnd() == end,
                "App InputConnection selection was not preserved");
        require(BaseInputConnection.getComposingSpanStart(editor.getText()) == composingStart
                        && BaseInputConnection.getComposingSpanEnd(editor.getText()) == composingEnd,
                "App rebind did not preserve the requested composing range");
    }

    /** Main-thread evidence only from the admitted app/editor and its own insets. */
    private Bundle evidence() {
        ownedView(editor);
        require(editor.hasFocus() && editor.hasWindowFocus() && editor.length() == 0,
                "Actual unused QA editor lost focus or changed");
        InputMethodManager manager = activity.getSystemService(InputMethodManager.class);
        require(manager != null, "InputMethodManager unavailable");
        WindowInsets insets = editor.getRootWindowInsets();
        Bundle result = new Bundle();
        result.putLong("physical_observation_uptime_ms", SystemClock.uptimeMillis());
        result.putString("physical_evidence_scope", "actual_app_binding_visibility_only");
        result.putString("physical_editor_resource", "rc_tunnel_chatgpt_id");
        result.putBoolean("physical_editor_empty", true);
        result.putBoolean("physical_editor_focused", editor.hasFocus());
        result.putBoolean("physical_window_focused", activity.hasWindowFocus());
        result.putInt("physical_activity_display", activity.getDisplay().getDisplayId());
        result.putBoolean("physical_ime_served_editor", manager.isActive(editor));
        result.putBoolean("physical_ime_accepting_text", manager.isAcceptingText());
        result.putBoolean("physical_ime_visible", insets != null && insets.isVisible(WindowInsets.Type.ime()));
        // Floating keyboards can be visible with no bottom inset: record, do not gate on height.
        if (insets != null) result.putInt("physical_ime_inset_bottom", insets.getInsets(WindowInsets.Type.ime()).bottom);
        return result;
    }

    private void reveal(View view, String role) {
        awaitOwned("layout_" + role, () -> { ownedView(view); return laidOut(view); });
        onMain("reveal_" + role, () -> {
            ownedView(view);
            view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true);
            return null;
        });
        awaitOwned("visible_" + role, () -> {
            ownedView(view);
            return view.getGlobalVisibleRect(new Rect());
        });
    }

    private View find(String resource, boolean editing) {
        AtomicReference<View> found = new AtomicReference<>();
        awaitOwned("find_" + resource, () -> {
            Activity current = ownedActivity();
            int labelId = current.getResources().getIdentifier(resource, "string", ControlQaContract.APP_PACKAGE);
            require(labelId != 0, "Required actual-app string resource absent");
            String label = current.getString(labelId);
            View match = null;
            for (View view : views(current.getWindow().getDecorView())) {
                if (!view.isAttachedToWindow() || !view.isShown()) continue;
                AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
                if (node == null) continue;
                boolean matches;
                try {
                    matches = editing ? view instanceof EditText && label.contentEquals(
                            node.getHintText() == null ? "" : node.getHintText())
                            : !(view instanceof EditText) && (node.isClickable() || view.isClickable())
                            && (label.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription())
                                || label.contentEquals(node.getText() == null ? "" : node.getText()));
                } finally { node.recycle(); }
                if (matches) {
                    require(match == null, "Ambiguous actual QA semantic control");
                    match = view;
                }
            }
            found.set(match);
            return match != null;
        });
        return found.get();
    }

    private Activity ownedActivity() {
        require(!failed, "Physical QA already failed; further input is forbidden");
        require(activity != null && runner.readyActivity() == activity, "Physical QA Activity no longer focused");
        runner.assertOnlyBaseWindow(activity);
        require(activity.getDisplay().getDisplayId() == Display.DEFAULT_DISPLAY, "QA Activity left physical display");
        return activity;
    }

    private void ownedView(View view) {
        operationView = view;
        Activity current = ownedActivity();
        require(view != null && view.isAttachedToWindow() && view.isShown()
                && view.getRootView() == current.getWindow().getDecorView(), "Actual QA control no longer belongs to this window");
    }

    private static List<View> views(View root) {
        List<View> result = new ArrayList<>();
        result.add(root);
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++)
            result.addAll(views(((ViewGroup) root).getChildAt(i)));
        return result;
    }

    private static boolean enabled(View view) {
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        require(node != null, "Actual QA control semantics unavailable");
        try { return node.isEnabled(); } finally { node.recycle(); }
    }

    private static boolean laidOut(View view) {
        return view.isLaidOut() && !view.isLayoutRequested() && view.getWidth() > 0 && view.getHeight() > 0;
    }

    private <T> T onMain(String operation, Supplier<T> action) {
        return main(runner, () -> {
            operationView = null;
            try { return action.get(); }
            catch (RuntimeException | Error failure) {
                recordFailure(operation, failure);
                throw failure;
            }
        });
    }

    private void awaitOwned(String condition, BooleanSupplier predicate) {
        try { await(runner, condition, () -> onMain(condition, predicate::getAsBoolean)); }
        catch (RuntimeException | Error failure) {
            main(runner, () -> { recordFailure(condition, failure); return null; });
            throw failure;
        }
    }

    private void recordFailure(String operation, Throwable failure) {
        if (failed) return;
        failed = true;
        try {
            Bundle state = ownState();
            state.putString("physical_failed_operation", operation);
            state.putString("physical_failure_type", failure.getClass().getSimpleName());
            runner.addResults(state); // Preserve the pre-cleanup snapshot in the final receipt too.
            runner.phase("physical_owned_operation_failed", state);
        } catch (RuntimeException | Error diagnostic) { failure.addSuppressed(diagnostic); }
    }

    /** No external windows, component/title/text values, hierarchy dumps or focus repair. */
    private Bundle ownState() {
        Bundle state = new Bundle();
        state.putString("physical_diagnostic_scope", "own_activity_window_lifecycle_only");
        state.putLong("physical_observation_uptime_ms", SystemClock.uptimeMillis());
        lifecycle.write(state);
        state.putBoolean("physical_expected_activity_present", activity != null);
        if (activity == null) return state;
        state.putBoolean("physical_activity_finishing", activity.isFinishing());
        state.putBoolean("physical_activity_destroyed", activity.isDestroyed());
        state.putBoolean("physical_activity_changing_configuration", activity.isChangingConfigurations());
        state.putBoolean("physical_activity_window_focus", activity.hasWindowFocus());
        state.putInt("physical_activity_display", activity.getDisplay() == null ? -1 : activity.getDisplay().getDisplayId());
        View decor = activity.getWindow().getDecorView();
        state.putInt("physical_own_window_flags", activity.getWindow().getAttributes().flags);
        state.putInt("physical_own_soft_input_mode", activity.getWindow().getAttributes().softInputMode);
        state.putBoolean("physical_decor_attached", decor.isAttachedToWindow());
        state.putBoolean("physical_decor_shown", decor.isShown());
        state.putBoolean("physical_decor_window_focus", decor.hasWindowFocus());
        state.putBoolean("physical_decor_laid_out", laidOut(decor));
        state.putBoolean("physical_decor_window_token_present", decor.getWindowToken() != null);
        state.putInt("physical_decor_window_visibility", decor.getWindowVisibility());
        state.putInt("physical_decor_width", decor.getWidth());
        state.putInt("physical_decor_height", decor.getHeight());
        state.putBoolean("physical_operation_view_present", operationView != null);
        if (operationView != null) {
            state.putBoolean("physical_operation_view_attached", operationView.isAttachedToWindow());
            state.putBoolean("physical_operation_view_shown", operationView.isShown());
            state.putBoolean("physical_operation_view_same_root", operationView.getRootView() == decor);
            state.putBoolean("physical_operation_view_laid_out", laidOut(operationView));
        }
        try {
            Activity ready = runner.readyActivity();
            state.putBoolean("physical_ready_activity_present", ready != null);
            state.putBoolean("physical_ready_activity_is_expected", ready == activity);
            state.putBoolean("physical_ready_check_threw", false);
        } catch (RuntimeException | Error failure) { state.putBoolean("physical_ready_check_threw", true); }
        int visibleRoots = 0;
        int additionalRoots = 0;
        for (View root : WindowInspector.getGlobalWindowViews()) {
            if (!root.isAttachedToWindow() || !root.isShown() || root.getWindowVisibility() != View.VISIBLE) continue;
            visibleRoots++;
            if (root != decor) additionalRoots++;
        }
        state.putInt("physical_own_process_visible_roots", visibleRoots);
        state.putInt("physical_own_process_additional_roots", additionalRoots);
        return state;
    }

    /** Register before launch; only the exact owned QA Activity contributes lifecycle events. */
    private final class OwnLifecycle implements Application.ActivityLifecycleCallbacks,
            View.OnAttachStateChangeListener, ViewTreeObserver.OnWindowFocusChangeListener {
        private final Map<Activity, String> stages = new IdentityHashMap<>();
        private final ArrayDeque<String> events = new ArrayDeque<>();
        private Application application;
        private View decor;
        private ViewTreeObserver tree;
        private int eventCount;
        private int focusLossCount;

        void start() {
            application = (Application) runner.getTargetContext().getApplicationContext();
            application.registerActivityLifecycleCallbacks(this);
        }
        void watchWindow() {
            decor = activity.getWindow().getDecorView();
            decor.addOnAttachStateChangeListener(this);
            if (decor.isAttachedToWindow()) watchFocus();
            event("window_observed", activity);
        }
        private void watchFocus() {
            if (tree != null && tree.isAlive()) tree.removeOnWindowFocusChangeListener(this);
            tree = decor.getViewTreeObserver();
            tree.addOnWindowFocusChangeListener(this);
        }
        private boolean isOwned(Activity candidate) {
            return ControlQaContract.APP_PACKAGE.equals(candidate.getPackageName())
                    && ControlQaContract.ACTIVITY.equals(candidate.getClass().getName());
        }
        private void stage(Activity candidate, String stage) {
            if (!isOwned(candidate)) return;
            stages.put(candidate, stage);
            event(stage, candidate);
        }
        private void event(String event, Activity candidate) {
            eventCount++;
            if (events.size() == 12) events.removeFirst();
            events.addLast(event + ":" + System.identityHashCode(candidate) + "@" + SystemClock.uptimeMillis());
        }
        void write(Bundle state) {
            state.putString("physical_own_lifecycle", stages.getOrDefault(activity, "unobserved"));
            state.putInt("physical_own_activity_instances", stages.size());
            state.putInt("physical_expected_activity_identity", activity == null ? 0 : System.identityHashCode(activity));
            state.putInt("physical_observed_focus_losses", focusLossCount);
            state.putInt("physical_own_event_count", eventCount);
            state.putInt("physical_own_events_omitted", eventCount - events.size());
            state.putString("physical_own_events", String.join(";", events));
        }
        void stop() {
            if (application != null) application.unregisterActivityLifecycleCallbacks(this);
            if (tree != null && tree.isAlive()) tree.removeOnWindowFocusChangeListener(this);
            if (decor != null) decor.removeOnAttachStateChangeListener(this);
            application = null; decor = null; tree = null;
            stages.clear(); events.clear();
        }
        @Override public void onWindowFocusChanged(boolean focused) {
            if (!focused) focusLossCount++;
            event(focused ? "focus_gained" : "focus_lost", activity);
        }
        @Override public void onViewAttachedToWindow(View view) { watchFocus(); event("attached", activity); }
        @Override public void onViewDetachedFromWindow(View view) { event("detached", activity); }
        @Override public void onActivityCreated(Activity a, Bundle state) { stage(a, "created"); }
        @Override public void onActivityStarted(Activity a) { stage(a, "started"); }
        @Override public void onActivityResumed(Activity a) { stage(a, "resumed"); }
        @Override public void onActivityPaused(Activity a) { stage(a, "paused"); }
        @Override public void onActivityStopped(Activity a) { stage(a, "stopped"); }
        @Override public void onActivityDestroyed(Activity a) { stage(a, "destroyed"); }
        @Override public void onActivitySaveInstanceState(Activity a, Bundle state) {
            if (isOwned(a)) event("state_saved", a);
        }
    }

    @Override public void close() {
        try {
            main(runner, () -> {
                // If another window took focus, never hide its keyboard or inject Back.
                if (!failed && editor != null && runner.readyActivity() == activity && editor.isAttachedToWindow()
                        && editor.hasWindowFocus() && editor.getRootView() == activity.getWindow().getDecorView()) {
                    InputMethodManager manager = activity.getSystemService(InputMethodManager.class);
                    if (manager != null && manager.isActive(editor))
                        manager.hideSoftInputFromWindow(editor.getWindowToken(), 0);
                    editor.clearFocus();
                }
                return null;
            });
        } finally {
            try { runner.finishOwnedActivities(); }
            finally { main(runner, () -> { lifecycle.stop(); return null; }); }
        }
    }

    static void await(ControlPhysicalRunner runner, String condition, BooleanSupplier predicate) {
        long deadline = SystemClock.uptimeMillis() + CONDITION_WAIT_MS;
        do {
            if (main(runner, predicate::getAsBoolean)) return;
            SystemClock.sleep(20);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Condition not established: " + condition);
    }

    static <T> T main(ControlPhysicalRunner runner, Supplier<T> operation) {
        if (Looper.myLooper() == Looper.getMainLooper()) return operation.get();
        AtomicReference<T> value = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        runner.runOnMainSync(() -> {
            try { value.set(operation.get()); } catch (Throwable error) { failure.set(error); }
        });
        if (failure.get() != null) throw new AssertionError("Owned QA operation failed", failure.get());
        return value.get();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
