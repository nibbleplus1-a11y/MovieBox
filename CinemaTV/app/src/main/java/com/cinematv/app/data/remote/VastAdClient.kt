package com.cinematv.app.data.remote

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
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

data class VastResolveOutcome(
    val ad: VastAdResult?,
    val reason: String,
)

/**
 * Lightweight, plain VAST 3.0 XML resolver for Android TV.
 * - Direct device fetch (real residential IP / geo / UA)
 * - Up to 2 <Wrapper> hops across all tag candidates
 * - Dual parser: DOM (DocumentBuilderFactory) + pure-Kotlin regex fallback
 * - Strictly plain MP4/WebM (drops VPAID / SIMID JS entirely)
 * - Honors tag skipoffset strictly (clamped 5..15s)
 * - Returns structured reason on failure for /api/admin/ads/stats visibility
 */
object VastAdClient {
    private val pixelScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private const val TV_UA =
        "Mozilla/5.0 (Linux; Android 11; SHIELD Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private fun isHttp(url: String): Boolean {
        val s = url.trim()
        return s.startsWith("https://") || s.startsWith("http://")
    }

    private fun unwrapCdata(raw: String): String {
        val s = raw.trim()
        val m = Regex("^<!\\[CDATA\\[([\\s\\S]*?)]]>$").find(s)
        return (m?.groupValues?.get(1) ?: s).trim()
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
                        .header("Accept-Language", "en-US,en;q=0.9")
                        .build()
                    CinemaApiService.sharedHttpClient.newCall(req).execute().use { /* fire & forget */ }
                }
            }
        }
    }

    suspend fun resolveWithReason(
        tagCandidates: List<String>,
        timeoutMs: Long = 3500L,
        defaultSkipSec: Int = 5,
        defaultDurationSec: Int = 15,
        webViewContext: Context? = null,
    ): VastResolveOutcome = withContext(Dispatchers.IO) {
        val validTags = tagCandidates.map { it.trim() }.filter { isHttp(it) }.distinct()
        if (validTags.isEmpty()) return@withContext VastResolveOutcome(null, "notag")

        val perReqMs = timeoutMs.coerceIn(2500L, 4500L)
        val client = CinemaApiService.sharedHttpClient.newBuilder()
            .connectTimeout(perReqMs, TimeUnit.MILLISECONDS)
            .readTimeout(perReqMs, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .build()

        suspend fun fetchViaOkHttp(url: String): Pair<String?, String> = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", TV_UA)
                .header("Referer", "https://movieverse.click/")
                .header("Origin", "https://movieverse.click")
                .header("Accept", "application/xml, text/xml, */*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Pair(null, "h${resp.code}")
                } else {
                    val body = resp.body?.string()?.trim().orEmpty()
                    if (body.isEmpty()) Pair(null, "empty") else Pair(body, "ok")
                }
            }
        }.getOrElse { err ->
            val code = if (err is SocketTimeoutException) "timeout" else "io"
            Pair(null, code)
        }

        // Try real Chromium WebView fetch first (if context provided) so ad servers see Chromium TLS/sec-ch-ua.
        val modes: List<Boolean> = if (webViewContext != null) listOf(true, false) else listOf(false)
        var lastReason = "empty"

        for (useWebView in modes) {
            val prefix = if (useWebView) "wv" else ""
            for (startTag in validTags) {
                val impressions = mutableListOf<String>()
                val errors = mutableListOf<String>()
                val clickTracking = mutableListOf<String>()
                val tracking = mutableMapOf<String, MutableList<String>>()
                var currentUrl = startTag

                for (hop in 0 until 3) {
                    val fetch = if (useWebView && webViewContext != null) {
                        val r = VastWebViewFetcher.fetchText(webViewContext, currentUrl, perReqMs)
                        if (!r.ok) {
                            Pair(null, r.err.ifBlank { "h${r.status}" })
                        } else {
                            val body = r.body.trim()
                            if (body.isEmpty()) Pair(null, "empty") else Pair(body, "ok")
                        }
                    } else {
                        fetchViaOkHttp(currentUrl)
                    }

                    val xml = fetch.first
                    if (xml == null) {
                        lastReason = "$prefix${fetch.second}"
                        break
                    }

                    if (!xml.contains("<Ad", ignoreCase = true)) {
                        lastReason = "${prefix}empty"
                        break
                    }

                    val parsed = parseWithDom(xml, defaultSkipSec, defaultDurationSec)
                        ?: parseWithRegex(xml, defaultSkipSec, defaultDurationSec)

                    if (parsed == null) {
                        lastReason = "${prefix}parse"
                        break
                    }

                    impressions.addAll(parsed.impressions)
                    errors.addAll(parsed.errors)
                    clickTracking.addAll(parsed.clickTracking)
                    parsed.tracking.forEach { (k, v) ->
                        tracking.getOrPut(k) { mutableListOf() }.addAll(v)
                    }

                    if (parsed.wrapperUrl != null && isHttp(parsed.wrapperUrl)) {
                        currentUrl = parsed.wrapperUrl
                        lastReason = "${prefix}wrap"
                        continue
                    }

                    val videoUrl = parsed.videoUrl
                    if (videoUrl == null) {
                        lastReason = "$prefix${parsed.failReason ?: "nomedia"}"
                        break
                    }

                    return@withContext VastResolveOutcome(
                        ad = VastAdResult(
                            videoUrl = videoUrl,
                            clickUrl = parsed.clickUrl,
                            skipOffsetSec = parsed.skipOffsetSec,
                            durationSec = parsed.durationSec,
                            adTitle = parsed.adTitle,
                            impressions = impressions.take(8),
                            tracking = tracking.mapValues { it.value.take(6) },
                            errors = errors.take(4),
                            clickTracking = clickTracking.take(6),
                        ),
                        reason = if (useWebView) "wvok" else "ok",
                    )
                }
            }
            // If WebView succeeded in talking to HilltopAds and explicitly returned empty <VAST/>,
            // don't waste an extra 3s retrying OkHttp on the same IP unless another tag exists.
            if (useWebView && lastReason == "wvempty") {
                break
            }
        }
        VastResolveOutcome(null, lastReason)
    }

    suspend fun resolve(
        tagCandidates: List<String>,
        timeoutMs: Long = 3500L,
        defaultSkipSec: Int = 5,
        defaultDurationSec: Int = 15,
    ): VastAdResult? = resolveWithReason(
        tagCandidates = tagCandidates,
        timeoutMs = timeoutMs,
        defaultSkipSec = defaultSkipSec,
        defaultDurationSec = defaultDurationSec,
    ).ad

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
        val failReason: String? = null,
    )

    private fun localName(node: Node): String {
        return (node.localName ?: node.nodeName ?: "").substringAfter(':')
    }

    private fun firstElementByLocal(root: Element, name: String): Element? {
        val list = root.getElementsByTagName("*")
        for (i in 0 until list.length) {
            val n = list.item(i)
            if (n is Element && localName(n).equals(name, ignoreCase = true)) {
                return n
            }
        }
        return null
    }

    private fun allElementsByLocal(root: Element, name: String): List<Element> {
        val out = mutableListOf<Element>()
        val list = root.getElementsByTagName("*")
        for (i in 0 until list.length) {
            val n = list.item(i)
            if (n is Element && localName(n).equals(name, ignoreCase = true)) {
                out.add(n)
            }
        }
        return out
    }

    private fun parseWithDom(xml: String, defaultSkipSec: Int, defaultDurationSec: Int): ParsedVastHop? {
        return runCatching {
            val dbf = DocumentBuilderFactory.newInstance()
            dbf.isNamespaceAware = false
            dbf.isExpandEntityReferences = false
            runCatching { dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { dbf.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            val doc = dbf.newDocumentBuilder().parse(InputSource(StringReader(xml)))
            val root = doc.documentElement ?: return@runCatching null
            val firstAd = firstElementByLocal(root, "Ad") ?: return@runCatching null

            fun collectCommon(scope: Element): Triple<List<String>, List<String>, Pair<List<String>, Map<String, List<String>>>> {
                val imps = allElementsByLocal(scope, "Impression").mapNotNull { el ->
                    el.textContent?.trim()?.takeIf { isHttp(it) }
                }
                val errs = allElementsByLocal(scope, "Error").mapNotNull { el ->
                    el.textContent?.trim()?.takeIf { isHttp(it) }
                }
                val clicks = allElementsByLocal(scope, "ClickTracking").mapNotNull { el ->
                    el.textContent?.trim()?.takeIf { isHttp(it) }
                }
                val trk = mutableMapOf<String, MutableList<String>>()
                allElementsByLocal(scope, "Tracking").forEach { el ->
                    val ev = el.getAttribute("event").trim()
                    val u = el.textContent?.trim().orEmpty()
                    if (ev.isNotEmpty() && isHttp(u)) {
                        trk.getOrPut(ev) { mutableListOf() }.add(u)
                    }
                }
                return Triple(imps, errs, clicks to trk)
            }

            val wrapper = firstElementByLocal(firstAd, "Wrapper")
            if (wrapper != null) {
                val (imps, errs, pair) = collectCommon(wrapper)
                val uri = firstElementByLocal(wrapper, "VASTAdTagURI")?.textContent?.trim().orEmpty()
                if (!isHttp(uri)) return@runCatching null
                return@runCatching ParsedVastHop(
                    wrapperUrl = uri,
                    impressions = imps,
                    errors = errs,
                    clickTracking = pair.first,
                    tracking = pair.second,
                )
            }

            val inline = firstElementByLocal(firstAd, "InLine") ?: return@runCatching null
            val (imps, errs, pair) = collectCommon(inline)
            val choices = mutableListOf<Pair<Double, String>>()
            allElementsByLocal(inline, "MediaFile").forEach { el ->
                val fw = el.getAttribute("apiFramework").trim().uppercase()
                if (fw.contains("VPAID") || fw.contains("SIMID")) return@forEach
                val mime = el.getAttribute("type").trim().lowercase()
                if (mime != "video/mp4" && mime != "video/webm" && mime != "video/x-mp4") return@forEach
                val url = el.textContent?.trim().orEmpty()
                if (!isHttp(url)) return@forEach
                val width = el.getAttribute("width").toIntOrNull() ?: 0
                val bitrate = el.getAttribute("bitrate").toIntOrNull() ?: 0
                val score = (if (mime.contains("mp4")) 10.0 else 0.0) +
                    (if (width in 640..1280) 6.0 else if (width in 360..1920) 2.0 else 0.0) -
                    abs(bitrate - 900) / 10000.0
                choices.add(score to url)
            }
            val bestMedia = choices.maxByOrNull { it.first }?.second
                ?: return@runCatching ParsedVastHop(failReason = "nomedia")

            val linear = firstElementByLocal(inline, "Linear")
            val skipRaw = linear?.getAttribute("skipoffset")
            val skipSec = parseTimeSeconds(skipRaw, defaultSkipSec.toDouble()).roundToInt().coerceIn(5, 15)
            val durRaw = firstElementByLocal(inline, "Duration")?.textContent
            val durSec = parseTimeSeconds(durRaw, defaultDurationSec.toDouble()).roundToInt().coerceAtLeast(1)
            val clickUrl = firstElementByLocal(inline, "ClickThrough")?.textContent?.trim().orEmpty()
                .takeIf { isHttp(it) }.orEmpty()
            val adTitle = firstElementByLocal(inline, "AdTitle")?.textContent?.trim().orEmpty()
                .ifEmpty { "Sponsored" }.take(80)

            ParsedVastHop(
                videoUrl = bestMedia,
                clickUrl = clickUrl,
                skipOffsetSec = skipSec,
                durationSec = durSec,
                adTitle = adTitle,
                impressions = imps,
                errors = errs,
                clickTracking = pair.first,
                tracking = pair.second,
            )
        }.getOrNull()
    }

    private fun extractFirstBlock(xml: String, tagName: String): String? {
        val re = Regex(
            "<(?:[a-zA-Z0-9_-]+:)?$tagName(?:\\s[^>]*)?>([\\s\\S]*?)</(?:[a-zA-Z0-9_-]+:)?$tagName>",
            RegexOption.IGNORE_CASE,
        )
        return re.find(xml)?.groupValues?.get(1)
    }

    private fun extractAllBlocks(xml: String, tagName: String): List<Pair<String, String>> {
        val re = Regex(
            "<(?:[a-zA-Z0-9_-]+:)?$tagName(\\s[^>]*)?>([\\s\\S]*?)</(?:[a-zA-Z0-9_-]+:)?$tagName>",
            RegexOption.IGNORE_CASE,
        )
        return re.findAll(xml).map { m -> m.groupValues[1] to m.groupValues[2] }.toList()
    }

    private fun getAttr(attrs: String, name: String): String {
        val re = Regex("\\b$name\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
        return re.find(attrs)?.groupValues?.get(1)?.trim().orEmpty()
    }

    private fun parseWithRegex(xml: String, defaultSkipSec: Int, defaultDurationSec: Int): ParsedVastHop? {
        val firstAd = extractFirstBlock(xml, "Ad") ?: return null

        fun collectCommon(scope: String): Triple<List<String>, List<String>, Pair<List<String>, Map<String, List<String>>>> {
            val imps = extractAllBlocks(scope, "Impression").map { unwrapCdata(it.second) }.filter { isHttp(it) }
            val errs = extractAllBlocks(scope, "Error").map { unwrapCdata(it.second) }.filter { isHttp(it) }
            val clicks = extractAllBlocks(scope, "ClickTracking").map { unwrapCdata(it.second) }.filter { isHttp(it) }
            val trk = mutableMapOf<String, MutableList<String>>()
            extractAllBlocks(scope, "Tracking").forEach { (attrs, body) ->
                val ev = getAttr(attrs, "event")
                val u = unwrapCdata(body)
                if (ev.isNotEmpty() && isHttp(u)) {
                    trk.getOrPut(ev) { mutableListOf() }.add(u)
                }
            }
            return Triple(imps, errs, clicks to trk)
        }

        val wrapper = extractFirstBlock(firstAd, "Wrapper")
        if (wrapper != null) {
            val (imps, errs, pair) = collectCommon(wrapper)
            val uri = extractFirstBlock(wrapper, "VASTAdTagURI")?.let { unwrapCdata(it) }.orEmpty()
            if (!isHttp(uri)) return null
            return ParsedVastHop(
                wrapperUrl = uri,
                impressions = imps,
                errors = errs,
                clickTracking = pair.first,
                tracking = pair.second,
            )
        }

        val inline = extractFirstBlock(firstAd, "InLine") ?: return null
        val (imps, errs, pair) = collectCommon(inline)
        val choices = mutableListOf<Pair<Double, String>>()
        extractAllBlocks(inline, "MediaFile").forEach { (attrs, body) ->
            val fw = getAttr(attrs, "apiFramework").uppercase()
            if (fw.contains("VPAID") || fw.contains("SIMID")) return@forEach
            val mime = getAttr(attrs, "type").lowercase()
            if (mime != "video/mp4" && mime != "video/webm" && mime != "video/x-mp4") return@forEach
            val url = unwrapCdata(body)
            if (!isHttp(url)) return@forEach
            val width = getAttr(attrs, "width").toIntOrNull() ?: 0
            val bitrate = getAttr(attrs, "bitrate").toIntOrNull() ?: 0
            val score = (if (mime.contains("mp4")) 10.0 else 0.0) +
                (if (width in 640..1280) 6.0 else if (width in 360..1920) 2.0 else 0.0) -
                abs(bitrate - 900) / 10000.0
            choices.add(score to url)
        }
        val bestMedia = choices.maxByOrNull { it.first }?.second
            ?: return ParsedVastHop(failReason = "nomedia")

        val linearMatch = Regex("<(?:[a-zA-Z0-9_-]+:)?Linear(\\s[^>]*)?>", RegexOption.IGNORE_CASE).find(inline)
        val skipRaw = linearMatch?.let { getAttr(it.groupValues[1], "skipoffset") }
        val skipSec = parseTimeSeconds(skipRaw, defaultSkipSec.toDouble()).roundToInt().coerceIn(5, 15)
        val durRaw = extractFirstBlock(inline, "Duration")?.let { unwrapCdata(it) }
        val durSec = parseTimeSeconds(durRaw, defaultDurationSec.toDouble()).roundToInt().coerceAtLeast(1)
        val clickUrl = extractFirstBlock(inline, "ClickThrough")?.let { unwrapCdata(it) }.orEmpty()
            .takeIf { isHttp(it) }.orEmpty()
        val adTitle = extractFirstBlock(inline, "AdTitle")?.let { unwrapCdata(it) }.orEmpty()
            .ifEmpty { "Sponsored" }.take(80)

        return ParsedVastHop(
            videoUrl = bestMedia,
            clickUrl = clickUrl,
            skipOffsetSec = skipSec,
            durationSec = durSec,
            adTitle = adTitle,
            impressions = imps,
            errors = errs,
            clickTracking = pair.first,
            tracking = pair.second,
        )
    }
}
