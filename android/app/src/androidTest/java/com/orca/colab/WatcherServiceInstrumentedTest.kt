package com.orca.colab

import android.app.NotificationManager
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.orca.colab.auth.OAuthException
import com.orca.colab.auth.OAuthManager
import com.orca.colab.data.ConfigStore
import com.orca.colab.data.OAuthClient
import com.orca.colab.data.Phase
import com.orca.colab.data.SecureStore
import com.orca.colab.data.WatcherState
import com.orca.colab.watcher.Notifications
import com.orca.colab.watcher.WatcherService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.runBlocking

@RunWith(AndroidJUnit4::class)
class WatcherServiceInstrumentedTest {
    @Test
    fun interruptedCreateIsLockedAfterAppInitialization() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(AppGraph.stateStore.load() == WatcherState())
        try {
            AppGraph.stateStore.save(WatcherState(running = true, phase = Phase.PRIMARY, requestPending = true))
            AppGraph.init(context)
            val restored = AppGraph.stateStore.load()
            assertFalse(restored.running)
            assertTrue(restored.requestPending)
            assertEquals(Phase.UNCONFIRMED, restored.phase)
        } finally {
            AppGraph.stateStore.clear()
            AppGraph.reloadState()
        }
    }

    @Test
    fun foregroundServiceStartsWithSpecialUseTypeAndStopsCleanlyOnMissingOAuth() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.executeShellCommand(
            "pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS"
        ).close()

        Notifications.ensureChannels(context)
        val nm = context.getSystemService(NotificationManager::class.java)!!
        assertNotNull(nm.getNotificationChannel(Notifications.CHANNEL_STATUS))
        assertNotNull(nm.getNotificationChannel(Notifications.CHANNEL_ALERTS))

        // Use an isolated install. A synthetic legacy client prevents silent Play Services grants.
        check(AppGraph.configStore.loadClient() == null && AppGraph.configStore.loadToken() == null)
        check(AppGraph.stateStore.load() == WatcherState())
        AppGraph.configStore.saveClient(OAuthClient("fixture.invalid", ""))
        try {
            check(AppGraph.auth.isLegacyDesktopClient())
            verifyServiceStopsWithoutToken(context)
        } finally {
            AppGraph.configStore.saveClient(null)
            AppGraph.stateStore.clear()
        }
    }

    private fun verifyServiceStopsWithoutToken(context: android.content.Context) {
        val start = Intent(context, WatcherService::class.java).setAction(WatcherService.ACTION_START)
        ContextCompat.startForegroundService(context, start)

        var observed = AppGraph.stateStore.load()
        val deadline = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < deadline) {
            observed = AppGraph.stateStore.load()
            if (!observed.running && observed.phase != Phase.IDLE) break
            Thread.sleep(250)
        }

        // FGS type specialUse + FOREGROUND_SERVICE_SPECIAL_USE permission must be accepted on Android 15+/17.
        assertTrue(
            "statusText was: ${observed.statusText}",
            !observed.statusText.contains("前台服务启动失败")
        )
        // Engine ran inside the real Android runtime and stopped cleanly at OAuth precondition (0 CU, zero network create).
        assertEquals(Phase.ERROR, observed.phase)
        assertFalse(observed.running)
        assertTrue(
            "statusText was: ${observed.statusText}",
            observed.statusText.contains("Google 授权") || observed.statusText.contains("尚未授权")
        )

        // Alarm and vibration entry points execute without throwing on device/emulator.
        AppGraph.alarm.play()
        AppGraph.alarm.stop()
    }

    @Test
    fun androidAuthorizationModeFailsSafelyFromBackgroundContextWhenGrantNeedsUser() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ConfigStore(SecureStore(context))
        val oldClient = store.loadClient()
        val oldToken = store.loadToken()
        try {
            store.saveClient(OAuthClient("fake.apps.googleusercontent.com", "", "demo", android = true))
            store.saveToken(null)
            val manager = OAuthManager(store, AppGraph.httpClient, context)
            try {
                manager.headers(false)
                fail("expected OAuthException when Play Services requires user resolution")
            } catch (e: OAuthException) {
                val msg = e.message.orEmpty()
                assertTrue(
                    "unexpected message: $msg",
                    msg.contains("重新登录") || msg.contains("Google 授权失败") || msg.contains("Google 授权调用失败")
                )
            }
        } finally {
            store.saveClient(oldClient)
            store.saveToken(oldToken)
        }
    }

    @Test
    fun androidHttpClientFactoryReachesColabViaHttpConnectProxy() {
        // Emulator NAT does not traverse the host TUN, so this check needs a proxy the emulator can reach.
        // Supply it explicitly: -Pandroid.testInstrumentationRunnerArguments.proxyUrl=http://<host-lan-ip>:<port>
        val proxyUrl = androidx.test.platform.app.InstrumentationRegistry
            .getArguments()
            .getString("proxyUrl")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        org.junit.Assume.assumeTrue("proxyUrl argument not supplied; skipping proxy reachability check", proxyUrl != null)
        val client = com.orca.colab.network.HttpClientFactory.create { requireNotNull(proxyUrl) }
            .newBuilder()
            .callTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        val req = okhttp3.Request.Builder()
            .url("https://colaboratory.googleapis.com/v1beta/runtimes")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            // Reaching Google via CONNECT + TLS through our production factory returns 401 (0 CU).
            assertEquals(401, resp.code)
        }
    }
}
