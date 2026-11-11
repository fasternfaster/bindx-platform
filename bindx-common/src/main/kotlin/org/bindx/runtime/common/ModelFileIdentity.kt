package org.bindx.runtime.common

import java.io.InputStream
import java.security.MessageDigest

/**
 * A weight file's identity is the SHA-256 Hugging Face publishes as the LFS oid.
 * Names and catalog ids are labels. Two files match only when their digests are equal.
 */
object ModelFileIdentity {
    private val HEX = Regex("^[0-9a-f]{64}$")
    private val WEIGHT_SUFFIXES = arrayOf(
        ".gguf",
        ".litertlm",
        ".tflite",
        ".onnx",
        ".safetensors",
        ".bin",
        ".task",
    )

    /** Lowercase 64-hex digest, or null when [raw] is not one. Accepts a `sha256:` prefix and quotes. */
    fun normalizeSha256(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val hex = raw.trim().trim('"').lowercase().removePrefix("sha256:")
        return hex.takeIf { HEX.matches(it) }
    }

    fun normalizeAll(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split(',', ' ', '\n').mapNotNull { normalizeSha256(it) }.toSet()
    }

    fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1024 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n > 0) digest.update(buf, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** `author/name` from a `huggingface.co/.../resolve/` URL, or blank. */
    fun repoFromDownloadUrl(url: String): String {
        val host = "huggingface.co/"
        val at = url.indexOf(host)
        if (at < 0) return ""
        val rest = url.substring(at + host.length)
        val cut = rest.indexOf("/resolve/")
        if (cut <= 0) return ""
        return rest.substring(0, cut).trim('/')
    }

    fun isWeightName(name: String): Boolean {
        val leaf = name.substringAfterLast('/').substringAfterLast('\\').lowercase()
        return WEIGHT_SUFFIXES.any { leaf.endsWith(it) }
    }

    /**
     * Catalog ids that own a file whose digest is in [localDigests].
     * [catalog] pairs an id with every digest that file list publishes.
     */
    fun matchingCatalogIds(
        localDigests: Collection<String>,
        catalog: List<Pair<String, Set<String>>>,
    ): Set<String> {
        val local = localDigests.mapNotNull { normalizeSha256(it) }.toSet()
        if (local.isEmpty()) return emptySet()
        return catalog.mapNotNull { (id, digests) ->
            if (digests.any { normalizeSha256(it) in local }) id else null
        }.toSet()
    }
}
