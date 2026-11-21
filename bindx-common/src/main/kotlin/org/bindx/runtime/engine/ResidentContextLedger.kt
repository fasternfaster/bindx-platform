package org.bindx.runtime.engine

import org.json.JSONObject

/**
 * One native `llama_context` resident on the active weight set (`GAP-IPC-03`).
 *
 * Measured at context creation from llama.cpp's memory breakdown so multi-context residency
 * decisions price real KV cache and compute buffers alongside declared `nThreads`.
 */
data class ResidentContextEntry(
    val role: String,
    val nCtx: Int,
    val nThreads: Int,
    val kvBytes: Long,
    val computeBytes: Long = 0L,
) {
    val totalBytes: Long get() = kvBytes + computeBytes
}

/** Snapshot of resident native llama contexts and worker RSS reported across AIDL. */
data class ResidentContextSnapshot(
    val modelBytes: Long = 0L,
    val contexts: List<ResidentContextEntry> = emptyList(),
    val vmRssKb: Long = 0L,
    val vmHwmKb: Long = 0L,
) {
    val totalKvBytes: Long get() = contexts.sumOf { it.kvBytes.coerceAtLeast(0L) }
    val totalComputeBytes: Long get() = contexts.sumOf { it.computeBytes.coerceAtLeast(0L) }
    val totalContextBytes: Long get() = contexts.sumOf { it.totalBytes.coerceAtLeast(0L) }
    val auxiliaryContextBytes: Long
        get() = contexts.filter { it.role in AUXILIARY_ROLES }.sumOf { it.totalBytes.coerceAtLeast(0L) }
    val auxiliaryRoles: List<String>
        get() = contexts.map { it.role }.filter { it in AUXILIARY_ROLES }
    val totalThreads: Int get() = contexts.sumOf { it.nThreads.coerceAtLeast(0) }

    fun hasRole(role: String): Boolean = contexts.any { it.role.equals(role, ignoreCase = true) }

    companion object {
        val EMPTY = ResidentContextSnapshot()
        private val AUXILIARY_ROLES = setOf("speech_out", "live_asr")

        /** Parses worker `residentContextsJson`; returns [EMPTY] on null, blank, or malformed input. */
        fun fromJson(raw: String?): ResidentContextSnapshot {
            if (raw.isNullOrBlank()) return EMPTY
            return runCatching {
                val root = JSONObject(raw)
                val modelBytes = root.optLong("modelBytes", 0L).coerceAtLeast(0L)
                val vmRssKb = root.optLong("vmRssKb", 0L).coerceAtLeast(0L)
                val vmHwmKb = root.optLong("vmHwmKb", 0L).coerceAtLeast(0L)
                val arr = root.optJSONArray("contexts")
                val entries = buildList {
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val role = obj.optString("role").trim()
                            if (role.isBlank()) continue
                            add(
                                ResidentContextEntry(
                                    role = role,
                                    nCtx = obj.optInt("nCtx", 0).coerceAtLeast(0),
                                    nThreads = obj.optInt("nThreads", 0).coerceAtLeast(0),
                                    kvBytes = obj.optLong("kvBytes", 0L).coerceAtLeast(0L),
                                    computeBytes = obj.optLong("computeBytes", 0L).coerceAtLeast(0L),
                                ),
                            )
                        }
                    }
                }
                ResidentContextSnapshot(
                    modelBytes = modelBytes,
                    contexts = entries,
                    vmRssKb = vmRssKb,
                    vmHwmKb = vmHwmKb,
                )
            }.getOrDefault(EMPTY)
        }
    }
}

/** Decision returned by [ContextAdmissionPlanner.planAuxiliaryAdmission]. */
sealed class StreamAdmission {
    abstract val reason: String

    data class Admit(override val reason: String) : StreamAdmission()

    data class SkipPreload(override val reason: String) : StreamAdmission()

    data class Refuse(override val reason: String) : StreamAdmission()
}
