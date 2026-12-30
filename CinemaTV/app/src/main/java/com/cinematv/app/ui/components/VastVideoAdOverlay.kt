package com.cinematv.app.ui.components

import android.net.Uri
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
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
import androidx.tv.material3.Text
import com.cinematv.app.data.remote.CinemaApiService
import com.cinematv.app.data.remote.TvAdManager
import com.cinematv.app.data.remote.VastAdClient
import com.cinematv.app.data.remote.VastAdResult
import kotlinx.coroutines.delay

/**
 * Full-bleed YouTube-style native ExoPlayer VAST 3.0 video ad overlay for Android TV.
 * - Zero WebView overhead, D-pad friendly Skip button honoring VAST skipoffset strictly
 * - Fires impression/start/quartile/complete/skip/error pixels asynchronously
 * - 4.5s stall fail-open so TV viewers are never trapped on a stalled ad
 */
@OptIn(UnstableApi::class)
@Composable
fun VastVideoAdOverlay(
    ad: VastAdResult,
    placement: String,
    skipLabelPrefix: String = "Skip Ad",
    onSkipAllowedChanged: (Boolean) -> Unit = {},
    onFinished: (skipped: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val skipFocus = remember { FocusRequester() }
    var secondsLeft by remember(ad.videoUrl) { mutableIntStateOf(ad.skipOffsetSec.coerceAtLeast(5)) }
    var progress by remember(ad.videoUrl) { mutableFloatStateOf(0f) }
    var startedOnce by remember(ad.videoUrl) { mutableStateOf(false) }
    var completedOnce by remember(ad.videoUrl) { mutableStateOf(false) }
    val firedKeys = remember(ad.videoUrl) { mutableSetOf<String>() }

    fun fireOnce(key: String, urls: List<String>?) {
        if (urls.isNullOrEmpty() || !firedKeys.add(key)) return
        VastAdClient.firePixels(urls)
    }

    val adPlayer = remember(ad.videoUrl) {
        val dsFactory = OkHttpDataSource.Factory(CinemaApiService.sharedHttpClient)
            .setDefaultRequestProperties(
                mapOf(
                    "Referer" to "https://movieverse.click/",
                    "User-Agent" to "Mozilla/5.0 (Linux; Android 11; SHIELD Android TV) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36",
                )
            )
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        ExoPlayer.Builder(context)
            .setAudioAttributes(audioAttrs, false)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dsFactory))
            .build()
            .apply {
                volume = 1f
                setMediaItem(MediaItem.Builder().setUri(Uri.parse(ad.videoUrl)).build())
                playWhenReady = true
                prepare()
            }
    }

    DisposableEffect(adPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        if (!startedOnce) {
                            startedOnce = true
                            fireOnce("imp", ad.impressions)
                            fireOnce("start", ad.tracking["start"])
                            TvAdManager.logVastEvent("ad_impression", placement)
                        }
                    }
                    Player.STATE_ENDED -> {
                        if (!completedOnce) {
                            completedOnce = true
                            fireOnce("complete", ad.tracking["complete"])
                            onFinished(false)
                        }
                    }
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!completedOnce) {
                    completedOnce = true
                    VastAdClient.firePixels(ad.errors.map { it.replace("[ERRORCODE]", "400") })
                    TvAdManager.logVastEvent("ad_no_fill", "${placement}_error")
                    onFinished(false)
                }
            }
        }
        adPlayer.addListener(listener)
        onDispose {
            adPlayer.removeListener(listener)
            runCatching { adPlayer.release() }
        }
    }

    // 4.5s fail-open watchdog if ad MP4 stalls before starting.
    LaunchedEffect(ad.videoUrl) {
        delay(4500L)
        if (!startedOnce && !completedOnce) {
            completedOnce = true
            TvAdManager.logVastEvent("ad_no_fill", "${placement}_stall")
            onFinished(false)
        }
    }

    // Countdown + quartile + progress bar ticker.
    LaunchedEffect(ad.videoUrl, startedOnce) {
        if (!startedOnce) {
            onSkipAllowedChanged(false)
            return@LaunchedEffect
        }
        while (secondsLeft > 0) {
            delay(1000L)
            secondsLeft = (secondsLeft - 1).coerceAtLeast(0)
        }
        onSkipAllowedChanged(true)
        delay(60L)
        runCatching { skipFocus.requestFocus() }
    }

    LaunchedEffect(adPlayer, startedOnce) {
        if (!startedOnce) return@LaunchedEffect
        while (!completedOnce) {
            val dur = adPlayer.duration.takeIf { it > 0L } ?: (ad.durationSec * 1000L).coerceAtLeast(1000L)
            val pos = adPlayer.currentPosition.coerceAtLeast(0L)
            val frac = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
            progress = frac
            if (frac >= 0.25f) fireOnce("q1", ad.tracking["firstQuartile"])
            if (frac >= 0.50f) fireOnce("q2", ad.tracking["midpoint"])
            if (frac >= 0.75f) fireOnce("q3", ad.tracking["thirdQuartile"])
            delay(200L)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    player = adPlayer
                }
            },
            update = { pv -> if (pv.player !== adPlayer) pv.player = adPlayer },
            modifier = Modifier.fillMaxSize(),
        )

        // Top-left yellow Ad pill (YouTube style)
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 28.dp, top = 22.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xB8000000))
                .border(1.dp, Color(0x66FACC15), RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = if (secondsLeft > 0) "Ad · ${secondsLeft}s" else "Ad",
                color = Color(0xFFFACC15),
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
            )
            Text(
                text = "Sponsor",
                color = Color(0xFFE2E8F0),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        // Bottom-right flush Skip button (honors VAST skipoffset strictly)
        Button(
            onClick = {
                if (secondsLeft <= 0 && !completedOnce) {
                    completedOnce = true
                    fireOnce("skip", ad.tracking["skip"])
                    onFinished(true)
                }
            },
            enabled = secondsLeft <= 0,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(bottom = 26.dp)
                .focusRequester(skipFocus),
            colors = ButtonDefaults.colors(
                containerColor = Color(0xEE111827),
                contentColor = Color.White,
                focusedContainerColor = Color(0xFFE50914),
                focusedContentColor = Color.White,
                disabledContainerColor = Color(0xCC0F172A),
                disabledContentColor = Color(0xFFE2E8F0),
            ),
            shape = ButtonDefaults.shape(RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp)),
        ) {
            Text(
                text = if (secondsLeft > 0) "Skip in ${secondsLeft}s" else "$skipLabelPrefix ▸|",
                fontWeight = FontWeight.ExtraBold,
                fontSize = 14.sp,
            )
        }

        // Bottom edge thin yellow progress bar
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(4.dp)
                .background(Color.White.copy(alpha = 0.22f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(progress)
                    .background(Color(0xFFFACC15)),
            )
        }
    }
}
