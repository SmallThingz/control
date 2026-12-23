package dev.aicore.app.phone.browser;

import android.animation.ValueAnimator;
import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.graphics.Insets;
import android.os.UserManager;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebView;
import android.window.BackEvent;
import android.window.OnBackAnimationCallback;
import android.window.OnBackInvokedCallback;
import dev.aicore.app.R;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Properties;
import java.util.Set;
import java.util.function.Supplier;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;
import org.w3c.dom.Element;
import smallthingz.ui.components.NativePageTransition;

import static org.junit.Assert.*;

/** Uses the browser Apps host sandbox, production class overlay and merged resources. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "en-rUS-w380dp-h640dp-port-mdpi",
    shadows = BrowserAppsPredictiveBackHostTest.AppProcess.class,
    instrumentedPackages = {"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class BrowserAppsPredictiveBackHostTest {
    private static final String TITLE = "Synthetic predictive Back app";
    private final Set<OnBackInvokedCallback> capturedAppCallbacks = Collections.newSetFromMap(new IdentityHashMap<>());
    private ActivityController<BrowserAppsActivity> controller;
    private BrowserAppsActivity activity;
    private ApplicationInfo installedAppInfo;
    private boolean originalBackEnabled;
    private View decor;
    private float previousScale;
    private boolean previouslyPaused;
    private Duration previousFrameDelay;

    @Implements(Application.class)
    public static class AppProcess extends ShadowApplication {
        @Implementation protected static String getProcessName() {
            return System.getProperty("control.apps.package") + ":browser_apps";
        }
    }

    @Before public void launchApps() throws Exception {
        previousScale = ValueAnimator.getDurationScale();
        previouslyPaused = ShadowChoreographer.isPaused();
        previousFrameDelay = ShadowChoreographer.getFrameDelay();
        Application app = RuntimeEnvironment.getApplication();
        assertEquals("dev.aicore.app.phone.ControlApplication", app.getClass().getName());
        assertEquals(System.getProperty("control.apps.package"), app.getPackageName());
        Path sandbox = Path.of(System.getProperty("control.apps.sandbox")).toRealPath();
        assertTrue(app.getFilesDir().toPath().toRealPath().startsWith(sandbox));
        assertTrue(app.getNoBackupFilesDir().toPath().toRealPath().startsWith(sandbox));
        String resource = "dev/aicore/app/phone/browser/BrowserAppsActivity.class";
        Path expected = Path.of(System.getProperty("control.apps.expectedClasses"));
        assertEquals(expected.resolve(resource).toRealPath(),
            Path.of(BrowserAppsActivity.class.getResource("/" + resource).toURI()).toRealPath());
        var info = app.getPackageManager().getActivityInfo(new ComponentName(app, BrowserAppsActivity.class), 0);
        assertFalse(info.exported);
        assertEquals(app.getPackageName() + ":browser_apps", info.processName);
        assertEquals(info.processName, Application.getProcessName());
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        new BrowserAppStore(app).put("predictive-back-app", TITLE, "<!doctype html><p>Synthetic body</p>");
        representInstalledBackDefault(app);
        controller = Robolectric.buildActivity(BrowserAppsActivity.class, new Intent(app, BrowserAppsActivity.class));
        controller.setup().visible().windowFocusChanged(true);
        activity = controller.get();
        decor = activity.getWindow().getDecorView();
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowChoreographer.setPaused(true);
        await(() -> action(decor, TITLE), "Apps row");
    }

    @After public void closeApps() throws Exception {
        try {
            if (controller != null) controller.close();
        } finally {
            try {
                if (installedAppInfo != null && !originalBackEnabled) {
                    ReflectionHelpers.callInstanceMethod(installedAppInfo, "setEnableOnBackInvokedCallback",
                        ReflectionHelpers.ClassParameter.from(boolean.class, originalBackEnabled));
                }
            } finally {
                ShadowChoreographer.setFrameDelay(previousFrameDelay);
                ShadowChoreographer.setPaused(previouslyPaused);
                setScale(previousScale);
            }
        }
    }

    private void representInstalledBackDefault(Application app) throws Exception {
        ApplicationInfo info = app.getApplicationInfo();
        assertEquals(36, android.os.Build.VERSION.SDK_INT);
        assertEquals(37, info.targetSdkVersion);
        Class<?> flags = Class.forName("com.android.internal.hidden_from_bootclasspath.com.android.window.flags.Flags");
        assertTrue(ReflectionHelpers.<Boolean>callStaticMethod(flags, "predictiveBackDefaultEnableSdk36"));
        var config = new Properties();
        try (var stream = getClass().getResourceAsStream("/com/android/tools/test_config.properties")) {
            assertNotNull("The retained merged manifest configuration is present", stream);
            config.load(stream);
        }
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        var manifest = factory.newDocumentBuilder().parse(new java.io.File(config.getProperty("android_merged_manifest")));
        String android = "http://schemas.android.com/apk/res/android";
        Element usesSdk = (Element) manifest.getElementsByTagName("uses-sdk").item(0);
        assertEquals("37", usesSdk.getAttributeNS(android, "targetSdkVersion"));
        Element application = (Element) manifest.getElementsByTagName("application").item(0);
        assertTrue("Application Back admission is absent or explicitly true",
            !application.hasAttributeNS(android, "enableOnBackInvokedCallback") ||
                application.getAttributeNS(android, "enableOnBackInvokedCallback").equals("true"));
        var activities = application.getElementsByTagName("activity");
        Element appsActivity = null;
        for (int i = 0; i < activities.getLength(); i++) {
            Element candidate = (Element) activities.item(i);
            if (candidate.getAttributeNS(android, "name").equals(BrowserAppsActivity.class.getName())) {
                assertNull("The standalone Apps activity has one manifest entry", appsActivity);
                appsActivity = candidate;
            }
        }
        assertNotNull("The standalone Apps manifest entry is present", appsActivity);
        assertTrue("Standalone Apps Back admission is absent or explicitly true",
            !appsActivity.hasAttributeNS(android, "enableOnBackInvokedCallback") ||
                appsActivity.getAttributeNS(android, "enableOnBackInvokedCallback").equals("true"));

        // Represent the SDK 36 installed default omitted by Robolectric's legacy package parser.
        originalBackEnabled = ReflectionHelpers.callInstanceMethod(info, "isOnBackInvokedCallbackEnabled");
        installedAppInfo = info;
        if (!originalBackEnabled) {
            ReflectionHelpers.callInstanceMethod(info, "setEnableOnBackInvokedCallback",
                ReflectionHelpers.ClassParameter.from(boolean.class, true));
        }
        assertTrue(ReflectionHelpers.<Boolean>callInstanceMethod(info, "isOnBackInvokedCallbackEnabled"));
    }

    @Test public void liveViewerReversesCancelsAndCommitsToList() throws Exception {
        assertAppBackUnregistered();
        View row = await(() -> action(decor, TITLE), "Apps row");
        assertTrue(row.requestFocusFromTouch());
        assertFalse(decor.isInTouchMode());
        WebView page = openViewer();
        View pane = pane();
        View back = await(() -> action(pane, activity.getString(R.string.browser_apps_back_to_list)), "viewer Back");
        assertTrue(back.requestFocusFromTouch());
        assertSame(back, decor.findFocus());
        OnBackAnimationCallback preview = viewerBack();
        assertResting(pane);
        preview.onBackStarted(event(0f));
        preview.onBackProgressed(event(.3f));
        assertPose(pane, .3f);
        preview.onBackProgressed(event(.8f));
        assertPose(pane, .8f);
        back.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null);
        assertSame("The toolbar cannot commit the preview", page, currentPage());
        assertFalse(host().admitsSurfaceInput(back));
        assertResting(host());
        assertEquals(1, host().getChildCount());
        preview.onBackProgressed(event(.3f));
        assertPose(pane, .3f);
        preview.onBackProgressed(event(.8f));
        preview.onBackCancelled();
        assertPose(pane, .8f);
        ValueAnimator returning = ReflectionHelpers.getField(preview, "returning");
        assertNotNull("Cancellation owns a production return animator", returning);
        assertTrue(returning.isStarted());
        assertTrue(returning.getDuration() > 1L);
        float startAlpha = pane.getAlpha();
        // Seek the production return animator to verify its authored pose and settlement.
        returning.setCurrentPlayTime(returning.getDuration() / 2L);
        String returnEvidence = "CANCEL_PHASE " + cancelState(preview, returning, pane, back, page);
        System.out.println(returnEvidence);
        assertSame(returning, ReflectionHelpers.getField(preview, "returning"));
        assertTrue(returnEvidence, pane.getAlpha() > startAlpha && pane.getAlpha() < 1f);
        assertEquals((1f - pane.getAlpha()) * 8f * pane.getResources().getDisplayMetrics().density,
            pane.getTranslationY(), .05f);
        assertSame(preview, topBack());
        assertSame(preview, ReflectionHelpers.getField(activity, "back"));
        assertSame(pane, pane());
        assertSame(page, currentPage());
        assertSame(back, decor.findFocus());
        assertFalse(host().admitsSurfaceInput(back));
        returning.end();
        OnBackAnimationCallback next = await(() -> topBack() instanceof OnBackAnimationCallback callback
            && callback != preview ? callback : null, "renewed viewer callback");
        capturedAppCallbacks.add(next);
        assertResting(pane);
        assertTrue(host().admitsSurfaceInput(back));
        assertSame(page, currentPage());
        assertSame(back, decor.findFocus());
        assertFalse(Shadows.shadowOf(page).wasDestroyCalled());

        next.onBackStarted(event(0f));
        next.onBackProgressed(event(.7f));
        next.onBackInvoked();
        next.onBackInvoked();
        assertReturnedToList(page);
        View returned = await(() -> action(decor, TITLE), "returned Apps row");
        await(() -> decor.findFocus() == returned ? returned : null, "focus returned to the selected Apps row");
        // Exercise the ordinary/legacy root Back route after the predictive viewer return.
        activity.onBackPressed();
        assertTrue("Ordinary root Back finishes the standalone Apps activity", activity.isFinishing());
    }

    @Test public void pauseAndPaneReplacementRetireOldGestures() throws Exception {
        WebView page = openViewer();
        View pane = pane();
        OnBackAnimationCallback beforePause = viewerBack();
        beforePause.onBackStarted(event(0f));
        beforePause.onBackProgressed(event(.8f));
        beforePause.onBackCancelled();
        controller.windowFocusChanged(false).pause();
        assertAppBackUnregistered();
        assertResting(pane);
        assertTrue(host().admitsSurfaceInput(pane));
        controller.resume().windowFocusChanged(true);
        await(() -> currentPage() == page && page.isShown() ? page : null, "resumed viewer");
        setScale(1f);
        OnBackAnimationCallback resumed = viewerBack();
        assertNotSame(beforePause, resumed);
        resumed.onBackStarted(event(0f));
        resumed.onBackProgressed(event(.5f));
        deliverStaleGesture(beforePause);
        assertPose(pane, .5f);
        assertSame(page, currentPage());

        assertTrue(Shadows.shadowOf(page).getWebViewClient().onRenderProcessGone(page, new RenderProcessGoneDetail() {
            @Override public boolean didCrash() { return true; }
            @Override public int rendererPriorityAtExit() { return WebView.RENDERER_PRIORITY_IMPORTANT; }
        }));
        await(() -> action(decor, activity.getString(R.string.rc_browser_reload)), "viewer retry");
        View status = pane();
        assertNotSame(pane, status);
        assertResting(pane);
        assertTrue(host().admitsSurfaceInput(status));
        OnBackAnimationCallback current = viewerBack();
        assertNotSame(resumed, current);
        current.onBackStarted(event(0f));
        current.onBackProgressed(event(.6f));
        deliverStaleGesture(resumed);
        assertPose(status, .6f);
        assertSame(status, pane());
        current.onBackInvoked();
        assertReturnedToList(page);
    }

    @Test public void imeInsetsRetirePreviewButKeepViewerBackFallback() throws Exception {
        WebView page = openViewer();
        View pane = pane();
        OnBackAnimationCallback beforeIme = viewerBack();
        beforeIme.onBackStarted(event(0f));
        beforeIme.onBackProgressed(event(.6f));
        assertPose(pane, .6f);

        host().dispatchApplyWindowInsets(new WindowInsets.Builder()
            .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, 120))
            .setVisible(WindowInsets.Type.ime(), true).build());
        OnBackAnimationCallback withIme = viewerBack();
        assertNotSame(beforeIme, withIme);
        deliverStaleGesture(beforeIme);
        withIme.onBackStarted(event(0f));
        withIme.onBackProgressed(event(.8f));
        assertResting(pane);
        assertTrue(host().admitsSurfaceInput(pane));
        assertSame(page, currentPage());
        // The platform IME takes precedence when it has a registered callback.
        withIme.onBackInvoked();
        assertReturnedToList(page);
    }

    private WebView openViewer() throws Exception {
        View row = await(() -> action(decor, TITLE), "Apps row");
        assertTrue(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        WebView page = await(this::currentPage, "live WebView");
        setScale(1f);
        return page;
    }

    private void assertReturnedToList(WebView page) throws Exception {
        await(() -> action(decor, TITLE), "reloaded Apps row");
        assertNull(currentPage());
        assertNull(page.getParent());
        assertTrue(Shadows.shadowOf(page).wasDestroyCalled());
        assertFalse(activity.isFinishing());
        assertTrue(host().admitsSurfaceInput(pane()));
        assertAppBackUnregistered();
    }

    private void assertAppBackUnregistered() {
        String state = backState("appBackUnregistered");
        System.out.println(state);
        assertNull("Apps releases its Back registration " + state, ReflectionHelpers.getField(activity, "back"));
        Object root = ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl");
        Object dispatcher = ReflectionHelpers.callInstanceMethod(root, "getOnBackInvokedDispatcher");
        java.util.Map<?, ?> callbacks = ReflectionHelpers.getField(dispatcher, "mAllCallbacks");
        OnBackInvokedCallback top = topBack();
        for (OnBackInvokedCallback captured : capturedAppCallbacks) {
            assertFalse("The dispatcher releases the captured Apps callback " + identity(captured) + " " + state,
                callbacks.containsKey(captured));
            assertNotSame("The top callback releases the captured Apps owner " + state, captured, top);
        }
    }

    private OnBackInvokedCallback topBack() {
        Object root = ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl");
        Object dispatcher = ReflectionHelpers.callInstanceMethod(root, "getOnBackInvokedDispatcher");
        return ReflectionHelpers.callInstanceMethod(dispatcher, "getTopCallback");
    }

    private OnBackAnimationCallback viewerBack() {
        OnBackInvokedCallback callback = topBack();
        String state = backState("viewer") + " evaluatedTop=" + identity(callback);
        System.out.println(state);
        assertTrue("The selected viewer owns local Back " + state, callback instanceof OnBackAnimationCallback);
        assertSame("The registered Apps owner is the actual top callback " + state,
            ReflectionHelpers.getField(activity, "back"), callback);
        capturedAppCallbacks.add(callback);
        return (OnBackAnimationCallback) callback;
    }

    private String backState(String phase) {
        return "BACK_DIAGNOSTIC phase=" + phase + " " + observed(() -> {
            Object root = ReflectionHelpers.callInstanceMethod(decor, "getViewRootImpl");
            Object rootDispatcher = ReflectionHelpers.callInstanceMethod(root, "getOnBackInvokedDispatcher");
            Object activityDispatcher = activity.getOnBackInvokedDispatcher();
            Object windowDispatcher = activity.getWindow().getOnBackInvokedDispatcher();
            View pane = pane();
            View owner = pane == null ? host() : pane;
            WindowInsets insets = host().getRootWindowInsets();
            var appInfo = activity.getApplicationInfo();
            return "top=" + observed(() -> identity(topBack())) +
                " appBack=" + observed(() -> identity(ReflectionHelpers.getField(activity, "back"))) +
                " system=" + observed(() -> identity(ReflectionHelpers.getField(activity, "mDefaultBackCallback"))) +
                " resumed=" + observed(() -> ReflectionHelpers.getField(activity, "resumed")) +
                " platformResumed=" + observed(() -> ReflectionHelpers.callInstanceMethod(activity, "isResumed")) +
                " activityFocus=" + activity.hasWindowFocus() +
                " decorFocus=" + decor.hasWindowFocus() +
                " windowActive=" + activity.getWindow().isActive() +
                " decorAttached=" + decor.isAttachedToWindow() +
                " pane=" + identity(pane) +
                " paneAttached=" + (pane != null && pane.isAttachedToWindow()) +
                " paneShown=" + (pane != null && pane.isShown()) +
                " paneFocus=" + (pane != null && pane.hasWindowFocus()) +
                " owner=" + identity(owner) +
                " ownerAttached=" + owner.isAttachedToWindow() +
                " ownerShown=" + owner.isShown() +
                " ownerFocus=" + owner.hasWindowFocus() +
                " hostAttached=" + host().isAttachedToWindow() +
                " hostFocus=" + host().hasWindowFocus() +
                " children=" + host().getChildCount() +
                " selected=" + observed(() -> ReflectionHelpers.getField(activity, "selectedId")) +
                " repositoryGeneration=" + observed(() -> ReflectionHelpers.getField(activity, "selectedRepositoryGeneration")) +
                " clearing=" + observed(() -> ReflectionHelpers.getField(activity, "clearingContent")) +
                " dialog=" + observed(() -> identity(ReflectionHelpers.getField(activity, "externalDialog"))) +
                " ime=" + observed(() -> ReflectionHelpers.getField(activity, "imeVisible")) +
                " rootIme=" + (insets == null ? "unavailable(nullInsets)" : insets.isVisible(WindowInsets.Type.ime())) +
                " finishing=" + activity.isFinishing() + " destroyed=" + activity.isDestroyed() +
                " activityDispatcher=" + identity(activityDispatcher) +
                " windowDispatcher=" + identity(windowDispatcher) +
                " rootDispatcher=" + identity(rootDispatcher) +
                " proxyActual=" + observed(() -> identity(ReflectionHelpers.getField(activityDispatcher, "mActualDispatcher"))) +
                " windowProxyActual=" + observed(() -> identity(ReflectionHelpers.getField(windowDispatcher, "mActualDispatcher"))) +
                " proxyActualTop=" + observed(() -> identity(ReflectionHelpers.callInstanceMethod(
                    ReflectionHelpers.getField(activityDispatcher, "mActualDispatcher"), "getTopCallback"))) +
                " proxyCallbacks=" + observed(() -> ReflectionHelpers.getField(activityDispatcher, "mCallbacks")) +
                " rootCurrentPriority=" + observed(() -> ((java.util.Map<?, ?>) ReflectionHelpers.getField(
                    rootDispatcher, "mAllCallbacks")).get(ReflectionHelpers.getField(activity, "back"))) +
                " rootCallbacks=" + observed(() -> ReflectionHelpers.getField(rootDispatcher, "mAllCallbacks")) +
                " sdk=" + android.os.Build.VERSION.SDK_INT + " targetSdk=" + appInfo.targetSdkVersion +
                " appFlags=" + Integer.toHexString(appInfo.flags) +
                " appPrivateFlags=" + observed(() -> ReflectionHelpers.getField(appInfo, "privateFlags")) +
                " appPrivateFlagsExt=" + observed(() -> ReflectionHelpers.getField(appInfo, "privateFlagsExt")) +
                " appBackEnabled=" + observed(() -> ReflectionHelpers.callInstanceMethod(appInfo, "isOnBackInvokedCallbackEnabled")) +
                " activityFlags=" + observed(() -> ReflectionHelpers.getField(
                    ReflectionHelpers.getField(activity, "mActivityInfo"), "flags")) +
                " activityPrivateFlags=" + observed(() -> ReflectionHelpers.getField(
                    ReflectionHelpers.getField(activity, "mActivityInfo"), "privateFlags")) +
                " activityBackOverride=" + observed(() -> ReflectionHelpers.callInstanceMethod(
                    ReflectionHelpers.getField(activity, "mActivityInfo"), "hasOnBackInvokedCallbackEnabled")) +
                " activityBackEnabled=" + observed(() -> ReflectionHelpers.callInstanceMethod(
                    ReflectionHelpers.getField(activity, "mActivityInfo"), "isOnBackInvokedCallbackEnabled")) +
                " platformBackEnabled=" + observed(() -> ReflectionHelpers.callInstanceMethod(
                    rootDispatcher, "isOnBackInvokedCallbackEnabled"));
        });
    }

    private String cancelState(OnBackAnimationCallback callback, ValueAnimator animator, View pane, View focus, WebView page) {
        return observed(() -> "alpha=" + pane.getAlpha() + " y=" + pane.getTranslationY() +
            " capturedReturning=" + identity(animator) +
            " currentReturning=" + observed(() -> identity(ReflectionHelpers.getField(callback, "returning"))) +
            " animatorStarted=" + (animator != null && animator.isStarted()) +
            " animatorRunning=" + (animator != null && animator.isRunning()) +
            " duration=" + (animator == null ? "null" : animator.getDuration()) +
            " playTime=" + (animator == null ? "null" : animator.getCurrentPlayTime()) +
            " animatedValue=" + (animator == null ? "null" : animator.getAnimatedValue()) +
            " retired=" + observed(() -> ReflectionHelpers.getField(callback, "retired")) +
            " started=" + observed(() -> ReflectionHelpers.getField(callback, "started")) +
            " cancelled=" + observed(() -> ReflectionHelpers.getField(callback, "cancelled")) +
            " inputBlock=" + observed(() -> identity(ReflectionHelpers.getField(callback, "inputBlock"))) +
            " callback=" + identity(callback) +
            " top=" + observed(() -> identity(topBack())) +
            " topIsCallback=" + observed(() -> topBack() == callback) +
            " appBackIsCallback=" + observed(() -> ReflectionHelpers.getField(activity, "back") == callback) +
            " samePane=" + (pane() == pane) + " sameFocus=" + (decor.findFocus() == focus) +
            " focus=" + identity(decor.findFocus()) + " samePage=" + (currentPage() == page) +
            " attached=" + pane.isAttachedToWindow() + " shown=" + pane.isShown() +
            " windowVisibility=" + pane.getWindowVisibility() + " windowFocus=" + pane.hasWindowFocus() +
            " activityFocus=" + activity.hasWindowFocus() + " inputAdmitted=" + host().admitsSurfaceInput(focus) +
            " durationScale=" + ValueAnimator.getDurationScale() + " " + backState("cancel"));
    }

    private static String identity(Object value) {
        return value == null ? "null" : value.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(value));
    }

    private static String observed(Supplier<?> read) {
        try {
            return String.valueOf(read.get());
        } catch (RuntimeException | LinkageError failure) {
            return "unavailable(" + failure.getClass().getName() + ": " + failure.getMessage() + ")";
        }
    }

    private NativePageTransition.InputRoot host() {
        ViewGroup content = activity.findViewById(android.R.id.content);
        return (NativePageTransition.InputRoot) content.getChildAt(0);
    }

    private View pane() {
        return host().getChildAt(0);
    }

    private WebView currentPage() {
        ViewGroup page = activity.findViewById(R.id.browser_app_viewer_page);
        if (page != null && page.getChildAt(0) instanceof WebView web && web.getUrl() != null) return web;
        return null;
    }

    private static void deliverStaleGesture(OnBackAnimationCallback stale) {
        stale.onBackStarted(event(0f));
        stale.onBackProgressed(event(1f));
        stale.onBackCancelled();
        stale.onBackInvoked();
    }

    private static void assertPose(View pane, float progress) {
        float inverseAlpha = progress * progress;
        assertEquals(1f - inverseAlpha, pane.getAlpha(), .001f);
        assertEquals(8f * pane.getResources().getDisplayMetrics().density * inverseAlpha, pane.getTranslationY(), .05f);
    }

    private static void assertResting(View view) {
        assertPose(view, 0f);
    }

    private static BackEvent event(float progress) {
        return new BackEvent(0f, 100f, progress, BackEvent.EDGE_LEFT);
    }

    private static void setScale(float scale) throws Exception {
        ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class).invoke(null, scale);
    }

    private static void advance(int milliseconds) {
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(milliseconds));
    }

    private <T> T await(Supplier<T> read, String description) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(6).toNanos();
        do {
            decor.measure(View.MeasureSpec.makeMeasureSpec(380, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
            decor.layout(0, 0, 380, 640);
            advance(48);
            T result = read.get();
            if (result != null) return result;
            Thread.sleep(15);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Missing " + description);
    }

    private static View action(View view, String label) {
        if (!view.isShown()) return null;
        AccessibilityNodeInfo info = view.createAccessibilityNodeInfo();
        if (info != null) {
            try {
                boolean matches = label.contentEquals(info.getText() == null ? "" : info.getText()) ||
                    label.contentEquals(info.getContentDescription() == null ? "" : info.getContentDescription());
                if (matches && info.isEnabled() && info.isVisibleToUser() &&
                    info.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)) return view;
            } finally {
                info.recycle();
            }
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = action(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }
}
