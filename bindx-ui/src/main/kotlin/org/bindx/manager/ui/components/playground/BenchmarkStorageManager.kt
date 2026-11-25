package org.bindx.manager.ui.components.playground

import org.bindx.client.ui.playground.ImagePlaygroundDefaults

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Saved Named Benchmark Configuration & Snapshot.
 */
data class SavedBenchmarkConfig(
    val name: String,
    val settings: BenchmarkSettings = BenchmarkSettings(),
    val prompts: List<String> = emptyList(),
    val expectedAnswers: List<String> = emptyList(),
    val candidateKeys: List<String> = emptyList(),
    val savedResults: List<SavedCandidateResultData> = emptyList(),
    val images: List<BenchmarkImage> = emptyList(),
    val task: String = BenchmarkTask.TEXT.name,
    val clips: List<BenchmarkClip> = emptyList(),
    /** Entries not ticked to run (Run Selected); everything else, including new entries, is ticked. */
    val untickedKeys: List<String> = emptyList(),
    /** Latest suite, including cooldown between models. Empty for a save from before thermal graphs were stored. */
    val recentThermal: List<BenchmarkThermalPoint> = emptyList(),
    /** SoC at the start of [recentThermal]. 0 when that run was not stored. */
    val recentThermalBaseline: Float = 0f,
) {
    fun toJson(): JSONObject {
        val obj = JSONObject()
        obj.put("name", name)
        obj.put("maxTokens", settings.maxTokens)
        obj.put("temperature", settings.temperature.toDouble())
        obj.put("thoughtTier", settings.thoughtTier)
        obj.put("topK", settings.topK)
        obj.put("topP", settings.topP.toDouble())
        obj.put("sttMaxTokens", settings.sttMaxTokens)
        obj.put("sttThoughtTier", settings.sttThoughtTier)
        obj.put("ttsMaxTokens", settings.ttsMaxTokens)
        obj.put("runMode", settings.runMode.name)
        obj.put("enableThermalCooldown", settings.enableThermalCooldown)
        obj.put("cooldownTargetCelsius", settings.cooldownTargetCelsius.toDouble())
        obj.put("enableAutomatedEval", settings.enableAutomatedEval)
        obj.put("ttsNorm", settings.ttsNorm.toJson())
        obj.put("imageStepsAuto", settings.imageStepsAuto)
        obj.put("imageSteps", settings.imageSteps)
        obj.put("imageCfg", settings.imageCfg.toDouble())
        obj.put("imageSeed", settings.imageSeed)
        obj.put("imageNegative", settings.imageNegative)

        val promptsArr = JSONArray()
        prompts.forEach { promptsArr.put(it) }
        obj.put("prompts", promptsArr)

        val answersArr = JSONArray()
        expectedAnswers.forEach { answersArr.put(it) }
        obj.put("expectedAnswers", answersArr)

        val candsArr = JSONArray()
        candidateKeys.forEach { candsArr.put(it) }
        obj.put("candidateKeys", candsArr)

        val resArr = JSONArray()
        savedResults.forEach { resArr.put(it.toJson()) }
        obj.put("savedResults", resArr)
        obj.put("images", BenchmarkVisionInputs.toJson(images))
        obj.put("task", task)
        obj.put("clips", BenchmarkSttInputs.toJson(clips))
        obj.put("untickedKeys", JSONArray(untickedKeys))
        if (recentThermal.isNotEmpty()) {
            obj.put("recentThermal", BenchmarkThermalSeries.toJsonArray(recentThermal))
            obj.put("recentThermalBaseline", recentThermalBaseline.toDouble())
        }

        return obj
    }

    companion object {
        fun fromJson(obj: JSONObject): SavedBenchmarkConfig {
            val name = obj.optString("name", "Default Benchmark")
            val settings = BenchmarkSettings(
                maxTokens = obj.optInt("maxTokens", 2048),
                temperature = obj.optDouble("temperature", 0.0).toFloat(),
                thoughtTier = obj.optString("thoughtTier", "MEDIUM"),
                topK = obj.optInt("topK", BenchmarkSampling.TOP_K).coerceIn(BenchmarkSampling.TOP_K_MIN, BenchmarkSampling.TOP_K_MAX),
                topP = obj.optDouble("topP", BenchmarkSampling.TOP_P.toDouble()).toFloat().coerceIn(0f, 1f),
                sttMaxTokens = obj.optInt("sttMaxTokens", 512),
                sttThoughtTier = "NONE",
                ttsMaxTokens = obj.optInt("ttsMaxTokens", 2048),
                runMode = obj.optString("runMode", BenchmarkRunMode.COLD_LOAD.name).let { mode ->
                    BenchmarkRunMode.entries.firstOrNull { it.name == mode }
                        ?: throw IllegalArgumentException("'$name': unknown run mode '$mode'")
                },
                enableThermalCooldown = obj.optBoolean("enableThermalCooldown", true),
                cooldownTargetCelsius = obj.optDouble("cooldownTargetCelsius", 36.0).toFloat(),
                enableAutomatedEval = obj.optBoolean("enableAutomatedEval", true),
                ttsNorm = BenchmarkTtsNorm.fromJson(obj.optJSONObject("ttsNorm")),
                imageStepsAuto = obj.optBoolean("imageStepsAuto", true),
                imageSteps = ImagePlaygroundDefaults.coerceSteps(obj.optInt("imageSteps", BenchmarkImageRun.DEFAULT_STEPS)),
                imageCfg = ImagePlaygroundDefaults.coerceCfg(obj.optDouble("imageCfg", BenchmarkImageRun.DEFAULT_CFG.toDouble()).toFloat()),
                imageSeed = obj.optLong("imageSeed", BenchmarkImageRun.DEFAULT_SEED),
                imageNegative = obj.optString("imageNegative", ""),
            )

            val prompts = mutableListOf<String>()
            val promptsArr = obj.optJSONArray("prompts")
            if (promptsArr != null) {
                for (i in 0 until promptsArr.length()) {
                    prompts.add(promptsArr.getString(i))
                }
            }

            val expectedAnswers = mutableListOf<String>()
            val answersArr = obj.optJSONArray("expectedAnswers")
            if (answersArr != null) {
                for (i in 0 until answersArr.length()) {
                    expectedAnswers.add(answersArr.getString(i))
                }
            }

            val cands = mutableListOf<String>()
            val candsArr = obj.optJSONArray("candidateKeys")
            if (candsArr != null) {
                for (i in 0 until candsArr.length()) {
                    cands.add(candsArr.getString(i))
                }
            }

            val savedResults = mutableListOf<SavedCandidateResultData>()
            val resArr = obj.optJSONArray("savedResults")
            if (resArr != null) {
                for (i in 0 until resArr.length()) {
                    val rObj = resArr.optJSONObject(i) ?: continue
                    savedResults.add(SavedCandidateResultData.fromJson(rObj))
                }
            }

            return SavedBenchmarkConfig(
                name = name,
                settings = settings,
                prompts = prompts,
                expectedAnswers = expectedAnswers,
                candidateKeys = cands,
                savedResults = savedResults,
                images = BenchmarkVisionInputs.fromJson(obj.optJSONArray("images")),
                task = BenchmarkTask.fromName(obj.optString("task", BenchmarkTask.TEXT.name)).name,
                clips = BenchmarkSttInputs.fromJson(obj.optJSONArray("clips")),
                untickedKeys = obj.optJSONArray("untickedKeys")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(),
                recentThermal = BenchmarkThermalSeries.fromJsonArray(obj.optJSONArray("recentThermal")),
                recentThermalBaseline = obj.optDouble("recentThermalBaseline", 0.0).toFloat(),
            )
        }
    }
}

/** Lightweight serializable candidate result. */
data class SavedCandidateResultData(
    val candidateKey: String,
    val displayLabel: String,
    val modelFormat: String = "",
    val modality: String = "",
    val task: String = BenchmarkTask.TEXT.name,
    val turns: List<TurnResult> = emptyList(),
    val totalTokens: Int = 0,
    val totalDurationMs: Long = 0L,
    val startTempCelsius: Float = 0.0f,
    val endTempCelsius: Float = 0.0f,
    val isFinished: Boolean = true,
    val errorMessage: String? = null,
    /** Why the last run skipped this entry (e.g. not installed); null when it ran. */
    val skippedReason: String? = null,
    /** This model's run only. Cooldown between models is on the benchmark's recent thermal series. */
    val thermalPoints: List<BenchmarkThermalPoint> = emptyList(),
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("candidateKey", candidateKey)
        o.put("displayLabel", displayLabel)
        o.put("modelFormat", modelFormat)
        o.put("modality", modality)
        o.put("task", task)
        val arr = JSONArray()
        turns.forEach { arr.put(it.toJson()) }
        o.put("turns", arr)
        o.put("totalTokens", totalTokens)
        o.put("totalDurationMs", totalDurationMs)
        o.put("startTempCelsius", startTempCelsius.toDouble())
        o.put("endTempCelsius", endTempCelsius.toDouble())
        o.put("isFinished", isFinished)
        errorMessage?.let { o.put("errorMessage", it) }
        skippedReason?.let { o.put("skippedReason", it) }
        if (thermalPoints.isNotEmpty()) o.put("thermal", BenchmarkThermalSeries.toJsonArray(thermalPoints))
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): SavedCandidateResultData {
            val turns = mutableListOf<TurnResult>()
            val tArr = o.optJSONArray("turns")
            if (tArr != null) {
                for (i in 0 until tArr.length()) {
                    val tObj = tArr.optJSONObject(i) ?: continue
                    turns.add(TurnResult.fromJson(tObj))
                }
            }
            return SavedCandidateResultData(
                candidateKey = o.optString("candidateKey", ""),
                displayLabel = o.optString("displayLabel", ""),
                modelFormat = o.optString("modelFormat", ""),
                modality = o.optString("modality", ""),
                task = BenchmarkTask.fromName(o.optString("task", BenchmarkTask.TEXT.name)).name,
                turns = turns,
                totalTokens = o.optInt("totalTokens", 0),
                totalDurationMs = o.optLong("totalDurationMs", 0L),
                startTempCelsius = o.optDouble("startTempCelsius", 0.0).toFloat(),
                endTempCelsius = o.optDouble("endTempCelsius", 0.0).toFloat(),
                isFinished = o.optBoolean("isFinished", true),
                errorMessage = if (o.has("errorMessage")) o.optString("errorMessage") else null,
                skippedReason = if (o.has("skippedReason")) o.optString("skippedReason") else null,
                thermalPoints = BenchmarkThermalSeries.fromJsonArray(o.optJSONArray("thermal")),
            )
        }
    }
}

/**
 * Preset sample benchmarks with pre-filled reasoning & logic evaluation prompts.
 */
val SAMPLE_BENCHMARKS = listOf(
    SavedBenchmarkConfig(
        name = "Bakery Arithmetic",
        settings = BenchmarkSettings(temperature = 0.0f),
        prompts = listOf(
            "A bakery starts the morning with 48 croissants and 32 muffins. \n" +
                "By noon, they sell 3/4 of the croissants and 18 muffins. \n" +
                "At 1:00 PM, they bake 20 fresh croissants. \n" +
                "At 2:00 PM, a customer buys half of the remaining croissants and 4 muffins. \n" +
                "How many total baked goods (croissants + muffins) remain?\n" +
                "Show your step-by-step arithmetic, then write 'Final Answer: [number]'.",
        ),
        expectedAnswers = listOf("26"),
        candidateKeys = emptyList(),
    ),
    SavedBenchmarkConfig(
        name = "Syllogism Logic",
        settings = BenchmarkSettings(temperature = 0.0f),
        prompts = listOf(
            "Assume the following premises are true, regardless of real-world facts:\n" +
                "1. All fish can fly.\n" +
                "2. Trout are a type of fish.\n" +
                "3. Anything that can fly can write computer software.\n\n" +
                "Question: Can trout write computer software?\n" +
                "Answer strictly with 'Yes' or 'No', followed by a one-sentence justification based solely on the provided premises.",
        ),
        expectedAnswers = listOf("Yes"),
        candidateKeys = emptyList(),
    ),
)
object BenchmarkStorageManager {
    private const val PREFS_NAME = "bindx_benchmarks_store"
    private const val KEY_SAVED_LIST = "saved_benchmark_configs"
    private const val KEY_LAST_ACTIVE_NAME = "last_active_benchmark_name"
    private const val KEY_LAST_ACTIVE_TASK = "last_active_benchmark_task"
    private const val KEY_UNREADABLE_BACKUP = "saved_benchmark_configs_unreadable"

    fun getLastActiveBenchmarkName(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_LAST_ACTIVE_NAME, null)
    }

    /** Last-used task; null for saves from before it was stored (or an unknown value). */
    fun getLastActiveTask(context: Context): BenchmarkTask? {
        val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_LAST_ACTIVE_TASK, null)
        return BenchmarkTask.entries.firstOrNull { it.name == stored }
    }

    /** The (name, task) slot reopened on the next app start. */
    fun setLastActive(context: Context, name: String, task: BenchmarkTask) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_ACTIVE_NAME, name)
            .putString(KEY_LAST_ACTIVE_TASK, task.name)
            .apply()
    }

    fun loadAllMergedBenchmarks(context: Context): List<SavedBenchmarkConfig> {
        val userSaved = loadAllBenchmarks(context)
        return BenchmarkTaskScope.withPresets(userSaved, SAMPLE_BENCHMARKS)
    }

    /**
     * The stored list split into readable configs and the entries that failed to load.
     * A failed entry is reported in [errors] and kept as-is in [unreadable] so a later save never drops it.
     */
    class Stored(
        val configs: List<SavedBenchmarkConfig>,
        val unreadable: List<JSONObject>,
        val errors: List<String>,
        val corrupt: Boolean = false,
    )

    internal fun parse(raw: String?): Stored {
        if (raw == null) return Stored(emptyList(), emptyList(), emptyList())
        val arr = try {
            JSONArray(raw)
        } catch (e: org.json.JSONException) {
            return Stored(emptyList(), emptyList(), listOf("Saved list unreadable (kept as a backup): ${e.message}"), corrupt = true)
        }
        val configs = mutableListOf<SavedBenchmarkConfig>()
        val unreadable = mutableListOf<JSONObject>()
        val errors = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            try {
                // One slot per (name, task); a mixed older save is split by task.
                configs.addAll(BenchmarkTaskScope.split(SavedBenchmarkConfig.fromJson(item)))
            } catch (e: Exception) {
                unreadable.add(item)
                errors.add(e.message ?: e.javaClass.simpleName)
            }
        }
        return Stored(configs, unreadable, errors)
    }

    private fun stored(context: Context): Stored {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SAVED_LIST, null)
        val s = parse(raw)
        // A corrupt list is copied aside before the next save replaces it.
        if (s.corrupt && !prefs.contains(KEY_UNREADABLE_BACKUP)) prefs.edit().putString(KEY_UNREADABLE_BACKUP, raw).apply()
        return s
    }

    fun loadAllBenchmarks(context: Context): List<SavedBenchmarkConfig> = stored(context).configs

    /** Why saved benchmarks failed to load; empty when all loaded. */
    fun loadErrors(context: Context): List<String> = stored(context).errors

    /** Saves [config] into its own (name, task) slot; the same name's other tasks are kept. */
    fun saveBenchmark(context: Context, config: SavedBenchmarkConfig) {
        val s = stored(context)
        write(context, BenchmarkTaskScope.upsert(s.configs, config), s.unreadable)
    }

    fun deleteBenchmark(context: Context, name: String, task: BenchmarkTask) {
        val s = stored(context)
        write(context, BenchmarkTaskScope.remove(s.configs, name, task), s.unreadable)
    }

    private fun write(context: Context, configs: List<SavedBenchmarkConfig>, unreadable: List<JSONObject>) {
        val arr = JSONArray()
        configs.forEach { arr.put(it.toJson()) }
        unreadable.forEach { arr.put(it) }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SAVED_LIST, arr.toString())
            .apply()
    }
}
