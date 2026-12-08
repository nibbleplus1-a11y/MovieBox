package com.cinematv.app.data.remote

import com.cinematv.app.data.model.AdConfigDto

object TvAdManager {
    private var cachedConfig: AdConfigDto? = null
    private var lastPrerollAtMs: Long = 0L
    private var lastPostrollAtMs: Long = 0L
    private var lastPauseAdAtMs: Long = 0L

    suspend fun getConfig(api: CinemaApiService = CinemaApiService.create()): AdConfigDto {
        cachedConfig?.let { return it }
        val fetched = runCatching { api.getAdConfig() }.getOrElse { AdConfigDto() }
        cachedConfig = fetched
        return fetched
    }

    fun getCachedOrDefault(): AdConfigDto = cachedConfig ?: AdConfigDto()

    fun shouldShowPreroll(config: AdConfigDto): Boolean {
        if (!config.enabled || !config.videoPreroll.enabled) return false
        val cooldownMs = (config.monetag.prerollCooldownSeconds.coerceAtLeast(60)) * 1000L
        return (System.currentTimeMillis() - lastPrerollAtMs) >= cooldownMs
    }

    fun markPrerollShown() {
        lastPrerollAtMs = System.currentTimeMillis()
    }

    fun shouldShowPostroll(config: AdConfigDto): Boolean {
        if (!config.enabled || !config.monetag.exitInterstitialEnabled) return false
        val cooldownMs = (config.monetag.exitCooldownSeconds.coerceAtLeast(60)) * 1000L
        return (System.currentTimeMillis() - lastPostrollAtMs) >= cooldownMs
    }

    fun markPostrollShown() {
        lastPostrollAtMs = System.currentTimeMillis()
    }

    fun shouldShowPauseAd(config: AdConfigDto): Boolean {
        if (!config.enabled) return false
        return (System.currentTimeMillis() - lastPauseAdAtMs) >= 60_000L
    }

    fun markPauseAdShown() {
        lastPauseAdAtMs = System.currentTimeMillis()
    }
}
