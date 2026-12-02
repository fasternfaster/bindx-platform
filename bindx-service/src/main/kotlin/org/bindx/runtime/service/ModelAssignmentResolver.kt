package org.bindx.runtime.service

import org.bindx.core.Modality
import org.bindx.core.ModelAssigned
import org.bindx.core.ModelConstraint
import org.bindx.core.ModelMatch
import org.bindx.core.ModelTier
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.data.db.LocalModelEntity

/**
 * Resolves a [ModelConstraint] against available user-permitted models (AST-05.1).
 *
 * Candidates are expected to be pre-filtered for caller Web API access (SEC-04.7) and
 * ordered by `AST-05.11` favorite priority (local favorite -> connected provider favorites -> rest).
 *
 * `allowFallback` defaults to `true`, returning [ModelMatch.FALLBACK] when no model meets all
 * filters; setting `allowFallback = false` refuses with an error instead.
 */
object ModelAssignmentResolver {
    data class Result(
        val entity: LocalModelEntity?,
        val assigned: ModelAssigned?,
        val error: String?,
    )

    fun resolve(
        models: List<LocalModelEntity>,
        constraint: ModelConstraint,
        effectiveContext: (LocalModelEntity) -> Int = { it.contextWindow },
    ): Result {
        val modalityMatches = models.filter { matchesModality(it, constraint.modality) }
        if (modalityMatches.isEmpty()) {
            return Result(null, null, "No available model supports modality '${constraint.modality}'.")
        }

        // 1. EXACT: priority-ordered testedModelIds
        for (testedId in constraint.testedModelIds) {
            val cleanId = testedId.trim()
            if (cleanId.isEmpty()) continue
            val exact = modalityMatches.firstOrNull { it.modelId.equals(cleanId, ignoreCase = true) }
            if (exact != null) {
                return Result(exact, exact.toAssigned(ModelMatch.EXACT, effectiveContext(exact)), null)
            }
        }

        // 2. FILTER: first candidate in favorite order matching all constraints
        val filtered = modalityMatches.firstOrNull { m ->
            matchesFilter(m, constraint, effectiveContext(m))
        }
        if (filtered != null) {
            return Result(filtered, filtered.toAssigned(ModelMatch.FILTER, effectiveContext(filtered)), null)
        }

        // 3. FALLBACK (default allowFallback = true)
        if (constraint.allowFallback) {
            val fallback = modalityMatches.first()
            return Result(fallback, fallback.toAssigned(ModelMatch.FALLBACK, effectiveContext(fallback)), null)
        }

        return Result(null, null, "No model satisfies constraints for '${constraint.modality}'.")
    }

    internal fun matchesModality(model: LocalModelEntity, requestedModality: String): Boolean {
        val target = requestedModality.trim().uppercase()
        if (target.isEmpty()) return false
        val canonicalTarget = ModalityTags.canonical(target) ?: target
        val isTextRequest = canonicalTarget == Modality.TEXT_LLM

        val primaryStatus = ModalityTags.statusOf(model.modality)
        if (primaryStatus == ModalityTags.ModalityStatus.CONFIRMED &&
            (model.modality.equals(target, ignoreCase = true) || ModalityTags.canonical(model.modality) == canonicalTarget)
        ) {
            return true
        }

        val csvTags = model.modalitiesCsv.split(',', ';', '|').map { it.trim() }.filter { it.isNotEmpty() }
        val allTokens = (listOf(model.modality.trim()) + csvTags).filter { it.isNotEmpty() }
        if (allTokens.isNotEmpty() && allTokens.all { it.equals("MULTIMODAL", ignoreCase = true) }) {
            return canonicalTarget == Modality.TEXT_LLM || canonicalTarget == Modality.VISION
        }

        val statuses = ModalityTags.statuses(model.modality, model.modalitiesCsv)
        if (statuses[canonicalTarget] == ModalityTags.ModalityStatus.CONFIRMED) {
            return true
        }

        if (isTextRequest && statuses[Modality.TEXT_LLM] == ModalityTags.ModalityStatus.CONFIRMED) {
            return true
        }

        return csvTags.any {
            ModalityTags.statusOf(it) == ModalityTags.ModalityStatus.CONFIRMED &&
                it.uppercase() == target
        }
    }

    private fun matchesFilter(
        model: LocalModelEntity,
        constraint: ModelConstraint,
        ctx: Int,
    ): Boolean {
        val reqFamily = constraint.family?.trim()
        if (!reqFamily.isNullOrEmpty() && !model.family.equals(reqFamily, ignoreCase = true)) {
            return false
        }
        val reqTierRank = ModelTier.rank(constraint.minTier)
        if (reqTierRank > ModelTier.rank(ModelTier.NANO)) {
            if (!ModelTier.satisfies(model.tier, constraint.minTier)) {
                return false
            }
        }
        if (constraint.minContext > 0 && ctx < constraint.minContext) {
            return false
        }
        if (constraint.maxSizeBytes > 0L && model.sizeBytes > 0L && model.sizeBytes > constraint.maxSizeBytes) {
            return false
        }
        return true
    }

    private fun LocalModelEntity.toAssigned(match: String, ctx: Int): ModelAssigned = ModelAssigned(
        match = match,
        modelId = modelId,
        displayName = displayName,
        family = family,
        tier = tier,
        contextWindow = ctx,
    )
}
