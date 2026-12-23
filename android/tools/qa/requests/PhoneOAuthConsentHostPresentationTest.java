package dev.aicore.app.phone;

import static org.junit.Assert.*;
import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import dev.aicore.app.R;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;
import kotlin.Unit;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowViewRootImpl;

/** SOURCE-PREPARED HOST_PRESENTATION fixture; compile/runtime admission is coordinated separately.
 * Actual PhoneOAuthConsent, NativePermissionDialog, PhoneSession and PhoneExecution classes.
 * Lease/consent constructor values are synthetic immutable presentation inputs, not native receipts.
 * The existing decide seam records only: never call session.respondToOAuthConsent, open, JNI,
 * authentication, provider, listener or transport methods. Executor inspection is read-only;
 * no private state mutation, worker shutdown override or keepalive changes.
 * Public Robolectric view-root focus delivery models a modal window, not physical focus behavior.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, qualifiers = "en-rUS-w420dp-h800dp-mdpi",
    instrumentedPackages = {"smallthingz.ui.animation.view"},
    shadows = {ActualPhoneActivityIsolation.NoPrivateBootstrap.class,
        ActualPhoneActivityIsolation.NoHostRootDiscovery.class,
        ActualPhoneActivityIsolation.NoServiceLaunch.class,
        ActualPhoneActivityIsolation.NativeBridgeFence.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class PhoneOAuthConsentHostPresentationTest {
    public static final class Host extends Activity {
        boolean foreground;
        @Override public void onCreate(Bundle state) {
            setTheme(android.R.style.Theme_Material_Light_NoActionBar);
            super.onCreate(state);
            setContentView(new FrameLayout(this));
        }
        @Override public void onResume() { super.onResume(); foreground = true; }
        @Override public void onPause() { foreground = false; super.onPause(); }
    }

    private record Decision(PhoneSession owner, View surface, PendingOAuthConsent consent, boolean allow,
        boolean surfaceFocused, boolean activityFocused) {}
    private final List<Decision> decisions = new ArrayList<>();
    private ActualPhoneActivityIsolation isolation;
    private ActivityController<Host> controller;
    private Host activity;
    private PhoneExecution execution;
    private PhoneSession owner;
    private PhoneOAuthConsent helper;
    private PendingOAuthLease lease;
    private boolean decisionAccepted = true;

    /** One selected case per fresh JVM; no silent skips or fallback presentation. */
    public static void main(String[] args) {
        if (args.length != 1 || !List.of("modalAllowDenyUsesSurfaceFocus", "backPauseAndRecreationRetireOldSurfaces",
            "compactDoubleTextKeepsActualModalActionsReachable").contains(args[0])) {
            throw new IllegalArgumentException("Select one exact HOST_PRESENTATION case");
        }
        org.junit.runner.JUnitCore core = new org.junit.runner.JUnitCore();
        final int[] assumptions = {0};
        core.addListener(new org.junit.runner.notification.RunListener() {
            @Override public void testAssumptionFailure(org.junit.runner.notification.Failure f) { assumptions[0]++; }
        });
        org.junit.runner.Result result = core.run(org.junit.runner.Request.method(PhoneOAuthConsentHostPresentationTest.class, args[0]));
        for (org.junit.runner.notification.Failure f : result.getFailures()) System.err.println(f.getTrace());
        System.out.println("HOST_PRESENTATION run=" + result.getRunCount() + " failures=" + result.getFailureCount()
            + " ignored=" + result.getIgnoreCount() + " assumptions=" + assumptions[0]);
        // Preserve diagnostics before the standard standalone host-runner exit. JUnit's @After
        // has already checked actual owner cleanup; exit must never turn its failure into success.
        Thread.getAllStackTraces().forEach((thread, trace) -> {
            if (thread == Thread.currentThread() || thread.isDaemon() || !thread.isAlive()) return;
            System.out.println("HOST_REMAINING_NONDAEMON name=" + thread.getName() + " state=" + thread.getState());
            for (StackTraceElement frame : trace) System.out.println("  at " + frame);
        });
        System.exit(result.wasSuccessful() && result.getRunCount() == 1
            && result.getIgnoreCount() == 0 && assumptions[0] == 0 ? 0 : 1);
    }

    private void start(boolean compact) throws Exception {
        bindDirectory(PhoneOAuthConsent.class, "control.oauthPresentation.overlay");
        bindDirectory(PhoneSession.class, "control.oauthPresentation.overlay");
        bindDirectory(PhoneOAuthConsentPoll.class, "control.oauthPresentation.overlay");
        bindDirectory(PendingOAuthLease.class, "control.oauthPresentation.overlay");
        bindDirectory(PendingOAuthConsent.class, "control.oauthPresentation.overlay");
        bindDirectory(R.class, "control.oauthPresentation.rclasses");
        bindDirectory(PhoneOAuthConsentHostPresentationTest.class, "control.oauthPresentation.fixtureClasses");
        bindJar(PhoneExecution.class, "control.oauthPresentation.appJar");
        bindJar(PhoneStyle.class, "control.oauthPresentation.appJar");
        bindJar(smallthingz.ui.components.NativePermissionDialog.class, "control.oauthPresentation.sharedJar");
        assertNull("No live/installed session is used", PhoneSession.Companion.getCurrent());
        assertNull("No Shizuku binder is supplied", rikka.shizuku.Shizuku.getBinder());
        Path sandbox = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
        Application app = RuntimeEnvironment.getApplication();
        assertTrue(app.getDataDir().toPath().toRealPath().startsWith(sandbox));
        isolation = new ActualPhoneActivityIsolation();
        if (compact) RuntimeEnvironment.setQualifiers("en-rUS-w380dp-h297dp-mdpi");
        RuntimeEnvironment.setFontScale(compact ? 2f : 1f);
        execution = new PhoneExecution(app, () -> Unit.INSTANCE);
        // URI parsing only. This real transport is never opened or called.
        PhoneTransport unopened = new PhoneTransport("https://presentation-fixture.invalid", "0".repeat(64));
        owner = new PhoneSession(app, unopened, Collections.emptySet(), null, execution, null, false, false);
        assertTrue(owner.getActive());
        assertTrue(owner.usesExecution(execution));
        lease = new PendingOAuthLease("0".repeat(64), 1L, 34561, 34562, null);
        newHost();
    }

    private void newHost() {
        controller = Robolectric.buildActivity(Host.class).setup().visible();
        activity = controller.get();
        controller.windowFocusChanged(true);
        settle();
        assertTrue(activity.foreground && activity.hasWindowFocus());
        helper = new PhoneOAuthConsent(activity,
            candidate -> candidate == owner && activity.foreground && !activity.isFinishing() && !activity.isDestroyed(),
            (candidate, surface, consent, allow) -> {
                assertSame(owner, candidate);
                assertTrue(helper.ownsSurface(candidate, surface, consent));
                decisions.add(new Decision(candidate, surface, consent, allow, surface.hasWindowFocus(), activity.hasWindowFocus()));
                // This callback is exclusively a presentation recorder. No authorization is performed.
                return decisionAccepted;
            });
    }

    private PendingOAuthConsent offer(String transaction, boolean longText) {
        return new PendingOAuthConsent(lease, transaction, "synthetic-not-a-native-capability", "synthetic-session",
            longText ? "Presentation client ".repeat(24) : "Presentation client",
            "https://presentation-fixture.invalid", "https://presentation-fixture.invalid/mcp",
            longText ? "https://client-fixture.invalid/return/" + "long-segment/".repeat(24) : "https://client-fixture.invalid/return",
            "mcp", SystemClock.elapsedRealtime() + 300_000L);
    }

    private Dialog show(PendingOAuthConsent consent) {
        helper.refresh(owner, consent);
        settle();
        Dialog dialog = ShadowDialog.getLatestDialog();
        assertNotNull("Actual helper must create its modal", dialog);
        assertTrue(dialog.isShowing());
        assertEquals(Gravity.BOTTOM, dialog.getWindow().getAttributes().gravity & Gravity.VERTICAL_GRAVITY_MASK);
        View decor = dialog.getWindow().getDecorView();
        assertTrue(decor.isAttachedToWindow() && decor.isShown());
        controller.windowFocusChanged(false);
        // Public retained Robolectric API dispatches through the actual Android ViewRoot.
        // Never edit attachInfo/inputFocused or call a private production response function.
        ShadowViewRootImpl root = Shadow.extract(decor.getParent());
        root.callWindowFocusChanged(true);
        settle();
        assertTrue("Modal surface owns framework-simulated focus", decor.hasWindowFocus());
        assertFalse("Activity focus is not substituted for modal focus", activity.hasWindowFocus());
        assertNotSame(activity.getWindow().getDecorView().getWindowToken(), decor.getWindowToken());
        assertNotNull(ownedBody(dialog, consent));
        return dialog;
    }

    @Test public void modalAllowDenyUsesSurfaceFocus() throws Exception {
        start(false);
        PendingOAuthConsent allow = offer("allow", false);
        Dialog first = show(allow);
        capture(first, "01-modal-allow");
        click(first, R.string.agent_requests_approve);
        assertFalse(first.isShowing());
        assertDecision(0, allow, true);

        PendingOAuthConsent deny = offer("deny", false);
        Dialog second = show(deny);
        decisionAccepted = false;
        click(second, R.string.agent_requests_approve);
        assertTrue("Rejected decision retains the actual modal", second.isShowing());
        assertFalse(action(second, R.string.agent_requests_approve).isEnabled());
        assertTrue(action(second, R.string.agent_requests_reject).isEnabled());
        assertDecision(1, deny, true);
        decisionAccepted = true;
        click(second, R.string.agent_requests_reject);
        assertFalse(second.isShowing());
        assertDecision(2, deny, false);
        assertEquals(3, decisions.size());
    }

    @Test public void backPauseAndRecreationRetireOldSurfaces() throws Exception {
        start(false);
        PendingOAuthConsent dismissed = offer("back", false);
        Dialog first = show(dismissed);
        // Public framework Back entry; the actual dialog's cancel/focus gate remains in force.
        first.onBackPressed();
        settle();
        assertFalse(first.isShowing());
        assertTrue("Back never makes a positive or negative decision", decisions.isEmpty());
        helper.refresh(owner, dismissed);
        assertSame("The same dismissed transaction stays silent", first, ShadowDialog.getLatestDialog());
        assertFalse(first.isShowing());

        PendingOAuthConsent pending = offer("pause", false);
        Dialog beforePause = show(pending);
        View oldAllow = action(beforePause, R.string.agent_requests_approve);
        View oldBody = ownedBody(beforePause, pending);
        helper.pause();
        assertFalse(beforePause.isShowing());
        assertFalse(helper.ownsSurface(owner, oldBody, pending));
        Dialog afterPause = show(pending);
        assertNotSame(beforePause, afterPause);
        oldAllow.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null);
        assertTrue("Retired UI cannot deliver a stale decision", decisions.isEmpty());

        View priorActivityAction = action(afterPause, R.string.agent_requests_approve);
        helper.close();
        controller.pause().stop().destroy();
        newHost();
        Dialog recreated = show(pending);
        assertNotSame(afterPause, recreated);
        priorActivityAction.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null);
        assertTrue(decisions.isEmpty());
        click(recreated, R.string.agent_requests_reject);
        assertDecision(0, pending, false);
        assertEquals(1, decisions.size());
    }

    @Test public void compactDoubleTextKeepsActualModalActionsReachable() throws Exception {
        start(true);
        assertEquals(380, activity.getResources().getDisplayMetrics().widthPixels);
        assertEquals(297, activity.getResources().getDisplayMetrics().heightPixels);
        assertEquals(2f, activity.getResources().getConfiguration().fontScale, 0f);
        PendingOAuthConsent pending = offer("compact", true);
        Dialog dialog = show(pending);
        View decor = dialog.getWindow().getDecorView();
        assertTrue(decor.getWidth() <= 380 && decor.getHeight() <= 297);
        assertEquals(2f, decor.getResources().getConfiguration().fontScale, 0f);
        assertTrue("Actual consent text uses the enlarged typography",
            descendants(ownedBody(dialog, pending), TextView.class).stream().anyMatch(view -> view.getTextSize() > 20f));
        assertReachable(action(dialog, R.string.agent_requests_approve));
        assertReachable(action(dialog, R.string.agent_requests_reject));
        for (ScrollView scroll : descendants(decor, ScrollView.class)) scroll.fullScroll(View.FOCUS_DOWN);
        settle();
        assertReachable(action(dialog, R.string.agent_requests_approve));
        assertReachable(action(dialog, R.string.agent_requests_reject));
        capture(dialog, "02-modal-compact-font2");
        click(dialog, R.string.agent_requests_reject);
        assertDecision(0, pending, false);
    }

    private void assertDecision(int index, PendingOAuthConsent expected, boolean allow) {
        Decision decision = decisions.get(index);
        assertSame(owner, decision.owner());
        assertSame(expected, decision.consent());
        assertEquals(allow, decision.allow());
        assertTrue(decision.surfaceFocused());
        assertFalse(decision.activityFocused());
        assertNull("No real session is opened or installed", PhoneSession.Companion.getCurrent());
    }
    private View ownedBody(Dialog dialog, PendingOAuthConsent consent) {
        for (View view : descendants(dialog.getWindow().getDecorView(), View.class))
            if (helper.ownsSurface(owner, view, consent)) return view;
        throw new AssertionError("Actual helper owns no body in the displayed dialog");
    }
    private View action(Dialog dialog, int labelId) {
        String label = activity.getString(labelId);
        for (View view : descendants(dialog.getWindow().getDecorView(), View.class)) {
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node != null && view.isClickable() && (label.contentEquals(node.getText() == null ? "" : node.getText())
                || label.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription()))) return view;
        }
        throw new AssertionError("Missing actual modal action " + label);
    }
    private void click(Dialog dialog, int label) {
        View view = action(dialog, label);
        assertReachable(view);
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        settle();
    }
    private void assertReachable(View view) {
        Rect visible = new Rect();
        assertTrue(view.isEnabled() && view.isShown() && view.getGlobalVisibleRect(visible));
        assertEquals("Complete action height is visible", view.getHeight(), visible.height());
        assertEquals("Complete action width is visible", view.getWidth(), visible.width());
        assertTrue(view.getHeight() >= 48 * view.getResources().getDisplayMetrics().density);
    }
    private static <T> List<T> descendants(View view, Class<T> type) {
        List<T> found = new ArrayList<>();
        if (type.isInstance(view)) found.add(type.cast(view));
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) found.addAll(descendants(group.getChildAt(i), type));
        return found;
    }
    private static void bindDirectory(Class<?> type, String property) throws Exception {
        Path directory = Path.of(System.getProperty(property)).toRealPath();
        String entry = type.getName().replace('.', '/') + ".class";
        java.net.URL actual = type.getResource("/" + entry);
        assertEquals("Exact current class origin for " + type.getName(), directory.resolve(entry).toUri().toURL(), actual);
        try (java.io.InputStream stream = actual.openStream()) {
            assertArrayEquals(Files.readAllBytes(directory.resolve(entry)), stream.readAllBytes());
        }
    }
    private static void bindJar(Class<?> type, String property) throws Exception {
        Path jar = Path.of(System.getProperty(property)).toRealPath();
        String entry = type.getName().replace('.', '/') + ".class";
        java.net.URL actual = type.getResource("/" + entry);
        assertEquals("Exact retained dependency for " + type.getName(), "jar:" + jar.toUri().toURL() + "!/" + entry, actual.toString());
        try (ZipFile archive = new ZipFile(jar.toFile()); java.io.InputStream expected = archive.getInputStream(archive.getEntry(entry));
                java.io.InputStream observed = actual.openStream()) {
            assertArrayEquals(expected.readAllBytes(), observed.readAllBytes());
        }
    }
    private void settle() { Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500)); }
    private void capture(Dialog dialog, String name) throws Exception {
        Path directory = Path.of(System.getProperty("control.oauthPresentation.output")).toRealPath();
        View decor = dialog.getWindow().getDecorView();
        Bitmap bitmap = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
        try (java.io.OutputStream output = Files.newOutputStream(directory.resolve(name + ".png"))) {
            decor.draw(new Canvas(bitmap));
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output));
        } finally { bitmap.recycle(); }
    }
    private static ThreadPoolExecutor inspectPool(Class<?> type, Object receiver, String name) throws Exception {
        // Root-authorized diagnostic access only. Never change the field or executor policy.
        java.lang.reflect.Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        Object value = field.get(receiver);
        assertTrue(type.getSimpleName() + "." + name + " must be the actual executor", value instanceof ThreadPoolExecutor);
        return (ThreadPoolExecutor) value;
    }
    private void assertOwnerWorkersRetired() throws Exception {
        if (owner == null || execution == null) return;
        assertFalse("Stopped synthetic owner must be inactive", owner.getActive());
        List<String> names = List.of("session.transport", "session.connectionChecks", "session.process", "execution");
        List<ThreadPoolExecutor> pools = List.of(
            inspectPool(PhoneSession.class, null, "worker"),
            inspectPool(PhoneSession.class, null, "connectionChecks"),
            inspectPool(PhoneSession.class, owner, "processWorker"),
            inspectPool(PhoneExecution.class, execution, "worker"));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(22);
        while (pools.stream().anyMatch(pool -> pool.getActiveCount() != 0 || !pool.getQueue().isEmpty()
                || pool.getPoolSize() != 0) && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        for (int index = 0; index < pools.size(); index++) {
            ThreadPoolExecutor pool = pools.get(index);
            String name = names.get(index);
            System.out.println("HOST_OWNER_POOL " + name + " active=" + pool.getActiveCount()
                + " queued=" + pool.getQueue().size() + " size=" + pool.getPoolSize()
                + " completed=" + pool.getCompletedTaskCount() + " shutdown=" + pool.isShutdown());
            assertEquals(name + " has no active work", 0, pool.getActiveCount());
            assertTrue(name + " queue is empty", pool.getQueue().isEmpty());
            assertEquals(name + " threads retire naturally", 0, pool.getPoolSize());
        }
        assertTrue("Session process worker was shut down by actual stop", pools.get(2).isTerminated());
        assertTrue("Execution worker was shut down by actual close", pools.get(3).isTerminated());
    }
    @After public void close() throws Exception {
        try {
            if (helper != null) helper.close();
            if (owner != null) owner.stop("", () -> Unit.INSTANCE);
        } finally {
            try { if (execution != null) execution.close(); }
            finally { if (controller != null) controller.pause().stop().destroy(); }
        }
        assertNull(PhoneSession.Companion.getCurrent());
        assertNull(rikka.shizuku.Shizuku.getBinder());
        if (isolation != null) { isolation.verifyIsolation(); isolation.close(); }
        assertOwnerWorkersRetired();
    }
}
