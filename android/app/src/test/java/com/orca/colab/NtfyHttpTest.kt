package com.orca.colab

import com.orca.colab.data.WatcherConfig
import com.orca.colab.network.AuthProvider
import com.orca.colab.network.ColabApi
import com.orca.colab.network.ColabException
import com.orca.colab.notify.NtfyNotifier
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class NtfyHttpTest {
    @Test
    fun ntfyPostsJsonAndRetries5xxButNot4xx() = runTest {
        val calls = AtomicInteger(0)
        val bodies = mutableListOf<String>()
        val auths = mutableListOf<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val n = calls.incrementAndGet()
            bodies.add(exchange.requestBody.bufferedReader().readText())
            auths.add(exchange.requestHeaders.getFirst("Authorization"))
            val code = when {
                n == 1 -> 500
                n == 2 -> 200
                else -> 401
            }
            val body = if (code == 200) "{}" else "err"
            exchange.sendResponseHeaders(code, body.toByteArray().size.toLong())
            exchange.responseBody.write(body.toByteArray())
            exchange.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}"
            val notifier = NtfyNotifier(OkHttpClient(), retryDelayMs = 10)
            val cfg = WatcherConfig(ntfyServer = url, ntfyTopic = "topic-abc")
            val res = notifier.send(cfg, event = "", title = "标题", message = "正文", priority = 5, tags = listOf("tada"))
            assertTrue(res.ok)
            assertEquals(2, res.attempt)
            assertEquals(2, calls.get())
            assertEquals(null, auths.first())
            val json = JSONObject(bodies.first())
            assertEquals("topic-abc", json.getString("topic"))
            assertEquals("标题", json.getString("title"))
            assertEquals(5, json.getInt("priority"))

            val res2 = notifier.send(cfg, event = "", title = "t", message = "m", priority = 3)
            assertFalse(res2.ok)
            assertEquals(401, res2.status)
            assertEquals(3, calls.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun ntfySendsTokenOnlyOverHttps() = runTest {
        val calls = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.add(chain.request().header("Authorization"))
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").body("{}".toResponseBody()).build()
        }.build()
        val notifier = NtfyNotifier(client)
        val cfg = WatcherConfig(ntfyServer = "http://example.invalid", ntfyTopic = "sample", ntfyToken = "demo")
        val rejected = notifier.send(cfg, "", "title", "message")
        assertFalse(rejected.ok)
        assertTrue(rejected.error.contains("HTTPS"))
        assertTrue(calls.isEmpty())
        assertTrue(notifier.send(cfg.copy(ntfyServer = "https://example.invalid"), "", "title", "message").ok)
        assertEquals(listOf("Bearer demo"), calls)
    }

    @Test
    fun colab429ReadsRetryAfterHeader() = runTest {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            okhttp3.Response.Builder()
                .request(chain.request())
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(429)
                .message("Too Many")
                .header("Retry-After", "42")
                .body("{\"error\":{\"message\":\"RATE_LIMIT_EXCEEDED\"}}".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val api = ColabApi(client, object : AuthProvider {
            override suspend fun headers(forceRefresh: Boolean) = mapOf("Authorization" to "Bearer x")
        })
        try {
            api.listRuntimes()
            fail("expected exception")
        } catch (e: ColabException) {
            assertEquals(42_000L, e.failure.retryAfterMs)
            assertTrue(e.failure.rateLimit)
        }
    }
}
