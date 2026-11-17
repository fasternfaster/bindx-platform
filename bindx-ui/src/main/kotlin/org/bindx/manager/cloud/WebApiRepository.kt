package org.bindx.manager.cloud

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/**
 * Manages persisted Web API Endpoints and their selected Models in EncryptedSharedPreferences.
 */
class WebApiRepository(
    context: Context,
    private val vault: KeyStoreVault,
) {
    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val prefs = EncryptedSharedPreferences.create(
        context,
        "bindx_web_api_endpoints",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    private val _endpoints = MutableStateFlow<List<WebApiEndpoint>>(loadEndpoints())
    val endpoints: StateFlow<List<WebApiEndpoint>> = _endpoints.asStateFlow()

    private val _registeredModels = MutableStateFlow<List<RegisteredApiModel>>(loadRegisteredModels())
    val registeredModels: StateFlow<List<RegisteredApiModel>> = _registeredModels.asStateFlow()

    private fun loadEndpoints(): List<WebApiEndpoint> {
        val raw = prefs.getString("ENDPOINTS_JSON", null) ?: return emptyList()
        val list = mutableListOf<WebApiEndpoint>()
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                list.add(WebApiEndpoint.fromJson(array.getJSONObject(i)))
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun saveEndpoints(list: List<WebApiEndpoint>) {
        val array = JSONArray()
        list.forEach { array.put(it.toJson()) }
        prefs.edit().putString("ENDPOINTS_JSON", array.toString()).apply()
        _endpoints.value = list
    }

    private fun loadRegisteredModels(): List<RegisteredApiModel> {
        val raw = prefs.getString("REGISTERED_MODELS_JSON", null) ?: return emptyList()
        val list = mutableListOf<RegisteredApiModel>()
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                list.add(RegisteredApiModel.fromJson(array.getJSONObject(i)))
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun saveRegisteredModels(list: List<RegisteredApiModel>) {
        val array = JSONArray()
        list.forEach { array.put(it.toJson()) }
        prefs.edit().putString("REGISTERED_MODELS_JSON", array.toString()).apply()
        _registeredModels.value = list
    }

    fun saveEndpoint(endpoint: WebApiEndpoint, apiKey: String?) {
        val current = _endpoints.value.toMutableList()
        val idx = current.indexOfFirst { it.id == endpoint.id }
        if (idx >= 0) {
            current[idx] = endpoint
        } else {
            current.add(endpoint)
        }

        if (apiKey != null) {
            vault.storeApiKey("ENDPOINT_${endpoint.id}", apiKey)
        }

        saveEndpoints(current)
    }

    fun getEndpointApiKey(endpointId: String): String? = vault.getApiKey("ENDPOINT_$endpointId")

    fun removeEndpoint(endpointId: String) {
        val currentEndpoints = _endpoints.value.filter { it.id != endpointId }
        val currentModels = _registeredModels.value.filter { it.endpointId != endpointId }

        vault.removeApiKey("ENDPOINT_$endpointId")
        saveEndpoints(currentEndpoints)
        saveRegisteredModels(currentModels)
    }

    fun addModelsForEndpoint(endpointId: String, newModels: List<RegisteredApiModel>) {
        val current = _registeredModels.value.toMutableList()
        // Remove prior models for this endpoint that are being replaced/refreshed
        current.removeAll { it.endpointId == endpointId && newModels.any { m -> m.modelId == it.modelId } }
        current.addAll(newModels)
        saveRegisteredModels(current)
    }

    fun removeModel(endpointId: String, modelId: String) {
        val current = _registeredModels.value.filterNot { it.endpointId == endpointId && it.modelId == modelId }
        saveRegisteredModels(current)
    }

    /** Writes the provider's audio_stream bit onto rows this endpoint listed. An id the list omits is left as it was. */
    fun applyAudioStream(endpointId: String, listed: Map<String, Boolean>) {
        if (listed.isEmpty()) return
        var changed = false
        val next = _registeredModels.value.map { model ->
            if (model.endpointId != endpointId) return@map model
            val flag = WebApiAudioStream.flagFor(model.modelId, model.displayName, listed)
            val extra = WebApiAudioStream.apply(model.extraMetadata, flag)
            if (extra === model.extraMetadata) {
                model
            } else {
                changed = true
                model.copy(extraMetadata = extra)
            }
        }
        if (changed) saveRegisteredModels(next)
    }
}
