package org.bindx.runtime.telemetry

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BatteryLifecycleTelemetryLoggerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun logsEventsInJsonlFormat() {
        val dir = tempFolder.newFolder("telemetry")
        val logger = BatteryLifecycleTelemetryLogger(dir)

        logger.logKeepWarmEnter(
            policy = "30m",
            modelId = "lfm3-chat",
            residents = listOf("TEXT", "IMAGE"),
            availMemBytes = 500L * 1024L * 1024L,
            thresholdBytes = 200L * 1024L * 1024L,
        )

        logger.logWakeLockAcquire("bindx:inference_lifecycle", "org.bindx.chat")
        logger.logWakeLockRelease("bindx:inference_lifecycle", "org.bindx.chat", 1542L)
        logger.logLowMemory(availBytes = 150L * 1024L * 1024L, thresholdBytes = 200L * 1024L * 1024L, lowMemory = true, ignored = false)
        logger.logTrimMemory(level = 80, availBytes = 300L * 1024L * 1024L, thresholdBytes = 200L * 1024L * 1024L, lowMemory = false)
        logger.logBatteryChanged(levelPercent = 85, isPlugged = false, status = 3, health = 2)

        // Wait a small moment for executor or flush sync
        Thread.sleep(100)

        assertTrue(logger.logFile.exists())
        val lines = logger.logFile.readLines()
        assertEquals(6, lines.size)

        val firstObj = JSONObject(lines[0])
        assertEquals("KEEP_WARM_ENTER", firstObj.getString("event"))
        val firstDetails = firstObj.getJSONObject("details")
        assertEquals("30m", firstDetails.getString("policy"))
        assertEquals("lfm3-chat", firstDetails.getString("model_id"))
        assertEquals("TEXT,IMAGE", firstDetails.getString("residents"))
        assertEquals(500, firstDetails.getInt("avail_mem_mb"))

        val wakeReleaseObj = JSONObject(lines[2])
        assertEquals("WAKE_LOCK_RELEASE", wakeReleaseObj.getString("event"))
        val wakeReleaseDetails = wakeReleaseObj.getJSONObject("details")
        assertEquals("bindx:inference_lifecycle", wakeReleaseDetails.getString("tag"))
        assertEquals("org.bindx.chat", wakeReleaseDetails.getString("caller"))
        assertEquals(1542L, wakeReleaseDetails.getLong("held_duration_ms"))

        val batteryObj = JSONObject(lines[5])
        assertEquals("BATTERY_CHANGED", batteryObj.getString("event"))
        val batteryDetails = batteryObj.getJSONObject("details")
        assertEquals(85, batteryDetails.getInt("level_percent"))
        assertEquals(false, batteryDetails.getBoolean("plugged"))
    }

    @Test
    fun circularBufferPrunesOldestEntriesWhenExceedingMaxBytes() {
        val dir = tempFolder.newFolder("telemetry_circular")
        // Limit to 500 bytes to easily test rollover
        val logger = BatteryLifecycleTelemetryLogger(dir, maxBytes = 500L)

        // Write enough events to trigger pruning
        for (i in 1..20) {
            logger.writeLineSync(JSONObject(mapOf("event" to "TEST_EVENT", "index" to i)).toString() + "\n")
        }

        assertTrue(logger.logFile.exists())
        assertTrue("File size (${logger.logFile.length()}) should stay below or near threshold", logger.logFile.length() <= 500L)
        
        val lines = logger.logFile.readLines()
        assertTrue(lines.isNotEmpty())
        val lastObj = JSONObject(lines.last())
        assertEquals(20, lastObj.getInt("index"))
    }
}
