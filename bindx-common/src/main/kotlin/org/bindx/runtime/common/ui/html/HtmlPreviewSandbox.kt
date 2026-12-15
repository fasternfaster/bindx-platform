package org.bindx.runtime.common.ui.html

/**
 * Result of resolving a virtual `https://html-preview.bindx.invalid/...` request to a strictly
 * local inline HTML shell.
 */
data class LocalHtmlPreviewResource(
    val inlineHtml: String,
    val mimeType: String,
)

/**
 * Pure-Kotlin security boundary for the offline HTML & Canvas WebView preview (`SPOKE-02.10`).
 *
 * Enforces:
 * - Fail-closed URL/path resolution limited strictly to `https://html-preview.bindx.invalid/host.html`.
 * - Two-stage sandbox: outer host shell isolates an inner `<iframe sandbox="allow-scripts">`
 *   (no `allow-same-origin` -> opaque `null` origin, no parent DOM, no cookies/storage).
 * - Strict CSP blocking network connections (`connect-src 'none'`).
 */
object HtmlPreviewSandbox {
    const val PREVIEW_HOST = "html-preview.bindx.invalid"
    const val HOST_URL = "https://html-preview.bindx.invalid/host.html"
    const val HOST_WEB_URL = "https://html-preview.bindx.invalid/host-web.html"
    const val PREVIEW_CSP =
        "default-src 'none'; script-src 'unsafe-inline' 'unsafe-eval'; style-src 'unsafe-inline'; " +
            "img-src data: blob:; font-src data:; media-src data: blob:; connect-src 'none';"
    const val PREVIEW_CSP_WEB =
        "default-src 'none'; script-src 'unsafe-inline' 'unsafe-eval' https: blob:; " +
            "style-src 'unsafe-inline' https:; img-src https: data: blob:; " +
            "font-src https: data:; media-src https: data: blob:; " +
            "connect-src https: data: blob:; worker-src blob:;"

    fun hostUrl(allowExternalWeb: Boolean): String = if (allowExternalWeb) HOST_WEB_URL else HOST_URL

    private val fullDocDetectRegex = Regex("""(?is)<\s*(!doctype\s+html|html)\b""")
    private val headOpenTagRegex = Regex("""(?is)<head\b[^>]*>""")
    private val htmlOpenTagRegex = Regex("""(?is)<html\b[^>]*>""")
    private val externalUrlRegex = Regex(
        """(?i)(?:https?:)?//([a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+)(?::\d+)?(?:/[^\s"'`<>)]*)?""",
    )
    private val ignoredExternalHosts = setOf(
        PREVIEW_HOST,
        "www.w3.org",
        "w3.org",
        "localhost",
        "127.0.0.1",
    )

    fun isAllowedExternalSubresource(
        scheme: String?,
        host: String?,
        isMainFrame: Boolean,
    ): Boolean {
        if (isMainFrame) return false
        if (!scheme.equals("https", ignoreCase = true)) return false
        val normalizedHost = host?.trim()?.lowercase().orEmpty()
        if (normalizedHost.isEmpty() || normalizedHost == PREVIEW_HOST) return false
        return true
    }

    /**
     * Extracts unique external web hostnames referenced by [rawHtml] (e.g. CDN scripts,
     * ES module imports, stylesheets, or fetch URLs), ignoring XML namespace hosts such as
     * `www.w3.org` and loopback/virtual preview hosts.
     */
    fun detectExternalWebHosts(rawHtml: String): List<String> {
        if (rawHtml.isBlank()) return emptyList()
        val hosts = LinkedHashSet<String>()
        for (match in externalUrlRegex.findAll(rawHtml)) {
            val host = match.groupValues[1].lowercase()
            if (host !in ignoredExternalHosts) {
                hosts.add(host)
            }
        }
        return hosts.toList()
    }

    fun resolveLocalResource(
        scheme: String?,
        host: String?,
        path: String?,
    ): LocalHtmlPreviewResource? {
        if (!scheme.equals("https", ignoreCase = true) ||
            !host.equals(PREVIEW_HOST, ignoreCase = true)
        ) {
            return null
        }
        return when (path) {
            "/host.html" -> LocalHtmlPreviewResource(
                inlineHtml = buildHostHtml(allowExternalWeb = false),
                mimeType = "text/html",
            )
            "/host-web.html" -> LocalHtmlPreviewResource(
                inlineHtml = buildHostHtml(allowExternalWeb = true),
                mimeType = "text/html",
            )
            else -> null
        }
    }

    fun buildHostHtml(allowExternalWeb: Boolean = false): String {
        val hostCsp = if (allowExternalWeb) {
            "$PREVIEW_CSP_WEB frame-src 'self' about:;"
        } else {
            "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; frame-src 'self' about:; connect-src 'none';"
        }
        return """
        <!doctype html>
        <html>
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width,initial-scale=1.0">
          <meta http-equiv="Content-Security-Policy" content="$hostCsp">
          <style>
            html, body {
              margin: 0;
              padding: 0;
              width: 100%;
              height: 100%;
              overflow: hidden;
              background: #121417;
            }
            #sandbox {
              position: fixed;
              left: 0;
              top: 0;
              right: 0;
              bottom: 0;
              border: 0;
              width: 100%;
              height: 100%;
              display: block;
              background: #121417;
            }
          </style>
        </head>
        <body>
          <iframe id="sandbox" sandbox="allow-scripts"></iframe>
          <script>
            (function () {
              window.renderHtml = function (doc) {
                var current = document.getElementById('sandbox');
                if (!current || !current.parentNode) return;
                var next = document.createElement('iframe');
                next.id = 'sandbox';
                next.setAttribute('sandbox', 'allow-scripts');
                next.srcdoc = String(doc || '');
                current.parentNode.replaceChild(next, current);
              };
            })();
          </script>
        </body>
        </html>
    """.trimIndent()
    }

    const val ERROR_PREFIX = "[BINDX_ERR] "

    private const val ERROR_REPORTER_SNIPPET = """<script>(function(){var origError=console.error;function report(msg){try{if(origError)origError.call(console,'$ERROR_PREFIX'+String(msg));}catch(_){}}window.addEventListener('error',function(e){if(e&&e.message){var loc=(e.filename?e.filename:'inline')+(e.lineno?':'+e.lineno+(e.colno?':'+e.colno:''):'');report('Error: '+e.message+' ('+loc+')');}else if(e&&e.target&&(e.target.src||e.target.href)){report('Resource failed to load: '+(e.target.src||e.target.href));}},true);window.addEventListener('unhandledrejection',function(e){var r=e&&e.reason;report('Promise Rejection: '+(r&&r.message?r.message:r));});console.error=function(){try{var parts=[];for(var i=0;i<arguments.length;i++){var a=arguments[i];parts.push(typeof a==='object'&&a!==null?(a.message||String(a)):String(a));}var joined=parts.join(' ');if(joined.indexOf('$ERROR_PREFIX')!==0)report('console.error: '+joined);}catch(_){}if(origError)origError.apply(console,arguments);};})();</script>"""

    fun buildPreviewDocument(
        rawHtml: String,
        allowExternalWeb: Boolean = false,
    ): String {
        val csp = if (allowExternalWeb) PREVIEW_CSP_WEB else PREVIEW_CSP
        val cspMeta = """<meta http-equiv="Content-Security-Policy" content="$csp">"""
        val viewportMeta = """<meta name="viewport" content="width=device-width,initial-scale=1.0">"""
        if (!fullDocDetectRegex.containsMatchIn(rawHtml)) {
            return """
                <!doctype html>
                <html>
                <head>
                  <meta charset="utf-8">
                  $viewportMeta
                  $cspMeta
                  $ERROR_REPORTER_SNIPPET
                  <style>html,body{margin:0;padding:8px;box-sizing:border-box;background:#121417;color:#ECEFF1;font-family:sans-serif;}canvas{max-width:100%;display:block;}svg{max-width:100%;height:auto;display:block;}</style>
                </head>
                <body>$rawHtml</body>
                </html>
            """.trimIndent()
        }

        val headMatch = headOpenTagRegex.find(rawHtml)
        if (headMatch != null) {
            val insertAt = headMatch.range.last + 1
            return buildString(rawHtml.length + cspMeta.length + viewportMeta.length + ERROR_REPORTER_SNIPPET.length + 24) {
                append(rawHtml, 0, insertAt)
                append('\n').append(cspMeta)
                if (!rawHtml.contains("name=\"viewport\"", ignoreCase = true) &&
                    !rawHtml.contains("name='viewport'", ignoreCase = true)
                ) {
                    append('\n').append(viewportMeta)
                }
                append('\n').append(ERROR_REPORTER_SNIPPET)
                append(rawHtml, insertAt, rawHtml.length)
            }
        }

        val htmlMatch = htmlOpenTagRegex.find(rawHtml)
        if (htmlMatch != null) {
            val insertAt = htmlMatch.range.last + 1
            return buildString(rawHtml.length + cspMeta.length + viewportMeta.length + ERROR_REPORTER_SNIPPET.length + 40) {
                append(rawHtml, 0, insertAt)
                append("\n<head>\n").append(viewportMeta).append('\n').append(cspMeta).append('\n').append(ERROR_REPORTER_SNIPPET).append("\n</head>")
                append(rawHtml, insertAt, rawHtml.length)
            }
        }

        return "<head>\n$viewportMeta\n$cspMeta\n$ERROR_REPORTER_SNIPPET\n</head>\n$rawHtml"
    }

    fun quoteJsString(value: String): String = buildString(value.length + 8) {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")

                '"' -> append("\\\"")

                '\n' -> append("\\n")

                '\r' -> append("\\r")

                '\t' -> append("\\t")

                '<' -> append("\\u003c")

                '>' -> append("\\u003e")

                '\u2028' -> append("\\u2028")

                '\u2029' -> append("\\u2029")

                else -> {
                    if (ch.code < 0x20) {
                        append("\\u")
                        append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        append(ch)
                    }
                }
            }
        }
        append('"')
    }
}
