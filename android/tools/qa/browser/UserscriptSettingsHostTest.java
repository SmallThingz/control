package dev.aicore.app.phone.browser;

import android.app.Activity;
import android.app.Application;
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
import org.robolectric.shadows.ShadowLooper;
import smallthingz.ui.components.NativeToggleRow;
import smallthingz.ui.components.NativeThemeMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, qualifiers = "en-rUS-w360dp-h720dp-mdpi",
    instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class UserscriptSettingsHostTest {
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
    @Test public void searchUsesWindowDropdownAndReleasesOverlay() {
        for (var mode : new NativeThemeMode[]{NativeThemeMode.LIGHT, NativeThemeMode.DARK}) {
            try (var owner = Robolectric.buildActivity(Activity.class).setup().visible().windowFocusChanged(true)) {
                Activity activity = owner.get();
                var screen = new BrowserSettings(activity, new PhoneStyle(activity, mode),
                    R.string.browser_search_engine, () -> Unit.INSTANCE);
                try {
                    BrowserSearchEngine[] current = {BrowserSearchEngine.BRAVE};
                    screen.searchEngine(() -> current[0], engine -> {
                        current[0] = engine;
                        screen.bindDraft(true, () -> Unit.INSTANCE, () -> Unit.INSTANCE);
                        return Unit.INSTANCE;
                    });
                    activity.setContentView(screen);
                    View root = activity.getWindow().getDecorView();
                    settle(root);
                    View field = dropdown(screen);
                    assertNotNull(field);
                    assertTrue(field.getHeight() >= 48);
                    checkDropdownIcons((ViewGroup)field);
                    ViewGroup host = activity.findViewById(android.R.id.content);
                    int baseline = host.getChildCount();
                    for (int x : new int[]{4, field.getWidth() - 4}) {
                        long down = android.os.SystemClock.uptimeMillis();
                        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                            MotionEvent event = MotionEvent.obtain(down, down + action * 25, action,
                                x, field.getHeight() / 2f, 0);
                            try { assertTrue(field.dispatchTouchEvent(event)); } finally { event.recycle(); }
                        }
                        settle(root);
                        assertTrue(screen.getDropdownExpanded());
                        assertTrue(host.getChildCount() > baseline);
                        if (x == 4) {
                            assertTrue(host.dispatchKeyEvent(new android.view.KeyEvent(
                                android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN)));
                            settle(root);
                        }
                        assertEquals(BrowserSearchEngine.DUCKDUCKGO, current[0]);
                        screen.dismissDropdown();
                        settle(root);
                        assertFalse(screen.getDropdownExpanded());
                        assertEquals(baseline, host.getChildCount());
                    }
                } finally { screen.close(); }
            }
        }
    }

    private void checkDropdownIcons(ViewGroup field) {
        int icons = 0;
        for (int i = 0; i < field.getChildCount(); i++) {
            View child = field.getChildAt(i);
            if (child instanceof smallthingz.ui.components.NativeDecorativeIconView) {
                assertTrue(child.getWidth() > 0);
                assertFalse(child.isClickable());
                icons++;
            }
        }
        assertEquals("Leading icon and dropdown arrow", 2, icons);
    }

    private View dropdown(View view) {
        if (view instanceof smallthingz.ui.components.NativeDropdown<?>) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View match = dropdown(group.getChildAt(i));
                if (match != null) return match;
            }
        }
        return null;
    }

    @Test public void lightSyncPage() { checkPage(NativeThemeMode.LIGHT); }
    @Test public void darkSyncPage() { checkPage(NativeThemeMode.DARK); }

    private void checkPage(NativeThemeMode mode) {
        try (var owner = Robolectric.buildActivity(Activity.class).setup().visible().windowFocusChanged(true)) {
            Activity activity = owner.get();
            FrameLayout anchor = new FrameLayout(activity);
            activity.setContentView(anchor);
            settle(activity.getWindow().getDecorView());
            var scripts = new BrowserUserscripts(activity, new PhoneStyle(activity, mode), anchor);
            View body = scripts.syncView(() -> Unit.INSTANCE);
            anchor.addView(body);
            settle(activity.getWindow().getDecorView());
            assertTrue(body.isAttachedToWindow());
            assertEquals("Auto-sync and data consent", 2, checkActions(body));
            assertNull(org.robolectric.shadows.ShadowDialog.getLatestDialog());
            int[] rendererLosses = {0};
            var manager = scripts.managerView(null, () -> Unit.INSTANCE,
                () -> { rendererLosses[0]++; return Unit.INSTANCE; });
            assertFalse(manager.getSettings().getAllowFileAccess());
            assertFalse(manager.getSettings().getAllowContentAccess());
            assertTrue(manager.getSettings().getBlockNetworkLoads());
            // Robolectric lacks WEB_MESSAGE_LISTENER. Verify the offline fallback.
            var fallback = org.robolectric.Shadows.shadowOf(manager).getLastLoadDataWithBaseURL();
            assertTrue(fallback.baseUrl.startsWith("https://control.invalid/manager.html?"));
            assertTrue(fallback.data.contains("Update Android System WebView"));
            anchor.addView(manager);
            settle(activity.getWindow().getDecorView());
            assertTrue(manager.isAttachedToWindow());
            var client = manager.getWebViewClient();
            var loss = new android.webkit.RenderProcessGoneDetail() {
                @Override public boolean didCrash() { return true; }
                @Override public int rendererPriorityAtExit() { return 0; }
            };
            assertTrue(client.onRenderProcessGone(manager, loss));
            assertNull(manager.getParent());
            assertEquals(1, rendererLosses[0]);
            // A duplicate callback cannot retire the owner twice.
            assertTrue(client.onRenderProcessGone(manager, loss));
            assertEquals(1, rendererLosses[0]);
        }
    }

    private int checkActions(View view) {
        if (view.getVisibility() != View.VISIBLE) return 0;
        if (view instanceof NativeToggleRow && view.getWidth() > 90) {
            assertTrue("Thin sync action measured " + view.getHeight(), view.getHeight() >= 48);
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
