package org.bindx.manager.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [DownloadFailure::class], version = 1, exportSchema = false)
abstract class DownloadFailureDatabase : RoomDatabase() {
    abstract fun downloadFailureDao(): DownloadFailureDao

    companion object {
        @Volatile
        private var INSTANCE: DownloadFailureDatabase? = null

        fun getInstance(context: Context): DownloadFailureDatabase = INSTANCE ?: synchronized(this) {
            val instance = Room
                .databaseBuilder(context.applicationContext, DownloadFailureDatabase::class.java, "manager.db")
                .build()
            INSTANCE = instance
            instance
        }
    }
}
