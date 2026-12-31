package com.cinematv.app.data.remote

import com.cinematv.app.data.model.AdConfigDto
import com.cinematv.app.data.model.CaptionsResponseDto
import com.cinematv.app.data.model.CollectionsResponseDto
import com.cinematv.app.data.model.SyncStateDto
import com.cinematv.app.data.model.TvPairingCreateDto
import com.cinematv.app.data.model.TvPairingPollDto
import com.cinematv.app.data.model.TvVersionDto
import retrofit2.http.Header
import retrofit2.http.PUT
import com.cinematv.app.data.model.DetailResponseDto
import com.cinematv.app.data.model.EpisodesResponseDto
import com.cinematv.app.data.model.FeedResponseDto
import com.cinematv.app.data.model.SearchResponseDto
import com.cinematv.app.data.model.SportChannelsResponseDto
import com.cinematv.app.data.model.SportResolveResponseDto
import com.cinematv.app.data.model.StreamResponseDto
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

interface CinemaApiService {
    @GET("api/feed")
    suspend fun getFeed(): FeedResponseDto

    @GET("search")
    suspend fun search(@Query("q") query: String): SearchResponseDto

    @GET("detail/{subjectId}")
    suspend fun getDetail(@Path("subjectId") subjectId: String): DetailResponseDto

    @GET("episodes/{subjectId}")
    suspend fun getEpisodes(@Path("subjectId") subjectId: String): EpisodesResponseDto

    @GET("api/stream/{subjectId}")
    suspend fun getStreams(
        @Path("subjectId") subjectId: String,
        @Query("se") season: Int = 0,
        @Query("ep") episode: Int = 0,
        @Query("detail_path") detailPath: String? = null
    ): StreamResponseDto

    @GET("api/stream/{subjectId}/captions")
    suspend fun getCaptions(
        @Path("subjectId") subjectId: String,
        @Query("se") season: Int = 0,
        @Query("ep") episode: Int = 0
    ): CaptionsResponseDto

    @GET("api/ads/config")
    suspend fun getAdConfig(): AdConfigDto

    @POST("api/ads/events")
    suspend fun logAdEvent(@Body payload: Map<String, @JvmSuppressWildcards Any>): Map<String, Any>

    @POST("api/qoe")
    suspend fun logQoeEvent(@Body payload: Map<String, @JvmSuppressWildcards Any>): Map<String, Any>

    @GET("api/tv/version")
    suspend fun getTvVersion(): TvVersionDto

    @POST("api/requests/submit")
    suspend fun submitUserRequest(@Body payload: Map<String, Any>): Map<String, Any>

    @POST("api/feedback")
    suspend fun submitFeedback(@Body payload: Map<String, @JvmSuppressWildcards Any>): Map<String, Any>

    @GET("api/sports/channels")
    suspend fun getSportsChannels(): SportChannelsResponseDto

    @GET("api/sports/resolve/{channelId}")
    suspend fun resolveSportsStreams(@Path("channelId") channelId: String): SportResolveResponseDto

    @GET("api/collections")
    suspend fun getCollections(): CollectionsResponseDto

    @POST("api/auth/pair/create")
    suspend fun createTvPairing(): TvPairingCreateDto

    @GET("api/auth/pair/poll")
    suspend fun pollTvPairing(@Query("poll_token") pollToken: String): TvPairingPollDto

    @GET("api/sync/state")
    suspend fun getSyncState(@Header("Authorization") bearer: String): SyncStateDto

    @PUT("api/sync/state")
    suspend fun putSyncState(
        @Header("Authorization") bearer: String,
        @Body payload: Map<String, @JvmSuppressWildcards Any>,
    ): SyncStateDto

    companion object {
        const val BASE_URL = "https://movieverse.click/"

        private val ipv4PreferredDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val all = Dns.SYSTEM.lookup(hostname)
                val v4 = all.filterIsInstance<Inet4Address>()
                if (v4.isEmpty()) return all
                val v6 = all.filterNot { it is Inet4Address }
                return v4 + v6
            }
        }

        val sharedHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .dns(ipv4PreferredDns)
                .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
                .retryOnConnectionFailure(true)
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build()
        }

        val directProbeClient: OkHttpClient by lazy {
            sharedHttpClient.newBuilder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(7, TimeUnit.SECONDS)
                .build()
        }

        fun create(): CinemaApiService {
            val client = sharedHttpClient.newBuilder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(65, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build()

            return Retrofit.Builder()
                .baseUrl(BASE_URL)
                .client(client)
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(CinemaApiService::class.java)
        }

        fun resolveImageUrl(raw: String?): String {
            if (raw.isNullOrBlank()) {
                return "https://images.unsplash.com/photo-1489599849927-2ee91cede3ba?w=600&q=80"
            }
            val clean = raw.trim()
            if (clean.startsWith("/")) {
                return "${BASE_URL.trimEnd('/')}$clean"
            }
            if (clean.contains("aoneroom.com")) {
                return "${BASE_URL}api/image?url=${URLEncoder.encode(clean, "UTF-8")}"
            }
            return clean
        }

        fun resolveCaptionUrl(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val clean = raw.trim()
            return if (clean.startsWith("http://") || clean.startsWith("https://")) {
                "${BASE_URL}api/proxy/caption?url=${URLEncoder.encode(clean, "UTF-8")}"
            } else {
                "${BASE_URL.trimEnd('/')}$clean"
            }
        }

        fun buildProxyStreamUrl(streamUrl: String, referer: String = "https://movie-box.co/"): String {
            val safeRef = if (referer.contains("aoneroom.com")) "https://movie-box.co/" else referer
            return "${BASE_URL}api/proxy/stream?url=${URLEncoder.encode(streamUrl, "UTF-8")}&referer=${URLEncoder.encode(safeRef, "UTF-8")}"
        }
    }
}
