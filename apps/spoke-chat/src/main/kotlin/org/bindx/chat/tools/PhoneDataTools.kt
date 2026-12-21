package org.bindx.chat.tools

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class ContactRecord(
    val name: String,
    val phones: List<String> = emptyList(),
    val emails: List<String> = emptyList(),
)

internal data class CalendarEventRecord(
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val location: String = "",
    val allDay: Boolean = false,
    val description: String = "",
    val calendarName: String = "",
)

internal interface ContactsProvider {
    fun hasPermission(): Boolean
    fun search(query: String, limit: Int): List<ContactRecord>
}

internal interface CalendarProvider {
    fun hasPermission(): Boolean
    fun queryEvents(startMs: Long, endMs: Long, query: String, limit: Int): List<CalendarEventRecord>
}

internal data class PhoneDataProviders(
    val contacts: ContactsProvider,
    val calendar: CalendarProvider,
)

/**
 * Opt-in, read-only client-side tools for Contacts and Calendar (`SPOKE-25`).
 * Both enforce `ApprovalPolicy.ALWAYS_ASK` on every read.
 */
internal object PhoneDataTools {
    private val DATE_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val DATE_ONLY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    const val MAX_DAYS_RANGE = 365
    const val DEFAULT_QUERY_DAYS_AHEAD = 90
    const val DEFAULT_QUERY_DAYS_BACK = 30
    const val DEFAULT_BROWSE_DAYS_AHEAD = 7
    const val DEFAULT_BROWSE_DAYS_BACK = 1

    fun searchContacts(
        provider: ContactsProvider?,
        arguments: String,
        maxChars: Int = 2400,
    ): ToolRun {
        val query = SpokeToolRunner.stringField(arguments, "query")?.trim().orEmpty()
        if (query.isEmpty()) {
            return ToolRun("Provide a contact name, phone number, or email to search.", error = true)
        }
        if (provider == null || !provider.hasPermission()) {
            return ToolRun(
                "Contacts permission is not granted. Enable Search contacts in Settings -> Tools to grant access.",
                error = true,
            )
        }
        val limit = (SpokeToolRunner.intField(arguments, "limit") ?: 8).coerceIn(1, 20)
        val records = provider.search(query, limit)
        if (records.isEmpty()) {
            return ToolRun("No contacts match \"$query\".", error = false)
        }
        val lines = records.map { c ->
            buildString {
                append(c.name)
                if (c.phones.isNotEmpty()) append(" | phone: ").append(c.phones.joinToString(", "))
                if (c.emails.isNotEmpty()) append(" | email: ").append(c.emails.joinToString(", "))
            }
        }
        return ToolRun(joinBounded(lines, maxChars), error = false)
    }

    fun searchCalendar(
        provider: CalendarProvider?,
        arguments: String,
        nowMs: Long,
        maxChars: Int = 2400,
    ): ToolRun {
        if (provider == null || !provider.hasPermission()) {
            return ToolRun(
                "Calendar permission is not granted. Enable Search calendar in Settings -> Tools to grant access.",
                error = true,
            )
        }
        val query = SpokeToolRunner.stringField(arguments, "query")?.trim().orEmpty()
        val defaultAhead = if (query.isNotBlank()) DEFAULT_QUERY_DAYS_AHEAD else DEFAULT_BROWSE_DAYS_AHEAD
        val defaultBack = if (query.isNotBlank()) DEFAULT_QUERY_DAYS_BACK else DEFAULT_BROWSE_DAYS_BACK
        val daysAhead = (SpokeToolRunner.intField(arguments, "days_ahead") ?: defaultAhead).coerceIn(1, MAX_DAYS_RANGE)
        val daysBack = (SpokeToolRunner.intField(arguments, "days_back") ?: defaultBack).coerceIn(0, MAX_DAYS_RANGE)
        val limit = (SpokeToolRunner.intField(arguments, "limit") ?: 10).coerceIn(1, 25)

        val dayMs = 86_400_000L
        val startMs = nowMs - daysBack * dayMs
        val endMs = nowMs + daysAhead * dayMs
        val zone = ZoneId.systemDefault()
        val events = provider.queryEvents(startMs, endMs, query, limit)
        if (events.isEmpty()) {
            val startDate = Instant.ofEpochMilli(startMs).atZone(zone).format(DATE_ONLY_FMT)
            val endDate = Instant.ofEpochMilli(endMs).atZone(zone).format(DATE_ONLY_FMT)
            val scope = if (query.isBlank()) "between $startDate and $endDate" else "matching \"$query\" between $startDate and $endDate"
            return ToolRun("No calendar events found $scope.", error = false)
        }
        val lines = events.map { ev ->
            val startStr = Instant.ofEpochMilli(ev.startMs).atZone(zone)
                .format(if (ev.allDay) DATE_ONLY_FMT else DATE_TIME_FMT)
            val endStr = Instant.ofEpochMilli(ev.endMs).atZone(zone)
                .format(if (ev.allDay) DATE_ONLY_FMT else DATE_TIME_FMT)
            buildString {
                append("$startStr - $endStr: ${ev.title}")
                if (ev.allDay) append(" (all day)")
                if (ev.location.isNotBlank()) append(" @ ${ev.location}")
                if (ev.calendarName.isNotBlank()) append(" [${ev.calendarName}]")
                val snippet = ev.description.replace(Regex("\\s+"), " ").trim()
                if (snippet.isNotBlank()) {
                    append(" — ").append(if (snippet.length > 100) snippet.take(100) + "…" else snippet)
                }
            }
        }
        return ToolRun(joinBounded(lines, maxChars), error = false)
    }

    private fun joinBounded(lines: List<String>, maxChars: Int): String {
        val sb = StringBuilder()
        for (line in lines) {
            if (sb.isNotEmpty() && sb.length + line.length + 1 > maxChars) break
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(line.take(maxChars))
        }
        return sb.toString()
    }
}

internal object AndroidPhoneDataProviders {
    fun create(context: Context): PhoneDataProviders {
        val appContext = context.applicationContext ?: context
        return PhoneDataProviders(
            contacts = AndroidContactsProvider(appContext),
            calendar = AndroidCalendarProvider(appContext),
        )
    }
}

private class AndroidContactsProvider(private val context: Context) : ContactsProvider {
    override fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    override fun search(query: String, limit: Int): List<ContactRecord> {
        if (!hasPermission()) return emptyList()
        val needle = query.lowercase()
        val results = LinkedHashMap<Long, ContactBuilder>()

        val cursor = context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.Data.CONTACT_ID,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ContactsContract.Data.MIMETYPE,
                ContactsContract.Data.DATA1,
            ),
            "${ContactsContract.Data.MIMETYPE} IN (?, ?)",
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
                ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE,
            ),
            "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} ASC",
        ) ?: return emptyList()

        cursor.use { c ->
            val idCol = c.getColumnIndex(ContactsContract.Data.CONTACT_ID)
            val nameCol = c.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
            val mimeCol = c.getColumnIndex(ContactsContract.Data.MIMETYPE)
            val dataCol = c.getColumnIndex(ContactsContract.Data.DATA1)
            while (c.moveToNext()) {
                val id = if (idCol >= 0) c.getLong(idCol) else continue
                val name = (if (nameCol >= 0) c.getString(nameCol) else null).orEmpty().trim()
                val mime = (if (mimeCol >= 0) c.getString(mimeCol) else null).orEmpty()
                val value = (if (dataCol >= 0) c.getString(dataCol) else null).orEmpty().trim()
                if (name.isEmpty() && value.isEmpty()) continue

                val builder = results.getOrPut(id) { ContactBuilder(name.ifBlank { value }) }
                when (mime) {
                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE ->
                        if (value.isNotEmpty() && value !in builder.phones) builder.phones.add(value)
                    ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE ->
                        if (value.isNotEmpty() && value !in builder.emails) builder.emails.add(value)
                }
            }
        }

        return results.values
            .filter { b ->
                b.name.lowercase().contains(needle) ||
                    b.phones.any { it.lowercase().contains(needle) } ||
                    b.emails.any { it.lowercase().contains(needle) }
            }
            .take(limit)
            .map { ContactRecord(it.name, it.phones, it.emails) }
    }

    private class ContactBuilder(val name: String) {
        val phones = mutableListOf<String>()
        val emails = mutableListOf<String>()
    }
}

private class AndroidCalendarProvider(private val context: Context) : CalendarProvider {
    override fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    override fun queryEvents(
        startMs: Long,
        endMs: Long,
        query: String,
        limit: Int,
    ): List<CalendarEventRecord> {
        if (!hasPermission()) return emptyList()
        val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        android.content.ContentUris.appendId(uriBuilder, startMs)
        android.content.ContentUris.appendId(uriBuilder, endMs)
        val tokens = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = mutableListOf<CalendarEventRecord>()

        val cursor = context.contentResolver.query(
            uriBuilder.build(),
            arrayOf(
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.EVENT_LOCATION,
                CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.DESCRIPTION,
                CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
            ),
            null,
            null,
            "${CalendarContract.Instances.BEGIN} ASC",
        ) ?: return emptyList()

        cursor.use { c ->
            val titleCol = c.getColumnIndex(CalendarContract.Instances.TITLE)
            val beginCol = c.getColumnIndex(CalendarContract.Instances.BEGIN)
            val endCol = c.getColumnIndex(CalendarContract.Instances.END)
            val locCol = c.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
            val allDayCol = c.getColumnIndex(CalendarContract.Instances.ALL_DAY)
            val descCol = c.getColumnIndex(CalendarContract.Instances.DESCRIPTION)
            val calCol = c.getColumnIndex(CalendarContract.Instances.CALENDAR_DISPLAY_NAME)
            while (c.moveToNext() && out.size < limit) {
                val title = (if (titleCol >= 0) c.getString(titleCol) else null).orEmpty().trim()
                val loc = (if (locCol >= 0) c.getString(locCol) else null).orEmpty().trim()
                val desc = (if (descCol >= 0) c.getString(descCol) else null).orEmpty().trim()
                val calName = (if (calCol >= 0) c.getString(calCol) else null).orEmpty().trim()
                if (tokens.isNotEmpty()) {
                    val haystack = "$title\n$loc\n$desc\n$calName".lowercase()
                    if (tokens.any { it !in haystack }) continue
                }
                val begin = if (beginCol >= 0) c.getLong(beginCol) else 0L
                val end = if (endCol >= 0) c.getLong(endCol) else begin
                val allDay = allDayCol >= 0 && c.getInt(allDayCol) == 1
                out.add(
                    CalendarEventRecord(
                        title = title.ifBlank { "(Untitled event)" },
                        startMs = begin,
                        endMs = end,
                        location = loc,
                        allDay = allDay,
                        description = desc,
                        calendarName = calName,
                    ),
                )
            }
        }
        return out
    }
}
