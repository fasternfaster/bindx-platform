package org.bindx.chat.tools

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Device clock. One result covers the date, the time, and the time zone. */
internal object ClockTool {
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val zoneFormat = DateTimeFormatter.ofPattern("zzz", Locale.US)

    fun run(now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault())): String {
        val zone = now.zone.id
        return "Date: ${now.toLocalDate()}. Time: ${now.toLocalTime().withNano(0).format(timeFormat)}. Time zone: $zone."
    }

    /** One line for a user message: local date, time, zone abbreviation, and weekday. */
    fun line(at: ZonedDateTime): String {
        val clock = at.toLocalTime().withNano(0).format(timeFormat)
        val zone = at.format(zoneFormat)
        val day = at.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.US)
        return "Current time: ${at.toLocalDate()} $clock $zone ($day)"
    }

    fun line(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        line(ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zone))

    /** Puts [line] at the end of [text]. The stored chat bubble stays unchanged. */
    fun stamp(text: String, epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val body = text.trim()
        val stamp = line(epochMs, zone)
        return if (body.isEmpty()) stamp else "$body\n$stamp"
    }
}
