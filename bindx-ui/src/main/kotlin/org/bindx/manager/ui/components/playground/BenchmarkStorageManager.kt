package org.bindx.manager.ui.components.playground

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
) {
    fun toJson(): JSONObject {
        val obj = JSONObject()
        obj.put("name", name)
        obj.put("maxTokens", settings.maxTokens)
        obj.put("temperature", settings.temperature.toDouble())
        obj.put("thoughtTier", settings.thoughtTier)
        obj.put("runMode", settings.runMode.name)
        obj.put("enableThermalCooldown", settings.enableThermalCooldown)
        obj.put("cooldownTargetCelsius", settings.cooldownTargetCelsius.toDouble())
        obj.put("enableAutomatedEval", settings.enableAutomatedEval)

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

        return obj
    }

    companion object {
        fun fromJson(obj: JSONObject): SavedBenchmarkConfig {
            val name = obj.optString("name", "Default Benchmark")
            val settings = BenchmarkSettings(
                maxTokens = obj.optInt("maxTokens", 2048),
                temperature = obj.optDouble("temperature", 0.0).toFloat(),
                thoughtTier = obj.optString("thoughtTier", "MEDIUM"),
                runMode = obj.optString("runMode", BenchmarkRunMode.COLD_LOAD.name).let { mode ->
                    BenchmarkRunMode.entries.firstOrNull { it.name == mode }
                        ?: throw IllegalArgumentException("'$name': unknown run mode '$mode'")
                },
                enableThermalCooldown = obj.optBoolean("enableThermalCooldown", true),
                cooldownTargetCelsius = obj.optDouble("cooldownTargetCelsius", 36.0).toFloat(),
                enableAutomatedEval = obj.optBoolean("enableAutomatedEval", true),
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
            )
        }
    }
}

/** Lightweight serializable turn result. */
data class SavedTurnResultData(
    val prompt: String,
    val expectedAnswer: String = "",
    val response: String,
    val thinkingText: String? = null,
    val ttftMs: Long = 0L,
    val tokPerSec: Double = 0.0,
    val promptTokens: Int = 0,
    val prefillMs: Long = 0L,
    val prefillTokPerSec: Double = 0.0,
    val tokens: Int = 0,
    val thoughtTokens: Int = 0,
    val durationMs: Long = 0L,
    val evalPassed: Boolean? = null,
    val audioDurationMs: Long = 0L,
    val realTimeFactor: Double = 0.0,
    val audioPath: String? = null,
    val wordErrorRate: Double? = null,
    val peakRssKb: Long = 0L,
    val backend: String = "",
    val error: String? = null,
    val maxThermalStatus: Int? = null,
    val minThermalHeadroom: Float? = null,
    val tpsDropRatio: Double? = null,
    val peakTokPerSec: Double? = null,
    /** Absent in saves from before generation-only RTF: those turns show RTF n/a. */
    val generationMs: Long = 0L,
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("prompt", prompt)
        o.put("expectedAnswer", expectedAnswer)
        o.put("response", response)
        thinkingText?.let { o.put("thinkingText", it) }
        o.put("ttftMs", ttftMs)
        o.put("tokPerSec", tokPerSec)
        o.put("promptTokens", promptTokens)
        o.put("prefillMs", prefillMs)
        o.put("prefillTokPerSec", prefillTokPerSec)
        o.put("tokens", tokens)
        o.put("thoughtTokens", thoughtTokens)
        o.put("durationMs", durationMs)
        evalPassed?.let { o.put("evalPassed", it) }
        if (audioDurationMs > 0L) o.put("audioDurationMs", audioDurationMs)
        if (realTimeFactor > 0.0) o.put("realTimeFactor", realTimeFactor)
        audioPath?.let { o.put("audioPath", it) }
        wordErrorRate?.let { o.put("wordErrorRate", it) }
        if (peakRssKb > 0L) o.put("peakRssKb", peakRssKb)
        if (backend.isNotEmpty()) o.put("backend", backend)
        error?.let { o.put("error", it) }
        maxThermalStatus?.let { o.put("maxThermalStatus", it) }
        minThermalHeadroom?.takeIf { it.isFinite() }?.let { o.put("minThermalHeadroom", it.toDouble()) }
        tpsDropRatio?.takeIf { it.isFinite() }?.let { o.put("tpsDropRatio", it) }
        peakTokPerSec?.takeIf { it.isFinite() }?.let { o.put("peakTokPerSec", it) }
        if (generationMs > 0L) o.put("generationMs", generationMs)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): SavedTurnResultData = SavedTurnResultData(
            prompt = o.optString("prompt", ""),
            expectedAnswer = o.optString("expectedAnswer", ""),
            response = o.optString("response", ""),
            thinkingText = if (o.has("thinkingText")) o.optString("thinkingText") else null,
            ttftMs = o.optLong("ttftMs", 0L),
            tokPerSec = o.optDouble("tokPerSec", 0.0),
            promptTokens = o.optInt("promptTokens", 0),
            prefillMs = o.optLong("prefillMs", 0L),
            prefillTokPerSec = o.optDouble("prefillTokPerSec", 0.0),
            tokens = o.optInt("tokens", 0),
            thoughtTokens = o.optInt("thoughtTokens", 0),
            durationMs = o.optLong("durationMs", 0L),
            evalPassed = if (o.has("evalPassed")) o.optBoolean("evalPassed") else null,
            audioDurationMs = o.optLong("audioDurationMs", 0L),
            realTimeFactor = o.optDouble("realTimeFactor", 0.0),
            audioPath = if (o.has("audioPath")) o.optString("audioPath") else null,
            wordErrorRate = if (o.has("wordErrorRate")) o.optDouble("wordErrorRate") else null,
            peakRssKb = o.optLong("peakRssKb", 0L),
            backend = o.optString("backend", ""),
            error = if (o.has("error")) o.optString("error") else null,
            // Absent in older saves: unknown, not "not throttled".
            maxThermalStatus = if (o.has("maxThermalStatus")) o.getInt("maxThermalStatus") else null,
            minThermalHeadroom = if (o.has("minThermalHeadroom")) o.getDouble("minThermalHeadroom").toFloat() else null,
            tpsDropRatio = if (o.has("tpsDropRatio")) o.getDouble("tpsDropRatio") else null,
            peakTokPerSec = if (o.has("peakTokPerSec")) o.getDouble("peakTokPerSec") else null,
            generationMs = o.optLong("generationMs", 0L),
        )
    }
}

/** Lightweight serializable candidate result. */
data class SavedCandidateResultData(
    val candidateKey: String,
    val displayLabel: String,
    val modelFormat: String = "",
    val modality: String = "",
    val task: String = BenchmarkTask.TEXT.name,
    val turns: List<SavedTurnResultData> = emptyList(),
    val totalTokens: Int = 0,
    val totalDurationMs: Long = 0L,
    val startTempCelsius: Float = 0.0f,
    val endTempCelsius: Float = 0.0f,
    val isFinished: Boolean = true,
    val errorMessage: String? = null,
    /** Why the last run skipped this entry (e.g. not installed); null when it ran. */
    val skippedReason: String? = null,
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
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): SavedCandidateResultData {
            val turns = mutableListOf<SavedTurnResultData>()
            val tArr = o.optJSONArray("turns")
            if (tArr != null) {
                for (i in 0 until tArr.length()) {
                    val tObj = tArr.optJSONObject(i) ?: continue
                    turns.add(SavedTurnResultData.fromJson(tObj))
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
                "Show your step-by-step arithmetic, then write 'Final Answer: [number]'."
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
                "Answer strictly with 'Yes' or 'No', followed by a one-sentence justification based solely on the provided premises."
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
