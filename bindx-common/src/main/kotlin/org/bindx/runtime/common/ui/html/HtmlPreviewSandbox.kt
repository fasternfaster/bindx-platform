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
    const val PREVIEW_CSP =
        "default-src 'none'; script-src 'unsafe-inline' 'unsafe-eval'; style-src 'unsafe-inline'; " +
            "img-src data: blob:; font-src data:; media-src data: blob:; connect-src 'none';"

    private val fullDocDetectRegex = Regex("""(?is)<\s*(!doctype\s+html|html)\b""")
    private val headOpenTagRegex = Regex("""(?is)<head\b[^>]*>""")
    private val htmlOpenTagRegex = Regex("""(?is)<html\b[^>]*>""")

    fun resolveLocalResource(
        scheme: String?,
        host: String?,
        path: String?,
    ): LocalHtmlPreviewResource? {
        if (!scheme.equals("https", ignoreCase = true) ||
            !host.equals(PREVIEW_HOST, ignoreCase = true) ||
            path != "/host.html"
        ) {
            return null
        }
        return LocalHtmlPreviewResource(
            inlineHtml = buildHostHtml(),
            mimeType = "text/html",
        )
    }

    fun buildHostHtml(): String = """
        <!doctype html>
        <html>
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width,initial-scale=1.0">
          <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; frame-src 'self' about:; connect-src 'none';">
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

    fun buildPreviewDocument(rawHtml: String): String {
        val cspMeta = """<meta http-equiv="Content-Security-Policy" content="$PREVIEW_CSP">"""
        val viewportMeta = """<meta name="viewport" content="width=device-width,initial-scale=1.0">"""
        if (!fullDocDetectRegex.containsMatchIn(rawHtml)) {
            return """
                <!doctype html>
                <html>
                <head>
                  <meta charset="utf-8">
                  $viewportMeta
                  $cspMeta
                  <style>html,body{margin:0;padding:8px;box-sizing:border-box;background:#121417;color:#ECEFF1;font-family:sans-serif;}canvas{max-width:100%;display:block;}svg{max-width:100%;height:auto;display:block;}</style>
                </head>
                <body>$rawHtml</body>
                </html>
            """.trimIndent()
        }

        val headMatch = headOpenTagRegex.find(rawHtml)
        if (headMatch != null) {
            val insertAt = headMatch.range.last + 1
            return buildString(rawHtml.length + cspMeta.length + viewportMeta.length + 16) {
                append(rawHtml, 0, insertAt)
                append('\n').append(cspMeta)
                if (!rawHtml.contains("name=\"viewport\"", ignoreCase = true) &&
                    !rawHtml.contains("name='viewport'", ignoreCase = true)
                ) {
                    append('\n').append(viewportMeta)
                }
                append(rawHtml, insertAt, rawHtml.length)
            }
        }

        val htmlMatch = htmlOpenTagRegex.find(rawHtml)
        if (htmlMatch != null) {
            val insertAt = htmlMatch.range.last + 1
            return buildString(rawHtml.length + cspMeta.length + viewportMeta.length + 32) {
                append(rawHtml, 0, insertAt)
                append("\n<head>\n").append(viewportMeta).append('\n').append(cspMeta).append("\n</head>")
                append(rawHtml, insertAt, rawHtml.length)
            }
        }

        return "<head>\n$viewportMeta\n$cspMeta\n</head>\n$rawHtml"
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
