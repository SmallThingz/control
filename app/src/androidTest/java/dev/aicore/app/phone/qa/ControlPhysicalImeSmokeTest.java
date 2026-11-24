package dev.aicore.app.phone.qa;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Actual Settings editor + existing IME. Binding/visibility only, never composition/action proof. */
@RunWith(AndroidJUnit4.class)
public final class ControlPhysicalImeSmokeTest {
    @Test public void actualEmptySettingsEditorBindsExistingImeOnPhysicalDisplay() {
        if (!(InstrumentationRegistry.getInstrumentation() instanceof ControlPhysicalRunner))
            throw new AssertionError("The exact physical QA runner is required");
        ControlPhysicalRunner runner = (ControlPhysicalRunner) InstrumentationRegistry.getInstrumentation();
        try (ControlPhysicalUi ui = new ControlPhysicalUi(runner)) {
            ui.launchAndOpenSettings();
            ui.showImeAndVerifyBinding();
        }
    }
}
