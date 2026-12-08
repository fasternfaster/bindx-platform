package org.bindx.chat.tools

import java.net.URI

internal data class WebChallengePrompt(
    val url: String,
    val reason: String,
    val host: String,
) {
    companion object {
        fun forUrl(url: String, reason: String): WebChallengePrompt {
            val host = runCatching { URI(url).host.orEmpty().removePrefix("www.") }
                .getOrDefault("")
            return WebChallengePrompt(
                url = url,
                reason = reason,
                host = host,
            )
        }
    }
}

internal sealed class WebChallengeResult {
    data class Completed(val finalUrl: String, val html: String) : WebChallengeResult()
    data object Cancelled : WebChallengeResult()
}
