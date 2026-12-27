package com.orca.colab.network

import com.orca.colab.data.Balance
import com.orca.colab.data.COLAB_API_BASE
import com.orca.colab.data.COLAB_BALANCE_URL
import com.orca.colab.data.RuntimeInfo
import com.orca.colab.data.RuntimeSpec
import com.orca.colab.data.TargetSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

interface AuthProvider {
    suspend fun headers(forceRefresh: Boolean = false): Map<String, String>
    suspend fun invalidateRejectedToken(authorization: String) = Unit
}

data class OperationResult(
    val name: String,
    val done: Boolean,
    val error: ColabFailure?,
    val runtime: RuntimeInfo?,
)

interface ColabGateway {
    suspend fun checkAuth()
    suspend fun getSubscription(): String?
    suspend fun listRuntimes(): List<RuntimeInfo>
    suspend fun getSpecs(): List<RuntimeSpec>
    suspend fun createRuntime(spec: TargetSpec, runtimeId: String): OperationResult
    suspend fun getOperation(name: String): OperationResult
    suspend fun deleteRuntime(name: String)
    suspend fun getBalance(): Balance
}

class ColabApi(
    private val http: OkHttpClient,
    private val auth: AuthProvider,
    private val clock: () -> Long = System::currentTimeMillis,
) : ColabGateway {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    override suspend fun checkAuth() {
        withContext(Dispatchers.IO) { auth.headers(false) }
    }

    override suspend fun getSubscription(): String? = withContext(Dispatchers.IO) {
        val data = colabJson("/v1beta/subscription", null)
        data.optString("tier").takeIf { it.isNotBlank() }
    }

    override suspend fun listRuntimes(): List<RuntimeInfo> = withContext(Dispatchers.IO) {
        val data = colabJson("/v1beta/runtimes", null)
        val arr = data.optJSONArray("runtimes") ?: return@withContext emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { add(RuntimeInfo.parsePublic(it)) }
            }
        }
    }

    override suspend fun getSpecs(): List<RuntimeSpec> = withContext(Dispatchers.IO) {
        val data = colabJson("/v1beta/runtimespecs", null)
        val arr = data.optJSONArray("runtimeSpecs") ?: return@withContext emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val key = item.optJSONObject("key") ?: JSONObject()
                add(
                    RuntimeSpec(
                        variant = key.optString("variant"),
                        accelerator = key.optString("accelerator"),
                        shape = key.optString("shape"),
                        eligible = item.optBoolean("eligible", false),
                    )
                )
            }
        }
    }

    override suspend fun createRuntime(spec: TargetSpec, runtimeId: String): OperationResult =
        withContext(Dispatchers.IO) {
            val cleanRuntime = runtimeId.trim()
            var path = "/v1beta/runtimes"
            if (cleanRuntime.isNotEmpty()) {
                val encoded = URLEncoder.encode(cleanRuntime, "UTF-8")
                path += "?runtimeId=$encoded&requestId=${UUID.randomUUID()}"
            }
            val body = JSONObject().put(
                "runtimeSpec",
                JSONObject()
                    .put("variant", spec.variant)
                    .put("accelerator", spec.accelerator)
                    .put("shape", spec.shape)
            )
            parseOperation(colabJson(path, body))
        }

    override suspend fun getOperation(name: String): OperationResult = withContext(Dispatchers.IO) {
        val clean = name.trim().removePrefix("/")
        if (!Regex("^operations/[A-Za-z0-9._~%-]+$").matches(clean)) {
            throw IllegalArgumentException("无效的 Colab operation 名称")
        }
        parseOperation(colabJson("/v1/$clean", null))
    }

    override suspend fun deleteRuntime(name: String) {
        withContext(Dispatchers.IO) {
            val clean = name.trim().removePrefix("/")
            if (!Regex("^runtimes/[A-Za-z0-9._~-]+$").matches(clean)) {
                throw IllegalArgumentException("无效的 runtime 名称")
            }
            colabJson("/v1beta/$clean", null, method = "DELETE")
        }
    }

    override suspend fun getBalance(): Balance = withContext(Dispatchers.IO) {
        var forceRefresh = false
        var lastFailure: ColabFailure? = null
        for (attempt in 0..1) {
            val headers = auth.headers(forceRefresh)
            val builder = Request.Builder()
                .url(COLAB_BALANCE_URL)
                .get()
                .header("Accept", "application/json")
                .header("X-Colab-Client-Agent", "colab-cli")
                .header("X-Colab-Tunnel", "Google")
            headers.forEach { (k, v) -> builder.header(k, v) }
            val client = http.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
            client.newCall(builder.build()).execute().use { response ->
                val text = response.body.string()
                if (response.isSuccessful) {
                    return@withContext BalanceParser.parse(text)
                }
                val failure = ErrorClassifier.fromHttp(
                    response.code,
                    parseErrorObject(text),
                    response.header("Retry-After"),
                    clock(),
                )
                lastFailure = failure
                if (response.code == 401 && attempt == 0 && !forceRefresh) {
                    headers["Authorization"]?.let { auth.invalidateRejectedToken(it) }
                    forceRefresh = true
                    return@use
                }
                throw ColabException(failure)
            }
        }
        throw ColabException(lastFailure ?: ColabFailure(0, "余额查询失败", false, false, false))
    }

    private suspend fun colabJson(pathOrUrl: String, body: JSONObject?, method: String? = null): JSONObject {
        val url = if (pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://")) {
            pathOrUrl
        } else {
            COLAB_API_BASE + pathOrUrl
        }
        var forceRefresh = false
        var lastFailure: ColabFailure? = null
        for (attempt in 0..1) {
            val headers = auth.headers(forceRefresh)
            val verb = method ?: if (body != null) "POST" else "GET"
            val reqBody = body?.let {
                val bytes = it.toString().toByteArray()
                // Only a confirmed 401 may lead to a fresh POST. Never replay an uncertain create.
                object : RequestBody() {
                    override fun contentType() = jsonMedia
                    override fun contentLength() = bytes.size.toLong()
                    override fun isOneShot() = true
                    override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
                }
            }
            val builder = Request.Builder().url(url).method(verb, reqBody)
            headers.forEach { (k, v) -> builder.header(k, v) }
            if (body != null) builder.header("Content-Type", "application/json; charset=utf-8")
            val client = http.newBuilder().callTimeout(30, TimeUnit.SECONDS).build()
            client.newCall(builder.build()).execute().use { response ->
                val text = response.body.string()
                if (response.isSuccessful) {
                    if (text.isBlank()) return JSONObject()
                    return try {
                        JSONObject(text)
                    } catch (_: Exception) {
                        throw IllegalStateException("Colab API 返回了非 JSON 响应")
                    }
                }
                val failure = ErrorClassifier.fromHttp(
                    response.code,
                    parseErrorObject(text),
                    response.header("Retry-After"),
                    clock(),
                )
                lastFailure = failure
                if (response.code == 401 && attempt == 0 && !forceRefresh) {
                    headers["Authorization"]?.let { auth.invalidateRejectedToken(it) }
                    forceRefresh = true
                } else {
                    throw ColabException(failure)
                }
            }
        }
        throw ColabException(lastFailure ?: ColabFailure(0, "Colab API 请求失败", false, false, false))
    }

    private fun parseErrorObject(text: String): JSONObject? {
        if (text.isBlank()) return null
        return try {
            JSONObject(text).optJSONObject("error")
        } catch (_: Exception) {
            null
        }
    }

    private fun parseOperation(o: JSONObject): OperationResult {
        val name = o.optString("name").removePrefix("/")
        val done = o.optBoolean("done", false)
        val errorObj = o.optJSONObject("error")
        val error = errorObj?.let {
            ErrorClassifier.fromOperation(it.optInt("code", 0), it, clock())
        }
        val response = o.optJSONObject("response")
        val rtObj = response?.optJSONObject("runtime")
            ?: response?.takeIf { it.optString("name").startsWith("runtimes/") }
        val runtime = rtObj?.let { RuntimeInfo.parsePublic(it) }
        return OperationResult(name = name, done = done, error = error, runtime = runtime)
    }
}
