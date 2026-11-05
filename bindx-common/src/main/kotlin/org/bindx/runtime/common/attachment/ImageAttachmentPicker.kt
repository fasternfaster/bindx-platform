package org.bindx.runtime.common.attachment

import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts

/** Outcome of capping one picker result against the per-turn attachment limit. */
data class ImagePickPlan<T>(
    /** Picked items that fit, in picker order. */
    val accepted: List<T>,
    /** Picked items dropped because the limit was reached. */
    val skipped: Int,
    /** User-facing note, or null when everything fit. */
    val message: String?,
)

/**
 * The one image picker shared by Spoke Chat and the Vision Playground (`VIS-01.4`, `ENG-13.2`): a single
 * multi-select contract, the per-turn cap, and the "staged N of M" message, so the two apps cannot drift.
 * Single picks are just a one-item result. Pixel budget (`FrameMemoryHelper.MAX_TOTAL_BYTES`) cannot be hit by
 * a capped pick: every staged image is downscaled to at most [org.bindx.runtime.common.frame.RgbaFrame.MAX_PATCH_EDGE]
 * and the cap keeps 10 of those under 42 MiB; the send-time budget check stays authoritative.
 */
object ImageAttachmentPicker {
    const val MIME: String = "image/*"

    /** Multi-select system picker; launch with [MIME]. */
    fun contract(): ActivityResultContract<String, List<Uri>> = ActivityResultContracts.GetMultipleContents()

    fun <T> plan(
        picked: List<T>,
        alreadyStaged: Int,
        max: Int = ImageAttachmentHelper.MAX_ATTACHMENTS,
    ): ImagePickPlan<T> {
        require(alreadyStaged >= 0) { "alreadyStaged must be >= 0, was $alreadyStaged" }
        require(max > 0) { "max must be > 0, was $max" }
        val room = (max - alreadyStaged).coerceAtLeast(0)
        val accepted = picked.take(room)
        val skipped = picked.size - accepted.size
        val message = when {
            skipped == 0 -> null
            accepted.isEmpty() -> limitMessage(max)
            else -> "Staged ${alreadyStaged + accepted.size} of $max: ${limitMessage(max)} Skipped $skipped."
        }
        return ImagePickPlan(accepted, skipped, message)
    }

    fun limitMessage(max: Int = ImageAttachmentHelper.MAX_ATTACHMENTS): String = "Up to $max attachments per turn."
}
