package dev.aicore.app.phone.qa;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Explicit existing-history counterpart; the original empty-history selection stays unchanged.
 * Root binds exactly one known public example.com record in QA storage. The test requires its
 * actual start-page semantics, retains the observed title in memory, and never clears/seeds data.
 * No network, sessions, grants, popup windows, private app APIs, or global input are invoked.
 */
@RunWith(AndroidJUnit4.class)
public final class ControlOfflineExistingHistoryFlowTest {
    private static final String ID = "rc_tunnel_chatgpt_id";
    private static final String KEY = "rc_tunnel_chatgpt_key";
    private static final String CONNECTOR = "rc_tunnel_cloudflare_token";
    private static final String CHATGPT = "rc_tunnel_chatgpt";
    private static final String CLOUDFLARE = "rc_tunnel_cloudflare";
    private static final String REQUESTS = "rc_settings_agent_requests";
    private static final String OVERLAY = "rc_settings_agent_overlays";
    private static final String ADDRESS = "rc_browser_address_hint";
    private static final String DRAFT_ID = "tunnel_control_qa_offline";
    private static final String DRAFT_KEY = "control-qa-offline-not-a-credential";
    private static final String DRAFT_CONNECTOR = "control-qa-offline-not-a-connector";
    // Deliberately rejected by the HTTPS-only address parser; no network request is intended.
    private static final String REJECTED_ADDRESS = "http://control-qa.invalid/offline";

    @Test public void providerDraftsRequestsIntegrationsAndBrowserTabsPreserveExistingHistory() {
        try (ControlUiDriver ui = new ControlUiDriver()) {
            ui.launch();
            ui.home();
            ui.click("rc_open_browser");
            ui.expectEditor(ADDRESS, "");
            ui.expectBrowserTabs(1, false);
            String history = ui.existingExampleHistory();
            ui.phase("offline_existing_history_fixture_verified");
            ui.back();
            ui.home();
            ui.settings();
            ui.expectSelected(CHATGPT, true);
            ui.expectSelected(CLOUDFLARE, false);
            ui.expectEditor(ID, "");
            ui.expectEditor(KEY, "");
            ui.expectEditorHidden(CONNECTOR);

            ui.edit(ID, DRAFT_ID);
            ui.edit(KEY, DRAFT_KEY);
            ui.click(CLOUDFLARE);
            ui.expectSelected(CLOUDFLARE, true);
            ui.expectSelected(CHATGPT, false);
            ui.expectEditorHidden(ID);
            ui.expectEditorHidden(KEY);
            ui.expectEditor(CONNECTOR, "");
            ui.edit(CONNECTOR, DRAFT_CONNECTOR);
            ui.click(CHATGPT);
            ui.expectEditor(ID, DRAFT_ID);
            ui.expectEditor(KEY, DRAFT_KEY);
            ui.expectEditorHidden(CONNECTOR);
            ui.expectEnabled("rc_settings_apply", true);
            ui.click("rc_settings_undo");
            ui.expectEditor(ID, "");
            ui.expectEditor(KEY, "");
            ui.expectSelected(CHATGPT, true);
            ui.expectEnabled("rc_settings_apply", false);
            // Undo must also clear the hidden provider's draft, not just the visible editors.
            ui.click(CLOUDFLARE);
            ui.expectEditor(CONNECTOR, "");
            ui.expectEnabled("rc_settings_apply", true);
            ui.click("rc_settings_undo");
            ui.expectSelected(CHATGPT, true);
            ui.expectEditorHidden(CONNECTOR);
            ui.expectEnabled("rc_settings_apply", false);
            ui.phase("offline_existing_history_provider_switch_and_hidden_draft_undo");

            ui.expectSelected("rc_settings_browser_builtin", true);
            ui.expectChecked(REQUESTS, false);
            boolean originalOverlay = ui.checked(OVERLAY);
            ui.expectEnabled(OVERLAY, false);
            ui.setChecked(REQUESTS, true);
            ui.expectEnabled(OVERLAY, true);
            ui.setChecked(OVERLAY, !originalOverlay);
            ui.setChecked(REQUESTS, false);
            ui.expectEnabled(OVERLAY, false);
            ui.expectChecked(OVERLAY, !originalOverlay);
            ui.expectEnabled("rc_settings_apply", true);
            ui.click("rc_settings_undo");
            ui.expectChecked(REQUESTS, false);
            ui.expectChecked(OVERLAY, originalOverlay);
            ui.expectEnabled(OVERLAY, false);
            ui.expectEnabled("rc_settings_apply", false);
            ui.phase("offline_existing_history_request_dependency_and_undo");

            ui.back();
            ui.home();
            ui.click("rc_settings_integrations");
            boolean emptyIntegrations = ui.expectIntegrationDiscovery();
            ui.phase(emptyIntegrations ? "offline_existing_history_integrations_empty" : "offline_existing_history_integrations_opted_out");
            ui.back();
            ui.home();

            ui.click("rc_open_browser");
            blankBrowserWithHistory(ui, history);
            ui.expectBrowserTabs(1, false);
            ui.edit(ADDRESS, REJECTED_ADDRESS);
            ui.submitAddress();
            ui.expectText("rc_browser_invalid_address");
            ui.expectEditor(ADDRESS, REJECTED_ADDRESS);
            ui.expectExistingExampleHistory(history);
            ui.expectBrowserTabs(1, false);
            ui.phase("offline_existing_history_browser_rejected_navigation_preserves_existing_history");

            ui.click("rc_browser_tabs");
            ui.expectBrowserTabs(1, true);
            ui.newBrowserTab();
            blankBrowserWithHistory(ui, history);
            ui.expectBrowserTabs(2, false);
            ui.edit(ADDRESS, "second tab unsubmitted draft");
            ui.click("rc_browser_tabs");
            ui.expectBrowserTabs(2, true);
            ui.closeBlankTab(2);
            ui.expectBrowserTabs(1, true);
            ui.click("rc_browser_back_to_browser");
            ui.expectBrowserTabs(1, false);
            ui.expectEditor(ADDRESS, REJECTED_ADDRESS);
            ui.expectText("rc_browser_invalid_address");
            ui.expectExistingExampleHistory(history);
            ui.phase("offline_existing_history_browser_close_current_restores_previous_draft");

            // The public app Back route leaves the browser; reopening retains the surviving tab.
            ui.back();
            ui.home();
            ui.click("rc_open_browser");
            ui.expectBrowserTabs(1, false);
            ui.expectEditor(ADDRESS, REJECTED_ADDRESS);
            ui.click("rc_browser_tabs");
            ui.expectBrowserTabs(1, true);
            ui.closeBlankTab(1);
            ui.home();
            ui.click("rc_open_browser");
            blankBrowserWithHistory(ui, history);
            ui.expectBrowserTabs(1, false);
            ui.back();
            ui.home();
            ui.phase("offline_existing_history_browser_last_tab_close_returns_home");
            ui.phase("offline_existing_history_batch_completed");
        }
    }

    private static void blankBrowserWithHistory(ControlUiDriver ui, String history) {
        ui.expectEditor(ADDRESS, "");
        ui.expectText("rc_browser_new_tab");
        ui.expectExistingExampleHistory(history);
    }
}
