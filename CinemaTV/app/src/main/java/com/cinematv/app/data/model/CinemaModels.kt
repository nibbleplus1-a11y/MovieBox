package com.cinematv.app.data.model

import com.google.gson.annotations.SerializedName

// ── Domain Models ─────────────────────────────────────────────────────────────

data class CinemaItem(
    val id: String,
    val title: String,
    val posterUrl: String,
    val backdropUrl: String,
    val year: String,
    val rating: String,
    val genre: String,
    val type: String,
    val detailPath: String? = null,
    val description: String = "",
    val progressRatio: Float = 0f,
    val resumePositionMs: Long = 0L,
    val resumeSeason: Int = 0,
    val resumeEpisode: Int = 0,
) {
    val isSeries: Boolean
        get() = type.equals("Series", ignoreCase = true) || type.equals("TV Series", ignoreCase = true)
}

data class CinemaShelf(
    val id: String,
    val title: String,
    val items: List<CinemaItem>
)

data class DubTrack(
    val subjectId: String,
    val label: String
)

data class EpisodeInfo(
    val season: Int,
    val episode: Int,
    val title: String,
    val thumbnail: String = ""
)

data class SeasonInfo(
    val season: Int,
    val episodes: List<EpisodeInfo>
)

data class CinemaDetail(
    val id: String,
    val title: String,
    val description: String,
    val posterUrl: String,
    val backdropUrl: String,
    val year: String,
    val rating: String,
    val duration: String,
    val genre: String,
    val type: String,
    val director: String?,
    val cast: String?,
    val language: String?,
    val detailPath: String?,
    val contentRating: String? = null,
    val dubs: List<DubTrack>,
    val seasons: List<SeasonInfo>
) {
    val isSeries: Boolean
        get() = type.equals("Series", ignoreCase = true) ||
            type.equals("TV Series", ignoreCase = true) ||
            seasons.isNotEmpty()
}

data class StreamOption(
    val url: String,
    val quality: String,
    val format: String,
    val sizeMb: Double,
    val codec: String,
    val referer: String
)

data class SubtitleOption(
    val id: String,
    val language: String,
    val url: String
)

data class PlaybackBundle(
    val title: String,
    val streams: List<StreamOption>,
    val subtitles: List<SubtitleOption>,
    val resolvedLanguage: String? = null
)

// ── Retrofit API DTOs ─────────────────────────────────────────────────────────

data class CardDto(
    @SerializedName("subject_id") val subjectId: String? = null,
    val title: String? = null,
    val cover: String? = null,
    val rating: String? = null,
    @SerializedName("imdb_rating") val imdbRating: String? = null,
    val type: String? = null,
    val year: String? = null,
    val genre: String? = null,
    val description: String? = null,
    @SerializedName("detail_path") val detailPath: String? = null,
)

data class FeedResponseDto(
    val trending: List<CardDto> = emptyList(),
    val cinema: List<CardDto> = emptyList(),
    val hollywood: List<CardDto> = emptyList(),
    val bollywood: List<CardDto> = emptyList(),
    @SerializedName("south_indian") val southIndian: List<CardDto> = emptyList(),
    val series: List<CardDto> = emptyList(),
    val anime: List<CardDto> = emptyList(),
    @SerializedName("asian_drama") val asianDrama: List<CardDto> = emptyList(),
    @SerializedName("top_rated") val topRated: List<CardDto> = emptyList(),
    @SerializedName("new_releases") val newReleases: List<CardDto> = emptyList(),
    val action: List<CardDto> = emptyList(),
    val scifi: List<CardDto> = emptyList(),
    val comedy: List<CardDto> = emptyList(),
    val horror: List<CardDto> = emptyList(),
)

data class SearchResponseDto(
    val results: List<CardDto> = emptyList()
)

data class DubDto(
    @SerializedName("subject_id") val subjectId: String? = null,
    @SerializedName("lang_name") val langName: String? = null
)

data class EpisodeDto(
    val season: Int = 1,
    val episode: Int = 1,
    val title: String? = null,
    val thumbnail: String? = null
)

data class SeasonDto(
    val season: Int = 1,
    @SerializedName("episode_count") val episodeCount: Int = 0,
    val episodes: List<EpisodeDto> = emptyList()
)

data class EpisodesResponseDto(
    val seasons: List<SeasonDto> = emptyList()
)

data class DetailResponseDto(
    @SerializedName("subject_id") val subjectId: String? = null,
    val title: String? = null,
    val description: String? = null,
    val cover: String? = null,
    val backdrop: String? = null,
    val type: String? = null,
    val genre: String? = null,
    @SerializedName("release_date") val releaseDate: String? = null,
    @SerializedName("imdb_rating") val imdbRating: String? = null,
    val rating: String? = null,
    val duration: String? = null,
    @SerializedName("duration_formatted") val durationFormatted: String? = null,
    val director: String? = null,
    val cast: String? = null,
    val language: String? = null,
    @SerializedName("content_rating") val contentRating: String? = null,
    @SerializedName("detail_path") val detailPath: String? = null,
    val dubs: List<DubDto> = emptyList(),
    val seasons: List<SeasonDto> = emptyList()
)

data class StreamSourceDto(
    val url: String? = null,
    val quality: String? = null,
    val format: String? = null,
    @SerializedName("size_mb") val sizeMb: Double? = null,
    val codec: String? = null,
    val headers: Map<String, String>? = null
)

data class StreamResponseDto(
    val title: String? = null,
    val streams: List<StreamSourceDto> = emptyList(),
    @SerializedName("resolved_subject_id") val resolvedSubjectId: String? = null,
    @SerializedName("resolved_language") val resolvedLanguage: String? = null
)

data class CaptionDto(
    val id: String? = null,
    val language: String? = null,
    val url: String? = null
)

data class CaptionsResponseDto(
    val captions: List<CaptionDto> = emptyList()
)

data class MonetagConfigDto(
    val enabled: Boolean = true,
    @SerializedName("direct_link") val directLink: String = "",
    @SerializedName("preroll_enabled") val prerollEnabled: Boolean = true,
    @SerializedName("preroll_duration_seconds") val prerollDurationSeconds: Int = 5,
    @SerializedName("preroll_cooldown_seconds") val prerollCooldownSeconds: Int = 180,
    @SerializedName("exit_interstitial_enabled") val exitInterstitialEnabled: Boolean = true,
    @SerializedName("exit_cooldown_seconds") val exitCooldownSeconds: Int = 300
)

data class VideoPrerollDto(
    val enabled: Boolean = true,
    @SerializedName("duration_seconds") val durationSeconds: Int = 5,
    @SerializedName("sponsor_name") val sponsorName: String = "MovieVerse Sponsor",
    @SerializedName("sponsor_url") val sponsorUrl: String = ""
)

data class AdsterraConfigDto(
    val enabled: Boolean = true,
    @SerializedName("direct_link") val directLink: String = ""
)

data class AdConfigDto(
    val enabled: Boolean = true,
    val monetag: MonetagConfigDto = MonetagConfigDto(),
    val adsterra: AdsterraConfigDto = AdsterraConfigDto(),
    @SerializedName("video_preroll") val videoPreroll: VideoPrerollDto = VideoPrerollDto()
)

data class TvVersionDto(
    val version: String = "1.1.0",
    @SerializedName("version_code") val versionCode: Int = 2,
    @SerializedName("download_url") val downloadUrl: String = "",
    @SerializedName("fallback_url") val fallbackUrl: String = "",
    val changelog: String = "",
    @SerializedName("force_update") val forceUpdate: Boolean = false
)
