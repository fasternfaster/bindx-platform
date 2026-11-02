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

    /** HardwarePropertiesManager needs DEVICE_POWER (system apps); once it throws, ordinary apps skip it. */
    @Volatile private var hpmUsable = true

    /** On-die sensor zones (cached after the first scan); board / PMIC ADC thermistors are excluded. */
    @Volatile private var socZones: List<File>? = null

    private val SOC_ZONE_PREFIXES = listOf(
        "cpu", "gpu", "nsp", "aoss", "ddr", "video", "camera", "mdmss", "soc", "tsens",
        "big", "little", "mid", "g3d", "isp", "npu", "tpu", "mtktscpu",
    )

    /**
     * True for on-die (TSENS-style) sensors: CPU cores/clusters, GPU, NPU/NSP, always-on, DDR, video/camera, modem.
     * Board and PMIC thermistors (pm8550*_tz, sys-therm-*, battery, ac, bcl, sdr/mmw) are not SoC and take ~1.2 ms
     * per read through the PMIC ADC, so they stay out of the SoC reading.
     */
    fun isSocZoneType(type: String): Boolean {
        val t = type.trim().lowercase()
        return SOC_ZONE_PREFIXES.any { t.startsWith(it) }
    }

    /** Hottest valid on-die reading (millidegrees or degrees); null when none is valid. */
    fun socTempFromRaw(raws: List<Float>): Float? =
        raws.map { if (it > 1000f) it / 1000f else it }.filter { it in 20.0f..115.0f }.maxOrNull()

    private fun scanSocZones(): List<File> {
        val zones = File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") } ?: return emptyList()
        val readable = zones.mapNotNull { z ->
            val temp = File(z, "temp")
            val type = runCatching { File(z, "type").readText() }.getOrNull() ?: return@mapNotNull null
            if (temp.canRead()) type to temp else null
        }
        val soc = readable.filter { isSocZoneType(it.first) }.map { it.second }
        // Devices with unknown zone names: every readable zone, as before.
        return soc.ifEmpty { readable.map { it.second } }
    }

    /**
     * CPU / SoC junction temperature in Celsius: the hottest on-die sensor.
     * HardwarePropertiesManager first (system apps only), then the cached sysfs on-die zones (~0.03 ms per zone).
     */
    fun getSocTemperature(context: Context): Float {
        if (hpmUsable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                val hw = context.getSystemService(Context.HARDWARE_PROPERTIES_SERVICE) as? HardwarePropertiesManager
                val temps = hw?.getDeviceTemperatures(
                    HardwarePropertiesManager.DEVICE_TEMPERATURE_CPU,
                    HardwarePropertiesManager.TEMPERATURE_CURRENT,
                )
                val valid = temps?.filter { it in 10.0f..115.0f }.orEmpty()
                if (valid.isNotEmpty()) return valid.max()
            } catch (_: SecurityException) {
                hpmUsable = false
            } catch (_: Throwable) {
                // Fall through to sysfs.
            }
        }

        val zones = socZones ?: scanSocZones().also { socZones = it }
        val raws = zones.mapNotNull { f -> runCatching { f.readText().trim().toFloatOrNull() }.getOrNull() }
        socTempFromRaw(raws)?.let { return it }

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
