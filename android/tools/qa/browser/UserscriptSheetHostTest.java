package dev.aicore.app.phone.browser;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.view.View;
import android.view.MotionEvent;
import dev.aicore.app.R;
import dev.aicore.app.phone.PersonalAppsRepositorySettingsKt;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import dev.aicore.app.phone.PhoneStyle;
import java.time.Duration;
import kotlin.Unit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;
import smallthingz.ui.components.NativeMaterialButtonView;
import smallthingz.ui.components.NativeThemeMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, qualifiers = "en-rUS-w360dp-h720dp-mdpi",
    instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class UserscriptSheetHostTest {
    @Test public void menuTapsReachBothEndsOfTheRow() {
        try (var owner = Robolectric.buildActivity(Activity.class).setup().visible().windowFocusChanged(true)) {
            Activity activity = owner.get();
            PhoneStyle style = new PhoneStyle(activity, NativeThemeMode.DARK);
            int[] clicks = {0};
            var row = PersonalAppsRepositorySettingsKt.settingsAction(activity, style,
                R.string.control_sync, R.drawable.rc_material_refresh, () -> { clicks[0]++; return Unit.INSTANCE; });
            try {
                FrameLayout host = new FrameLayout(activity);
                host.addView(row, -1, -2);
                activity.setContentView(host);
                settle(activity.getWindow().getDecorView());
                assertTrue(row.getHeight() >= 48);
                for (int x : new int[]{4, row.getWidth() - 4}) {
                    long down = android.os.SystemClock.uptimeMillis();
                    for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                        MotionEvent event = MotionEvent.obtain(down, down + action * 25, action,
                            x, row.getHeight() / 2f, 0);
                        try { assertTrue(row.dispatchTouchEvent(event)); } finally { event.recycle(); }
                    }
                    settle(host);
                }
                assertEquals(2, clicks[0]);
            } finally { row.close(); }
        }
    }
    @Test public void lightSyncSheet() { checkSheet(NativeThemeMode.LIGHT); }
    @Test public void darkSyncSheet() { checkSheet(NativeThemeMode.DARK); }

    private void checkSheet(NativeThemeMode mode) {
        try (var owner = Robolectric.buildActivity(Activity.class).setup().visible().windowFocusChanged(true)) {
            Activity activity = owner.get();
            FrameLayout anchor = new FrameLayout(activity);
            activity.setContentView(anchor);
            settle(activity.getWindow().getDecorView());
            var scripts = new BrowserUserscripts(activity, new PhoneStyle(activity, mode), anchor);
            scripts.pull(() -> Unit.INSTANCE);
            Dialog sheet = ShadowDialog.getLatestDialog();
            assertNotNull(sheet);
            assertTrue(sheet.isShowing());
            View window = sheet.getWindow().getDecorView();
            settle(window);
            assertTrue("Expected shared sheet actions", checkActions(window) >= 2);
            activity.setContentView(new FrameLayout(activity));
            settle(activity.getWindow().getDecorView());
            assertFalse("Detached host kept the token form alive", sheet.isShowing());
        }
    }

    private int checkActions(View view) {
        if (view.getVisibility() != View.VISIBLE) return 0;
        if (view instanceof NativeMaterialButtonView && view.getWidth() > 90) {
            assertTrue("Thin sheet action measured " + view.getHeight(), view.getHeight() >= 56);
            return 1;
        }
        int count = 0;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) count += checkActions(group.getChildAt(i));
        }
        return count;
    }

    private void settle(View view) {
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(350));
        view.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 360, 720);
    }
}
