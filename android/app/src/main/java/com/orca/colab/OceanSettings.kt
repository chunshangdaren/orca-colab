package com.orca.colab

import android.os.PowerManager
import android.view.ViewTreeObserver
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import com.orca.colab.data.DEFAULT_NTFY_EVENTS
import com.orca.colab.data.Phase
import com.orca.colab.data.WatcherConfig
import com.orca.colab.data.WatcherState
import com.orca.colab.data.normalizeRuntimeId

sealed interface SettingsSheet {
    data object Account : SettingsSheet
    data object ImportClientJson : SettingsSheet
    data object Ntfy : SettingsSheet
    data object DefaultDuration : SettingsSheet
    data object CustomDuration : SettingsSheet
    data object ThemePicker : SettingsSheet
    data object About : SettingsSheet
}

@Composable
fun OceanSettingsScreen(
    ui: UiSnapshot,
    watcher: WatcherState?,
    themeMode: Int,
    actions: OceanActions,
    onThemeModeChange: (Int) -> Unit,
    onShowToast: (String) -> Unit,
    onOpenSheet: (SettingsSheet) -> Unit,
) {
    val palette = LocalOceanPalette.current
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val view = LocalView.current

    var focusTick by remember { mutableIntStateOf(0) }
    DisposableEffect(view) {
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus) focusTick++
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        onDispose {
            if (view.viewTreeObserver.isAlive) {
                view.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
            }
        }
    }

    val notificationsEnabled = remember(focusTick) {
        runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }.getOrDefault(true)
    }
    val batteryIgnored = remember(focusTick, ui.batteryIgnored) {
        val pmIgnored = runCatching {
            context.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(context.packageName) == true
        }.getOrDefault(false)
        pmIgnored || ui.batteryIgnored
    }

    val running = watcher?.running == true
    var advancedExpanded by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        // Google Account Profile Card
        OceanCard(
            shape = RoundedCornerShape(20.dp),
            contentPadding = PaddingValues(20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(palette.tint),
                    contentAlignment = Alignment.Center,
                ) {
                    OceanIcon(
                        resId = if (ui.authorized) R.drawable.ic_check else R.drawable.ic_user,
                        tint = palette.blue,
                        size = 24.dp,
                    )
                }
                Spacer(Modifier.width(13.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (ui.authorized) "Google 账号已授权" else "尚未登录",
                        color = palette.ink,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = if (ui.authorized) {
                            "${OceanFormatters.tierText(ui.tier)} · ${if (ui.legacyDesktopClient) "旧版桌面模式" else "原生客户端"}"
                        } else {
                            "登录后查看算力与 GPU 资格"
                        },
                        color = palette.muted,
                        fontSize = 13.sp,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (ui.authorized) "管理" else "登录",
                    color = palette.blue,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (ui.authorized) {
                                onOpenSheet(SettingsSheet.Account)
                            } else {
                                actions.onRequestNotificationPermission()
                                actions.onLogin()
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }

        // Group 1: Reminders & Alarm
        GroupLabel("提醒方式")
        OceanCard(contentPadding = PaddingValues(horizontal = 16.dp)) {
            OceanActionRow(
                iconRes = R.drawable.ic_bell,
                label = "系统通知权限",
                value = if (notificationsEnabled) "已开启" else "未开启",
                valueColor = if (notificationsEnabled) palette.green else palette.noticeInk,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onRequestNotificationPermission()
                    actions.onOpenNotificationSettings()
                },
            )
            OceanActionRow(
                iconRes = R.drawable.ic_phone,
                label = "系统闹钟铃声与振动",
                value = "系统设置",
                showDividerAbove = true,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onOpenSoundSettings()
                },
            )
            if (watcher?.phase == Phase.ACQUIRED) {
                OceanActionRow(
                    iconRes = R.drawable.ic_stop,
                    label = "停止当前提醒铃声",
                    value = "立即静音",
                    valueColor = palette.blue,
                    showDividerAbove = true,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        actions.onStopAlarm()
                        onShowToast("已停止提醒铃声")
                    },
                )
            }
            OceanActionRow(
                iconRes = R.drawable.ic_signal,
                label = "ntfy 跨设备推送",
                value = if (ui.config.ntfyTopic.isNotBlank()) "已配置" else "未配置",
                valueColor = if (ui.config.ntfyTopic.isNotBlank()) palette.green else palette.muted,
                showDividerAbove = true,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onOpenSheet(SettingsSheet.Ntfy)
                },
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "成功分配 GPU 时由独立闹钟播放器（AlarmPlayer）播放系统默认闹钟铃声并触发振动；请在系统设置中调整闹钟音量与振动。",
            color = palette.muted,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        // Group 2: Watcher Preferences & Appearance
        GroupLabel("守候与外观")
        OceanCard(contentPadding = PaddingValues(horizontal = 16.dp)) {
            OceanActionRow(
                iconRes = R.drawable.ic_clock,
                label = "默认守候时间",
                value = OceanFormatters.naturalDurationSeconds(ui.config.maxDurationSec),
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    if (running) {
                        onShowToast("请先停止当前守候任务")
                    } else {
                        onOpenSheet(SettingsSheet.DefaultDuration)
                    }
                },
            )
            OceanActionRow(
                iconRes = R.drawable.ic_layers,
                label = "主题外观",
                value = OceanThemeMode.label(themeMode),
                showDividerAbove = true,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onOpenSheet(SettingsSheet.ThemePicker)
                },
            )
            OceanActionRow(
                iconRes = R.drawable.ic_bolt,
                label = "后台电池优化",
                value = if (batteryIgnored) "已忽略优化" else "建议设为无限制",
                valueColor = if (batteryIgnored) palette.green else palette.noticeInk,
                showDividerAbove = true,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onRequestIgnoreBatteryOptimization()
                },
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "息屏长时间守候建议允许忽略电池优化，并在系统应用管理中设为无限制及允许自启动。",
            color = palette.muted,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        // Group 3: Collapsible Advanced Settings (All WatcherConfig fields)
        GroupLabel("高级参数")
        OceanCard(contentPadding = PaddingValues(horizontal = 16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        advancedExpanded = !advancedExpanded
                    }
                    .padding(vertical = 17.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OceanIcon(resId = R.drawable.ic_sliders, tint = palette.subtle, size = 20.dp)
                Spacer(Modifier.width(11.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "高级设置",
                        color = palette.ink,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "轮询间隔、代理、目标次数与全部守候参数",
                        color = palette.muted,
                        fontSize = 12.sp,
                    )
                }
                Text(
                    text = if (advancedExpanded) "收起" else "展开",
                    color = palette.blue,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.width(4.dp))
                OceanIcon(resId = R.drawable.ic_down, tint = palette.blue, size = 14.dp)
            }

            AnimatedVisibility(
                visible = advancedExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                AdvancedWatcherConfigPanel(
                    initial = ui.config,
                    enabled = !running,
                    onOpenNtfy = { onOpenSheet(SettingsSheet.Ntfy) },
                    onSave = { updated ->
                        actions.onSaveConfig(updated)
                        onShowToast("高级设置已保存")
                    },
                    onShowToast = onShowToast,
                )
            }
        }

        // Group 4: Privacy, Terms, About
        GroupLabel("应用与协议")
        OceanCard(contentPadding = PaddingValues(horizontal = 16.dp)) {
            OceanActionRow(
                iconRes = R.drawable.ic_shield,
                label = "隐私政策",
                value = "查看详情",
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onOpenUrl(OceanLinks.PRIVACY_URL)
                },
            )
            OceanActionRow(
                iconRes = R.drawable.ic_shield,
                label = "服务条款",
                value = "查看详情",
                showDividerAbove = true,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onOpenUrl(OceanLinks.TERMS_URL)
                },
            )
            OceanActionRow(
                iconRes = R.drawable.ic_info,
                label = "关于与开源致谢",
                value = "Orca Colab",
                showDividerAbove = true,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onOpenSheet(SettingsSheet.About)
                },
            )
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = "Orca Colab · 独立开源项目",
            color = palette.muted,
            fontSize = 11.5.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun GroupLabel(text: String) {
    val palette = LocalOceanPalette.current
    Text(
        text = text,
        color = palette.muted,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 4.dp, top = 22.dp, bottom = 10.dp),
    )
}

@Composable
private fun AdvancedWatcherConfigPanel(
    initial: WatcherConfig,
    enabled: Boolean,
    onOpenNtfy: () -> Unit,
    onSave: (WatcherConfig) -> Unit,
    onShowToast: (String) -> Unit,
) {
    val palette = LocalOceanPalette.current
    val haptic = LocalHapticFeedback.current

    var targets by remember(initial) { mutableStateOf(initial.targets) }
    var runtimeId by remember(initial) { mutableStateOf(initial.runtimeId) }
    var intervalSec by remember(initial) { mutableStateOf(initial.intervalSec.toString()) }
    var roundPauseSec by remember(initial) { mutableStateOf(initial.roundPauseSec.toString()) }
    var maxRounds by remember(initial) { mutableStateOf(initial.maxRounds.toString()) }
    var maxDurationSec by remember(initial) { mutableStateOf(initial.maxDurationSec.toString()) }
    var opTimeoutSec by remember(initial) { mutableStateOf(initial.opTimeoutSec.toString()) }
    var allowMultiple by remember(initial) { mutableStateOf(initial.allowMultipleRuntimes) }
    var proxyUrl by remember(initial) { mutableStateOf(initial.proxyUrl) }
    var proxyVisible by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 18.dp),
    ) {
        HorizontalDivider(color = palette.line, thickness = 1.dp)
        Spacer(Modifier.height(14.dp))

        if (!enabled) {
            OceanNoticeBox(text = "守候运行中，请先停止守候再修改并保存高级参数。")
            Spacer(Modifier.height(14.dp))
        }

        Text(
            text = "目标优先级与每轮尝试次数",
            color = palette.ink,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            targets.forEachIndexed { idx, spec ->
                Surface(
                    shape = RoundedCornerShape(13.dp),
                    color = palette.bg,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "#${idx + 1}  ${spec.accelerator} · ${OceanFormatters.memoryLabel(spec.shape)}",
                                color = palette.ink,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (idx > 0) {
                                    TextButton(
                                        enabled = enabled,
                                        onClick = {
                                            targets = targets.toMutableList().apply {
                                                add(idx - 1, removeAt(idx))
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                    ) { Text("上移", fontSize = 12.sp) }
                                }
                                if (idx < targets.lastIndex) {
                                    TextButton(
                                        enabled = enabled,
                                        onClick = {
                                            targets = targets.toMutableList().apply {
                                                add(idx + 1, removeAt(idx))
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                    ) { Text("下移", fontSize = 12.sp) }
                                }
                                if (targets.size > 1) {
                                    TextButton(
                                        enabled = enabled,
                                        onClick = {
                                            targets = targets.filterIndexed { i, _ -> i != idx }
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                    ) { Text("移除", color = palette.dangerInk, fontSize = 12.sp) }
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OceanOutlinedCompactButton(
                                    text = "标准内存",
                                    enabled = enabled && spec.shape != "SHAPE_STANDARD",
                                    onClick = {
                                        targets = targets.toMutableList().apply {
                                            set(idx, spec.copy(shape = "SHAPE_STANDARD"))
                                        }
                                    },
                                )
                                OceanOutlinedCompactButton(
                                    text = "高内存",
                                    enabled = enabled && spec.shape != "SHAPE_HIGHMEM",
                                    onClick = {
                                        targets = targets.toMutableList().apply {
                                            set(idx, spec.copy(shape = "SHAPE_HIGHMEM"))
                                        }
                                    },
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OceanOutlinedCompactButton(
                                    text = "-",
                                    enabled = enabled && spec.attempts > 1,
                                    onClick = {
                                        targets = targets.toMutableList().apply {
                                            set(idx, spec.copy(attempts = (spec.attempts - 1).coerceIn(1, 20)))
                                        }
                                    },
                                )
                                Text(
                                    text = "${spec.attempts} 次",
                                    color = palette.ink,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                )
                                OceanOutlinedCompactButton(
                                    text = "+",
                                    enabled = enabled && spec.attempts < 20,
                                    onClick = {
                                        targets = targets.toMutableList().apply {
                                            set(idx, spec.copy(attempts = (spec.attempts + 1).coerceIn(1, 20)))
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        OceanTextField(
            label = "固定 runtime_id（可空，1-63位小写字母/数字/连字符）",
            value = runtimeId,
            onValueChange = { runtimeId = it },
            placeholder = "留空由平台自动生成",
            enabled = enabled,
        )

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OceanTextField(
                label = "重试间隔秒 (15-300)",
                value = intervalSec,
                onValueChange = { intervalSec = it.filter(Char::isDigit).take(4) },
                keyboardType = KeyboardType.Number,
                enabled = enabled,
                modifier = Modifier.weight(1f),
            )
            OceanTextField(
                label = "轮间暂停秒 (15-3600)",
                value = roundPauseSec,
                onValueChange = { roundPauseSec = it.filter(Char::isDigit).take(4) },
                keyboardType = KeyboardType.Number,
                enabled = enabled,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OceanTextField(
                label = "最大轮数 (0=不限)",
                value = maxRounds,
                onValueChange = { maxRounds = it.filter(Char::isDigit).take(4) },
                keyboardType = KeyboardType.Number,
                enabled = enabled,
                modifier = Modifier.weight(1f),
            )
            OceanTextField(
                label = "最长守候秒 (0=不限)",
                value = maxDurationSec,
                onValueChange = { maxDurationSec = it.filter(Char::isDigit).take(7) },
                keyboardType = KeyboardType.Number,
                enabled = enabled,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(12.dp))
        OceanTextField(
            label = "分配操作轮询超时秒 (60-900)",
            value = opTimeoutSec,
            onValueChange = { opTimeoutSec = it.filter(Char::isDigit).take(4) },
            keyboardType = KeyboardType.Number,
            enabled = enabled,
        )

        Spacer(Modifier.height(8.dp))
        OceanToggleRow(
            iconRes = R.drawable.ic_layers,
            label = "允许多实例并存",
            subtitle = "默认关闭，检测到已有实例即停止以防止重复申请",
            checked = allowMultiple,
            onCheckedChange = {
                if (enabled) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    allowMultiple = it
                }
            },
        )

        Spacer(Modifier.height(8.dp))
        OceanTextField(
            label = "HTTP 代理地址（可空；使用系统 VPN 时留空）",
            value = proxyUrl,
            onValueChange = { proxyUrl = it },
            placeholder = "http://host:port",
            masked = !proxyVisible,
            trailingActionText = if (proxyVisible) "隐藏" else "显示",
            onTrailingAction = { proxyVisible = !proxyVisible },
            enabled = enabled,
        )

        Spacer(Modifier.height(12.dp))
        Surface(
            shape = RoundedCornerShape(13.dp),
            color = palette.bg,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenNtfy),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OceanIcon(resId = R.drawable.ic_signal, tint = palette.subtle, size = 18.dp)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "ntfy 推送参数（服务器 / Topic / Token / IPv4 / 事件）",
                        color = palette.ink,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = if (initial.ntfyTopic.isBlank()) "未设置主题" else "已配置主题 · ${initial.ntfyEvents.size} 类事件",
                        color = palette.muted,
                        fontSize = 11.5.sp,
                    )
                }
                OceanIcon(resId = R.drawable.ic_arrow, tint = palette.muted, size = 15.dp)
            }
        }

        Spacer(Modifier.height(16.dp))
        OceanPrimaryButton(
            text = "保存高级设置",
            enabled = enabled,
            onClick = {
                try {
                    val cleanRuntimeId = normalizeRuntimeId(runtimeId)
                    val candidate = initial.copy(
                        runtimeId = cleanRuntimeId,
                        intervalSec = (intervalSec.toIntOrNull() ?: initial.intervalSec).coerceIn(15, 300),
                        roundPauseSec = (roundPauseSec.toIntOrNull() ?: initial.roundPauseSec).coerceIn(15, 3600),
                        maxRounds = (maxRounds.toIntOrNull() ?: initial.maxRounds).coerceAtLeast(0),
                        maxDurationSec = (maxDurationSec.toIntOrNull() ?: initial.maxDurationSec).coerceIn(0, 2_147_483),
                        opTimeoutSec = (opTimeoutSec.toIntOrNull() ?: initial.opTimeoutSec).coerceIn(60, 900),
                        allowMultipleRuntimes = allowMultiple,
                        targets = targets,
                        proxyUrl = proxyUrl.trim(),
                    ).normalized()
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSave(candidate)
                } catch (e: Exception) {
                    onShowToast(e.message ?: "参数格式不正确")
                }
            },
        )
    }
}

@Composable
fun OceanSettingsSheetContent(
    sheet: SettingsSheet,
    ui: UiSnapshot,
    watcher: WatcherState?,
    themeMode: Int,
    actions: OceanActions,
    onThemeModeChange: (Int) -> Unit,
    onShowToast: (String) -> Unit,
    onSwitchSheet: (SettingsSheet?) -> Unit,
) {
    val palette = LocalOceanPalette.current
    val haptic = LocalHapticFeedback.current
    val running = watcher?.running == true

    when (sheet) {
        SettingsSheet.Account -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = palette.bg,
            ) {
                Column(modifier = Modifier.padding(horizontal = 15.dp, vertical = 6.dp)) {
                    OceanSummaryRow(
                        key = "授权状态",
                        value = if (ui.authorized) "已授权" else "未登录",
                    )
                    OceanSummaryRow(
                        key = "客户端",
                        value = ui.clientIdMasked,
                        showDividerAbove = true,
                    )
                    OceanSummaryRow(
                        key = "会员订阅",
                        value = OceanFormatters.tierText(ui.tier),
                        showDividerAbove = true,
                    )
                    OceanSummaryRow(
                        key = "算力余额",
                        value = ui.cu?.balance?.let { "${OceanFormatters.formatBalance(it)} CU" } ?: "暂不可用",
                        showDividerAbove = true,
                    )
                }
            }

            if (ui.legacyDesktopClient) {
                Spacer(Modifier.height(14.dp))
                OceanNoticeBox(
                    text = "当前正在使用旧版桌面客户端配置。退出登录将清除旧客户端配置并恢复内置 Android 原生登录。",
                )
            }

            if (running) {
                Spacer(Modifier.height(14.dp))
                OceanNoticeBox(text = "守候运行中，请先停止守候后再进行重新授权或退出操作。")
            }

            Spacer(Modifier.height(18.dp))
            OceanSecondaryButton(
                text = if (ui.legacyDesktopClient) "重新授权" else "重新进行 Google 授权",
                enabled = !running && ui.busyAction.isEmpty(),
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSwitchSheet(null)
                    actions.onRequestNotificationPermission()
                    actions.onLogin()
                },
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OceanOutlinedCompactButton(
                    text = "从文件导入客户端 JSON",
                    enabled = !running,
                    onClick = {
                        onSwitchSheet(null)
                        actions.onImportClientFile()
                    },
                    modifier = Modifier.weight(1f),
                )
                OceanOutlinedCompactButton(
                    text = "粘贴客户端 JSON",
                    enabled = !running,
                    onClick = { onSwitchSheet(SettingsSheet.ImportClientJson) },
                    modifier = Modifier.weight(1f),
                )
            }
            if (ui.authorized) {
                OceanCancelTextButton(
                    text = if (ui.legacyDesktopClient) "退出并切回内置模式" else "退出登录",
                    color = palette.dangerInk,
                    onClick = {
                        if (running) {
                            onShowToast("请先停止守候")
                        } else {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            actions.onLogout()
                            onSwitchSheet(null)
                        }
                    },
                )
            }
        }

        SettingsSheet.ImportClientJson -> {
            var rawJson by remember { mutableStateOf("") }
            Text(
                text = "默认内置 Android 客户端无需导入。仅在需要自定义 OAuth 客户端 JSON 时使用。",
                color = palette.muted,
                fontSize = 13.sp,
                lineHeight = 20.sp,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = rawJson,
                onValueChange = { rawJson = it },
                placeholder = { Text("{\"installed\":{\"client_id\":\"...\"}}") },
                visualTransformation = PasswordVisualTransformation(),
                minLines = 4,
                maxLines = 6,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = palette.blue,
                    unfocusedBorderColor = palette.line,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            OceanPrimaryButton(
                text = "保存客户端配置",
                enabled = rawJson.isNotBlank() && !running,
                onClick = {
                    actions.onImportClientJson(rawJson)
                    rawJson = ""
                    onSwitchSheet(null)
                },
            )
            OceanCancelTextButton(text = "返回", onClick = { onSwitchSheet(SettingsSheet.Account) })
        }

        SettingsSheet.Ntfy -> {
            var server by remember(ui.config) { mutableStateOf(ui.config.ntfyServer) }
            var topic by remember(ui.config) { mutableStateOf(ui.config.ntfyTopic) }
            var token by remember(ui.config) { mutableStateOf(ui.config.ntfyToken) }
            var ipv4Only by remember(ui.config) { mutableStateOf(ui.config.ntfyIpv4Only) }
            var selectedEvents by remember(ui.config) {
                mutableStateOf(ui.config.ntfyEvents.ifEmpty { DEFAULT_NTFY_EVENTS }.toSet())
            }
            var topicVisible by remember { mutableStateOf(false) }
            var tokenVisible by remember { mutableStateOf(false) }

            Text(
                text = "通过 ntfy 将 GPU 分配与状态通知同步至其他设备；仅使用本机闹钟与通知时可保持主题留空。",
                color = palette.muted,
                fontSize = 13.sp,
                lineHeight = 20.sp,
            )
            Spacer(Modifier.height(14.dp))

            OceanTextField(
                label = "ntfy 服务器地址",
                value = server,
                onValueChange = { server = it },
                placeholder = "https://ntfy.sh",
                enabled = !running,
            )
            Spacer(Modifier.height(12.dp))
            OceanTextField(
                label = "推送主题 Topic（建议使用高随机字符串）",
                value = topic,
                onValueChange = { topic = it },
                placeholder = "输入主题名",
                masked = !topicVisible,
                trailingActionText = if (topicVisible) "隐藏" else "显示",
                onTrailingAction = { topicVisible = !topicVisible },
                enabled = !running,
            )
            Spacer(Modifier.height(12.dp))
            OceanTextField(
                label = "访问令牌 Token（公共主题可留空）",
                value = token,
                onValueChange = { token = it },
                placeholder = "可选 Bearer Token",
                masked = !tokenVisible,
                trailingActionText = if (tokenVisible) "隐藏" else "显示",
                onTrailingAction = { tokenVisible = !tokenVisible },
                enabled = !running,
            )

            Spacer(Modifier.height(10.dp))
            OceanToggleRow(
                iconRes = R.drawable.ic_signal,
                label = "仅使用 IPv4 连接",
                subtitle = "当设备 IPv6 路由不稳定时开启",
                checked = ipv4Only,
                onCheckedChange = {
                    if (!running) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        ipv4Only = it
                    }
                },
            )

            Spacer(Modifier.height(10.dp))
            Text(
                text = "推送事件筛选",
                color = palette.ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(6.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = palette.bg,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp)) {
                    DEFAULT_NTFY_EVENTS.forEachIndexed { idx, ev ->
                        val checked = selectedEvents.contains(ev)
                        OceanToggleRow(
                            iconRes = R.drawable.ic_bell,
                            label = OceanFormatters.ntfyEventLabel(ev),
                            checked = checked,
                            showDividerAbove = idx > 0,
                            onCheckedChange = { on ->
                                if (running) return@OceanToggleRow
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val next = if (on) selectedEvents + ev else selectedEvents - ev
                                if (next.isEmpty()) {
                                    onShowToast("至少保留一项推送事件")
                                } else {
                                    selectedEvents = next
                                }
                            },
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            OceanSecondaryButton(
                text = if (ui.busyAction == "ntfy") "正在发送测试…" else "保存并发送测试通知",
                iconRes = R.drawable.ic_signal,
                enabled = topic.trim().isNotEmpty() && ui.busyAction.isEmpty(),
                onClick = {
                    if (!running) {
                        actions.onSaveConfig(
                            ui.config.copy(
                                ntfyServer = server.trim().ifBlank { "https://ntfy.sh" },
                                ntfyTopic = topic.trim(),
                                ntfyToken = token.trim(),
                                ntfyIpv4Only = ipv4Only,
                                ntfyEvents = selectedEvents.toList(),
                            )
                        )
                    }
                    actions.onTestNtfy()
                },
            )
            Spacer(Modifier.height(10.dp))
            OceanPrimaryButton(
                text = "保存 ntfy 设置",
                enabled = !running,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onSaveConfig(
                        ui.config.copy(
                            ntfyServer = server.trim().ifBlank { "https://ntfy.sh" },
                            ntfyTopic = topic.trim(),
                            ntfyToken = token.trim(),
                            ntfyIpv4Only = ipv4Only,
                            ntfyEvents = selectedEvents.toList(),
                        )
                    )
                    onSwitchSheet(null)
                },
            )
        }

        SettingsSheet.DefaultDuration -> {
            DurationPickerSheetBody(
                currentSeconds = ui.config.maxDurationSec,
                onSelectSeconds = { sec ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onSaveConfig(ui.config.copy(maxDurationSec = sec))
                    onSwitchSheet(null)
                },
                onCustomClick = {
                    onSwitchSheet(SettingsSheet.CustomDuration)
                },
            )
        }

        SettingsSheet.CustomDuration -> {
            CustomDurationSheetBody(
                currentSeconds = ui.config.maxDurationSec,
                onConfirmSeconds = { sec ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onSaveConfig(ui.config.copy(maxDurationSec = sec))
                    onSwitchSheet(null)
                },
                onInvalid = { onShowToast("请输入 1 至 1440 分钟") },
            )
        }

        SettingsSheet.ThemePicker -> {
            Text(
                text = "选择应用界面外观主题，设置将保存在本机。",
                color = palette.muted,
                fontSize = 13.sp,
                lineHeight = 20.sp,
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                listOf(
                    OceanThemeMode.FOLLOW_SYSTEM,
                    OceanThemeMode.LIGHT,
                    OceanThemeMode.DARK,
                ).forEach { mode ->
                    OceanOptionPill(
                        text = OceanThemeMode.label(mode),
                        active = themeMode == mode,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onThemeModeChange(mode)
                            onSwitchSheet(null)
                        },
                    )
                }
            }
        }

        SettingsSheet.About -> {
            Text(
                text = "Orca Colab 原生客户端使用 Google 官方授权读取账号订阅、CU 余额与 GPU 资格，并在你确认后执行自动化 GPU 守候与释放。",
                color = palette.muted,
                fontSize = 13.sp,
                lineHeight = 20.sp,
            )
            Spacer(Modifier.height(14.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = palette.bg,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 15.dp)) {
                    OceanActionRow(
                        iconRes = R.drawable.ic_shield,
                        label = "隐私政策",
                        value = "privacy",
                        onClick = { actions.onOpenUrl(OceanLinks.PRIVACY_URL) },
                    )
                    OceanActionRow(
                        iconRes = R.drawable.ic_shield,
                        label = "服务条款",
                        value = "terms",
                        showDividerAbove = true,
                        onClick = { actions.onOpenUrl(OceanLinks.TERMS_URL) },
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            Text(
                text = "开源致谢",
                color = palette.ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = palette.bg,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 15.dp, vertical = 6.dp)) {
                    OceanSummaryRow(
                        key = "cyscjl/agy-colab-panel",
                        value = "MIT",
                    )
                    OceanSummaryRow(
                        key = "googlecolab/google-colab-cli",
                        value = "Apache-2.0",
                        showDividerAbove = true,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            OceanSecondaryButton(
                text = "知道了",
                onClick = { onSwitchSheet(null) },
            )
        }
    }
}

@Composable
private fun OceanTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    masked: Boolean = false,
    trailingActionText: String? = null,
    onTrailingAction: (() -> Unit)? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    enabled: Boolean = true,
) {
    val palette = LocalOceanPalette.current
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = label,
            color = palette.ink,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = true,
            placeholder = if (placeholder.isNotEmpty()) {
                { Text(placeholder, fontSize = 13.5.sp, color = palette.muted) }
            } else null,
            visualTransformation = if (masked) PasswordVisualTransformation() else VisualTransformation.None,
            trailingIcon = if (trailingActionText != null && onTrailingAction != null) {
                {
                    TextButton(onClick = onTrailingAction) {
                        Text(trailingActionText, fontSize = 12.sp, color = palette.blue)
                    }
                }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = palette.blue,
                unfocusedBorderColor = palette.line,
                focusedContainerColor = palette.bg,
                unfocusedContainerColor = palette.bg,
                disabledContainerColor = palette.bg.copy(alpha = 0.6f),
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
