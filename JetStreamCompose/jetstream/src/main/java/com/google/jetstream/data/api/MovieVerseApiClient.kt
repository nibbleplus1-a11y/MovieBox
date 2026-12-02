package com.google.jetstream.data.api

import com.google.jetstream.data.entities.Movie
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class ApiFeedCard(
    val subject_id: String = "",
    val title: String = "",
    val cover: String? = null,
    val rating: String? = null,
    val imdb_rating: String? = null,
    val type: String? = null,
    val year: String? = null,
    val genre: String? = null,
    val detail_path: String? = null,
)

@Serializable
data class ApiFeedResponse(
    val trending: List<ApiFeedCard> = emptyList(),
    val cinema: List<ApiFeedCard> = emptyList(),
    val hollywood: List<ApiFeedCard> = emptyList(),
    val bollywood: List<ApiFeedCard> = emptyList(),
    val south_indian: List<ApiFeedCard> = emptyList(),
    val series: List<ApiFeedCard> = emptyList(),
    val anime: List<ApiFeedCard> = emptyList(),
    val asian_drama: List<ApiFeedCard> = emptyList(),
    val top_rated: List<ApiFeedCard> = emptyList(),
    val new_releases: List<ApiFeedCard> = emptyList(),
    val action: List<ApiFeedCard> = emptyList(),
    val scifi: List<ApiFeedCard> = emptyList(),
    val comedy: List<ApiFeedCard> = emptyList(),
    val horror: List<ApiFeedCard> = emptyList(),
)

@Serializable
data class ApiSearchResponse(
    val results: List<ApiFeedCard> = emptyList(),
)

@Serializable
data class ApiDetailResponse(
    val subject_id: String = "",
    val title: String = "",
    val description: String? = null,
    val cover: String? = null,
    val backdrop: String? = null,
    val type: String? = null,
    val genre: String? = null,
    val release_date: String? = null,
    val imdb_rating: String? = null,
    val content_rating: String? = null,
    val duration: String? = null,
    val duration_formatted: String? = null,
    val director: String? = null,
    val cast: String? = null,
    val language: String? = null,
    val detail_path: String? = null,
)

@Serializable
data class ApiStreamItem(
    val url: String = "",
    val quality: String = "",
    val format: String = "MP4",
    val size_mb: Double? = null,
    val codec: String? = null,
    val source: String? = null,
)

@Serializable
data class ApiStreamResponse(
    val subject_id: String = "",
    val title: String? = null,
    val streams: List<ApiStreamItem> = emptyList(),
)

@Serializable
data class ApiCaptionItem(
    val id: String = "",
    val language: String = "English",
    val url: String = "",
    val code: String? = null,
)

@Serializable
data class ApiCaptionsResponse(
    val captions: List<ApiCaptionItem> = emptyList(),
)

@Singleton
class MovieVerseApiClient @Inject constructor() {
    companion object {
        const val BASE_URL = "https://movieverse.click"
    }

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val feedMutex = Mutex()
    private var cachedFeed: ApiFeedResponse? = null
    private var cachedFeedTs: Long = 0L

    fun resolveImageUrl(raw: String?): String {
        if (raw.isNullOrBlank()) {
            return "https://images.unsplash.com/photo-1489599849927-2ee91cede3ba?w=400&q=80"
        }
        val clean = raw.trim()
        if (clean.startsWith("/")) return "$BASE_URL$clean"
        if (clean.contains("aoneroom.com")) {
            return "$BASE_URL/api/image?url=${URLEncoder.encode(clean, "UTF-8")}"
        }
        return clean
    }

    fun resolveCaptionUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val clean = raw.trim()
        return if (clean.startsWith("http://") || clean.startsWith("https://")) {
            "$BASE_URL/api/proxy/caption?url=${URLEncoder.encode(clean, "UTF-8")}"
        } else {
            "$BASE_URL$clean"
        }
    }

    fun ApiFeedCard.toMovieEntity(): Movie {
        val meta = listOfNotNull(
            year?.takeIf { it.isNotBlank() },
            type?.takeIf { it.isNotBlank() },
            genre?.takeIf { it.isNotBlank() }
        ).joinToString(" • ")
        return Movie(
            id = subject_id,
            videoUri = "",
            subtitleUri = null,
            posterUri = resolveImageUrl(cover),
            name = title,
            description = meta.ifBlank { "Stream in HD on MovieVerse" }
        )
    }

    private suspend fun getRaw(path: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$BASE_URL$path")
            .header("Accept", "application/json")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
            resp.body?.string() ?: "{}"
        }
    }

    suspend fun getFeed(forceRefresh: Boolean = false): ApiFeedResponse = feedMutex.withLock {
        val now = System.currentTimeMillis()
        val existing = cachedFeed
        if (!forceRefresh && existing != null && (now - cachedFeedTs) < 5 * 60 * 1000L) {
            return existing
        }
        val body = getRaw("/api/feed")
        val parsed = json.decodeFromString<ApiFeedResponse>(body)
        cachedFeed = parsed
        cachedFeedTs = now
        return parsed
    }

    suspend fun search(query: String): List<ApiFeedCard> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val body = getRaw("/search?q=$encoded")
        return json.decodeFromString<ApiSearchResponse>(body).results
    }

    suspend fun getDetail(subjectId: String): ApiDetailResponse {
        val body = getRaw("/detail/$subjectId")
        return json.decodeFromString<ApiDetailResponse>(body)
    }

    suspend fun getStreams(subjectId: String, se: Int = 0, ep: Int = 0): ApiStreamResponse {
        val body = getRaw("/api/stream/$subjectId?se=$se&ep=$ep")
        return json.decodeFromString<ApiStreamResponse>(body)
    }

    suspend fun getCaptions(subjectId: String, se: Int = 0, ep: Int = 0): ApiCaptionsResponse {
        val body = getRaw("/api/stream/$subjectId/captions?se=$se&ep=$ep")
        return json.decodeFromString<ApiCaptionsResponse>(body)
    }
}
