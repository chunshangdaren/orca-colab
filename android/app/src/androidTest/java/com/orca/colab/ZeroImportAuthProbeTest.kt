package com.orca.colab

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import com.orca.colab.auth.OAuthManager
import com.orca.colab.data.COLAB_SCOPE
import com.orca.colab.data.ConfigStore
import com.orca.colab.data.OAuthClient
import com.orca.colab.data.SecureStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ZeroImportAuthProbeTest {
    @Test
    fun freshInstallWithoutClientJsonCanUseBuiltInAndroidAuthorizationClient() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ConfigStore(SecureStore(context))
        val oldClient = store.loadClient()
        val oldToken = store.loadToken()
        try {
            // Simulate a fresh install: no imported OAuth JSON, no stored token.
            store.saveClient(null)
            store.saveToken(null)

            // Verify the native client itself responds to the Colab scope without any app-side client JSON.
            val native = Identity.getAuthorizationClient(context)
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/colaboratory")))
                .build()
            val result = Tasks.await(native.authorize(request), 20, TimeUnit.SECONDS)
            assertTrue("expected resolution or token", result.hasResolution() || !result.accessToken.isNullOrBlank())

            // Official Colab VS Code REQUIRED_SCOPES parity check (no extra data scopes).
            val parity = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope("profile"), Scope("email"), Scope(COLAB_SCOPE)))
                .build()
            val parityResult = Tasks.await(native.authorize(parity), 20, TimeUnit.SECONDS)
            assertTrue(
                "expected resolution or token with profile+email+colaboratory",
                parityResult.hasResolution() || !parityResult.accessToken.isNullOrBlank()
            )

            // The app's own auth entry point reaches Google Play Services with no JSON import.
            val manager = OAuthManager(store, AppGraph.httpClient, context)
            assertEquals(true, manager.isClientConfigured())
            assertEquals(false, manager.isLegacyDesktopClient())
            try {
                kotlinx.coroutines.runBlocking { manager.headers(false) }
                fail("expected OAuthException when user consent is needed")
            } catch (e: com.orca.colab.auth.OAuthException) {
                assertTrue(e.message.orEmpty().contains("Google 授权"))
            }
        } catch (e: ApiException) {
            throw AssertionError("Zero-import authorization statusCode=${e.statusCode}", e)
        } finally {
            store.saveClient(oldClient)
            store.saveToken(oldToken)
        }
    }
}
