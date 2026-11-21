package org.bindx.chat.tools

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal data class PageViewResult(
    val text: String,
    val imageUri: String = "",
    val error: Boolean = false,
    val finalUrl: String = "",
)

internal interface PageViewer : AutoCloseable {
    fun view(url: String, refresh: Boolean, cancelled: () -> Boolean): PageViewResult
    fun scroll(direction: String, screens: Double, url: String?, cancelled: () -> Boolean): PageViewResult
    override fun close() {}
}

/**
 * Stateful offscreen Chromium WebView renderer for vision-capable models.
 * Renders pages with images enabled, captures viewport screenshots, and supports scrolling.
 */
internal class WebViewPageViewer(private val context: Context) : PageViewer {
    private val appContext = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val webViewRef = AtomicReference<WebView?>()
    private val closed = AtomicBoolean(false)

    @Volatile
    private var loadedUrl: String? = null

    @Volatile
    private var lastTitle: String = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun view(url: String, refresh: Boolean, cancelled: () -> Boolean): PageViewResult {
        if (cancelled()) throw CancellationException()
        if (closed.get()) return PageViewResult("Page viewer is closed.", error = true)

        val trimmed = url.trim()
        if (trimmed.isEmpty()) return PageViewResult("Provide a page url.", error = true)
        WebAddress.refusal(trimmed)?.let { return PageViewResult(it, error = true) }

        if (!refresh && loadedUrl != null && samePage(loadedUrl!!, trimmed)) {
            return runOnWebView(cancelled) { wv, finish ->
                wv.evaluateJavascript("window.scrollTo(0, 0);") {
                    mainHandler.postDelayed({
                        captureViewport(wv, trimmed, finish)
                    }, SCROLL_SETTLE_MS)
                }
            }
        }

        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        val resultRef = AtomicReference<PageViewResult?>()

        fun finish(result: PageViewResult) {
            if (completed.compareAndSet(false, true)) {
                resultRef.set(result)
                latch.countDown()
            }
        }

        mainHandler.post {
            if (cancelled() || completed.get() || closed.get()) {
                latch.countDown()
                return@post
            }
            val webView = try {
                ensureWebView()
            } catch (e: Exception) {
                finish(PageViewResult(WebExchange.safeFailure(e), error = true))
                return@post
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

                override fun onPageStarted(view: WebView?, startedUrl: String?, favicon: Bitmap?) {
                    generation.incrementAndGet()
                    pendingSettle?.let { mainHandler.removeCallbacks(it) }
                    pendingSettle = null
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
                        finish(PageViewResult(message, error = true))
                    }
                }

                override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                    val expectedGen = generation.get()
                    pendingSettle?.let { mainHandler.removeCallbacks(it) }
                    val settle = Runnable {
                        if (completed.get() || generation.get() != expectedGen || closed.get()) return@Runnable
                        val active = webViewRef.get() ?: return@Runnable
                        val status = lastMainStatus.get()
                        if (status >= 400) {
                            finish(PageViewResult("The site returned HTTP $status.", error = true))
                            return@Runnable
                        }
                        captureViewport(active, finishedUrl ?: trimmed) { result ->
                            if (!result.error) {
                                loadedUrl = result.finalUrl.ifBlank { trimmed }
                            }
                            finish(result)
                        }
                    }
                    pendingSettle = settle
                    mainHandler.postDelayed(settle, LOAD_SETTLE_MS)
                }
            }

            webView.loadUrl(trimmed)
        }

        return awaitLatch(latch, completed, resultRef, cancelled, LOAD_TIMEOUT_MS, "The page timed out.")
    }

    override fun scroll(direction: String, screens: Double, url: String?, cancelled: () -> Boolean): PageViewResult {
        if (cancelled()) throw CancellationException()
        if (closed.get()) return PageViewResult("Page viewer is closed.", error = true)

        val activeUrl = loadedUrl
        if (activeUrl == null) {
            return PageViewResult("No page is currently open. Call view_page(url) first.", error = true)
        }
        val requestedUrl = url?.trim().orEmpty()
        if (requestedUrl.isNotEmpty() && !samePage(activeUrl, requestedUrl)) {
            return PageViewResult(
                "That address is not currently open. Call view_page(url) first.",
                error = true,
            )
        }

        val up = direction.trim().equals("up", ignoreCase = true)
        val clampedScreens = screens.coerceIn(MIN_SCREENS, MAX_SCREENS)
        val deltaPx = (VIEWPORT_HEIGHT * clampedScreens * SCROLL_OVERLAP_FACTOR).roundToInt()
            .let { if (up) -it else it }

        return runOnWebView(cancelled) { wv, finish ->
            wv.evaluateJavascript("window.scrollBy(0, $deltaPx);") {
                mainHandler.postDelayed({
                    captureViewport(wv, activeUrl, finish)
                }, SCROLL_SETTLE_MS)
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        loadedUrl = null
        mainHandler.post {
            webViewRef.getAndSet(null)?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.removeAllViews()
                    wv.destroy()
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebView(): WebView {
        webViewRef.get()?.let { return it }
        val webView = WebView(appContext)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            loadsImagesAutomatically = true
            blockNetworkImage = false
            useWideViewPort = true
            loadWithOverviewMode = true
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
        layoutViewport(webView)
        webViewRef.set(webView)
        return webView
    }

    private fun layoutViewport(webView: WebView) {
        val wSpec = View.MeasureSpec.makeMeasureSpec(VIEWPORT_WIDTH, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(VIEWPORT_HEIGHT, View.MeasureSpec.EXACTLY)
        webView.measure(wSpec, hSpec)
        webView.layout(0, 0, VIEWPORT_WIDTH, VIEWPORT_HEIGHT)
    }

    private fun runOnWebView(
        cancelled: () -> Boolean,
        block: (WebView, (PageViewResult) -> Unit) -> Unit,
    ): PageViewResult {
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        val resultRef = AtomicReference<PageViewResult?>()

        fun finish(result: PageViewResult) {
            if (completed.compareAndSet(false, true)) {
                resultRef.set(result)
                latch.countDown()
            }
        }

        mainHandler.post {
            if (cancelled() || completed.get() || closed.get()) {
                latch.countDown()
                return@post
            }
            val wv = webViewRef.get()
            if (wv == null) {
                finish(PageViewResult("No page is currently open. Call view_page(url) first.", error = true))
                return@post
            }
            layoutViewport(wv)
            block(wv, ::finish)
        }

        return awaitLatch(latch, completed, resultRef, cancelled, SCROLL_TIMEOUT_MS, "The page scroll timed out.")
    }

    private fun captureViewport(
        webView: WebView,
        fallbackUrl: String,
        finish: (PageViewResult) -> Unit,
    ) {
        if (closed.get()) {
            finish(PageViewResult("Page viewer is closed.", error = true))
            return
        }
        layoutViewport(webView)
        val bitmap = try {
            Bitmap.createBitmap(VIEWPORT_WIDTH, VIEWPORT_HEIGHT, Bitmap.Config.ARGB_8888).also { bmp ->
                val canvas = Canvas(bmp)
                webView.draw(canvas)
            }
        } catch (e: Exception) {
            finish(PageViewResult(WebExchange.safeFailure(e), error = true))
            return
        }

        webView.evaluateJavascript(METRICS_JS) { raw ->
            val meta = parseMetrics(raw, fallbackUrl)
            lastTitle = meta.title
            val uri = try {
                saveBitmap(bitmap)
            } catch (e: Exception) {
                bitmap.recycle()
                finish(PageViewResult(WebExchange.safeFailure(e), error = true))
                return@evaluateJavascript
            }
            bitmap.recycle()
            finish(
                PageViewResult(
                    text = formatResult(meta),
                    imageUri = uri,
                    error = false,
                    finalUrl = meta.url,
                ),
            )
        }
    }

    private fun saveBitmap(bitmap: Bitmap): String {
        val dir = File(appContext.cacheDir, "page_views").apply { mkdirs() }
        val file = File(dir, "${UUID.randomUUID()}.jpg")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        }
        return Uri.fromFile(file).toString()
    }

    private fun awaitLatch(
        latch: CountDownLatch,
        completed: AtomicBoolean,
        resultRef: AtomicReference<PageViewResult?>,
        cancelled: () -> Boolean,
        timeoutMs: Long,
        timeoutMessage: String,
    ): PageViewResult {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!completed.get()) {
            if (cancelled()) throw CancellationException()
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remainingMs <= 0) {
                return PageViewResult(timeoutMessage, error = true)
            }
            if (latch.await(minOf(POLL_MS, remainingMs), TimeUnit.MILLISECONDS)) break
        }
        return resultRef.get() ?: PageViewResult("The page could not be rendered.", error = true)
    }

    private data class PageMetrics(
        val url: String,
        val title: String,
        val scrollY: Int,
        val pageHeight: Int,
        val viewportHeight: Int,
    ) {
        val canScrollUp: Boolean get() = scrollY > 0
        val canScrollDown: Boolean get() = viewportHeight > 0 && (scrollY + viewportHeight) < pageHeight - 4
    }

    private fun parseMetrics(raw: String?, fallbackUrl: String): PageMetrics {
        val decoded = decodeJsString(raw)
        val obj = runCatching { JSONObject(decoded) }.getOrNull()
        val url = obj?.optString("url")?.takeIf { it.isNotBlank() } ?: fallbackUrl
        val title = obj?.optString("title")?.trim().orEmpty().ifBlank { lastTitle }
        val scrollY = obj?.optInt("scrollY", 0)?.coerceAtLeast(0) ?: 0
        val pageHeight = obj?.optInt("pageHeight", VIEWPORT_HEIGHT)?.coerceAtLeast(0) ?: VIEWPORT_HEIGHT
        val viewportHeight = obj?.optInt("viewportHeight", VIEWPORT_HEIGHT)?.takeIf { it > 0 } ?: VIEWPORT_HEIGHT
        return PageMetrics(url, title, scrollY, pageHeight, viewportHeight)
    }

    private fun decodeJsString(raw: String?): String {
        if (raw == null || raw == "null") return ""
        return runCatching { org.json.JSONArray("[$raw]").optString(0, "") }.getOrDefault("")
    }

    private fun formatResult(meta: PageMetrics): String = buildString {
        appendLine("url: ${meta.url}")
        if (meta.title.isNotBlank()) appendLine("title: ${meta.title}")
        appendLine("viewport: ${VIEWPORT_WIDTH}x${VIEWPORT_HEIGHT}")
        appendLine("scroll_y: ${meta.scrollY}")
        appendLine("page_height: ${meta.pageHeight}")
        appendLine("can_scroll_down: ${meta.canScrollDown}")
        appendLine("can_scroll_up: ${meta.canScrollUp}")
        if (meta.canScrollDown) {
            append("More content lies below. Call scroll_page(direction=\"down\") to view further down.")
        } else {
            append("Reached the bottom of the page.")
        }
    }.trimEnd()

    private fun samePage(a: String, b: String): Boolean {
        val normA = a.trim().removeSuffix("/")
        val normB = b.trim().removeSuffix("/")
        return normA.equals(normB, ignoreCase = true)
    }

    companion object {
        const val VIEWPORT_WIDTH = 900
        const val VIEWPORT_HEIGHT = 1440
        private const val JPEG_QUALITY = 88
        private const val SCROLL_OVERLAP_FACTOR = 0.85
        private const val MIN_SCREENS = 0.25
        private const val MAX_SCREENS = 3.0
        private const val LOAD_SETTLE_MS = 700L
        private const val SCROLL_SETTLE_MS = 250L
        private const val LOAD_TIMEOUT_MS = 20_000L
        private const val SCROLL_TIMEOUT_MS = 5_000L
        private const val POLL_MS = 50L

        private const val METRICS_JS =
            "(function(){var d=document.documentElement;var b=document.body;" +
                "var h=Math.max(d?d.scrollHeight:0,b?b.scrollHeight:0);" +
                "return JSON.stringify({title:document.title||'',url:location.href||''," +
                "scrollY:Math.round(window.scrollY||window.pageYOffset||0)," +
                "pageHeight:Math.round(h),viewportHeight:Math.round(window.innerHeight||0)});})();"
    }
}
