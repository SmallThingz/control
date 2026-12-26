package dev.aicore.app.phone.qa;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.webkit.WebBackForwardList;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.ScrollView;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Public Android semantics only. Never logs node trees, editor contents, screenshots or coordinates. */
final class ControlUiDriver implements AutoCloseable {
    final ControlPrivateDisplayRunner runner;
    private static final long TIMEOUT_MS = 15000;
    private enum Kind { ACTION, EDITOR, SWITCH, TEXT }

    ControlUiDriver() {
        if (!(InstrumentationRegistry.getInstrumentation() instanceof ControlPrivateDisplayRunner))
            throw new AssertionError("The exact private-display runner is required");
        runner = (ControlPrivateDisplayRunner) InstrumentationRegistry.getInstrumentation();
    }

    Activity launch() {
        runner.launch();
        return ready();
    }

    Activity ready() {
        await("admitted focused Activity", () -> runner.readyActivity() != null);
        return main(() -> {
            Activity activity = runner.readyActivity();
            runner.assertOnlyBaseWindow(activity);
            return activity;
        });
    }

    void phase(String name) { main(() -> { runner.phase(name, requiredActivity()); return null; }); }

    void home() {
        // Apply commits on a worker. A frame after clicking is not evidence that persistence finished.
        await("Home after navigation/Apply", () -> runner.readyActivity() != null &&
                match("rc_settings_title", Kind.ACTION) != null && match("rc_home_start", Kind.ACTION) != null);
    }

    void settings() {
        click("rc_settings_title");
        editor("rc_tunnel_chatgpt_id");
        editor("rc_tunnel_chatgpt_key");
        expectEnabled("rc_settings_apply", false);
    }

    void click(String resource) {
        click(resource, find(resource, Kind.ACTION));
    }

    private void click(String resource, View action) {
        await("enabled action " + resource, () -> nodeHasEnabled(action, true));
        main(() -> {
            requiredActivity();
            require(action.isAttachedToWindow() && action.hasWindowFocus(), "Action lost its admitted window");
            require(action.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null), "Action rejected: " + resource);
            return null;
        });
        nextFrame();
    }

    void edit(String resource, String synthetic) {
        EditText editor = editor(resource);
        main(() -> {
            requiredActivity();
            Bundle arguments = new Bundle();
            arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, synthetic);
            require(editor.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments),
                    "Editor rejected local set-text: " + resource);
            return null;
        });
        expectEditor(resource, synthetic);
    }

    void expectEditor(String resource, String expected) {
        EditText editor = editor(resource);
        await("editor value restored: " + resource, () -> expected.contentEquals(editor.getText()));
    }

    private EditText editor(String resource) {
        EditText editor = (EditText) find(resource, Kind.EDITOR);
        await("editable field " + resource, () -> nodeHasEnabled(editor, true));
        return editor;
    }

    void expectEnabled(String resource, boolean enabled) {
        View action = find(resource, Kind.ACTION);
        await("action admission " + resource, () -> nodeHasEnabled(action, enabled));
    }

    void expectText(String resource) { find(resource, Kind.TEXT); }

    boolean hasAction(String resource) {
        ready();
        return main(() -> match(resource, Kind.ACTION) != null);
    }

    /** Exercise the actual notice's native accessibility dismiss, never invoke its owner directly. */
    void dismissBrowserTabUndo() {
        ready();
        main(() -> {
            View notice = null;
            for (View view : views(requiredActivity().getWindow().getDecorView())) {
                if (view instanceof smallthingz.ui.reverb.ReverbBrowserChromeUndoNotice && view.isShown()) {
                    require(notice == null, "Ambiguous visible browser Undo notice");
                    notice = view;
                }
            }
            require(notice != null && notice.hasWindowFocus(), "Owned Undo notice missing");
            View dismiss = null;
            for (View view : views(notice)) {
                if (!view.isShown()) continue;
                AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
                if (node == null) continue;
                try {
                    if (node.isVisibleToUser() && node.getActionList().contains(
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS)) {
                        require(dismiss == null, "Ambiguous notice dismiss action");
                        dismiss = view;
                    }
                } finally { node.recycle(); }
            }
            require(dismiss != null && dismiss.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null),
                    "Native notice dismiss was rejected");
            return null;
        });
        nextFrame();
        require(!hasAction("browser_undo_close_tab"), "Dismissed notice still exposes Undo");
    }


    void expectSelected(String resource, boolean selected) {
        View choice = find(resource, Kind.ACTION);
        await("selected choice " + resource, () -> {
            requiredActivity();
            AccessibilityNodeInfo node = choice.createAccessibilityNodeInfo();
            if (node == null) return false;
            try { return node.isVisibleToUser() && node.isSelected() == selected; }
            finally { node.recycle(); }
        });
    }

    /** Checks the whole shown hierarchy, including fields below the scroll viewport. */
    void expectEditorHidden(String resource) {
        main(() -> {
            String expected = label(resource);
            for (View view : views(requiredActivity().getWindow().getDecorView())) {
                if (!(view instanceof EditText) || !view.isShown()) continue;
                AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
                if (node == null) continue;
                try { require(!expected.contentEquals(node.getHintText() == null ? "" : node.getHintText()),
                        "Inactive provider editor is still shown: " + resource); }
                finally { node.recycle(); }
            }
            return null;
        });
    }

    /** Calls the existing editor listener locally; this is not keyboard/IME delivery evidence. */
    void submitAddress() {
        EditText address = editor("rc_browser_address_hint");
        main(() -> {
            requiredActivity();
            require(address.isAttachedToWindow() && address.hasWindowFocus(), "Address lost its admitted window");
            require((address.getImeOptions() & EditorInfo.IME_MASK_ACTION) == EditorInfo.IME_ACTION_GO,
                    "Address has no Go editor action");
            address.onEditorAction(EditorInfo.IME_ACTION_GO);
            return null;
        });
        nextFrame();
    }

    void expectBrowserTabs(int count, boolean overview) {
        String expected = main(() -> {
            Activity activity = requiredActivity();
            int id = activity.getResources().getIdentifier("rc_browser_tab_count", "plurals", ControlQaContract.APP_PACKAGE);
            require(id != 0, "Tab-count plural resource missing");
            return activity.getResources().getQuantityString(id, count, count);
        });
        if (overview) {
            findNamed("rc_browser_tab_count", Kind.TEXT, expected);
        } else {
            View tabs = find("rc_browser_tabs", Kind.ACTION);
            AtomicReference<String> observed = new AtomicReference<>("not_sampled");
            try {
                await("browser tab count", () -> {
                    requiredActivity();
                    CharSequence viewState = tabs.getStateDescription();
                    String view = "attached=" + tabs.isAttachedToWindow() + ",shown=" + tabs.isShown()
                            + ",window_focus=" + tabs.hasWindowFocus()
                            + ",global_visible_rect=" + tabs.getGlobalVisibleRect(new Rect())
                            + ",view_state_present=" + (viewState != null)
                            + ",view_count_matches=" + expected.contentEquals(viewState == null ? "" : viewState);
                    AccessibilityNodeInfo node = tabs.createAccessibilityNodeInfo();
                    if (node == null) {
                        observed.set(view + ",node_present=false");
                        return false;
                    }
                    try {
                        CharSequence nodeState = node.getStateDescription();
                        boolean matches = expected.contentEquals(nodeState == null ? "" : nodeState);
                        observed.set(view + ",node_present=true,node_visible=" + node.isVisibleToUser()
                                + ",node_enabled=" + node.isEnabled() + ",node_state_present=" + (nodeState != null)
                                + ",node_count_matches=" + matches);
                        return node.isVisibleToUser() && matches;
                    } finally { node.recycle(); }
                });
            } catch (AssertionError failure) {
                // Only bounded semantic metadata from this owned control. Never emit node text,
                // editor values, addresses, arbitrary state descriptions or a hierarchy dump.
                throw new AssertionError("Browser tab count failed: expected_count=" + count + "," + observed.get(), failure);
            }
        }
    }

    void closeBlankTab(int ordinal) {
        closeBrowserTab(ordinal, main(() -> label("rc_browser_new_tab")));
    }

    /** A blank tab's select row and the create action legitimately share the New tab label. */
    void newBrowserTab() {
        ready();
        View action = main(() -> {
            String title = label("rc_browser_tabs");
            View pane = null;
            for (View view : views(requiredActivity().getWindow().getDecorView())) {
                if (!view.isShown() || !view.isAttachedToWindow() || !view.getGlobalVisibleRect(new Rect())) continue;
                if (!title.contentEquals(view.getAccessibilityPaneTitle() == null ? "" : view.getAccessibilityPaneTitle())) continue;
                require(pane == null, "Ambiguous visible Tabs pane");
                pane = view;
            }
            require(pane != null, "New tab requires the visible Tabs pane");
            View scope = pane;
            // Both baseline and candidate place tab cards in an owned ScrollView and
            // the create action outside that list. No child index, coordinates or app class.
            View create = matchNamed("rc_browser_new_tab", Kind.ACTION, label("rc_browser_new_tab"), scope, candidate -> {
                View ancestor = candidate;
                while (ancestor != scope) {
                    if (ancestor instanceof ScrollView) return false;
                    require(ancestor.getParent() instanceof View, "Tab action left its pane");
                    ancestor = (View) ancestor.getParent();
                }
                return true;
            });
            require(create != null, "Missing unique New tab action outside the tab list");
            return create;
        });
        click("rc_browser_new_tab", action);
    }

    void closeBrowserTab(int ordinal, String title) {
        String expected = main(() -> {
            Activity activity = requiredActivity();
            int id = activity.getResources().getIdentifier("rc_browser_close_tab_description", "string", ControlQaContract.APP_PACKAGE);
            require(id != 0, "Tab close resource missing");
            return activity.getString(id, ordinal, title);
        });
        click("rc_browser_close_tab_description", findNamed("rc_browser_close_tab_description", Kind.ACTION, expected));
    }

    /** Snapshot of the actual attached renderer, read only through public Android APIs. */
    static final class BrowserPage {
        final WebView renderer;
        final String title;
        final List<String> history = new ArrayList<>();
        final int index;
        final boolean back, forward;

        BrowserPage(WebView renderer, WebBackForwardList entries) {
            this.renderer = renderer;
            title = renderer.getTitle();
            index = entries.getCurrentIndex();
            back = renderer.canGoBack();
            forward = renderer.canGoForward();
            for (int i = 0; i < entries.getSize(); i++) history.add(entries.getItemAtIndex(i).getUrl());
        }

        void expectHistory(int current, String... urls) {
            require(index == current && history.equals(java.util.Arrays.asList(urls)),
                    "Actual renderer history entries/index differ");
            require(back == (current > 0) && forward == (current + 1 < urls.length),
                    "Actual renderer history capabilities differ");
        }
    }

    /** Progress alone also reaches 100 on error pages; require the app's verified HTTPS state. */
    @SuppressWarnings("deprecation")
    BrowserPage loadedBrowserPage(String url, BrowserPage sameTab) {
        AtomicReference<BrowserPage> result = new AtomicReference<>();
        await("actual HTTPS page completion and committed address", 30000, () -> {
            requiredActivity();
            WebView web = visibleBrowserRenderer();
            if (web == null) return false;
            if (sameTab != null) require(web == sameTab.renderer, "Tab unexpectedly replaced its renderer");
            // The production browser exposes errors in a native polite live region. Do not
            // accept a TLS/HTTP/provider failure with a nonempty WebView error-page title.
            for (View view : views(requiredActivity().getWindow().getDecorView())) {
                if (!view.isShown() || view.getAccessibilityLiveRegion() == View.ACCESSIBILITY_LIVE_REGION_NONE) continue;
                AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
                if (node == null) continue;
                try { require(!node.isVisibleToUser() || node.getText() == null || node.getText().length() == 0,
                        "Browser reported a native status/error during HTTPS navigation"); }
                finally { node.recycle(); }
            }
            if (!url.equals(web.getUrl()) || web.getProgress() != 100 || web.getCertificate() == null ||
                    web.getContentHeight() <= 0 || web.getTitle() == null || web.getTitle().trim().isEmpty()) return false;
            View address = match("rc_browser_address_hint", Kind.EDITOR);
            if (!(address instanceof EditText) || !url.contentEquals(((EditText) address).getText())) return false;
            View site = match("browser_site_information", Kind.ACTION);
            if (site == null) return false;
            AccessibilityNodeInfo node = site.createAccessibilityNodeInfo();
            if (node == null) return false;
            try { if (!label("rc_browser_connection_secure").contentEquals(
                    node.getStateDescription() == null ? "" : node.getStateDescription())) return false; }
            finally { node.recycle(); }
            WebBackForwardList entries = web.copyBackForwardList();
            if (entries.getCurrentItem() == null || !url.equals(entries.getCurrentItem().getUrl()) ||
                    !web.getTitle().equals(entries.getCurrentItem().getTitle())) return false;
            if (sameTab != null) require(sameTab.title.equals(web.getTitle()), "Same-document page title changed");
            result.set(new BrowserPage(web, entries));
            return true;
        });
        return result.get();
    }

    private WebView visibleBrowserRenderer() {
        WebView result = null;
        for (View view : views(requiredActivity().getWindow().getDecorView())) {
            if (!(view instanceof WebView) || !view.isShown() || !view.isAttachedToWindow() ||
                    !view.hasWindowFocus() || !view.getGlobalVisibleRect(new Rect())) continue;
            require(result == null, "More than one visible browser renderer");
            result = (WebView) view;
        }
        return result;
    }

    /** Engine history coverage only: the app's Forward menu requires an unadmitted popup window. */
    void browserEngineForward(BrowserPage before) {
        main(() -> {
            requiredActivity();
            WebView web = visibleBrowserRenderer();
            require(web == before.renderer && web.canGoForward(), "Forward lost its admitted renderer/history");
            BrowserPage now = new BrowserPage(web, web.copyBackForwardList());
            require(now.index == before.index && now.history.equals(before.history), "Forward history became stale");
            // Traverse an existing entry submitted through the app's HTTPS parser, never inject a URL/client.
            web.goForward();
            return null;
        });
        nextFrame();
    }

    void expectBrowserTab(String title, String origin, boolean current) {
        View tab = findNamed("browser tab", Kind.ACTION, title + ", " + origin);
        await("browser tab title/origin/current state", () -> {
            requiredActivity();
            AccessibilityNodeInfo node = tab.createAccessibilityNodeInfo();
            if (node == null) return false;
            try { return node.isVisibleToUser() && node.isEnabled() &&
                    (current ? label("rc_browser_current_tab") : "").contentEquals(
                            node.getStateDescription() == null ? "" : node.getStateDescription()); }
            finally { node.recycle(); }
        });
    }

    void selectBrowserTab(String title, String origin) {
        click("browser tab", findNamed("browser tab", Kind.ACTION, title + ", " + origin));
    }

    void expectBrowserRecentVisit(String title, String origin) {
        expectText("rc_browser_recent_visits");
        View visit = findNamed("saved public visit", Kind.ACTION, title + ", " + origin);
        await("enabled saved public visit", () -> nodeHasEnabled(visit, true));
    }

    /** Exact rendered one-visit fixture. Root separately binds the stored count/known URL hash.
     * Keep the observed title/description only in memory; never print it or open the visit.
     */
    String existingExampleHistory() {
        expectText("rc_browser_new_tab");
        View heading = find("rc_browser_recent_visits", Kind.TEXT);
        String description = main(() -> {
            requiredActivity();
            require(heading.isAccessibilityHeading() && heading.getParent() instanceof ViewGroup,
                    "Existing-history fixture lacks its Recent visits section");
            View column = (View) heading.getParent();
            String newTab = label("rc_browser_new_tab");
            String allHistory = label("rc_browser_all_history");
            String visit = null;
            int actions = 0, historyActions = 0, newTabHeadings = 0;
            // Count all shown rows, including those below the viewport. Ignoring offscreen
            // actions could incorrectly accept a fixture with extra saved visits.
            for (View view : views(column)) {
                if (!view.isShown()) continue;
                AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
                if (node == null) continue;
                try {
                    if (node.isHeading() && (newTab.contentEquals(node.getText() == null ? "" : node.getText()) ||
                            newTab.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription())))
                        newTabHeadings++;
                    if (!node.isClickable() && !view.isClickable()) continue;
                    require(view.isAttachedToWindow() && node.isEnabled() &&
                                    node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK),
                            "Existing-history action is not admitted");
                    CharSequence name = node.getContentDescription();
                    require(name != null, "Existing-history action has no semantic description");
                    actions++;
                    if (allHistory.contentEquals(name)) historyActions++;
                    else {
                        require(visit == null, "Existing-history fixture has extra visit actions");
                        visit = name.toString();
                    }
                } finally { node.recycle(); }
            }
            require(newTabHeadings == 1, "Existing-history fixture is not the browser start page");
            require(actions == 2 && historyActions == 1 && visit != null,
                    "Existing-history fixture requires exactly one visit and All history");
            String origin = "https://example.com";
            String suffix = ", " + origin;
            require(visit.equals(origin) || (visit.endsWith(suffix) && visit.length() > suffix.length()),
                    "Existing-history fixture is not the known example.com origin");
            return visit;
        });
        View visit = findNamed("existing public visit", Kind.ACTION, description);
        await("enabled existing public visit", () -> nodeHasEnabled(visit, true));
        return description;
    }

    void expectExistingExampleHistory(String expectedDescription) {
        require(expectedDescription.equals(existingExampleHistory()),
                "Existing public visit changed during the browser flow");
    }

    /** Observe actual local discovery. Never enable a provider or contact its service. */
    boolean expectIntegrationDiscovery() {
        View heading = find("rc_settings_integrations", Kind.TEXT);
        View section = main(() -> {
            require(heading.isAccessibilityHeading(), "Integrations heading semantics missing");
            View pane = null;
            for (View view : views(requiredActivity().getWindow().getDecorView())) {
                if (!view.isShown() || !label("rc_settings_integrations").equals(view.getAccessibilityPaneTitle()))
                    continue;
                require(pane == null, "Multiple visible Integrations panes");
                pane = view;
            }
            require(pane != null, "Integrations content pane missing");
            return pane;
        });
        AtomicReference<View> evidence = new AtomicReference<>();
        AtomicReference<Boolean> empty = new AtomicReference<>();
        await("successful local integration discovery", () -> {
            requiredActivity();
            require(section.isAttachedToWindow() && section.isShown(), "Integrations section detached");
            View emptyNote = null, firstChoice = null;
            for (View view : views(section)) {
                if (!view.isShown()) continue;
                AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
                if (node == null) continue;
                try {
                    CharSequence text = node.getText() == null ? "" : node.getText();
                    require(!label("rc_mcp_providers_unavailable").contentEquals(text), "Integration discovery unavailable");
                    if (label("rc_mcp_providers_loading").contentEquals(text)) return false;
                    if (label("rc_mcp_providers_empty").contentEquals(text)) {
                        require(node.getLiveRegion() == View.ACCESSIBILITY_LIVE_REGION_POLITE,
                                "Empty integration result lost its live-region semantics");
                        emptyNote = view;
                    }
                    if (node.isCheckable() && (node.isClickable() || view.isClickable())) {
                        require(node.isEnabled() && !node.isChecked(), "Fresh integration must be available and opted out");
                        if (firstChoice == null) firstChoice = view;
                    }
                } finally { node.recycle(); }
            }
            require(emptyNote == null || firstChoice == null, "Empty integration result contradicts provider rows");
            if (emptyNote == null && firstChoice == null) return false;
            evidence.set(emptyNote != null ? emptyNote : firstChoice);
            empty.set(emptyNote != null);
            return true;
        });
        // A result merely present below the viewport is not a visible UI assertion.
        main(() -> { View view = evidence.get(); view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true); return null; });
        nextFrame();
        await("visible integration discovery result", () -> nodeHasEnabled(evidence.get(), true));
        return empty.get();
    }

    boolean checked(String resource) {
        View toggle = find(resource, Kind.SWITCH);
        return main(() -> {
            AccessibilityNodeInfo node = toggle.createAccessibilityNodeInfo();
            require(node != null, "Switch semantics absent: " + resource);
            try { return node.isChecked(); } finally { node.recycle(); }
        });
    }

    void setChecked(String resource, boolean checked) {
        if (checked(resource) == checked) return;
        click(resource);
        require(checked(resource) == checked, "Switch did not change: " + resource);
    }

    void expectChecked(String resource, boolean checked) {
        require(checked(resource) == checked, "Stored switch choice did not survive: " + resource);
    }

    /** Invokes the app's public API 28-32 fallback, not Android 16 predictive/system Back. */
    @SuppressWarnings("deprecation")
    void back() {
        main(() -> { requiredActivity().onBackPressed(); return null; });
        nextFrame();
    }

    void discardWarning() {
        View warning = find("rc_settings_discard_warning", Kind.TEXT);
        main(() -> {
            AccessibilityNodeInfo node = warning.createAccessibilityNodeInfo();
            require(node != null, "Discard warning semantics absent");
            try {
                require(node.getLiveRegion() == View.ACCESSIBILITY_LIVE_REGION_POLITE, "Discard warning is not a polite live region");
                require(label("rc_settings_discard_warning").contentEquals(node.getText()), "Discard instruction is incomplete");
            } finally { node.recycle(); }
            return null;
        });
        expectEnabled("rc_settings_apply", true);
    }

    void recreate() {
        Activity old = ready();
        main(() -> { old.recreate(); return null; });
        await("replacement Activity", () -> old.isDestroyed() && runner.readyActivity() != null && runner.readyActivity() != old);
        ready();
    }

    void relaunch() { runner.finishActivities(); launch(); }

    @Override public void close() { runner.finishActivities(); }

    /** Scroll only owned Android ScrollViews, with viewport-derived steps and an explicit bound. */
    private View find(String resource, Kind kind) {
        ready();
        return findNamed(resource, kind, main(() -> label(resource)));
    }

    private View findNamed(String resource, Kind kind, String expected) {
        ready();
        View found = main(() -> matchNamed(resource, kind, expected));
        if (found != null) return found;
        main(() -> {
            for (ScrollView scroll : scrolls()) scroll.scrollTo(0, 0);
            return null;
        });
        nextFrame();
        for (int page = 0; page < 48; page++) {
            found = main(() -> matchNamed(resource, kind, expected));
            if (found != null) return found;
            boolean moved = main(() -> {
                boolean changed = false;
                for (ScrollView scroll : scrolls()) {
                    int before = scroll.getScrollY();
                    scroll.scrollTo(0, before + Math.max(1, scroll.getHeight() * 3 / 4));
                    changed |= scroll.getScrollY() != before;
                }
                return changed;
            });
            if (!moved) break;
            nextFrame();
        }
        throw new AssertionError("Missing visible semantic " + kind + ": " + resource);
    }

    private View match(String resource, Kind kind) {
        return matchNamed(resource, kind, label(resource));
    }

    private View matchNamed(String resource, Kind kind, String expected) {
        return matchNamed(resource, kind, expected, requiredActivity().getWindow().getDecorView(), view -> true);
    }

    private View matchNamed(String resource, Kind kind, String expected, View scope, Predicate<View> admitted) {
        View result = null;
        for (View view : views(scope)) {
            if (!view.isShown() || !admitted.test(view)) continue;
            AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
            if (node == null) continue;
            boolean matches;
            try {
                boolean named = expected.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription()) ||
                        expected.contentEquals(node.getText() == null ? "" : node.getText());
                boolean clickable = node.isClickable() || view.isClickable();
                switch (kind) {
                    case EDITOR: matches = view instanceof EditText && node.getHintText() != null && expected.contentEquals(node.getHintText()); break;
                    case SWITCH: matches = named && node.isCheckable() && clickable; break;
                    case ACTION: matches = named && clickable && !(view instanceof EditText); break;
                    default: matches = named && !clickable && !(view instanceof EditText);
                }
                matches &= node.isVisibleToUser();
            } finally { node.recycle(); }
            if (matches) {
                require(result == null, "Ambiguous semantic " + kind + ": " + resource);
                result = view;
            }
        }
        return result;
    }

    private String label(String name) {
        Activity activity = requiredActivity();
        int id = activity.getResources().getIdentifier(name, "string", ControlQaContract.APP_PACKAGE);
        require(id != 0, "Required target string resource was removed: " + name);
        return activity.getString(id);
    }

    private List<ScrollView> scrolls() {
        List<ScrollView> result = new ArrayList<>();
        for (View view : views(requiredActivity().getWindow().getDecorView())) {
            if (view instanceof ScrollView && view.isShown() && view.getGlobalVisibleRect(new Rect())) result.add((ScrollView) view);
        }
        return result;
    }

    private static List<View> views(View root) {
        List<View> result = new ArrayList<>();
        result.add(root);
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++)
            result.addAll(views(((ViewGroup) root).getChildAt(i)));
        return result;
    }

    private Activity requiredActivity() {
        Activity activity = runner.readyActivity();
        require(activity != null, "No admitted focused Control Activity");
        runner.assertOnlyBaseWindow(activity);
        return activity;
    }

    private boolean nodeHasEnabled(View view, boolean enabled) {
        if (runner.readyActivity() == null) return false;
        requiredActivity();
        AccessibilityNodeInfo node = view.createAccessibilityNodeInfo();
        if (node == null) return false;
        try { return view.isAttachedToWindow() && view.isShown() && node.isVisibleToUser() && node.isEnabled() == enabled; }
        finally { node.recycle(); }
    }

    private void nextFrame() {
        CountDownLatch drawn = new CountDownLatch(1);
        main(() -> { requiredActivity().getWindow().getDecorView().postOnAnimation(() -> drawn.countDown()); return null; });
        try { require(drawn.await(5, TimeUnit.SECONDS), "Owned window stopped scheduling frames"); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new AssertionError(error); }
    }

    private void await(String reason, BooleanSupplier condition) {
        await(reason, TIMEOUT_MS, condition);
    }

    private void await(String reason, long timeoutMs, BooleanSupplier condition) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        do {
            if (main(condition::getAsBoolean)) return;
            SystemClock.sleep(20);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Timed out: " + reason);
    }

    private <T> T main(Supplier<T> operation) {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        runner.runOnMainSync(() -> {
            try { result.set(operation.get()); } catch (Throwable error) { failure.set(error); }
        });
        if (failure.get() != null) throw new AssertionError("Owned UI operation failed", failure.get());
        return result.get();
    }

    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
