package com.cinematv.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.cinematv.app.data.model.CinemaDetail
import com.cinematv.app.data.model.CinemaItem
import com.cinematv.app.data.model.CinemaShelf
import com.cinematv.app.data.model.EpisodeInfo
import com.cinematv.app.ui.components.CinemaErrorView
import com.cinematv.app.ui.components.CinemaLoadingView
import com.cinematv.app.ui.components.CinemaShelfRow
import com.cinematv.app.ui.theme.CinemaColors
import com.cinematv.app.ui.viewmodel.DetailViewModel

@Composable
fun DetailScreen(
    subjectId: String,
    viewModel: DetailViewModel,
    onBack: () -> Unit,
    onPlay: (detail: CinemaDetail, season: Int, episode: Int, resumePositionMs: Long) -> Unit,
    onOpenDetail: (CinemaItem) -> Unit,
) {
    val state by viewModel.uiState.collectAsState()

    LaunchedEffect(subjectId) {
        viewModel.load(subjectId)
    }

    if (state.loading && state.detail == null) {
        CinemaLoadingView("Loading title details…")
        return
    }

    val detail = state.detail
    if (detail == null) {
        CinemaErrorView(
            message = state.error ?: "Unable to load details",
            onRetry = { viewModel.load(subjectId) },
        )
        return
    }

    var selectedSeason by remember(detail.id) {
        mutableIntStateOf(
            state.resumeItem?.resumeSeason?.takeIf { it > 0 }
                ?: detail.seasons.firstOrNull()?.season
                ?: 1
        )
    }
    LaunchedEffect(state.resumeItem?.resumeSeason) {
        val rs = state.resumeItem?.resumeSeason ?: 0
        if (rs > 0 && detail.seasons.any { it.season == rs }) {
            selectedSeason = rs
        }
    }

    val listFocusRequester = remember { FocusRequester() }
    val watchNowFocus = remember { FocusRequester() }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(detail.id) {
        kotlinx.coroutines.delay(80L)
        if (!runCatching { watchNowFocus.requestFocus(); true }.getOrDefault(false)) {
            runCatching { listFocusRequester.requestFocus() }
        }
    }
    androidx.compose.runtime.DisposableEffect(lifecycleOwner, detail.id) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                if (!runCatching { watchNowFocus.requestFocus(); true }.getOrDefault(false)) {
                    runCatching { listFocusRequester.requestFocus() }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val activeSeasonObj = detail.seasons.find { it.season == selectedSeason }
        ?: detail.seasons.firstOrNull()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(CinemaColors.ObsidianBg)
            .focusRequester(listFocusRequester),
        contentPadding = PaddingValues(bottom = 56.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        item(key = "hero_detail") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(500.dp),
            ) {
                AsyncImage(
                    model = detail.backdropUrl.ifBlank { detail.posterUrl },
                    contentDescription = detail.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                0.0f to CinemaColors.ObsidianBg,
                                0.45f to CinemaColors.ObsidianBg.copy(alpha = 0.88f),
                                0.85f to CinemaColors.ObsidianBg.copy(alpha = 0.35f),
                                1.0f to Color.Transparent,
                            )
                        ),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to CinemaColors.ObsidianBg.copy(alpha = 0.4f),
                                0.55f to Color.Transparent,
                                1.0f to CinemaColors.ObsidianBg,
                            )
                        ),
                )

                IconButton(
                    onClick = onBack,
                    colors = IconButtonDefaults.colors(
                        containerColor = CinemaColors.GlassSurface,
                        contentColor = CinemaColors.TextPrimary,
                        focusedContainerColor = CinemaColors.PrimeBlue,
                        focusedContentColor = Color.White,
                    ),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 36.dp, top = 28.dp),
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 48.dp, end = 48.dp, bottom = 32.dp)
                        .fillMaxWidth(0.68f),
                ) {
                    Text(
                        text = detail.title,
                        style = MaterialTheme.typography.displayMedium,
                        color = CinemaColors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (detail.rating.isNotBlank()) {
                            MetaBadge(
                                text = detail.rating,
                                leadingStar = true,
                                highlight = true,
                            )
                        }
                        if (detail.year.isNotBlank()) {
                            MetaBadge(text = detail.year)
                        }
                        if (detail.duration.isNotBlank()) {
                            MetaBadge(text = detail.duration)
                        }
                        if (!detail.contentRating.isNullOrBlank()) {
                            MetaBadge(text = detail.contentRating)
                        }
                        if (!detail.language.isNullOrBlank()) {
                            MetaBadge(text = detail.language)
                        }
                        if (detail.genre.isNotBlank()) {
                            Text(
                                text = detail.genre,
                                style = MaterialTheme.typography.bodyMedium,
                                color = CinemaColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (detail.description.isNotBlank()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = detail.description,
                            style = MaterialTheme.typography.bodyLarge,
                            color = CinemaColors.TextSecondary,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Spacer(modifier = Modifier.height(22.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        val resume = state.resumeItem
                        val playSeason = resume?.resumeSeason?.takeIf { it > 0 }
                            ?: activeSeasonObj?.season
                            ?: 1
                        val playEpisode = resume?.resumeEpisode?.takeIf { it > 0 } ?: 1
                        val resumeMin = ((resume?.resumePositionMs ?: 0L) / 60_000L).toInt()
                        val resumeSuffix = if (resumeMin > 0) " · ${resumeMin}m" else ""
                        val playLabel = when {
                            resume != null && detail.isSeries -> "Resume S$playSeason E$playEpisode$resumeSuffix"
                            resume != null -> "Resume$resumeSuffix"
                            detail.isSeries -> "Watch S$playSeason E$playEpisode"
                            else -> "Watch Now"
                        }

                        Button(
                            onClick = {
                                val sameEp = !detail.isSeries || (resume != null && resume.resumeSeason == playSeason && resume.resumeEpisode == playEpisode)
                                val rPos = if (sameEp) (resume?.resumePositionMs ?: 0L) else 0L
                                onPlay(detail, playSeason, playEpisode, rPos)
                            },
                            modifier = Modifier.focusRequester(watchNowFocus),
                            colors = ButtonDefaults.colors(
                                containerColor = CinemaColors.PrimeBlue,
                                contentColor = Color.White,
                                focusedContainerColor = CinemaColors.TextPrimary,
                                focusedContentColor = CinemaColors.ObsidianBg,
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(playLabel, fontWeight = FontWeight.Bold)
                        }

                        if (resume != null && (resume.resumePositionMs > 15_000L || detail.isSeries)) {
                            Button(
                                onClick = { onPlay(detail, playSeason, playEpisode, 0L) },
                                colors = ButtonDefaults.colors(
                                    containerColor = CinemaColors.GlassSurface,
                                    contentColor = CinemaColors.TextPrimary,
                                    focusedContainerColor = CinemaColors.ElevatedCard,
                                    focusedContentColor = CinemaColors.ElectricCyan,
                                ),
                                shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                            ) {
                                Text("Start Over")
                            }
                        }

                        Button(
                            onClick = { viewModel.toggleWatchlist() },
                            colors = ButtonDefaults.colors(
                                containerColor = CinemaColors.GlassSurface,
                                contentColor = CinemaColors.TextPrimary,
                                focusedContainerColor = CinemaColors.ElevatedCard,
                                focusedContentColor = CinemaColors.ElectricCyan,
                            ),
                            shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
                        ) {
                            Icon(
                                imageVector = if (state.inWatchlist) Icons.Rounded.Check else Icons.Rounded.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (state.inWatchlist) "In My List" else "My List")
                        }
                    }
                }
            }
        }

        if (detail.dubs.size > 1) {
            item(key = "dub_languages") {
                Column(modifier = Modifier.padding(horizontal = 48.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(modifier = Modifier.width(4.dp).height(20.dp).background(CinemaColors.PrimeBlue, RoundedCornerShape(2.dp)))
                        Text(
                            text = "Audio Versions",
                            style = MaterialTheme.typography.titleMedium,
                            color = CinemaColors.TextPrimary,
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(detail.dubs, key = { it.subjectId }) { dub ->
                            val isCurrent = dub.subjectId == detail.id
                            var isFocused by remember { mutableStateOf(false) }
                            Button(
                                onClick = {
                                    if (!isCurrent) {
                                        onOpenDetail(
                                            CinemaItem(
                                                id = dub.subjectId,
                                                title = detail.title,
                                                posterUrl = detail.posterUrl,
                                                backdropUrl = detail.backdropUrl,
                                                year = detail.year,
                                                rating = detail.rating,
                                                genre = detail.genre,
                                                type = detail.type,
                                            )
                                        )
                                    }
                                },
                                modifier = Modifier.onFocusChanged { isFocused = it.isFocused },
                                colors = ButtonDefaults.colors(
                                    containerColor = if (isCurrent) Color.White else CinemaColors.ElevatedCard,
                                    contentColor = if (isCurrent) Color(0xFF0A0C14) else CinemaColors.TextSecondary,
                                    focusedContainerColor = CinemaColors.PrimeBlue,
                                    focusedContentColor = Color.White,
                                ),
                                shape = ButtonDefaults.shape(RoundedCornerShape(50)),
                            ) {
                                Text(
                                    text = dub.label,
                                    color = if (isFocused) Color.White else if (isCurrent) Color(0xFF0A0C14) else CinemaColors.TextSecondary,
                                    fontWeight = if (isCurrent || isFocused) FontWeight.Bold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (detail.isSeries && detail.seasons.isNotEmpty()) {
            item(key = "seasons_header") {
                Column(modifier = Modifier.padding(horizontal = 48.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(modifier = Modifier.width(4.dp).height(22.dp).background(CinemaColors.PrimeBlue, RoundedCornerShape(2.dp)))
                        Text(
                            text = "Episodes",
                            style = MaterialTheme.typography.headlineMedium,
                            color = CinemaColors.TextPrimary,
                        )
                    }
                    if (detail.seasons.size > 1) {
                        Spacer(modifier = Modifier.height(12.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(detail.seasons, key = { it.season }) { seasonInfo ->
                                val active = seasonInfo.season == selectedSeason
                                var isFocused by remember { mutableStateOf(false) }
                                Button(
                                    onClick = { selectedSeason = seasonInfo.season },
                                    modifier = Modifier.onFocusChanged { isFocused = it.isFocused },
                                    colors = ButtonDefaults.colors(
                                        containerColor = if (active) Color.White else CinemaColors.ElevatedCard,
                                        contentColor = if (active) Color(0xFF0A0C14) else CinemaColors.TextSecondary,
                                        focusedContainerColor = CinemaColors.PrimeBlue,
                                        focusedContentColor = Color.White,
                                    ),
                                    shape = ButtonDefaults.shape(RoundedCornerShape(50)),
                                ) {
                                    Text(
                                        text = "Season ${seasonInfo.season}",
                                        color = if (isFocused) Color.White else if (active) Color(0xFF0A0C14) else CinemaColors.TextSecondary,
                                        fontWeight = if (active || isFocused) FontWeight.Bold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (activeSeasonObj != null) {
                item(key = "episodes_row_${activeSeasonObj.season}") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        items(activeSeasonObj.episodes, key = { "${it.season}_${it.episode}" }) { ep ->
                            EpisodeCard(
                                episode = ep,
                                fallbackBackdrop = detail.backdropUrl.ifBlank { detail.posterUrl },
                                onClick = { onPlay(detail, ep.season, ep.episode, 0L) },
                            )
                        }
                    }
                }
            }
        }

        if (state.similar.isNotEmpty()) {
            item(key = "similar_row") {
                CinemaShelfRow(
                    shelf = CinemaShelf(
                        id = "similar",
                        title = "More Like This",
                        items = state.similar,
                    ),
                    onItemClick = onOpenDetail,
                )
            }
        }
    }
}

@Composable
private fun MetaBadge(
    text: String,
    leadingStar: Boolean = false,
    highlight: Boolean = false,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(
                if (highlight) CinemaColors.GoldAccent.copy(alpha = 0.16f)
                else CinemaColors.ElevatedCard
            )
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (leadingStar) {
            Icon(
                imageVector = Icons.Rounded.Star,
                contentDescription = null,
                tint = CinemaColors.GoldAccent,
                modifier = Modifier.size(14.dp),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (highlight) CinemaColors.GoldAccent else CinemaColors.TextPrimary,
        )
    }
}

@Composable
private fun EpisodeCard(
    episode: EpisodeInfo,
    fallbackBackdrop: String,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier.width(240.dp),
        colors = CardDefaults.colors(
            containerColor = CinemaColors.ElevatedCard,
            focusedContainerColor = CinemaColors.DeepSurface,
        ),
        border = CardDefaults.border(
            focusedBorder = Border(
                BorderStroke(2.5.dp, CinemaColors.ElectricCyan),
                shape = RoundedCornerShape(12.dp),
            ),
        ),
        shape = CardDefaults.shape(RoundedCornerShape(12.dp)),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f),
            ) {
                AsyncImage(
                    model = episode.thumbnail.ifBlank { fallbackBackdrop },
                    contentDescription = episode.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(CinemaColors.ObsidianBg.copy(alpha = 0.85f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = "S${episode.season} E${episode.episode}",
                        style = MaterialTheme.typography.labelSmall,
                        color = CinemaColors.ElectricCyan,
                    )
                }
            }
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = episode.title.ifBlank { "Episode ${episode.episode}" },
                    style = MaterialTheme.typography.titleMedium,
                    color = CinemaColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
