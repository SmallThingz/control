package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneBrowserPreferencesTest {
    @Test fun disablingBuiltInBlocksBrowserActionsAndLegacyCdpButAllowsInstalledCdp() {
        val selection = PhoneBrowserSelection("com.android.chrome", revision = "saved")
        assertFalse(selection.builtInAvailable)
        assertFalse(selection.allowsAction("browser_open", routesToInstalledBrowser = false))
        assertFalse(selection.allowsAction("browser_snapshot", routesToInstalledBrowser = false))
        assertFalse(selection.allowsAction("cdp_snapshot", routesToInstalledBrowser = false))
        assertTrue(selection.allowsAction("cdp_snapshot", routesToInstalledBrowser = true))
        assertTrue(selection.allowsAction("execution_status", routesToInstalledBrowser = false))
    }

    @Test fun disablePreferenceAppliesOnlyWhenChromiumIsSelected() {
        val builtIn = PhoneBrowserSelection("", revision = "saved")
        assertTrue(builtIn.preferences.disableBuiltIn)
        assertFalse(builtIn.preferences.usesChromium)
        assertTrue(builtIn.builtInAvailable)
        assertTrue(builtIn.allowsAction("browser_open", routesToInstalledBrowser = false))
        assertTrue(builtIn.copy(packageName = "com.android.chrome", disableBuiltIn = false).builtInAvailable)
    }

    @Test fun chromiumDraftCanAwaitPackageChoiceAndDiscardToSavedBrowser() {
        val saved = PhoneBrowserPreferences()
        val draft = SettingsBrowserDraft()
        assertTrue(draft.select(saved.copy(packageName = null), saved))
        assertTrue(draft.displayed(saved).usesChromium)
        assertTrue(draft.displayed(saved).disableBuiltIn)
        draft.discard()
        assertFalse(draft.displayed(saved).usesChromium)
        assertFalse(draft.isDirty)
    }
    @Test fun selectedPackageSurvivesTemporaryBuiltInModeAndActivityRecreation() {
        val saved = PhoneBrowserPreferences()
        val draft = SettingsBrowserDraft()
        val picked = saved.copy(packageName = "org.chromium.chrome")
        draft.select(picked, saved)
        draft.select(saved, saved)
        assertFalse(draft.isDirty)

        val recreated = SettingsBrowserDraft()
        recreated.restore(draft.retain(), saved)
        assertEquals(picked.packageName, recreated.packageForChromium(saved) { null })
        recreated.discard()
        assertEquals("com.android.chrome", recreated.packageForChromium(saved) { "com.android.chrome" })
    }

}
