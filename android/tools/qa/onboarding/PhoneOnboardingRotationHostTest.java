package dev.aicore.app.phone;

import static org.junit.Assert.*;

import android.app.Application;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;
import dev.aicore.app.R;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import smallthingz.ui.reverb.ReverbPermissionOnboardingScreen;

/**
 * Actual-PhoneActivity regressions; no helper restore calls or private product state.
 * The default case preserves the retained rotation qualification. Notification cases
 * hold the real first-run request pending, change only the simulated OS permission,
 * then deliver actual resume/focus callbacks and inspect the visible Continue node.
 * A still-denied request remains pending, and delayed result delivery stays idempotent.
 * Notification qualification uses a full 9fe/d93 dispatch rebind, with only the
 * candidate's complete PhoneActivity family overlaid. Baseline must fail the named
 * EXTERNAL_NOTIFICATION_GRANT_RESUME assertion, not a setup/isolation check.
 * This does not prove a lost framework callback or explain a physical-device snapshot.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=Application.class, qualifiers="en-rUS-w360dp-h640dp-port-mdpi",
    instrumentedPackages={"smallthingz.ui.animation.view", "smallthingz.ui.components.NativeSelectionIndicator"},
    shadows={CurrentPhoneActivityViewportHost.NotificationBoundary.class,
        CurrentPhoneActivityViewportHost.NoBootstrap.class,
        CurrentPhoneActivityViewportHost.NoHostRoot.class,
        CurrentPhoneActivityViewportHost.NoNativeBridge.class,
        CurrentPhoneActivityViewportHost.NoServices.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class PhoneOnboardingRotationHostTest {
    public static void main(String[] args) {
        String method = args.length == 0 ? "rotationRebuildKeepsPermissionViewport" : args[0];
        if (args.length > 1 || !List.of("rotationRebuildKeepsPermissionViewport",
                "externalNotificationGrantReconcilesOnResume", "externalNotificationGrantReconcilesOnFocus",
                "batteryPermissionLaunchWaitsForFocusReturn").contains(method))
            throw new IllegalArgumentException("One named case per fresh JVM");
        org.junit.runner.JUnitCore core = new org.junit.runner.JUnitCore();
        int[] assumptions = {0};
        core.addListener(new org.junit.runner.notification.RunListener() {
            @Override public void testAssumptionFailure(org.junit.runner.notification.Failure failure) { assumptions[0]++; }
        });
        org.junit.runner.Result result = core.run(org.junit.runner.Request.method(
            PhoneOnboardingRotationHostTest.class, method));
        for (org.junit.runner.notification.Failure failure : result.getFailures()) System.err.println(failure.getTrace());
        System.out.println("RESULT run=" + result.getRunCount() + " failures=" + result.getFailureCount() +
            " ignored=" + result.getIgnoreCount() + " assumptions=" + assumptions[0]);
        System.exit(result.wasSuccessful() && result.getRunCount() == 1 && result.getIgnoreCount() == 0 &&
            assumptions[0] == 0 ? 0 : 1);
    }

    @Test public void externalNotificationGrantReconcilesOnResume() throws Exception {
        try (CurrentPhoneActivityViewportHost host = new CurrentPhoneActivityViewportHost()) {
            PhoneActivity activity = host.openFreshOnboardingWithPendingNotification();
            View decor = activity.getWindow().getDecorView();
            ReverbPermissionOnboardingScreen page = shownPermissionScreen(decor);
            assertContinueEnabled(activity, false, "Real first-run request remains pending");
            host.assertNotificationBoundary(0);

            // Returning without a grant or callback must not release/replay the request.
            host.loseFocus();
            host.pause();
            host.resume();
            host.regainFocus();
            assertContinueEnabled(activity, false, "Denied pending request stays pending across resume/focus");
            host.assertNotificationBoundary(0);

            host.loseFocus();
            host.pause();
            host.grantNotificationPermissionExternally();
            host.resume();
            assertSame(decor, activity.getWindow().getDecorView());
            assertSame("No automatic route advance", page, shownPermissionScreen(decor));
            host.assertNotificationBoundary(0);
            assertContinueEnabled(activity, true, "EXTERNAL_NOTIFICATION_GRANT_RESUME");
            host.regainFocus();
            host.deliverRecordedNotification(PackageManager.PERMISSION_GRANTED);
            host.settle();
            host.deliverRecordedNotification(PackageManager.PERMISSION_GRANTED);
            host.settle();
            assertContinueEnabled(activity, true, "Late repeated callback remains idempotent");
            assertSame(page, shownPermissionScreen(decor));
            host.assertNotificationBoundary(2);
        }
    }

    @Test public void externalNotificationGrantReconcilesOnFocus() throws Exception {
        try (CurrentPhoneActivityViewportHost host = new CurrentPhoneActivityViewportHost()) {
            PhoneActivity activity = host.openFreshOnboardingWithPendingNotification();
            ReverbPermissionOnboardingScreen page = shownPermissionScreen(activity.getWindow().getDecorView());
            assertContinueEnabled(activity, false, "Real first-run request remains pending");
            host.loseFocus();
            host.grantNotificationPermissionExternally();
            host.regainFocus(); // No resume callback: independently exercises focus delivery.
            host.assertNotificationBoundary(0);
            assertContinueEnabled(activity, true, "EXTERNAL_NOTIFICATION_GRANT_FOCUS");
            host.deliverRecordedNotification(PackageManager.PERMISSION_GRANTED);
            host.settle();
            assertContinueEnabled(activity, true, "Late callback remains idempotent");
            assertSame(page, shownPermissionScreen(activity.getWindow().getDecorView()));
            host.assertNotificationBoundary(1);
        }
    }

    @Test public void batteryPermissionLaunchWaitsForFocusReturn() throws Exception {
        try (CurrentPhoneActivityViewportHost host = new CurrentPhoneActivityViewportHost()) {
            PhoneActivity activity = host.openFreshOnboarding();
            ReverbPermissionOnboardingScreen page = shownPermissionScreen(activity.getWindow().getDecorView());
            ScrollView viewport = page.getPageViewport();
            viewport.scrollTo(0, range(viewport));
            host.settle();

            var launches = Shadows.shadowOf(activity.getApplication());
            View batteryRow = batteryPermissionAction(activity, page);
            assertTrue(batteryRow.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
            assertBatteryPermissionIntent(activity, launches.getNextStartedActivity());
            assertTrue("Second activation must precede focus loss", activity.hasWindowFocus());
            batteryRow.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null);
            assertNull("DUPLICATE_BATTERY_PERMISSION_LAUNCH: one submission before focus return",
                launches.getNextStartedActivity());

            host.loseFocus();
            host.regainFocus();
            assertTrue(batteryPermissionAction(activity, page)
                .performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
            assertBatteryPermissionIntent(activity, launches.getNextStartedActivity());
            host.assertCompletedSetup();
        }
    }

    private static View batteryPermissionAction(PhoneActivity activity, View page) {
        String title = activity.getString(R.string.rc_battery_optimization_exemption);
        String label = activity.getString(R.string.rc_manage_permission, title);
        View match = null;
        for (View view : views(page)) {
            if (!view.isAttachedToWindow() || !view.isShown()) continue;
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node == null) continue;
            try {
                if (!node.isVisibleToUser() || !node.isEnabled()) continue;
                for (AccessibilityNodeInfo.AccessibilityAction action : node.getActionList()) {
                    if (action.getId() == AccessibilityNodeInfo.ACTION_CLICK && action.getLabel() != null &&
                            label.contentEquals(action.getLabel())) {
                        assertNull("One visible battery permission action", match);
                        match = view;
                    }
                }
            } finally { node.recycle(); }
        }
        assertNotNull("Visible battery permission action", match);
        return match;
    }

    private static void assertBatteryPermissionIntent(PhoneActivity activity, Intent intent) {
        assertNotNull("Expected battery permission launch", intent);
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, intent.getAction());
        assertEquals(Uri.fromParts("package", activity.getPackageName(), null), intent.getData());
    }

    @Test public void rotationRebuildKeepsPermissionViewport() throws Exception {
        try (CurrentPhoneActivityViewportHost host = new CurrentPhoneActivityViewportHost()) {
            PhoneActivity activity = host.openFreshOnboarding();
            View decor = activity.getWindow().getDecorView();
            assertEquals(Configuration.ORIENTATION_PORTRAIT, activity.getResources().getConfiguration().orientation);
            assertContinueEnabled(activity);
            ReverbPermissionOnboardingScreen before = shownPermissionScreen(decor);
            ScrollView oldViewport = before.getPageViewport();
            assertTrue(oldViewport.isAttachedToWindow() && oldViewport.isShown());
            assertTrue("Actual permission page must overflow before rotation", range(oldViewport) > 0);
            int desired = Math.min(96, range(oldViewport));
            oldViewport.scrollTo(0, desired); // Public viewport action, not product field mutation.
            host.settle();
            int saved = oldViewport.getScrollY();
            assertEquals(desired, saved);
            assertTrue(saved > 0);

            host.rotateToLandscape();
            assertSame("Same decor: this must be the in-place configuration path", decor, activity.getWindow().getDecorView());
            ReverbPermissionOnboardingScreen after = shownPermissionScreen(decor);
            assertNotSame("Real PhoneActivity.onConfigurationChanged must rebuild onboarding", before, after);
            assertFalse("Old product view must be retired", before.isAttachedToWindow());
            ScrollView newViewport = after.getPageViewport();
            assertNotSame(oldViewport, newViewport);
            assertTrue(newViewport.isAttachedToWindow() && newViewport.isShown());
            assertTrue("Landscape must retain a usable viewport", newViewport.getWidth() > 0 && newViewport.getHeight() > 0);
            int newRange = range(newViewport);
            assertTrue("Positive destination range makes a reset-to-zero distinguishable", newRange > 0);
            int expected = Math.min(saved, newRange);
            assertTrue(expected > 0);
            assertContinueEnabled(activity);
            host.assertCompletedSetup();
            System.out.println("ROTATION_PRECONDITIONS_OK arm=" + System.getProperty("control.viewport.arm") +
                " beforeY=" + saved + " newRange=" + newRange + " expectedY=" + expected +
                " actualY=" + newViewport.getScrollY() + " actualActivityRetained=true actualPageReplaced=true");
            assertEquals("ONBOARDING_ROTATION_VIEWPORT: actual PhoneActivity must restore its replacement permission page",
                expected, newViewport.getScrollY());
        }
    }

    private static ReverbPermissionOnboardingScreen shownPermissionScreen(View root) {
        List<ReverbPermissionOnboardingScreen> matches = new ArrayList<>();
        for (View view : views(root)) if (view instanceof ReverbPermissionOnboardingScreen &&
                view.isAttachedToWindow() && view.isShown()) matches.add((ReverbPermissionOnboardingScreen) view);
        assertEquals("One actual visible permission page", 1, matches.size());
        return matches.get(0);
    }

    private static void assertContinueEnabled(PhoneActivity activity) {
        assertContinueEnabled(activity, true, "Real denial callback must release Continue");
    }

    private static void assertContinueEnabled(PhoneActivity activity, boolean enabled, String reason) {
        String label = activity.getString(R.string.rc_onboarding_continue);
        int matches = 0;
        for (View view : views(activity.getWindow().getDecorView())) {
            if (!view.isAttachedToWindow() || !view.isShown()) continue;
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node == null) continue;
            try {
                boolean named = label.contentEquals(node.getText() == null ? "" : node.getText()) ||
                    label.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription());
                boolean action = node.isClickable() || "android.widget.Button".contentEquals(node.getClassName() == null ? "" : node.getClassName());
                if (named && action) { matches++; assertEquals(reason, enabled, node.isEnabled()); }
            } finally { node.recycle(); }
        }
        assertEquals("Actual onboarding Continue identity", 1, matches);
    }

    private static List<View> views(View view) {
        List<View> result = new ArrayList<>();
        result.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) result.addAll(views(group.getChildAt(i)));
        }
        return result;
    }

    private static int range(ScrollView viewport) {
        assertEquals(1, viewport.getChildCount());
        View content = viewport.getChildAt(0);
        int margins = 0;
        if (content.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) content.getLayoutParams();
            margins = params.topMargin + params.bottomMargin;
        }
        return Math.max(0, content.getHeight() + margins - viewport.getHeight() + viewport.getPaddingTop() + viewport.getPaddingBottom());
    }
}
