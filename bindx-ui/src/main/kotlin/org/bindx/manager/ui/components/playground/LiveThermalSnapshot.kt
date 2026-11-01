package org.bindx.manager.ui.components.playground

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.bindx.runtime.common.hardware.HardwareThermalMonitor

/** Header gauge refresh rate (same reader as the thermal graph: [HardwareThermalMonitor.takeSnapshot]). */
const val LIVE_THERMAL_POLL_MS = 1000L

/**
 * Live SoC / battery snapshot that re-reads the sensors every [intervalMs] while on screen.
 * Reads run on Dispatchers.IO (sysfs thermal zones).
 */
@Composable
fun rememberLiveThermalSnapshot(intervalMs: Long = LIVE_THERMAL_POLL_MS): HardwareThermalMonitor.ThermalSnapshot {
    val context = LocalContext.current.applicationContext
    var snapshot by remember { mutableStateOf(HardwareThermalMonitor.takeSnapshot(context)) }
    LaunchedEffect(context, intervalMs) {
        while (isActive) {
            snapshot = withContext(Dispatchers.IO) { HardwareThermalMonitor.takeSnapshot(context) }
            delay(intervalMs)
        }
    }
    return snapshot
}

/** Two lines: SoC on top, battery below. */
fun formatThermalChip(snapshot: HardwareThermalMonitor.ThermalSnapshot): String =
    "SoC %.1f\u00B0C\nBat %.1f\u00B0C".format(snapshot.socTempCelsius, snapshot.batteryTempCelsius)
