package org.bindx.chat.engine

import org.bindx.chat.ui.components.ModelOption
import org.bindx.runtime.common.FavoriteBook
import org.bindx.runtime.common.ModalityFavorites
import org.bindx.runtime.common.ui.ModalityTags

/** Empty-slot order: local favorite, then provider favorites, then the list's existing order. */
object ModalityFirstPick {
    fun ordered(models: List<ModelOption>, modality: String): List<ModelOption> {
        val book = bookOf(models)
        return ModalityFavorites.orderFavoritesFirst(
            rows = models,
            modality = modality,
            favorites = book,
            id = { it.id },
            source = { ModalityFavorites.sourceKey(it.id, isCloud = it.isCloud) },
            providerName = { it.providerName },
            available = { ModalityFavorites.pickable(it.isCloud, it.isAvailable, it.classificationError) },
        )
    }

    fun isFavorite(model: ModelOption, modality: String): Boolean {
        val key = ModalityTags.canonical(modality) ?: return false
        return model.favoriteModalities.split(',', ';', '|').any { ModalityTags.canonical(it) == key }
    }

    private fun bookOf(models: List<ModelOption>): FavoriteBook {
        var book = FavoriteBook()
        models.forEach { model ->
            val source = ModalityFavorites.sourceKey(model.id, isCloud = model.isCloud)
            model.favoriteModalities.split(',', ';', '|').forEach { tag ->
                book = book.set(tag, source, model.id)
            }
        }
        return book
    }
}
