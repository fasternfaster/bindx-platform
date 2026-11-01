package org.bindx.runtime.common.hardware

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.HardwarePropertiesManager
import java.io.File

/**
 * Real-time Hardware Thermal Reader for SoC and Battery Temperature.
 *
 * SPRINT_25 Task 4:
 * Reads battery temperature via BatteryManager intent (0.1°C resolution) and
 * SoC/CPU temperature via HardwarePropertiesManager (API 24+) or sysfs thermal zones.
 */
object HardwareThermalMonitor {

    data class ThermalSnapshot(
        val batteryTempCelsius: Float,
        val socTempCelsius: Float,
        val timestampMs: Long = System.currentTimeMillis(),
    ) {
        val peakTempCelsius: Float get() = maxOf(batteryTempCelsius, socTempCelsius)
    }

    /**
     * Reads current battery temperature in Celsius.
     */
    fun getBatteryTemperature(context: Context): Float {
        return try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
            if (tempTenths > 0) tempTenths / 10.0f else 0.0f
        } catch (_: Throwable) {
            0.0f
        }
    }

    /**
     * Reads CPU / SoC junction temperature in Celsius.
     * Uses HardwarePropertiesManager if available, fallback to sysfs thermal zone.
     */
    fun getSocTemperature(context: Context): Float {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                val hw = context.getSystemService(Context.HARDWARE_PROPERTIES_SERVICE) as? HardwarePropertiesManager
                val temps = hw?.getDeviceTemperatures(
                    HardwarePropertiesManager.DEVICE_TEMPERATURE_CPU,
                    HardwarePropertiesManager.TEMPERATURE_CURRENT,
                )
                if (temps != null && temps.isNotEmpty()) {
                    val valid = temps.filter { it in 10.0f..115.0f }
                    if (valid.isNotEmpty()) return valid.maxOrNull() ?: valid[0]
                }
            } catch (_: Throwable) {
                // Ignore and fall back to sysfs
            }
        }

        // Sysfs fallback: scan thermal zones looking for CPU/SoC zones or general readable zones
        val thermalDir = File("/sys/class/thermal")
        if (thermalDir.exists() && thermalDir.isDirectory) {
            val zones = thermalDir.listFiles { f -> f.name.startsWith("thermal_zone") } ?: emptyArray()
            var highestValidTemp = 0.0f
            for (zone in zones) {
                try {
                    val tempFile = File(zone, "temp")
                    if (tempFile.exists() && tempFile.canRead()) {
                        val raw = tempFile.readText().trim().toFloatOrNull() ?: continue
                        val deg = if (raw > 1000f) raw / 1000f else raw
                        if (deg in 20.0f..115.0f && deg > highestValidTemp) {
                            highestValidTemp = deg
                        }
                    }
                } catch (_: Throwable) {}
            }
            if (highestValidTemp > 0f) return highestValidTemp
        }

        // If no direct CPU sensor accessible, return battery temp as proxy
        return getBatteryTemperature(context)
    }

    fun takeSnapshot(context: Context): ThermalSnapshot {
        val bat = getBatteryTemperature(context)
        val soc = getSocTemperature(context)
        return ThermalSnapshot(
            batteryTempCelsius = bat,
            socTempCelsius = if (soc > 0f) soc else bat,
        )
    }
}
