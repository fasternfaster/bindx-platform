package org.bindx.manager.marketplace

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.bindx.runtime.common.ModelFileIdentity
import org.json.JSONArray

/**
 * Finds the Hugging Face repo that published a weight already on the phone.
 * A filename search is only a candidate list. The repo is kept when its LFS oid
 * equals the local SHA-256. The most-downloaded match wins.
 */
internal object HubFileIdentity {
    data class Candidate(val repoId: String, val downloads: Int, val etag: String)
    data class Match(val repoId: String, val downloadUrl: String)

    fun parseSearch(json: String): List<Candidate> {
        val array = JSONArray(json)
        val out = mutableListOf<Candidate>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id").trim().trim('/')
            if (id.isBlank() || !id.contains('/')) continue
            out += Candidate(id, obj.optInt("downloads", 0), "")
        }
        return out
    }

    /** Highest-download candidate whose etag is [localSha]. */
    fun bestMatch(localSha: String, candidates: List<Candidate>): Candidate? {
        val want = ModelFileIdentity.normalizeSha256(localSha) ?: return null
        return candidates
            .filter { ModelFileIdentity.normalizeSha256(it.etag) == want }
            .maxByOrNull { it.downloads }
    }

    fun findRepo(fileName: String, sha256: String, token: String?): Match? {
        val relative = fileName.trim().trim('/')
        val leaf = relative.substringAfterLast('/')
        if (!ModelFileIdentity.isWeightName(leaf)) return null
        if (ModelFileIdentity.normalizeSha256(sha256) == null) return null
        val found = runCatching { parseSearch(httpGet(searchUrl(leaf), token)) }.getOrDefault(emptyList())
        val checked = found.sortedByDescending { it.downloads }.map { repo ->
            val etag = runCatching { linkedEtag(HubSearch.resolveUrl(repo.repoId, relative), token) }.getOrNull().orEmpty()
            repo.copy(etag = etag)
        }
        val match = bestMatch(sha256, checked) ?: return null
        return Match(match.repoId, HubSearch.resolveUrl(match.repoId, relative))
    }

    fun searchUrl(fileName: String): String {
        val query = URLEncoder.encode(fileName, "UTF-8")
        return "https://huggingface.co/api/models?search=$query&limit=20&sort=downloads&direction=-1"
    }

    private fun httpGet(url: String, token: String?): String {
        val conn = open(url, "GET", token)
        try {
            if (conn.responseCode != 200) return "[]"
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun linkedEtag(url: String, token: String?): String? {
        val conn = open(url, "HEAD", token)
        conn.instanceFollowRedirects = false
        try {
            conn.responseCode
            return conn.getHeaderField("X-Linked-ETag")
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String, method: String, token: String?): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", "BindX-Android/1.0")
        if (!token.isNullOrBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
        return conn
    }
}
