package org.bindx.chat.ui.statuschrome

/**
 * Spoke chat top-bar parking strip for resident modality icons (ENG-02.8).
 *
 * Single combined pill holding 1-N icons. Container width is fixed for the
 * current slot count (does not grow/shrink when voxel morph runs). Morph
 * animates inside fixed icon cells so the model-name dropdown keeps room.
 *
 * SWAPPING (client-side modality flip): both from+to slots are present; the
 * VoxelMorphEngine SIDE_BY_SIDE corridor runs in one fixed-width canvas that
 * replaces the two icon cells (no Compose corridor grow / layout blow).
 *
 * Legend / tap-to-explain is Future only - [onSlotClick] is an optional hook.
 */
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlin.random.Random

private val StripBg = Color(0xFF020408)
private val StripHeight = 32.dp
private val IconCellSize = 24.dp
private val IconGap = 4.dp
private val StripPadH = 6.dp
private val StripPadV = 4.dp

/** Product defaults: compact grid, no debug brackets. */
private val ProductKnobs =
    VoxelMorphKnobs(
        gridSize = 24,
        cycleDurationSec = 2.5f,
        chaos = 1.0f,
        trails = true,
        showBoundingBox = false,
        swapLayout = SwapLayout.SIDE_BY_SIDE,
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

    // Fixed width for current resident count — morph must not resize chrome.
    val displayCount = if (swapPair != null) 2 else ordered.size
    val gapCount = (displayCount - 1).coerceAtLeast(0)
    val stripWidth =
        StripPadH * 2 + IconCellSize * displayCount + IconGap * gapCount

    Surface(
        modifier =
            modifier
                .height(StripHeight)
                .width(stripWidth),
        color = StripBg,
        shape = RoundedCornerShape(10.dp),
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = StripPadH, vertical = StripPadV),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(IconGap),
        ) {
            if (swapPair != null) {
                val (src, tgt) = swapPair
                // Fixed two-cell span: slide-apart lives inside VoxelMorphEngine canvas.
                SwapCorridorMorph(
                    source = src,
                    target = tgt,
                    progress = maxOf(src.progress, tgt.progress),
                    knobs = knobs,
                    nowMs = nowMs,
                    context = context,
                    modifier =
                        Modifier
                            .width(IconCellSize * 2 + IconGap)
                            .height(IconCellSize),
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
                .size(IconCellSize)
                .clip(RoundedCornerShape(6.dp))
                .then(clickMod),
        contentAlignment = Alignment.Center,
    ) {
        when (slot.status) {
            ModelChromeStatus.IDLE -> {
                Icon(
                    painter = painterResource(id = slot.modality.iconRes),
                    contentDescription = slot.modality.displayName,
                    tint = slot.modality.tint,
                    modifier = Modifier.size(18.dp),
                )
            }
            ModelChromeStatus.SWAPPING -> {
                Icon(
                    painter = painterResource(id = slot.modality.iconRes),
                    contentDescription = slot.modality.displayName,
                    tint = slot.modality.tint.copy(alpha = 0.55f),
                    modifier = Modifier.size(16.dp),
                )
            }
            else -> {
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
    Canvas(modifier = Modifier.fillMaxSize()) {
        drawVoxelMorphStage(
            status = slot.status,
            knobs = knobs,
            progress = slot.progress,
            nowMs = nowMs,
            sourcePixels = pixels,
            targetPixels = pixels,
            particles = particles,
            sourceTint = slot.modality.tint,
            targetTint = slot.modality.tint,
            activeIsSource = true,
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
    Canvas(
        modifier =
            modifier
                .clip(RoundedCornerShape(6.dp)),
    ) {
        drawVoxelMorphStage(
            status = ModelChromeStatus.SWAPPING,
            knobs = knobs.copy(swapLayout = SwapLayout.SIDE_BY_SIDE),
            progress = progress,
            nowMs = nowMs,
            sourcePixels = srcPixels,
            targetPixels = tgtPixels,
            particles = particles,
            sourceTint = source.modality.tint,
            targetTint = target.modality.tint,
            activeIsSource = true,
        )
    }
}

