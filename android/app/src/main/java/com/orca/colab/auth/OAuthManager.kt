package com.orca.colab.auth

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.orca.colab.data.COLAB_SCOPE
import com.orca.colab.data.ConfigStore
import com.orca.colab.data.OAUTH_AUTH_ENDPOINT
import com.orca.colab.data.OAUTH_TOKEN_ENDPOINT
import com.orca.colab.data.OAuthClient
import com.orca.colab.data.Token
import com.orca.colab.network.AuthProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

class OAuthException(message: String) : Exception(message)

object Pkce {
    private val random = SecureRandom()

    fun generateVerifier(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun generateState(): String {
        val bytes = ByteArray(24)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    fun buildAuthUrl(
        clientId: String,
        redirectUri: String,
        state: String,
        challenge: String,
        scope: String = "openid https://www.googleapis.com/auth/userinfo.email $COLAB_SCOPE",
    ): String {
        fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
        return OAUTH_AUTH_ENDPOINT + "?" + listOf(
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "scope" to scope,
            "access_type" to "offline",
            "prompt" to "consent",
            "state" to state,
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
        ).joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
    }
}

class OAuthManager(
    private val store: ConfigStore,
    private val http: OkHttpClient,
    private val appContext: Context,
    private val clock: () -> Long = System::currentTimeMillis,
) : AuthProvider {
    private val refreshMutex = Mutex()

    /**
     * Android client-side AuthorizationClient resolves the registered Android OAuth client
     * from package name + signing SHA-1 via Google Play Services; no JSON import is required.
     * Only an explicitly imported legacy Desktop client needs a stored client record.
     */
    fun activeClient(): OAuthClient? = store.loadClient()?.takeUnless { it.android }

    fun isLegacyDesktopClient(): Boolean = activeClient() != null

    fun isClientConfigured(): Boolean = true

    fun isAuthorized(): Boolean = store.loadToken() != null

    suspend fun login(context: Context): String {
        val legacy = activeClient()
        return if (legacy != null) loginDesktop(context, legacy) else loginAndroid(context)
    }

    private suspend fun loginAndroid(activity: Context): String {
        val authClient = Identity.getAuthorizationClient(activity)
        val first = awaitTask(authClient.authorize(androidRequest()))
        val result = if (first.hasResolution()) {
            val host = activity as? AuthorizationHost
                ?: throw OAuthException("需要前台界面完成 Google 授权，请在应用内重试")
            val pending = first.pendingIntent ?: throw OAuthException("授权结果缺少待处理的授权界面")
            val data = withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<Intent?> { cont ->
                    host.launchAuthorization(pending) { intent ->
                        if (cont.isActive) cont.resume(intent)
                    }
                }
            }
            if (data == null) throw OAuthException("已取消 Google 授权")
            try {
                authClient.getAuthorizationResultFromIntent(data)
            } catch (e: ApiException) {
                throw OAuthException(androidAuthError(e))
            }
        } else {
            first
        }
        if (result.hasResolution()) throw OAuthException("Google 授权尚未完成，请重试")
        val granted = result.grantedScopes.orEmpty()
        if (granted.isNotEmpty() && !granted.contains(COLAB_SCOPE)) {
            throw OAuthException("未授予 Colab API 权限（colaboratory scope）")
        }
        saveAndroidToken(result)
        return "Google 授权成功（Android 原生 AuthorizationClient）"
    }

    private suspend fun loginDesktop(context: Context, client: OAuthClient): String = withContext(Dispatchers.IO) {
        val verifier = Pkce.generateVerifier()
        val state = Pkce.generateState()
        val server = LoopbackServer()
        val port = server.start()
        val redirect = "http://127.0.0.1:$port/callback"
        try {
            val url = Pkce.buildAuthUrl(client.clientId, redirect, state, Pkce.challenge(verifier))
            withContext(Dispatchers.Main) { launchBrowser(context, url) }
            val code = server.awaitCode(state, 300_000L)
            val result = exchange(
                client,
                mapOf(
                    "code" to code,
                    "redirect_uri" to redirect,
                    "code_verifier" to verifier,
                    "grant_type" to "authorization_code",
                )
            )
            val scope = result.optString("scope")
            if (scope.isNotBlank() && !scope.split(" ").contains(COLAB_SCOPE)) {
                throw OAuthException("未授予 Colab API 权限（colaboratory scope）")
            }
            saveToken(client, result, null)
            "Google 授权成功"
        } finally {
            server.close()
        }
    }

    private fun launchBrowser(context: Context, url: String) {
        try {
            CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, Uri.parse(url))
        } catch (_: ActivityNotFoundException) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    override suspend fun headers(forceRefresh: Boolean): Map<String, String> {
        val legacy = activeClient()
        if (legacy == null) return androidHeaders(forceRefresh)
        val token = store.loadToken() ?: throw OAuthException("尚未授权 Google 账号，请先登录")
        if (token.clientId.isNotBlank() && token.clientId != legacy.clientId) {
            throw OAuthException("OAuth 客户端已变更，请重新授权")
        }
        var access = token.accessToken
        if (forceRefresh || access.isBlank() || clock() >= token.expiresAtMs) {
            access = refreshMutex.withLock {
                val latest = store.loadToken() ?: throw OAuthException("尚未授权 Google 账号，请先登录")
                if (!forceRefresh && latest.accessToken.isNotBlank() && clock() < latest.expiresAtMs) {
                    return@withLock latest.accessToken
                }
                if (latest.refreshToken.isBlank()) {
                    throw OAuthException("Token 已过期且缺少 refresh_token，请重新登录")
                }
                val result = exchange(
                    legacy,
                    mapOf(
                        "grant_type" to "refresh_token",
                        "refresh_token" to latest.refreshToken,
                    )
                )
                saveToken(legacy, result, latest.refreshToken)
            }
        }
        return buildHeaders(legacy, access)
    }

    override suspend fun invalidateRejectedToken(authorization: String) {
        if (isLegacyDesktopClient()) return
        val rejected = authorization.removePrefix("Bearer ")
        refreshMutex.withLock {
            if (store.loadToken()?.accessToken != rejected) return
            val request = ClearTokenRequest.builder().setToken(rejected).build()
            awaitTask(Identity.getAuthorizationClient(appContext).clearToken(request))
            if (store.loadToken()?.accessToken == rejected) store.clearToken()
        }
    }

    private suspend fun androidHeaders(forceRefresh: Boolean): Map<String, String> {
        val token = store.loadToken()
        if (!forceRefresh && token != null && token.accessToken.isNotBlank() && clock() < token.expiresAtMs) {
            return buildHeaders(null, token.accessToken)
        }
        return refreshMutex.withLock {
            val latest = store.loadToken()
            if (!forceRefresh && latest != null && latest.accessToken.isNotBlank() && clock() < latest.expiresAtMs) {
                return@withLock buildHeaders(null, latest.accessToken)
            }
            // Client-side access: ask Play Services for a fresh access token without a backend server.
            // If the grant is still valid this succeeds silently; otherwise user action is required.
            val authClient = Identity.getAuthorizationClient(appContext)
            val result = awaitTask(authClient.authorize(androidRequest()))
            if (result.hasResolution() || result.accessToken.isNullOrBlank()) {
                throw OAuthException("Google 授权已失效或需要用户确认，请打开应用重新登录")
            }
            val access = saveAndroidToken(result)
            buildHeaders(null, access)
        }
    }

    private fun buildHeaders(client: OAuthClient?, access: String): Map<String, String> {
        val headers = mutableMapOf("Authorization" to "Bearer $access")
        if (client?.projectId?.isNotBlank() == true) headers["X-Goog-User-Project"] = client.projectId
        return headers
    }

    /**
     * Minimal Identity scope set matching the official Colab VS Code client's
     * REQUIRED_SCOPES (profile, email, colaboratory). Only basic identity
     * scopes are added; no Drive/Gmail or other data access is requested.
     */
    private fun androidRequest(): AuthorizationRequest =
        AuthorizationRequest.builder()
            .setRequestedScopes(
                listOf(
                    Scope("profile"),
                    Scope("email"),
                    Scope(COLAB_SCOPE),
                )
            )
            .build()

    private suspend fun <T> awaitTask(task: Task<T>): T = withContext(Dispatchers.IO) {
        try {
            Tasks.await(task, 30, TimeUnit.SECONDS)
        } catch (e: ApiException) {
            throw OAuthException(androidAuthError(e))
        } catch (e: Exception) {
            val cause = e.cause
            if (cause is ApiException) throw OAuthException(androidAuthError(cause))
            throw OAuthException("Google 授权调用失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun androidAuthError(e: ApiException): String {
        val hint = when (e.statusCode) {
            10 -> "；请确认已在同一 Cloud 项目创建 Android OAuth 客户端（包名 com.orca.colab + 当前签名 SHA-1）"
            12500 -> "；请确认 Android OAuth 客户端配置与签名一致"
            12501 -> "；用户取消授权"
            else -> ""
        }
        return "Google 授权失败（statusCode=${e.statusCode}）$hint"
    }

    private fun saveAndroidToken(result: AuthorizationResult): String {
        val access = result.accessToken?.takeIf { it.isNotBlank() }
            ?: throw OAuthException("Google 授权结果缺少 access_token")
        val params = result.tokenResponseParams
        val rawExpires = params?.get("expires_in") ?: params?.get("expiresIn")
        val expiresIn = rawExpires?.toString()?.toLongOrNull() ?: 0L
        val safeLifetime = if (expiresIn > 0) (expiresIn - 60).coerceAtLeast(0) else 3300L
        store.saveToken(
            Token(
                clientId = "",
                accessToken = access,
                refreshToken = "",
                expiresAtMs = clock() + safeLifetime * 1000L,
            )
        )
        return access
    }

    private fun exchange(client: OAuthClient, fields: Map<String, String>): JSONObject {
        val builder = FormBody.Builder().add("client_id", client.clientId)
        if (client.clientSecret.isNotBlank()) builder.add("client_secret", client.clientSecret)
        fields.forEach { (k, v) -> builder.add(k, v) }
        val body = builder.build()
        val request = Request.Builder()
            .url(OAUTH_TOKEN_ENDPOINT)
            .post(body)
            .build()
        val call = http.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
        call.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val json = try {
                JSONObject(text)
            } catch (_: Exception) {
                JSONObject()
            }
            if (!response.isSuccessful) {
                val code = json.optString("error")
                val suffix = if (code.isNotBlank()) " ($code)" else ""
                throw OAuthException("OAuth token 请求失败：HTTP ${response.code}$suffix")
            }
            return json
        }
    }

    private fun saveToken(client: OAuthClient, result: JSONObject, previousRefresh: String?): String {
        val access = result.optString("access_token")
        if (access.isBlank()) throw OAuthException("OAuth 响应缺少 access_token")
        val expiresIn = result.optLong("expires_in", 0L)
        val safeLifetime = if (expiresIn > 0) (expiresIn - 60).coerceAtLeast(0) else 0L
        val token = Token(
            clientId = client.clientId,
            accessToken = access,
            refreshToken = result.optString("refresh_token").ifBlank { previousRefresh.orEmpty() },
            expiresAtMs = clock() + safeLifetime * 1000L,
        )
        store.saveToken(token)
        return access
    }

    fun logout() {
        store.clearToken()
        // Clear only an explicitly imported legacy Desktop client; native Android mode has no stored client JSON.
        if (activeClient() != null) store.saveClient(null)
    }

}
