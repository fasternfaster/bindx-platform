package org.bindx.manager.cloud

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

class SearchProviderRepository(
    context: Context,
    private val vault: KeyStoreVault,
) {
    private val prefs = EncryptedPrefsFactory.createOrRecover(context, "bindx_search_providers")

    private val _providers = MutableStateFlow(loadProviders())
    val providers: StateFlow<List<SearchProviderConfig>> = _providers.asStateFlow()

    private fun loadProviders(): List<SearchProviderConfig> {
        val raw = prefs.getString("PROVIDERS_JSON", null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    SearchProviderConfig.fromJson(obj)?.let { add(it) }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveProviders(list: List<SearchProviderConfig>) {
        val array = JSONArray()
        list.forEach { array.put(it.toJson()) }
        prefs.edit().putString("PROVIDERS_JSON", array.toString()).apply()
        _providers.value = list
    }

    fun saveProvider(
        config: SearchProviderConfig,
        apiKey: String?,
        customHeaderValue: String? = null,
    ) {
        val current = _providers.value.toMutableList()
        val idx = current.indexOfFirst { it.id == config.id }
        if (idx >= 0) {
            current[idx] = config
        } else {
            current.add(config)
        }
        if (apiKey != null) {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) {
                vault.removeApiKey("SEARCH_KEY_${config.id}")
            } else {
                vault.storeApiKey("SEARCH_KEY_${config.id}", trimmed)
            }
        }
        if (customHeaderValue != null) {
            val trimmed = customHeaderValue.trim()
            if (trimmed.isEmpty()) {
                vault.removeApiKey("SEARCH_HDR_${config.id}")
            } else {
                vault.storeApiKey("SEARCH_HDR_${config.id}", trimmed)
            }
        }
        saveProviders(current)
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val current = _providers.value.map {
            if (it.id == id) it.copy(enabled = enabled) else it
        }
        saveProviders(current)
    }

    fun removeProvider(id: String) {
        vault.removeApiKey("SEARCH_KEY_$id")
        vault.removeApiKey("SEARCH_HDR_$id")
        saveProviders(_providers.value.filterNot { it.id == id })
    }

    fun getApiKey(id: String): String? = vault.getApiKey("SEARCH_KEY_$id")

    fun hasApiKey(id: String): Boolean = vault.hasApiKey("SEARCH_KEY_$id")

    fun getCustomHeaderValue(id: String): String? = vault.getApiKey("SEARCH_HDR_$id")

    fun isConfigured(config: SearchProviderConfig): Boolean {
        val hasUrl = !config.preset.requiresBaseUrl || config.baseUrl.isNotBlank()
        val hasKey = !config.preset.requiresApiKey || hasApiKey(config.id)
        return hasUrl && hasKey
    }
}
