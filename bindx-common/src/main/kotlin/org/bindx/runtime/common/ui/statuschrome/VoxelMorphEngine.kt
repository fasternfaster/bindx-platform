package org.bindx.runtime.common.ui.statuschrome

/**
 * Voxel morph engine ported from bindx-open
 * `docs/prototypes/status-chrome/pixel_morph_transition.html`.
 *
 * Rasterizes modality VectorDrawables into a voxel grid, builds a particle
 * system for LOADING / UNLOADING / SWAPPING, and draws all seven
 * [ModelChromeStatus] lifecycle states into a Compose [DrawScope].
 *
 * Prior chevron-pulse / bacon / orbiting-dots experiments in the Hub prototype
 * were superseded by this voxel morph design.
 */
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.drawable.Drawable
import androidx.annotation.DrawableRes
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

// ---------------------------------------------------------------------------
// Knob enums / defaults (names match HTML lab controls)
// ---------------------------------------------------------------------------

/** Disintegration / reconstruction ordering. HTML: column | random | all */
enum class DisintegrationMode {
    /** Inward column sweep: peel from inner edge first. */
    COLUMN,

    /** Shuffle rank delays. */
    RANDOM,

    /** Radial / center-out with random arrive. */
    ALL,
}

/** SWAPPING layout. HTML: side-by-side | in-place */
enum class SwapLayout {
    SIDE_BY_SIDE,
    IN_PLACE,
}

/** Flight voxel tint. HTML: morph | static */
enum class FlightColorMode {
    /** Lerp source tint -> target tint (or flight cyan -> base for single). */
    MORPH,

    /** Use [VoxelMorphKnobs.flightStaticColor] while flying. */
    STATIC,
}

/**
 * COMPILING_SHADERS icon box size presets. HTML previewScale:
 * default | 160 | 96 | 48 | 24 (pixel box size, not grid resolution).
 */
enum class PreviewScalePreset(val label: String, val pixelSize: Int?) {
    DEFAULT("default", null),
    S160("160", 160),
    S96("96", 96),
    S48("48", 48),
    S24("24", 24),
}

/** Laser line color presets for WARMING_UP. */
enum class LaserColorMode {
    MATCH_MODALITY,
    WHITE,
    RED,
    CUSTOM,
}

/**
 * All tunables exposed in the Compose knob panel.
 * Defaults match the HTML lab unless noted (phone prefers grid 32).
 */
data class VoxelMorphKnobs(
    /**
     * cycleDurationSec - full cycle length in seconds.
     * Range 0.8-8, HTML default 2.5.
     */
    val cycleDurationSec: Float = 2.5f,
    /**
     * chaos - flight curl / spread / jitter multiplier.
     * Range 0.1-3, HTML default 1.2.
     */
    val chaos: Float = 1.2f,
    /**
     * gridSize / voxelResolution - raster resolution.
     * Range 16-64 step 4. HTML default 48; in-app default 32 for phone perf.
     * Cap carefully at 64 (icon cells can exceed ~1000).
     */
    val gridSize: Int = 32,
    /**
     * trails / photon bloom - soft glow on flying voxels (Compose approximates
     * HTML persistence trails with bloom quads; no retained framebuffer).
     * Default true.
     */
    val trails: Boolean = true,
    /** disintegrationMode - COLUMN / RANDOM / ALL. Default COLUMN. */
    val disintegrationMode: DisintegrationMode = DisintegrationMode.COLUMN,
    /** swapLayout - SIDE_BY_SIDE / IN_PLACE. Default SIDE_BY_SIDE. */
    val swapLayout: SwapLayout = SwapLayout.SIDE_BY_SIDE,
    /** flightColorMode - MORPH / STATIC. Default MORPH. */
    val flightColorMode: FlightColorMode = FlightColorMode.MORPH,
    /** static tint when [flightColorMode] is STATIC. HTML default #22D3EE. */
    val flightStaticColor: Color = Color(0xFF22D3EE),
    /** showBoundingBox - debug cyber brackets around icon boxes. Default false. */
    val showBoundingBox: Boolean = false,
    /**
     * spinnerRadiusPct - GENERATING orbital radius as % of half icon size.
     * Range 80-180, default 115.
     */
    val spinnerRadiusPct: Float = 115f,
    /**
     * spinnerTailDeg - GENERATING stream arc length in degrees.
     * Range 45-340, default 220.
     */
    val spinnerTailDeg: Float = 220f,
    /**
     * spinnerStrokeWidth - GENERATING radial chaos / thickness (px-ish).
     * Range 4-36, default 14.
     */
    val spinnerStrokeWidth: Float = 14f,
    /**
     * spinnerDir - GENERATING orbit direction. +1 CW-ish, -1 reverse. Default +1.
     */
    val spinnerDir: Int = 1,
    /** laserColorMode - WARMING_UP beam color source. Default WHITE. */
    val laserColorMode: LaserColorMode = LaserColorMode.WHITE,
    /** Custom laser color when [laserColorMode] is CUSTOM. */
    val laserCustomColor: Color = Color.White,
    /**
     * previewScale - COMPILING_SHADERS icon box size preset.
     * Default DEFAULT (0.65 * minDim, capped).
     */
    val previewScale: PreviewScalePreset = PreviewScalePreset.DEFAULT,
    /**
     * forceLowRes20 - force gridSize=20 (HTML "FORCE 20x20 LOW-RES").
     * Default false.
     */
    val forceLowRes20: Boolean = false,
) {
    /** Effective raster resolution after force-low-res override. */
    val effectiveGridSize: Int
        get() = if (forceLowRes20) 20 else gridSize.coerceIn(16, 64)
}

data class VoxelPixel(
    val gx: Int,
    val gy: Int,
    val nx: Float,
    val ny: Float,
    val alpha: Float = 1f,
)

data class MorphParticle(
    val id: Int,
    val srcNx: Float,
    val srcNy: Float,
    val tgtNx: Float,
    val tgtNy: Float,
    val departDelay: Float,
    val arriveDelay: Float,
    val chaosVx: Float,
    val chaosVy: Float,
    val arcHeight: Float,
    val curlFreq: Float,
    val curlPhase: Float,
)

data class IconBox(val x: Float, val y: Float, val size: Float)

private val StageBg = Color(0xFF020408)
private val CompileCoreAmber = Color(0xFFF59E0B)
private val GeneratingEmerald = Color(0xFF10B981)
private val FlickerPalette =
    listOf(
        Color.White,
        Color(0xFF38BDF8),
        Color(0xFFF59E0B),
        Color(0xFFEC4899),
        Color(0xFFA855F7),
    )
private val FlightCyan = Color(0xFF22D3EE)

fun easeInOutCubic(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return if (x < 0.5f) {
        4f * x * x * x
    } else {
        1f - (-2f * x + 2f).let { it * it * it } / 2f
    }
}

fun lerpColor(a: Color, b: Color, t: Float): Color {
    val u = t.coerceIn(0f, 1f)
    return Color(
        red = a.red + (b.red - a.red) * u,
        green = a.green + (b.green - a.green) * u,
        blue = a.blue + (b.blue - a.blue) * u,
        alpha = a.alpha + (b.alpha - a.alpha) * u,
    )
}

/**
 * Rasterize a VectorDrawable (or any Drawable) into occupied voxel cells.
 * Mirrors HTML rasterizePath: draw at [resolution]x[resolution], alpha > 75.
 */
fun rasterizeDrawable(
    context: Context,
    @DrawableRes resId: Int,
    resolution: Int,
    alphaThreshold: Int = 75,
): List<VoxelPixel> {
    val drawable: Drawable =
        ContextCompat.getDrawable(context, resId)?.mutate()
            ?: return emptyList()
    val size = resolution.coerceAtLeast(8)
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    // White fill so alpha sampling is stable regardless of original tint.
    drawable.setTint(android.graphics.Color.WHITE)
    drawable.setBounds(0, 0, size, size)
    drawable.draw(canvas)
    val buf = IntArray(size * size)
    bitmap.getPixels(buf, 0, size, 0, 0, size, size)
    bitmap.recycle()
    val out = ArrayList<VoxelPixel>(buf.size / 4)
    for (y in 0 until size) {
        for (x in 0 until size) {
            val c = buf[y * size + x]
            val a = (c ushr 24) and 0xFF
            if (a > alphaThreshold) {
                out +=
                    VoxelPixel(
                        gx = x,
                        gy = y,
                        nx = (x + 0.5f) / size,
                        ny = (y + 0.5f) / size,
                        alpha = a / 255f,
                    )
            }
        }
    }
    return out
}

/**
 * Fallback path-string rasterizer (HTML Path2D). Used only if drawable
 * sampling returns empty. Supports a tiny subset of SVG path commands
 * used by Material / Carbon 24x24 icons (M L H V C Z with commas/spaces).
 */
fun rasterizePathFallback(
    pathData: String,
    resolution: Int,
    alphaThreshold: Int = 75,
): List<VoxelPixel> {
    val size = resolution.coerceAtLeast(8)
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    val paint =
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.FILL
            color = android.graphics.Color.WHITE
        }
    val path = android.graphics.Path()
    parseSimpleSvgPath(pathData, path)
    val scale = size / 24f
    canvas.scale(scale, scale)
    canvas.drawPath(path, paint)
    val buf = IntArray(size * size)
    bitmap.getPixels(buf, 0, size, 0, 0, size, size)
    bitmap.recycle()
    val out = ArrayList<VoxelPixel>()
    for (y in 0 until size) {
        for (x in 0 until size) {
            val a = (buf[y * size + x] ushr 24) and 0xFF
            if (a > alphaThreshold) {
                out +=
                    VoxelPixel(
                        gx = x,
                        gy = y,
                        nx = (x + 0.5f) / size,
                        ny = (y + 0.5f) / size,
                        alpha = a / 255f,
                    )
            }
        }
    }
    return out
}

/** Minimal SVG path parser for M/L/H/V/C/Z (absolute + relative). */
private fun parseSimpleSvgPath(data: String, path: android.graphics.Path) {
    val tokens = Regex("([MmLlHhVvCcZz])|([-+]?\\d*\\.?\\d+(?:[eE][-+]?\\d+)?)").findAll(data).map { it.value }.toList()
    var i = 0
    var cx = 0f
    var cy = 0f
    var cmd = 'M'
    fun nextNum(): Float {
        val v = tokens[i].toFloat()
        i++
        return v
    }
    while (i < tokens.size) {
        val t = tokens[i]
        if (t.length == 1 && t[0].isLetter()) {
            cmd = t[0]
            i++
            if (cmd == 'Z' || cmd == 'z') {
                path.close()
                continue
            }
        }
        when (cmd) {
            'M' -> {
                cx = nextNum()
                cy = nextNum()
                path.moveTo(cx, cy)
                cmd = 'L'
            }

            'm' -> {
                cx += nextNum()
                cy += nextNum()
                path.moveTo(cx, cy)
                cmd = 'l'
            }

            'L' -> {
                cx = nextNum()
                cy = nextNum()
                path.lineTo(cx, cy)
            }

            'l' -> {
                cx += nextNum()
                cy += nextNum()
                path.lineTo(cx, cy)
            }

            'H' -> {
                cx = nextNum()
                path.lineTo(cx, cy)
            }

            'h' -> {
                cx += nextNum()
                path.lineTo(cx, cy)
            }

            'V' -> {
                cy = nextNum()
                path.lineTo(cx, cy)
            }

            'v' -> {
                cy += nextNum()
                path.lineTo(cx, cy)
            }

            'C' -> {
                val x1 = nextNum()
                val y1 = nextNum()
                val x2 = nextNum()
                val y2 = nextNum()
                cx = nextNum()
                cy = nextNum()
                path.cubicTo(x1, y1, x2, y2, cx, cy)
            }

            'c' -> {
                val x1 = cx + nextNum()
                val y1 = cy + nextNum()
                val x2 = cx + nextNum()
                val y2 = cy + nextNum()
                cx += nextNum()
                cy += nextNum()
                path.cubicTo(x1, y1, x2, y2, cx, cy)
            }

            else -> i++ // skip unknown
        }
    }
}

fun buildParticleSystem(
    sourcePixels: List<VoxelPixel>,
    targetPixels: List<VoxelPixel>,
    mode: DisintegrationMode,
    chaos: Float,
    rng: Random = Random.Default,
): List<MorphParticle> {
    if (sourcePixels.isEmpty() || targetPixels.isEmpty()) return emptyList()
    val count = max(sourcePixels.size, targetPixels.size)
    val randomOrderSrc = sourcePixels.indices.toMutableList().also { it.shuffle(rng) }
    val randomOrderTgt = targetPixels.indices.toMutableList().also { it.shuffle(rng) }
    val particles = ArrayList<MorphParticle>(count)
    for (i in 0 until count) {
        val src = sourcePixels[i % sourcePixels.size]
        val tgt = targetPixels[i % targetPixels.size]
        var departDelay: Float
        var arriveDelay: Float
        when (mode) {
            DisintegrationMode.COLUMN -> {
                // Inner edge first: src peels from right (high nx), tgt fills from left (low nx).
                val srcInnerProximity = src.nx
                departDelay = (1f - srcInnerProximity) * 0.55f + rng.nextFloat() * 0.08f
                val tgtInnerProximity = 1f - tgt.nx
                arriveDelay = (1f - tgtInnerProximity) * 0.55f + rng.nextFloat() * 0.08f
            }

            DisintegrationMode.RANDOM -> {
                val srcRank = randomOrderSrc[i % randomOrderSrc.size].toFloat() / sourcePixels.size
                val tgtRank = randomOrderTgt[i % randomOrderTgt.size].toFloat() / targetPixels.size
                departDelay = srcRank * 0.65f
                arriveDelay = (1f - tgtRank) * 0.65f
            }

            DisintegrationMode.ALL -> {
                val centerDist = hypot((src.nx - 0.5f).toDouble(), (src.ny - 0.5f).toDouble()).toFloat()
                departDelay = centerDist * 0.4f + rng.nextFloat() * 0.25f
                arriveDelay = rng.nextFloat() * 0.45f
            }
        }
        departDelay = departDelay.coerceIn(0f, 0.68f)
        arriveDelay = arriveDelay.coerceIn(0f, 0.68f)
        val seedAngle = (i * 137.5 * PI / 180.0)
        val spreadRadius = (0.3f + rng.nextFloat() * 0.7f) * 130f * chaos
        val arcDirection = (if (i % 2 == 0) 1f else -1f) * (0.4f + rng.nextFloat() * 0.6f)
        particles +=
            MorphParticle(
                id = i,
                srcNx = src.nx,
                srcNy = src.ny,
                tgtNx = tgt.nx,
                tgtNy = tgt.ny,
                departDelay = departDelay,
                arriveDelay = arriveDelay,
                chaosVx = (cos(seedAngle) * spreadRadius * 0.7).toFloat(),
                chaosVy = ((sin(seedAngle) - 0.3) * spreadRadius * 1.2).toFloat(),
                arcHeight = arcDirection * (40f + rng.nextFloat() * 80f) * chaos,
                curlFreq = 2f + rng.nextFloat() * 3f,
                curlPhase = rng.nextFloat() * (PI * 2).toFloat(),
            )
    }
    return particles
}

fun resolveLaserColor(knobs: VoxelMorphKnobs, modalityTint: Color): Color = when (knobs.laserColorMode) {
    LaserColorMode.MATCH_MODALITY -> modalityTint
    LaserColorMode.WHITE -> Color.White
    LaserColorMode.RED -> Color(0xFFFF1744)
    LaserColorMode.CUSTOM -> knobs.laserCustomColor
}

/**
 * Draw the full voxel stage for [status] into this [DrawScope].
 *
 * @param progress scrubber 0-1 (lifecycle animation)
 * @param nowMs monotonic millis for time-based effects (flicker, spinner)
 * @param activeIsSource when true, single-model states use source pixels/tint
 */
fun DrawScope.drawVoxelMorphStage(
    status: ModelChromeStatus,
    knobs: VoxelMorphKnobs,
    progress: Float,
    nowMs: Long,
    sourcePixels: List<VoxelPixel>,
    targetPixels: List<VoxelPixel>,
    particles: List<MorphParticle>,
    sourceTint: Color,
    targetTint: Color,
    activeIsSource: Boolean = true,
    /** When false, skip StageBg fill (Spoke parking strip has no black pill). */
    clearBackground: Boolean = true,
    /** Icon box as fraction of min(canvas w,h). Parking uses ~0.67 so glyph matches idle Icon. */
    iconFillFraction: Float = 0.65f,
) {
    val w = size.width
    val h = size.height
    // Full clear each frame (trails approximated via bloom on voxels).
    if (clearBackground) {
        drawRect(StageBg)
    }

    val grid = knobs.effectiveGridSize
    val minDim = min(w, h)
    var iconSize = min(minDim * iconFillFraction, 250f)
    knobs.previewScale.pixelSize?.let { custom ->
        iconSize = min(custom.toFloat(), minDim * 0.9f)
    }
    val cx = w / 2f
    val cy = h / 2f
    val singleBox = IconBox(cx - iconSize / 2f, cy - iconSize / 2f, iconSize)

    val spacing = min(w * 0.46f, 440f)
    val sideSize = min(iconSize * 0.85f, w * 0.36f)
    val (srcBox, tgtBox) =
        if (knobs.swapLayout == SwapLayout.IN_PLACE && status == ModelChromeStatus.SWAPPING) {
            singleBox to singleBox
        } else {
            IconBox(cx - spacing / 2f - sideSize / 2f, cy - sideSize / 2f, sideSize) to
                IconBox(cx + spacing / 2f - sideSize / 2f, cy - sideSize / 2f, sideSize)
        }

    if (knobs.showBoundingBox) {
        drawCyberBrackets(status, singleBox, srcBox, tgtBox)
    }

    val activePixels = if (activeIsSource) sourcePixels else targetPixels
    val baseColor = if (activeIsSource) sourceTint else targetTint
    val t = progress.coerceIn(0f, 1f)
    val pixelSize = max((singleBox.size / grid) * 0.94f, 1.2f)

    when (status) {
        ModelChromeStatus.IDLE -> drawIdle(activePixels, singleBox, pixelSize, baseColor)

        ModelChromeStatus.LOADING_WEIGHTS ->
            drawLoading(
                knobs,
                particles,
                singleBox,
                spacing,
                t,
                grid,
                activeIsSource,
                baseColor,
            )

        ModelChromeStatus.COMPILING_SHADERS ->
            drawCompiling(activePixels, singleBox, pixelSize, baseColor, knobs.chaos, nowMs)

        ModelChromeStatus.WARMING_UP ->
            drawWarming(
                activePixels,
                singleBox,
                pixelSize,
                baseColor,
                t,
                resolveLaserColor(knobs, baseColor),
                knobs.trails,
            )

        ModelChromeStatus.GENERATING ->
            drawGenerating(activePixels, singleBox, pixelSize, baseColor, knobs, nowMs)

        ModelChromeStatus.UNLOADING ->
            drawUnloading(
                knobs,
                particles,
                singleBox,
                spacing,
                t,
                grid,
                activeIsSource,
                baseColor,
            )

        ModelChromeStatus.SWAPPING ->
            drawSwapping(knobs, particles, srcBox, tgtBox, t, grid, sourceTint, targetTint)
    }
}

private fun DrawScope.drawIdle(
    pixels: List<VoxelPixel>,
    box: IconBox,
    pixelSize: Float,
    color: Color,
) {
    for (p in pixels) {
        val x = box.x + p.nx * box.size
        val y = box.y + p.ny * box.size
        drawVoxelRect(x, y, pixelSize, color, bloom = false)
    }
}

private fun DrawScope.drawLoading(
    knobs: VoxelMorphKnobs,
    particles: List<MorphParticle>,
    singleBox: IconBox,
    spacing: Float,
    t: Float,
    grid: Int,
    activeIsSource: Boolean,
    baseColor: Color,
) {
    val virtualSrc = IconBox(singleBox.x - spacing, singleBox.y, singleBox.size)
    val pSize = (singleBox.size / grid) * 0.94f
    clipRect(singleBox.x, singleBox.y, singleBox.x + singleBox.size, singleBox.y + singleBox.size) {
        for (p in particles) {
            val tStart = p.departDelay * 0.5f
            val tEnd = 1f - (p.arriveDelay * 0.5f)
            val localT =
                when {
                    t <= tStart -> 0f
                    t >= tEnd -> 1f
                    else -> (t - tStart) / (tEnd - tStart)
                }
            if (localT == 0f) continue
            val tgtNx = if (activeIsSource) p.srcNx else p.tgtNx
            val tgtNy = if (activeIsSource) p.srcNy else p.tgtNy
            val startX = virtualSrc.x + tgtNx * virtualSrc.size
            val startY = virtualSrc.y + tgtNy * virtualSrc.size
            val endX = singleBox.x + tgtNx * singleBox.size
            val endY = singleBox.y + tgtNy * singleBox.size
            val (curX, curY, flight) = flightPos(p, localT, startX, startY, endX, endY, knobs.chaos)
            renderSingleVoxel(curX, curY, pSize, flight, baseColor, knobs)
        }
    }
}

private fun DrawScope.drawUnloading(
    knobs: VoxelMorphKnobs,
    particles: List<MorphParticle>,
    singleBox: IconBox,
    spacing: Float,
    t: Float,
    grid: Int,
    activeIsSource: Boolean,
    baseColor: Color,
) {
    val virtualTgt = IconBox(singleBox.x + spacing, singleBox.y, singleBox.size)
    val pSize = (singleBox.size / grid) * 0.94f
    clipRect(singleBox.x, singleBox.y, singleBox.x + singleBox.size, singleBox.y + singleBox.size) {
        for (p in particles) {
            val tStart = p.departDelay * 0.5f
            val tEnd = 1f - (p.arriveDelay * 0.5f)
            val localT =
                when {
                    t <= tStart -> 0f
                    t >= tEnd -> 1f
                    else -> (t - tStart) / (tEnd - tStart)
                }
            if (localT == 1f) continue
            val srcNx = if (activeIsSource) p.srcNx else p.tgtNx
            val srcNy = if (activeIsSource) p.srcNy else p.tgtNy
            val startX = singleBox.x + srcNx * singleBox.size
            val startY = singleBox.y + srcNy * singleBox.size
            val endX = virtualTgt.x + srcNx * virtualTgt.size
            val endY = virtualTgt.y + srcNy * virtualTgt.size
            val (curX, curY, flight) = flightPos(p, localT, startX, startY, endX, endY, knobs.chaos)
            renderSingleVoxel(curX, curY, pSize, flight, baseColor, knobs)
        }
    }
}

private fun DrawScope.drawSwapping(
    knobs: VoxelMorphKnobs,
    particles: List<MorphParticle>,
    srcBox: IconBox,
    tgtBox: IconBox,
    t: Float,
    grid: Int,
    sourceTint: Color,
    targetTint: Color,
) {
    val pSize = (srcBox.size / grid) * 0.94f
    for (p in particles) {
        val tStart = p.departDelay * 0.5f
        val tEnd = 1f - (p.arriveDelay * 0.5f)
        val localT =
            when {
                t <= tStart -> 0f
                t >= tEnd -> 1f
                else -> (t - tStart) / (tEnd - tStart)
            }
        val startX = srcBox.x + p.srcNx * srcBox.size
        val startY = srcBox.y + p.srcNy * srcBox.size
        val endX = tgtBox.x + p.tgtNx * tgtBox.size
        val endY = tgtBox.y + p.tgtNy * tgtBox.size
        val (curX, curY, flight) = flightPos(p, localT, startX, startY, endX, endY, knobs.chaos)
        renderSwapVoxel(curX, curY, pSize, flight, sourceTint, targetTint, knobs)
    }
}

private fun DrawScope.drawCompiling(
    pixels: List<VoxelPixel>,
    box: IconBox,
    pixelSize: Float,
    baseColor: Color,
    chaos: Float,
    nowMs: Long,
) {
    val now = nowMs.toFloat()
    val coreRadius = (sin((now * 0.008f).toDouble()) * 0.2 + 0.35).toFloat() * box.size * 0.7f
    val center = Offset(box.x + box.size / 2f, box.y + box.size / 2f)
    // Amber radial core (layered translucent circles approximate HTML gradient).
    drawCircle(CompileCoreAmber.copy(alpha = 0.08f), radius = max(coreRadius, 6f), center = center)
    drawCircle(CompileCoreAmber.copy(alpha = 0.18f), radius = max(coreRadius * 0.45f, 4f), center = center)
    drawCircle(Color.White.copy(alpha = 0.35f), radius = max(coreRadius * 0.12f, 2f), center = center)

    for ((i, p) in pixels.withIndex()) {
        val x = box.x + p.nx * box.size
        val y = box.y + p.ny * box.size
        val isFlicker = sin((now * 0.03f + i * 2.3f).toDouble()) > 0.3
        // Deterministic jitter from index+time (avoid Random in draw).
        val jx = (sin((now * 0.017f + i * 0.71f).toDouble()) * 0.75 * 1.5 * chaos).toFloat()
        val jy = (cos((now * 0.019f + i * 0.53f).toDouble()) * 0.75 * 1.5 * chaos).toFloat()
        val color = if (isFlicker) FlickerPalette[i % FlickerPalette.size] else baseColor
        drawVoxelRect(x + jx, y + jy, pixelSize, color, bloom = false)
    }
}

private fun DrawScope.drawWarming(
    pixels: List<VoxelPixel>,
    box: IconBox,
    pixelSize: Float,
    baseColor: Color,
    t: Float,
    laser: Color,
    trails: Boolean,
) {
    val sweepX = box.x + t * box.size
    val strokeW = max(2f, box.size * 0.012f)
    if (trails) {
        drawLine(
            laser.copy(alpha = 0.35f),
            Offset(sweepX, box.y - 8f),
            Offset(sweepX, box.y + box.size + 8f),
            strokeWidth = strokeW * 3f,
        )
    }
    drawLine(
        laser,
        Offset(sweepX, box.y - 4f),
        Offset(sweepX, box.y + box.size + 4f),
        strokeWidth = strokeW,
    )
    for (p in pixels) {
        val x = box.x + p.nx * box.size
        val y = box.y + p.ny * box.size
        val dist = kotlin.math.abs(x - sweepX)
        val passed = x <= sweepX
        when {
            dist < 14f -> {
                val heat = 1f - dist / 14f
                val c = lerpColor(baseColor, laser, heat)
                val pW = pixelSize * (1f + heat * 0.3f)
                if (trails) {
                    drawVoxelRect(x, y, pW * 1.6f, c.copy(alpha = 0.25f * heat), bloom = false)
                }
                drawVoxelRect(x, y, pW, c, bloom = false)
            }

            passed -> drawVoxelRect(x, y, pixelSize, baseColor, bloom = false)

            else -> drawVoxelRect(x, y, pixelSize, baseColor.copy(alpha = 0.28f), bloom = false)
        }
    }
}

/**
 * Orbital GENERATING ring only — no StageBg, no icon redraw.
 * Used by Spoke parking so the Material glyph stays fixed-size while the ring
 * can fill the slot (matched to context speedometer ~30.dp).
 */
fun DrawScope.drawParkingGeneratingRing(
    knobs: VoxelMorphKnobs,
    nowMs: Long,
) {
    val minDim = min(size.width, size.height)
    val centerX = size.width / 2f
    val centerY = size.height / 2f
    // Cap so the orbit fits inside the slot (speedometer-sized graphic).
    val radiusPct = knobs.spinnerRadiusPct.coerceIn(70f, 95f)
    val baseRadius = (minDim / 2f) * (radiusPct / 100f)
    val tailRad = (knobs.spinnerTailDeg * PI / 180.0).toFloat()
    val angularSpeed = ((nowMs.toFloat() * 0.0035f * knobs.spinnerDir) % (PI * 2).toFloat())
    val pixelSize = max(minDim / 24f, 1.2f)
    val num = max(30, floor(baseRadius * 0.7f).toInt())
    val now = nowMs.toFloat()
    for (j in 0 until num) {
        val frac = j / (num - 1).toFloat()
        val angle = angularSpeed - frac * tailRad * knobs.spinnerDir
        val chaosRadial =
            (sin((now * 0.01f + j * 1.5f).toDouble()) * knobs.spinnerStrokeWidth * 0.5 * knobs.chaos * 0.8).toFloat()
        val chaosAng =
            (cos((now * 0.015f + j * 2.1f).toDouble()) * 0.05 * knobs.chaos).toFloat()
        val r = baseRadius + chaosRadial * 0.35f
        val finalAngle = angle + chaosAng
        val px = centerX + cos(finalAngle.toDouble()).toFloat() * r
        val py = centerY + sin(finalAngle.toDouble()).toFloat() * r
        val intensity = 1f - frac
        val voxelScale = pixelSize * (0.8f + intensity * 0.5f)
        val color =
            if (intensity > 0.85f) {
                Color.White
            } else {
                GeneratingEmerald.copy(alpha = max(0.08f, intensity * 0.9f))
            }
        if (knobs.trails && intensity > 0.85f) {
            drawVoxelRect(px, py, voxelScale * 2.2f, GeneratingEmerald.copy(alpha = 0.2f), bloom = false)
        }
        drawVoxelRect(px, py, voxelScale, color, bloom = false)
    }
}

private fun DrawScope.drawGenerating(
    pixels: List<VoxelPixel>,
    box: IconBox,
    pixelSize: Float,
    baseColor: Color,
    knobs: VoxelMorphKnobs,
    nowMs: Long,
) {
    for (p in pixels) {
        val x = box.x + p.nx * box.size
        val y = box.y + p.ny * box.size
        drawVoxelRect(x, y, pixelSize, baseColor, bloom = false)
    }
    val now = nowMs.toFloat()
    val centerX = box.x + box.size / 2f
    val centerY = box.y + box.size / 2f
    val baseRadius = (box.size / 2f) * (knobs.spinnerRadiusPct / 100f)
    val tailRad = (knobs.spinnerTailDeg * PI / 180.0).toFloat()
    val angularSpeed = ((now * 0.0035f * knobs.spinnerDir) % (PI * 2).toFloat())
    val num = max(30, floor(baseRadius * 0.7f).toInt())
    for (j in 0 until num) {
        val frac = j / (num - 1).toFloat()
        val angle = angularSpeed - frac * tailRad * knobs.spinnerDir
        val chaosRadial =
            (sin((now * 0.01f + j * 1.5f).toDouble()) * knobs.spinnerStrokeWidth * 0.5 * knobs.chaos * 0.8).toFloat()
        val chaosAng =
            (cos((now * 0.015f + j * 2.1f).toDouble()) * 0.05 * knobs.chaos).toFloat()
        val r = baseRadius + chaosRadial
        val finalAngle = angle + chaosAng
        val px = centerX + cos(finalAngle.toDouble()).toFloat() * r
        val py = centerY + sin(finalAngle.toDouble()).toFloat() * r
        val intensity = 1f - frac
        val voxelScale = pixelSize * (0.8f + intensity * 0.5f)
        val color =
            if (intensity > 0.85f) {
                Color.White
            } else {
                GeneratingEmerald.copy(alpha = max(0.08f, intensity * 0.9f))
            }
        if (knobs.trails && intensity > 0.85f) {
            drawVoxelRect(px, py, voxelScale * 2.2f, GeneratingEmerald.copy(alpha = 0.2f), bloom = false)
        }
        drawVoxelRect(px, py, voxelScale, color, bloom = false)
    }
}

private fun flightPos(
    p: MorphParticle,
    localT: Float,
    startX: Float,
    startY: Float,
    endX: Float,
    endY: Float,
    chaos: Float,
): Triple<Float, Float, Float> {
    if (localT <= 0f) return Triple(startX, startY, 0f)
    if (localT >= 1f) return Triple(endX, endY, 1f)
    val eased = easeInOutCubic(localT)
    val baseX = startX + (endX - startX) * eased
    val baseY = startY + (endY - startY) * eased
    val arc = sin(localT * PI).toFloat()
    val curl = sin(localT * p.curlFreq + p.curlPhase) * 14f * chaos
    val curX = baseX + (p.chaosVx * arc * 0.5f)
    val curY = baseY + (p.arcHeight * arc) + (p.chaosVy * arc * 0.5f) + curl
    return Triple(curX, curY, localT)
}

private fun DrawScope.renderSingleVoxel(
    x: Float,
    y: Float,
    size: Float,
    flightStatus: Float,
    baseColor: Color,
    knobs: VoxelMorphKnobs,
) {
    val pSize = max(size.roundToInt().toFloat(), 1f)
    if (flightStatus == 0f || flightStatus == 1f) {
        if (knobs.trails) {
            drawVoxelRect(x, y, pSize * 1.8f, baseColor.copy(alpha = 0.18f), bloom = false)
        }
        drawVoxelRect(x, y, pSize, baseColor, bloom = false)
        if (pSize >= 4f) {
            drawVoxelRect(x, y, pSize - 2f, Color.White.copy(alpha = 0.45f), bloom = false)
        }
    } else {
        val arcIntensity = sin(flightStatus * PI).toFloat()
        val voxelColor =
            if (knobs.flightColorMode == FlightColorMode.MORPH) {
                lerpColor(FlightCyan, baseColor, flightStatus)
            } else {
                knobs.flightStaticColor
            }
        val flightScale = 1f + arcIntensity * 0.3f
        val curW = max((pSize * flightScale).roundToInt().toFloat(), 2f)
        if (knobs.trails) {
            drawVoxelRect(x, y, curW * 2f, voxelColor.copy(alpha = 0.2f * arcIntensity + 0.05f), bloom = false)
        }
        drawVoxelRect(x, y, curW, voxelColor, bloom = false)
    }
}

private fun DrawScope.renderSwapVoxel(
    x: Float,
    y: Float,
    size: Float,
    flightStatus: Float,
    src: Color,
    tgt: Color,
    knobs: VoxelMorphKnobs,
) {
    val pSize = max(size.roundToInt().toFloat(), 1f)
    when {
        flightStatus == 0f -> {
            if (knobs.trails) drawVoxelRect(x, y, pSize * 1.8f, src.copy(alpha = 0.18f), bloom = false)
            drawVoxelRect(x, y, pSize, src, bloom = false)
            if (pSize >= 4f) drawVoxelRect(x, y, pSize - 2f, Color.White.copy(alpha = 0.45f), bloom = false)
        }

        flightStatus == 1f -> {
            if (knobs.trails) drawVoxelRect(x, y, pSize * 1.8f, tgt.copy(alpha = 0.18f), bloom = false)
            drawVoxelRect(x, y, pSize, tgt, bloom = false)
            if (pSize >= 4f) drawVoxelRect(x, y, pSize - 2f, Color.White.copy(alpha = 0.45f), bloom = false)
        }

        else -> {
            val arcIntensity = sin(flightStatus * PI).toFloat()
            val voxelColor =
                if (knobs.flightColorMode == FlightColorMode.MORPH) {
                    lerpColor(src, tgt, flightStatus)
                } else {
                    knobs.flightStaticColor
                }
            val flightScale = 1f + arcIntensity * 0.3f
            val curW = max((pSize * flightScale).roundToInt().toFloat(), 2f)
            if (knobs.trails) {
                drawVoxelRect(x, y, curW * 2f, voxelColor.copy(alpha = 0.2f * arcIntensity + 0.05f), bloom = false)
            }
            drawVoxelRect(x, y, curW, voxelColor, bloom = false)
        }
    }
}

private fun DrawScope.drawVoxelRect(
    cx: Float,
    cy: Float,
    size: Float,
    color: Color,
    bloom: Boolean,
) {
    val s = max(size, 1f)
    val left = (cx - s / 2f).roundToInt().toFloat()
    val top = (cy - s / 2f).roundToInt().toFloat()
    if (bloom) {
        drawRect(color.copy(alpha = color.alpha * 0.25f), Offset(left - 1f, top - 1f), Size(s + 2f, s + 2f))
    }
    drawRect(color, Offset(left, top), Size(s, s))
}

private fun DrawScope.drawCyberBrackets(
    status: ModelChromeStatus,
    single: IconBox,
    src: IconBox,
    tgt: IconBox,
) {
    val accent = Color(0xFF38BDF8).copy(alpha = 0.35f)
    fun box(b: IconBox) {
        drawRect(
            color = accent,
            topLeft = Offset(b.x - 6f, b.y - 6f),
            size = Size(b.size + 12f, b.size + 12f),
            style = Stroke(width = 1f),
        )
    }
    if (status == ModelChromeStatus.SWAPPING) {
        box(src)
        if (src.x != tgt.x || src.size != tgt.size) box(tgt)
    } else {
        box(single)
    }
}
