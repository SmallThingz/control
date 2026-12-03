package app.smallthingz.injector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test
import smallthingz.ui.R as NativeR
import smallthingz.ui.components.NativeAnchoredMenuRecipe
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeDefaultColorScheme
import smallthingz.ui.components.NativeScreenSpacing
import smallthingz.ui.injector.InjectDesign
import smallthingz.ui.reverb.ReverbDesign

class InjectDesignPaletteContractTest {
    private val sdks = listOf(30, 31, 34)

    @Test fun aliasesKeepTheSharedAppearanceAndSpacingInstances() {
        assertSame(smallthingz.ui.inject.InjectDesign, InjectDesign)
        assertSame(ReverbDesign.appearance, InjectDesign.appearance)
        assertSame(ReverbDesign.headerIconOutline, InjectDesign.headerIconOutline)
        assertSame(ReverbDesign.appearance.floatingWindowRecipe, InjectDesign.floatingWindowRecipe)
        assertSame(NativeScreenSpacing, InjectDesign.spacing)
        assertSame(NativeDefaultColorScheme, InjectDesign.appearance.colorScheme)
    }

    @Test fun bothModesUseTheCompleteSharedPaletteAcrossPlatformResolverBranches() {
        for (sdk in sdks) {
            for (dark in listOf(false, true)) {
                val expected = ReverbDesign.appearance.colorScheme.resolve(dark, sdk, ::resourceColor)
                val actual = InjectDesign.appearance.colorScheme.resolve(dark, sdk, ::resourceColor)
                // Whole-value equality includes the shared surface paint policy.
                assertEquals("SDK $sdk, dark=$dark", expected, actual)
                assertEquals(expected.pageControls, actual.pageControls)
                assertEquals(expected.settingsControls, actual.settingsControls)
                assertEquals(expected.buttonPalette, actual.buttonPalette)
            }
        }
    }

    @Test fun amoledKeepsBlackPagesAndRaisedSurfaceDepth() {
        for (sdk in sdks) {
            val actual = InjectDesign.appearance.colorScheme.resolve(true, sdk, ::resourceColor)
            assertEquals(gray(0), actual.background)
            assertEquals(gray(0), actual.surface)
            assertEquals(gray(0), actual.surfaceDim)
            // The canonical preset raises foreground lightness; AMOLED is not all-black controls.
            assertEquals(gray(5), actual.surfaceContainerLowest)
            assertEquals(gray(12), actual.surfaceContainer)
            assertEquals(gray(17), actual.surfaceContainerHighest)
            assertEquals(gray(38), actual.border)
        }
    }

    @Test fun explicitLightUsesNeutralSurfacesAndMaterialAccentAndContentRoles() {
        for (sdk in sdks) {
            val raw = NativeColorScheme.resolve(false, sdk, ::resourceColor)
            val actual = InjectDesign.appearance.colorScheme.resolve(false, sdk, ::resourceColor)
            // Independent token expectations: alias equality alone cannot detect a shared role error.
            assertEquals(gray(246), actual.background)
            assertEquals(gray(246), actual.surface)
            assertEquals(gray(246), actual.surfaceDim)
            assertNotEquals(gray(0), actual.background)
            assertEquals(gray(252), actual.surfaceVariant)
            assertEquals(gray(252), actual.surfaceContainerLow)
            assertEquals(gray(252), actual.surfaceContainer)
            assertEquals(gray(252), actual.surfaceContainerHigh)
            assertEquals(gray(252), actual.surfaceContainerHighest)
            assertEquals(gray(246), actual.pageControls.surface)
            assertEquals(gray(252), actual.pageControls.raised)
            assertEquals(gray(252), actual.settingsControls.surface)
            assertEquals(gray(255), actual.surfaceBright)
            assertEquals(gray(255), actual.surfaceContainerLowest)
            assertEquals(gray(255), NativeAnchoredMenuRecipe.Default.surfaceColor(actual))
            assertEquals(raw.primary, actual.primary)
            assertEquals(raw.onPrimary, actual.onPrimary)
            assertEquals(raw.onSurface, actual.onSurface)
            assertEquals(raw.onSurfaceVariant, actual.onSurfaceVariant)
            assertEquals(raw.border, actual.border)
        }
    }

    @Test fun resolvingAgainReadsCurrentDynamicColorsInBothModes() {
        for (sdk in listOf(31, 34)) {
            for (dark in listOf(false, true)) {
                val first = InjectDesign.appearance.colorScheme.resolve(dark, sdk, ::resourceColor)
                val changedReader: (Int) -> Int = { resourceColor(it) xor 0x00ffffff }
                val second = InjectDesign.appearance.colorScheme.resolve(dark, sdk, changedReader)
                assertNotEquals("SDK $sdk, dark=$dark", first.primary, second.primary)
                assertEquals(
                    ReverbDesign.appearance.colorScheme.resolve(dark, sdk, changedReader),
                    second,
                )
                if (dark) assertEquals(gray(0), second.background)
            }
        }
    }

    private fun gray(level: Int): Int = 0xff000000.toInt() or (level * 0x010101)

    private fun resourceColor(id: Int): Int = when (id) {
        NativeR.color.native_default_light_background -> gray(246)
        NativeR.color.native_default_light_foreground -> gray(252)
        NativeR.color.native_default_light_popup -> gray(255)
        else -> 0xff000000.toInt() or ((id * 0x45d9f3b) and 0x00ffffff)
    }
}
