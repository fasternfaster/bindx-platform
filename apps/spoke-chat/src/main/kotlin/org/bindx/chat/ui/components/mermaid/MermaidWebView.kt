package org.bindx.chat.ui.components.mermaid

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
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
import java.io.IOException
import org.json.JSONObject

/**
 * Sandboxed offline `WebView` that renders Mermaid diagrams via local bundled assets only.
 *
 * Never enables `blockNetworkLoads = true` (which blocks `https://mermaid.bindx.invalid/...`
 * before `shouldInterceptRequest` can run). Instead, `shouldInterceptRequest` is fail-closed
 * via [MermaidSandbox.resolveLocalAssetPath], navigation is blocked, and storage/cookies/files
 * are disabled.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MermaidWebView(
    source: String,
    viewport: MermaidViewportState,
    onRendered: (width: Float, height: Float) -> Unit,
    onError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val latestOnRendered by rememberUpdatedState(onRendered)
    val latestOnError by rememberUpdatedState(onError)
    val latestSource by rememberUpdatedState(source)
    val latestViewport by rememberUpdatedState(viewport)
    var hostLoaded by remember { mutableStateOf(false) }

    val webView = remember(context) {
        createSandboxedMermaidWebView(
            context = context,
            onHostLoaded = {
                hostLoaded = true
            },
            onRendered = { width, height ->
                mainHandler.post { latestOnRendered(width, height) }
            },
            onError = { message ->
                mainHandler.post { latestOnError(message) }
            },
        )
    }

    LaunchedEffect(source, hostLoaded) {
        if (!hostLoaded) return@LaunchedEffect
        webView.evaluateJavascript("window.renderMermaid(${JSONObject.quote(latestSource)})", null)
    }

    LaunchedEffect(viewport, hostLoaded) {
        if (!hostLoaded) return@LaunchedEffect
        val vp = latestViewport
        webView.evaluateJavascript("window.setViewport(${vp.scale}, ${vp.offsetX}, ${vp.offsetY})", null)
    }

    DisposableEffect(webView) {
        onDispose {
            webView.removeJavascriptInterface(MermaidSandbox.JS_BRIDGE_NAME)
            webView.stopLoading()
            webView.loadUrl("about:blank")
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
private fun createSandboxedMermaidWebView(
    context: Context,
    onHostLoaded: () -> Unit,
    onRendered: (Float, Float) -> Unit,
    onError: (String) -> Unit,
): WebView = WebView(context).apply {
    setBackgroundColor(Color(0xFF14181D).toArgb())
    isHorizontalScrollBarEnabled = false
    isVerticalScrollBarEnabled = false
    isClickable = false
    isFocusable = false
    isFocusableInTouchMode = false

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
        setSupportZoom(false)
        builtInZoomControls = false
        displayZoomControls = false
        @Suppress("DEPRECATION")
        setGeolocationEnabled(false)
    }

    webChromeClient = object : WebChromeClient() {
        override fun onGeolocationPermissionsShowPrompt(
            origin: String?,
            callback: android.webkit.GeolocationPermissions.Callback?,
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
            val resolved = MermaidSandbox.resolveLocalAssetPath(
                scheme = uri?.scheme,
                host = uri?.host,
                path = uri?.path,
            ) ?: return blockedResponse()

            val inline = resolved.inlineHtml
            if (inline != null) {
                return WebResourceResponse(
                    resolved.mimeType,
                    "UTF-8",
                    200,
                    "OK",
                    emptyMap(),
                    ByteArrayInputStream(inline.toByteArray(Charsets.UTF_8)),
                )
            }

            val assetPath = resolved.assetPath ?: return notFoundResponse()
            return try {
                val stream = context.assets.open(assetPath)
                WebResourceResponse(resolved.mimeType, "UTF-8", 200, "OK", emptyMap(), stream)
            } catch (_: IOException) {
                notFoundResponse()
            }
        }

        override fun onPageFinished(
            view: WebView?,
            url: String?,
        ) {
            if (url == MermaidSandbox.HOST_URL) {
                onHostLoaded()
            }
        }
    }

    addJavascriptInterface(
        MermaidJsBridge(renderedCallback = onRendered, errorCallback = onError),
        MermaidSandbox.JS_BRIDGE_NAME,
    )
    loadUrl(MermaidSandbox.HOST_URL)
}

private fun blockedResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "UTF-8",
    403,
    "Blocked",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0)),
)

private fun notFoundResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "UTF-8",
    404,
    "Not Found",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0)),
)

private class MermaidJsBridge(
    private val renderedCallback: (Float, Float) -> Unit,
    private val errorCallback: (String) -> Unit,
) {
    @JavascriptInterface
    fun onRendered(
        width: Double,
        height: Double,
    ) {
        renderedCallback(width.toFloat(), height.toFloat())
    }

    @JavascriptInterface
    fun onError(message: String) {
        errorCallback(message)
    }
}
