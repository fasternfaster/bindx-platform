package org.bindx.chat.tools

import android.content.SharedPreferences
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Origin and execution kind for a Spoke skill on the tool loop. */
enum class SkillKind {
    GUIDE,
    SETTINGS,
    IMAGE_PROMPT,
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
    val folderFileName: String? = null,
    val apiOnly: Boolean = false,
) {
    val mode: ApiScopeToggle
        get() = when {
            !enabled -> ApiScopeToggle.OFF
            apiOnly -> ApiScopeToggle.API
            else -> ApiScopeToggle.ON
        }

    val isBuiltIn: Boolean
        get() = kind != SkillKind.CUSTOM

    fun isActive(localModel: Boolean): Boolean = mode.isActive(localModel)
}

/**
 * Persistence, schema generation, and local execution for Spoke Chat skills.
 * Skills run strictly inside Spoke Chat on the existing tool loop, never in the daemon.
 */
internal object SpokeSkills {
    const val GUIDE_SKILL_ID = "builtin_guide"
    const val GUIDE_FUNCTION_NAME = "bindx_guide"
    const val GUIDE_SKILL_NAME = "BindX Guide"
    const val SETTINGS_SKILL_ID = "builtin_settings"
    const val SETTINGS_FUNCTION_NAME = "spoke_settings"
    const val SETTINGS_SKILL_NAME = "Spoke Settings"
    const val SETTINGS_SKILL_DESCRIPTION =
        "Reads and writes Spoke Chat settings shown on the Settings sheet. Tool and gate switches accept 'off', 'on', or 'api'. Always ask user permission before enabling a tool or switching an 'api'-only tool to 'on'."
    const val SETTINGS_SKILL_BODY =
        "Reads and writes Spoke Chat settings only. Turning on Web access, location, or workspace folder always asks for user confirmation. Ask user permission before switching an 'api'-only tool to 'on'; newly enabled tools apply on the next turn, so ask the user if they want to try again."
    const val IMAGE_PROMPT_SKILL_ID = "builtin_image_prompt"
    const val IMAGE_PROMPT_FUNCTION_NAME = "image_prompt_guide"
    const val IMAGE_PROMPT_SKILL_NAME = "Image Prompt Guide"
    const val IMAGE_PROMPT_SKILL_DESCRIPTION =
        "Returns prompt-writing rules for the currently selected image generation model, including token limits (e.g. 77-token CLIP cap), how to expand short prompts or summarize long ones, and how to call generate_image with prompt and negative_prompt."
    const val IMAGE_PROMPT_SKILL_BODY =
        "Dynamically adapts prompt expansion, summarization, and token-limit guidance to the currently selected image generation model."
    const val PREFS_KEY_SKILLS = "spoke_skills_json"
    const val PREFS_KEY_SKILLS_MASTER = "spoke_skills_master"
    const val PREFS_KEY_SEED_VERSION = "spoke_skills_seed_version"
    const val CURRENT_SEED_VERSION = 5

    private const val GUIDE_RESOURCE_PATH = "/skills/bindx_guide.md"
    private const val GUIDE_CLASSPATH = "skills/bindx_guide.md"
    private const val NO_ARG_PARAMETERS_JSON = """{"type":"object","properties":{}}"""
    private const val SETTINGS_PARAMETERS_JSON =
        """{"type":"object","properties":{"action":{"type":"string","enum":["read","write"],"description":"Read current Spoke Chat settings or write one setting. Ask user permission before enabling tools or switching an 'api'-only tool to 'on'; enabled tools take effect on the next turn."},"setting":{"type":"string","description":"Setting key (optional for read; required for write)."},"value":{"description":"New value for write (boolean, integer, or string: tool/gate settings accept 'off', 'on', or 'api'; verbose_transcript and expand_thinking accept 'off', 'on', or 'local'; for workspace_folder use 'choose' or 'clear')."}},"required":["action"]}"""
    private const val MAX_FUNCTION_NAME_LENGTH = 48
    private val VALID_FUNCTION_NAME = Regex("^[a-z][a-z0-9_]*$")

    /** Loads the raw bundled Spoke Chat and BindX user guide markdown (including frontmatter) from app resources. */
    fun loadBundledGuideRaw(): String {
        val stream = SpokeSkills::class.java.getResourceAsStream(GUIDE_RESOURCE_PATH)
            ?: SpokeSkills::class.java.classLoader?.getResourceAsStream(GUIDE_CLASSPATH)
            ?: error("Bundled guide resource $GUIDE_RESOURCE_PATH is missing.")
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
    }

    /** Loads and parses the bundled Spoke Chat and BindX user guide markdown from app resources. */
    fun loadBundledGuideParsed(): ParsedMarkdownSkill =
        parseMarkdownSkill(loadBundledGuideRaw())

    /** Loads the bundled Spoke Chat and BindX user guide body text from app resources. */
    fun loadBundledGuideText(): String =
        loadBundledGuideParsed().body

    /** Creates the default bundled Guide skill, enabled by default when the master switch is on. */
    fun defaultGuideSkill(): SpokeSkill {
        val parsed = loadBundledGuideParsed()
        return SpokeSkill(
            id = GUIDE_SKILL_ID,
            name = parsed.name.ifBlank { GUIDE_SKILL_NAME },
            functionName = GUIDE_FUNCTION_NAME,
            description = parsed.description,
            body = parsed.body,
            kind = SkillKind.GUIDE,
            enabled = true,
        )
    }

    /** Creates the default bundled Settings skill, disabled by default until enabled by the user. */
    fun defaultSettingsSkill(): SpokeSkill = SpokeSkill(
        id = SETTINGS_SKILL_ID,
        name = SETTINGS_SKILL_NAME,
        functionName = SETTINGS_FUNCTION_NAME,
        description = SETTINGS_SKILL_DESCRIPTION,
        body = SETTINGS_SKILL_BODY,
        kind = SkillKind.SETTINGS,
        enabled = false,
    )

    /** Creates the default bundled Image Prompt Guide skill, enabled by default. */
    fun defaultImagePromptSkill(): SpokeSkill = SpokeSkill(
        id = IMAGE_PROMPT_SKILL_ID,
        name = IMAGE_PROMPT_SKILL_NAME,
        functionName = IMAGE_PROMPT_FUNCTION_NAME,
        description = IMAGE_PROMPT_SKILL_DESCRIPTION,
        body = IMAGE_PROMPT_SKILL_BODY,
        kind = SkillKind.IMAGE_PROMPT,
        enabled = true,
    )

    /** Reads saved skills from [prefs], seeding built-in skills once per seed version. */
    fun read(prefs: SharedPreferences): List<SpokeSkill> {
        val parsed = parseSkills(prefs.getString(PREFS_KEY_SKILLS, null).orEmpty())
        val seedVersion = prefs.getInt(PREFS_KEY_SEED_VERSION, 0)
        if (seedVersion >= CURRENT_SEED_VERSION) return parsed
        var seeded = parsed
        if (seedVersion < 1 && seeded.none { it.id == GUIDE_SKILL_ID }) {
            seeded = listOf(defaultGuideSkill()) + seeded
        }
        if (seedVersion < 2 && seeded.none { it.id == SETTINGS_SKILL_ID }) {
            seeded = seeded + defaultSettingsSkill()
        }
        if (seedVersion in 1 until 3 && seeded.any { it.id == GUIDE_SKILL_ID }) {
            val freshGuide = defaultGuideSkill()
            seeded = seeded.map { skill ->
                if (skill.id == GUIDE_SKILL_ID) {
                    val cleanBody = parseMarkdownSkill(skill.body).body.ifBlank { freshGuide.body }
                    skill.copy(
                        name = skill.name.ifBlank { freshGuide.name },
                        description = freshGuide.description,
                        body = cleanBody,
                    )
                } else {
                    skill
                }
            }
        }
        if (seedVersion < 4 && seeded.none { it.id == IMAGE_PROMPT_SKILL_ID }) {
            seeded = seeded + defaultImagePromptSkill()
        }
        if (seedVersion in 1 until 5 && seeded.any { it.id == GUIDE_SKILL_ID }) {
            val freshGuide = defaultGuideSkill()
            seeded = seeded.map { skill ->
                if (skill.id == GUIDE_SKILL_ID &&
                    skill.body.trim().startsWith("# Spoke Chat and BindX User Guide")
                ) {
                    skill.copy(body = freshGuide.body)
                } else {
                    skill
                }
            }
        }
        persistSeed(prefs, seeded)
        return seeded
    }

    /** Reads the top-level Skills master mode (default `ON`). */
    fun readMasterMode(prefs: SharedPreferences): ApiScopeToggle =
        EndpointTogglePrefs.readApiScope(prefs, PREFS_KEY_SKILLS_MASTER, defaultOn = true)

    /** Persists the top-level Skills master mode to [prefs], keeping the legacy boolean in sync. */
    fun writeMasterMode(prefs: SharedPreferences, mode: ApiScopeToggle) {
        EndpointTogglePrefs.writeApiScope(prefs.edit(), PREFS_KEY_SKILLS_MASTER, mode).apply()
    }

    /** Reads whether the top-level Skills master switch is enabled (default true). */
    fun readMaster(prefs: SharedPreferences): Boolean =
        readMasterMode(prefs).isEnabled()

    /** Persists the top-level Skills master switch to [prefs]. */
    fun writeMaster(prefs: SharedPreferences, enabled: Boolean) {
        writeMasterMode(prefs, ApiScopeToggle.fromBoolean(enabled))
    }

    /** Persists [skills] to [prefs] and marks the skill seed version at least [CURRENT_SEED_VERSION]. */
    fun write(prefs: SharedPreferences, skills: List<SpokeSkill>) {
        writeWithEditor(prefs, skills, prefs.edit())
    }

    /**
     * Validates inputs, creates a [SkillKind.CUSTOM] skill with a unique ID and
     * collision-free function name, and appends it to [current].
     */
    fun addCustomSkill(
        current: List<SpokeSkill>,
        name: String,
        description: String,
        body: String,
        enabled: Boolean = true,
        folderFileName: String? = null,
    ): Result<List<SpokeSkill>> {
        val trimmedName = name.trim()
        val trimmedDescription = description.trim()
        val trimmedBody = body.trim()
        validateSkillFields(trimmedName, trimmedDescription, trimmedBody, requireBody = true)?.let {
            return Result.failure(IllegalArgumentException(it))
        }
        val existingFunctions = current.map { it.functionName }.toSet()
        val existingIds = current.mapTo(HashSet()) { it.id }
        var id = "custom_${UUID.randomUUID()}"
        while (id in existingIds) {
            id = "custom_${UUID.randomUUID()}"
        }
        val created = SpokeSkill(
            id = id,
            name = trimmedName,
            functionName = normalizeFunctionName(trimmedName, existingFunctions),
            description = trimmedDescription,
            body = trimmedBody,
            kind = SkillKind.CUSTOM,
            enabled = enabled,
            folderFileName = folderFileName?.trim()?.takeIf { it.isNotEmpty() },
        )
        return Result.success(current + created)
    }

    /**
     * Updates an existing skill by [id], preserving ID, kind, and built-in function names while
     * re-normalizing custom function names when renamed.
     */
    fun updateSkill(
        current: List<SpokeSkill>,
        id: String,
        name: String,
        description: String,
        body: String,
        folderFileName: String? = null,
    ): Result<List<SpokeSkill>> {
        val existing = current.firstOrNull { it.id == id }
            ?: return Result.failure(IllegalArgumentException("Skill not found."))
        if (existing.isBuiltIn) {
            return Result.failure(IllegalArgumentException("Built-in skills cannot be edited."))
        }
        val trimmedName = name.trim()
        val trimmedDescription = description.trim()
        val trimmedBody = body.trim()
        validateSkillFields(
            trimmedName,
            trimmedDescription,
            trimmedBody,
            requireBody = existing.kind != SkillKind.SETTINGS && existing.kind != SkillKind.IMAGE_PROMPT,
        )?.let { return Result.failure(IllegalArgumentException(it)) }

        val nextFunctionName = when (existing.kind) {
            SkillKind.GUIDE, SkillKind.SETTINGS, SkillKind.IMAGE_PROMPT -> existing.functionName
            SkillKind.CUSTOM -> {
                val otherFunctions = current.asSequence()
                    .filter { it.id != id }
                    .map { it.functionName }
                    .toSet()
                val sameName = trimmedName == existing.name.trim()
                if (sameName && isValidUniqueFunctionName(existing.functionName, otherFunctions)) {
                    existing.functionName
                } else {
                    normalizeFunctionName(trimmedName, otherFunctions)
                }
            }
        }
        val resolvedFolderFile = folderFileName?.trim()?.takeIf { it.isNotEmpty() } ?: existing.folderFileName
        val updated = existing.copy(
            name = trimmedName,
            functionName = nextFunctionName,
            description = trimmedDescription,
            body = trimmedBody,
            folderFileName = resolvedFolderFile,
        )
        return Result.success(current.map { if (it.id == id) updated else it })
    }

    /** Returns [current] with the matching skill's [ApiScopeToggle] mode updated. */
    fun toggleSkillMode(current: List<SpokeSkill>, id: String, mode: ApiScopeToggle): List<SpokeSkill> =
        current.map {
            if (it.id == id) {
                it.copy(enabled = mode.isEnabled(), apiOnly = mode == ApiScopeToggle.API)
            } else {
                it
            }
        }

    /** Returns [current] with the matching skill's [SpokeSkill.enabled] flag updated. */
    fun toggleSkill(current: List<SpokeSkill>, id: String, enabled: Boolean): List<SpokeSkill> =
        toggleSkillMode(current, id, ApiScopeToggle.fromBoolean(enabled))

    /** Removes a custom skill matching [id] from [current]. Built-in skills cannot be removed. */
    fun removeSkill(current: List<SpokeSkill>, id: String): List<SpokeSkill> =
        current.filterNot { it.id == id && !it.isBuiltIn }

    /** Converts one [SpokeSkill] to its [DynamicTool] schema representation. */
    fun toOfferedTool(skill: SpokeSkill): DynamicTool? {
        val fn = skill.functionName.trim()
        if (fn.isEmpty()) return null
        val parametersJson = if (skill.kind == SkillKind.SETTINGS) {
            SETTINGS_PARAMETERS_JSON
        } else {
            NO_ARG_PARAMETERS_JSON
        }
        return DynamicTool(
            functionName = fn,
            title = skill.name.ifBlank { fn },
            modelDescription = skill.description.ifBlank { skill.name.ifBlank { fn } },
            parametersJson = parametersJson,
            leavesPhone = false,
        )
    }

    /** Maps active skills into tool schemas when [masterEnabled] is true and [localModel] permits them. */
    fun offeredTools(
        skills: List<SpokeSkill>,
        masterEnabled: Boolean,
        localModel: Boolean = false,
        imageModelInstalled: Boolean = true,
    ): List<DynamicTool> {
        if (!masterEnabled) return emptyList()
        return skills.mapNotNull { skill ->
            if (!skill.isActive(localModel)) return@mapNotNull null
            if (skill.kind == SkillKind.IMAGE_PROMPT && !imageModelInstalled) return@mapNotNull null
            toOfferedTool(skill)
        }
    }

    /** Maps active skills into tool schemas for [masterMode] on [localModel]. */
    fun offeredTools(
        skills: List<SpokeSkill>,
        masterMode: ApiScopeToggle,
        localModel: Boolean,
        imageModelInstalled: Boolean = true,
    ): List<DynamicTool> = offeredTools(skills, masterMode.isActive(localModel), localModel, imageModelInstalled)

    /** Returns the first active skill matching [functionName], or null when absent/disabled/API-only on local. */
    fun findEnabledSkill(
        functionName: String,
        skills: List<SpokeSkill>,
        localModel: Boolean = false,
    ): SpokeSkill? = skills.firstOrNull { it.isActive(localModel) && it.functionName == functionName }

    /**
     * Executes an active [SkillKind.GUIDE] or [SkillKind.CUSTOM] skill locally and clips output
     * to the active context budget. Returns null when [name] is not an active prompt skill.
     */
    @Suppress("UNUSED_PARAMETER")
    fun runSkill(
        name: String,
        arguments: String,
        skills: List<SpokeSkill>,
        contextTokens: Int,
        localModel: Boolean = false,
    ): ToolRun? {
        val skill = findEnabledSkill(name, skills, localModel) ?: return null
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
        val reserved = reservedFunctionNames(existing)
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
        SETTINGS_FUNCTION_NAME -> SETTINGS_SKILL_NAME
        IMAGE_PROMPT_FUNCTION_NAME -> IMAGE_PROMPT_SKILL_NAME
        else -> null
    }

    private fun validateSkillFields(
        name: String,
        description: String,
        body: String,
        requireBody: Boolean,
    ): String? = when {
        name.isEmpty() -> "Skill name is required."
        description.isEmpty() -> "Skill description is required."
        requireBody && body.isEmpty() -> "Skill text is required."
        else -> null
    }

    private fun reservedFunctionNames(existing: Set<String>): HashSet<String> {
        val reserved = HashSet<String>(existing.size + SpokeTools.CATALOG.size)
        existing.forEach { reserved.add(it.lowercase()) }
        SpokeTools.CATALOG.forEach { reserved.add(it.functionName.lowercase()) }
        return reserved
    }

    private fun isValidUniqueFunctionName(functionName: String, otherFunctions: Set<String>): Boolean {
        val trimmed = functionName.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_FUNCTION_NAME_LENGTH) return false
        if (!VALID_FUNCTION_NAME.matches(trimmed)) return false
        return trimmed.lowercase() !in reservedFunctionNames(otherFunctions)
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
            val obj = JSONObject()
                .put("id", skill.id)
                .put("name", skill.name)
                .put("functionName", skill.functionName)
                .put("description", skill.description)
                .put("body", skill.body)
                .put("kind", skill.kind.name)
                .put("enabled", skill.enabled)
                .put("mode", skill.mode.wireValue)
            if (!skill.folderFileName.isNullOrBlank()) {
                obj.put("folderFileName", skill.folderFileName)
            }
            arr.put(obj)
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
            val folderFileName = obj.optString("folderFileName").trim().takeIf { it.isNotEmpty() }
            val parsedMode = ApiScopeToggle.parse(obj.opt("mode"))
            val enabled: Boolean
            val apiOnly: Boolean
            if (parsedMode != null) {
                enabled = parsedMode.isEnabled()
                apiOnly = parsedMode == ApiScopeToggle.API
            } else {
                enabled = obj.optBoolean("enabled", false)
                apiOnly = enabled && obj.optBoolean("apiOnly", false)
            }
            list.add(
                SpokeSkill(
                    id = id,
                    name = obj.optString("name"),
                    functionName = obj.optString("functionName").trim(),
                    description = obj.optString("description"),
                    body = obj.optString("body"),
                    kind = kind,
                    enabled = enabled,
                    folderFileName = folderFileName,
                    apiOnly = apiOnly,
                ),
            )
        }
        return list
    }

    /** Result of parsing a standard markdown skill file with optional YAML frontmatter. */
    data class ParsedMarkdownSkill(
        val name: String,
        val description: String,
        val body: String,
    ) {
        val missingFields: List<String>
            get() = buildList {
                if (name.isBlank()) add("Name")
                if (description.isBlank()) add("Description")
                if (body.isBlank()) add("Body")
            }
    }

    /** Formats a skill into standard markdown with YAML frontmatter (`name` and `description`). */
    fun formatMarkdownSkill(name: String, description: String, body: String): String = buildString {
        appendLine("---")
        appendLine("name: ${name.trim().replace('\n', ' ')}")
        appendLine("description: ${description.trim().replace('\n', ' ')}")
        appendLine("---")
        appendLine()
        append(body.trim())
        appendLine()
    }

    /**
     * Parses a standard markdown skill file. Supports YAML frontmatter delimited by `---`
     * containing `name` and `description`, with the remaining markdown as `body`.
     * When frontmatter is absent or omits `name`/`description`, derives `name` from the first
     * `# ` heading (or `fileName` stem when available) and `description` from the first paragraph.
     */
    fun parseMarkdownSkill(raw: String, fileName: String? = null): ParsedMarkdownSkill {
        val normalized = raw.replace("\r\n", "\n").replace("\r", "\n")
            .removePrefix("\uFEFF")
            .trimStart()
        val hasFrontmatter = normalized.startsWith("---\n") || normalized == "---"
        var name = ""
        var description = ""
        val body: String
        if (hasFrontmatter) {
            val afterFirst = normalized.removePrefix("---\n")
            val endMatch = Regex("(?m)^---\\s*$").find(afterFirst)
            if (endMatch != null) {
                val frontmatter = afterFirst.substring(0, endMatch.range.first)
                val afterClose = afterFirst.substring(endMatch.range.last + 1)
                body = afterClose.removePrefix("\n").trim()
                val lines = frontmatter.lines()
                var i = 0
                while (i < lines.size) {
                    val trimmed = lines[i].trim()
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                        i++
                        continue
                    }
                    val colon = trimmed.indexOf(':')
                    if (colon <= 0) {
                        i++
                        continue
                    }
                    val key = trimmed.substring(0, colon).trim().lowercase()
                    val rawVal = trimmed.substring(colon + 1).trim()
                    val value = if (rawVal == "|" || rawVal == ">" || rawVal == "|-" || rawVal == ">-" || rawVal.isEmpty()) {
                        val block = ArrayList<String>()
                        i++
                        while (i < lines.size) {
                            val nextLine = lines[i]
                            if (nextLine.isNotEmpty() && !nextLine[0].isWhitespace() && nextLine.contains(':')) {
                                break
                            }
                            if (nextLine.trim().isNotEmpty()) {
                                block.add(nextLine.trim())
                            }
                            i++
                        }
                        block.joinToString(" ").trim()
                    } else {
                        i++
                        unquoteYamlValue(rawVal)
                    }
                    when (key) {
                        "name" -> name = value
                        "description" -> description = value
                    }
                }
            } else {
                body = normalized.trim()
            }
        } else {
            body = normalized.trim()
        }

        if (name.isBlank()) {
            name = deriveNameFromHeadingOrFile(body, fileName)
        }
        if (description.isBlank()) {
            description = deriveDescriptionFromBody(body, name.takeIf { it.isNotBlank() && fileName != null })
        }
        return ParsedMarkdownSkill(name = name, description = description, body = body)
    }

    private fun deriveNameFromHeadingOrFile(body: String, fileName: String?): String {
        val heading = body.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("# ") && it.removePrefix("# ").isNotBlank() }
            ?.removePrefix("# ")
            ?.trim()
        if (!heading.isNullOrBlank()) return heading
        if (fileName.isNullOrBlank()) return ""
        val stem = fileName.substringBeforeLast('.').replace(Regex("[_\\-]+"), " ").trim()
        if (stem.isEmpty()) return "Imported Skill"
        return stem.split(Regex("\\s+")).joinToString(" ") { word ->
            word.replaceFirstChar { ch -> ch.uppercaseChar() }
        }
    }

    private fun deriveDescriptionFromBody(body: String, fallbackName: String?): String {
        val lines = body.lines()
        val paragraphLines = ArrayList<String>()
        var inCodeFence = false
        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("```")) {
                inCodeFence = !inCodeFence
                if (paragraphLines.isNotEmpty()) break
                continue
            }
            if (inCodeFence) continue
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("---")) {
                if (paragraphLines.isNotEmpty()) break
                continue
            }
            val cleaned = trimmed.removePrefix("- ").removePrefix("* ").trim()
            if (cleaned.isNotEmpty()) {
                paragraphLines.add(cleaned)
            }
        }
        if (paragraphLines.isNotEmpty()) {
            val joined = paragraphLines.joinToString(" ")
            return if (joined.length > 200) joined.take(197).trimEnd() + "..." else joined
        }
        return if (!fallbackName.isNullOrBlank()) "Skill imported from $fallbackName." else ""
    }

    /** File entry inside a user-picked skills folder. */
    data class FolderSkillFile(
        val fileName: String,
        val content: String,
    )

    /**
     * Imports all `.md` files from [files] into [current] as disabled [SkillKind.CUSTOM] skills.
     * Existing skills matching the same [SpokeSkill.folderFileName] are updated in place (and disabled);
     * new files are added as disabled custom skills linked to their [FolderSkillFile.fileName].
     */
    fun importFolderSkills(
        current: List<SpokeSkill>,
        files: List<FolderSkillFile>,
    ): List<SpokeSkill> {
        var result = current
        for (file in files.sortedBy { it.fileName.lowercase() }) {
            val cleanFileName = file.fileName.trim()
            if (cleanFileName.isEmpty() || !cleanFileName.endsWith(".md", ignoreCase = true)) continue
            val parsed = parseMarkdownSkill(file.content, fileName = cleanFileName)
            val body = parsed.body.ifBlank { file.content.trim() }
            if (body.isEmpty()) continue
            val name = parsed.name.ifBlank { deriveNameFromHeadingOrFile(body, cleanFileName) }
            val description = parsed.description.ifBlank { deriveDescriptionFromBody(body, name) }
            val existing = result.firstOrNull {
                it.folderFileName?.equals(cleanFileName, ignoreCase = true) == true
            }
            result = if (existing != null) {
                updateSkill(
                    current = result,
                    id = existing.id,
                    name = name,
                    description = description,
                    body = body,
                    folderFileName = cleanFileName,
                ).getOrDefault(result).map {
                    if (it.id == existing.id) it.copy(enabled = false, apiOnly = false) else it
                }
            } else {
                addCustomSkill(
                    current = result,
                    name = name,
                    description = description,
                    body = body,
                    enabled = false,
                    folderFileName = cleanFileName,
                ).getOrDefault(result)
            }
        }
        return result
    }

    /** Canonical markdown filename for a skill inside a skills folder. */
    fun targetFolderFileName(skill: SpokeSkill): String =
        skill.folderFileName?.takeIf { it.isNotBlank() }
            ?: "${normalizeFunctionName(skill.name).ifBlank { "custom_skill" }}.md"

    private fun unquoteYamlValue(value: String): String {
        if (value.length >= 2) {
            val first = value.first()
            val last = value.last()
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length - 1).trim()
            }
        }
        return value
    }
}
