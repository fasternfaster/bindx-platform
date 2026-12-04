package org.bindx.runtime.service

import org.bindx.core.AiRecipe
import org.bindx.core.AiRecipeGroup
import org.bindx.core.ModelConstraint
import org.bindx.core.RecipeGroupResolution
import org.bindx.core.RecipeResolution
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.data.db.RecipeWishlistDao
import org.bindx.runtime.data.db.RecipeWishlistEntity
import org.bindx.runtime.data.db.WishlistStatus
import org.json.JSONArray
import org.json.JSONObject

/**
 * Manages BindX Service's persistent Recipe Wishlist (AST-04.2).
 */
object RecipeWishlistManager {
    const val USER_WISHLIST_PACKAGE = "wishlist:user"
    const val USER_WISHLIST_NAME = "Saved Wishlist"
    private val SYNTHETIC_GROUP_REGEX = Regex("^g\\d+$")

    data class RegistrationOutput(
        val resolution: RecipeResolution,
        val upserts: List<RecipeWishlistEntity>,
    )

    fun buildUserWishlistEntity(
        source: RecipeWishlistEntity,
        modelLabel: String,
        nowMs: Long = System.currentTimeMillis(),
    ): RecipeWishlistEntity {
        val cleanLabel = modelLabel.trim()
        val testedCsv = if (cleanLabel == "Any matching model") "" else cleanLabel
        return RecipeWishlistEntity(
            packageName = USER_WISHLIST_PACKAGE,
            callingAppName = USER_WISHLIST_NAME,
            groupId = "user:${source.requiredModality}:${cleanLabel.lowercase()}",
            requiredModality = source.requiredModality,
            minTier = source.minTier,
            minContext = source.minContext,
            maxSizeBytes = source.maxSizeBytes,
            family = source.family,
            testedModelIdsCsv = testedCsv,
            purpose = source.purpose,
            status = WishlistStatus.WISHLISTED,
            matchedModelId = null,
            createdAtMs = nowMs,
            updatedAtMs = nowMs,
        )
    }

    fun evaluateRegistration(
        packageName: String,
        recipe: AiRecipe,
        existingRows: List<RecipeWishlistEntity>,
        availableModels: List<LocalModelEntity>,
        effectiveContext: (LocalModelEntity) -> Int = { it.contextWindow },
        nowMs: Long = System.currentTimeMillis(),
    ): RegistrationOutput {
        val existingByGroup = existingRows
            .filter { it.packageName == packageName }
            .associateBy { it.groupId }

        val groupResolutions = mutableListOf<RecipeGroupResolution>()
        val upserts = mutableListOf<RecipeWishlistEntity>()

        for (group in recipe.groups) {
            val strict = ModelAssignmentResolver.resolve(
                models = availableModels,
                constraint = group.toModelConstraint(allowFallback = false),
                effectiveContext = effectiveContext,
            )
            val offered = if (strict.assigned != null) {
                strict
            } else {
                ModelAssignmentResolver.resolve(
                    models = availableModels,
                    constraint = group.toModelConstraint(allowFallback = true),
                    effectiveContext = effectiveContext,
                )
            }
            val satisfied = strict.entity != null
            groupResolutions.add(
                RecipeGroupResolution(
                    groupId = group.groupId,
                    requiredModality = group.requiredModality,
                    satisfied = satisfied,
                    assigned = offered.assigned,
                ),
            )

            val prev = existingByGroup[group.groupId]
            val shouldRecordFirstStartMet = prev == null && satisfied && group.testedModelIds.isNotEmpty()
            val nextStatus = when {
                prev?.status == WishlistStatus.DISMISSED -> WishlistStatus.DISMISSED
                prev?.status == WishlistStatus.WISHLISTED && !satisfied -> WishlistStatus.WISHLISTED
                !satisfied -> WishlistStatus.UNMET
                prev != null -> prev.status
                shouldRecordFirstStartMet -> WishlistStatus.MET
                else -> null
            }

            if (nextStatus != null) {
                upserts.add(
                    RecipeWishlistEntity(
                        packageName = packageName,
                        callingAppName = recipe.callingAppName.ifBlank { packageName },
                        groupId = group.groupId,
                        requiredModality = group.requiredModality,
                        minTier = group.minTier,
                        minContext = group.minContext,
                        maxSizeBytes = group.maxSizeBytes,
                        family = group.family.orEmpty(),
                        testedModelIdsCsv = group.testedModelIds.joinToString(","),
                        purpose = group.purpose,
                        status = nextStatus,
                        matchedModelId = strict.entity?.modelId,
                        createdAtMs = prev?.createdAtMs ?: nowMs,
                        updatedAtMs = nowMs,
                    ),
                )
            }
        }

        return RegistrationOutput(RecipeResolution(groupResolutions), upserts)
    }

    suspend fun registerRecipe(
        dao: RecipeWishlistDao,
        packageName: String,
        recipe: AiRecipe,
        availableModels: List<LocalModelEntity>,
        effectiveContext: (LocalModelEntity) -> Int = { it.contextWindow },
    ): RecipeResolution {
        val existing = dao.getAll()
        val existingNamedModalities = existing
            .filter { it.packageName == packageName && !SYNTHETIC_GROUP_REGEX.matches(it.groupId) }
            .map { it.requiredModality.uppercase() }
            .toSet()
        val filteredRecipe = if (existingNamedModalities.isEmpty()) {
            recipe
        } else {
            recipe.copy(
                groups = recipe.groups.filterNot { group ->
                    SYNTHETIC_GROUP_REGEX.matches(group.groupId) &&
                        group.requiredModality.uppercase() in existingNamedModalities
                },
            )
        }
        val incomingGroupIds = filteredRecipe.groups.map { it.groupId }.toSet()
        val incomingModalities = filteredRecipe.groups.map { it.requiredModality.uppercase() }.toSet()
        val staleReferrerRows = existing.filter { row ->
            row.packageName == packageName &&
                SYNTHETIC_GROUP_REGEX.matches(row.groupId) &&
                row.groupId !in incomingGroupIds &&
                row.requiredModality.uppercase() in incomingModalities
        }
        val dismissedModalities = staleReferrerRows
            .filter { it.status == WishlistStatus.DISMISSED }
            .map { it.requiredModality.uppercase() }
            .toSet()

        val output = evaluateRegistration(
            packageName = packageName,
            recipe = filteredRecipe,
            existingRows = existing,
            availableModels = availableModels,
            effectiveContext = effectiveContext,
        )
        val mergedUpserts = output.upserts.map { entity ->
            if (entity.requiredModality.uppercase() in dismissedModalities && entity.status != WishlistStatus.MET) {
                entity.copy(status = WishlistStatus.DISMISSED)
            } else {
                entity
            }
        }
        for (stale in staleReferrerRows) {
            dao.delete(packageName, stale.groupId)
        }
        if (mergedUpserts.isNotEmpty()) {
            dao.upsertAll(mergedUpserts)
        }
        return output.resolution
    }

    /**
     * Automatically removes any `UNMET` or `WISHLISTED` wishlist items now satisfied by [indexedModels] (AST-04.2).
     */
    suspend fun reconcileWithIndexedModels(
        dao: RecipeWishlistDao,
        indexedModels: List<LocalModelEntity>,
        effectiveContext: (LocalModelEntity) -> Int = { it.contextWindow },
    ) {
        val available = indexedModels.filter { it.isAvailable }
        if (available.isEmpty()) return
        val rows = dao.getAll()
        for (row in rows) {
            if (row.status != WishlistStatus.UNMET && row.status != WishlistStatus.WISHLISTED) continue
            val testedIds = row.testedModelIdsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val constraint = ModelConstraint(
                modality = row.requiredModality,
                family = row.family.takeIf { it.isNotBlank() },
                minContext = row.minContext,
                maxSizeBytes = row.maxSizeBytes,
                minTier = row.minTier,
                testedModelIds = testedIds,
                allowFallback = false,
            )
            val match = ModelAssignmentResolver.resolve(available, constraint, effectiveContext)
            if (match.entity != null) {
                dao.delete(row.packageName, row.groupId)
            }
        }
    }

    suspend fun reassignPackageCleanly(
        dao: RecipeWishlistDao,
        oldPackageName: String,
        newPackageName: String,
    ) {
        if (oldPackageName == newPackageName) return
        val all = dao.getAll()
        val oldRows = all.filter { it.packageName == oldPackageName }
        if (oldRows.isEmpty()) return
        val targetRows = all.filter { it.packageName == newPackageName }
        val targetGroupIds = targetRows.map { it.groupId }.toSet()
        val targetModalities = targetRows.map { it.requiredModality.uppercase() }.toSet()
        val toInsert = mutableListOf<RecipeWishlistEntity>()
        for (oldRow in oldRows) {
            val isDuplicate = oldRow.groupId in targetGroupIds ||
                (SYNTHETIC_GROUP_REGEX.matches(oldRow.groupId) && oldRow.requiredModality.uppercase() in targetModalities)
            if (!isDuplicate) {
                toInsert.add(oldRow.copy(packageName = newPackageName))
            }
            dao.delete(oldPackageName, oldRow.groupId)
        }
        if (toInsert.isNotEmpty()) {
            dao.upsertAll(toInsert)
        }
    }

    /**
     * Builds the ephemeral JSON payload sent to Model Manager via `EXTRA_WISHLIST_PAYLOAD` (AST-04.2).
     */
    fun buildManagerFulfillPayload(items: List<RecipeWishlistEntity>): String {
        val consolidated = linkedMapOf<Pair<String, String>, RecipeWishlistEntity>()
        for (item in items) {
            val key = item.requiredModality.trim().uppercase() to item.minTier.trim().uppercase()
            val prev = consolidated[key]
            if (prev == null) {
                consolidated[key] = item
            } else {
                val mergedTested = (testedModelIdsOf(prev) + testedModelIdsOf(item)).distinct()
                consolidated[key] = prev.copy(
                    callingAppName = prev.callingAppName.ifBlank { item.callingAppName },
                    family = prev.family.ifBlank { item.family },
                    purpose = prev.purpose.ifBlank { item.purpose },
                    minContext = maxOf(prev.minContext, item.minContext),
                    maxSizeBytes = if (prev.maxSizeBytes > 0L) prev.maxSizeBytes else item.maxSizeBytes,
                    testedModelIdsCsv = mergedTested.joinToString(","),
                )
            }
        }
        val groupsArray = JSONArray()
        for (item in consolidated.values) {
            val tested = testedModelIdsOf(item)
            groupsArray.put(
                JSONObject().apply {
                    put("packageName", item.packageName)
                    put("callingAppName", item.callingAppName)
                    put("groupId", item.groupId)
                    put("requiredModality", item.requiredModality)
                    put("minTier", item.minTier)
                    put("minContext", item.minContext)
                    put("maxSizeBytes", item.maxSizeBytes)
                    if (item.family.isNotBlank()) put("family", item.family)
                    put("testedModelIds", JSONArray(tested))
                    put("purpose", item.purpose)
                },
            )
        }
        return JSONObject().apply {
            put("callingAppName", consolidated.values.firstOrNull()?.callingAppName ?: "BindX")
            put("groups", groupsArray)
        }.toString()
    }

    fun testedModelIdsOf(item: RecipeWishlistEntity): List<String> =
        item.testedModelIdsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    suspend fun dismissAll(
        dao: RecipeWishlistDao,
        items: List<RecipeWishlistEntity>,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        for (item in items) {
            if (item.packageName == USER_WISHLIST_PACKAGE) {
                dao.delete(item.packageName, item.groupId)
            } else {
                dao.updateStatus(item.packageName, item.groupId, WishlistStatus.DISMISSED, nowMs)
            }
        }
    }
}
