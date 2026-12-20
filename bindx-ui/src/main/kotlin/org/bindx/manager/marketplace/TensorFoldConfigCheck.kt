package org.bindx.manager.marketplace

import org.json.JSONObject

/**
 * Classifies a Hugging Face `config.json` against the exact architecture and kernel constraints
 * of `libtensorfold_vulkan.so` (`android-0.6`).
 */
internal object TensorFoldConfigCheck {
    private const val GIB = 1024L * 1024L * 1024L
    private const val MIB = 1024L * 1024L

    fun classify(configJson: String, diskBytes: Long): WeightClass {
        if (configJson.isBlank()) return WeightClass(WeightKind.UNKNOWN)
        val obj = runCatching { JSONObject(configJson) }.getOrNull()
            ?: return WeightClass(WeightKind.UNKNOWN)

        val modelType = obj.optString("model_type").trim().lowercase()
        when (modelType) {
            "qwen4_moe" -> return WeightClass(
                kind = WeightKind.TEXT_MODEL,
                architecture = "qwen4_moe",
                ramEstimateBytes = 6L * GIB,
            )

            "minicpm5_moe" -> return WeightClass(
                kind = WeightKind.TEXT_MODEL,
                architecture = "minicpm5_moe",
                ramEstimateBytes = 4L * GIB,
            )

            "inkling2_loop" -> return WeightClass(
                kind = WeightKind.TEXT_MODEL,
                architecture = "inkling2_loop",
                ramEstimateBytes = 4L * GIB,
            )
        }

        val archs = obj.optJSONArray("architectures")
        val firstArch = if (archs != null && archs.length() > 0) archs.optString(0).trim() else ""
        return when {
            firstArch.equals("Qwen4MoeForConditionalGeneration", ignoreCase = true) -> WeightClass(
                kind = WeightKind.TEXT_MODEL,
                architecture = "qwen4_moe",
                ramEstimateBytes = 6L * GIB,
            )

            firstArch.equals("MiniCPM5MoEForCausalLM", ignoreCase = true) -> WeightClass(
                kind = WeightKind.TEXT_MODEL,
                architecture = "minicpm5_moe",
                ramEstimateBytes = 4L * GIB,
            )

            firstArch.equals("Inkling2LoopForConditionalGeneration", ignoreCase = true) -> WeightClass(
                kind = WeightKind.TEXT_MODEL,
                architecture = "inkling2_loop",
                ramEstimateBytes = 4L * GIB,
            )

            firstArch.equals("Lfm3ForCausalLM", ignoreCase = true) -> {
                if (isValidLfm3Dense(obj)) {
                    WeightClass(
                        kind = WeightKind.TEXT_MODEL,
                        architecture = "lfm3",
                        ramEstimateBytes = denseRamEstimate(diskBytes),
                    )
                } else {
                    WeightClass(
                        kind = WeightKind.OTHER,
                        architecture = firstArch,
                        unsupportedArchitecture = true,
                    )
                }
            }

            firstArch.equals("LlamaForCausalLM", ignoreCase = true) -> {
                if (isValidLlamaDense(obj)) {
                    WeightClass(
                        kind = WeightKind.TEXT_MODEL,
                        architecture = "llama",
                        ramEstimateBytes = denseRamEstimate(diskBytes),
                    )
                } else {
                    WeightClass(
                        kind = WeightKind.OTHER,
                        architecture = firstArch,
                        unsupportedArchitecture = true,
                    )
                }
            }

            else -> WeightClass(
                kind = WeightKind.OTHER,
                architecture = firstArch.ifBlank { modelType },
                unsupportedArchitecture = true,
            )
        }
    }

    private fun isValidLfm3Dense(obj: JSONObject): Boolean {
        if (!hasValidDenseDims(obj)) return false
        if (obj.optBoolean("conv_bias", false)) return false
        if (obj.has("conv_L_cache") && !obj.isNull("conv_L_cache")) {
            val convL = obj.optInt("conv_L_cache", -1)
            if (convL !in 2..8) return false
        }
        return true
    }

    private fun isValidLlamaDense(obj: JSONObject): Boolean {
        if (!hasValidDenseDims(obj)) return false
        if (obj.has("rope_scaling") && !obj.isNull("rope_scaling")) return false
        if (obj.optBoolean("attention_bias", false)) return false
        if (obj.optBoolean("mlp_bias", false)) return false
        if (obj.has("hidden_act") && !obj.isNull("hidden_act")) {
            if (obj.optString("hidden_act") != "silu") return false
        }
        return true
    }

    private fun hasValidDenseDims(obj: JSONObject): Boolean {
        val hidden = obj.optInt("hidden_size", 0)
        val heads = obj.optInt("num_attention_heads", 0)
        val inter = obj.optInt("intermediate_size", 0)
        if (hidden <= 0 || heads <= 0 || inter <= 0) return false
        val headDim = if (obj.has("head_dim") && !obj.isNull("head_dim")) {
            obj.optInt("head_dim", 0)
        } else {
            hidden / heads
        }
        return headDim == 128 && hidden % 128 == 0 && inter % 128 == 0
    }

    private fun denseRamEstimate(diskBytes: Long): Long =
        if (diskBytes > 0L) diskBytes / 2L + 512L * MIB else 0L
}
