package com.google.jetstream.data.repositories

import com.google.jetstream.data.api.MovieVerseApiClient
import com.google.jetstream.data.entities.MovieCategory
import com.google.jetstream.data.entities.MovieCategoryDetails
import com.google.jetstream.data.entities.MovieDetails
import com.google.jetstream.data.entities.MovieList
import com.google.jetstream.data.entities.MovieReviewsAndRatings
import com.google.jetstream.data.util.StringConstants
import com.google.jetstream.data.util.StringConstants.Movie.Reviewer.DefaultCount
import com.google.jetstream.data.util.StringConstants.Movie.Reviewer.DefaultRating
import com.google.jetstream.data.util.StringConstants.Movie.Reviewer.FreshTomatoes
import com.google.jetstream.data.util.StringConstants.Movie.Reviewer.ReviewerName
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MovieRepositoryImpl @Inject constructor(
    private val api: MovieVerseApiClient,
) : MovieRepository {

    private suspend fun safeFeed() = try {
        api.getFeed()
    } catch (_: Exception) {
        null
    }

    override fun getFeaturedMovies(): Flow<MovieList> = flow {
        val feed = safeFeed()
        val list = with(api) {
            (feed?.trending.orEmpty().ifEmpty { feed?.cinema.orEmpty() })
                .take(8)
                .map { it.toMovieEntity() }
        }
        emit(list)
    }

    override fun getTrendingMovies(): Flow<MovieList> = flow {
        val feed = safeFeed()
        val list = with(api) { feed?.trending.orEmpty().map { it.toMovieEntity() } }
        emit(list)
    }

    override fun getTop10Movies(): Flow<MovieList> = flow {
        val feed = safeFeed()
        val list = with(api) {
            (feed?.top_rated.orEmpty().ifEmpty { feed?.trending.orEmpty() })
                .take(10)
                .map { it.toMovieEntity() }
        }
        emit(list)
    }

    override fun getNowPlayingMovies(): Flow<MovieList> = flow {
        val feed = safeFeed()
        val list = with(api) {
            (feed?.cinema.orEmpty().ifEmpty { feed?.new_releases.orEmpty() })
                .map { it.toMovieEntity() }
        }
        emit(list)
    }

    override fun getMovieCategories() = flow {
        emit(
            listOf(
                MovieCategory(id = "trending", name = "Trending"),
                MovieCategory(id = "cinema", name = "In Cinema"),
                MovieCategory(id = "hollywood", name = "Hollywood"),
                MovieCategory(id = "bollywood", name = "Bollywood"),
                MovieCategory(id = "south_indian", name = "South Indian"),
                MovieCategory(id = "series", name = "TV Series"),
                MovieCategory(id = "anime", name = "Anime"),
                MovieCategory(id = "asian_drama", name = "Asian Drama"),
                MovieCategory(id = "action", name = "Action"),
                MovieCategory(id = "scifi", name = "Sci-Fi"),
                MovieCategory(id = "comedy", name = "Comedy"),
                MovieCategory(id = "horror", name = "Horror"),
            )
        )
    }

    override suspend fun getMovieCategoryDetails(categoryId: String): MovieCategoryDetails {
        val feed = safeFeed()
        val (name, rawList) = when (categoryId) {
            "trending" -> "Trending" to feed?.trending.orEmpty()
            "cinema" -> "In Cinema" to feed?.cinema.orEmpty()
            "hollywood" -> "Hollywood" to feed?.hollywood.orEmpty()
            "bollywood" -> "Bollywood" to feed?.bollywood.orEmpty()
            "south_indian" -> "South Indian" to feed?.south_indian.orEmpty()
            "series" -> "TV Series" to feed?.series.orEmpty()
            "anime" -> "Anime" to feed?.anime.orEmpty()
            "asian_drama" -> "Asian Drama" to feed?.asian_drama.orEmpty()
            "action" -> "Action" to feed?.action.orEmpty()
            "scifi" -> "Sci-Fi" to feed?.scifi.orEmpty()
            "comedy" -> "Comedy" to feed?.comedy.orEmpty()
            "horror" -> "Horror" to feed?.horror.orEmpty()
            else -> "Trending" to feed?.trending.orEmpty()
        }
        val movies = with(api) { rawList.map { it.toMovieEntity() } }
        return MovieCategoryDetails(id = categoryId, name = name, movies = movies)
    }

    override suspend fun getMovieDetails(movieId: String): MovieDetails {
        val det = api.getDetail(movieId)
        val feed = safeFeed()
        val similar = with(api) {
            feed?.trending.orEmpty()
                .filter { it.subject_id != movieId }
                .take(8)
                .map { it.toMovieEntity() }
        }
        val genres = det.genre?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: listOf("Movie")

        return MovieDetails(
            id = det.subject_id.ifBlank { movieId },
            videoUri = "",
            subtitleUri = null,
            posterUri = api.resolveImageUrl(det.backdrop ?: det.cover),
            name = det.title.ifBlank { "MovieVerse" },
            description = det.description ?: "Watch in HD on MovieVerse.",
            pgRating = det.content_rating ?: "HD",
            releaseDate = det.release_date?.take(4) ?: "2026",
            categories = genres,
            duration = det.duration_formatted ?: det.duration ?: "HD",
            director = det.director ?: "MovieVerse",
            screenplay = det.type ?: "Movie",
            music = det.language ?: "Original",
            castAndCrew = emptyList(),
            status = "Available",
            originalLanguage = det.language ?: "English",
            budget = "",
            revenue = "",
            similarMovies = similar,
            reviewsAndRatings = listOf(
                MovieReviewsAndRatings(
                    reviewerName = FreshTomatoes,
                    reviewerIconUri = StringConstants.Movie.Reviewer.FreshTomatoesImageUrl,
                    reviewCount = det.imdb_rating ?: "8.0",
                    reviewRating = det.imdb_rating?.let { "$it ★" } ?: "HD"
                ),
                MovieReviewsAndRatings(
                    reviewerName = ReviewerName,
                    reviewerIconUri = StringConstants.Movie.Reviewer.ImageUrl,
                    reviewCount = DefaultCount,
                    reviewRating = DefaultRating
                ),
            ),
        )
    }

    override suspend fun getPlaybackDetails(movieId: String, season: Int, episode: Int): MovieDetails =
        coroutineScope {
            val detDeferred = async { runCatching { getMovieDetails(movieId) }.getOrNull() }
            val streamDeferred = async { runCatching { api.getStreams(movieId, season, episode) }.getOrNull() }
            val capDeferred = async { runCatching { api.getCaptions(movieId, season, episode) }.getOrNull() }

            val base = detDeferred.await() ?: MovieDetails(
                id = movieId,
                videoUri = "",
                subtitleUri = null,
                posterUri = "",
                name = "Now Playing",
                description = "",
                pgRating = "HD",
                releaseDate = "",
                categories = emptyList(),
                duration = "",
                director = "",
                screenplay = "",
                music = "",
                castAndCrew = emptyList(),
                status = "Available",
                originalLanguage = "English",
                budget = "",
                revenue = "",
                similarMovies = emptyList(),
                reviewsAndRatings = emptyList(),
            )

            val streamResp = streamDeferred.await()
            val playable = streamResp?.streams.orEmpty().filter {
                it.url.isNotBlank() && it.format != "DASH" && !it.url.contains(".mpd")
            }
            val best = playable.firstOrNull {
                it.quality == "1080p" && (it.codec == null || it.codec.contains("h264", ignoreCase = true))
            }
                ?: playable.firstOrNull { it.quality == "1080p" }
                ?: playable.firstOrNull { it.quality == "720p" }
                ?: playable.firstOrNull()

            val caps = capDeferred.await()?.captions.orEmpty()
            val engSub = caps.firstOrNull { it.language.contains("eng", ignoreCase = true) }
                ?: caps.firstOrNull()
            val subUrl = api.resolveCaptionUrl(engSub?.url)

            base.copy(
                videoUri = best?.url ?: "",
                subtitleUri = subUrl,
                name = streamResp?.title?.takeIf { it.isNotBlank() } ?: base.name,
                similarMovies = emptyList()
            )
        }

    override suspend fun searchMovies(query: String): MovieList {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        return with(api) {
            api.search(trimmed).map { it.toMovieEntity() }
        }
    }

    override fun getMoviesWithLongThumbnail(): Flow<MovieList> = flow {
        val feed = safeFeed()
        val list = with(api) { feed?.hollywood.orEmpty().map { it.toMovieEntity() } }
        emit(list)
    }

    override fun getMovies(): Flow<MovieList> = flow {
        val feed = safeFeed()
        val list = with(api) {
            (feed?.cinema.orEmpty() + feed?.bollywood.orEmpty() + feed?.action.orEmpty())
                .distinctBy { it.subject_id }
                .map { it.toMovieEntity() }
        }
        emit(list)
    }

    override fun getPopularFilmsThisWeek(): Flow<MovieList> = flow {
        val feed = safeFeed()
        val list = with(api) { feed?.bollywood.orEmpty().map { it.toMovieEntity() } }
        emit(list)
    }

    override fun getTVShows(): Flow<MovieList> = flow {
        val feed = safeFeed()
        val list = with(api) { feed?.series.orEmpty().map { it.toMovieEntity() } }
        emit(list)
    }

    override fun getBingeWatchDramas(): Flow<MovieList> = flow {
        val feed = safeFeed()
        val list = with(api) {
            (feed?.asian_drama.orEmpty().ifEmpty { feed?.anime.orEmpty() })
                .map { it.toMovieEntity() }
        }
        emit(list)
    }

    override fun getFavouriteMovies(): Flow<MovieList> = flow {
        val feed = safeFeed()
        val list = with(api) { feed?.anime.orEmpty().map { it.toMovieEntity() } }
        emit(list)
    }
}
