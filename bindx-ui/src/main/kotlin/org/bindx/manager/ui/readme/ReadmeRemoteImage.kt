package org.bindx.manager.ui.readme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
private const val MAX_EDGE_PX = 1600

/** Remote readme image. BitmapFactory cannot decode SVG, so a failed load falls back to the alt text. */
@Composable
fun ReadmeRemoteImage(alt: String, url: String) {
    var bitmap by remember(url) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(url) { mutableStateOf(false) }
    LaunchedEffect(url) {
        val loaded = withContext(Dispatchers.IO) { loadReadmeBitmap(url) }
        bitmap = loaded
        failed = loaded == null
    }
    val loaded = bitmap
    when {
        loaded != null -> {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = alt.ifBlank { "Readme image" },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                contentScale = ContentScale.FillWidth,
            )
        }

        failed -> {
            if (alt.isNotBlank() && alt != "image") {
                Text(text = alt, color = Color(0xFFAAAAAA), fontSize = 12.sp)
            }
        }

        else -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "Loading image\u2026", color = Color(0xFF888888), fontSize = 11.sp)
            }
        }
    }
}

internal fun loadReadmeBitmap(url: String): Bitmap? {
    if (!url.startsWith("http://") && !url.startsWith("https://")) return null
    val fetch = ReadmeHtml.imageFetchUrl(url)
    val path = fetch.substringBefore('?').substringBefore('#')
    if (path.endsWith(".svg", ignoreCase = true) ||
        path.endsWith(".html", ignoreCase = true) ||
        path.endsWith(".md", ignoreCase = true)
    ) {
        return null
    }
    val conn = URL(fetch).openConnection() as HttpURLConnection
    conn.requestMethod = "GET"
    conn.connectTimeout = 8000
    conn.readTimeout = 8000
    conn.instanceFollowRedirects = true
    conn.setRequestProperty("User-Agent", "BindX-Android/1.0")
    conn.setRequestProperty("Accept", "image/png,image/jpeg,image/webp,image/*,*/*;q=0.1")
    return try {
        if (conn.responseCode != 200) return null
        val type = conn.contentType.orEmpty()
        if (type.contains("svg", ignoreCase = true) || type.startsWith("text/", ignoreCase = true)) return null
        val bytes = conn.inputStream.use { readCapped(it) } ?: return null
        if (looksLikeMarkup(bytes)) return null
        decodeSampled(bytes)
    } catch (_: Exception) {
        null
    } finally {
        conn.disconnect()
    }
}

private fun readCapped(input: InputStream): ByteArray? {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
        if (total > MAX_IMAGE_BYTES) return null
        out.write(buf, 0, n)
    }
    return if (out.size() == 0) null else out.toByteArray()
}

private fun looksLikeMarkup(bytes: ByteArray): Boolean {
    val head = bytes.copyOfRange(0, minOf(bytes.size, 64)).toString(Charsets.UTF_8).trimStart()
    return head.startsWith("<")
}

private fun decodeSampled(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
    }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

private fun sampleSize(width: Int, height: Int): Int {
    var size = 1
    while (width / size > MAX_EDGE_PX || height / size > MAX_EDGE_PX) size *= 2
    return size
}
