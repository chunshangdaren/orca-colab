package com.orca.colab.watcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.orca.colab.MainActivity
import com.orca.colab.R
import com.orca.colab.data.Phase
import com.orca.colab.data.WatcherState

object Notifications {
    const val CHANNEL_STATUS = "watcher_status"
    const val CHANNEL_ALERTS = "watcher_alerts"
    const val STATUS_ID = 1001
    const val ALERT_ID = 1002

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val status = NotificationChannel(
            CHANNEL_STATUS,
            "守候状态",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "前台守候服务状态与当前阶段"
            setShowBadge(false)
        }
        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            "GPU 分配提醒",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "GPU 分配成功或申请结果不明等提醒"
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(status)
        nm.createNotificationChannel(alerts)
    }

    fun phaseLabel(phase: Phase): String = when (phase) {
        Phase.IDLE -> "空闲"
        Phase.STARTING -> "启动中"
        Phase.CHECKING -> "检查中"
        Phase.PRIMARY -> "申请主目标"
        Phase.FALLBACK -> "申请备选目标"
        Phase.ALLOCATING -> "等待分配"
        Phase.COOLING_DOWN -> "轮间冷却"
        Phase.ACQUIRED -> "已获得 GPU"
        Phase.EXISTING -> "已有活跃实例"
        Phase.EXHAUSTED -> "轮数耗尽"
        Phase.INELIGIBLE -> "无可用规格"
        Phase.UNCONFIRMED -> "结果待核对"
        Phase.ERROR -> "错误停止"
        Phase.STOPPED -> "已停止"
        Phase.DEADLINE -> "达到时限"
    }

    private fun openIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun serviceIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, WatcherService::class.java).setAction(action)
        return PendingIntent.getService(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun statusNotification(context: Context, state: WatcherState): Notification {
        val text = state.statusText.ifBlank { "等待开始" }
        val builder = NotificationCompat.Builder(context, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_stat_orca)
            .setContentTitle("Orca Colab · ${phaseLabel(state.phase)}")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openIntent(context))
            .addAction(
                0,
                "停止守候",
                serviceIntent(context, WatcherService.ACTION_STOP, 2)
            )
        return builder.build()
    }

    fun updateStatus(context: Context, state: WatcherState) {
        try {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
            NotificationManagerCompat.from(context).notify(STATUS_ID, statusNotification(context, state))
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    fun postAlert(context: Context, title: String, text: String) {
        try {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
            val builder = NotificationCompat.Builder(context, CHANNEL_ALERTS)
                .setSmallIcon(R.drawable.ic_stat_orca)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(openIntent(context))
                .addAction(
                    0,
                    "停止提示音",
                    serviceIntent(context, WatcherService.ACTION_STOP_ALARM, 3)
                )
            NotificationManagerCompat.from(context).notify(ALERT_ID, builder.build())
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }
}
