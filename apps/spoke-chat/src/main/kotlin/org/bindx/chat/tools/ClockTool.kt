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

    /** One line for a device timestamp: local date, time, zone abbreviation, and weekday. */
    fun line(at: ZonedDateTime): String {
        val clock = at.toLocalTime().withNano(0).format(timeFormat)
        val zone = at.format(zoneFormat)
        val day = at.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.US)
        return "Current time: ${at.toLocalDate()} $clock $zone ($day)"
    }

    fun line(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        line(ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zone))

    private fun formatDate(at: ZonedDateTime): String =
        "${at.toLocalDate()} (${at.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.US)})"

    /** Date/timezone line for the system prompt, noting the original date when resuming an older chat. */
    fun dateLine(now: ZonedDateTime, chatStartedAt: ZonedDateTime? = null): String {
        val zone = now.format(zoneFormat)
        return if (chatStartedAt != null && chatStartedAt.toLocalDate() != now.toLocalDate()) {
            "This conversation started on ${formatDate(chatStartedAt)}. Current date: ${formatDate(now)}, $zone."
        } else {
            "Current date: ${formatDate(now)}, $zone."
        }
    }

    fun dateLine(
        nowEpochMs: Long,
        chatStartedEpochMs: Long? = null,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = dateLine(
        now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowEpochMs), zone),
        chatStartedAt = chatStartedEpochMs?.let { ZonedDateTime.ofInstant(Instant.ofEpochMilli(it), zone) },
    )

    /** Appends [dateLine] to [system] with a single newline. Idempotent if already present. */
    fun appendDateToSystem(
        system: String,
        nowEpochMs: Long,
        chatStartedEpochMs: Long? = null,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val trimmed = system.trim()
        if (trimmed.contains("Current date: ")) return trimmed
        val line = dateLine(nowEpochMs, chatStartedEpochMs, zone)
        return if (trimmed.isEmpty()) line else "$trimmed\n$line"
    }
}
