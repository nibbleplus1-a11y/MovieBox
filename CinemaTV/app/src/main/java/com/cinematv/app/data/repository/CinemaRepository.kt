package com.cinematv.app.data.repository

import com.cinematv.app.data.local.UserPreferencesStore
import com.cinematv.app.data.model.CardDto
import com.cinematv.app.data.model.CinemaDetail
import com.cinematv.app.data.model.CinemaItem
import com.cinematv.app.data.model.CinemaShelf
import com.cinematv.app.data.model.DubTrack
import com.cinematv.app.data.model.EpisodeInfo
import com.cinematv.app.data.model.FeedResponseDto
import com.cinematv.app.data.model.PlaybackBundle
import com.cinematv.app.data.model.SeasonInfo
import com.cinematv.app.data.model.StreamOption
import com.cinematv.app.data.model.SubtitleCue
import com.cinematv.app.data.model.SubtitleOption
import com.cinematv.app.data.remote.CinemaApiService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

class CinemaRepository(
    private val api: CinemaApiService,
    private val prefs: UserPreferencesStore
) {
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val feedMutex = Mutex()
    private var cachedFeed: FeedResponseDto? = null
    private var cachedFeedAt: Long = 0L
    private val cachedDubs = java.util.concurrent.ConcurrentHashMap<String, List<DubTrack>>()
    private data class CachedDetailEntry(val pair: Pair<CinemaDetail, List<CinemaItem>>, val cachedAtMs: Long)
    private val cachedDetails = java.util.concurrent.ConcurrentHashMap<String, CachedDetailEntry>()
    private data class CachedPlaybackEntry(val bundle: PlaybackBundle, val cachedAtMs: Long)
    private val cachedPlayback = java.util.concurrent.ConcurrentHashMap<String, CachedPlaybackEntry>()
    private val cachedCues = java.util.concurrent.ConcurrentHashMap<String, List<SubtitleCue>>()

    val watchlistFlow: Flow<List<CinemaItem>> = prefs.watchlistFlow
    val continueWatchingFlow: Flow<List<CinemaItem>> = prefs.continueWatchingFlow
    val syncSessionFlow: Flow<UserPreferencesStore.SyncSession> = prefs.syncSessionFlow

    suspend fun toggleWatchlist(item: CinemaItem): Boolean = prefs.toggleWatchlist(item)

    suspend fun removeFromContinueWatching(subjectId: String) = prefs.removeFromContinueWatching(subjectId)

    suspend fun createTvPairing() = runCatching { api.createTvPairing() }.getOrNull()

    suspend fun pollTvPairing(pollToken: String) = runCatching { api.pollTvPairing(pollToken) }.getOrNull()

    suspend fun saveSyncSession(token: String, displayName: String, email: String) =
        prefs.saveSyncSession(token, displayName, email)

    suspend fun clearSyncSession() = prefs.clearSyncSession()

    suspend fun syncNowWithCloud(explicitToken: String = ""): Pair<Boolean, String> {
        val tok = explicitToken.ifBlank { prefs.syncSessionFlow.first().token }
        if (tok.isBlank()) return false to "TV is not linked to an account yet."
        val bearer = "Bearer $tok"
        return runCatching {
            val remote = api.getSyncState(bearer)
            val localWl = prefs.watchlistFlow.first()
            val localCw = prefs.continueWatchingFlow.first()

            fun mapToItem(m: Map<String, Any>): CinemaItem? {
                val sid = (m["subject_id"] ?: m["id"])?.toString()?.trim().orEmpty()
                if (sid.isEmpty()) return null
                val durMs = (((m["duration"] as? Number)?.toDouble() ?: 0.0) * 1000.0).toLong()
                val curMs = (((m["currentTime"] as? Number)?.toDouble() ?: 0.0) * 1000.0).toLong()
                val prog = ((m["progress"] as? Number)?.toFloat() ?: 0f) / 100f
                val ratio = when {
                    prog > 0f -> prog.coerceIn(0f, 1f)
                    durMs > 0L -> (curMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f)
                    else -> 0f
                }
                return CinemaItem(
                    id = sid,
                    title = (m["title"]?.toString() ?: "Movie").take(120),
                    posterUrl = (m["cover"]?.toString() ?: ""),
                    backdropUrl = (m["cover"]?.toString() ?: ""),
                    year = "",
                    rating = "",
                    genre = "",
                    type = m["type"]?.toString() ?: "Movie",
                    progressRatio = ratio,
                    resumePositionMs = curMs,
                    resumeSeason = (m["season"] as? Number)?.toInt() ?: 0,
                    resumeEpisode = (m["episode"] as? Number)?.toInt() ?: 0,
                )
            }

            fun itemToMap(it: CinemaItem): Map<String, Any> = mapOf(
                "subject_id" to it.id,
                "title" to it.title,
                "cover" to it.posterUrl,
                "type" to it.type,
                "season" to it.resumeSeason,
                "episode" to it.resumeEpisode,
                "currentTime" to (it.resumePositionMs / 1000.0),
                "progress" to (it.progressRatio * 100.0),
                "savedAt" to System.currentTimeMillis(),
            )

            val wlMap = linkedMapOf<String, CinemaItem>()
            localWl.forEach { wlMap[it.id] = it }
            remote.watchlist.mapNotNull(::mapToItem).forEach { wlMap.putIfAbsent(it.id, it) }
            val mergedWl = wlMap.values.toList().take(100)

            val cwMap = linkedMapOf<String, CinemaItem>()
            localCw.forEach { cwMap[it.id] = it }
            remote.continueWatching.mapNotNull(::mapToItem).forEach { cwMap.putIfAbsent(it.id, it) }
            val mergedCw = cwMap.values.toList().take(15)

            prefs.replaceWatchlist(mergedWl)
            prefs.replaceContinueWatching(mergedCw)

            api.putSyncState(
                bearer,
                mapOf(
                    "watchlist" to mergedWl.map(::itemToMap),
                    "continue_watching" to mergedCw.map(::itemToMap),
                ),
            )
            true to "Synced Watchlist (${mergedWl.size}) & Continue Watching (${mergedCw.size})"
        }.getOrElse { err ->
            false to (err.message?.takeIf { it.isNotBlank() } ?: "Sync failed.")
        }
    }

    suspend fun getCollectionsShelves(): List<CinemaShelf> = runCatching {
        val cols = api.getCollections()
        val out = mutableListOf<CinemaShelf>()
        cols.seasonal?.let { s ->
            val items = (if (s.items.isNotEmpty()) s.items else s.preview).mapNotNull { it.toDomain() }
            if (items.isNotEmpty()) out += CinemaShelf("seasonal", "${s.icon} ${s.title}", items)
        }
        cols.franchises.take(6).forEach { f ->
            val items = (if (f.preview.isNotEmpty()) f.preview else f.items).mapNotNull { it.toDomain() }
            if (items.isNotEmpty()) out += CinemaShelf("fr_${f.slug}", "${f.icon} ${f.title}", items)
        }
        out
    }.getOrDefault(emptyList())

    fun reportQoeBackground(
        event: String,
        subjectId: String = "",
        quality: String = "",
        source: String = "",
        ttffMs: Long = 0L,
        rebufferMs: Long = 0L,
        errorCode: String = "",
        appVersion: String = "1.5.6",
    ) {
        persistScope.launch {
            runCatching {
                val payload = mapOf<String, Any>(
                    "platform" to "tv",
                    "event" to event,
                    "subject_id" to subjectId,
                    "quality" to quality,
                    "source" to source,
                    "mode" to "exoplayer",
                    "ttff_ms" to ttffMs.coerceIn(0L, 120_000L),
                    "rebuffer_ms" to rebufferMs.coerceIn(0L, 300_000L),
                    "error_code" to errorCode.take(40),
                    "app_version" to appVersion,
                )
                api.logQoeEvent(payload)
            }
        }
    }

    suspend fun saveProgress(item: CinemaItem) = prefs.saveWatchProgress(item)

    fun saveProgressBackground(item: CinemaItem) {
        persistScope.launch {
            runCatching { prefs.saveWatchProgress(item) }
        }
    }

    data class PlayerMetadata(
        val nextEpisode: EpisodeInfo? = null,
        val previousEpisode: EpisodeInfo? = null,
        val contentRating: String? = null,
        val contentReasons: List<String> = emptyList(),
    )

    suspend fun getPlayerMetadata(subjectId: String, currentSeason: Int, currentEpisode: Int): PlayerMetadata {
        return runCatching {
            val (det, _) = getDetail(subjectId)
            val seasons = det.seasons
            var nextEp: EpisodeInfo? = null
            var prevEp: EpisodeInfo? = null

            if (seasons.isNotEmpty() && currentSeason > 0 && currentEpisode > 0) {
                val curSeasonObj = seasons.firstOrNull { it.season == currentSeason }
                nextEp = curSeasonObj?.episodes?.firstOrNull { it.episode == currentEpisode + 1 }
                    ?: seasons.firstOrNull { it.season > currentSeason && it.episodes.isNotEmpty() }?.episodes?.firstOrNull()

                prevEp = curSeasonObj?.episodes?.firstOrNull { it.episode == currentEpisode - 1 }
                    ?: seasons.lastOrNull { it.season < currentSeason && it.episodes.isNotEmpty() }?.episodes?.lastOrNull()
            }

            val rawRating = det.contentRating?.trim().orEmpty()
            val normRating = when {
                rawRating.equals("TV-MA", true) || rawRating.equals("R", true) ||
                    rawRating.equals("NC-17", true) || rawRating.contains("18") -> "18+ (${rawRating.ifBlank { "Mature" }})"
                rawRating.isNotBlank() -> rawRating
                else -> null
            }

            val blob = "${det.contentRating.orEmpty()} ${det.genre} ${det.description}".lowercase()
            fun hasWord(w: String): Boolean = Regex("\\b${Regex.escape(w)}\\b").containsMatchIn(blob)
            val reasons = mutableListOf<String>()
            if (listOf("violence", "blood", "gore", "war", "crime", "kill", "murder", "brutal").any { hasWord(it) }) {
                reasons += "Violence"
            }
            if (listOf("language", "profanity", "explicit").any { hasWord(it) }) {
                reasons += "Strong Language"
            }
            if (listOf("nudity", "sex", "erotic", "intimate").any { hasWord(it) }) {
                reasons += "Mature / Sexual Content"
            }
            if (listOf("horror", "thriller", "terror", "scary", "disturbing", "drug", "substance").any { hasWord(it) }) {
                reasons += "Intense / Disturbing Scenes"
            }
            if (reasons.isEmpty() && normRating != null && normRating.startsWith("18+")) {
                reasons += listOf("Violence", "Strong Language", "Mature Themes")
            }

            PlayerMetadata(
                nextEpisode = nextEp,
                previousEpisode = prevEp,
                contentRating = normRating,
                contentReasons = if (normRating != null) reasons.distinct().take(3) else emptyList(),
            )
        }.getOrDefault(PlayerMetadata())
    }

    suspend fun getNextEpisode(subjectId: String, currentSeason: Int, currentEpisode: Int): EpisodeInfo? {
        return getPlayerMetadata(subjectId, currentSeason, currentEpisode).nextEpisode
    }

    suspend fun submitBrokenStreamReport(
        subjectId: String,
        title: String,
        mediaType: String,
        season: Int,
        episode: Int,
        server: String,
        notes: String = "Reported from CinemaTV player",
    ): Boolean {
        return runCatching {
            val payload = mapOf<String, Any>(
                "kind" to "broken_stream",
                "title" to title.ifBlank { subjectId },
                "media_type" to mediaType,
                "season" to season,
                "episode" to episode,
                "subject_id" to subjectId,
                "server" to server,
                "notes" to notes,
                "platform" to "tv",
            )
            api.submitUserRequest(payload)
            true
        }.getOrDefault(false)
    }

    suspend fun submitFeedback(
        category: String,
        message: String,
        contact: String = "",
        appVersion: String = "1.5.1",
    ): Pair<Boolean, String> {
        val cleanMessage = message.trim()
        if (cleanMessage.isEmpty()) {
            return false to "Please write your feedback before sending."
        }
        return runCatching {
            val payload = buildMap<String, Any> {
                put("category", category.trim().ifEmpty { "general" })
                put("message", cleanMessage)
                if (contact.isNotBlank()) put("contact", contact.trim())
                put("platform", "tv")
                put("app_version", appVersion)
            }
            val res = api.submitFeedback(payload)
            val msg = res["message"]?.toString()?.takeIf { it.isNotBlank() }
                ?: "Thank you — your feedback has been sent to our team."
            true to msg
        }.getOrElse { err ->
            false to (err.message?.takeIf { it.isNotBlank() } ?: "Could not send feedback right now.")
        }
    }

    private suspend fun fetchFeed(forceRefresh: Boolean = false): FeedResponseDto = feedMutex.withLock {
        val now = System.currentTimeMillis()
        val cur = cachedFeed
        if (!forceRefresh && cur != null && (now - cachedFeedAt) < 5 * 60 * 1000L) {
            return cur
        }
        return try {
            val fresh = api.getFeed()
            cachedFeed = fresh
            cachedFeedAt = now
            fresh
        } catch (e: Exception) {
            if (cur != null) cur else throw e
        }
    }

    suspend fun getHomeShelves(forceRefresh: Boolean = false): Pair<List<CinemaItem>, List<CinemaShelf>> = coroutineScope {
        val collectionsDeferred = async { getCollectionsShelves() }
        val feed = fetchFeed(forceRefresh)
        val heroItems = (feed.trending.ifEmpty { feed.cinema }).take(6).mapNotNull { it.toDomain() }
        val baseShelves = listOfNotNull(
            shelf("trending", "Trending Now", feed.trending),
            shelf("cinema", "In Theaters", feed.cinema),
            shelf("hollywood", "Hollywood Blockbusters", feed.hollywood),
            shelf("series", "Top TV Series", feed.series),
            shelf("pakistani_dramas", "Pakistani Dramas", feed.pakistaniDramas),
            shelf("indian_dramas", "Indian Dramas", feed.indianDramas),
            shelf("kdrama", "K-Dramas", feed.kdrama),
            shelf("bollywood", "Bollywood Cinema", feed.bollywood),
            shelf("south_indian", "South Indian Hits", feed.southIndian),
            shelf("action", "Action & Thrillers", feed.action),
            shelf("scifi", "Sci-Fi & Fantasy", feed.scifi),
            shelf("anime", "Anime Universe", feed.anime),
            shelf("asian_drama", "Asian Dramas", feed.asianDrama),
            shelf("comedy", "Comedy & Romance", feed.comedy),
            shelf("horror", "Horror & Mystery", feed.horror),
        )
        val extra = collectionsDeferred.await()
        val seasonal = extra.filter { it.id == "seasonal" }
        val franchises = extra.filter { it.id.startsWith("fr_") }
        heroItems to (seasonal + baseShelves + franchises)
    }

    suspend fun getMoviesShelves(): List<CinemaShelf> {
        val feed = fetchFeed()
        return listOfNotNull(
            shelf("cinema", "In Cinema", feed.cinema),
            shelf("hollywood", "Hollywood", feed.hollywood),
            shelf("bollywood", "Bollywood", feed.bollywood),
            shelf("south_indian", "South Indian", feed.southIndian),
            shelf("action", "Action", feed.action),
            shelf("scifi", "Sci-Fi", feed.scifi),
            shelf("comedy", "Comedy", feed.comedy),
            shelf("horror", "Horror", feed.horror),
        )
    }

    suspend fun getSeriesShelves(): List<CinemaShelf> {
        val feed = fetchFeed()
        return listOfNotNull(
            shelf("series", "Popular TV Series", feed.series),
            shelf("pakistani_dramas", "Pakistani Dramas", feed.pakistaniDramas),
            shelf("indian_dramas", "Indian Dramas", feed.indianDramas),
            shelf("kdrama", "K-Dramas", feed.kdrama),
            shelf("asian_drama", "Asian & K-Dramas", feed.asianDrama),
            shelf("anime", "Anime Series", feed.anime),
        )
    }

    suspend fun search(query: String): List<CinemaItem> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        return api.search(clean).results.mapNotNull { it.toDomain() }
    }

    suspend fun getDetail(subjectId: String): Pair<CinemaDetail, List<CinemaItem>> = coroutineScope {
        val now = System.currentTimeMillis()
        val mem = cachedDetails[subjectId]
        if (mem != null && (now - mem.cachedAtMs) < 5 * 60 * 1000L) {
            return@coroutineScope mem.pair
        }

        val det = api.getDetail(subjectId)
        val seasonsRaw = if (det.seasons.isNotEmpty()) {
            det.seasons
        } else if (det.type.equals("Series", true) || det.type.equals("TV Series", true)) {
            runCatching { api.getEpisodes(subjectId).seasons }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val seasons = seasonsRaw.map { s ->
            val eps = if (s.episodes.isNotEmpty()) {
                s.episodes.map { e ->
                    EpisodeInfo(
                        season = s.season,
                        episode = e.episode,
                        title = e.title?.takeIf { it.isNotBlank() } ?: "Episode ${e.episode}",
                        thumbnail = CinemaApiService.resolveImageUrl(e.thumbnail)
                    )
                }
            } else {
                (1..s.episodeCount.coerceAtLeast(1)).map { epNum ->
                    EpisodeInfo(season = s.season, episode = epNum, title = "Episode $epNum")
                }
            }
            SeasonInfo(season = s.season, episodes = eps)
        }

        val dubs = det.dubs.mapNotNull { d ->
            val sid = d.subjectId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            DubTrack(subjectId = sid, label = d.langName?.takeIf { it.isNotBlank() } ?: "Audio")
        }
        if (dubs.isNotEmpty()) {
            dubs.forEach { d -> cachedDubs[d.subjectId] = dubs }
            cachedDubs[subjectId] = dubs
        }

        val detail = CinemaDetail(
            id = det.subjectId?.takeIf { it.isNotBlank() } ?: subjectId,
            title = det.title?.takeIf { it.isNotBlank() } ?: "CinemaTV",
            description = det.description?.takeIf { it.isNotBlank() } ?: "Stream in Full HD on CinemaTV.",
            posterUrl = CinemaApiService.resolveImageUrl(det.cover),
            backdropUrl = CinemaApiService.resolveImageUrl(det.backdrop ?: det.cover),
            year = det.releaseDate?.take(4).orEmpty().ifBlank { "2026" },
            rating = (det.imdbRating ?: det.rating)?.takeIf { it.isNotBlank() && it != "N/A" } ?: "8.0",
            duration = det.durationFormatted ?: det.duration ?: "HD",
            genre = det.genre?.takeIf { it.isNotBlank() } ?: "Drama",
            type = det.type?.takeIf { it.isNotBlank() } ?: "Movie",
            director = det.director,
            cast = det.cast,
            language = det.language,
            detailPath = det.detailPath,
            contentRating = det.contentRating?.takeIf { it.isNotBlank() },
            dubs = dubs,
            seasons = seasons
        )

        val feed = cachedFeed
        val similarPool = if (detail.isSeries) {
            feed?.series.orEmpty() + feed?.asianDrama.orEmpty()
        } else {
            feed?.trending.orEmpty() + feed?.cinema.orEmpty()
        }
        val similar = similarPool
            .filter { it.subjectId != subjectId }
            .distinctBy { it.subjectId }
            .take(10)
            .mapNotNull { it.toDomain() }

        val pair = detail to similar
        if (cachedDetails.size > 64) {
            cachedDetails.clear()
        }
        cachedDetails[subjectId] = CachedDetailEntry(pair, System.currentTimeMillis())

        // Pre-warm full PlaybackBundle in background so Watch Now starts in 0ms
        if (!subjectId.startsWith("sport_")) {
            val warmSe = if (detail.isSeries) (seasons.firstOrNull()?.season ?: 1) else 0
            val warmEp = if (detail.isSeries) (seasons.firstOrNull()?.episodes?.firstOrNull()?.episode ?: 1) else 0
            prewarmPlayback(subjectId, warmSe, warmEp, detail.detailPath)
        }

        pair
    }

    fun prewarmPlayback(subjectId: String, season: Int = 0, episode: Int = 0, detailPath: String? = null) {
        if (subjectId.isBlank() || subjectId.startsWith("sport_")) return
        val key = "$subjectId:$season:$episode"
        val existing = cachedPlayback[key]
        if (existing != null && (System.currentTimeMillis() - existing.cachedAtMs) < 5 * 60 * 1000L) {
            return
        }
        persistScope.launch {
            runCatching { getPlayback(subjectId, season, episode, detailPath) }
        }
    }

    suspend fun getSportsChannels(): List<com.cinematv.app.data.model.SportChannelDto> {
        return runCatching { api.getSportsChannels().channels }.getOrDefault(emptyList())
    }

    suspend fun getPlayback(
        subjectId: String,
        season: Int = 0,
        episode: Int = 0,
        detailPath: String? = null
    ): PlaybackBundle = coroutineScope {
        if (subjectId.startsWith("sport_")) {
            val cleanId = subjectId.removePrefix("sport_")
            val spResp = runCatching { api.resolveSportsStreams(cleanId) }.getOrNull()
            val sortedRaw = spResp?.streams.orEmpty().sortedByDescending { it.healthy }
            val streams = sortedRaw.mapNotNull { s ->
                val rawUrl = s.url.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val fullUrl = if (rawUrl.startsWith("http")) rawUrl else "${CinemaApiService.BASE_URL.trimEnd('/')}$rawUrl"
                StreamOption(
                    url = fullUrl,
                    quality = s.name.ifBlank { s.quality },
                    format = s.format,
                    sizeMb = 0.0,
                    codec = "h264",
                    referer = CinemaApiService.BASE_URL
                )
            }
            return@coroutineScope PlaybackBundle(
                title = "Live Sports",
                streams = streams,
                subtitles = emptyList(),
                resolvedLanguage = "Live"
            )
        }

        val cacheKey = "$subjectId:$season:$episode"
        val memPlayback = cachedPlayback[cacheKey]
        if (memPlayback != null && (System.currentTimeMillis() - memPlayback.cachedAtMs) < 5 * 60 * 1000L && memPlayback.bundle.streams.isNotEmpty()) {
            return@coroutineScope memPlayback.bundle
        }

        val resolveStartMs = System.currentTimeMillis()
        val validDetailPath = detailPath?.takeIf { isValidMbSlug(it) }
        fun mapStreams(resp: com.cinematv.app.data.model.StreamResponseDto?): List<StreamOption> {
            return resp?.streams.orEmpty().mapNotNull { s ->
                val u = s.url?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val fmt = s.format ?: "MP4"
                if (fmt.equals("DASH", ignoreCase = true) || u.contains(".mpd")) return@mapNotNull null
                if (s.durationSec != null && s.durationSec in 1..45) return@mapNotNull null
                if (s.sizeMb != null && s.sizeMb > 0.0 && s.sizeMb <= 3.0) return@mapNotNull null
                val lowerUrl = u.lowercase()
                if (listOf("80da52722ee7de7a4303290af6783424", "b164fbfb4347792950bdfbfb563d39d9", "/other/", "movieboxdownload").any(lowerUrl::contains)) return@mapNotNull null
                val rawRef = s.headers?.get("Referer") ?: "https://sflix.film/"
                val safeRef = if (rawRef.contains("aoneroom.com") || rawRef.contains("movie-box.co")) "https://sflix.film/" else rawRef
                StreamOption(
                    url = u,
                    quality = s.quality ?: "1080p",
                    format = fmt,
                    sizeMb = s.sizeMb ?: 0.0,
                    codec = s.codec ?: "h264",
                    referer = safeRef
                )
            }
        }

        val firstWinner = CompletableDeferred<Pair<com.cinematv.app.data.model.StreamResponseDto?, List<StreamOption>>>()
        val finishedCount = java.util.concurrent.atomic.AtomicInteger(0)
        val stRespRef = java.util.concurrent.atomic.AtomicReference<com.cinematv.app.data.model.StreamResponseDto?>(null)

        val streamJob = async {
            val resp = withTimeoutOrNull(45_000L) {
                runCatching { api.getStreams(subjectId, season, episode, validDetailPath) }.getOrNull()
            }
            if (resp != null) stRespRef.set(resp)
            val mapped = mapStreams(resp)
            val doneNow = finishedCount.incrementAndGet()
            if (mapped.isNotEmpty() || doneNow >= 2) {
                firstWinner.complete(resp to mapped)
            }
            resp
        }
        val directJob = async {
            val direct = withTimeoutOrNull(7_000L) {
                fetchDirectWebStreamsFallback(subjectId, season, episode, validDetailPath)
            }.orEmpty()
            val doneNow = finishedCount.incrementAndGet()
            if (direct.isNotEmpty() || doneNow >= 2) {
                firstWinner.complete(stRespRef.get() to direct)
            }
            direct
        }
        val capDef = async {
            withTimeoutOrNull(3_000L) {
                runCatching { api.getCaptions(subjectId, season, episode) }.getOrNull()
            }
        }

        // Race backend and direct CDN from 0ms — play whichever resolves playable streams first (matching Mobile)
        val (winnerResp, streams) = firstWinner.await()
        val stResp = winnerResp ?: stRespRef.get()
        if (streams.isNotEmpty()) {
            streamJob.cancel()
            directJob.cancel()
        }

        val elapsedMs = (System.currentTimeMillis() - resolveStartMs).coerceAtLeast(0L)
        val capWaitBudget = (750L - elapsedMs).coerceIn(120L, 450L)
        var rawCaptions = withTimeoutOrNull(capWaitBudget) { capDef.await()?.captions }.orEmpty()
        val resolvedSid = stResp?.resolvedSubjectId
        if (rawCaptions.isEmpty() && !resolvedSid.isNullOrBlank() && resolvedSid != subjectId) {
            rawCaptions = withTimeoutOrNull(450L) {
                runCatching { api.getCaptions(resolvedSid, season, episode).captions }.getOrDefault(emptyList())
            }.orEmpty()
        }

        val subs = rawCaptions.mapNotNull { c ->
            val resolved = CinemaApiService.resolveCaptionUrl(c.url) ?: return@mapNotNull null
            SubtitleOption(
                id = c.id ?: resolved,
                language = c.language ?: "English",
                url = resolved,
                code = c.code.orEmpty()
            )
        }

        val dubs = stResp?.dubs.orEmpty().mapNotNull { d ->
            val dSid = d.subjectId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            DubTrack(
                subjectId = dSid,
                label = d.langName ?: "Original Audio"
            )
        }.ifEmpty { cachedDubs[subjectId].orEmpty() }
        if (dubs.isNotEmpty()) {
            cachedDubs[subjectId] = dubs
        }

        val bundle = PlaybackBundle(
            title = stResp?.title ?: "Now Playing",
            streams = streams,
            subtitles = subs,
            resolvedLanguage = stResp?.resolvedLanguage,
            dubs = dubs,
            resolvedSubjectId = resolvedSid
        )
        if (streams.isNotEmpty()) {
            if (cachedPlayback.size > 48) {
                cachedPlayback.clear()
            }
            cachedPlayback[cacheKey] = CachedPlaybackEntry(bundle, System.currentTimeMillis())
        }
        bundle
    }

    suspend fun fetchSubtitles(
        subjectId: String,
        season: Int = 0,
        episode: Int = 0,
        resolvedSubjectId: String? = null,
    ): List<SubtitleOption> = withContext(Dispatchers.IO) {
        if (subjectId.startsWith("sport_")) return@withContext emptyList()
        var raw = withTimeoutOrNull(9_000L) {
            runCatching { api.getCaptions(subjectId, season, episode).captions }.getOrDefault(emptyList())
        }.orEmpty()
        if (raw.isEmpty() && !resolvedSubjectId.isNullOrBlank() && resolvedSubjectId != subjectId) {
            raw = withTimeoutOrNull(6_000L) {
                runCatching { api.getCaptions(resolvedSubjectId, season, episode).captions }.getOrDefault(emptyList())
            }.orEmpty()
        }
        val mapped = raw.mapNotNull { c ->
            val resolved = CinemaApiService.resolveCaptionUrl(c.url) ?: return@mapNotNull null
            SubtitleOption(
                id = c.id ?: resolved,
                language = c.language ?: "English",
                url = resolved,
                code = c.code.orEmpty()
            )
        }
        if (mapped.isNotEmpty()) {
            val cacheKey = "$subjectId:$season:$episode"
            cachedPlayback[cacheKey]?.let { entry ->
                if (entry.bundle.subtitles.isEmpty()) {
                    cachedPlayback[cacheKey] = entry.copy(bundle = entry.bundle.copy(subtitles = mapped))
                }
            }
        }
        mapped
    }

    suspend fun loadSubtitleCues(url: String): List<SubtitleCue> = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext emptyList()
        cachedCues[url]?.let { return@withContext it }

        val client = CinemaApiService.sharedHttpClient
        var rawText: String? = null
        for (attempt in 1..2) {
            val text = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "text/vtt, text/plain, */*")
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    resp.body?.string()
                }
            }.getOrNull()
            if (!text.isNullOrBlank()) {
                rawText = text
                break
            }
            if (attempt == 1) kotlinx.coroutines.delay(350L)
        }
        val parsed = parseWebVttOrSrt(rawText.orEmpty())
        if (parsed.isNotEmpty()) {
            if (cachedCues.size > 32) cachedCues.clear()
            cachedCues[url] = parsed
        }
        parsed
    }

    private fun parseWebVttOrSrt(raw: String): List<SubtitleCue> {
        if (raw.isBlank()) return emptyList()
        val normalized = raw
            .replace("\uFEFF", "")
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .replace("\\N", "\n")
            .replace("\\n", "\n")
        val blocks = normalized.split(Regex("\n\\s*\n"))
        val tsRegex = Regex(
            """((?:\d{1,2}:)?\d{1,2}:\d{2}[.,]\d{1,3})\s*-->\s*((?:\d{1,2}:)?\d{1,2}:\d{2}[.,]\d{1,3})"""
        )
        val assOverrideRegex = Regex("""\{\\[^}]*\}""")
        val htmlTagRegex = Regex("""<[^>]+>""")
        val cues = ArrayList<SubtitleCue>(blocks.size)

        for (block in blocks) {
            val lines = block.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            if (lines.isEmpty()) continue
            var tsLineIdx = -1
            var match: MatchResult? = null
            for (idx in lines.indices) {
                val m = tsRegex.find(lines[idx])
                if (m != null) {
                    tsLineIdx = idx
                    match = m
                    break
                }
            }
            if (match == null || tsLineIdx + 1 > lines.size) continue
            val startMs = parseTimestampMs(match.groupValues[1]) ?: continue
            val endMs = parseTimestampMs(match.groupValues[2]) ?: continue
            if (endMs <= startMs) continue

            val textLines = lines.drop(tsLineIdx + 1)
                .joinToString("\n")
                .replace(assOverrideRegex, "")
                .replace(htmlTagRegex, "")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&#39;", "'")
                .replace("&quot;", "\"")
                .trim()
            if (textLines.isNotBlank()) {
                cues += SubtitleCue(startMs = startMs, endMs = endMs, text = textLines)
            }
        }
        return cues.sortedBy { it.startMs }
    }

    private fun parseTimestampMs(ts: String): Long? {
        val clean = ts.trim().replace(',', '.')
        val dotParts = clean.split('.')
        val hmsParts = dotParts[0].split(':')
        val ms = if (dotParts.size > 1) {
            dotParts[1].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        } else 0L
        return when (hmsParts.size) {
            3 -> {
                val h = hmsParts[0].toLongOrNull() ?: return null
                val m = hmsParts[1].toLongOrNull() ?: return null
                val s = hmsParts[2].toLongOrNull() ?: return null
                ((h * 3600L) + (m * 60L) + s) * 1000L + ms
            }
            2 -> {
                val m = hmsParts[0].toLongOrNull() ?: return null
                val s = hmsParts[1].toLongOrNull() ?: return null
                ((m * 60L) + s) * 1000L + ms
            }
            else -> null
        }
    }

    private fun isValidMbSlug(slug: String?): Boolean {
        val s = slug?.trim().orEmpty()
        if (s.isBlank() || s.startsWith("subject-") || !s.contains("-")) return false
        val suf = s.substringAfterLast("-")
        if (suf.length < 7 || !suf.all { it.isLetterOrDigit() }) return false
        return suf.any { it.isUpperCase() } || (suf.length >= 8 && suf.any { it.isLowerCase() } && suf.any { it.isDigit() })
    }

    private suspend fun fetchDirectWebStreamsFallback(
        subjectId: String,
        season: Int,
        episode: Int,
        detailPath: String?
    ): List<StreamOption> = coroutineScope {
        var dp = detailPath?.takeIf { isValidMbSlug(it) }
        if (dp == null) {
            dp = cachedDetails[subjectId]?.pair?.first?.detailPath?.takeIf { isValidMbSlug(it) }
                ?: withContext(Dispatchers.IO) {
                    runCatching { api.getDetail(subjectId).detailPath }.getOrNull()
                }?.takeIf { isValidMbSlug(it) }
        }
        if (dp == null) return@coroutineScope emptyList()

        val client = CinemaApiService.directProbeClient
        val endpoints = listOf(
            "https://h5.aoneroom.com" to "https://h5.aoneroom.com/wefeed-h5-bff/web/subject/play?subjectId=${URLEncoder.encode(subjectId, "UTF-8")}&se=$season&ep=$episode&detailPath=${URLEncoder.encode(dp, "UTF-8")}",
            "https://movie-box.co" to "https://movie-box.co/wefeed-h5-bff/web/subject/play?subjectId=${URLEncoder.encode(subjectId, "UTF-8")}&se=$season&ep=$episode&detailPath=${URLEncoder.encode(dp, "UTF-8")}",
            "https://movieboxhd.net" to "https://movieboxhd.net/wefeed-h5-bff/web/subject/play?subjectId=${URLEncoder.encode(subjectId, "UTF-8")}&se=$season&ep=$episode&detailPath=${URLEncoder.encode(dp, "UTF-8")}",
        )
        // True concurrent race: resolve on whichever mirror returns playable non-promo MP4s first
        val firstDirect = CompletableDeferred<List<StreamOption>>()
        val remaining = java.util.concurrent.atomic.AtomicInteger(endpoints.size)
        val jobs = endpoints.map { (dom, url) ->
            async(Dispatchers.IO) {
                val found = runCatching {
                    val req = Request.Builder()
                        .url(url)
                        .header("Accept", "application/json")
                        .header("X-Client-Info", "{\"timezone\":\"Asia/Calcutta\"}")
                        .header("X-Request-Lang", "en")
                        .header("X-Source", "")
                        .header("Referer", "$dom/movies/$dp?id=$subjectId")
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@runCatching emptyList<StreamOption>()
                        val body = resp.body?.string().orEmpty()
                        val data = JSONObject(body).optJSONObject("data") ?: return@runCatching emptyList()
                        val arr = data.optJSONArray("streams") ?: return@runCatching emptyList()
                        val safeReferer = if (dom.contains("aoneroom.com") || dom.contains("movie-box.co")) "https://sflix.film/" else "$dom/"
                        val list = mutableListOf<StreamOption>()
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val u = obj.optString("url")
                            if (u.isBlank() ||
                                u.contains("80da52722ee7de7a4303290af6783424") ||
                                u.contains("b164fbfb4347792950bdfbfb563d39d9") ||
                                u.contains("/other/") ||
                                u.contains("movieboxdownload")
                            ) continue
                            val dur = obj.optInt("duration", 0)
                            val sizeBytes = obj.optDouble("size", 0.0)
                            if ((dur in 1..45) || (sizeBytes > 0.0 && sizeBytes <= 3.0 * 1024.0 * 1024.0)) continue
                            val res = obj.optString("resolutions", "1080")
                            val q = listOf("2160", "1440", "1080", "720", "480", "360").firstOrNull { res.contains(it) } ?: "1080"
                            list += StreamOption(
                                url = u,
                                quality = "${q}p",
                                format = obj.optString("format", "MP4"),
                                sizeMb = sizeBytes / (1024.0 * 1024.0),
                                codec = obj.optString("codecName", "h264"),
                                referer = safeReferer
                            )
                        }
                        list.sortedByDescending {
                            it.quality.removeSuffix("p").toIntOrNull() ?: 0
                        }
                    }
                }.getOrDefault(emptyList())

                val left = remaining.decrementAndGet()
                if (found.isNotEmpty() || left <= 0) {
                    firstDirect.complete(found)
                }
            }
        }
        val winner = firstDirect.await()
        jobs.forEach { it.cancel() }
        winner
    }

    private fun shelf(id: String, title: String, cards: List<CardDto>): CinemaShelf? {
        val items = cards.mapNotNull { it.toDomain() }
        return if (items.isEmpty()) null else CinemaShelf(id = id, title = title, items = items)
    }

    private fun CardDto.toDomain(): CinemaItem? {
        val sid = subjectId?.takeIf { it.isNotBlank() } ?: return null
        val t = title?.takeIf { it.isNotBlank() } ?: return null
        val img = CinemaApiService.resolveImageUrl(cover)
        return CinemaItem(
            id = sid,
            title = t,
            posterUrl = img,
            backdropUrl = img,
            year = year?.take(4).orEmpty(),
            rating = (imdbRating ?: rating)?.takeIf { it.isNotBlank() && it != "N/A" }.orEmpty(),
            genre = genre.orEmpty(),
            type = type ?: "Movie",
            detailPath = detailPath,
            description = description.orEmpty()
        )
    }
}
