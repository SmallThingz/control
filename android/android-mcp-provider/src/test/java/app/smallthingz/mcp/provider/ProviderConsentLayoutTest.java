package app.smallthingz.mcp.provider;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Layout;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.Animation;
import android.view.animation.AnimationUtils;
import android.view.animation.Transformation;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ScrollView;
import android.widget.TextView;

import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@Config(qualifiers = "en-rUS-w320dp-h480dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ProviderConsentLayoutTest extends ProviderTestFixture {
    @Test public void compactConsent() throws Exception { verifyConsent(320, 1f, false); }
    @Test public void compactConsentWithLargeText() throws Exception { verifyConsent(320, 2f, false); }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h800dp-port-mdpi")
    public void normalConsentIsBottomAlignedAndApprovesFromTheVisibleAction() throws Exception {
        verifyConsent(411, 1f, true);
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h800dp-port-night-mdpi")
    public void nightConsentKeepsStandardNativePermissionLayout() throws Exception {
        verifyConsent(411, 1f, false);
    }

    private void verifyConsent(int width, float scale, boolean approve) throws Exception {
        float originalScale = app.getResources().getConfiguration().fontScale;
        RuntimeEnvironment.setFontScale(scale);
        ActivityController<McpConsentActivity> owner = null;
        try {
            ComponentName component = new ComponentName(app, ProviderGrantTest.Notes.class);
            var pm = app.getPackageManager();
            connectConsentActivity(component, new android.os.Binder());
            List<McpTool> tools = new ArrayList<>();
            for (String subject : List.of("notes", "projects", "folders", "tags", "tasks", "reminders")) {
                tools.add(McpTool.action("read_" + subject, "Read the names and contents of your " + subject,
                    "1", McpInputs.none(), (call, args) -> McpTool.text("fixture")));
            }
            String service = initialize(ProviderGrantTest.Notes.class, tools);
            Grants.Pending pending = issue(service, caller, tools);
            Intent intent = consentIntent(pending);
            owner = Robolectric.buildActivity(McpConsentActivity.class, intent).setup().visible();
            View decor = owner.get().getWindow().getDecorView();
            Object root = ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl");
            ReflectionHelpers.callInstanceMethod(root, "dispatchAppVisibility", ClassParameter.from(boolean.class, true));
            owner.windowFocusChanged(true);
            idle();
            McpConsentActivity activity = owner.get();
            assertFalse(activity.isFinishing());
            assertTrue(activity.hasWindowFocus());
            assertEquals(width, activity.getResources().getConfiguration().screenWidthDp);
            WindowManager.LayoutParams window = activity.getWindow().getAttributes();
            assertEquals("Anchor the floating window at the safe bottom edge",
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, window.gravity);
            assertEquals(R.style.McpConsentWindowAnimations, window.windowAnimations);
            assertBottomAnimations(activity, window.windowAnimations);
            assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, window.width);
            assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, window.height);
            assertEquals(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout(), window.getFitInsetsTypes());
            assertEquals(WindowInsets.Side.all(), window.getFitInsetsSides());
            assertTrue((window.flags & WindowManager.LayoutParams.FLAG_SECURE) != 0);
            assertTrue(decor.getWidth() > width / 2);
            assertTrue(decor.getWidth() <= width);
            assertEquals(scale, activity.getResources().getConfiguration().fontScale, 0f);
            assertEquals(View.VISIBLE, decor.getWindowVisibility());
            ScrollView scroll = activity.findViewById(R.id.mcp_consent_scope_scroll);
            assertNotNull(scroll);
            String requester = activity.getString(R.string.mcp_consent_requester,
                pm.getApplicationLabel(pm.getApplicationInfo(caller.packageName, 0)), caller.packageName);
            String provider = activity.getString(R.string.mcp_consent_provider,
                pm.getApplicationLabel(pm.getServiceInfo(component, 0).applicationInfo), pending.service);
            Button deny = Button.class.cast(text(decor, activity.getString(R.string.mcp_consent_deny)));
            Button allow = Button.class.cast(text(decor, activity.getString(R.string.mcp_consent_allow)));
            String captureName = width == 320 ? "compact-" + (int) scale + "x" : "normal";
            capture(decor, captureName + "-top");
            TextView title = decor.findViewById(android.R.id.title);
            assertNotNull("Platform dialog title", title);
            assertEquals(activity.getString(R.string.mcp_consent_title), title.getText().toString());
            assertFullyVisible(title);
            assertReadableLayout(title);
            assertDecisions(scroll, deny, allow);

            // At 2x, one identity can span multiple screenfuls. Reveal its actual laid-out lines.
            for (String identity : List.of(requester, provider)) {
                TextView label = text(scroll, identity);
                assertEquals(identity, label.createAccessibilityNodeInfo().getText().toString());
                assertReadableLayout(label);
                Layout layout = label.getLayout();
                for (int i = 0; i < layout.getLineCount(); i++) {
                    int top = label.getTotalPaddingTop() + layout.getLineTop(i);
                    int bottom = label.getTotalPaddingTop() + layout.getLineBottom(i);
                    label.requestRectangleOnScreen(new Rect(0, top, label.getWidth(), bottom), true);
                    Rect visible = new Rect();
                    assertTrue(label.getLocalVisibleRect(visible));
                    assertTrue("unreachable identity line " + i + ": " + identity,
                        visible.top <= top && visible.bottom >= bottom);
                }
            }
            if (width == 320) {
                assertTrue("compact fixture must require scrolling",
                    scroll.canScrollVertically(-1) || scroll.canScrollVertically(1));
            }
            scroll.scrollTo(0, scroll.getChildAt(0).getHeight());
            idle();
            if (width == 320) assertTrue(scroll.getScrollY() > 0);
            assertFalse(scroll.canScrollVertically(1));
            McpTool last = tools.get(tools.size() - 1);
            capture(decor, captureName + "-last-scope");
            CheckBox lastScope = CheckBox.class.cast(text(scroll, last.scope));
            assertFullyVisible(lastScope);
            assertFalse(lastScope.isChecked());
            assertTrue(lastScope.createAccessibilityNodeInfo().isCheckable());
            assertFalse(allow.isEnabled());
            assertDecisions(scroll, deny, allow);

            lastScope.performClick();
            assertTrue(lastScope.isChecked());
            assertTrue(allow.isEnabled());
            assertTrue(lastScope.requestFocusFromTouch());
            assertSame(lastScope, decor.findFocus());
            tab(decor, false);
            assertSame("Tab from the final permission reaches Deny", deny, decor.findFocus());
            tab(decor, false);
            assertSame("Tab from Deny reaches Allow", allow, decor.findFocus());
            tab(decor, true);
            assertSame("Shift+Tab returns to Deny", deny, decor.findFocus());
            assertSameOffer(pending, current(pending));
            assertFalse(grants.read(pending.service, caller).permits(last));
            assertTrue(allow.getFilterTouchesWhenObscured());
            if (approve) {
                assertTrue(allow.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                assertTrue(activity.isFinishing());
                assertEquals(Activity.RESULT_OK, shadowOf(activity).getResultCode());
                assertTrue(grants.read(pending.service, caller).permits(last));
                assertThrows(SecurityException.class, () -> current(pending));
            }
        } finally {
            if (owner != null) owner.pause().stop().destroy();
            RuntimeEnvironment.setFontScale(originalScale);
        }
    }

    private static void assertBottomAnimations(Activity activity, int style) {
        var attributes = activity.obtainStyledAttributes(style, new int[]{
            android.R.attr.windowEnterAnimation, android.R.attr.windowExitAnimation});
        try {
            assertTranslation(activity, attributes.getResourceId(0, 0), 100f, 0f);
            assertTranslation(activity, attributes.getResourceId(1, 0), 0f, 100f);
        } finally {
            attributes.recycle();
        }
    }

    private static void assertTranslation(Activity activity, int resId, float fromY, float toY) {
        assertNotEquals(0, resId);
        Animation animation = AnimationUtils.loadAnimation(activity, resId);
        animation.initialize(200, 100, 320, 480);
        assertTrue(animation.getDuration() > 0);
        animation.setStartTime(1);
        Transformation frame = new Transformation();
        float[] point = {0f, 0f};
        animation.getTransformation(1, frame);
        frame.getMatrix().mapPoints(point);
        assertArrayEquals(new float[]{0f, fromY}, point, 0.01f);
        frame.clear();
        point[0] = point[1] = 0f;
        animation.getTransformation(1 + animation.getDuration(), frame);
        frame.getMatrix().mapPoints(point);
        assertArrayEquals(new float[]{0f, toY}, point, 0.01f);
    }

    private static TextView text(View view, String value) {
        if (view instanceof TextView label && value.contentEquals(label.getText())) return label;
        if (view instanceof ViewGroup parent) {
            for (int i = 0; i < parent.getChildCount(); i++) {
                TextView match = text(parent.getChildAt(i), value);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static void assertReadableLayout(TextView view) {
        Layout layout = view.getLayout();
        assertNotNull("measured text", layout);
        int width = view.getWidth() - view.getCompoundPaddingLeft() - view.getCompoundPaddingRight();
        int height = view.getHeight() - view.getCompoundPaddingTop() - view.getCompoundPaddingBottom();
        assertTrue("vertically clipped label " + view.getText(), layout.getHeight() <= height);
        for (int i = 0; i < layout.getLineCount(); i++) {
            assertEquals("ellipsized label " + view.getText(), 0, layout.getEllipsisCount(i));
            assertTrue("horizontally clipped label " + view.getText(), layout.getLineMax(i) <= width + 1f);
        }
    }

    private static Rect assertFullyVisible(View view) {
        assertNotNull(view);
        Rect rect = new Rect();
        assertTrue(view.isShown() && view.getGlobalVisibleRect(rect));
        assertEquals("clipped width", view.getWidth(), rect.width());
        assertEquals("clipped height", view.getHeight(), rect.height());
        return rect;
    }

    private static void assertDecisions(ScrollView scroll, Button deny, Button allow) {
        Rect viewport = assertFullyVisible(scroll);
        Rect first = assertFullyVisible(deny);
        Rect second = assertFullyVisible(allow);
        assertFalse("decision targets overlap", Rect.intersects(first, second));
        assertTrue("scope viewport overlaps decisions", viewport.bottom <= Math.min(first.top, second.top));
        int minimum = Math.round(48 * scroll.getResources().getDisplayMetrics().density);
        for (Button button : List.of(deny, allow)) {
            assertTrue(button.getText() + " target below 48dp", button.getWidth() >= minimum && button.getHeight() >= minimum);
            assertReadableLayout(button);
            AccessibilityNodeInfo node = button.createAccessibilityNodeInfo();
            assertEquals(button.getLayout().getText().toString(), node.getText().toString());
            assertEquals(button.isEnabled(), node.isEnabled());
            if (button.isEnabled()) {
                assertTrue(node.isFocusable() && node.isClickable());
                assertTrue(node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK));
            }
        }
    }

    private static void tab(View decor, boolean reverse) {
        // ViewRootImpl performs framework focus navigation after the Activity receives the key.
        Object root = ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl");
        assertNotNull(root);
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            KeyEvent event = new KeyEvent(down, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_TAB,
                0, reverse ? KeyEvent.META_SHIFT_ON : 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                InputDevice.SOURCE_KEYBOARD);
            ReflectionHelpers.callInstanceMethod(root, "dispatchInputEvent", ClassParameter.from(InputEvent.class, event));
            idle();
        }
    }

    private static void idle() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64)); }

    private static void capture(View decor, String name) throws Exception {
        String directory = System.getenv("MCP_CONSENT_RENDER_DIR");
        if (directory == null || directory.isEmpty()) return;
        Path file = Files.createDirectories(Path.of(directory)).resolve(name + ".png");
        Bitmap image = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
        try (OutputStream out = Files.newOutputStream(file)) {
            decor.draw(new Canvas(image));
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, out));
        } finally { image.recycle(); }
    }
}
