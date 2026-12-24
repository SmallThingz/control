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
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import dev.aicore.app.R;
import dev.aicore.app.phone.browser.BrowserAddressBinding;
import dev.aicore.app.phone.browser.BrowserHistory;
import dev.aicore.app.phone.browser.BrowserPopupProvenance;
import dev.aicore.app.phone.browser.ClosedBrowserTab;
import dev.aicore.app.phone.browser.PhoneBrowserView;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowWebView;
import org.robolectric.util.reflector.Direct;
import org.robolectric.util.reflector.ForType;
import org.robolectric.util.reflector.Reflector;
import smallthingz.ui.components.NativeThemeMode;
import smallthingz.ui.reverb.ReverbBrowserChromeFailurePage;
import smallthingz.ui.reverb.ReverbBrowserPanelTabs;

/**
 * Actual PhoneBrowserView and PhoneStyle hosted by a standard Activity, with a fresh synthetic
 * application sandbox. No PhoneActivity/Undo, real CDP service, provider, TLS or device claim.
 * Production ownership is observed read-only. Actions enter public component/framework APIs.
 * Root must bind fresh complete app/shared classes, R/resources and the SDK36 native runtime.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="en-rUS-w380dp-h720dp-port-mdpi", application=Application.class,
    instrumentedPackages={"smallthingz.ui.animation.view"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class BrowserRendererRecoveryHostTest {
    private static final String URL = "https://browser.example/committed-page";
    private static final String DRAFT = "unsubmitted address draft";
    private ActivityController<Activity> controller;
    private Activity activity;
    private PhoneBrowserView browser;
    private ClosedBrowserTab<Bundle> closedTab;
    private final AtomicInteger undoOffers = new AtomicInteger();
    private ControlExports exports;

    public static void main(String[] args) {
        java.util.Set<String> methods = java.util.Set.of(
            "cdpPreparationPreservesRendererFailureUntilExplicitReload",
            "recreationRestoresRendererLossReloadAction",
            "foregroundNavigationKeepsItsHistoryWhenCompletionArrivesAfterPause",
            "undoClampsSelectionToEmptyEditorAndCapturesOutgoingPreview",
            "unfocusedAccessibilityReplacementUpdatesSiteStateWithoutNavigation",
            "predictiveHistoryRetiresForNewEntryAndUnreportedHistoryChange",
            "predictiveOverviewRetiresWhenCurrentTabCloses",
            "backClosesLastPageWithUndoBeforeLeavingBlankTab",
            "predictiveImeAndFullscreenKeepExistingOwners",
            "mediaNavigationCancellationKeepsNewRequestThroughLateOldCancellation",
            "savedGeolocationAllowWaitsForAndroidLocation",
            "lockedOrUnverifiedDocumentCannotUseSavedProtectedMediaAllow",
            "lockedDocumentDoesNotInspectPickerOrAcceptAFileUri",
            "combinedCaptureRequiresBothAndroidGrantsAndRejectsUnknownResources");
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

    @ForType(View.class)
    public interface FrameworkViewFrame {
        @Direct boolean setFrame(int left, int top, int right, int bottom);
    }

    /** SDK 36 delegates WebView frame assignment to its provider. The host uses a proxy provider. */
    @Implements(WebView.class)
    public static class ParentFramedWebView extends CertificateWebView {
        @RealObject private WebView framedView;

        @Implementation protected boolean setFrame(int left, int top, int right, int bottom) {
            return Reflector.reflector(FrameworkViewFrame.class, framedView).setFrame(left, top, right, bottom);
        }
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

    @Config(shadows=CertificateWebView.class)
    @Test public void predictiveHistoryRetiresForNewEntryAndUnreportedHistoryChange() throws Exception {
        WebView web = openCommittedPage();
        ShadowWebView renderer = Shadows.shadowOf(web);
        View frame = activity.findViewById(android.R.id.content);
        String current = "https://browser.example/current";
        assertTrue(browser.navigate(current));
        // The shadow separates loadUrl from mutations of its back/forward list.
        renderer.pushEntryToHistory(URL);
        renderer.pushEntryToHistory(current);
        PhoneBackTarget beforeCompletion = browser.predictiveBackTarget(frame);
        assertSame(browser, beforeCompletion.getOwner());
        assertSame(browser, beforeCompletion.getPreview());
        AtomicInteger changes = new AtomicInteger();
        browser.setOnBackTargetChanged(() -> { changes.incrementAndGet(); return Unit.INSTANCE; });

        WebViewClient client = renderer.getWebViewClient();
        client.onPageFinished(web, current);
        PhoneBackTarget captured = browser.predictiveBackTarget(frame);
        assertNotEquals("A new browser entry must retire its predecessor's preview", beforeCompletion, captured);
        assertEquals(1, changes.get());
        client.onPageFinished(web, current);
        assertEquals("Repeating the same completion leaves its entry alone", 1, changes.get());
        assertEquals(captured, browser.predictiveBackTarget(frame));

        Function0<Boolean> validate = browser.captureBackCommitValidator(captured);
        assertNotNull(validate);
        assertEquals(Boolean.TRUE, validate.invoke());
        assertEquals(0, renderer.getGoBackInvocations());

        // Move the renderer's predecessor while preserving the current URL without delivering browser callbacks.
        String newPredecessor = "https://browser.example/new-predecessor";
        renderer.pushEntryToHistory(newPredecessor);
        renderer.pushEntryToHistory(current);
        assertEquals(captured, browser.predictiveBackTarget(frame));
        assertEquals(Boolean.FALSE, validate.invoke());
        assertEquals(0, renderer.getGoBackInvocations());

        Function0<Boolean> validateFresh = browser.captureBackCommitValidator(browser.predictiveBackTarget(frame));
        assertNotNull(validateFresh);
        assertEquals(Boolean.TRUE, validateFresh.invoke());
        int index = web.copyBackForwardList().getCurrentIndex();
        assertTrue(browser.goBack());
        assertEquals(1, renderer.getGoBackInvocations());
        assertEquals(index - 1, web.copyBackForwardList().getCurrentIndex());
        assertEquals(newPredecessor, web.copyBackForwardList().getCurrentItem().getUrl());
    }

    @Config(shadows=CertificateWebView.class)
    @Test public void backClosesLastPageWithUndoBeforeLeavingBlankTab() throws Exception {
        WebView page = openCommittedPage();
        View frame = activity.findViewById(android.R.id.content);
        assertFalse(page.canGoBack());
        assertSame(browser, browser.predictiveBackTarget(frame).getPreview());
        assertTrue(browser.goBack());
        assertEquals(1, undoOffers.get());
        assertTrue(closedTab.getAvailable());
        assertNull(read(activeTab(), "page"));
        assertSame(frame, browser.predictiveBackTarget(frame).getPreview());
        assertFalse(browser.goBack());
        AtomicInteger exits = new AtomicInteger();
        browser.setOnLastBlankBack(() -> { exits.incrementAndGet(); return Unit.INSTANCE; });
        assertTrue(browser.goBack());
        assertEquals(1, exits.get());
        assertEquals(1, undoOffers.get());
        browser.reopenClosedTab();
        assertFalse(closedTab.getAvailable());
        assertEquals(1, ((java.util.List<?>) read(browser, "tabs")).size());
        assertEquals(URL, read(activeTab(), "pageAddress"));
    }

    @Config(shadows=CertificateWebView.class)
    @Test public void predictiveOverviewRetiresWhenCurrentTabCloses() throws Exception {
        openCommittedPage();
        View frame = activity.findViewById(android.R.id.content);
        browser.getOnChromeAction().invoke("tabs");
        settle();
        String newTab = activity.getString(R.string.rc_browser_new_tab);
        assertTrue(action(browser, newTab).performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        browser.getOnChromeAction().invoke("tabs");
        settle();
        View overview = views(browser).stream().filter(ReverbBrowserPanelTabs.class::isInstance).findFirst().orElseThrow();
        PhoneBackTarget captured = browser.predictiveBackTarget(frame);
        assertSame(browser, captured.getPreview());
        AtomicReference<PhoneBackTarget> observed = new AtomicReference<>();
        browser.setOnBackTargetChanged(() -> { observed.set(browser.predictiveBackTarget(frame)); return Unit.INSTANCE; });

        String closeCurrent = activity.getString(R.string.rc_browser_close_tab_description, 2, newTab);
        assertTrue(action(overview, closeCurrent).performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        assertSame(browser, overview.getParent());
        assertSame(browser, observed.get().getPreview());
        assertNotEquals(captured, observed.get());
        assertEquals(observed.get(), browser.predictiveBackTarget(frame));
        assertTrue(browser.goBack());
        assertNull(overview.getParent());
    }

    @Config(shadows=CertificateWebView.class)
    @Test public void predictiveImeAndFullscreenKeepExistingOwners() throws Exception {
        WebView web = openCommittedPage();
        View frame = activity.findViewById(android.R.id.content);
        assertTrue(browser.getAddressEditor().requestFocus());
        browser.getAddressEditor().setText(DRAFT);
        browser.getAddressEditor().setSelection(3, 11);
        assertSame("A page without history closes inside Browser", browser, browser.predictiveBackTarget(frame).getPreview());
        AtomicReference<PhoneBackTarget> observed = new AtomicReference<>();
        browser.setOnBackTargetChanged(() -> { observed.set(browser.predictiveBackTarget(frame)); return Unit.INSTANCE; });

        browser.dispatchApplyWindowInsets(new WindowInsets.Builder().setVisible(WindowInsets.Type.ime(), true).build());
        PhoneBackTarget imeOwned = observed.get();
        assertSame(browser, imeOwned.getOwner());
        assertNull(imeOwned.getPreview());
        assertEquals(Boolean.FALSE, browser.captureBackCommitValidator(imeOwned).invoke());
        browser.dispatchApplyWindowInsets(new WindowInsets.Builder().setVisible(WindowInsets.Type.ime(), false).build());
        assertSame(browser, observed.get().getPreview());
        assertTrue(browser.getAddressEditor().hasFocus());
        assertEquals(DRAFT, browser.getAddressEditor().getText().toString());
        assertEquals(3, browser.getAddressEditor().getSelectionStart());
        assertEquals(11, browser.getAddressEditor().getSelectionEnd());

        assertTrue(browser.requestFocus());
        WebChromeClient chrome = Shadows.shadowOf(web).getWebChromeClient();
        AtomicInteger exits = new AtomicInteger();
        View media = new View(activity);
        chrome.onShowCustomView(media, exits::incrementAndGet);
        PhoneBackTarget fullscreen = observed.get();
        assertSame(browser, fullscreen.getPreview());
        assertNotNull(media.getParent());
        assertEquals(0, exits.get());
        assertNull(browser.captureBackCommitValidator(fullscreen));
        assertTrue(browser.goBack());
        assertEquals(1, exits.get());
        assertNull(media.getParent());
        assertSame(browser, observed.get().getPreview());
        assertNotEquals(fullscreen, observed.get());
    }

    @Config(shadows=CertificateWebView.class)
    @Test public void foregroundNavigationKeepsItsHistoryWhenCompletionArrivesAfterPause() throws Exception {
        WebView web = openCommittedPage();
        BrowserHistory history = new BrowserHistory(BrowserContentBackupKt.browserContentPreferences(activity));
        assertEquals(List.of(URL), historyUrls(history));

        String pending = "https://browser.example/started-while-visible";
        String committed = "https://browser.example/redirect-destination";
        assertTrue(browser.navigate(pending));
        WebViewClient client = Shadows.shadowOf(web).getWebViewClient();
        controller.windowFocusChanged(false);
        browser.setBrowserForeground(false);
        controller.pause().stop();
        browser.trimBackgroundResources();
        web.loadUrl(committed); // Synthetic provider redirect, without network.
        client.onPageStarted(web, committed, null);
        client.onPageCommitVisible(web, committed);
        client.onPageFinished(web, committed);
        assertEquals(List.of(committed, URL), historyUrls(history));

        String unsolicited = "https://browser.example/started-in-background";
        web.loadUrl(unsolicited);
        client.onPageStarted(web, unsolicited, null);
        client.onPageFinished(web, unsolicited);
        assertEquals(List.of(committed, URL), historyUrls(history));
        controller.restart().resume().windowFocusChanged(true);
        browser.setBrowserForeground(true);

        String sensitive = "https://browser.example/private?token=synthetic";
        assertTrue(browser.navigate(sensitive));
        controller.windowFocusChanged(false);
        browser.setBrowserForeground(false);
        client.onPageStarted(web, sensitive, null);
        client.onPageFinished(web, sensitive);
        assertEquals(List.of(committed, URL), historyUrls(history));
        controller.windowFocusChanged(true);
        browser.setBrowserForeground(true);
    }

    private static List<String> historyUrls(BrowserHistory history) {
        return history.recent(80).stream().map(BrowserHistory.Entry::getUrl).toList();
    }

    @Config(shadows=CertificateWebView.class)
    @Test public void cdpPreparationPreservesRendererFailureUntilExplicitReload() throws Exception {
        WebView old = openCommittedPage();
        int[] invalidations = {0};
        Function0<Unit> onInvalidated = () -> { invalidations[0]++; return Unit.INSTANCE; };
        assertTrue("The live tab admits preparation before renderer loss", browser.prepareCdpPage(onInvalidated));
        browser.releaseCdpPage();
        reportRendererLoss(old);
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

    private static void reportRendererLoss(WebView web) {
        WebViewClient client = Shadows.shadowOf(web).getWebViewClient();
        assertTrue(client.onRenderProcessGone(web, new RenderProcessGoneDetail() {
            @Override public boolean didCrash() { return true; }
            @Override public int rendererPriorityAtExit() { return WebView.RENDERER_PRIORITY_IMPORTANT; }
        }));
    }

    @Config(shadows=CertificateWebView.class)
    @Test public void recreationRestoresRendererLossReloadAction() throws Exception {
        WebView old = openCommittedPage();
        reportRendererLoss(old);
        assertNotNull(visibleFailure());
        PhoneBrowserView.RecreationState state = browser.captureForRecreation();
        browser.setBrowserForeground(false);
        browser.dispose();
        attachFreshBrowser();
        browser.restoreAfterRecreation(state);
        settle();

        assertNull(page());
        assertEquals(URL, browser.getAddressEditor().getText().toString());
        ReverbBrowserChromeFailurePage failure = visibleFailure();
        assertNotNull(failure);
        View reload = action(failure, activity.getString(R.string.rc_browser_reload));
        assertTrue(reload.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
        settle();
        WebView replacement = page();
        assertNotNull(replacement);
        assertNotSame(old, replacement);
        assertEquals(URL, replacement.getUrl());
        assertNull(visibleFailure());
    }

    /** HOST_CACHE_OWNERSHIP with a synthetic ColorDrawable background. */
    @Config(shadows=ParentFramedWebView.class)
    @Test public void undoClampsSelectionToEmptyEditorAndCapturesOutgoingPreview() throws Exception {
        WebView outgoing = openCommittedPage();
        Object outgoingTab = activeTab();
        View host = browser.getPageHost();
        assertSame(host, outgoing.getParent());
        assertTrue(outgoing.isShown());
        assertTrue("Parent laid out a positive viewport", host.getWidth() > 0 && host.getHeight() > 0);
        assertEquals(host.getWidth(), outgoing.getMeasuredWidth());
        assertEquals(host.getHeight(), outgoing.getMeasuredHeight());
        assertEquals(host.getWidth(), outgoing.getWidth());
        assertEquals(host.getHeight(), outgoing.getHeight());
        browser.setPreviewRetentionAllowed(true);
        outgoing.setBackground(new android.graphics.drawable.ColorDrawable(android.graphics.Color.BLUE));
        android.util.LruCache<?, ?> previews = (android.util.LruCache<?, ?>) read(browser, "tabPreviews");
        assertFalse(previews.snapshot().containsKey(outgoingTab));

        // Model an omitted destination directly using a short in-memory display value.
        BrowserAddressBinding binding = new BrowserAddressBinding();
        String display = binding.bind("previous");
        closedTab.remember(0, false, true, null, new BrowserPopupProvenance(),
            binding.capture(display, true, false, display.length(), 1), null, null);
        browser.reopenClosedTab();
        settle();
        assertNotSame(outgoingTab, activeTab());
        assertEquals("", browser.getAddressEditor().getText().toString());
        assertEquals(0, browser.getAddressEditor().getSelectionStart());
        assertEquals(0, browser.getAddressEditor().getSelectionEnd());
        assertTrue(previews.snapshot().containsKey(outgoingTab));
        assertFalse(previews.snapshot().containsKey(activeTab()));
    }

    @Config(shadows=CertificateWebView.class)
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

    @Config(shadows=CertificateWebView.class)
    @Test public void mediaNavigationCancellationKeepsNewRequestThroughLateOldCancellation() throws Exception {
        WebView web = openCommittedPage();
        Object tab = activeTab();
        android.webkit.WebChromeClient chrome = Shadows.shadowOf(web).getWebChromeClient();
        assertNotNull("Installed production Chrome client", chrome);
        java.util.Map<String, Object> choices = savedSiteChoices();
        assertTrue("Fresh site-choice baseline", choices.isEmpty());
        MediaRequest a = new MediaRequest();
        MediaRequest b = new MediaRequest();
        assertMediaReplies(a, 0, b, 0, choices);

        // Supplied WebView permission delivery, not a provider request or a UI decision.
        chrome.onPermissionRequest(a);
        Object ownerA = soleMediaRequest(a);
        android.app.Dialog dialogA = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        focusMediaDialog(dialogA);
        assertSame(ownerA, soleMediaRequest(a));
        assertMediaReplies(a, 0, b, 0, choices);

        String nextUrl = "https://browser.example/replacement-page";
        assertTrue("Public navigation retires the old document", browser.navigate(nextUrl));
        // Cancellation must be synchronous with navigation, before supplied completion callbacks.
        assertMediaReplies(a, 1, b, 0, choices);
        assertTrue(((java.util.Collection<?>) read(browser, "sitePermissionRequests")).isEmpty());
        assertNull(read(browser, "permissionDialog"));
        assertFalse(dialogA.isShowing());
        assertSame(tab, activeTab());
        assertSame(web, page());
        assertEquals(nextUrl, web.getUrl());

        controller.windowFocusChanged(true);
        // Same installed WebViewClient synthetic-document boundary as openCommittedPage().
        WebViewClient client = Shadows.shadowOf(web).getWebViewClient();
        client.onPageStarted(web, nextUrl, null);
        client.onPageCommitVisible(web, nextUrl);
        client.onPageFinished(web, nextUrl);
        settle();
        assertNotNull(web.getCertificate());
        assertEquals(Boolean.TRUE, read(tab, "pageReady"));
        assertEquals(nextUrl, read(tab, "pageAddress"));
        assertTrue(browser.hasWindowFocus());
        assertMediaReplies(a, 1, b, 0, choices);

        chrome.onPermissionRequest(b);
        Object ownerB = soleMediaRequest(b);
        assertNotSame(ownerA, ownerB);
        android.app.Dialog dialogB = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertNotSame("B owns a new actual presentation", dialogA, dialogB);
        focusMediaDialog(dialogB);
        assertSame(ownerB, soleMediaRequest(b));
        assertEquals(nextUrl, read(ownerB, "document"));
        Object operation = read(tab, "loadingOperation");
        assertMediaReplies(a, 1, b, 0, choices);

        // WebView cancellation retires only the matching request, silently; it is not user Cancel.
        chrome.onPermissionRequestCanceled(a);
        assertSame(ownerB, soleMediaRequest(b));
        assertTrue(dialogB.isShowing());
        assertSame(dialogB, org.robolectric.shadows.ShadowDialog.getLatestDialog());
        assertMediaReplies(a, 1, b, 0, choices);
        settle();
        assertSame(ownerB, soleMediaRequest(b));
        assertTrue(dialogB.isShowing() && dialogB.getWindow().getDecorView().hasWindowFocus());
        assertEquals(operation, read(tab, "loadingOperation"));
        assertEquals(nextUrl, web.getUrl());
        assertMediaReplies(a, 1, b, 0, choices);

        // NativeActionSheet.cancel() is intentionally inert. Public Escape dispatch is its
        // actual focused user-cancellation route; Block would persist a choice and is not used.
        assertTrue(dialogB.dispatchKeyEvent(new android.view.KeyEvent(
            android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ESCAPE)));
        assertMediaReplies(a, 1, b, 0, choices);
        assertTrue(dialogB.dispatchKeyEvent(new android.view.KeyEvent(
            android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ESCAPE)));
        settle();
        assertMediaReplies(a, 1, b, 1, choices);
        assertFalse(dialogB.isShowing());
        assertTrue(((java.util.Collection<?>) read(browser, "sitePermissionRequests")).isEmpty());
        assertNull(read(browser, "permissionDialog"));
        assertNull(read(browser, "permissionPrompt"));
        assertSame(tab, activeTab());
        assertSame(web, page());
        assertEquals(nextUrl, web.getUrl());
        assertEquals(operation, read(tab, "loadingOperation"));
    }

    @Config(shadows=CertificateWebView.class)
    @Test public void savedGeolocationAllowWaitsForAndroidLocation() throws Exception {
        WebView web = openCommittedPage();
        Application app = RuntimeEnvironment.getApplication();
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_COARSE_LOCATION);
        Shadows.shadowOf(app.getPackageManager()).setSystemFeature(
            android.content.pm.PackageManager.FEATURE_LOCATION, true);
        android.location.LocationManager location =
            (android.location.LocationManager) activity.getSystemService(Context.LOCATION_SERVICE);
        assertTrue(activity.getSharedPreferences("phone_browser", Context.MODE_PRIVATE).edit()
            .putString("site_permission.LOCATION.https://browser.example", "ALLOW").commit());
        java.util.ArrayList<Boolean> replies = new java.util.ArrayList<>();
        android.webkit.GeolocationPermissions.Callback callback = (origin, allowed, retained) -> {
            assertEquals("https://browser.example", origin);
            assertFalse("WebView's separate location store must not retain the permission", retained);
            replies.add(allowed);
        };
        android.webkit.WebChromeClient chrome = Shadows.shadowOf(web).getWebChromeClient();

        Shadows.shadowOf(location).setLocationEnabled(false);
        chrome.onGeolocationPermissionsShowPrompt("https://browser.example", callback);
        assertEquals(List.of(false), replies);
        assertNull(read(browser, "permissionDialog"));
        assertEquals("ALLOW", savedSiteChoices().get("site_permission.LOCATION.https://browser.example"));

        Shadows.shadowOf(location).setLocationEnabled(true);
        chrome.onGeolocationPermissionsShowPrompt("https://browser.example", callback);
        assertEquals(List.of(false, true), replies);
        assertNull(read(browser, "permissionDialog"));
    }

    @Config(shadows=CertificateWebView.class)
    @Test public void lockedOrUnverifiedDocumentCannotUseSavedProtectedMediaAllow() throws Exception {
        WebView web = openCommittedPage();
        assertTrue(activity.getSharedPreferences("phone_browser", Context.MODE_PRIVATE).edit()
            .putString("site_permission.PROTECTED_MEDIA.https://browser.example", "ALLOW").commit());
        android.app.KeyguardManager keyguard = activity.getSystemService(android.app.KeyguardManager.class);
        android.webkit.WebChromeClient chrome = Shadows.shadowOf(web).getWebChromeClient();

        Shadows.shadowOf(keyguard).setIsDeviceLocked(true);
        MediaRequest locked = new MediaRequest();
        chrome.onPermissionRequest(locked);
        assertEquals(1, locked.denials);
        assertNull(read(browser, "permissionDialog"));

        Shadows.shadowOf(keyguard).setIsDeviceLocked(false);
        SslCertificate certificate = web.getCertificate();
        web.setCertificate(null);
        MediaRequest unverified = new MediaRequest();
        chrome.onPermissionRequest(unverified);
        assertEquals(1, unverified.denials);

        web.setCertificate(certificate);
        MediaRequest permitted = new MediaRequest(true);
        chrome.onPermissionRequest(permitted);
        assertEquals(0, permitted.denials);
        assertEquals(1, permitted.grants);
        assertNull(read(browser, "permissionDialog"));
    }

    @Config(shadows=CertificateWebView.class)
    @Test public void lockedDocumentDoesNotInspectPickerOrAcceptAFileUri() throws Exception {
        WebView web = openCommittedPage();
        var chrome = Shadows.shadowOf(web).getWebChromeClient();
        var keyguard = Shadows.shadowOf(activity.getSystemService(android.app.KeyguardManager.class));
        var params = new android.webkit.WebChromeClient.FileChooserParams() {
            int modeReads;
            @Override public int getMode() { modeReads++; return MODE_OPEN; }
            @Override public String[] getAcceptTypes() { return new String[] {"image/png", "image/jpeg"}; }
            @Override public boolean isCaptureEnabled() { return false; }
            @Override public CharSequence getTitle() { return null; }
            @Override public String getFilenameHint() { return null; }
            @Override public android.content.Intent createIntent() { throw new AssertionError("Use Control's scoped picker"); }
        };
        android.webkit.ValueCallback<android.net.Uri[]> unowned = uris -> {
            throw new AssertionError("An unowned picker must not deliver a selection");
        };

        keyguard.setIsDeviceLocked(true);
        assertFalse(chrome.onShowFileChooser(web, unowned, params));
        assertEquals(0, params.modeReads);
        keyguard.setIsDeviceLocked(false);
        // This fixture Activity deliberately cannot launch PhoneActivity's picker transport.
        assertFalse(chrome.onShowFileChooser(web, unowned, params));
        assertEquals(1, params.modeReads);

        var request = dev.aicore.app.phone.browser.BrowserFilePickerKt.browserFilePickerRequest(params, 36);
        var picker = dev.aicore.app.phone.browser.BrowserFilePickerKt.browserFilePickerIntent(request, null);
        assertEquals(android.content.Intent.ACTION_OPEN_DOCUMENT, picker.getAction());
        assertEquals("image/*", picker.getType());
        assertArrayEquals(new String[] {"image/png", "image/jpeg"},
            picker.getStringArrayExtra(android.content.Intent.EXTRA_MIME_TYPES));
        assertEquals(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION, picker.getFlags());
        picker.setData(android.net.Uri.parse("file:///fixture.png"));
        assertNull(dev.aicore.app.phone.browser.BrowserFilePickerKt.browserSelectedDocuments(
            activity, picker, request, null));
    }

    @Config(shadows=CertificateWebView.class)
    @Test public void combinedCaptureRequiresBothAndroidGrantsAndRejectsUnknownResources() throws Exception {
        WebView web = openCommittedPage();
        Application app = RuntimeEnvironment.getApplication();
        var packages = Shadows.shadowOf(app.getPackageManager());
        packages.setSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY, true);
        packages.setSystemFeature(android.content.pm.PackageManager.FEATURE_MICROPHONE, true);
        assertTrue(activity.getSharedPreferences("phone_browser", Context.MODE_PRIVATE).edit()
            .putString("site_permission.CAMERA.https://browser.example", "ALLOW")
            .putString("site_permission.MICROPHONE.https://browser.example", "ALLOW").commit());
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.CAMERA);
        Shadows.shadowOf(app).denyPermissions(android.Manifest.permission.RECORD_AUDIO);

        var chrome = Shadows.shadowOf(web).getWebChromeClient();
        String camera = android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE;
        String microphone = android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE;
        var partial = new MediaRequest("https://browser.example", camera, microphone);
        chrome.onPermissionRequest(partial);
        assertEquals(0, partial.grants);
        assertEquals(0, partial.denials);
        soleMediaRequest(partial);
        var dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertTrue(dialog.isShowing());
        chrome.onPermissionRequestCanceled(partial);
        assertFalse(dialog.isShowing());
        assertEquals(0, partial.grants);
        assertEquals(0, partial.denials);
        controller.windowFocusChanged(true);

        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO);
        var combined = new MediaRequest("https://browser.example", camera, microphone);
        combined.allowGrant = true;
        chrome.onPermissionRequest(combined);
        assertEquals(1, combined.grants);
        assertEquals(0, combined.denials);

        var unknown = new MediaRequest("https://browser.example", camera, "test.unknown.resource");
        chrome.onPermissionRequest(unknown);
        assertEquals(0, unknown.grants);
        assertEquals(1, unknown.denials);

        var crossOrigin = new MediaRequest("https://other.example", camera, microphone);
        chrome.onPermissionRequest(crossOrigin);
        assertEquals(0, crossOrigin.grants);
        assertEquals(1, crossOrigin.denials);
    }

    /** Supplied callback sink only; it never contacts a provider or grants a capability. */
    private static final class MediaRequest extends android.webkit.PermissionRequest {
        int denials;
        int grants;
        private boolean allowGrant;
        private final android.net.Uri origin;
        private final String[] requested;
        MediaRequest() { this(false); }
        MediaRequest(boolean allowGrant) {
            this("https://browser.example", RESOURCE_PROTECTED_MEDIA_ID);
            this.allowGrant = allowGrant;
        }
        MediaRequest(String origin, String... requested) {
            this.origin = android.net.Uri.parse(origin);
            this.requested = requested;
        }
        @Override public android.net.Uri getOrigin() { return origin; }
        @Override public String[] getResources() { return requested; }
        @Override public void deny() { denials++; assertEquals("At most one denial", 1, denials); }
        @Override public void grant(String[] resources) {
            assertTrue("Unexpected framework permission grant", allowGrant);
            assertArrayEquals(requested, resources);
            assertEquals("At most one grant", 1, ++grants);
        }
    }

    private java.util.Map<String, Object> savedSiteChoices() {
        java.util.Map<String, Object> result = new java.util.HashMap<>();
        activity.getSharedPreferences("phone_browser", Context.MODE_PRIVATE).getAll().forEach((key, value) -> {
            if (key.startsWith("site_permission.") || key.equals("protected_media_origins"))
                result.put(key, value instanceof java.util.Set<?> ? new java.util.HashSet<>((java.util.Set<?>) value) : value);
        });
        return result;
    }

    private void assertMediaReplies(MediaRequest a, int aDenials, MediaRequest b, int bDenials,
            java.util.Map<String, Object> choices) {
        assertEquals(aDenials, a.denials);
        assertEquals(bDenials, b.denials);
        assertEquals(0, a.grants);
        assertEquals(0, b.grants);
        assertEquals("Navigation history is separate from saved site choices", choices, savedSiteChoices());
    }

    private Object soleMediaRequest(MediaRequest key) throws Exception {
        java.util.Collection<?> requests = (java.util.Collection<?>) read(browser, "sitePermissionRequests");
        assertEquals("Request must be admitted, not rejected", 1, requests.size());
        Object request = requests.iterator().next();
        assertSame(key, read(request, "key"));
        assertNotNull(read(browser, "permissionDialog"));
        assertNotNull(read(browser, "permissionPrompt"));
        return request;
    }

    private void focusMediaDialog(android.app.Dialog dialog) {
        assertNotNull(dialog);
        assertTrue("Actual shared permission sheet", dialog instanceof smallthingz.ui.components.NativeActionSheet);
        assertTrue(dialog.isShowing());
        // A paused Robolectric looper attaches the newly shown window on its next traversal.
        settle();
        View decor = dialog.getWindow().getDecorView();
        assertTrue(decor.isAttachedToWindow() && decor.isShown());
        controller.windowFocusChanged(false);
        // Same retained public Robolectric ViewRoot focus delivery used by the consent host.
        org.robolectric.shadows.ShadowViewRootImpl root = org.robolectric.shadow.api.Shadow.extract(decor.getParent());
        root.callWindowFocusChanged(true);
        decor.measure(View.MeasureSpec.makeMeasureSpec(380, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, 380, 720);
        settle();
        assertTrue(dialog.isShowing() && decor.hasWindowFocus());
        assertFalse(activity.hasWindowFocus());
        assertTrue(((smallthingz.ui.components.NativeActionSheet) dialog).getCanAcceptSensitiveAction());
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
            }, message -> {
                throw new AssertionError("Unexpected export feedback dismissal: " + message);
            });
        assertFalse(ControlExports.Companion.getBrowserBusy());
        attachFreshBrowser();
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

    private void attachFreshBrowser() {
        closedTab = new ClosedBrowserTab<>();
        browser = new PhoneBrowserView(activity, new PhoneStyle(activity, NativeThemeMode.LIGHT),
            closedTab, () -> { undoOffers.incrementAndGet(); return Unit.INSTANCE; },
            BrowserRendererRecoveryHostTest::done,
            BrowserRendererRecoveryHostTest::done, BrowserRendererRecoveryHostTest::done);
        activity.setContentView(browser);
        browser.setBrowserForeground(true);
        controller.windowFocusChanged(true);
        settle();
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
