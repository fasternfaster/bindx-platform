package org.bindx.manager.ui.components.playground

import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat

/**
 * Device-wide Android thermal status for a benchmark run (API 29+), watched from the Manager.
 * The listener fires once with the current status on register, then on every change; callbacks run on the main thread.
 * Headroom (API 30+) is rate-limited to one call per second; NaN means no data.
 */
class BenchmarkThermalWatcher(context: Context, private val onChange: (Int) -> Unit = {}) : AutoCloseable {
    private val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val mainExecutor = ContextCompat.getMainExecutor(context)

    /** Latest status; null below API 29. */
    @Volatile var status: Int? = null
        private set

    @Volatile private var tracker: TurnThermalTracker? = null
    private var lastHeadroomMs = 0L
    private var lastHeadroom: Float? = null

    private val listener: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        PowerManager.OnThermalStatusChangedListener { s ->
            val changed = s != status
            status = s
            tracker?.onStatus(s)
            if (changed) onChange(s)
        }
    } else {
        null
    }

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            status = pm.currentThermalStatus
            pm.addThermalStatusListener(mainExecutor, listener as PowerManager.OnThermalStatusChangedListener)
        }
    }

    /** Starts a turn: max status starts at the current status. */
    fun beginTurn(): TurnThermalTracker {
        val t = TurnThermalTracker(currentStatus())
        t.onHeadroom(headroom())
        tracker = t
        return t
    }

    /** Ends the turn (stream end): one last status read and headroom sample. */
    fun endTurn(t: TurnThermalTracker) {
        currentStatus()?.let(t::onStatus)
        t.onHeadroom(headroom())
        if (tracker === t) tracker = null
    }

    fun currentStatus(): Int? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) pm.currentThermalStatus else null

    /** getThermalHeadroom(0), at most once per second (otherwise the last value); null when unsupported or NaN. */
    fun headroom(): Float? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastHeadroomMs < 1000L) return lastHeadroom
        lastHeadroomMs = now
        lastHeadroom = pm.getThermalHeadroom(0).takeIf { it.isFinite() }
        tracker?.onHeadroom(lastHeadroom)
        return lastHeadroom
    }

    override fun close() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            pm.removeThermalStatusListener(listener as PowerManager.OnThermalStatusChangedListener)
        }
    }
}
