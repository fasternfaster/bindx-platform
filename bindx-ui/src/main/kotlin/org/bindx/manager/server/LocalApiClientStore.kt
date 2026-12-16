package org.bindx.manager.server

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.bindx.manager.cloud.EncryptedPrefsFactory
import org.json.JSONArray
import org.json.JSONObject

data class LocalApiClient(
    val id: String,
    val appName: String,
    val virtualPackageName: String,
    val requestedModalities: List<String>,
    val createdAtMs: Long,
    val keyPreview: String,
    val revoked: Boolean = false,
)

data class HubClientGrant(
    val found: Boolean,
    val allowedModalities: Set<String> = emptySet(),
    val isBlocked: Boolean = false,
    val isExpired: Boolean = false,
    val allowWebApi: Boolean = true,
)

sealed class BearerAuthResult {
    data class Authorized(
        val client: LocalApiClient,
        val grantedModalities: Set<String>,
    ) : BearerAuthResult()

    data class Unauthorized(val reason: String) : BearerAuthResult()

    data class Forbidden(val reason: String) : BearerAuthResult()
}

data class ProvisionedClientKey(
    val client: LocalApiClient,
    val apiKey: String,
    val renewed: Boolean,
)

interface KeyValueBackingStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

class SharedPrefsBackingStore(private val prefs: SharedPreferences) : KeyValueBackingStore {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }
    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

class InMemoryBackingStore : KeyValueBackingStore {
    private val map = linkedMapOf<String, String>()
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String) {
        map[key] = value
    }
    override fun remove(key: String) {
        map.remove(key)
    }
}

/**
 * Manages named Web API clients and their Keystore-encrypted `bx_...` bearer keys (SEC-08.2).
 */
class LocalApiClientStore(
    private val store: KeyValueBackingStore,
) {
    constructor(context: Context) : this(
        SharedPrefsBackingStore(EncryptedPrefsFactory.createOrRecover(context, ENCRYPTED_PREFS_NAME)),
    )

    private val lock = Any()
    private val _clients = MutableStateFlow(loadClientsLocked())
    val clients: StateFlow<List<LocalApiClient>> = _clients.asStateFlow()

    fun findActiveByAppName(appName: String): LocalApiClient? {
        val trimmed = appName.trim()
        if (trimmed.isEmpty()) return null
        synchronized(lock) {
            return _clients.value.firstOrNull { !it.revoked && it.appName.equals(trimmed, ignoreCase = true) }
        }
    }

    /**
     * Provisions a new named client. Fails if an active client with the same App Name already exists
     * so callers can show the Revoke / Renew prompt (SEC-08.2).
     */
    fun createClient(appName: String, modalities: List<String>): ProvisionedClientKey {
        val cleanName = appName.trim()
        require(cleanName.isNotEmpty()) { "App Name is required" }
        val cleanMods = modalities.map { it.trim().uppercase(Locale.US) }.filter { it.isNotEmpty() }.distinct()
        require(cleanMods.isNotEmpty()) { "Select at least one modality" }

        synchronized(lock) {
            val dup = _clients.value.firstOrNull { !it.revoked && it.appName.equals(cleanName, ignoreCase = true) }
            check(dup == null) { "A client named \"$cleanName\" already exists" }

            val id = UUID.randomUUID().toString()
            val apiKey = generateBearerKey()
            val client = LocalApiClient(
                id = id,
                appName = cleanName,
                virtualPackageName = normalizeVirtualPackage(cleanName),
                requestedModalities = cleanMods,
                createdAtMs = System.currentTimeMillis(),
                keyPreview = maskPreview(apiKey),
                revoked = false,
            )
            store.putString(keySlot(id), apiKey)
            val updated = _clients.value.filterNot { it.virtualPackageName == client.virtualPackageName } + client
            saveClientsLocked(updated)
            return ProvisionedClientKey(client = client, apiKey = apiKey, renewed = false)
        }
    }

    /**
     * Renews an existing client's API key, immediately invalidating the previous key (SEC-08.2).
     */
    fun renewClientKey(clientId: String, updatedModalities: List<String>? = null): ProvisionedClientKey? {
        synchronized(lock) {
            val existing = _clients.value.firstOrNull { it.id == clientId } ?: return null
            val newKey = generateBearerKey()
            val nextMods = updatedModalities
                ?.map { it.trim().uppercase(Locale.US) }
                ?.filter { it.isNotEmpty() }
                ?.distinct()
                ?.takeIf { it.isNotEmpty() }
                ?: existing.requestedModalities
            val updatedClient = existing.copy(
                requestedModalities = nextMods,
                keyPreview = maskPreview(newKey),
                revoked = false,
            )
            store.putString(keySlot(existing.id), newKey)
            val updatedList = _clients.value.map { if (it.id == existing.id) updatedClient else it }
            saveClientsLocked(updatedList)
            return ProvisionedClientKey(client = updatedClient, apiKey = newKey, renewed = true)
        }
    }

    /**
     * Retrieves the encrypted API key from Keystore storage for masked View (reveal) / Copy on the card.
     */
    fun getApiKey(clientId: String): String? = synchronized(lock) {
        val client = _clients.value.firstOrNull { it.id == clientId && !it.revoked } ?: return null
        store.getString(keySlot(client.id))
    }

    /**
     * Revokes a client and permanently deletes its encrypted key from the Keystore vault.
     */
    fun revokeClient(clientId: String): LocalApiClient? = synchronized(lock) {
        val existing = _clients.value.firstOrNull { it.id == clientId } ?: return null
        store.remove(keySlot(existing.id))
        val updatedList = _clients.value.filterNot { it.id == clientId }
        saveClientsLocked(updatedList)
        existing
    }

    /**
     * Authenticates an incoming `Authorization: Bearer <key>` header and enforces modality grant.
     */
    fun authorizeRequest(
        authorizationHeader: String?,
        requiredModality: String?,
        hubGrantLookup: ((String) -> HubClientGrant?)? = null,
    ): BearerAuthResult {
        val token = extractBearerToken(authorizationHeader)
            ?: return BearerAuthResult.Unauthorized("Missing or malformed Authorization: Bearer token")

        val matchedClient = synchronized(lock) {
            val tokenBytes = token.toByteArray(Charsets.UTF_8)
            _clients.value.firstOrNull { client ->
                if (client.revoked) return@firstOrNull false
                val stored = store.getString(keySlot(client.id)) ?: return@firstOrNull false
                MessageDigest.isEqual(tokenBytes, stored.toByteArray(Charsets.UTF_8))
            }
        } ?: return BearerAuthResult.Unauthorized("Invalid or revoked API key")

        val hubGrant = hubGrantLookup?.invoke(matchedClient.virtualPackageName)
        val effectiveModalities: Set<String> = if (hubGrant != null) {
            if (!hubGrant.found) {
                return BearerAuthResult.Unauthorized("Client \"${matchedClient.appName}\" is not yet approved in BindX")
            }
            if (hubGrant.isBlocked) {
                return BearerAuthResult.Unauthorized("Client \"${matchedClient.appName}\" has been revoked in BindX")
            }
            if (hubGrant.isExpired) {
                return BearerAuthResult.Unauthorized("Client \"${matchedClient.appName}\" authorization has expired in BindX")
            }
            hubGrant.allowedModalities
        } else {
            matchedClient.requestedModalities.toSet()
        }

        if (requiredModality != null) {
            val normalizedReq = normalizeModalityAlias(requiredModality)
            val normalizedGranted = effectiveModalities.map { normalizeModalityAlias(it) }.toSet()
            if (normalizedReq !in normalizedGranted) {
                return BearerAuthResult.Forbidden(
                    "Client \"${matchedClient.appName}\" does not have $requiredModality modality permission",
                )
            }
        }

        return BearerAuthResult.Authorized(
            client = matchedClient,
            grantedModalities = effectiveModalities,
        )
    }

    private fun loadClientsLocked(): List<LocalApiClient> {
        val raw = store.getString(KEY_CLIENTS_JSON) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val modsArr = obj.optJSONArray("requestedModalities") ?: JSONArray()
                    val mods = buildList {
                        for (j in 0 until modsArr.length()) {
                            add(modsArr.getString(j))
                        }
                    }
                    add(
                        LocalApiClient(
                            id = obj.getString("id"),
                            appName = obj.getString("appName"),
                            virtualPackageName = obj.getString("virtualPackageName"),
                            requestedModalities = mods,
                            createdAtMs = obj.optLong("createdAtMs", 0L),
                            keyPreview = obj.optString("keyPreview", "bx_••••••••"),
                            revoked = obj.optBoolean("revoked", false),
                        ),
                    )
                }
            }
        }.getOrElse { emptyList() }
    }

    private fun saveClientsLocked(list: List<LocalApiClient>) {
        val arr = JSONArray()
        for (c in list) {
            arr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("appName", c.appName)
                    put("virtualPackageName", c.virtualPackageName)
                    put("requestedModalities", JSONArray(c.requestedModalities))
                    put("createdAtMs", c.createdAtMs)
                    put("keyPreview", c.keyPreview)
                    put("revoked", c.revoked)
                },
            )
        }
        store.putString(KEY_CLIENTS_JSON, arr.toString())
        _clients.value = list
    }

    companion object {
        const val WEB_API_CLIENT_CERT_HASH = "WEB_API_CLIENT"
        const val WEB_API_CLIENT_PACKAGE_PREFIX = "webapi:"
        val SUPPORTED_MODALITIES = listOf(
            "TEXT_LLM",
            "VISION",
            "SPEECH_TO_TEXT",
            "TEXT_TO_SPEECH",
            "TEXT_TO_IMAGE",
        )

        private const val ENCRYPTED_PREFS_NAME = "bindx_local_api_clients_vault"
        private const val KEY_CLIENTS_JSON = "clients_json"

        private fun keySlot(clientId: String): String = "api_key_$clientId"

        fun normalizeVirtualPackage(appName: String): String {
            val slug = appName.trim()
                .lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .ifEmpty { "client" }
            return "$WEB_API_CLIENT_PACKAGE_PREFIX$slug"
        }

        fun generateBearerKey(): String {
            val bytes = ByteArray(24)
            SecureRandom().nextBytes(bytes)
            val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            return "bx_$encoded"
        }

        fun maskPreview(apiKey: String): String {
            if (apiKey.length <= 10) return "bx_••••••••"
            return "${apiKey.take(6)}••••••••${apiKey.takeLast(4)}"
        }

        fun extractBearerToken(header: String?): String? {
            if (header.isNullOrBlank()) return null
            val trimmed = header.trim()
            if (!trimmed.startsWith("Bearer ", ignoreCase = true)) return null
            return trimmed.substring(7).trim().takeIf { it.isNotEmpty() }
        }

        fun normalizeModalityAlias(modality: String): String = when (modality.trim().uppercase(Locale.US)) {
            "STT", "SPEECH_TO_TEXT" -> "SPEECH_TO_TEXT"
            "TTS", "TEXT_TO_SPEECH" -> "TEXT_TO_SPEECH"
            "IMAGE_GEN", "TEXT_TO_IMAGE" -> "TEXT_TO_IMAGE"
            else -> modality.trim().uppercase(Locale.US)
        }

        /**
         * Maps OpenAI server modality names to BindX ConsentActivity / Modality enum names.
         */
        fun toHubModality(modality: String): String = when (modality.trim().uppercase(Locale.US)) {
            "SPEECH_TO_TEXT" -> "STT"
            "TEXT_TO_SPEECH" -> "TTS"
            else -> modality.trim().uppercase(Locale.US)
        }
    }
}
