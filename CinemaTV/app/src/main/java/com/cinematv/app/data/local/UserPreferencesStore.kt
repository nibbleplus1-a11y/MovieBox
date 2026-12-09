package com.cinematv.app.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.cinematv.app.data.model.CinemaItem
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.cinemaDataStore by preferencesDataStore(name = "cinematv_prefs")

class UserPreferencesStore(private val context: Context) {
    private val gson = Gson()
    private val watchlistKey = stringPreferencesKey("watchlist_json")
    private val historyKey = stringPreferencesKey("continue_watching_json")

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

    private fun parseList(raw: String?): List<CinemaItem> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val type = object : TypeToken<List<CinemaItem>>() {}.type
            gson.fromJson<List<CinemaItem>>(raw, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }
}
