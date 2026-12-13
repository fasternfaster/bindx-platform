package org.bindx.manager.ui.components.playground

import org.bindx.manager.ui.model.PlaygroundModel

/**
 * Per-entry tuning override for Single-Model Tuning Sweeps in the Benchmark tab (`ENG-13.7`).
 * Null fields leave the model's Hub-saved setting or benchmark-wide default unchanged.
 */
data class BenchmarkTuningProfile(
    val contextLength: Int? = null,
    val threadCount: Int? = null,
    val thoughtTier: String? = null,
    val moeCacheMib: Int? = null,
    val tfFastMode: Boolean? = null,
    val tfExpBits: Int? = null,
    val tfMtpEnabled: Boolean? = null,
    val tfPrefillChunk: Int? = null,
) {
    val isDefault: Boolean
        get() = contextLength == null &&
            threadCount == null &&
            thoughtTier == null &&
            moeCacheMib == null &&
            tfFastMode == null &&
            tfExpBits == null &&
            tfMtpEnabled == null &&
            tfPrefillChunk == null

    fun encodeKey(): String {
        val parts = mutableListOf<String>()
        tfFastMode?.let { parts += "q4=${if (it) 1 else 0}" }
        tfExpBits?.let { parts += "eb=$it" }
        moeCacheMib?.let { parts += "mb=$it" }
        tfMtpEnabled?.let { parts += "mtp=${if (it) 1 else 0}" }
        tfPrefillChunk?.let { parts += "ck=$it" }
        contextLength?.let { parts += "ctx=$it" }
        threadCount?.let { parts += "th=$it" }
        thoughtTier?.let { parts += "tk=$it" }
        return parts.joinToString(",")
    }

    fun shortLabel(): String {
        if (isDefault) return "Default"
        val parts = mutableListOf<String>()
        tfFastMode?.let { parts += if (it) "Fast 4b" else "Exact 8b" }
        tfExpBits?.let { parts += "${it}b exp" }
        moeCacheMib?.let { mb ->
            parts += if (mb >= 1024 && mb % 512 == 0) {
                val g = mb / 1024.0
                if (g == g.toInt().toDouble()) "${g.toInt()}G" else "${g}G"
            } else {
                "${mb}M"
            }
        }
        tfMtpEnabled?.let { if (!it) parts += "MTP Off" }
        tfPrefillChunk?.let { if (it > 0) parts += "C$it" }
        contextLength?.let { ctx ->
            parts += if (ctx >= 1024 && ctx % 1024 == 0) "${ctx / 1024}K" else "${ctx}"
        }
        threadCount?.let { parts += "${it}T" }
        thoughtTier?.let { parts += "Think ${it.replaceFirstChar(Char::uppercase)}" }
        return parts.joinToString(" · ").ifBlank { "Default" }
    }
}

object BenchmarkTuningSweep {
    const val KEY_SEP = "|tune="

    fun splitKey(key: String): Pair<String, BenchmarkTuningProfile?> {
        val at = key.indexOf(KEY_SEP)
        if (at < 0) return key to null
        val raw = key.substring(at + KEY_SEP.length)
        return key.substring(0, at) to decodeKey(raw)
    }

    fun decodeKey(raw: String): BenchmarkTuningProfile? {
        if (raw.isBlank()) return null
        var ctx: Int? = null
        var th: Int? = null
        var tk: String? = null
        var mb: Int? = null
        var q4: Boolean? = null
        var eb: Int? = null
        var mtp: Boolean? = null
        var ck: Int? = null
        for (item in raw.split(',')) {
            val eq = item.indexOf('=')
            if (eq <= 0) continue
            val k = item.substring(0, eq)
            val v = item.substring(eq + 1)
            when (k) {
                "q4" -> q4 = v != "0"
                "eb" -> eb = v.toIntOrNull()?.coerceIn(2, 4)
                "mb" -> mb = v.toIntOrNull()?.takeIf { it > 0 }
                "mtp" -> mtp = v != "0"
                "ck" -> ck = v.toIntOrNull()?.coerceIn(0, 512)
                "ctx" -> ctx = v.toIntOrNull()?.takeIf { it > 0 }
                "th" -> th = v.toIntOrNull()?.takeIf { it > 0 }
                "tk" -> tk = v.takeIf { it.isNotBlank() }
            }
        }
        val profile = BenchmarkTuningProfile(
            contextLength = ctx,
            threadCount = th,
            thoughtTier = tk,
            moeCacheMib = mb,
            tfFastMode = q4,
            tfExpBits = eb,
            tfMtpEnabled = mtp,
            tfPrefillChunk = ck,
        )
        return if (profile.isDefault) null else profile
    }

    fun isTensorFold(model: PlaygroundModel): Boolean =
        model.format.equals("TensorFold", ignoreCase = true) ||
            model.id.startsWith("tf-", ignoreCase = true)

    fun supportsTuning(model: PlaygroundModel, task: BenchmarkTask): Boolean =
        task == BenchmarkTask.TEXT && !model.isCloud

    fun presetsFor(model: PlaygroundModel): List<Pair<String, BenchmarkTuningProfile>> =
        if (isTensorFold(model)) {
            listOf(
                "Balanced (Fast 4b · 2G · C64)" to BenchmarkTuningProfile(
                    tfFastMode = true,
                    tfExpBits = 4,
                    moeCacheMib = 2048,
                    tfMtpEnabled = true,
                    tfPrefillChunk = 64,
                ),
                "Fast 2-bit (Experimental · 2G · C64)" to BenchmarkTuningProfile(
                    tfFastMode = true,
                    tfExpBits = 2,
                    moeCacheMib = 2048,
                    tfMtpEnabled = true,
                    tfPrefillChunk = 64,
                ),
                "Exact (8b · 1.5G · C64)" to BenchmarkTuningProfile(
                    tfFastMode = false,
                    tfExpBits = 4,
                    moeCacheMib = 1536,
                    tfMtpEnabled = true,
                    tfPrefillChunk = 64,
                ),
                "MTP Off (Fast 4b · 2G)" to BenchmarkTuningProfile(
                    tfFastMode = true,
                    tfExpBits = 4,
                    moeCacheMib = 2048,
                    tfMtpEnabled = false,
                    tfPrefillChunk = 0,
                ),
            )
        } else {
            listOf(
                "2K ctx · Think Off" to BenchmarkTuningProfile(contextLength = 2048, thoughtTier = "off"),
                "4K ctx · Think Off" to BenchmarkTuningProfile(contextLength = 4096, thoughtTier = "off"),
                "4K ctx · Think High" to BenchmarkTuningProfile(contextLength = 4096, thoughtTier = "high"),
                "8K ctx · 6 Threads" to BenchmarkTuningProfile(contextLength = 8192, threadCount = 6),
            )
        }
}
