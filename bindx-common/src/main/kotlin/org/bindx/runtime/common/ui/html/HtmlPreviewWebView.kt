package org.bindx.runtime.common.ui.html

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream

/**
 * Navigation and reload controller for [HtmlPreviewWebView] (`SPOKE-02.10`).
 */
@Stable
class HtmlPreviewController {
    var canGoBack by mutableStateOf(false)
        internal set

    var canGoForward by mutableStateOf(false)
        internal set

    private var webView: WebView? = null
    private var reloadAction: (() -> Unit)? = null

    internal fun attach(
        view: WebView,
        onReload: () -> Unit,
    ) {
        webView = view
        reloadAction = onReload
        syncHistory()
    }

    internal fun detach() {
        webView = null
        reloadAction = null
        canGoBack = false
        canGoForward = false
    }

    internal fun syncHistory() {
        val view = webView
        canGoBack = view?.canGoBack() == true
        canGoForward = view?.canGoForward() == true
    }

    fun goBack() {
        val view = webView ?: return
        if (view.canGoBack()) {
            view.goBack()
            view.post { syncHistory() }
        }
    }

    fun goForward() {
        val view = webView ?: return
        if (view.canGoForward()) {
            view.goForward()
            view.post { syncHistory() }
        }
    }

    fun reload() {
        val view = webView ?: return
        view.clearHistory()
        reloadAction?.invoke()
        view.post { syncHistory() }
    }
}

/**
 * Sandboxed, hardware-accelerated `WebView` that renders HTML and interactive `<canvas>`
 * inside an opaque `<iframe sandbox="allow-scripts">` (`SPOKE-02.10`).
 *
 * Never enables `blockNetworkLoads = true` (which blocks `https://html-preview.bindx.invalid/...`
 * before `shouldInterceptRequest` can run). Instead, `shouldInterceptRequest` is fail-closed
 * via [HtmlPreviewSandbox.resolveLocalResource], top-level navigation is blocked, and
 * storage/cookies/files/permissions are disabled.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HtmlPreviewWebView(
    rawHtml: String,
    modifier: Modifier = Modifier,
    controller: HtmlPreviewController? = null,
) {
    val context = LocalContext.current
    val latestHtml by rememberUpdatedState(rawHtml)
    val latestController by rememberUpdatedState(controller)
    var hostLoaded by remember { mutableStateOf(false) }

    fun renderDocument(
        view: WebView,
        html: String,
    ) {
        val doc = HtmlPreviewSandbox.buildPreviewDocument(html)
        view.evaluateJavascript(
            "window.renderHtml(${HtmlPreviewSandbox.quoteJsString(doc)})",
            null,
        )
    }

    val webView = remember(context) {
        createSandboxedHtmlWebView(
            context = context,
            onHostLoaded = { hostLoaded = true },
            onHistoryChanged = { latestController?.syncHistory() },
        )
    }

    LaunchedEffect(rawHtml, hostLoaded) {
        if (!hostLoaded) return@LaunchedEffect
        renderDocument(webView, latestHtml)
        webView.post { latestController?.syncHistory() }
    }

    DisposableEffect(webView, controller) {
        controller?.attach(
            view = webView,
            onReload = {
                if (hostLoaded) {
                    renderDocument(webView, latestHtml)
                } else {
                    webView.loadUrl(HtmlPreviewSandbox.HOST_URL)
                }
            },
        )
        onDispose {
            controller?.detach()
        }
    }

    DisposableEffect(webView) {
        onDispose {
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.clearHistory()
            webView.clearCache(true)
            webView.removeAllViews()
            webView.destroy()
        }
    }

    AndroidView(
        factory = { webView },
        modifier = modifier,
    )
}

@SuppressLint("SetJavaScriptEnabled")
private fun createSandboxedHtmlWebView(
    context: Context,
    onHostLoaded: () -> Unit,
    onHistoryChanged: () -> Unit,
): WebView = WebView(context).apply {
    setBackgroundColor(Color(0xFF121417).toArgb())
    isClickable = true
    isFocusable = true
    isFocusableInTouchMode = true

    val cookieManager = CookieManager.getInstance()
    cookieManager.setAcceptCookie(false)
    cookieManager.setAcceptThirdPartyCookies(this, false)

    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = false
        @Suppress("DEPRECATION")
        databaseEnabled = false
        allowFileAccess = false
        allowContentAccess = false
        @Suppress("DEPRECATION")
        allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        allowUniversalAccessFromFileURLs = false
        cacheMode = WebSettings.LOAD_NO_CACHE
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        @Suppress("DEPRECATION")
        setGeolocationEnabled(false)
        setSupportMultipleWindows(false)
        javaScriptCanOpenWindowsAutomatically = false
    }

    webChromeClient = object : WebChromeClient() {
        override fun onGeolocationPermissionsShowPrompt(
            origin: String?,
            callback: GeolocationPermissions.Callback?,
        ) {
            callback?.invoke(origin, false, false)
        }

        override fun onPermissionRequest(request: PermissionRequest?) {
            request?.deny()
        }
    }

    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?,
        ): Boolean = true

        @Deprecated("Deprecated in Java")
        override fun shouldOverrideUrlLoading(
            view: WebView?,
            url: String?,
        ): Boolean = true

        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?,
        ): WebResourceResponse {
            val uri = request?.url
            val resolved = HtmlPreviewSandbox.resolveLocalResource(
                scheme = uri?.scheme,
                host = uri?.host,
                path = uri?.path,
            ) ?: return blockedHtmlResponse()

            return WebResourceResponse(
                resolved.mimeType,
                "UTF-8",
                200,
                "OK",
                emptyMap(),
                ByteArrayInputStream(resolved.inlineHtml.toByteArray(Charsets.UTF_8)),
            )
        }

        override fun onPageFinished(
            view: WebView?,
            url: String?,
        ) {
            if (url == HtmlPreviewSandbox.HOST_URL) {
                onHostLoaded()
            }
            view?.post { onHistoryChanged() }
        }

        override fun doUpdateVisitedHistory(
            view: WebView?,
            url: String?,
            isReload: Boolean,
        ) {
            view?.post { onHistoryChanged() }
        }
    }

    loadUrl(HtmlPreviewSandbox.HOST_URL)
}

private fun blockedHtmlResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "UTF-8",
    403,
    "Blocked",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0)),
)
