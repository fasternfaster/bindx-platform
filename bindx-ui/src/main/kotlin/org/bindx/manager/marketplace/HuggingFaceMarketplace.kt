package org.bindx.manager.marketplace

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class MarketplaceModel(
    val id: String,
    val name: String,
    val author: String,
    val downloads: Int,
    val likes: Int,
    val pipelineTag: String,
    val description: String,
    val downloadUrl: String,
    val estimatedSizeText: String,
)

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

    suspend fun searchModels(query: String = ""): List<MarketplaceModel> = withContext(Dispatchers.IO) {
        val results = mutableListOf<MarketplaceModel>()
        try {
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val urlString =
                if (query.isBlank()) {
                    "https://huggingface.co/api/models?filter=gguf&sort=downloads&direction=-1&limit=25"
                } else {
                    "https://huggingface.co/api/models?search=$encodedQuery&filter=gguf&sort=downloads&direction=-1&limit=25"
                }

            val url = URL(urlString)
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", "BindX-Android/1.0")

            if (conn.responseCode == 200) {
                val reader = BufferedReader(InputStreamReader(conn.inputStream))
                val response = reader.readText()
                reader.close()

                val array = JSONArray(response)
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val id = obj.optString("id", "")
                    if (id.isBlank()) continue

                    val author = id.substringBefore("/", "Community")
                    val modelName = id.substringAfter("/")
                    val downloads = obj.optInt("downloads", 0)
                    val likes = obj.optInt("likes", 0)
                    val pipeline = obj.optString("pipeline_tag", "text-generation")

                    // Standard GGUF file naming convention resolution
                    val fileSuffix = modelName.lowercase()
                    val downloadUrl = "https://huggingface.co/$id/resolve/main/$fileSuffix.Q4_K_M.gguf"

                    results.add(
                        MarketplaceModel(
                            id = id,
                            name = modelName.replace("-GGUF", "", ignoreCase = true),
                            author = author,
                            downloads = downloads,
                            likes = likes,
                            pipelineTag = pipeline,
                            description = "Live model from Hugging Face Hub • $downloads downloads • $likes likes",
                            downloadUrl = downloadUrl,
                            estimatedSizeText =
                                if (modelName.contains("360m", true) || modelName.contains("0.5b", true)) {
                                    "~240 MB"
                                } else if (modelName.contains("1b", true) || modelName.contains("1.5b", true)) {
                                    "~950 MB"
                                } else if (modelName.contains("3b", true)) {
                                    "~1.8 GB"
                                } else {
                                    "~1.5 GB"
                                },
                        ),
                    )
                }
            }
        } catch (e: Exception) {
            // Network fallback or offline mode
        }
        results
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
