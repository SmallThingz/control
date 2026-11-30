package dev.aicore.app.phone;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import dev.aicore.app.R;
import java.io.FileOutputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import kotlin.Unit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;
import smallthingz.ui.components.NativeMergedActionLayout;
import smallthingz.ui.components.NativeThemeMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, qualifiers = "en-rUS-w320dp-h568dp-port-mdpi",
    instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PhoneHomeIntegrationsHostTest {
    @Test public void mergedActionsBadgeBackAndFocusRemainIndependent() throws Exception {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false);
        var owner = Robolectric.buildActivity(Activity.class).setup().visible();
        Activity activity = owner.get();
        var style = new PhoneStyle(activity, NativeThemeMode.LIGHT);
        var frame = new FrameLayout(activity);
        var events = new ArrayList<String>();
        PhoneHomeHeader[] home = new PhoneHomeHeader[1];
        View destination = PhoneHomeHeaderKt.integrationsHeader(activity, style, () -> {
            events.add("back");
            frame.getChildAt(1).setVisibility(View.GONE);
            home[0].setVisibility(View.VISIBLE);
            home[0].requestIntegrationsFocus();
            return Unit.INSTANCE;
        });
        home[0] = new PhoneHomeHeader(activity, style,
            () -> { assertTrue(home[0].openAbout()); return Unit.INSTANCE; },
            () -> { events.add("browser"); return Unit.INSTANCE; },
            () -> {
                events.add("integrations");
                home[0].setVisibility(View.GONE);
                destination.setVisibility(View.VISIBLE);
                return Unit.INSTANCE;
            },
            () -> { events.add("settings"); return Unit.INSTANCE; });
        try {
            frame.addView(home[0], new FrameLayout.LayoutParams(-1, -2));
            frame.addView(destination, new FrameLayout.LayoutParams(-1, -2));
            destination.setVisibility(View.GONE);
            activity.setContentView(frame);
            home[0].showBrowser(true);
            owner.windowFocusChanged(true);
            settle();
            View plug = action(home[0], R.string.rc_settings_integrations);
            View settings = action(home[0], R.string.rc_settings_title);
            View badge = action(home[0], R.string.rc_about_control);
            Rect badgeRect = bounds(badge);
            assertEquals(bounds(home[0]).centerX(), badgeRect.centerX());
            assertTrue(badgeRect.right <= bounds(plug).left);
            assertSame(plug.getParent(), settings.getParent());
            var group = (ViewGroup) plug.getParent();
            assertSame(plug, group.getChildAt(0));
            assertSame(settings, group.getChildAt(1));
            ViewGroup surface = (ViewGroup) group.getParent();
            assertTrue(surface.getParent() instanceof NativeMergedActionLayout);
            assertSame(surface, ((NativeMergedActionLayout) surface.getParent()).getActionSurface());
            assertEquals(bounds(plug).right, bounds(settings).left);
            assertEquals(bounds(plug).top, bounds(settings).top);
            assertTrue(bounds(plug).width() >= 48 && bounds(settings).width() >= 48);
            String image = System.getProperty("control.home.image");
            if (image != null) {
                Bitmap bitmap = Bitmap.createBitmap(home[0].getWidth(), home[0].getHeight(), Bitmap.Config.ARGB_8888);
                home[0].draw(new Canvas(bitmap));
                try (var output = new FileOutputStream(image)) {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output));
                } finally { bitmap.recycle(); }
            }

            click(action(home[0], R.string.rc_open_browser));
            click(settings);
            assertFalse("Keyboard mode required for focus restoration", settings.isInTouchMode());
            assertTrue("Settings exposes a focusable target", settings.isFocusable());
            assertTrue("Can return focus to the Settings segment", home[0].requestSettingsFocus());
            assertTrue(settings.isFocused());
            click(plug);
            assertFalse(home[0].isShown());
            click(action(destination, R.string.rc_back_to_control));
            assertTrue(home[0].isShown());
            assertTrue(plug.isFocused());
            assertEquals(List.of("browser", "settings", "integrations", "back"), events);

            home[0].showBrowser(false);
            settle();
            assertTrue(namedActions(home[0], R.string.rc_open_browser).isEmpty());
            assertSame(settings, action(home[0], R.string.rc_settings_title));
            assertSame(plug, action(home[0], R.string.rc_settings_integrations));
            click(badge);
            Dialog about = ShadowDialog.getLatestDialog();
            assertNotNull(about);
            assertTrue(about.isShowing());
            assertTrue(home[0].openAbout());
            assertSame(about, ShadowDialog.getLatestDialog());
            about.onBackPressed();
            settle();
            owner.windowFocusChanged(true);
            settle();
            assertFalse(about.isShowing());
            assertTrue(badge.isFocused());
            click(badge);
            Dialog reopened = ShadowDialog.getLatestDialog();
            assertNotSame(about, reopened);
            assertTrue(reopened.isShowing());
            frame.removeView(home[0]);
            assertFalse(reopened.isShowing());
        } finally {
            owner.pause().stop().destroy();
        }
    }

    private static void click(View view) {
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        settle();
    }

    private static View action(View root, int label) {
        List<View> matches = namedActions(root, label);
        assertEquals(root.getContext().getString(label), 1, matches.size());
        return matches.get(0);
    }

    private static List<View> namedActions(View root, int label) {
        var matches = new ArrayList<View>();
        if (!root.isShown()) return matches;
        AccessibilityNodeInfo node = root.createAccessibilityNodeInfo();
        if (node != null) {
            if (node.isClickable() && node.isEnabled() && node.isVisibleToUser() &&
                root.getContext().getString(label).contentEquals(
                    node.getContentDescription() == null ? "" : node.getContentDescription())) matches.add(root);
            node.recycle();
        }
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); ++i) matches.addAll(namedActions(group.getChildAt(i), label));
        }
        return matches;
    }

    private static Rect bounds(View view) {
        Rect result = new Rect();
        assertTrue(view.getGlobalVisibleRect(result));
        return result;
    }

    private static void settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
    }
}
