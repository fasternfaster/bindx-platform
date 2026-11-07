package org.bindx.manager.auth

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class ModelAccessStatus {
    /** 200 or 302: Model can be downloaded directly (public or token valid + license accepted). */
    GRANTED,
    /** 401: Token missing or invalid. Needs Sign in with Hugging Face. */
    AUTH_REQUIRED,
    /** 403: Authenticated, but user hasn't accepted the author's license agreement on HF web. */
    LICENSE_REQUIRED,
    /** Other network error or server unreachable. */
    ERROR,
}

object HuggingFaceAccessChecker {

    /**
     * Probes the download URL with a HEAD request, sending the token if present.
     * Determines whether the user has access, needs login, or needs license acceptance.
     */
    suspend fun checkAccess(downloadUrl: String, authToken: String?): ModelAccessStatus = withContext(Dispatchers.IO) {
        val cleanUrl = downloadUrl.substringBefore('#')
        if (cleanUrl.isBlank()) return@withContext ModelAccessStatus.GRANTED

        try {
            val conn = URL(cleanUrl).openConnection() as HttpURLConnection
            conn.requestMethod = "HEAD"
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("User-Agent", "BindX-Android/1.0")

            if (!authToken.isNullOrBlank()) {
                val bearer = if (authToken.startsWith("Bearer ", ignoreCase = true)) authToken else "Bearer $authToken"
                conn.setRequestProperty("Authorization", bearer)
            }

            val code = conn.responseCode
            when (code) {
                in 200..399 -> ModelAccessStatus.GRANTED
                401 -> ModelAccessStatus.AUTH_REQUIRED
                403 -> ModelAccessStatus.LICENSE_REQUIRED
                else -> ModelAccessStatus.GRANTED // fallback to standard attempt
            }
        } catch (e: Exception) {
            ModelAccessStatus.ERROR
        }
    }
}
