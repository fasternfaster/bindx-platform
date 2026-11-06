package org.bindx.manager.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadFailureDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun record(failure: DownloadFailure)

    @Query("SELECT * FROM download_failures ORDER BY failedAt DESC")
    fun getAllFlow(): Flow<List<DownloadFailure>>

    @Query("DELETE FROM download_failures WHERE workId = :workId")
    suspend fun dismiss(workId: String)
}
