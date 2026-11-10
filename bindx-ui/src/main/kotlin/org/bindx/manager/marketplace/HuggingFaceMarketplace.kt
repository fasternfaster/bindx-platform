package org.bindx.manager.marketplace

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class HuggingFaceRepoDetails(
    val repoId: String,
    val downloads: Int = 0,
    val likes: Int = 0,
    val author: String = "",
    val pipelineTag: String = "",
    val license: String = "",
    val cardText: String = "",
)

object HuggingFaceMarketplace {
    private val detailsCache = ConcurrentHashMap<String, HuggingFaceRepoDetails>()
    private val fileCache = ConcurrentHashMap<String, List<RepoFile>>()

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
    suspend fun fetchFileSizes(repoId: String): Map<String, Long> =
        fetchRepoFiles(repoId).mapNotNull { file ->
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
