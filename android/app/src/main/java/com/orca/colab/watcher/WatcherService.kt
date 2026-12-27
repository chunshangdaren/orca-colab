package com.orca.colab.watcher

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.orca.colab.AppGraph
import com.orca.colab.data.Phase
import com.orca.colab.data.RuntimeInfo
import com.orca.colab.data.WatcherState
import com.orca.colab.util.Sanitize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WatcherService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_ALARM -> {
                AppGraph.alarm.stop()
                try {
                    NotificationManagerCompat.from(this).cancel(Notifications.ALERT_ID)
                } catch (_: Exception) {
                }
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopWatcher()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (job?.isActive == true) return START_STICKY
                if (!startForegroundNow("准备启动守候…")) return START_NOT_STICKY
                val ack = intent.getBooleanExtra(EXTRA_ACK_UNCONFIRMED, false)
                startWatcher(ack)
                return START_STICKY
            }
            null -> {
                val prior = AppGraph.stateStore.load()
                if (prior.running && !prior.requestPending && prior.phase != Phase.UNCONFIRMED) {
                    if (!startForegroundNow("恢复守候…")) return START_NOT_STICKY
                    startWatcher(false)
                    return START_STICKY
                }
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    private fun startForegroundNow(text: String): Boolean {
        val state = WatcherState(running = true, phase = Phase.STARTING, statusText = text)
        val notification = Notifications.statusNotification(this, state)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    Notifications.STATUS_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(Notifications.STATUS_ID, notification)
            }
        } catch (e: Exception) {
            AppGraph.publishState(
                AppGraph.stateStore.load().copy(
                    running = false,
                    phase = Phase.ERROR,
                    statusText = "前台服务启动失败：${Sanitize.message(e.message)}",
                    finishedAt = System.currentTimeMillis()
                )
            )
            stopSelf()
            return false
        }
        return true
    }

    private fun startWatcher(ackUnconfirmed: Boolean) {
        if (job?.isActive == true) return
        val prior = AppGraph.stateStore.load()
        if ((prior.phase == Phase.UNCONFIRMED || prior.requestPending) && !ackUnconfirmed) {
            val msg = "上次申请结果不明：请先核对 Colab 活跃实例，再确认解锁后重新开始。"
            AppGraph.publishState(prior.copy(statusText = msg, updatedAt = System.currentTimeMillis()))
            Notifications.postAlert(this, "需要核对 Colab 实例", msg)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        val config = try {
            AppGraph.configStore.load().normalized()
        } catch (e: Exception) {
            val msg = Sanitize.message(e.message, "配置无效")
            AppGraph.publishState(
                prior.copy(
                    running = false,
                    phase = Phase.ERROR,
                    statusText = "配置无效：$msg",
                    lastError = msg,
                    finishedAt = System.currentTimeMillis()
                )
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        acquireWakeLock()
        job = scope.launch {
            val listener = object : WatcherListener {
                override suspend fun onState(state: WatcherState) {
                    AppGraph.publishState(state)
                    Notifications.updateStatus(this@WatcherService, state)
                }

                override suspend fun onAcquired(state: WatcherState, runtime: RuntimeInfo) {
                    AppGraph.alarm.play()
                    val spec = "${runtime.accelerator} ${runtime.shape.removePrefix("SHAPE_")}".trim()
                    Notifications.postAlert(
                        this@WatcherService,
                        "Colab GPU 已分配",
                        "$spec\n${runtime.name}\n已分配实例会持续消耗 CU，请在 Colab 或应用中释放。"
                    )
                }
            }
            try {
                val result = WatcherEngine(AppGraph.api, AppGraph.notifier).run(config, prior, ackUnconfirmed, listener)
                if (result.phase == Phase.UNCONFIRMED || result.phase == Phase.ERROR) {
                    Notifications.postAlert(
                        this@WatcherService,
                        "Orca Colab · ${Notifications.phaseLabel(result.phase)}",
                        result.statusText.ifBlank { result.lastError }
                    )
                }
            } catch (e: Exception) {
                val msg = Sanitize.message(e.message, "守候异常停止")
                val failed = AppGraph.stateStore.load().copy(
                    running = false,
                    phase = Phase.ERROR,
                    statusText = "守候异常停止：$msg",
                    lastError = msg,
                    finishedAt = System.currentTimeMillis()
                )
                AppGraph.publishState(failed)
                Notifications.postAlert(this@WatcherService, "Orca Colab 守候异常停止", msg)
            } finally {
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun stopWatcher() {
        val current = AppGraph.stateStore.load()
        val uncertain = current.requestPending || current.phase == Phase.UNCONFIRMED ||
            current.phase == Phase.ALLOCATING
        job?.cancel()
        val now = System.currentTimeMillis()
        val stopped = if (uncertain) {
            current.copy(
                running = false,
                phase = Phase.UNCONFIRMED,
                requestPending = true,
                finishedAt = now,
                updatedAt = now,
                statusText = "已停止；申请结果不明，请核对 Colab 实例后确认解锁。"
            )
        } else {
            current.copy(
                running = false,
                phase = Phase.STOPPED,
                finishedAt = now,
                updatedAt = now,
                statusText = "已手动停止。"
            )
        }
        AppGraph.publishState(stopped)
        releaseWakeLock()
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "orca-colab:watcher")
            lock.setReferenceCounted(false)
            lock.acquire(24 * 60 * 60 * 1000L)
            wakeLock = lock
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    override fun onDestroy() {
        job?.cancel()
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.orca.colab.action.START"
        const val ACTION_STOP = "com.orca.colab.action.STOP"
        const val ACTION_STOP_ALARM = "com.orca.colab.action.STOP_ALARM"
        const val EXTRA_ACK_UNCONFIRMED = "ack_unconfirmed"

        fun start(context: Context, ackUnconfirmed: Boolean) {
            val intent = Intent(context, WatcherService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ACK_UNCONFIRMED, ackUnconfirmed)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, WatcherService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
