package org.bindx.runtime.privacy

import android.content.Context

/**
 * Hub Settings → default consent grant duration for new authorizations.
 *
 * Hours encoding matches [org.bindx.runtime.ui.ConsentActivity] persistGrant:
 * -1 = Always, 0 = Current Session (~15 min), >0 = hours until expiry.
 */
object ConsentPrefs {
    const val PREFS = "bindx_prefs"
    const val KEY_DEFAULT_DURATION_HOURS = "consent_default_duration_hours"

    /** Always (persistent until revoked). */
    const val DEFAULT_DURATION_HOURS = -1

    /** Canonical options offered in Settings + consent sheet. */
    val OPTIONS: List<Int> = listOf(-1, 24, 168, 0)

    fun defaultDurationHours(context: Context): Int {
        val raw =
            context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_DEFAULT_DURATION_HOURS, DEFAULT_DURATION_HOURS)
        return if (raw in OPTIONS || raw > 0) raw else DEFAULT_DURATION_HOURS
    }

    fun setDefaultDurationHours(
        context: Context,
        hours: Int,
    ) {
        context
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_DEFAULT_DURATION_HOURS, hours)
            .apply()
    }

    fun labelFor(hours: Int): String = when (hours) {
        -1 -> "Always"
        0 -> "Current Session"
        24 -> "24 Hours"
        168 -> "7 Days"
        else -> if (hours > 0) "${hours}h" else "Always"
    }

    fun shortLabelFor(hours: Int): String = when (hours) {
        -1 -> "Always"
        0 -> "Session"
        24 -> "24h"
        168 -> "7d"
        else -> if (hours > 0) "${hours}h" else "Always"
    }

    fun descriptionFor(hours: Int): String = when (hours) {
        -1 -> "Trust this application until explicitly revoked in BindX"
        0 -> "Expires when app closes or after 15 minutes"
        24 -> "Valid for today; ideal for ongoing daily use"
        168 -> "Valid for one week, then re-prompt"
        else -> if (hours > 0) "Valid for $hours hours" else "Trust until revoked"
    }
}
