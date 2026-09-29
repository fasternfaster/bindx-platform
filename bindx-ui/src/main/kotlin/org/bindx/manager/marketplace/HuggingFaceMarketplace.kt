package org.bindx.manager.marketplace

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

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

object HuggingFaceMarketplace {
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
}
