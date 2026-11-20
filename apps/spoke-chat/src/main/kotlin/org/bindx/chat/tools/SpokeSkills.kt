package org.bindx.chat.tools

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Origin and execution kind for a Spoke skill on the tool loop. */
enum class SkillKind {
    GUIDE,
    SETTINGS,
    CUSTOM,
}

/** User-visible skill definition stored in Spoke Chat preferences. */
data class SpokeSkill(
    val id: String,
    val name: String,
    val functionName: String,
    val description: String,
    val body: String,
    val kind: SkillKind,
    val enabled: Boolean,
)

/**
 * Persistence, schema generation, and local execution for Spoke Chat skills.
 * Skills run strictly inside Spoke Chat on the existing tool loop, never in the daemon.
 */
internal object SpokeSkills {
    const val GUIDE_SKILL_ID = "builtin_guide"
    const val GUIDE_FUNCTION_NAME = "bindx_guide"
    const val GUIDE_SKILL_NAME = "BindX Guide"
    const val GUIDE_SKILL_DESCRIPTION =
        "Returns the bundled user guide explaining Spoke Chat and BindX features, capabilities, and settings."
    const val PREFS_KEY_SKILLS = "spoke_skills_json"
    const val PREFS_KEY_SEED_VERSION = "spoke_skills_seed_version"
    const val CURRENT_SEED_VERSION = 1

    private const val GUIDE_RESOURCE_PATH = "/skills/bindx_guide.md"
    private const val GUIDE_CLASSPATH = "skills/bindx_guide.md"
    private const val NO_ARG_PARAMETERS_JSON = """{"type":"object","properties":{}}"""
    private const val MAX_FUNCTION_NAME_LENGTH = 48

    /** Loads the bundled Spoke Chat and BindX user guide text from app resources. */
    fun loadBundledGuideText(): String {
        val stream = SpokeSkills::class.java.getResourceAsStream(GUIDE_RESOURCE_PATH)
            ?: SpokeSkills::class.java.classLoader?.getResourceAsStream(GUIDE_CLASSPATH)
            ?: error("Bundled guide resource $GUIDE_RESOURCE_PATH is missing.")
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
    }

    /** Creates the default bundled Guide skill, enabled by default when the master switch is on. */
    fun defaultGuideSkill(): SpokeSkill = SpokeSkill(
        id = GUIDE_SKILL_ID,
        name = GUIDE_SKILL_NAME,
        functionName = GUIDE_FUNCTION_NAME,
        description = GUIDE_SKILL_DESCRIPTION,
        body = loadBundledGuideText(),
        kind = SkillKind.GUIDE,
        enabled = true,
    )

    /** Reads saved skills from [prefs], seeding the Guide skill once when seed version < 1. */
    fun read(prefs: SharedPreferences): List<SpokeSkill> {
        val parsed = parseSkills(prefs.getString(PREFS_KEY_SKILLS, null).orEmpty())
        val seedVersion = prefs.getInt(PREFS_KEY_SEED_VERSION, 0)
        if (seedVersion >= CURRENT_SEED_VERSION) return parsed
        val seeded = if (parsed.any { it.id == GUIDE_SKILL_ID }) {
            parsed
        } else {
            listOf(defaultGuideSkill()) + parsed
        }
        persistSeed(prefs, seeded)
        return seeded
    }

    /** Persists [skills] to [prefs] and marks the skill seed version at least [CURRENT_SEED_VERSION]. */
    fun write(prefs: SharedPreferences, skills: List<SpokeSkill>) {
        writeWithEditor(prefs, skills, prefs.edit())
    }

    /** Maps enabled guide and custom skills into tool schemas when [masterEnabled] is true. */
    fun offeredTools(skills: List<SpokeSkill>, masterEnabled: Boolean): List<DynamicTool> {
        if (!masterEnabled) return emptyList()
        return skills.mapNotNull { skill ->
            if (!skill.enabled) return@mapNotNull null
            if (skill.kind != SkillKind.GUIDE && skill.kind != SkillKind.CUSTOM) return@mapNotNull null
            val fn = skill.functionName.trim()
            if (fn.isEmpty()) return@mapNotNull null
            DynamicTool(
                functionName = fn,
                title = skill.name.ifBlank { fn },
                modelDescription = skill.description.ifBlank { skill.name.ifBlank { fn } },
                parametersJson = NO_ARG_PARAMETERS_JSON,
                leavesPhone = false,
            )
        }
    }

    /** Returns the first enabled skill matching [functionName], or null when absent/disabled. */
    fun findEnabledSkill(functionName: String, skills: List<SpokeSkill>): SpokeSkill? =
        skills.firstOrNull { it.enabled && it.functionName == functionName }

    /**
     * Executes an enabled [SkillKind.GUIDE] or [SkillKind.CUSTOM] skill locally and clips output
     * to the active context budget. Returns null when [name] is not an enabled prompt skill.
     */
    @Suppress("UNUSED_PARAMETER")
    fun runSkill(
        name: String,
        arguments: String,
        skills: List<SpokeSkill>,
        contextTokens: Int,
    ): ToolRun? {
        val skill = findEnabledSkill(name, skills) ?: return null
        if (skill.kind != SkillKind.GUIDE && skill.kind != SkillKind.CUSTOM) return null
        val clipped = ResultCaps.forWindow(contextTokens).clip(skill.body)
        return ToolRun(text = clipped, error = false)
    }

    /**
     * Produces a unique lowercase `[a-z][a-z0-9_]*` function name capped at 48 characters
     * that does not collide with [existing] names or built-in [SpokeTools.CATALOG] tools.
     */
    fun normalizeFunctionName(name: String, existing: Set<String> = emptySet()): String {
        val slug = name.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
        val prefixed = when {
            slug.isEmpty() -> "skill"
            slug[0] !in 'a'..'z' -> "skill_$slug"
            else -> slug
        }
        val base = prefixed.take(MAX_FUNCTION_NAME_LENGTH).trimEnd('_').ifEmpty { "skill" }
        val reserved = HashSet<String>(existing.size + SpokeTools.CATALOG.size)
        existing.forEach { reserved.add(it.lowercase()) }
        SpokeTools.CATALOG.forEach { reserved.add(it.functionName.lowercase()) }
        if (base !in reserved) return base
        var suffixIndex = 2
        while (true) {
            val suffix = "_$suffixIndex"
            val head = base.take(MAX_FUNCTION_NAME_LENGTH - suffix.length)
                .trimEnd('_')
                .ifEmpty { "skill" }
            val candidate = "$head$suffix"
            if (candidate !in reserved) return candidate
            suffixIndex++
        }
    }

    /** Returns the default display title for a built-in skill function name, if known. */
    fun builtInTitle(functionName: String): String? = when (functionName) {
        GUIDE_FUNCTION_NAME -> GUIDE_SKILL_NAME
        else -> null
    }

    private fun persistSeed(prefs: SharedPreferences, skills: List<SpokeSkill>) {
        try {
            val editor = prefs.edit() ?: return
            writeWithEditor(prefs, skills, editor)
        } catch (_: UnsupportedOperationException) {
            // Read-only test SharedPreferences stubs disallow mutations.
        }
    }

    private fun writeWithEditor(
        prefs: SharedPreferences,
        skills: List<SpokeSkill>,
        editor: SharedPreferences.Editor,
    ) {
        val arr = JSONArray()
        for (skill in skills) {
            arr.put(
                JSONObject()
                    .put("id", skill.id)
                    .put("name", skill.name)
                    .put("functionName", skill.functionName)
                    .put("description", skill.description)
                    .put("body", skill.body)
                    .put("kind", skill.kind.name)
                    .put("enabled", skill.enabled),
            )
        }
        val nextVersion = prefs.getInt(PREFS_KEY_SEED_VERSION, 0).coerceAtLeast(CURRENT_SEED_VERSION)
        editor
            .putString(PREFS_KEY_SKILLS, arr.toString())
            .putInt(PREFS_KEY_SEED_VERSION, nextVersion)
            .apply()
    }

    private fun parseSkills(raw: String): List<SpokeSkill> {
        if (raw.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val list = ArrayList<SpokeSkill>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id").trim()
            if (id.isEmpty()) continue
            val kind = SkillKind.entries.firstOrNull { it.name == obj.optString("kind") }
                ?: SkillKind.CUSTOM
            list.add(
                SpokeSkill(
                    id = id,
                    name = obj.optString("name"),
                    functionName = obj.optString("functionName").trim(),
                    description = obj.optString("description"),
                    body = obj.optString("body"),
                    kind = kind,
                    enabled = obj.optBoolean("enabled", false),
                ),
            )
        }
        return list
    }
}
