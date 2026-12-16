package org.bindx.chat.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import org.bindx.chat.ui.auroraPaletteFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatThemeTest {
    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = fg.luminance().toDouble()
        val l2 = bg.luminance().toDouble()
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    @Test
    fun allElevenPresetsAreDefinedWithExactIdsAndColors() {
        assertEquals(27, ChatThemes.all.size)
        assertEquals(27, ChatThemes.all.map { it.id }.distinct().size)
        assertEquals(11, ChatThemes.all.count { it.isDark })
        assertEquals(16, ChatThemes.all.count { !it.isDark })

        assertEquals(Color(0xFFC5D8EC), ChatThemes.Daybreak.topColor)
        assertEquals(Color(0xFFECEEF1), ChatThemes.Daybreak.bottomColor)
        assertEquals(Color(0xFFF7EBD6), ChatThemes.Daybreak.glowColor)
        assertNull(ChatThemes.Daybreak.midColor)
        assertFalse(ChatThemes.Daybreak.isDark)

        assertEquals(Color(0xFFA9B9DF), ChatThemes.Studio.topColor)
        assertEquals(Color(0xFFF1ECE1), ChatThemes.Studio.midColor)
        assertEquals(Color(0xFFE6CE8E), ChatThemes.Studio.bottomColor)
        assertEquals(Color(0xFFF7F2E6), ChatThemes.Studio.glowColor)
        assertFalse(ChatThemes.Studio.isDark)

        assertEquals(9, ChatThemes.all.count { it.midColor != null })

        assertEquals(Color(0xFF0E1118), ChatThemes.Abyss.topColor)
        assertEquals(Color(0xFF525866), ChatThemes.Abyss.bottomColor)
        assertEquals(Color(0xFF2A3344), ChatThemes.Abyss.glowColor)
        assertTrue(ChatThemes.Abyss.isDark)

        val addedIds = listOf(
            "linen", "seafoam", "rosewater", "terracotta", "glacier",
            "pine", "nebula", "ember", "trench", "plum",
            "solstice", "borealis", "twilight", "horizon", "meadow", "citrine",
        )
        for (id in addedIds) {
            assertNotNull("Expected theme $id to be registered", ChatThemes.byId(id))
        }

        val firstLightIndex = ChatThemes.all.indexOfFirst { !it.isDark }
        assertTrue(firstLightIndex > 0)
        assertTrue(ChatThemes.all.subList(0, firstLightIndex).all { it.isDark })
        assertTrue(ChatThemes.all.subList(firstLightIndex, ChatThemes.all.size).none { it.isDark })
    }

    @Test
    fun systemDefaultsAndResolutionMatchSpec() {
        assertEquals(ChatThemes.Abyss, ChatThemes.defaultForSystem(isSystemDark = true))
        assertEquals(ChatThemes.Daybreak, ChatThemes.defaultForSystem(isSystemDark = false))

        assertEquals(ChatThemes.Wisteria, ChatThemes.resolve("wisteria", isSystemDark = true))
        assertEquals(ChatThemes.Mahogany, ChatThemes.resolve("mahogany", isSystemDark = false))
        assertEquals(ChatThemes.Abyss, ChatThemes.resolve(null, isSystemDark = true))
        assertEquals(ChatThemes.Daybreak, ChatThemes.resolve("unknown_id", isSystemDark = false))
        assertNotNull(ChatThemes.byId("studio"))
        assertNull(ChatThemes.byId("nonexistent"))
    }

    @Test
    fun shuffleAlwaysSelectsDifferentTheme() {
        val rng = Random(42)
        for (theme in ChatThemes.all) {
            repeat(10) {
                val next = ChatThemes.shuffle(theme, rng)
                assertNotEquals("Shuffle from ${theme.id} must pick a different theme", theme.id, next.id)
            }
        }
    }

    @Test
    fun auroraPaletteProvidesThreeStopsForEveryTheme() {
        for (theme in ChatThemes.all) {
            val stops = auroraPaletteFor(theme)
            assertEquals("Expected 3 aurora stops for ${theme.id}", 3, stops.size)
        }
    }

    @Test
    fun adaptivePolarityMeetsWcagAaContrastOnAllThemeSurfaces() {
        for (theme in ChatThemes.all) {
            val spoke = if (theme.isDark) DarkSpokeColors else LightSpokeColors
            val surfaces = listOfNotNull(theme.topColor, theme.midColor, theme.bottomColor)
            for (bg in surfaces) {
                val ratio = contrastRatio(spoke.textPrimary, bg)
                assertTrue(
                    "Expected WCAG AA (>= 4.5) for ${theme.id} primary text, got $ratio",
                    ratio >= 4.5,
                )
            }
            val cardRatio = contrastRatio(spoke.textPrimary, spoke.surfaceCardElevated)
            assertTrue(
                "Expected WCAG AA (>= 4.5) on elevated card for ${theme.id}, got $cardRatio",
                cardRatio >= 4.5,
            )
            val bubbleRatio = contrastRatio(spoke.userBubbleText, spoke.userBubble)
            assertTrue(
                "Expected WCAG AA (>= 4.5) on user bubble for ${theme.id}, got $bubbleRatio",
                bubbleRatio >= 4.5,
            )
        }
    }
}
