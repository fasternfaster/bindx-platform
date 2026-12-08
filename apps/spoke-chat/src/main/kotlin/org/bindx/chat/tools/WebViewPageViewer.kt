package org.bindx.chat.tools

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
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
    val debugImageUri: String = "",
    val challengeUrl: String = "",
)

internal data class PageViewText(
    val url: String,
    val text: String,
)

internal interface PageViewer : AutoCloseable {
    fun view(url: String, refresh: Boolean, cancelled: () -> Boolean): PageViewResult
    fun scroll(direction: String, screens: Double, url: String?, cancelled: () -> Boolean): PageViewResult
    fun click(x: Double, y: Double, url: String?, cancelled: () -> Boolean): PageViewResult
    fun type(text: String?, key: String?, clear: Boolean, url: String?, cancelled: () -> Boolean): PageViewResult =
        PageViewResult("Typing is not supported by this page viewer.", error = true)
    fun readText(url: String?, cancelled: () -> Boolean): PageViewText? = null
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

    private val pageGeneration = AtomicInteger(0)
    private val lastMainStatus = AtomicInteger(0)
    private val pendingNavFinish = AtomicReference<((PageViewResult) -> Unit)?>(null)
    private var pendingSettle: Runnable? = null
    @Volatile
    private var pendingClickDebugUri: String = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun view(url: String, refresh: Boolean, cancelled: () -> Boolean): PageViewResult {
        if (cancelled()) throw CancellationException()
        if (closed.get()) return PageViewResult("Page viewer is closed.", error = true)

        val trimmed = url.trim()
        if (trimmed.isEmpty()) return PageViewResult("Provide a page url.", error = true)
        WebAddress.refusal(trimmed)?.let { return PageViewResult(it, error = true) }

        if (!refresh && loadedUrl != null && samePage(loadedUrl!!, trimmed)) {
            return runOnWebView(cancelled, SCROLL_TIMEOUT_MS, "The page scroll timed out.") { wv, finish ->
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
            pendingNavFinish.compareAndSet(::finish, null)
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
            lastMainStatus.set(0)
            pendingClickDebugUri = ""
            pendingSettle?.let { mainHandler.removeCallbacks(it) }
            pendingSettle = null
            pendingNavFinish.set(::finish)
            webView.loadUrl(trimmed)
        }

        return awaitLatch(latch, completed, resultRef, cancelled, LOAD_TIMEOUT_MS, "The page timed out.")
    }

    override fun scroll(direction: String, screens: Double, url: String?, cancelled: () -> Boolean): PageViewResult {
        val activeUrl = checkActivePage(url, cancelled) ?: return PageViewResult("Page viewer is closed.", error = true)
        if (activeUrl.errorResult != null) return activeUrl.errorResult

        val up = direction.trim().equals("up", ignoreCase = true)
        val clampedScreens = screens.coerceIn(MIN_SCREENS, MAX_SCREENS)
        val deltaPx = (VIEWPORT_HEIGHT * clampedScreens * SCROLL_OVERLAP_FACTOR).roundToInt()
            .let { if (up) -it else it }

        return runOnWebView(cancelled, SCROLL_TIMEOUT_MS, "The page scroll timed out.") { wv, finish ->
            wv.evaluateJavascript("window.scrollBy(0, $deltaPx);") {
                mainHandler.postDelayed({
                    captureViewport(wv, activeUrl.url, finish)
                }, SCROLL_SETTLE_MS)
            }
        }
    }

    override fun click(x: Double, y: Double, url: String?, cancelled: () -> Boolean): PageViewResult {
        val activeUrl = checkActivePage(url, cancelled) ?: return PageViewResult("Page viewer is closed.", error = true)
        if (activeUrl.errorResult != null) return activeUrl.errorResult
        if (!x.isFinite() || !y.isFinite() || x < 0.0 || x > NORM_SCALE || y < 0.0 || y > NORM_SCALE) {
            return PageViewResult(
                "Coordinates must be normalized in 0..1000 (got x=$x, y=$y).",
                error = true,
            )
        }

        val px = normalizedToViewportPx(x, VIEWPORT_WIDTH).toFloat()
        val py = normalizedToViewportPx(y, VIEWPORT_HEIGHT).toFloat()

        return runOnWebView(cancelled, LOAD_TIMEOUT_MS, "The page click timed out.") { wv, finish ->
            val startGen = pageGeneration.get()
            lastMainStatus.set(0)
            val debugUri = runCatching { captureClickDebugOverlay(wv, px, py) }.getOrDefault("")
            pendingClickDebugUri = debugUri
            pendingNavFinish.set(finish)

            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, px, py, 0)
            val up = MotionEvent.obtain(downTime, downTime + CLICK_HOLD_MS, MotionEvent.ACTION_UP, px, py, 0)
            wv.dispatchTouchEvent(down)
            wv.dispatchTouchEvent(up)
            down.recycle()
            up.recycle()

            mainHandler.postDelayed({
                if (closed.get()) return@postDelayed
                // If no navigation started, capture the updated DOM in place; otherwise onPageFinished handles it.
                if (pageGeneration.get() == startGen && pendingNavFinish.compareAndSet(finish, null)) {
                    val clickDebug = pendingClickDebugUri
                    pendingClickDebugUri = ""
                    captureViewport(wv, activeUrl.url) { result ->
                        if (!result.error && result.finalUrl.isNotBlank()) {
                            loadedUrl = result.finalUrl
                        }
                        finish(result.copy(debugImageUri = clickDebug))
                    }
                }
            }, CLICK_SETTLE_MS)
        }
    }

    override fun type(
        text: String?,
        key: String?,
        clear: Boolean,
        url: String?,
        cancelled: () -> Boolean,
    ): PageViewResult {
        val activeUrl = checkActivePage(url, cancelled) ?: return PageViewResult("Page viewer is closed.", error = true)
        if (activeUrl.errorResult != null) return activeUrl.errorResult

        val rawText = text.orEmpty()
        val trimmedKey = key?.trim().orEmpty()
        if (rawText.isEmpty() && trimmedKey.isEmpty()) {
            return PageViewResult("Provide text and/or a key to send.", error = true)
        }
        val keyCode = if (trimmedKey.isNotEmpty()) {
            resolveKeyCode(trimmedKey) ?: return PageViewResult(
                "Unsupported key '$trimmedKey'. Supported keys: Enter, Tab, Backspace, Escape, ArrowDown, ArrowUp, Space.",
                error = true,
            )
        } else {
            null
        }

        return runOnWebView(cancelled, LOAD_TIMEOUT_MS, "The page input timed out.") { wv, finish ->
            val startGen = pageGeneration.get()
            lastMainStatus.set(0)
            pendingClickDebugUri = ""
            pendingNavFinish.set(finish)

            fun sendAndSettle() {
                dispatchTyping(wv, rawText, keyCode)
                mainHandler.postDelayed({
                    if (closed.get()) return@postDelayed
                    if (pageGeneration.get() == startGen && pendingNavFinish.compareAndSet(finish, null)) {
                        captureViewport(wv, activeUrl.url) { result ->
                            if (!result.error && result.finalUrl.isNotBlank()) {
                                loadedUrl = result.finalUrl
                            }
                            finish(result)
                        }
                    }
                }, CLICK_SETTLE_MS)
            }

            if (clear) {
                wv.evaluateJavascript(CLEAR_FOCUSED_JS) { sendAndSettle() }
            } else {
                sendAndSettle()
            }
        }
    }

    private fun dispatchTyping(webView: WebView, text: String, keyCode: Int?) {
        webView.requestFocus()
        if (text.isNotEmpty()) {
            val kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
            val events = kcm.getEvents(text.toCharArray())
            if (events != null) {
                for (ev in events) {
                    webView.dispatchKeyEvent(ev)
                }
            } else {
                val committed = webView.onCreateInputConnection(EditorInfo())?.commitText(text, 1) == true
                if (!committed) {
                    val quoted = JSONObject.quote(text)
                    webView.evaluateJavascript(
                        "(function(){var el=document.activeElement;if(el&&'value'in el){el.value+=($quoted);el.dispatchEvent(new Event('input',{bubbles:true}));}})();",
                        null,
                    )
                }
            }
        }
        if (keyCode != null) {
            val now = SystemClock.uptimeMillis()
            webView.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            webView.dispatchKeyEvent(KeyEvent(now, now + CLICK_HOLD_MS, KeyEvent.ACTION_UP, keyCode, 0))
        }
    }

    override fun readText(url: String?, cancelled: () -> Boolean): PageViewText? {
        if (cancelled()) throw CancellationException()
        if (closed.get()) return null
        val activeUrl = loadedUrl ?: return null
        val requested = url?.trim().orEmpty()
        if (requested.isNotEmpty() && !samePage(activeUrl, requested)) return null

        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<PageViewText?>(null)
        mainHandler.post {
            val wv = webViewRef.get()
            if (wv == null || closed.get() || cancelled()) {
                latch.countDown()
                return@post
            }
            wv.evaluateJavascript(READ_TEXT_JS) { raw ->
                val decoded = decodeJsString(raw)
                val obj = runCatching { JSONObject(decoded) }.getOrNull()
                val liveUrl = obj?.optString("url")?.takeIf { it.isNotBlank() } ?: activeUrl
                val liveText = obj?.optString("text").orEmpty()
                resultRef.set(PageViewText(liveUrl, liveText))
                latch.countDown()
            }
        }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SCROLL_TIMEOUT_MS)
        while (latch.count > 0) {
            if (cancelled()) throw CancellationException()
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remainingMs <= 0) break
            if (latch.await(minOf(POLL_MS, remainingMs), TimeUnit.MILLISECONDS)) break
        }
        return resultRef.get()
    }

    private data class ActivePageCheck(val url: String = "", val errorResult: PageViewResult? = null)

    private fun checkActivePage(url: String?, cancelled: () -> Boolean): ActivePageCheck? {
        if (cancelled()) throw CancellationException()
        if (closed.get()) return null

        val activeUrl = loadedUrl
            ?: return ActivePageCheck(errorResult = PageViewResult("No page is currently open. Call view_page(url) first.", error = true))
        val requestedUrl = url?.trim().orEmpty()
        if (requestedUrl.isNotEmpty() && !samePage(activeUrl, requestedUrl)) {
            return ActivePageCheck(
                errorResult = PageViewResult(
                    "That address is not currently open. Call view_page(url) first.",
                    error = true,
                ),
            )
        }
        return ActivePageCheck(url = activeUrl)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        loadedUrl = null
        pendingNavFinish.set(null)
        mainHandler.post {
            pendingSettle?.let { mainHandler.removeCallbacks(it) }
            pendingSettle = null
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
        webView.webViewClient = createWebViewClient()
        layoutViewport(webView)
        webViewRef.set(webView)
        return webView
    }

    private fun createWebViewClient(): WebViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            if (request?.isForMainFrame == true) {
                val target = request.url?.toString().orEmpty()
                if (WebAddress.refusal(target) != null) return true
            }
            return false
        }

        override fun onPageStarted(view: WebView?, startedUrl: String?, favicon: Bitmap?) {
            pageGeneration.incrementAndGet()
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
                pendingNavFinish.getAndSet(null)?.invoke(PageViewResult(message, error = true))
            }
        }

        override fun onPageFinished(view: WebView?, finishedUrl: String?) {
            val finish = pendingNavFinish.get() ?: return
            val expectedGen = pageGeneration.get()
            pendingSettle?.let { mainHandler.removeCallbacks(it) }
            val settle = Runnable {
                if (pageGeneration.get() != expectedGen || closed.get()) return@Runnable
                val active = webViewRef.get() ?: return@Runnable
                if (!pendingNavFinish.compareAndSet(finish, null)) return@Runnable
                val status = lastMainStatus.get()
                if (status >= 400) {
                    finish(PageViewResult("The site returned HTTP $status.", error = true))
                    return@Runnable
                }
                val fallback = finishedUrl ?: loadedUrl.orEmpty()
                val clickDebug = pendingClickDebugUri
                pendingClickDebugUri = ""
                captureViewport(active, fallback) { result ->
                    if (!result.error) {
                        loadedUrl = result.finalUrl.ifBlank { fallback }
                    }
                    finish(if (clickDebug.isNotBlank()) result.copy(debugImageUri = clickDebug) else result)
                }
            }
            pendingSettle = settle
            mainHandler.postDelayed(settle, LOAD_SETTLE_MS)
        }
    }

    private fun layoutViewport(webView: WebView) {
        val wSpec = View.MeasureSpec.makeMeasureSpec(VIEWPORT_WIDTH, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(VIEWPORT_HEIGHT, View.MeasureSpec.EXACTLY)
        webView.measure(wSpec, hSpec)
        webView.layout(0, 0, VIEWPORT_WIDTH, VIEWPORT_HEIGHT)
    }

    private fun runOnWebView(
        cancelled: () -> Boolean,
        timeoutMs: Long,
        timeoutMessage: String,
        block: (WebView, (PageViewResult) -> Unit) -> Unit,
    ): PageViewResult {
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        val resultRef = AtomicReference<PageViewResult?>()

        fun finish(result: PageViewResult) {
            pendingNavFinish.compareAndSet(::finish, null)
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

        return awaitLatch(latch, completed, resultRef, cancelled, timeoutMs, timeoutMessage)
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
                    challengeUrl = if (meta.isChallenge) meta.url else "",
                ),
            )
        }
    }

    private fun captureClickDebugOverlay(webView: WebView, px: Float, py: Float): String {
        layoutViewport(webView)
        val bitmap = Bitmap.createBitmap(VIEWPORT_WIDTH, VIEWPORT_HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            webView.draw(canvas)
            val arm = CLICK_MARKER_HALF_SIZE
            val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                strokeWidth = 10f
                strokeCap = Paint.Cap.ROUND
                style = Paint.Style.STROKE
            }
            val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.RED
                strokeWidth = 6f
                strokeCap = Paint.Cap.ROUND
                style = Paint.Style.STROKE
            }
            for (paint in listOf(outlinePaint, redPaint)) {
                canvas.drawLine(px - arm, py - arm, px + arm, py + arm, paint)
                canvas.drawLine(px - arm, py + arm, px + arm, py - arm, paint)
                canvas.drawCircle(px, py, arm * 0.6f, paint)
            }
            return saveBitmap(bitmap)
        } finally {
            bitmap.recycle()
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
        val isChallenge: Boolean = false,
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
        val html = obj?.optString("html").orEmpty()
        val challenge = html.isNotBlank() && PageText.isChallengeHtml(html)
        return PageMetrics(url, title, scrollY, pageHeight, viewportHeight, challenge)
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
            appendLine("More content lies below. Call scroll_page(direction=\"down\") to view further down.")
        } else {
            appendLine("Reached the bottom of the page.")
        }
        appendLine("To click a visible link, button, or popup/cookie banner, call click_page(x, y) with 0..1000 coordinates.")
        append("To type into a focused field or press Enter/Tab, call type_page(text, key).")
    }.trimEnd()

    private fun samePage(a: String, b: String): Boolean {
        val normA = a.trim().removeSuffix("/")
        val normB = b.trim().removeSuffix("/")
        return normA.equals(normB, ignoreCase = true)
    }

    companion object {
        const val VIEWPORT_WIDTH = 900
        const val VIEWPORT_HEIGHT = 1440
        const val NORM_SCALE = 1000.0
        private const val JPEG_QUALITY = 88
        private const val SCROLL_OVERLAP_FACTOR = 0.85
        private const val MIN_SCREENS = 0.25
        private const val MAX_SCREENS = 3.0
        private const val LOAD_SETTLE_MS = 700L
        private const val SCROLL_SETTLE_MS = 250L
        private const val CLICK_HOLD_MS = 25L
        private const val CLICK_SETTLE_MS = 450L
        private const val CLICK_MARKER_HALF_SIZE = 22f
        private const val LOAD_TIMEOUT_MS = 20_000L
        private const val SCROLL_TIMEOUT_MS = 5_000L
        private const val POLL_MS = 50L

        internal fun normalizedToViewportPx(norm: Double, size: Int): Int =
            ((norm / NORM_SCALE) * size).roundToInt().coerceIn(0, (size - 1).coerceAtLeast(0))

        internal fun resolveKeyCode(key: String): Int? = when (key.trim().lowercase()) {
            "enter", "return" -> KeyEvent.KEYCODE_ENTER
            "tab" -> KeyEvent.KEYCODE_TAB
            "backspace", "del", "delete" -> KeyEvent.KEYCODE_DEL
            "escape", "esc" -> KeyEvent.KEYCODE_ESCAPE
            "arrowdown", "down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "arrowup", "up" -> KeyEvent.KEYCODE_DPAD_UP
            "space" -> KeyEvent.KEYCODE_SPACE
            else -> null
        }

        private const val CLEAR_FOCUSED_JS =
            "(function(){var el=document.activeElement;if(!el)return;" +
                "if('value'in el){el.value='';el.dispatchEvent(new Event('input',{bubbles:true}));}" +
                "else if(el.isContentEditable){el.textContent='';el.dispatchEvent(new Event('input',{bubbles:true}));}})();"

        private const val READ_TEXT_JS =
            "(function(){var b=document.body;" +
                "return JSON.stringify({url:location.href||'',text:b?(b.innerText||b.textContent||''):''});})();"

        private const val METRICS_JS =
            "(function(){var d=document.documentElement;var b=document.body;" +
                "var h=Math.max(d?d.scrollHeight:0,b?b.scrollHeight:0);" +
                "return JSON.stringify({title:document.title||'',url:location.href||''," +
                "scrollY:Math.round(window.scrollY||window.pageYOffset||0)," +
                "pageHeight:Math.round(h),viewportHeight:Math.round(window.innerHeight||0)," +
                "html:d?d.outerHTML.slice(0,24000):''});})();"
    }
}
