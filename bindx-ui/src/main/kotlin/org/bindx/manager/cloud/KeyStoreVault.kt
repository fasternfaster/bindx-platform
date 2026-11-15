package org.bindx.manager.cloud

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class KeyStoreVault(
    context: Context,
) {
    private val masterKey =
        MasterKey
            .Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()

    private val prefs =
        EncryptedSharedPreferences.create(
            context,
            "bindx_vault",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )

    fun storeApiKey(
        provider: String,
        key: String,
    ) {
        prefs.edit().putString("KEY_${provider.uppercase()}", key).apply()
    }

    fun getApiKey(provider: String): String? = prefs.getString("KEY_${provider.uppercase()}", null)

    fun hasApiKey(provider: String): Boolean {
        val key = getApiKey(provider)
        return !key.isNullOrBlank()
    }

    fun removeApiKey(provider: String) {
        prefs.edit().remove("KEY_${provider.uppercase()}").apply()
    }

    private val hfTokenGeneration = MutableStateFlow(0)

    /** Changes when the Hugging Face token is saved or cleared, including from the OAuth redirect. */
    val hfTokenRevision: StateFlow<Int> = hfTokenGeneration

    fun getHfToken(): String? = getApiKey("HF_TOKEN")

    fun storeHfToken(token: String) {
        storeApiKey("HF_TOKEN", token)
        hfTokenGeneration.value++
    }

    fun hasHfToken(): Boolean = hasApiKey("HF_TOKEN")

    fun removeHfToken() {
        removeApiKey("HF_TOKEN")
        hfTokenGeneration.value++
    }

    // --- Gemini Free-Tier Monthly Cap (SEC-04.1) ---

    fun isGeminiCapEnabled(): Boolean = prefs.getBoolean("GEMINI_CAP_ENABLED", true)

    fun setGeminiCapEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("GEMINI_CAP_ENABLED", enabled).apply()
    }

    fun getGeminiTokenCap(): Long = prefs.getLong("GEMINI_TOKEN_CAP", 1_000_000L)

    fun setGeminiTokenCap(cap: Long) {
        prefs.edit().putLong("GEMINI_TOKEN_CAP", cap).apply()
    }

    fun getGeminiMonthlyTokens(yearMonth: String): Long = prefs.getLong("GEMINI_TOKENS_$yearMonth", 0L)

    fun addGeminiTokens(yearMonth: String, tokens: Long): Long {
        val current = getGeminiMonthlyTokens(yearMonth)
        val updated = current + tokens
        prefs.edit().putLong("GEMINI_TOKENS_$yearMonth", updated).apply()
        return updated
    }

    fun resetGeminiMonthlyTokens(yearMonth: String) {
        prefs.edit().remove("GEMINI_TOKENS_$yearMonth").apply()
    }
}
