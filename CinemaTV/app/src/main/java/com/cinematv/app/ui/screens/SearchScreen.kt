package com.cinematv.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import com.cinematv.app.data.model.CinemaItem
import com.cinematv.app.ui.components.CinemaLoadingView
import com.cinematv.app.ui.components.CinemaPosterCard
import com.cinematv.app.ui.theme.CinemaColors
import com.cinematv.app.ui.viewmodel.SearchViewModel

private val QuickTopics = listOf(
    "Trending",
    "Action",
    "Sci-Fi",
    "Hindi",
    "Anime",
    "K-Drama",
    "Thriller",
    "Horror",
    "Comedy",
)

@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    onItemClick: (CinemaItem) -> Unit,
    contentFocusRequester: FocusRequester? = null,
) {
    val state by viewModel.uiState.collectAsState()
    val searchInputFocus = remember(contentFocusRequester) { contentFocusRequester ?: FocusRequester() }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(100L)
        runCatching { searchInputFocus.requestFocus() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CinemaColors.ObsidianBg)
            .padding(top = 84.dp, start = 40.dp, end = 40.dp),
    ) {
        Text(
            text = "Search Cinema",
            style = MaterialTheme.typography.headlineLarge,
            color = CinemaColors.TextPrimary,
        )
        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(54.dp),
                shape = RoundedCornerShape(14.dp),
                colors = SurfaceDefaults.colors(containerColor = CinemaColors.ElevatedCard),
                border = Border(
                    BorderStroke(1.dp, CinemaColors.GlassBorder),
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = CinemaColors.ElectricCyan,
                        modifier = Modifier.size(22.dp),
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        if (state.query.isEmpty()) {
                            Text(
                                text = "Search movies, series, actors, genres…",
                                color = CinemaColors.TextMuted,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                        BasicTextField(
                            value = state.query,
                            onValueChange = { viewModel.onQueryChange(it) },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = CinemaColors.TextPrimary,
                                fontSize = 17.sp,
                            ),
                            cursorBrush = SolidColor(CinemaColors.ElectricCyan),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { viewModel.executeSearch() }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchInputFocus),
                        )
                    }
                    if (state.query.isNotEmpty()) {
                        IconButton(
                            onClick = { viewModel.onQueryChange("") },
                            colors = IconButtonDefaults.colors(
                                containerColor = CinemaColors.GlassSurface,
                                contentColor = CinemaColors.TextPrimary,
                            ),
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear")
                        }
                    }
                }
            }

            Button(
                onClick = { viewModel.executeSearch() },
                colors = ButtonDefaults.colors(
                    containerColor = CinemaColors.PrimeBlue,
                    contentColor = androidx.compose.ui.graphics.Color.White,
                    focusedContainerColor = CinemaColors.TextPrimary,
                    focusedContentColor = CinemaColors.ObsidianBg,
                ),
                shape = ButtonDefaults.shape(RoundedCornerShape(14.dp)),
                modifier = Modifier.height(54.dp),
            ) {
                Text("Search", style = MaterialTheme.typography.labelLarge)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(vertical = 4.dp),
        ) {
            items(QuickTopics) { topic ->
                val selected = state.query.equals(topic, ignoreCase = true)
                Button(
                    onClick = {
                        viewModel.onQueryChange(topic)
                        viewModel.executeSearch(topic)
                    },
                    colors = ButtonDefaults.colors(
                        containerColor = if (selected) CinemaColors.ElectricCyan.copy(alpha = 0.22f)
                        else CinemaColors.ElevatedCard,
                        contentColor = if (selected) CinemaColors.ElectricCyan else CinemaColors.TextSecondary,
                        focusedContainerColor = CinemaColors.ElectricCyan,
                        focusedContentColor = CinemaColors.ObsidianBg,
                    ),
                    shape = ButtonDefaults.shape(RoundedCornerShape(50)),
                ) {
                    Text(topic, style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        when {
            state.loading -> CinemaLoadingView("Searching catalog…")
            state.error != null -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = state.error ?: "Search failed.",
                            style = MaterialTheme.typography.titleLarge,
                            color = CinemaColors.TextSecondary,
                        )
                        Button(onClick = { viewModel.executeSearch() }) {
                            Text("Retry")
                        }
                    }
                }
            }
            state.searched && state.results.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "No results found for \"${state.query}\"",
                        style = MaterialTheme.typography.titleLarge,
                        color = CinemaColors.TextSecondary,
                    )
                }
            }
            state.results.isNotEmpty() -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(5),
                    contentPadding = PaddingValues(bottom = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    items(state.results, key = { it.id }) { item ->
                        CinemaPosterCard(
                            item = item,
                            onClick = { onItemClick(item) },
                        )
                    }
                }
            }
            else -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Pick a quick genre above or type to search",
                        style = MaterialTheme.typography.bodyLarge,
                        color = CinemaColors.TextMuted,
                    )
                }
            }
        }
    }
}
