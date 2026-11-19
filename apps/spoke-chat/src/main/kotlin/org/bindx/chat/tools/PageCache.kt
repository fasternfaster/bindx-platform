package org.bindx.chat.tools

import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.time.Instant
import java.time.ZonedDateTime

/**
 * Extracted articles under `page_cache/`. One file per final URL, fragment dropped.
 * A chat reuses a copy it fetched earlier today. Search and read do not download.
 * Disk prune drops a file unread for 7 days, then the least recently read file, until the cache is at or under 8 MB.
 */
internal class PageCache(
    filesDir: File,
    private val maxBytes: Long = MAX_BYTES,
) {
    private val pages = File(filesDir, "page_cache/pages")
    private val chats = File(filesDir, "page_cache/chats")

    fun fresh(chatId: String, url: String, now: ZonedDateTime): Page? {
        val page = when (val found = find(chatId, url, now)) {
            is Lookup.Ready -> found.page
            else -> return null
        }
        val day = Instant.ofEpochMilli(page.fetchedAt).atZone(now.zone).toLocalDate()
        if (day.isBefore(now.toLocalDate())) return null
        return page
    }

    fun find(chatId: String, url: String, now: ZonedDateTime): Lookup {
        prune(now.toInstant().toEpochMilli(), keep = null)
        val hash = readIndex(chatFile(chatId))[url] ?: return Lookup.NotOpened
        val file = File(pages, "$hash.txt")
        val page = readFile(file) ?: return Lookup.Missing
        return Lookup.Ready(touch(file, page, now.toInstant().toEpochMilli()))
    }

    fun store(
        chatId: String,
        requested: String,
        finalUrl: String,
        title: String,
        text: String,
        fetchedAt: Long,
        cut: Boolean,
        bytes: Long = -1L,
    ): Page {
        val page = Page(finalUrl, title, fetchedAt, fetchedAt, cut, text, bytes)
        val hash = hash(finalUrl)
        val file = File(pages, "$hash.txt")
        writeFile(file, page)
        remember(chatId, listOf(requested, finalUrl).distinct(), hash)
        prune(fetchedAt, keep = file)
        return page
    }

    private fun touch(file: File, page: Page, readAt: Long): Page {
        val next = page.copy(readAt = readAt)
        writeFile(file, next)
        return next
    }

    private fun prune(now: Long, keep: File?) {
        if (!pages.isDirectory) return
        val unreadBefore = now - UNREAD_MS
        pages.listFiles()?.filter { it.isFile }?.forEach { file ->
            val page = readFile(file) ?: return@forEach
            if (page.readAt < unreadBefore) file.delete()
        }
        val left = pages.listFiles()?.filter { it.isFile }?.sortedBy { readFile(it)?.readAt ?: 0L }.orEmpty()
        var total = left.sumOf { it.length() }
        for (file in left) {
            if (total <= maxBytes) break
            if (keep != null && file.absolutePath == keep.absolutePath) continue
            total -= file.length()
            file.delete()
        }
    }

    private fun remember(chatId: String, urls: List<String>, hash: String) {
        val file = chatFile(chatId) ?: return
        val map = readIndex(file).toMutableMap()
        urls.forEach { map[it] = hash }
        file.parentFile?.mkdirs()
        file.writeText(map.entries.joinToString("\n") { "${it.value} ${it.key}" }, Charsets.UTF_8)
    }

    private fun readIndex(file: File?): Map<String, String> {
        if (file == null || !file.isFile) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (line in file.readLines(Charsets.UTF_8)) {
            if (line.length < 65 || line[64] != ' ') continue
            map[line.substring(65)] = line.substring(0, 64)
        }
        return map
    }

    private fun chatFile(chatId: String): File? {
        if (!CHAT.matches(chatId)) return null
        return File(chats, chatId)
    }

    private fun writeFile(file: File, page: Page) {
        file.parentFile?.mkdirs()
        val url = page.url.replace("\n", "").replace("\r", "")
        val title = page.title.replace("\n", " ").replace("\r", " ")
        val flag = if (page.cut) "1" else "0"
        val cut = if (page.bytes >= 0L) "$flag:${page.bytes}" else flag
        val text = page.text.replace("\u0000", "")
        file.writeText("$url\n$title\n${page.fetchedAt}\n${page.readAt}\n$cut\n\n$text", Charsets.UTF_8)
    }

    private fun readFile(file: File): Page? {
        if (!file.isFile) return null
        val parts = file.readText(Charsets.UTF_8).split("\n", limit = 6)
        if (parts.size < 6) return null
        val fetched = parts[2].toLongOrNull() ?: return null
        val read = parts[3].toLongOrNull() ?: return null
        val cutRaw = parts[4]
        val bytes = cutRaw.substringAfter(':', "").toLongOrNull() ?: -1L
        return Page(
            url = parts[0],
            title = parts[1],
            fetchedAt = fetched,
            readAt = read,
            cut = cutRaw.substringBefore(':') == "1",
            text = parts[5].removePrefix("\n"),
            bytes = bytes,
        )
    }

    private fun hash(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    internal data class Page(
        val url: String,
        val title: String,
        val fetchedAt: Long,
        val readAt: Long,
        val cut: Boolean,
        val text: String,
        /** Content-Length when the server sent one. Negative when it did not. */
        val bytes: Long = -1L,
    )

    internal sealed class Lookup {
        data object NotOpened : Lookup()
        data object Missing : Lookup()
        data class Ready(val page: Page) : Lookup()
    }

    companion object {
        const val MAX_BYTES = 8L * 1024 * 1024
        private const val UNREAD_MS = 7L * 24 * 60 * 60 * 1000
        private val CHAT = Regex("[A-Za-z0-9-]{1,80}")

        /** Fragment dropped. Scheme and host are compared in lower case. */
        fun normalize(raw: String): String {
            val trimmed = raw.trim()
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return trimmed.substringBefore('#')
            val scheme = uri.scheme?.lowercase() ?: return trimmed.substringBefore('#')
            val host = uri.host?.lowercase() ?: return trimmed.substringBefore('#')
            return runCatching {
                URI(scheme, uri.userInfo, host, uri.port, uri.path, uri.query, null).toString()
            }.getOrElse { trimmed.substringBefore('#') }
        }
    }
}
