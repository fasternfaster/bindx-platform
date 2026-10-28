package org.bindx.chat.ui.statuschrome

/**
 * Spoke chat top-bar parking strip for resident modality icons (SPOKE-07.1).
 *
 * No black bounding pill - icons sit bare between the model picker and the
 * context speedometer. Slot outer size matches the speedometer graphic (30.dp).
 * Glyph size is constant across IDLE / GENERATING / SWAPPING; only the orbital
 * ring (GENERATING) or in-place voxel morph (lifecycle) animates around it.
 *
 * SWAPPING uses IN_PLACE morph in a single fixed cell so strip width does not
 * jump. Legend / tap-to-explain is Future only - [onSlotClick] is optional.
 */
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlin.random.Random

/** Match [ContextSpeedometerGauge] Canvas (30.dp). */
private val SlotOuterSize = 30.dp

/** Constant glyph - never shrinks on GENERATING / SWAPPING. */
private val GlyphSize = 20.dp
private val IconGap = 4.dp
private val StripHeight = 32.dp

/** Product defaults: compact grid, no debug brackets, in-place swap (no width jump). */
private val ProductKnobs =
    VoxelMorphKnobs(
        gridSize = 24,
        cycleDurationSec = 2.5f,
        chaos = 1.0f,
        trails = true,
        showBoundingBox = false,
        swapLayout = SwapLayout.IN_PLACE,
        // Orbit fits inside 30.dp slot like the speedometer arc.
        spinnerRadiusPct = 88f,
    )

@Composable
fun ModelStatusParkingStrip(
    slots: List<ResidentModalitySlot>,
    modifier: Modifier = Modifier,
    knobs: VoxelMorphKnobs = ProductKnobs,
    onSlotClick: ((ResidentModalitySlot) -> Unit)? = null,
) {
    val context = LocalContext.current
    val ordered =
        remember(slots) {
            slots
                .distinctBy { it.modality }
                .sortedBy { it.modality.ordinal }
                .take(ParkingModality.MAX_RESIDENT)
        }

    var nowMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(ordered) {
        val needsClock =
            ordered.any {
                it.status == ModelChromeStatus.GENERATING ||
                    it.status == ModelChromeStatus.COMPILING_SHADERS ||
                    it.status == ModelChromeStatus.WARMING_UP ||
                    it.status == ModelChromeStatus.LOADING_WEIGHTS ||
                    it.status == ModelChromeStatus.UNLOADING ||
                    it.status == ModelChromeStatus.SWAPPING
            }
        if (!needsClock) return@LaunchedEffect
        while (true) {
            withFrameMillis { frame -> nowMs = frame }
        }
    }

    if (ordered.isEmpty()) return

    val swapPair = remember(ordered) { findSwapPair(ordered) }

    // SWAPPING morphs in-place inside one cell (no width jump / no black pill).
    Row(
        modifier =
            modifier
                .height(StripHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(IconGap),
    ) {
        if (swapPair != null) {
            val (src, tgt) = swapPair
            SwapCorridorMorph(
                source = src,
                target = tgt,
                progress = maxOf(src.progress, tgt.progress),
                knobs = knobs,
                nowMs = nowMs,
                context = context,
                modifier = Modifier.size(SlotOuterSize),
            )
        } else {
            ordered.forEach { slot ->
                ParkingSlot(
                    slot = slot,
                    knobs = knobs,
                    nowMs = nowMs,
                    context = context,
                    onClick = onSlotClick?.let { handler -> { handler(slot) } },
                )
            }
        }
    }
}

/** SWAPPING partners for corridor morph; source = from (unload), target = to (load). */
private fun findSwapPair(
    ordered: List<ResidentModalitySlot>,
): Pair<ResidentModalitySlot, ResidentModalitySlot>? {
    val swapping = ordered.filter { it.status == ModelChromeStatus.SWAPPING }
    if (swapping.size < 2) return null
    val src = swapping.find { it.isSwapSource }
    if (src != null) {
        val partner = src.swapPartner
        val tgt = swapping.find { it.modality == partner } ?: swapping.first { it !== src }
        return src to tgt
    }
    for (a in swapping) {
        val partner = a.swapPartner ?: continue
        val b = swapping.find { it.modality == partner } ?: continue
        return a to b
    }
    return swapping[0] to swapping[1]
}

@Composable
private fun ParkingSlot(
    slot: ResidentModalitySlot,
    knobs: VoxelMorphKnobs,
    nowMs: Long,
    context: Context,
    onClick: (() -> Unit)?,
) {
    val clickMod =
        if (onClick != null) {
            Modifier.clickable(onClick = onClick)
        } else {
            Modifier
        }
    Box(
        modifier =
            Modifier
                .size(SlotOuterSize)
                .clip(RoundedCornerShape(6.dp))
                .then(clickMod),
        contentAlignment = Alignment.Center,
    ) {
        when (slot.status) {
            ModelChromeStatus.IDLE -> {
                ModalityGlyph(slot = slot, alpha = 1f)
            }

            ModelChromeStatus.GENERATING -> {
                // Ring fills the 30.dp slot; glyph stays GlyphSize (never shrinks).
                Canvas(modifier = Modifier.size(SlotOuterSize)) {
                    drawParkingGeneratingRing(knobs = knobs, nowMs = nowMs)
                }
                ModalityGlyph(slot = slot, alpha = 1f)
            }

            ModelChromeStatus.SWAPPING -> {
                // Fallback if a lone SWAPPING slot appears without its pair.
                ModalityGlyph(slot = slot, alpha = 0.55f)
            }

            else -> {
                // LOADING / UNLOADING / COMPILING / WARMING - morph without black StageBg.
                // Glyph underlay keeps perceived icon size constant while voxels animate.
                ModalityGlyph(slot = slot, alpha = 0.35f)
                SingleSlotMorph(
                    slot = slot,
                    knobs = knobs,
                    nowMs = nowMs,
                    context = context,
                )
            }
        }
    }
}

@Composable
private fun ModalityGlyph(
    slot: ResidentModalitySlot,
    alpha: Float,
) {
    Icon(
        painter = painterResource(id = slot.modality.iconRes),
        contentDescription = slot.modality.displayName,
        tint = slot.modality.tint.copy(alpha = alpha),
        modifier = Modifier.size(GlyphSize),
    )
}

@Composable
private fun SingleSlotMorph(
    slot: ResidentModalitySlot,
    knobs: VoxelMorphKnobs,
    nowMs: Long,
    context: Context,
) {
    val pixels =
        remember(slot.modality, knobs.effectiveGridSize) {
            rasterizeDrawable(context, slot.modality.iconRes, knobs.effectiveGridSize).ifEmpty {
                emptyList()
            }
        }
    val particles =
        remember(pixels, slot.status, knobs.disintegrationMode, knobs.chaos) {
            if (pixels.isEmpty()) {
                emptyList()
            } else {
                buildParticleSystem(pixels, pixels, knobs.disintegrationMode, knobs.chaos, Random(slot.modality.ordinal))
            }
        }
    val warmStartMs = remember(slot.status) { longArrayOf(0L) }
    val morphProgress =
        if (slot.status == ModelChromeStatus.WARMING_UP) {
            if (warmStartMs[0] == 0L && nowMs > 0L) warmStartMs[0] = nowMs
            val origin = warmStartMs[0]
            if (origin == 0L) {
                0f
            } else {
                ((nowMs - origin).coerceAtLeast(0L) % SPOKE_SWAP_DURATION_MS).toFloat() /
                    SPOKE_SWAP_DURATION_MS
            }
        } else {
            slot.progress
        }
    Canvas(modifier = Modifier.size(SlotOuterSize)) {
        drawVoxelMorphStage(
            status = slot.status,
            knobs = knobs,
            progress = morphProgress,
            nowMs = nowMs,
            sourcePixels = pixels,
            targetPixels = pixels,
            particles = particles,
            sourceTint = slot.modality.tint,
            targetTint = slot.modality.tint,
            activeIsSource = true,
            clearBackground = false,
            iconFillFraction = 0.67f,
        )
    }
}

@Composable
private fun SwapCorridorMorph(
    source: ResidentModalitySlot,
    target: ResidentModalitySlot,
    progress: Float,
    knobs: VoxelMorphKnobs,
    nowMs: Long,
    context: Context,
    modifier: Modifier = Modifier,
) {
    val grid = knobs.effectiveGridSize
    val srcPixels =
        remember(source.modality, grid) {
            rasterizeDrawable(context, source.modality.iconRes, grid)
        }
    val tgtPixels =
        remember(target.modality, grid) {
            rasterizeDrawable(context, target.modality.iconRes, grid)
        }
    val particles =
        remember(srcPixels, tgtPixels, knobs.disintegrationMode, knobs.chaos, source.modality, target.modality) {
            if (srcPixels.isEmpty() || tgtPixels.isEmpty()) {
                emptyList()
            } else {
                buildParticleSystem(
                    srcPixels,
                    tgtPixels,
                    knobs.disintegrationMode,
                    knobs.chaos,
                    Random(source.modality.ordinal * 31 + target.modality.ordinal),
                )
            }
        }
    Box(
        modifier = modifier.clip(RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(SlotOuterSize)) {
            drawVoxelMorphStage(
                status = ModelChromeStatus.SWAPPING,
                knobs = knobs.copy(swapLayout = SwapLayout.IN_PLACE),
                progress = progress,
                nowMs = nowMs,
                sourcePixels = srcPixels,
                targetPixels = tgtPixels,
                particles = particles,
                sourceTint = source.modality.tint,
                targetTint = target.modality.tint,
                activeIsSource = true,
                clearBackground = false,
                iconFillFraction = 0.67f,
            )
        }
    }
}
