package org.bindx.chat.ui.components

import org.bindx.chat.ui.theme.LocalSpokeColors

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.bindx.chat.tools.WebAddress
import org.bindx.chat.tools.WebChallengePrompt
import org.json.JSONArray

@Composable
internal fun WebChallengeCard(
    prompt: WebChallengePrompt,
    onTakeOver: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spoke = LocalSpokeColors.current
    Surface(
        color = spoke.surfaceCardElevated,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, spoke.borderStrong),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Human verification required",
                color = spoke.accentAmber,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (prompt.host.isNotBlank()) {
                Text(
                    text = prompt.host,
                    color = spoke.accentBlue,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = prompt.reason,
                color = spoke.textPrimary,
                fontSize = 12.sp,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onSkip,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "Skip",
                        color = spoke.textSecondary,
                        fontSize = 12.sp,
                    )
                }
                Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                Button(
                    onClick = onTakeOver,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = spoke.accentBlueContainer,
                        contentColor = spoke.accentBlue,
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(
                        text = "Take over",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun WebChallengeTakeoverDialog(
    prompt: WebChallengePrompt,
    onComplete: (finalUrl: String, html: String) -> Unit,
    onCancel: () -> Unit,
) {
    val spoke = LocalSpokeColors.current
    var currentUrl by remember(prompt.url) { mutableStateOf(prompt.url) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { wv ->
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.removeAllViews()
                wv.destroy()
            }
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(spoke.surfaceSheet)
                .systemBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(spoke.surfaceCard)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = prompt.host.ifBlank { "Verification" },
                        color = spoke.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = currentUrl,
                        color = spoke.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onClick = onCancel) {
                    Text("Cancel", color = spoke.textSecondary, fontSize = 12.sp)
                }
                Button(
                    onClick = {
                        val wv = webViewRef
                        if (wv == null) {
                            onCancel()
                            return@Button
                        }
                        runCatching { CookieManager.getInstance().flush() }
                        val finalUrl = wv.url?.takeIf { it.isNotBlank() } ?: currentUrl
                        wv.evaluateJavascript(
                            "(function(){return document.documentElement?document.documentElement.outerHTML:'';})();",
                        ) { raw ->
                            val html = decodeJsOuterHtml(raw)
                            onComplete(finalUrl, html)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = spoke.accentBlueContainer,
                        contentColor = spoke.accentBlue,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(
                        text = "Done — Resume",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.loadsImagesAutomatically = true
                        settings.blockNetworkImage = false
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.setSupportMultipleWindows(false)
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.userAgentString = settings.userAgentString.replace("; wv", "")
                        val wv = this
                        runCatching {
                            CookieManager.getInstance().apply {
                                setAcceptCookie(true)
                                setAcceptThirdPartyCookies(wv, true)
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val target = request?.url?.toString().orEmpty()
                                if (request?.isForMainFrame == true && WebAddress.refusal(target) != null) {
                                    return true
                                }
                                return false
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (!url.isNullOrBlank()) currentUrl = url
                            }
                        }
                        loadUrl(prompt.url)
                        webViewRef = this
                    }
                },
            )
        }
    }
}

private fun decodeJsOuterHtml(raw: String?): String {
    if (raw == null || raw == "null") return ""
    return runCatching { JSONArray("[$raw]").optString(0, "") }.getOrDefault("")
}
