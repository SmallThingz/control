package dev.aicore.app.phone;

import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;
import dev.aicore.app.R;
import java.io.File;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import kotlin.Unit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import smallthingz.ui.components.NativeGroupLayout;
import smallthingz.ui.components.NativeThemeMode;
import smallthingz.ui.reverb.ReverbControlScreenSections;
import smallthingz.ui.reverb.ReverbEnvironment;

import static org.junit.Assert.*;

/** Exercise the real Reverb slider, including its phase-input subtree in a scrolling Settings page. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, qualifiers = "en-rUS-w320dp-h568dp-port-mdpi",
    instrumentedPackages = {"smallthingz.ui.animation.view"})
public class PhoneHistoryLimitHostTest {
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test public void pointerKeyboardAndAccessibilityStageOnlyWhileAdmitted() throws Exception {
        var controller = Robolectric.buildActivity(Activity.class).setup().visible();
        var activity = controller.get();
        var draft = new SettingsThemeDraft<Integer>();
        var allowed = new boolean[] {true};
        var events = new ArrayList<Integer>();
        var setting = new PhoneHistoryLimitSetting[1];
        var environment = new ReverbEnvironment(activity, false).forSettings();
        setting[0] = new PhoneHistoryLimitSetting(activity, environment,
            () -> allowed[0], value -> {
                events.add(value);
                draft.select(value, 4096);
                setting[0].bind(draft.displayed(4096), true);
                return Unit.INSTANCE;
            });
        try {
            var scroll = new ScrollView(activity);
            activity.setContentView(scroll);
            var style = new PhoneStyle(activity, NativeThemeMode.LIGHT);
            var requests = style.toggle(activity.getString(R.string.rc_settings_agent_requests), checked -> Unit.INSTANCE);
            var overlay = style.toggle(activity.getString(R.string.rc_settings_agent_overlays), checked -> Unit.INSTANCE);
            var notifications = new View(activity);
            var overlayPermission = new View(activity);
            notifications.setMinimumHeight(48);
            overlayPermission.setMinimumHeight(48);
            var section = new ReverbControlScreenSections(activity, environment).requests(
                activity.getString(R.string.rc_settings_agent_notifications), requests, notifications,
                setting[0].below(overlay), overlayPermission);
            scroll.addView(section);
            setting[0].bind(4096, true);
            controller.windowFocusChanged(true);
            var rows = (ViewGroup) overlay.getParent();
            var preferences = (ViewGroup) requests.getParent();
            assertTrue(preferences.getParent() instanceof NativeGroupLayout);
            assertSame(requests, preferences.getChildAt(0));
            assertSame(rows, preferences.getChildAt(1));
            assertSame(overlay, rows.getChildAt(0));
            assertSame(setting[0].getRow(), rows.getChildAt(1));
            assertFalse(((NativeGroupLayout.LayoutParams) requests.getLayoutParams()).getDividerTop());
            assertTrue(((NativeGroupLayout.LayoutParams) rows.getLayoutParams()).getDividerTop());
            assertFalse(((NativeGroupLayout.LayoutParams) overlay.getLayoutParams()).getDividerTop());
            assertTrue(((NativeGroupLayout.LayoutParams) setting[0].getRow().getLayoutParams()).getDividerTop());
            assertSame(section, notifications.getParent());
            assertSame(section, overlayPermission.getParent());
            settle();
            var group = (View) preferences.getParent();
            assertTrue(group.getHeight() > 0 && group.getBottom() <= notifications.getTop());
            assertTrue(notifications.getBottom() <= overlayPermission.getTop());
            notifications.setVisibility(View.GONE);
            overlayPermission.setVisibility(View.GONE);
            settle();
            assertEquals(overlay.getBottom(), setting[0].getRow().getTop());
            assertEquals(rows.getHeight(), setting[0].getRow().getBottom());
            assertEquals(rows.getWidth(), setting[0].getRow().getWidth());
            assertEquals(rows.getWidth(), overlay.getWidth());
            var joinedRow = setting[0].getRow();
            assertNotNull(joinedRow.getForeground());
            var seam = Bitmap.createBitmap(joinedRow.getWidth(), 2, Bitmap.Config.ARGB_8888);
            try {
                joinedRow.getForeground().draw(new Canvas(seam));
                assertNotEquals(0, seam.getPixel(seam.getWidth() / 2, 0));
                assertEquals(0, seam.getPixel(seam.getWidth() / 2, 1));
            } finally { seam.recycle(); }
            String title = activity.getString(R.string.rc_settings_tool_history_limit);
            assertEquals("Tool call history limit", title);
            assertTrue(setting[0].getRow().getTitleView().isShown());
            assertEquals(title, setting[0].getRow().getTitleView().getText().toString());
            View slider = scroll.findViewWithTag("tool-history-limit-slider");
            assertEquals(title, slider.getContentDescription());
            String imagePath = System.getProperty("control.history.group.png");
            if (imagePath != null) {
                Bitmap bitmap = Bitmap.createBitmap(section.getWidth(), section.getHeight(), Bitmap.Config.ARGB_8888);
                try (var output = Files.newOutputStream(java.nio.file.Path.of(imagePath))) {
                    Canvas canvas = new Canvas(bitmap);
                    var backdrop = style.background(false);
                    backdrop.setBounds(0, 0, bitmap.getWidth(), bitmap.getHeight());
                    backdrop.draw(canvas);
                    section.draw(canvas);
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output));
                } finally {
                    bitmap.recycle();
                }
            }
            assertEquals("4,096", slider.createAccessibilityNodeInfo().getStateDescription().toString());
            View step = scroll.findViewWithTag("tool-history-limit-step");
            assertTrue(step.requestFocusFromTouch());
            assertTrue(activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT));
            assertEquals(Integer.valueOf(8192), draft.getSelected());

            View pointerRoot = (View) slider.getParent();
            assertTrue(slider.getWidth() > 0 && slider.getHeight() > 0);
            assertEquals(slider.getWidth(), pointerRoot.getWidth());
            assertEquals(slider.getHeight(), pointerRoot.getHeight());
            tap(pointerRoot, 1f);
            assertEquals(Integer.valueOf(256), draft.getSelected());

            var args = new Bundle();
            args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 65536f);
            slider.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), args);
            assertEquals(List.of(8192, 256, 65536), events);
            assertEquals("65,536", setting[0].getRow().getValueView().getText().toString());

            section.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
            settle();
            assertEquals(View.LAYOUT_DIRECTION_RTL, step.getLayoutDirection());
            assertTrue(step.requestFocusFromTouch());
            assertTrue(activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT));
            assertEquals(Integer.valueOf(32768), draft.getSelected());

            long drag = SystemClock.uptimeMillis();
            float width = pointerRoot.getWidth();
            touch(pointerRoot, drag, drag, MotionEvent.ACTION_DOWN, 1f);
            touch(pointerRoot, drag, drag + 16, MotionEvent.ACTION_MOVE, width / 2f);
            int midpoint = draft.displayed(4096);
            touch(pointerRoot, drag, drag + 32, MotionEvent.ACTION_MOVE, width - 1f);
            touch(pointerRoot, drag, drag + 48, MotionEvent.ACTION_UP, width - 1f);
            int dragged = draft.displayed(4096);
            assertTrue("Rightward RTL drag lowers the capacity", dragged < midpoint);
            assertEquals(dragged, PhoneHistoryLimit.INSTANCE.capacity(PhoneHistoryLimit.INSTANCE.step(dragged)));
            String value = java.text.NumberFormat.getIntegerInstance(
                activity.getResources().getConfiguration().getLocales().get(0)).format(dragged);
            assertEquals(value, setting[0].getRow().getValueView().getText().toString());

            Rect visible = new Rect();
            assertTrue(pointerRoot.getGlobalVisibleRect(visible));
            assertEquals(pointerRoot.getWidth(), visible.width());
            assertEquals(pointerRoot.getHeight(), visible.height());
            tap(pointerRoot, width - 1f);
            assertEquals(Integer.valueOf(256), draft.getSelected());
            assertEquals("256", setting[0].getRow().getValueView().getText().toString());
            assertEquals("256", slider.createAccessibilityNodeInfo().getStateDescription().toString());
            tap(pointerRoot, 1f);
            assertEquals(Integer.valueOf(65536), draft.getSelected());
            assertEquals("65,536", setting[0].getRow().getValueView().getText().toString());
            assertEquals("65,536", slider.createAccessibilityNodeInfo().getStateDescription().toString());

            allowed[0] = false;
            int admittedEvents = events.size();
            slider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null);
            assertEquals(admittedEvents, events.size());
            assertEquals(Integer.valueOf(65536), draft.getSelected());
            draft.discard();
            setting[0].bind(draft.displayed(4096), false);
            assertFalse(slider.isEnabled());
            allowed[0] = true;
            assertFalse(slider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
            assertEquals(admittedEvents, events.size());
            assertEquals("4,096", setting[0].getRow().getValueView().getText().toString());
        } finally {
            setting[0].close();
            controller.pause().stop().destroy();
        }
    }

    @Test public void committedReaderFollowsApplyAndUsesOriginalDuringRollback() throws Exception {
        var context = RuntimeEnvironment.getApplication();
        // An older install or imported backup can retain browser preferences after the picker is gone.
        var targetPrefs = context.getSharedPreferences("rc.target-selection", android.content.Context.MODE_PRIVATE);
        var revision = "763bebc9e4de442d87aba5c1a583c286";
        assertTrue(targetPrefs.edit().putString("browser_backend_package", "com.example.browser")
            .putBoolean("browser_disable_builtin", false).putString("browser_backend_revision", revision).commit());
        var sitePrefs = BrowserContentBackupKt.browserContentPreferences(context);
        assertTrue(sitePrefs.edit().putBoolean("javascript", false).commit());
        var savedTargets = Map.copyOf(targetPrefs.getAll());
        var savedContent = Map.copyOf(sitePrefs.getAll());
        var draft = new SettingsThemeDraft<Integer>();
        assertEquals(4096, ControlImportKt.phoneHistoryLimit(context));
        draft.select(8192, 4096);
        assertEquals(4096, ControlImportKt.phoneHistoryLimit(context));
        ControlImportKt.persistPhoneSettings(context, null, null, null, null, Map.of(), null,
            null, null, null, null, draft.getSelected(), null);
        assertEquals(8192, ControlImportKt.phoneHistoryLimit(context));
        assertEquals(savedTargets, targetPrefs.getAll());
        assertEquals(savedContent, sitePrefs.getAll());
        assertEquals(8192, ControlImportKt.controlSettingsBackup(context, null).getInt("scriptHistoryLimit"));

        var journal = ControlImportKt.pendingSettingsImport(context);
        assertTrue(journal.mkdir());
        try {
            Files.writeString(new File(journal, "original.json").toPath(),
                "{\"scriptHistoryLimit\":2048,\"browserBackend\":\"com.android.chrome\"}");
            assertTrue(new File(journal, "rollback").createNewFile());
            var poll = ControlImportKt.phonePollSettings(context, true, true);
            assertEquals(Integer.valueOf(2048), poll.getHistoryLimit());
            assertEquals("com.android.chrome", poll.getBrowser().getPackageName());
            assertNull(ControlImportKt.phonePollSettings(context, true, false).getHistoryLimit());
        } finally {
            ControlImportKt.removeControlTree(journal);
        }
    }

    private static void tap(View target, float x) {
        long down = SystemClock.uptimeMillis();
        touch(target, down, down, MotionEvent.ACTION_DOWN, x);
        touch(target, down, down + 16, MotionEvent.ACTION_UP, x);
    }

    private static void touch(View target, long down, long time, int action, float x) {
        var event = MotionEvent.obtain(down, time, action, x, target.getHeight() / 2f, 0);
        try { assertTrue(target.dispatchTouchEvent(event)); }
        finally { event.recycle(); }
    }

    private static void settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100));
    }
}
