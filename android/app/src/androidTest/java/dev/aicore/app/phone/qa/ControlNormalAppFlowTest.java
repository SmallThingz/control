package dev.aicore.app.phone.qa;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

/** One ordered normal-app batch; fresh QA data is a precondition, never silently repaired. */
@RunWith(AndroidJUnit4.class)
public final class ControlNormalAppFlowTest {
    private static final String ID = "rc_tunnel_chatgpt_id";
    private static final String KEY = "rc_tunnel_chatgpt_key";
    private static final String REQUESTS = "rc_settings_agent_requests";
    private static final String OVERLAY = "rc_settings_agent_overlays";
    private static final String DRAFT_ID = "tunnel_control_qa_synthetic";
    private static final String DRAFT_KEY = "control-qa-synthetic-not-a-credential";

    @Test public void onboardingDraftDiscardRecreationAndPreferencePersistence() {
        try (ControlUiDriver ui = new ControlUiDriver()) {
            ui.launch();
            ui.click("rc_onboarding_continue");
            ui.click("rc_onboarding_connection_later");
            ui.home();
            ui.phase("normal_onboarding_completed");

            ui.settings();
            empty(ui);
            draft(ui);
            ui.expectEnabled("rc_settings_apply", true);
            ui.click("rc_settings_undo");
            empty(ui);
            ui.expectEnabled("rc_settings_apply", false);
            ui.phase("normal_undo_restored_baseline");

            draft(ui);
            ui.back();
            ui.discardWarning();
            retained(ui);
            ui.back();
            ui.home();
            ui.settings();
            empty(ui);
            ui.phase("normal_back_discard_restored_baseline");

            recreationAndPersistence(ui);
            ui.phase("normal_batch_completed");
        }
    }

    /** Shared pending checks; callers establish their exact fixture preconditions first. */
    static void recreationAndPersistence(ControlUiDriver ui) {
        draft(ui);
        ui.recreate();
        retained(ui);
        ui.expectEnabled("rc_settings_apply", true);
        ui.click("rc_settings_undo");
        empty(ui);
        ui.expectEnabled("rc_settings_apply", false);
        ui.phase("normal_recreation_retained_draft");

        // This batch neither grants overlay access nor posts requests. Only preferences change.
        ui.expectChecked(REQUESTS, false);
        boolean originalOverlay = ui.checked(OVERLAY);
        ui.setChecked(REQUESTS, true);
        ui.setChecked(OVERLAY, !originalOverlay);
        ui.click("rc_settings_apply");
        ui.home();
        ui.relaunch();
        ui.home(); // Also independently verifies onboarding completion survived a new Activity.
        ui.settings();
        ui.expectChecked(REQUESTS, true);
        ui.expectChecked(OVERLAY, !originalOverlay);
        empty(ui);
        ui.expectEnabled("rc_settings_apply", false);
        ui.phase("normal_preferences_persisted_across_activity_relaunch");

        // Restore only through normal Apply. Never clear files/preferences to conceal a failure.
        ui.setChecked(OVERLAY, originalOverlay);
        ui.setChecked(REQUESTS, false);
        ui.click("rc_settings_apply");
        ui.home();
        ui.relaunch();
        ui.home();
        ui.settings();
        ui.expectChecked(REQUESTS, false);
        ui.expectChecked(OVERLAY, originalOverlay);
        empty(ui);
        ui.expectEnabled("rc_settings_apply", false);
    }

    private static void draft(ControlUiDriver ui) { ui.edit(ID, DRAFT_ID); ui.edit(KEY, DRAFT_KEY); }
    private static void retained(ControlUiDriver ui) { ui.expectEditor(ID, DRAFT_ID); ui.expectEditor(KEY, DRAFT_KEY); }
    static void empty(ControlUiDriver ui) { ui.expectEditor(ID, ""); ui.expectEditor(KEY, ""); }
}
