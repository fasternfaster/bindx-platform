package org.bindx.runtime.common.ui

import java.util.Locale

/**
 * Data-agnostic utilities for normalizing, grouping, and resolving neural TTS voice prompts.
 * Strictly avoids hardcoding voice names or locales.
 */
object VoiceNames {

    /**
     * Normalizes and groups a list of discovered voice names dynamically:
     * 1. Strips file extensions (.bin, .safetensors).
     * 2. Normalizes 'default' or 'default-voice' variants into "Default (US)".
     * 3. Capitalizes the first character and attaches "(US)" to plain names lacking a locale tag.
     *    A name of several words keeps its spaces. A later pass keeps those spaces so the
     *    file lookup still matches the filename.
     * 4. Deduplicates.
     * 5. Groups:
     *    - "Default*" first
     *    - All "(US)" voices alphabetically
     *    - All "(UK)" voices alphabetically
     *    - All other voices alphabetically
     */
    fun normalizeAndGroup(rawVoices: List<String>): List<String> {
        if (rawVoices.isEmpty()) return emptyList()

        val normalized = rawVoices.mapNotNull { raw ->
            val clean = raw.trim()
                .removeSuffix(".safetensors")
                .removeSuffix(".bin")
                .trim()
            if (clean.isBlank()) return@mapNotNull null

            when {
                clean.equals("default", ignoreCase = true) ||
                    clean.equals("default-voice", ignoreCase = true) ||
                    clean.equals("default (us)", ignoreCase = true) -> "Default (US)"

                clean.contains("(") && clean.contains(")") -> {
                    // Already has locale suffix like "Delia (US)" or "Morwenna of the Deep (US)".
                    // Keep spaces. Replacing them with hyphens misses the file on disk.
                    val prefix = clean.substringBefore("(").trim()
                    val tag = clean.substringAfter("(").substringBefore(")").trim().uppercase(Locale.US)
                    if (prefix.isBlank() || tag.isBlank()) return@mapNotNull null
                    val capPrefix = prefix.replaceFirstChar {
                        if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
                    }
                    "$capPrefix ($tag)"
                }

                else -> {
                    // Plain name like "aria", "zoey" -> "Aria (US)"
                    val cap = clean.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
                    "$cap (US)"
                }
            }
        }.distinct()

        val defaultList = normalized.filter { it.startsWith("Default", ignoreCase = true) }
        val usList = normalized.filter { !it.startsWith("Default", ignoreCase = true) && it.endsWith("(US)", ignoreCase = true) }.sorted()
        val ukList = normalized.filter { !it.startsWith("Default", ignoreCase = true) && it.endsWith("(UK)", ignoreCase = true) }.sorted()
        val otherList = normalized.filter {
            !it.startsWith("Default", ignoreCase = true) &&
                !it.endsWith("(US)", ignoreCase = true) &&
                !it.endsWith("(UK)", ignoreCase = true)
        }.sorted()

        return defaultList + usList + ukList + otherList
    }

    /**
     * Given a requested voice label (e.g. "Delia (US)", "Default (US)", "aria"),
     * returns candidate base names for matching files on disk.
     * A hyphenated label also tries the same words separated by spaces.
     */
    fun candidateFilenames(voiceLabel: String): List<String> {
        val clean = voiceLabel.trim()
            .removeSuffix(".safetensors")
            .removeSuffix(".bin")
            .trim()
        if (clean.isBlank()) return listOf("default-voice", "default")

        val candidates = linkedSetOf<String>()
        candidates.add(clean)

        if (clean.equals("default (us)", ignoreCase = true) || clean.equals("default", ignoreCase = true)) {
            candidates.add("default-voice")
            candidates.add("default")
            candidates.add("Default (US)")
            return candidates.toList()
        }

        if (clean.contains("(") && clean.contains(")")) {
            val baseName = clean.substringBefore("(").trim()
            val lowerBase = baseName.lowercase(Locale.US)
            candidates.add(baseName)
            candidates.add(lowerBase)
            if (baseName.contains('-')) {
                val spaced = baseName.replace('-', ' ')
                candidates.add(spaced)
                candidates.add(spaced.lowercase(Locale.US))
            }
            val tag = clean.substringAfter("(").substringBefore(")").trim().lowercase(Locale.US)
            candidates.add("$baseName-$tag")
            candidates.add("$lowerBase-$tag")
            candidates.add("${baseName}_$tag")
            candidates.add("${lowerBase}_$tag")
        }

        candidates.add(clean.lowercase(Locale.US))
        return candidates.toList()
    }

    /**
     * Fallback search for local voice files in standard external storage directories.
     */
    fun findLocalVoices(modelId: String): List<String> {
        val searchPaths = listOf(
            "/sdcard/Documents/LLM Models/$modelId/voices",
            "/sdcard/Download/$modelId/voices",
            "/sdcard/Documents/$modelId/voices",
        )
        for (p in searchPaths) {
            val dir = java.io.File(p)
            if (dir.exists() && dir.isDirectory) {
                val found = dir.listFiles()?.filter {
                    (it.name.endsWith(".safetensors", ignoreCase = true) || it.name.endsWith(".bin", ignoreCase = true)) && !it.name.startsWith(".")
                }?.map { it.name.substringBeforeLast('.') } ?: emptyList()
                if (found.isNotEmpty()) {
                    return normalizeAndGroup(found)
                }
            }
        }
        return emptyList()
    }
}
