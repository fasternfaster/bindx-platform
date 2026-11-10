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
}
