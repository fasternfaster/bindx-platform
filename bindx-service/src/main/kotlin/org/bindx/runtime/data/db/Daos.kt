package org.bindx.runtime.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface AuthorizedAppDao {
    @Query("SELECT * FROM authorized_apps WHERE packageName = :packageName AND certHash = :certHash LIMIT 1")
    suspend fun getApp(
        packageName: String,
        certHash: String,
    ): AuthorizedApp?

    @Query("SELECT * FROM authorized_apps ORDER BY appName ASC")
    fun getAllAppsFlow(): Flow<List<AuthorizedApp>>

    @Query("SELECT * FROM authorized_apps")
    suspend fun getAll(): List<AuthorizedApp>

    @Query("SELECT packageName FROM authorized_apps")
    suspend fun packageNames(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdate(app: AuthorizedApp)

    @Update
    suspend fun update(app: AuthorizedApp)

    @Query("UPDATE authorized_apps SET isBlocked = :blocked WHERE packageName = :packageName")
    suspend fun setBlocked(
        packageName: String,
        blocked: Boolean,
    )

    @Query("DELETE FROM authorized_apps WHERE packageName = :packageName")
    suspend fun revokeApp(packageName: String)

    @Query("DELETE FROM authorized_apps WHERE packageName = :packageName AND certHash = :certHash")
    suspend fun deleteApp(
        packageName: String,
        certHash: String,
    )

    @Query("DELETE FROM authorized_apps")
    suspend fun clearAll()

    @Query(
        "UPDATE authorized_apps SET tokensUsedToday = tokensUsedToday + :tokens WHERE packageName = :packageName AND certHash = :certHash",
    )
    suspend fun recordTokens(
        packageName: String,
        certHash: String,
        tokens: Long,
    )
}

@Dao
interface LocalModelDao {
    @Query("SELECT * FROM local_models")
    fun getAllModelsFlow(): Flow<List<LocalModelEntity>>

    @Query("SELECT * FROM local_models WHERE isAvailable = 1")
    suspend fun getAllModels(): List<LocalModelEntity>

    @Query("SELECT * FROM local_models")
    suspend fun getAllIndexedModels(): List<LocalModelEntity>

    @Query("SELECT * FROM local_models WHERE modality = :modality AND isAvailable = 1")
    suspend fun getModelsByModality(modality: String): List<LocalModelEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertModels(models: List<LocalModelEntity>)

    @Query("DELETE FROM local_models WHERE modelId = :modelId")
    suspend fun deleteModel(modelId: String)

    @Query("UPDATE local_models SET displayName = :newName WHERE modelId = :modelId")
    suspend fun updateDisplayName(
        modelId: String,
        newName: String,
    )

    @Query("UPDATE local_models SET modality = :modality, isAvailable = :available WHERE modelId = :modelId")
    suspend fun updateModality(
        modelId: String,
        modality: String,
        available: Boolean,
    )

    @Query("UPDATE local_models SET modality = :modality, modalitiesCsv = :modalitiesCsv, isAvailable = :available WHERE modelId = :modelId")
    suspend fun updateModalityAndModalities(
        modelId: String,
        modality: String,
        modalitiesCsv: String,
        available: Boolean,
    )

    @Query("UPDATE local_models SET isAvailable = :available WHERE modelId = :modelId")
    suspend fun updateAvailability(
        modelId: String,
        available: Boolean,
    )

    @Query("SELECT * FROM local_models WHERE isCloud = 1")
    suspend fun getCloudModels(): List<LocalModelEntity>

    @Query("DELETE FROM local_models WHERE isCloud = 1")
    suspend fun clearCloudModels()

    @Query("DELETE FROM local_models")
    suspend fun clearAll()
}

@Dao
interface InferenceAuditDao {
    @Query("SELECT * FROM inference_audit_logs ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentLogsFlow(limit: Int = 500): Flow<List<InferenceAuditLog>>

    @Query("SELECT DISTINCT packageName FROM inference_audit_logs")
    suspend fun packageNames(): List<String>

    @Query("SELECT SUM(promptTokens + completionTokens) FROM inference_audit_logs WHERE packageName = :packageName")
    suspend fun getTotalTokensForApp(packageName: String): Long?

    @Insert
    suspend fun insertLog(log: InferenceAuditLog)

    @Query(
        "SELECT * FROM inference_audit_logs WHERE sessionId = :sessionId AND modality = 'TEXT_LLM' " +
            "AND (routeUsed IS NULL OR routeUsed NOT LIKE 'Tool / %') ORDER BY id ASC",
    )
    suspend fun textTurnsForSession(sessionId: String): List<InferenceAuditLog>

    @Query(
        "DELETE FROM inference_audit_logs WHERE timestamp < :cutoffTimestamp " +
            "AND (routeUsed IS NULL OR routeUsed NOT LIKE 'Tool / %')",
    )
    suspend fun pruneLogsOlderThan(cutoffTimestamp: Long)

    /** Tool-call rows follow [org.bindx.runtime.privacy.AuditRetention.KEY_TOOL_RETENTION_DAYS]. */
    @Query(
        "DELETE FROM inference_audit_logs WHERE timestamp < :cutoffTimestamp AND routeUsed LIKE 'Tool / %'",
    )
    suspend fun pruneToolLogsOlderThan(cutoffTimestamp: Long)

    @Query("DELETE FROM inference_audit_logs")
    suspend fun clearAllLogs()

    /** INSP-02.3: delete individual Inspector turns / sessions. Callers chunk to stay under SQLite's bind limit. */
    @Query("DELETE FROM inference_audit_logs WHERE id IN (:ids)")
    suspend fun deleteLogsByIds(ids: List<Long>)
}

@Dao
interface RecipeWishlistDao {
    @Query("SELECT * FROM recipe_wishlist ORDER BY updatedAtMs DESC")
    fun getAllFlow(): Flow<List<RecipeWishlistEntity>>

    @Query("SELECT * FROM recipe_wishlist WHERE status != 'DISMISSED' ORDER BY updatedAtMs DESC")
    fun getActiveFlow(): Flow<List<RecipeWishlistEntity>>

    @Query("SELECT * FROM recipe_wishlist WHERE packageName = :packageName AND status != 'DISMISSED' ORDER BY updatedAtMs DESC")
    fun getForAppFlow(packageName: String): Flow<List<RecipeWishlistEntity>>

    @Query("SELECT * FROM recipe_wishlist")
    suspend fun getAll(): List<RecipeWishlistEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<RecipeWishlistEntity>)

    @Query("UPDATE recipe_wishlist SET status = :status, updatedAtMs = :updatedAtMs WHERE packageName = :packageName AND groupId = :groupId")
    suspend fun updateStatus(
        packageName: String,
        groupId: String,
        status: String,
        updatedAtMs: Long = System.currentTimeMillis(),
    )

    @Query("DELETE FROM recipe_wishlist WHERE packageName = :packageName AND groupId = :groupId")
    suspend fun delete(
        packageName: String,
        groupId: String,
    )

    @Query("UPDATE recipe_wishlist SET packageName = :newPackageName WHERE packageName = :oldPackageName")
    suspend fun reassignPackage(
        oldPackageName: String,
        newPackageName: String,
    )
}
