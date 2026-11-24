package dev.aicore.app.phone.qa;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.ScrollView;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Public Android semantics only. Never logs node trees, editor contents, screenshots or coordinates. */
final class ControlUiDriver implements AutoCloseable {
    final ControlPrivateDisplayRunner runner;
    private static final long TIMEOUT_MS = 15000;
    private enum Kind { ACTION, EDITOR, SWITCH, TEXT }

    ControlUiDriver() {
        if (!(InstrumentationRegistry.getInstrumentation() instanceof ControlPrivateDisplayRunner))
            throw new AssertionError("The exact private-display runner is required");
        runner = (ControlPrivateDisplayRunner) InstrumentationRegistry.getInstrumentation();
    }

    Activity launch() {
        runner.launch();
        return ready();
    }

    Activity ready() {
        await("admitted focused Activity", () -> runner.readyActivity() != null);
        return main(() -> {
            Activity activity = runner.readyActivity();
            runner.assertOnlyBaseWindow(activity);
            return activity;
        });
    }

    void phase(String name) { main(() -> { runner.phase(name, requiredActivity()); return null; }); }

    void home() {
        // Apply commits on a worker. A frame after clicking is not evidence that persistence finished.
        await("Home after navigation/Apply", () -> runner.readyActivity() != null &&
                match("rc_settings_title", Kind.ACTION) != null && match("rc_home_start", Kind.ACTION) != null);
    }

    void settings() {
        click("rc_settings_title");
        editor("rc_tunnel_chatgpt_id");
        editor("rc_tunnel_chatgpt_key");
        expectEnabled("rc_settings_apply", false);
    }

    void click(String resource) {
        View action = find(resource, Kind.ACTION);
        await("enabled action " + resource, () -> nodeHasEnabled(action, true));
        main(() -> {
            requiredActivity();
            require(action.isAttachedToWindow() && action.hasWindowFocus(), "Action lost its admitted window");
            require(action.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null), "Action rejected: " + resource);
            return null;
        });
        nextFrame();
    }

    void edit(String resource, String synthetic) {
        EditText editor = editor(resource);
        main(() -> {
            requiredActivity();
            Bundle arguments = new Bundle();
            arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, synthetic);
            require(editor.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments),
                    "Editor rejected local set-text: " + resource);
            return null;
        });
        expectEditor(resource, synthetic);
    }

    void expectEditor(String resource, String expected) {
        EditText editor = editor(resource);
        await("editor value restored: " + resource, () -> expected.contentEquals(editor.getText()));
    }

    private EditText editor(String resource) {
        EditText editor = (EditText) find(resource, Kind.EDITOR);
        await("editable field " + resource, () -> nodeHasEnabled(editor, true));
        return editor;
    }

    void expectEnabled(String resource, boolean enabled) {
        View action = find(resource, Kind.ACTION);
        await("action admission " + resource, () -> nodeHasEnabled(action, enabled));
    }

    boolean checked(String resource) {
        View toggle = find(resource, Kind.SWITCH);
        return main(() -> {
            AccessibilityNodeInfo node = toggle.createAccessibilityNodeInfo();
            require(node != null, "Switch semantics absent: " + resource);
            try { return node.isChecked(); } finally { node.recycle(); }
        });
    }

    void setChecked(String resource, boolean checked) {
        if (checked(resource) == checked) return;
        click(resource);
        require(checked(resource) == checked, "Switch did not change: " + resource);
    }

    void expectChecked(String resource, boolean checked) {
        require(checked(resource) == checked, "Stored switch choice did not survive: " + resource);
    }

    /** Invokes the app's public API 28-32 fallback, not Android 16 predictive/system Back. */
    @SuppressWarnings("deprecation")
    void back() {
        main(() -> { requiredActivity().onBackPressed(); return null; });
        nextFrame();
    }

    void discardWarning() {
        View warning = find("rc_settings_discard_warning", Kind.TEXT);
        main(() -> {
            AccessibilityNodeInfo node = warning.createAccessibilityNodeInfo();
            require(node != null, "Discard warning semantics absent");
            try {
                require(node.getLiveRegion() == View.ACCESSIBILITY_LIVE_REGION_POLITE, "Discard warning is not a polite live region");
                require(label("rc_settings_discard_warning").contentEquals(node.getText()), "Discard instruction is incomplete");
            } finally { node.recycle(); }
            return null;
        });
        expectEnabled("rc_settings_apply", true);
    }

    void recreate() {
        Activity old = ready();
        main(() -> { old.recreate(); return null; });
        await("replacement Activity", () -> old.isDestroyed() && runner.readyActivity() != null && runner.readyActivity() != old);
        ready();
    }

    void relaunch() { runner.finishActivities(); launch(); }

    @Override public void close() { runner.finishActivities(); }

    /** Scroll only owned Android ScrollViews, with viewport-derived steps and an explicit bound. */
    private View find(String resource, Kind kind) {
        ready();
        View found = main(() -> match(resource, kind));
        if (found != null) return found;
        main(() -> {
            for (ScrollView scroll : scrolls()) scroll.scrollTo(0, 0);
            return null;
        });
        nextFrame();
        for (int page = 0; page < 48; page++) {
            found = main(() -> match(resource, kind));
            if (found != null) return found;
            boolean moved = main(() -> {
                boolean changed = false;
                for (ScrollView scroll : scrolls()) {
                    int before = scroll.getScrollY();
                    scroll.scrollTo(0, before + Math.max(1, scroll.getHeight() * 3 / 4));
                    changed |= scroll.getScrollY() != before;
                }
                return changed;
            });
            if (!moved) break;
            nextFrame();
        }
        throw new AssertionError("Missing visible semantic " + kind + ": " + resource);
    }

    private View match(String resource, Kind kind) {
        String expected = label(resource);
        View result = null;
        for (View view : views(requiredActivity().getWindow().getDecorView())) {
            if (!view.isShown()) continue;
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node == null) continue;
            boolean matches;
            try {
                boolean named = expected.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription()) ||
                        expected.contentEquals(node.getText() == null ? "" : node.getText());
                boolean clickable = node.isClickable() || view.isClickable();
                switch (kind) {
                    case EDITOR: matches = view instanceof EditText && node.getHintText() != null && expected.contentEquals(node.getHintText()); break;
                    case SWITCH: matches = named && node.isCheckable() && clickable; break;
                    case ACTION: matches = named && clickable && !(view instanceof EditText); break;
                    default: matches = named && !clickable && !(view instanceof EditText);
                }
                matches &= node.isVisibleToUser();
            } finally { node.recycle(); }
            if (matches) {
                require(result == null, "Ambiguous semantic " + kind + ": " + resource);
                result = view;
            }
        }
        return result;
    }

    private String label(String name) {
        Activity activity = requiredActivity();
        int id = activity.getResources().getIdentifier(name, "string", ControlQaContract.APP_PACKAGE);
        require(id != 0, "Required target string resource was removed: " + name);
        return activity.getString(id);
    }

    private List<ScrollView> scrolls() {
        List<ScrollView> result = new ArrayList<>();
        for (View view : views(requiredActivity().getWindow().getDecorView())) {
            if (view instanceof ScrollView && view.isShown() && view.getGlobalVisibleRect(new Rect())) result.add((ScrollView) view);
        }
        return result;
    }

    private static List<View> views(View root) {
        List<View> result = new ArrayList<>();
        result.add(root);
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++)
            result.addAll(views(((ViewGroup) root).getChildAt(i)));
        return result;
    }

    private Activity requiredActivity() {
        Activity activity = runner.readyActivity();
        require(activity != null, "No admitted focused Control Activity");
        runner.assertOnlyBaseWindow(activity);
        return activity;
    }

    private boolean nodeHasEnabled(View view, boolean enabled) {
        if (runner.readyActivity() == null) return false;
        requiredActivity();
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        if (node == null) return false;
        try { return view.isAttachedToWindow() && view.isShown() && node.isVisibleToUser() && node.isEnabled() == enabled; }
        finally { node.recycle(); }
    }

    private void nextFrame() {
        CountDownLatch drawn = new CountDownLatch(1);
        main(() -> { requiredActivity().getWindow().getDecorView().postOnAnimation(() -> drawn.countDown()); return null; });
        try { require(drawn.await(5, TimeUnit.SECONDS), "Owned window stopped scheduling frames"); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new AssertionError(error); }
    }

    private void await(String reason, BooleanSupplier condition) {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_MS;
        do {
            if (main(condition::getAsBoolean)) return;
            SystemClock.sleep(20);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Timed out: " + reason);
    }

    private <T> T main(Supplier<T> operation) {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        runner.runOnMainSync(() -> {
            try { result.set(operation.get()); } catch (Throwable error) { failure.set(error); }
        });
        if (failure.get() != null) throw new AssertionError("Owned UI operation failed", failure.get());
        return result.get();
    }

    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
