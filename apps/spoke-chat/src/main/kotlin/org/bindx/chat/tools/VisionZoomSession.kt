package org.bindx.chat.tools

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import org.bindx.runtime.common.frame.ImageFrameLoader
import org.bindx.runtime.common.frame.RgbaFrame
import org.json.JSONArray
import org.json.JSONObject

internal data class PixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

internal data class SourceImageInfo(
    val id: String,
    val uri: String,
    val origWidth: Int,
    val origHeight: Int,
    val sentWidth: Int,
    val sentHeight: Int,
)

internal data class CroppedView(
    val uri: String,
    val sentWidth: Int,
    val sentHeight: Int,
)

internal fun interface ImageCropper {
    fun crop(sourceUri: String, rect: PixelRect, label: String): CroppedView
}

internal data class ZoomView(
    val id: String,
    val rootImageId: String,
    val rootUri: String,
    val nativeRect: PixelRect,
    val origWidth: Int,
    val origHeight: Int,
    val sentWidth: Int,
    val sentHeight: Int,
)

/**
 * Per-turn state for `zoom_image` and `pan_image` (`VIS-05.2`).
 * Tracks original image dimensions, downscaled overview scales, and any zoomed `view_*` crops
 * so recursive zooms and 8-way pans compose cleanly back to native pixel coordinates.
 */
internal class VisionZoomSession(
    private val sources: List<SourceImageInfo>,
    private val cropper: ImageCropper,
) {
    private val views = mutableListOf<ZoomView>()
    private var nextViewSeq = 0

    fun hasDownscaledImages(): Boolean = sources.any {
        scalePercent(it.sentWidth, it.sentHeight, it.origWidth, it.origHeight) < FULL_SCALE_THRESHOLD
    }

    fun hasZoomedViews(): Boolean = views.isNotEmpty()

    /** Concise scale-only hint for Round 0 when at least one attached image is downscaled. */
    fun overviewHint(
        hasZoomBox: Boolean = true,
        hasZoomPoint: Boolean = false,
        hasZoomTile: Boolean = false,
    ): String {
        val action = when {
            hasZoomTile && !hasZoomBox && !hasZoomPoint ->
                "If any requested text or small detail is hard to read, DO NOT guess or say it is illegible — call zoom_tile with grid (3x3, 2x2, 3x1, 1x3) and 1-4 cell names (e.g. center, bottom_right, bottom) to zoom in first."
            hasZoomTile ->
                "If any requested text or small detail is hard to read, DO NOT guess or say it is illegible — call zoom_tile (grid + cell names), zoom_point (0..1000 x/y), or zoom_image (0..1000 left/top/right/bottom) to zoom in first."
            hasZoomPoint && hasZoomBox ->
                "If any requested text or small detail is hard to read, DO NOT guess or say it is illegible — call zoom_image with 0..1000 {left, top, right, bottom} or zoom_point with 0..1000 {x, y} to zoom in first."
            hasZoomPoint ->
                "If any requested text or small detail is hard to read, DO NOT guess or say it is illegible — call zoom_point with 0..1000 {x, y} to zoom in first."
            else ->
                "If any requested text or small detail is hard to read, DO NOT guess or say it is illegible — call zoom_image with 0..1000 {left, top, right, bottom} coordinates to zoom in first."
        }
        val lines = sources.mapNotNull { img ->
            val pct = scalePercent(img.sentWidth, img.sentHeight, img.origWidth, img.origHeight)
            if (pct < FULL_SCALE_THRESHOLD) {
                "[${img.id}: ${img.origWidth}x${img.origHeight} shown at $pct% scale. $action]"
            } else {
                null
            }
        }
        return lines.joinToString("\n")
    }

    fun zoom(arguments: String): ToolRun {
        val obj = runCatching { JSONObject(arguments) }.getOrNull()
            ?: return ToolRun("Provide JSON arguments with regions to zoom.", error = true)

        val rawSource = obj.optString("source").trim()
        val sourceId = when {
            rawSource.isNotEmpty() -> rawSource
            sources.size == 1 -> sources[0].id
            else -> return ToolRun("Specify source (e.g. image_1 or view_1).", error = true)
        }

        val target = resolveSource(sourceId)
            ?: return ToolRun("Unknown image source '$sourceId'.", error = true)

        if (target.scalePct >= FULL_SCALE_THRESHOLD) {
            return ToolRun(
                "$sourceId is already at 100% native resolution; zooming further will not add detail.",
                error = true,
            )
        }

        val regionObjs = parseRegions(obj)
            ?: return ToolRun(
                "Provide 1 to $MAX_REGIONS_PER_CALL regions with left, top, right, bottom in 0..1000.",
                error = true,
            )
        if (regionObjs.size > MAX_REGIONS_PER_CALL) {
            return ToolRun("At most $MAX_REGIONS_PER_CALL regions can be zoomed per call.", error = true)
        }

        val boxes = ArrayList<Box1000>(regionObjs.size)
        for (region in regionObjs) {
            val lRaw = numberField(region, "left")
            val tRaw = numberField(region, "top")
            val rRaw = numberField(region, "right")
            val bRaw = numberField(region, "bottom")
            if (lRaw == null || tRaw == null || rRaw == null || bRaw == null) {
                return ToolRun("Each region requires numeric left, top, right, bottom in 0..1000.", error = true)
            }
            val l = lRaw.roundToInt().coerceIn(0, 1000)
            val t = tRaw.roundToInt().coerceIn(0, 1000)
            val r = rRaw.roundToInt().coerceIn(0, 1000)
            val b = bRaw.roundToInt().coerceIn(0, 1000)
            if (l >= r || t >= b) {
                return ToolRun("Invalid region [$l,$t,$r,$b]: require left < right and top < bottom.", error = true)
            }
            if ((r - l) >= NOOP_THRESHOLD_1000 && (b - t) >= NOOP_THRESHOLD_1000) {
                return ToolRun(
                    "Region [$l,$t,$r,$b] covers almost the entire $sourceId; choose a smaller sub-region.",
                    error = true,
                )
            }
            boxes += Box1000(l, t, r, b)
        }

        val paddedBoxes = ArrayList<Box1000>(boxes.size)
        for (box in boxes) {
            val padX = maxOf(((box.right - box.left) * PADDING_RATIO).roundToInt(), MIN_PADDING_1000)
            val padY = maxOf(((box.bottom - box.top) * PADDING_RATIO).roundToInt(), MIN_PADDING_1000)
            val pLeft = (box.left - padX).coerceAtLeast(0)
            val pRight = (box.right + padX).coerceAtMost(1000)
            val pTop = (box.top - padY).coerceAtLeast(0)
            val pBottom = (box.bottom + padY).coerceAtMost(1000)
            if ((pRight - pLeft) >= PADDED_NOOP_THRESHOLD_1000 && (pBottom - pTop) >= PADDED_NOOP_THRESHOLD_1000) {
                return ToolRun(
                    "Region [${box.left},${box.top},${box.right},${box.bottom}] covers almost the entire $sourceId; choose a smaller sub-region.",
                    error = true,
                )
            }
            paddedBoxes += Box1000(pLeft, pTop, pRight, pBottom)
        }

        val uris = ArrayList<String>(paddedBoxes.size)
        val lines = ArrayList<String>(paddedBoxes.size)
        for (pBox in paddedBoxes) {
            val pLeft = pBox.left
            val pTop = pBox.top
            val pRight = pBox.right
            val pBottom = pBox.bottom

            val nx1 = (target.nativeRect.left + (pLeft / 1000.0) * target.nativeRect.width)
                .roundToInt().coerceIn(0, target.origWidth - 1)
            val ny1 = (target.nativeRect.top + (pTop / 1000.0) * target.nativeRect.height)
                .roundToInt().coerceIn(0, target.origHeight - 1)
            val nx2 = (target.nativeRect.left + (pRight / 1000.0) * target.nativeRect.width)
                .roundToInt().coerceIn(nx1 + 1, target.origWidth)
            val ny2 = (target.nativeRect.top + (pBottom / 1000.0) * target.nativeRect.height)
                .roundToInt().coerceIn(ny1 + 1, target.origHeight)

            val rect = PixelRect(nx1, ny1, nx2, ny2)
            val viewId = "view_${++nextViewSeq}"
            val cropped = cropper.crop(target.rootUri, rect, viewId)
            val view = ZoomView(
                id = viewId,
                rootImageId = target.rootImageId,
                rootUri = target.rootUri,
                nativeRect = rect,
                origWidth = target.origWidth,
                origHeight = target.origHeight,
                sentWidth = cropped.sentWidth,
                sentHeight = cropped.sentHeight,
            )
            views += view
            uris += cropped.uri
            lines += formatViewSummary(view, "from $sourceId [$pLeft,$pTop,$pRight,$pBottom]")
        }

        return ToolRun(
            text = lines.joinToString("\n"),
            error = false,
            imageUri = uris.first(),
            imageUris = uris,
            attachImageToModel = true,
        )
    }

    fun zoomPoint(arguments: String): ToolRun {
        val obj = runCatching { JSONObject(arguments) }.getOrNull()
            ?: return ToolRun("Provide JSON arguments with points to zoom.", error = true)

        val rawSource = obj.optString("source").trim()
        val sourceId = when {
            rawSource.isNotEmpty() -> rawSource
            sources.size == 1 -> sources[0].id
            else -> return ToolRun("Specify source (e.g. image_1 or view_1).", error = true)
        }

        val target = resolveSource(sourceId)
            ?: return ToolRun("Unknown image source '$sourceId'.", error = true)

        if (target.scalePct >= FULL_SCALE_THRESHOLD) {
            return ToolRun(
                "$sourceId is already at 100% native resolution; zooming further will not add detail.",
                error = true,
            )
        }

        val pointObjs = parsePoints(obj)
            ?: return ToolRun(
                "Provide 1 to $MAX_REGIONS_PER_CALL points with x and y in 0..1000.",
                error = true,
            )
        if (pointObjs.size > MAX_REGIONS_PER_CALL) {
            return ToolRun("At most $MAX_REGIONS_PER_CALL points can be zoomed per call.", error = true)
        }

        val pts = ArrayList<Point1000>(pointObjs.size)
        for (pt in pointObjs) {
            val xRaw = numberField(pt, "x")
            val yRaw = numberField(pt, "y")
            if (xRaw == null || yRaw == null) {
                return ToolRun("Each point requires numeric x and y in 0..1000.", error = true)
            }
            pts += Point1000(
                x = xRaw.roundToInt().coerceIn(0, 1000),
                y = yRaw.roundToInt().coerceIn(0, 1000),
            )
        }

        val zoomFactor = numberField(obj, "zoom")
        if (zoomFactor != null && zoomFactor <= 1.0) {
            return ToolRun("zoom must be greater than 1.0 (or omit for 100% native resolution).", error = true)
        }

        val root = sources.firstOrNull { it.id == target.rootImageId }
        val minW = (root?.sentWidth ?: target.origWidth).coerceIn(1, target.origWidth)
        val minH = (root?.sentHeight ?: target.origHeight).coerceIn(1, target.origHeight)
        val winW = if (zoomFactor == null) {
            minW
        } else {
            (target.nativeRect.width / zoomFactor).roundToInt().coerceIn(minW, target.origWidth)
        }
        val winH = if (zoomFactor == null) {
            minH
        } else {
            (target.nativeRect.height / zoomFactor).roundToInt().coerceIn(minH, target.origHeight)
        }

        val uris = ArrayList<String>(pts.size)
        val lines = ArrayList<String>(pts.size)
        for (pt in pts) {
            val cx = (target.nativeRect.left + (pt.x / 1000.0) * target.nativeRect.width).roundToInt()
            val cy = (target.nativeRect.top + (pt.y / 1000.0) * target.nativeRect.height).roundToInt()
            val maxLeft = (target.origWidth - winW).coerceAtLeast(0)
            val maxTop = (target.origHeight - winH).coerceAtLeast(0)
            val nx1 = (cx - winW / 2).coerceIn(0, maxLeft)
            val ny1 = (cy - winH / 2).coerceIn(0, maxTop)
            val nx2 = (nx1 + winW).coerceAtMost(target.origWidth)
            val ny2 = (ny1 + winH).coerceAtMost(target.origHeight)

            val rect = PixelRect(nx1, ny1, nx2, ny2)
            val viewId = "view_${++nextViewSeq}"
            val cropped = cropper.crop(target.rootUri, rect, viewId)
            val view = ZoomView(
                id = viewId,
                rootImageId = target.rootImageId,
                rootUri = target.rootUri,
                nativeRect = rect,
                origWidth = target.origWidth,
                origHeight = target.origHeight,
                sentWidth = cropped.sentWidth,
                sentHeight = cropped.sentHeight,
            )
            views += view
            uris += cropped.uri
            lines += formatViewSummary(view, "centered at (${pt.x},${pt.y}) on $sourceId")
        }

        return ToolRun(
            text = lines.joinToString("\n"),
            error = false,
            imageUri = uris.first(),
            imageUris = uris,
            attachImageToModel = true,
        )
    }

    fun zoomTile(arguments: String): ToolRun {
        val obj = runCatching { JSONObject(arguments) }.getOrNull()
            ?: return ToolRun("Provide JSON arguments with grid and cells to zoom.", error = true)

        val rawSource = obj.optString("source").trim()
        val sourceId = when {
            rawSource.isNotEmpty() -> rawSource
            sources.size == 1 -> sources[0].id
            else -> return ToolRun("Specify source (e.g. image_1 or view_1).", error = true)
        }

        val target = resolveSource(sourceId)
            ?: return ToolRun("Unknown image source '$sourceId'.", error = true)

        if (target.scalePct >= FULL_SCALE_THRESHOLD) {
            return ToolRun(
                "$sourceId is already at 100% native resolution; zooming further will not add detail.",
                error = true,
            )
        }

        val rawGrid = obj.optString("grid").trim().lowercase().ifEmpty { "3x3" }
        val (cols, rows) = when (rawGrid) {
            "2x2" -> 2 to 2
            "3x3" -> 3 to 3
            "3x1" -> 1 to 3
            "1x3" -> 3 to 1
            else -> return ToolRun("Invalid grid '$rawGrid'. Use 3x3, 2x2, 3x1, or 1x3.", error = true)
        }

        val cellNames = parseCells(obj)
            ?: return ToolRun("Provide 1 to $MAX_REGIONS_PER_CALL cell names.", error = true)
        if (cellNames.size > MAX_REGIONS_PER_CALL) {
            return ToolRun("At most $MAX_REGIONS_PER_CALL cells can be zoomed per call.", error = true)
        }

        val boxes = ArrayList<Pair<String, Box1000>>(cellNames.size)
        for (rawCell in cellNames) {
            val (col, row) = resolveCell(rawGrid, rawCell)
                ?: return ToolRun("Unknown cell '$rawCell' for grid $rawGrid.", error = true)
            val left = ((col * 1000.0) / cols).roundToInt()
            val right = (((col + 1) * 1000.0) / cols).roundToInt()
            val top = ((row * 1000.0) / rows).roundToInt()
            val bottom = (((row + 1) * 1000.0) / rows).roundToInt()
            val padX = maxOf(((right - left) * PADDING_RATIO).roundToInt(), MIN_PADDING_1000)
            val padY = maxOf(((bottom - top) * PADDING_RATIO).roundToInt(), MIN_PADDING_1000)
            boxes += rawCell to Box1000(
                left = (left - padX).coerceAtLeast(0),
                top = (top - padY).coerceAtLeast(0),
                right = (right + padX).coerceAtMost(1000),
                bottom = (bottom + padY).coerceAtMost(1000),
            )
        }

        val uris = ArrayList<String>(boxes.size)
        val lines = ArrayList<String>(boxes.size)
        for ((cellLabel, box) in boxes) {
            val nx1 = (target.nativeRect.left + (box.left / 1000.0) * target.nativeRect.width)
                .roundToInt().coerceIn(0, target.origWidth - 1)
            val ny1 = (target.nativeRect.top + (box.top / 1000.0) * target.nativeRect.height)
                .roundToInt().coerceIn(0, target.origHeight - 1)
            val nx2 = (target.nativeRect.left + (box.right / 1000.0) * target.nativeRect.width)
                .roundToInt().coerceIn(nx1 + 1, target.origWidth)
            val ny2 = (target.nativeRect.top + (box.bottom / 1000.0) * target.nativeRect.height)
                .roundToInt().coerceIn(ny1 + 1, target.origHeight)

            val rect = PixelRect(nx1, ny1, nx2, ny2)
            val viewId = "view_${++nextViewSeq}"
            val cropped = cropper.crop(target.rootUri, rect, viewId)
            val view = ZoomView(
                id = viewId,
                rootImageId = target.rootImageId,
                rootUri = target.rootUri,
                nativeRect = rect,
                origWidth = target.origWidth,
                origHeight = target.origHeight,
                sentWidth = cropped.sentWidth,
                sentHeight = cropped.sentHeight,
            )
            views += view
            uris += cropped.uri
            lines += formatViewSummary(view, "$rawGrid/$cellLabel on $sourceId")
        }

        return ToolRun(
            text = lines.joinToString("\n"),
            error = false,
            imageUri = uris.first(),
            imageUris = uris,
            attachImageToModel = true,
        )
    }

    fun pan(arguments: String): ToolRun {
        val obj = runCatching { JSONObject(arguments) }.getOrNull()
            ?: return ToolRun("Provide JSON arguments with direction to pan.", error = true)

        val rawSource = obj.optString("source").trim()
        val view = when {
            rawSource.isNotEmpty() -> views.firstOrNull { it.id == rawSource }
                ?: return ToolRun("Unknown zoomed view '$rawSource'. Zoom into an image first.", error = true)
            views.isNotEmpty() -> views.last()
            else -> return ToolRun("No zoomed view exists yet. Call zoom_image first.", error = true)
        }

        val rawDir = obj.optString("direction").trim().lowercase()
            .replace('-', '_')
            .replace(' ', '_')
        val (dxSign, dySign) = when (rawDir) {
            "up" -> 0 to -1
            "down" -> 0 to 1
            "left" -> -1 to 0
            "right" -> 1 to 0
            "up_left" -> -1 to -1
            "up_right" -> 1 to -1
            "down_left" -> -1 to 1
            "down_right" -> 1 to 1
            else -> return ToolRun(
                "Invalid direction '$rawDir'. Use up, down, left, right, up_left, up_right, down_left, or down_right.",
                error = true,
            )
        }

        val rect = view.nativeRect
        val stepX = maxOf(1, (rect.width * PAN_STEP_RATIO).roundToInt()) * dxSign
        val stepY = maxOf(1, (rect.height * PAN_STEP_RATIO).roundToInt()) * dySign
        val maxLeft = (view.origWidth - rect.width).coerceAtLeast(0)
        val maxTop = (view.origHeight - rect.height).coerceAtLeast(0)
        val newLeft = (rect.left + stepX).coerceIn(0, maxLeft)
        val newTop = (rect.top + stepY).coerceIn(0, maxTop)
        val newRight = (newLeft + rect.width).coerceAtMost(view.origWidth)
        val newBottom = (newTop + rect.height).coerceAtMost(view.origHeight)
        val newRect = PixelRect(newLeft, newTop, newRight, newBottom)

        if (newRect == rect) {
            return ToolRun("Already at the $rawDir edge of ${view.rootImageId}.", error = true)
        }

        val viewId = "view_${++nextViewSeq}"
        val cropped = cropper.crop(view.rootUri, newRect, viewId)
        val nextView = ZoomView(
            id = viewId,
            rootImageId = view.rootImageId,
            rootUri = view.rootUri,
            nativeRect = newRect,
            origWidth = view.origWidth,
            origHeight = view.origHeight,
            sentWidth = cropped.sentWidth,
            sentHeight = cropped.sentHeight,
        )
        views += nextView

        return ToolRun(
            text = formatViewSummary(nextView, "panned $rawDir from ${view.id}"),
            error = false,
            imageUri = cropped.uri,
            imageUris = listOf(cropped.uri),
            attachImageToModel = true,
        )
    }

    private data class ResolvedSource(
        val rootImageId: String,
        val rootUri: String,
        val nativeRect: PixelRect,
        val origWidth: Int,
        val origHeight: Int,
        val scalePct: Int,
    )

    private fun resolveSource(id: String): ResolvedSource? {
        sources.firstOrNull { it.id == id }?.let { img ->
            return ResolvedSource(
                rootImageId = img.id,
                rootUri = img.uri,
                nativeRect = PixelRect(0, 0, img.origWidth, img.origHeight),
                origWidth = img.origWidth,
                origHeight = img.origHeight,
                scalePct = scalePercent(img.sentWidth, img.sentHeight, img.origWidth, img.origHeight),
            )
        }
        views.firstOrNull { it.id == id }?.let { view ->
            return ResolvedSource(
                rootImageId = view.rootImageId,
                rootUri = view.rootUri,
                nativeRect = view.nativeRect,
                origWidth = view.origWidth,
                origHeight = view.origHeight,
                scalePct = scalePercent(view.sentWidth, view.sentHeight, view.nativeRect.width, view.nativeRect.height),
            )
        }
        return null
    }

    private fun formatViewSummary(view: ZoomView, originNote: String): String {
        val pct = scalePercent(view.sentWidth, view.sentHeight, view.nativeRect.width, view.nativeRect.height)
        val scaleNote = if (pct >= FULL_SCALE_THRESHOLD) {
            "100% native resolution"
        } else {
            "$pct% scale (still downscaled — call zoom_image on ${view.id} if any text is unclear)"
        }
        val pans = availablePanDirections(view.nativeRect, view.origWidth, view.origHeight)
        val panNote = if (pans.isNotEmpty()) {
            "; can pan: ${pans.joinToString(", ")}"
        } else {
            "; at all edges"
        }
        return "- ${view.id} ($originNote): $scaleNote$panNote."
    }

    private data class Box1000(val left: Int, val top: Int, val right: Int, val bottom: Int)
    private data class Point1000(val x: Int, val y: Int)

    private fun parsePoints(obj: JSONObject): List<JSONObject>? {
        val arr: JSONArray? = obj.optJSONArray("points")
        if (arr != null && arr.length() > 0) {
            val out = ArrayList<JSONObject>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: return null
                out += item
            }
            return out
        }
        if (obj.has("x") && obj.has("y")) {
            return listOf(obj)
        }
        return null
    }

    private fun parseCells(obj: JSONObject): List<String>? {
        val arr: JSONArray? = obj.optJSONArray("cells")
        if (arr != null && arr.length() > 0) {
            return List(arr.length()) { i -> arr.optString(i).trim() }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }
        }
        val single = obj.optString("cell").trim()
        if (single.isNotEmpty()) return listOf(single)
        return null
    }

    private fun resolveCell(grid: String, rawCell: String): Pair<Int, Int>? {
        val key = rawCell.trim().lowercase().replace('-', '_').replace(' ', '_')
        return when (grid) {
            "2x2" -> when (key) {
                "top_left", "tl" -> 0 to 0
                "top_right", "tr" -> 1 to 0
                "bottom_left", "bot_left", "bl" -> 0 to 1
                "bottom_right", "bot_right", "br" -> 1 to 1
                else -> null
            }
            "3x3" -> when (key) {
                "top_left", "tl" -> 0 to 0
                "top_center", "top_mid", "top_middle", "tc", "tm" -> 1 to 0
                "top_right", "tr" -> 2 to 0
                "mid_left", "middle_left", "center_left", "ml" -> 0 to 1
                "center", "middle", "mid", "c", "m" -> 1 to 1
                "mid_right", "middle_right", "center_right", "mr" -> 2 to 1
                "bottom_left", "bot_left", "bl" -> 0 to 2
                "bottom_center", "bot_center", "bottom_mid", "bot_mid", "bottom_middle", "bc", "bm" -> 1 to 2
                "bottom_right", "bot_right", "br" -> 2 to 2
                else -> null
            }
            "3x1" -> when (key) {
                "top", "t" -> 0 to 0
                "middle", "center", "mid", "m", "c" -> 0 to 1
                "bottom", "bot", "b" -> 0 to 2
                else -> null
            }
            "1x3" -> when (key) {
                "left", "l" -> 0 to 0
                "middle", "center", "mid", "m", "c" -> 1 to 0
                "right", "r" -> 2 to 0
                else -> null
            }
            else -> null
        }
    }

    private fun parseRegions(obj: JSONObject): List<JSONObject>? {
        val arr: JSONArray? = obj.optJSONArray("regions")
        if (arr != null && arr.length() > 0) {
            val out = ArrayList<JSONObject>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: return null
                out += item
            }
            return out
        }
        if (obj.has("left") && obj.has("top") && obj.has("right") && obj.has("bottom")) {
            return listOf(obj)
        }
        return null
    }

    private fun numberField(obj: JSONObject, key: String): Double? {
        val raw = obj.opt(key) ?: return null
        return when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.trim().toDoubleOrNull()
            else -> null
        }?.takeIf { it.isFinite() }
    }

    companion object {
        const val FULL_SCALE_THRESHOLD = 95
        const val MAX_REGIONS_PER_CALL = 4
        const val PADDING_RATIO = 0.10
        const val MIN_PADDING_1000 = 20
        const val NOOP_THRESHOLD_1000 = 920
        const val PADDED_NOOP_THRESHOLD_1000 = 900
        const val PAN_STEP_RATIO = 0.75

        fun scalePercent(sentW: Int, sentH: Int, srcW: Int, srcH: Int): Int {
            if (srcW <= 0 || srcH <= 0 || sentW <= 0 || sentH <= 0) return 100
            val ratio = minOf(sentW.toDouble() / srcW, sentH.toDouble() / srcH)
            return (ratio * 100.0).roundToInt().coerceIn(1, 100)
        }

        fun availablePanDirections(rect: PixelRect, origW: Int, origH: Int): List<String> {
            val dirs = ArrayList<String>(4)
            if (rect.top > 0) dirs += "up"
            if (rect.bottom < origH) dirs += "down"
            if (rect.left > 0) dirs += "left"
            if (rect.right < origW) dirs += "right"
            return dirs
        }
    }
}

internal class AndroidImageCropper(
    private val context: Context,
    private val maxEdge: Int,
    private val softTokenBudget: Int? = null,
    private val visionTokenBudget: org.bindx.runtime.common.frame.RgbaFrame.VisionTokenBudget? = null,
    private val cacheDir: File = File(context.cacheDir, "vision_zoom"),
) : ImageCropper {
    override fun crop(sourceUri: String, rect: PixelRect, label: String): CroppedView {
        val outFile = File(cacheDir, "${label}_${UUID.randomUUID().toString().take(8)}.jpg")
        val (cropW, cropH) = ImageFrameLoader.cropRegionToFile(
            context = context,
            uri = Uri.parse(sourceUri),
            leftPx = rect.left,
            topPx = rect.top,
            rightPx = rect.right,
            bottomPx = rect.bottom,
            outFile = outFile,
        )
        val (sentW, sentH) = when {
            visionTokenBudget != null -> RgbaFrame.fittedSizeForTokens(
                cropW,
                cropH,
                visionTokenBudget.tokenBudget,
                visionTokenBudget.patchPx,
                visionTokenBudget.minTokens,
                visionTokenBudget.maxTokens,
            )
            softTokenBudget != null -> RgbaFrame.fittedSizeForSoftTokens(cropW, cropH, softTokenBudget)
            else -> {
                val edge = if (maxEdge > 0) maxEdge else RgbaFrame.MAX_PATCH_EDGE
                RgbaFrame.fittedSize(cropW, cropH, edge, edge)
            }
        }
        android.util.Log.i(
            "SpokeChat",
            "TEST_VISION_ZOOM label=$label rect=(${rect.left},${rect.top},${rect.right},${rect.bottom}) crop=${cropW}x${cropH} sent=${sentW}x${sentH}",
        )
        return CroppedView(
            uri = Uri.fromFile(outFile).toString(),
            sentWidth = sentW,
            sentHeight = sentH,
        )
    }
}
