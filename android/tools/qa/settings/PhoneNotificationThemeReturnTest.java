package dev.aicore.app.phone;

import static org.junit.Assert.*;
import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import dev.aicore.app.R;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import smallthingz.ui.reverb.settings.ReverbSettingsPermissionReviewRow;

/**
 * Source-prepared HOST_COMPONENT acceptance case, not installed-APK/OS permission-dialog proof.
 * Reuses the existing actual Activity isolation fixture and public semantic UI helpers.
 * Before execution, bind current 9155 owner/permission/appearance classes and resources plus
 * shared 0ab inputs; the retained 104 owner is not a substitute for that binding.
 * Root owns the serialized compiler/runtime window and both locks. No standalone build here.
 * Framework notification observations only: no permission grant, service/provider attempt,
 * private product-state access, injected focus transition, or generated report file.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=Application.class, instrumentedPackages={"smallthingz.ui.animation.view"},
    shadows={ActualPhoneActivityIsolation.NoPrivateBootstrap.class,
        ActualPhoneActivityIsolation.NoHostRootDiscovery.class,
        ActualPhoneActivityIsolation.NoServiceLaunch.class,
        ActualPhoneActivityIsolation.NativeBridgeFence.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class PhoneNotificationThemeReturnTest {
    private ActualPhoneActivityIsolation root;
    private PhoneActivity activity;
    private SharedPreferences appearance;
    private Map<String, ?> committedAppearance;
    private int appearanceWrites;
    private SharedPreferences.OnSharedPreferenceChangeListener appearanceObserver;
    private Path captureDirectory;

    public static void main(String[] args) {
        if (args.length != 0) throw new IllegalArgumentException("One notification/theme return case per fresh JVM");
        org.junit.runner.JUnitCore core = new org.junit.runner.JUnitCore();
        final int[] assumptions = {0};
        core.addListener(new org.junit.runner.notification.RunListener() {
            @Override public void testAssumptionFailure(org.junit.runner.notification.Failure failure) {
                assumptions[0]++;
            }
        });
        org.junit.runner.Result result = core.run(org.junit.runner.Request.method(
            PhoneNotificationThemeReturnTest.class, "notificationCardTracksOwnerReturnWithoutCommittingThemePreview"));
        for (org.junit.runner.notification.Failure failure : result.getFailures()) System.err.println(failure.getTrace());
        System.out.println("RESULT run=" + result.getRunCount() + " failures=" + result.getFailureCount()
            + " ignored=" + result.getIgnoreCount() + " assumptions=" + assumptions[0]);
        System.exit(result.wasSuccessful() && result.getRunCount() == 1
            && result.getIgnoreCount() == 0 && assumptions[0] == 0 ? 0 : 1);
    }

    @After public void close() throws Exception {
        if (appearance != null && appearanceObserver != null) {
            appearance.unregisterOnSharedPreferenceChangeListener(appearanceObserver);
        }
        if (root != null) try { root.verifyIsolation(); } finally { root.close(); }
    }

    @Test public void notificationCardTracksOwnerReturnWithoutCommittingThemePreview() throws Exception {
        // The existing adapter writes diagnostics only if this property is set. Keep this
        // invocation PNG/stdout-only, including an unsuccessful setup, without changing it.
        assertNull("No JSON diagnostic output for this case", System.getProperty("control.theme03.output"));
        String capturePath = System.getProperty("control.notificationTheme.output");
        assertNotNull("Root must supply the existing owned PNG output directory", capturePath);
        captureDirectory = Path.of(capturePath).toRealPath();
        assertTrue("PNG output directory already exists", Files.isDirectory(captureDirectory));
        NotificationManager notifications = RuntimeEnvironment.getApplication().getSystemService(NotificationManager.class);
        assertNotNull(notifications);
        Shadows.shadowOf(notifications).setNotificationsEnabled(false);

        root = new ActualPhoneActivityIsolation();
        activity = root.openCommittedLightSettings();
        assertSame("Framework observation belongs to this Activity's application",
            notifications, activity.getApplication().getSystemService(NotificationManager.class));
        assertFalse(notifications.areNotificationsEnabled());
        // A separately blocked session channel is another reason for a card. Do not modify
        // channel policy to make the available arm pass; require the ordinary fresh fixture.
        NotificationChannel channel = notifications.getNotificationChannel("rc.background");
        assertTrue("No separate blocked session channel in this fresh fixture",
            channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE);

        appearance = activity.getSharedPreferences("rc.appearance", 0);
        committedAppearance = new HashMap<>(appearance.getAll());
        assertEquals("Fixture starts with committed Light", "LIGHT", appearance.getString("theme", null));
        appearanceObserver = (preferences, key) -> appearanceWrites++;
        appearance.registerOnSharedPreferenceChangeListener(appearanceObserver);
        View lightAction = visibleNotificationAction();
        ReverbSettingsPermissionReviewRow lightRow = permissionRow(lightAction);

        View darkChoice = PhoneActivityPublicUi.choice(activity, "DARK");
        reveal(darkChoice);
        assertTrue("Actual theme action is enabled", darkChoice.isEnabled());
        assertTrue("Actual focused owner admits public theme selection", activity.hasWindowFocus());
        assertTrue("Use the real theme accessibility action",
            darkChoice.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        settle();
        assertPreviewUncommitted();
        View darkAction = visibleNotificationAction();
        ReverbSettingsPermissionReviewRow darkRow = permissionRow(darkAction);
        assertNotSame("Preview replaces the prior presentation", lightRow, darkRow);
        assertFalse("Prior theme permission row is retired", lightRow.isAttachedToWindow() && lightRow.isShown());
        assertEquals("Permission row inherits the actual Dark preview",
            Configuration.UI_MODE_NIGHT_YES, darkRow.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK);
        captureState("01-dark-notification-present", darkRow, true);

        View decor = activity.getWindow().getDecorView();
        android.view.ViewTreeObserver observer = decor.getViewTreeObserver();
        int[] focusEvents = {0};
        android.view.ViewTreeObserver.OnWindowFocusChangeListener focusObserver = focused -> focusEvents[0]++;
        observer.addOnWindowFocusChangeListener(focusObserver);
        try {
            returnWithNotifications(notifications, true, decor, focusEvents);
            assertNull("Available notifications remove this exact accessible permission action",
                PhoneActivityPublicUi.findAction(activity, R.string.rc_cross_app_notification_settings));
            assertEquals("The actual row is GONE, not merely relabeled or disabled", View.GONE, darkRow.getVisibility());
            assertFalse("Hidden notification row has no shown action", darkAction.isShown());
            assertPreviewUncommitted();
            captureState("02-dark-notification-absent", darkRow, false);

            returnWithNotifications(notifications, false, decor, focusEvents);
            View returnedAction = visibleNotificationAction();
            assertSame("Permission observations retain the same preview row owner", darkRow, permissionRow(returnedAction));
            assertSame("Permission observations retain the same accessible action", darkAction, returnedAction);
            assertEquals("Returned row retains the Dark resource configuration",
                Configuration.UI_MODE_NIGHT_YES, darkRow.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK);
            assertPreviewUncommitted();
            captureState("03-dark-notification-returned", darkRow, true);
            root.verifyIsolation();
        } finally {
            if (observer.isAlive()) observer.removeOnWindowFocusChangeListener(focusObserver);
        }
        System.out.println("NOTIFICATION_THEME_RETURN HOST_COMPONENT: public theme action; notification action "
            + "present/absent/present; owner pause/resume; Dark preview retained; Light preferences unchanged; zero focus events.");
    }

    private void returnWithNotifications(NotificationManager notifications, boolean available,
            View decor, int[] focusEvents) throws Exception {
        assertTrue("Settings is the real current route before the observation change", PhoneActivityPublicUi.isSettings(activity));
        root.pickerLifecycleController(activity).pause();
        Shadows.shadowOf(notifications).setNotificationsEnabled(available);
        assertEquals("Independent framework notification observation", available, notifications.areNotificationsEnabled());
        root.pickerLifecycleController(activity).resume();
        settle();
        assertSame("Same actual Activity owner", activity, root.pickerLifecycleController(activity).get());
        assertSame("Same actual window", decor, activity.getWindow().getDecorView());
        assertTrue("Existing window retains framework focus without a fallback", activity.hasWindowFocus());
        assertEquals("No focus transition masks the owner-return path", 0, focusEvents[0]);
        assertTrue("Owner return stays in Settings", PhoneActivityPublicUi.isSettings(activity));
    }

    private void assertPreviewUncommitted() {
        assertEquals("Displayed theme remains an unapplied Dark draft", "DARK", PhoneActivityPublicUi.choices(activity).getSelectedId());
        assertEquals("Preview never changes any committed appearance preference", committedAppearance, appearance.getAll());
        assertEquals("No transient appearance write hidden by a later revert", 0, appearanceWrites);
    }

    private View visibleNotificationAction() throws Exception {
        View action = PhoneActivityPublicUi.action(activity, R.string.rc_cross_app_notification_settings);
        ReverbSettingsPermissionReviewRow row = permissionRow(action);
        reveal(action);
        boolean titleFound = false;
        for (View child : PhoneActivityPublicUi.views(row)) {
            AccessibilityNodeInfo node = child.createAccessibilityNodeInfo();
            if (node == null) continue;
            try {
                if (activity.getString(R.string.rc_notifications_permission).contentEquals(
                        node.getText() == null ? "" : node.getText())) titleFound = true;
            } finally { node.recycle(); }
        }
        assertTrue("Notification row retains its accessible Notifications title", titleFound);
        AccessibilityNodeInfo node = action.createAccessibilityNodeInfo();
        assertNotNull(node);
        try {
            assertEquals("Exact notification-specific accessible identity",
                activity.getString(R.string.rc_cross_app_notification_settings), String.valueOf(node.getContentDescription()));
            assertTrue("Missing-permission action remains enabled", node.isEnabled());
            assertTrue("Missing-permission action exposes the real click action",
                node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK));
            assertTrue("Action is visible to accessibility", node.isVisibleToUser());
        } finally { node.recycle(); }
        return action;
    }

    private ReverbSettingsPermissionReviewRow permissionRow(View action) {
        for (ViewParent parent = action.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof ReverbSettingsPermissionReviewRow) return (ReverbSettingsPermissionReviewRow) parent;
        }
        throw new AssertionError("Notification action must belong to the actual shared permission row");
    }

    private void reveal(View view) throws Exception {
        assertTrue("Semantic target attached and shown", view.isAttachedToWindow() && view.isShown());
        view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true);
        settle();
        Rect visible = new Rect();
        assertTrue("Ordinary scrolling exposes target pixels", view.getGlobalVisibleRect(visible) && !visible.isEmpty());
    }

    /** Draw the actual decor at this state, before any subsequent notification mutation.
     * Ordinary scroll requests try to expose theme and permission context together. If they
     * cannot both fit, capture the live local viewport and state that limit on stdout.
     * No synthetic layout, stitched image, hidden-row drawing, or post-hoc state capture.
     */
    private void captureState(String name, ReverbSettingsPermissionReviewRow row, boolean present) throws Exception {
        View theme = PhoneActivityPublicUi.selector(activity);
        View target = present ? row : (row.getParent() instanceof View ? (View) row.getParent() : null);
        String context = present ? "notification-row" : "remaining-permission-group";
        if (target == null || !target.isAttachedToWindow() || !target.isShown()) {
            target = theme;
            context = "theme-only-notification-group-hidden";
        }
        ViewGroup common = commonAncestor(theme, target);
        if (common != null) {
            Rect themeArea = new Rect(0, 0, theme.getWidth(), theme.getHeight());
            Rect targetArea = new Rect(0, 0, target.getWidth(), target.getHeight());
            common.offsetDescendantRectToMyCoords(theme, themeArea);
            common.offsetDescendantRectToMyCoords(target, targetArea);
            themeArea.union(targetArea);
            common.requestRectangleOnScreen(themeArea, true);
            settle();
        }
        boolean together = fullyVisible(theme) && fullyVisible(target);
        if (!together) reveal(target);
        // Re-evaluate after the final scroll; do not claim both controls appear if they do not.
        together = fullyVisible(theme) && fullyVisible(target);
        assertEquals("Capture is taken at the intended row state", present, row.isShown());
        assertPreviewUncommitted();
        View decor = activity.getWindow().getDecorView();
        assertTrue("Actual capture viewport is laid out", decor.getWidth() > 0 && decor.getHeight() > 0);
        Bitmap bitmap = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            decor.draw(new Canvas(bitmap));
            try (OutputStream output = Files.newOutputStream(captureDirectory.resolve(name + ".png"),
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                assertTrue("Native PNG encoding succeeds", bitmap.compress(Bitmap.CompressFormat.PNG, 100, output));
            }
        } finally { bitmap.recycle(); }
        System.out.println("CAPTURE " + name + ".png context=" + context
            + " framing=" + (together ? "theme-and-context" : "local-viewport")
            + " themeFullyVisible=" + fullyVisible(theme) + " contextFullyVisible=" + fullyVisible(target)
            + " notificationRowShown=" + row.isShown());
    }

    private static ViewGroup commonAncestor(View first, View second) {
        for (ViewParent candidate = first.getParent(); candidate != null; candidate = candidate.getParent()) {
            if (!(candidate instanceof ViewGroup)) continue;
            for (ViewParent parent = second.getParent(); parent != null; parent = parent.getParent()) {
                if (parent == candidate) return (ViewGroup) candidate;
            }
        }
        return null;
    }

    private static boolean fullyVisible(View view) {
        Rect visible = new Rect();
        return view.isAttachedToWindow() && view.isShown() && view.getWidth() > 0 && view.getHeight() > 0
            && view.getGlobalVisibleRect(visible) && visible.width() >= view.getWidth() && visible.height() >= view.getHeight();
    }

    private void settle() throws Exception {
        root.settleLayout(activity);
        root.advanceUiTime(activity, 512);
    }
}
