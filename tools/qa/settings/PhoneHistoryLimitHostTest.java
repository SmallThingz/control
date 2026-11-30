package dev.aicore.app.phone;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;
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
import smallthingz.ui.reverb.ReverbEnvironment;

import static org.junit.Assert.*;

/** Exercise the real Reverb slider, including its phase-input subtree in a scrolling Settings page. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, qualifiers = "en-rUS-w320dp-h568dp-port-mdpi",
    instrumentedPackages = {"smallthingz.ui.animation.view"})
public class PhoneHistoryLimitHostTest {
    @Test public void pointerKeyboardAndAccessibilityStageOnlyWhileAdmitted() {
        var controller = Robolectric.buildActivity(Activity.class).setup().visible();
        var activity = controller.get();
        var draft = new SettingsThemeDraft<Integer>();
        var allowed = new boolean[] {true};
        var events = new ArrayList<Integer>();
        var setting = new PhoneHistoryLimitSetting[1];
        setting[0] = new PhoneHistoryLimitSetting(activity, new ReverbEnvironment(activity, false).forSettings(),
            () -> allowed[0], value -> {
                events.add(value);
                draft.select(value, 4096);
                setting[0].bind(draft.displayed(4096), true);
                return Unit.INSTANCE;
            });
        try {
            var scroll = new ScrollView(activity);
            activity.setContentView(scroll);
            scroll.addView(setting[0].getRow());
            setting[0].bind(4096, true);
            controller.windowFocusChanged(true);
            settle();
            View slider = scroll.findViewWithTag("tool-history-limit-slider");
            assertEquals("4,096", slider.createAccessibilityNodeInfo().getStateDescription().toString());
            View step = scroll.findViewWithTag("tool-history-limit-step");
            assertTrue(step.requestFocusFromTouch());
            assertTrue(activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)));
            activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT));
            assertEquals(Integer.valueOf(8192), draft.getSelected());

            View pointerRoot = (View) slider.getParent();
            long down = SystemClock.uptimeMillis();
            for (int action : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                var event = MotionEvent.obtain(down, down + action, action, 1f, pointerRoot.getHeight() / 2f, 0);
                try { assertTrue(pointerRoot.dispatchTouchEvent(event)); }
                finally { event.recycle(); }
            }
            assertEquals(Integer.valueOf(256), draft.getSelected());

            var args = new Bundle();
            args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 65536f);
            slider.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), args);
            assertEquals(List.of(8192, 256, 65536), events);
            assertEquals("65,536", setting[0].getRow().getValueView().getText().toString());

            allowed[0] = false;
            slider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null);
            assertEquals(Integer.valueOf(65536), draft.getSelected());
            draft.discard();
            setting[0].bind(draft.displayed(4096), false);
            assertFalse(slider.isEnabled());
            assertEquals("4,096", setting[0].getRow().getValueView().getText().toString());
        } finally {
            setting[0].close();
            controller.pause().stop().destroy();
        }
    }

    @Test public void committedReaderFollowsApplyAndUsesOriginalDuringRollback() throws Exception {
        var context = RuntimeEnvironment.getApplication();
        var draft = new SettingsThemeDraft<Integer>();
        assertEquals(4096, ControlImportKt.phoneHistoryLimit(context));
        draft.select(8192, 4096);
        assertEquals(4096, ControlImportKt.phoneHistoryLimit(context));
        ControlImportKt.persistPhoneSettings(context, null, null, null, null, Map.of(), null,
            null, null, null, null, draft.getSelected());
        assertEquals(8192, ControlImportKt.phoneHistoryLimit(context));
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

    private static void settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100));
    }
}
