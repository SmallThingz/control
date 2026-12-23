package app.smallthingz.mcp.sample;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Layout;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import app.smallthingz.mcp.provider.McpApproval;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.util.ReflectionHelpers;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.DateFormat;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class ApprovedClientsLayoutTest {
    @Test public void compactLargeTextApprovalsRemainReadableAndKeyboardActionable() throws Exception {
        float originalScale = RuntimeEnvironment.getApplication().getResources().getConfiguration().fontScale;
        RuntimeEnvironment.setFontScale(2f);
        ActivityController<Activity> owner = null;
        try {
            owner = Robolectric.buildActivity(Activity.class);
            Activity host = owner.get();
            host.setTheme(android.R.style.Theme_Material_Light_NoActionBar);
            owner.setup();
            List<McpApproval> approvals = List.of(approval("a"), approval("b"));
            ArrayDeque<Runnable> tasks = new ArrayDeque<>();
            AtomicReference<String> attempted = new AtomicReference<>();
            ApprovedClientsView clients = new ApprovedClientsView(host, tasks::add, () -> approvals, key -> {
                attempted.set(key);
                throw new IllegalStateException("fixture revoke failure");
            }, () -> fail("Unexpected service-wide revoke"));

            LinearLayout content = new LinearLayout(host);
            content.setOrientation(LinearLayout.VERTICAL);
            int padding = Math.round(24 * host.getResources().getDisplayMetrics().density);
            content.setPadding(padding, padding, padding, padding);
            content.addView(clients);
            ScrollView scroll = new ScrollView(host);
            scroll.addView(content);
            FrameLayout window = new FrameLayout(host);
            window.addView(scroll);
            window.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
            host.setContentView(window);
            owner.visible();
            View decor = host.getWindow().getDecorView();
            Object root = ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl");
            ReflectionHelpers.callInstanceMethod(root, "dispatchAppVisibility", from(boolean.class, true));
            owner.windowFocusChanged(true);
            clients.resume();
            runNext(tasks);
            assertTrue(host.hasWindowFocus());
            assertEquals(320, host.getResources().getConfiguration().screenWidthDp);
            assertEquals(480, host.getResources().getConfiguration().screenHeightDp);
            assertEquals(2f, clients.getResources().getConfiguration().fontScale, 0f);
            scroll.scrollTo(0, 0);
            assertTrue(scroll.canScrollVertically(1));
            capture(decor, "approved-clients-top");

            ArrayList<View> revokes = new ArrayList<>();
            clients.findViewsWithText(revokes, host.getString(R.string.revoke_client_access), View.FIND_VIEWS_WITH_TEXT);
            assertEquals(2, revokes.size());
            for (int i = 0; i < approvals.size(); i++) {
                McpApproval client = approvals.get(i);
                String id = i == 0 ? "12345678a" : "12345678b";
                String installed = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM)
                        .format(new Date(client.firstInstallTime));
                String summary = host.getString(R.string.approval_summary, client.packageName, installed,
                        client.uid, "get_status", id);
                TextView record = findText(clients, summary);
                assertReadable(record);
                Layout layout = record.getLayout();
                for (int line = 0; line < layout.getLineCount(); line++) {
                    int top = record.getTotalPaddingTop() + layout.getLineTop(line);
                    int bottom = record.getTotalPaddingTop() + layout.getLineBottom(line);
                    reveal(record, new Rect(0, top, record.getWidth(), bottom));
                }
                Button revoke = (Button) revokes.get(i);
                assertAction(scroll, revoke);
                String description = host.getString(R.string.revoke_client_description, client.packageName,
                        installed, client.uid, id);
                assertEquals(description, revoke.createAccessibilityNodeInfo().getContentDescription().toString());
            }
            assertTrue(scroll.getScrollY() > 0);
            capture(decor, "approved-clients-last-revoke");

            Button refresh = (Button) findText(clients, host.getString(R.string.approvals_refresh));
            Button revokeAll = (Button) findText(clients, host.getString(R.string.revoke_access));
            for (Button button : List.of(refresh, revokeAll)) {
                assertAction(scroll, button);
                assertEquals(button.getLayout().getText().toString(), button.createAccessibilityNodeInfo().getText().toString());
            }

            assertTrue(refresh.requestFocusFromTouch());
            key(root, KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON);
            assertSame(revokes.get(1), decor.findFocus());
            key(root, KeyEvent.KEYCODE_ENTER, 0);
            runNext(tasks);
            assertEquals(approvals.get(1).installationKey, attempted.get());
            findText(clients, host.getString(R.string.revoke_failed));
            assertSame(revokes.get(1), decor.findFocus());
            clients.pause();
        } finally {
            if (owner != null) owner.pause().stop().destroy();
            RuntimeEnvironment.setFontScale(originalScale);
        }
    }

    // Synthetic SDK records exercise the sample component without creating grants.
    private static McpApproval approval(String nibble) {
        String key = "10234:example.reader:1620000000000:12345678" + nibble + "0".repeat(55);
        return ReflectionHelpers.callConstructor(McpApproval.class, from(String.class, key),
                from(long.class, 1L), from(List.class, List.of("get_status")));
    }

    private static TextView findText(View parent, String expected) {
        ArrayList<View> matches = new ArrayList<>();
        parent.findViewsWithText(matches, expected, View.FIND_VIEWS_WITH_TEXT);
        for (View match : matches) {
            if (match instanceof TextView text && expected.contentEquals(text.getText())) return text;
        }
        throw new AssertionError("Missing text: " + expected);
    }

    private static void assertReadable(TextView text) {
        Layout layout = text.getLayout();
        assertNotNull(layout);
        assertTrue(layout.getHeight() <= text.getHeight() - text.getCompoundPaddingTop() - text.getCompoundPaddingBottom());
        int width = text.getWidth() - text.getCompoundPaddingLeft() - text.getCompoundPaddingRight();
        for (int i = 0; i < layout.getLineCount(); i++) {
            assertEquals("Ellipsized " + text.getText(), 0, layout.getEllipsisCount(i));
            assertTrue("Clipped " + text.getText(), layout.getLineMax(i) <= width + 1f);
        }
    }

    private static void reveal(View target, Rect requested) {
        target.requestRectangleOnScreen(new Rect(requested), true);
        Rect visible = new Rect();
        assertTrue(target.getLocalVisibleRect(visible));
        assertTrue("Unreachable " + requested + " in " + visible, visible.contains(requested));
    }

    private static void assertAction(ScrollView scroll, Button button) {
        reveal(button, new Rect(0, 0, button.getWidth(), button.getHeight()));
        assertReadable(button);
        AccessibilityNodeInfo node = button.createAccessibilityNodeInfo();
        assertTrue(node.isEnabled() && node.isFocusable() && node.isClickable());
        assertTrue(node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK));
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        assertEquals(button.getWidth(), bounds.width());
        assertEquals(button.getHeight(), bounds.height());
        int minimum = Math.round(48 * button.getResources().getDisplayMetrics().density);
        assertTrue("Small target " + bounds, bounds.width() >= minimum && bounds.height() >= minimum);
        int[] origin = new int[2];
        scroll.getLocationOnScreen(origin);
        Rect viewport = new Rect(origin[0], origin[1], origin[0] + scroll.getWidth(), origin[1] + scroll.getHeight());
        assertTrue("Action outside viewport " + bounds, viewport.contains(bounds));
    }

    private static void key(Object root, int code, int modifiers) {
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            KeyEvent event = new KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, modifiers,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
            ReflectionHelpers.callInstanceMethod(root, "dispatchInputEvent", from(InputEvent.class, event));
            idle();
        }
    }

    private static void runNext(ArrayDeque<Runnable> tasks) throws Exception {
        FutureTask<Void> task = new FutureTask<>(tasks.remove(), null);
        new Thread(task, "Sample approval layout fixture").start();
        task.get(5, TimeUnit.SECONDS);
        idle();
    }

    private static void idle() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64)); }

    private static void capture(View decor, String name) throws Exception {
        String directory = System.getProperty("control.approvedClients.renderOutput");
        if (directory == null || directory.isEmpty()) return;
        Path path = Files.createDirectories(Path.of(directory)).resolve(name + ".png");
        Bitmap image = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
        try (OutputStream out = Files.newOutputStream(path)) {
            decor.draw(new Canvas(image));
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, out));
        } finally {
            image.recycle();
        }
    }
}
