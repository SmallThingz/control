package dev.aicore.app.phone.qa;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Minimal actual-app semantics for this smoke. Does not replace views or enter any text. */
final class ControlPhysicalUi implements AutoCloseable {
    // Synchronization bound for individual conditions, not an overall run limit or performance gate.
    private static final long CONDITION_WAIT_MS = 15000;
    private final ControlPhysicalRunner runner;
    private Activity activity;
    private EditText editor;

    ControlPhysicalUi(ControlPhysicalRunner runner) { this.runner = runner; }

    void launchAndOpenSettings() {
        activity = runner.launch();
        await(runner, "focused physical QA Activity", () -> runner.readyActivity() == activity);
        main(runner, () -> { ownedActivity(); return null; });
        runner.phase("physical_app_window_ready", null);
        View settings = find("rc_settings_title", false);
        reveal(settings);
        main(runner, () -> {
            ownedView(settings);
            require(enabled(settings) && settings.performAccessibilityAction(
                    AccessibilityNodeInfo.ACTION_CLICK, null), "Actual Settings action was unavailable");
            return null;
        });
        editor = (EditText) find("rc_tunnel_chatgpt_id", true);
        EditText key = (EditText) find("rc_tunnel_chatgpt_key", true);
        View apply = find("rc_settings_apply", false);
        await(runner, "loaded unused ChatGPT editors", () -> {
            ownedView(editor);
            ownedView(key);
            ownedView(apply);
            return enabled(editor) && enabled(key) && !enabled(apply);
        });
        main(runner, () -> {
            // Read only lengths. Nonempty QA fields fail admission; no logging,
            // revealing, clearing, replacing, applying or persisting their contents.
            require(editor.length() == 0 && key.length() == 0, "Physical IME smoke requires unused empty QA ChatGPT fields");
            return null;
        });
        reveal(editor);
        runner.phase("physical_actual_settings_editor_ready", null);
    }

    void showImeAndVerifyBinding() {
        runner.assertImeUnchanged();
        main(runner, () -> {
            ownedView(editor);
            require(editor.isEnabled() && editor.length() == 0, "Actual QA editor admission changed");
            require(editor.requestFocus(), "Actual QA editor rejected focus");
            return null;
        });
        await(runner, "actual editor focus", () -> {
            ownedView(editor);
            return editor.hasFocus() && editor.hasWindowFocus();
        });
        main(runner, () -> {
            ownedView(editor);
            InputMethodManager manager = activity.getSystemService(InputMethodManager.class);
            require(manager != null, "InputMethodManager unavailable");
            // This is the real editor's public IME request. A returned boolean
            // is not accepted as visibility or binding evidence.
            manager.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT);
            require(editor.getWindowInsetsController() != null, "Owned window insets controller unavailable");
            editor.getWindowInsetsController().show(WindowInsets.Type.ime());
            return null;
        });
        await(runner, "actual editor IME binding and visibility", () -> {
            Bundle evidence = evidence();
            return evidence.getBoolean("physical_ime_served_editor") && evidence.getBoolean("physical_ime_visible");
        });
        runner.assertImeUnchanged();
        Bundle proof = main(runner, this::evidence);
        require(proof.getBoolean("physical_ime_served_editor") && proof.getBoolean("physical_ime_visible"),
                "IME evidence changed before publication");
        runner.phase("physical_actual_editor_ime_bound_visible", proof);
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

    private void reveal(View view) {
        main(runner, () -> {
            ownedView(view);
            view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true);
            return null;
        });
        await(runner, "visible actual QA control", () -> {
            ownedView(view);
            return view.getGlobalVisibleRect(new Rect());
        });
    }

    private View find(String resource, boolean editing) {
        AtomicReference<View> found = new AtomicReference<>();
        await(runner, "actual QA semantic control " + resource, () -> {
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
        require(activity != null && runner.readyActivity() == activity, "Physical QA Activity no longer focused");
        runner.assertOnlyBaseWindow(activity);
        require(activity.getDisplay().getDisplayId() == Display.DEFAULT_DISPLAY, "QA Activity left physical display");
        return activity;
    }

    private void ownedView(View view) {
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

    @Override public void close() {
        try {
            main(runner, () -> {
                // If another window took focus, never hide its keyboard or inject Back.
                if (editor != null && runner.readyActivity() == activity && editor.isAttachedToWindow()
                        && editor.hasWindowFocus() && editor.getRootView() == activity.getWindow().getDecorView()) {
                    InputMethodManager manager = activity.getSystemService(InputMethodManager.class);
                    if (manager != null && manager.isActive(editor))
                        manager.hideSoftInputFromWindow(editor.getWindowToken(), 0);
                    editor.clearFocus();
                }
                return null;
            });
        } finally { runner.finishOwnedActivities(); }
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
