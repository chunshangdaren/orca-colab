package com.orca.colab.data

import org.json.JSONArray
import org.json.JSONObject

const val COLAB_SCOPE = "https://www.googleapis.com/auth/colaboratory"
const val OAUTH_AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
const val OAUTH_TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
const val COLAB_API_BASE = "https://colaboratory.googleapis.com"
const val COLAB_BALANCE_URL = "https://colab.research.google.com/tun/m/ccu-info?authuser=0"

val DEFAULT_TARGETS = listOf(
    TargetSpec(accelerator = "G4", shape = "SHAPE_STANDARD", attempts = 4),
    TargetSpec(accelerator = "A100", shape = "SHAPE_HIGHMEM", attempts = 2),
)

val DEFAULT_NTFY_EVENTS = listOf(
    "gpu_acquired",
    "round_failed",
    "watcher_stopped_error",
    "forward_event",
)

fun clampInt(value: Int, fallback: Int, min: Int, max: Int): Int =
    if (value == 0 && fallback != 0 && value !in min..max) fallback else value.coerceIn(min, max)

fun normalizeAccelerator(raw: String): String {
    val clean = raw.trim().uppercase()
        .removePrefix("ACCELERATOR_")
        .removePrefix("NVIDIA_")
    require(Regex("^[A-Z0-9_-]{1,32}$").matches(clean)) { "无效的加速器规格" }
    return clean
}

fun normalizeShape(raw: String, accelerator: String): String {
    val fallback = if (accelerator == "A100") "SHAPE_HIGHMEM" else "SHAPE_STANDARD"
    val s = raw.trim().ifBlank { fallback }.uppercase().removePrefix("SHAPE_")
    return when (s) {
        "HIGHMEM", "HIGH_MEM", "HIGH" -> "SHAPE_HIGHMEM"
        "STANDARD" -> "SHAPE_STANDARD"
        else -> throw IllegalArgumentException("不支持的规格：$raw")
    }
}

fun normalizeVariant(raw: String): String {
    val v = raw.trim().uppercase()
    if (v.isEmpty()) return "VARIANT_GPU"
    return if (v.startsWith("VARIANT_")) v else "VARIANT_$v"
}

fun normalizeRuntimeId(raw: String): String {
    val id = raw.trim()
    if (id.isEmpty()) return ""
    require(Regex("^[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?$").matches(id)) {
        "runtime_id 需为 1-63 位小写字母、数字或连字符，且以字母开头"
    }
    return id
}

data class TargetSpec(
    val variant: String = "VARIANT_GPU",
    val accelerator: String = "G4",
    val shape: String = "SHAPE_STANDARD",
    val attempts: Int = 4,
) {
    fun normalized(): TargetSpec {
        val acc = normalizeAccelerator(accelerator)
        return TargetSpec(
            variant = normalizeVariant(variant),
            accelerator = acc,
            shape = normalizeShape(shape, acc),
            attempts = attempts.coerceIn(1, 20),
        )
    }

    fun toJson(): JSONObject = JSONObject()
        .put("variant", variant)
        .put("accelerator", accelerator)
        .put("shape", shape)
        .put("attempts", attempts)

    companion object {
        fun fromJson(o: JSONObject?): TargetSpec? {
            if (o == null) return null
            return TargetSpec(
                variant = o.optString("variant", "VARIANT_GPU"),
                accelerator = o.optString("accelerator", "G4"),
                shape = o.optString("shape", "SHAPE_STANDARD"),
                attempts = o.optInt("attempts", 4),
            )
        }
    }
}

data class RuntimeSpec(
    val variant: String,
    val accelerator: String,
    val shape: String,
    val eligible: Boolean,
)

data class RuntimeInfo(
    val name: String,
    val endpoint: String,
    val host: String,
    val variant: String,
    val accelerator: String,
    val shape: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("endpoint", endpoint)
        .put("host", host)
        .put("variant", variant)
        .put("accelerator", accelerator)
        .put("shape", shape)

    companion object {
        fun fromJson(o: JSONObject?): RuntimeInfo? {
            if (o == null) return null
            return RuntimeInfo(
                name = o.optString("name"),
                endpoint = o.optString("endpoint"),
                host = o.optString("host"),
                variant = o.optString("variant"),
                accelerator = o.optString("accelerator"),
                shape = o.optString("shape"),
            )
        }

        fun parsePublic(o: JSONObject): RuntimeInfo {
            val spec = o.optJSONObject("runtimeSpec") ?: JSONObject()
            val conn = o.optJSONObject("connectionInfo") ?: JSONObject()
            val name = o.optString("name")
            val endpoint = conn.optString("endpoint").ifBlank { name.removePrefix("runtimes/") }
            var host = ""
            val url = conn.optString("url")
            if (url.isNotBlank()) {
                host = try {
                    java.net.URI(url).host ?: ""
                } catch (_: Exception) {
                    ""
                }
            }
            return RuntimeInfo(
                name = name,
                endpoint = endpoint,
                host = host,
                variant = spec.optString("variant"),
                accelerator = spec.optString("accelerator"),
                shape = spec.optString("shape"),
            )
        }
    }
}

data class Balance(
    val balance: Double? = null,
    val hourlyRate: Double? = null,
    val assignmentsCount: Double? = null,
)

data class OAuthClient(
    val clientId: String,
    val clientSecret: String,
    val projectId: String = "",
    /** Android OAuth client (package + SHA-1) uses Google Identity AuthorizationClient, not loopback. */
    val android: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("clientId", clientId)
        .put("clientSecret", clientSecret)
        .put("projectId", projectId)
        .put("android", android)

    companion object {
        fun fromJson(o: JSONObject?): OAuthClient? {
            if (o == null) return null
            val id = o.optString("clientId")
            if (id.isBlank()) return null
            return OAuthClient(
                clientId = id,
                clientSecret = o.optString("clientSecret"),
                projectId = o.optString("projectId"),
                android = o.optBoolean("android", false),
            )
        }

        /**
         * Parse either an Android OAuth client JSON (no client_secret, usually with android_info)
         * or a legacy Desktop OAuth client JSON (client_secret present).
         */
        fun parseClientJson(raw: String): OAuthClient {
            val root = JSONObject(raw.trim())
            val installed = root.optJSONObject("installed")
                ?: throw IllegalArgumentException("需要 OAuth 客户端 JSON（缺少 installed 字段）")
            val id = installed.optString("client_id").trim()
            if (id.isEmpty()) throw IllegalArgumentException("OAuth 客户端 JSON 缺少 client_id")
            val secret = installed.optString("client_secret").trim()
            val hasAndroidInfo = installed.optJSONObject("android_info") != null
            val isAndroid = hasAndroidInfo || secret.isEmpty()
            return OAuthClient(
                clientId = id,
                clientSecret = secret,
                projectId = installed.optString("project_id").trim(),
                android = isAndroid,
            )
        }

        /** Backward-compatible alias; detects Android JSON when client_secret is absent. */
        fun parseDesktopJson(raw: String): OAuthClient = parseClientJson(raw)
    }
}

data class Token(
    val clientId: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresAtMs: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("clientId", clientId)
        .put("accessToken", accessToken)
        .put("refreshToken", refreshToken)
        .put("expiresAtMs", expiresAtMs)

    companion object {
        fun fromJson(o: JSONObject?): Token? {
            if (o == null) return null
            val access = o.optString("accessToken")
            if (access.isBlank()) return null
            return Token(
                clientId = o.optString("clientId"),
                accessToken = access,
                refreshToken = o.optString("refreshToken"),
                expiresAtMs = o.optLong("expiresAtMs", 0L),
            )
        }
    }
}

data class LogEntry(
    val timeMs: Long,
    val level: String,
    val message: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("timeMs", timeMs)
        .put("level", level)
        .put("message", message)

    companion object {
        fun fromJson(o: JSONObject): LogEntry = LogEntry(
            timeMs = o.optLong("timeMs"),
            level = o.optString("level", "info"),
            message = o.optString("message"),
        )
    }
}

data class NtfyResult(
    val ok: Boolean = false,
    val skipped: Boolean = false,
    val status: Int? = null,
    val attempt: Int? = null,
    val reason: String = "",
    val error: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("ok", ok)
        .put("skipped", skipped)
        .put("status", status ?: JSONObject.NULL)
        .put("attempt", attempt ?: JSONObject.NULL)
        .put("reason", reason)
        .put("error", error)

    companion object {
        fun fromJson(o: JSONObject?): NtfyResult? {
            if (o == null) return null
            return NtfyResult(
                ok = o.optBoolean("ok"),
                skipped = o.optBoolean("skipped"),
                status = if (o.isNull("status")) null else o.optInt("status"),
                attempt = if (o.isNull("attempt")) null else o.optInt("attempt"),
                reason = o.optString("reason"),
                error = o.optString("error"),
            )
        }
    }
}

data class WatcherConfig(
    val runtimeId: String = "",
    val intervalSec: Int = 30,
    val roundPauseSec: Int = 60,
    val maxRounds: Int = 0,
    val maxDurationSec: Int = 86400,
    val allowMultipleRuntimes: Boolean = false,
    val targets: List<TargetSpec> = DEFAULT_TARGETS,
    val ntfyServer: String = "https://ntfy.sh",
    val ntfyTopic: String = "",
    val ntfyToken: String = "",
    val ntfyIpv4Only: Boolean = false,
    val ntfyEvents: List<String> = DEFAULT_NTFY_EVENTS,
    val opTimeoutSec: Int = 420,
    val proxyUrl: String = "",
) {
    fun normalized(): WatcherConfig {
        val accTargets = if (targets.isEmpty()) DEFAULT_TARGETS else targets
        return copy(
            runtimeId = normalizeRuntimeId(runtimeId),
            intervalSec = intervalSec.coerceIn(15, 300),
            roundPauseSec = roundPauseSec.coerceIn(15, 3600),
            maxRounds = maxRounds.coerceAtLeast(0),
            maxDurationSec = maxDurationSec.coerceIn(0, 2_147_483),
            targets = accTargets.map { it.normalized() },
            ntfyServer = ntfyServer.trim().trimEnd('/').ifBlank { "https://ntfy.sh" },
            ntfyTopic = ntfyTopic.trim(),
            ntfyToken = ntfyToken.trim(),
            ntfyEvents = if (ntfyEvents.isEmpty()) DEFAULT_NTFY_EVENTS else ntfyEvents,
            opTimeoutSec = opTimeoutSec.coerceIn(60, 900),
            proxyUrl = proxyUrl.trim(),
        )
    }

    fun policyText(): String = targets.joinToString(" -> ") {
        "${it.accelerator}/${it.shape.removePrefix("SHAPE_")} x ${it.attempts}"
    }

    fun toJson(): JSONObject {
        val arr = JSONArray()
        targets.forEach { arr.put(it.toJson()) }
        val ev = JSONArray()
        ntfyEvents.forEach { ev.put(it) }
        return JSONObject()
            .put("runtimeId", runtimeId)
            .put("intervalSec", intervalSec)
            .put("roundPauseSec", roundPauseSec)
            .put("maxRounds", maxRounds)
            .put("maxDurationSec", maxDurationSec)
            .put("allowMultipleRuntimes", allowMultipleRuntimes)
            .put("targets", arr)
            .put("ntfyServer", ntfyServer)
            .put("ntfyTopic", ntfyTopic)
            .put("ntfyToken", ntfyToken)
            .put("ntfyIpv4Only", ntfyIpv4Only)
            .put("ntfyEvents", ev)
            .put("opTimeoutSec", opTimeoutSec)
            .put("proxyUrl", proxyUrl)
    }

    companion object {
        fun fromJson(o: JSONObject?): WatcherConfig {
            if (o == null) return WatcherConfig()
            val targets = mutableListOf<TargetSpec>()
            o.optJSONArray("targets")?.let { arr ->
                for (i in 0 until arr.length()) {
                    TargetSpec.fromJson(arr.optJSONObject(i))?.let { targets.add(it) }
                }
            }
            val events = mutableListOf<String>()
            o.optJSONArray("ntfyEvents")?.let { arr ->
                for (i in 0 until arr.length()) events.add(arr.optString(i))
            }
            return WatcherConfig(
                runtimeId = o.optString("runtimeId", ""),
                intervalSec = o.optInt("intervalSec", 30),
                roundPauseSec = o.optInt("roundPauseSec", 60),
                maxRounds = o.optInt("maxRounds", 0),
                maxDurationSec = o.optInt("maxDurationSec", 86400),
                allowMultipleRuntimes = o.optBoolean("allowMultipleRuntimes", false),
                targets = if (targets.isEmpty()) DEFAULT_TARGETS else targets,
                ntfyServer = o.optString("ntfyServer", "https://ntfy.sh"),
                ntfyTopic = o.optString("ntfyTopic", ""),
                ntfyToken = o.optString("ntfyToken", ""),
                ntfyIpv4Only = o.optBoolean("ntfyIpv4Only", false),
                ntfyEvents = if (events.isEmpty()) DEFAULT_NTFY_EVENTS else events,
                opTimeoutSec = o.optInt("opTimeoutSec", 420),
                proxyUrl = o.optString("proxyUrl", ""),
            )
        }
    }
}

enum class Phase {
    IDLE, STARTING, CHECKING, PRIMARY, FALLBACK, ALLOCATING, COOLING_DOWN,
    ACQUIRED, EXISTING, EXHAUSTED, INELIGIBLE, UNCONFIRMED, ERROR, STOPPED, DEADLINE
}

data class WatcherState(
    val mode: String = "watcher",
    val running: Boolean = false,
    val phase: Phase = Phase.IDLE,
    val round: Int = 0,
    val totalAttempts: Int = 0,
    val requestPending: Boolean = false,
    val nextRequestAt: Long = 0L,
    val roundAttempts: Int = 0,
    val roundMaxAttempts: Int = 0,
    val intervalSec: Int = 30,
    val roundPauseSec: Int = 60,
    val maxRounds: Int = 0,
    val maxDurationSec: Int = 86400,
    val policy: String = "",
    val targets: List<TargetSpec> = emptyList(),
    val activeTarget: TargetSpec? = null,
    val startedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val finishedAt: Long = 0L,
    val statusText: String = "",
    val lastError: String = "",
    val acquiredRuntime: RuntimeInfo? = null,
    val existingRuntimes: List<RuntimeInfo> = emptyList(),
    val ntfyNotifiedRuntime: String = "",
    val ntfyLastResult: NtfyResult? = null,
    val logs: List<LogEntry> = emptyList(),
) {
    fun toJson(): JSONObject {
        val arr = JSONArray()
        targets.forEach { arr.put(it.toJson()) }
        val ex = JSONArray()
        existingRuntimes.forEach { ex.put(it.toJson()) }
        val logsArr = JSONArray()
        logs.forEach { logsArr.put(it.toJson()) }
        return JSONObject()
            .put("mode", mode)
            .put("running", running)
            .put("phase", phase.name)
            .put("round", round)
            .put("totalAttempts", totalAttempts)
            .put("requestPending", requestPending)
            .put("nextRequestAt", nextRequestAt)
            .put("roundAttempts", roundAttempts)
            .put("roundMaxAttempts", roundMaxAttempts)
            .put("intervalSec", intervalSec)
            .put("roundPauseSec", roundPauseSec)
            .put("maxRounds", maxRounds)
            .put("maxDurationSec", maxDurationSec)
            .put("policy", policy)
            .put("targets", arr)
            .put("activeTarget", activeTarget?.toJson() ?: JSONObject.NULL)
            .put("startedAt", startedAt)
            .put("updatedAt", updatedAt)
            .put("finishedAt", finishedAt)
            .put("statusText", statusText)
            .put("lastError", lastError)
            .put("acquiredRuntime", acquiredRuntime?.toJson() ?: JSONObject.NULL)
            .put("existingRuntimes", ex)
            .put("ntfyNotifiedRuntime", ntfyNotifiedRuntime)
            .put("ntfyLastResult", ntfyLastResult?.toJson() ?: JSONObject.NULL)
            .put("logs", logsArr)
    }

    companion object {
        fun fromJson(o: JSONObject?): WatcherState {
            if (o == null) return WatcherState()
            val phase = try {
                Phase.valueOf(o.optString("phase", "IDLE"))
            } catch (_: Exception) {
                Phase.IDLE
            }
            val targets = mutableListOf<TargetSpec>()
            o.optJSONArray("targets")?.let { arr ->
                for (i in 0 until arr.length()) TargetSpec.fromJson(arr.optJSONObject(i))?.let { targets.add(it) }
            }
            val existing = mutableListOf<RuntimeInfo>()
            o.optJSONArray("existingRuntimes")?.let { arr ->
                for (i in 0 until arr.length()) RuntimeInfo.fromJson(arr.optJSONObject(i))?.let { existing.add(it) }
            }
            val logs = mutableListOf<LogEntry>()
            o.optJSONArray("logs")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { logs.add(LogEntry.fromJson(it)) }
            }
            return WatcherState(
                mode = o.optString("mode", "watcher"),
                running = o.optBoolean("running", false),
                phase = phase,
                round = o.optInt("round", 0),
                totalAttempts = o.optInt("totalAttempts", 0),
                requestPending = o.optBoolean("requestPending", false),
                nextRequestAt = o.optLong("nextRequestAt", 0L),
                roundAttempts = o.optInt("roundAttempts", 0),
                roundMaxAttempts = o.optInt("roundMaxAttempts", 0),
                intervalSec = o.optInt("intervalSec", 30),
                roundPauseSec = o.optInt("roundPauseSec", 60),
                maxRounds = o.optInt("maxRounds", 0),
                maxDurationSec = o.optInt("maxDurationSec", 86400),
                policy = o.optString("policy", ""),
                targets = targets,
                activeTarget = TargetSpec.fromJson(o.optJSONObject("activeTarget")),
                startedAt = o.optLong("startedAt", 0L),
                updatedAt = o.optLong("updatedAt", 0L),
                finishedAt = o.optLong("finishedAt", 0L),
                statusText = o.optString("statusText", ""),
                lastError = o.optString("lastError", ""),
                acquiredRuntime = RuntimeInfo.fromJson(o.optJSONObject("acquiredRuntime")),
                existingRuntimes = existing,
                ntfyNotifiedRuntime = o.optString("ntfyNotifiedRuntime", ""),
                ntfyLastResult = NtfyResult.fromJson(o.optJSONObject("ntfyLastResult")),
                logs = logs,
            )
        }
    }
}

data class EligibleResult(
    val eligible: List<TargetSpec>,
    val skipped: List<Pair<TargetSpec, List<String>>>,
)

fun resolveEligibleTargets(targets: List<TargetSpec>, availableSpecs: List<RuntimeSpec>): EligibleResult {
    val eligible = mutableListOf<TargetSpec>()
    val skipped = mutableListOf<Pair<TargetSpec, List<String>>>()
    for (t in targets) {
        val exact = availableSpecs.any {
            it.eligible && it.variant == t.variant && it.accelerator == t.accelerator && it.shape == t.shape
        }
        if (exact) {
            eligible.add(t)
        } else {
            val otherShapes = availableSpecs.filter {
                it.eligible && it.variant == t.variant && it.accelerator == t.accelerator
            }.map { it.shape }
            skipped.add(t to otherShapes)
        }
    }
    return EligibleResult(eligible, skipped)
}

fun matchesTargetSpec(rt: RuntimeInfo, targets: List<TargetSpec>): Boolean {
    val acc = rt.accelerator.uppercase()
    val shape = rt.shape.uppercase()
    val variant = rt.variant.uppercase()
    return targets.any {
        it.accelerator == acc && it.shape == shape && (variant.isEmpty() || it.variant == variant)
    }
}
