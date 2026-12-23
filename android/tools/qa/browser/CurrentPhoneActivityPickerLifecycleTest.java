package dev.aicore.app.phone;

import static org.junit.Assert.*;

import android.app.Application;
import android.content.Intent;
import android.net.Uri;
import android.net.http.SslCertificate;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.webkit.Navigation;
import androidx.webkit.NavigationListener;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import dev.aicore.app.phone.browser.PhoneBrowserView;
import java.lang.reflect.InvocationHandler;
import java.util.ArrayList;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.annotation.Resetter;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowWebView;

/** SOURCE ONLY until reviewed and admitted. Exact current PhoneActivity creates its browser
 * through public onboarding -> Later -> Home -> Browser actions. Registered ChromeClient
 * creates every pending selection and actual Activity launch. Results use captured launches.
 * No private production fields/methods, document providers, URI grants, network or device.
 * WebView certificate/URL and navigation/history events are SUPPLIED boundary inputs:
 * this qualifies owner lifecycle handling, never actual provider ordering or TLS acceptance.
 * Same fixture in both arms; baseline fails at SAME_DOCUMENT_PREMATURE_CANCELLATION before
 * ANY Activity result is delivered. Never accept a final null alone as negative evidence.
 * One selected method per fresh JVM; root binds whole346/shared160 and only candidate browser
 * family differs. Runtime waits for Dirac review + Darwin/Archimedes release + BOTH locks.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, application=Application.class, qualifiers="en-rUS-w360dp-h640dp-port-mdpi",
    instrumentedPackages={"smallthingz.ui.animation.view", "smallthingz.ui.components.NativeSelectionIndicator", "androidx.webkit"},
    shadows={CurrentPhoneActivityPickerHost.NotificationBoundary.class,
        CurrentPhoneActivityPickerHost.NoBootstrap.class,
        CurrentPhoneActivityPickerHost.NoHostRoot.class,
        CurrentPhoneActivityPickerHost.NoNativeBridge.class,
        CurrentPhoneActivityPickerHost.NoServices.class,
        CurrentPhoneActivityPickerLifecycleTest.SuppliedWebView.class,
        CurrentPhoneActivityPickerLifecycleTest.SuppliedNavigationFeature.class,
        CurrentPhoneActivityPickerLifecycleTest.NavigationRegistration.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class CurrentPhoneActivityPickerLifecycleTest {
    private static final String URL = "https://picker.example/upload";
    private static final String CHANGED = URL + "?draft=2";
    private CurrentPhoneActivityPickerHost host;
    private PhoneActivity activity;
    private PhoneBrowserView browser;
    private WebView web;
    private WebViewClient client;
    private NavigationListener listener;

    public static void main(String[] args) {
        Set<String> methods = Set.of(
            "historyBeforeCommitRetainsUntilCancelledAndStaleACannotConsumeB",
            "commitBeforeHistoryRetainsUntilCancelledAndStaleACannotConsumeB",
            "sameUrlNoHistoryWaitsForCommitAndResumedOwner",
            "replacementDocumentCancelsEarlyAndStaleResultCannotConsumeB",
            "unsupportedNavigationRetainsConservativeHistoryCancellation");
        if (args.length != 1 || !methods.contains(args[0]))
            throw new IllegalArgumentException("One exact method per fresh JVM required");
        org.junit.runner.JUnitCore core = new org.junit.runner.JUnitCore();
        int[] assumptions = {0};
        core.addListener(new org.junit.runner.notification.RunListener() {
            @Override public void testAssumptionFailure(org.junit.runner.notification.Failure failure) { assumptions[0]++; }
        });
        org.junit.runner.Result result = core.run(org.junit.runner.Request.method(
            CurrentPhoneActivityPickerLifecycleTest.class, args[0]));
        for (var failure : result.getFailures()) System.err.println(failure.getTrace());
        System.out.println("RESULT method=" + args[0] + " arm=" + System.getProperty("control.picker.arm")
            + " run=" + result.getRunCount() + " failures=" + result.getFailureCount()
            + " ignored=" + result.getIgnoreCount() + " assumptions=" + assumptions[0]);
        System.exit(result.wasSuccessful() && result.getRunCount() == 1 && result.getIgnoreCount() == 0 && assumptions[0] == 0 ? 0 : 1);
    }

    @Implements(WebView.class)
    public static class SuppliedWebView extends ShadowWebView {
        private String historyUrl;
        private SslCertificate certificate;
        @Implementation protected String getUrl() { return historyUrl == null ? super.getUrl() : historyUrl; }
        @Implementation protected void setCertificate(SslCertificate value) { certificate = value; }
        @Implementation protected SslCertificate getCertificate() { return certificate; }
    }

    @Implements(value=WebViewFeature.class, isInAndroidSdk=false)
    public static class SuppliedNavigationFeature {
        static boolean supported = true;
        @Resetter public static void reset() { supported = true; }
        @Implementation protected static boolean isFeatureSupported(String feature) {
            return supported && WebViewFeature.NAVIGATION_LISTENER.equals(feature);
        }
    }

    @Implements(value=WebViewCompat.class, isInAndroidSdk=false)
    public static class NavigationRegistration {
        static final Map<WebView, NavigationListener> listeners = new IdentityHashMap<>();
        @Resetter public static void reset() { listeners.clear(); }
        @Implementation protected static void addNavigationListener(WebView web, NavigationListener value) {
            assertNull("Capture production registration, never replace its listener", listeners.put(web, value));
        }
        @Implementation protected static void removeNavigationListener(WebView web, NavigationListener value) {
            assertSame(value, listeners.remove(web));
        }
    }

    @After public void close() throws Exception {
        if (host != null) host.close();
    }

    @Test public void historyBeforeCommitRetainsUntilCancelledAndStaleACannotConsumeB() throws Exception {
        sameDocument(true);
    }

    @Test public void commitBeforeHistoryRetainsUntilCancelledAndStaleACannotConsumeB() throws Exception {
        sameDocument(false);
    }

    private void sameDocument(boolean historyFirst) throws Exception {
        open(true);
        List<Uri[]> answersA = new ArrayList<>();
        ShadowActivity.IntentForResult a = choose(answersA);
        host.pauseForChooser();
        SuppliedNavigation navigation = new SuppliedNavigation(CHANGED, true);
        listener.onNavigationStarted(navigation.value);
        if (!historyFirst) navigation.finish(listener);
        history(CHANGED);
        // This assertion precedes every RESULT_CANCELED delivery. Baseline must fail here.
        assertTrue("SAME_DOCUMENT_PREMATURE_CANCELLATION: request A answered before any Activity result", answersA.isEmpty());
        System.out.println("SAME_DOCUMENT_PENDING_BEFORE_RESULT order=" + (historyFirst ? "history-first" : "commit-first"));
        host.deliverCancellation(a);
        assertTrue("Paused owner cannot answer yet", answersA.isEmpty());
        host.resumeOwner();
        if (historyFirst) {
            assertTrue("History plus Activity cancellation still needs the exact commit", answersA.isEmpty());
            // Equal URL on a different Navigation instance is insufficient.
            new SuppliedNavigation(CHANGED, true).finish(listener);
            assertTrue("Unmatched completion cannot release A", answersA.isEmpty());
            navigation.finish(listener);
        }
        assertCancelledOnce(answersA);
        assertSame(browser, host.browser());
        assertEquals(CHANGED, web.getUrl());

        List<Uri[]> answersB = new ArrayList<>();
        ShadowActivity.IntentForResult b = choose(answersB);
        assertNotEquals(a.requestCode, b.requestCode);
        assertTrue("Equal chooser intents must not substitute B's request code for A", a.intent.filterEquals(b.intent));
        navigation.finish(listener); // Late completion for retired A; B has no matching token.
        host.deliverLateCancellation(a); // Original captured A requestCode, never a manufactured one.
        assertCancelledOnce(answersA);
        assertTrue("Stale A completion/result cannot consume B", answersB.isEmpty());
        host.pauseForChooser();
        host.deliverCancellation(b);
        assertTrue("B waits for its own owner's resume/focus", answersB.isEmpty());
        host.resumeOwner();
        assertCancelledOnce(answersB);
        assertCancelledOnce(answersA);
        System.out.println("ACTUAL_OWNER A-retained A-cancel-once B-launched stale-A-ignored B-cancel-once; supplied WebView order only");
    }

    @Test public void sameUrlNoHistoryWaitsForCommitAndResumedOwner() throws Exception {
        open(true);
        List<Uri[]> answers = new ArrayList<>();
        var launch = choose(answers);
        host.pauseForChooser();
        var navigation = new SuppliedNavigation(URL, true);
        listener.onNavigationStarted(navigation.value);
        assertTrue(answers.isEmpty());
        host.deliverCancellation(launch);
        assertTrue(answers.isEmpty());
        host.resumeOwner();
        assertTrue("No-op still needs the matching completion", answers.isEmpty());
        navigation.finish(listener); // No history callback: URL already matched both owners at start.
        assertCancelledOnce(answers);
    }

    @Test public void replacementDocumentCancelsEarlyAndStaleResultCannotConsumeB() throws Exception {
        open(true);
        List<Uri[]> answersA = new ArrayList<>();
        var a = choose(answersA);
        host.pauseForChooser();
        listener.onNavigationStarted(new SuppliedNavigation(URL, false).value);
        assertCancelledOnce(answersA); // Explicit replacement, even at the same URL.
        host.resumeOwner();
        openDocument(URL);
        List<Uri[]> answersB = new ArrayList<>();
        var b = choose(answersB);
        assertNotEquals(a.requestCode, b.requestCode);
        assertTrue("Equal chooser intents must not substitute B's request code for A", a.intent.filterEquals(b.intent));
        host.deliverCancellation(a); // Old system chooser returns for the first time after retirement.
        assertCancelledOnce(answersA);
        assertTrue("Old transport must not retire replacement B", answersB.isEmpty());
        host.deliverCancellation(b);
        assertCancelledOnce(answersB);
    }

    @Test public void unsupportedNavigationRetainsConservativeHistoryCancellation() throws Exception {
        open(false);
        assertNull(listener);
        List<Uri[]> answers = new ArrayList<>();
        var a = choose(answers);
        host.pauseForChooser();
        history(CHANGED);
        assertCancelledOnce(answers);
        host.deliverCancellation(a);
        host.resumeOwner();
        assertCancelledOnce(answers);
    }

    private void open(boolean navigationSupported) throws Exception {
        SuppliedNavigationFeature.supported = navigationSupported;
        host = new CurrentPhoneActivityPickerHost();
        activity = host.openBrowserThroughPublicActions();
        browser = host.browser();
        assertSame("Actual Activity owns the browser context", activity, browser.getContext());
        openDocument(URL);
    }

    private void openDocument(String url) throws Exception {
        if (web != null) ((SuppliedWebView) Shadow.extract(web)).historyUrl = null;
        assertTrue(browser.navigate(url));
        List<WebView> pages = new ArrayList<>();
        collectWebViews(browser, pages);
        assertEquals("Actual attached page, not an independently constructed renderer", 1, pages.size());
        web = pages.get(0);
        web.setCertificate(new SslCertificate("CN=picker.example", "CN=supplied-fixture", new Date(0), new Date(4102444800000L)));
        client = Shadows.shadowOf(web).getWebViewClient();
        assertNotNull(client);
        client.onPageStarted(web, url, null);
        client.onPageCommitVisible(web, url);
        client.onPageFinished(web, url);
        host.settle();
        listener = NavigationRegistration.listeners.get(web);
        if (SuppliedNavigationFeature.supported) assertNotNull("Production must register the actual listener", listener);
        assertEquals(url, web.getUrl());
    }

    private ShadowActivity.IntentForResult choose(List<Uri[]> answers) {
        assertTrue(answers.isEmpty());
        WebChromeClient chrome = Shadows.shadowOf(web).getWebChromeClient();
        assertNotNull(chrome);
        assertTrue("Actual ChromeClient must accept the request", chrome.onShowFileChooser(web, answers::add,
            new WebChromeClient.FileChooserParams() {
                @Override public int getMode() { return MODE_OPEN; }
                @Override public String[] getAcceptTypes() { return new String[]{"text/plain"}; }
                @Override public boolean isCaptureEnabled() { return false; }
                @Override public CharSequence getTitle() { return null; }
                @Override public String getFilenameHint() { return null; }
                @Override public Intent createIntent() { throw new AssertionError("Use production request adapter"); }
            }));
        var launch = host.captureChooserLaunch();
        assertTrue("Acceptance/launch cannot already answer the callback", answers.isEmpty());
        return launch;
    }

    private void history(String url) {
        ((SuppliedWebView) Shadow.extract(web)).historyUrl = url;
        client.doUpdateVisitedHistory(web, url, false);
    }

    private static void collectWebViews(View view, List<WebView> result) {
        if (view instanceof WebView && view.isAttachedToWindow()) result.add((WebView) view);
        if (view instanceof ViewGroup) {
            var group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collectWebViews(group.getChildAt(i), result);
        }
    }

    private static void assertCancelledOnce(List<Uri[]> answers) {
        assertEquals("Exactly one terminal callback", 1, answers.size());
        assertNull(answers.get(0));
    }

    /** AndroidX's actual wrapper over supplied boundary values; no WebView provider is run. */
    private static final class SuppliedNavigation {
        final Navigation value;
        boolean committed;
        SuppliedNavigation(String url, boolean sameDocument) {
            Object[] peer = {null};
            InvocationHandler boundary = (proxy, method, args) -> {
                switch (method.getName()) {
                    case "getOrCreatePeer":
                        if (peer[0] == null) peer[0] = ((Callable<?>) args[0]).call();
                        return peer[0];
                    case "getUrl": return url;
                    case "isSameDocument": return sameDocument;
                    case "didCommit": return committed;
                    case "didCommitErrorPage": return false;
                    case "wasInitiatedByPage": return true;
                    default: throw new AssertionError("Unexpected supplied boundary method " + method);
                }
            };
            value = Navigation.forInvocationHandler(boundary);
        }
        void finish(NavigationListener listener) { committed = true; listener.onNavigationCompleted(value); }
    }
}
