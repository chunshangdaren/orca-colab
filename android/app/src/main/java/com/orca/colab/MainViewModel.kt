package com.orca.colab

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.orca.colab.data.Balance
import com.orca.colab.data.LogEntry
import com.orca.colab.data.Phase
import com.orca.colab.data.RuntimeInfo
import com.orca.colab.data.RuntimeSpec
import com.orca.colab.data.TargetSpec
import com.orca.colab.data.WatcherConfig
import com.orca.colab.data.WatcherState
import com.orca.colab.network.ColabException
import com.orca.colab.util.Sanitize
import com.orca.colab.watcher.Notifications
import com.orca.colab.watcher.WatcherService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalTime
import java.time.format.DateTimeFormatter

data class UiSnapshot(
    val authorized: Boolean = false,
    val clientConfigured: Boolean = true,
    val clientIdMasked: String = "内置 Android 客户端（无需导入）",
    val legacyDesktopClient: Boolean = false,
    val config: WatcherConfig = WatcherConfig(),
    val tier: String? = null,
    val cu: Balance? = null,
    val specs: List<RuntimeSpec> = emptyList(),
    val specsKnown: Boolean = false,
    val runtimes: List<RuntimeInfo> = emptyList(),
    val runtimesKnown: Boolean = false,
    val loadingSummary: Boolean = false,
    val busyAction: String = "",
    val banner: String = "",
    val events: List<LogEntry> = emptyList(),
    val batteryIgnored: Boolean = false,
    val autoRefreshSummaryOnResume: Boolean = false,
    val summaryRefreshPending: Boolean = false,
    val acquisitionRefreshPending: Boolean = false,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val _ui = MutableStateFlow(UiSnapshot())
    val ui: StateFlow<UiSnapshot> = _ui.asStateFlow()
    val watcherState: StateFlow<WatcherState?> = AppGraph.watcherState
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss")

    init {
        refreshLocalFlags()
    }

    fun refreshLocalFlags() {
        val legacy = AppGraph.auth.activeClient()
        val cfg = AppGraph.configStore.load().normalized()
        _ui.value = _ui.value.copy(
            authorized = AppGraph.auth.isAuthorized(),
            clientConfigured = true,
            clientIdMasked = if (legacy == null) "内置 Android 客户端（无需导入）" else maskClient(legacy.clientId),
            legacyDesktopClient = legacy != null,
            config = cfg,
        )
        AppGraph.reloadState()
    }

    private fun maskClient(id: String?): String = when {
        id.isNullOrBlank() -> "未配置"
        id.length <= 12 -> "••••"
        else -> id.take(8) + "…" + id.takeLast(8)
    }

    private fun log(line: String) {
        val stamp = LocalTime.now().format(timeFmt)
        val text = "$stamp $line"
        _ui.value = _ui.value.copy(
            events = (listOf(LogEntry(System.currentTimeMillis(), "info", text)) + _ui.value.events).take(200)
        )
    }

    fun setBanner(text: String) {
        val clean = Sanitize.message(text, "")
        _ui.value = _ui.value.copy(banner = clean)
        log(clean)
    }

    fun clearBanner() {
        _ui.value = _ui.value.copy(banner = "")
    }

    fun importClientFromUri(context: Context, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: throw IllegalArgumentException("读取文件失败")
                val client = com.orca.colab.data.OAuthClient.parseClientJson(raw)
                AppGraph.configStore.saveClient(client)
                refreshLocalFlags()
                withContext(Dispatchers.Main) {
                    setBanner(if (client.android) "Android OAuth 客户端已保存（AuthorizationClient 模式）" else "Desktop OAuth 客户端已保存（旧版回环模式）")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { setBanner("导入失败：${e.message ?: "文件格式不正确"}") }
            }
        }
    }

    fun importClientJson(raw: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val client = com.orca.colab.data.OAuthClient.parseClientJson(raw)
                AppGraph.configStore.saveClient(client)
                refreshLocalFlags()
                withContext(Dispatchers.Main) {
                    setBanner(if (client.android) "Android OAuth 客户端已保存（AuthorizationClient 模式）" else "Desktop OAuth 客户端已保存（旧版回环模式）")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { setBanner("JSON 解析失败：${e.message ?: "格式错误"}") }
            }
        }
    }

    fun login(context: Context) {
        if (_ui.value.busyAction.isNotEmpty()) return
        viewModelScope.launch {
            _ui.value = _ui.value.copy(busyAction = "login")
            log(if (AppGraph.auth.isLegacyDesktopClient()) "开始旧版 Google OAuth 回环授权…" else "开始 Google 原生授权…")
            try {
                val msg = AppGraph.auth.login(context)
                refreshLocalFlags()
                setBanner(msg)
                refreshSummary()
            } catch (e: Exception) {
                setBanner("Google 授权失败：${e.message ?: "网络或回调错误"}")
            } finally {
                _ui.value = _ui.value.copy(busyAction = "")
            }
        }
    }

    fun logout() {
        AppGraph.auth.logout()
        refreshLocalFlags()
        setBanner("已清除本机保存的 OAuth Token")
    }

    fun saveConfig(config: WatcherConfig) {
        try {
            AppGraph.saveConfig(config)
            refreshLocalFlags()
            setBanner("配置已保存（AES-GCM + Android Keystore）")
        } catch (e: Exception) {
            setBanner("保存失败：${e.message ?: "配置格式不正确"}")
        }
    }

    fun refreshSummary() {
        if (_ui.value.loadingSummary) {
            _ui.value = _ui.value.copy(summaryRefreshPending = true)
            return
        }
        viewModelScope.launch {
            _ui.value = _ui.value.copy(loadingSummary = true)
            log("查询订阅、CU、规格与活跃实例（只读，0 CU）…")
            val subRes = runCatching { AppGraph.api.getSubscription() }
            val cuRes = runCatching { AppGraph.api.getBalance() }
            val specRes = runCatching { AppGraph.api.getSpecs() }
            val rtRes = runCatching { AppGraph.api.listRuntimes() }
            refreshLocalFlags()
            _ui.value = _ui.value.copy(
                tier = subRes.getOrNull(),
                cu = cuRes.getOrNull() ?: _ui.value.cu,
                specs = specRes.getOrNull() ?: _ui.value.specs,
                specsKnown = specRes.isSuccess,
                runtimes = rtRes.getOrNull() ?: _ui.value.runtimes,
                runtimesKnown = rtRes.isSuccess,
                loadingSummary = false,
            )
            if (_ui.value.summaryRefreshPending) {
                _ui.value = _ui.value.copy(summaryRefreshPending = false)
                refreshSummary()
            }
            val errors = listOf(
                "订阅" to subRes.exceptionOrNull(),
                "CU" to cuRes.exceptionOrNull(),
                "规格" to specRes.exceptionOrNull(),
                "实例" to rtRes.exceptionOrNull(),
            ).mapNotNull { (label, err) -> err?.let { "$label: ${it.message ?: "失败"}" } }
            refreshLocalFlags()
            if (errors.isEmpty()) {
                val gpuSpecs = _ui.value.specs.filter { it.eligible && it.variant == "VARIANT_GPU" }
                    .map { "${it.accelerator}/${it.shape.removePrefix("SHAPE_")}" }
                setBanner(
                    "查询成功 · CU=${_ui.value.cu?.balance?.let { String.format("%.2f", it) } ?: "—"} · " +
                        "GPU 资格：${if (gpuSpecs.isEmpty()) "无" else gpuSpecs.joinToString(", ")} · " +
                        "活跃实例 ${_ui.value.runtimes.size} 个"
                )
            } else {
                setBanner("部分查询失败（${errors.joinToString("；")}）")
            }
        }
    }

    fun testNtfy() {
        if (_ui.value.busyAction.isNotEmpty()) return
        viewModelScope.launch {
            _ui.value = _ui.value.copy(busyAction = "ntfy")
            try {
                val cfg = AppGraph.configStore.load()
                val res = AppGraph.notifier.send(
                    cfg.copy(ntfyEvents = com.orca.colab.data.DEFAULT_NTFY_EVENTS),
                    event = "",
                    title = "Orca Colab 测试通知",
                    message = "ntfy 推送通道正常。申请成功时将通过该主题提醒。",
                    priority = 3,
                    tags = listOf("white_check_mark"),
                )
                if (res.ok) setBanner("ntfy 测试成功（HTTP ${res.status}，第 ${res.attempt} 次）")
                else setBanner("ntfy 测试未发送：${res.reason.ifBlank { res.error }}")
            } finally {
                _ui.value = _ui.value.copy(busyAction = "")
            }
        }
    }

    fun startWatch(ackUnconfirmed: Boolean, context: Context) {
        if (watcherState.value?.running == true) {
            setBanner("守候服务已在运行中")
            return
        }
        try {
            WatcherService.start(context.applicationContext, ackUnconfirmed)
            log(if (ackUnconfirmed) "已确认解锁并启动前台守候" else "启动前台守候服务")
        } catch (e: Exception) {
            setBanner("启动前台服务失败：${e.message ?: "系统限制"}")
        }
    }

    fun stopWatch(context: Context) {
        WatcherService.stop(context.applicationContext)
        log("请求停止守候服务")
    }

    fun releaseRuntime(runtime: RuntimeInfo) {
        if (_ui.value.busyAction.isNotEmpty()) return
        viewModelScope.launch {
            _ui.value = _ui.value.copy(busyAction = "release:${runtime.name}")
            try {
                AppGraph.api.deleteRuntime(runtime.name)
                AppGraph.alarm.stop()
                _ui.value = _ui.value.copy(autoRefreshSummaryOnResume = true)
                refreshSummary()
                setBanner("已提交释放请求，正在刷新实例列表")
            } catch (e: Exception) {
                val msg = e.message ?: "释放失败"
                if (e is ColabException && e.failure.status == 404) {
                    setBanner("实例已不存在，正在刷新列表")
                    refreshSummary()
                } else {
                    setBanner("释放失败：$msg")
                }
            } finally {
                _ui.value = _ui.value.copy(busyAction = "")
            }
        }
    }

    fun ackUnconfirmed() {
        val current = AppGraph.stateStore.load()
        val reset = current.copy(
            phase = if (current.phase == Phase.UNCONFIRMED) Phase.IDLE else current.phase,
            running = false,
            requestPending = false,
            statusText = "已人工确认解锁。请确保已核对 Colab 活跃实例。",
            updatedAt = System.currentTimeMillis(),
        )
        AppGraph.publishState(reset)
        setBanner("已确认解锁；下次启动前仍会重新检查活跃实例以避免重复申请。")
    }

    fun stopAlarm() {
        AppGraph.alarm.stop()
        Notifications.ensureChannels(getApplication())
    }

    fun onResume() {
        val current = _ui.value
        val acquired = watcherState.value?.phase == Phase.ACQUIRED
        if (current.authorized && (current.autoRefreshSummaryOnResume || acquired)) {
            _ui.value = current.copy(autoRefreshSummaryOnResume = false)
            refreshSummary()
        }
    }

    override fun onCleared() {
        super.onCleared()
        AppGraph.alarm.stop()
    }
}
