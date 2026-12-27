package com.orca.colab

import android.app.Application
import android.content.Context
import com.orca.colab.auth.OAuthManager
import com.orca.colab.data.ConfigStore
import com.orca.colab.data.SecureStore
import com.orca.colab.data.Phase
import com.orca.colab.data.StateStore
import com.orca.colab.data.WatcherConfig
import com.orca.colab.data.WatcherState
import com.orca.colab.network.ColabApi
import com.orca.colab.network.HttpClientFactory
import com.orca.colab.notify.NtfyNotifier
import com.orca.colab.watcher.AlarmPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class OrcaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppGraph.init(this)
    }
}

object AppGraph {
    lateinit var appContext: Context
        private set

    val secureStore: SecureStore by lazy { SecureStore(appContext) }
    val configStore: ConfigStore by lazy { ConfigStore(secureStore) }
    val stateStore: StateStore by lazy { StateStore(appContext) }

    @Volatile
    var currentConfig: WatcherConfig = WatcherConfig()
        private set

    private val _configFlow = MutableStateFlow(WatcherConfig())
    val configFlow: StateFlow<WatcherConfig> = _configFlow

    private val _watcherState = MutableStateFlow<WatcherState?>(null)
    val watcherState: StateFlow<WatcherState?> = _watcherState

    val httpClient by lazy { HttpClientFactory.create { currentConfig.proxyUrl } }
    val auth: OAuthManager by lazy { OAuthManager(configStore, httpClient, appContext) }
    val api: ColabApi by lazy { ColabApi(httpClient, auth) }
    val notifier: NtfyNotifier by lazy { NtfyNotifier(httpClient) }
    val alarm: AlarmPlayer by lazy { AlarmPlayer(appContext) }

    fun init(context: Context) {
        appContext = context.applicationContext
        val loaded = try {
            configStore.load().normalized()
        } catch (_: Exception) {
            WatcherConfig()
        }
        currentConfig = loaded
        _configFlow.value = loaded
        val prior = stateStore.load()
        if (prior.running && (prior.requestPending || prior.phase == Phase.UNCONFIRMED)) {
            publishState(prior.copy(running = false, requestPending = true, phase = Phase.UNCONFIRMED,
                statusText = "上次申请中断，请核对 Colab 活跃实例后确认解锁。"))
        } else {
            _watcherState.value = prior
        }
    }

    fun saveConfig(config: WatcherConfig) {
        val normalized = config.normalized()
        configStore.save(normalized)
        currentConfig = normalized
        _configFlow.value = normalized
    }

    fun publishState(state: WatcherState) {
        stateStore.save(state)
        _watcherState.value = state
    }

    fun reloadState() {
        _watcherState.value = stateStore.load()
    }
}
