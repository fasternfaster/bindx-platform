package org.bindx.manager.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.R

/**
 * User-started Foreground Service hosting the local/LAN OpenAI-compatible HTTP(S) gateway
 * inside org.bindx.manager (:bindx-ui), preserving :bindx-service's zero-INTERNET boundary (SEC-08.1).
 */
class LocalApiServerService : Service() {

    private var httpServer: LocalHttpServer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopServerAndSelf()
                return START_NOT_STICKY
            }

            ACTION_START, null -> {
                startServer()
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopServerInternal()
        super.onDestroy()
    }

    private fun startServer() {
        stopServerInternal()
        val app = application as ModelManagerApp
        val prefs = LocalApiServerPrefs(this)
        val config = prefs.loadConfig()
        val instanceId = prefs.getOrCreateServerInstanceId()
        val hostDisplay = NetworkAddressResolver.getDisplayHostForScope(config.bindScope)

        ensureNotificationChannel()
        val initialStatus = LocalApiServerStatus(
            running = true,
            hostDisplay = hostDisplay,
            port = config.port,
            useHttps = config.useHttps,
            bindScope = config.bindScope,
            activeClientCount = 0,
            certFingerprintSha256 = null,
            error = null,
        )
        startAsForeground(buildNotification(initialStatus))

        try {
            val tlsMaterial = if (config.useHttps) {
                createTlsManager(this, app).loadOrGenerate()
            } else {
                null
            }

            if (config.keepWakeLock) {
                acquireWakeLock()
            }

            val server = LocalHttpServer(
                bindAddress = config.bindScope.bindAddress,
                port = config.port,
                sslContext = tlsMaterial?.sslContext,
                serverInstanceId = instanceId,
                router = HttpRouter { request ->
                    routeAuthenticatedRequest(app, request)
                },
                onActiveConnectionsChanged = { count ->
                    LocalApiServerStateHolder.update { it.copy(activeClientCount = count) }
                    updateNotification(LocalApiServerStateHolder.status.value)
                },
            )
            server.start()
            httpServer = server

            val liveStatus = LocalApiServerStatus(
                running = true,
                hostDisplay = hostDisplay,
                port = server.actualPort,
                useHttps = config.useHttps,
                bindScope = config.bindScope,
                activeClientCount = 0,
                certFingerprintSha256 = tlsMaterial?.fingerprintSha256,
                error = null,
            )
            LocalApiServerStateHolder.set(liveStatus)
            updateNotification(liveStatus)
            Log.i(TAG, "Local OpenAI API server started at ${liveStatus.baseUrl} (bind=${config.bindScope.bindAddress})")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start Local OpenAI API server", e)
            val errMsg = e.message ?: e.javaClass.simpleName
            LocalApiServerStateHolder.set(
                LocalApiServerStatus(
                    running = false,
                    hostDisplay = hostDisplay,
                    port = config.port,
                    useHttps = config.useHttps,
                    bindScope = config.bindScope,
                    error = "Failed to start server: $errMsg",
                ),
            )
            stopServerAndSelf()
        }
    }

    private fun routeAuthenticatedRequest(
        app: ModelManagerApp,
        request: HttpRequest,
    ): HttpResult {
        val requiredModality = when {
            request.path == "/v1/models" && request.method == "GET" -> null
            request.path == "/v1/chat/completions" && request.method == "POST" -> "TEXT_LLM"
            request.path == "/v1/responses" && request.method == "POST" -> "TEXT_LLM"
            request.path == "/v1/audio/transcriptions" && request.method == "POST" -> "SPEECH_TO_TEXT"
            request.path == "/v1/audio/speech" && request.method == "POST" -> "TEXT_TO_SPEECH"
            request.path == "/v1/images/generations" && request.method == "POST" -> "TEXT_TO_IMAGE"
            else -> return HttpResult.Buffered.openAiError(404, "Unknown endpoint: ${request.path}", type = "not_found_error")
        }

        val auth = app.localApiClientStore.authorizeRequest(
            authorizationHeader = request.header("authorization"),
            requiredModality = requiredModality,
            hubGrantLookup = { virtualPkg -> HubClientConsentBridge.queryClientGrant(this, virtualPkg) },
        )
        return when (auth) {
            is BearerAuthResult.Unauthorized -> {
                HttpResult.Buffered.openAiError(
                    statusCode = 401,
                    message = auth.reason,
                    type = "authentication_error",
                    code = "invalid_api_key",
                )
            }

            is BearerAuthResult.Forbidden -> {
                HttpResult.Buffered.openAiError(
                    statusCode = 403,
                    message = auth.reason,
                    type = "permission_error",
                    code = "modality_not_granted",
                )
            }

            is BearerAuthResult.Authorized -> {
                HttpResult.Buffered.openAiError(
                    statusCode = 501,
                    message = "Endpoint ${request.path} authorized for ${auth.client.appName} (implementation pending Phase 4)",
                    type = "not_implemented_error",
                )
            }
        }
    }

    private fun stopServerAndSelf() {
        stopServerInternal()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun stopServerInternal() {
        runCatching { httpServer?.stop() }
        httpServer = null
        releaseWakeLock()
        LocalApiServerStateHolder.update {
            it.copy(running = false, activeClientCount = 0)
        }
    }

    private fun acquireWakeLock() {
        releaseWakeLock()
        val pm = getSystemService(PowerManager::class.java) ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BindX:LocalApiServer").apply {
            setReferenceCounted(false)
            acquire(MAX_WAKELOCK_MS)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
    }

    private fun startAsForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Local OpenAI API Server",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Persistent status while BindX Manager's OpenAI-compatible HTTP(S) server is running."
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(status: LocalApiServerStatus) {
        if (!status.running) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(status))
    }

    private fun buildNotification(status: LocalApiServerStatus): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val stopIntent = Intent(this, LocalApiServerService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val clientsLabel = if (status.activeClientCount == 1) "1 active request" else "${status.activeClientCount} active requests"
        val body = "${status.baseUrl} • $clientsLabel"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("BindX OpenAI API Server")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(0, "Stop", stopPendingIntent)
            .build()
    }

    companion object {
        private const val TAG = "LocalApiServerService"
        private const val CHANNEL_ID = "bindx_local_api_server"
        private const val NOTIFICATION_ID = 4301
        private const val ACTION_START = "org.bindx.manager.server.ACTION_START"
        private const val ACTION_STOP = "org.bindx.manager.server.ACTION_STOP"
        private const val TLS_PASSWORD_VAULT_KEY = "LOCAL_API_TLS_KEYSTORE_PW"
        private const val MAX_WAKELOCK_MS = 6L * 60L * 60L * 1000L

        fun start(context: Context) {
            val intent = Intent(context, LocalApiServerService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, LocalApiServerService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun createTlsManager(context: Context, app: ModelManagerApp): TlsCertificateManager {
            val ksFile = File(context.filesDir, "local_api_tls.p12")
            return TlsCertificateManager(ksFile) {
                val existing = app.vault.getApiKey(TLS_PASSWORD_VAULT_KEY)
                val pw = if (!existing.isNullOrBlank()) {
                    existing
                } else {
                    TlsCertificateManager.generateRandomPassword().also {
                        app.vault.storeApiKey(TLS_PASSWORD_VAULT_KEY, it)
                    }
                }
                pw.toCharArray()
            }
        }

        fun exportCertFile(context: Context, app: ModelManagerApp): File {
            val mgr = createTlsManager(context, app)
            val material = mgr.loadOrGenerate()
            val outFile = File(File(context.cacheDir, "server_certs"), "bindx-local-api.crt")
            return mgr.writeCertFile(material.certificate, outFile)
        }
    }
}
