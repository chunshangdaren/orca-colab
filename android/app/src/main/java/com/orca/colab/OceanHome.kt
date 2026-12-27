package com.orca.colab

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orca.colab.data.Phase
import com.orca.colab.data.RuntimeInfo
import com.orca.colab.data.TargetSpec
import com.orca.colab.data.WatcherState
import kotlinx.coroutines.delay

sealed interface HomeSheet {
    data class Memory(val option: EligibleGpuOption, val currentShape: String, val multiMode: Boolean) : HomeSheet
    data object Duration : HomeSheet
    data object CustomDuration : HomeSheet
    data class StartConfirm(val targets: List<TargetSpec>) : HomeSheet
    data class ReleaseConfirm(val runtime: RuntimeInfo) : HomeSheet
    data object UnlockConfirm : HomeSheet
}

@Composable
fun OceanHomeScreen(
    ui: UiSnapshot,
    watcher: WatcherState?,
    isCompactWidth: Boolean,
    actions: OceanActions,
    onShowToast: (String) -> Unit,
    onOpenSheet: (HomeSheet) -> Unit,
) {
    val palette = LocalOceanPalette.current
    val haptic = LocalHapticFeedback.current

    if (!ui.authorized) {
        OceanLoginView(
            busyLogin = ui.busyAction == "login",
            legacyDesktopClient = ui.legacyDesktopClient,
            isCompactWidth = isCompactWidth,
            onLogin = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                actions.onRequestNotificationPermission()
                actions.onLogin()
            },
        )
        return
    }

    val running = watcher?.running == true
    val unconfirmed = !running && (watcher?.phase == Phase.UNCONFIRMED || watcher?.requestPending == true)
    val hasMatchedAcquired = ui.runtimes.any { OceanFormatters.runtimeMatch(it, watcher?.acquiredRuntime) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(running, hasMatchedAcquired, watcher?.startedAt, watcher?.nextRequestAt) {
        if (running || hasMatchedAcquired) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(500L)
            }
        }
    }

    val eligibleOptions = remember(ui.specs) { OceanFormatters.eligibleGpuOptions(ui.specs) }
    val activeTargets = remember(ui.config.targets, eligibleOptions) {
        resolveActiveTargets(ui.config.targets, eligibleOptions)
    }
    var multiMode by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        OceanHeroCard(
            ui = ui,
            isCompactWidth = isCompactWidth,
        )

        if (watcher?.phase == Phase.ACQUIRED) {
            Spacer(Modifier.height(14.dp))
            OceanSecondaryButton(
                text = "停止提醒铃声",
                iconRes = R.drawable.ic_bell,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onStopAlarm()
                    onShowToast("已停止提醒铃声")
                },
            )
        }

        if (running && watcher != null) {
            Spacer(Modifier.height(17.dp))
            OceanWatcherRadarCard(
                watcher = watcher,
                nowMs = nowMs,
                onStop = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    actions.onStopWatch()
                },
            )
        }

        if (unconfirmed) {
            Spacer(Modifier.height(16.dp))
            OceanUnconfirmedCard(
                loading = ui.loadingSummary,
                onRefresh = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onRefreshSummary()
                },
                onUnlockClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onOpenSheet(HomeSheet.UnlockConfirm)
                },
            )
        }

        if (ui.runtimesKnown && ui.runtimes.isNotEmpty()) {
            Spacer(Modifier.height(22.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "运行中的实例",
                    color = palette.ink,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${ui.runtimes.size} 个",
                    color = palette.muted,
                    fontSize = 13.sp,
                )
            }
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ui.runtimes.forEachIndexed { index, rt ->
                    val matched = OceanFormatters.runtimeMatch(rt, watcher?.acquiredRuntime)
                    val discoveredAt = if (matched) {
                        (watcher?.finishedAt ?: 0L).takeIf { it > 0L }
                            ?: (watcher?.updatedAt ?: 0L).takeIf { it > 0L }
                    } else {
                        null
                    }
                    OceanRuntimeCard(
                        runtime = rt,
                        index = index,
                        totalCount = ui.runtimes.size,
                        matchedAcquired = matched,
                        discoveredAtMs = discoveredAt,
                        nowMs = nowMs,
                        busyReleasing = ui.busyAction == "release:${rt.name}",
                        onReleaseClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onOpenSheet(HomeSheet.ReleaseConfirm(rt))
                        },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "释放实例会立即停止对应计费；关闭应用不会自动释放运行中的实例。",
                color = palette.muted,
                fontSize = 11.5.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        } else if (!ui.runtimesKnown && !running) {
            Spacer(Modifier.height(14.dp))
            OceanCard(contentPadding = PaddingValues(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OceanIcon(resId = R.drawable.ic_info, tint = palette.muted, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "当前运行实例状态暂不可用",
                        color = palette.muted,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "刷新",
                        color = palette.blue,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = !ui.loadingSummary) {
                                actions.onRefreshSummary()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }

        if (!running && !unconfirmed && watcher != null && watcher.phase !in setOf(Phase.IDLE, Phase.ACQUIRED)) {
            Spacer(Modifier.height(14.dp))
            OceanLastPhaseCard(phase = watcher.phase)
        }

        if (!running) {
            Spacer(Modifier.height(25.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "选择 GPU",
                    color = palette.ink,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp,
                    modifier = Modifier.weight(1f),
                )
                if (ui.specsKnown && eligibleOptions.size > 1) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                multiMode = !multiMode
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        OceanIcon(
                            resId = if (multiMode) R.drawable.ic_check else R.drawable.ic_plus,
                            tint = palette.blue,
                            size = 16.dp,
                        )
                        Text(
                            text = if (multiMode) "完成排序" else "添加备选",
                            color = palette.blue,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = if (multiMode) {
                    "按先后顺序点选，数字代表申请优先级；以下仅代表账号资格，不代表实时库存。"
                } else {
                    "以下为当前账号具备申请资格的型号（代表账号资格，不代表实时空闲库存）。"
                },
                color = palette.muted,
                fontSize = 12.sp,
                lineHeight = 18.sp,
            )
            Spacer(Modifier.height(12.dp))

            if (!ui.specsKnown) {
                OceanEmptySpecCard(
                    title = "GPU 资格暂不可用",
                    subtitle = "点击刷新同步当前账号可用的 GPU 型号与内存规格。",
                    loading = ui.loadingSummary,
                    onRefresh = actions.onRefreshSummary,
                )
            } else if (eligibleOptions.isEmpty()) {
                OceanEmptySpecCard(
                    title = "暂无可用的 GPU 资格",
                    subtitle = "当前账号未返回可用 GPU 规格，可刷新确认订阅或资格状态。",
                    loading = ui.loadingSummary,
                    onRefresh = actions.onRefreshSummary,
                )
            } else {
                val rows = eligibleOptions.chunked(2)
                Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                    rows.forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(11.dp),
                        ) {
                            pair.forEach { opt ->
                                val selectedIdx = activeTargets.indexOfFirst { it.accelerator == opt.accelerator }
                                val isSelected = selectedIdx >= 0
                                val currentShape = if (isSelected) {
                                    opt.defaultShape(activeTargets[selectedIdx].shape)
                                } else {
                                    opt.defaultShape()
                                }
                                OceanGpuCard(
                                    option = opt,
                                    selectedIndex = selectedIdx,
                                    showOrderBadge = multiMode || activeTargets.size > 1,
                                    currentShape = currentShape,
                                    isCompactWidth = isCompactWidth,
                                    modifier = Modifier.weight(1f),
                                    onCardClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        val nextTargets = updateTargetsOnTap(
                                            current = activeTargets,
                                            existingConfigTargets = ui.config.targets,
                                            tapped = opt,
                                            preferredShape = currentShape,
                                            multiMode = multiMode,
                                            onTooFew = { onShowToast("至少保留一张目标 GPU") },
                                        )
                                        if (nextTargets != null) {
                                            actions.onSaveConfig(ui.config.copy(targets = nextTargets))
                                        }
                                    },
                                    onMemoryClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onOpenSheet(HomeSheet.Memory(opt, currentShape, multiMode))
                                    },
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = activeTargets.size > 1) {
                    Text(
                        text = "申请顺序  " + activeTargets.joinToString("  →  ") {
                            "${it.accelerator} (${OceanFormatters.memoryLabel(it.shape)})"
                        },
                        color = palette.blue,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 18.sp,
                        modifier = Modifier.padding(top = 12.dp, start = 3.dp, end = 3.dp),
                    )
                }

                Spacer(Modifier.height(14.dp))
                OceanCard(contentPadding = PaddingValues(horizontal = 16.dp)) {
                    OceanActionRow(
                        iconRes = R.drawable.ic_clock,
                        label = "最长守候时间",
                        value = OceanFormatters.naturalDurationSeconds(ui.config.maxDurationSec),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onOpenSheet(HomeSheet.Duration)
                        },
                    )
                }

                val blockedByExisting = ui.runtimesKnown &&
                    ui.runtimes.isNotEmpty() &&
                    !ui.config.allowMultipleRuntimes

                Spacer(Modifier.height(20.dp))
                val primaryLabel = if (activeTargets.size == 1) {
                    "开始守候 ${activeTargets.first().accelerator}"
                } else {
                    "开始守候"
                }
                OceanPrimaryButton(
                    text = primaryLabel,
                    iconRes = R.drawable.ic_play,
                    enabled = !unconfirmed && !blockedByExisting && activeTargets.isNotEmpty(),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (activeTargets != ui.config.targets) {
                            actions.onSaveConfig(ui.config.copy(targets = activeTargets))
                        }
                        onOpenSheet(HomeSheet.StartConfirm(activeTargets))
                    },
                )
                Spacer(Modifier.height(11.dp))
                Text(
                    text = when {
                        unconfirmed -> "请先核对上方待确认请求并解锁，再启动新的守候"
                        blockedByExisting -> "当前已有运行实例；默认防重复申请，请先释放或在设置中开启多实例并存"
                        else -> "成功分配后才会开始消耗 CU，届时将提醒你"
                    },
                    color = if (blockedByExisting) palette.noticeInk else palette.muted,
                    fontSize = 11.5.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun OceanLoginView(
    busyLogin: Boolean,
    legacyDesktopClient: Boolean,
    isCompactWidth: Boolean,
    onLogin: () -> Unit,
) {
    val palette = LocalOceanPalette.current
    val heroHeight = if (isCompactWidth) 160.dp else 177.dp
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(heroHeight)
                .clip(RoundedCornerShape(23.dp))
                .background(Color(0xFFC0DFF8)),
        ) {
            Image(
                painter = painterResource(R.drawable.ocean_sea),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.height(30.dp))
        Text(
            text = "让算力等你",
            color = palette.ink,
            fontSize = 25.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.5).sp,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "登录 Google 账号，查看你的剩余算力\n选择 GPU，成功后及时收到提醒。",
            color = palette.muted,
            fontSize = 13.5.sp,
            lineHeight = 22.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(32.dp))
        OceanPrimaryButton(
            text = if (busyLogin) "等待 Google 授权…" else "使用 Google 登录",
            leadingText = if (busyLogin) null else "G",
            iconRes = if (busyLogin) R.drawable.ic_refresh else null,
            enabled = !busyLogin,
            onClick = onLogin,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = if (legacyDesktopClient) {
                "当前使用旧版桌面客户端模式，可在设置中切回内置模式"
            } else {
                "使用 Google 官方授权读取余额与 GPU 资格"
            },
            color = palette.muted,
            fontSize = 11.5.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun OceanHeroCard(
    ui: UiSnapshot,
    isCompactWidth: Boolean,
) {
    val heroHeight = if (isCompactWidth) 160.dp else 177.dp
    val balanceSize = if (isCompactWidth) 36.sp else 43.sp
    val tierBadge = OceanFormatters.tierLabel(ui.tier)
    val balanceKnown = ui.cu?.balance != null
    val rateText = OceanFormatters.formatRate(ui.cu?.hourlyRate)
    val instanceCount = ui.runtimes.size
    val dotColor = if (ui.runtimesKnown && instanceCount > 0) {
        Color(0xFF68EFC5)
    } else {
        Color(0xFFB2E4FF)
    }
    val instanceSummary = when {
        !ui.runtimesKnown -> "实例状态暂不可用"
        instanceCount == 0 -> "暂无运行实例"
        else -> "$instanceCount 个实例运行中"
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(heroHeight),
        shape = RoundedCornerShape(23.dp),
        color = Color(0xFFC0DFF8),
        shadowElevation = 4.dp,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Image(
                painter = painterResource(R.drawable.ocean_sea),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0x550C2B54))
                        )
                    ),
            )

            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 21.dp, top = 21.dp, end = 21.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "算力余额",
                        color = Color(0xFF35557B),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF182E4C))
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = tierBadge ?: "暂不可用",
                            color = if (tierBadge != null) Color(0xFFFFE3A6) else Color(0xFFCBD5E1),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 0.5.sp,
                        )
                    }
                }
                Spacer(Modifier.height(7.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = OceanFormatters.formatBalance(ui.cu?.balance),
                        color = Color(0xFF10294C),
                        fontSize = if (balanceKnown) balanceSize else 26.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = if (balanceKnown) (-1.8).sp else (-0.4).sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                    if (balanceKnown) {
                        Text(
                            text = "CU",
                            color = Color(0xFF10294C),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 5.dp, bottom = 6.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = 21.dp, end = 20.dp, bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = instanceSummary,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                Text(
                    text = "当前消耗  $rateText",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }
    }
}

@Composable
private fun OceanGpuCard(
    option: EligibleGpuOption,
    selectedIndex: Int,
    showOrderBadge: Boolean,
    currentShape: String,
    isCompactWidth: Boolean,
    modifier: Modifier = Modifier,
    onCardClick: () -> Unit,
    onMemoryClick: () -> Unit,
) {
    val palette = LocalOceanPalette.current
    val selected = selectedIndex >= 0
    val cardColor by animateColorAsState(
        targetValue = if (selected) palette.tint else palette.paper,
        animationSpec = tween(180),
        label = "gpu_card_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) palette.blue else Color.Transparent,
        animationSpec = tween(180),
        label = "gpu_card_border",
    )

    Surface(
        modifier = modifier.pressScale(),
        shape = RoundedCornerShape(18.dp),
        color = cardColor,
        border = BorderStroke(1.5.dp, borderColor),
        shadowElevation = if (palette.isDark) 0.dp else 1.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onCardClick)
                    .padding(
                        start = if (isCompactWidth) 9.dp else 12.dp,
                        end = if (isCompactWidth) 9.dp else 12.dp,
                        top = 16.dp,
                        bottom = 8.dp,
                    ),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (isCompactWidth) 6.dp else 10.dp),
                    modifier = Modifier.padding(end = 22.dp),
                ) {
                    OceanGpuChip(accelerator = option.accelerator, size = 37.dp)
                    Text(
                        text = option.accelerator,
                        color = palette.ink,
                        fontSize = if (isCompactWidth) 18.sp else 21.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.6).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(19.dp)
                        .clip(CircleShape)
                        .background(if (selected) palette.blue else Color.Transparent)
                        .border(
                            width = 1.5.dp,
                            color = if (selected) palette.blue else palette.line,
                            shape = CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        if (showOrderBadge) {
                            Text(
                                text = "${selectedIndex + 1}",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        } else {
                            OceanIcon(resId = R.drawable.ic_check, tint = Color.White, size = 12.dp)
                        }
                    }
                }
            }

            val memTextColor = when {
                selected -> palette.blue
                option.canSwitchMemory -> palette.subtle
                else -> palette.muted
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (option.canSwitchMemory) {
                            Modifier.clickable(role = Role.Button, onClick = onMemoryClick)
                        } else {
                            Modifier
                        }
                    )
                    .padding(start = 12.dp, end = 12.dp, bottom = 14.dp, top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = OceanFormatters.memoryLabel(currentShape),
                    color = memTextColor,
                    fontSize = 12.sp,
                    fontWeight = if (option.canSwitchMemory) FontWeight.Medium else FontWeight.Normal,
                )
                if (option.canSwitchMemory) {
                    OceanIcon(resId = R.drawable.ic_down, tint = memTextColor, size = 13.dp)
                }
            }
        }
    }
}

@Composable
private fun OceanEmptySpecCard(
    title: String,
    subtitle: String,
    loading: Boolean,
    onRefresh: () -> Unit,
) {
    val palette = LocalOceanPalette.current
    OceanCard(contentPadding = PaddingValues(20.dp)) {
        Text(
            text = title,
            color = palette.ink,
            fontSize = 15.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = subtitle,
            color = palette.muted,
            fontSize = 13.sp,
            lineHeight = 20.sp,
        )
        Spacer(Modifier.height(14.dp))
        OceanSecondaryButton(
            text = if (loading) "正在刷新…" else "刷新账号资格",
            iconRes = R.drawable.ic_refresh,
            enabled = !loading,
            onClick = onRefresh,
        )
    }
}

@Composable
private fun OceanWatcherRadarCard(
    watcher: WatcherState,
    nowMs: Long,
    onStop: () -> Unit,
) {
    val palette = LocalOceanPalette.current
    val activeAccel = watcher.activeTarget?.accelerator
        ?: watcher.targets.firstOrNull()?.accelerator
        ?: "GPU"
    val activeMem = OceanFormatters.memoryLabel(
        watcher.activeTarget?.shape ?: watcher.targets.firstOrNull()?.shape
    )
    val infiniteTransition = rememberInfiniteTransition(label = "radar_spin")
    val angle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2700, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "radar_angle",
    )

    val elapsedText = if (watcher.startedAt > 0L) {
        OceanFormatters.formatElapsed(((nowMs - watcher.startedAt) / 1000L).coerceAtLeast(0L))
    } else {
        "暂不可用"
    }
    val nextCheckText = when {
        watcher.phase == Phase.ALLOCATING || watcher.requestPending -> "分配中"
        watcher.nextRequestAt > nowMs -> "${((watcher.nextRequestAt - nowMs + 999L) / 1000L)} 秒"
        else -> "即将检查"
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        OceanCard(
            shape = RoundedCornerShape(21.dp),
            contentPadding = PaddingValues(horizontal = 19.dp, vertical = 20.dp),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(128.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(color = palette.radarBg)
                    drawCircle(color = palette.radarRing, style = Stroke(width = 1.dp.toPx()))
                    drawCircle(
                        color = palette.radarInnerRing,
                        radius = size.minDimension / 2f - 16.dp.toPx(),
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    drawCircle(
                        color = palette.radarInnerRing,
                        radius = size.minDimension / 2f - 33.dp.toPx(),
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    rotate(degrees = angle) {
                        drawCircle(
                            brush = Brush.sweepGradient(
                                0.0f to Color.Transparent,
                                0.72f to Color.Transparent,
                                1.0f to palette.blue.copy(alpha = 0.24f),
                            )
                        )
                    }
                }
                OceanGpuChip(accelerator = activeAccel, size = 54.dp)
            }

            Spacer(Modifier.height(20.dp))
            Text(
                text = "正在守候 $activeAccel",
                color = palette.ink,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "$activeMem · ${OceanFormatters.phaseTitle(watcher.phase)} · ${OceanFormatters.naturalDurationSeconds(watcher.maxDurationSec)}内有效",
                color = palette.muted,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )

            if (watcher.targets.size > 1) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "队列：" + watcher.targets.joinToString(" → ") {
                        "${it.accelerator}(${OceanFormatters.memoryLabel(it.shape)})"
                    },
                    color = palette.blue,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(22.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatCell(value = elapsedText, label = "已等待", modifier = Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(34.dp)
                        .background(palette.line),
                )
                StatCell(
                    value = "${watcher.totalAttempts}",
                    label = if (watcher.round > 0) "尝试(第${watcher.round}轮)" else "尝试次数",
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(34.dp)
                        .background(palette.line),
                )
                StatCell(value = nextCheckText, label = "下次检查", modifier = Modifier.weight(1f))
            }
        }

        Spacer(Modifier.height(18.dp))
        OceanSecondaryButton(
            text = "停止守候",
            iconRes = R.drawable.ic_stop,
            onClick = onStop,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "后台守候遵循设定间隔与平台限流保护；停止守候不会释放已有运行实例。",
            color = palette.muted,
            fontSize = 11.5.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun OceanRuntimeCard(
    runtime: RuntimeInfo,
    index: Int,
    totalCount: Int,
    matchedAcquired: Boolean,
    discoveredAtMs: Long?,
    nowMs: Long,
    busyReleasing: Boolean,
    onReleaseClick: () -> Unit,
) {
    val palette = LocalOceanPalette.current
    val gpuName = runtime.accelerator.trim().ifBlank { "GPU" }
    val titleSuffix = if (totalCount > 1) " #${index + 1}" else ""
    val durationText = if (matchedAcquired && discoveredAtMs != null && discoveredAtMs > 0L) {
        OceanFormatters.formatElapsed(((nowMs - discoveredAtMs) / 1000L).coerceAtLeast(0L))
    } else {
        "暂不可用"
    }

    OceanCard(
        shape = RoundedCornerShape(21.dp),
        contentPadding = PaddingValues(19.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OceanGpuChip(accelerator = gpuName, size = 44.dp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$gpuName 实例$titleSuffix",
                    color = palette.ink,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = OceanFormatters.memoryLabel(runtime.shape) +
                        if (matchedAcquired) " · 本次守候发现" else " · 账户当前运行中",
                    color = palette.muted,
                    fontSize = 12.5.sp,
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(palette.badgeBg)
                    .padding(horizontal = 9.dp, vertical = 5.dp),
            ) {
                Text(
                    text = "运行中",
                    color = palette.badgeInk,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        Spacer(Modifier.height(18.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatCell(
                value = durationText,
                label = "自发现时长",
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(34.dp)
                    .background(palette.line),
            )
            StatCell(
                value = "暂不可用",
                label = "单独费用",
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(18.dp))
        OceanPrimaryButton(
            text = if (busyReleasing) "正在释放…" else "释放实例",
            danger = true,
            iconRes = R.drawable.ic_power,
            enabled = !busyReleasing,
            onClick = onReleaseClick,
        )
    }
}

@Composable
private fun OceanUnconfirmedCard(
    loading: Boolean,
    onRefresh: () -> Unit,
    onUnlockClick: () -> Unit,
) {
    val palette = LocalOceanPalette.current
    OceanCard(
        shape = RoundedCornerShape(20.dp),
        contentPadding = PaddingValues(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.noticeBg),
                contentAlignment = Alignment.Center,
            ) {
                OceanIcon(resId = R.drawable.ic_shield, tint = palette.noticeInk, size = 19.dp)
            }
            Spacer(Modifier.width(11.dp))
            Text(
                text = "申请结果待核对",
                color = palette.ink,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "上次 GPU 申请在未获得明确响应时结束。为避免重复创建实例产生额外消耗，请先只读核对当前实例列表，确认后再解锁继续。",
            color = palette.muted,
            fontSize = 13.sp,
            lineHeight = 20.sp,
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OceanSecondaryButton(
                text = if (loading) "核对中…" else "刷新核对",
                iconRes = R.drawable.ic_refresh,
                enabled = !loading,
                onClick = onRefresh,
                modifier = Modifier.weight(1f),
            )
            OceanPrimaryButton(
                text = "确认解锁",
                iconRes = R.drawable.ic_check,
                onClick = onUnlockClick,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun OceanLastPhaseCard(phase: Phase) {
    val palette = LocalOceanPalette.current
    val isWarn = phase in setOf(Phase.ERROR, Phase.INELIGIBLE, Phase.EXISTING)
    val bg = if (isWarn) palette.noticeBg else palette.paper
    val fg = if (isWarn) palette.noticeInk else palette.ink
    val subFg = if (isWarn) palette.noticeInk.copy(alpha = 0.85f) else palette.muted
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = bg,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 15.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OceanIcon(
                resId = R.drawable.ic_info,
                tint = if (isWarn) palette.noticeInk else palette.blue,
                size = 18.dp,
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    text = OceanFormatters.phaseTitle(phase),
                    color = fg,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = OceanFormatters.phaseSubtext(phase),
                    color = subFg,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
    }
}

@Composable
private fun StatCell(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    val palette = LocalOceanPalette.current
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value,
            color = palette.ink,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = label,
            color = palette.muted,
            fontSize = 12.sp,
            maxLines = 1,
        )
    }
}

@Composable
fun OceanHomeSheetContent(
    sheet: HomeSheet,
    ui: UiSnapshot,
    actions: OceanActions,
    onShowToast: (String) -> Unit,
    onSwitchSheet: (HomeSheet?) -> Unit,
) {
    val palette = LocalOceanPalette.current
    val haptic = LocalHapticFeedback.current

    when (sheet) {
        is HomeSheet.Memory -> {
            Text(
                text = "这里设置的是运行时主机内存规格，不改变 GPU 显存。",
                color = palette.muted,
                fontSize = 13.sp,
                lineHeight = 20.sp,
            )
            Spacer(Modifier.height(14.dp))
            val choices = buildList {
                if (sheet.option.supportsStandard) add("SHAPE_STANDARD" to "标准内存")
                if (sheet.option.supportsHighMem) add("SHAPE_HIGHMEM" to "高内存")
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                choices.forEach { (shapeValue, label) ->
                    val active = sheet.currentShape == shapeValue
                    OceanOptionPill(
                        text = label,
                        active = active,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val updated = updateTargetShape(
                                current = ui.config.targets,
                                accelerator = sheet.option.accelerator,
                                newShape = shapeValue,
                                multiMode = sheet.multiMode,
                            )
                            actions.onSaveConfig(ui.config.copy(targets = updated))
                            onSwitchSheet(null)
                        },
                    )
                }
            }
        }

        HomeSheet.Duration -> {
            DurationPickerSheetBody(
                currentSeconds = ui.config.maxDurationSec,
                onSelectSeconds = { sec ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onSaveConfig(ui.config.copy(maxDurationSec = sec))
                    onSwitchSheet(null)
                },
                onCustomClick = {
                    onSwitchSheet(HomeSheet.CustomDuration)
                },
            )
        }

        HomeSheet.CustomDuration -> {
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

        is HomeSheet.StartConfirm -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = palette.bg,
            ) {
                Column(modifier = Modifier.padding(horizontal = 15.dp, vertical = 6.dp)) {
                    sheet.targets.forEachIndexed { idx, t ->
                        OceanSummaryRow(
                            key = if (idx == 0) "首选 GPU" else "备选 $idx",
                            value = "${t.accelerator} · ${OceanFormatters.memoryLabel(t.shape)} (每轮${t.attempts}次)",
                            showDividerAbove = idx > 0,
                        )
                    }
                    OceanSummaryRow(
                        key = "最长等待",
                        value = OceanFormatters.naturalDurationSeconds(ui.config.maxDurationSec),
                        showDividerAbove = true,
                    )
                    OceanSummaryRow(
                        key = "重试间隔",
                        value = OceanFormatters.naturalIntervalSeconds(ui.config.intervalSec),
                        showDividerAbove = true,
                    )
                    OceanSummaryRow(
                        key = "并发策略",
                        value = if (ui.config.allowMultipleRuntimes) "允许多实例并存" else "单实例防重复",
                        showDividerAbove = true,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            OceanNoticeBox(
                text = "账号具备 GPU 资格不代表平台当前一定有空闲库存，守候可能需要持续等待。分配成功后将真实消耗 Colab 算力（CU），直到你在应用或 Colab 中释放实例；关闭应用不会释放实例。",
            )
            Spacer(Modifier.height(18.dp))
            OceanPrimaryButton(
                text = "我已了解计费，确认守候",
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    actions.onRequestNotificationPermission()
                    actions.onStartWatch(false)
                    onSwitchSheet(null)
                },
            )
            OceanCancelTextButton(text = "取消", onClick = { onSwitchSheet(null) })
        }

        is HomeSheet.ReleaseConfirm -> {
            val gpuName = sheet.runtime.accelerator.trim().ifBlank { "GPU" }
            OceanNoticeBox(
                text = "释放后该 $gpuName 实例上的运行任务会立即中断，未保存的数据将丢失，同时停止该实例的 CU 消耗。确认继续释放？",
            )
            Spacer(Modifier.height(18.dp))
            OceanPrimaryButton(
                text = "确认释放",
                danger = true,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    actions.onReleaseRuntime(sheet.runtime)
                    onSwitchSheet(null)
                },
            )
            OceanCancelTextButton(text = "继续运行", onClick = { onSwitchSheet(null) })
        }

        HomeSheet.UnlockConfirm -> {
            OceanNoticeBox(
                text = "请确认你已刷新核对过 Colab 活跃实例。确认解锁仅清除本机待核对锁定标记，不会释放任何已分配实例。",
            )
            Spacer(Modifier.height(18.dp))
            OceanPrimaryButton(
                text = "确认解锁",
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    actions.onAckUnconfirmed()
                    onSwitchSheet(null)
                },
            )
            OceanCancelTextButton(text = "取消", onClick = { onSwitchSheet(null) })
        }
    }
}

@Composable
fun DurationPickerSheetBody(
    currentSeconds: Int,
    onSelectSeconds: (Int) -> Unit,
    onCustomClick: () -> Unit,
) {
    val palette = LocalOceanPalette.current
    Text(
        text = "超过设定时间仍没有可用 GPU，会自动停止申请。不会释放已经获得的实例。",
        color = palette.muted,
        fontSize = 13.sp,
        lineHeight = 20.sp,
    )
    Spacer(Modifier.height(14.dp))
    val presets = listOf(
        15 * 60,
        30 * 60,
        60 * 60,
        120 * 60,
        360 * 60,
        1440 * 60,
    )
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        presets.chunked(3).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                rowItems.forEach { sec ->
                    OceanOptionPill(
                        text = OceanFormatters.naturalDurationSeconds(sec),
                        active = currentSeconds == sec,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectSeconds(sec) },
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(18.dp))
    OceanSecondaryButton(
        text = "自定义时间",
        onClick = onCustomClick,
    )
}

@Composable
fun CustomDurationSheetBody(
    currentSeconds: Int,
    onConfirmSeconds: (Int) -> Unit,
    onInvalid: () -> Unit,
) {
    val palette = LocalOceanPalette.current
    val initialMin = (currentSeconds / 60).coerceIn(1, 1440)
    var minutesInput by remember(currentSeconds) { mutableStateOf(initialMin.toString()) }
    Text(
        text = "时长（分钟，1 至 1440 分钟）",
        color = palette.ink,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = minutesInput,
        onValueChange = { minutesInput = it.filter(Char::isDigit).take(4) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = palette.blue,
            unfocusedBorderColor = palette.line,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(16.dp))
    OceanPrimaryButton(
        text = "确定",
        onClick = {
            val m = minutesInput.toIntOrNull()
            if (m == null || m !in 1..1440) {
                onInvalid()
                return@OceanPrimaryButton
            }
            onConfirmSeconds(m * 60)
        },
    )
}

@Composable
fun OceanOptionPill(
    text: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = LocalOceanPalette.current
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(13.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(13.dp),
        color = if (active) palette.tint else palette.bg,
        border = BorderStroke(1.dp, if (active) palette.blue else Color.Transparent),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                color = if (active) palette.blue else palette.ink,
                fontSize = 13.5.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun resolveActiveTargets(
    configured: List<TargetSpec>,
    eligibleOptions: List<EligibleGpuOption>,
): List<TargetSpec> {
    if (eligibleOptions.isEmpty()) return emptyList()
    val byAcc = eligibleOptions.associateBy { it.accelerator }
    val valid = configured.mapNotNull { spec ->
        val acc = spec.accelerator.trim().uppercase()
        val opt = byAcc[acc] ?: return@mapNotNull null
        spec.copy(
            variant = "VARIANT_GPU",
            accelerator = acc,
            shape = opt.defaultShape(spec.shape),
            attempts = spec.attempts.coerceIn(1, 20),
        )
    }.distinctBy { it.accelerator }

    if (valid.isNotEmpty()) return valid
    val first = eligibleOptions.first()
    return listOf(
        TargetSpec(
            variant = "VARIANT_GPU",
            accelerator = first.accelerator,
            shape = first.defaultShape(),
            attempts = 4,
        )
    )
}

private fun updateTargetsOnTap(
    current: List<TargetSpec>,
    existingConfigTargets: List<TargetSpec>,
    tapped: EligibleGpuOption,
    preferredShape: String,
    multiMode: Boolean,
    onTooFew: () -> Unit,
): List<TargetSpec>? {
    val existingAttempts = existingConfigTargets
        .firstOrNull { it.accelerator.equals(tapped.accelerator, ignoreCase = true) }
        ?.attempts
        ?.coerceIn(1, 20)

    return if (multiMode) {
        val already = current.any { it.accelerator == tapped.accelerator }
        if (already) {
            if (current.size <= 1) {
                onTooFew()
                null
            } else {
                current.filterNot { it.accelerator == tapped.accelerator }
            }
        } else {
            current + TargetSpec(
                variant = "VARIANT_GPU",
                accelerator = tapped.accelerator,
                shape = tapped.defaultShape(preferredShape),
                attempts = existingAttempts ?: 2,
            )
        }
    } else {
        listOf(
            TargetSpec(
                variant = "VARIANT_GPU",
                accelerator = tapped.accelerator,
                shape = tapped.defaultShape(preferredShape),
                attempts = existingAttempts ?: 4,
            )
        )
    }
}

private fun updateTargetShape(
    current: List<TargetSpec>,
    accelerator: String,
    newShape: String,
    multiMode: Boolean,
): List<TargetSpec> {
    val idx = current.indexOfFirst { it.accelerator.equals(accelerator, ignoreCase = true) }
    return if (idx >= 0) {
        current.toMutableList().apply {
            set(idx, get(idx).copy(shape = newShape))
        }
    } else if (multiMode) {
        current + TargetSpec(
            variant = "VARIANT_GPU",
            accelerator = accelerator,
            shape = newShape,
            attempts = 2,
        )
    } else {
        listOf(
            TargetSpec(
                variant = "VARIANT_GPU",
                accelerator = accelerator,
                shape = newShape,
                attempts = 4,
            )
        )
    }
}
