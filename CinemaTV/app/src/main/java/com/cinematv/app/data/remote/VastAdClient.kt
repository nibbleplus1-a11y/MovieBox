package com.cinematv.app.data.remote

import android.util.Xml
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

data class VastAdResult(
    val videoUrl: String,
    val clickUrl: String,
    val skipOffsetSec: Int,
    val durationSec: Int,
    val adTitle: String,
    val impressions: List<String>,
    val tracking: Map<String, List<String>>,
    val errors: List<String>,
    val clickTracking: List<String>,
)

/**
 * Lightweight, plain VAST 3.0 XML resolver for Android TV.
 * - Direct device fetch (real residential IP / geo / UA)
 * - Up to 2 <Wrapper> hops
 * - Strictly plain MP4/WebM (drops VPAID / SIMID JS entirely)
 * - Honors tag skipoffset (clamped >= 5s)
 */
object VastAdClient {
    private val pixelScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private const val TV_UA =
        "Mozilla/5.0 (Linux; Android 11; SHIELD Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private fun isHttp(url: String): Boolean {
        val s = url.trim()
        return s.startsWith("https://") || s.startsWith("http://")
    }

    private fun parseTimeSeconds(raw: String?, fallback: Double): Double {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty() || s.endsWith("%")) return fallback
        val parts = s.split(":")
        return runCatching {
            if (parts.size == 3) {
                parts[0].toInt() * 3600.0 + parts[1].toInt() * 60.0 + parts[2].toDouble()
            } else {
                s.toDouble()
            }
        }.getOrDefault(fallback)
    }

    fun firePixels(urls: List<String>) {
        if (urls.isEmpty()) return
        urls.filter { isHttp(it) }.distinct().forEach { u ->
            pixelScope.launch {
                runCatching {
                    val req = Request.Builder()
                        .url(u)
                        .header("User-Agent", TV_UA)
                        .header("Referer", "https://movieverse.click/")
                        .build()
                    CinemaApiService.sharedHttpClient.newCall(req).execute().use { /* fire & forget */ }
                }
            }
        }
    }

    suspend fun resolve(
        tagCandidates: List<String>,
        timeoutMs: Long = 3500L,
        defaultSkipSec: Int = 5,
        defaultDurationSec: Int = 15,
    ): VastAdResult? = withContext(Dispatchers.IO) {
        val firstTag = tagCandidates.firstOrNull { isHttp(it) }?.trim() ?: return@withContext null
        val client = CinemaApiService.sharedHttpClient.newBuilder()
            .connectTimeout(timeoutMs.coerceIn(1500L, 4500L), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.coerceIn(1500L, 4500L), TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .build()

        val impressions = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val clickTracking = mutableListOf<String>()
        val tracking = mutableMapOf<String, MutableList<String>>()
        var currentUrl = firstTag

        repeat(3) {
            val xml = runCatching {
                val req = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", TV_UA)
                    .header("Referer", "https://movieverse.click/")
                    .header("Origin", "https://movieverse.click")
                    .header("Accept", "application/xml, text/xml, */*;q=0.8")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) null else resp.body?.string()
                }
            }.getOrNull()?.trim().orEmpty()

            if (xml.isEmpty()) return@withContext null

            val parsed = runCatching {
                parseXml(xml, defaultSkipSec, defaultDurationSec)
            }.getOrNull() ?: return@withContext null

            impressions.addAll(parsed.impressions)
            errors.addAll(parsed.errors)
            clickTracking.addAll(parsed.clickTracking)
            parsed.tracking.forEach { (k, v) ->
                tracking.getOrPut(k) { mutableListOf() }.addAll(v)
            }

            if (parsed.wrapperUrl != null && isHttp(parsed.wrapperUrl)) {
                currentUrl = parsed.wrapperUrl
                return@repeat
            }

            val videoUrl = parsed.videoUrl ?: return@withContext null
            return@withContext VastAdResult(
                videoUrl = videoUrl,
                clickUrl = parsed.clickUrl,
                skipOffsetSec = parsed.skipOffsetSec,
                durationSec = parsed.durationSec,
                adTitle = parsed.adTitle,
                impressions = impressions.take(8),
                tracking = tracking.mapValues { it.value.take(6) },
                errors = errors.take(4),
                clickTracking = clickTracking.take(6),
            )
        }
        null
    }

    private data class ParsedVastHop(
        val wrapperUrl: String? = null,
        val videoUrl: String? = null,
        val clickUrl: String = "",
        val skipOffsetSec: Int = 5,
        val durationSec: Int = 15,
        val adTitle: String = "Sponsored",
        val impressions: List<String> = emptyList(),
        val tracking: Map<String, List<String>> = emptyMap(),
        val errors: List<String> = emptyList(),
        val clickTracking: List<String> = emptyList(),
    )

    private fun parseXml(xml: String, defaultSkipSec: Int, defaultDurationSec: Int): ParsedVastHop? {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(xml))

        var insideFirstAd = false
        var adDone = false
        var isWrapper = false
        var wrapperUri: String? = null
        var skipOffsetRaw: String? = null
        var durationRaw: String? = null
        var clickUrl = ""
        var adTitle = "Sponsored"
        val impressions = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val clickTracking = mutableListOf<String>()
        val tracking = mutableMapOf<String, MutableList<String>>()
        val mediaChoices = mutableListOf<Pair<Double, String>>()

        var currentEventName = ""
        var currentMediaMime = ""
        var currentMediaFw = ""
        var currentMediaWidth = 0
        var currentMediaBitrate = 0
        var currentTag = ""
        val textBuf = StringBuilder()

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.substringAfter(':')
                    if (name == "Ad") {
                        if (!adDone) {
                            insideFirstAd = true
                        }
                    }
                    if (insideFirstAd) {
                        currentTag = name
                        textBuf.setLength(0)
                        when (name) {
                            "Wrapper" -> isWrapper = true
                            "Tracking" -> currentEventName = parser.getAttributeValue(null, "event").orEmpty().trim()
                            "Linear" -> skipOffsetRaw = parser.getAttributeValue(null, "skipoffset")
                            "MediaFile" -> {
                                currentMediaMime = parser.getAttributeValue(null, "type").orEmpty().trim().lowercase()
                                currentMediaFw = parser.getAttributeValue(null, "apiFramework").orEmpty().trim().uppercase()
                                currentMediaWidth = parser.getAttributeValue(null, "width")?.toIntOrNull() ?: 0
                                currentMediaBitrate = parser.getAttributeValue(null, "bitrate")?.toIntOrNull() ?: 0
                            }
                        }
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    if (insideFirstAd) {
                        textBuf.append(parser.text.orEmpty())
                    }
                }
                XmlPullParser.END_TAG -> {
                    val name = parser.name.substringAfter(':')
                    if (insideFirstAd) {
                        val txt = textBuf.toString().trim()
                        when (name) {
                            "Impression" -> if (isHttp(txt)) impressions.add(txt)
                            "Error" -> if (isHttp(txt)) errors.add(txt)
                            "ClickTracking" -> if (isHttp(txt)) clickTracking.add(txt)
                            "Tracking" -> if (currentEventName.isNotEmpty() && isHttp(txt)) {
                                tracking.getOrPut(currentEventName) { mutableListOf() }.add(txt)
                            }
                            "VASTAdTagURI" -> if (isHttp(txt)) wrapperUri = txt
                            "Duration" -> if (txt.isNotEmpty()) durationRaw = txt
                            "ClickThrough" -> if (isHttp(txt) && clickUrl.isEmpty()) clickUrl = txt
                            "AdTitle" -> if (txt.isNotEmpty()) adTitle = txt.take(80)
                            "MediaFile" -> {
                                val blocked = currentMediaFw.contains("VPAID") || currentMediaFw.contains("SIMID")
                                val okMime = currentMediaMime == "video/mp4" || currentMediaMime == "video/webm" || currentMediaMime == "video/x-mp4"
                                if (!blocked && okMime && isHttp(txt)) {
                                    // Prefer 720p landscape MP4 on Android TV.
                                    val score = (if (currentMediaMime.contains("mp4")) 10.0 else 0.0) +
                                        (if (currentMediaWidth in 640..1280) 6.0 else if (currentMediaWidth in 360..1920) 2.0 else 0.0) -
                                        abs(currentMediaBitrate - 900) / 10000.0
                                    mediaChoices.add(score to txt)
                                }
                            }
                            "Ad" -> {
                                insideFirstAd = false
                                adDone = true
                            }
                        }
                        if (currentTag == name) currentTag = ""
                    }
                }
            }
            eventType = parser.next()
        }

        if (!adDone && !insideFirstAd) return null
        if (isWrapper && wrapperUri != null) {
            return ParsedVastHop(
                wrapperUrl = wrapperUri,
                impressions = impressions,
                tracking = tracking,
                errors = errors,
                clickTracking = clickTracking,
            )
        }
        val bestMedia = mediaChoices.maxByOrNull { it.first }?.second ?: return null
        val skipSec = parseTimeSeconds(skipOffsetRaw, defaultSkipSec.toDouble()).roundToInt().coerceIn(5, 15)
        val durSec = parseTimeSeconds(durationRaw, defaultDurationSec.toDouble()).roundToInt().coerceAtLeast(1)
        return ParsedVastHop(
            videoUrl = bestMedia,
            clickUrl = clickUrl,
            skipOffsetSec = skipSec,
            durationSec = durSec,
            adTitle = adTitle,
            impressions = impressions,
            tracking = tracking,
            errors = errors,
            clickTracking = clickTracking,
        )
    }
}
