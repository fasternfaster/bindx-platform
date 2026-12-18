package org.bindx.chat.ui.components

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionAgeFormatTest {
    private val zone = ZoneId.of("UTC")

    private fun epochMs(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Long =
        LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun sameDayAndFutureReturnToday() {
        val now = epochMs(2026, 5, 15, 18, 0)
        assertEquals("Today", formatSessionUpdatedAge(epochMs(2026, 5, 15, 0, 5), now, zone))
        assertEquals("Today", formatSessionUpdatedAge(epochMs(2026, 5, 16, 1, 0), now, zone))
    }

    @Test
    fun previousCalendarDayReturnsYesterdayEvenUnder24Hours() {
        val now = epochMs(2026, 5, 15, 8, 0)
        val lateLastNight = epochMs(2026, 5, 14, 23, 30)
        assertEquals("Yesterday", formatSessionUpdatedAge(lateLastNight, now, zone))
    }

    @Test
    fun olderDaysReturnCompactDaysAndYears() {
        val now = epochMs(2026, 5, 15, 12, 0)
        assertEquals("2d", formatSessionUpdatedAge(epochMs(2026, 5, 13, 12, 0), now, zone))
        assertEquals("3d", formatSessionUpdatedAge(epochMs(2026, 5, 12, 12, 0), now, zone))
        assertEquals("14d", formatSessionUpdatedAge(epochMs(2026, 5, 1, 12, 0), now, zone))
        assertEquals("1y", formatSessionUpdatedAge(epochMs(2025, 5, 15, 12, 0), now, zone))
    }

    @Test
    fun nonPositiveTimestampReturnsEmpty() {
        val now = epochMs(2026, 5, 15, 12, 0)
        assertEquals("", formatSessionUpdatedAge(0L, now, zone))
        assertEquals("", formatSessionUpdatedAge(-100L, now, zone))
    }
}
