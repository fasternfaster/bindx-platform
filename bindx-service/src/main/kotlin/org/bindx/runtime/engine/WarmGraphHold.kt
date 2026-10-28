package org.bindx.runtime.engine

import android.util.Log
import java.io.File

/**
 * One graph kept open across turns. Idle eviction is armed when a turn ends with [finishTurn]
 * hold=true, and cancelled when the next turn begins. A null [idleTimeoutMs] (keep-warm "until
 * memory is needed") arms no timer; only [evict] (trim, thermal, battery) releases it. An eviction during a turn is deferred
 * until [finishTurn] so a running loop is not closed underneath itself.
 */
class WarmGraphHold<T : AutoCloseable>(
    private val open: (File) -> T,
    private val idleTimeoutMs: () -> Long?,
    private val scheduler: IdleScheduler,
) {
    fun interface Cancel {
        fun cancel()
    }

    interface IdleScheduler {
        fun schedule(delayMs: Long, block: () -> Unit): Cancel
    }

    class Held<T>(val model: T, val warm: Boolean, val openMs: Long)

    private val lock = Any()
    private var model: T? = null
    private var heldKey: String? = null
    private var inUse = false
    private var pending: String? = null
    private var idle: Cancel? = null

    fun isWarm(dir: File): Boolean = synchronized(lock) {
        model != null && heldKey == key(dir)
    }

    /** Stop the idle timer. A resident graph is in use for this turn. */
    fun beginTurn() {
        synchronized(lock) {
            cancelIdleLocked()
            if (model != null) inUse = true
        }
    }

    fun acquire(dir: File): Held<T> {
        synchronized(lock) {
            cancelIdleLocked()
            val want = key(dir)
            val current = model
            if (current != null && heldKey == want) {
                inUse = true
                return Held(current, warm = true, openMs = 0L)
            }
            closeLocked("swap")
            inUse = true
            val opened = try {
                val t0 = System.nanoTime()
                val created = open(dir)
                created to (System.nanoTime() - t0) / 1_000_000L
            } catch (e: Exception) {
                inUse = false
                throw e
            }
            model = opened.first
            heldKey = want
            return Held(opened.first, warm = false, openMs = opened.second)
        }
    }

    /**
     * [hold] keeps the graph and arms the idle timeout. A deferred eviction wins over [hold].
     * A turn that failed passes hold=false.
     */
    fun finishTurn(hold: Boolean) {
        synchronized(lock) {
            inUse = false
            val why = pending
            pending = null
            if (model == null) {
                cancelIdleLocked()
                return
            }
            if (!hold || why != null) {
                closeLocked(why ?: "policy")
                return
            }
            val timeout = idleTimeoutMs()
            if (timeout == null) {
                Log.i(TAG, "unet warm HOLD until memory is needed $heldKey")
                return
            }
            val delay = timeout.coerceAtLeast(1L)
            Log.i(TAG, "unet warm HOLD ${delay}ms $heldKey")
            idle = scheduler.schedule(delay) { evict("idle timeout") }
        }
    }

    fun evict(reason: String, immediate: Boolean = false) {
        synchronized(lock) {
            if (inUse && !immediate) {
                pending = reason
                Log.i(TAG, "unet warm eviction deferred ($reason)")
                return
            }
            pending = null
            inUse = false
            closeLocked(reason)
        }
    }

    private fun closeLocked(reason: String) {
        cancelIdleLocked()
        val current = model ?: return
        model = null
        heldKey = null
        Log.i(TAG, "unet warm RELEASE $reason")
        try {
            current.close()
        } catch (e: Exception) {
            Log.w(TAG, "unet warm close failed: ${e.message}")
        }
    }

    private fun cancelIdleLocked() {
        idle?.cancel()
        idle = null
    }

    private fun key(dir: File): String = dir.absolutePath

    private companion object {
        const val TAG = "UNetWarm"
    }
}
