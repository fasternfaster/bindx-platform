package org.bindx.manager.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A failed model download, recorded by the Manager itself.
 *
 * WorkManager keeps finished work in its own database and cannot delete a single finished row, so the failure the
 * card shows is this row and Dismiss deletes exactly this row.
 */
@Entity(tableName = "download_failures")
data class DownloadFailure(
    @PrimaryKey val workId: String,
    val displayName: String,
    val message: String,
    val failedAt: Long = System.currentTimeMillis(),
) {
    companion object {
        /** Row keyed by the work id so Dismiss can target one failure. */
        fun record(
            workId: String,
            displayName: String?,
            modelId: String?,
            message: String?,
        ): DownloadFailure = DownloadFailure(
            workId = workId,
            displayName = displayName ?: modelId ?: "Model",
            message = message ?: "Download failed",
        )
    }
}
