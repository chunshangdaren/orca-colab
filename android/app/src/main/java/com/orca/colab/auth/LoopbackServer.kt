package com.orca.colab.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Minimal loopback HTTP listener for the Desktop OAuth redirect
 * (http://127.0.0.1:PORT/callback). Google's native-app flow allows any loopback port.
 */
class LoopbackServer {
    private var server: ServerSocket? = null

    fun start(): Int {
        val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        server = socket
        return socket.localPort
    }

    suspend fun awaitCode(expectedState: String, timeoutMs: Long): String = withContext(Dispatchers.IO) {
        val socket = server ?: throw OAuthException("本地回调服务未启动")
        val deadline = System.currentTimeMillis() + timeoutMs
        socket.soTimeout = 1000
        while (System.currentTimeMillis() < deadline) {
            if (!isActive) throw OAuthException("登录已取消")
            try {
                socket.accept().use { client ->
                    client.soTimeout = 5000
                    val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII))
                    val requestLine = reader.readLine().orEmpty()
                    val parts = requestLine.split(" ")
                    if (parts.size < 2 || parts[0] != "GET") {
                        respond(client.getOutputStream(), 400, "无效请求")
                        continue
                    }
                    val target = parts[1]
                    val path = target.substringBefore("?")
                    val query = target.substringAfter("?", "")
                    val params = parseQuery(query)
                    if (path != "/callback" || params["state"] != expectedState) {
                        respond(client.getOutputStream(), 400, "回调校验失败，请返回应用重试。")
                        continue
                    }
                    val error = params["error"]
                    val code = params["code"]
                    if (!error.isNullOrBlank() || code.isNullOrBlank()) {
                        respond(client.getOutputStream(), 200, "授权未完成，请返回应用查看结果。")
                        throw OAuthException(if (error == "access_denied") "已取消 Google 授权" else "授权回调缺少 code")
                    }
                    respond(client.getOutputStream(), 200, "Orca Colab 授权完成，可以关闭此页面并返回应用。")
                    return@withContext code
                }
            } catch (_: SocketTimeoutException) {
                // Keep waiting until timeout/cancellation.
            }
        }
        throw OAuthException("Google 授权超时，请重试")
    }

    private fun respond(out: java.io.OutputStream, status: Int, message: String) {
        val body = "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\">" +
            "<title>Orca Colab</title></head><body style=\"font-family:sans-serif;padding:32px;background:#0b1220;color:#e5e7eb\">" +
            "<h2>Orca Colab</h2><p>$message</p></body></html>"
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val reason = if (status == 200) "OK" else "Bad Request"
        val head = "HTTP/1.1 $status $reason\r\nContent-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(StandardCharsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split("&").mapNotNull { pair ->
            if (!pair.contains("=")) return@mapNotNull null
            val k = URLDecoder.decode(pair.substringBefore("="), "UTF-8")
            val v = URLDecoder.decode(pair.substringAfter("="), "UTF-8")
            k to v
        }.toMap()
    }

    fun close() {
        try {
            server?.close()
        } catch (_: Exception) {
        }
        server = null
    }
}
