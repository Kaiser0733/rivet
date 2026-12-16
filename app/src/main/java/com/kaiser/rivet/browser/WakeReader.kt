package com.kaiser.rivet.browser

import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.UnknownHostException
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object WakeReader {
    val service by lazy { ReaderService(client()) }

    internal fun client() = ReaderService.defaultClient().newBuilder()
        .retryOnConnectionFailure(false)
        .cookieJar(okhttp3.CookieJar.NO_COOKIES)
        .authenticator(okhttp3.Authenticator.NONE)
        .proxyAuthenticator(okhttp3.Authenticator.NONE)
        .dns(object : Dns {
            override fun lookup(hostname: String) =
                Dns.SYSTEM.lookup(hostname).filter(::publicAddress).ifEmpty { throw UnknownHostException() }
        })
        .build()

    private val plainAnchor = Regex("[a-zA-Z][a-zA-Z0-9_-]{0,63}")

    fun requestUrl(raw: String): String? =
        raw.takeIf(::allowed)?.substringBefore('#')

    fun allowed(raw: String): Boolean {
        val url = raw.toHttpUrlOrNull() ?: return false
        val host = url.host
        // Proxy-resolved addresses cannot be checked by this reader's DNS policy.
        if (ProxySelector.getDefault()?.select(url.toUri())?.any { it.type() != Proxy.Type.DIRECT } == true) return false
        return raw.length <= 4096 && url.isHttps && url.port == 443 &&
            (url.fragment == null || url.fragment?.matches(plainAnchor) == true) &&
            url.username.isEmpty() && url.password.isEmpty() && RecoveryUrl.allowed(raw) &&
            '.' in host && ':' !in host && host.substringAfterLast('.').any(Char::isLetter) &&
            !host.endsWith(".localhost") && !host.endsWith(".local")
    }

    internal fun publicAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        val bytes = address.address
        val first = bytes[0].toInt() and 255
        val second = bytes[1].toInt() and 255
        if (bytes.size == 16) return first in 0x20..0x3f && !(first == 0x20 && second == 0x02)
        return first in 1..223 && !(first == 100 && second in 64..127) &&
            !(first == 198 && second in 18..19) && !(first == 192 && second == 0)
    }
}
