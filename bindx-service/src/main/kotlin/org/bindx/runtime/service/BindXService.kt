package org.bindx.runtime.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.core.AudioMemoryHelper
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
import org.bindx.runtime.R
import org.bindx.runtime.engine.KeepWarm
import org.bindx.runtime.privacy.AuditCapture
import org.bindx.runtime.security.AppAuthenticator
import org.bindx.runtime.telemetry.BatteryLifecycleTelemetryLogger
import org.json.JSONArray
import org.json.JSONObject

class BindXService : Service() {

    private val TAG = "BindXService"
    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val app by lazy { application as BindXApplication }

    private val consentManager by lazy { ConsentNotificationManager(this) }
    private val inferencePipeline by lazy { InferencePipeline(this, consentManager) }
    private val audioStreamHandler by lazy { AudioStreamHandler(this, consentManager) }
    private val activeBindingsCount = AtomicInteger(0)

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    Log.i(TAG, "Screen turned OFF broadcast received")
                    app.lifecycleManager.onScreenOff()
                }

                Intent.ACTION_SCREEN_ON -> {
                    Log.i(TAG, "Screen turned ON broadcast received")
                    app.lifecycleManager.onScreenOn()
                }
            }
        }
    }

    private val cloudSyncReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == "org.bindx.runtime.action.SYNC_CLOUD_MODELS") {
                Log.i(TAG, "SYNC_CLOUD_MODELS broadcast received, refreshing cloud models")
                app.appScope.launch(Dispatchers.IO) {
                    app.syncCloudModels()
                    app.notifySpokesCloudModelsChanged()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        TurnHeartbeat.listener = TurnHeartbeat.Listener { caller -> mainHandler.post { onTurnChanged(caller) } }
        TurnHeartbeat.lease.keepsWarm = { KeepWarm.read(this).holds }
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        registerReceiver(screenReceiver, screenFilter)
        val syncFilter = IntentFilter("org.bindx.runtime.action.SYNC_CLOUD_MODELS")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(cloudSyncReceiver, syncFilter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(cloudSyncReceiver, syncFilter)
        }
        Log.i(TAG, "BindXService initialized and registered screenReceiver and cloudSyncReceiver")
    }

    override fun onDestroy() {
        TurnHeartbeat.listener = null
        mainHandler.removeCallbacks(leaseCheck)
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {}
        try {
            unregisterReceiver(cloudSyncReceiver)
        } catch (_: Exception) {}
        super.onDestroy()
    }

    private val binder = object : IBindXService.Stub() {
        override fun getServiceVersion(): Int = 1

        override fun registerSession(requestedModalities: List<String>) {
            val callingUid = Binder.getCallingUid()
            val cleanedModalities = requestedModalities
                .filterNot { it.startsWith("priority_endpoint:") }
                .flatMap { it.split(",") }
                .map { it.trim().uppercase() }
                .filter { it.isNotEmpty() }
                .distinct()
                .ifEmpty { listOf(Modality.TEXT_LLM) }
            val callingPackage = packageManager.getPackagesForUid(callingUid)?.firstOrNull()
            if (!callingPackage.isNullOrBlank()) {
                consentManager.rememberSessionModalities(callingPackage, cleanedModalities)
            }
            app.appScope.launch {
                runCatching { app.cloudGatewayBridge.getService()?.registerSession(requestedModalities) }
            }
            serviceScope.launch {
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
                val webApiAllowed = (auth as? AppAuthenticator.AuthResult.Approved)?.app?.allowWebApi ?: true
                val all = app.syncIndexedModels().filter { it.isAvailable && Modality.isUsable(it.modality) && (webApiAllowed || !(it.isCloud || it.fileUriString.startsWith("webapi://"))) }
                val target = modality.trim().uppercase()
                val models = all.filter { m ->
                    val isTextRequest = target in listOf(Modality.TEXT_LLM, "TEXT")
                    val hasTextCapability = m.modality.contains("TEXT", ignoreCase = true) ||
                        m.modalitiesCsv.split(',', ';', '|').any { tag ->
                            val clean = tag.trim()
                            clean.equals(Modality.TEXT_LLM, ignoreCase = true) || clean.equals("TEXT", ignoreCase = true)
                        }
                    m.modality.equals(modality, ignoreCase = true) ||
                        (isTextRequest && hasTextCapability) ||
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
                val consentModalities = if (modality.isBlank()) {
                    consentManager.getSessionModalities(auth.packageName).ifEmpty { listOf(Modality.TEXT_LLM) }
                } else {
                    listOf(modality.trim())
                }
                consentManager.triggerConsentFlow(auth, consentModalities)
                return "[]"
            } else if (auth is AppAuthenticator.AuthResult.Denied) {
                return "[]"
            }

            val array = JSONArray()
            val models = runBlocking(Dispatchers.IO) {
                val webApiAllowed = (auth as? AppAuthenticator.AuthResult.Approved)?.app?.allowWebApi ?: true
                val all = app.syncIndexedModels().filter { (it.isAvailable || it.isCloud || it.fileUriString.startsWith("webapi://")) && Modality.isUsable(it.modality) && (webApiAllowed || !(it.isCloud || it.fileUriString.startsWith("webapi://"))) }
                val target = modality.trim().uppercase()
                if (target.isEmpty()) {
                    all
                } else {
                    all.filter { m ->
                        val isTextRequest = target in listOf(Modality.TEXT_LLM, "TEXT")
                        val hasTextCapability = m.modality.contains("TEXT", ignoreCase = true) ||
                            m.modalitiesCsv.split(',', ';', '|').any { tag ->
                                val clean = tag.trim()
                                clean.equals(Modality.TEXT_LLM, ignoreCase = true) || clean.equals("TEXT", ignoreCase = true)
                            }
                        m.modality.equals(modality, ignoreCase = true) ||
                            (isTextRequest && hasTextCapability) ||
                            m.modalitiesCsv.split(',', ';', '|').map { it.trim().uppercase() }.contains(target)
                    }
                }
            }
            // IPC-01.5: expose Hub-tuned n_ctx (ModelTuningPrefs) so Spoke gauge/default matches Manager.
            val tuningPrefs = org.bindx.runtime.ui.models.ModelTuningPrefs.prefs(this@BindXService)
            val favoriteBook = org.bindx.runtime.ui.models.ModalityFavoriteStore.read(tuningPrefs)
            org.bindx.runtime.storage.ModelFileDigest.schedule(this@BindXService, models)
            // One line per catalog build. The pipeline panel polls this and the client awaits it on its main
            // thread, so a two-second build is six hundred dropped frames; the stages are timed so the next
            // report names the cost instead of guessing at it.
            val tCatalog = android.os.SystemClock.elapsedRealtime()
            var digestMs = 0L
            var probeMs = 0L
            var voicesMs = 0L
            for (m in models) {
                array.put(
                    JSONObject().apply {
                        put("id", m.modelId)
                        put("displayName", m.displayName)
                        put("modality", m.modality)
                        put("tier", m.tier)
                        put("sizeBytes", m.sizeBytes)
                        val isLoadedModel = m.modelId == app.lifecycleManager.loadedModelId && app.lifecycleManager.isModelLoaded.get()
                        put("isResident", m.modelId == app.lifecycleManager.loadedModelId)
                        val isCloud = m.isCloud || m.fileUriString.startsWith("webapi://")
                        val catalogCtx = when {
                            isCloud -> m.contextWindow.takeIf { it >= org.bindx.runtime.ui.models.TEXT_CONTEXT_TYPED_MIN }
                                ?: org.bindx.runtime.ui.models.ModelTuningPrefs.DEFAULT_N_CTX
                            m.hasSidecar -> m.contextWindow.takeIf { it > 0 }
                                ?: org.bindx.runtime.ui.models.ModelTuningPrefs.DEFAULT_N_CTX
                            else -> org.bindx.runtime.ui.models.ModelTuningPrefs.modelDefaultNCtx(m.contextWindow, hasSidecar = false)
                        }
                        put("contextWindow", if (isCloud) catalogCtx else org.bindx.runtime.ui.models.ModelTuningPrefs.resolveNCtx(tuningPrefs, m.modelId, catalogCtx))
                        put("maxImageEdge", org.bindx.runtime.ui.models.ModelTuningPrefs.resolveVisionMaxEdge(tuningPrefs, m.modelId))
                        put("visionMaxEdgeImportant", org.bindx.runtime.ui.models.ModelTuningPrefs.isVisionMaxEdgeImportant(tuningPrefs, m.modelId))
                        val isVisionCandidate = !isCloud && (
                            !m.pairedProjectorUriString.isNullOrBlank() ||
                                m.modality.contains("VISION", ignoreCase = true) ||
                                m.modalitiesCsv.contains("VISION", ignoreCase = true)
                            )
                        val visionGeom = if (isVisionCandidate) {
                            org.bindx.runtime.storage.GgufVisionCaps.inspect(this@BindXService, m)
                        } else {
                            null
                        }
                        if (visionGeom != null && visionGeom.isDynamicTokenBudget) {
                            put("visionPatchPx", visionGeom.patchPx)
                            put("visionMinTokens", visionGeom.minTokens)
                            put("visionMaxTokens", visionGeom.maxTokens)
                            put(
                                "visionTokenBudget",
                                org.bindx.runtime.ui.models.ModelTuningPrefs.resolveVisionTokenBudget(
                                    tuningPrefs,
                                    m.modelId,
                                    visionGeom.minTokens,
                                    visionGeom.maxTokens,
                                ),
                            )
                            put(
                                "visionTokenBudgetImportant",
                                org.bindx.runtime.ui.models.ModelTuningPrefs.isVisionTokenBudgetImportant(tuningPrefs, m.modelId),
                            )
                            put(
                                "visionVideoTokenBudget",
                                org.bindx.runtime.ui.models.ModelTuningPrefs.resolveGlobalVisionVideoTokenBudget(tuningPrefs),
                            )
                        }
                        put("isCloud", isCloud)
                        put(
                            "loadedContextWindow",
                            if (!isCloud && isLoadedModel) app.lifecycleManager.loadedNCtx else 0,
                        )
                        put(
                            "growContext",
                            if (isCloud || !org.bindx.runtime.ui.models.usesLinearContextSlider(m.modality)) {
                                false
                            } else {
                                org.bindx.runtime.ui.models.ModelTuningPrefs.resolveGrowContext(tuningPrefs, m.modelId)
                            },
                        )
                        put("providerName", m.providerName)
                        put("isAvailable", m.isAvailable)
                        if (!m.classificationError.isNullOrBlank()) {
                            put("classificationError", m.classificationError)
                        }
                        val format = if (isCloud) "API" else org.bindx.runtime.ui.models.detectModelFormat(m.fileUriString, m.modality)
                        put("format", format)
                        // Saved acceleration setting as the concrete backend a load runs on (GPU / NPU / CPU, never AUTO).
                        val ggufGpu = format.equals("GGUF", ignoreCase = true) && org.bindx.runtime.engine.LlamaGpuSupport.isAvailable(this@BindXService)
                        put(
                            "acceleration",
                            if (isCloud) {
                                ""
                            } else {
                                org.bindx.runtime.ui.models.contextLoadAccelerator(
                                    m.fileUriString,
                                    org.bindx.runtime.ui.models.ModelTuningPrefs.resolveAccelerationPreference(tuningPrefs, m.modelId, format, ggufGpu),
                                ).name
                            },
                        )
                        put("modalitiesCsv", m.modalitiesCsv)
                        val favoriteSource = org.bindx.runtime.common.ModalityFavorites.sourceKey(m.modelId, m.fileUriString, isCloud)
                        val modelTags = org.bindx.runtime.common.ui.ModalityTags.of(m.modality, m.modalitiesCsv).toSet()
                        val favoriteCsv = favoriteBook.modalitiesFor(m.modelId, favoriteSource)
                            .filter { it in modelTags }
                            .sortedBy { tag ->
                                val index = org.bindx.runtime.common.ui.ModalityTags.ORDER.indexOf(tag)
                                if (index < 0) Int.MAX_VALUE else index
                            }
                            .joinToString(",")
                        put("favoriteModalities", favoriteCsv)
                        val canCallTools = org.bindx.runtime.storage.localModelCanCallTools(this@BindXService, m)
                        if (canCallTools != null) put("canCallTools", canCallTools)
                        val canThink = org.bindx.runtime.storage.localModelCanThink(this@BindXService, m)
                        if (canThink != null) put("canThink", canThink)
                        val supportedEfforts = org.bindx.runtime.cloud.CloudGatewayBridge.supportedReasoningEffortsFor(m.modelId)
                        if (supportedEfforts.isNotEmpty()) {
                            put("supportedReasoningEfforts", JSONArray(supportedEfforts))
                        }
                        val hubThinkingEnabled = canThink != false &&
                            org.bindx.runtime.ui.models.ModelTuningPrefs.loadThinkingChoice(tuningPrefs, m.modelId).tier !=
                            org.bindx.runtime.ui.models.ThinkingTier.OFF
                        put("hubThinkingEnabled", hubThinkingEnabled)
                        val hubThinkingLockedOff = !hubThinkingEnabled &&
                            tuningPrefs.getBoolean(org.bindx.runtime.ui.models.ModelTuningPrefs.maxThoughtTokensImportantKey(m.modelId), false)
                        put("hubThinkingLockedOff", hubThinkingLockedOff)
                        var stageMs = android.os.SystemClock.elapsedRealtime()
                        put("fileSha256s", JSONArray(org.bindx.runtime.storage.ModelFileDigest.digestsFor(this@BindXService, m)))
                        put("digestSettled", org.bindx.runtime.storage.ModelFileDigest.isSettled(this@BindXService, m))
                        digestMs += android.os.SystemClock.elapsedRealtime() - stageMs
                        put("ttsRules", org.bindx.runtime.storage.Lfm3DepthManifest.ttsRules(m.fileUriString, app))
                        put("pairedProjectorUriString", m.pairedProjectorUriString.orEmpty())
                        put("pairedDraftModelUriString", m.pairedDraftModelUriString.orEmpty())
                        stageMs = android.os.SystemClock.elapsedRealtime()
                        val sttEngine = SttEngineResolver.detect(m, app)
                        probeMs += android.os.SystemClock.elapsedRealtime() - stageMs
                        // Also for a text row: an all-in-one pack that streams still needs to say so, or the
                        // picker cannot offer it for the microphone no matter what its files declare
                        // (SPEC STT-05.2). A Web API row has no projector. It is live only when the
                        // provider model list reported architecture.audio_stream (SPEC STT-05.3).
                        val sttMode = sttEngine?.sttMode ?: if (isCloud && m.liveSpeechIn) "streaming" else null
                        if (m.modality == Modality.STT || sttMode != null) {
                            sttMode?.let { put("sttMode", it) }
                        }
                        if (m.modality == Modality.TTS || m.modalitiesCsv.split(',', ';', '|').any { it.trim().equals(Modality.TTS, ignoreCase = true) }) {
                            stageMs = android.os.SystemClock.elapsedRealtime()
                            val discovered = org.bindx.runtime.storage.ManifestPackGrouper.getOrResolveVoices(m.modelId, m.fileUriString, app)
                            val voices = discovered.ifEmpty {
                                if (org.bindx.runtime.service.SpeechOutGate.speaksThroughLlama(m)) {
                                    org.bindx.runtime.engine.worker.Lfm3Voice.PICKER_LABELS
                                } else {
                                    emptyList()
                                }
                            }
                            put("voices", JSONArray(org.bindx.runtime.common.ui.VoiceNames.normalizeAndGroup(voices)))
                            voicesMs += android.os.SystemClock.elapsedRealtime() - stageMs
                        }
                    },
                )
            }
            android.util.Log.i(
                "BindXService",
                "CATALOG_TIMING models=${models.size} digest_ms=$digestMs probe_ms=$probeMs voices_ms=$voicesMs " +
                    "total_ms=${android.os.SystemClock.elapsedRealtime() - tCatalog}",
            )
            return array.toString()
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

        override fun loadModel(
            requestId: String,
            modelId: String,
            modality: String,
            voice: String?,
            callback: IInferenceCallback,
        ): ParcelFileDescriptor {
            val callingUid = Binder.getCallingUid()
            val pipe = TokenPipeHelper.createPipe()
            val request = modelLoadRequest(requestId, modelId, modality, voice)
            serviceScope.launch {
                handleInference(callingUid, request, callback, pipe[1])
            }
            return pipe[0]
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

        override fun templateSupportsTools(): Int {
            val auth = runBlocking { app.appAuthenticator.authenticateCaller(Binder.getCallingUid()) }
            if (auth !is AppAuthenticator.AuthResult.Approved) return -1
            val worker = app.workerProcessManager.getWorker() ?: return -1
            return try {
                worker.templateSupportsTools()
            } catch (e: Exception) {
                Log.w(TAG, "templateSupportsTools failed: ${e.message}")
                -1
            }
        }

        override fun reportSpeechPace(queuedAudioMs: Int, unsentChars: Int) {
            val auth = runBlocking { app.appAuthenticator.authenticateCaller(Binder.getCallingUid()) }
            if (auth !is AppAuthenticator.AuthResult.Approved) return
            val worker = app.workerProcessManager.getWorker() ?: return
            try {
                worker.reportSpeechPace(queuedAudioMs, unsentChars)
            } catch (e: Exception) {
                Log.w(TAG, "reportSpeechPace failed: ${e.message}")
            }
        }

        override fun getResidentModalities(): List<String> {
            val auth = runBlocking { app.appAuthenticator.authenticateCaller(Binder.getCallingUid()) }
            if (auth !is AppAuthenticator.AuthResult.Approved) {
                throw SecurityException("getResidentModalities: caller not approved")
            }
            val textLoaded = app.lifecycleManager.isModelLoaded.get()
            val resident = app.workerResidency.residentModalities(textLoaded)
            val textModelId = app.lifecycleManager.loadedModelId
            if (!textLoaded || textModelId.isNullOrBlank()) return resident
            val csv = runBlocking(Dispatchers.IO) {
                app.database.localModelDao().getAllIndexedModels().firstOrNull { it.modelId == textModelId }?.modalitiesCsv
            }
            return resident + listOfNotNull(app.workerResidency.coupledEntry(csv))
        }

        override fun endAudioStream(requestId: String) {
            audioStreamHandler.handleEndAudioStream(requestId)
        }

        override fun unregisterCloudModel(endpointId: String, modelId: String): Boolean {
            val callingUid = Binder.getCallingUid()
            val auth = runBlocking { app.appAuthenticator.authenticateCaller(callingUid) }
            if (auth !is AppAuthenticator.AuthResult.Approved) return false
            return runBlocking(Dispatchers.IO) {
                val remoteId = org.bindx.runtime.common.WebApiModelIds.providerModelId(modelId)
                val ok = app.cloudGatewayBridge.removeCloudModel(endpointId, remoteId)
                if (ok) {
                    val dao = app.database.localModelDao()
                    val canonicalUri = "webapi://$endpointId/$remoteId"
                    dao.deleteModel(modelId)
                    dao.deleteModel(canonicalUri)
                    val activeWebApi = app.workerResidency.webApiModelId.get()
                    if (activeWebApi == modelId || activeWebApi == canonicalUri) {
                        app.workerResidency.clearWebApi()
                    }
                    app.invalidateModelIndex()
                    app.notifySpokesCloudModelsChanged()
                }
                ok
            }
        }

        override fun getModelContextTuningJson(modelId: String): String {
            val auth = runBlocking { app.appAuthenticator.authenticateCaller(Binder.getCallingUid()) }
            if (auth !is AppAuthenticator.AuthResult.Approved) return ""
            val model = runBlocking(Dispatchers.IO) {
                app.syncIndexedModels().firstOrNull { it.modelId == modelId }
            } ?: return ""
            return buildModelContextTuningJson(model)
        }

        override fun setModelContextTuning(modelId: String, contextTokens: Int, growToCeiling: Boolean): String {
            val auth = runBlocking { app.appAuthenticator.authenticateCaller(Binder.getCallingUid()) }
            if (auth !is AppAuthenticator.AuthResult.Approved) return ""
            val model = runBlocking(Dispatchers.IO) {
                app.syncIndexedModels().firstOrNull { it.modelId == modelId }
            } ?: return ""
            val isCloud = model.isCloud || model.fileUriString.startsWith("webapi://")
            if (isCloud) return buildModelContextTuningJson(model)
            val supportsGrow = org.bindx.runtime.ui.models.usesLinearContextSlider(model.modality)
            val clamped = org.bindx.runtime.ui.models.clampTypedContext(contextTokens)
            val tuningPrefs = org.bindx.runtime.ui.models.ModelTuningPrefs.prefs(this@BindXService)
            val editor = tuningPrefs.edit()
            val lmkd = if (!isCloud) org.bindx.runtime.ui.models.ModelTuningPrefs.lmkdContext(tuningPrefs, modelId) else null
            org.bindx.runtime.ui.models.ModelTuningPrefs.applyContextSave(
                editor = editor,
                modelId = modelId,
                contextSize = clamped,
                previousLoaded = lmkd?.loaded ?: clamped,
                flagSet = lmkd != null,
            )
            org.bindx.runtime.ui.models.ModelTuningPrefs.applyGrowContext(
                editor = editor,
                modelId = modelId,
                grow = supportsGrow && growToCeiling,
            )
            editor.commit()
            return buildModelContextTuningJson(model)
        }

        override fun resolveModel(constraint: org.bindx.core.ModelConstraint): org.bindx.core.ModelAssigned? {
            val callingUid = Binder.getCallingUid()
            val auth = runBlocking { app.appAuthenticator.authenticateCaller(callingUid) }
            if (auth is AppAuthenticator.AuthResult.RequiresConsent) {
                consentManager.triggerConsentFlow(auth, listOf(constraint.modality))
                return null
            } else if (auth !is AppAuthenticator.AuthResult.Approved) {
                return null
            }

            val webApiAllowed = auth.app.allowWebApi
            val available = runBlocking(Dispatchers.IO) {
                app.syncIndexedModels().filter {
                    val isCloud = it.isCloud || it.fileUriString.startsWith("webapi://")
                    (it.isAvailable || isCloud) &&
                        Modality.isUsable(it.modality) &&
                        (webApiAllowed || !isCloud)
                }
            }
            val tuningPrefs = org.bindx.runtime.ui.models.ModelTuningPrefs.prefs(this@BindXService)
            val favoriteBook = org.bindx.runtime.ui.models.ModalityFavoriteStore.read(tuningPrefs)
            val ordered = org.bindx.runtime.common.ModalityFavorites.orderFavoritesFirst(
                rows = available,
                modality = constraint.modality,
                favorites = favoriteBook,
                id = { it.modelId },
                source = { m ->
                    val isCloud = m.isCloud || m.fileUriString.startsWith("webapi://")
                    org.bindx.runtime.common.ModalityFavorites.sourceKey(m.modelId, m.fileUriString, isCloud)
                },
                providerName = { it.providerName },
                available = { m ->
                    val isCloud = m.isCloud || m.fileUriString.startsWith("webapi://")
                    org.bindx.runtime.common.ModalityFavorites.pickable(isCloud, m.isAvailable, m.classificationError)
                },
            )
            return ModelAssignmentResolver.resolve(ordered, constraint) { m ->
                val isCloud = m.isCloud || m.fileUriString.startsWith("webapi://")
                val catalogCtx = if (isCloud || m.hasSidecar) {
                    m.contextWindow.takeIf { it > 0 } ?: org.bindx.runtime.ui.models.ModelTuningPrefs.DEFAULT_N_CTX
                } else {
                    org.bindx.runtime.ui.models.ModelTuningPrefs.modelDefaultNCtx(m.contextWindow, hasSidecar = false)
                }
                if (isCloud) catalogCtx else org.bindx.runtime.ui.models.ModelTuningPrefs.resolveNCtx(tuningPrefs, m.modelId, catalogCtx)
            }.assigned
        }

        override fun registerRecipe(recipe: org.bindx.core.AiRecipe): org.bindx.core.RecipeResolution {
            val callingUid = Binder.getCallingUid()
            val callingPackage = packageManager.getPackagesForUid(callingUid)?.firstOrNull().orEmpty()
            val auth = runBlocking { app.appAuthenticator.authenticateCaller(callingUid) }
            val webApiAllowed = (auth as? AppAuthenticator.AuthResult.Approved)?.app?.allowWebApi ?: true
            val available = runBlocking(Dispatchers.IO) {
                app.syncIndexedModels().filter {
                    val isCloud = it.isCloud || it.fileUriString.startsWith("webapi://")
                    (it.isAvailable || isCloud) &&
                        Modality.isUsable(it.modality) &&
                        (webApiAllowed || !isCloud)
                }
            }
            val tuningPrefs = org.bindx.runtime.ui.models.ModelTuningPrefs.prefs(this@BindXService)
            return runBlocking(Dispatchers.IO) {
                RecipeWishlistManager.registerRecipe(
                    dao = app.database.recipeWishlistDao(),
                    packageName = callingPackage.ifBlank { recipe.callingAppName },
                    recipe = recipe,
                    availableModels = available,
                    effectiveContext = { m ->
                        val isCloud = m.isCloud || m.fileUriString.startsWith("webapi://")
                        val catalogCtx = if (isCloud || m.hasSidecar) {
                            m.contextWindow.takeIf { it > 0 } ?: org.bindx.runtime.ui.models.ModelTuningPrefs.DEFAULT_N_CTX
                        } else {
                            org.bindx.runtime.ui.models.ModelTuningPrefs.modelDefaultNCtx(m.contextWindow, hasSidecar = false)
                        }
                        if (isCloud) catalogCtx else org.bindx.runtime.ui.models.ModelTuningPrefs.resolveNCtx(tuningPrefs, m.modelId, catalogCtx)
                    },
                )
            }
        }

        override fun getAvailablePlatformToolsJson(): String {
            val callingUid = Binder.getCallingUid()
            val auth = runBlocking { app.appAuthenticator.authenticateCaller(callingUid) }
            if (auth !is AppAuthenticator.AuthResult.Approved) {
                return "[]"
            }
            val webApiAllowed = auth.app.allowWebApi
            val raw = runBlocking(Dispatchers.IO) {
                app.cloudGatewayBridge.getAvailablePlatformToolsJson()
            }
            if (webApiAllowed) return raw
            return runCatching {
                val arr = JSONArray(raw)
                val filtered = JSONArray()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (!obj.optBoolean("leavesPhone", true)) {
                        filtered.put(obj)
                    }
                }
                filtered.toString()
            }.getOrDefault("[]")
        }

        override fun executePlatformTool(
            requestId: String,
            toolName: String,
            argumentsJson: String,
            optionsJson: String,
        ): ParcelFileDescriptor {
            val callingUid = Binder.getCallingUid()
            val auth = runBlocking { app.appAuthenticator.authenticateCaller(callingUid) }
            if (auth !is AppAuthenticator.AuthResult.Approved) {
                return inlineJsonPipe(
                    JSONObject()
                        .put("ok", false)
                        .put("provider", toolName)
                        .put("error", "Caller is not authorized to use BindX platform tools.")
                        .toString(),
                )
            }
            if (!auth.app.allowWebApi) {
                return inlineJsonPipe(
                    JSONObject()
                        .put("ok", false)
                        .put("provider", toolName)
                        .put("error", "Web API access is disabled for this app in BindX Hub.")
                        .toString(),
                )
            }
            val remotePipe = runBlocking(Dispatchers.IO) {
                app.cloudGatewayBridge.executePlatformTool(requestId, toolName, argumentsJson, optionsJson)
            }
            return remotePipe ?: inlineJsonPipe(
                JSONObject()
                    .put("ok", false)
                    .put("provider", toolName)
                    .put("error", "BindX Manager is unavailable.")
                    .toString(),
            )
        }

        override fun cancelPlatformTool(requestId: String) {
            serviceScope.launch(Dispatchers.IO) {
                app.cloudGatewayBridge.cancelPlatformTool(requestId)
            }
        }
    }

    private fun inlineJsonPipe(json: String): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val readFd = pipe[0]
        val writeFd = pipe[1]
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(writeFd).use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
                out.flush()
            }
        } catch (_: Exception) {
            runCatching { writeFd.close() }
        }
        return readFd
    }

    private fun buildModelContextTuningJson(model: org.bindx.runtime.data.db.LocalModelEntity): String {
        val tuningPrefs = org.bindx.runtime.ui.models.ModelTuningPrefs.prefs(this)
        val isCloud = model.isCloud || model.fileUriString.startsWith("webapi://")
        val mod = model.modality.ifBlank { Modality.TEXT_LLM }
        val supportsContextControl = !isCloud && org.bindx.runtime.ui.models.usesLinearContextSlider(mod)
        val supportsGrow = !isCloud && supportsContextControl
        val catalogCtx = when {
            isCloud -> model.contextWindow.takeIf { it >= org.bindx.runtime.ui.models.TEXT_CONTEXT_TYPED_MIN }
                ?: org.bindx.runtime.ui.models.ModelTuningPrefs.DEFAULT_N_CTX

            model.hasSidecar -> model.contextWindow.takeIf { it > 0 }
                ?: org.bindx.runtime.ui.models.ModelTuningPrefs.DEFAULT_N_CTX

            else -> org.bindx.runtime.ui.models.ModelTuningPrefs.modelDefaultNCtx(model.contextWindow, hasSidecar = false)
        }
        val savedContextTokens = if (isCloud) catalogCtx else org.bindx.runtime.ui.models.ModelTuningPrefs.resolveNCtx(tuningPrefs, model.modelId, catalogCtx)
        val isResident = !isCloud && model.modelId == app.lifecycleManager.loadedModelId && app.lifecycleManager.isModelLoaded.get()
        val loadedContextTokens = if (isResident) app.lifecycleManager.loadedNCtx else 0
        val maxAnswerTokens = org.bindx.runtime.ui.models.ModelTuningPrefs.resolveMaxTokens(tuningPrefs, model.modelId, null).value
        val growToCeiling = if (supportsGrow) org.bindx.runtime.ui.models.ModelTuningPrefs.resolveGrowContext(tuningPrefs, model.modelId) else false
        val tuningBudget = org.bindx.runtime.ui.models.readTuningMemoryBudget(this)
        val modelFormat = if (isCloud) "API" else org.bindx.runtime.ui.models.detectModelFormat(model.fileUriString, model.modality)
        val ggufGpu = !isCloud && modelFormat.equals("GGUF", ignoreCase = true) && org.bindx.runtime.engine.LlamaGpuSupport.isAvailable()
        val accelPref = if (isCloud) {
            org.bindx.runtime.engine.AccelerationPreference.AUTO
        } else {
            org.bindx.runtime.ui.models.ModelTuningPrefs.resolveAccelerationPreference(tuningPrefs, model.modelId, modelFormat, ggufGpu)
        }
        val accelerator = if (isCloud) "" else org.bindx.runtime.ui.models.contextLoadAccelerator(model.fileUriString, accelPref).name
        val hasProjector = !isCloud && org.bindx.runtime.ui.models.contextHasProjector(model.fileUriString, model.pairedProjectorUriString)
        val cachedBinaryBytes = if (!isCloud && (model.fileUriString.lowercase().endsWith(".litertlm") || model.fileUriString.lowercase().endsWith(".tflite"))) {
            val cache = when (accelerator) {
                "CPU" -> org.bindx.runtime.storage.LiteRtPeakCache.CPU
                "NPU" -> org.bindx.runtime.storage.LiteRtPeakCache.NPU
                else -> org.bindx.runtime.storage.LiteRtPeakCache.GPU
            }
            runCatching { org.bindx.runtime.storage.LiteRtModelCache.sizeBytes(this, model, cache) }.getOrDefault(0L)
        } else {
            0L
        }
        val weightHeader = if (!isCloud && supportsContextControl) {
            org.bindx.runtime.storage.ModelWeightHeader.read(model.fileUriString, this)
        } else {
            null
        }
        val weightBytes = if (isCloud) 0L else (weightHeader?.weightBytes?.takeIf { it > 0L } ?: model.sizeBytes)
        val declaredCtx = maxOf(model.contextWindow, weightHeader?.declaredContext ?: 0)
        val ggufIsMoe = !isCloud && modelFormat == "GGUF" &&
            !tuningPrefs.contains(org.bindx.runtime.ui.models.ModelTuningPrefs.moeStreamingKey(model.modelId)) &&
            org.bindx.runtime.storage.WeightFileInspector.inspectGgufUri(this, model.fileUriString)?.isMoe == true
        val moeStreaming = !isCloud && org.bindx.runtime.ui.models.ModelTuningPrefs.resolveMoeStreaming(tuningPrefs, model.modelId, defaultEnabled = ggufIsMoe)
        val moeCacheMib = if (!isCloud) org.bindx.runtime.ui.models.ModelTuningPrefs.resolveMoeCacheMib(tuningPrefs, model.modelId) else 0
        val moeCacheBytes = if (!isCloud && (modelFormat == "TensorFold" || (moeStreaming && modelFormat == "GGUF"))) {
            moeCacheMib.toLong() * 1024L * 1024L
        } else {
            0L
        }
        val sliderMax = when {
            !supportsContextControl -> 2048

            isCloud -> model.contextWindow.coerceAtLeast(2048).coerceIn(
                org.bindx.runtime.ui.models.TEXT_CONTEXT_SLIDER_MIN,
                org.bindx.runtime.ui.models.TEXT_CONTEXT_TYPED_MAX,
            )

            else -> org.bindx.runtime.ui.models.maxContextSliderTokens(
                weightBytes = weightBytes,
                totalRamBytes = tuningBudget.totalMemBytes,
                layout = weightHeader?.layout,
                declaredContext = declaredCtx,
                accelerator = org.bindx.runtime.engine.LoadAccelerator.valueOf(accelerator),
                hasProjector = hasProjector,
                cachedBinaryBytes = cachedBinaryBytes,
                moeCacheBytes = moeCacheBytes,
            )
        }
        val (_, recCtx) = org.bindx.runtime.ui.models.contextPresetsForModality(mod, model.contextWindow, model.hasSidecar)
        val recommendedContext = if (isCloud) catalogCtx else recCtx
        val recommendedSource = if (isCloud) "provider" else org.bindx.runtime.ui.models.ModelTuningPrefs.contextSourceLabel(model.contextWindow, model.hasSidecar)
        val lmkd = if (supportsGrow) org.bindx.runtime.ui.models.ModelTuningPrefs.lmkdContext(tuningPrefs, model.modelId) else null
        return JSONObject()
            .put("modelId", model.modelId)
            .put("displayName", model.displayName)
            .put("modality", mod)
            .put("isCloud", isCloud)
            .put("supportsContextControl", supportsContextControl)
            .put("supportsGrow", supportsGrow)
            .put("savedContextTokens", savedContextTokens)
            .put("loadedContextTokens", loadedContextTokens)
            .put("maxAnswerTokens", maxAnswerTokens)
            .put("growToCeiling", growToCeiling)
            .put("sliderMin", org.bindx.runtime.ui.models.TEXT_CONTEXT_SLIDER_MIN)
            .put("sliderStep", org.bindx.runtime.ui.models.TEXT_CONTEXT_SLIDER_STEP)
            .put("sliderMax", sliderMax)
            .put("typedMin", org.bindx.runtime.ui.models.TEXT_CONTEXT_TYPED_MIN)
            .put("typedMax", org.bindx.runtime.ui.models.TEXT_CONTEXT_TYPED_MAX)
            .put("recommendedContext", recommendedContext)
            .put("recommendedSource", recommendedSource)
            .put("weightBytes", weightBytes)
            .put("accelerator", accelerator)
            .put("hasProjector", hasProjector)
            .put("cachedBinaryBytes", cachedBinaryBytes)
            .put("moeCacheBytes", moeCacheBytes)
            .put("availRamBytes", tuningBudget.availMemBytes)
            .put("totalRamBytes", tuningBudget.totalMemBytes)
            .put("lowMemory", tuningBudget.lowMemory)
            .put("memoryMeasured", tuningBudget.measured)
            .put("lmkdRejected", lmkd?.rejected ?: 0)
            .put("lmkdLoaded", lmkd?.loaded ?: 0)
            .toString()
    }

    companion object {
        const val ACTION_ELEVATE_FOREGROUND = "org.bindx.runtime.action.ELEVATE_FOREGROUND"
        const val ACTION_DROP_FOREGROUND = "org.bindx.runtime.action.DROP_FOREGROUND"
        const val ACTION_UNLOAD_KEEP_WARM = "org.bindx.runtime.action.UNLOAD_KEEP_WARM"

        /** Residents changed while warm (one evicted for pressure or a load): re-post the notification. */
        const val ACTION_RESIDENTS_CHANGED = "org.bindx.runtime.action.RESIDENTS_CHANGED"
        const val EXTRA_APP_NAME = "extra_app_name"
        private const val NOTIFICATION_ID = 1001
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_ELEVATE_FOREGROUND -> {
                val explicitAppName = intent.getStringExtra(EXTRA_APP_NAME)
                val caller = explicitAppName?.let { TurnHeartbeat.CallingApp(packageName, it) }
                    ?: lastCaller
                    ?: TurnHeartbeat.CallingApp(packageName, "BindX")
                TurnHeartbeat.lease.hold()
                if (TurnHeartbeat.lease.activeTurns() > 0 || explicitAppName != null) {
                    holdForeground(caller, activeStatusText(caller))
                } else {
                    lastCaller = caller
                    if (app.lifecycleManager.anyResident() && TurnHeartbeat.lease.keepsWarm()) {
                        keepWarmIfIdle()
                    } else {
                        // Satisfy startForegroundService() contract, then drop immediately.
                        postInferenceNotification(caller, activeStatusText(caller), keptWarm = false)
                        dropForeground("elevate arrived after idle")
                    }
                }
                scheduleLeaseCheck()
            }

            ACTION_UNLOAD_KEEP_WARM -> {
                if (TurnHeartbeat.lease.dropAllowed()) {
                    Log.i(TAG, "TEST_KEEP_WARM_RELEASE user tapped Unload")
                    serviceScope.launch { app.lifecycleManager.unloadNow() }
                } else {
                    Log.i(TAG, "Unload ignored: ${TurnHeartbeat.lease.activeTurns()} turn(s) active")
                }
            }

            ACTION_RESIDENTS_CHANGED -> {
                keepWarmIfIdle()
                scheduleLeaseCheck()
            }

            ACTION_DROP_FOREGROUND -> {
                if (TurnHeartbeat.lease.dropAllowed()) {
                    dropForeground("model unloaded")
                } else {
                    Log.i(TAG, "Drop request ignored: ${TurnHeartbeat.lease.activeTurns()} turn(s) active")
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder {
        val count = activeBindingsCount.incrementAndGet()
        Log.d(TAG, "onBind: active bindings=$count")
        HubUpdateNotifier.checkIfDue(applicationContext)
        return binder
    }

    override fun onUnbind(intent: Intent?): Boolean {
        val remaining = activeBindingsCount.decrementAndGet()
        Log.d(TAG, "onUnbind: remaining active bindings=$remaining")
        if (remaining <= 0) {
            activeBindingsCount.set(0)
            if (TurnHeartbeat.lease.dropAllowed()) {
                Log.i(TAG, "All client bindings disconnected and idle: unloading residents")
                serviceScope.launch { app.lifecycleManager.onAllClientsDisconnected() }
            }
        }
        return false
    }

    private suspend fun handleInference(
        callingUid: Int,
        request: InferenceRequest,
        callback: IInferenceCallback,
        tokenPipe: ParcelFileDescriptor,
    ) {
        val branchReason = CanonicalSessionId.branchRejectReason(request)
        if (branchReason != null) {
            FrameMemoryHelper.closeAll(request.frameMemories)
            AudioMemoryHelper.closeAll(request.audioMemories)
            rejectForbidden(tokenPipe, callback, branchReason)
            return
        }
        val frameProblem = frameRequestProblem(request.frameMemories, request.framesAreVideo)
        if (frameProblem != null) {
            Log.w(TAG, "Rejected ${request.requestId}: $frameProblem")
            FrameMemoryHelper.closeAll(request.frameMemories)
            AudioMemoryHelper.closeAll(request.audioMemories)
            rejectBadRequest(tokenPipe, callback, frameProblem)
            return
        }
        val audioProblem = audioRequestProblem(request.modality, request.audioMemories)
        if (audioProblem != null) {
            Log.w(TAG, "Rejected ${request.requestId}: $audioProblem")
            FrameMemoryHelper.closeAll(request.frameMemories)
            AudioMemoryHelper.closeAll(request.audioMemories)
            rejectBadRequest(tokenPipe, callback, audioProblem)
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
                FrameMemoryHelper.closeAll(request.frameMemories)
                AudioMemoryHelper.closeAll(request.audioMemories)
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

        val frameMemories = effectiveRequest.frameMemories
        val callerPackage = packageManager.getPackagesForUid(callingUid)?.firstOrNull()
        val captureFrames = callerPackage != null && AuditCapture.allows(this, callerPackage)
        if (frameMemories.isNotEmpty() && captureFrames) {
            withContext(Dispatchers.IO) {
                org.bindx.runtime.privacy.AuditRetention.persistAttachedFrames(
                    this@BindXService,
                    effectiveRequest.requestId,
                    frameMemories,
                )
            }
        }
        val workerMapsFrame = effectiveRequest.modality == Modality.TEXT_LLM ||
            effectiveRequest.modality.equals("TEXT", ignoreCase = true) ||
            effectiveRequest.modality == Modality.VISION ||
            Modality.isImageRequest(effectiveRequest.modality)
        val frames = if (frameMemories.isNotEmpty() && !workerMapsFrame) {
            try {
                val mapped = withContext(Dispatchers.IO) {
                    FrameMemoryHelper.mapAll(frameMemories)
                }
                mapped.frames.forEachIndexed { index, frame ->
                    Log.i(
                        TAG,
                        "FRAME_MAPPED #$index ${frame.width}x${frame.height} direct=${frame.pixels.isDirect} readonly=${frame.pixels.isReadOnly} bytes=${frame.pixels.remaining()}",
                    )
                }
                mapped
            } catch (e: Exception) {
                Log.e(TAG, "Frame map failed for ${effectiveRequest.requestId}: ${e.message}", e)
                FrameMemoryHelper.closeAll(frameMemories)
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
            val rawSession = effectiveRequest.sessionId
            val isVirtualWebApi = rawSession?.startsWith(org.bindx.runtime.data.db.WEB_API_CLIENT_PACKAGE_PREFIX) == true
            val virtualPkg = if (isVirtualWebApi) rawSession!!.substringBefore("|") else null
            val requestForExecution = if (isVirtualWebApi) {
                val inner = rawSession!!.substringAfter("|", "")
                effectiveRequest.copy(sessionId = inner.ifBlank { null })
            } else {
                effectiveRequest
            }
            val authResult = if (virtualPkg != null) {
                app.appAuthenticator.authenticateVirtualWebApiClient(
                    callingUid = callingUid,
                    virtualPackageName = virtualPkg,
                    requiredModality = requestForExecution.modality,
                )
            } else {
                app.appAuthenticator.authenticateCaller(callingUid, requiredModality = requestForExecution.modality)
            }
            when (authResult) {
                is AppAuthenticator.AuthResult.RequiresConsent -> {
                    // Escalate dynamically for the requested modality; include remembered session modalities
                    // when the caller is not yet approved (or expired) so a preload doesn't narrow the prompt.
                    val existingApp = app.database.authorizedAppDao().getApp(authResult.packageName, authResult.certHash)
                    val requestedModalities = if (existingApp == null || existingApp.isExpired()) {
                        (consentManager.getSessionModalities(authResult.packageName) + effectiveRequest.modality).distinct()
                    } else {
                        listOf(effectiveRequest.modality)
                    }
                    consentManager.triggerConsentFlow(authResult, requestedModalities)
                    val mods = consentManager.getPendingModalities(authResult.packageName)
                        .ifEmpty { requestedModalities }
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
                            frames = frames,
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
                        request = requestForExecution,
                    )
                    inferencePipeline.executeApprovedInference(
                        appInfo = authResult.app,
                        request = canonicalRequest,
                        callback = callback,
                        scope = serviceScope,
                        frames = frames,
                        tokenPipe = tokenPipe,
                    )
                }
            }
        } finally {
            if (!handed) {
                frames?.close()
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

    /**
     * Returns why [memories] cannot be served, or null when the list is acceptable. The count and
     * the byte total are checked first. Then each region's header is read, so a region with a bad
     * magic, size, or format is refused here instead of halfway through a turn.
     */
    private fun frameRequestProblem(memories: List<SharedMemory>, video: Boolean): String? {
        if (memories.isEmpty()) return null
        return try {
            FrameMemoryHelper.requireWithinBudget(memories, video)
            FrameMemoryHelper.mapAll(memories, closeOnRelease = false).close()
            null
        } catch (e: Exception) {
            e.message ?: "Invalid image frames."
        }
    }

    private fun audioRequestProblem(modality: String, memories: List<SharedMemory>): String? {
        if (memories.isEmpty()) return null
        SpeechInGate.modalityProblem(modality, memories.size)?.let { return it }
        return try {
            AudioMemoryHelper.requireWithinBudget(memories)
            AudioMemoryHelper.mapAll(memories, closeOnRelease = false).close()
            null
        } catch (e: Exception) {
            e.message ?: "Invalid audio clips."
        }
    }

    private fun rejectBadRequest(
        tokenPipe: ParcelFileDescriptor,
        callback: IInferenceCallback,
        message: String,
    ) {
        try {
            val writer = TokenPipeWriter(TokenPipeHelper.openOutputStream(tokenPipe))
            writer.writeError(BindXError.ERROR_BAD_REQUEST, message)
            writer.close()
        } catch (_: Exception) {}
        TokenPipeHelper.closePipe(tokenPipe)
        callback.onError(BindXError.ERROR_BAD_REQUEST, message)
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
    private var serviceWakeLockAcquireTimeMs: Long = 0L
    private val telemetryLogger by lazy { BatteryLifecycleTelemetryLogger.getInstance(this) }
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private var lastCaller: TurnHeartbeat.CallingApp? = null
    private fun dropForeground(reason: String) {
        synchronized(this) {
            mainHandler.removeCallbacks(leaseCheck)
            TurnHeartbeat.lease.released()
            try {
                if (wakeLock?.isHeld == true) {
                    val heldDuration = if (serviceWakeLockAcquireTimeMs > 0) System.currentTimeMillis() - serviceWakeLockAcquireTimeMs else 0L
                    serviceWakeLockAcquireTimeMs = 0L
                    wakeLock?.release()
                    telemetryLogger.logWakeLockRelease("bindx:inference_wakelock", lastCaller?.packageName, heldDuration)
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
        val resident = app.lifecycleManager.anyResident()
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
        val deadline = TurnHeartbeat.lease.deadline(app.lifecycleManager.anyResident()) ?: return
        mainHandler.postDelayed(leaseCheck, maxOf(0L, deadline - TurnHeartbeat.now()))
    }

    private fun activeStatusText(caller: TurnHeartbeat.CallingApp): String =
        if (caller.isPreload) "Loading model…" else "Preparing your answer…"

    /** Rename dialog writes this prefs file. The shade uses that name instead of the catalog id. */
    private fun notificationModelName(modelId: String): String {
        val renamed = getSharedPreferences("ai_hub_model_display_names", Context.MODE_PRIVATE)
            .getString("name_$modelId", null)
            ?.trim()
            .orEmpty()
        return renamed.ifEmpty { modelId }
    }

    /** Turn start (caller set) or finish (null), on the main thread. */
    private fun onTurnChanged(caller: TurnHeartbeat.CallingApp?) {
        if (caller != null) {
            if (TurnHeartbeat.lease.activeTurns() > 0) {
                holdForeground(caller, activeStatusText(caller))
            } else {
                lastCaller = caller
                keepWarmIfIdle()
            }
        } else {
            keepWarmIfIdle()
        }
        scheduleLeaseCheck()
    }

    /**
     * The last turn ended with any model resident (text, image, STT, TTS) and keep-warm on: stay
     * foreground with no wake lock (a warm model needs RAM, not CPU) and name every resident as
     * kept ready, with an Unload action that unloads them all (ENG-07.3).
     */
    private fun keepWarmIfIdle() {
        val lease = TurnHeartbeat.lease
        val caller = lastCaller ?: return
        if (!lease.held || lease.activeTurns() > 0) return
        if (!app.lifecycleManager.anyResident() || !lease.keepsWarm()) return
        synchronized(this) {
            if (wakeLock?.isHeld == true) {
                val heldDuration = if (serviceWakeLockAcquireTimeMs > 0) System.currentTimeMillis() - serviceWakeLockAcquireTimeMs else 0L
                serviceWakeLockAcquireTimeMs = 0L
                wakeLock?.release()
                telemetryLogger.logWakeLockRelease("bindx:inference_wakelock", caller.packageName, heldDuration)
            }
            val lifecycle = app.lifecycleManager
            val textId = if (lifecycle.isModelLoaded.get()) lifecycle.loadedModelId ?: "Model" else null
            val textLabel = textId?.let { notificationModelName(it) }
            val label = app.workerResidency.keptReadyLabel(textLabel)
            Log.i(TAG, "TEST_KEEP_WARM_NOTIFICATION app=${caller.packageName} model=$label")
            postInferenceNotification(caller, label, keptWarm = true)
        }
    }

    private fun holdForeground(caller: TurnHeartbeat.CallingApp, status: String) {
        synchronized(this) {
            lastCaller = caller
            try {
                if (wakeLock == null) {
                    val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                    wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "bindx:inference_wakelock")
                }
                if (wakeLock?.isHeld != true) {
                    // Held until the lease drops. A live turn may run longer than 3 minutes.
                    serviceWakeLockAcquireTimeMs = System.currentTimeMillis()
                    wakeLock?.acquire()
                    telemetryLogger.logWakeLockAcquire("bindx:inference_wakelock", caller.packageName)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not acquire WakeLock: ${e.message}")
            }
            postInferenceNotification(caller, status, keptWarm = false)
        }
    }

    private fun postInferenceNotification(caller: TurnHeartbeat.CallingApp, status: String, keptWarm: Boolean) {
        try {
            val notification = buildInferenceNotification(caller, status, keptWarm)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_KEEP_WARM_FOREGROUND_REFUSED ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * The calling app's label and icon. An app that binds to BindX is visible to it (Android 11
     * package visibility), so no QUERY_ALL_PACKAGES is needed. Null when the package is gone.
     */
    private fun callerLook(caller: TurnHeartbeat.CallingApp): Pair<String, android.graphics.Bitmap>? = try {
        val pm = packageManager
        val info = pm.getApplicationInfo(caller.packageName, 0)
        val icon = pm.getApplicationIcon(info)
        val bitmap = if (icon is android.graphics.drawable.BitmapDrawable && icon.bitmap != null) {
            icon.bitmap
        } else {
            org.bindx.runtime.common.ui.drawableToBitmap(icon)
        }
        pm.getApplicationLabel(info).toString() to bitmap
    } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
        Log.e(TAG, "TEST_KEEP_WARM_CALLER_UNRESOLVED ${caller.packageName}: ${e.message}")
        null
    }

    /**
     * Single ongoing notification (id 1001) updated in place for LLM/TTS phases.
     * Avoids duplicate shade entries when voice turns chain generating → speaking.
     */
    private fun buildInferenceNotification(
        caller: TurnHeartbeat.CallingApp,
        status: String,
        keptWarm: Boolean,
    ): Notification {
        val look = callerLook(caller)
        val builder = NotificationCompat.Builder(this, BindXApplication.INFERENCE_CHANNEL_ID)
            .setContentTitle(look?.first ?: caller.appName)
            .setContentText(status)
            .setSmallIcon(R.drawable.ic_task_text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        look?.second?.let { builder.setLargeIcon(it) }
        if (keptWarm) {
            val unload = PendingIntent.getService(
                this,
                0,
                Intent(this, BindXService::class.java).setAction(ACTION_UNLOAD_KEEP_WARM),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, "Unload", unload)
        }
        return builder.build()
    }
}
