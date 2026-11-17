package org.bindx.runtime.storage

/**
 * Folder URI collapse and display paths extracted from [SafModelLoader]. Behavior unchanged.
 */
internal object ModelFolderUris {
    /** JVM-safe decode (android.net.Uri.decode is null in plain unit tests). */
    fun decodeUri(s: String): String = try {
        java.net.URLDecoder.decode(s.replace("+", "%2B"), Charsets.UTF_8.name())
    } catch (_: Exception) {
        s
    }

    fun dedupeFolderUris(uris: Collection<String>): Set<String> {
        val seen = linkedMapOf<String, String>() // display/canonical key -> best URI
        for (uri in uris) {
            if (uri.isBlank()) continue
            val key = normalizeFolderUriKey(uri)
            val existing = seen[key]
            if (existing == null) {
                seen[key] = uri
            } else if (preferContentUri(uri, existing)) {
                seen[key] = uri
            }
        }
        return LinkedHashSet(seen.values)
    }

    fun removeFolderAliases(
        uris: Set<String>,
        targetUri: String,
    ): Set<String> {
        if (targetUri.isBlank()) return uris
        val targetKey = normalizeFolderUriKey(targetUri)
        val targetDisplay = formatDisplayPath(targetUri).trim().lowercase()
        return uris
            .filterNot { uri ->
                if (uri.isBlank()) return@filterNot true
                normalizeFolderUriKey(uri) == targetKey ||
                    formatDisplayPath(uri).trim().lowercase() == targetDisplay
            }.toSet()
    }

    /**
     * UI-facing collapse by [formatDisplayPath] so twins never render even if
     * prefs briefly still hold aliases. Prefers content:// over file://.
     */
    fun dedupeByDisplayLabel(uris: Collection<String>): List<String> {
        val seen = linkedMapOf<String, String>()
        for (uri in uris) {
            if (uri.isBlank()) continue
            val label = formatDisplayPath(uri).trim().lowercase()
            val existing = seen[label]
            if (existing == null) {
                seen[label] = uri
            } else if (preferContentUri(uri, existing)) {
                seen[label] = uri
            }
        }
        return seen.values.toList()
    }

    fun folderDisplayKeys(uris: Collection<String>): Set<String> = uris.filter { it.isNotBlank() }.map { normalizeFolderUriKey(it) }.toSet()

    fun preferContentUri(
        candidate: String,
        incumbent: String,
    ): Boolean {
        val candContent = candidate.startsWith("content://", ignoreCase = true)
        val incContent = incumbent.startsWith("content://", ignoreCase = true)
        return candContent && !incContent
    }

    /** Key by canonical/display path for ALL schemes so file:// + content:// twins collapse. */
    fun normalizeFolderUriKey(uriStr: String): String {
        val canon = getCanonicalPath(uriStr).trim().lowercase()
        if (canon.isNotBlank()) return "path:$canon"
        val display = formatDisplayPath(uriStr).trim().lowercase()
        if (display.isNotBlank()) return "display:$display"
        return decodeUri(uriStr).trim().trimEnd('/').lowercase()
    }

    fun formatDisplayPath(uriString: String): String {
        val decoded = decodeUri(uriString)
        return when {
            decoded.startsWith("content://") -> {
                val docPart =
                    decoded.substringAfter("/document/", "").ifEmpty {
                        decoded.substringAfter("/tree/", "")
                    }
                if (docPart.contains(":")) {
                    val volume = docPart.substringBefore(":")
                    val relPath = docPart.substringAfter(":").trimStart('/')
                    val volumePrefix = if (volume.equals("primary", ignoreCase = true)) "Internal Storage" else "SD Card"
                    if (relPath.isNotEmpty()) "$volumePrefix/$relPath" else volumePrefix
                } else {
                    decoded.substringAfterLast("/")
                }
            }

            decoded.startsWith("file://") -> {
                val path = decoded.removePrefix("file://")
                val clean =
                    when {
                        path.startsWith("/storage/emulated/0/") -> path.removePrefix("/storage/emulated/0/")
                        path.startsWith("/sdcard/") -> path.removePrefix("/sdcard/")
                        else -> path.trimStart('/')
                    }
                "Internal Storage/$clean"
            }

            else -> {
                decoded
            }
        }
    }

    fun getCanonicalPath(uriStr: String): String {
        val decoded = decodeUri(uriStr).trim()
        val raw =
            when {
                decoded.startsWith("content://") -> {
                    val doc =
                        decoded.substringAfter("/document/", "").ifEmpty {
                            decoded.substringAfter("/tree/", "")
                        }
                    if (doc.contains(":")) {
                        doc.substringAfter(":")
                    } else {
                        doc.substringAfterLast("/")
                    }
                }

                decoded.startsWith("file://") || decoded.startsWith("/") -> {
                    decoded
                        .removePrefix("file://")
                        .replace("/storage/emulated/0/", "")
                        .replace("/sdcard/", "")
                }

                else -> {
                    decoded
                }
            }
        return raw.trim('/')
    }

    fun isModelInFolder(
        modelFileUri: String,
        folderUri: String,
    ): Boolean {
        val decModel = decodeUri(modelFileUri).trim()
        val decFolder = decodeUri(folderUri).trim()

        // 1. Direct prefix match after decode
        val cleanFolder = decFolder.trimEnd('/')
        if (decModel.startsWith("$cleanFolder/")) return true
        if (decModel.startsWith(cleanFolder)) return true

        // 2. Canonical relative path match
        val modelCanon = getCanonicalPath(decModel)
        val folderCanon = getCanonicalPath(decFolder)
        val modelDirCanon = modelCanon.substringBeforeLast('/', "")

        if (folderCanon.isNotBlank()) {
            // Exact directory match or subdirectory
            if (modelDirCanon == folderCanon || modelDirCanon.startsWith("$folderCanon/")) {
                return true
            }
            // Match if model directory ends with folder relative path (e.g. Documents/LLM Models matching LLM Models)
            if (modelDirCanon.endsWith("/$folderCanon") || modelDirCanon == folderCanon) {
                return true
            }
            // Or if folder base name matches model directory leaf (e.g. LLM Models)
            val folderBase = folderCanon.substringAfterLast('/')
            if (folderBase.isNotBlank() && modelDirCanon.endsWith("/$folderBase")) {
                return true
            }
        }

        return false
    }

    fun extractParentDirName(uriOrPath: String): String? {
        val decoded = decodeUri(uriOrPath).trimEnd('/')
        val lastSlash = decoded.lastIndexOf('/')
        if (lastSlash <= 0) return null
        val withoutFile = decoded.substring(0, lastSlash)
        val parentSlash = withoutFile.lastIndexOf('/')
        val raw = if (parentSlash >= 0) withoutFile.substring(parentSlash + 1) else withoutFile
        val clean = raw.substringAfterLast(':')
        return clean.takeIf {
            it.isNotBlank() &&
                !it.equals("LLM Models", ignoreCase = true) &&
                !it.equals("Documents", ignoreCase = true) &&
                !it.equals("Download", ignoreCase = true) &&
                !it.equals("Downloads", ignoreCase = true) &&
                !it.equals("primary", ignoreCase = true)
        }
    }

    fun extractDirKey(uriOrPath: String): String {
        val decoded = decodeUri(uriOrPath).trimEnd('/')
        val lastSlash = decoded.lastIndexOf('/')
        return if (lastSlash > 0) decoded.substring(0, lastSlash) else ""
    }

    /**
     * Folder URI for one scanned file.
     *
     * A storage-framework document id percent-encodes its slashes
     * (`primary%3A…%2Ffolder%2Ffile.bin`). Cutting on the raw `/` stops at `/document`,
     * so every pack in the tree was stored as the same URI. Drop the file segment of the
     * document id and leave the encoding intact.
     */
    fun parentDirectoryUri(uriOrPath: String): String {
        val trimmed = uriOrPath.trim().trimEnd('/', '\\')
        if (trimmed.isEmpty()) return trimmed
        val marker = "/document/"
        val documentAt = trimmed.lastIndexOf(marker)
        if (documentAt >= 0) {
            val docId = trimmed.substring(documentAt + marker.length)
            val cut = docId.lowercase().lastIndexOf("%2f")
            if (cut > 0) {
                return trimmed.substring(0, documentAt + marker.length) + docId.substring(0, cut)
            }
        }
        val slash = maxOf(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'))
        if (slash <= 0) return trimmed
        return trimmed.substring(0, slash)
    }
}
