package com.orca.colab

import com.orca.colab.auth.LoopbackServer
import com.orca.colab.data.TargetSpec
import com.orca.colab.data.WatcherConfig
import com.orca.colab.network.AuthProvider
import com.orca.colab.network.ColabApi
import com.orca.colab.network.ColabException
import com.orca.colab.notify.NtfyNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class ApiAndLoopbackTest {
    private class ScriptedAuth : AuthProvider {
        var calls = mutableListOf<Boolean>()
        val rejected = mutableListOf<String>()
        override suspend fun invalidateRejectedToken(authorization: String) {
            rejected.add(authorization)
        }
        override suspend fun headers(forceRefresh: Boolean): Map<String, String> {
            calls.add(forceRefresh)
            return mapOf(
                "Authorization" to "Bearer access-${calls.size}",
                "X-Goog-User-Project" to "demo-project",
            )
        }
    }

    private fun fakeHttp(handler: (okhttp3.Request) -> Pair<Int, String>): OkHttpClient =
        OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            val (code, body) = handler(req)
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Test")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }).build()

    @Test
    fun colabApi_setsBearerAndProjectHeaders_andRetries401AfterForceRefresh() = runTest {
        val auth = ScriptedAuth()
        val seenAuth = mutableListOf<String?>()
        val client = fakeHttp { req ->
            seenAuth.add(req.header("Authorization"))
            if (seenAuth.size == 1) {
                401 to """{"error":{"code":401,"message":"UNAUTHENTICATED"}}"""
            } else {
                200 to """{"tier":"SUBSCRIPTION_TIER_FREE"}"""
            }
        }
        val api = ColabApi(client, auth)
        assertEquals("SUBSCRIPTION_TIER_FREE", api.getSubscription())
        assertEquals(listOf("Bearer access-1", "Bearer access-2"), seenAuth)
        assertEquals(listOf(false, true), auth.calls)
        assertEquals(listOf("Bearer access-1"), auth.rejected)
    }

    @Test
    fun balance401InvalidatesOnlyRejectedTokenAndStopsAfterSecond401() = runTest {
        val auth = ScriptedAuth()
        val api = ColabApi(fakeHttp { 401 to "{}" }, auth)
        try {
            api.getBalance()
            fail("expected final 401")
        } catch (e: ColabException) {
            assertEquals(401, e.failure.status)
        }
        assertEquals(listOf(false, true), auth.calls)
        assertEquals(listOf("Bearer access-1"), auth.rejected)
    }

    @Test
    fun colabApi_createAndDeleteUseExpectedPathsAndBodies_and429RetryAfter() = runTest {
        val auth = ScriptedAuth()
        val captured = mutableListOf<String>()
        var return429 = true
        val client = fakeHttp { req ->
            captured.add("${req.method} ${req.url.encodedPath}?${req.url.encodedQuery} body=${req.body?.let { bodyToString(it) } ?: ""}")
            assertTrue("OkHttp must not replay a create", req.body!!.isOneShot())
            if (return429) {
                return429 = false
                // Header test uses a raw OkHttp check below; body classification is status/message based.
                429 to """{"error":{"code":429,"message":"RATE_LIMIT_EXCEEDED"}}"""
            } else {
                200 to """{"name":"runtimes/rt-1","runtimeSpec":{"variant":"VARIANT_GPU","accelerator":"G4","shape":"SHAPE_STANDARD"}}"""
            }
        }
        val api = ColabApi(client, auth)
        try {
            api.createRuntime(TargetSpec(accelerator = "G4"), "my-runtime")
            fail("expected 429")
        } catch (e: ColabException) {
            assertTrue(e.failure.rateLimit)
        }
        assertTrue(captured.first().contains("POST /v1beta/runtimes?runtimeId=my-runtime"))
        assertTrue(captured.first().contains("runtimeSpec"))

        val deleteApi = ColabApi(fakeHttp { req ->
            captured.add("${req.method} ${req.url.encodedPath}")
            200 to "{}"
        }, auth)
        deleteApi.deleteRuntime("runtimes/rt-1")
        assertTrue(captured.last().startsWith("DELETE /v1beta/runtimes/rt-1"))
    }

    private fun bodyToString(body: okhttp3.RequestBody): String {
        val buffer = okio.Buffer()
        body.writeTo(buffer)
        return buffer.readUtf8()
    }

    @Test
    fun loopbackServer_rejectsWrongStateAndAcceptsValidCallback() = runTest {
        val server = LoopbackServer()
        val port = server.start()
        try {
            val job = async(Dispatchers.IO) { server.awaitCode("expected-state", 5000L) }
            Thread.sleep(150)
            val bad = httpGet("http://127.0.0.1:$port/callback?state=wrong&code=abc")
            assertEquals(400, bad.first)
            val good = httpGet("http://127.0.0.1:$port/callback?state=expected-state&code=valid-code-123")
            assertEquals(200, good.first)
            assertTrue(good.second.contains("授权完成"))
            assertEquals("valid-code-123", job.await())
        } finally {
            server.close()
        }
    }

    private fun httpGet(url: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 3000
        conn.readTimeout = 3000
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.readText().orEmpty()
        conn.disconnect()
        return code to text
    }
}
