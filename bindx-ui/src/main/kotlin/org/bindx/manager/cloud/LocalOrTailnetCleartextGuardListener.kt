package org.bindx.manager.cloud

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import javax.net.ssl.SSLPeerUnverifiedException
import okhttp3.Call
import okhttp3.EventListener

/**
 * EventListener that inspects the resolved InetAddress right before TCP connection starts.
 * If the connection scheme is plain http, it verifies that the target address is local, LAN, or Tailnet.
 * If not, it throws a SecurityException to abort the connection and prevent cleartext transmission or DNS rebinding.
 */
class LocalOrTailnetCleartextGuardListener(
    private val scheme: String,
) : EventListener() {

    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        super.connectStart(call, inetSocketAddress, proxy)
        if (scheme.equals("http", ignoreCase = true)) {
            val address: InetAddress = inetSocketAddress.address
            if (!EndpointSecurityValidator.isLocalOrTailnetAddress(address)) {
                throw SecurityException(
                    "Cleartext HTTP connection aborted: target IP ${address.hostAddress} is not in local LAN or Tailnet range. Non-LAN endpoints must use HTTPS.",
                )
            }
        }
    }

    companion object {
        fun factory(): Factory = Factory { call ->
            LocalOrTailnetCleartextGuardListener(call.request().url.scheme)
        }
    }
}
