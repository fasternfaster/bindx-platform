package org.bindx.runtime.engine.worker

import android.os.SharedMemory
import org.bindx.core.FrameMemoryHelper

/**
 * The worker re-checks the frame budget the daemon already enforced, so a worker started by a
 * path that skipped the daemon check still fails fast. Returns the reason, or null when the list
 * is within [FrameMemoryHelper.MAX_FRAMES] ([FrameMemoryHelper.MAX_VIDEO_FRAMES] for a video clip) and
 * [FrameMemoryHelper.MAX_TOTAL_BYTES].
 */
internal fun frameBudgetProblem(memories: List<SharedMemory>, video: Boolean = false): String? = try {
    FrameMemoryHelper.requireWithinBudget(memories, video)
    null
} catch (e: IllegalArgumentException) {
    e.message ?: "Image frames are over the request budget."
}

/** "attached image" or "3 attached images", for error messages. */
internal fun attachedImages(count: Int): String = if (count == 1) "attached image" else "$count attached images"
