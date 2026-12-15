package org.bindx.runtime.common.ui.html

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.ConsoleMessage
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
    allowExternalWeb: Boolean = false,
    onBlockedExternalHost: ((String) -> Unit)? = null,
    onPreviewError: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val latestHtml by rememberUpdatedState(rawHtml)
    val latestController by rememberUpdatedState(controller)
    val latestAllowExternalWeb by rememberUpdatedState(allowExternalWeb)
    val latestOnBlockedExternalHost by rememberUpdatedState(onBlockedExternalHost)
    val latestOnPreviewError by rememberUpdatedState(onPreviewError)
    var loadedHostUrl by remember { mutableStateOf<String?>(null) }
    val targetHostUrl = HtmlPreviewSandbox.hostUrl(allowExternalWeb)

    fun renderDocument(
        view: WebView,
        html: String,
        allowWeb: Boolean,
    ) {
        val doc = HtmlPreviewSandbox.buildPreviewDocument(html, allowExternalWeb = allowWeb)
        view.evaluateJavascript(
            "window.renderHtml(${HtmlPreviewSandbox.quoteJsString(doc)})",
            null,
        )
    }

    val webView = remember(context) {
        createSandboxedHtmlWebView(
            context = context,
            initialHostUrl = targetHostUrl,
            isExternalWebAllowed = { latestAllowExternalWeb },
            onBlockedExternalHost = { host -> latestOnBlockedExternalHost?.invoke(host) },
            onPreviewError = { message -> latestOnPreviewError?.invoke(message) },
            onHostLoaded = { url -> loadedHostUrl = url },
            onHistoryChanged = { latestController?.syncHistory() },
        )
    }

    LaunchedEffect(targetHostUrl) {
        if (loadedHostUrl != null && loadedHostUrl != targetHostUrl) {
            loadedHostUrl = null
            webView.loadUrl(targetHostUrl)
        }
    }

    LaunchedEffect(rawHtml, allowExternalWeb, loadedHostUrl) {
        if (loadedHostUrl != targetHostUrl) return@LaunchedEffect
        renderDocument(webView, latestHtml, latestAllowExternalWeb)
        webView.post { latestController?.syncHistory() }
    }

    DisposableEffect(webView, controller) {
        controller?.attach(
            view = webView,
            onReload = {
                val expectedHost = HtmlPreviewSandbox.hostUrl(latestAllowExternalWeb)
                if (loadedHostUrl == expectedHost) {
                    renderDocument(webView, latestHtml, latestAllowExternalWeb)
                } else {
                    webView.loadUrl(expectedHost)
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
    initialHostUrl: String,
    isExternalWebAllowed: () -> Boolean,
    onBlockedExternalHost: (String) -> Unit,
    onPreviewError: (String) -> Unit,
    onHostLoaded: (String) -> Unit,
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

        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
            val msg = consoleMessage?.message().orEmpty()
            if (msg.startsWith(HtmlPreviewSandbox.ERROR_PREFIX)) {
                val cleaned = msg.removePrefix(HtmlPreviewSandbox.ERROR_PREFIX).trim()
                if (cleaned.isNotEmpty()) {
                    post { onPreviewError(cleaned) }
                }
            }
            return super.onConsoleMessage(consoleMessage)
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
        ): WebResourceResponse? {
            val uri = request?.url
            val resolved = HtmlPreviewSandbox.resolveLocalResource(
                scheme = uri?.scheme,
                host = uri?.host,
                path = uri?.path,
            )
            if (resolved != null) {
                return WebResourceResponse(
                    resolved.mimeType,
                    "UTF-8",
                    200,
                    "OK",
                    emptyMap(),
                    ByteArrayInputStream(resolved.inlineHtml.toByteArray(Charsets.UTF_8)),
                )
            }

            val allowWeb = isExternalWebAllowed()
            val isMainFrame = request?.isForMainFrame == true
            if (allowWeb && HtmlPreviewSandbox.isAllowedExternalSubresource(
                    scheme = uri?.scheme,
                    host = uri?.host,
                    isMainFrame = isMainFrame,
                )
            ) {
                return null
            }

            if (!allowWeb && !isMainFrame) {
                val scheme = uri?.scheme
                val host = uri?.host?.trim()?.lowercase().orEmpty()
                if ((scheme.equals("https", ignoreCase = true) || scheme.equals("http", ignoreCase = true)) &&
                    host.isNotEmpty() &&
                    host != HtmlPreviewSandbox.PREVIEW_HOST
                ) {
                    view?.post { onBlockedExternalHost(host) }
                }
            }

            return blockedHtmlResponse()
        }

        override fun onPageFinished(
            view: WebView?,
            url: String?,
        ) {
            if (url == HtmlPreviewSandbox.HOST_URL || url == HtmlPreviewSandbox.HOST_WEB_URL) {
                onHostLoaded(url)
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

    loadUrl(initialHostUrl)
}

private fun blockedHtmlResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "UTF-8",
    403,
    "Blocked",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0)),
)
