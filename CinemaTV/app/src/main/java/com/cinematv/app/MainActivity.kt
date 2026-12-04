package com.cinematv.app

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.cinematv.app.data.model.CinemaDetail
import com.cinematv.app.data.model.CinemaItem
import com.cinematv.app.ui.components.CinemaNavRail
import com.cinematv.app.ui.components.TopDestination
import com.cinematv.app.ui.screens.CatalogScreen
import com.cinematv.app.ui.screens.DetailScreen
import com.cinematv.app.ui.screens.HomeScreen
import com.cinematv.app.ui.screens.PlayerScreen
import com.cinematv.app.ui.screens.SearchScreen
import com.cinematv.app.ui.screens.WatchlistScreen
import com.cinematv.app.ui.theme.CinemaColors
import com.cinematv.app.ui.theme.CinemaTVTheme
import com.cinematv.app.ui.viewmodel.CatalogViewModel
import com.cinematv.app.ui.viewmodel.CinemaViewModelFactory
import com.cinematv.app.ui.viewmodel.DetailViewModel
import com.cinematv.app.ui.viewmodel.HomeViewModel
import com.cinematv.app.ui.viewmodel.PlayerViewModel
import com.cinematv.app.ui.viewmodel.SearchViewModel
import com.cinematv.app.ui.viewmodel.WatchlistViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repository = (applicationContext as CinemaTvApplication).repository
        val factory = CinemaViewModelFactory(repository)

        setContent {
            CinemaTVTheme {
                CinemaTvAppRoot(factory = factory)
            }
        }
    }
}

@Composable
private fun CinemaTvAppRoot(factory: CinemaViewModelFactory) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: TopDestination.Home.route

    val showNavRail = TopDestination.entries.any { it.route == currentRoute }

    val navigateToDetail: (CinemaItem) -> Unit = { item ->
        navController.navigate("detail/${Uri.encode(item.id)}")
    }

    val navigateToPlayer: (String, String, String, String, Int, Int, String?, Long) -> Unit =
        { subjectId, title, posterUrl, type, season, episode, detailPath, resumePos ->
            val route = "player/${Uri.encode(subjectId)}" +
                "?title=${Uri.encode(title)}" +
                "&poster=${Uri.encode(posterUrl)}" +
                "&type=${Uri.encode(type)}" +
                "&season=$season" +
                "&episode=$episode" +
                "&detailPath=${Uri.encode(detailPath.orEmpty())}" +
                "&resume=$resumePos"
            navController.navigate(route)
        }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(CinemaColors.ObsidianBg),
    ) {
        if (showNavRail) {
            CinemaNavRail(
                currentRoute = currentRoute,
                onNavigate = { dest ->
                    if (dest.route != currentRoute) {
                        navController.navigate(dest.route) {
                            popUpTo(TopDestination.Home.route) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                },
            )
        }

        Box(modifier = Modifier.weight(1f).fillMaxSize()) {
            NavHost(
                navController = navController,
                startDestination = TopDestination.Home.route,
            ) {
                composable(TopDestination.Home.route) {
                    val vm: HomeViewModel = viewModel(factory = factory)
                    HomeScreen(
                        viewModel = vm,
                        onItemClick = navigateToDetail,
                        onWatchNow = { item ->
                            if (item.isSeries) {
                                navigateToDetail(item)
                            } else {
                                navigateToPlayer(
                                    item.id,
                                    item.title,
                                    item.posterUrl,
                                    item.type,
                                    0,
                                    0,
                                    item.detailPath,
                                    item.resumePositionMs,
                                )
                            }
                        },
                    )
                }

                composable(TopDestination.Search.route) {
                    val vm: SearchViewModel = viewModel(factory = factory)
                    SearchScreen(
                        viewModel = vm,
                        onItemClick = navigateToDetail,
                    )
                }

                composable(TopDestination.Movies.route) {
                    val vm: CatalogViewModel = viewModel(key = "catalog_movies", factory = factory)
                    CatalogScreen(
                        title = "Movies",
                        subtitle = "Blockbusters, thrillers, and cinema hits",
                        isSeries = false,
                        viewModel = vm,
                        onItemClick = navigateToDetail,
                    )
                }

                composable(TopDestination.Series.route) {
                    val vm: CatalogViewModel = viewModel(key = "catalog_series", factory = factory)
                    CatalogScreen(
                        title = "TV Series",
                        subtitle = "Binge-worthy seasons, anime, and dramas",
                        isSeries = true,
                        viewModel = vm,
                        onItemClick = navigateToDetail,
                    )
                }

                composable(TopDestination.Watchlist.route) {
                    val vm: WatchlistViewModel = viewModel(factory = factory)
                    WatchlistScreen(
                        viewModel = vm,
                        onItemClick = navigateToDetail,
                    )
                }

                composable(
                    route = "detail/{subjectId}",
                    arguments = listOf(navArgument("subjectId") { type = NavType.StringType }),
                ) { entry ->
                    val subjectId = entry.arguments?.getString("subjectId").orEmpty()
                    val vm: DetailViewModel = viewModel(factory = factory)
                    DetailScreen(
                        subjectId = subjectId,
                        viewModel = vm,
                        onBack = { navController.popBackStack() },
                        onPlay = { detail: CinemaDetail, season: Int, episode: Int ->
                            navigateToPlayer(
                                detail.id,
                                detail.title,
                                detail.posterUrl,
                                detail.type,
                                if (detail.isSeries) season else 0,
                                if (detail.isSeries) episode else 0,
                                detail.detailPath,
                                0L,
                            )
                        },
                        onOpenDetail = navigateToDetail,
                    )
                }

                composable(
                    route = "player/{subjectId}?title={title}&poster={poster}&type={type}&season={season}&episode={episode}&detailPath={detailPath}&resume={resume}",
                    arguments = listOf(
                        navArgument("subjectId") { type = NavType.StringType },
                        navArgument("title") { type = NavType.StringType; defaultValue = "" },
                        navArgument("poster") { type = NavType.StringType; defaultValue = "" },
                        navArgument("type") { type = NavType.StringType; defaultValue = "movie" },
                        navArgument("season") { type = NavType.IntType; defaultValue = 0 },
                        navArgument("episode") { type = NavType.IntType; defaultValue = 0 },
                        navArgument("detailPath") { type = NavType.StringType; defaultValue = "" },
                        navArgument("resume") { type = NavType.LongType; defaultValue = 0L },
                    ),
                ) { entry ->
                    val args = entry.arguments!!
                    val vm: PlayerViewModel = viewModel(factory = factory)
                    PlayerScreen(
                        subjectId = args.getString("subjectId").orEmpty(),
                        title = args.getString("title").orEmpty(),
                        posterUrl = args.getString("poster").orEmpty(),
                        type = args.getString("type").orEmpty(),
                        season = args.getInt("season"),
                        episode = args.getInt("episode"),
                        detailPath = args.getString("detailPath")?.takeIf { it.isNotBlank() },
                        resumePositionMs = args.getLong("resume"),
                        viewModel = vm,
                        onBack = { navController.popBackStack() },
                    )
                }
            }
        }
    }
}
