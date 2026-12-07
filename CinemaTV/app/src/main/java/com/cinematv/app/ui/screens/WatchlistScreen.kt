package com.cinematv.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.cinematv.app.data.model.CinemaItem
import com.cinematv.app.ui.components.CinemaPosterCard
import com.cinematv.app.ui.theme.CinemaColors
import com.cinematv.app.ui.viewmodel.WatchlistViewModel

@Composable
fun WatchlistScreen(
    viewModel: WatchlistViewModel,
    onItemClick: (CinemaItem) -> Unit,
    contentFocusRequester: FocusRequester? = null,
) {
    val items by viewModel.items.collectAsState()

    val firstItemFocus = remember(contentFocusRequester) { contentFocusRequester ?: FocusRequester() }
    LaunchedEffect(items.isNotEmpty()) {
        if (items.isNotEmpty()) {
            kotlinx.coroutines.delay(100L)
            runCatching { firstItemFocus.requestFocus() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CinemaColors.ObsidianBg)
            .padding(top = 84.dp, start = 40.dp, end = 40.dp),
    ) {
        Text(
            text = "My Watchlist",
            style = MaterialTheme.typography.headlineLarge,
            color = CinemaColors.TextPrimary,
        )
        Text(
            text = if (items.isEmpty()) "Save movies and shows to watch later" else "${items.size} saved titles",
            style = MaterialTheme.typography.bodyLarge,
            color = CinemaColors.TextSecondary,
            modifier = Modifier.padding(top = 4.dp, bottom = 24.dp),
        )

        if (items.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                val firstItemFocus = remember { FocusRequester() }
    LaunchedEffect(items.isNotEmpty()) {
        if (items.isNotEmpty()) {
            kotlinx.coroutines.delay(100L)
            runCatching { firstItemFocus.requestFocus() }
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Rounded.BookmarkBorder,
                        contentDescription = null,
                        tint = CinemaColors.TextMuted,
                        modifier = Modifier.size(64.dp),
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "Your watchlist is empty",
                        style = MaterialTheme.typography.titleLarge,
                        color = CinemaColors.TextSecondary,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Open any title and select My List to bookmark it here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = CinemaColors.TextMuted,
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(5),
                contentPadding = PaddingValues(bottom = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                itemsIndexed(items, key = { _, it -> it.id }) { index, item ->
                    CinemaPosterCard(
                        item = item,
                        onClick = { onItemClick(item) },
                        modifier = if (index == 0) Modifier.focusRequester(firstItemFocus) else Modifier,
                    )
                }
            }
        }
    }
}
