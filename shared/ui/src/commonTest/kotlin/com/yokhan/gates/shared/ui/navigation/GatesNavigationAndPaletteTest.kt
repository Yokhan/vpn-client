package com.yokhan.gates.shared.ui.navigation

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.yokhan.gates.shared.ui.access.GatesAccessUiLabels
import com.yokhan.gates.shared.ui.design.YokhanAccent
import com.yokhan.gates.shared.ui.design.YokhanLayout
import com.yokhan.gates.shared.ui.design.YokhanLightAccent
import com.yokhan.gates.shared.ui.design.YokhanLightPalette
import com.yokhan.gates.shared.ui.design.YokhanRadius
import com.yokhan.gates.shared.ui.design.YokhanSpacePalette
import com.yokhan.gates.shared.ui.design.toWin32ColorRef
import com.yokhan.gates.shared.ui.design.yokhanPalette
import com.yokhan.gates.shared.ui.diagnostics.GatesIncidentHistoryLabels
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class GatesNavigationAndPaletteTest {
    @Test
    fun lightPaletteUsesLogikSurfaceAndAccentWhileSpaceKeepsGatesIdentity() {
        val light = yokhanPalette(spaceActive = false)
        assertEquals(YokhanLightPalette, light)
        assertEquals(Color(0xFFF5F6F6), light.background)
        assertEquals(Color(0xFFFFFFFF), light.surface)
        assertEquals(Color(0xFFE9E9E5), light.surfaceRaised)
        assertEquals(Color(0xFFC6CAC7), light.border)
        assertEquals(Color(0xFFF26316), YokhanAccent)
        assertEquals(Color(0xFFC64500), YokhanLightAccent)
        assertEquals(YokhanLightAccent, light.accent)
        assertEquals(Color(0xFF595F62), light.tertiary)

        val space = yokhanPalette(spaceActive = true)
        assertEquals(YokhanSpacePalette, space)
        assertEquals(Color(0xFF0A0A18), space.background)
        assertNotEquals(light.accent, space.accent)
    }

    @Test
    fun lightPaletteMeetsWcagAaContrastThresholds() {
        val light = YokhanLightPalette
        assertTrue(
            wcagContrastRatio(light.accent, light.onAccent) >= 4.5,
            "Light accent vs onAccent must meet WCAG AA (>= 4.5:1)",
        )
        assertTrue(
            wcagContrastRatio(light.accent, light.background) >= 4.5,
            "Light accent vs background must meet WCAG AA (>= 4.5:1)",
        )
        assertTrue(
            wcagContrastRatio(light.tertiary, light.background) >= 4.5,
            "Light tertiary vs background must meet WCAG AA (>= 4.5:1)",
        )
        assertTrue(
            wcagContrastRatio(light.secondary, light.background) >= 4.5,
            "Light secondary vs background must meet WCAG AA (>= 4.5:1)",
        )
        assertTrue(
            wcagContrastRatio(light.primary, light.background) >= 4.5,
            "Light primary vs background must meet WCAG AA (>= 4.5:1)",
        )
        assertTrue(
            wcagContrastRatio(light.success, light.background) >= 4.5,
            "Light success vs background must meet WCAG AA (>= 4.5:1)",
        )
        assertTrue(
            wcagContrastRatio(light.danger, light.background) >= 4.5,
            "Light danger vs background must meet WCAG AA (>= 4.5:1)",
        )
    }

    @Test
    fun logikGeometryAndReadableWidthTokensMatchSpec() {
        assertEquals(12.dp, YokhanRadius.Panel)
        assertEquals(12.dp, YokhanRadius.Control)
        assertEquals(12.dp, YokhanRadius.Card)
        assertEquals(24.dp, YokhanRadius.NavRail)
        assertEquals(672.dp, YokhanLayout.ReadableMaxWidth)
        assertEquals(840.dp, YokhanLayout.DesktopCompanionBreakpoint)
        assertEquals(1120.dp, YokhanLayout.DesktopTotalMaxWidth)
    }

    @Test
    fun win32ColorRefConvertsPaletteColorsAccurately() {
        assertEquals(0x00180A0A, YokhanSpacePalette.background.toWin32ColorRef())
        assertEquals(0x00F6F6F5, YokhanLightPalette.background.toWin32ColorRef())
    }

    @Test
    fun uiLabelsHaveNonBlankDefaultsForRussianScreens() {
        val access = GatesAccessUiLabels.Russian
        val history = GatesIncidentHistoryLabels.Russian
        assertEquals("Подписка", access.manualTitle)
        assertEquals("Показать", access.showSecret)
        assertEquals("Скрыть", access.hideSecret)
        assertEquals("Показать ещё", history.showMore)
    }

    private fun wcagContrastRatio(first: Color, second: Color): Double {
        val l1 = relativeLuminance(first)
        val l2 = relativeLuminance(second)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun linearize(channel: Float): Double {
            val c = channel.toDouble()
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)
    }
}
