package dev.aicore.app.phone;

import static org.junit.Assert.*;

import android.app.Application;
import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import dev.aicore.app.R;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;

/**
 * SOURCE ONLY: actual Activity component control, NOT session/transport admission coverage.
 * Settings and theme selection use public UI. Back calls the public onBackPressed fallback;
 * this does not qualify API33+ dispatcher delivery or predictive Back gestures.
 * The sole private invocation calls the
 * existing perform(PhoneAction) body; it never creates/mutates pairing, authority, generations,
 * consent, focus or deadlines. No claim that this invocation was normally admitted.
 * Reuse the existing strict isolation/verifier, rebound to each exact source/artifact arm.
 * Run this single method in a fresh JVM only after Root admits the current bindings.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class,
    instrumentedPackages = {"smallthingz.ui.animation.view", "smallthingz.ui.components.NativeSelectionIndicator"},
    shadows = {ActualPhoneActivityIsolation.NoPrivateBootstrap.class,
        ActualPhoneActivityIsolation.NoHostRootDiscovery.class,
        ActualPhoneActivityIsolation.NoServiceLaunch.class,
        ActualPhoneActivityIsolation.NativeBridgeFence.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class PhoneShowControlsDraftHostTest {
    private ActualPhoneActivityIsolation isolation;
    private PhoneActivity activity;
    private Map<String, ?> committedAppearance;

    @Before public void open() throws Exception {
        assertEquals("true", System.getProperty("control.actualActivity.rootAdmitted"));
        assertNull("No legacy JSON diagnostics", System.getProperty("control.theme03.output"));
        isolation = new ActualPhoneActivityIsolation();
        activity = isolation.openCommittedLightSettings();
        committedAppearance = new HashMap<>(activity.getSharedPreferences("rc.appearance", Context.MODE_PRIVATE).getAll());
        assertEquals("LIGHT", PhoneActivityPublicUi.choices(activity).getSelectedId());
        assertFalse(PhoneActivityPublicUi.action(activity, R.string.rc_settings_apply).isEnabled());
    }

    @After public void close() throws Exception {
        if (isolation != null) isolation.close();
    }

    @Test public void showControlsPreservesDraftWithoutArmingBackAndCleanSettingsStillReturnsHome() throws Exception {
        click(PhoneActivityPublicUi.choice(activity, "DARK"));
        assertDraft();

        performShowControlsBody();
        // Parent must fail here on actual navigation/draft loss, not on later setup/cleanup.
        assertTrue("show_controls must preserve dirty Settings", PhoneActivityPublicUi.isSettings(activity));
        assertDraft();
        performShowControlsBody();
        assertDraft();

        publicFallbackBack();
        assertTrue("show_controls must not arm the ordinary two-step Back confirmation",
            PhoneActivityPublicUi.isSettings(activity));
        assertDraft();
        publicFallbackBack();
        assertTrue("The user's second ordinary Back can discard", PhoneActivityPublicUi.isHome(activity));
        assertCommittedUnchanged();

        click(PhoneActivityPublicUi.action(activity, R.string.rc_settings_title));
        assertTrue(PhoneActivityPublicUi.isSettings(activity));
        assertEquals("LIGHT", PhoneActivityPublicUi.choices(activity).getSelectedId());
        assertFalse(PhoneActivityPublicUi.action(activity, R.string.rc_settings_apply).isEnabled());
        performShowControlsBody();
        assertTrue("Clean Settings retains the normal Home route", PhoneActivityPublicUi.isHome(activity));
        performShowControlsBody();
        assertTrue("Home remains Home", PhoneActivityPublicUi.isHome(activity));
        assertCommittedUnchanged();
    }

    private void assertDraft() {
        assertTrue(PhoneActivityPublicUi.isSettings(activity));
        assertEquals("DARK", PhoneActivityPublicUi.choices(activity).getSelectedId());
        assertTrue(PhoneActivityPublicUi.action(activity, R.string.rc_settings_apply).isEnabled());
        assertTrue(PhoneActivityPublicUi.action(activity, R.string.rc_settings_undo).isEnabled());
        assertCommittedUnchanged();
    }

    private void assertCommittedUnchanged() {
        assertEquals("No implicit Apply", committedAppearance,
            activity.getSharedPreferences("rc.appearance", Context.MODE_PRIVATE).getAll());
    }

    private void performShowControlsBody() throws Exception {
        PhoneAction action = new PhoneAction("0123456789abcdef0123456789abcdef", "android", "show_controls", "",
            null, null, null, null, null, null, null, null);
        Method body = PhoneActivity.class.getDeclaredMethod("perform", PhoneAction.class);
        body.setAccessible(true);
        try {
            assertEquals("completed", body.invoke(activity, action));
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Error) throw (Error) cause;
            if (cause instanceof Exception) throw (Exception) cause;
            throw failure;
        }
        isolation.settleLayout(activity);
    }

    @SuppressWarnings("deprecation")
    private void publicFallbackBack() throws Exception {
        View decor = activity.getWindow().getDecorView();
        assertTrue(decor.isAttachedToWindow() && decor.isShown() && decor.hasWindowFocus());
        activity.onBackPressed();
        isolation.settleLayout(activity);
    }

    private void click(View view) throws Exception {
        assertTrue(view.isAttachedToWindow() && view.isShown());
        view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true);
        isolation.settleLayout(activity);
        Rect visible = new Rect();
        assertTrue(view.getGlobalVisibleRect(visible) && !visible.isEmpty());
        assertTrue(view.isEnabled() && view.hasWindowFocus());
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        isolation.settleLayout(activity);
    }
}
