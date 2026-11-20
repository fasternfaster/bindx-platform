package org.bindx.chat.ui.components.mermaid

/**
 * Result of resolving a virtual `https://mermaid.bindx.invalid/...` request to a strictly
 * local inline HTML shell or bundled asset under `assets/mermaid/`.
 */
data class LocalMermaidResource(
    val assetPath: String?,
    val inlineHtml: String?,
    val mimeType: String,
)

/**
 * Pure-Kotlin security boundary for the offline Mermaid WebView renderer (`SPOKE-02.13`).
 *
 * Enforces:
 * - Fail-closed URL/path resolution limited strictly to `https://mermaid.bindx.invalid`.
 * - Two-stage sandbox: outer host shell isolates an inner `<iframe sandbox="allow-scripts">`
 *   (no `allow-same-origin` → opaque `null` origin, no parent DOM, no cookies/storage).
 * - Strict CSP (`default-src 'none'`, `connect-src 'none'`) and Mermaid `securityLevel: 'strict'`.
 */
object MermaidSandbox {
    const val MERMAID_HOST = "mermaid.bindx.invalid"
    const val HOST_URL = "https://mermaid.bindx.invalid/host.html"
    const val FRAME_URL = "https://mermaid.bindx.invalid/frame.html"
    const val JS_BRIDGE_NAME = "BindXMermaidBridge"

    private val safeSegmentRegex = Regex("^[A-Za-z0-9._-]+$")

    fun resolveLocalAssetPath(
        scheme: String?,
        host: String?,
        path: String?,
    ): LocalMermaidResource? {
        if (!scheme.equals("https", ignoreCase = true) ||
            !host.equals(MERMAID_HOST, ignoreCase = true) ||
            path.isNullOrBlank()
        ) {
            return null
        }
        return when {
            path == "/host.html" -> LocalMermaidResource(
                assetPath = null,
                inlineHtml = buildHostHtml(),
                mimeType = "text/html",
            )

            path == "/frame.html" -> LocalMermaidResource(
                assetPath = null,
                inlineHtml = buildFrameHtml(),
                mimeType = "text/html",
            )

            path.startsWith("/mermaid/") -> {
                val relative = path.removePrefix("/mermaid/")
                if (!isSafeRelativeAssetPath(relative)) return null
                LocalMermaidResource(
                    assetPath = "mermaid/$relative",
                    inlineHtml = null,
                    mimeType = mimeTypeFor(relative),
                )
            }

            else -> null
        }
    }

    private fun isSafeRelativeAssetPath(relative: String): Boolean {
        if (relative.isBlank() ||
            relative.contains("..") ||
            relative.contains('\\') ||
            relative.contains('%') ||
            relative.any { it.isISOControl() }
        ) {
            return false
        }
        val segments = relative.split('/')
        return segments.all { seg ->
            seg.isNotEmpty() && seg != "." && seg != ".." && safeSegmentRegex.matches(seg)
        }
    }

    private fun mimeTypeFor(path: String): String = when {
        path.endsWith(".js", ignoreCase = true) || path.endsWith(".mjs", ignoreCase = true) ->
            "application/javascript"

        path.endsWith(".css", ignoreCase = true) -> "text/css"

        path.endsWith(".svg", ignoreCase = true) -> "image/svg+xml"

        path.endsWith(".json", ignoreCase = true) -> "application/json"

        path.endsWith(".txt", ignoreCase = true) -> "text/plain"

        else -> "application/octet-stream"
    }

    fun buildHostHtml(): String = """
        <!doctype html>
        <html>
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no">
          <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; frame-src https://mermaid.bindx.invalid; connect-src 'none';">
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
          <iframe id="sandbox" sandbox="allow-scripts" src="$FRAME_URL"></iframe>
          <script>
            (function () {
              var frame = document.getElementById('sandbox');
              var frameReady = false;
              var pendingSource = null;
              var pendingViewport = null;

              function postToFrame(payload) {
                if (frame && frame.contentWindow) {
                  frame.contentWindow.postMessage(payload, '*');
                }
              }

              window.renderMermaid = function (source) {
                if (!frameReady) {
                  pendingSource = source;
                  return;
                }
                postToFrame({ type: 'render', source: source });
              };

              window.setViewport = function (scale, tx, ty) {
                var payload = { type: 'viewport', scale: scale, tx: tx, ty: ty };
                if (!frameReady) {
                  pendingViewport = payload;
                  return;
                }
                postToFrame(payload);
              };

              window.addEventListener('message', function (ev) {
                if (!frame || ev.source !== frame.contentWindow) return;
                var data = ev.data;
                if (!data || typeof data !== 'object') return;
                if (data.type === 'ready') {
                  frameReady = true;
                  if (pendingSource !== null) {
                    var src = pendingSource;
                    pendingSource = null;
                    postToFrame({ type: 'render', source: src });
                  }
                  if (pendingViewport !== null) {
                    var vp = pendingViewport;
                    pendingViewport = null;
                    postToFrame(vp);
                  }
                } else if (data.type === 'ok') {
                  if (window.$JS_BRIDGE_NAME && window.$JS_BRIDGE_NAME.onRendered) {
                    window.$JS_BRIDGE_NAME.onRendered(Number(data.width) || 0, Number(data.height) || 0);
                  }
                } else if (data.type === 'error') {
                  if (window.$JS_BRIDGE_NAME && window.$JS_BRIDGE_NAME.onError) {
                    window.$JS_BRIDGE_NAME.onError(String(data.message || 'Unknown Mermaid error'));
                  }
                }
              });
            })();
          </script>
        </body>
        </html>
    """.trimIndent()

    fun buildFrameHtml(): String = """
        <!doctype html>
        <html>
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no">
          <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline' https://mermaid.bindx.invalid; style-src 'unsafe-inline'; img-src data:; font-src data:; connect-src 'none';">
          <style>
            html, body {
              margin: 0;
              padding: 0;
              width: 100%;
              height: 100%;
              overflow: hidden;
              background: #121417;
              color: #ECEFF1;
              font-family: sans-serif;
            }
            body {
              display: flex;
              align-items: center;
              justify-content: center;
            }
            #stage {
              position: fixed;
              left: 0;
              top: 0;
              right: 0;
              bottom: 0;
              padding: 8px;
              box-sizing: border-box;
              display: flex;
              align-items: center;
              justify-content: center;
              transform-origin: center center;
            }
            #stage svg * { filter: none !important; }
            #stage svg foreignObject { overflow: visible; }
            #stage svg .nodeLabel, #stage svg .edgeLabel { white-space: normal; text-align: center; }
            #stage svg {
              max-width: 100%;
              max-height: 100%;
              display: block;
            }
          </style>
        </head>
        <body>
          <div id="stage"></div>
          <script src="https://$MERMAID_HOST/mermaid/mermaid.min.js"></script>
          <script>
            (function () {
              var stage = document.getElementById('stage');
              var seq = 0;
              var activeSeq = 0;

              function postToParent(payload) {
                window.parent.postMessage(payload, 'https://$MERMAID_HOST');
              }

              function measureSvg(svg) {
                if (!svg) return { width: 0, height: 0 };
                var vb = svg.viewBox && svg.viewBox.baseVal;
                if (vb && vb.width > 0 && vb.height > 0) {
                  return { width: vb.width, height: vb.height };
                }
                var rect = svg.getBoundingClientRect();
                return { width: rect.width || 0, height: rect.height || 0 };
              }

              function angleGanttAxisLabels(svg) {
                var ticks = svg.querySelectorAll('g.grid g.tick text');
                if (ticks.length < 2) return;
                var boxes = [];
                for (var i = 0; i < ticks.length; i++) boxes.push(ticks[i].getBoundingClientRect());
                var overlap = false;
                for (var j = 1; j < boxes.length; j++) {
                  if (boxes[j].left < boxes[j - 1].right + 2) { overlap = true; break; }
                }
                if (!overlap) return;
                for (var k = 0; k < ticks.length; k++) {
                  ticks[k].setAttribute('transform', 'rotate(-45)');
                  ticks[k].setAttribute('text-anchor', 'end');
                  ticks[k].style.textAnchor = 'end';
                }
                var vb = svg.viewBox && svg.viewBox.baseVal;
                if (vb && vb.height > 0) {
                  svg.setAttribute('viewBox', vb.x + ' ' + vb.y + ' ' + vb.width + ' ' + (vb.height + 40));
                }
              }

              function cleanupOrphanedRenderNodes(id) {
                var stale = document.getElementById('d' + id);
                if (stale && stale.parentNode) {
                  stale.parentNode.removeChild(stale);
                }
              }

              if (typeof mermaid === 'undefined') {
                postToParent({ type: 'error', message: 'Mermaid runtime unavailable' });
                return;
              }

              mermaid.initialize({
                startOnLoad: false,
                securityLevel: 'strict',
                theme: 'dark',
                look: 'classic',
                fontFamily: 'sans-serif',
                themeVariables: { fontFamily: 'sans-serif', useGradient: false, dropShadow: 'none', taskBkgColor: '#3F7FD9', taskBorderColor: '#8CB8F5', activeTaskBkgColor: '#26A69A', activeTaskBorderColor: '#80CBC4', doneTaskBkgColor: '#78909C', doneTaskBorderColor: '#CFD8DC', critBkgColor: '#E5534B', critBorderColor: '#FFAB91', taskTextColor: '#FFFFFF', taskTextLightColor: '#FFFFFF', taskTextDarkColor: '#FFFFFF', taskTextOutsideColor: '#ECEFF1', taskTextClickableColor: '#ECEFF1', sectionBkgColor: '#1E2329', altSectionBkgColor: '#161A1F', gridColor: '#4A5560' },
                flowchart: { htmlLabels: true, wrappingWidth: 160, padding: 12 },
                gantt: { useMaxWidth: true, leftPadding: 90, rightPadding: 40, fontSize: 11, sectionFontSize: 12, barHeight: 22, barGap: 6, topPadding: 40 },
                suppressErrorRendering: true
              });

              window.addEventListener('message', async function (ev) {
                if (ev.source !== window.parent) return;
                var data = ev.data;
                if (!data || typeof data !== 'object') return;
                if (data.type === 'viewport') {
                  var scale = Number(data.scale) || 1;
                  var tx = Number(data.tx) || 0;
                  var ty = Number(data.ty) || 0;
                  stage.style.transform = 'translate(' + tx + 'px, ' + ty + 'px) scale(' + scale + ')';
                  return;
                }
                if (data.type === 'render') {
                  var renderSeq = ++activeSeq;
                  var id = 'm_' + (++seq);
                  var source = typeof data.source === 'string' ? data.source : '';
                  try {
                    if (!source.trim()) {
                      throw new Error('Empty Mermaid diagram');
                    }
                    await mermaid.parse(source);
                    var result = await mermaid.render(id, source);
                    if (renderSeq !== activeSeq) {
                      cleanupOrphanedRenderNodes(id);
                      return;
                    }
                    stage.innerHTML = result && result.svg ? result.svg : '';
                    var svg = stage.querySelector('svg');
                    if (svg) {
                      angleGanttAxisLabels(svg);
                      svg.style.maxWidth = '100%';
                      svg.style.maxHeight = '100%';
                      svg.style.width = '100%';
                      svg.style.height = '100%';
                    }
                    var dims = measureSvg(svg);
                    postToParent({ type: 'ok', width: dims.width, height: dims.height });
                  } catch (err) {
                    if (renderSeq !== activeSeq) return;
                    cleanupOrphanedRenderNodes(id);
                    stage.innerHTML = '';
                    postToParent({
                      type: 'error',
                      message: String(err && err.message ? err.message : err)
                    });
                  }
                }
              });

              postToParent({ type: 'ready' });
            })();
          </script>
        </body>
        </html>
    """.trimIndent()
}
