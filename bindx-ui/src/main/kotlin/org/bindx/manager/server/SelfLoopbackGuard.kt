package org.bindx.manager.server

import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

sealed class LoopbackCheckResult {
    data object Allowed : LoopbackCheckResult()
    data class Blocked(val reason: String) : LoopbackCheckResult()
}

class SelfLoopbackException(message: String) : IOException(message)

/**
 * Multi-layer self-loopback guard preventing BindX from registering or calling its own
 * Local OpenAI API Server as an external Web API endpoint—even across LAN, Tailnet,
 * mDNS, port-forwards, or reverse proxies (SEC-08.3).
 */
object SelfLoopbackGuard {

    private val defaultProbeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    /**
     * Layer 1: Static check rejecting URLs targeting any local NetworkInterface IP
     * (loopback, LAN, IPv6, tun/Tailscale) on the active Local API Server port.
     */
    fun checkStatic(
        baseUrl: String,
        activeServerPort: Int?,
        localAddresses: List<InetAddress> = NetworkAddressResolver.getAllLocalIpAddresses(),
    ): LoopbackCheckResult {
        if (activeServerPort == null) return LoopbackCheckResult.Allowed
        val uri = runCatching { URI(baseUrl.trim()) }.getOrNull() ?: return LoopbackCheckResult.Allowed
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return LoopbackCheckResult.Allowed
        val host = uri.host?.trim()?.lowercase(Locale.US)?.removePrefix("[")?.removeSuffix("]")
            ?: return LoopbackCheckResult.Allowed
        val effectivePort = when {
            uri.port > 0 -> uri.port
            scheme == "https" -> 443
            scheme == "http" -> 80
            else -> return LoopbackCheckResult.Allowed
        }

        if (effectivePort != activeServerPort) {
            return LoopbackCheckResult.Allowed
        }

        if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "0.0.0.0") {
            return LoopbackCheckResult.Blocked(
                "Self-loopback blocked: $host:$effectivePort targets this device's BindX Local API Server.",
            )
        }

        val localIpStrings = localAddresses.mapNotNull { it.hostAddress?.substringBefore('%')?.lowercase(Locale.US) }.toSet()
        if (host in localIpStrings) {
            return LoopbackCheckResult.Blocked(
                "Self-loopback blocked: $host:$effectivePort matches a local network interface on this device.",
            )
        }

        val resolved = runCatching { InetAddress.getAllByName(host).toList() }.getOrElse { emptyList() }
        val localByteArrays = localAddresses.map { it.address.contentHashCode() to it.address }
        for (addr in resolved) {
            if (addr.isLoopbackAddress) {
                return LoopbackCheckResult.Blocked(
                    "Self-loopback blocked: $host resolves to loopback on active BindX server port $effectivePort.",
                )
            }
            val match = localByteArrays.any { (hash, bytes) ->
                hash == addr.address.contentHashCode() && bytes.contentEquals(addr.address)
            }
            if (match) {
                return LoopbackCheckResult.Blocked(
                    "Self-loopback blocked: $host resolves to a local interface IP on active BindX server port $effectivePort.",
                )
            }
        }

        return LoopbackCheckResult.Allowed
    }

    /**
     * Layer 2: Active instance probe catching Tailnet, mDNS, port-forwards, and reverse proxy hops
     * by checking X-BindX-Instance-Id and X-BindX-Probe-Nonce against /health and /v1/models.
     */
    fun probeActiveEndpoint(
        baseUrl: String,
        localInstanceId: String,
        client: OkHttpClient = defaultProbeClient,
    ): LoopbackCheckResult {
        if (localInstanceId.isBlank()) return LoopbackCheckResult.Allowed
        val uri = runCatching { URI(baseUrl.trim()) }.getOrNull() ?: return LoopbackCheckResult.Allowed
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return LoopbackCheckResult.Allowed
        val authority = uri.rawAuthority ?: return LoopbackCheckResult.Allowed
        val origin = "$scheme://$authority"
        val cleanBase = baseUrl.trim().trimEnd('/')
        val nonce = UUID.randomUUID().toString()

        val probeUrls = linkedSetOf(
            "$origin/health",
            if (cleanBase.endsWith("/v1")) "$cleanBase/models" else "$cleanBase/v1/models",
        )

        for (probeUrl in probeUrls) {
            val req = Request.Builder()
                .url(probeUrl)
                .get()
                .header(LocalHttpServer.HEADER_PROBE_NONCE, nonce)
                .header(LocalHttpServer.HEADER_ORIGIN_INSTANCE, localInstanceId)
                .build()

            val blocked = runCatching {
                client.newCall(req).execute().use { resp ->
                    val respInstanceId = resp.header(LocalHttpServer.HEADER_INSTANCE_ID)
                    if (respInstanceId != null && respInstanceId == localInstanceId) {
                        true
                    } else {
                        false
                    }
                }
            }.getOrDefault(false)

            if (blocked) {
                return LoopbackCheckResult.Blocked(
                    "Self-loopback blocked: endpoint responded with this device's BindX instance ID ($probeUrl).",
                )
            }
        }
        return LoopbackCheckResult.Allowed
    }

    /**
     * Layer 3: OkHttp Interceptor for CloudGatewayService that enforces static local check,
     * attaches X-BindX-Origin-Instance on every outbound request, and rejects any response
     * carrying our own X-BindX-Instance-Id.
     */
    fun createOutboundLoopbackInterceptor(
        localInstanceIdProvider: () -> String,
        activePortProvider: () -> Int?,
        localAddressesProvider: () -> List<InetAddress> = { NetworkAddressResolver.getAllLocalIpAddresses() },
    ): Interceptor = Interceptor { chain ->
        val original = chain.request()
        val urlString = original.url.toString()
        val staticCheck = checkStatic(urlString, activePortProvider(), localAddressesProvider())
        if (staticCheck is LoopbackCheckResult.Blocked) {
            throw SelfLoopbackException(staticCheck.reason)
        }

        val localInstanceId = localInstanceIdProvider()
        val outgoing = if (localInstanceId.isNotBlank()) {
            original.newBuilder()
                .header(LocalHttpServer.HEADER_ORIGIN_INSTANCE, localInstanceId)
                .build()
        } else {
            original
        }

        val response: Response = chain.proceed(outgoing)
        val respInstanceId = response.header(LocalHttpServer.HEADER_INSTANCE_ID)
        if (localInstanceId.isNotBlank() && respInstanceId == localInstanceId) {
            response.close()
            throw SelfLoopbackException(
                "Self-loopback blocked: upstream response originated from this device's BindX Local API Server.",
            )
        }
        response
    }
}
