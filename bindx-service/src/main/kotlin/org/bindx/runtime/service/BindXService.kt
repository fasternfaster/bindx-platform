package org.bindx.runtime.service

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.core.BindXError
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.IAudioStreamCallback
import org.bindx.core.IBindXService
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.bindx.core.TextPipeHelper
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.security.AppAuthenticator
import org.json.JSONArray
import org.json.JSONObject

class BindXService : Service() {

    private val TAG = "BindXService"
    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val app by lazy { application as BindXApplication }

    private val consentManager by lazy { ConsentNotificationManager(this) }
    private val inferencePipeline by lazy { InferencePipeline(this, consentManager) }
    private val audioStreamHandler by lazy { AudioStreamHandler(this, consentManager) }

    override fun onCreate() {
        super.onCreate()
        TurnHeartbeat.listener = TurnHeartbeat.Listener { appName -> mainHandler.post { onTurnChanged(appName) } }
        Log.i(TAG, "BindXService initialized")
    }

    override fun onDestroy() {
        TurnHeartbeat.listener = null
        mainHandler.removeCallbacks(leaseCheck)
        super.onDestroy()
    }

    private val binder = object : IBindXService.Stub() {
        override fun getServiceVersion(): Int = 1

        override fun registerSession(requestedModalities: List<String>) {
            val callingUid = Binder.getCallingUid()
            serviceScope.launch {
                val cleanedModalities = requestedModalities
                    .flatMap { it.split(",") }
                    .map { it.trim().uppercase() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .ifEmpty { listOf(Modality.TEXT_LLM) }

                val auth = app.appAuthenticator.authenticateCaller(callingUid)
                when (auth) {
                    is AppAuthenticator.AuthResult.Approved -> {
                        val missingModalities = cleanedModalities.filter { !auth.app.allowsModality(it) }
                        if (missingModalities.isNotEmpty()) {
                            val requiresConsent = AppAuthenticator.AuthResult.RequiresConsent(
                                packageName = auth.app.packageName,
                                certHash = auth.app.certHash,
                                appName = auth.app.appName,
                            )
                            consentManager.triggerConsentFlow(requiresConsent, missingModalities)
                        }
                    }

                    is AppAuthenticator.AuthResult.RequiresConsent -> {
                        consentManager.triggerConsentFlow(auth, cleanedModalities)
                    }

                    is AppAuthenticator.AuthResult.Denied -> {
                        Log.w(TAG, "registerSession denied for caller UID $callingUid: ${auth.reason}")
                    }
                }
            }
        }

        override fun hasCapability(modality: String, minTier: String): Boolean {
            val callingUid = Binder.getCallingUid()
            val auth = runBlocking {
                app.appAuthenticator.authenticateCaller(callingUid)
            }
            Log.d(TAG, "hasCapability: modality=$modality, minTier=$minTier, callingUid=$callingUid, auth=$auth")
            if (auth is AppAuthenticator.AuthResult.RequiresConsent) {
                consentManager.triggerConsentFlow(auth, listOf(modality))
                return false
            } else if (auth is AppAuthenticator.AuthResult.Denied) {
                return false
            }

            return runBlocking(Dispatchers.IO) {
                val all = app.syncIndexedModels().filter { it.isAvailable && Modality.isUsable(it.modality) }
                val target = modality.trim().uppercase()
                val models = all.filter { m ->
                    m.modality.equals(modality, ignoreCase = true) ||
                        (target in listOf("TEXT_LLM", "TEXT") && m.modality.equals("TEXT", ignoreCase = true)) ||
                        m.modalitiesCsv.split(',', ';', '|').map { it.trim().uppercase() }.contains(target)
                }
                val match = models.any { ModelTier.satisfies(it.tier, minTier) }
                Log.d(TAG, "hasCapability: $modality match=$match (models=${models.map { it.modelId }})")
                match
            }
        }

        override fun getAvailableModelsJson(modality: String): String {
            val callingUid = Binder.getCallingUid()
            val auth = runBlocking {
                app.appAuthenticator.authenticateCaller(callingUid)
            }
            if (auth is AppAuthenticator.AuthResult.RequiresConsent) {
                consentManager.triggerConsentFlow(auth, listOf(modality))
                return "[]"
            } else if (auth is AppAuthenticator.AuthResult.Denied) {
                return "[]"
            }

            val array = JSONArray()
            val models = runBlocking(Dispatchers.IO) {
                val all = app.syncIndexedModels().filter { it.isAvailable && Modality.isUsable(it.modality) }
                val target = modality.trim().uppercase()
                all.filter { m ->
                    m.modality.equals(modality, ignoreCase = true) ||
                        (target in listOf("TEXT_LLM", "TEXT") && m.modality.equals("TEXT", ignoreCase = true)) ||
                        m.modalitiesCsv.split(',', ';', '|').map { it.trim().uppercase() }.contains(target)
                }
            }
            // IPC-01.5: expose Hub-tuned n_ctx (ModelTuningPrefs) so Spoke gauge/default matches Manager.
            val tuningPrefs = org.bindx.runtime.ui.models.ModelTuningPrefs.prefs(this@BindXService)
            for (m in models) {
                array.put(
                    JSONObject().apply {
                        put("id", m.modelId)
                        put("displayName", m.displayName)
                        put("modality", m.modality)
                        put("tier", m.tier)
                        put("sizeBytes", m.sizeBytes)
                        put("isResident", m.modelId == app.lifecycleManager.loadedModelId)
                        val catalogCtx = m.contextWindow.takeIf { it > 0 } ?: org.bindx.runtime.ui.models.ModelTuningPrefs.DEFAULT_N_CTX
                        put("contextWindow", org.bindx.runtime.ui.models.ModelTuningPrefs.resolveNCtx(tuningPrefs, m.modelId, catalogCtx))
                        put("maxImageEdge", org.bindx.runtime.ui.models.ModelTuningPrefs.resolveVisionMaxEdge(tuningPrefs, m.modelId))
                        put("format", org.bindx.runtime.ui.models.detectModelFormat(m.fileUriString, m.modality))
                        put("modalitiesCsv", m.modalitiesCsv)
                        put("pairedProjectorUriString", m.pairedProjectorUriString.orEmpty())
                        put("pairedDraftModelUriString", m.pairedDraftModelUriString.orEmpty())
                        if (m.modality == Modality.STT) {
                            put("sttMode", resolveSttMode(m))
                        }
                        if (m.modality == Modality.TTS || m.modalitiesCsv.split(',', ';', '|').any { it.trim().equals(Modality.TTS, ignoreCase = true) }) {
                            val voices = org.bindx.runtime.storage.ManifestPackGrouper.getOrResolveVoices(m.modelId, m.fileUriString)
                            put("voices", JSONArray(org.bindx.runtime.common.ui.VoiceNames.normalizeAndGroup(voices)))
                        }
                    },
                )
            }
            return array.toString()
        }

        /** Classify STT catalog rows for Spoke Chat (streaming Sherpa vs batch Whisper). */
        private fun resolveSttMode(m: org.bindx.runtime.data.db.LocalModelEntity): String {
            val name = "${m.modelId} ${m.displayName}".lowercase()
            val uri = m.fileUriString.lowercase()
            val leaf = uri.substringAfterLast('/').substringAfterLast('%')
            return when {
                "sherpa" in name || "zipformer" in name || "nemo-streaming" in name ||
                    "transducer" in name || "streaming" in name -> "streaming"

                "whisper" in name -> "batch"

                leaf.endsWith(".bin") || leaf.endsWith(".ggml") || leaf.endsWith(".pt") -> "batch"

                // Unified Sherpa packs use a directory / tree URI (AST-01.5).
                uri.contains("/tree/") || !leaf.contains('.') -> "streaming"

                else -> "batch"
            }
        }

        override fun streamInference(request: InferenceRequest, callback: IInferenceCallback): ParcelFileDescriptor {
            val callingUid = Binder.getCallingUid()
            val pipe = TokenPipeHelper.createPipe()
            val readEnd = pipe[0]
            val writeEnd = pipe[1]
            serviceScope.launch {
                handleInference(callingUid, request, callback, writeEnd)
            }
            return readEnd
        }

        override fun cancelInference(requestId: String) {
            inferencePipeline.cancelInference(requestId)
            audioStreamHandler.cancelAudioStream(requestId)
        }

        override fun recordSpokeAudit(
            request: InferenceRequest,
            responseText: String?,
            routeUsed: String?,
            durationMs: Long,
            promptTokens: Int,
            completionTokens: Int,
            timestampMs: Long,
        ) {
            val callingUid = Binder.getCallingUid()
            serviceScope.launch {
                handleRecordSpokeAudit(
                    callingUid = callingUid,
                    request = request,
                    responseText = responseText,
                    routeUsed = routeUsed,
                    durationMs = durationMs,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    timestampMs = timestampMs,
                )
            }
        }

        override fun startAudioStream(request: InferenceRequest, callback: IAudioStreamCallback): SharedMemory {
            val callingUid = Binder.getCallingUid()
            return audioStreamHandler.handleStartAudioStream(callingUid, request, callback)
        }

        override fun advanceAudioWritePointer(requestId: String, bytesWritten: Long) {
            audioStreamHandler.handleAdvanceAudioWritePointer(requestId, bytesWritten)
        }

        override fun countContextSuffix(text: String?): Int {
            val callingUid = Binder.getCallingUid()
            val auth = runBlocking { app.appAuthenticator.authenticateCaller(callingUid) }
            if (auth !is AppAuthenticator.AuthResult.Approved) return -1
            val body = text ?: return -1
            val worker = app.workerProcessManager.getWorker() ?: return -1
            return try {
                worker.countContextSuffix(body)
            } catch (e: Exception) {
                Log.w(TAG, "countContextSuffix failed: ${e.message}")
                -1
            }
        }

        override fun endAudioStream(requestId: String) {
            audioStreamHandler.handleEndAudioStream(requestId)
        }
    }

    companion object {
        const val ACTION_ELEVATE_FOREGROUND = "org.bindx.runtime.action.ELEVATE_FOREGROUND"
        const val ACTION_DROP_FOREGROUND = "org.bindx.runtime.action.DROP_FOREGROUND"
        const val EXTRA_APP_NAME = "extra_app_name"
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_ELEVATE_FOREGROUND -> {
                val appName = intent.getStringExtra(EXTRA_APP_NAME) ?: lastInferenceAppName
                TurnHeartbeat.lease.hold()
                holdForeground(appName, "Preparing your answer…")
                scheduleLeaseCheck()
            }

            ACTION_DROP_FOREGROUND -> {
                if (TurnHeartbeat.lease.dropAllowed()) {
                    dropForeground("idle unload")
                } else {
                    Log.i(TAG, "Drop request ignored: ${TurnHeartbeat.lease.activeTurns()} turn(s) active")
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private suspend fun handleInference(
        callingUid: Int,
        request: InferenceRequest,
        callback: IInferenceCallback,
        tokenPipe: ParcelFileDescriptor,
    ) {
        val branchReason = CanonicalSessionId.branchRejectReason(request)
        if (branchReason != null) {
            rejectForbidden(tokenPipe, callback, branchReason)
            return
        }
        // Resolve pipe after auth check preparation, with timeout and hard failure
        val effectiveRequest = if (request.promptPipe != null) {
            try {
                withContext(Dispatchers.IO) {
                    withTimeout(15000L) {
                        TextPipeHelper.resolveRequest(request)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Pipe resolve failed for ${request.requestId}: ${e.message}", e)
                try {
                    val writer = TokenPipeWriter(TokenPipeHelper.openOutputStream(tokenPipe))
                    writer.writeError(BindXError.ERROR_INTERNAL, "Failed to read large prompt from pipe: ${e.message}")
                    writer.close()
                } catch (_: Exception) {}
                TokenPipeHelper.closePipe(tokenPipe)
                callback.onError(BindXError.ERROR_INTERNAL, "Failed to read large prompt from pipe: ${e.message}")
                return
            }
        } else {
            request
        }

        val frameMemory = effectiveRequest.frameMemory
        if (frameMemory != null) {
            withContext(Dispatchers.IO) {
                org.bindx.runtime.privacy.AuditRetention.getOrPersistAttachedFrame(
                    this@BindXService,
                    effectiveRequest.requestId,
                    frameMemory,
                )
            }
        }
        val workerMapsFrame = effectiveRequest.modality == Modality.TEXT_LLM ||
            effectiveRequest.modality.equals("TEXT", ignoreCase = true) ||
            effectiveRequest.modality == Modality.VISION ||
            effectiveRequest.modality == Modality.TEXT_TO_IMAGE
        val frame = if (frameMemory != null && !workerMapsFrame) {
            try {
                val mapped = withContext(Dispatchers.IO) {
                    FrameMemoryHelper.map(frameMemory)
                }
                Log.i(
                    TAG,
                    "FRAME_MAPPED ${mapped.width}x${mapped.height} direct=${mapped.pixels.isDirect} readonly=${mapped.pixels.isReadOnly} bytes=${mapped.pixels.remaining()}",
                )
                mapped
            } catch (e: Exception) {
                Log.e(TAG, "Frame map failed for ${effectiveRequest.requestId}: ${e.message}", e)
                try {
                    frameMemory.close()
                } catch (_: Exception) {}
                try {
                    val writer = TokenPipeWriter(TokenPipeHelper.openOutputStream(tokenPipe))
                    writer.writeError(BindXError.ERROR_INTERNAL, "Failed to map frame: ${e.message}")
                    writer.close()
                } catch (_: Exception) {}
                TokenPipeHelper.closePipe(tokenPipe)
                callback.onError(BindXError.ERROR_INTERNAL, "Failed to map frame: ${e.message}")
                return
            }
        } else {
            null
        }

        var handed = false
        try {
            val authResult = app.appAuthenticator.authenticateCaller(callingUid, requiredModality = effectiveRequest.modality)
            when (authResult) {
                is AppAuthenticator.AuthResult.RequiresConsent -> {
                    // Escalate dynamically for the requested modality
                    consentManager.triggerConsentFlow(authResult, listOf(effectiveRequest.modality))
                    val mods = consentManager.getPendingModalities(authResult.packageName)
                        .ifEmpty { listOf(effectiveRequest.modality) }
                    val consentIntent = consentManager.createConsentIntent(
                        packageName = authResult.packageName,
                        certHash = authResult.certHash,
                        appName = authResult.appName,
                        modalities = mods,
                    )
                    callback.onConsentRequired(consentIntent)

                    val approvedApp = consentManager.awaitUserConsent(
                        packageName = authResult.packageName,
                        certHash = authResult.certHash,
                        requiredModality = effectiveRequest.modality,
                        timeoutMs = 600_000L,
                    )
                    consentManager.dismissConsentNotification(authResult.packageName)

                    if (approvedApp != null && !approvedApp.isBlocked && !approvedApp.isExpired()) {
                        handed = true
                        val canonicalRequest = CanonicalSessionId.apply(
                            callingUid = callingUid,
                            packageName = approvedApp.packageName,
                            request = effectiveRequest,
                        )
                        inferencePipeline.executeApprovedInference(
                            appInfo = approvedApp,
                            request = canonicalRequest,
                            callback = callback,
                            scope = serviceScope,
                            frame = frame,
                            tokenPipe = tokenPipe,
                        )
                    } else {
                        try {
                            val writer = TokenPipeWriter(TokenPipeHelper.openOutputStream(tokenPipe))
                            writer.writeError(
                                BindXError.ERROR_UNAUTHORIZED,
                                "Authorization for ${authResult.appName} was not granted or timed out.",
                            )
                            writer.close()
                        } catch (_: Exception) {}
                        TokenPipeHelper.closePipe(tokenPipe)
                        callback.onError(
                            BindXError.ERROR_UNAUTHORIZED,
                            "Authorization for ${authResult.appName} was not granted or timed out.",
                        )
                    }
                }

                is AppAuthenticator.AuthResult.Denied -> {
                    try {
                        val writer = TokenPipeWriter(TokenPipeHelper.openOutputStream(tokenPipe))
                        writer.writeError(authResult.errorCode, authResult.reason)
                        writer.close()
                    } catch (_: Exception) {}
                    TokenPipeHelper.closePipe(tokenPipe)
                    callback.onError(authResult.errorCode, authResult.reason)
                }

                is AppAuthenticator.AuthResult.Approved -> {
                    handed = true
                    val canonicalRequest = CanonicalSessionId.apply(
                        callingUid = callingUid,
                        packageName = authResult.app.packageName,
                        request = effectiveRequest,
                    )
                    inferencePipeline.executeApprovedInference(
                        appInfo = authResult.app,
                        request = canonicalRequest,
                        callback = callback,
                        scope = serviceScope,
                        frame = frame,
                        tokenPipe = tokenPipe,
                    )
                }
            }
        } finally {
            if (!handed) {
                frame?.close()
                TokenPipeHelper.closePipe(tokenPipe)
            }
        }
    }

    /**
     * Persist a client-supplied audit row. Requires the caller to already be an
     * authorized spoke app (any modality). Does not escalate STT consent — Chat
     * platform-SpeechRecognizer fallback only needs Hub to store the row.
     */
    private suspend fun handleRecordSpokeAudit(
        callingUid: Int,
        request: InferenceRequest,
        responseText: String?,
        routeUsed: String?,
        durationMs: Long,
        promptTokens: Int,
        completionTokens: Int,
        timestampMs: Long,
    ) {
        if (CanonicalSessionId.branchRejectReason(request) != null) {
            Log.w(TAG, "recordSpokeAudit rejected: ${CanonicalSessionId.BRANCH_REQUIRES_PARENT}")
            return
        }
        val resolvedAuditRequest = if (request.promptPipe != null) {
            try {
                withContext(Dispatchers.IO) {
                    withTimeout(15000L) {
                        TextPipeHelper.resolveRequest(request)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Pipe resolve failed in audit: ${e.message}", e)
                return
            }
        } else {
            request
        }

        val authResult = app.appAuthenticator.authenticateCaller(callingUid, requiredModality = null)
        when (authResult) {
            is AppAuthenticator.AuthResult.Approved -> {
                val canonicalRequest = CanonicalSessionId.apply(
                    callingUid = callingUid,
                    packageName = authResult.app.packageName,
                    request = resolvedAuditRequest,
                )
                inferencePipeline.recordClientAudit(
                    appInfo = authResult.app,
                    request = canonicalRequest,
                    responseText = responseText,
                    routeUsed = routeUsed,
                    durationMs = durationMs,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    timestampMs = timestampMs,
                )
            }

            is AppAuthenticator.AuthResult.RequiresConsent -> {
                Log.w(TAG, "recordSpokeAudit skipped — ${authResult.packageName} not yet authorized")
            }

            is AppAuthenticator.AuthResult.Denied -> {
                Log.w(TAG, "recordSpokeAudit denied: ${authResult.reason}")
            }
        }
    }

    private fun rejectForbidden(
        tokenPipe: ParcelFileDescriptor,
        callback: IInferenceCallback,
        message: String,
    ) {
        try {
            val writer = TokenPipeWriter(TokenPipeHelper.openOutputStream(tokenPipe))
            writer.writeError(BindXError.ERROR_FORBIDDEN, message)
            writer.close()
        } catch (_: Exception) {}
        TokenPipeHelper.closePipe(tokenPipe)
        callback.onError(BindXError.ERROR_FORBIDDEN, message)
    }

    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private var lastInferenceAppName: String = "Spoke"
    private fun dropForeground(reason: String) {
        synchronized(this) {
            mainHandler.removeCallbacks(leaseCheck)
            TurnHeartbeat.lease.released()
            try {
                if (wakeLock?.isHeld == true) {
                    wakeLock?.release()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not release WakeLock: ${e.message}")
            }
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
                Log.i(TAG, "Dropped foreground service state: $reason")
            } catch (e: Exception) {
                Log.w(TAG, "Could not stop foreground: ${e.message}")
            }
        }
    }

    /** Lease deadline check ([ForegroundLease]); re-armed from the last heartbeat. */
    private val leaseCheck = Runnable {
        val lease = TurnHeartbeat.lease
        val resident = app.lifecycleManager.isModelLoaded.get()
        if (lease.expired(TurnHeartbeat.now(), resident)) {
            val reason = if (lease.activeTurns() > 0) {
                "no heartbeat for ${lease.hungTimeoutMs} ms with ${lease.activeTurns()} turn(s) active"
            } else {
                "idle"
            }
            dropForeground(reason)
        } else {
            scheduleLeaseCheck()
        }
    }

    private fun scheduleLeaseCheck() {
        mainHandler.removeCallbacks(leaseCheck)
        val deadline = TurnHeartbeat.lease.deadline(app.lifecycleManager.isModelLoaded.get()) ?: return
        mainHandler.postDelayed(leaseCheck, maxOf(0L, deadline - TurnHeartbeat.now()))
    }

    /** Turn start (appName set) or finish (null), on the main thread. */
    private fun onTurnChanged(appName: String?) {
        if (appName != null) {
            holdForeground(appName, "Preparing your answer…")
        }
        scheduleLeaseCheck()
    }

    private fun holdForeground(appName: String, status: String) {
        synchronized(this) {
            lastInferenceAppName = appName
            try {
                if (wakeLock == null) {
                    val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                    wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "bindx:inference_wakelock")
                }
                if (wakeLock?.isHeld != true) {
                    // Held until the lease drops. A live turn may run longer than 3 minutes.
                    wakeLock?.acquire()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not acquire WakeLock: ${e.message}")
            }
            postInferenceNotification(appName, status)
        }
    }

    private fun postInferenceNotification(appName: String, status: String) {
        try {
            val notification = buildInferenceNotification(appName, status)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    1001,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(1001, notification)
            }
        } catch (e: Exception) {
            Log.w("BindXService", "Could not promote to foreground service: ${e.message}")
        }
    }

    private fun loadAppIcon(appName: String): android.graphics.Bitmap? = try {
        val pm = packageManager
        val info = pm.getInstalledApplications(0).firstOrNull {
            pm.getApplicationLabel(it).toString().equals(appName, ignoreCase = true) || it.packageName == appName
        }
        info?.let {
            val icon = pm.getApplicationIcon(it)
            if (icon is android.graphics.drawable.BitmapDrawable && icon.bitmap != null) {
                icon.bitmap
            } else {
                org.bindx.runtime.ui.components.drawableToBitmap(icon)
            }
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Single ongoing notification (id 1001) updated in place for LLM/TTS phases.
     * Avoids duplicate shade entries when voice turns chain generating → speaking.
     */
    private fun buildInferenceNotification(appName: String, status: String = "Preparing your answer…"): Notification {
        val builder = NotificationCompat.Builder(this, BindXApplication.INFERENCE_CHANNEL_ID)
            .setContentTitle("BindX: $status")
            .setContentText("Preparing your answer for $appName…")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        loadAppIcon(appName)?.let { builder.setLargeIcon(it) }
        return builder.build()
    }
}
