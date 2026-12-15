package org.bindx.runtime.common.ui.html

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

/**
 * Serves generated HTML over an ephemeral `127.0.0.1` loopback HTTP server and opens it in the
 * device browser (`SPOKE-02.10`) so users can run external-CDN demos without saving files.
 */
object HtmlPreviewBrowserLauncher {
    private const val SERVER_LIFETIME_MS = 60_000L
    private const val MAX_REQUESTS = 12
    private const val ACCEPT_TIMEOUT_MS = 5_000

    fun openInBrowser(
        context: Context,
        rawHtml: String,
    ) {
        val htmlBytes = wrapIfFragment(rawHtml).toByteArray(Charsets.UTF_8)
        val server = runCatching {
            ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        }.getOrElse {
            Toast.makeText(context, "Could not start local preview server", Toast.LENGTH_SHORT).show()
            return
        }

        val port = server.localPort
        val url = "http://127.0.0.1:$port/preview.html"

        thread(name = "bindx-html-preview-$port", isDaemon = true) {
            serveLoop(server, htmlBytes)
        }

        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        runCatching {
            context.startActivity(intent)
        }.onFailure {
            runCatching { server.close() }
            Toast.makeText(context, "No browser app available", Toast.LENGTH_SHORT).show()
        }
    }

    private fun wrapIfFragment(rawHtml: String): String {
        val trimmed = rawHtml.trimStart()
        val isFullDoc = trimmed.startsWith("<!doctype", ignoreCase = true) ||
            trimmed.startsWith("<html", ignoreCase = true)
        if (isFullDoc) return rawHtml
        return """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1.0">
            </head>
            <body>$rawHtml</body>
            </html>
        """.trimIndent()
    }

    private fun serveLoop(
        server: ServerSocket,
        htmlBytes: ByteArray,
    ) {
        val deadline = System.currentTimeMillis() + SERVER_LIFETIME_MS
        var served = 0
        try {
            server.soTimeout = ACCEPT_TIMEOUT_MS
            while (served < MAX_REQUESTS && System.currentTimeMillis() < deadline) {
                val socket = try {
                    server.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                }
                served++
                socket.use { client ->
                    client.soTimeout = 3_000
                    val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
                    val requestLine = reader.readLine().orEmpty()
                    while (true) {
                        val header = reader.readLine()
                        if (header.isNullOrEmpty()) break
                    }

                    val path = requestLine.split(' ').getOrNull(1).orEmpty()
                    val out = client.getOutputStream()
                    if (path.startsWith("/favicon")) {
                        val headers = "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n"
                        out.write(headers.toByteArray(Charsets.ISO_8859_1))
                    } else {
                        val headers = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            append("Content-Type: text/html; charset=utf-8\r\n")
                            append("Content-Length: ").append(htmlBytes.size).append("\r\n")
                            append("Cache-Control: no-store\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(headers.toByteArray(Charsets.ISO_8859_1))
                        out.write(htmlBytes)
                    }
                    out.flush()
                }
            }
        } catch (_: Exception) {
            // Ephemeral preview server closes silently once expired or interrupted.
        } finally {
            runCatching { server.close() }
        }
    }
}
