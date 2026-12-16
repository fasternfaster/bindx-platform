package org.bindx.manager.server

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class BindScope(val bindAddress: String, val label: String) {
    LOOPBACK("127.0.0.1", "Loopback (This device only)"),
    LAN("0.0.0.0", "LAN / Tailnet (Network)"),
}

data class LocalApiServerConfig(
    val port: Int = DEFAULT_PORT,
    val bindScope: BindScope = BindScope.LOOPBACK,
    val useHttps: Boolean = false,
    val allowUpstreamWebApiProxy: Boolean = false,
    val keepWakeLock: Boolean = false,
) {
    companion object {
        const val DEFAULT_PORT = 8080
        const val MIN_PORT = 1024
        const val MAX_PORT = 65535
    }
}

data class LocalApiServerStatus(
    val running: Boolean = false,
    val hostDisplay: String = "127.0.0.1",
    val port: Int = LocalApiServerConfig.DEFAULT_PORT,
    val useHttps: Boolean = false,
    val bindScope: BindScope = BindScope.LOOPBACK,
    val activeClientCount: Int = 0,
    val certFingerprintSha256: String? = null,
    val error: String? = null,
) {
    val scheme: String get() = if (useHttps) "https" else "http"
    val originUrl: String get() = "$scheme://$hostDisplay:$port"
    val baseUrl: String get() = originUrl
    val healthUrl: String get() = "$originUrl/health"
}

data class LocalApiRequestLogEntry(
    val id: Long,
    val timestampMs: Long,
    val method: String,
    val path: String,
    val statusCode: Int, // 0 = in-flight
    val bodyBytes: Int = 0,
    val clientName: String? = null,
    val detail: String? = null,
    val durationMs: Long = 0L,
)

object LocalApiServerStateHolder {
    private const val MAX_LOG_ENTRIES = 25
    private val nextLogId = java.util.concurrent.atomic.AtomicLong(1L)

    private val _status = MutableStateFlow(LocalApiServerStatus())
    val status: StateFlow<LocalApiServerStatus> = _status.asStateFlow()

    private val _recentRequests = MutableStateFlow<List<LocalApiRequestLogEntry>>(emptyList())
    val recentRequests: StateFlow<List<LocalApiRequestLogEntry>> = _recentRequests.asStateFlow()

    fun update(transform: (LocalApiServerStatus) -> LocalApiServerStatus) {
        _status.value = transform(_status.value)
    }

    fun set(newStatus: LocalApiServerStatus) {
        _status.value = newStatus
    }

    fun startRequest(
        method: String,
        path: String,
        bodyBytes: Int = 0,
        detail: String? = null,
    ): Long {
        val id = nextLogId.getAndIncrement()
        val entry = LocalApiRequestLogEntry(
            id = id,
            timestampMs = System.currentTimeMillis(),
            method = method,
            path = path,
            statusCode = 0,
            bodyBytes = bodyBytes,
            detail = detail,
            durationMs = 0L,
        )
        _recentRequests.value = (listOf(entry) + _recentRequests.value).take(MAX_LOG_ENTRIES)
        return id
    }

    fun completeRequest(
        id: Long,
        statusCode: Int,
        durationMs: Long,
        detail: String? = null,
    ) {
        val current = _recentRequests.value
        val updated = current.map { entry ->
            if (entry.id == id) {
                entry.copy(
                    statusCode = statusCode,
                    durationMs = durationMs,
                    detail = detail ?: entry.detail,
                )
            } else {
                entry
            }
        }
        _recentRequests.value = updated
    }

    fun recordRequest(
        method: String,
        path: String,
        statusCode: Int,
        clientName: String? = null,
        detail: String? = null,
        durationMs: Long = 0L,
    ) {
        val entry = LocalApiRequestLogEntry(
            id = nextLogId.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            method = method,
            path = path,
            statusCode = statusCode,
            clientName = clientName,
            detail = detail,
            durationMs = durationMs,
        )
        _recentRequests.value = (listOf(entry) + _recentRequests.value).take(MAX_LOG_ENTRIES)
    }

    fun clearRecentRequests() {
        _recentRequests.value = emptyList()
    }
}

class LocalApiServerPrefs(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadConfig(): LocalApiServerConfig {
        val port = prefs.getInt(KEY_PORT, LocalApiServerConfig.DEFAULT_PORT)
            .coerceIn(LocalApiServerConfig.MIN_PORT, LocalApiServerConfig.MAX_PORT)
        val scopeName = prefs.getString(KEY_BIND_SCOPE, BindScope.LOOPBACK.name)
        val bindScope = BindScope.entries.firstOrNull { it.name == scopeName } ?: BindScope.LOOPBACK
        val defaultHttps = bindScope == BindScope.LAN
        val useHttps = prefs.getBoolean(KEY_USE_HTTPS, defaultHttps)
        val allowProxy = prefs.getBoolean(KEY_ALLOW_UPSTREAM_PROXY, false)
        val keepWakeLock = prefs.getBoolean(KEY_KEEP_WAKE_LOCK, false)
        return LocalApiServerConfig(
            port = port,
            bindScope = bindScope,
            useHttps = useHttps,
            allowUpstreamWebApiProxy = allowProxy,
            keepWakeLock = keepWakeLock,
        )
    }

    fun saveConfig(config: LocalApiServerConfig) {
        prefs.edit()
            .putInt(KEY_PORT, config.port.coerceIn(LocalApiServerConfig.MIN_PORT, LocalApiServerConfig.MAX_PORT))
            .putString(KEY_BIND_SCOPE, config.bindScope.name)
            .putBoolean(KEY_USE_HTTPS, config.useHttps)
            .putBoolean(KEY_ALLOW_UPSTREAM_PROXY, config.allowUpstreamWebApiProxy)
            .putBoolean(KEY_KEEP_WAKE_LOCK, config.keepWakeLock)
            .apply()
    }

    fun getOrCreateServerInstanceId(): String {
        val existing = prefs.getString(KEY_SERVER_INSTANCE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_SERVER_INSTANCE_ID, created).apply()
        return created
    }

    companion object {
        private const val PREFS_NAME = "bindx_local_api_server"
        private const val KEY_PORT = "port"
        private const val KEY_BIND_SCOPE = "bind_scope"
        private const val KEY_USE_HTTPS = "use_https"
        private const val KEY_ALLOW_UPSTREAM_PROXY = "allow_upstream_proxy"
        private const val KEY_KEEP_WAKE_LOCK = "keep_wake_lock"
        private const val KEY_SERVER_INSTANCE_ID = "server_instance_id"
    }
}
