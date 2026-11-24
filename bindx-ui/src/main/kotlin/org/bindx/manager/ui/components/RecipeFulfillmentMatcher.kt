package org.bindx.manager.ui.components

import org.bindx.core.Modality
import org.bindx.core.ModelTier
import org.bindx.manager.ui.model.CatalogModel
import org.json.JSONArray
import org.json.JSONObject

data class WishlistGroupRequest(
    val packageName: String = "",
    val callingAppName: String = "",
    val groupId: String = "default",
    val requiredModality: String = Modality.TEXT_LLM,
    val minTier: String = ModelTier.NANO,
    val family: String = "",
    val testedModelIds: List<String> = emptyList(),
    val purpose: String = "",
)

data class MatchedRecipeCandidate(
    val model: CatalogModel,
    val isTestedPriority: Boolean,
    val isInstalled: Boolean,
)

data class MatchedRecipeGroup(
    val request: WishlistGroupRequest,
    val candidates: List<MatchedRecipeCandidate>,
)

/**
 * Ephemeral matcher for `FULFILL_RECIPE` deep links from BindX Service (AST-04.2).
 * Searches `model_catalog.json` for priority-ordered `testedModelIds` + SoC-compatible matches.
 */
object RecipeFulfillmentMatcher {

    fun parseWishlistPayload(rawJson: String?): List<WishlistGroupRequest> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(rawJson)
            val fallbackApp = root.optString("callingAppName", "BindX")
            val groups = root.optJSONArray("groups") ?: JSONArray()
            val parsed = buildList {
                for (i in 0 until groups.length()) {
                    val obj = groups.optJSONObject(i) ?: continue
                    val tested = mutableListOf<String>()
                    val testedArr = obj.optJSONArray("testedModelIds")
                    if (testedArr != null) {
                        for (j in 0 until testedArr.length()) {
                            testedArr.optString(j).trim().takeIf { it.isNotEmpty() }?.let { tested.add(it) }
                        }
                    }
                    add(
                        WishlistGroupRequest(
                            packageName = obj.optString("packageName", ""),
                            callingAppName = obj.optString("callingAppName", fallbackApp),
                            groupId = obj.optString("groupId", "g_$i"),
                            requiredModality = obj.optString("requiredModality", Modality.TEXT_LLM),
                            minTier = obj.optString("minTier", ModelTier.NANO),
                            family = obj.optString("family", ""),
                            testedModelIds = tested,
                            purpose = obj.optString("purpose", ""),
                        ),
                    )
                }
            }
            val consolidated = linkedMapOf<Pair<String, String>, WishlistGroupRequest>()
            for (group in parsed) {
                val key = group.requiredModality.trim().uppercase() to group.minTier.trim().uppercase()
                val prev = consolidated[key]
                if (prev == null) {
                    consolidated[key] = group
                } else {
                    consolidated[key] = prev.copy(
                        callingAppName = prev.callingAppName.ifBlank { group.callingAppName },
                        family = prev.family.ifBlank { group.family },
                        purpose = prev.purpose.ifBlank { group.purpose },
                        testedModelIds = (prev.testedModelIds + group.testedModelIds).distinct(),
                    )
                }
            }
            consolidated.values.toList()
        }.getOrDefault(emptyList())
    }

    fun matchGroups(
        groups: List<WishlistGroupRequest>,
        catalog: List<CatalogModel>,
        installedModelIds: Set<String> = emptySet(),
        deviceSoc: String? = null,
    ): List<MatchedRecipeGroup> {
        val socCompatible = catalog.filter { model ->
            val reqSoc = model.targetSoc?.trim().orEmpty()
            reqSoc.isEmpty() || deviceSoc.isNullOrBlank() || reqSoc.equals(deviceSoc.trim(), ignoreCase = true)
        }

        return groups.map { group ->
            val seenIds = mutableSetOf<String>()
            val candidates = mutableListOf<MatchedRecipeCandidate>()

            // 1. Priority-ordered testedModelIds
            for (testedId in group.testedModelIds) {
                val match = socCompatible.firstOrNull { it.id.equals(testedId, ignoreCase = true) }
                if (match != null && seenIds.add(match.id)) {
                    candidates.add(
                        MatchedRecipeCandidate(
                            model = match,
                            isTestedPriority = true,
                            isInstalled = installedModelIds.any { it.equals(match.id, ignoreCase = true) },
                        ),
                    )
                }
            }

            // 2. SoC-compatible catalog models matching modality + optional family/tier
            val modalityMatches = socCompatible.filter { model ->
                model.id !in seenIds &&
                    matchesModality(model.modalityCode, group.requiredModality) &&
                    (group.family.isBlank() || model.id.contains(group.family, ignoreCase = true) || model.name.contains(group.family, ignoreCase = true)) &&
                    (ModelTier.rank(group.minTier) <= 1 || ModelTier.satisfies(model.tier, group.minTier))
            }
            for (model in modalityMatches) {
                if (seenIds.add(model.id)) {
                    candidates.add(
                        MatchedRecipeCandidate(
                            model = model,
                            isTestedPriority = false,
                            isInstalled = installedModelIds.any { it.equals(model.id, ignoreCase = true) },
                        ),
                    )
                }
            }

            MatchedRecipeGroup(request = group, candidates = candidates)
        }
    }

    private fun matchesModality(catalogModality: String, requestedModality: String): Boolean {
        val cat = catalogModality.trim().uppercase()
        val req = requestedModality.trim().uppercase()
        if (cat == req) return true
        if (req in listOf(Modality.TEXT_LLM, "TEXT") && cat in listOf(Modality.TEXT_LLM, "TEXT", Modality.VISION)) return true
        return false
    }
}
