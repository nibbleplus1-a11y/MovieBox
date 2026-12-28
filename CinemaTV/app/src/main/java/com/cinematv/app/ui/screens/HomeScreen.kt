package com.cinematv.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.Text
import com.cinematv.app.data.model.CinemaItem
import com.cinematv.app.ui.components.CinemaErrorView
import com.cinematv.app.ui.components.CinemaHomeSkeleton
import com.cinematv.app.ui.components.CinemaShelfRow
import com.cinematv.app.ui.components.HeroBanner
import com.cinematv.app.ui.theme.CinemaColors
import com.cinematv.app.ui.viewmodel.HomeViewModel
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onItemClick: (CinemaItem) -> Unit,
    onWatchNow: (CinemaItem) -> Unit,
    contentFocusRequester: FocusRequester? = null,
) {
    val state by viewModel.uiState.collectAsState()

    if (state.loading && state.shelves.isEmpty()) {
        CinemaHomeSkeleton()
        return
    }

    if (state.error != null && state.shelves.isEmpty()) {
        CinemaErrorView(
            message = state.error ?: "Unable to load feed",
            onRetry = { viewModel.load(forceRefresh = true) },
        )
        return
    }

    val listFocusRequester = remember(contentFocusRequester) { contentFocusRequester ?: FocusRequester() }
    val heroWatchFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val lifecycleOwner = LocalLifecycleOwner.current

    val restoreContentFocus: () -> Unit = {
        val focusedHero = if (listState.firstVisibleItemIndex == 0 && state.heroItems.isNotEmpty()) {
            runCatching {
                heroWatchFocus.requestFocus()
                true
            }.getOrDefault(false)
        } else {
            false
        }
        if (!focusedHero) {
            runCatching { listFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(state.heroItems.isNotEmpty(), state.shelves.isNotEmpty()) {
        if (state.heroItems.isNotEmpty() || state.shelves.isNotEmpty()) {
            delay(100L)
            restoreContentFocus()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (!state.hasCatalogContent && !state.loading) {
                    viewModel.load()
                }
                restoreContentFocus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var heroIndex by remember(state.heroItems.size) { mutableIntStateOf(0) }
    LaunchedEffect(state.heroItems) {
        if (state.heroItems.size > 1) {
            while (true) {
                delay(7000L)
                heroIndex = (heroIndex + 1) % state.heroItems.size
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CinemaColors.ObsidianBg)
            .focusRequester(listFocusRequester)
            .focusGroup(),
    ) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (state.heroItems.isNotEmpty()) {
            val activeHero = state.heroItems[heroIndex.coerceIn(0, state.heroItems.lastIndex)]
            val hasContinueWatching = state.shelves.any { it.id == "continue_watching" && it.items.isNotEmpty() }
            item(key = "hero_banner") {
                Box(modifier = Modifier.fillMaxWidth()) {
                    HeroBanner(
                        item = activeHero,
                        onWatchNow = onWatchNow,
                        onDetails = onItemClick,
                        watchNowFocusRequester = heroWatchFocus,
                        isInWatchlist = activeHero.id in state.watchlistIds,
                        onToggleWatchlist = { viewModel.toggleWatchlist(it) },
                        compactHeight = hasContinueWatching,
                    )
                    if (state.heroItems.size > 1) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 48.dp, bottom = 36.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            state.heroItems.forEachIndexed { idx, _ ->
                                val active = idx == heroIndex
                                Box(
                                    modifier = Modifier
                                        .height(6.dp)
                                        .width(if (active) 22.dp else 6.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (active) CinemaColors.ElectricCyan
                                            else CinemaColors.TextMuted.copy(alpha = 0.5f)
                                        ),
                                )
                            }
                        }
                    }
                }
            }
        } else {
            item(key = "top_spacer") {
                Spacer(modifier = Modifier.height(78.dp))
            }
        }

        items(state.shelves, key = { it.id }) { shelf ->
            CinemaShelfRow(
                shelf = shelf,
                onItemClick = { item ->
                    if (shelf.id == "continue_watching" && (item.resumePositionMs > 0L || item.resumeSeason > 0 || item.progressRatio > 0f)) {
                        onWatchNow(item)
                    } else {
                        onItemClick(item)
                    }
                },
            )
        }

        if (!state.hasCatalogContent) {
            if (state.loading) {
                item(key = "home_skeleton_below_cw") {
                    CinemaHomeSkeleton(inlineInList = true)
                }
            } else if (state.error != null) {
                item(key = "home_error_below_cw") {
                    CinemaErrorView(
                        message = state.error ?: "No Connection",
                        onRetry = { viewModel.load(forceRefresh = true) },
                        inlineInList = true,
                    )
                }
            }
        }
    }
    }
}
