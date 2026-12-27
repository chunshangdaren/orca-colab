package com.orca.colab.network

import org.json.JSONObject
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

data class ColabFailure(
    val status: Int,
    val message: String,
    val fatal: Boolean,
    val capacity: Boolean,
    val rateLimit: Boolean,
    val retryAfterMs: Long = 0L,
)

class ColabException(val failure: ColabFailure) : Exception(failure.message)

object ErrorClassifier {
    private val rateRegex = Regex("RATE_LIMIT_EXCEEDED|TOO_MANY_REQUESTS", RegexOption.IGNORE_CASE)
    private val fatalRegex = Regex(
        "UNAUTHENTICATED|PERMISSION_DENIED|insufficient authentication scopes|billing|usage.limit|too.many.active",
        RegexOption.IGNORE_CASE
    )
    private val quotaRegex = Regex("quota", RegexOption.IGNORE_CASE)
    private val capacityRegex = Regex(
        "insufficient.capacity|capacity.unavailable|no.available.(gpu|accelerator)|deadline.exceeded|" +
            "generic::resource_exhausted.*assignWithRetry",
        RegexOption.IGNORE_CASE
    )

    fun fromHttp(status: Int, detail: JSONObject?, retryAfterHeader: String?, nowMs: Long): ColabFailure {
        val reasons = buildList {
            detail?.optJSONArray("details")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val r = arr.optJSONObject(i)?.optString("reason").orEmpty()
                    if (r.isNotBlank()) add(r)
                }
            }
        }.joinToString(" ")
        val message = listOf(reasons, detail?.optString("message").orEmpty())
            .filter { it.isNotBlank() }
            .joinToString(" ")
        val throttled = status == 429 || rateRegex.containsMatchIn(message)
        val fatal = status == 401 || status == 403 || status == 7 || status == 16 ||
            fatalRegex.containsMatchIn(message) ||
            (!throttled && quotaRegex.containsMatchIn(message))
        val capacity = !fatal && !throttled && (
            status == 4 || status == 8 || status == 14 || capacityRegex.containsMatchIn(message)
            )
        return ColabFailure(
            status = status,
            message = if (message.isBlank()) "Colab API 返回 HTTP $status" else message,
            fatal = fatal,
            capacity = capacity,
            rateLimit = !fatal && throttled,
            retryAfterMs = parseRetryAfter(retryAfterHeader, nowMs),
        )
    }

    fun fromOperation(code: Int, detail: JSONObject?, nowMs: Long): ColabFailure =
        fromHttp(code, detail, null, nowMs)

    fun parseRetryAfter(header: String?, nowMs: Long): Long {
        val raw = header?.trim().orEmpty()
        if (raw.isEmpty()) return 0L
        if (Regex("^\\d+$").matches(raw)) {
            return raw.toLongOrNull()?.times(1000L) ?: 0L
        }
        return try {
            val at = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            (at - nowMs).coerceAtLeast(0L)
        } catch (_: Exception) {
            0L
        }
    }
}
