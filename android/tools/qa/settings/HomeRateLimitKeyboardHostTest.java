package dev.aicore.app.phone;

import static org.junit.Assert.*;

import android.Manifest;
import android.app.Application;
import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import dev.aicore.app.R;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;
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
import org.robolectric.annotation.LooperMode;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowContextImpl;
import org.robolectric.util.ReflectionHelpers;
import smallthingz.ui.components.NativeMergedActionLayout;
import smallthingz.ui.text.view.ParagraphView;

/**
 * Each method needs a fresh, root-serialized native SDK 36 JVM with the current app classes,
 * shared classes, R classes, merged manifest and linked resources from the same build.
 * Required: control.home429.expectedActivityClasses (PhoneActivity overlay only),
 * control.home429.expectedClasses, control.home429.expectedSharedClasses,
 * control.home429.sandboxRoot, control.home429.package. Optional: control.home429.images.
 *
 * Actual PhoneActivity, merged header, storage, session attachment/stop and feedback.
 * Session.open is the synthetic outcome boundary: no transport, connector or listener
 * opens. The real session's public stop delivers RATE_LIMITED through onDetached.
 * This qualifies Home keyboard delivery/retry, not connector/listener recovery.
 * No private app-state access, source extraction, manual focus or accessibility clicks.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class,
    instrumentedPackages = {"smallthingz.ui.animation.view"},
    qualifiers = "de-rDE-w380dp-h297dp-land-mdpi", shadows = {
        HomeRateLimitKeyboardHostTest.NoBootstrap.class,
        HomeRateLimitKeyboardHostTest.NoRoot.class,
        HomeRateLimitKeyboardHostTest.NoNativeBridge.class,
        HomeRateLimitKeyboardHostTest.NoServices.class,
        HomeRateLimitKeyboardHostTest.OpeningBoundary.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class HomeRateLimitKeyboardHostTest {
    private static final int WIDTH = 380, HEIGHT = 297;
    private static final List<PhoneSession> openings = new ArrayList<>();
    private static final List<String> forbidden = new java.util.concurrent.CopyOnWriteArrayList<>();

    @Implements(value = TunnelConfigStore.class, isInAndroidSdk = false)
    public static class NoBootstrap {
        @Implementation protected void seedPrivateChatGpt() { /* No private bootstrap assets. */ }
    }

    @Implements(value = RootShell.class, isInAndroidSdk = false)
    public static class NoRoot {
        @Implementation protected String executable() { return null; }
    }

    @Implements(className = "dev.aicore.app.phone.PhoneBridgeNative", isInAndroidSdk = false)
    public static class NoNativeBridge {
        @Implementation protected static void __staticInitializer__() {}
        @Implementation protected static boolean isRunning() { return false; }
        @Implementation protected static boolean start(String a, String b, String c, Class<?> d, int e, int f) {
            throw unexpected("native start");
        }
        @Implementation protected static boolean startWithAuth(String a, String b, String c, Class<?> d, int e, int f, String g) {
            throw unexpected("native authenticated start");
        }
        @Implementation protected static void prepareAppStorage() { throw unexpected("native storage"); }
        @Implementation protected static void stop() { throw unexpected("native stop"); }
    }

    @Implements(className = "android.app.ContextImpl", isInAndroidSdk = false)
    public static class NoServices extends ShadowContextImpl {
        @Implementation protected ComponentName startService(Intent intent) { throw unexpected("service start"); }
        @Implementation protected ComponentName startForegroundService(Intent intent) { throw unexpected("foreground service"); }
        @Implementation protected boolean bindService(Intent intent, ServiceConnection connection, int flags) {
            throw unexpected("service bind");
        }
    }

    @Implements(value = PhoneSession.class, isInAndroidSdk = false)
    public static class OpeningBoundary {
        @RealObject private PhoneSession session;

        @Implementation protected void open(String endpoint, String token, boolean restoreAppControl,
                boolean initialDormantAppControl, Function0<Boolean> quickRecoveryCurrent) {
            assertSame(Looper.getMainLooper(), Looper.myLooper());
            assertTrue(session.getActive());
            assertNotNull("Real Home created a local session", session.getMcp());
            assertFalse(restoreAppControl);
            assertFalse(initialDormantAppControl);
            assertNull(quickRecoveryCurrent);
            openings.add(session);
        }
    }

    @Test public void actualHomeKeyboardRetriesWhileRateLimitFeedbackIsVisibleAndAfterDismissal() throws Exception {
        assertTrue("Fresh JVM required", openings.isEmpty());
        bind(PhoneActivity.class, "control.home429.expectedActivityClasses");
        for (Class<?> type : List.of(PhoneHomeHeader.class, PhoneFeedbackController.class,
                PhoneSession.class, QuickLinkPhase.class)) bind(type, "control.home429.expectedClasses");
        bind(NativeMergedActionLayout.class, "control.home429.expectedSharedClasses");
        Application app = RuntimeEnvironment.getApplication();
        assertEquals(required("control.home429.package"), app.getPackageName());
        Path sandbox = Path.of(required("control.home429.sandboxRoot")).toRealPath();
        for (Context context : new Context[] {app, app.createDeviceProtectedStorageContext()}) {
            assertTrue(context.getDataDir().toPath().toAbsolutePath().normalize().startsWith(sandbox));
            assertTrue(context.getNoBackupFilesDir().toPath().toRealPath().startsWith(sandbox));
            try (var entries = Files.list(context.getNoBackupFilesDir().toPath())) {
                assertEquals("Fresh synthetic records", 0L, entries.count());
            }
        }
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        Shadows.shadowOf(app.getSystemService(KeyguardManager.class)).setIsDeviceLocked(false);
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        Shadows.shadowOf(app.getSystemService(NotificationManager.class)).setNotificationsEnabled(false);
        assertTrue(app.getSharedPreferences("rc.onboarding", 0).edit().putBoolean("complete", true).commit());
        assertTrue(app.getSharedPreferences("rc.appearance", 0).edit().putString("theme", "LIGHT").commit());
        assertTrue(app.getSharedPreferences("rc.target-selection", 0).edit()
            .putStringSet("rc.setup.selectedTargets", Set.of("android")).putBoolean("rc.rootSelected", false).commit());
        assertTrue(app.createDeviceProtectedStorageContext().getSharedPreferences("control.tunnel", 0).edit()
            .putString("provider", "CLOUDFLARE").putString("cloudflareMode", "QUICK").commit());
        assertTrue(new RememberedControllerStore(app).save("Synthetic keyboard controller",
            RememberedControllerKind.ON_DEVICE_MCP, null, "a".repeat(64)) instanceof RememberedControllerRead.Ready);
        RuntimeEnvironment.setFontScale(2f);
        configureSystemBars();
        boolean wasPaused = ShadowChoreographer.isPaused();
        Duration oldDelay = ShadowChoreographer.getFrameDelay();
        ShadowChoreographer.setPaused(false);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        try (var owner = Robolectric.buildActivity(PhoneActivity.class).setup().visible().windowFocusChanged(true)) {
            PhoneActivity activity = owner.get();
            View decor = activity.getWindow().getDecorView();
            assertEquals(PhoneActivity.class, activity.getClass());
            await(() -> action(decor, R.string.rc_home_start) != null &&
                action(decor, R.string.rc_home_start).isEnabled(), "enabled Home Start");
            assertEquals(WIDTH, decor.getWidth());
            assertEquals(HEIGHT, decor.getHeight());
            assertEquals(2f, activity.getResources().getConfiguration().fontScale, 0f);
            assertEquals(android.graphics.Insets.of(0, 24, 0, 24),
                decor.getRootWindowInsets().getInsets(WindowInsets.Type.systemBars()));
            View browser = action(decor, R.string.rc_open_browser);
            View apps = action(decor, R.string.browser_apps_title);
            assertNotNull(browser);
            assertNotNull(apps);
            NativeMergedActionLayout merged = mergedAncestor(browser);
            assertNotNull("Current Browser/Apps merged header", merged);
            assertSame(merged, mergedAncestor(apps));
            visible(browser);
            visible(apps);
            View start = action(decor, R.string.rc_home_start);
            reachByKeyboard(decor, start, null);
            key(decor, KeyEvent.KEYCODE_ENTER);
            await(() -> openings.size() == 1 && action(decor, R.string.rc_home_stop) != null, "first keyboard Start");

            String message = QuickLinkPhase.RATE_LIMITED.feedback(activity);
            openings.get(0).stop(message, () -> Unit.INSTANCE);
            await(() -> paragraph(decor, message) != null && start.isEnabled(), "429 on actual Home");
            assertSame("429 delivery preserves keyboard focus", start, decor.findFocus());
            assertFeedback(decor, start, message);
            // Traverse the merged header while the same feedback is still visible, then retry.
            reachByKeyboard(decor, apps, message);
            reachByKeyboard(decor, start, message);
            capture(decor, "01-home-429-keyboard-start");
            ParagraphView first = paragraph(decor, message);
            key(decor, KeyEvent.KEYCODE_ENTER);
            await(() -> openings.size() == 2 && action(decor, R.string.rc_home_stop) != null, "retry while feedback visible");
            assertFalse("Real Start dismisses the obsolete feedback", first.isAttachedToWindow());
            assertNull(paragraph(decor, message));
            assertNotSame(openings.get(0), openings.get(1));

            openings.get(1).stop(message, () -> Unit.INSTANCE);
            await(() -> paragraph(decor, message) != null && start.isEnabled(), "second 429 presentation");
            assertSame(start, decor.findFocus());
            assertFeedback(decor, start, message);
            ParagraphView second = paragraph(decor, message);
            await(() -> !second.isAttachedToWindow(), "ordinary accessible feedback timeout");
            assertNull(paragraph(decor, message));
            assertSame("Dismissal retains the same Home Start focus", start, decor.findFocus());
            visible(start);
            capture(decor, "02-home-dismissed-start-focus");
            key(decor, KeyEvent.KEYCODE_ENTER);
            await(() -> openings.size() == 3 && action(decor, R.string.rc_home_stop) != null, "keyboard retry after dismissal");
            assertNotSame(openings.get(1), openings.get(2));
            assertTrue("No external operations: " + forbidden, forbidden.isEmpty());
        } finally {
            for (PhoneSession session : openings) if (session.getActive()) session.stop("", () -> Unit.INSTANCE);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            PhoneActivity.Companion.getWorker().shutdown();
            assertTrue(PhoneActivity.Companion.getWorker().awaitTermination(5, TimeUnit.SECONDS));
            ShadowChoreographer.setPaused(wasPaused);
            ShadowChoreographer.setFrameDelay(oldDelay);
            assertTrue("No external operations during cleanup: " + forbidden, forbidden.isEmpty());
        }
    }

    @Test public void laterTabDuringPreparationKeepsItsSelectedHomeAction() throws Exception {
        assertTrue("Fresh JVM required", openings.isEmpty());
        bind(PhoneActivity.class, "control.home429.expectedActivityClasses");
        for (Class<?> type : List.of(PhoneHomeHeader.class, PhoneFeedbackController.class,
                PhoneSession.class, QuickLinkPhase.class)) bind(type, "control.home429.expectedClasses");
        bind(NativeMergedActionLayout.class, "control.home429.expectedSharedClasses");
        Application app = RuntimeEnvironment.getApplication();
        assertEquals(required("control.home429.package"), app.getPackageName());
        Path sandbox = Path.of(required("control.home429.sandboxRoot")).toRealPath();
        for (Context context : new Context[] {app, app.createDeviceProtectedStorageContext()}) {
            assertTrue(context.getDataDir().toPath().toAbsolutePath().normalize().startsWith(sandbox));
            assertTrue(context.getNoBackupFilesDir().toPath().toRealPath().startsWith(sandbox));
            try (var entries = Files.list(context.getNoBackupFilesDir().toPath())) {
                assertEquals("Fresh synthetic records", 0L, entries.count());
            }
        }
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        Shadows.shadowOf(app.getSystemService(KeyguardManager.class)).setIsDeviceLocked(false);
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        Shadows.shadowOf(app.getSystemService(NotificationManager.class)).setNotificationsEnabled(false);
        assertTrue(app.getSharedPreferences("rc.onboarding", 0).edit().putBoolean("complete", true).commit());
        assertTrue(app.getSharedPreferences("rc.appearance", 0).edit().putString("theme", "LIGHT").commit());
        assertTrue(app.getSharedPreferences("rc.target-selection", 0).edit()
            .putStringSet("rc.setup.selectedTargets", Set.of("android")).putBoolean("rc.rootSelected", false).commit());
        assertTrue(app.createDeviceProtectedStorageContext().getSharedPreferences("control.tunnel", 0).edit()
            .putString("provider", "CLOUDFLARE").putString("cloudflareMode", "QUICK").commit());
        assertTrue(new RememberedControllerStore(app).save("Synthetic keyboard controller",
            RememberedControllerKind.ON_DEVICE_MCP, null, "a".repeat(64)) instanceof RememberedControllerRead.Ready);
        RuntimeEnvironment.setFontScale(2f);
        configureSystemBars();
        boolean wasPaused = ShadowChoreographer.isPaused();
        Duration oldDelay = ShadowChoreographer.getFrameDelay();
        ShadowChoreographer.setPaused(false);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        CountDownLatch release = new CountDownLatch(1);
        // Resource cleanup suppresses secondary failures instead of replacing the UI assertion.
        try (AutoCloseable cleanup = () -> {
                release.countDown();
                try {
                    for (PhoneSession session : openings) if (session.getActive()) session.stop("", () -> Unit.INSTANCE);
                    Shadows.shadowOf(Looper.getMainLooper()).idle();
                    PhoneActivity.Companion.getWorker().shutdown();
                    assertTrue(PhoneActivity.Companion.getWorker().awaitTermination(5, TimeUnit.SECONDS));
                    assertTrue("No external operations: " + forbidden, forbidden.isEmpty());
                } finally {
                    ShadowChoreographer.setPaused(wasPaused);
                    ShadowChoreographer.setFrameDelay(oldDelay);
                }
            };
            var owner = Robolectric.buildActivity(PhoneActivity.class).setup().visible().windowFocusChanged(true)) {
            PhoneActivity activity = owner.get();
            View decor = activity.getWindow().getDecorView();
            await(() -> action(decor, R.string.rc_home_start) != null &&
                action(decor, R.string.rc_home_start).isEnabled(), "enabled Home Start");
            assertEquals(WIDTH, decor.getWidth());
            assertEquals(HEIGHT, decor.getHeight());
            View start = action(decor, R.string.rc_home_start);
            reachByKeyboard(decor, start, null);
            CountDownLatch held = new CountDownLatch(1);
            AtomicReference<String> phase = new AtomicReference<>("waiting for worker hold");
            Thread uiThread = Thread.currentThread();
            var blocker = PhoneActivity.Companion.getWorker().submit(() -> {
                held.countDown();
                if (!release.await(8, TimeUnit.SECONDS)) {
                    var timeout = new AssertionError("Preparation worker not released; phase=" + phase.get());
                    var uiStack = new Exception("UI stack at preparation hold timeout");
                    uiStack.setStackTrace(java.util.Arrays.stream(uiThread.getStackTrace())
                        .limit(24).toArray(StackTraceElement[]::new));
                    timeout.addSuppressed(uiStack);
                    throw timeout;
                }
                return null;
            });
            try (AutoCloseable releaseWorker = () -> {
                release.countDown();
                blocker.get(2, TimeUnit.SECONDS);
            }) {
                assertTrue(held.await(2, TimeUnit.SECONDS));
                keyDuringHeldPreparation(decor, KeyEvent.KEYCODE_ENTER, phase);
                phase.set("asserting disabled preparation and fallback focus");
                assertSame("Real preparation disables the same button", start, action(decor, R.string.rc_home_preparing));
                assertFalse(start.isEnabled());
                assertEquals(0, openings.size());
                View fallback = decor.findFocus();
                assertNotNull(fallback);
                assertNotSame(start, fallback);
                keyDuringHeldPreparation(decor, KeyEvent.KEYCODE_TAB, phase);
                phase.set("asserting deliberately selected focus");
                View chosen = decor.findFocus();
                assertNotNull(chosen);
                assertNotSame("Tab must make a deliberate focus change", fallback, chosen);
                assertNotSame(start, chosen);
                visible(chosen);
                var node = chosen.createAccessibilityNodeInfo();
                try { assertTrue(node.isFocused()); } finally { node.recycle(); }
                assertFalse("Preparation is still held during navigation", start.isEnabled());
                phase.set("releasing preparation");
                release.countDown();
                blocker.get(2, TimeUnit.SECONDS);
                await(() -> openings.size() == 1 && action(decor, R.string.rc_home_stop) != null,
                    "completion after deliberate Tab");
                assertSame("Preparation must not reclaim the user's new focus", chosen, decor.findFocus());
                openings.get(0).stop(QuickLinkPhase.RATE_LIMITED.feedback(activity), () -> Unit.INSTANCE);
                await(() -> action(decor, R.string.rc_home_start) == start && start.isEnabled(), "Start after failure");
                assertSame("429 must not reclaim the user's new focus", chosen, decor.findFocus());
            }
        }
    }

    private static void keyDuringHeldPreparation(View decor, int code, AtomicReference<String> phase) throws Exception {
        phase.set(KeyEvent.keyCodeToString(code) + " resolving window input");
        Object root = ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl");
        assertNotNull(root);
        var dispatch = root.getClass().getMethod("dispatchInputEvent", InputEvent.class,
            Class.forName("android.view.InputEventReceiver"));
        long down = SystemClock.uptimeMillis();
        for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            String step = KeyEvent.keyCodeToString(code) + (action == KeyEvent.ACTION_DOWN ? " DOWN" : " UP");
            phase.set(step + " dispatch");
            dispatch.invoke(root, new KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD), null);
            phase.set(step + " frame");
            frame();
            phase.set(step + " completed");
        }
    }

    private static void reachByKeyboard(View decor, View target, String message) throws Exception {
        assertNotNull(target);
        for (int step = 0; step < 32 && decor.findFocus() != target; step++) {
            key(decor, KeyEvent.KEYCODE_TAB);
            if (message != null) assertNotNull("429 must remain visible during Tab traversal", paragraph(decor, message));
        }
        assertSame("Tab reaches the public Home action", target, decor.findFocus());
        visible(target);
        var node = target.createAccessibilityNodeInfo();
        try { assertTrue(node.isFocused()); } finally { node.recycle(); }
    }

    private static void key(View decor, int code) throws Exception {
        Object root = ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl");
        assertNotNull(root);
        var dispatch = root.getClass().getMethod("dispatchInputEvent", InputEvent.class,
            Class.forName("android.view.InputEventReceiver"));
        long down = SystemClock.uptimeMillis();
        for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            dispatch.invoke(root, new KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD), null);
            frame();
        }
    }

    private static void frame() { Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); }

    private static void await(BooleanSupplier condition, String description) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        do {
            PhoneActivity.Companion.getWorker().submit(() -> {}).get(2, TimeUnit.SECONDS);
            frame();
            if (condition.getAsBoolean()) return;
            Thread.sleep(8);
        } while (System.nanoTime() < deadline);
        fail("Missing " + description);
    }

    private static View action(View root, int label) {
        String wanted = root.getContext().getString(label);
        for (View view : views(root)) {
            if (!view.isShown()) continue;
            var node = view.createAccessibilityNodeInfo();
            if (node == null) continue;
            try {
                boolean labelled = wanted.contentEquals(node.getText() == null ? "" : node.getText()) ||
                    wanted.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription());
                boolean action = node.isClickable() ||
                    node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK) ||
                    "android.widget.Button".contentEquals(node.getClassName() == null ? "" : node.getClassName());
                if (labelled && action) return view;
            } finally { node.recycle(); }
        }
        return null;
    }

    private static List<View> views(View root) {
        var result = new ArrayList<View>();
        result.add(root);
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) result.addAll(views(group.getChildAt(i)));
        return result;
    }

    private static NativeMergedActionLayout mergedAncestor(View view) {
        for (var parent = view.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof NativeMergedActionLayout merged) return merged;
        }
        return null;
    }

    private static ParagraphView paragraph(View root, String message) {
        for (View view : views(root)) if (view instanceof ParagraphView paragraph && message.equals(paragraph.getText()) &&
                view.isShown() && view.isAttachedToWindow()) return paragraph;
        return null;
    }

    private static Rect visible(View view) {
        Rect bounds = new Rect();
        assertTrue(view.isShown() && view.getGlobalVisibleRect(bounds));
        assertEquals(view.getWidth(), bounds.width());
        assertEquals(view.getHeight(), bounds.height());
        return bounds;
    }

    private static void assertFeedback(View decor, View start, String message) {
        ParagraphView text = paragraph(decor, message);
        assertNotNull(text);
        Rect bounds = visible(text), button = visible(start);
        assertTrue(text.intrinsicTextHeight(text.getWidth()) <= bounds.height());
        assertTrue("429 stays above Start", bounds.bottom <= button.top);
        var node = text.createAccessibilityNodeInfo();
        try {
            assertTrue(node.isVisibleToUser());
            assertEquals(message, node.getText().toString());
            assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, node.getLiveRegion());
        } finally { node.recycle(); }
    }

    // Same SDK 36 system-bar setup as the retained compact feedback harness.
    private static void configureSystemBars() throws ReflectiveOperationException {
        var type = Class.forName("org.robolectric.shadows.SystemUi");
        var display = type.getDeclaredMethod("systemUiForDefaultDisplay");
        var status = type.getDeclaredField("STANDARD_STATUS_BAR");
        var nav = type.getDeclaredField("GESTURAL_NAVIGATION");
        var set = type.getDeclaredMethod("setBehavior", status.getType(), nav.getType());
        display.setAccessible(true); status.setAccessible(true); nav.setAccessible(true); set.setAccessible(true);
        set.invoke(display.invoke(null), status.get(null), nav.get(null));
    }

    private static void capture(View decor, String name) throws Exception {
        String directory = System.getProperty("control.home429.images");
        if (directory == null) return;
        Bitmap bitmap = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            decor.draw(new Canvas(bitmap));
            try (var out = Files.newOutputStream(Files.createDirectories(Path.of(directory)).resolve(name + ".png"))) {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
            }
        } finally { bitmap.recycle(); }
    }

    private static void bind(Class<?> type, String property) throws Exception {
        String resource = type.getName().replace('.', '/') + ".class";
        assertEquals("Current compiled origin for " + type.getSimpleName(),
            Path.of(required(property)).resolve(resource).toRealPath(),
            Path.of(type.getResource("/" + resource).toURI()).toRealPath());
    }

    private static String required(String property) {
        String value = System.getProperty(property);
        assertNotNull("Required dispatch property " + property, value);
        return value;
    }

    private static AssertionError unexpected(String operation) {
        forbidden.add(operation);
        return new AssertionError("Unexpected external operation: " + operation);
    }
}
