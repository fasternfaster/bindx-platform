package org.bindx.runtime.common

import java.net.URLDecoder

object UriUtils {
    fun decodeUri(raw: String): String = try {
        URLDecoder.decode(raw, "UTF-8")
    } catch (_: Exception) {
        raw
    }
}
