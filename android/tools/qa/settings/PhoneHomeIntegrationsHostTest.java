package dev.aicore.app.phone;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.window.BackEvent;
import android.window.OnBackAnimationCallback;
import dev.aicore.app.R;
import java.io.FileOutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import kotlin.Unit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.util.ReflectionHelpers;
import smallthingz.ui.components.NativeMergedActionLayout;
import smallthingz.ui.components.NativeThemeMode;
import smallthingz.ui.graphics.NoiseDrawable;
import smallthingz.ui.reverb.ReverbIcon;
import smallthingz.ui.reverb.ReverbIconDrawable;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, qualifiers = "en-rUS-w320dp-h568dp-port-mdpi",
    instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PhoneHomeIntegrationsHostTest {
    @Test
    @Config(shadows = {NoPrivateBootstrap.class, NoRoot.class, IdleBridge.class})
    public void suggestionsFollowDraftAndReleaseOnClear() {
        var app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("rc.onboarding", 0).edit().putBoolean("complete", true).commit();
        var owner = Robolectric.buildActivity(PhoneActivity.class).setup().visible().windowFocusChanged(true);
        try {
            settle();
            PhoneActivity activity = owner.get();
            click(action(activity.getWindow().getDecorView(), R.string.rc_open_browser));
            View browser = ReflectionHelpers.getField(activity, "browser");
            dev.aicore.app.phone.browser.BrowserHistory history = ReflectionHelpers.getField(browser, "localHistory");
            history.record("https://example.org/kotlin", "Kotlin examples");
            android.widget.EditText address = ReflectionHelpers.getField(browser, "address");
            assertTrue(address.requestFocus());
            address.setText("kot");
            settle();
            View suggestions = ReflectionHelpers.getField(browser, "suggestions");
            assertNotNull(suggestions);
            assertTrue(suggestions.isShown());
            List<?> rows = ReflectionHelpers.getField(browser, "suggestionRows");
            assertEquals(3, rows.size());
            address.setText("");
            settle();
            assertFalse(suggestions.isAttachedToWindow());
            assertTrue(rows.isEmpty());
            assertEquals(1, history.recent(80).size());
        } finally { owner.pause().stop().destroy(); }
    }

    @Test
    @Config(shadows = {NoPrivateBootstrap.class, NoRoot.class, IdleBridge.class})
    public void browserDropdownsConsumeBackBeforeLeavingSettings() {
        var app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("rc.onboarding", 0).edit().putBoolean("complete", true).commit();
        var owner = Robolectric.buildActivity(PhoneActivity.class).setup().visible().windowFocusChanged(true);
        try {
            settle();
            PhoneActivity activity = owner.get();
            View window = activity.getWindow().getDecorView();
            click(action(window, R.string.rc_settings_title));
            click(action(window, R.string.rc_open_browser));
            smallthingz.ui.common.DropdownGroup group = ReflectionHelpers.getField(activity, "browserDropdowns");
            for (String name : new String[]{"searchChoice", "filterInterval"}) {
                smallthingz.ui.common.DropdownField<?> field = ReflectionHelpers.getField(activity, name);
                View row = field.getView();
                assertTrue(name, row.isShown() && row.isEnabled() && row.getHeight() >= 48);
                row.requestRectangleOnScreen(new Rect(0, 0, row.getWidth(), row.getHeight()), true);
                settle();
                click(row);
                assertTrue(name, group.isExpanded());
                activity.onBackPressed();
                settle();
                assertFalse(group.isExpanded());
                assertTrue(row.isShown());
            }
        } finally { owner.pause().stop().destroy(); }
    }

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
            home[0].restoreIntegrationsFocus(false);
            return Unit.INSTANCE;
        });
        home[0] = new PhoneHomeHeader(activity, style,
            () -> { assertTrue(home[0].openAbout()); return Unit.INSTANCE; },
            () -> { events.add("apps"); return Unit.INSTANCE; },
            () -> { events.add("browser"); return Unit.INSTANCE; },
            accessibilityFocused -> {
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

            click(action(home[0], R.string.browser_apps_title));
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
            assertEquals(List.of("apps", "browser", "settings", "integrations", "back"), events);

            home[0].showBrowser(false);
            settle();
            assertTrue(namedActions(home[0], R.string.rc_open_browser).isEmpty());
            assertTrue(action(home[0], R.string.browser_apps_title).isShown());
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

    @Implements(value = TunnelConfigStore.class, isInAndroidSdk = false)
    public static class NoPrivateBootstrap {
        @Implementation protected void seedPrivateChatGpt() {}
    }

    @Implements(value = RootShell.class, isInAndroidSdk = false)
    public static class NoRoot {
        @Implementation protected String executable() { return null; }
    }

    @Implements(className = "dev.aicore.app.phone.PhoneBridgeNative", isInAndroidSdk = false)
    public static class IdleBridge {
        @Implementation protected static void __staticInitializer__() {}
        @Implementation protected static boolean isRunning() { return false; }
    }

    @Test
    @Config(shadows = {NoPrivateBootstrap.class, NoRoot.class, IdleBridge.class})
    public void staleSettingsSwipeCannotConfirmTheHeaderDiscardWarning() {
        var app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("rc.onboarding", 0).edit().putBoolean("complete", true).commit();
        var owner = Robolectric.buildActivity(PhoneActivity.class).setup().visible().windowFocusChanged(true);
        try {
            settle();
            PhoneActivity activity = owner.get();
            View window = activity.getWindow().getDecorView();
            click(action(window, R.string.rc_settings_title));
            SettingsThemeDraft<Integer> draft = ReflectionHelpers.getField(activity, "historyDraft");
            assertTrue(draft.select(PhoneHistoryLimit.MIN, PhoneHistoryLimit.DEFAULT));
            View header = ReflectionHelpers.getField(activity, "settingsHeader");
            OnBackAnimationCallback swipe = ReflectionHelpers.getField(activity, "routeBack");
            swipe.onBackStarted(new BackEvent(0f, 50f, 0f, BackEvent.EDGE_LEFT));

            click(action(header, R.string.rc_back_to_control));
            assertTrue(header.isShown());
            assertTrue(draft.isDirty());
            swipe.onBackInvoked();
            assertTrue(header.isShown());
            assertTrue(draft.isDirty());

            OnBackAnimationCallback current = ReflectionHelpers.getField(activity, "routeBack");
            assertNotSame(swipe, current);
            current.onBackInvoked();
            assertFalse(header.isShown());
            assertFalse(draft.isDirty());
        } finally {
            owner.pause().stop().destroy();
        }
    }

    @Test
    @Config(shadows = {NoPrivateBootstrap.class, NoRoot.class, IdleBridge.class})
    public void appsSwitchPersistsAcrossRecreationAndRestoresHomeAction() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("rc.onboarding", 0).edit().putBoolean("complete", true).commit();
        var marker = new java.io.File(app.getFilesDir(), ".local-apps-disabled");
        assertFalse(marker.exists());
        assertTrue(LocalApps.INSTANCE.isEnabled(app));
        var owner = Robolectric.buildActivity(PhoneActivity.class).setup().visible();
        try {
            owner.windowFocusChanged(true);
            settle();
            View window = owner.get().getWindow().getDecorView();
            click(action(window, R.string.rc_settings_title));
            View toggle = revealAppsSwitch(window);
            assertTrue(toggle.createAccessibilityNodeInfo().isChecked());
            click(toggle);
            assertTrue(marker.isFile());
            assertFalse(LocalApps.INSTANCE.isEnabled(app));
            assertFalse(toggle.createAccessibilityNodeInfo().isChecked());
            owner.get().onBackPressed();
            settle();
            owner.get().onBackPressed();
            settle();
            owner.recreate().windowFocusChanged(true);
            settle();
            window = owner.get().getWindow().getDecorView();
            assertTrue(namedActions(window, R.string.browser_apps_title).isEmpty());
            assertTrue(action(window, R.string.rc_open_browser).isShown());
            click(action(window, R.string.rc_settings_title));
            toggle = revealAppsSwitch(window);
            assertFalse(toggle.createAccessibilityNodeInfo().isChecked());
            click(toggle);
            assertFalse(marker.exists());
            assertTrue(LocalApps.INSTANCE.isEnabled(app));
            owner.get().onBackPressed();
            settle();
            owner.get().onBackPressed();
            settle();
            assertTrue(action(window, R.string.browser_apps_title).isShown());
        } finally {
            owner.pause().stop().destroy();
            LocalApps.INSTANCE.setEnabled(app, true);
        }
    }

    private static View revealAppsSwitch(View window) {
        click(action(window, R.string.browser_apps_title));
        View toggle = findAppsSwitch(window, window.getContext().getString(R.string.control_show_apps));
        assertNotNull(toggle);
        toggle.requestRectangleOnScreen(new Rect(0, 0, toggle.getWidth(), toggle.getHeight()), true);
        settle();
        assertTrue(toggle.getGlobalVisibleRect(new Rect()));
        return toggle;
    }

    private static View findAppsSwitch(View view, String label) {
        if (!view.isShown()) return null;
        var node = view.createAccessibilityNodeInfo();
        if (node != null && node.isCheckable() && (label.equals(node.getContentDescription()) || label.equals(node.getText()))) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View match = findAppsSwitch(group.getChildAt(i), label);
                if (match != null) return match;
            }
        }
        return null;
    }

    @Test
    @Config(shadows = {NoPrivateBootstrap.class, NoRoot.class, IdleBridge.class})
    public void appsLaunchesFromHomeAndIsAbsentFromBrowserNavigation() {
        var app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("rc.onboarding", 0).edit().putBoolean("complete", true).commit();
        var owner = Robolectric.buildActivity(PhoneActivity.class).setup().visible();
        try {
            owner.windowFocusChanged(true);
            settle();
            View window = owner.get().getWindow().getDecorView();
            click(action(window, R.string.browser_apps_title));
            var intent = Shadows.shadowOf(owner.get()).getNextStartedActivity();
            assertNotNull(intent);
            assertEquals(dev.aicore.app.phone.browser.BrowserAppsActivity.class.getName(),
                intent.getComponent().getClassName());
            click(action(window, R.string.rc_open_browser));
            View menu = action(window, R.string.rc_browser_menu);
            assertTrue(namedActions(window, R.string.browser_apps_title).isEmpty());
            click(menu);
            View popup = android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                .filter(root -> root != window && root.isShown() &&
                    !namedActions(root, R.string.rc_browser_close_current_tab).isEmpty())
                .findFirst().orElseThrow(() -> new AssertionError("Browser navigation menu did not open"));
            assertTrue(namedActions(popup, R.string.browser_apps_title).isEmpty());
            owner.windowFocusChanged(false);
            org.robolectric.shadows.ShadowViewRootImpl menuRoot =
                org.robolectric.shadow.api.Shadow.extract(popup.getParent());
            menuRoot.callWindowFocusChanged(true);
            settle();
            click(action(popup, R.string.browser_control_home));
            owner.windowFocusChanged(true);
            settle();
            assertTrue(action(window, R.string.rc_open_browser).isShown());
            click(action(window, R.string.rc_open_browser));
            assertTrue(action(window, R.string.rc_browser_menu).isShown());
        } finally { owner.pause().stop().destroy(); }
    }

    @Test
    @Config(shadows = {NoPrivateBootstrap.class, NoRoot.class, IdleBridge.class})
    public void touchExplorationBackReturnsToTheActivatedPlugAcrossRecreation() {
        var app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("rc.onboarding", 0).edit().putBoolean("complete", true).commit();
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(true);
        var manager = Shadows.shadowOf(app.getSystemService(AccessibilityManager.class));
        manager.setEnabled(true);
        manager.setTouchExplorationEnabled(true);
        var owner = Robolectric.buildActivity(PhoneActivity.class).setup().visible();
        try {
            owner.windowFocusChanged(true);
            settle();
            View window = owner.get().getWindow().getDecorView();
            View plug = action(window, R.string.rc_settings_integrations);
            assertTrue(plug.isInTouchMode());
            assertTrue(plug.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null));
            assertTrue(plug.isAccessibilityFocused());
            click(plug);
            assertFalse(plug.isShown());
            owner.recreate().windowFocusChanged(true);
            settle();
            window = owner.get().getWindow().getDecorView();
            View back = action(window, R.string.rc_back_to_control);
            assertTrue(back.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
                || back.isAccessibilityFocused());
            click(back);
            View current = action(window, R.string.rc_settings_integrations);
            assertNotSame(plug, current);
            assertTrue("TalkBack returned to the current visible plug", current.isAccessibilityFocused());
            assertFalse("TalkBack return does not take keyboard focus", current.isFocused());

            click(current);
            assertFalse(current.isShown());
            owner.get().onBackPressed();
            settle();
            assertTrue("System Back returns TalkBack focus to the same plug", current.isAccessibilityFocused());
            assertFalse(current.isFocused());

            assertTrue(current.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS, null));
            Rect target = localBounds(window, current);
            tap(window, target.centerX(), target.centerY());
            assertFalse(current.isShown());
            owner.get().onBackPressed();
            settle();
            assertTrue(current.isShown());
            assertFalse("Plain touch navigation does not acquire TalkBack focus", current.isAccessibilityFocused());
            assertFalse(current.isFocused());
        } finally { owner.pause().stop().destroy(); }
    }

    @Test
    @Config(qualifiers = "ar-rEG-ldrtl-w320dp-h568dp-port-night-mdpi")
    public void darkRtlKeepsSettingsAtTheEndAndIntegrationsInward() throws Exception {
        assertHeaderLayout(320, true, false);
    }

    @Test public void narrowWindowStacksThePairBelowTheCenteredBadge() throws Exception {
        assertHeaderLayout(220, false, true);
    }

    private static void assertHeaderLayout(int width, boolean rtl, boolean stacked) throws Exception {
        assertTrue("Use the RTL-capable Control application manifest",
            (RuntimeEnvironment.getApplication().getApplicationInfo().flags & ApplicationInfo.FLAG_SUPPORTS_RTL) != 0);
        RuntimeEnvironment.setFontScale(2f);
        var owner = Robolectric.buildActivity(Activity.class).setup().visible();
        try {
            Activity activity = owner.get();
            var style = new PhoneStyle(activity, rtl ? NativeThemeMode.DARK : NativeThemeMode.LIGHT);
            assertEquals(rtl, style.getDark());
            assertEquals(2f, activity.getResources().getConfiguration().fontScale, 0f);
            var events = new ArrayList<String>();
            var header = new PhoneHomeHeader(activity, style,
                () -> { events.add("about"); return Unit.INSTANCE; },
                () -> { events.add("apps"); return Unit.INSTANCE; },
                () -> { events.add("browser"); return Unit.INSTANCE; },
                accessibilityFocused -> { events.add("integrations"); return Unit.INSTANCE; },
                () -> { events.add("settings"); return Unit.INSTANCE; });
            var frame = new FrameLayout(activity);
            frame.setLayoutDirection(activity.getResources().getConfiguration().getLayoutDirection());
            frame.addView(header, new FrameLayout.LayoutParams(width, -2));
            activity.setContentView(frame);
            header.showBrowser(true);
            owner.windowFocusChanged(true);
            settle();
            assertEquals(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR, header.getLayoutDirection());
            assertEquals(width, header.getWidth());
            View browserAction = action(header, R.string.rc_open_browser);
            View appsAction = action(header, R.string.browser_apps_title);
            var leadingRows = (ViewGroup) browserAction.getParent();
            assertSame(leadingRows, appsAction.getParent());
            assertSame(browserAction, leadingRows.getChildAt(0));
            assertSame(appsAction, leadingRows.getChildAt(1));
            ViewGroup leadingSurface = (ViewGroup) leadingRows.getParent();
            assertTrue(leadingSurface.getParent() instanceof NativeMergedActionLayout);
            assertSame(leadingSurface, ((NativeMergedActionLayout) leadingSurface.getParent()).getActionSurface());
            Rect apps = localBounds(header, appsAction);
            Rect browser = localBounds(header, browserAction);
            View about = action(header, R.string.rc_about_control);
            Rect badge = localBounds(header, about);
            Rect plug = localBounds(header, action(header, R.string.rc_settings_integrations));
            Rect gear = localBounds(header, action(header, R.string.rc_settings_title));
            assertEquals(width / 2, badge.centerX());
            assertEquals(48, apps.width());
            assertEquals(48, apps.height());
            assertEquals(apps.top, browser.top);
            assertEquals(48, browser.width());
            assertEquals(48, browser.height());
            assertEquals(rtl ? browser.left : browser.right, rtl ? apps.right : apps.left);
            assertTrue(apps.left >= 0 && apps.right <= width);
            assertFalse(Rect.intersects(browser, badge));
            assertFalse(Rect.intersects(browser, plug));
            assertFalse(Rect.intersects(apps, badge));
            assertFalse(Rect.intersects(apps, plug));
            assertEquals(rtl ? gear.right : gear.left, rtl ? plug.left : plug.right);
            assertEquals(plug.top, gear.top);
            assertEquals(plug.bottom, gear.bottom);
            assertEquals(48, plug.width());
            assertEquals(48, gear.width());
            assertEquals(48, plug.height());
            assertTrue(rtl ? gear.centerX() < badge.centerX() : gear.centerX() > badge.centerX());
            if (stacked) assertTrue(plug.top >= badge.bottom && browser.top >= badge.bottom);
            else {
                assertEquals(badge.centerY(), browser.centerY(), 1);
                assertEquals(badge.centerY(), plug.centerY(), 1);
                assertTrue(rtl ? plug.right <= badge.left : plug.left >= badge.right);
            }
            Bitmap raster = Bitmap.createBitmap(width, header.getHeight(), Bitmap.Config.ARGB_8888);
            try {
                header.draw(new Canvas(raster));
                assertEquals("Painted toolbar brightness", rtl, intensity(raster.getPixel(width / 4, 1)) < 100);
                assertGlyph(raster, plug, 24, activity.getDrawable(R.drawable.rc_material_power));
                assertGlyph(raster, gear, 24, new ReverbIconDrawable(ReverbIcon.Settings, 1f, Color.WHITE));
                assertGlyph(raster, apps, 24, activity.getDrawable(R.drawable.rc_browser_apps));
                assertGlyph(raster, browser, 24, new ReverbIconDrawable(ReverbIcon.Browser, 1f, Color.WHITE));
                ImageView mark = visibleLauncher(about);
                assertNotNull("About contains the visible adaptive launcher", mark);
                Rect art = localBounds(header, mark);
                // The launcher has contrasting foreground and ground inside its plate.
                int low = 255, high = 0;
                for (int x = art.centerX() - 8; x < art.centerX() + 8; x++) {
                    for (int y = art.centerY() - 8; y < art.centerY() + 8; y++) {
                        int value = intensity(raster.getPixel(x, y));
                        low = Math.min(low, value);
                        high = Math.max(high, value);
                    }
                }
                assertTrue("Launcher artwork painted in the About target", high - low > 80);
                String image = System.getProperty("control.home.image");
                if (image != null) {
                    Path output = Path.of(image).resolveSibling(rtl ? "home-dark-rtl.png" : "home-narrow.png");
                    try (var file = new FileOutputStream(output.toFile())) {
                        assertTrue(raster.compress(Bitmap.CompressFormat.PNG, 100, file));
                    }
                }
            } finally { raster.recycle(); }
            tap(header, apps.centerX(), apps.centerY());
            tap(header, browser.centerX(), browser.centerY());
            tap(header, badge.centerX(), badge.centerY());
            int seam = rtl ? gear.right : gear.left;
            tap(header, seam + (rtl ? 2 : -2), plug.centerY());
            tap(header, seam + (rtl ? -2 : 2), gear.centerY());
            assertEquals(List.of("apps", "browser", "about", "integrations", "settings"), events);
            assertToolbarBackground(header, style, frame, stacked);
            header.showApps(false);
            settle();
            assertTrue(namedActions(header, R.string.browser_apps_title).isEmpty());
            Rect onlyBrowser = localBounds(header, action(header, R.string.rc_open_browser));
            assertSame(browserAction, action(header, R.string.rc_open_browser));
            assertEquals(browser.left, onlyBrowser.left);
            assertEquals(onlyBrowser, localBounds(header, leadingSurface));
            assertEquals(badge.centerX(), localBounds(header, about).centerX());
            header.showApps(true);
            settle();
            assertSame(appsAction, action(header, R.string.browser_apps_title));
            assertEquals(apps, localBounds(header, appsAction));
            assertEquals(browser, localBounds(header, browserAction));
        } finally { owner.pause().stop().destroy(); }
    }

    private static void assertToolbarBackground(PhoneHomeHeader header, PhoneStyle style,
                                                FrameLayout frame, boolean stacked) {
        assertEquals(1, header.getChildCount());
        View toolbar = header.getChildAt(0);
        int width = header.getWidth(), height = header.getHeight();
        assertEquals("Toolbar child spans the header", new Rect(0, 0, width, height),
            localBounds(header, toolbar));
        Drawable actual = toolbar.getBackground();
        Drawable expected = style.background(true);
        assertTrue(actual instanceof NoiseDrawable);
        assertEquals(((NoiseDrawable) expected).getPaintedTextSurface(),
            ((NoiseDrawable) actual).getPaintedTextSurface());
        Bitmap reference = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Bitmap pixels = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            expected.setBounds(0, 0, width, height);
            expected.draw(new Canvas(reference));
            actual.draw(new Canvas(pixels));
            assertTrue("Outer toolbar fill and grain match the preceding recipe", reference.sameAs(pixels));
            if (stacked) {
                pixels.eraseColor(Color.TRANSPARENT);
                header.draw(new Canvas(pixels));
                // Sample the space outside the action groups in the stacked rows.
                Rect navigation = localBounds(header, (View) action(header, R.string.browser_apps_title).getParent());
                Rect settings = localBounds(header, (View) action(header, R.string.rc_settings_title).getParent().getParent());
                int samples = 0;
                for (int y = height - 12; y < height - 2; y++) {
                    for (int x = 4; x < width - 4; x++) {
                        if (navigation.contains(x, y) || settings.contains(x, y)) continue;
                        assertEquals("Toolbar fill continues below the top bar at " + x + "," + y,
                            reference.getPixel(x, y), pixels.getPixel(x, y));
                        samples++;
                    }
                }
                assertTrue("Stacked rows have exposed toolbar fill", samples >= 20);
            }

            header.showBrowser(false);
            header.showBrowser(true);
            settle();
            assertSame(actual, header.getChildAt(0).getBackground());
            var placement = header.getLayoutParams();
            frame.removeView(header);
            assertFalse(header.isAttachedToWindow());
            settle();
            frame.addView(header, placement);
            settle();
            assertTrue(header.isAttachedToWindow());
            assertSame(actual, header.getChildAt(0).getBackground());
            pixels.eraseColor(Color.TRANSPARENT);
            actual.draw(new Canvas(pixels));
            assertTrue("Rebind and reattach retain the same toolbar paint", reference.sameAs(pixels));
        } finally {
            pixels.recycle();
            reference.recycle();
        }
    }

    private static ImageView visibleLauncher(View view) {
        if (!view.isShown()) return null;
        if (view instanceof ImageView image && image.getDrawable() instanceof AdaptiveIconDrawable) return image;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            ImageView image = visibleLauncher(group.getChildAt(i));
            if (image != null) return image;
        }
        return null;
    }

    private static Rect localBounds(View root, View child) {
        Rect result = bounds(child), origin = bounds(root);
        result.offset(-origin.left, -origin.top);
        return result;
    }

    private static int intensity(int color) {
        return (Color.red(color) + Color.green(color) + Color.blue(color)) / 3;
    }

    /** Check the expected opaque strokes and transparent cutouts against the composed header pixels. */
    private static void assertGlyph(Bitmap raster, Rect target, int size, Drawable glyph) {
        Bitmap mask = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        try {
            glyph.setBounds(0, 0, size, size);
            glyph.draw(new Canvas(mask));
            int background = intensity(raster.getPixel(target.centerX() - size / 2 - 2, target.centerY()));
            int correct = 0, checked = 0, stroke = 0;
            for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
                int alpha = Color.alpha(mask.getPixel(x, y));
                if (alpha > 16 && alpha < 239) continue;
                boolean ink = alpha >= 239;
                if (ink) stroke++;
                int actual = raster.getPixel(target.centerX() - size / 2 + x, target.centerY() - size / 2 + y);
                if (ink == (Math.abs(intensity(actual) - background) > 40)) correct++;
                checked++;
            }
            assertTrue("Expected glyph must contain opaque strokes", stroke > size);
            assertTrue("Glyph mask matches " + correct + "/" + checked, correct >= checked * .93);
        } finally { mask.recycle(); }
    }

    private static void tap(View root, int x, int y) {
        MotionEvent.PointerProperties finger = new MotionEvent.PointerProperties();
        finger.id = 0;
        finger.toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords point = new MotionEvent.PointerCoords();
        point.x = x;
        point.y = y;
        point.pressure = point.size = 1f;
        long down = SystemClock.uptimeMillis();
        for (int phase : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), phase, 1,
                new MotionEvent.PointerProperties[] {finger}, new MotionEvent.PointerCoords[] {point},
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
            try { assertTrue("Header accepts touch at " + x + ", " + y, root.dispatchTouchEvent(event)); }
            finally { event.recycle(); }
        }
        settle();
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
