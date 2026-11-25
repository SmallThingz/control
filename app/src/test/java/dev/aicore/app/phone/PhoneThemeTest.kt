package dev.aicore.app.phone

import android.content.res.Configuration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import smallthingz.ui.components.NativeThemeMode

class PhoneThemeTest {
    @Test fun explicitDarkWinsOverADayContext() {
        assertTrue(PhoneTheme.isDark(NativeThemeMode.DARK,
            Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_NO))
    }

    @Test fun explicitLightWinsOverANightContext() {
        assertFalse(PhoneTheme.isDark(NativeThemeMode.LIGHT,
            Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES))
    }

    @Test fun systemTracksNightChangesWithoutConfusingTheUiType() {
        for (type in listOf(Configuration.UI_MODE_TYPE_NORMAL, Configuration.UI_MODE_TYPE_CAR,
            Configuration.UI_MODE_TYPE_DESK)) {
            assertFalse(PhoneTheme.isDark(NativeThemeMode.SYSTEM, type or Configuration.UI_MODE_NIGHT_NO))
            assertTrue(PhoneTheme.isDark(NativeThemeMode.SYSTEM, type or Configuration.UI_MODE_NIGHT_YES))
            assertFalse(PhoneTheme.isDark(NativeThemeMode.SYSTEM, type or Configuration.UI_MODE_NIGHT_NO))
        }
    }

    @Test fun anUndefinedSystemModeDoesNotOverrideAnExplicitChoice() {
        assertFalse(PhoneTheme.isDark(NativeThemeMode.SYSTEM, Configuration.UI_MODE_NIGHT_UNDEFINED))
        assertFalse(PhoneTheme.isDark(NativeThemeMode.LIGHT, Configuration.UI_MODE_NIGHT_UNDEFINED))
        assertTrue(PhoneTheme.isDark(NativeThemeMode.DARK, Configuration.UI_MODE_NIGHT_UNDEFINED))
    }
}
