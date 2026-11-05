package org.bindx.manager.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/** Largest font size, stepping down from [maxSp] to [minSp], whose single-line width fits [maxWidthPx]. */
internal fun fitFontSizeSp(maxSp: Float, minSp: Float, stepSp: Float, maxWidthPx: Int, widthAt: (Float) -> Int): Float {
    require(minSp in 0f..maxSp && stepSp > 0f) { "bad font range $minSp..$maxSp step $stepSp" }
    var size = maxSp
    while (size > minSp && widthAt(size) > maxWidthPx) size = (size - stepSp).coerceAtLeast(minSp)
    return size
}

/**
 * One-line label that never wraps: shrinks its font (down to [minFontSize] on screen) until it fits the width,
 * so it holds at narrow widths and large system font scales (e.g. tab labels).
 */
@Composable
fun SingleLineFitText(
    text: String,
    color: Color,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    minFontSize: TextUnit = 9.sp,
) {
    // Width from onSizeChanged, not BoxWithConstraints: TabRow asks its tabs for intrinsic sizes,
    // which SubcomposeLayout (BoxWithConstraints) does not support.
    var widthPx by remember { mutableIntStateOf(0) }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // Same style Text renders with (LocalTextStyle carries letter spacing), so the measured width is the drawn width.
    val baseStyle = LocalTextStyle.current
    val size = remember(text, fontSize, fontWeight, widthPx, density.fontScale, density.density, baseStyle) {
        if (widthPx <= 0) {
            fontSize.value
        } // The floor is in on-screen size (sp at 1.0 scale), so large font scales can still shrink to fit.
        else {
            fitFontSizeSp(fontSize.value, minFontSize.value / density.fontScale.coerceAtLeast(1f), 0.25f, widthPx) { sp ->
                measurer.measure(text, baseStyle.merge(TextStyle(fontSize = sp.sp, fontWeight = fontWeight)), maxLines = 1, softWrap = false).size.width
            }
        }
    }
    Text(
        text = text,
        color = color,
        fontSize = size.sp,
        fontWeight = fontWeight,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        textAlign = TextAlign.Center,
        modifier = modifier.fillMaxWidth().onSizeChanged { widthPx = it.width },
    )
}
