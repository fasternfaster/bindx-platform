package org.bindx.runtime.common.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max

private const val MIN_SCALE = 1f
private const val MAX_SCALE = 5f
private const val DOUBLE_TAP_SCALE = 2.5f
private const val SCALE_EPSILON = 0.01f

/**
 * Clamp pan so the scaled content cannot be dragged fully off-screen.
 * [offset] is in screen pixels (same space as graphicsLayer translation).
 */
internal fun clampImagePan(
    offset: Offset,
    scale: Float,
    containerSize: IntSize,
): Offset {
    if (scale <= MIN_SCALE + SCALE_EPSILON || containerSize.width <= 0 || containerSize.height <= 0) {
        return Offset.Zero
    }
    val maxX = max(0f, (containerSize.width * (scale - 1f)) / 2f)
    val maxY = max(0f, (containerSize.height * (scale - 1f)) / 2f)
    return Offset(
        x = offset.x.coerceIn(-maxX, maxX),
        y = offset.y.coerceIn(-maxY, maxY),
    )
}

/**
 * Fullscreen image viewer chrome shared by Spoke Chat and Hub inspector.
 * Host in Activity content (not a Dialog) so navigation-bar insets work.
 *
 * Image content supports pinch-to-zoom, pan when zoomed, double-tap toggle,
 * pinch-out / double-tap reset to fit (SPOKE-07.7). Chrome actions and dismiss stay fixed.
 */
@Composable
fun FullscreenImageViewer(
    bitmap: Bitmap,
    alt: String,
    specs: String,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onCopy: () -> Unit,
    titleFallback: String = "Generated Image",
    contentDescriptionFallback: String = titleFallback,
) {
    BackHandler(onBack = onDismiss)

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color(0xF00A0E14))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
    ) {
        ZoomableBitmapImage(
            bitmap = bitmap,
            contentDescription = alt.ifBlank { contentDescriptionFallback },
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 72.dp),
        )

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(Color(0xCC111827))
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = alt.ifBlank { titleFallback },
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close",
                    tint = Color.White,
                )
            }
        }

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(Color(0xEE111827))
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            if (specs.isNotBlank()) {
                Text(
                    text = specs,
                    color = Color(0xFF90A4AE),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = onSave,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0288D1)),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save to Gallery", fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = onCopy,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    border = BorderStroke(1.dp, Color(0xFF455A64)),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy Image", fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun ZoomableBitmapImage(
    bitmap: Bitmap,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val scale = remember { mutableFloatStateOf(MIN_SCALE) }
    val offsetX = remember { mutableFloatStateOf(0f) }
    val offsetY = remember { mutableFloatStateOf(0f) }
    val containerSize = remember { mutableStateOf(IntSize.Zero) }
    // Avoid re-wrapping the Bitmap on every unrelated recomposition.
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }

    fun applyTransform(newScale: Float, panDelta: Offset = Offset.Zero) {
        val coerced = newScale.coerceIn(MIN_SCALE, MAX_SCALE)
        if (coerced <= MIN_SCALE + SCALE_EPSILON) {
            scale.floatValue = MIN_SCALE
            offsetX.floatValue = 0f
            offsetY.floatValue = 0f
        } else {
            scale.floatValue = coerced
            val clamped =
                clampImagePan(
                    Offset(offsetX.floatValue + panDelta.x, offsetY.floatValue + panDelta.y),
                    coerced,
                    containerSize.value,
                )
            offsetX.floatValue = clamped.x
            offsetY.floatValue = clamped.y
        }
    }

    val transformState =
        rememberTransformableState { zoomChange, panChange, _ ->
            val next = scale.floatValue * zoomChange
            // panChange is screen-space because transformable sits outside graphicsLayer.
            val pan =
                if (scale.floatValue > MIN_SCALE + SCALE_EPSILON || next > MIN_SCALE + SCALE_EPSILON) {
                    panChange
                } else {
                    Offset.Zero
                }
            applyTransform(next, pan)
        }

    Image(
        bitmap = imageBitmap,
        contentDescription = contentDescription,
        modifier =
            modifier
                .onSizeChanged { containerSize.value = it }
                // Gestures OUTSIDE the scaled layer so pan deltas stay in screen pixels
                // and match graphicsLayer translation 1:1 (fixes under-tracking when zoomed).
                .transformable(state = transformState)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale.floatValue > MIN_SCALE + SCALE_EPSILON) {
                                applyTransform(MIN_SCALE)
                            } else {
                                applyTransform(DOUBLE_TAP_SCALE)
                            }
                        },
                    )
                }
                .graphicsLayer {
                    scaleX = scale.floatValue
                    scaleY = scale.floatValue
                    translationX = offsetX.floatValue
                    translationY = offsetY.floatValue
                },
        contentScale = ContentScale.Fit,
    )
}