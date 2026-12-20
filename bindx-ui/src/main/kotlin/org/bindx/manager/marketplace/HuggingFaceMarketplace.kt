package org.bindx.manager.marketplace

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.ModelVariant
import org.json.JSONObject

data class HuggingFaceRepoDetails(
    val repoId: String,
    val downloads: Int = 0,
    val likes: Int = 0,
    val author: String = "",
    val pipelineTag: String = "",
    val license: String = "",
    val cardText: String = "",
    /** `gguf.chat_template` from the model endpoint. Empty when the repository has none. */
    val chatTemplate: String = "",
)

object HuggingFaceMarketplace {
    private val detailsCache = ConcurrentHashMap<String, HuggingFaceRepoDetails>()
    private val fileCache = ConcurrentHashMap<String, List<RepoFile>>()
    private val headerCache = ConcurrentHashMap<String, ProjectorHeader>()
    private val modelHeaderCache = ConcurrentHashMap<String, ModelHeader>()
    private val weightKindCache = ConcurrentHashMap<String, WeightClass>()
    private val tensorFoldConfigCache = ConcurrentHashMap<String, WeightClass>()
    private val litertCache = ConcurrentHashMap<String, LitertSections>()
    private val modalityCache = ConcurrentHashMap<String, List<String>>()
    private const val GGUF_PREFIX_BYTES = 1024 * 1024

    /** Every file in one repository. The list page names siblings and omits byte sizes. */
    suspend fun fetchRepoFiles(repoId: String): List<RepoFile> = withContext(Dispatchers.IO) {
        val cleanRepo = repoId.trim().trim('/')
        if (cleanRepo.isBlank()) return@withContext emptyList()
        fileCache[cleanRepo]?.let { return@withContext it }
        val files = try {
            PackageManifest.parseTree(httpGet(HubSearch.treeUrl(cleanRepo)))
        } catch (_: Exception) {
            emptyList()
        }
        if (files.isNotEmpty()) fileCache[cleanRepo] = files
        files
    }

    /** Byte size of each file in one repository. The list page does not include sizes. */
    suspend fun fetchFileSizes(repoId: String): Map<String, Long> = fetchRepoFiles(repoId).mapNotNull { file ->
        if (file.sizeBytes > 0L) file.path to file.sizeBytes else null
    }.toMap()

    /** Filenames from a `weight_map`, or an empty list when the index cannot be read. */
    suspend fun fetchWeightMap(repoId: String, indexPath: String): List<String> = withContext(Dispatchers.IO) {
        if (repoId.isBlank() || indexPath.isBlank()) return@withContext emptyList()
        try {
            PackageManifest.parseWeightMap(httpGet(HubSearch.resolveUrl(repoId, indexPath)))
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun fetchRepoDetails(repoId: String): HuggingFaceRepoDetails = withContext(Dispatchers.IO) {
        val cleanRepo = repoId.trim().trim('/')
        if (cleanRepo.isBlank()) return@withContext HuggingFaceRepoDetails(repoId)
        detailsCache[cleanRepo]?.let { return@withContext it }

        var downloads = 0
        var likes = 0
        var author = cleanRepo.substringBefore('/', "")
        var pipelineTag = ""
        var license = ""
        var cardText = ""
        var chatTemplate = ""

        try {
            val apiUrl = "https://huggingface.co/api/models/$cleanRepo"
            val conn = URL(apiUrl).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 6000
            conn.readTimeout = 6000
            conn.setRequestProperty("User-Agent", "BindX-Android/1.0")

            if (conn.responseCode == 200) {
                val resp = conn.inputStream.bufferedReader().use { it.readText() }
                val obj = JSONObject(resp)
                downloads = obj.optInt("downloads", 0)
                likes = obj.optInt("likes", 0)
                pipelineTag = obj.optString("pipeline_tag", "")
                if (author.isBlank()) {
                    author = obj.optString("author", cleanRepo.substringBefore('/', ""))
                }
                chatTemplate = obj.optJSONObject("gguf")?.optString("chat_template").orEmpty()
                val cardData = obj.optJSONObject("cardData")
                license = cardData?.optString("license") ?: ""
                if (license.isBlank()) {
                    val tags = obj.optJSONArray("tags")
                    if (tags != null) {
                        for (tIdx in 0 until tags.length()) {
                            val tag = tags.optString(tIdx)
                            if (tag.startsWith("license:")) {
                                license = tag.substringAfter("license:")
                                break
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        try {
            // Raw README / Model Card
            val rawUrl = "https://huggingface.co/$cleanRepo/raw/main/README.md"
            val rawConn = URL(rawUrl).openConnection() as HttpURLConnection
            rawConn.requestMethod = "GET"
            rawConn.connectTimeout = 6000
            rawConn.readTimeout = 6000
            rawConn.setRequestProperty("User-Agent", "BindX-Android/1.0")
            if (rawConn.responseCode == 200) {
                cardText = rawConn.inputStream.bufferedReader().use { it.readText() }
                // Strip YAML frontmatter if present
                if (cardText.startsWith("---")) {
                    val second = cardText.indexOf("---", 3)
                    if (second > 0) {
                        cardText = cardText.substring(second + 3).trim()
                    }
                }
            }
        } catch (_: Exception) {
        }

        val result = HuggingFaceRepoDetails(
            repoId = cleanRepo,
            downloads = downloads,
            likes = likes,
            author = author,
            pipelineTag = pipelineTag,
            license = license,
            cardText = cardText,
            chatTemplate = chatTemplate,
        )
        detailsCache[cleanRepo] = result
        result
    }

    /**
     * One Hub page. [verifiedRepos] marks a row whose id is already in model_catalog.json.
     * [fetchPage] returns the body and the Link header so tests can skip the network.
     */
    suspend fun fetchLivePage(
        url: String,
        deviceSoc: String,
        verifiedRepos: Set<String> = emptySet(),
        fetchPage: suspend (String) -> Pair<String, String?> = { httpGetWithLink(it) },
    ): LivePage = withContext(Dispatchers.IO) {
        val (body, link) = try {
            fetchPage(url)
        } catch (_: Exception) {
            return@withContext LivePage(emptyList(), null)
        }
        val models = try {
            HubSearch.parseList(body).map { item ->
                HubSearch.toCatalog(item, deviceSoc, item.id in verifiedRepos)
            }
        } catch (_: Exception) {
            emptyList()
        }
        LivePage(models, HubSearch.nextUrl(link))
    }

    suspend fun fetchLivePages(
        urls: List<String>,
        deviceSoc: String,
        verifiedRepos: Set<String> = emptySet(),
        sort: LiveSort = LiveSort.DOWNLOADS,
        ascending: Boolean = false,
        fetchPage: suspend (String) -> Pair<String, String?> = { httpGetWithLink(it) },
    ): LivePage = withContext(Dispatchers.IO) {
        if (urls.isEmpty()) return@withContext LivePage(emptyList(), null)
        if (urls.size == 1) {
            return@withContext fetchLivePage(urls.first(), deviceSoc, verifiedRepos, fetchPage)
        }
        val rawPages = coroutineScope {
            urls.map { url ->
                async {
                    try {
                        fetchPage(url)
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll().filterNotNull()
        }
        val deduped = linkedMapOf<String, HubListItem>()
        var firstNext: String? = null
        for ((body, link) in rawPages) {
            if (firstNext == null) firstNext = HubSearch.nextUrl(link)
            val parsed = try {
                HubSearch.parseList(body)
            } catch (_: Exception) {
                emptyList()
            }
            for (item in parsed) {
                deduped.putIfAbsent(item.id.lowercase(), item)
            }
        }
        val comparator = when (sort) {
            LiveSort.LIKES -> compareBy<HubListItem> { it.likes }
            else -> compareBy<HubListItem> { it.downloads }
        }
        val sorted = if (ascending) {
            deduped.values.sortedWith(comparator)
        } else {
            deduped.values.sortedWith(comparator.reversed())
        }
        val models = sorted.map { item ->
            HubSearch.toCatalog(item, deviceSoc, item.id in verifiedRepos)
        }
        LivePage(models, firstNext)
    }

    /**
     * Drops a live row this runtime cannot open when [compatibleOnly] is true.
     * The class comes from the GGUF header of the first shard. A header that cannot
     * be read keeps the row. A LiteRT, GGML, or ONNX file counts at its own size.
     * With [compatibleOnly] false, a dropped row stays and carries the reason.
     * [onKept] runs as soon as that row is kept, before the other rows on the page finish.
     */
    suspend fun applyDeviceRam(
        models: List<CatalogModel>,
        deviceSoc: String,
        ramBytes: Long,
        compatibleOnly: Boolean = true,
        onKept: (Int, CatalogModel) -> Unit = { _, _ -> },
    ): List<CatalogModel> = coroutineScope {
        val gate = Semaphore(6)
        models.mapIndexed { index, model ->
            async {
                val kept = gate.withPermit {
                    val sizes = if (model.hfRepo.isBlank()) emptyMap() else fetchFileSizes(model.hfRepo)
                    val kinds = readCandidateKinds(model.hfRepo, sizes, deviceSoc, ramBytes)
                    HubSearch.retainClassified(
                        model,
                        sizes,
                        deviceSoc,
                        ramBytes,
                        includeExcluded = !compatibleOnly,
                    ) { path ->
                        kinds[path] ?: WeightClass(WeightKind.UNKNOWN)
                    }
                }
                if (kept != null) onKept(index, kept)
                kept
            }
        }.awaitAll().filterNotNull()
    }

    /** Header class of each GGUF candidate, smallest first. Stops once the row is over RAM. */
    private suspend fun readCandidateKinds(
        repoId: String,
        sizes: Map<String, Long>,
        deviceSoc: String,
        ramBytes: Long,
    ): Map<String, WeightClass> {
        if (repoId.isBlank() || sizes.isEmpty()) return emptyMap()
        val walk = HubSearch.RamWalk(ramBytes)
        val kinds = linkedMapOf<String, WeightClass>()
        for (candidate in HubSearch.ramCandidates(repoId, sizes, deviceSoc)) {
            coroutineContext.ensureActive()
            val weight = when {
                candidate.gguf -> readWeightClass(HubSearch.resolveUrl(repoId, candidate.path))
                candidate.tensorFold -> readTensorFoldConfigClass(HubSearch.resolveUrl(repoId, candidate.path), candidate.bytes)
                else -> WeightClass(WeightKind.TEXT_MODEL)
            }
            val effectiveBytes = if (weight.ramEstimateBytes > 0L) weight.ramEstimateBytes else candidate.bytes
            kinds[candidate.path] = weight
            if (walk.add(effectiveBytes, weight.kind)) break
        }
        return kinds
    }

    /**
     * Header class of the GGUF at [url]. [WeightKind.UNKNOWN] is not cached.
     * A failed read is [WeightKind.UNKNOWN].
     */
    internal suspend fun readWeightClass(url: String): WeightClass = withContext(Dispatchers.IO) {
        val clean = url.trim()
        if (clean.isBlank()) return@withContext WeightClass(WeightKind.UNKNOWN)
        weightKindCache[clean]?.let { return@withContext it }
        val weight = try {
            GgufMetadata.inspectWeight(httpGetPrefix(clean, GGUF_PREFIX_BYTES))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            WeightClass(WeightKind.UNKNOWN)
        }
        if (weight.kind != WeightKind.UNKNOWN) weightKindCache[clean] = weight
        weight
    }

    internal suspend fun readTensorFoldConfigClass(url: String, diskBytes: Long): WeightClass = withContext(Dispatchers.IO) {
        val clean = url.trim()
        if (clean.isBlank()) return@withContext WeightClass(WeightKind.UNKNOWN)
        tensorFoldConfigCache["$clean#$diskBytes"]?.let { return@withContext it }
        val weight = try {
            TensorFoldConfigCheck.classify(httpGet(clean), diskBytes)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            WeightClass(WeightKind.UNKNOWN)
        }
        if (weight.kind != WeightKind.UNKNOWN) tensorFoldConfigCache["$clean#$diskBytes"] = weight
        weight
    }

    internal suspend fun httpGetWithLink(url: String): Pair<String, String?> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", "BindX-Android/1.0")
        try {
            if (conn.responseCode != 200) error("HTTP ${conn.responseCode} for $url")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            return body to conn.getHeaderField("Link")
        } finally {
            conn.disconnect()
        }
    }

    /**
     * The first [maxBytes] of a file. Redirects keep the Range header, and the read stops at
     * [maxBytes] even when the server ignores it. Used for an mmproj GGUF header.
     */
    internal fun httpGetPrefix(url: String, maxBytes: Int): ByteArray {
        var current = url
        var hops = 0
        while (hops < 5) {
            hops++
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", "BindX-Android/1.0")
            conn.setRequestProperty("Accept-Encoding", "identity")
            conn.setRequestProperty("Range", "bytes=0-${maxBytes - 1}")
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: error("redirect")
                    current = URL(URL(current), loc).toExternalForm()
                    continue
                }
                if (code != 200 && code != 206) error("HTTP $code")
                val buf = ByteArray(maxBytes)
                var off = 0
                conn.inputStream.use { input ->
                    while (off < maxBytes) {
                        val n = input.read(buf, off, maxBytes - off)
                        if (n < 0) break
                        off += n
                    }
                }
                return buf.copyOf(off)
            } finally {
                conn.disconnect()
            }
        }
        error("redirect")
    }

    /**
     * The tag list already read for this file and quant. Model Details uses it instead of
     * reading the header again. Size updates do not change the key.
     */
    internal fun cachedModalities(repoId: String, variant: ModelVariant): List<String>? = modalityCache[modalityKey(repoId, variant)]

    /**
     * Modalities for the selected file. The result card and Model Details both use this.
     * A GGUF reads the weight header for text and the paired mmproj for the encoders.
     * A LiteRT file reads its own header. A failed read keeps [fallback], and a video
     * chat template can still add VIDEO.
     */
    internal suspend fun modalitiesFor(
        repoId: String,
        variant: ModelVariant,
        fallback: List<String>,
    ): List<String> {
        cachedModalities(repoId, variant)?.let { return it }
        val template = if (repoId.isBlank()) "" else fetchRepoDetails(repoId).chatTemplate
        val weightPath = HubSearch.repoPath(variant.downloadUrl).ifBlank { variant.downloadUrl }
        val projector = HubSearch.projectorCompanion(variant)
        val header = projector?.downloadUrl?.takeIf { it.isNotBlank() }?.let { readProjectorHeader(it) }
        val weightUrl = variant.downloadUrl.takeIf { it.isNotBlank() && isGgufWeight(variant, weightPath) }
        val model = weightUrl?.let { readModelHeader(it) }
        val litert = if (header == null && isLitert(variant, weightPath)) {
            variant.downloadUrl.takeIf { it.isNotBlank() }?.let { readLitertHeader(it) }
        } else {
            null
        }
        val tags = GgufMetadata.fileModalities(weightPath, header, template, litert, fallback, model)
        val readFailed = (projector != null && header == null) ||
            (weightUrl != null && model == null) ||
            (litert == null && isLitert(variant, weightPath))
        if (!readFailed) modalityCache[modalityKey(repoId, variant)] = tags
        return tags
    }

    /** Stores the tag list for this file and quant. A failed file read does not call this. */
    internal fun cacheModalities(repoId: String, variant: ModelVariant, tags: List<String>) {
        modalityCache[modalityKey(repoId, variant)] = tags
    }

    private fun modalityKey(repoId: String, variant: ModelVariant): String {
        val files = variant.packageFiles.joinToString("\n") { file ->
            file.path.ifBlank { HubSearch.repoPath(file.downloadUrl) }.ifBlank { file.downloadUrl }.trim()
        }
        return repoId.trim().trim('/') + "\n" + variant.downloadUrl.trim() + "\n" + files
    }

    /** `general.architecture` and `general.type` from the weight at [url]. A failed read is null and is not cached. */
    internal suspend fun readModelHeader(url: String): ModelHeader? = withContext(Dispatchers.IO) {
        val clean = url.trim()
        if (clean.isBlank()) return@withContext null
        modelHeaderCache[clean]?.let { return@withContext it }
        val header = try {
            GgufMetadata.parseModel(httpGetPrefix(clean, GGUF_PREFIX_BYTES))
        } catch (_: Exception) {
            null
        }
        if (header != null) modelHeaderCache[clean] = header
        header
    }

    /** Encoder flags from the mmproj at [url]. A failed or non-clip read is null and is not cached. */
    internal suspend fun readProjectorHeader(url: String): ProjectorHeader? = withContext(Dispatchers.IO) {
        val clean = url.trim()
        if (clean.isBlank()) return@withContext null
        headerCache[clean]?.let { return@withContext it }
        val header = try {
            GgufMetadata.parse(httpGetPrefix(clean, GGUF_PREFIX_BYTES))
        } catch (_: Exception) {
            null
        }
        if (header != null) headerCache[clean] = header
        header
    }

    /** Section names from the `.litertlm` header at [url]. A failed read is null and is not cached. */
    internal suspend fun readLitertHeader(url: String): LitertSections? = withContext(Dispatchers.IO) {
        val clean = url.trim()
        if (clean.isBlank()) return@withContext null
        litertCache[clean]?.let { return@withContext it }
        val sections = try {
            LitertLmHeader.parse(httpGetPrefix(clean, GGUF_PREFIX_BYTES))
        } catch (_: Exception) {
            null
        }
        if (sections != null) litertCache[clean] = sections
        sections
    }

    private fun isLitert(variant: ModelVariant, weightPath: String): Boolean = variant.format.equals("LiteRT", ignoreCase = true) ||
        weightPath.substringAfterLast('/').endsWith(".litertlm", ignoreCase = true)

    private fun isGgufWeight(variant: ModelVariant, weightPath: String): Boolean {
        val leaf = weightPath.substringAfterLast('/').substringBefore('?').lowercase()
        if (leaf.endsWith(".litertlm") || leaf.endsWith(".onnx") || leaf.endsWith(".bin")) return false
        if (variant.format.equals("LiteRT", true) || variant.format.equals("ONNX", true) || variant.format.equals("GGML", true)) {
            return false
        }
        return variant.format.equals("GGUF", true) || leaf.endsWith(".gguf") || ".gguf." in leaf
    }

    internal suspend fun httpGet(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", "BindX-Android/1.0")
        try {
            if (conn.responseCode != 200) error("HTTP ${conn.responseCode} for $url")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
    private val reachabilityCache = ConcurrentHashMap<String, Boolean>()

    suspend fun probeDownloadUrl(url: String): Boolean = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext false
        val cleanUrl = url.trim()
        val cached = reachabilityCache[cleanUrl]
        if (cached != null) return@withContext cached

        try {
            val conn = URL(cleanUrl).openConnection() as HttpURLConnection
            conn.requestMethod = "HEAD"
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "BindX-Android/1.0")
            val code = conn.responseCode
            val reachable = code in 200..399
            reachabilityCache[cleanUrl] = reachable
            reachable
        } catch (_: Exception) {
            true
        }
    }
}
