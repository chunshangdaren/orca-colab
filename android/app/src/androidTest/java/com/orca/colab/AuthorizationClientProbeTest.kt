package com.orca.colab

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class AuthorizationClientProbeTest {
    @Test
    fun probeColabScopeWithContextClient() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = Identity.getAuthorizationClient(context)
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/colaboratory")))
            .build()
        val outcome = try {
            val result = Tasks.await(client.authorize(request), 20, TimeUnit.SECONDS)
            // First run without a signed-in account/grant returns a resolution PendingIntent; with a cached
            // grant it returns an access token. Both are valid API responses for this probe.
            assertTrue(result.hasResolution() || !result.accessToken.isNullOrBlank())
            "OK hasResolution=${result.hasResolution()} hasAccessToken=${!result.accessToken.isNullOrBlank()} " +
                "grantedScopes=${result.grantedScopes} serverAuthCodePresent=${!result.serverAuthCode.isNullOrBlank()}"
        } catch (e: ApiException) {
            throw AssertionError("AuthorizationClient statusCode=${e.statusCode}", e)
        }
        android.util.Log.i("OrcaAuthProbe", "AUTH_PROBE_RESULT=$outcome")
        println("AUTH_PROBE_RESULT=$outcome")
    }
}
