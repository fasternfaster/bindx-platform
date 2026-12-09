package org.bindx.runtime

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.bindx.runtime.cloud.CloudCatalog
import org.bindx.runtime.cloud.CloudFetchResult
import org.bindx.runtime.cloud.CloudGatewayBridge
import org.bindx.runtime.data.db.AppDatabase
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.KeepWarm
import org.bindx.runtime.engine.LifecycleManager
import org.bindx.runtime.engine.MemoryPressure
import org.bindx.runtime.engine.WorkerProcessManager
import org.bindx.runtime.engine.WorkerResidencyMirror
import org.bindx.runtime.engine.worker.WorkerSignalMask
import org.bindx.runtime.privacy.AuditCapture
import org.bindx.runtime.privacy.AuditRetention
import org.bindx.runtime.security.AppAuthenticator
import org.bindx.runtime.storage.ModelModalityClassifier
import org.bindx.runtime.storage.SafModelLoader
import org.bindx.runtime.telemetry.BatteryLifecycleTelemetryLogger

class BindXApplication : Application() {
    companion object {
        // Stamping the model folder costs about 2.2s on a phone - it is an IInstalld getAppSize query, not a
        // directory listing - and a client polling capabilities every few seconds pays it on every poll while
        // its own main thread waits on the binder call. In-app writes invalidate the answer through
        // commitIndexedModels(), so this window only delays files copied onto the device by hand.
        // The stamp itself should stop being a storage query; until then it is a once-a-minute event.
        private const val INDEX_RESCAN_TTL_MS = 60_000L
        const val INFERENCE_CHANNEL_ID = "bindx_inference_channel"
        const val AUTH_CHANNEL_ID = "bindx_auth_channel"
        const val UPDATE_CHANNEL_ID = "bindx_updates"
        const val PREFS_CLASSIFICATION_SCHEMA = "model_classification_schema"
        const val PREFS_INDEXED_FOLDER_STAMP = "indexed_folder_stamp"
        lateinit var instance: BindXApplication
            private set
    }

    val database by lazy { AppDatabase.getInstance(this) }

    /** Last model-folder listing applied by [syncIndexedModels]. Null until the first scan. */
    @Volatile private var lastIndexedFolderStamp: Long? = null

    private fun readPersistedFolderStamp(): Long? {
        lastIndexedFolderStamp?.let { return it }
        val prefs = getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
        if (!prefs.contains(PREFS_INDEXED_FOLDER_STAMP)) return null
        return prefs.getLong(PREFS_INDEXED_FOLDER_STAMP, 0L).also { lastIndexedFolderStamp = it }
    }

    private fun persistFolderStamp(stamp: Long) {
        lastIndexedFolderStamp = stamp
        getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
            .edit()
            .putLong(PREFS_INDEXED_FOLDER_STAMP, stamp)
            .apply()
    }
    val workerResidency by lazy { WorkerResidencyMirror() }
    val workerProcessManager by lazy {
        WorkerProcessManager(
            onUnexpectedDeath = {
                workerResidency.clear()
                lifecycleManager.onWorkerGone("unexpected worker death")
            },
        )
    }

    val lifecycleManager by lazy {
        LifecycleManager(
            this,
            workerKinds = { workerResidency.residentKinds() },
            unloadKind = { kind -> unloadWorkerKind(kind) },
            keepWarm = { KeepWarm.read(this) },
            memorySample = {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                val info = android.app.ActivityManager.MemoryInfo()
                am.getMemoryInfo(info)
                LifecycleManager.MemorySample(info.lowMemory, info.availMem, info.threshold)
            },
        )
    }

    /**
     * One resident kind out of the worker (ENG-07.3 order is [org.bindx.runtime.engine.ResidencyEviction]).
     * A dead worker took its memory with it; any other binder failure propagates.
     */
    private fun unloadWorkerKind(kind: String) {
        val worker = workerProcessManager.getWorker()
        if (worker != null) {
            try {
                worker.unloadResident(kind)
            } catch (e: android.os.DeadObjectException) {
                android.util.Log.w("BindXApp", "worker unload $kind: worker gone (${e.message})")
            }
        }
        workerResidency.clearKind(kind)
    }

    val safModelLoader by lazy { SafModelLoader(this) }
    val appAuthenticator by lazy { AppAuthenticator(this, database) }

    /**
     * Writes a freshly scanned catalog, applying user display-name and modality overrides.
     */
    suspend fun commitIndexedModels(discovered: List<LocalModelEntity>): List<LocalModelEntity> {
        // The library just changed; nobody may reuse a stale answer, and writers do not have to remember
        // to say so.
        lastIndexScanAtMs = 0L
        org.bindx.runtime.service.SttEngineResolver.invalidateCache(this)
        val finalized = safModelLoader.applyUserOverrides(discovered)
        android.util.Log.i(
            "BindXApp",
            "commitIndexedModels: replacing on-device rows and keeping Web API rows, inserting ${finalized.size} models: ${finalized.map {
                "${it.displayName} [${it.modelId}] (${it.sizeBytes} bytes)"
            }}",
        )
        // AST-05.10.4: a folder rescan must not drop Web API rows. Each Web API row is stored
        // under its webapi:// URI, so it never replaces an on-device file that shares its name.
        val dao = database.localModelDao()
        val merged = org.bindx.runtime.cloud.CloudCatalog.merge(finalized, dao.getCloudModels())
        dao.clearAll()
        if (merged.isNotEmpty()) {
            dao.insertModels(merged)
        }
        getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
            .edit()
            .putInt(PREFS_CLASSIFICATION_SCHEMA, ModelModalityClassifier.CLASSIFICATION_SCHEMA)
            .apply()
        val inDb = database.localModelDao().getAllModels()
        android.util.Log.i("BindXApp", "commitIndexedModels: database verified with ${inDb.size} models: ${inDb.map { it.displayName }}")
        return finalized
    }

    val cloudGatewayBridge by lazy {
        CloudGatewayBridge(this).apply {
            onGatewayDied = {
                appScope.launch {
                    if (applyCloudFetchResult(fetchCloudModelsResult())) {
                        invalidateModelIndex()
                        notifySpokesCloudModelsChanged()
                    }
                }
            }
        }
    }

    internal suspend fun applyCloudFetchResult(result: CloudFetchResult): Boolean {
        val dao = database.localModelDao()
        val before = dao.getCloudModels()
        val beforeKey = CloudCatalog.snapshotKey(before)
        val next = CloudCatalog.reconcile(before, result)
        installCloudModels(next)
        if (CloudCatalog.shouldClearWebApiResidency(workerResidency.webApiModelId.get(), next)) {
            workerResidency.clearWebApi()
        }
        val afterKey = CloudCatalog.snapshotKey(dao.getCloudModels())
        return beforeKey != afterKey
    }

    internal suspend fun onCloudGatewayUninstalled() {
        cloudGatewayBridge.disconnect()
        val changed = applyCloudFetchResult(CloudFetchResult.GatewayUninstalled)
        invalidateModelIndex()
        if (changed) {
            notifySpokesCloudModelsChanged()
        }
    }

    suspend fun syncCloudModels(): List<LocalModelEntity> {
        applyCloudFetchResult(cloudGatewayBridge.fetchCloudModelsResult())
        return database.localModelDao().getAllIndexedModels()
    }

    /**
     * Replaces Web API rows with [cloud]. On-device rows stay.
     * Each Web API row is stored under its `webapi://` URI.
     */
    private suspend fun installCloudModels(cloud: List<LocalModelEntity>) {
        val dao = database.localModelDao()
        val local = dao.getAllIndexedModels().filter { !it.isCloud }
        val placed = CloudCatalog.place(local, cloud)
        dao.clearCloudModels()
        if (placed.isNotEmpty()) {
            dao.insertModels(placed)
        }
    }

    /**
     * Usable (classified) models for inference. Re-scans when the catalog is empty,
     * the classification schema is older than the current rules, or a model folder
     * gained or lost a file since the last scan.
     */
    suspend fun syncIndexedModels(force: Boolean = false): List<LocalModelEntity> {
        // Stamping the model folder is a storage query and a rescan is seconds, so this cannot run per
        // question: opening one panel asks for four modalities, each awaited by the caller on its main thread,
        // and that was 1.2-2.1s per transaction and 445-602 dropped frames. Hold the answer briefly; a caller
        // that genuinely changed the library (an import, a delete) passes force.
        val now = android.os.SystemClock.elapsedRealtime()
        val dao = database.localModelDao()
        if (!force && now - lastIndexScanAtMs < INDEX_RESCAN_TTL_MS) {
            var current = dao.getAllIndexedModels()
            val hasCloudRows = current.any { it.isCloud || it.fileUriString.startsWith("webapi://") }
            if (hasCloudRows && !cloudGatewayBridge.isCloudGatewayInstalled()) {
                onCloudGatewayUninstalled()
                current = dao.getAllIndexedModels()
            } else {
                val hasCheckingCloud = current.any {
                    it.isCloud && it.classificationError?.startsWith("Connectivity check", ignoreCase = true) == true
                }
                if (hasCheckingCloud && cloudRefreshInFlight.compareAndSet(false, true)) {
                    appScope.launch {
                        try {
                            if (applyCloudFetchResult(cloudGatewayBridge.fetchCloudModelsResult())) {
                                notifySpokesCloudModelsChanged()
                            }
                        } catch (_: Exception) {
                        } finally {
                            cloudRefreshInFlight.set(false)
                        }
                    }
                }
            }
            return current
        }
        lastIndexScanAtMs = now
        val prefs = getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
        val schema = prefs.getInt(PREFS_CLASSIFICATION_SCHEMA, 0)
        var indexed = dao.getAllIndexedModels()
        if (!force && indexed.isNotEmpty() && schema >= ModelModalityClassifier.CLASSIFICATION_SCHEMA) {
            val hasCloudRows = indexed.any { it.isCloud || it.fileUriString.startsWith("webapi://") }
            if (hasCloudRows && !cloudGatewayBridge.isCloudGatewayInstalled()) {
                onCloudGatewayUninstalled()
                indexed = dao.getAllIndexedModels()
            }
            val savedStamp = readPersistedFolderStamp()
            appScope.launch {
                val stamp = runCatching { safModelLoader.modelFolderStamp() }.getOrNull()
                val folderChanged = stamp == null || stamp != savedStamp
                if (folderChanged) {
                    val discovered = safModelLoader.scanAllAvailableModels()
                    commitIndexedModels(discovered)
                    if (stamp != null) persistFolderStamp(stamp)
                }
                runCatching {
                    org.bindx.runtime.service.RecipeWishlistManager.reconcileWithIndexedModels(
                        dao = database.recipeWishlistDao(),
                        indexedModels = dao.getAllIndexedModels(),
                    )
                }
            }
            if (cloudRefreshInFlight.compareAndSet(false, true)) {
                appScope.launch {
                    try {
                        if (applyCloudFetchResult(cloudGatewayBridge.fetchCloudModelsResult())) {
                            notifySpokesCloudModelsChanged()
                        }
                    } catch (_: Exception) {
                    } finally {
                        cloudRefreshInFlight.set(false)
                    }
                }
            }
            return indexed
        }
        val savedStamp = readPersistedFolderStamp()
        val stamp = runCatching { safModelLoader.modelFolderStamp() }.getOrNull()
        val folderChanged = stamp == null || stamp != savedStamp
        if (indexed.isEmpty() || schema < ModelModalityClassifier.CLASSIFICATION_SCHEMA || folderChanged) {
            val discovered = safModelLoader.scanAllAvailableModels()
            commitIndexedModels(discovered)
            if (stamp != null) persistFolderStamp(stamp)
        }
        // Fetch external cloud models from CloudGatewayService if registered
        try {
            if (applyCloudFetchResult(cloudGatewayBridge.fetchCloudModelsResult())) {
                notifySpokesCloudModelsChanged()
            }
        } catch (_: Exception) {}
        val finalModels = dao.getAllIndexedModels()
        try {
            org.bindx.runtime.service.RecipeWishlistManager.reconcileWithIndexedModels(
                dao = database.recipeWishlistDao(),
                indexedModels = finalModels,
            )
        } catch (_: Exception) {}
        return finalModels
    }

    internal fun notifySpokesCloudModelsChanged() {
        listOf("org.bindx.chat", "org.bindx.notes", "org.bindx.manager").forEach { pkg ->
            try {
                sendBroadcast(
                    android.content.Intent("org.bindx.runtime.action.SYNC_CLOUD_MODELS").apply {
                        setPackage(pkg)
                    },
                )
            } catch (_: Exception) {}
        }
    }

    private var lastIndexScanAtMs = 0L
    private val cloudRefreshInFlight = AtomicBoolean(false)

    /** The library changed: the next question must stamp the folder, not reuse the answer. */
    fun invalidateModelIndex() {
        lastIndexScanAtMs = 0L
    }

    internal val appScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }

    private val packageRemovedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action != Intent.ACTION_PACKAGE_REMOVED && action != Intent.ACTION_PACKAGE_FULLY_REMOVED) return
            val pkg = intent.data?.schemeSpecificPart ?: return
            if (pkg != CloudGatewayBridge.CLOUD_PACKAGE) return
            if (action == Intent.ACTION_PACKAGE_REMOVED && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                return
            }
            android.util.Log.i("BindXApp", "BindX Manager uninstalled ($action); clearing Web API models")
            appScope.launch {
                onCloudGatewayUninstalled()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Daemon splice and worker Lane 2 writes both hit a closed client pipe.
        WorkerSignalMask.install()
        if (getProcessNameCompat(this).endsWith(":inference_worker")) {
            return
        }
        val pkgFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
            addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(packageRemovedReceiver, pkgFilter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(packageRemovedReceiver, pkgFilter)
        }
        createNotificationChannels()
        BatteryLifecycleTelemetryLogger.getInstance(this).registerBatteryMonitor(this)
        AuditCapture.markSeedStarted()
        appScope.launch {
            if (!cloudGatewayBridge.isCloudGatewayInstalled()) {
                onCloudGatewayUninstalled()
            }
            try {
                val known = database.authorizedAppDao().packageNames().toSet() +
                    database.inferenceAuditDao().packageNames().toSet()
                AuditCapture.seed(this@BindXApplication, known)
            } catch (t: Throwable) {
                android.util.Log.e("BindXApp", "audit capture seed failed", t)
                AuditCapture.unblock()
            }
            AuditRetention.pruneIfNeeded(this@BindXApplication, database)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (getProcessNameCompat(this).endsWith(":inference_worker")) return
        android.util.Log.i("BindXApp", "TEST_KEEP_WARM_TRIM level=$level")
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val memInfo = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        BatteryLifecycleTelemetryLogger.getInstance(this).logTrimMemory(
            level = level,
            availBytes = memInfo?.availMem,
            thresholdBytes = memInfo?.threshold,
            lowMemory = memInfo?.lowMemory,
        )
        if (!MemoryPressure.releasesOnTrim(level)) return
        lifecycleManager.onMemoryPressure("onTrimMemory level $level")
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (getProcessNameCompat(this).endsWith(":inference_worker")) return
        lifecycleManager.onLowMemoryCallback()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val inferenceChannel =
                NotificationChannel(
                    INFERENCE_CHANNEL_ID,
                    "AI Inference Daemon",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Notifies when on-device AI inference is actively processing"
                    setShowBadge(false)
                }

            val authChannel =
                NotificationChannel(
                    AUTH_CHANNEL_ID,
                    "AI Authorization Requests",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Prompts you to approve apps requesting to use BindX"
                    enableVibration(true)
                    setShowBadge(true)
                }

            val updateChannel =
                NotificationChannel(
                    UPDATE_CHANNEL_ID,
                    "App Updates",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Notifies when a BindX update is available on Google Play"
                    setShowBadge(true)
                }

            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(inferenceChannel)
            manager.createNotificationChannel(authChannel)
            manager.createNotificationChannel(updateChannel)
        }
    }
}

fun getProcessNameCompat(context: Context): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        return Application.getProcessName()
    }
    return runCatching {
        File("/proc/self/cmdline").readText().trim { it <= ' ' || it == '\u0000' }
    }.getOrNull() ?: context.packageName
}
