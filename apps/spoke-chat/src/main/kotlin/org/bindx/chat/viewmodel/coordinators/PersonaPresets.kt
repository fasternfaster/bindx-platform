package org.bindx.chat.viewmodel.coordinators

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Saved persona preset for quickly switching custom system instructions. */
data class PersonaPreset(
    val id: String,
    val name: String,
    val prompt: String,
)

/**
 * Persists user-editable persona presets in SharedPreferences.
 * Seeds built-in defaults when no preset list has been saved yet.
 */
object PersonaPresets {
    const val KEY_PRESETS = "persona_presets"

    val DEFAULTS: List<PersonaPreset> = listOf(
        PersonaPreset(
            id = "default",
            name = "Default",
            prompt = "",
        ),
        PersonaPreset(
            id = "concise",
            name = "Concise",
            prompt = "Give direct, concise answers. Use short bullet points when helpful and skip filler.",
        ),
        PersonaPreset(
            id = "coder",
            name = "Coder",
            prompt = "You are a senior software engineer. Give accurate, idiomatic code, explain tradeoffs briefly, and call out edge cases.",
        ),
        PersonaPreset(
            id = "tutor",
            name = "Tutor",
            prompt = "Explain concepts step by step in plain language. Check understanding with a brief example before moving on.",
        ),
        PersonaPreset(
            id = "brainstorm",
            name = "Brainstorm",
            prompt = "Generate diverse, creative ideas and angles. Group suggestions clearly and highlight bold options.",
        ),
    )

    fun load(prefs: SharedPreferences): List<PersonaPreset> {
        if (!prefs.contains(KEY_PRESETS)) return DEFAULTS
        val raw = prefs.getString(KEY_PRESETS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val name = obj.optString("name").trim()
                    val prompt = obj.optString("prompt", "")
                    if (id.isNotEmpty() && name.isNotEmpty()) {
                        add(PersonaPreset(id = id, name = name, prompt = prompt))
                    }
                }
            }
        }.getOrElse { DEFAULTS }
    }

    fun save(prefs: SharedPreferences, presets: List<PersonaPreset>) {
        val array = JSONArray()
        presets.forEach { preset ->
            array.put(
                JSONObject().apply {
                    put("id", preset.id)
                    put("name", preset.name)
                    put("prompt", preset.prompt)
                },
            )
        }
        prefs.edit().putString(KEY_PRESETS, array.toString()).apply()
    }

    fun add(prefs: SharedPreferences, name: String, prompt: String): List<PersonaPreset> {
        val trimmedName = name.trim()
        require(trimmedName.isNotEmpty()) { "Persona name cannot be empty." }
        val current = load(prefs)
        val next = current + PersonaPreset(
            id = UUID.randomUUID().toString(),
            name = trimmedName,
            prompt = prompt.trim(),
        )
        save(prefs, next)
        return next
    }

    fun update(prefs: SharedPreferences, id: String, name: String, prompt: String): List<PersonaPreset> {
        val trimmedName = name.trim()
        require(trimmedName.isNotEmpty()) { "Persona name cannot be empty." }
        val current = load(prefs)
        val next = current.map { preset ->
            if (preset.id == id) preset.copy(name = trimmedName, prompt = prompt.trim()) else preset
        }
        save(prefs, next)
        return next
    }

    fun delete(prefs: SharedPreferences, id: String): List<PersonaPreset> {
        val current = load(prefs)
        val next = current.filterNot { it.id == id }
        save(prefs, next)
        return next
    }
}
