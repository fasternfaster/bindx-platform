package org.bindx.manager.marketplace

import java.net.URLEncoder
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.ModelVariant
import org.bindx.manager.ui.model.PackageFile
import org.bindx.runtime.engine.HardwareAssetMatrix
import org.json.JSONArray
import org.json.JSONObject

/** One row in the download manifest editor. */
data class ManifestPick(
    val path: String,
    val sizeBytes: Long = 0L,
    val checked: Boolean = true,
)

enum class LiveModality(val label: String, val pipelineTag: String) {
    TEXT("Text", "text-generation"),
    VISION("Multi", "image-text-to-text"),
    STT("Speech-to-text", "automatic-speech-recognition"),
    TTS("Text-to-speech", "text-to-speech"),
}

enum class LiveFormat(val label: String) {
    GGUF("GGUF"),
    LITERT("LiteRT"),
    WHISPER("Whisper"),
    SHERPA("Sherpa"),
    PIPER("Piper"),
    LFM3("LFM3"),
    ALL("All"),
}

enum class LiveSort(val label: String, val parameter: String) {
    DOWNLOADS("Downloads", "downloads"),
    LIKES("Likes", "likes"),
    MODIFIED("Updated", "lastModified"),
    TRENDING("Trending", "trendingScore"),
}

/** One Hub list request. Modality and format are a single AND, which is what the server supports. */
data class LiveQuery(
    val modality: LiveModality = LiveModality.TEXT,
    val format: LiveFormat = LiveFormat.GGUF,
    val search: String = "",
    val sort: LiveSort = LiveSort.DOWNLOADS,
    val ascending: Boolean = false,
)

internal data class HubListItem(
    val id: String,
    val downloads: Int,
    val likes: Int,
    val pipelineTag: String,
    val files: List<String> = emptyList(),
)

data class LivePage(
    val models: List<CatalogModel>,
    val nextUrl: String?,
)

/** One-page Hub browse. The server sorts and pages. File names come back on the same response. */
internal object HubSearch {
    const val PAGE_SIZE = 25

    fun formatsFor(modality: LiveModality): List<LiveFormat> = when (modality) {
        LiveModality.TEXT -> listOf(LiveFormat.GGUF, LiveFormat.LITERT, LiveFormat.ALL)
        LiveModality.VISION -> listOf(LiveFormat.GGUF, LiveFormat.LITERT, LiveFormat.LFM3, LiveFormat.ALL)
        LiveModality.STT -> listOf(LiveFormat.WHISPER, LiveFormat.SHERPA, LiveFormat.ALL)
        LiveModality.TTS -> listOf(LiveFormat.PIPER, LiveFormat.LFM3, LiveFormat.ALL)
    }

    fun withModality(query: LiveQuery, modality: LiveModality): LiveQuery {
        val allowed = formatsFor(modality)
        val format = if (query.format in allowed) query.format else allowed.first()
        return query.copy(modality = modality, format = format)
    }

    fun pageUrl(query: LiveQuery): String {
        // LFM3 Omni and Audio are tagged any-to-any. The Multi tab's LFM3 chip asks for that tag.
        val pipeline = if (query.format == LiveFormat.LFM3 && query.modality == LiveModality.VISION) {
            "any-to-any"
        } else {
            query.modality.pipelineTag
        }
        val params = mutableListOf("pipeline_tag=${encode(pipeline)}")
        when (query.format) {
            LiveFormat.GGUF -> params += "filter=gguf"
            LiveFormat.LITERT -> params += "filter=litertlm"
            LiveFormat.WHISPER -> params += "filter=${encode("whisper.cpp")}"
            LiveFormat.SHERPA -> params += "filter=sherpa-onnx"
            LiveFormat.PIPER -> params += "filter=piper"
            LiveFormat.LFM3 -> params += "filter=gguf"
            LiveFormat.ALL -> Unit
        }
        val search = buildList {
            if (query.format == LiveFormat.LFM3) add("LFM3")
            val typed = query.search.trim()
            if (typed.isNotEmpty()) add(typed)
        }
        if (search.isNotEmpty()) params += "search=${encode(search.joinToString(" "))}"
        params += "sort=${query.sort.parameter}"
        params += "direction=${if (query.ascending) 1 else -1}"
        params += "limit=$PAGE_SIZE"
        params += "full=true"
        return "https://huggingface.co/api/models?${params.joinToString("&")}"
    }

    fun nextUrl(linkHeader: String?): String? {
        if (linkHeader.isNullOrBlank()) return null
        for (part in linkHeader.split(',')) {
            val relNext = part.contains("rel=\"next\"") || part.contains("rel=next")
            if (!relNext) continue
            val start = part.indexOf('<')
            val end = part.indexOf('>')
            if (start >= 0 && end > start) return part.substring(start + 1, end).trim()
        }
        return null
    }

    fun detailUrl(repoId: String): String = "https://huggingface.co/api/models/${repoId.trim().trim('/')}"

    fun resolveUrl(repoId: String, path: String): String {
        val encoded = path.split('/').joinToString("/") { encode(it) }
        return "https://huggingface.co/$repoId/resolve/main/$encoded"
    }

    fun parseList(json: String): List<HubListItem> {
        val array = JSONArray(json)
        val items = mutableListOf<HubListItem>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id")
            if (id.isBlank()) continue
            items += HubListItem(
                id = id,
                downloads = obj.optInt("downloads", 0),
                likes = obj.optInt("likes", 0),
                pipelineTag = obj.optString("pipeline_tag"),
                files = siblingNames(obj),
            )
        }
        return items
    }

    fun toCatalog(item: HubListItem, deviceSoc: String, verified: Boolean): CatalogModel {
        val variants = liveVariants(item.id, item.files, deviceSoc)
        val selected = variants.firstOrNull { it.isDefault } ?: variants.firstOrNull()
        val modality = modalityCode(item.pipelineTag)
        return CatalogModel(
            id = item.id.replace("/", "-"),
            name = item.id.substringAfter('/').replace("-GGUF", "", ignoreCase = true),
            modalityCode = modality,
            tier = "",
            sizeText = selected?.sizeText.orEmpty(),
            description = "",
            downloadUrl = selected?.downloadUrl.orEmpty(),
            packageFiles = selected?.packageFiles.orEmpty(),
            verifiedContext = 0,
            author = item.id.substringBefore('/', ""),
            hfRepo = item.id,
            variants = variants,
            verified = verified,
            confirmDownload = !verified,
        )
    }

    /** Files proposed for [variant], before the repository tree is read. */
    fun initialManifest(variant: ModelVariant): List<ManifestPick> {
        val picks = mutableListOf<ManifestPick>()
        val own = repoPath(variant.downloadUrl)
        if (own.isNotEmpty()) {
            val sized = if (variant.packageFiles.isEmpty()) variant.sizeBytes else 0L
            picks += ManifestPick(own, sized, true)
        }
        for (file in variant.packageFiles) {
            val path = file.path.ifBlank { repoPath(file.downloadUrl) }
            if (path.isNotEmpty() && picks.none { it.path == path }) {
                picks += ManifestPick(path, file.sizeBytes, true)
            }
        }
        return picks
    }

    /**
     * Every repository file. The quant's package is checked. [confident] is false when a
     * split is missing a part or the weight index could not be resolved.
     */
    fun manifestDraft(
        variant: ModelVariant,
        files: List<RepoFile>,
        weightMaps: Map<String, List<String>> = emptyMap(),
    ): Pair<List<ManifestPick>, Boolean> {
        if (files.isEmpty()) return initialManifest(variant) to true
        val planned = PackageManifest.plan(files, weightMaps)
        val primary = repoPath(variant.downloadUrl)
        val match = planned.firstOrNull { it.primary == primary }
            ?: planned.firstOrNull { it.label == variant.quant }
        val checked = match?.paths?.toSet() ?: variantPaths(variant).toSet()
        val rows = mutableListOf<ManifestPick>()
        val seen = mutableSetOf<String>()
        val ordered = files.sortedWith(compareByDescending<RepoFile> { it.path in checked }.thenBy { it.path })
        for (file in ordered) {
            rows += ManifestPick(file.path, file.sizeBytes, file.path in checked)
            seen += file.path
        }
        for (path in checked) {
            if (path !in seen) rows += ManifestPick(path, 0L, true)
        }
        return rows to (match?.confident ?: true)
    }

    /** The files the user left checked, with the original weight kept as the primary when it is still checked. */
    fun applyManifest(variant: ModelVariant, repoId: String, picks: List<ManifestPick>): ModelVariant {
        val picked = picks.filter { it.checked }
        if (picked.isEmpty()) return variant
        val previous = repoPath(variant.downloadUrl)
        val primary = picked.firstOrNull { it.path == previous }
            ?: picked.firstOrNull { isManifestWeight(it.path) }
            ?: picked.first()
        val bytes = picked.sumOf { it.sizeBytes }
        val same = picked.map { it.path }.toSet() == variantPaths(variant).toSet()
        return variant.copy(
            downloadUrl = urlFor(repoId, primary.path, variant),
            sizeBytes = if (bytes > 0L) bytes else if (same) variant.sizeBytes else 0L,
            sizeText = if (bytes > 0L) sizeText(bytes) else if (same) variant.sizeText else "",
            packageFiles = picked.map { file ->
                PackageFile(file.path, urlFor(repoId, file.path, variant), file.sizeBytes)
            },
        )
    }

    fun treeUrl(repoId: String): String =
        "https://huggingface.co/api/models/${repoId.trim().trim('/')}/tree/main?recursive=1"

    /** File sizes from a Hub tree response. The list endpoint's siblings have names and no byte size. */
    fun parseTreeSizes(json: String): Map<String, Long> {
        val array = JSONArray(json)
        val sizes = linkedMapOf<String, Long>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            if (obj.optString("type") != "file") continue
            val path = obj.optString("path")
            val size = obj.optLong("size", 0L)
            if (path.isNotEmpty() && size > 0L) sizes[path] = size
        }
        return sizes
    }

    /**
     * A GGUF quant shows the sum of its weight shards. An mmproj beside it is not added.
     * LiteRT and GGML show that file. A file marked other chip follows the same rule:
     * a GGUF still sums its shards, and any other weight shows that file.
     * Any other pack shows the sum of its files.
     * Paths the tree did not return stay blank. Each companion keeps its own size.
     */
    fun applyFileSizes(variants: List<ModelVariant>, sizes: Map<String, Long>): List<ModelVariant> {
        if (sizes.isEmpty()) return variants
        return variants.map { variant ->
            val own = repoPath(variant.downloadUrl)
            val ownSize = sizes[own] ?: 0L
            val stamped = withFileSizes(variant.packageFiles, sizes)
            val sized = if (stamped == variant.packageFiles) variant else variant.copy(packageFiles = stamped)
            val total = when {
                sized.format == "GGUF" || (sized.format == "other chip" && isGgufLeaf(own.substringAfterLast('/').lowercase())) ->
                    weightShardBytes(own, sized, sizes)
                sized.format == "LiteRT" || sized.format == "GGML" || sized.format == "other chip" -> ownSize
                else -> {
                    val paths = buildList {
                        if (own.isNotEmpty()) add(own)
                        sized.packageFiles.forEach { file ->
                            val path = file.path.ifBlank { repoPath(file.downloadUrl) }
                            if (path.isNotEmpty()) add(path)
                        }
                    }.distinct()
                    paths.sumOf { sizes[it] ?: 0L }
                }
            }
            if (total <= 0L) sized else sized.copy(sizeBytes = total, sizeText = sizeText(total))
        }
    }

    fun weightBytes(variant: ModelVariant): Long {
        if (variant.sizeBytes > 0L) return variant.sizeBytes
        return parseSizeLabel(variant.sizeText)
    }

    /** Bytes to show as the download total. Prefers the selected file, then the label such as "5.4 GB". */
    fun catalogBytes(model: CatalogModel): Long {
        val matched = model.variants.firstOrNull { it.downloadUrl.isNotBlank() && it.downloadUrl == model.downloadUrl }
        val fromVariant = matched?.let { weightBytes(it) } ?: 0L
        if (fromVariant > 0L) return fromVariant
        val files = model.packageFiles.sumOf { it.sizeBytes }
        if (files > 0L) return files
        return weightBytes(ModelVariant(quant = "", format = "", sizeText = model.sizeText))
    }

    /** Low and high file sizes. One size returns that size. None returns an empty string. */
    fun sizeRangeLabel(variants: List<ModelVariant>): String {
        val weights = variants.map { weightBytes(it) }.filter { it > 0L }.distinct().sorted()
        return when (weights.size) {
            0 -> ""
            1 -> sizeText(weights.first())
            else -> "${sizeText(weights.first())} – ${sizeText(weights.last())}"
        }
    }

    /** The card shows [sizeRangeLabel]. RAM uses the smaller file until the user picks a quant. */
    fun cardWeightBytes(variants: List<ModelVariant>, selected: ModelVariant, userPicked: Boolean): Long {
        if (userPicked) return weightBytes(selected)
        return variants.map { weightBytes(it) }.filter { it > 0L }.minOrNull() ?: weightBytes(selected)
    }

    /** True when the selected package is larger than this phone's RAM. Equal sizes are not over. */
    fun overDeviceRam(packageBytes: Long, ramBytes: Long): Boolean =
        packageBytes > 0L && ramBytes > 0L && packageBytes > ramBytes

    /**
     * Marks one variant Recommended.
     * A known size above [ramBytes] loses when any other file fits.
     * When that pick is a LiteRT-LM file or a binary, a path that names this phone's SoC wins over one that does not.
     */
    fun markRecommended(
        variants: List<ModelVariant>,
        deviceSoc: String,
        ramBytes: Long = Long.MAX_VALUE,
    ): List<ModelVariant> {
        if (variants.isEmpty()) return variants
        val index = recommendIndex(variants, deviceSoc, ramBytes)
        if (variants.indices.all { variants[it].isDefault == (it == index) }) return variants
        return variants.mapIndexed { i, variant ->
            if (variant.isDefault == (i == index)) variant else variant.copy(isDefault = i == index)
        }
    }

    /** File name, and the folder when [path] is nested. A root file has no folder. */
    /** The mmproj [PackageManifest.pairedProjectorPaths] selects for this quant. */
    fun projectorCompanion(variant: ModelVariant): PackageFile? {
        val files = variant.packageFiles.filter { file ->
            GgufMetadata.isMmprojPath(file.path.ifBlank { repoPath(file.downloadUrl) })
        }
        if (files.isEmpty()) return null
        val weight = repoPath(variant.downloadUrl).ifBlank { variant.quant }
        val chosen = PackageManifest.pairedProjectorPaths(
            weight,
            files.map { it.path.ifBlank { repoPath(it.downloadUrl) } },
        ).toSet()
        return files.firstOrNull { (it.path.ifBlank { repoPath(it.downloadUrl) }) in chosen }
    }

    /** Weight first, then companions. A quant with only the weight still lists that file. */
    fun detailPackageFiles(variant: ModelVariant): List<PackageFile> {
        val weightPath = repoPath(variant.downloadUrl)
        val weight = when {
            weightPath.isNotEmpty() && !GgufMetadata.isMmprojPath(weightPath) ->
                listOf(PackageFile(weightPath, variant.downloadUrl, primaryWeightBytes(variant, weightPath)))
            variant.packageFiles.isEmpty() && variant.downloadUrl.isNotBlank() -> {
                val name = variant.downloadUrl.substringBefore('?').substringBefore('#').substringAfterLast('/')
                if (name.isEmpty()) emptyList() else listOf(PackageFile(name, variant.downloadUrl, weightBytes(variant)))
            }
            else -> emptyList()
        }
        val rest = variant.packageFiles.filter { file ->
            val path = file.path.ifBlank { repoPath(file.downloadUrl) }
            weight.none { it.path == path }
        }
        return weight + rest
    }

    /** Tree sizes replace a blank or summed row. A path the tree did not return keeps its size. */
    fun withFileSizes(files: List<PackageFile>, sizes: Map<String, Long>): List<PackageFile> {
        if (sizes.isEmpty() || files.isEmpty()) return files
        return files.map { file ->
            val path = file.path.ifBlank { repoPath(file.downloadUrl) }
            val bytes = sizes[path] ?: 0L
            if (bytes > 0L && file.sizeBytes != bytes) file.copy(sizeBytes = bytes) else file
        }
    }

    /** The weight file's own size. A lone file uses the quant total. A pack does not. */
    private fun primaryWeightBytes(variant: ModelVariant, weightPath: String): Long {
        val listed = variant.packageFiles.firstOrNull { file ->
            val path = file.path.ifBlank { repoPath(file.downloadUrl) }
            path == weightPath && file.sizeBytes > 0L
        }
        if (listed != null) return listed.sizeBytes
        if (variant.packageFiles.isEmpty()) return weightBytes(variant)
        return 0L
    }

    fun fileNameAndFolder(path: String): Pair<String, String?> {
        val relative = if ("://" in path) repoPath(path).ifBlank { path.substringAfterLast('/') } else path
        val slash = relative.lastIndexOf('/')
        if (slash <= 0) return relative to null
        return relative.substring(slash + 1) to relative.substring(0, slash)
    }

    fun sizeText(bytes: Long): String {
        if (bytes <= 0L) return ""
        val gib = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        if (gib >= 1.0) return String.format(java.util.Locale.US, "%.1f GB", gib)
        val mib = bytes.toDouble() / (1024.0 * 1024.0)
        if (mib >= 1.0) return String.format(java.util.Locale.US, "%.0f MB", mib)
        return String.format(java.util.Locale.US, "%.0f KB", bytes.toDouble() / 1024.0)
    }

    fun repoPath(downloadUrl: String): String {
        val marker = "/resolve/main/"
        val start = downloadUrl.indexOf(marker)
        if (start < 0) return ""
        return try {
            java.net.URLDecoder.decode(downloadUrl.substring(start + marker.length), "UTF-8")
        } catch (_: Exception) {
            ""
        }
    }

    private fun siblingNames(obj: JSONObject): List<String> {
        val siblings = obj.optJSONArray("siblings") ?: return emptyList()
        val names = mutableListOf<String>()
        for (i in 0 until siblings.length()) {
            val name = siblings.optJSONObject(i)?.optString("rfilename").orEmpty()
            if (name.isNotEmpty()) names += name
        }
        return names
    }

    private fun modalityCode(pipelineTag: String): String = when (pipelineTag) {
        "any-to-any", "image-text-to-text" -> "MULTIMODAL"
        "automatic-speech-recognition" -> ModalityCompatibility.STT
        "text-to-speech" -> ModalityCompatibility.TTS
        else -> ModalityCompatibility.TEXT
    }

    private fun liveVariants(repoId: String, files: List<String>, deviceSoc: String): List<ModelVariant> {
        val variants = mutableListOf<ModelVariant>()
        val planned = PackageManifest.plan(files.map { RepoFile(it) })
        for (pack in planned) {
            val otherChip = pack.format == "GGUF" && ModalityCompatibility.namesOtherChip(pack.primary, deviceSoc)
            variants += ModelVariant(
                quant = pack.label,
                format = if (otherChip) "other chip" else pack.format,
                sizeText = "",
                downloadUrl = resolveUrl(repoId, pack.primary),
                packageFiles = pack.companions.map { PackageFile(it, resolveUrl(repoId, it)) },
            )
        }
        val litert = files.filter { it.lowercase().substringAfterLast('/').endsWith(".litertlm") }
        val litertLabels = quantLabels(litert)
        litert.forEachIndexed { index, path ->
            val otherChip = ModalityCompatibility.namesOtherChip(path, deviceSoc)
            variants += ModelVariant(
                quant = litertLabels[index],
                format = if (otherChip) "other chip" else "LiteRT",
                sizeText = "",
                downloadUrl = resolveUrl(repoId, path),
            )
        }
        val ggml = files.filter { path ->
            val leaf = path.substringAfterLast('/').lowercase()
            leaf.startsWith("ggml-") && leaf.endsWith(".bin")
        }
        val ggmlLabels = quantLabels(ggml)
        ggml.forEachIndexed { index, path ->
            variants += ModelVariant(
                quant = ggmlLabels[index],
                format = "GGML",
                sizeText = "",
                downloadUrl = resolveUrl(repoId, path),
            )
        }
        addDirectoryPacks(repoId, files, variants)
        if (variants.isEmpty()) return variants
        return markRecommended(variants, deviceSoc)
    }

    private fun addDirectoryPacks(repoId: String, files: List<String>, variants: MutableList<ModelVariant>) {
        val byDir = files.groupBy { path ->
            val slash = path.lastIndexOf('/')
            if (slash < 0) "" else path.substring(0, slash)
        }
        for ((_, paths) in byDir) {
            val bases = paths.associateBy { it.substringAfterLast('/').lowercase() }
            val piperWeights = bases.keys.filter { it.endsWith(".onnx") && !it.endsWith(".onnx.json") }
            for (weight in piperWeights) {
                val sidecar = bases["${weight.removeSuffix(".onnx")}.onnx.json"] ?: continue
                val weightPath = bases.getValue(weight)
                variants += ModelVariant(
                    quant = "Piper",
                    format = "ONNX",
                    sizeText = "",
                    downloadUrl = resolveUrl(repoId, weightPath),
                    packageFiles = listOf(
                        PackageFile(weightPath, resolveUrl(repoId, weightPath)),
                        PackageFile(sidecar, resolveUrl(repoId, sidecar)),
                    ),
                )
            }
            val leaves = bases.keys.toList()
            val sherpa = leaves.any { it.endsWith(".onnx") && "encoder" in it } &&
                leaves.any { it.endsWith(".onnx") && "decoder" in it } &&
                leaves.any { it.endsWith(".onnx") && "joiner" in it } &&
                leaves.any { it == "tokens.txt" || (it.startsWith("tokens") && !it.endsWith(".onnx") && !it.endsWith(".json")) }
            if (sherpa) {
                val pack = paths.filter { path ->
                    val leaf = path.substringAfterLast('/').lowercase()
                    leaf == "tokens.txt" || leaf.startsWith("tokens") ||
                        (leaf.endsWith(".onnx") && ("encoder" in leaf || "decoder" in leaf || "joiner" in leaf))
                }
                val first = pack.first()
                variants += ModelVariant(
                    quant = "Sherpa",
                    format = "ONNX",
                    sizeText = "",
                    downloadUrl = resolveUrl(repoId, first),
                    packageFiles = pack.map { PackageFile(it, resolveUrl(repoId, it)) },
                )
            }
        }
    }

    private fun quantLabels(paths: List<String>): List<String> {
        val raw = paths.map { quantLabel(it) }
        return raw.mapIndexed { index, label ->
            if (raw.count { it == label } == 1) label else "$label ${index + 1}"
        }
    }

    private fun quantLabel(path: String): String {
        val leaf = path.substringAfterLast('/')
        val match = QUANT.find(leaf.lowercase()) ?: return leaf
        return match.value.uppercase()
    }

    private fun parseSizeLabel(sizeText: String): Long {
        val clean = sizeText.trim().uppercase()
        return when {
            clean.endsWith("GB") -> {
                val num = clean.removeSuffix("GB").trim().toDoubleOrNull() ?: return 0L
                (num * 1024.0 * 1024.0 * 1024.0).toLong()
            }
            clean.endsWith("MB") -> {
                val num = clean.removeSuffix("MB").trim().toDoubleOrNull() ?: return 0L
                (num * 1024.0 * 1024.0).toLong()
            }
            clean.endsWith("KB") -> {
                val num = clean.removeSuffix("KB").trim().toDoubleOrNull() ?: return 0L
                (num * 1024.0).toLong()
            }
            else -> 0L
        }
    }

    private fun recommendIndex(variants: List<ModelVariant>, deviceSoc: String, ramBytes: Long): Int {
        val soc = HardwareAssetMatrix.canonicalSocModel(deviceSoc).ifBlank { deviceSoc.trim() }
        val fitting = variants.indices.filter { !overDeviceRam(weightBytes(variants[it]), ramBytes) }
        val pool = if (fitting.isNotEmpty()) fitting else variants.indices.toList()
        val winner = pool.maxByOrNull { recommendationRank(variants[it], soc) } ?: pool.first()
        if (!isChipWeight(variants[winner])) return winner
        val socMatches = pool.filter { index ->
            val variant = variants[index]
            val haystack = variantHaystack(variant)
            isChipWeight(variant) &&
                namesThisSoc(haystack, soc) &&
                !ModalityCompatibility.namesOtherChip(haystack, soc)
        }
        if (socMatches.isEmpty()) return winner
        return socMatches.maxByOrNull { recommendationRank(variants[it], soc) } ?: socMatches.first()
    }

    private fun recommendationRank(variant: ModelVariant, deviceSoc: String): Int {
        if (variant.format == "other chip" || ModalityCompatibility.namesOtherChip(variantHaystack(variant), deviceSoc)) {
            return -1
        }
        return quantNameRank(variant.quant)
    }

    /** LiteRT-LM and `.bin` weights are built per chip. GGUF is not. */
    private fun isChipWeight(variant: ModelVariant): Boolean {
        val format = variant.format.lowercase()
        if (format == "litert" || format == "ggml" || format == "qnn" || format == "bin") return true
        val primary = repoPath(variant.downloadUrl).ifBlank { variant.quant }.substringAfterLast('/').lowercase()
        return primary.endsWith(".litertlm") || primary.endsWith(".tflite") || primary.endsWith(".bin")
    }

    private fun namesThisSoc(haystack: String, deviceSoc: String): Boolean {
        val device = HardwareAssetMatrix.canonicalSocModel(deviceSoc).lowercase()
        if (!SOC_ID.matches(device)) return false
        return device in haystack
    }

    private fun variantHaystack(variant: ModelVariant): String = buildList {
        add(variant.quant)
        add(variant.downloadUrl)
        val path = repoPath(variant.downloadUrl)
        if (path.isNotEmpty()) add(path)
        variant.packageFiles.forEach { file ->
            add(file.path)
            add(file.downloadUrl)
        }
    }.joinToString(" ").lowercase()

    private fun quantNameRank(quant: String): Int {
        val name = quant.lowercase()
        return when {
            "q4_k_m" in name -> 50
            name.startsWith("q4_k") -> 40
            name.startsWith("q5_k") -> 30
            name.startsWith("q4") -> 20
            name.startsWith("q") || name.startsWith("iq") -> 10
            else -> 0
        }
    }

    private fun variantPaths(variant: ModelVariant): Set<String> {
        val own = repoPath(variant.downloadUrl)
        return buildSet {
            if (own.isNotEmpty()) add(own)
            variant.packageFiles.forEach { file ->
                val path = file.path.ifBlank { repoPath(file.downloadUrl) }
                if (path.isNotEmpty()) add(path)
            }
        }
    }

    private fun urlFor(repoId: String, path: String, variant: ModelVariant): String {
        if (repoPath(variant.downloadUrl) == path) return variant.downloadUrl
        variant.packageFiles.firstOrNull { it.path == path || repoPath(it.downloadUrl) == path }?.let { return it.downloadUrl }
        return if (repoId.isNotBlank()) resolveUrl(repoId, path) else ""
    }

    private fun isManifestWeight(path: String): Boolean {
        val leaf = path.substringAfterLast('/').lowercase()
        return isGgufLeaf(leaf) || leaf.endsWith(".safetensors") || leaf.endsWith(".bin") ||
            leaf.endsWith(".litertlm") || leaf.endsWith(".onnx") || leaf.endsWith(".tflite")
    }

    private fun weightShardBytes(own: String, variant: ModelVariant, sizes: Map<String, Long>): Long {
        val paths = linkedSetOf<String>()
        if (isWeightShard(own)) paths += own
        for (file in variant.packageFiles) {
            val path = file.path.ifBlank { repoPath(file.downloadUrl) }
            if (isWeightShard(path)) paths += path
        }
        return paths.sumOf { sizes[it] ?: 0L }
    }

    private fun isWeightShard(path: String): Boolean {
        val leaf = path.substringAfterLast('/').lowercase()
        return isGgufLeaf(leaf) && "mmproj" !in leaf
    }

    private fun isGgufLeaf(leaf: String): Boolean =
        leaf.endsWith(".gguf") || ".gguf.part" in leaf || ".gguf-split-" in leaf

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private val QUANT = Regex("(iq[1-4]_[a-z0-9]+|q[2-8]_(?:k_[a-z0-9]+|[0-9k]+)|bf16|f16|f32)")
    private val SOC_ID = Regex("sm\\d{4}")
}
