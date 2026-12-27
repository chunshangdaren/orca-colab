package com.orca.colab.network

import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

object HttpClientFactory {
    val ipv4Dns: Dns = Dns { hostname ->
        val all = InetAddress.getAllByName(hostname)
        val v4 = all.filterIsInstance<Inet4Address>()
        if (v4.isEmpty()) throw UnknownHostException("no IPv4 address for $hostname")
        v4
    }

    /**
     * OkHttp follows the platform ProxySelector by default, which covers Wi-Fi proxies and
     * VPN/TUN transparent routing. A user-supplied HTTP proxy overrides it when configured.
     */
    fun create(proxyProvider: () -> String): OkHttpClient {
        val systemSelector = ProxySelector.getDefault()
        val selector = object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> {
                val parsed = parseProxy(proxyProvider())
                if (parsed != null && uri != null) {
                    return listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(parsed.host, parsed.port)))
                }
                return systemSelector?.select(uri) ?: listOf(Proxy.NO_PROXY)
            }

            override fun connectFailed(uri: URI?, sa: java.net.SocketAddress?, ioe: java.io.IOException?) {
                systemSelector?.connectFailed(uri, sa, ioe)
            }
        }
        val proxyAuth = Authenticator { _, response ->
            if (response.request.header("Proxy-Authorization") != null) return@Authenticator null
            val parsed = parseProxy(proxyProvider()) ?: return@Authenticator null
            if (parsed.user.isEmpty() && parsed.password.isEmpty()) return@Authenticator null
            response.request.newBuilder()
                .header("Proxy-Authorization", Credentials.basic(parsed.user, parsed.password))
                .build()
        }
        return OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .proxySelector(selector)
            .proxyAuthenticator(proxyAuth)
            .build()
    }

    data class ParsedProxy(val host: String, val port: Int, val user: String, val password: String)

    fun parseProxy(raw: String): ParsedProxy? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        return try {
            val uri = URI(if (value.contains("://")) value else "http://$value")
            if (uri.scheme != "http" && uri.scheme != "https") return null
            val host = uri.host ?: return null
            val port = if (uri.port > 0) uri.port else if (uri.scheme == "https") 443 else 80
            val userInfo = uri.rawUserInfo?.split(":", limit = 2)
            ParsedProxy(
                host = host,
                port = port,
                user = userInfo?.getOrNull(0)?.let { java.net.URLDecoder.decode(it, "UTF-8") }.orEmpty(),
                password = userInfo?.getOrNull(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") }.orEmpty(),
            )
        } catch (_: Exception) {
            null
        }
    }
}
