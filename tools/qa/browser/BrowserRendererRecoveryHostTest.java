package dev.aicore.app.phone;

import static org.junit.Assert.*;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.net.http.SslCertificate;
import android.os.Bundle;
import android.os.UserManager;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import dev.aicore.app.R;
import dev.aicore.app.phone.browser.ClosedBrowserTab;
import dev.aicore.app.phone.browser.PhoneBrowserView;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Date;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;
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
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowWebView;
import smallthingz.ui.components.NativeThemeMode;
import smallthingz.ui.reverb.ReverbBrowserChromeFailurePage;

/**
 * Actual PhoneBrowserView and PhoneStyle hosted by a standard Activity, with a fresh synthetic
 * application sandbox. No PhoneActivity/Undo, real CDP service, provider, TLS or device claim.
 * Production ownership is observed read-only. Actions enter public component/framework APIs.
 * Root must bind fresh complete app/shared classes, R/resources and the SDK36 native runtime.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="en-rUS-w380dp-h720dp-port-mdpi", application=Application.class,
    instrumentedPackages={"smallthingz.ui.animation.view"},
    shadows={BrowserRendererRecoveryHostTest.CertificateWebView.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class BrowserRendererRecoveryHostTest {
    private static final String URL = "https://browser.example/committed-page";
    private static final String DRAFT = "unsubmitted address draft";
    private ActivityController<Activity> controller;
    private Activity activity;
    private PhoneBrowserView browser;
    private ControlExports exports;

    public static void main(String[] args) {
        java.util.Set<String> methods = java.util.Set.of(
            "cdpPreparationPreservesRendererFailureUntilExplicitReload",
            "unfocusedAccessibilityReplacementUpdatesSiteStateWithoutNavigation");
        if (args.length != 1 || !methods.contains(args[0]))
            throw new IllegalArgumentException("One exact method per fresh JVM required");
        org.junit.runner.JUnitCore core = new org.junit.runner.JUnitCore();
        final int[] assumptions = {0};
        core.addListener(new org.junit.runner.notification.RunListener() {
            @Override public void testAssumptionFailure(org.junit.runner.notification.Failure failure) {
                assumptions[0]++;
            }
        });
        org.junit.runner.Result result = core.run(
            org.junit.runner.Request.method(BrowserRendererRecoveryHostTest.class, args[0]));
        for (org.junit.runner.notification.Failure failure : result.getFailures())
            System.err.println(failure.getTrace());
        System.out.println("RESULT run=" + result.getRunCount() + " failures=" + result.getFailureCount()
            + " ignored=" + result.getIgnoreCount() + " assumptions=" + assumptions[0]);
        System.exit(result.wasSuccessful() && result.getRunCount() == 1
            && result.getIgnoreCount() == 0 && assumptions[0] == 0 ? 0 : 1);
    }

    /** Standard ShadowWebView owns URL/history/client dispatch; this adds certificate data only.
     * Robolectric 4.18.1 has no certificate implementation. No production method is shadowed.
     */
    @Implements(WebView.class)
    public static class CertificateWebView extends ShadowWebView {
        private SslCertificate certificate;
        @Implementation protected void setCertificate(SslCertificate value) { certificate = value; }
        @Implementation protected SslCertificate getCertificate() { return certificate; }
    }

    private static Unit done() { return Unit.INSTANCE; }

    @After public void close() {
        try {
            if (browser != null) {
                browser.setBrowserForeground(false);
                browser.dispose();
            }
        } finally {
            try { if (exports != null) exports.close(); }
            finally { if (controller != null) controller.pause().stop().destroy(); }
        }
    }

    @Test public void cdpPreparationPreservesRendererFailureUntilExplicitReload() throws Exception {
        WebView old = openCommittedPage();
        int[] invalidations = {0};
        Function0<Unit> onInvalidated = () -> { invalidations[0]++; return Unit.INSTANCE; };
        assertTrue("The live tab admits preparation before renderer loss", browser.prepareCdpPage(onInvalidated));
        browser.releaseCdpPage();
        WebViewClient client = Shadows.shadowOf(old).getWebViewClient();
        assertTrue(client.onRenderProcessGone(old, new RenderProcessGoneDetail() {
            @Override public boolean didCrash() { return true; }
            @Override public int rendererPriorityAtExit() { return WebView.RENDERER_PRIORITY_IMPORTANT; }
        }));
        settle();
        assertNull(old.getParent());
        assertNull(page());
        ReverbBrowserChromeFailurePage failure = visibleFailure();
        assertNotNull(failure);
        Object tab = activeTab();
        Object failureOwner = read(tab, "failure");
        Object operation = read(tab, "loadingOperation");
        Object nextOperation = read(browser, "nextLoadingOperation");
        assertNotNull(failureOwner);
        assertNull(read(browser, "cdpInvalidation"));
        assertTrue("The failed sole tab still meets the public capability guard", browser.getCanEnableCdp());
        assertTrue(browser.isAttachedToWindow() && browser.isShown() && browser.hasWindowFocus());
        assertEquals(View.VISIBLE, browser.getWindowVisibility());
        assertEquals(Boolean.TRUE, read(browser, "browserForeground"));

        assertFalse("Preparation must leave explicit recovery available", browser.prepareCdpPage(onInvalidated));
        settle();
        assertSame(tab, activeTab());
        assertSame(failureOwner, read(tab, "failure"));
        assertSame("Retain the visible recovery action", failure, visibleFailure());
        assertNull("No replacement renderer before explicit Reload", page());
        assertEquals(URL, read(tab, "pageAddress"));
        assertEquals(URL, browser.getAddressEditor().getText().toString());
        assertEquals(operation, read(tab, "loadingOperation"));
        assertEquals(nextOperation, read(browser, "nextLoadingOperation"));
        assertNull("No CDP owner installed by rejected preparation", read(browser, "cdpInvalidation"));
        assertEquals(0, invalidations[0]);
        capture("renderer-recovery-before-reload");

        View retry = action(failure, activity.getString(R.string.rc_browser_reload));
        assertTrue(retry.isEnabled() && retry.isShown());
        assertTrue(retry.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        settle();
        WebView replacement = page();
        assertNotNull(replacement);
        assertNotSame(old, replacement);
        assertTrue(replacement.isAttachedToWindow() && replacement.isShown());
        assertEquals("Explicit Reload loads the retained URL", URL, replacement.getUrl());
        assertNull(visibleFailure());
        assertNull(failure.getParent());
        assertTrue("Recovery permits normal preparation again", browser.prepareCdpPage(onInvalidated));
        browser.releaseCdpPage();
        assertEquals(0, invalidations[0]);
    }

    @Test public void unfocusedAccessibilityReplacementUpdatesSiteStateWithoutNavigation() throws Exception {
        WebView originalPage = openCommittedPage();
        Object tab = activeTab();
        android.widget.EditText editor = browser.getAddressEditor();
        View decor = activity.getWindow().getDecorView();
        View focusOwner = decor.findFocus();
        Object operation = read(tab, "loadingOperation");
        Object nextOperation = read(browser, "nextLoadingOperation");
        Object foreground = read(browser, "browserForeground");
        Object resumedPage = read(browser, "resumedPage");
        assertFalse("INPUT focus stays outside the editor", editor.hasFocus());
        assertNotNull("Existing input focus owner", focusOwner);
        assertTrue(activity.hasWindowFocus() && browser.hasWindowFocus());
        assertEquals(Boolean.TRUE, foreground);
        assertSame(originalPage, resumedPage);
        assertSiteNodeState(R.string.rc_browser_connection_secure);
        capture("address-secure");

        String[] replacements = {DRAFT, URL};
        int[] expectedStates = {R.string.rc_browser_connection_unverified, R.string.rc_browser_connection_secure};
        for (int i = 0; i < replacements.length; i++) {
            String replacement = replacements[i];
            Bundle arguments = new Bundle();
            arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, replacement);
            assertTrue("Public accessibility replacement", editor.performAccessibilityAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT, arguments));
            // First post-action assertion, before any settle/focus/lifecycle/document callback:
            // the old direction-only watcher must fail on the first unverified state.
            assertSiteNodeState(expectedStates[i]);
            assertEquals(replacement, editor.getText().toString());
            assertEquals("Native ACTION_SET_TEXT selection start", replacement.length(), editor.getSelectionStart());
            assertEquals("Native ACTION_SET_TEXT selection end", replacement.length(), editor.getSelectionEnd());
            assertFalse("Replacement must not acquire INPUT focus", editor.hasFocus());
            assertSame(focusOwner, decor.findFocus());
            assertSame(decor, activity.getWindow().getDecorView());
            assertTrue(activity.hasWindowFocus() && browser.hasWindowFocus());
            assertSame(tab, activeTab());
            assertSame(originalPage, page());
            assertEquals(URL, originalPage.getUrl());
            assertEquals(URL, read(tab, "pageAddress"));
            assertEquals(operation, read(tab, "loadingOperation"));
            assertEquals(nextOperation, read(browser, "nextLoadingOperation"));
            assertEquals(foreground, read(browser, "browserForeground"));
            assertSame(resumedPage, read(browser, "resumedPage"));
            capture(i == 0 ? "address-draft" : "address-restored");
        }
    }

    /** Optional component-only native rendering, after the corresponding semantic assertions. */
    private void capture(String name) throws java.io.IOException {
        String directory = System.getProperty("control.browserComponent.renderOutput");
        if (directory == null) return;
        Path output = Path.of(directory);
        java.nio.file.Files.createDirectories(output);
        assertTrue("Measured actual component", browser.getWidth() > 0 && browser.getHeight() > 0);
        android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
            browser.getWidth(), browser.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
        try (java.io.OutputStream stream = java.nio.file.Files.newOutputStream(output.resolve(name + ".png"))) {
            browser.draw(new android.graphics.Canvas(bitmap));
            assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream));
        } finally { bitmap.recycle(); }
    }

    private void assertSiteNodeState(int stateResource) {
        View site = browser.getSiteAction().getAccessibilityAction();
        assertTrue(site.isAttachedToWindow() && site.isShown());
        AccessibilityNodeInfo node = site.createAccessibilityNodeInfo();
        assertNotNull(node);
        try {
            AccessibilityNodeInfoCompat semantic = AccessibilityNodeInfoCompat.wrap(node);
            assertEquals(activity.getString(R.string.browser_site_information),
                String.valueOf(semantic.getContentDescription()));
            assertEquals(activity.getString(stateResource), String.valueOf(semantic.getStateDescription()));
        } finally { node.recycle(); }
    }

    private WebView openCommittedPage() throws Exception {
        assertEquals("Root serial admission required", "true",
            System.getProperty("control.actualActivity.rootAdmitted"));
        String approved = System.getProperty("control.actualActivity.sandboxRoot");
        assertNotNull("Root supplies a fresh synthetic application sandbox", approved);
        Path sandbox = Path.of(approved).toRealPath();
        Application app = RuntimeEnvironment.getApplication();
        for (Context context : new Context[] {app, app.createDeviceProtectedStorageContext()}) {
            assertTrue("Check the declared sandbox before creating synthetic storage",
                context.getDataDir().toPath().toAbsolutePath().normalize().startsWith(sandbox));
            context.getNoBackupFilesDir();
            assertTrue("Application data must remain in the admitted synthetic sandbox",
                context.getDataDir().toPath().toRealPath().startsWith(sandbox));
        }
        assertTrue("Fresh browser preferences", app.getSharedPreferences("phone_browser", 0).getAll().isEmpty());
        Shadows.shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        controller = Robolectric.buildActivity(Activity.class).setup().visible();
        activity = controller.get();
        // Public production initialization releases export admission; no static/private field reset.
        exports = new ControlExports(activity, null, BrowserRendererRecoveryHostTest::done,
            () -> null, BrowserRendererRecoveryHostTest::done, (message, tone) -> {
                throw new AssertionError("Unexpected export feedback: " + message);
            });
        assertFalse(ControlExports.Companion.getBrowserBusy());
        browser = new PhoneBrowserView(activity, new PhoneStyle(activity, NativeThemeMode.LIGHT),
            new ClosedBrowserTab<Bundle>(), BrowserRendererRecoveryHostTest::done,
            BrowserRendererRecoveryHostTest::done, BrowserRendererRecoveryHostTest::done,
            BrowserRendererRecoveryHostTest::done, BrowserRendererRecoveryHostTest::done);
        activity.setContentView(browser);
        browser.setBrowserForeground(true);
        controller.windowFocusChanged(true);
        settle();
        assertTrue(browser.isAttachedToWindow() && browser.isShown() && browser.hasWindowFocus());
        assertEquals(View.VISIBLE, browser.getWindowVisibility());
        assertTrue(browser.navigate(URL));
        WebView web = page();
        assertNotNull(web);
        web.setCertificate(new SslCertificate("CN=browser.example", "CN=synthetic-fixture",
            new Date(0), new Date(4102444800000L)));
        WebViewClient client = Shadows.shadowOf(web).getWebViewClient();
        assertNotNull(client);
        client.onPageStarted(web, URL, null);
        client.onPageCommitVisible(web, URL);
        client.onPageFinished(web, URL);
        settle();
        assertEquals(URL, web.getUrl());
        assertNotNull(web.getCertificate());
        assertEquals(URL, read(activeTab(), "pageAddress"));
        assertEquals(Boolean.TRUE, read(activeTab(), "pageReady"));
        assertEquals(URL, browser.getAddressEditor().getText().toString());
        return web;
    }

    private void settle() {
        View decor = activity.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(380, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, 380, 720);
        ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(512));
        decor.measure(View.MeasureSpec.makeMeasureSpec(380, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, 380, 720);
    }

    private static java.util.List<View> views(View root) {
        java.util.List<View> result = new java.util.ArrayList<>();
        result.add(root);
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) result.addAll(views(group.getChildAt(i)));
        }
        return result;
    }

    private ReverbBrowserChromeFailurePage visibleFailure() {
        ReverbBrowserChromeFailurePage found = null;
        for (View view : views(browser)) {
            if (view instanceof ReverbBrowserChromeFailurePage && view.isAttachedToWindow() && view.isShown()) {
                assertNull(found);
                found = (ReverbBrowserChromeFailurePage) view;
            }
        }
        return found;
    }

    private static View action(View scope, String label) {
        View found = null;
        for (View view : views(scope)) {
            if (!view.isAttachedToWindow() || !view.isShown()) continue;
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node == null) continue;
            try {
                boolean labelled = label.contentEquals(node.getText() == null ? "" : node.getText())
                    || label.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription());
                if (labelled && node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)) {
                    assertNull("Unique semantic action: " + label, found);
                    found = view;
                }
            } finally { node.recycle(); }
        }
        assertNotNull("Missing semantic action: " + label, found);
        return found;
    }

    private Object activeTab() throws Exception { return read(browser, "activeTab"); }
    private WebView page() throws Exception { return (WebView) read(activeTab(), "page"); }
    private static Object read(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }
}
