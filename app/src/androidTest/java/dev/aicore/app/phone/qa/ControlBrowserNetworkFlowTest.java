package dev.aicore.app.phone.qa;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Actual app, completed onboarding, empty credentials/history and built-in browser required.
 * Network is deliberately opt-in via the exact "network" contract selection. No replacement
 * WebView/client, JS injection, reflection, app-private access, popup, grant or global input.
 * The only external document is https://example.com/; its title is observed, never hardcoded.
 * Back uses the app fallback. Forward uses the real renderer's public history API because the
 * app's Forward action lives in a popup excluded by the base-window contract; it does NOT
 * qualify that menu/action. Same-document history is not cross-document or redirect coverage.
 * Leaves one public saved visit in QA data, closes its tabs, and returns Home on success.
 */
@RunWith(AndroidJUnit4.class)
public final class ControlBrowserNetworkFlowTest {
    private static final String ADDRESS = "rc_browser_address_hint";
    private static final String ORIGIN = "https://example.com";
    private static final String PAGE = ORIGIN + "/";
    private static final String FRAGMENT = PAGE + "#control-qa-history";

    @Test public void httpsCompletionHistoryAndTabRestoration() {
        try (ControlUiDriver ui = new ControlUiDriver()) {
            ui.launch();
            ui.home();
            ui.settings();
            ui.expectSelected("rc_settings_browser_builtin", true);
            ui.expectSelected("rc_tunnel_chatgpt", true);
            ui.expectEditor("rc_tunnel_chatgpt_id", "");
            ui.expectEditor("rc_tunnel_chatgpt_key", "");
            ui.expectChecked("rc_settings_agent_requests", false);
            ui.back();
            ui.home();
            ui.click("rc_open_browser");
            ui.expectBrowserTabs(1, false);
            ui.expectEditor(ADDRESS, "");
            ui.expectText("rc_browser_history_empty");
            ui.phase("network_browser_preconditions_verified");

            ui.edit(ADDRESS, PAGE);
            ui.submitAddress();
            ControlUiDriver.BrowserPage first = ui.loadedBrowserPage(PAGE, null);
            first.expectHistory(0, PAGE);
            ui.phase("network_https_completed_secure_title_address");

            ui.edit(ADDRESS, FRAGMENT);
            ui.submitAddress();
            ui.loadedBrowserPage(FRAGMENT, first).expectHistory(1, PAGE, FRAGMENT);
            ui.back();
            ControlUiDriver.BrowserPage previous = ui.loadedBrowserPage(PAGE, first);
            previous.expectHistory(0, PAGE, FRAGMENT);
            ui.phase("network_app_back_restored_history_address");
            ui.browserEngineForward(previous);
            ui.loadedBrowserPage(FRAGMENT, first).expectHistory(1, PAGE, FRAGMENT);
            ui.phase("network_engine_forward_restored_history_address");

            ui.click("rc_browser_tabs");
            ui.expectBrowserTabs(1, true);
            ui.expectBrowserTab(first.title, ORIGIN, true);
            ui.click("rc_browser_new_tab");
            ui.expectBrowserTabs(2, false);
            ui.expectEditor(ADDRESS, "");
            // Reads the real saved-visit row on the start page, not the History popup.
            ui.expectBrowserRecentVisit(first.title, ORIGIN);
            ui.click("rc_browser_tabs");
            ui.expectBrowserTabs(2, true);
            ui.expectBrowserTab(first.title, ORIGIN, false);
            ui.selectBrowserTab(first.title, ORIGIN);
            ui.expectBrowserTabs(2, false);
            ui.loadedBrowserPage(FRAGMENT, first).expectHistory(1, PAGE, FRAGMENT);
            ui.phase("network_tab_switch_retained_renderer_title_address_history");

            ui.click("rc_browser_tabs");
            ui.expectBrowserTab(first.title, ORIGIN, true);
            ui.closeBlankTab(2);
            ui.expectBrowserTabs(1, true);
            ui.click("rc_browser_back_to_browser");
            ui.loadedBrowserPage(FRAGMENT, first).expectHistory(1, PAGE, FRAGMENT);
            ui.back();
            ui.loadedBrowserPage(PAGE, first).expectHistory(0, PAGE, FRAGMENT);
            ui.phase("network_tab_removal_preserved_current_page_and_app_back");

            ui.click("rc_browser_tabs");
            ui.closeBrowserTab(1, first.title);
            ui.home();
            ui.phase("network_batch_completed");
        }
    }
}
