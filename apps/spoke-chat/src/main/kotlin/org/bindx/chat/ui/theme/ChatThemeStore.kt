package org.bindx.chat.ui.theme

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.chatThemeDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "spoke_chat_theme",
)

class ChatThemeStore(private val context: Context) {
    private val selectedThemeIdKey = stringPreferencesKey("selected_theme_id")

    val selectedThemeIdFlow: Flow<String?> = context.chatThemeDataStore.data
        .catch { err ->
            if (err is IOException) {
                emit(emptyPreferences())
            } else {
                throw err
            }
        }
        .map { prefs -> prefs[selectedThemeIdKey] }

    suspend fun setSelectedThemeId(themeId: String) {
        context.chatThemeDataStore.edit { prefs ->
            prefs[selectedThemeIdKey] = themeId
        }
    }
}
