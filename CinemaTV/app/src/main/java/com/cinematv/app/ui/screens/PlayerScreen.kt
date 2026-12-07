package com.cinematv.app.ui.screens

import android.net.Uri
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.cinematv.app.data.remote.CinemaApiService
import com.cinematv.app.data.remote.TvAdManager
import com.cinematv.app.ui.components.CinemaErrorView
import com.cinematv.app.ui.components.CinemaLoadingView
import com.cinematv.app.ui.components.TvSmartlinkAdView
import com.cinematv.app.ui.theme.CinemaColors
import com.cinematv.app.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit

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
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    var showControls by remember { mutableStateOf(true) }
    var showQualityMenu by remember { mutableStateOf(false) }
    var showSubtitleMenu by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(true) }
    var currentPositionMs by remember { mutableLongStateOf(resumePositionMs) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var interactionTick by remember { mutableLongStateOf(0L) }
    val playPauseFocus = remember { FocusRequester() }

    // Sponsor pre-roll & post-roll Smartlink state (non-blocking: ExoPlayer buffers underneath)
    var showPreroll by remember { mutableStateOf(false) }
    var prerollSecondsLeft by remember { mutableIntStateOf(5) }
    var sponsorName by remember { mutableStateOf("MovieVerse Sponsor") }
    var prerollSmartlinkUrl by remember { mutableStateOf("https://uplcm.com/4/12213398") }
    var postrollSmartlinkUrl by remember { mutableStateOf("https://asiafilm.org/4/c59f31c3db10b336a8c574304c2e9b41") }
    val skipAdFocus = remember { FocusRequester() }

    var showPostroll by remember { mutableStateOf(false) }
    var postrollSecondsLeft by remember { mutableIntStateOf(4) }
    val postrollContinueFocus = remember { FocusRequester() }

    LaunchedEffect(showPostroll) {
        if (showPostroll) {
            runCatching { postrollContinueFocus.requestFocus() }
            while (postrollSecondsLeft > 0) {
                delay(1000L)
                postrollSecondsLeft--
            }
            delay(1200L)
            onBack()
        }
    }

    LaunchedEffect(subjectId, season, episode) {
        val adCfg = TvAdManager.getConfig()
        prerollSmartlinkUrl = adCfg.monetag.directLink
            .ifBlank { adCfg.adsterra.directLink }
            .ifBlank { adCfg.videoPreroll.sponsorUrl }
            .ifBlank { "https://uplcm.com/4/12213398" }
        postrollSmartlinkUrl = adCfg.adsterra.directLink
            .ifBlank { adCfg.videoPreroll.sponsorUrl }
            .ifBlank { adCfg.monetag.directLink }
            .ifBlank { "https://asiafilm.org/4/c59f31c3db10b336a8c574304c2e9b41" }
        if (TvAdManager.shouldShowPreroll(adCfg)) {
            TvAdManager.markPrerollShown()
            sponsorName = adCfg.videoPreroll.sponsorName.ifBlank { "MovieVerse Sponsor" }
            prerollSecondsLeft = adCfg.videoPreroll.durationSeconds.coerceIn(3, 10)
            showPreroll = true
        }
        viewModel.loadStream(
            subjectId = subjectId,
            title = title,
            posterUrl = posterUrl,
            type = type,
            season = season,
            episode = episode,
            detailPath = detailPath,
        )
    }

    LaunchedEffect(showPreroll) {
        if (showPreroll) {
            runCatching { skipAdFocus.requestFocus() }
            while (prerollSecondsLeft > 0) {
                delay(1000L)
                prerollSecondsLeft--
            }
            delay(1500L)
            showPreroll = false
        }
    }

    val okHttpClient = remember {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    val exoPlayer = remember(context) {
        val headers = mapOf(
            "Referer" to "https://movie-box.co/",
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
        )
        val dataSourceFactory = OkHttpDataSource.Factory(okHttpClient)
            .setDefaultRequestProperties(headers)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
            .apply {
                playWhenReady = true
            }
    }

    val handleExitRequest: () -> Unit = {
        val adCfg = TvAdManager.getCachedOrDefault()
        if (!showPostroll && TvAdManager.shouldShowPostroll(adCfg)) {
            TvAdManager.markPostrollShown()
            exoPlayer.pause()
            postrollSecondsLeft = 4
            showPostroll = true
        } else {
            onBack()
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
                if (playbackState == Player.STATE_READY) {
                    durationMs = exoPlayer.duration.coerceAtLeast(0L)
                } else if (playbackState == Player.STATE_ENDED) {
                    handleExitRequest()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                viewModel.switchToProxyFallback()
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

    LaunchedEffect(activeStream?.url, state.useProxy, activeSub?.url) {
        if (activeStream == null) return@LaunchedEffect
        val targetUrl = if (state.useProxy) {
            CinemaApiService.buildProxyStreamUrl(activeStream.url)
        } else {
            activeStream.url
        }

        val restorePos = if (exoPlayer.currentPosition > 1000L) exoPlayer.currentPosition else resumePositionMs
        val mediaBuilder = MediaItem.Builder().setUri(Uri.parse(targetUrl))
        if (activeSub != null && activeSub.url.isNotBlank()) {
            val subConfig = MediaItem.SubtitleConfiguration.Builder(Uri.parse(activeSub.url))
                .setMimeType(MimeTypes.TEXT_VTT)
                .setLanguage(activeSub.language)
                .setLabel(activeSub.language)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            mediaBuilder.setSubtitleConfigurations(listOf(subConfig))
        }
        exoPlayer.setMediaItem(mediaBuilder.build())
        exoPlayer.prepare()
        if (restorePos > 0L) {
            exoPlayer.seekTo(restorePos)
        }
        exoPlayer.playWhenReady = !showPreroll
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
            if (tick % 10 == 0 && exoPlayer.isPlaying && currentPositionMs >= 3_000L) {
                viewModel.saveProgress(subjectId, currentPositionMs, durationMs)
            }
            delay(500L)
        }
    }

    LaunchedEffect(showControls, isPlaying, interactionTick, showQualityMenu, showSubtitleMenu) {
        if (showControls && isPlaying && !showQualityMenu && !showSubtitleMenu) {
            delay(5000L)
            showControls = false
        }
    }

    var resizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    val scaleLabel = when (resizeMode) {
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Zoom"
        AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Fill"
        else -> "Fit"
    }

    LaunchedEffect(showControls, showPreroll, state.loading, showQualityMenu, showSubtitleMenu) {
        if (showControls && !showPreroll && !state.loading && !showQualityMenu && !showSubtitleMenu && !showPostroll) {
            delay(80L)
            runCatching { playPauseFocus.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                interactionTick++
                when (event.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_BACK -> {
                        when {
                            showPostroll -> { if (postrollSecondsLeft <= 0) onBack(); true }
                            showQualityMenu -> { showQualityMenu = false; true }
                            showSubtitleMenu -> { showSubtitleMenu = false; true }
                            showControls -> { showControls = false; true }
                            else -> { handleExitRequest(); true }
                        }
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                        showControls = true
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        if (!showControls) {
                            showControls = true
                            true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (!showControls) {
                            exoPlayer.seekTo((exoPlayer.currentPosition - 10_000L).coerceAtLeast(0L))
                            showControls = true
                            true
                        } else {
                            false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (!showControls) {
                            exoPlayer.seekTo(exoPlayer.currentPosition + 10_000L)
                            showControls = true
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
                pv.resizeMode = resizeMode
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
        }

        if (showPreroll) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(CinemaColors.ObsidianBg.copy(alpha = 0.94f))
                    .padding(48.dp),
            ) {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        text = "SPONSORED",
                        style = MaterialTheme.typography.labelMedium,
                        color = CinemaColors.GoldAccent,
                    )
                    Text(
                        text = sponsorName,
                        style = MaterialTheme.typography.headlineLarge,
                        color = CinemaColors.TextPrimary,
                    )
                    Text(
                        text = "Your 1080p stream is buffering in the background…",
                        style = MaterialTheme.typography.bodyLarge,
                        color = CinemaColors.TextSecondary,
                    )
                    TvSmartlinkAdView(smartlinkUrl = prerollSmartlinkUrl)
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = { if (prerollSecondsLeft <= 0) showPreroll = false },
                        enabled = prerollSecondsLeft <= 0,
                        modifier = Modifier.focusRequester(skipAdFocus),
                        colors = ButtonDefaults.colors(
                            containerColor = CinemaColors.PrimeBlue,
                            contentColor = Color.White,
                            focusedContainerColor = CinemaColors.ElectricCyan,
                            focusedContentColor = CinemaColors.ObsidianBg,
                            disabledContainerColor = CinemaColors.ElevatedCard,
                            disabledContentColor = CinemaColors.TextMuted,
                        ),
                        shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                    ) {
                        Text(
                            if (prerollSecondsLeft > 0) "Skip Ad in ${prerollSecondsLeft}s"
                            else "Skip Ad →"
                        )
                    }
                }
            }
        }

        if (showPostroll) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(CinemaColors.ObsidianBg.copy(alpha = 0.96f))
                    .padding(48.dp),
            ) {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        text = "SPONSORED",
                        style = MaterialTheme.typography.labelMedium,
                        color = CinemaColors.GoldAccent,
                    )
                    Text(
                        text = "Thanks for watching on MovieVerse",
                        style = MaterialTheme.typography.headlineLarge,
                        color = CinemaColors.TextPrimary,
                    )
                    Text(
                        text = sponsorName,
                        style = MaterialTheme.typography.bodyLarge,
                        color = CinemaColors.TextSecondary,
                    )
                    TvSmartlinkAdView(smartlinkUrl = postrollSmartlinkUrl)
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = { if (postrollSecondsLeft <= 0) onBack() },
                        enabled = postrollSecondsLeft <= 0,
                        modifier = Modifier.focusRequester(postrollContinueFocus),
                        colors = ButtonDefaults.colors(
                            containerColor = CinemaColors.PrimeBlue,
                            contentColor = Color.White,
                            focusedContainerColor = CinemaColors.TextPrimary,
                            focusedContentColor = CinemaColors.ObsidianBg,
                            disabledContainerColor = CinemaColors.ElevatedCard,
                            disabledContentColor = CinemaColors.TextMuted,
                        ),
                        shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                    ) {
                        Text(
                            if (postrollSecondsLeft > 0) "Continue in ${postrollSecondsLeft}s"
                            else "Continue →"
                        )
                    }
                }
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
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        IconButton(
                            onClick = handleExitRequest,
                            colors = IconButtonDefaults.colors(
                                containerColor = CinemaColors.GlassSurface,
                                contentColor = CinemaColors.TextPrimary,
                                focusedContainerColor = CinemaColors.PrimeBlue,
                                focusedContentColor = Color.White,
                            ),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                        }
                        Column {
                            Text(
                                text = state.title.ifBlank { title },
                                style = MaterialTheme.typography.headlineMedium,
                                color = CinemaColors.TextPrimary,
                            )
                            if (type.equals("series", ignoreCase = true) || season > 0) {
                                Text(
                                    text = "Season $season • Episode $episode",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = CinemaColors.ElectricCyan,
                                )
                            }
                            if (!state.resolvedLanguage.isNullOrBlank()) {
                                Text(
                                    text = "Audio: ${state.resolvedLanguage}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = CinemaColors.GoldAccent,
                                )
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                resizeMode = when (resizeMode) {
                                    AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                                }
                            },
                            colors = ButtonDefaults.colors(
                                containerColor = CinemaColors.GlassSurface,
                                contentColor = CinemaColors.TextPrimary,
                                focusedContainerColor = CinemaColors.ElectricCyan,
                                focusedContentColor = CinemaColors.ObsidianBg,
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(8.dp)),
                        ) {
                            Icon(Icons.Rounded.AspectRatio, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(scaleLabel)
                        }

                        Button(
                            onClick = {
                                showQualityMenu = !showQualityMenu
                                showSubtitleMenu = false
                            },
                            colors = ButtonDefaults.colors(
                                containerColor = CinemaColors.GlassSurface,
                                contentColor = CinemaColors.TextPrimary,
                                focusedContainerColor = CinemaColors.ElectricCyan,
                                focusedContentColor = CinemaColors.ObsidianBg,
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(8.dp)),
                        ) {
                            Icon(Icons.Rounded.HighQuality, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(activeStream?.quality ?: "Auto")
                        }

                        Button(
                            onClick = {
                                showSubtitleMenu = !showSubtitleMenu
                                showQualityMenu = false
                            },
                            colors = ButtonDefaults.colors(
                                containerColor = CinemaColors.GlassSurface,
                                contentColor = CinemaColors.TextPrimary,
                                focusedContainerColor = CinemaColors.ElectricCyan,
                                focusedContentColor = CinemaColors.ObsidianBg,
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(8.dp)),
                        ) {
                            Icon(Icons.Rounded.ClosedCaption, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(activeSub?.language ?: "CC Off")
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val progressFraction = if (durationMs > 0L) {
                        (currentPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    } else 0f

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(CinemaColors.ElevatedCard),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(progressFraction)
                                    .background(CinemaColors.PrimeBlue),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = formatMs(currentPositionMs),
                                style = MaterialTheme.typography.labelMedium,
                                color = CinemaColors.TextPrimary,
                            )
                            Text(
                                text = formatMs(durationMs),
                                style = MaterialTheme.typography.labelMedium,
                                color = CinemaColors.TextSecondary,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = {
                                exoPlayer.seekTo((exoPlayer.currentPosition - 10_000L).coerceAtLeast(0L))
                            },
                            colors = IconButtonDefaults.colors(
                                containerColor = CinemaColors.GlassSurface,
                                contentColor = CinemaColors.TextPrimary,
                                focusedContainerColor = CinemaColors.ElectricCyan,
                                focusedContentColor = CinemaColors.ObsidianBg,
                            ),
                        ) {
                            Icon(Icons.Rounded.Replay10, contentDescription = "Rewind 10 seconds")
                        }

                        Spacer(modifier = Modifier.width(24.dp))

                        IconButton(
                            onClick = {
                                if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                            },
                            colors = IconButtonDefaults.colors(
                                containerColor = CinemaColors.PrimeBlue,
                                contentColor = Color.White,
                                focusedContainerColor = CinemaColors.TextPrimary,
                                focusedContentColor = CinemaColors.ObsidianBg,
                            ),
                            modifier = Modifier
                                .size(58.dp)
                                .focusRequester(playPauseFocus),
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                modifier = Modifier.size(30.dp),
                            )
                        }

                        Spacer(modifier = Modifier.width(24.dp))

                        IconButton(
                            onClick = {
                                exoPlayer.seekTo(exoPlayer.currentPosition + 10_000L)
                            },
                            colors = IconButtonDefaults.colors(
                                containerColor = CinemaColors.GlassSurface,
                                contentColor = CinemaColors.TextPrimary,
                                focusedContainerColor = CinemaColors.ElectricCyan,
                                focusedContentColor = CinemaColors.ObsidianBg,
                            ),
                        ) {
                            Icon(Icons.Rounded.Forward10, contentDescription = "Forward 10 seconds")
                        }
                    }
                }
            }
        }

        if (showQualityMenu) {
            PickerOverlay(
                title = "Video Quality",
                items = state.streams.map { it.quality to (it == activeStream) },
                onSelect = { index ->
                    viewModel.selectQuality(state.streams[index])
                    showQualityMenu = false
                },
                onDismiss = { showQualityMenu = false },
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }

        if (showSubtitleMenu) {
            val subEntries = listOf("Off" to (activeSub == null)) +
                state.subtitles.map { it.language to (it == activeSub) }
            PickerOverlay(
                title = "Subtitles (CC)",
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
                modifier = Modifier.align(Alignment.CenterEnd),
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
    Column(
        modifier = modifier
            .padding(end = 44.dp)
            .width(260.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(CinemaColors.DeepSurface.copy(alpha = 0.96f))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = CinemaColors.TextPrimary,
        )
        items.forEachIndexed { idx, (label, selected) ->
            Button(
                onClick = { onSelect(idx) },
                colors = ButtonDefaults.colors(
                    containerColor = if (selected) CinemaColors.ElectricCyan.copy(alpha = 0.22f)
                    else CinemaColors.ElevatedCard,
                    contentColor = if (selected) CinemaColors.ElectricCyan else CinemaColors.TextPrimary,
                    focusedContainerColor = CinemaColors.ElectricCyan,
                    focusedContentColor = CinemaColors.ObsidianBg,
                ),
                shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(label)
            }
        }
        Button(
            onClick = onDismiss,
            colors = ButtonDefaults.colors(
                containerColor = CinemaColors.GlassSurface,
                contentColor = CinemaColors.TextSecondary,
                focusedContainerColor = CinemaColors.TextPrimary,
                focusedContentColor = CinemaColors.ObsidianBg,
            ),
            shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Close")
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
