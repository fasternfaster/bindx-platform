package org.bindx.runtime.ui.models

import org.junit.Assert.assertEquals
import org.junit.Test

class ThinkingBudgetTest {
    @Test
    fun thirtyTwoKUsesTheFraction() {
        val context = 32_768
        assertEquals(1_638, ThinkingBudget.thinkingTokens(ThinkingTier.LOW, context))
        assertEquals(1_638, ThinkingBudget.answerReserve(ThinkingTier.LOW, context))
        assertEquals(4_096, ThinkingBudget.thinkingTokens(ThinkingTier.MEDIUM, context))
        assertEquals(2_457, ThinkingBudget.answerReserve(ThinkingTier.MEDIUM, context))
        assertEquals(8_192, ThinkingBudget.thinkingTokens(ThinkingTier.HIGH, context))
        assertEquals(4_096, ThinkingBudget.answerReserve(ThinkingTier.HIGH, context))
    }

    @Test
    fun oneHundredTwentyEightKHitsTheHardCaps() {
        val context = 131_072
        assertEquals(2_048, ThinkingBudget.thinkingTokens(ThinkingTier.LOW, context))
        assertEquals(4_096, ThinkingBudget.answerReserve(ThinkingTier.LOW, context))
        assertEquals(8_192, ThinkingBudget.thinkingTokens(ThinkingTier.MEDIUM, context))
        assertEquals(8_192, ThinkingBudget.answerReserve(ThinkingTier.MEDIUM, context))
        assertEquals(16_384, ThinkingBudget.thinkingTokens(ThinkingTier.HIGH, context))
        assertEquals(16_384, ThinkingBudget.answerReserve(ThinkingTier.HIGH, context))
    }

    @Test
    fun twoHundredFiftySixKStaysOnTheSameCaps() {
        val context = 262_144
        assertEquals(2_048, ThinkingBudget.thinkingTokens(ThinkingTier.LOW, context))
        assertEquals(8_192, ThinkingBudget.thinkingTokens(ThinkingTier.MEDIUM, context))
        assertEquals(16_384, ThinkingBudget.thinkingTokens(ThinkingTier.HIGH, context))
        assertEquals(13_107, ThinkingBudget.headroom(context))
    }

    @Test
    fun headroomIsFivePercentAndAtLeastOneThousand() {
        assertEquals(1_000, ThinkingBudget.headroom(8_192))
        assertEquals(1_638, ThinkingBudget.headroom(32_768))
        assertEquals(6_553, ThinkingBudget.headroom(131_072))
    }

    @Test
    fun promptAnswerAndHeadroomShrinkTheBudget() {
        val context = 131_072
        val prompt = 100_000
        val room = context - prompt - 16_384 - 6_553
        assertEquals(room, ThinkingBudget.effective(ThinkingTier.HIGH, context, prompt))
        assertEquals(0, ThinkingBudget.effective(ThinkingTier.HIGH, context, context))
        assertEquals(0, ThinkingBudget.effective(ThinkingTier.OFF, context, 0))
    }

    @Test
    fun customStopsAtTheRoomLeftInTheWindow() {
        assertEquals(100, ThinkingBudget.effective(ThinkingTier.CUSTOM, 32_768, 0, 100))
        val context = 8_192
        val reserve = ThinkingBudget.contextReserve(ThinkingTier.CUSTOM, context)
        val room = context - reserve
        assertEquals(room, ThinkingBudget.effective(ThinkingTier.CUSTOM, context, 0, 100_000))
    }

    @Test
    fun customSliderStepsBy512AndTypedValuesStayExact() {
        assertEquals(6_168, ThinkingBudget.thinkingCustomRoom(8_192))
        assertEquals(6_144, ThinkingBudget.thinkingSliderMax(8_192))
        assertEquals(1_536, ThinkingBudget.snapThinkingSlider(1_638, 8_192))
        assertEquals(1_536, ThinkingBudget.thinkingSliderDown(1_638, 8_192))
        assertEquals(2_048, ThinkingBudget.thinkingSliderUp(1_638, 8_192))
        assertEquals(-1, ThinkingBudget.thinkingSliderDown(0, 8_192))
        assertEquals(0, ThinkingBudget.thinkingSliderUp(-1, 8_192))
        assertEquals(512, ThinkingBudget.thinkingSliderUp(0, 8_192))
        assertEquals(-1, ThinkingBudget.thinkingValueAtIndex(0, 8_192))
        assertEquals(6_144, ThinkingBudget.thinkingValueAtIndex(ThinkingBudget.thinkingSliderLastIndex(8_192), 8_192))
        assertEquals(6_144, ThinkingBudget.thinkingSliderDown(6_168, 8_192))
        assertEquals(6_144, ThinkingBudget.thinkingSliderUp(6_144, 8_192))
        assertEquals(1_638, ThinkingBudget.parseThinkingCustom("1638", 8_192))
        assertEquals(6_168, ThinkingBudget.parseThinkingCustom("100000", 8_192))
        assertEquals(null, ThinkingBudget.parseThinkingCustom("", 8_192))
    }

    @Test
    fun customSliderUsesTheRoomWhenItIsUnder512() {
        assertEquals(344, ThinkingBudget.thinkingCustomRoom(1_536))
        assertEquals(344, ThinkingBudget.thinkingSliderMax(1_536))
        assertEquals(0, ThinkingBudget.snapThinkingSlider(100, 1_536))
        assertEquals(344, ThinkingBudget.snapThinkingSlider(200, 1_536))
        assertEquals(0, ThinkingBudget.thinkingSliderDown(100, 1_536))
        assertEquals(344, ThinkingBudget.thinkingSliderUp(100, 1_536))
        assertEquals(0, ThinkingBudget.thinkingCustomRoom(0))
        assertEquals(0, ThinkingBudget.thinkingSliderMax(0))
    }

    @Test
    fun customUnlimitedIsNotCappedLikeHigh() {
        assertEquals(-1, ThinkingBudget.effective(ThinkingTier.CUSTOM, 262_144, 0, -1))
        assertEquals(-1, ThinkingBudget.effective(ThinkingTier.CUSTOM, 8_192, 100_000, -1))
        assertEquals(0, ThinkingBudget.contextReserve(ThinkingTier.CUSTOM, 262_144, -1))
        assertEquals(16_384, ThinkingBudget.thinkingTokens(ThinkingTier.HIGH, 262_144))
        assertEquals(-1, ThinkingBudget.parseThinkingCustom("-1", 8_192))
        assertEquals(null, ThinkingBudget.parseThinkingCustom("-2", 8_192))
        assertEquals(null, ThinkingBudget.parseThinkingCustom("-", 8_192))
        assertEquals(-1, ThinkingBudget.thinkingSliderDown(-1, 8_192))
        assertEquals(0, ThinkingBudget.thinkingSliderUp(-1, 8_192))
    }
}
