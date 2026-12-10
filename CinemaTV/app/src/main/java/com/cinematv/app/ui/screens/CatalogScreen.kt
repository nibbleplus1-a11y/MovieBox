package com.cinematv.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.cinematv.app.data.model.CinemaItem
import com.cinematv.app.ui.components.CinemaErrorView
import com.cinematv.app.ui.components.CinemaLoadingView
import com.cinematv.app.ui.components.CinemaShelfRow
import com.cinematv.app.ui.theme.CinemaColors
import com.cinematv.app.ui.viewmodel.CatalogViewModel

@Composable
fun CatalogScreen(
    title: String,
    subtitle: String,
    isSeries: Boolean,
    viewModel: CatalogViewModel,
    onItemClick: (CinemaItem) -> Unit,
    contentFocusRequester: FocusRequester? = null,
) {
    val state by viewModel.uiState.collectAsState()

    LaunchedEffect(isSeries) {
        viewModel.load(isSeries)
    }

    if (state.loading && state.shelves.isEmpty()) {
        CinemaLoadingView("Loading $title…")
        return
    }

    if (state.error != null && state.shelves.isEmpty()) {
        CinemaErrorView(
            message = state.error ?: "Unable to load $title",
            onRetry = { viewModel.load(isSeries) },
        )
        return
    }

    val listFocusRequester = remember(contentFocusRequester) { contentFocusRequester ?: FocusRequester() }
    val firstCardFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val lifecycleOwner = LocalLifecycleOwner.current

    val restoreCatalogFocus: () -> Unit = {
        val focusedFirst = if (listState.firstVisibleItemIndex == 0 && state.shelves.isNotEmpty()) {
            runCatching {
                firstCardFocus.requestFocus()
                true
            }.getOrDefault(false)
        } else {
            false
        }
        if (!focusedFirst) {
            runCatching { listFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(state.shelves.isNotEmpty()) {
        if (state.shelves.isNotEmpty()) {
            kotlinx.coroutines.delay(100L)
            restoreCatalogFocus()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                restoreCatalogFocus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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
        contentPadding = PaddingValues(top = 84.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        item(key = "header") {
            Column(modifier = Modifier.padding(horizontal = 40.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineLarge,
                    color = CinemaColors.TextPrimary,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = CinemaColors.TextSecondary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }

        itemsIndexed(state.shelves, key = { _, it -> it.title }) { idx, shelf ->
            CinemaShelfRow(
                shelf = shelf,
                onItemClick = onItemClick,
                firstItemFocusRequester = if (idx == 0) firstCardFocus else null,
            )
        }
    }
    }
}
