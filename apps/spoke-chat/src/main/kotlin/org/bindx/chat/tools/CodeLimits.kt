package org.bindx.chat.tools

import java.io.File

/** Time, output, and memory caps for one code-sandbox run. */
internal object CodeLimits {
    const val TIMEOUT_MS = 10_000
    const val KILL_MS = 12_000L
    const val OUTPUT_CAP = 12_000
    const val SOURCE_CAP = 12_000
    const val FILE_CAP = 12_000
    const val MAX_FILES = 8
    const val MEMORY_GROWTH_KB = 64 * 1024

    const val EMPTY = "The program finished with no output."
    const val TIMED_OUT = "The program was stopped. It ran too long or used too much memory."
    const val UNAVAILABLE = "The code sandbox is not available."

    fun cap(text: String, limit: Int = OUTPUT_CAP): String {
        val max = ResultCaps.clampText(limit)
        if (text.length <= max) return text
        return text.take(max) + "\n\nCut to $max characters."
    }

    /** Kilobytes from a `/proc/self/status` snapshot, or null when the line is absent. */
    fun rssKb(status: String): Long? {
        val line = status.lineSequence().firstOrNull { it.startsWith("VmRSS:") } ?: return null
        val number = line.substringAfter(':').trim().substringBefore(' ').trim()
        return number.toLongOrNull()
    }

    fun liveRssKb(): Long? =
        runCatching { rssKb(File("/proc/self/status").readText()) }.getOrNull()

    fun shouldStop(elapsedMs: Long, baselineKb: Long?, currentKb: Long?): Boolean {
        if (elapsedMs >= KILL_MS) return true
        if (baselineKb == null || currentKb == null) return false
        return currentKb - baselineKb > MEMORY_GROWTH_KB
    }
}
