package com.cinematv.app.ui.screens

import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.PaddingValues
import com.cinematv.app.player.TvUpscaleEffects
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import android.util.TypedValue
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.cinematv.app.data.local.UserPreferencesStore
import com.cinematv.app.data.remote.CinemaApiService
import com.cinematv.app.data.remote.TvAdManager
import com.cinematv.app.data.remote.VastAdClient
import com.cinematv.app.data.remote.VastAdResult
import com.cinematv.app.ui.components.CinemaErrorView
import com.cinematv.app.ui.components.CinemaLoadingView
import com.cinematv.app.ui.components.TvSmartlinkAdView
import com.cinematv.app.ui.components.VastVideoAdOverlay
import com.cinematv.app.ui.theme.CinemaColors
import com.cinematv.app.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    subjectId: String,
    title: String,
    posterUrl: String,
    type: String,
    season: Int,
    episode: Int,
    detailPath: String?,
    resumePositionMs: Long,
    viewModel: PlayerViewModel,
    onBack: () -> Unit,
    onPlayNextEpisode: (season: Int, episode: Int) -> Unit = { _, _ -> },
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val activity = context as? Activity

    var showControls by remember { mutableStateOf(true) }
    var showQualityMenu by remember { mutableStateOf(false) }
    var showAudioMenu by remember { mutableStateOf(false) }
    var showSubtitleMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showSubStyleMenu by remember { mutableStateOf(false) }
    var showJumpMenu by remember { mutableStateOf(false) }
    var skipIntroDismissed by remember(subjectId, season, episode) { mutableStateOf(false) }
    val prefsStore = remember(context) { UserPreferencesStore(context.applicationContext) }
    var subColorIndex by remember { mutableIntStateOf(0) } // 0=White,1=Yellow,2=Cyan,3=Green
    var subBgIndex by remember { mutableIntStateOf(0) } // 0=Transparent,1=Semi-Black,2=Solid Black
    var subSizeIndex by remember { mutableIntStateOf(1) } // 0=Small,1=Medium,2=Large
    var subOffsetMs by remember { mutableIntStateOf(0) } // -5000..+5000 ms (0.5s steps)
    var subSdhFilter by remember { mutableStateOf(false) }
    LaunchedEffect(prefsStore) {
        prefsStore.subtitlePrefsFlow.collect { sp ->
            subColorIndex = sp.colorIndex
            subBgIndex = sp.bgIndex
            subSizeIndex = sp.sizeIndex
            subOffsetMs = sp.offsetMs
            subSdhFilter = sp.sdhFilter
        }
    }
    var showPauseAd by remember { mutableStateOf(false) }
    var wasPauseAdVisible by remember { mutableStateOf(false) }
    val pauseResumeFocus = remember { FocusRequester() }
    var showNextEpisodeOverlay by remember { mutableStateOf(false) }
    var nextEpSecondsLeft by remember { mutableIntStateOf(8) }
    val nextEpPlayFocus = remember { FocusRequester() }
    var showRatingOverlay by remember(subjectId, season, episode) { mutableStateOf(false) }
    var ratingOverlayShownOnce by remember(subjectId, season, episode) { mutableStateOf(false) }
    var seekPreviewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    val seekFrameCache = remember(subjectId, season, episode) {
        object : LruCache<Long, Bitmap>(24) {}
    }
    var pendingRestoreMs by remember(subjectId, season, episode) { mutableLongStateOf(resumePositionMs) }
    var seekPreviewActive by remember { mutableStateOf(false) }
    var seekPreviewTargetMs by remember { mutableLongStateOf(0L) }
    var seekPreviewDeltaSec by remember { mutableIntStateOf(0) }
    var seekPreviewRateLabel by remember { mutableStateOf("1x") }
    var seekPreviewTick by remember { mutableLongStateOf(0L) }
    var lastSeekStepAtMs by remember { mutableLongStateOf(0L) }
    var isRewindFocused by remember { mutableStateOf(false) }
    var isForwardFocused by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(true) }
    var isBuffering by remember { mutableStateOf(false) }
    var currentPositionMs by remember { mutableLongStateOf(resumePositionMs) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var embeddedSubtitleText by remember { mutableStateOf("") }
    var interactionTick by remember { mutableLongStateOf(0L) }
    val playPauseFocus = remember { FocusRequester() }

    // Native ExoPlayer VAST 3.0 pre-roll & post-roll state (non-blocking: main ExoPlayer buffers underneath)
    val playerUiScope = rememberCoroutineScope()
    val qoeApi = remember { CinemaApiService.create() }
    val qoeOpenMs = remember(subjectId, season, episode) { System.currentTimeMillis() }
    var qoeStartedOnce by remember(subjectId, season, episode) { mutableStateOf(false) }
    var qoeRebufferStartMs by remember(subjectId, season, episode) { mutableLongStateOf(0L) }
    fun emitTvQoe(event: String, ttffMs: Long = 0L, rebufferMs: Long = 0L, errorCode: String = "") {
        playerUiScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                qoeApi.logQoeEvent(
                    mapOf(
                        "platform" to "tv",
                        "event" to event,
                        "subject_id" to subjectId,
                        "quality" to state.activeStream?.quality.orEmpty(),
                        "source" to "moviebox",
                        "mode" to "exoplayer",
                        "ttff_ms" to ttffMs.coerceIn(0L, 120_000L),
                        "rebuffer_ms" to rebufferMs.coerceIn(0L, 300_000L),
                        "error_code" to errorCode.take(40),
                        "app_version" to com.cinematv.app.BuildConfig.VERSION_NAME,
                    )
                )
            }
        }
    }
    var showPreroll by remember { mutableStateOf(false) }
    var activeVastPreroll by remember { mutableStateOf<VastAdResult?>(null) }
    var prerollSkipAllowed by remember { mutableStateOf(false) }
    var prerollSmartlinkUrl by remember { mutableStateOf("https://uplcm.com/4/12213398") }

    var showPostroll by remember { mutableStateOf(false) }
    var activeVastPostroll by remember { mutableStateOf<VastAdResult?>(null) }
    var postrollSkipAllowed by remember { mutableStateOf(false) }
    var exitResolveInFlight by remember { mutableStateOf(false) }

    val playEpisodeWithAd: (Int, Int) -> Unit = { targetSeason, targetEp ->
        if (activity != null) {
            TvAdManager.requestInterstitial(
                activity = activity,
                placement = "next_episode",
                episodeIndex = targetEp,
                isLoadingSpinnerVisible = state.loading,
            ) {
                onPlayNextEpisode(targetSeason, targetEp)
            }
        } else {
            onPlayNextEpisode(targetSeason, targetEp)
        }
    }

    LaunchedEffect(showNextEpisodeOverlay) {
        if (showNextEpisodeOverlay) {
            nextEpSecondsLeft = 8
            delay(100L)
            runCatching { nextEpPlayFocus.requestFocus() }
            while (nextEpSecondsLeft > 0) {
                delay(1000L)
                nextEpSecondsLeft--
            }
            val nx = state.nextEpisode
            if (nx != null && showNextEpisodeOverlay) {
                showNextEpisodeOverlay = false
                playEpisodeWithAd(nx.season, nx.episode)
            }
        }
    }

    LaunchedEffect(subjectId, season, episode) {
        viewModel.loadStream(
            subjectId = subjectId,
            title = title,
            posterUrl = posterUrl,
            type = type,
            season = season,
            episode = episode,
            detailPath = detailPath,
        )
        TvAdManager.resetViewingSessionAdState()
        val adCfg = TvAdManager.getConfig()
        prerollSmartlinkUrl = adCfg.monetag.directLink
            .ifBlank { adCfg.adsterra.directLink }
            .ifBlank { adCfg.videoPreroll.sponsorUrl }
            .ifBlank { "https://uplcm.com/4/12213398" }
        val isLiveSport = subjectId.startsWith("sport_")
        var admobPrerollShown = false
        if (isLiveSport && activity != null) {
            TvAdManager.requestInterstitial(
                activity = activity,
                placement = "live_preroll",
                isLoadingSpinnerVisible = false,
            ) { shown ->
                admobPrerollShown = shown
            }
        }
        if (!admobPrerollShown && TvAdManager.shouldShowVastPreroll(adCfg)) {
            val tags = TvAdManager.getVastTagCandidates(adCfg, "preroll")
            val outerTimeoutMs = (adCfg.videoPreroll.prerollVastTimeoutMs.coerceIn(2500L, 4500L) + 4000L).coerceAtMost(8500L)
            val outcome = withTimeoutOrNull(outerTimeoutMs) {
                VastAdClient.resolveWithReason(
                    tagCandidates = tags,
                    timeoutMs = adCfg.videoPreroll.prerollVastTimeoutMs,
                    defaultSkipSec = adCfg.videoPreroll.skipDelaySeconds,
                    defaultDurationSec = adCfg.videoPreroll.durationSeconds,
                    webViewContext = context,
                )
            }
            val vastAd = outcome?.ad
            if (vastAd != null) {
                TvAdManager.markVastPrerollShown()
                activeVastPreroll = vastAd
                prerollSkipAllowed = false
                showPreroll = true
            } else {
                val reason = outcome?.reason?.take(12)?.ifBlank { "null" } ?: "outerto"
                TvAdManager.logVastEvent("ad_no_fill", "tv_vast_preroll_$reason")
            }
        }
    }

    val dataSourceFactory = remember(context) {
        OkHttpDataSource.Factory(CinemaApiService.sharedHttpClient).setDefaultRequestProperties(
            mapOf(
                "Referer" to "https://sflix.film/",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
            )
        )
    }

    val exoPlayer = remember(context) {
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                30_000, // minBufferMs: maintain 30s cushion during playback
                75_000, // maxBufferMs: read ahead aggressively up to 75s
                750,    // bufferForPlaybackMs: start video frames fast (<1s)
                2_000,  // bufferForPlaybackAfterRebufferMs: recover fast from dips
            )
            .setBackBuffer(15_000, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttrs, true)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT)
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
            .build()
            .apply {
                volume = 1f
                playWhenReady = true
            }
    }

    val triggerVastExitOrBack: (com.cinematv.app.data.model.AdConfigDto) -> Unit = exitLabel@{ adCfg ->
        if (showPostroll || exitResolveInFlight) return@exitLabel
        if (!TvAdManager.shouldShowVastExit(adCfg)) {
            onBack()
        } else {
            exitResolveInFlight = true
            playerUiScope.launch {
                val tags = TvAdManager.getVastTagCandidates(adCfg, "exit")
                val outerTimeoutMs = (adCfg.videoPreroll.prerollVastTimeoutMs.coerceIn(2500L, 4500L) + 4000L).coerceAtMost(8500L)
                val outcome = withTimeoutOrNull(outerTimeoutMs) {
                    VastAdClient.resolveWithReason(
                        tagCandidates = tags,
                        timeoutMs = adCfg.videoPreroll.prerollVastTimeoutMs,
                        defaultSkipSec = adCfg.videoPreroll.skipDelaySeconds,
                        defaultDurationSec = adCfg.videoPreroll.durationSeconds,
                        webViewContext = context,
                    )
                }
                exitResolveInFlight = false
                val vastAd = outcome?.ad
                if (vastAd != null) {
                    TvAdManager.markVastExitShown()
                    activeVastPostroll = vastAd
                    postrollSkipAllowed = false
                    showPostroll = true
                } else {
                    val reason = outcome?.reason?.take(12)?.ifBlank { "null" } ?: "outerto"
                    TvAdManager.logVastEvent("ad_no_fill", "tv_vast_exit_$reason")
                    onBack()
                }
            }
        }
    }

    val handleExitRequest: () -> Unit = {
        viewModel.saveProgress(subjectId, exoPlayer.currentPosition, exoPlayer.duration)
        val watchedSec = (exoPlayer.currentPosition / 1000L).toInt().coerceAtLeast(0)
        val adCfg = TvAdManager.getCachedOrDefault()
        exoPlayer.pause()
        if (activity != null) {
            TvAdManager.requestInterstitial(
                activity = activity,
                placement = "player_exit",
                watchedSeconds = watchedSec,
                isLoadingSpinnerVisible = state.loading,
            ) { shown ->
                if (shown) onBack() else triggerVastExitOrBack(adCfg)
            }
        } else {
            triggerVastExitOrBack(adCfg)
        }
    }

    BackHandler {
        when {
            showPostroll -> if (postrollSkipAllowed) {
                showPostroll = false
                activeVastPostroll = null
                onBack()
            }
            showPreroll -> if (prerollSkipAllowed) {
                showPreroll = false
                activeVastPreroll = null
                if (!showPauseAd) exoPlayer.playWhenReady = true
            }
            showPauseAd -> {
                showPauseAd = false
                exoPlayer.play()
            }
            showSubStyleMenu -> showSubStyleMenu = false
            showMoreMenu -> showMoreMenu = false
            showAudioMenu -> showAudioMenu = false
            showQualityMenu -> showQualityMenu = false
            showSubtitleMenu -> showSubtitleMenu = false
            showControls -> showControls = false
            else -> handleExitRequest()
        }
    }

    val latestActiveSub by rememberUpdatedState(state.activeSubtitle)

    LaunchedEffect(state.loading) {
        if (state.loading) {
            exoPlayer.pause()
        }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (!playing) {
                    viewModel.saveProgress(subjectId, exoPlayer.currentPosition, exoPlayer.duration)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = (playbackState == Player.STATE_BUFFERING)
                if (playbackState == Player.STATE_BUFFERING && qoeStartedOnce && qoeRebufferStartMs == 0L) {
                    qoeRebufferStartMs = System.currentTimeMillis()
                }
                if (playbackState == Player.STATE_READY) {
                    val nowMs = System.currentTimeMillis()
                    if (!qoeStartedOnce) {
                        qoeStartedOnce = true
                        emitTvQoe("start", ttffMs = (nowMs - qoeOpenMs).coerceAtLeast(0L))
                    } else if (qoeRebufferStartMs > 0L) {
                        val reb = (nowMs - qoeRebufferStartMs).coerceAtLeast(0L)
                        qoeRebufferStartMs = 0L
                        if (reb >= 300L) emitTvQoe("rebuffer", rebufferMs = reb)
                    }
                    durationMs = exoPlayer.duration.coerceAtLeast(0L)
                    if (pendingRestoreMs > 0L) {
                        if (kotlin.math.abs(exoPlayer.currentPosition - pendingRestoreMs) > 3_000L) {
                            exoPlayer.seekTo(pendingRestoreMs)
                        }
                        pendingRestoreMs = 0L
                    }
                } else if (playbackState == Player.STATE_ENDED) {
                    val nx = state.nextEpisode
                    if (nx != null) {
                        viewModel.saveProgress(
                            subjectId = subjectId,
                            positionMs = 0L,
                            durationMs = 0L,
                            overrideSeason = nx.season,
                            overrideEpisode = nx.episode,
                            overrideRatio = 0.02f
                        )
                        showNextEpisodeOverlay = true
                    } else {
                        viewModel.saveProgress(subjectId, exoPlayer.duration.coerceAtLeast(1L), exoPlayer.duration.coerceAtLeast(1L))
                        handleExitRequest()
                    }
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                val sub = latestActiveSub
                if (sub == null) {
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build()
                } else {
                    val builder = exoPlayer.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setPreferredTextLanguage(sub.code.ifBlank { sub.language })
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
                    for (group in textGroups) {
                        for (i in 0 until group.length) {
                            val fmt = group.getTrackFormat(i)
                            if (fmt.id == sub.id || fmt.label.equals(sub.language, ignoreCase = true) || fmt.language.equals(sub.code.ifBlank { sub.language }, ignoreCase = true)) {
                                builder.setOverrideForType(androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, i))
                                break
                            }
                        }
                    }
                    exoPlayer.trackSelectionParameters = builder.build()
                }
            }

            override fun onCues(cueGroup: CueGroup) {
                embeddedSubtitleText = cueGroup.cues
                    .mapNotNull { it.text?.toString()?.trim()?.takeIf { s -> s.isNotBlank() } }
                    .joinToString("\n")
            }

            override fun onPlayerError(error: PlaybackException) {
                emitTvQoe("error", errorCode = "exo_${error.errorCode}")
                viewModel.switchToProxyFallback(fromError = true)
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            viewModel.saveProgress(subjectId, exoPlayer.currentPosition, exoPlayer.duration)
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    val activeStream = state.activeStream
    val activeSub = state.activeSubtitle

    LaunchedEffect(state.loading, activeStream?.url, state.contentRating, state.contentReasons) {
        if (!state.loading && activeStream != null && !ratingOverlayShownOnce) {
            val hasRating = !state.contentRating.isNullOrBlank() || state.contentReasons.isNotEmpty()
            if (hasRating) {
                ratingOverlayShownOnce = true
                showRatingOverlay = true
                delay(6500L)
                showRatingOverlay = false
            }
        }
    }

    val seekSourceUrl = remember(activeStream?.url, state.useProxy) {
        val raw = activeStream?.url.orEmpty()
        if (raw.isBlank()) "" else if (state.useProxy) CinemaApiService.buildProxyStreamUrl(raw) else raw
    }

    var seekPreviewUnavailable by remember(seekSourceUrl) { mutableStateOf(false) }

    // Pre-initialize MediaMetadataRetriever in the background for VOD MP4s so seek frames appear instantly
    LaunchedEffect(seekSourceUrl) {
        seekPreviewBitmap = null
        seekPreviewUnavailable = false
        if (seekSourceUrl.isBlank() || subjectId.startsWith("sport_") || seekSourceUrl.contains(".m3u8")) {
            seekPreviewUnavailable = true
        }
    }

    LaunchedEffect(seekPreviewActive, seekSourceUrl) {
        if (!seekPreviewActive || seekSourceUrl.isBlank() || seekPreviewUnavailable) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            var initialized = false
            try {
                val ref = activeStream?.referer?.takeIf { it.isNotBlank() } ?: "https://sflix.film/"
                val hdrs = mapOf(
                    "Referer" to ref,
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
                )
                val ready = withTimeoutOrNull(4500L) {
                    retriever.setDataSource(seekSourceUrl, hdrs)
                    true
                } ?: false
                if (!ready) {
                    withContext(Dispatchers.Main) { seekPreviewUnavailable = true }
                    return@withContext
                }
                initialized = true
                var lastBucket = -1L
                while (seekPreviewActive) {
                    val target = seekPreviewTargetMs
                    val bucket = target / 3000L
                    if (bucket != lastBucket) {
                        lastBucket = bucket
                        val cached = seekFrameCache.get(bucket)
                        if (cached != null && !cached.isRecycled) {
                            withContext(Dispatchers.Main) { seekPreviewBitmap = cached }
                        } else {
                            val frame = withTimeoutOrNull(2500L) {
                                runCatching {
                                    retriever.getFrameAtTime(target * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                }.getOrNull()
                            }
                            if (frame != null) {
                                val scaled = Bitmap.createScaledBitmap(frame, 320, 180, true).also {
                                    if (it !== frame) frame.recycle()
                                }
                                seekFrameCache.put(bucket, scaled)
                                withContext(Dispatchers.Main) { seekPreviewBitmap = scaled }
                            }
                        }
                    }
                    delay(120L)
                }
            } catch (_: Throwable) {
                withContext(Dispatchers.Main) { seekPreviewUnavailable = true }
            } finally {
                if (initialized) runCatching { retriever.release() } else runCatching { retriever.release() }
            }
        }
    }

    // Auto-failover or step down bitrate if buffering stalls (>18s on initial large-moov start, >10s mid-play/Live).
    // Never downgrade when the user explicitly locked a quality in the Video Quality menu.
    LaunchedEffect(isBuffering, activeStream?.url, state.useProxy, state.qualityLocked, state.loading, showPreroll, showPauseAd) {
        if (isBuffering && !state.qualityLocked && !state.loading && !showPreroll && !showPauseAd && activeStream != null) {
            val stallBudgetMs = when {
                subjectId.startsWith("sport_") -> 10_000L
                currentPositionMs < 2_000L -> 18_000L
                else -> 10_000L
            }
            delay(stallBudgetMs)
            if (isBuffering && !state.qualityLocked && !state.loading && !showPreroll && !showPauseAd) {
                viewModel.switchToProxyFallback(fromError = false)
            }
        }
    }

    LaunchedEffect(activeStream?.url, state.useProxy) {
        if (activeStream == null) return@LaunchedEffect
        val streamRef = activeStream.referer.takeIf { it.isNotBlank() } ?: "https://sflix.film/"
        val streamOrigin = runCatching {
            val u = Uri.parse(streamRef)
            if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) "${u.scheme}://${u.host}" else "https://sflix.film"
        }.getOrDefault("https://sflix.film")
        dataSourceFactory.setDefaultRequestProperties(
            mapOf(
                "Referer" to streamRef,
                "Origin" to streamOrigin,
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
            )
        )
        val targetUrl = if (state.useProxy) {
            CinemaApiService.buildProxyStreamUrl(activeStream.url, streamRef)
        } else {
            activeStream.url
        }

        val restorePos = if (exoPlayer.currentPosition > 1000L) exoPlayer.currentPosition else resumePositionMs
        val mediaBuilder = MediaItem.Builder().setUri(Uri.parse(targetUrl))
        if (restorePos > 0L) {
            exoPlayer.setMediaItem(mediaBuilder.build(), restorePos)
        } else {
            exoPlayer.setMediaItem(mediaBuilder.build())
        }
        exoPlayer.prepare()
        exoPlayer.playWhenReady = !showPreroll
    }

    LaunchedEffect(activeSub?.url, state.subtitleCues.isNotEmpty()) {
        val builder = exoPlayer.trackSelectionParameters.buildUpon()
        if (activeSub == null || state.subtitleCues.isNotEmpty()) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            builder.setPreferredTextLanguage(activeSub.code.ifBlank { activeSub.language })
        }
        exoPlayer.trackSelectionParameters = builder.build()
    }

    LaunchedEffect(showPreroll) {
        if (!showPreroll && state.activeStream != null && !exoPlayer.isPlaying) {
            exoPlayer.playWhenReady = true
            exoPlayer.play()
        }
    }

    LaunchedEffect(exoPlayer) {
        var tick = 0
        while (true) {
            currentPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            durationMs = exoPlayer.duration.coerceAtLeast(0L)
            tick++
            if (tick % 20 == 0 && exoPlayer.isPlaying && currentPositionMs >= 1_000L) {
                viewModel.saveProgress(subjectId, currentPositionMs, durationMs)
                if (durationMs > 60_000L && currentPositionMs >= (durationMs * 0.78).toLong()) {
                    viewModel.prewarmNextEpisode(subjectId)
                }
            }
            delay(160L)
        }
    }

    LaunchedEffect(showControls, isPlaying, interactionTick, showQualityMenu, showAudioMenu, showSubtitleMenu, showSubStyleMenu, showMoreMenu, showPauseAd) {
        if (showControls && isPlaying && !showQualityMenu && !showAudioMenu && !showSubtitleMenu && !showSubStyleMenu && !showMoreMenu && !showPauseAd) {
            delay(5000L)
            showControls = false
        }
    }

    LaunchedEffect(seekPreviewTick) {
        if (seekPreviewTick > 0L) {
            seekPreviewActive = true
            delay(1400L)
            seekPreviewActive = false
            seekPreviewDeltaSec = 0
        }
    }

    LaunchedEffect(showPauseAd) {
        if (showPauseAd) {
            wasPauseAdVisible = true
            delay(80L)
            runCatching { pauseResumeFocus.requestFocus() }
        } else if (wasPauseAdVisible) {
            wasPauseAdVisible = false
            showControls = true
            delay(80L)
            runCatching { playPauseFocus.requestFocus() }
        }
    }

    val triggerPauseWithSmartlink: () -> Unit = {
        exoPlayer.pause()
        val adCfg = TvAdManager.getCachedOrDefault()
        if (!showPreroll && !showPostroll && TvAdManager.shouldShowPauseAd(adCfg)) {
            TvAdManager.markPauseAdShown()
            showPauseAd = true
        }
    }

    var resizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var tvUpscaleEnhanced by remember { mutableStateOf(false) }
    var streamReported by remember(subjectId, season, episode) { mutableStateOf(false) }
    val scaleLabel = when (resizeMode) {
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Zoom"
        AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Fill"
        else -> "Fit"
    }

    LaunchedEffect(resizeMode) {
        exoPlayer.videoScalingMode = if (resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM) {
            C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
        } else {
            C.VIDEO_SCALING_MODE_SCALE_TO_FIT
        }
    }

    // Keep hardware zero-copy Surface decoding active so toggling Upscale never stalls MediaCodec
    LaunchedEffect(tvUpscaleEnhanced) {
        exoPlayer.videoScalingMode = if (resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM) {
            C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
        } else {
            C.VIDEO_SCALING_MODE_SCALE_TO_FIT
        }
    }

    LaunchedEffect(showControls, showPreroll, state.loading, showQualityMenu, showAudioMenu, showSubtitleMenu, showSubStyleMenu, showMoreMenu, showPauseAd) {
        if (showControls && !showPreroll && !state.loading && !showQualityMenu && !showAudioMenu && !showSubtitleMenu && !showSubStyleMenu && !showMoreMenu && !showPostroll && !showPauseAd) {
            delay(80L)
            runCatching { playPauseFocus.requestFocus() }
        }
    }

    val triggerSeekStep: (Int, Int) -> Unit = { dir, repeatCount ->
        val now = android.os.SystemClock.uptimeMillis()
        // Throttle key-repeat floods so holding fast-forward/rewind stays smooth and controllable
        if (repeatCount > 0 && (now - lastSeekStepAtMs) < 120L) {
            // Skip intermediate repeat frames while keeping preview alive
            seekPreviewTick++
        } else {
            lastSeekStepAtMs = now
            val (stepSec, rateLabel) = when {
                repeatCount > 30 -> 35 to "6x"
                repeatCount > 16 -> 25 to "4x"
                repeatCount > 6 -> 15 to "2x"
                else -> 10 to "1x"
            }
            val basePos = if (seekPreviewActive) seekPreviewTargetMs else exoPlayer.currentPosition.coerceAtLeast(0L)
            val rawTarget = basePos + (dir * stepSec * 1000L)
            val maxPos = if (durationMs > 0L) durationMs else Long.MAX_VALUE
            val clamped = rawTarget.coerceIn(0L, maxPos)
            seekPreviewTargetMs = clamped
            seekPreviewDeltaSec += dir * stepSec
            seekPreviewRateLabel = rateLabel
            seekPreviewTick++
            exoPlayer.seekTo(clamped)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyUp) {
                    val kc = event.nativeKeyEvent.keyCode
                    if ((kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER) &&
                        showControls && !showQualityMenu && !showAudioMenu && !showSubtitleMenu && !showSubStyleMenu && !showMoreMenu && !showPauseAd &&
                        (isRewindFocused || isForwardFocused)
                    ) {
                        return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent false
                }
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                interactionTick++
                when (event.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_BACK -> {
                        when {
                            showPostroll -> {
                                if (postrollSkipAllowed) {
                                    showPostroll = false
                                    activeVastPostroll = null
                                    onBack()
                                }
                                true
                            }
                            showPreroll -> {
                                if (prerollSkipAllowed) {
                                    showPreroll = false
                                    activeVastPreroll = null
                                    if (!showPauseAd) exoPlayer.playWhenReady = true
                                }
                                true
                            }
                            showPauseAd -> { showPauseAd = false; exoPlayer.play(); true }
                            showSubStyleMenu -> { showSubStyleMenu = false; true }
                            showQualityMenu -> { showQualityMenu = false; true }
                            showSubtitleMenu -> { showSubtitleMenu = false; true }
                            showControls -> { showControls = false; true }
                            else -> { handleExitRequest(); true }
                        }
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        if (showPauseAd) {
                            showPauseAd = false
                            exoPlayer.play()
                        } else if (exoPlayer.isPlaying) {
                            triggerPauseWithSmartlink()
                        } else {
                            exoPlayer.play()
                        }
                        showControls = true
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        if (!showControls && !showPauseAd) {
                            showControls = true
                            true
                        } else if (showControls && !showQualityMenu && !showSubtitleMenu && !showSubStyleMenu && !showPauseAd && isRewindFocused) {
                            triggerSeekStep(-1, event.nativeKeyEvent.repeatCount)
                            true
                        } else if (showControls && !showQualityMenu && !showSubtitleMenu && !showSubStyleMenu && !showPauseAd && isForwardFocused) {
                            triggerSeekStep(1, event.nativeKeyEvent.repeatCount)
                            true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (!showControls && !showPauseAd) {
                            triggerSeekStep(-1, event.nativeKeyEvent.repeatCount)
                            showControls = true
                            true
                        } else if (event.nativeKeyEvent.repeatCount > 0 && !showQualityMenu && !showSubtitleMenu && !showSubStyleMenu && !showPauseAd) {
                            triggerSeekStep(-1, event.nativeKeyEvent.repeatCount)
                            true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (!showControls && !showPauseAd) {
                            triggerSeekStep(1, event.nativeKeyEvent.repeatCount)
                            showControls = true
                            true
                        } else if (event.nativeKeyEvent.repeatCount > 0 && !showQualityMenu && !showSubtitleMenu && !showSubStyleMenu && !showPauseAd) {
                            triggerSeekStep(1, event.nativeKeyEvent.repeatCount)
                            true
                        } else {
                            false
                        }
                    }
                    else -> {
                        if (!showControls) showControls = true
                        false
                    }
                }
            },
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = false
                    keepScreenOn = true
                    this.resizeMode = resizeMode
                }
            },
            update = { pv ->
                if (pv.resizeMode != resizeMode) {
                    pv.resizeMode = resizeMode
                    pv.findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)?.let { frame ->
                        frame.resizeMode = resizeMode
                        frame.requestLayout()
                    }
                    pv.requestLayout()
                }
                pv.subtitleView?.let { sv ->
                    sv.visibility = if (activeSub != null && state.subtitleCues.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                    val fg = when (subColorIndex) {
                        1 -> AndroidColor.parseColor("#FACC15")
                        2 -> AndroidColor.parseColor("#38BDF8")
                        3 -> AndroidColor.parseColor("#4ADE80")
                        else -> AndroidColor.WHITE
                    }
                    val bg = when (subBgIndex) {
                        1 -> AndroidColor.argb(145, 0, 0, 0)
                        2 -> AndroidColor.argb(235, 0, 0, 0)
                        else -> AndroidColor.TRANSPARENT
                    }
                    val sizeSp = when (subSizeIndex) {
                        0 -> 16f
                        2 -> 28f
                        else -> 22f
                    }
                    sv.setApplyEmbeddedStyles(false)
                    sv.setApplyEmbeddedFontSizes(false)
                    sv.setStyle(
                        CaptionStyleCompat(
                            fg,
                            bg,
                            AndroidColor.TRANSPARENT,
                            CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                            AndroidColor.BLACK,
                            null
                        )
                    )
                    sv.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
                    sv.setBottomPaddingFraction(if (showControls) 0.22f else 0.04f)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (state.loading) {
            CinemaLoadingView("Resolving stream…")
        } else if (state.error != null) {
            CinemaErrorView(
                message = state.error ?: "Playback failed",
                onRetry = {
                    viewModel.loadStream(subjectId, title, posterUrl, type, season, episode, detailPath)
                },
            )
        } else if (isBuffering) {
            val inf = rememberInfiniteTransition(label = "yt_buf")
            val rot by inf.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 850, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "yt_rot",
            )
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(Color(0x99000000)),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(44.dp)) {
                    drawArc(
                        color = Color.White.copy(alpha = 0.2f),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
                    )
                    drawArc(
                        color = Color.White,
                        startAngle = rot,
                        sweepAngle = 250f,
                        useCenter = false,
                        style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }
        }

        val vastPre = activeVastPreroll
        if (showPreroll && vastPre != null) {
            Dialog(
                onDismissRequest = {
                    if (prerollSkipAllowed) {
                        showPreroll = false
                        activeVastPreroll = null
                        if (!showPauseAd) exoPlayer.playWhenReady = true
                    }
                },
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    dismissOnBackPress = prerollSkipAllowed,
                    dismissOnClickOutside = false,
                ),
            ) {
                VastVideoAdOverlay(
                    ad = vastPre,
                    placement = "tv_vast_preroll",
                    skipLabelPrefix = "Skip Ad",
                    onSkipAllowedChanged = { prerollSkipAllowed = it },
                    onFinished = {
                        showPreroll = false
                        activeVastPreroll = null
                        if (!showPauseAd && !showPostroll) exoPlayer.playWhenReady = true
                    },
                )
            }
        }

        val vastPost = activeVastPostroll
        if (showPostroll && vastPost != null) {
            Dialog(
                onDismissRequest = {
                    if (postrollSkipAllowed) {
                        showPostroll = false
                        activeVastPostroll = null
                        onBack()
                    }
                },
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    dismissOnBackPress = postrollSkipAllowed,
                    dismissOnClickOutside = false,
                ),
            ) {
                VastVideoAdOverlay(
                    ad = vastPost,
                    placement = "tv_vast_exit",
                    skipLabelPrefix = "Skip & Exit",
                    onSkipAllowedChanged = { postrollSkipAllowed = it },
                    onFinished = {
                        showPostroll = false
                        activeVastPostroll = null
                        onBack()
                    },
                )
            }
        }

        AnimatedVisibility(
            visible = showControls && state.error == null && !showPreroll && !showPostroll,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to CinemaColors.ObsidianBg.copy(alpha = 0.85f),
                            0.3f to Color.Transparent,
                            0.65f to Color.Transparent,
                            1.0f to CinemaColors.ObsidianBg.copy(alpha = 0.92f),
                        )
                    )
                    .padding(horizontal = 44.dp, vertical = 32.dp),
            ) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        IconButton(
                            onClick = handleExitRequest,
                            colors = IconButtonDefaults.colors(
                                containerColor = Color(0xFF1A1526),
                                contentColor = Color.White,
                                focusedContainerColor = Color(0xFFE11D48),
                                focusedContentColor = Color.White,
                            ),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = state.title.ifBlank { title },
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (!state.contentRating.isNullOrBlank()) {
                                    Text(
                                        text = state.contentRating!!,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0xFFE11D48))
                                            .padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            if (type.equals("series", ignoreCase = true) || season > 0) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "S$season • E$episode",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = CinemaColors.ElectricCyan,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(CinemaColors.ElectricCyan.copy(alpha = 0.14f))
                                            .padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                    val qualityBadge = activeStream?.quality ?: "HD"
                                    Text(
                                        text = qualityBadge,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = CinemaColors.GoldAccent,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val pillPad = PaddingValues(horizontal = 13.dp, vertical = 8.dp)
                        val darkPill = ButtonDefaults.colors(
                            containerColor = Color(0xD9141926),
                            contentColor = Color(0xFFF1F5F9),
                            focusedContainerColor = CinemaColors.ElectricCyan,
                            focusedContentColor = Color(0xFF0A0D14),
                        )
                        val audioPill = ButtonDefaults.colors(
                            containerColor = Color(0xD92B1528),
                            contentColor = Color(0xFFFDA4AF),
                            focusedContainerColor = CinemaColors.ElectricCyan,
                            focusedContentColor = Color(0xFF0A0D14),
                        )

                        Button(
                            onClick = {
                                resizeMode = when (resizeMode) {
                                    AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                                }
                            },
                            contentPadding = pillPad,
                            colors = darkPill,
                            border = ButtonDefaults.border(
                                border = Border(BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))),
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                        ) {
                            Icon(Icons.Rounded.AspectRatio, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(scaleLabel, maxLines = 1, softWrap = false)
                        }

                        Button(
                            onClick = {
                                showQualityMenu = !showQualityMenu
                                showAudioMenu = false
                                showSubtitleMenu = false
                                showMoreMenu = false
                            },
                            contentPadding = pillPad,
                            colors = darkPill,
                            border = ButtonDefaults.border(
                                border = Border(BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))),
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                        ) {
                            Icon(Icons.Rounded.HighQuality, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(activeStream?.quality ?: "Auto", maxLines = 1, softWrap = false)
                        }

                        Button(
                            onClick = {
                                if (state.dubs.isNotEmpty()) {
                                    showAudioMenu = !showAudioMenu
                                    showQualityMenu = false
                                    showSubtitleMenu = false
                                    showMoreMenu = false
                                }
                            },
                            contentPadding = pillPad,
                            colors = audioPill,
                            border = ButtonDefaults.border(
                                border = Border(BorderStroke(1.dp, Color(0xFFF43F5E).copy(alpha = 0.35f))),
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                        ) {
                            val audioLabel = state.dubs.firstOrNull { it.subjectId == state.activeDubId }?.label
                                ?: state.resolvedLanguage
                                ?: "Original"
                            Text("Audio: ${audioLabel.take(12)}", maxLines = 1, softWrap = false)
                        }

                        Button(
                            onClick = {
                                showSubtitleMenu = !showSubtitleMenu
                                showQualityMenu = false
                                showAudioMenu = false
                                showMoreMenu = false
                                showSubStyleMenu = false
                            },
                            contentPadding = pillPad,
                            colors = darkPill,
                            border = ButtonDefaults.border(
                                border = Border(BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))),
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                        ) {
                            Icon(Icons.Rounded.ClosedCaption, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                            val subShort = activeSub?.language?.substringBefore(" (")?.take(10)
                            Text(subShort ?: "CC Off", maxLines = 1, softWrap = false)
                        }

                        Button(
                            onClick = {
                                showMoreMenu = !showMoreMenu
                                showQualityMenu = false
                                showAudioMenu = false
                                showSubtitleMenu = false
                                showSubStyleMenu = false
                            },
                            contentPadding = pillPad,
                            colors = darkPill,
                            border = ButtonDefaults.border(
                                border = Border(BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))),
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                        ) {
                            Text("More", maxLines = 1, softWrap = false)
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val progressFraction = if (durationMs > 0L) {
                        (currentPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    } else 0f

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = formatMs(currentPositionMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFFE2E8F0),
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(Color.White.copy(alpha = 0.22f)),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(progressFraction)
                                    .background(CinemaColors.ElectricCyan),
                            )
                        }
                        Text(
                            text = formatMs(durationMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFF94A3B8),
                        )
                    }

                    val bottomPillPad = PaddingValues(horizontal = 18.dp, vertical = 9.dp)
                    val bottomDarkPill = ButtonDefaults.colors(
                        containerColor = Color(0xCC161B26),
                        contentColor = Color(0xFFE2E8F0),
                        focusedContainerColor = CinemaColors.ElectricCyan,
                        focusedContentColor = Color(0xFF0A0D14),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val prevEp = state.previousEpisode
                        if (prevEp != null) {
                            Button(
                                onClick = { playEpisodeWithAd(prevEp.season, prevEp.episode) },
                                contentPadding = bottomPillPad,
                                colors = bottomDarkPill,
                                shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                            ) {
                                Text("Prev episode", maxLines = 1, softWrap = false)
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                        }

                        Button(
                            onClick = { triggerSeekStep(-1, 0) },
                            modifier = Modifier.onFocusChanged { isRewindFocused = it.isFocused },
                            contentPadding = bottomPillPad,
                            colors = bottomDarkPill,
                            shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                        ) {
                            Text("-10 s", maxLines = 1, softWrap = false)
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Button(
                            onClick = {
                                if (exoPlayer.isPlaying) triggerPauseWithSmartlink() else exoPlayer.play()
                            },
                            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                            colors = ButtonDefaults.colors(
                                containerColor = CinemaColors.PrimeBlue,
                                contentColor = Color.White,
                                focusedContainerColor = CinemaColors.ElectricCyan,
                                focusedContentColor = Color(0xFF0A0D14),
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                            modifier = Modifier.focusRequester(playPauseFocus),
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (isPlaying) "Pause" else "Play", fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Button(
                            onClick = { triggerSeekStep(1, 0) },
                            modifier = Modifier.onFocusChanged { isForwardFocused = it.isFocused },
                            contentPadding = bottomPillPad,
                            colors = bottomDarkPill,
                            shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                        ) {
                            Text("+10 s", maxLines = 1, softWrap = false)
                        }

                        val nextEpBtn = state.nextEpisode
                        if (nextEpBtn != null) {
                            Spacer(modifier = Modifier.width(10.dp))
                            Button(
                                onClick = { playEpisodeWithAd(nextEpBtn.season, nextEpBtn.episode) },
                                contentPadding = bottomPillPad,
                                colors = bottomDarkPill,
                                shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                            ) {
                                Text("Next episode", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }

        if (seekPreviewActive) {
            val previewFraction = if (durationMs > 0L) {
                (seekPreviewTargetMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            val horizBias = (previewFraction * 2f - 1f).coerceIn(-0.82f, 0.82f)
            Column(
                modifier = Modifier
                    .align(BiasAlignment(horizBias, 1f))
                    .padding(start = 44.dp, end = 44.dp, bottom = 118.dp)
                    .width(224.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(CinemaColors.DeepSurface.copy(alpha = 0.94f))
                    .border(1.5.dp, CinemaColors.ElectricCyan.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    .padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(106.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0A0D14)),
                    contentAlignment = Alignment.Center,
                ) {
                    val liveBmp = seekPreviewBitmap
                    if (liveBmp != null && !liveBmp.isRecycled) {
                        Image(
                            bitmap = liveBmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Text(
                            text = if (seekPreviewUnavailable) formatMs(seekPreviewTargetMs) else "Loading scene…",
                            style = if (seekPreviewUnavailable) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelSmall,
                            fontWeight = if (seekPreviewUnavailable) FontWeight.Bold else FontWeight.Normal,
                            color = Color.White.copy(alpha = if (seekPreviewUnavailable) 0.9f else 0.65f),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(CinemaColors.PrimeBlue)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        val sign = if (seekPreviewDeltaSec >= 0) "+" else ""
                        Text(
                            text = "${sign}${seekPreviewDeltaSec}s · $seekPreviewRateLabel",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Text(
                    text = "${formatMs(seekPreviewTargetMs)} / ${formatMs(durationMs)}",
                    style = MaterialTheme.typography.titleSmall,
                    color = CinemaColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.2f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(previewFraction)
                            .background(CinemaColors.ElectricCyan),
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = showRatingOverlay && !state.contentRating.isNullOrBlank(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = 84.dp, start = 28.dp),
        ) {
            val ratingText = state.contentRating ?: ""
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(CinemaColors.DeepSurface.copy(alpha = 0.92f))
                    .border(1.5.dp, Color(0xFFDC2626).copy(alpha = 0.85f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = ratingText,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFFDC2626))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
                Column {
                    Text(
                        text = "Content Advisory",
                        style = MaterialTheme.typography.labelMedium,
                        color = CinemaColors.GoldAccent,
                        fontWeight = FontWeight.Bold,
                    )
                    if (state.contentReasons.isNotEmpty()) {
                        Text(
                            text = "Rated for: ${state.contentReasons.joinToString(" • ")}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = CinemaColors.TextPrimary,
                        )
                    }
                }
            }
        }

        if (showPauseAd) {
            Dialog(
                onDismissRequest = {
                    showPauseAd = false
                    exoPlayer.play()
                },
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    dismissOnBackPress = true,
                    dismissOnClickOutside = false,
                ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(CinemaColors.ObsidianBg.copy(alpha = 0.92f))
                        .padding(48.dp),
                ) {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = "PAUSED · SPONSORED",
                            style = MaterialTheme.typography.labelMedium,
                            color = CinemaColors.GoldAccent,
                        )
                        TvSmartlinkAdView(smartlinkUrl = prerollSmartlinkUrl)
                        Button(
                            onClick = {
                                showPauseAd = false
                                exoPlayer.play()
                            },
                            modifier = Modifier.focusRequester(pauseResumeFocus),
                            colors = ButtonDefaults.colors(
                                containerColor = Color.White,
                                contentColor = CinemaColors.ObsidianBg,
                                focusedContainerColor = CinemaColors.PrimeBlue,
                                focusedContentColor = Color.White,
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                        ) {
                            Text("▶ Resume Movie", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        val nextEp = state.nextEpisode
        if (showNextEpisodeOverlay && nextEp != null) {
            Dialog(
                onDismissRequest = {
                    showNextEpisodeOverlay = false
                    handleExitRequest()
                },
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    dismissOnBackPress = true,
                    dismissOnClickOutside = false,
                ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(CinemaColors.ObsidianBg.copy(alpha = 0.92f))
                        .padding(48.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .width(520.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(CinemaColors.DeepSurface)
                            .border(1.dp, CinemaColors.GlassBorder, RoundedCornerShape(18.dp))
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = "UP NEXT • SEASON ${nextEp.season} EPISODE ${nextEp.episode}",
                            style = MaterialTheme.typography.labelMedium,
                            color = CinemaColors.ElectricCyan,
                        )
                        Text(
                            text = nextEp.title.ifBlank { "Episode ${nextEp.episode}" },
                            style = MaterialTheme.typography.headlineMedium,
                            color = CinemaColors.TextPrimary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(
                                onClick = {
                                    showNextEpisodeOverlay = false
                                    playEpisodeWithAd(nextEp.season, nextEp.episode)
                                },
                                modifier = Modifier.focusRequester(nextEpPlayFocus),
                                colors = ButtonDefaults.colors(
                                    containerColor = Color.White,
                                    contentColor = CinemaColors.ObsidianBg,
                                    focusedContainerColor = CinemaColors.PrimeBlue,
                                    focusedContentColor = Color.White,
                                ),
                                shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                            ) {
                                Text("▶ Play Next (${nextEpSecondsLeft}s)", fontWeight = FontWeight.Bold)
                            }
                            Button(
                                onClick = {
                                    showNextEpisodeOverlay = false
                                    exoPlayer.seekTo(0L)
                                    exoPlayer.play()
                                },
                                colors = ButtonDefaults.colors(
                                    containerColor = CinemaColors.ElevatedCard,
                                    contentColor = CinemaColors.TextPrimary,
                                    focusedContainerColor = CinemaColors.ElectricCyan,
                                    focusedContentColor = CinemaColors.ObsidianBg,
                                ),
                                shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                            ) {
                                Text("Replay")
                            }
                            Button(
                                onClick = {
                                    showNextEpisodeOverlay = false
                                    handleExitRequest()
                                },
                                colors = ButtonDefaults.colors(
                                    containerColor = CinemaColors.GlassSurface,
                                    contentColor = CinemaColors.TextSecondary,
                                    focusedContainerColor = CinemaColors.TextPrimary,
                                    focusedContentColor = CinemaColors.ObsidianBg,
                                ),
                                shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                            ) {
                                Text("Exit")
                            }
                        }
                    }
                }
            }
        }

        // Synchronized external WebVTT/SRT subtitle overlay (fallback to embedded cues when external empty)
        val activeCueLines = remember(activeSub?.url, state.subtitleCues, currentPositionMs, subOffsetMs, subSdhFilter, embeddedSubtitleText) {
            val rawCue = if (activeSub == null) {
                ""
            } else if (state.subtitleCues.isNotEmpty()) {
                val pos = (currentPositionMs - subOffsetMs.toLong()).coerceAtLeast(0L)
                val cues = state.subtitleCues
                var lo = 0
                var hi = cues.lastIndex
                var idx = 0
                while (lo <= hi) {
                    val mid = (lo + hi) ushr 1
                    if (cues[mid].startMs <= pos) {
                        idx = mid
                        lo = mid + 1
                    } else {
                        hi = mid - 1
                    }
                }
                val startScan = (idx - 4).coerceAtLeast(0)
                val endScan = (idx + 2).coerceAtMost(cues.lastIndex)
                val activeTexts = ArrayList<String>(2)
                for (i in startScan..endScan) {
                    val c = cues[i]
                    if (pos in c.startMs..c.endMs) {
                        activeTexts += c.text
                    }
                }
                activeTexts.joinToString("\n")
            } else {
                embeddedSubtitleText
            }
            if (!subSdhFilter || rawCue.isBlank()) {
                rawCue
            } else {
                rawCue
                    .replace(Regex("♪[^♪]*♪"), "")
                    .replace(Regex("\\[[^\\]]*]"), "")
                    .replace(Regex("\\([^)]*\\)"), "")
                    .replace(Regex("[♪♫]+"), "")
                    .replace(Regex("(?m)^\\s*[-–—]?\\s*[A-Z][A-Z0-9\\s.'-]{1,20}:\\s*"), "")
                    .replace(Regex("[ \\t]{2,}"), " ")
                    .lines()
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .joinToString("\n")
            }
        }

        // Skip Intro pill for TV Series during the opening window (5s..180s)
        val isSeriesPlayback = type.equals("Series", ignoreCase = true) || type.equals("TV Series", ignoreCase = true) || season > 0
        if (isSeriesPlayback && !skipIntroDismissed && !state.loading && state.error == null && !showPreroll && !showPostroll && !showPauseAd && currentPositionMs in 5_000L..180_000L && (durationMs <= 0L || durationMs > 240_000L)) {
            Button(
                onClick = {
                    skipIntroDismissed = true
                    val target = if (durationMs > 2_000L) (currentPositionMs + 85_000L).coerceAtMost(durationMs - 2_000L) else currentPositionMs + 85_000L
                    exoPlayer.seekTo(target)
                    exoPlayer.play()
                },
                colors = ButtonDefaults.colors(
                    containerColor = Color(0xDD0F172A),
                    contentColor = Color.White,
                    focusedContainerColor = CinemaColors.ElectricCyan,
                    focusedContentColor = Color(0xFF0A0D14),
                ),
                border = ButtonDefaults.border(border = Border(BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)))),
                shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 44.dp, bottom = if (showControls) 146.dp else 44.dp),
            ) {
                Text("Skip Intro ›", fontWeight = FontWeight.Bold)
            }
        }

        if (activeCueLines.isNotBlank() && !state.loading && state.error == null && !showPreroll && !showPostroll) {
            val fgColor = when (subColorIndex) {
                1 -> Color(0xFFFACC15)
                2 -> Color(0xFF38BDF8)
                3 -> Color(0xFF4ADE80)
                else -> Color.White
            }
            val bgColor = when (subBgIndex) {
                1 -> Color(0x99000000)
                2 -> Color(0xEA000000)
                else -> Color.Transparent
            }
            val fontSp = when (subSizeIndex) {
                0 -> 18.sp
                2 -> 30.sp
                else -> 24.sp
            }
            val subBottomPadding by animateDpAsState(
                targetValue = if (showControls) 146.dp else 20.dp,
                animationSpec = tween(durationMillis = 220),
                label = "subtitle_bottom_padding",
            )
            val useTextShadow = subBgIndex == 0
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        start = 56.dp,
                        end = 56.dp,
                        bottom = subBottomPadding,
                    )
                    .then(
                        if (subBgIndex != 0) {
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(bgColor)
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        } else {
                            Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        }
                    ),
            ) {
                Text(
                    text = activeCueLines,
                    color = fgColor,
                    style = TextStyle(
                        fontSize = fontSp,
                        lineHeight = (fontSp.value * 1.24f).sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        shadow = if (useTextShadow) {
                            Shadow(
                                color = Color(0xEE000000),
                                offset = Offset(1.5f, 2f),
                                blurRadius = 6f,
                            )
                        } else null,
                    ),
                    textAlign = TextAlign.Center,
                )
            }
        }

        if (showSubStyleMenu) {
            val colorNames = listOf("White", "Yellow", "Cyan", "Green")
            val bgNames = listOf("Transparent", "Semi-Black", "Solid Black")
            val sizeNames = listOf("Small", "Medium", "Large")
            val offsetLabel = if (subOffsetMs == 0) "0.0s" else "${if (subOffsetMs > 0) "+" else ""}${subOffsetMs / 1000.0}s"
            PickerOverlay(
                title = "Subtitle Style & Sync",
                items = listOf(
                    "Color: ${colorNames[subColorIndex]}" to false,
                    "Background: ${bgNames[subBgIndex]}" to false,
                    "Size: ${sizeNames[subSizeIndex]}" to false,
                    "Delay +0.5s ($offsetLabel)" to false,
                    "Delay −0.5s ($offsetLabel)" to false,
                    "Reset Delay (0.0s)" to false,
                    "Clean SDH: ${if (subSdhFilter) "On" else "Off"}" to subSdhFilter,
                ),
                onSelect = { index ->
                    when (index) {
                        0 -> subColorIndex = (subColorIndex + 1) % colorNames.size
                        1 -> subBgIndex = (subBgIndex + 1) % bgNames.size
                        2 -> subSizeIndex = (subSizeIndex + 1) % sizeNames.size
                        3 -> subOffsetMs = (subOffsetMs + 500).coerceAtMost(5000)
                        4 -> subOffsetMs = (subOffsetMs - 500).coerceAtLeast(-5000)
                        5 -> subOffsetMs = 0
                        6 -> subSdhFilter = !subSdhFilter
                    }
                    val c = subColorIndex
                    val b = subBgIndex
                    val s = subSizeIndex
                    val o = subOffsetMs
                    val sdh = subSdhFilter
                    playerUiScope.launch { prefsStore.saveSubtitlePrefs(c, b, s, o, sdh) }
                },
                onDismiss = { showSubStyleMenu = false },
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }

        if (showJumpMenu) {
            val dur = durationMs
            val jumpTargets = buildList<Pair<String, Long>> {
                add("Start Over (0:00)" to 0L)
                add("Forward +5 min" to (currentPositionMs + 5 * 60_000L))
                add("Forward +15 min" to (currentPositionMs + 15 * 60_000L))
                add("Forward +30 min" to (currentPositionMs + 30 * 60_000L))
                add("Back −5 min" to (currentPositionMs - 5 * 60_000L).coerceAtLeast(0L))
                if (dur > 60_000L) {
                    add("Jump to 25% (${formatMs(dur / 4)})" to (dur / 4))
                    add("Jump to 50% (${formatMs(dur / 2)})" to (dur / 2))
                    add("Jump to 75% (${formatMs((dur * 3) / 4)})" to ((dur * 3) / 4))
                }
            }
            PickerOverlay(
                title = "Jump to Time",
                items = jumpTargets.map { it.first to false },
                onSelect = { index ->
                    val rawTarget = jumpTargets[index].second
                    val clamped = if (dur > 2_000L) rawTarget.coerceIn(0L, dur - 2_000L) else rawTarget.coerceAtLeast(0L)
                    if (clamped == 0L) skipIntroDismissed = false
                    exoPlayer.seekTo(clamped)
                    exoPlayer.play()
                    showJumpMenu = false
                },
                onDismiss = { showJumpMenu = false },
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }

        if (showMoreMenu) {
            PickerOverlay(
                title = "More Options",
                items = listOf(
                    "Start Over (0:00)" to false,
                    "Jump to Time…" to false,
                    (if (tvUpscaleEnhanced) "Upscale: On" else "Upscale: Off") to tvUpscaleEnhanced,
                    "Subtitle Style" to false,
                    (if (streamReported) "✓ Stream Reported" else "Report Broken Stream") to streamReported,
                ),
                onSelect = { index ->
                    showMoreMenu = false
                    when (index) {
                        0 -> {
                            skipIntroDismissed = false
                            exoPlayer.seekTo(0L)
                            exoPlayer.play()
                        }
                        1 -> showJumpMenu = true
                        2 -> tvUpscaleEnhanced = !tvUpscaleEnhanced
                        3 -> showSubStyleMenu = true
                        4 -> if (!streamReported) {
                            streamReported = true
                            viewModel.reportCurrentStream(
                                subjectId = subjectId,
                                title = state.title.ifBlank { title },
                                mediaType = type,
                                season = season,
                                episode = episode,
                            )
                        }
                    }
                },
                onDismiss = { showMoreMenu = false },
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 86.dp),
            )
        }

        if (showAudioMenu && state.dubs.isNotEmpty()) {
            PickerOverlay(
                title = "Audio",
                items = state.dubs.map { it.label to (it.subjectId == state.activeDubId) },
                onSelect = { index ->
                    viewModel.selectDub(state.dubs[index], season, episode)
                    showAudioMenu = false
                },
                onDismiss = { showAudioMenu = false },
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 86.dp),
            )
        }

        if (showQualityMenu) {
            val qualityItems = listOf("Auto (Smart)" to !state.qualityLocked) +
                state.streams.map { opt ->
                    val label = if (opt == activeStream && state.qualityLocked) "${opt.quality} (Locked)" else opt.quality
                    label to (opt == activeStream && state.qualityLocked)
                }
            PickerOverlay(
                title = "Video Quality",
                items = qualityItems,
                onSelect = { index ->
                    if (index == 0) {
                        viewModel.selectAutoQuality()
                    } else {
                        viewModel.selectQuality(state.streams[index - 1])
                    }
                    showQualityMenu = false
                },
                onDismiss = { showQualityMenu = false },
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 86.dp),
            )
        }

        if (showSubtitleMenu) {
            val subEntries = listOf("Off" to (activeSub == null)) +
                state.subtitles.map { it.language to (it == activeSub) }
            PickerOverlay(
                title = "Subtitles",
                items = subEntries,
                onSelect = { index ->
                    if (index == 0) {
                        viewModel.selectSubtitle(null)
                    } else {
                        viewModel.selectSubtitle(state.subtitles[index - 1])
                    }
                    showSubtitleMenu = false
                },
                onDismiss = { showSubtitleMenu = false },
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 86.dp),
            )
        }
    }
}

@Composable
private fun PickerOverlay(
    title: String,
    items: List<Pair<String, Boolean>>,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedIndex = remember(items) { items.indexOfFirst { it.second }.coerceAtLeast(0) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val focusRequesters = remember(items.size) { List(items.size) { FocusRequester() } }

    LaunchedEffect(selectedIndex, items.size) {
        if (items.isNotEmpty()) {
            listState.scrollToItem(selectedIndex)
            delay(80L)
            runCatching { focusRequesters[selectedIndex].requestFocus() }
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
        ),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopEnd,
        ) {
            Column(
                modifier = modifier
                    .padding(end = 36.dp, bottom = 28.dp)
                    .width(280.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF14101E).copy(alpha = 0.96f))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                    .padding(16.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(items) { idx, (label, selected) ->
                        var itemFocused by remember { mutableStateOf(false) }
                        val itemTextColor = if (itemFocused) Color(0xFF0A0D14) else Color.White
                        Button(
                            onClick = { onSelect(idx) },
                            colors = ButtonDefaults.colors(
                                containerColor = if (selected) Color(0xFFE11D48) else Color(0xFF1E182B),
                                contentColor = Color.White,
                                focusedContainerColor = CinemaColors.ElectricCyan,
                                focusedContentColor = Color(0xFF0A0D14),
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(12.dp)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequesters[idx])
                                .onFocusChanged { fs ->
                                    itemFocused = fs.isFocused
                                    if (fs.isFocused) {
                                        scope.launch {
                                            listState.animateScrollToItem(idx)
                                        }
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(label, color = itemTextColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (selected) {
                                    Text("✓", color = itemTextColor, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatMs(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}
