package org.bindx.runtime.ui.models

import android.content.SharedPreferences
import org.bindx.runtime.common.FavoriteBook
import org.bindx.runtime.common.ModalityFavorites

/** Favorite slots live in the tuning prefs the daemon already keeps. There is no second store. */
object ModalityFavoriteStore {
    const val PREF_KEY = "modality_favorites"

    fun read(prefs: SharedPreferences): FavoriteBook = ModalityFavorites.decode(prefs.getString(PREF_KEY, null).orEmpty())

    fun write(prefs: SharedPreferences, book: FavoriteBook) {
        prefs.edit().putString(PREF_KEY, ModalityFavorites.encode(book)).apply()
    }
}
