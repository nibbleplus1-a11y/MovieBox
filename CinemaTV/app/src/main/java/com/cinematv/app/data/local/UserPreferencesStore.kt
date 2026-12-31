package com.cinematv.app.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.cinematv.app.data.model.CinemaItem
import com.google.gson.Gson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.cinemaDataStore by preferencesDataStore(name = "cinematv_prefs")

class UserPreferencesStore(private val context: Context) {
    private val gson = Gson()
    private val watchlistKey = stringPreferencesKey("watchlist_json")
    private val historyKey = stringPreferencesKey("continue_watching_json")
    private val subColorKey = intPreferencesKey("sub_color_idx")
    private val subBgKey = intPreferencesKey("sub_bg_idx")
    private val subSizeKey = intPreferencesKey("sub_size_idx")
    private val subOffsetMsKey = intPreferencesKey("sub_offset_ms")
    private val syncTokenKey = stringPreferencesKey("sync_bearer_token")
    private val syncDisplayNameKey = stringPreferencesKey("sync_display_name")
    private val syncEmailKey = stringPreferencesKey("sync_email")

    data class SyncSession(
        val token: String = "",
        val displayName: String = "",
        val email: String = "",
    )

    val syncSessionFlow: Flow<SyncSession> = context.cinemaDataStore.data.map { prefs ->
        SyncSession(
            token = prefs[syncTokenKey].orEmpty(),
            displayName = prefs[syncDisplayNameKey].orEmpty(),
            email = prefs[syncEmailKey].orEmpty(),
        )
    }

    suspend fun saveSyncSession(token: String, displayName: String, email: String) {
        context.cinemaDataStore.edit { prefs ->
            prefs[syncTokenKey] = token
            prefs[syncDisplayNameKey] = displayName
            prefs[syncEmailKey] = email
        }
    }

    suspend fun clearSyncSession() {
        context.cinemaDataStore.edit { prefs ->
            prefs.remove(syncTokenKey)
            prefs.remove(syncDisplayNameKey)
            prefs.remove(syncEmailKey)
        }
    }

    data class SubtitlePrefs(
        val colorIndex: Int = 0,
        val bgIndex: Int = 0,
        val sizeIndex: Int = 1,
        val offsetMs: Int = 0,
    )

    val subtitlePrefsFlow: Flow<SubtitlePrefs> = context.cinemaDataStore.data.map { prefs ->
        SubtitlePrefs(
            colorIndex = (prefs[subColorKey] ?: 0).coerceIn(0, 3),
            bgIndex = (prefs[subBgKey] ?: 0).coerceIn(0, 2),
            sizeIndex = (prefs[subSizeKey] ?: 1).coerceIn(0, 2),
            offsetMs = (prefs[subOffsetMsKey] ?: 0).coerceIn(-5000, 5000),
        )
    }

    suspend fun saveSubtitlePrefs(colorIndex: Int, bgIndex: Int, sizeIndex: Int, offsetMs: Int) {
        context.cinemaDataStore.edit { prefs ->
            prefs[subColorKey] = colorIndex.coerceIn(0, 3)
            prefs[subBgKey] = bgIndex.coerceIn(0, 2)
            prefs[subSizeKey] = sizeIndex.coerceIn(0, 2)
            prefs[subOffsetMsKey] = offsetMs.coerceIn(-5000, 5000)
        }
    }

    val watchlistFlow: Flow<List<CinemaItem>> = context.cinemaDataStore.data.map { prefs ->
        parseList(prefs[watchlistKey])
    }

    val continueWatchingFlow: Flow<List<CinemaItem>> = context.cinemaDataStore.data.map { prefs ->
        parseList(prefs[historyKey])
    }

    suspend fun toggleWatchlist(item: CinemaItem): Boolean {
        var added = false
        context.cinemaDataStore.edit { prefs ->
            val current = parseList(prefs[watchlistKey]).toMutableList()
            val idx = current.indexOfFirst { it.id == item.id }
            if (idx >= 0) {
                current.removeAt(idx)
                added = false
            } else {
                current.add(0, item)
                added = true
            }
            prefs[watchlistKey] = gson.toJson(current)
        }
        return added
    }

    suspend fun saveWatchProgress(item: CinemaItem) {
        context.cinemaDataStore.edit { prefs ->
            val current = parseList(prefs[historyKey]).toMutableList()
            current.removeAll { it.id == item.id }
            if (item.progressRatio < 0.96f) {
                current.add(0, item)
            }
            val trimmed = current.take(15)
            prefs[historyKey] = gson.toJson(trimmed)
        }
    }

    suspend fun removeFromContinueWatching(subjectId: String) {
        context.cinemaDataStore.edit { prefs ->
            val current = parseList(prefs[historyKey]).toMutableList()
            current.removeAll { it.id == subjectId }
            prefs[historyKey] = gson.toJson(current)
        }
    }

    suspend fun replaceWatchlist(items: List<CinemaItem>) {
        context.cinemaDataStore.edit { prefs ->
            prefs[watchlistKey] = gson.toJson(items.take(100))
        }
    }

    suspend fun replaceContinueWatching(items: List<CinemaItem>) {
        context.cinemaDataStore.edit { prefs ->
            prefs[historyKey] = gson.toJson(items.take(15))
        }
    }

    private fun parseList(raw: String?): List<CinemaItem> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            gson.fromJson(raw, Array<CinemaItem>::class.java)?.toList() ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }
}
