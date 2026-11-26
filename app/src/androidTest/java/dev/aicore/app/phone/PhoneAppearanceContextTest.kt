package dev.aicore.app.phone

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import smallthingz.ui.components.NativeThemeMode

/** Resource tests only: no Activity launch, device input, settings writes or global uiMode change. */
class PhoneAppearanceContextTest {
    private fun host(night: Int): Context {
        val app = ApplicationProvider.getApplicationContext<Context>()
        return app.createConfigurationContext(Configuration(app.resources.configuration).apply {
            uiMode = Configuration.UI_MODE_TYPE_CAR or night
        })
    }

    private fun night(context: Context) = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

    @Test fun darkPreviewThenSystemResolvesTheUnmodifiedHostRatherThanThePreview() {
        val host = host(Configuration.UI_MODE_NIGHT_NO)
        val original = Configuration(host.resources.configuration)
        val persisted = PhoneTheme.mode(host)
        val window = PhoneAppearance(host, NativeThemeMode.SYSTEM)
        val style = PhoneStyle(window)
        val day = style.colors

        assertTrue(window.select(NativeThemeMode.DARK))
        style.refreshAppearance()
        assertTrue(style.dark)
        assertEquals(Configuration.UI_MODE_NIGHT_YES, night(window))
        assertEquals(NativeThemeMode.DARK, PhoneTheme.windowMode(window))
        assertEquals(Configuration.UI_MODE_TYPE_CAR,
            window.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK)
        assertNotEquals(day, style.colors)

        assertTrue(window.select(NativeThemeMode.SYSTEM))
        style.refreshAppearance()
        assertFalse(style.dark)
        assertEquals(Configuration.UI_MODE_NIGHT_NO, night(window))
        assertEquals(day, style.colors)
        assertEquals(original, host.resources.configuration)
        assertEquals(persisted, PhoneTheme.mode(host))
    }

    @Test fun lightPreviewAndUndoKeepTheBaselineAndUnrelatedDrafts() {
        val host = host(Configuration.UI_MODE_NIGHT_YES)
        val window = PhoneAppearance(host, NativeThemeMode.DARK)
        val theme = SettingsThemeDraft<NativeThemeMode>()
        val integration = SettingsIntegrationDraft().apply { edit("fixture", false, true) }
        val draftBefore = integration.retain()

        assertTrue(theme.select(NativeThemeMode.LIGHT, NativeThemeMode.DARK))
        window.select(theme.displayed(NativeThemeMode.DARK))
        assertEquals(Configuration.UI_MODE_NIGHT_NO, night(window))
        assertTrue(theme.isDirty)
        assertEquals(NativeThemeMode.LIGHT, theme.selected)
        assertEquals(draftBefore, integration.retain())

        theme.discard()
        window.select(theme.displayed(NativeThemeMode.DARK))
        assertFalse(theme.isDirty)
        assertEquals(Configuration.UI_MODE_NIGHT_YES, night(window))
        assertEquals(draftBefore, integration.retain())
    }

    @Test fun sameEffectivePaletteStillChangesWindowModeAndRepeatedSelectionIsIdempotent() {
        val window = PhoneAppearance(host(Configuration.UI_MODE_NIGHT_NO), NativeThemeMode.LIGHT)
        val style = PhoneStyle(window)
        val colors = style.colors
        assertTrue(window.select(NativeThemeMode.SYSTEM))
        style.refreshAppearance()
        assertEquals(colors, style.colors)
        assertEquals(NativeThemeMode.SYSTEM, PhoneTheme.windowMode(window))
        assertFalse(window.select(NativeThemeMode.SYSTEM))
    }
}
