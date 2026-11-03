package org.bindx.manager.ui.components.playground

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

data class BenchmarkThermalPoint(
    val timestampMs: Long,
    val tempCelsius: Float,
    val batteryTempCelsius: Float = tempCelsius,
    val eventLabel: String? = null,
    val isCooldown: Boolean = false,
    /** Android thermal status at this sample (PowerManager.THERMAL_STATUS_*); null = not known. Changes get graph markers. */
    val thermalStatus: Int? = null,
    /** Model this sample belongs to. Null during cooldown and the gap between runs, so a model graph can drop those. */
    val modelKey: String? = null,
)

/**
 * Full-screen view displaying temperature over time during a benchmark run.
 * Marks when each run started/ended and cooldown periods.
 * Automatically zooms to the extents of the data (temp/time).
 */
@Composable
fun BenchmarkThermalGraphDialog(
    points: List<BenchmarkThermalPoint>,
    startingTemp: Float,
    live: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "Thermal Progression Over Time",
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF141418))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Top Header with Back button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Default.Thermostat,
                    contentDescription = null,
                    tint = Color(0xFFFF5252),
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        BenchmarkThermalGraphPanel(points, startingTemp, live, Modifier.fillMaxWidth().weight(1f))
    }
}

/** Readings, thresholds toggle, graph, legend and events. Shown full screen when the thermal button is opened. */
@Composable
fun BenchmarkThermalGraphPanel(
    points: List<BenchmarkThermalPoint>,
    startingTemp: Float,
    /** A run is in progress, so samples may still arrive. */
    live: Boolean,
    modifier: Modifier = Modifier,
) {
    var showThresholds by remember { mutableStateOf(false) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val minTemp = if (showThresholds) {
            minOf(points.map { minOf(it.tempCelsius, it.batteryTempCelsius) }.minOrNull() ?: startingTemp, startingTemp, 30.0f)
        } else {
            (points.map { minOf(it.tempCelsius, it.batteryTempCelsius) }.minOrNull() ?: startingTemp).coerceAtMost(startingTemp)
        }
        val maxTemp = if (showThresholds) {
            maxOf(points.map { maxOf(it.tempCelsius, it.batteryTempCelsius) }.maxOrNull() ?: startingTemp, 82.0f)
        } else {
            (points.map { maxOf(it.tempCelsius, it.batteryTempCelsius) }.maxOrNull() ?: startingTemp).coerceAtLeast(startingTemp + 1.0f)
        }
        val peakSocTemp = points.map { it.tempCelsius }.maxOrNull() ?: startingTemp
        val peakBatTemp = points.map { it.batteryTempCelsius }.maxOrNull() ?: startingTemp
        val lastPoint = points.lastOrNull()
        val curSocTemp = lastPoint?.tempCelsius ?: startingTemp
        val curBatTemp = lastPoint?.batteryTempCelsius ?: startingTemp

        // Baseline, SoC, Battery readings and Thresholds toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // SoC and Battery on separate lines
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "SoC: ${String.format("%.1f", curSocTemp)}°C (Peak ${String.format("%.1f", peakSocTemp)}°C)",
                        color = Color(0xFFFF5252),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        text = "Battery: ${String.format("%.1f", curBatTemp)}°C (Peak ${String.format("%.1f", peakBatTemp)}°C)",
                        color = Color(0xFFFFB74D),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                    // Android thermal status (device-wide); markers on the graph where it changed.
                    val curStatus = points.lastOrNull { it.thermalStatus != null }?.thermalStatus
                    val peakStatus = points.mapNotNull { it.thermalStatus }.maxOrNull()
                    if (curStatus != null) {
                        Text(
                            text = "Status: ${BenchmarkThrottle.statusName(curStatus)} (Peak ${BenchmarkThrottle.statusName(peakStatus)})",
                            color = BenchmarkThrottle.statusColor(peakStatus),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
                Text(
                    text = "Baseline: ${String.format("%.1f", startingTemp)}°C",
                    color = Color(0xFF00E676),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }

            // Thresholds Toggle
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (showThresholds) Color(0xFF2C2C34) else Color(0xFF1E1E24),
                border = BorderStroke(1.dp, if (showThresholds) Color(0xFF00E676) else Color(0xFF333333)),
                modifier = Modifier.clickable { showThresholds = !showThresholds },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (showThresholds) Color(0xFF00E676) else Color.Gray)
                    )
                    Text(
                        text = "Thresholds",
                        color = if (showThresholds) Color.White else Color.Gray,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // Auto-scaling Graph Canvas with labeled axes, dual curves, and event tags
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .background(Color(0xFF101014), RoundedCornerShape(8.dp))
                .padding(start = 36.dp, end = 14.dp, top = 22.dp, bottom = 26.dp),
        ) {
            if (points.size < 2) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Text(if (live) "Collecting thermal samples..." else "No thermal samples recorded", color = Color.Gray, fontSize = 11.sp)
                }
            } else {
                val textMeasurer = androidx.compose.ui.text.rememberTextMeasurer()
                val axisLabelStyle = androidx.compose.ui.text.TextStyle(
                    color = Color(0xFF888888),
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace,
                )
                val thresholdLabelStyle = androidx.compose.ui.text.TextStyle(
                    fontSize = 8.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                )

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height

                    val tStart = points.first().timestampMs
                    val tEnd = points.last().timestampMs
                    val tSpan = (tEnd - tStart).coerceAtLeast(1000L)

                    val tempRange = (maxTemp - minTemp).coerceAtLeast(2.0f)

                    val xPos = { t: Long -> ((t - tStart).toFloat() / tSpan) * w }
                    val yPos = { temp: Float -> h - (((temp - minTemp) / tempRange) * h) }

                    // Draw axes lines
                    drawLine(
                        color = Color(0xFF333333),
                        start = Offset(0f, 0f),
                        end = Offset(0f, h),
                        strokeWidth = 1.dp.toPx(),
                    )
                    drawLine(
                        color = Color(0xFF333333),
                        start = Offset(0f, h),
                        end = Offset(w, h),
                        strokeWidth = 1.dp.toPx(),
                    )

                    // Y-axis tick marks & labels
                    val yTicks = 3
                    for (i in 0..yTicks) {
                        val tVal = minTemp + (tempRange * i / yTicks)
                        val y = yPos(tVal)
                        drawLine(
                            color = Color(0xFF222222),
                            start = Offset(0f, y),
                            end = Offset(w, y),
                            strokeWidth = 0.5.dp.toPx(),
                        )
                        val measuredY = textMeasurer.measure(
                            text = "${String.format("%.0f", tVal)}°C",
                            style = axisLabelStyle,
                        )
                        drawText(
                            textLayoutResult = measuredY,
                            topLeft = Offset(-measuredY.size.width.toFloat() - 4.dp.toPx(), y - (measuredY.size.height / 2f)),
                        )
                    }

                    // X-axis tick labels (Time elapsed in seconds)
                    val elapsedSec = (tSpan / 1000L).coerceAtLeast(1L)
                    val xTicks = 3
                    for (i in 0..xTicks) {
                        val secVal = (elapsedSec * i) / xTicks
                        val x = (w * i) / xTicks
                        val measuredX = textMeasurer.measure(
                            text = "${secVal}s",
                            style = axisLabelStyle,
                        )
                        val xOffset = (x - measuredX.size.width / 2f).coerceIn(0f, w - measuredX.size.width)
                        drawText(
                            textLayoutResult = measuredX,
                            topLeft = Offset(xOffset, h + 4.dp.toPx()),
                        )
                    }

                    // Draw baseline dashed / dim line
                    val baselineY = yPos(startingTemp)
                    drawLine(
                        color = Color(0xFF00E676).copy(alpha = 0.4f),
                        start = Offset(0f, baselineY),
                        end = Offset(w, baselineY),
                        strokeWidth = 1.5f,
                    )

                    // Draw Threshold Dashed Lines when toggled on
                    if (showThresholds) {
                        val dashEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)

                        // 1. SoC Pause Threshold (75°C - 80°C) -> 75°C
                        if (75.0f in minTemp..maxTemp) {
                            val y = yPos(75.0f)
                            drawLine(
                                color = Color(0xFFFF5252).copy(alpha = 0.7f),
                                start = Offset(0f, y),
                                end = Offset(w, y),
                                strokeWidth = 1.2.dp.toPx(),
                                pathEffect = dashEffect,
                            )
                            val lbl = textMeasurer.measure("SoC Pause (75°C)", style = thresholdLabelStyle.copy(color = Color(0xFFFF5252)))
                            drawText(lbl, topLeft = Offset(w - lbl.size.width - 4.dp.toPx(), y - lbl.size.height - 1.dp.toPx()))
                        }

                        // 2. SoC Resume Threshold (48°C - 50°C) -> 50°C
                        if (50.0f in minTemp..maxTemp) {
                            val y = yPos(50.0f)
                            drawLine(
                                color = Color(0xFF81D4FA).copy(alpha = 0.7f),
                                start = Offset(0f, y),
                                end = Offset(w, y),
                                strokeWidth = 1.2.dp.toPx(),
                                pathEffect = dashEffect,
                            )
                            val lbl = textMeasurer.measure("SoC Resume (50°C)", style = thresholdLabelStyle.copy(color = Color(0xFF81D4FA)))
                            drawText(lbl, topLeft = Offset(w - lbl.size.width - 4.dp.toPx(), y - lbl.size.height - 1.dp.toPx()))
                        }

                        // 3. Battery Pause Threshold (42°C - 43°C) -> 42°C
                        if (42.0f in minTemp..maxTemp) {
                            val y = yPos(42.0f)
                            drawLine(
                                color = Color(0xFFFF9800).copy(alpha = 0.7f),
                                start = Offset(0f, y),
                                end = Offset(w, y),
                                strokeWidth = 1.2.dp.toPx(),
                                pathEffect = dashEffect,
                            )
                            val lbl = textMeasurer.measure("Bat Pause (42°C)", style = thresholdLabelStyle.copy(color = Color(0xFFFF9800)))
                            drawText(lbl, topLeft = Offset(w - lbl.size.width - 4.dp.toPx(), y - lbl.size.height - 1.dp.toPx()))
                        }

                        // 4. Battery Resume Threshold (36°C - 37°C) -> 36°C
                        if (36.0f in minTemp..maxTemp) {
                            val y = yPos(36.0f)
                            drawLine(
                                color = Color(0xFF00E676).copy(alpha = 0.7f),
                                start = Offset(0f, y),
                                end = Offset(w, y),
                                strokeWidth = 1.2.dp.toPx(),
                                pathEffect = dashEffect,
                            )
                            val lbl = textMeasurer.measure("Bat Resume (36°C)", style = thresholdLabelStyle.copy(color = Color(0xFF00E676)))
                            drawText(lbl, topLeft = Offset(w - lbl.size.width - 4.dp.toPx(), y - lbl.size.height - 1.dp.toPx()))
                        }
                    }

                    // Plot Battery temp curve (Amber)
                    val batPath = Path()
                    points.forEachIndexed { i, p ->
                        val x = xPos(p.timestampMs)
                        val y = yPos(p.batteryTempCelsius)
                        if (i == 0) batPath.moveTo(x, y) else batPath.lineTo(x, y)
                    }
                    drawPath(
                        path = batPath,
                        color = Color(0xFFFFB74D),
                        style = Stroke(width = 2.dp.toPx()),
                    )

                    // Plot SoC temp curve (Red)
                    val socPath = Path()
                    points.forEachIndexed { i, p ->
                        val x = xPos(p.timestampMs)
                        val y = yPos(p.tempCelsius)
                        if (i == 0) socPath.moveTo(x, y) else socPath.lineTo(x, y)
                    }
                    drawPath(
                        path = socPath,
                        color = Color(0xFFFF5252),
                        style = Stroke(width = 2.5.dp.toPx()),
                    )

                    // Thermal status changes: dashed vertical line plus the status name, colored like the Thermal column.
                    BenchmarkThrottle.statusChanges(points).forEach { p ->
                        val x = xPos(p.timestampMs)
                        val c = BenchmarkThrottle.statusColor(p.thermalStatus)
                        drawLine(
                            color = c.copy(alpha = 0.8f),
                            start = Offset(x, 0f),
                            end = Offset(x, h),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f),
                        )
                        val lbl = textMeasurer.measure(
                            BenchmarkThrottle.statusName(p.thermalStatus),
                            style = thresholdLabelStyle.copy(color = c),
                        )
                        drawText(lbl, topLeft = Offset((x + 2.dp.toPx()).coerceAtMost(w - lbl.size.width), -lbl.size.height - 2.dp.toPx()))
                    }

                    // Event markers with numbered badges (#)
                    // If multiple points share the same or very close coordinates, offset their badge Y so both are visible
                    var eventIndex = 1
                    val drawnMarkerCenters = mutableListOf<Offset>()
                    points.forEach { p ->
                        val x = xPos(p.timestampMs)
                        val baseRawY = yPos(p.tempCelsius)
                        if (p.eventLabel != null) {
                            val markerRadius = 6.dp.toPx()
                            // Check if too close to previously drawn marker center (< 14px in both x and y)
                            var offsetY = 0f
                            val overlapCount = drawnMarkerCenters.count { prev ->
                                kotlin.math.abs(prev.x - x) < 14.dp.toPx() && kotlin.math.abs(prev.y - (baseRawY + offsetY)) < 14.dp.toPx()
                            }
                            if (overlapCount > 0) {
                                // Offset one above or below depending on space
                                offsetY = if (baseRawY - 16.dp.toPx() >= 0) -16.dp.toPx() * overlapCount else 16.dp.toPx() * overlapCount
                            }
                            val markerY = (baseRawY + offsetY).coerceIn(markerRadius, h - markerRadius)
                            drawnMarkerCenters.add(Offset(x, markerY))

                            val markerColor = if (p.isCooldown) Color(0xFF00B0FF) else Color(0xFF00E676)
                            drawCircle(
                                color = markerColor,
                                radius = markerRadius,
                                center = Offset(x, markerY),
                            )

                            val numLayout = textMeasurer.measure(
                                text = "$eventIndex",
                                style = androidx.compose.ui.text.TextStyle(
                                    color = Color.Black,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                            drawText(
                                textLayoutResult = numLayout,
                                topLeft = Offset(x - numLayout.size.width / 2f, markerY - numLayout.size.height / 2f),
                            )
                            eventIndex++
                        }
                    }
                }
            }
        }

        // Legend
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(Color(0xFFFF5252)))
                Text("SoC", color = Color.LightGray, fontSize = 10.sp, maxLines = 1, softWrap = false)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(Color(0xFFFFB74D)))
                Text("Battery", color = Color.LightGray, fontSize = 10.sp, maxLines = 1, softWrap = false)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(Color(0xFF00E676)))
                Text("Model Event", color = Color.Gray, fontSize = 10.sp, maxLines = 1, softWrap = false)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(Color(0xFF00B0FF)))
                Text("Cooldown Event", color = Color.Gray, fontSize = 10.sp, maxLines = 1, softWrap = false)
            }
        }

                // Table below listing #, Model / Event Description, Temp, Time
                val eventPoints = remember(points) { points.filter { it.eventLabel != null } }
                if (eventPoints.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .background(Color(0xFF141418), RoundedCornerShape(6.dp))
                            .padding(8.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF1E1E24), RoundedCornerShape(4.dp))
                                .padding(vertical = 4.dp, horizontal = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("#", color = Color.Gray, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(22.dp))
                            Text("Event Description", color = Color.Gray, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            Text("Temp", color = Color.Gray, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }

                        val startTs = points.firstOrNull()?.timestampMs ?: 0L
                        eventPoints.forEachIndexed { idx, ep ->
                            val relSec = ((ep.timestampMs - startTs) / 1000L).coerceAtLeast(0L)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp, horizontal = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = if (ep.isCooldown) Color(0xFF00B0FF) else Color(0xFF00E676),
                                    modifier = Modifier.size(17.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                        Text(
                                            text = "${idx + 1}",
                                            color = Color.Black,
                                            fontSize = 8.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                            style = LocalTextStyle.current.copy(
                                                platformStyle = androidx.compose.ui.text.PlatformTextStyle(
                                                    includeFontPadding = false,
                                                ),
                                                lineHeight = 10.sp,
                                            ),
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = ep.eventLabel.orEmpty(),
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                )
                                Text(
                                    text = "SoC ${String.format("%.1f", ep.tempCelsius)}°C | Bat ${String.format("%.1f", ep.batteryTempCelsius)}°C (${relSec}s)",
                                    color = if (ep.tempCelsius >= 50f || ep.batteryTempCelsius >= 40f) Color(0xFFFF5252) else Color(0xFF00E676),
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }
    }
}
