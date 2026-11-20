package org.bindx.runtime.common

import java.util.Locale
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.webApiLivenessSucceeded

/**
 * One favorite per modality per source (`AST-05.11`).
 * [LOCAL_SOURCE] is an installed on-device model. Any other source is a provider id.
 * Setting a slot replaces only that modality and that source.
 */
object ModalityFavorites {
    const val LOCAL_SOURCE = "local"

    /** Unit separator. Model ids are file names or `webapi://` URIs, which do not contain it. */
    private const val SEP = '\u001f'

    fun sourceKey(modelId: String, fileUri: String = modelId, isCloud: Boolean = false): String {
        val endpoint = WebApiModelIds.endpointId(fileUri) ?: WebApiModelIds.endpointId(modelId)
        if (endpoint != null) return endpoint
        if (isCloud || WebApiModelIds.isWebApiUri(fileUri) || WebApiModelIds.isWebApiUri(modelId)) return "api"
        return LOCAL_SOURCE
    }

    /** A disabled model, a missing check, or a disconnected provider is not a choice. */
    fun pickable(isCloud: Boolean, isAvailable: Boolean, error: String?): Boolean = if (isCloud) webApiLivenessSucceeded(isAvailable, error) else isAvailable

    fun encode(book: FavoriteBook): String = book.slots.joinToString("\n") { slot ->
        listOf(slot.modality, slot.source, slot.modelId).joinToString(SEP.toString())
    }

    fun decode(raw: String): FavoriteBook {
        var book = FavoriteBook()
        raw.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val parts = line.split(SEP, limit = 3)
            if (parts.size == 3) book = book.set(parts[0], parts[1], parts[2])
        }
        return book
    }

    /**
     * Local favorite, then connected-provider favorites by provider name, then [rows] in their existing order.
     * An unavailable favorite is left out. A favorite whose model is not in [rows] is not inserted.
     */
    fun <T> orderFavoritesFirst(
        rows: List<T>,
        modality: String,
        favorites: FavoriteBook,
        id: (T) -> String,
        source: (T) -> String,
        providerName: (T) -> String,
        available: (T) -> Boolean,
    ): List<T> {
        data class Mark(val index: Int, val row: T, val id: String, val source: String, val providerName: String, val available: Boolean)
        val marked = rows.mapIndexed { index, row ->
            Mark(index, row, id(row), source(row), providerName(row), available(row))
        }
        fun isFavorite(mark: Mark): Boolean = favorites.modelId(modality, mark.source) == mark.id
        val local = marked.firstOrNull { it.source == LOCAL_SOURCE && isFavorite(it) && it.available }
        val providers = marked
            .filter { it.source != LOCAL_SOURCE && isFavorite(it) && it.available }
            .sortedWith(compareBy({ it.providerName.lowercase(Locale.US) }, { it.source }, { it.index }))
        val promoted = buildSet {
            if (local != null) add(local.source to local.id)
            providers.forEach { add(it.source to it.id) }
        }
        val rest = marked.filter { mark ->
            val key = mark.source to mark.id
            key !in promoted && !(isFavorite(mark) && !mark.available)
        }
        return listOfNotNull(local?.row) + providers.map { it.row } + rest.map { it.row }
    }
}

data class FavoriteSlot(val modality: String, val source: String, val modelId: String)

data class FavoriteBook(val slots: List<FavoriteSlot> = emptyList()) {
    fun modelId(modality: String, source: String): String? {
        val key = ModalityTags.canonical(modality) ?: return null
        return slots.firstOrNull { it.modality == key && it.source == source }?.modelId
    }

    fun modalitiesFor(modelId: String, source: String): List<String> = slots
        .filter { it.modelId == modelId && it.source == source }
        .map { it.modality }

    /** Replaces the previous model for this modality and source. Other slots stay. */
    fun set(modality: String, source: String, modelId: String): FavoriteBook {
        val key = ModalityTags.canonical(modality) ?: return this
        val src = source.trim()
        val id = modelId.trim()
        if (src.isEmpty() || id.isEmpty()) return this
        val rest = slots.filterNot { it.modality == key && it.source == src }
        return FavoriteBook(rest + FavoriteSlot(key, src, id))
    }

    /** Removes only this modality for this source. */
    fun clear(modality: String, source: String): FavoriteBook {
        val key = ModalityTags.canonical(modality) ?: return this
        val next = slots.filterNot { it.modality == key && it.source == source }
        return if (next.size == slots.size) this else FavoriteBook(next)
    }
}
