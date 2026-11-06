package org.bindx.manager.data.db

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadFailureRecordTest {
    @Test
    fun rowIsKeyedByTheWorkIdSoDismissTargetsOneFailure() {
        assertEquals("0a1b2c3d-1111", DownloadFailure.record("0a1b2c3d-1111", "Llama 3", "llama3", "Disk full").workId)
    }

    @Test
    fun nameFallsBackToTheModelIdThenModel() {
        assertEquals("llama3", DownloadFailure.record("id", null, "llama3", "Disk full").displayName)
        assertEquals("Model", DownloadFailure.record("id", null, null, "Disk full").displayName)
    }

    @Test
    fun messageFallsBackToDownloadFailed() {
        assertEquals("Download failed", DownloadFailure.record("id", "Llama 3", "llama3", null).message)
    }
}
