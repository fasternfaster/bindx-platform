package org.bindx.chat.viewmodel.coordinators

import android.content.Context
import java.io.File
import org.bindx.chat.ui.components.ModelOption
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists the last known BindX model catalog in app-private storage so Spoke Chat can
 * render the model pill and picker on frame 1 while the daemon connects and refreshes.
 *
 * Cloud rows are hydrated in a "Connectivity check in progress" state so the top bar shows
 * the amber checking indicator until the live prioritized liveness ping returns.
 * Local rows are hydrated with `loadedContextWindow = 0` and non-resident notes until the
 * daemon confirms live residency.
 */
object CatalogCache {
    private const val FILE_NAME = "catalog_cache.json"
    internal const val CLOUD_CHECKING_ERROR = "Connectivity check in progress"
    private const val ON_DEVICE_NOTE = "On-Device • Offline"

    fun load(context: Context): List<ModelOption> {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.isFile) return emptyList()
        return try {
            val raw = file.readText()
            if (raw.isBlank()) return emptyList()
            decode(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun clear(context: Context) {
        try {
            File(context.filesDir, FILE_NAME).delete()
        } catch (_: Exception) {
        }
    }

    fun save(context: Context, models: List<ModelOption>) {
        if (models.isEmpty()) return
        try {
            val file = File(context.filesDir, FILE_NAME)
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(encode(models))
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    internal fun encode(models: List<ModelOption>): String {
        val array = JSONArray()
        for (m in models) {
            array.put(
                JSONObject().apply {
                    put("id", m.id)
                    put("name", m.name)
                    put("modality", m.modality)
                    put("tier", m.tier)
                    put("sizeText", m.sizeText)
                    put("isCloud", m.isCloud)
                    put("note", m.note)
                    put("sizeBytes", m.sizeBytes)
                    put("contextWindow", m.contextWindow)
                    put("format", m.format)
                    put("modalitiesCsv", m.modalitiesCsv)
                    put("maxImageEdge", m.maxImageEdge)
                    put("visionPatchPx", m.visionPatchPx)
                    put("visionMinTokens", m.visionMinTokens)
                    put("visionMaxTokens", m.visionMaxTokens)
                    put("visionTokenBudget", m.visionTokenBudget)
                    put("visionTokenBudgetImportant", m.visionTokenBudgetImportant)
                    put("visionMaxEdgeImportant", m.visionMaxEdgeImportant)
                    put("visionVideoTokenBudget", m.visionVideoTokenBudget)
                    put("sttMode", m.sttMode)
                    put("voices", JSONArray(m.voices))
                    put("acceleration", m.acceleration)
                    put("isAvailable", m.isAvailable)
                    if (!m.classificationError.isNullOrBlank()) {
                        put("classificationError", m.classificationError)
                    }
                    put("providerName", m.providerName)
                    put("favoriteModalities", m.favoriteModalities)
                    if (m.canCallTools != null) put("canCallTools", m.canCallTools)
                    if (m.canThink != null) put("canThink", m.canThink)
                    put("hubThinkingEnabled", m.hubThinkingEnabled)
                    put("hubThinkingLockedOff", m.hubThinkingLockedOff)
                    put("loadedContextWindow", m.loadedContextWindow)
                    put("growContext", m.growContext)
                    if (m.supportedReasoningEfforts.isNotEmpty()) {
                        put("supportedReasoningEfforts", JSONArray(m.supportedReasoningEfforts))
                    }
                },
            )
        }
        return array.toString()
    }

    internal fun decode(jsonStr: String): List<ModelOption> {
        val array = JSONArray(jsonStr)
        val out = ArrayList<ModelOption>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val id = obj.optString("id")
            if (id.isBlank()) continue
            val isCloud = obj.optBoolean("isCloud", false)
            val rawNote = obj.optString("note", ON_DEVICE_NOTE)
            val hydratedNote = if (!isCloud && rawNote.contains("Active in RAM")) ON_DEVICE_NOTE else rawNote
            out.add(
                ModelOption(
                    id = id,
                    name = obj.optString("name", id),
                    modality = obj.optString("modality", ""),
                    tier = obj.optString("tier", ""),
                    sizeText = obj.optString("sizeText", ""),
                    isCurrent = false,
                    isCloud = isCloud,
                    note = hydratedNote,
                    sizeBytes = obj.optLong("sizeBytes", 0L),
                    contextWindow = obj.optInt("contextWindow", 0),
                    format = obj.optString("format", ""),
                    modalitiesCsv = obj.optString("modalitiesCsv", ""),
                    maxImageEdge = obj.optInt("maxImageEdge", 1024),
                    visionPatchPx = obj.optInt("visionPatchPx", 0),
                    visionMinTokens = obj.optInt("visionMinTokens", 0),
                    visionMaxTokens = obj.optInt("visionMaxTokens", 0),
                    visionTokenBudget = obj.optInt("visionTokenBudget", 0),
                    visionTokenBudgetImportant = obj.optBoolean("visionTokenBudgetImportant", false),
                    visionMaxEdgeImportant = obj.optBoolean("visionMaxEdgeImportant", false),
                    visionVideoTokenBudget = obj.optInt("visionVideoTokenBudget", 0),
                    sttMode = obj.optString("sttMode", ""),
                    voices = obj.optJSONArray("voices")?.let { arr ->
                        (0 until arr.length()).mapNotNull { idx -> arr.optString(idx).takeIf { it.isNotBlank() } }
                    } ?: emptyList(),
                    acceleration = obj.optString("acceleration", ""),
                    isAvailable = if (isCloud) false else obj.optBoolean("isAvailable", true),
                    classificationError = if (isCloud) {
                        CLOUD_CHECKING_ERROR
                    } else {
                        obj.optString("classificationError", "").takeIf { it.isNotBlank() }
                    },
                    providerName = obj.optString("providerName", ""),
                    favoriteModalities = obj.optString("favoriteModalities", ""),
                    canCallTools = if (obj.has("canCallTools") && !obj.isNull("canCallTools")) {
                        obj.getBoolean("canCallTools")
                    } else {
                        null
                    },
                    canThink = if (obj.has("canThink") && !obj.isNull("canThink")) {
                        obj.getBoolean("canThink")
                    } else {
                        null
                    },
                    hubThinkingEnabled = obj.optBoolean("hubThinkingEnabled", true),
                    hubThinkingLockedOff = obj.optBoolean("hubThinkingLockedOff", false),
                    loadedContextWindow = 0,
                    growContext = obj.optBoolean("growContext", false),
                    supportedReasoningEfforts = obj.optJSONArray("supportedReasoningEfforts")?.let { arr ->
                        (0 until arr.length()).mapNotNull { idx -> arr.optString(idx).takeIf { it.isNotBlank() } }
                    } ?: emptyList(),
                ),
            )
        }
        return out
    }
}
