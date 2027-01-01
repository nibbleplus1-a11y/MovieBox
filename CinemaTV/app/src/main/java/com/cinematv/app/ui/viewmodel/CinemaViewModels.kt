package com.cinematv.app.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.cinematv.app.data.model.CinemaDetail
import com.cinematv.app.data.model.CinemaItem
import com.cinematv.app.data.model.CinemaShelf
import com.cinematv.app.data.model.DubTrack
import com.cinematv.app.data.model.EpisodeInfo
import com.cinematv.app.data.model.PlaybackBundle
import com.cinematv.app.data.model.StreamOption
import com.cinematv.app.data.model.SubtitleCue
import com.cinematv.app.data.model.SubtitleOption
import com.cinematv.app.data.repository.CinemaRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class CinemaViewModelFactory(private val repository: CinemaRepository) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return when {
            modelClass.isAssignableFrom(HomeViewModel::class.java) -> HomeViewModel(repository) as T
            modelClass.isAssignableFrom(CatalogViewModel::class.java) -> CatalogViewModel(repository) as T
            modelClass.isAssignableFrom(SearchViewModel::class.java) -> SearchViewModel(repository) as T
            modelClass.isAssignableFrom(WatchlistViewModel::class.java) -> WatchlistViewModel(repository) as T
            modelClass.isAssignableFrom(DetailViewModel::class.java) -> DetailViewModel(repository) as T
            modelClass.isAssignableFrom(PlayerViewModel::class.java) -> PlayerViewModel(repository) as T
            else -> throw IllegalArgumentException("Unknown ViewModel: ${modelClass.name}")
        }
    }
}

private fun friendlyNetworkError(e: Throwable?, fallback: String = "No Connection"): String {
    if (e == null) return fallback
    val msg = e.message.orEmpty().lowercase()
    return when {
        e is java.net.UnknownHostException ||
            e is java.net.ConnectException ||
            e is java.net.NoRouteToHostException ||
            e is java.net.SocketTimeoutException ||
            e is java.io.IOException ||
            msg.contains("unable to resolve host") ||
            msg.contains("no address associated") ||
            msg.contains("failed to connect") ||
            msg.contains("network is unreachable") ||
            msg.contains("connection abort") ||
            msg.contains("connection reset") ||
            msg.contains("timeout") -> "No Connection"
        else -> e.message?.takeIf { it.isNotBlank() } ?: fallback
    }
}

data class HomeUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val heroItems: List<CinemaItem> = emptyList(),
    val shelves: List<CinemaShelf> = emptyList(),
    val watchlistIds: Set<String> = emptySet(),
    val hasCatalogContent: Boolean = false,
)

class HomeViewModel(private val repository: CinemaRepository) : ViewModel() {
    private val _baseState = MutableStateFlow(HomeUiState())

    val uiState: StateFlow<HomeUiState> = combine(
        _baseState,
        repository.continueWatchingFlow,
        repository.watchlistFlow
    ) { base, history, watchlist ->
        val wlIds = watchlist.map { it.id }.toSet()
        val historyById = history.associateBy { it.id }
        val mergeProgress: (CinemaItem) -> CinemaItem = { item ->
            val saved = historyById[item.id]
            if (saved != null) {
                item.copy(
                    progressRatio = saved.progressRatio,
                    resumePositionMs = saved.resumePositionMs,
                    resumeSeason = saved.resumeSeason,
                    resumeEpisode = saved.resumeEpisode,
                )
            } else {
                item
            }
        }
        val mergedHero = base.heroItems.map(mergeProgress)
        val mergedBaseShelves = base.shelves.map { shelf ->
            shelf.copy(items = shelf.items.map(mergeProgress))
        }
        val updatedShelves = if (history.isEmpty()) {
            mergedBaseShelves
        } else {
            val cwShelf = CinemaShelf(
                id = "continue_watching",
                title = "Continue Watching",
                items = history
            )
            listOf(cwShelf) + mergedBaseShelves
        }
        base.copy(
            heroItems = mergedHero,
            shelves = updatedShelves,
            watchlistIds = wlIds,
            hasCatalogContent = base.shelves.isNotEmpty() || base.heroItems.isNotEmpty(),
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, HomeUiState())

    fun toggleWatchlist(item: CinemaItem) {
        viewModelScope.launch {
            repository.toggleWatchlist(item)
        }
    }

    fun removeFromContinueWatching(subjectId: String) {
        viewModelScope.launch {
            repository.removeFromContinueWatching(subjectId)
        }
    }

    init {
        load()
    }

    fun load(forceRefresh: Boolean = false) {
        if (!forceRefresh && _baseState.value.shelves.isNotEmpty() && _baseState.value.heroItems.isNotEmpty()) {
            return
        }
        viewModelScope.launch {
            _baseState.value = _baseState.value.copy(loading = true, error = null)
            try {
                val (hero, shelves) = repository.getHomeShelves(forceRefresh)
                _baseState.value = HomeUiState(
                    loading = false,
                    heroItems = hero,
                    shelves = shelves,
                    hasCatalogContent = shelves.isNotEmpty() || hero.isNotEmpty(),
                )
                // Warm first hero item streams in background so Watch Now starts immediately
                hero.firstOrNull()?.let { firstHero ->
                    val warmSe = if (firstHero.resumeSeason > 0) firstHero.resumeSeason else if (firstHero.isSeries) 1 else 0
                    val warmEp = if (firstHero.resumeEpisode > 0) firstHero.resumeEpisode else if (firstHero.isSeries) 1 else 0
                    repository.prewarmPlayback(firstHero.id, warmSe, warmEp, firstHero.detailPath)
                }
            } catch (e: Exception) {
                _baseState.value = _baseState.value.copy(
                    loading = false,
                    error = if (_baseState.value.shelves.isEmpty()) friendlyNetworkError(e) else null
                )
            }
        }
    }
}

data class CatalogUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val shelves: List<CinemaShelf> = emptyList()
)

class CatalogViewModel(private val repository: CinemaRepository) : ViewModel() {
    private val _uiState = MutableStateFlow(CatalogUiState())
    val uiState: StateFlow<CatalogUiState> = _uiState.asStateFlow()

    fun load(isSeries: Boolean) {
        viewModelScope.launch {
            _uiState.value = CatalogUiState(loading = true)
            try {
                val shelves = if (isSeries) repository.getSeriesShelves() else repository.getMoviesShelves()
                _uiState.value = CatalogUiState(loading = false, shelves = shelves)
            } catch (e: Exception) {
                _uiState.value = CatalogUiState(loading = false, error = friendlyNetworkError(e, "Failed to load catalog"))
            }
        }
    }
}

data class SearchUiState(
    val query: String = "",
    val loading: Boolean = false,
    val results: List<CinemaItem> = emptyList(),
    val searched: Boolean = false,
    val error: String? = null
)

class SearchViewModel(private val repository: CinemaRepository) : ViewModel() {
    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()
    private var searchJob: Job? = null
    private var executeJob: Job? = null

    fun onQueryChange(newQuery: String) {
        _uiState.value = _uiState.value.copy(query = newQuery, error = null)
        searchJob?.cancel()
        if (newQuery.isBlank()) {
            executeJob?.cancel()
            _uiState.value = _uiState.value.copy(loading = false, results = emptyList(), searched = false, error = null)
            return
        }
        searchJob = viewModelScope.launch {
            delay(400)
            executeSearch(newQuery)
        }
    }

    fun executeSearch(q: String = _uiState.value.query) {
        val clean = q.trim()
        if (clean.isEmpty()) return
        searchJob?.cancel()
        executeJob?.cancel()
        executeJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(loading = true, searched = true, error = null)
            try {
                val res = repository.search(clean)
                _uiState.value = _uiState.value.copy(loading = false, results = res, error = null)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    loading = false,
                    results = emptyList(),
                    error = friendlyNetworkError(e, "Search failed. Please try again.")
                )
            }
        }
    }
}

class WatchlistViewModel(private val repository: CinemaRepository) : ViewModel() {
    val items: StateFlow<List<CinemaItem>> = repository.watchlistFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
}

data class DetailUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val detail: CinemaDetail? = null,
    val similar: List<CinemaItem> = emptyList(),
    val inWatchlist: Boolean = false,
    val resumeItem: CinemaItem? = null
)

class DetailViewModel(private val repository: CinemaRepository) : ViewModel() {
    private val _base = MutableStateFlow(DetailUiState())
    private val _subjectId = MutableStateFlow("")

    val uiState: StateFlow<DetailUiState> = combine(
        _base,
        repository.watchlistFlow,
        repository.continueWatchingFlow,
        _subjectId
    ) { base, wl, history, sid ->
        base.copy(
            inWatchlist = wl.any { it.id == sid },
            resumeItem = history.firstOrNull { it.id == sid }
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DetailUiState())

    fun load(subjectId: String) {
        _subjectId.value = subjectId
        viewModelScope.launch {
            _base.value = DetailUiState(loading = true)
            try {
                val (det, sim) = repository.getDetail(subjectId)
                _base.value = DetailUiState(loading = false, detail = det, similar = sim)
            } catch (e: Exception) {
                _base.value = DetailUiState(loading = false, error = friendlyNetworkError(e, "Failed to load details"))
            }
        }
    }

    fun toggleWatchlist() {
        val d = _base.value.detail ?: return
        viewModelScope.launch {
            repository.toggleWatchlist(
                CinemaItem(
                    id = d.id,
                    title = d.title,
                    posterUrl = d.posterUrl,
                    backdropUrl = d.backdropUrl,
                    year = d.year,
                    rating = d.rating,
                    genre = d.genre,
                    type = d.type,
                    detailPath = d.detailPath
                )
            )
        }
    }
}

data class PlayerUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val title: String = "",
    val posterUrl: String = "",
    val type: String = "Movie",
    val season: Int = 0,
    val episode: Int = 0,
    val streams: List<StreamOption> = emptyList(),
    val activeStream: StreamOption? = null,
    val subtitles: List<SubtitleOption> = emptyList(),
    val activeSubtitle: SubtitleOption? = null,
    val subtitleCues: List<SubtitleCue> = emptyList(),
    val useProxy: Boolean = false,
    val qualityLocked: Boolean = false,
    val resolvedLanguage: String? = null,
    val dubs: List<DubTrack> = emptyList(),
    val activeDubId: String = "",
    val nextEpisode: EpisodeInfo? = null,
    val previousEpisode: EpisodeInfo? = null,
    val contentRating: String? = null,
    val contentReasons: List<String> = emptyList(),
    val detailPath: String? = null
)

class PlayerViewModel(private val repository: CinemaRepository) : ViewModel() {
    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()
    private val failedDirectUrls = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var prewarmedNextKey: String? = null
    private var subtitleFetchJob: Job? = null
    private var cueLoadJob: Job? = null

    private fun pickDefaultSubtitle(subs: List<SubtitleOption>): SubtitleOption? {
        if (subs.isEmpty()) return null
        return subs.firstOrNull {
            it.code.equals("en", ignoreCase = true) ||
                it.language.contains("eng", ignoreCase = true) ||
                it.language.equals("en", ignoreCase = true)
        }
    }

    private fun loadCuesForSubtitle(sub: SubtitleOption?) {
        cueLoadJob?.cancel()
        if (sub == null) {
            _uiState.value = _uiState.value.copy(subtitleCues = emptyList())
            return
        }
        cueLoadJob = viewModelScope.launch {
            val cues = repository.loadSubtitleCues(sub.url)
            if (_uiState.value.activeSubtitle?.url == sub.url) {
                _uiState.value = _uiState.value.copy(subtitleCues = cues)
            }
        }
    }

    private fun fetchSubtitlesAsync(
        subjectId: String,
        season: Int,
        episode: Int,
        resolvedSubjectId: String? = null
    ) {
        subtitleFetchJob?.cancel()
        subtitleFetchJob = viewModelScope.launch {
            val fetched = repository.fetchSubtitles(subjectId, season, episode, resolvedSubjectId)
            if (fetched.isEmpty()) return@launch
            val cur = _uiState.value
            val nextActive = cur.activeSubtitle ?: pickDefaultSubtitle(fetched)
            _uiState.value = cur.copy(
                subtitles = fetched,
                activeSubtitle = nextActive
            )
            if (nextActive != null && (cur.subtitleCues.isEmpty() || cur.activeSubtitle == null)) {
                loadCuesForSubtitle(nextActive)
            }
        }
    }

    fun loadStream(
        subjectId: String,
        title: String,
        posterUrl: String,
        type: String,
        season: Int,
        episode: Int,
        detailPath: String?
    ) {
        failedDirectUrls.clear()
        prewarmedNextKey = null
        subtitleFetchJob?.cancel()
        cueLoadJob?.cancel()
        viewModelScope.launch {
            _uiState.value = PlayerUiState(
                loading = true,
                title = title,
                posterUrl = posterUrl,
                type = type,
                season = season,
                episode = episode,
                detailPath = detailPath
            )
            try {
                var bundle: PlaybackBundle = repository.getPlayback(subjectId, season, episode, detailPath)
                if (bundle.streams.isEmpty()) {
                    kotlinx.coroutines.delay(350L)
                    bundle = repository.getPlayback(subjectId, season, episode, detailPath)
                }
                val best = pickBestStream(bundle.streams)
                if (best == null) {
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        error = "No direct stream available for this title."
                    )
                    return@launch
                }
                val defaultSub = pickDefaultSubtitle(bundle.subtitles)
                _uiState.value = _uiState.value.copy(
                    loading = false,
                    title = title.ifBlank { bundle.title },
                    streams = bundle.streams,
                    activeStream = best,
                    subtitles = bundle.subtitles,
                    activeSubtitle = defaultSub,
                    subtitleCues = emptyList(),
                    useProxy = false,
                    resolvedLanguage = bundle.resolvedLanguage,
                    dubs = bundle.dubs,
                    activeDubId = subjectId
                )
                if (defaultSub != null) {
                    loadCuesForSubtitle(defaultSub)
                } else if (bundle.subtitles.isEmpty()) {
                    fetchSubtitlesAsync(subjectId, season, episode, bundle.resolvedSubjectId)
                }
                viewModelScope.launch {
                    val isSeries = type.equals("series", ignoreCase = true) || type.equals("tv series", ignoreCase = true) || season > 0
                    val meta = repository.getPlayerMetadata(
                        subjectId,
                        if (isSeries) season.coerceAtLeast(1) else 0,
                        if (isSeries) episode.coerceAtLeast(1) else 0,
                    )
                    var resolvedDubs = _uiState.value.dubs
                    if (resolvedDubs.isEmpty() && !subjectId.startsWith("sport_")) {
                        resolvedDubs = runCatching { repository.getDetail(subjectId).first.dubs }.getOrDefault(emptyList())
                    }
                    _uiState.value = _uiState.value.copy(
                        nextEpisode = meta.nextEpisode,
                        previousEpisode = meta.previousEpisode,
                        contentRating = meta.contentRating,
                        contentReasons = meta.contentReasons,
                        dubs = resolvedDubs,
                    )
                }
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    loading = false,
                    error = friendlyNetworkError(e, "Failed to load stream.")
                )
            }
        }
    }

    fun selectQuality(option: StreamOption) {
        failedDirectUrls.remove(option.url)
        _uiState.value = _uiState.value.copy(
            activeStream = option,
            useProxy = false,
            qualityLocked = true,
        )
    }

    fun selectAutoQuality() {
        val best = pickBestStream(_uiState.value.streams) ?: return
        failedDirectUrls.clear()
        _uiState.value = _uiState.value.copy(
            activeStream = best,
            useProxy = false,
            qualityLocked = false,
        )
    }

    fun selectSubtitle(sub: SubtitleOption?) {
        _uiState.value = _uiState.value.copy(activeSubtitle = sub, subtitleCues = emptyList())
        if (sub != null) {
            loadCuesForSubtitle(sub)
        } else {
            cueLoadJob?.cancel()
        }
    }

    fun selectDub(dub: DubTrack, season: Int, episode: Int) {
        if (dub.subjectId == _uiState.value.activeDubId) return
        failedDirectUrls.clear()
        subtitleFetchJob?.cancel()
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(loading = true, error = null)
            try {
                // Never pass the previous audio track's detailPath when switching dubs
                val bundle = repository.getPlayback(dub.subjectId, season, episode, null)
                val best = pickBestStream(bundle.streams)
                if (best == null) {
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        error = "No stream available for ${dub.label}."
                    )
                    return@launch
                }
                val newSubs = if (bundle.subtitles.isNotEmpty()) bundle.subtitles else _uiState.value.subtitles
                val keepSub = _uiState.value.activeSubtitle ?: pickDefaultSubtitle(newSubs)
                _uiState.value = _uiState.value.copy(
                    loading = false,
                    streams = bundle.streams,
                    activeStream = best,
                    subtitles = newSubs,
                    activeSubtitle = keepSub,
                    useProxy = false,
                    qualityLocked = false,
                    resolvedLanguage = dub.label,
                    activeDubId = dub.subjectId,
                    dubs = if (bundle.dubs.isNotEmpty()) bundle.dubs else _uiState.value.dubs
                )
                if (keepSub != null) {
                    loadCuesForSubtitle(keepSub)
                } else if (newSubs.isEmpty()) {
                    fetchSubtitlesAsync(dub.subjectId, season, episode, bundle.resolvedSubjectId)
                }
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    loading = false,
                    error = e.message ?: "Failed to switch audio."
                )
            }
        }
    }

    fun reportCurrentStream(subjectId: String, title: String, mediaType: String, season: Int, episode: Int) {
        viewModelScope.launch {
            val srv = if (_uiState.value.useProxy) "Proxy" else (_uiState.value.activeStream?.quality ?: "S1 Direct")
            repository.submitBrokenStreamReport(
                subjectId = subjectId,
                title = title,
                mediaType = mediaType,
                season = season,
                episode = episode,
                server = srv,
            )
        }
    }

    fun prewarmNextEpisode(subjectId: String) {
        val cur = _uiState.value
        val nx = cur.nextEpisode ?: return
        val key = "$subjectId:${nx.season}:${nx.episode}"
        if (prewarmedNextKey == key) return
        prewarmedNextKey = key
        repository.prewarmPlayback(subjectId, nx.season, nx.episode, cur.detailPath)
    }

    fun switchToProxyFallback(fromError: Boolean = false): Boolean {
        val cur = _uiState.value
        val active = cur.activeStream ?: return false
        val canProxy = !active.url.contains("/api/torrent/stream/") && !active.url.contains("/api/sports/")

        // Respect manual quality lock: never downgrade on buffering stalls.
        // On a hard PlaybackException, retry the SAME quality via proxy before falling back.
        if (cur.qualityLocked) {
            if (!fromError) return false
            if (!cur.useProxy && canProxy) {
                failedDirectUrls.add(active.url)
                _uiState.value = cur.copy(useProxy = true)
                return true
            }
            // Both direct and proxy threw a hard error — fall through and unlock so playback can recover
        }

        if (!cur.useProxy) {
            failedDirectUrls.add(active.url)
        }
        // Try another lower-bitrate / alternate direct stream BEFORE touching slower VPS proxy
        val qualityRank = { q: String -> q.removeSuffix("p").toIntOrNull() ?: 720 }
        val activeRank = qualityRank(active.quality)
        val candidates = cur.streams.filter { it.url != active.url && it.url !in failedDirectUrls }
        val nextDirect = candidates
            .sortedWith(
                compareBy<StreamOption> {
                    if (qualityRank(it.quality) <= activeRank) 0 else 1
                }.thenByDescending {
                    qualityRank(it.quality)
                }
            )
            .firstOrNull()
        if (nextDirect != null) {
            _uiState.value = cur.copy(activeStream = nextDirect, useProxy = false, qualityLocked = false)
            return true
        }
        if (!cur.useProxy && canProxy) {
            _uiState.value = cur.copy(useProxy = true)
            return true
        }
        val idx = cur.streams.indexOfFirst { it.url == active.url }
        val next = if (idx >= 0 && idx + 1 < cur.streams.size) cur.streams[idx + 1] else null
        if (next != null) {
            _uiState.value = cur.copy(
                activeStream = next,
                useProxy = !next.url.contains("/api/torrent/stream/") && !next.url.contains("/api/sports/"),
                qualityLocked = false,
            )
            return true
        }
        return false
    }

    fun saveProgress(
        subjectId: String,
        positionMs: Long,
        durationMs: Long,
        overrideSeason: Int? = null,
        overrideEpisode: Int? = null,
        overrideRatio: Float? = null
    ) {
        if (subjectId.startsWith("sport_")) return
        if (overrideSeason == null && positionMs < 1_000L) return
        val cur = _uiState.value
        val effSe = overrideSeason ?: cur.season
        val effEp = overrideEpisode ?: cur.episode
        val effType = if (effSe > 0 || effEp > 0) "TV Series" else cur.type.ifBlank { "Movie" }
        val ratio = overrideRatio ?: if (durationMs > 0L) {
            (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0.05f, 1f)
        } else {
            0.05f
        }
        repository.saveProgressBackground(
            CinemaItem(
                id = subjectId,
                title = cur.title,
                posterUrl = cur.posterUrl,
                backdropUrl = cur.posterUrl,
                year = "",
                rating = "",
                genre = "",
                type = effType,
                detailPath = cur.detailPath,
                progressRatio = ratio,
                resumePositionMs = positionMs.coerceAtLeast(0L),
                resumeSeason = effSe,
                resumeEpisode = effEp
            )
        )
    }

    private fun pickBestStream(streams: List<StreamOption>): StreamOption? {
        if (streams.isEmpty()) return null
        val isH264 = { s: StreamOption ->
            s.codec.contains("h264", ignoreCase = true) || s.codec.contains("avc", ignoreCase = true)
        }
        val fitsFastBudget = { s: StreamOption -> s.sizeMb <= 0.0 || s.sizeMb <= 1250.0 }
        val fitsMedBudget = { s: StreamOption -> s.sizeMb <= 0.0 || s.sizeMb <= 1800.0 }
        return streams.firstOrNull { it.quality == "1080p" && isH264(it) && fitsFastBudget(it) }
            ?: streams.firstOrNull { it.quality == "720p" && isH264(it) && fitsFastBudget(it) }
            ?: streams.firstOrNull { it.quality == "1080p" && isH264(it) && fitsMedBudget(it) }
            ?: streams.firstOrNull { it.quality == "720p" && isH264(it) }
            ?: streams.firstOrNull { it.quality == "480p" && isH264(it) }
            ?: streams.firstOrNull { it.quality == "1080p" }
            ?: streams.firstOrNull { it.quality == "720p" }
            ?: streams.firstOrNull()
    }
}
