package com.orca.colab.notify

import com.orca.colab.data.DEFAULT_NTFY_EVENTS
import com.orca.colab.data.NtfyResult
import com.orca.colab.data.WatcherConfig
import com.orca.colab.network.HttpClientFactory
import com.orca.colab.util.Sanitize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit

interface Notifier {
    suspend fun send(
        config: WatcherConfig,
        event: String,
        title: String,
        message: String,
        priority: Int = 3,
        tags: List<String> = emptyList(),
    ): NtfyResult
}

object NtfyPayload {
    fun build(config: WatcherConfig, title: String, message: String, priority: Int, tags: List<String>): String {
        val obj = JSONObject()
            .put("topic", config.ntfyTopic.trim())
            .put("title", title.ifBlank { "Colab GPU Ops" })
            .put("message", message)
            .put("priority", priority.coerceIn(1, 5))
        if (tags.isNotEmpty()) obj.put("tags", JSONArray(tags))
        return obj.toString()
    }

    /** Returns an error string, or null when the server URL is valid. */
    fun validateServer(server: String): String? {
        val parsed = try {
            URI(server.trim())
        } catch (_: Exception) {
            return "ntfy_server URL 无效"
        }
        if (parsed.scheme != "https" && parsed.scheme != "http") return "ntfy_server 必须使用 http:// 或 https://"
        if (parsed.host.isNullOrBlank()) return "ntfy_server 缺少主机名"
        if (!parsed.userInfo.isNullOrBlank()) return "不要在 ntfy_server 中嵌入凭据，请使用 ntfy_token"
        return null
    }

    fun targetUrl(server: String): String = server.trim().trimEnd('/') + "/"
}

class NtfyNotifier(
    private val http: OkHttpClient,
    private val retryDelayMs: Long = 2000L,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) : Notifier {
    override suspend fun send(
        config: WatcherConfig,
        event: String,
        title: String,
        message: String,
        priority: Int,
        tags: List<String>,
    ): NtfyResult = withContext(Dispatchers.IO) {
        val server = config.ntfyServer.trim().ifBlank { "https://ntfy.sh" }
        val topic = config.ntfyTopic.trim()
        if (topic.isEmpty()) return@withContext NtfyResult(ok = false, skipped = true, reason = "no_ntfy_topic")
        val events = config.ntfyEvents.ifEmpty { DEFAULT_NTFY_EVENTS }
        if (event.isNotBlank() && !events.contains(event)) {
            return@withContext NtfyResult(ok = false, skipped = true, reason = "event_disabled")
        }
        NtfyPayload.validateServer(server)?.let {
            return@withContext NtfyResult(ok = false, error = it)
        }
        if (config.ntfyToken.isNotBlank() && !server.startsWith("https://")) {
            return@withContext NtfyResult(ok = false, error = "使用 ntfy Token 时必须启用 HTTPS")
        }
        val payload = NtfyPayload.build(config, title, message, priority, tags)
        val target = NtfyPayload.targetUrl(server)
        val media = "application/json; charset=utf-8".toMediaType()
        var lastError = "ntfy_send_failed"
        for (attempt in 1..3) {
            try {
                val builder = Request.Builder()
                    .url(target)
                    .post(payload.toRequestBody(media))
                    .header("Content-Type", "application/json; charset=utf-8")
                if (config.ntfyToken.isNotBlank()) builder.header("Authorization", "Bearer ${config.ntfyToken}")
                var client = http.newBuilder().callTimeout(15, TimeUnit.SECONDS)
                if (config.ntfyIpv4Only) client = client.dns(HttpClientFactory.ipv4Dns)
                client.build().newCall(builder.build()).execute().use { response ->
                    if (response.isSuccessful) {
                        return@withContext NtfyResult(ok = true, status = response.code, attempt = attempt)
                    }
                    lastError = "HTTP ${response.code}"
                    if (response.code in 400..499 && response.code != 408) {
                        return@withContext NtfyResult(ok = false, status = response.code, attempt = attempt, error = lastError)
                    }
                }
            } catch (e: Exception) {
                lastError = Sanitize.message(e.message, "network_error").take(120)
            }
            if (attempt < 3) sleep(retryDelayMs * attempt)
        }
        NtfyResult(ok = false, error = lastError)
    }
}
