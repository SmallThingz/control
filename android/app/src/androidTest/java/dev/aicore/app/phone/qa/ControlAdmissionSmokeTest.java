package dev.aicore.app.phone.qa;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Fresh app admission only. Does not complete onboarding or mutate settings. */
@RunWith(AndroidJUnit4.class)
public final class ControlAdmissionSmokeTest {
    @Test public void freshAppHasAnAdmittedOnboardingWindow() {
        try (ControlUiDriver ui = new ControlUiDriver()) {
            ui.launch();
            ui.expectEnabled("rc_onboarding_continue", true);
            ui.phase("smoke_onboarding_ready");
        }
    }
}
