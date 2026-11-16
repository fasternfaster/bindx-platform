package org.bindx.chat.tools

import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Device clock. One result covers the date, the time, and the time zone. */
internal object ClockTool {
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")

    fun run(now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault())): String {
        val zone = now.zone.id
        return "Date: ${now.toLocalDate()}. Time: ${now.toLocalTime().withNano(0).format(timeFormat)}. Time zone: $zone."
    }
}
