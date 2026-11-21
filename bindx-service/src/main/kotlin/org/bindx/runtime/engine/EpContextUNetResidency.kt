package org.bindx.runtime.engine

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.bindx.runtime.storage.ManifestPackGrouper

/**
 * Process-wide inpaint UNet session for `:inference_worker`.
 * The hold is created on the first inpaint turn, so a text-only trim does not load ONNX Runtime.
 * Trim, hard thermal throttle, and low battery evict it.
 * No idle timer of its own: the daemon's [LifecycleManager] holds IMAGE per the global [KeepWarm]
 * setting and unloads it (worker releaseImage evicts this hold) in [ResidencyEviction] order, so
 * the worker never reads a possibly stale cross-process pref (SPRINT_22 Task 14).
 */
object EpContextUNetResidency {
    private val installed = AtomicBoolean(false)
    private val holdRef = AtomicReference<WarmGraphHold<EpContextModel>?>(null)
    private val exec: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "bindx-unet-idle").apply { isDaemon = true }
    }
    private val scheduler = object : WarmGraphHold.IdleScheduler {
        override fun schedule(delayMs: Long, block: () -> Unit): WarmGraphHold.Cancel {
            val future = exec.schedule(block, delayMs, TimeUnit.MILLISECONDS)
            return WarmGraphHold.Cancel { future.cancel(false) }
        }
    }

    @Volatile
    private var appContext: Context? = null

    val hold: WarmGraphHold<EpContextModel>
        get() = holdRef.get() ?: holdRef.updateAndGet { existing ->
            existing ?: WarmGraphHold(
                open = { dir -> EpContextModel.open(dir, EpContextModel.SD15_INPAINT_UNET_512) },
                idleTimeoutMs = { null },
                scheduler = scheduler,
            )
        } ?: error("unet hold was not created")

    fun install(context: Context) {
        appContext = context.applicationContext
        if (!installed.compareAndSet(false, true)) return
        val app = appContext ?: return
        val filter = IntentFilter().apply {
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_BATTERY_LOW)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED,
                    Intent.ACTION_BATTERY_LOW,
                    -> evict("low battery")
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            app.registerReceiver(receiver, filter)
        }
        if (Build.VERSION.SDK_INT >= 29) {
            val power = app.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            power.addThermalStatusListener(exec) { status ->
                if (UNetWarmPolicy.thermalThrottle(status)) evict("thermal throttle")
            }
        }
    }

    fun evict(reason: String) {
        holdRef.get()?.evict(reason)
    }

    fun decide(context: Context, modelDir: File): UNetWarmPolicy.Result {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        val (swapFree, swapTotal) = runCatching {
            parseSwapBytes(File("/proc/meminfo").readText())
        }.getOrDefault(-1L to -1L)
        val budget = MemoryBudget(info.availMem, info.totalMem, info.lowMemory, swapFree, swapTotal)
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val thermalStatus = if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus ?: 0 else 0
        val sticky = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val ep = ManifestPackGrouper.readInpaintEntryPoints(modelDir)
        val unetStage = ep?.unetDir?.name ?: "unet"
        return UNetWarmPolicy.decide(
            UNetWarmPolicy.Input(
                folderBytes = UNetWarmPolicy.directoryBytes(modelDir),
                unetBytes = UNetWarmPolicy.stageBinBytes(modelDir, unetStage),
                companionBytes = UNetWarmPolicy.companionBytes(modelDir),
                budget = budget,
                thermalThrottle = UNetWarmPolicy.thermalThrottle(thermalStatus),
                lowBattery = UNetWarmPolicy.lowBattery(power?.isPowerSaveMode == true, level, scale),
            ),
        )
    }
}
