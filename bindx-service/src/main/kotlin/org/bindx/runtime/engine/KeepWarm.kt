package org.bindx.runtime.engine

import android.content.ComponentCallbacks2
import android.content.Context

/**
 * One global keep-warm setting (SPRINT_22 Task 14). After the last turn a model stays loaded for
 * [holdMs]; null holds it until memory is needed. Memory pressure ([MemoryPressure]) always wins.
 */
enum class KeepWarm(val prefValue: String, val label: String, val holdMs: Long?) {
    OFF("off", "Off", 0L),
    MINUTES_5("5m", "5 min", 5L * 60_000L),
    MINUTES_30("30m", "30 min", 30L * 60_000L),
    HOUR_1("1h", "1 hour", 60L * 60_000L),
    UNTIL_MEMORY_NEEDED("memory", "Until memory is needed", null),
    ;

    /** The model stays resident (and the daemon foreground) after a turn. */
    val holds: Boolean get() = holdMs != 0L

    val description: String
        get() = when (this) {
            OFF -> "Unload the model as soon as the last request ends. Every new chat pays the load time."
            UNTIL_MEMORY_NEEDED ->
                "Keep the model loaded until Android needs the memory. The next reply starts at once."
            else -> "Keep the model loaded for $label after the last request, unless Android needs the memory first."
        }

    companion object {
        const val PREF = "keep_warm"
        const val PREFS_FILE = "bindx_prefs"
        val DEFAULT = UNTIL_MEMORY_NEEDED

        /** Unknown values fail fast: only BindX writes this preference. */
        fun fromPref(value: String?): KeepWarm {
            if (value == null) return DEFAULT
            return entries.firstOrNull { it.prefValue == value }
                ?: throw IllegalArgumentException("Unknown $PREF value '$value'")
        }

        fun read(context: Context): KeepWarm =
            fromPref(context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE).getString(PREF, null))

        fun write(context: Context, value: KeepWarm) {
            context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE).edit()
                .putString(PREF, value.prefValue)
                .apply()
        }
    }
}

/**
 * Turn count plus a deferred memory-pressure release. A model is never freed mid-turn: pressure
 * during a turn is held until the last turn ends.
 */
class KeepWarmGate {
    private var active = 0
    private var deferred: String? = null

    @Synchronized fun turnStarted(): Int = ++active

    /** The deferred pressure reason to act on now (last turn ended), or null. */
    @Synchronized fun turnFinished(): String? {
        active = maxOf(0, active - 1)
        if (active > 0) return null
        val why = deferred
        deferred = null
        return why
    }

    @Synchronized fun activeTurns(): Int = active

    /** True: release now. False: a turn is running; the release waits for [turnFinished]. */
    @Synchronized fun pressure(reason: String): Boolean {
        if (active == 0) return true
        deferred = reason
        return false
    }
}

/**
 * When a warm model must go. Android 14+ sends only UI_HIDDEN and BACKGROUND to onTrimMemory and a
 * foreground process gets almost none, so the daemon also samples ActivityManager.MemoryInfo.
 */
object MemoryPressure {
    const val CHECK_INTERVAL_MS = 15_000L

    /** Release when Android says memory is low, or free RAM is under 1.5x its low-memory threshold. */
    fun releases(lowMemory: Boolean, availBytes: Long, thresholdBytes: Long): Boolean =
        lowMemory || availBytes < thresholdBytes + thresholdBytes / 2

    /**
     * BACKGROUND and above: this process is cached and is a reclaim candidate. RUNNING_LOW and
     * RUNNING_CRITICAL: older Android warning that the system is short. UI_HIDDEN only means the
     * BindX screen closed, which says nothing about memory.
     */
    @Suppress("DEPRECATION")
    fun releasesOnTrim(level: Int): Boolean =
        level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
}
