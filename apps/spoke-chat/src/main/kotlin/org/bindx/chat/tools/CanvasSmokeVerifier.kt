package org.bindx.chat.tools

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.bindx.runtime.common.ui.html.HtmlPreviewSandbox

internal sealed class CanvasSmokeAccess {
    data object RunOffline : CanvasSmokeAccess()
    data class RunWithWeb(val hosts: List<String>) : CanvasSmokeAccess()
    data class AskPermission(val hosts: List<String>) : CanvasSmokeAccess()
    data class SkipExternal(val hosts: List<String>) : CanvasSmokeAccess()
}

/**
 * Pure-Kotlin policy and formatting for headless canvas smoke verification (`SPOKE-28.2`).
 */
internal object CanvasSmokePolicy {
    const val PREF_ALLOW_WEB_PREVIEW = "allow_web_in_code_preview"
    private const val MAX_REPORTED_ERRORS = 4

    fun detectExternalHosts(html: String): List<String> =
        HtmlPreviewSandbox.detectExternalWebHosts(html)

    fun evaluate(
        html: String,
        autoAllowWeb: Boolean,
        trustedHosts: Set<String>,
        deniedHosts: Set<String>,
    ): CanvasSmokeAccess {
        val hosts = detectExternalHosts(html)
        if (hosts.isEmpty()) return CanvasSmokeAccess.RunOffline
        if (autoAllowWeb) return CanvasSmokeAccess.RunWithWeb(hosts)
        if (hosts.all { it in trustedHosts }) return CanvasSmokeAccess.RunWithWeb(hosts)
        if (hosts.any { it in deniedHosts }) return CanvasSmokeAccess.SkipExternal(hosts)
        val untrusted = hosts.filter { it !in trustedHosts }
        return CanvasSmokeAccess.AskPermission(untrusted)
    }

    fun formatSkippedExternal(hosts: List<String>): CanvasSmokeResult {
        val list = hosts.joinToString(", ")
        return CanvasSmokeResult(
            summary = "Check: skipped external host verification ($list) because external requests require user permission. External scripts may still run when the user allows web in Preview.",
            hasErrors = false,
            blockedHosts = hosts,
        )
    }

    fun formatRuntimeCheck(
        errors: List<String>,
        timedOut: Boolean = false,
        blockedHosts: List<String> = emptyList(),
    ): CanvasSmokeResult {
        val unique = errors
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (unique.isEmpty()) {
            val suffix = if (timedOut) " (verification timed out before settle)" else ""
            val hostNote = if (blockedHosts.isNotEmpty()) {
                " External hosts not loaded: ${blockedHosts.joinToString(", ")}."
            } else {
                ""
            }
            return CanvasSmokeResult(
                summary = "Check: OK (0 errors).$suffix$hostNote",
                hasErrors = false,
                blockedHosts = blockedHosts,
            )
        }
        val shown = unique.take(MAX_REPORTED_ERRORS).joinToString("; ")
        val more = if (unique.size > MAX_REPORTED_ERRORS) " (+${unique.size - MAX_REPORTED_ERRORS} more)" else ""
        val noun = if (unique.size == 1) "error" else "errors"
        return CanvasSmokeResult(
            summary = "Check FAILED (${unique.size} $noun): $shown$more",
            hasErrors = true,
            blockedHosts = blockedHosts,
        )
    }
}

/**
 * Bounded headless `WebView` smoke verifier built on [HtmlPreviewSandbox] (`SPOKE-28.2`).
 *
 * Runs strictly inside `sandbox="allow-scripts"` with fail-closed resource interception.
 * Never makes outbound network requests unless [allowExternalWeb] is true and the target host
 * is in [allowedHosts] (or [allowedHosts] is empty when auto-web is enabled).
 */
internal object AndroidCanvasSmokeRunner {
    private const val SETTLE_DELAY_OFFLINE_MS = 350L
    private const val SETTLE_DELAY_WEB_MS = 900L
    private const val TIMEOUT_OFFLINE_MS = 2_000L
    private const val TIMEOUT_WEB_MS = 4_000L

    @SuppressLint("SetJavaScriptEnabled")
    fun run(
        context: Context,
        html: String,
        allowExternalWeb: Boolean,
        allowedHosts: Set<String> = emptySet(),
    ): CanvasSmokeResult {
        val errors = Collections.synchronizedList(ArrayList<String>())
        val blocked = Collections.synchronizedSet(LinkedHashSet<String>())
        val done = CountDownLatch(1)
        val mainHandler = Handler(Looper.getMainLooper())
        val appContext = context.applicationContext
        var webViewRef: WebView? = null
        val settleDelay = if (allowExternalWeb) SETTLE_DELAY_WEB_MS else SETTLE_DELAY_OFFLINE_MS
        val timeoutMs = if (allowExternalWeb) TIMEOUT_WEB_MS else TIMEOUT_OFFLINE_MS

        mainHandler.post {
            try {
                val webView = WebView(appContext)
                webViewRef = webView
                webView.layout(0, 0, 720, 720)
                webView.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = false
                    databaseEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    setGeolocationEnabled(false)
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    blockNetworkLoads = !allowExternalWeb
                }
                webView.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                        val msg = consoleMessage?.message()?.trim().orEmpty()
                        if (msg.startsWith(HtmlPreviewSandbox.ERROR_PREFIX)) {
                            errors.add(msg.removePrefix(HtmlPreviewSandbox.ERROR_PREFIX).trim())
                        } else if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR && msg.isNotEmpty()) {
                            errors.add(msg)
                        }
                        return true
                    }
                }
                webView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val uri = request?.url
                        val local = HtmlPreviewSandbox.resolveLocalResource(
                            scheme = uri?.scheme,
                            host = uri?.host,
                            path = uri?.path,
                        )
                        if (local != null) {
                            return WebResourceResponse(
                                local.mimeType,
                                "UTF-8",
                                ByteArrayInputStream(local.inlineHtml.toByteArray(Charsets.UTF_8)),
                            )
                        }
                        val reqHost = uri?.host?.lowercase().orEmpty()
                        val hostPermitted = allowExternalWeb &&
                            HtmlPreviewSandbox.isAllowedExternalSubresource(
                                scheme = uri?.scheme,
                                host = uri?.host,
                                isMainFrame = request?.isForMainFrame == true,
                            ) &&
                            (allowedHosts.isEmpty() || reqHost in allowedHosts)
                        if (hostPermitted) {
                            return null
                        }
                        if (reqHost.isNotEmpty() && reqHost != HtmlPreviewSandbox.PREVIEW_HOST) {
                            blocked.add(reqHost)
                        }
                        return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        val doc = HtmlPreviewSandbox.buildPreviewDocument(html, allowExternalWeb = allowExternalWeb)
                        val call = "window.renderHtml(${HtmlPreviewSandbox.quoteJsString(doc)});"
                        view?.evaluateJavascript(call, null)
                        mainHandler.postDelayed({ done.countDown() }, settleDelay)
                    }
                }
                webView.loadUrl(HtmlPreviewSandbox.hostUrl(allowExternalWeb = allowExternalWeb))
            } catch (e: Throwable) {
                done.countDown()
            }
        }

        val completed = runCatching { done.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        mainHandler.post {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.loadUrl("about:blank")
                webViewRef?.destroy()
                webViewRef = null
            }
        }
        return CanvasSmokePolicy.formatRuntimeCheck(
            errors = errors.toList(),
            timedOut = !completed,
            blockedHosts = blocked.toList(),
        )
    }
}
