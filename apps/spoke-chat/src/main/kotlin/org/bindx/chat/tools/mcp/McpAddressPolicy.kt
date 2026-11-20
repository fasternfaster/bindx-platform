package org.bindx.chat.tools.mcp

import java.net.URI
import org.bindx.chat.tools.WebAddress

/** Validated MCP HTTP endpoint classification (`SPOKE-17`, `SEC-04.8`). */
internal data class McpAddressCheck(
    val normalizedUrl: String,
    val host: String,
    val isLoopback: Boolean,
    val isLocalOrLan: Boolean,
    val requiresWebAccess: Boolean,
)

/**
 * Transport security and Web-access policy for MCP HTTP JSON-RPC endpoints.
 * `http://` is permitted strictly for loopback or LAN hosts (`SEC-04.8`); public hosts require `https://`.
 * Loopback hosts connect without Web access; LAN and public hosts require Web access (`SPOKE-17`).
 */
internal object McpAddressPolicy {
    const val PUBLIC_HTTPS_REQUIRED =
        "Public MCP servers require https://. http:// is allowed only for loopback or LAN hosts."
    const val WEB_ACCESS_REQUIRED =
        "Enable Web access to connect to non-loopback MCP servers."

    /** Validates [rawUrl] against scheme, host, and `SEC-04.8` transport rules. */
    fun validate(rawUrl: String): Result<McpAddressCheck> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("MCP server URL is required."))
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("Enter a valid http:// or https:// URL."))
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            return Result.failure(
                IllegalArgumentException("MCP server URL must start with http:// or https://."),
            )
        }
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty()) {
            return Result.failure(IllegalArgumentException("MCP server URL must include a valid host."))
        }
        if (uri.port > 65535) {
            return Result.failure(IllegalArgumentException("MCP server URL has an invalid port."))
        }
        val isLoopback = WebAddress.isLoopback(host)
        val isLocalOrLan = isLoopback || WebAddress.isLocal(host.trimEnd('.'))
        if (scheme == "http" && !isLocalOrLan) {
            return Result.failure(IllegalArgumentException(PUBLIC_HTTPS_REQUIRED))
        }
        val normalizedUrl = if (uri.scheme == scheme) {
            trimmed
        } else {
            scheme + trimmed.substring(scheme.length)
        }
        return Result.success(
            McpAddressCheck(
                normalizedUrl = normalizedUrl,
                host = host,
                isLoopback = isLoopback,
                isLocalOrLan = isLocalOrLan,
                requiresWebAccess = !isLoopback,
            ),
        )
    }

    /** Returns true when [rawUrl] is valid and allowed under the current [webAccess] setting. */
    fun isAllowedNow(rawUrl: String, webAccess: Boolean): Boolean {
        val check = validate(rawUrl).getOrNull() ?: return false
        return !check.requiresWebAccess || webAccess
    }
}
