package org.bindx.chat.tools

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import org.json.JSONArray

/**
 * Tier 2 offscreen Chromium WebView fetcher for pages that block raw HTTP clients (401/403/429)
 * or require JavaScript hydration / anti-bot challenge execution.
 */
internal class WebViewHop(private val context: Context) : WebHop {
    @SuppressLint("SetJavaScriptEnabled")
    override fun hop(call: WebCall): WebHopResult {
        if (call.cancelled()) throw CancellationException()
        val appContext = context.applicationContext ?: context
        val mainHandler = Handler(Looper.getMainLooper())
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        val resultRef = AtomicReference<WebHopResult?>()
        val webViewRef = AtomicReference<WebView?>()

        fun finish(result: WebHopResult) {
            if (completed.compareAndSet(false, true)) {
                resultRef.set(result)
                latch.countDown()
            }
        }

        mainHandler.post {
            if (call.cancelled() || completed.get()) {
                latch.countDown()
                return@post
            }
            val webView = try {
                WebView(appContext)
            } catch (e: Exception) {
                finish(WebHopResult(failure = WebExchange.safeFailure(e)))
                return@post
            }
            webViewRef.set(webView)

            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                loadsImagesAutomatically = false
                blockNetworkImage = true
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                userAgentString = userAgentString.replace("; wv", "")
            }

            runCatching {
                CookieManager.getInstance().apply {
                    setAcceptCookie(true)
                    setAcceptThirdPartyCookies(webView, false)
                }
            }

            val generation = AtomicInteger(0)
            val lastMainStatus = AtomicInteger(0)
            var pendingSettle: Runnable? = null

            webView.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    if (request?.isForMainFrame == true) {
                        val target = request.url?.toString().orEmpty()
                        if (WebAddress.refusal(target) != null) return true
                    }
                    return false
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    generation.incrementAndGet()
                    pendingSettle?.let { mainHandler.removeCallbacks(it) }
                    pendingSettle = null
                    view?.evaluateJavascript(WEBDRIVER_SHIM, null)
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?,
                ) {
                    if (request?.isForMainFrame == true && errorResponse != null) {
                        lastMainStatus.set(errorResponse.statusCode)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true) {
                        val message = error?.description?.toString()?.trim().orEmpty()
                            .ifEmpty { "The site could not be reached." }
                        finish(WebHopResult(failure = message))
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    val expectedGen = generation.get()
                    pendingSettle?.let { mainHandler.removeCallbacks(it) }
                    val settle = Runnable {
                        if (completed.get() || generation.get() != expectedGen) return@Runnable
                        val activeView = webViewRef.get() ?: return@Runnable
                        activeView.evaluateJavascript(EXTRACT_HTML_JS) { raw ->
                            val html = decodeJsString(raw)
                            val status = lastMainStatus.get()
                            if (html.isBlank() && status >= 400) {
                                finish(WebHopResult(status = status, contentType = "text/html"))
                            } else {
                                finish(WebHopResult(status = 200, contentType = "text/html", body = html))
                            }
                        }
                    }
                    pendingSettle = settle
                    mainHandler.postDelayed(settle, SETTLE_MS)
                }
            }

            webView.loadUrl(call.url, call.headers)
        }

        try {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(LOAD_TIMEOUT_MS)
            while (!completed.get()) {
                if (call.cancelled()) throw CancellationException()
                val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                if (remainingMs <= 0) {
                    return WebHopResult(failure = "The page timed out.")
                }
                if (latch.await(minOf(POLL_MS, remainingMs), TimeUnit.MILLISECONDS)) break
            }
            return resultRef.get() ?: WebHopResult(failure = "The page could not be loaded.")
        } finally {
            completed.set(true)
            mainHandler.post {
                webViewRef.getAndSet(null)?.let { wv ->
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.removeAllViews()
                    wv.destroy()
                }
            }
        }
    }

    private fun decodeJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return runCatching { JSONArray("[$raw]").optString(0, "") }.getOrDefault("")
    }

    companion object {
        private const val LOAD_TIMEOUT_MS = 20_000L
        private const val SETTLE_MS = 1_000L
        private const val POLL_MS = 100L
        private const val WEBDRIVER_SHIM =
            "try { Object.defineProperty(navigator, 'webdriver', { get: function() { return undefined; } }); } catch (e) {}"
        private const val EXTRACT_HTML_JS =
            "(function() { return document.documentElement ? document.documentElement.outerHTML : ''; })()"
    }
}
