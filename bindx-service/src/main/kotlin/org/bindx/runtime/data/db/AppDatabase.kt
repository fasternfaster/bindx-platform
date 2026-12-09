package org.bindx.runtime.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        AuthorizedApp::class,
        LocalModelEntity::class,
        InferenceAuditLog::class,
        RecipeWishlistEntity::class,
    ],
    version = 21,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun authorizedAppDao(): AuthorizedAppDao
    abstract fun localModelDao(): LocalModelDao
    abstract fun inferenceAuditDao(): InferenceAuditDao
    abstract fun recipeWishlistDao(): RecipeWishlistDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE inference_audit_logs ADD COLUMN attachmentUri TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE inference_audit_logs ADD COLUMN audioUri TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE inference_audit_logs ADD COLUMN audioBytes INTEGER DEFAULT NULL")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE inference_audit_logs ADD COLUMN parentSessionId TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE inference_audit_logs ADD COLUMN branchId TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE local_models ADD COLUMN classificationError TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE local_models ADD COLUMN defaultTemperature REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE local_models ADD COLUMN defaultTopK INTEGER DEFAULT NULL")
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE local_models ADD COLUMN isCloud INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE local_models ADD COLUMN providerName TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE authorized_apps RENAME COLUMN allowCloudFallback TO allowWebApi")
                db.execSQL("UPDATE authorized_apps SET allowWebApi = 1")
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE local_models ADD COLUMN apiProtocol TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE local_models ADD COLUMN supportsReasoning INTEGER NOT NULL DEFAULT 0")
                try {
                    db.execSQL("ALTER TABLE local_models ADD COLUMN modalitySource TEXT NOT NULL DEFAULT ''")
                } catch (_: Exception) {}
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                try {
                    db.execSQL("ALTER TABLE local_models ADD COLUMN modalitySource TEXT NOT NULL DEFAULT ''")
                } catch (_: Exception) {}
            }
        }

        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE local_models ADD COLUMN liveSpeechIn INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE inference_audit_logs ADD COLUMN imageUri TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE local_models ADD COLUMN canThink INTEGER DEFAULT NULL")
            }
        }

        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE local_models ADD COLUMN family TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS recipe_wishlist (
                        packageName TEXT NOT NULL,
                        callingAppName TEXT NOT NULL,
                        groupId TEXT NOT NULL,
                        requiredModality TEXT NOT NULL,
                        minTier TEXT NOT NULL DEFAULT 'NANO',
                        minContext INTEGER NOT NULL DEFAULT 0,
                        maxSizeBytes INTEGER NOT NULL DEFAULT 0,
                        family TEXT NOT NULL DEFAULT '',
                        testedModelIdsCsv TEXT NOT NULL DEFAULT '',
                        purpose TEXT NOT NULL DEFAULT '',
                        status TEXT NOT NULL DEFAULT 'UNMET',
                        matchedModelId TEXT DEFAULT NULL,
                        createdAtMs INTEGER NOT NULL DEFAULT 0,
                        updatedAtMs INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(packageName, groupId)
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE inference_audit_logs ADD COLUMN toolsJson TEXT DEFAULT NULL")
            }
        }

        fun getInstance(context: Context): AppDatabase = INSTANCE ?: synchronized(this) {
            val instance = Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "bindx.db",
            ).addMigrations(
                MIGRATION_7_8,
                MIGRATION_8_9,
                MIGRATION_9_10,
                MIGRATION_10_11,
                MIGRATION_11_12,
                MIGRATION_12_13,
                MIGRATION_13_14,
                MIGRATION_14_15,
                MIGRATION_15_16,
                MIGRATION_16_17,
                MIGRATION_17_18,
                MIGRATION_18_19,
                MIGRATION_19_20,
                MIGRATION_20_21,
            )
                .fallbackToDestructiveMigration()
                .build()
            INSTANCE = instance
            instance
        }
    }
}
