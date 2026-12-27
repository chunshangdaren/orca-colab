package com.orca.colab

import com.orca.colab.data.Balance
import com.orca.colab.data.Phase
import com.orca.colab.data.RuntimeInfo
import com.orca.colab.data.RuntimeSpec
import com.orca.colab.data.TargetSpec
import com.orca.colab.data.WatcherConfig
import com.orca.colab.data.WatcherState
import com.orca.colab.network.BalanceParser
import com.orca.colab.network.ColabException
import com.orca.colab.network.ColabFailure
import com.orca.colab.network.ColabGateway
import com.orca.colab.network.ErrorClassifier
import com.orca.colab.network.OperationResult
import com.orca.colab.notify.NtfyPayload
import com.orca.colab.notify.Notifier
import com.orca.colab.data.NtfyResult
import com.orca.colab.util.Sanitize
import com.orca.colab.watcher.WatcherEngine
import com.orca.colab.watcher.WatcherListener
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeApi : ColabGateway {
    var listCalls = 0
    var specCalls = 0
    var createCalls = 0
    val createBodies = mutableListOf<TargetSpec>()
    val deleted = mutableListOf<String>()
    var runtimesResponses: ArrayDeque<List<RuntimeInfo>> = ArrayDeque()
    var specsResult: List<RuntimeSpec> = listOf(
        RuntimeSpec("VARIANT_GPU", "G4", "SHAPE_STANDARD", true),
        RuntimeSpec("VARIANT_GPU", "A100", "SHAPE_HIGHMEM", false),
        RuntimeSpec("VARIANT_GPU", "A100", "SHAPE_STANDARD", true),
    )
    val createQueue: ArrayDeque<Any> = ArrayDeque()
    val opResults: ArrayDeque<OperationResult> = ArrayDeque()

    override suspend fun checkAuth() = Unit
    override suspend fun getSubscription(): String = "SUBSCRIPTION_TIER_FREE"
    override suspend fun listRuntimes(): List<RuntimeInfo> {
        listCalls++
        if (runtimesResponses.size > 1) return runtimesResponses.removeFirst()
        return runtimesResponses.firstOrNull() ?: emptyList()
    }
    override suspend fun getSpecs(): List<RuntimeSpec> {
        specCalls++
        return specsResult
    }
    override suspend fun createRuntime(spec: TargetSpec, runtimeId: String): OperationResult {
        createCalls++
        createBodies.add(spec)
        val next = if (createQueue.isEmpty()) throw AssertionError("unexpected extra create call") else createQueue.removeFirst()
        if (next is Exception) throw next
        return next as OperationResult
    }
    override suspend fun getOperation(name: String): OperationResult =
        if (opResults.isEmpty()) OperationResult(name, true, null, null) else opResults.removeFirst()
    override suspend fun deleteRuntime(name: String) { deleted.add(name) }
    override suspend fun getBalance(): Balance = Balance(100.0, 1.0, 0.0)
}

class FakeNotifier : Notifier {
    val events = mutableListOf<String>()
    override suspend fun send(
        config: WatcherConfig,
        event: String,
        title: String,
        message: String,
        priority: Int,
        tags: List<String>,
    ): NtfyResult {
        events.add(event)
        return NtfyResult(ok = true, status = 200, attempt = 1)
    }
}

class Collector : WatcherListener {
    val states = mutableListOf<WatcherState>()
    var acquired = 0
    override suspend fun onState(state: WatcherState) { states.add(state) }
    override suspend fun onAcquired(state: WatcherState, runtime: RuntimeInfo) { acquired++ }
}

class EngineTest {
    private val rt = RuntimeInfo("runtimes/abc", "abc", "example.com", "VARIANT_GPU", "G4", "SHAPE_STANDARD")

    @Test
    fun errorClassifier_matchesWatcherSemantics() {
        val rate = ErrorClassifier.fromHttp(429, JSONObject().put("message", "Too many requests"), "7", 1000)
        assertTrue(rate.rateLimit)
        assertFalse(rate.fatal)
        assertEquals(7000L, rate.retryAfterMs)

        val fatal = ErrorClassifier.fromHttp(403, JSONObject().put("message", "PERMISSION_DENIED billing"), null, 0)
        assertTrue(fatal.fatal)
        assertFalse(fatal.capacity)

        val cap = ErrorClassifier.fromHttp(400, JSONObject().put("code", 8).put("message", "RESOURCE_EXHAUSTED: insufficient capacity"), null, 0)
        assertTrue(cap.capacity)
        assertFalse(cap.rateLimit)
        assertFalse(cap.fatal)
    }

    @Test
    fun balanceParser_supportsAntiXssiAndArrayAndObject() {
        assertEquals(677.5, BalanceParser.parse(")]}'\n[677.5, 0, 1]") .balance!!, 0.001)
        assertEquals(12.0, BalanceParser.parse("{\"paidComputeUnitsBalance\":\"12\"}").balance!!, 0.001)
    }

    @Test
    fun existingTargetRuntime_stopsWithoutCreate() = runTest {
        val api = FakeApi().apply { runtimesResponses.add(listOf(rt)) }
        val notifier = FakeNotifier()
        val result = WatcherEngine(api, notifier).run(WatcherConfig(), WatcherState(), false, Collector())
        assertEquals(Phase.ACQUIRED, result.phase)
        assertEquals(0, api.createCalls)
        assertEquals(listOf("gpu_acquired"), notifier.events)
    }

    @Test
    fun existingNonTargetRuntime_blocksDuplicateByDefault() = runTest {
        val other = rt.copy(name = "runtimes/other", accelerator = "L4")
        val api = FakeApi().apply { runtimesResponses.add(listOf(other)) }
        val result = WatcherEngine(api, FakeNotifier()).run(WatcherConfig(), WatcherState(), false, Collector())
        assertEquals(Phase.EXISTING, result.phase)
        assertEquals(0, api.createCalls)
    }

    @Test
    fun ineligibleShapeSkippedAnd429BackoffHonorsRetryAfter() = runTest {
        var now = 0L
        val api = FakeApi().apply {
            createQueue.add(ColabException(ColabFailure(429, "rate limit", fatal = false, capacity = false, rateLimit = true, retryAfterMs = 60_000)))
            createQueue.add(OperationResult("operations/1", done = false, null, null))
            opResults.add(OperationResult("operations/1", done = true, error = null, runtime = rt))
        }
        val cfg = WatcherConfig(targets = listOf(TargetSpec(accelerator = "A100", shape = "SHAPE_HIGHMEM", attempts = 1), TargetSpec(accelerator = "G4", attempts = 2)))
        val engine = WatcherEngine(api, FakeNotifier(), clock = { now }, sleep = { ms -> now += ms }, opPollMs = 10)
        val result = engine.run(cfg, WatcherState(), false, Collector())
        assertEquals(Phase.ACQUIRED, result.phase)
        // A100/HIGHMEM is ineligible on account (only STANDARD), so skipped without create; 429 on G4 honored retry-after.
        assertEquals(2, api.createCalls)
        assertTrue(now >= 60_000L)
    }

    @Test
    fun lostCreateResponse_marksUnconfirmedAndBlocksRestartWithoutAck() = runTest {
        val api = FakeApi().apply { createQueue.add(ColabException(ColabFailure(503, "unavailable", fatal = false, capacity = false, rateLimit = false))) }
        val engine = WatcherEngine(api, FakeNotifier())
        val first = engine.run(WatcherConfig(targets = listOf(TargetSpec(attempts = 1))), WatcherState(), false, Collector())
        assertEquals(Phase.UNCONFIRMED, first.phase)
        assertTrue(first.requestPending)

        val api2 = FakeApi()
        val second = engine.run(WatcherConfig(), first, ackUnconfirmed = false, listener = Collector())
        assertEquals(Phase.UNCONFIRMED, second.phase)
        assertEquals(0, api2.createCalls)
        assertEquals(1, api.createCalls)
    }

    @Test
    fun deadlineDuringBackoffPreventsFallbackCreate() = runTest {
        var now = 0L
        val api = FakeApi().apply {
            createQueue.add(ColabException(ColabFailure(400, "capacity", false, true, false)))
        }
        val cfg = WatcherConfig(maxDurationSec = 1, targets = listOf(
            TargetSpec(attempts = 1), TargetSpec(accelerator = "A100", attempts = 1)
        ))
        val result = WatcherEngine(api, FakeNotifier(), clock = { now }, sleep = { now += it })
            .run(cfg, WatcherState(), false, Collector())
        assertEquals(1, api.createCalls)
        assertEquals(Phase.DEADLINE, result.phase)
        assertFalse(result.requestPending)
    }

    @Test
    fun deadlineWhileSavingMarkerPreventsCreate() = runTest {
        var now = 0L
        val api = FakeApi()
        val listener = object : WatcherListener {
            override suspend fun onState(state: WatcherState) {
                if (state.requestPending) now = 1000L
            }
            override suspend fun onAcquired(state: WatcherState, runtime: RuntimeInfo) = Unit
        }
        val result = WatcherEngine(api, FakeNotifier(), clock = { now })
            .run(WatcherConfig(maxDurationSec = 1), WatcherState(), false, listener)
        assertEquals(0, api.createCalls)
        assertEquals(Phase.DEADLINE, result.phase)
        assertFalse(result.requestPending)
    }

    @Test
    fun http4xxClearsPendingInsteadOfUnconfirmed() = runTest {
        val api = FakeApi().apply {
            createQueue.add(ColabException(ColabFailure(429, "too many", fatal = false, capacity = false, rateLimit = true)))
            createQueue.add(OperationResult("operations/ok", done = true, null, rt))
        }
        val cfg = WatcherConfig(intervalSec = 15, targets = listOf(TargetSpec(attempts = 2)))
        val result = WatcherEngine(api, FakeNotifier(), sleep = { }).run(cfg, WatcherState(), false, Collector())
        assertEquals(Phase.ACQUIRED, result.phase)
        assertFalse(result.requestPending)
        assertEquals(2, api.createCalls)
    }

    @Test
    fun ntfyValidationAndSanitize() {
        assertEquals(null, NtfyPayload.validateServer("https://ntfy.sh"))
        assertTrue(NtfyPayload.validateServer("https://user:pass@ntfy.sh")!!.contains("凭据"))
        assertTrue(NtfyPayload.validateServer("ftp://ntfy.sh") != null)

        val clean = Sanitize.message("Authorization: Bearer ya29.ABCDEF123 token=secret-xyz")
        assertFalse(clean.contains("ya29.ABCDEF"))
        assertFalse(clean.contains("secret-xyz"))
        val raw = """Authorization: Bearer opaque.demo {"access_token":"opaque2","password":"opaque3"}"""
        assertFalse(Sanitize.message(raw).contains("opaque"))
    }

    @Test
    fun oauthClientJsonDetectsAndroidAndDesktop() {
        val android = com.orca.colab.data.OAuthClient.parseClientJson(
            "{\"installed\":{\"client_id\":\"123.apps.googleusercontent.com\",\"project_id\":\"demo\",\"android_info\":{\"package_name\":\"com.orca.colab\"}}}"
        )
        assertTrue(android.android)
        assertEquals("demo", android.projectId)
        val desktop = com.orca.colab.data.OAuthClient.parseClientJson(
            "{\"installed\":{\"client_id\":\"abc.apps.googleusercontent.com\",\"client_secret\":\"fake-secret\",\"project_id\":\"demo\"}}"
        )
        assertFalse(desktop.android)
        assertEquals("fake-secret", desktop.clientSecret)
    }

    @Test
    fun pkceMatchesRfc7636Vector() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            com.orca.colab.auth.Pkce.challenge(verifier)
        )
    }

    @Test
    fun statePersistenceRoundTrip() {
        val s = WatcherState(running = false, phase = Phase.ACQUIRED, acquiredRuntime = rt, requestPending = false, logs = listOf(com.orca.colab.data.LogEntry(1L, "info", "ok")))
        val restored = WatcherState.fromJson(s.toJson())
        assertEquals(s.phase, restored.phase)
        assertEquals("runtimes/abc", restored.acquiredRuntime?.name)
    }
}
