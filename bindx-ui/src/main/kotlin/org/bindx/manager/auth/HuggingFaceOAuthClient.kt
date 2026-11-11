package org.bindx.manager.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.browser.customtabs.CustomTabsIntent
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Hugging Face OAuth 2.1 client with PKCE (Proof Key for Code Exchange).
 * Uses Public OAuth App without client secret, opening browser / custom tab
 * to https://huggingface.co/oauth/authorize and exchanging auth code at
 * https://huggingface.co/oauth/token.
 */
object HuggingFaceOAuthClient {
    private const val TAG = "HFOAuthClient"

    // BindX Model Manager public app. PKCE only; do not put a client secret in the app.
    // The Hugging Face app must list redirect URI bindx://oauth/huggingface.
    const val CLIENT_ID = "885df23d-134b-4fc8-b87b-9cfb443c0f1a"
    const val REDIRECT_URI = "bindx://oauth/huggingface"
    const val AUTH_URL = "https://huggingface.co/oauth/authorize"
    const val TOKEN_URL = "https://huggingface.co/oauth/token"

    // read-repos: the user's private repos. gated-repos: public gated repos they can access.
    // The token is only sent as Bearer on a download. No profile, write, or org scopes.
    const val SCOPES = "read-repos gated-repos"

    private var currentCodeVerifier: String? = null
    private val httpClient by lazy { OkHttpClient() }

    /**
     * Generates a cryptographically random PKCE code verifier (43-128 chars).
     */
    fun generateCodeVerifier(): String {
        val bytes = ByteArray(64)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    /**
     * Calculates SHA-256 code challenge from the code verifier.
     */
    fun generateCodeChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(hash, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    /**
     * Initiates the OAuth 2.1 flow via Android Custom Tabs.
     */
    fun startOAuthFlow(context: Context, clientId: String = CLIENT_ID) {
        if (clientId.isBlank()) {
            Log.w(TAG, "Hugging Face OAuth client id is not registered")
            return
        }
        val verifier = generateCodeVerifier()
        currentCodeVerifier = verifier
        val challenge = generateCodeChallenge(verifier)

        val uri = Uri.parse(AUTH_URL).buildUpon()
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .build()

        try {
            val customTabsIntent = CustomTabsIntent.Builder().build()
            customTabsIntent.launchUrl(context, uri)
        } catch (e: Exception) {
            Log.w(TAG, "Custom Tabs launch failed, falling back to standard intent: ${e.message}")
            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        }
    }

    /**
     * Opens a specific model's repo URL in a Custom Tab for EULA / License acceptance.
     */
    fun openLicenseAgreement(context: Context, repoId: String) {
        val url = if (repoId.startsWith("http")) repoId else "https://huggingface.co/$repoId"
        val uri = Uri.parse(url)
        try {
            val customTabsIntent = CustomTabsIntent.Builder().build()
            customTabsIntent.launchUrl(context, uri)
        } catch (e: Exception) {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        }
    }

    /**
     * Exchanges authorization code for an access token at https://huggingface.co/oauth/token.
     */
    suspend fun exchangeCodeForToken(
        code: String,
        clientId: String = CLIENT_ID,
    ): Result<String> = withContext(Dispatchers.IO) {
        val verifier = currentCodeVerifier ?: return@withContext Result.failure(
            IllegalStateException("No pending OAuth PKCE code verifier found"),
        )

        try {
            val form = FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("client_id", clientId)
                .add("code", code)
                .add("redirect_uri", REDIRECT_URI)
                .add("code_verifier", verifier)
                .build()

            val req = Request.Builder()
                .url(TOKEN_URL)
                .post(form)
                .header("User-Agent", "BindX-Android/1.0")
                .build()

            val resp = httpClient.newCall(req).execute()
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                return@withContext Result.failure(
                    Exception("OAuth token exchange failed (HTTP ${resp.code}): $body"),
                )
            }

            val json = JSONObject(body)
            val accessToken = json.optString("access_token")
            if (accessToken.isNotBlank()) {
                currentCodeVerifier = null
                Result.success(accessToken)
            } else {
                Result.failure(Exception("No access_token field in OAuth response"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
