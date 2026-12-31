package com.cinematv.app.data.remote

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume

data class VastWebViewFetchResult(
    val ok: Boolean,
    val status: Int,
    val body: String,
    val err: String,
)

/**
 * Offscreen Chromium WebView fetcher for plain VAST 3.0 XML text.
 * - Uses real Chromium TLS/JA3, sec-ch-ua, Sec-Fetch-*, and Origin: https://movieverse.click
 *   so ad networks that drop bare OkHttp clients still return plain VAST XML.
 * - NEVER loads or executes external ad HTML/JS/VPAID — only reads fetch().text().
 */
object VastWebViewFetcher {
    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    suspend fun fetchText(
        context: Context,
        url: String,
        timeoutMs: Long = 4000L,
    ): VastWebViewFetchResult {
        val safeUrl = url.trim()
        if (!safeUrl.startsWith("https://") && !safeUrl.startsWith("http://")) {
            return VastWebViewFetchResult(false, 0, "", "badurl")
        }
        val appCtx = context.applicationContext ?: context
        val cappedMs = timeoutMs.coerceIn(2000L, 5000L)
        val result = withTimeoutOrNull(cappedMs + 1500L) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<VastWebViewFetchResult> { cont ->
                    var webView: WebView? = null
                    var finished = false

                    fun cleanup() {
                        webView?.let { wv ->
                            runCatching { wv.stopLoading() }
                            runCatching { wv.removeJavascriptInterface("MvVastBridge") }
                            runCatching { wv.loadUrl("about:blank") }
                            runCatching { wv.destroy() }
                        }
                        webView = null
                    }

                    fun finish(res: VastWebViewFetchResult) {
                        if (finished) return
                        finished = true
                        cleanup()
                        if (cont.isActive) cont.resume(res)
                    }

                    cont.invokeOnCancellation {
                        // Must destroy WebView on Main thread
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            if (!finished) {
                                finished = true
                                cleanup()
                            }
                        }
                    }

                    try {
                        val wv = WebView(appCtx)
                        webView = wv
                        wv.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = false
                            databaseEnabled = false
                            allowFileAccess = false
                            allowContentAccess = false
                            cacheMode = WebSettings.LOAD_NO_CACHE
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        }
                        wv.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val target = request?.url?.toString().orEmpty()
                                return !(target == "about:blank" || target.startsWith("https://movieverse.click"))
                            }
                        }
                        wv.addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun onResult(jsonStr: String) {
                                    val parsed = runCatching {
                                        val j = JSONObject(jsonStr)
                                        VastWebViewFetchResult(
                                            ok = j.optBoolean("ok", false),
                                            status = j.optInt("status", 0),
                                            body = j.optString("body", ""),
                                            err = j.optString("err", ""),
                                        )
                                    }.getOrElse {
                                        VastWebViewFetchResult(false, 0, "", "bridge")
                                    }
                                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                                        finish(parsed)
                                    }
                                }
                            },
                            "MvVastBridge",
                        )

                        val jsUrl = JSONObject.quote(safeUrl)
                        val html = """
                            <!DOCTYPE html><html><head><meta charset="utf-8"></head><body><script>
                            (function(){
                              var ctrl = (typeof AbortController !== 'undefined') ? new AbortController() : null;
                              var timer = setTimeout(function(){ if(ctrl){ ctrl.abort(); } }, $cappedMs);
                              fetch($jsUrl, { credentials: 'omit', signal: ctrl ? ctrl.signal : undefined })
                                .then(function(r){
                                  clearTimeout(timer);
                                  return r.text().then(function(t){
                                    MvVastBridge.onResult(JSON.stringify({ ok: r.ok, status: r.status, body: t || '', err: r.ok ? '' : ('h' + r.status) }));
                                  });
                                })
                                .catch(function(e){
                                  clearTimeout(timer);
                                  var msg = (e && e.name === 'AbortError') ? 'to' : 'io';
                                  MvVastBridge.onResult(JSON.stringify({ ok: false, status: 0, body: '', err: msg }));
                                });
                            })();
                            </script></body></html>
                        """.trimIndent()

                        // Validate URL parses cleanly before handing to WebView
                        Uri.parse(safeUrl)
                        wv.loadDataWithBaseURL("https://movieverse.click/", html, "text/html", "UTF-8", null)
                    } catch (_: Throwable) {
                        finish(VastWebViewFetchResult(false, 0, "", "wvinit"))
                    }
                }
            }
        }
        return result ?: VastWebViewFetchResult(false, 0, "", "to")
    }
}
