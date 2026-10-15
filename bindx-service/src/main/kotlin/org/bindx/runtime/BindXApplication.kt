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
import org.bindx.runtime.engine.LifecycleManager
import org.bindx.runtime.engine.WorkerProcessManager
import org.bindx.runtime.engine.WorkerResidencyMirror
import org.bindx.runtime.engine.worker.WorkerSignalMask
import org.bindx.runtime.privacy.AuditRetention
import org.bindx.runtime.security.AppAuthenticator
import org.bindx.runtime.storage.ModelModalityClassifier
import org.bindx.runtime.storage.SafModelLoader

class BindXApplication : Application() {
    companion object {
        const val INFERENCE_CHANNEL_ID = "bindx_inference_channel"
        const val AUTH_CHANNEL_ID = "bindx_auth_channel"
        const val PREFS_CLASSIFICATION_SCHEMA = "model_classification_schema"
        lateinit var instance: BindXApplication
            private set
    }

    val database by lazy { AppDatabase.getInstance(this) }
    val workerResidency by lazy { WorkerResidencyMirror() }
    val workerProcessManager by lazy {
        WorkerProcessManager(
            onUnexpectedDeath = { workerResidency.clear() },
        )
    }

    val lifecycleManager by lazy {
        val prefs = getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
        val timeout =
            LifecycleManager.clampIdleTimeoutMs(
                prefs.getLong("model_idle_timeout_ms", LifecycleManager.DEFAULT_IDLE_TIMEOUT_MS),
            )
        LifecycleManager(
            this,
            unloadNative = {
                val worker = workerProcessManager.getWorker()
                // ALL would also drop QNN diffusion. A text eviction must leave it mapped (TTS-03.2).
                workerResidency.releaseForTextLifecycle { kind ->
                    if (worker == null) return@releaseForTextLifecycle
                    try {
                        worker.unloadResident(kind)
                    } catch (e: Exception) {
                        android.util.Log.w("BindXApp", "worker unload $kind failed: ${e.message}")
                    }
                }
            },
            idleTimeoutMs = timeout,
        )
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
     * Usable (classified) models for inference. Re-scans when the catalog is empty or
     * the classification schema is older than the current rules.
     */
    suspend fun syncIndexedModels(): List<LocalModelEntity> {
        val dao = database.localModelDao()
        val prefs = getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
        val schema = prefs.getInt(PREFS_CLASSIFICATION_SCHEMA, 0)
        val indexed = dao.getAllIndexedModels()
        if (indexed.isEmpty() || schema < ModelModalityClassifier.CLASSIFICATION_SCHEMA) {
            val discovered = safModelLoader.scanAllAvailableModels()
            commitIndexedModels(discovered)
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
        appScope.launch {
            AuditRetention.pruneIfNeeded(this@BindXApplication, database)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (getProcessNameCompat(this).endsWith(":inference_worker")) return
        if (level < android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) return
        val worker = try {
            workerProcessManager.getWorker()
        } catch (_: Exception) {
            null
        } ?: return
        try {
            worker.unloadResident("ALL")
            worker.trimMemory(level)
        } catch (e: Exception) {
            android.util.Log.w("BindXApp", "trim forwarded: ${e.message}")
        }
        workerResidency.clear()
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
