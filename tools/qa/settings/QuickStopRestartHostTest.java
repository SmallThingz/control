package dev.aicore.app.phone;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.*;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import dev.aicore.app.R;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function2;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowChoreographer;
import smallthingz.ui.components.NativeToggleRow;

/** Real Home, tunnel worker and retirement callback with controlled connector and listener boundaries. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, shadows = {
    ActualPhoneActivityIsolation.NoPrivateBootstrap.class, ActualPhoneActivityIsolation.NoHostRootDiscovery.class,
    ActualPhoneActivityIsolation.NativeBridgeFence.class, ActualPhoneActivityIsolation.NoServiceLaunch.class,
    QuickStopRestartHostTest.Connector.class, QuickStopRestartHostTest.Child.class,
    QuickStopRestartHostTest.Listener.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class QuickStopRestartHostTest {
    private static final CountDownLatch launching = new CountDownLatch(1);
    private static final CountDownLatch returnChild = new CountDownLatch(1);
    private static final CountDownLatch reapAttempt = new CountDownLatch(1);
    private static volatile boolean allowReap;

    @Implements(value = QuickCloudflareConnector.class, isInAndroidSdk = false)
    public static class Connector {
        @Implementation protected QuickCloudflareConnector.Child launch(Context context, String origin, long ticket,
                Function2<?, ?, ?> callback) throws InterruptedException {
            launching.countDown();
            assertTrue(returnChild.await(10, SECONDS));
            return Shadow.newInstanceOf(QuickCloudflareConnector.Child.class);
        }
    }

    @Implements(value = QuickCloudflareConnector.Child.class, isInAndroidSdk = false)
    public static class Child {
        @Implementation protected boolean isAlive() { return false; }
        @Implementation protected void closeOutput() {}
        @Implementation protected boolean terminateAndReap(long timeoutMillis) {
            reapAttempt.countDown();
            return allowReap;
        }
    }

    @Implements(value = PhoneBridgeAuthentication.class, isInAndroidSdk = false)
    public static class Listener {
        @Implementation protected boolean closeOAuthGate(PendingOAuthLease lease) {
            lease.getClosed$app().set(true);
            return true;
        }
    }

    private static void toggleAndroid(NativeToggleRow row, boolean expectedChecked) {
        assertTrue(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        AccessibilityNodeInfo node = row.createAccessibilityNodeInfo();
        assertNotNull(node);
        try {
            assertEquals(expectedChecked, node.isChecked());
        } finally {
            node.recycle();
        }
    }

    private static void pumpFrameworkFrame(ActualPhoneActivityIsolation isolation, PhoneActivity activity)
            throws Exception {
        boolean pausedBefore = ShadowChoreographer.isPaused();
        Duration delayBefore = ShadowChoreographer.getFrameDelay();
        try {
            ShadowChoreographer.setPaused(false);
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
            isolation.advanceUiTime(activity, 16);
        } finally {
            ShadowChoreographer.setPaused(pausedBefore);
            ShadowChoreographer.setFrameDelay(delayBefore);
        }
    }

    @Test public void homeStartWaitsForConnectorAndListenerAfterStopDuringLaunch() throws Exception {
        ActualPhoneActivityIsolation isolation = new ActualPhoneActivityIsolation();
        CountDownLatch retiringListener = new CountDownLatch(1);
        CompletableFuture<Void> listenerReleased = new CompletableFuture<>();
        CountDownLatch stopped = new CountDownLatch(1);
        Object owner = new Object();
        PendingOAuthLease lease = new PendingOAuthLease("a".repeat(64), 1, 18766, 18765, null);
        PhoneTunnel tunnel = PhoneTunnel.INSTANCE;
        boolean accepted = false;
        try {
            PhoneActivity activity = isolation.openHome("LIGHT", 1f, 420, 900);
            SharedPreferences prefs = activity.createDeviceProtectedStorageContext()
                .getSharedPreferences("control.tunnel", Context.MODE_PRIVATE);
            assertTrue(prefs.getAll().isEmpty());
            assertTrue(prefs.edit().putString("provider", "CLOUDFLARE").putString("cloudflareMode", "QUICK").commit());
            assertTrue(Shadow.extract(QuickCloudflareConnector.INSTANCE) instanceof Connector);
            assertTrue(Shadow.extract(PhoneBridgeAuthentication.INSTANCE) instanceof Listener);
            View start = PhoneActivityPublicUi.action(activity, R.string.rc_home_start);
            assertFalse("Fixture starts with empty target selection", start.isEnabled());
            NativeToggleRow android = PhoneActivityPublicUi.views(PhoneActivityPublicUi.decor(activity)).stream()
                .filter(view -> view instanceof NativeToggleRow && view.isShown())
                .map(NativeToggleRow.class::cast)
                .filter(row -> PhoneActivityPublicUi.views(row).stream().anyMatch(view ->
                    view instanceof TextView && "Android".contentEquals(((TextView) view).getText())))
                .findFirst().orElseThrow();
            android.requestRectangleOnScreen(new Rect(0, 0, android.getWidth(), android.getHeight()), true);
            isolation.settleLayout(activity);
            toggleAndroid(android, true);
            assertTrue("Selecting Android enables Start before the run", start.isEnabled());
            toggleAndroid(android, false);
            assertFalse(start.isEnabled());

            accepted = tunnel.startQuick(owner, lease, new PhoneTunnel.QuickOwnerPort() {
                @Override public boolean ownsLease(PendingOAuthLease candidate) { return candidate == lease; }
                @Override public void retireLease(Object captured, long ticket, PendingOAuthLease candidate,
                        QuickLinkPhase phase, Function0<Unit> finished) {
                    assertSame(owner, captured);
                    assertSame(lease, candidate);
                    assertSame(QuickLinkPhase.STOP_REQUESTED, phase);
                    retiringListener.countDown();
                    listenerReleased.thenRun(finished::invoke);
                }
                @Override public void onState(Object captured, long ticket, PendingOAuthLease candidate,
                        PhoneTunnel.State state, QuickLinkPhase phase) {
                    if (state == PhoneTunnel.State.STOPPED) stopped.countDown();
                }
            });
            assertTrue(accepted);
            assertTrue(launching.await(5, SECONDS));
            tunnel.stopQuick(owner);
            returnChild.countDown();
            assertTrue(reapAttempt.await(5, SECONDS));

            toggleAndroid(android, true);
            assertFalse("A selected target cannot enable Start before reap", start.isEnabled());
            assertEquals(1L, retiringListener.getCount());

            allowReap = true;
            assertTrue(retiringListener.await(5, SECONDS));
            pumpFrameworkFrame(isolation, activity);
            assertFalse("Reap alone cannot enable Start", start.isEnabled());
            toggleAndroid(android, false);
            toggleAndroid(android, true);
            assertFalse("Home still gates Start on a fresh render while the listener retires", start.isEnabled());
            AtomicInteger notifications = new AtomicInteger();
            try (AutoCloseable subscription = BridgeAvailabilityService.Companion.observe(() -> {
                notifications.incrementAndGet();
                return Unit.INSTANCE;
            })) {
                listenerReleased.complete(null);
                assertTrue(stopped.await(5, SECONDS));
                pumpFrameworkFrame(isolation, activity);
                assertTrue("The service observer receives a notification after retirement", notifications.get() > 0);
                assertTrue("The same Home button enables on retirement without another input", start.isEnabled());
                assertTrue("The current Home Start is enabled",
                    PhoneActivityPublicUi.action(activity, R.string.rc_home_start).isEnabled());
            }
        } finally {
            allowReap = true;
            returnChild.countDown();
            listenerReleased.complete(null);
            try {
                if (accepted) {
                    tunnel.stopQuick(owner);
                    assertTrue(stopped.await(5, SECONDS));
                }
            } finally {
                isolation.close();
            }
        }
    }
}
