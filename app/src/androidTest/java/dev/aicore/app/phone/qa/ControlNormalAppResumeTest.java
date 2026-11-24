package dev.aicore.app.phone.qa;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Explicit post-onboarding fixture. Never branches around onboarding or resets QA data. */
@RunWith(AndroidJUnit4.class)
public final class ControlNormalAppResumeTest {
    @Test public void postOnboardingDraftRecreationAndPreferencePersistence() {
        try (ControlUiDriver ui = new ControlUiDriver()) {
            ui.launch();
            ui.home(); // Onboarding must already be complete; otherwise this selection fails.
            ui.settings(); // Requires actual loaded editors and no pending Apply.
            ControlNormalAppFlowTest.empty(ui);
            ui.expectEnabled("rc_settings_apply", false);
            ui.expectChecked("rc_settings_agent_requests", false);
            ui.phase("normal_resume_preconditions_verified");
            ControlNormalAppFlowTest.recreationAndPersistence(ui);
            ui.phase("normal_resume_batch_completed");
        }
    }
}
