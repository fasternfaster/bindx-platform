package org.bindx.manager.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadControlTest {

    @Test
    fun testEncodePausedDownloads_roundTrip() {
        val raw = encodePausedDownloads(
            listOf(
                PausedDownload("org/model", "Gemma", 42, 1_073_741_824L, 2_147_483_648L),
                PausedDownload("qwen", "Qwen", 0),
            ),
        )
        val decoded = decodePausedDownloads(raw)
        assertEquals(2, decoded.size)
        assertEquals("org/model", decoded[0].modelId)
        assertEquals("Gemma", decoded[0].name)
        assertEquals(42, decoded[0].percent)
        assertEquals(1_073_741_824L, decoded[0].downloadedBytes)
        assertEquals(2_147_483_648L, decoded[0].totalBytes)
        assertEquals(0, decoded[1].percent)
        assertEquals(0L, decoded[1].downloadedBytes)
        assertEquals(0L, decoded[1].totalBytes)
    }

    @Test
    fun testDecodePausedDownloads_withoutByteKeys() {
        val decoded = decodePausedDownloads("""[{"id":"gemma","name":"Gemma","percent":7}]""")
        assertEquals(1, decoded.size)
        assertEquals(0L, decoded[0].downloadedBytes)
        assertEquals(0L, decoded[0].totalBytes)
    }

    @Test
    fun testFormatDownloadSizes() {
        val gb = 1024L * 1024L * 1024L
        assertEquals("1.0 GB / 2.0 GB", formatDownloadSizes(gb, gb * 2))
        assertEquals("", formatDownloadSizes(0L, 0L))
        assertEquals("512 KB", formatDownloadSizes(512L * 1024L, 0L))
    }

    @Test
    fun testDownloadStatusLine_startingUntilBytesMove() {
        val mb = 1024L * 1024L
        assertEquals("Starting 0 B / 900.0 MB", downloadStatusLine(paused = false, percent = 0, downloadedBytes = 0L, totalBytes = 900L * mb))
        assertEquals(900L * mb, preferDownloadTotal(0L, 900L * mb))
        assertEquals(900L * mb, preferDownloadTotal(1114L, 900L * mb))
        assertEquals(2L * 900L * mb, preferDownloadTotal(2L * 900L * mb, 900L * mb))
        assertEquals(
            "Downloading 10% 123.0 MB / 900.0 MB",
            downloadStatusLine(paused = false, percent = 10, downloadedBytes = 123L * mb, totalBytes = 900L * mb),
        )
        assertEquals(
            "Downloading 0% 512 KB",
            downloadStatusLine(paused = false, percent = 0, downloadedBytes = 512L * 1024L, totalBytes = 0L),
        )
        assertEquals(
            "Paused 42% 1.0 GB / 2.0 GB",
            downloadStatusLine(paused = true, percent = 42, downloadedBytes = 1024L * mb, totalBytes = 2L * 1024L * mb),
        )
        assertEquals("Paused 0%", downloadStatusLine(paused = true, percent = 0, downloadedBytes = 0L, totalBytes = 0L))
        assertEquals("Downloading 100%", downloadStatusLine(paused = false, percent = 100, downloadedBytes = 0L, totalBytes = 0L))
    }

    @Test
    fun testDownloadStatusLine_showsSpeedEtaAndAFractionUnderOnePercent() {
        val mb = 1024.0 * 1024.0
        val eight = (8.0 * mb).toLong()
        val fiveGig = (5.0 * 1024.0 * mb).toLong()
        val line = downloadStatusLine(
            paused = false,
            percent = 0,
            downloadedBytes = eight,
            totalBytes = fiveGig,
            bytesPerSecond = 4.0 * mb,
        )
        assertEquals(
            "Downloading 0.2% 4.0 MB/s ETA: 21:18 8.0 MB / 5.0 GB",
            line,
        )
        val paused = downloadStatusLine(
            paused = true,
            percent = 0,
            downloadedBytes = eight,
            totalBytes = fiveGig,
            bytesPerSecond = 4.0 * mb,
        )
        assertEquals("Paused 0.2% 8.0 MB / 5.0 GB", paused)
        assertEquals("", formatTransferRate(0.0))
        assertEquals("", formatDownloadEta(100L, 0.0))
        assertEquals("1:05", formatDownloadEta(65L * 1024L * 1024L, mb))
    }

    @Test
    fun testDecodePausedDownloads_blankAndGarbage() {
        assertTrue(decodePausedDownloads("").isEmpty())
        assertTrue(decodePausedDownloads("not-json").isEmpty())
        val skipped = decodePausedDownloads("""[{"id":"","name":"x","percent":9},{"percent":150}]""")
        assertTrue(skipped.isEmpty())
    }

    @Test
    fun testClearDropsTheInFlightPause() {
        DownloadControl.requestPause("gemma")
        assertTrue(DownloadControl.isPause("gemma"))
        DownloadControl.clear("gemma")
        assertTrue(!DownloadControl.isPause("gemma"))
    }
}
