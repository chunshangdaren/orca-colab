package com.orca.colab

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orca.colab.data.Phase
import com.orca.colab.data.WatcherState
import kotlinx.coroutines.delay

@Composable
fun OceanApp(
    ui: UiSnapshot,
    watcher: WatcherState?,
    actions: OceanActions,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var themeMode by remember { mutableIntStateOf(OceanThemeStorage.load(context)) }
    var currentTab by remember { mutableStateOf(OceanTab.HOME) }
    var homeSheet by remember { mutableStateOf<HomeSheet?>(null) }
    var settingsSheet by remember { mutableStateOf<SettingsSheet?>(null) }
    var toastMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(watcher?.finishedAt, watcher?.phase) {
        if (ui.authorized && watcher?.phase == Phase.ACQUIRED && watcher.finishedAt > 0L) {
            homeSheet = null
            settingsSheet = null
            actions.onRefreshSummary()
        }
    }

    LaunchedEffect(toastMessage) {
        if (toastMessage != null) {
            delay(2400L)
            toastMessage = null
        }
    }

    val scrollState = rememberScrollState()
    LaunchedEffect(currentTab) {
        scrollState.scrollTo(0)
    }

    OceanTheme(themeMode = themeMode) {
        val palette = LocalOceanPalette.current
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.bg),
        ) {
            val isCompactWidth = maxWidth < 365.dp
            val horizontalPad = if (isCompactWidth) 14.dp else 20.dp

            Scaffold(
                containerColor = palette.bg,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    OceanBottomNav(
                        currentTab = currentTab,
                        onSelectTab = { tab ->
                            if (tab != currentTab) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                homeSheet = null
                                settingsSheet = null
                                currentTab = tab
                            }
                        },
                    )
                },
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 520.dp)
                            .statusBarsPadding()
                            .verticalScroll(scrollState)
                            .padding(horizontal = horizontalPad)
                            .padding(bottom = 24.dp),
                    ) {
                        OceanHeader(
                            tab = currentTab,
                            isCompactWidth = isCompactWidth,
                            showRefresh = currentTab == OceanTab.HOME && ui.authorized,
                            loadingRefresh = ui.loadingSummary,
                            onRefresh = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                actions.onRefreshSummary()
                            },
                        )

                        val safeBanner = remember(ui.banner, currentTab) {
                            if (currentTab == OceanTab.HOME) {
                                OceanFormatters.sanitizeBannerForHome(ui.banner)
                            } else {
                                OceanFormatters.sanitizeTechnicalText(ui.banner)
                            }
                        }

                        AnimatedVisibility(
                            visible = ui.banner.isNotBlank() && safeBanner.isNotBlank(),
                            enter = fadeIn(tween(180)),
                            exit = fadeOut(tween(140)),
                        ) {
                            OceanBannerCard(
                                text = safeBanner,
                                onDismiss = actions.onClearBanner,
                                modifier = Modifier.padding(bottom = 14.dp),
                            )
                        }

                        AnimatedContent(
                            targetState = currentTab,
                            transitionSpec = {
                                fadeIn(tween(170)) togetherWith fadeOut(tween(130))
                            },
                            label = "ocean_tab_content",
                        ) { tab ->
                            when (tab) {
                                OceanTab.HOME -> OceanHomeScreen(
                                    ui = ui,
                                    watcher = watcher,
                                    isCompactWidth = isCompactWidth,
                                    actions = actions,
                                    onShowToast = { toastMessage = it },
                                    onOpenSheet = { sheet ->
                                        settingsSheet = null
                                        homeSheet = sheet
                                    },
                                )

                                OceanTab.HISTORY -> OceanHistoryScreen(
                                    ui = ui,
                                    watcher = watcher,
                                )

                                OceanTab.SETTINGS -> OceanSettingsScreen(
                                    ui = ui,
                                    watcher = watcher,
                                    themeMode = themeMode,
                                    actions = actions,
                                    onThemeModeChange = { mode ->
                                        themeMode = mode
                                        OceanThemeStorage.save(context, mode)
                                        toastMessage = "已切换为${OceanThemeMode.label(mode)}主题"
                                    },
                                    onShowToast = { toastMessage = it },
                                    onOpenSheet = { sheet ->
                                        homeSheet = null
                                        settingsSheet = sheet
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // Floating Toast
            AnimatedVisibility(
                visible = toastMessage != null,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 92.dp, start = 20.dp, end = 20.dp),
                enter = fadeIn(tween(180)),
                exit = fadeOut(tween(160)),
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = palette.toastBg,
                    shadowElevation = 6.dp,
                ) {
                    Text(
                        text = toastMessage.orEmpty(),
                        color = Color.White,
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 11.dp),
                    )
                }
            }

            // Unified Bottom Sheet Overlay
            val activeHome = homeSheet
            val activeSettings = settingsSheet
            val sheetTitle = when {
                activeHome != null -> homeSheetTitle(activeHome)
                activeSettings != null -> settingsSheetTitle(activeSettings)
                else -> ""
            }
            OceanSheetOverlay(
                visible = activeHome != null || activeSettings != null,
                title = sheetTitle,
                onDismiss = {
                    homeSheet = null
                    settingsSheet = null
                },
            ) {
                if (activeHome != null) {
                    OceanHomeSheetContent(
                        sheet = activeHome,
                        ui = ui,
                        actions = actions,
                        onShowToast = { toastMessage = it },
                        onSwitchSheet = { homeSheet = it },
                    )
                } else if (activeSettings != null) {
                    OceanSettingsSheetContent(
                        sheet = activeSettings,
                        ui = ui,
                        watcher = watcher,
                        themeMode = themeMode,
                        actions = actions,
                        onThemeModeChange = { mode ->
                            themeMode = mode
                            OceanThemeStorage.save(context, mode)
                            toastMessage = "已切换为${OceanThemeMode.label(mode)}主题"
                        },
                        onShowToast = { toastMessage = it },
                        onSwitchSheet = { settingsSheet = it },
                    )
                }
            }
        }
    }
}

@Composable
private fun OceanHeader(
    tab: OceanTab,
    isCompactWidth: Boolean,
    showRefresh: Boolean,
    loadingRefresh: Boolean,
    onRefresh: () -> Unit,
) {
    val palette = LocalOceanPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                top = if (isCompactWidth) 16.dp else 20.dp,
                bottom = if (isCompactWidth) 16.dp else 20.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        when (tab) {
            OceanTab.HOME -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Image(
                    painter = painterResource(R.drawable.ocean_logo),
                    contentDescription = "Orca Colab",
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(11.dp)),
                )
                Text(
                    text = "Orca Colab",
                    color = palette.ink,
                    fontSize = if (isCompactWidth) 21.sp else 23.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.8).sp,
                )
            }

            OceanTab.HISTORY -> Text(
                text = "运行记录",
                color = palette.ink,
                fontSize = 25.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp,
            )

            OceanTab.SETTINGS -> Text(
                text = "设置",
                color = palette.ink,
                fontSize = 25.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp,
            )
        }

        if (showRefresh) {
            val spinTransition = rememberInfiniteTransition(label = "refresh_spin")
            val spinAngle by spinTransition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(700, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "refresh_angle",
            )
            Surface(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(enabled = !loadingRefresh, role = Role.Button, onClick = onRefresh),
                shape = CircleShape,
                color = palette.paper,
                shadowElevation = if (palette.isDark) 0.dp else 1.dp,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    OceanIcon(
                        resId = R.drawable.ic_refresh,
                        contentDescription = "刷新账号信息",
                        tint = if (loadingRefresh) palette.blue else palette.ink,
                        size = 18.dp,
                        modifier = if (loadingRefresh) {
                            Modifier.graphicsLayer { rotationZ = spinAngle }
                        } else {
                            Modifier
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun OceanBannerCard(
    text: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalOceanPalette.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(15.dp),
        color = palette.tint,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OceanIcon(resId = R.drawable.ic_info, tint = palette.blue, size = 17.dp)
            Spacer(Modifier.width(9.dp))
            Text(
                text = text,
                color = palette.ink,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                OceanIcon(resId = R.drawable.ic_close, contentDescription = "关闭提示", tint = palette.muted, size = 15.dp)
            }
        }
    }
}

@Composable
private fun OceanBottomNav(
    currentTab: OceanTab,
    onSelectTab: (OceanTab) -> Unit,
) {
    val palette = LocalOceanPalette.current
    Surface(
        color = palette.paper,
        shadowElevation = if (palette.isDark) 0.dp else 4.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(color = palette.line, thickness = 1.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 6.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OceanTab.entries.forEach { tab ->
                    val active = tab == currentTab
                    val tint = if (active) palette.blue else palette.navInactive
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Tab,
                                onClick = { onSelectTab(tab) },
                            )
                            .padding(vertical = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        OceanIcon(resId = tab.iconRes, tint = tint, size = 23.dp)
                        Text(
                            text = tab.label,
                            color = tint,
                            fontSize = 11.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

private fun homeSheetTitle(sheet: HomeSheet): String = when (sheet) {
    is HomeSheet.Memory -> "${sheet.option.accelerator} 内存规格"
    HomeSheet.Duration -> "最长守候时间"
    HomeSheet.CustomDuration -> "自定义守候时间"
    is HomeSheet.StartConfirm -> "确认开始守候"
    is HomeSheet.ReleaseConfirm -> "释放 ${sheet.runtime.accelerator.ifBlank { "GPU" }} 实例？"
    HomeSheet.UnlockConfirm -> "人工核对解锁"
}

private fun settingsSheetTitle(sheet: SettingsSheet): String = when (sheet) {
    SettingsSheet.Account -> "Google 账号"
    SettingsSheet.ImportClientJson -> "导入 OAuth 客户端"
    SettingsSheet.Ntfy -> "ntfy 跨设备推送"
    SettingsSheet.DefaultDuration -> "默认守候时间"
    SettingsSheet.CustomDuration -> "自定义守候时间"
    SettingsSheet.ThemePicker -> "主题外观"
    SettingsSheet.About -> "关于 Orca Colab"
}
