package org.bindx.chat.ui.components

/**
 * Spoke Chat / Inspector image-panel details (`SPOKE-03.9`).
 *
 * Generated images carry a Hub marker:
 * `<!--bindx:image-settings {json} -->` (same JSON as Inspector `appliedParamsJson`).
 * User-uploaded images use camera/gallery/folder labels from [AttachmentItem].
 *
 * Parsing is pure-JVM (no org.json) so unit tests run without Android stubs.
 */
object ImagePanelDetails {
    private val MARKER =
        Regex(
            """<!--\s*bindx:image-settings\s+(\{.*?\})\s*-->""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )

    fun extractJson(markdown: String): String? = MARKER.find(markdown)?.groupValues?.getOrNull(1)

    fun toDisplayLines(markdown: String): List<String> {
        val json = extractJson(markdown) ?: return emptyList()
        return linesFromJson(json)
    }

    fun stripMarkers(markdown: String): String = MARKER.replace(markdown, "").trim()

    fun linesFromJson(json: String): List<String> = buildList {
        intField(json, "steps")?.let { add("Steps: $it") }
        doubleField(json, "cfgScale")?.let { add("CFG scale: ${formatCfg(it)}") }
        longField(json, "seed")?.let { add("Seed: $it") }
        if (hasKey(json, "negativePrompt") || hasKey(json, "steps")) {
            val neg = stringField(json, "negativePrompt")
            add("Negative prompt: " + (neg?.ifBlank { null } ?: "(none)"))
        }
        boolField(json, "inspectAllSteps")?.let { add("Inspect all steps: $it") }
        val w = intField(json, "width") ?: 0
        val h = intField(json, "height") ?: 0
        if (w > 0 && h > 0) add("Size: $w × $h")
    }

    fun linesForUpload(
        sourceKind: String?,
        sourceLabel: String?,
        fileName: String?,
    ): List<String> {
        val kind = sourceKind?.lowercase().orEmpty()
        val source =
            when (kind) {
                "camera" -> "Source: Camera"
                "gallery" -> "Source: Gallery"
                "files" -> "Source: Files"
                else -> null
            }
        val folder = sourceLabel?.trim()?.takeIf { it.isNotEmpty() }?.let { "Folder: $it" }
        val file = fileName?.trim()?.takeIf { it.isNotEmpty() }?.let { "File: $it" }
        return listOfNotNull(source, folder, file)
    }

    private fun hasKey(
        json: String,
        key: String,
    ): Boolean = Regex("\"" + key + """"\s*:""").containsMatchIn(json)

    private fun intField(
        json: String,
        key: String,
    ): Int? = Regex("\"" + key + """"\s*:\s*(-?\d+)""")
        .find(json)
        ?.groupValues
        ?.getOrNull(1)
        ?.toIntOrNull()

    private fun longField(
        json: String,
        key: String,
    ): Long? = Regex("\"" + key + """"\s*:\s*(-?\d+)""")
        .find(json)
        ?.groupValues
        ?.getOrNull(1)
        ?.toLongOrNull()

    private fun doubleField(
        json: String,
        key: String,
    ): Double? = Regex("\"" + key + """"\s*:\s*(-?\d+(?:\.\d+)?)""")
        .find(json)
        ?.groupValues
        ?.getOrNull(1)
        ?.toDoubleOrNull()

    private fun boolField(
        json: String,
        key: String,
    ): Boolean? {
        val m = Regex("\"" + key + """"\s*:\s*(true|false)""", RegexOption.IGNORE_CASE).find(json) ?: return null
        return m.groupValues[1].equals("true", ignoreCase = true)
    }

    private fun stringField(
        json: String,
        key: String,
    ): String? {
        if (Regex("\"" + key + """"\s*:\s*null""").containsMatchIn(json)) return null
        val m = Regex("\"" + key + """"\s*:\s*"((?:\\.|[^"\\])*)"""").find(json) ?: return null
        return m.groupValues[1]
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
    }

    private fun formatCfg(cfg: Double): String = if (cfg == cfg.toLong().toDouble()) {
        cfg.toLong().toString()
    } else {
        String.format(java.util.Locale.US, "%.2f", cfg).trimEnd('0').trimEnd('.')
    }
}
