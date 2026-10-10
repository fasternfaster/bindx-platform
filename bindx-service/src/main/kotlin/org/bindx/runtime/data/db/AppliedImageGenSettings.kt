package org.bindx.runtime.data.db

import org.json.JSONObject

/**
 * Applied (resolved) diffusion settings persisted on [InferenceAuditLog.appliedParamsJson]
 * for Inspector Level 3 disclosure (`SPOKE-03.8`).
 *
 * Values are what Hub actually ran after App→Hub / Important! resolution — not the raw ask.
 */
data class AppliedImageGenSettings(
    val steps: Int,
    val cfgScale: Float,
    val seed: Long,
    val negativePrompt: String?,
    val inspectAllSteps: Boolean,
    /** Effective sample size (QNN/SD path is fixed 512×512 today). */
    val width: Int = 512,
    val height: Int = 512,
    val seedRandom: Boolean = false,
) {
    fun toJson(): String = JSONObject()
        .apply {
            put("kind", KIND_IMAGE)
            put("steps", steps)
            put("cfgScale", cfgScale.toDouble())
            put("seed", seed)
            if (seedRandom) put("seedRandom", true)
            if (negativePrompt.isNullOrBlank()) {
                put("negativePrompt", JSONObject.NULL)
            } else {
                put("negativePrompt", negativePrompt)
            }
            put("inspectAllSteps", inspectAllSteps)
            put("width", width)
            put("height", height)
        }.toString()

    /** Human-readable lines for Inspector Level 3 Turn Audit. */
    fun toDisplayLines(): List<String> = buildList {
        add("Steps: $steps")
        add("CFG scale: ${formatCfg(cfgScale)}")
        add(if (seedRandom) "Seed: $seed (rand)" else "Seed: $seed")
        add(
            "Negative prompt: " +
                (negativePrompt?.takeIf { it.isNotBlank() } ?: "(none)"),
        )
        add("Inspect all steps: $inspectAllSteps")
        add("Size: $width × $height")
    }

    companion object {
        const val KIND_IMAGE = "image"

        fun fromJson(json: String?): AppliedImageGenSettings? {
            if (json.isNullOrBlank()) return null
            return try {
                val o = JSONObject(json)
                val kind = o.optString("kind", "")
                if (kind.isNotEmpty() && kind != KIND_IMAGE) return null
                if (!o.has("steps") && !o.has("cfgScale") && !o.has("seed")) return null
                val neg =
                    when {
                        !o.has("negativePrompt") || o.isNull("negativePrompt") -> null
                        else -> o.optString("negativePrompt", "").ifBlank { null }
                    }
                AppliedImageGenSettings(
                    steps = o.optInt("steps", 0),
                    cfgScale = o.optDouble("cfgScale", 0.0).toFloat(),
                    seed = o.optLong("seed", 0L),
                    negativePrompt = neg,
                    inspectAllSteps = o.optBoolean("inspectAllSteps", false),
                    width = o.optInt("width", 512),
                    height = o.optInt("height", 512),
                    seedRandom = o.optBoolean("seedRandom", false),
                )
            } catch (_: Exception) {
                null
            }
        }

        private fun formatCfg(cfg: Float): String = if (cfg == cfg.toLong().toFloat()) {
            cfg.toLong().toString()
        } else {
            String.format(java.util.Locale.US, "%.2f", cfg).trimEnd('0').trimEnd('.')
        }
    }
}
