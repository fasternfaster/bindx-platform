package org.bindx.runtime

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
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
        const val INFERENCE_CHANNEL_ID = "bindx_inference_channel"
        const val AUTH_CHANNEL_ID = "bindx_auth_channel"
        const val PREFS_CLASSIFICATION_SCHEMA = "model_classification_schema"
        lateinit var instance: BindXApplication
            private set
    }

    val database by lazy { AppDatabase.getInstance(this) }

    /** Last model-folder listing applied by [syncIndexedModels]. Null until the first scan. */
    @Volatile private var lastIndexedFolderStamp: Long? = null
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
        val finalized = safModelLoader.applyUserOverrides(discovered)
        android.util.Log.i(
            "BindXApp",
            "commitIndexedModels: clearing localModelDao and inserting ${finalized.size} models: ${finalized.map {
                "${it.displayName} [${it.modelId}] (${it.sizeBytes} bytes)"
            }}",
        )
        database.localModelDao().clearAll()
        if (finalized.isNotEmpty()) {
            database.localModelDao().insertModels(finalized)
        }
        getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
            .edit()
            .putInt(PREFS_CLASSIFICATION_SCHEMA, ModelModalityClassifier.CLASSIFICATION_SCHEMA)
            .apply()
        val inDb = database.localModelDao().getAllModels()
        android.util.Log.i("BindXApp", "commitIndexedModels: database verified with ${inDb.size} models: ${inDb.map { it.displayName }}")
        return finalized
    }

    /**
     * Usable (classified) models for inference. Re-scans when the catalog is empty,
     * the classification schema is older than the current rules, or a model folder
     * gained or lost a file since the last scan.
     */
    suspend fun syncIndexedModels(): List<LocalModelEntity> {
        val dao = database.localModelDao()
        val prefs = getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
        val schema = prefs.getInt(PREFS_CLASSIFICATION_SCHEMA, 0)
        val indexed = dao.getAllIndexedModels()
        val stamp = runCatching { safModelLoader.modelFolderStamp() }.getOrNull()
        val folderChanged = stamp == null || stamp != lastIndexedFolderStamp
        if (indexed.isEmpty() || schema < ModelModalityClassifier.CLASSIFICATION_SCHEMA || folderChanged) {
            val discovered = safModelLoader.scanAllAvailableModels()
            commitIndexedModels(discovered)
            if (stamp != null) lastIndexedFolderStamp = stamp
        }
        return dao.getAllModels()
    }

    private val appScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Daemon splice and worker Lane 2 writes both hit a closed client pipe.
        WorkerSignalMask.install()
        if (getProcessNameCompat(this).endsWith(":inference_worker")) {
            return
        }
        createNotificationChannels()
        BatteryLifecycleTelemetryLogger.getInstance(this).registerBatteryMonitor(this)
        AuditCapture.markSeedStarted()
        appScope.launch {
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

            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(inferenceChannel)
            manager.createNotificationChannel(authChannel)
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
