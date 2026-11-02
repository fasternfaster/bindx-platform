package org.bindx.manager.ui.components

/**
 * Parking strip (Manager Tune lab / shared morph) for resident modality icons (SPOKE-07.1).
 *
 * Lives **outside** the model-name dropdown so 2+ modalities can animate in
 * parallel. Icons slide apart ([animateDpAsState] corridors) for swap/load/
 * unload, then slide together when idle. Voxel morph runs inside the active
 * slot or corridor; no phase-word labels on the chrome itself.
 *
 * Legend / tap-to-explain is Future only — [onSlotClick] is an optional hook.
 */
import android.content.Context
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.random.Random
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus
import org.bindx.runtime.common.ui.statuschrome.SwapLayout
import org.bindx.runtime.common.ui.statuschrome.VoxelMorphKnobs
import org.bindx.runtime.common.ui.statuschrome.buildParticleSystem
import org.bindx.runtime.common.ui.statuschrome.drawVoxelMorphStage
import org.bindx.runtime.common.ui.statuschrome.rasterizeDrawable

private val StripBg = Color(0xFF020408)
private val StripHeight = 48.dp
private val SlotIdleSize = 36.dp
private val SlotActiveWidth = 56.dp
private val CorridorOpenWidth = 72.dp
private val SlotGap = 4.dp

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
    val gaps = remember(ordered) { corridorGapAfterIndices(ordered) }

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

    Surface(
        modifier =
            modifier
                .height(StripHeight)
                .widthIn(min = SlotIdleSize),
        color = Color(0xFF161A20),
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxHeight()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            ordered.forEachIndexed { index, slot ->
                val isActive =
                    slot.status != ModelChromeStatus.IDLE &&
                        slot.status != ModelChromeStatus.SWAPPING
                val targetWidth = if (isActive) SlotActiveWidth else SlotIdleSize
                val animatedWidth by animateDpAsState(
                    targetValue = targetWidth,
                    animationSpec = tween(durationMillis = 320),
                    label = "slotWidth-${slot.modality}",
                )

                ParkingSlot(
                    slot = slot,
                    width = animatedWidth,
                    knobs = knobs,
                    nowMs = nowMs,
                    context = context,
                    onClick = onSlotClick?.let { handler -> { handler(slot) } },
                )

                if (index < ordered.lastIndex) {
                    val open = index in gaps
                    val corridorTarget = if (open) CorridorOpenWidth else SlotGap
                    val corridorWidth by animateDpAsState(
                        targetValue = corridorTarget,
                        animationSpec = tween(durationMillis = 360),
                        label = "corridor-$index",
                    )
                    CorridorCell(
                        width = corridorWidth,
                        left = slot,
                        right = ordered[index + 1],
                        open = open,
                        knobs = knobs,
                        nowMs = nowMs,
                        context = context,
                    )
                }
            }
        }
    }
}

@Composable
private fun ParkingSlot(
    slot: ResidentModalitySlot,
    width: Dp,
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
                .width(width)
                .fillMaxHeight()
                .clip(RoundedCornerShape(8.dp))
                .background(StripBg)
                .then(clickMod),
        contentAlignment = Alignment.Center,
    ) {
        when (slot.status) {
            ModelChromeStatus.IDLE -> {
                Icon(
                    painter = painterResource(id = slot.modality.iconRes),
                    contentDescription = slot.modality.displayName,
                    tint = slot.modality.tint,
                    modifier = Modifier.size(22.dp),
                )
            }

            ModelChromeStatus.SWAPPING -> {
                // Partner morph lives in the corridor; show quiescent icon here.
                Icon(
                    painter = painterResource(id = slot.modality.iconRes),
                    contentDescription = slot.modality.displayName,
                    tint = slot.modality.tint.copy(alpha = 0.55f),
                    modifier = Modifier.size(20.dp),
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
private fun CorridorCell(
    width: Dp,
    left: ResidentModalitySlot,
    right: ResidentModalitySlot,
    open: Boolean,
    knobs: VoxelMorphKnobs,
    nowMs: Long,
    context: Context,
) {
    Box(
        modifier =
            Modifier
                .width(width)
                .fillMaxHeight(),
        contentAlignment = Alignment.Center,
    ) {
        val swapLeft =
            left.status == ModelChromeStatus.SWAPPING &&
                left.swapPartner == right.modality
        val swapRight =
            right.status == ModelChromeStatus.SWAPPING &&
                right.swapPartner == left.modality
        if (open && (swapLeft || swapRight)) {
            val src = if (swapLeft) left else right
            val tgt = if (swapLeft) right else left
            SwapCorridorMorph(
                source = src,
                target = tgt,
                progress = maxOf(src.progress, tgt.progress),
                knobs = knobs,
                nowMs = nowMs,
                context = context,
            )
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
        remember(srcPixels, tgtPixels, knobs.disintegrationMode, knobs.chaos) {
            if (srcPixels.isEmpty() || tgtPixels.isEmpty()) {
                emptyList()
            } else {
                buildParticleSystem(srcPixels, tgtPixels, knobs.disintegrationMode, knobs.chaos, Random(42))
            }
        }
    Canvas(
        modifier =
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(8.dp))
                .background(StripBg),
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
