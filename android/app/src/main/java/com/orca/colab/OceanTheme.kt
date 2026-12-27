package com.orca.colab

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

@Immutable
data class OceanPalette(
    val isDark: Boolean,
    val bg: Color,
    val paper: Color,
    val ink: Color,
    val muted: Color,
    val subtle: Color,
    val blue: Color,
    val blueGradStart: Color,
    val blueGradEnd: Color,
    val line: Color,
    val tint: Color,
    val green: Color,
    val badgeBg: Color,
    val badgeInk: Color,
    val successRing: Color,
    val noticeBg: Color,
    val noticeInk: Color,
    val dangerBg: Color,
    val dangerInk: Color,
    val segmentBg: Color,
    val switchOff: Color,
    val handle: Color,
    val scrim: Color,
    val toastBg: Color,
    val radarBg: Color,
    val radarRing: Color,
    val radarInnerRing: Color,
    val navInactive: Color,
)

private val LightOceanPalette = OceanPalette(
    isDark = false,
    bg = Color(0xFFF4F6FA),
    paper = Color(0xFFFFFFFF),
    ink = Color(0xFF14223B),
    muted = Color(0xFF8190A6),
    subtle = Color(0xFF718399),
    blue = Color(0xFF2461EE),
    blueGradStart = Color(0xFF2775FA),
    blueGradEnd = Color(0xFF2355E6),
    line = Color(0xFFE9EDF4),
    tint = Color(0xFFEDF4FF),
    green = Color(0xFF159C81),
    badgeBg = Color(0xFFE3F8F0),
    badgeInk = Color(0xFF0D9978),
    successRing = Color(0xFFEFFBF6),
    noticeBg = Color(0xFFFFF7E9),
    noticeInk = Color(0xFFA36721),
    dangerBg = Color(0xFFFFF0F1),
    dangerInk = Color(0xFFDC4557),
    segmentBg = Color(0xFFE8EDF4),
    switchOff = Color(0xFFDCE3EE),
    handle = Color(0xFFDCE4ED),
    scrim = Color(0x550A1D39),
    toastBg = Color(0xEB142746),
    radarBg = Color(0xFFEDF5FF),
    radarRing = Color(0xFFDAE9FF),
    radarInnerRing = Color(0xFFC8DEFF),
    navInactive = Color(0xFF94A1B5),
)

private val DarkOceanPalette = OceanPalette(
    isDark = true,
    bg = Color(0xFF0B1322),
    paper = Color(0xFF131E33),
    ink = Color(0xFFEEF4FF),
    muted = Color(0xFF8BA0BE),
    subtle = Color(0xFF9BB0CE),
    blue = Color(0xFF4D86FF),
    blueGradStart = Color(0xFF3E7EFF),
    blueGradEnd = Color(0xFF2459DF),
    line = Color(0xFF22314D),
    tint = Color(0xFF172B4D),
    green = Color(0xFF2AD4A8),
    badgeBg = Color(0xFF11352D),
    badgeInk = Color(0xFF43E2BA),
    successRing = Color(0xFF132D27),
    noticeBg = Color(0xFF2B2112),
    noticeInk = Color(0xFFF6BD6B),
    dangerBg = Color(0xFF35171E),
    dangerInk = Color(0xFFFF7887),
    segmentBg = Color(0xFF1A2740),
    switchOff = Color(0xFF2C3B57),
    handle = Color(0xFF324565),
    scrim = Color(0x88040B16),
    toastBg = Color(0xF01C2C49),
    radarBg = Color(0xFF152540),
    radarRing = Color(0xFF243C63),
    radarInnerRing = Color(0xFF2D4A78),
    navInactive = Color(0xFF6F84A3),
)

val LocalOceanPalette = staticCompositionLocalOf { LightOceanPalette }

@Composable
fun OceanTheme(
    themeMode: Int,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themeMode) {
        OceanThemeMode.LIGHT -> false
        OceanThemeMode.DARK -> true
        else -> systemDark
    }
    val palette = if (useDark) DarkOceanPalette else LightOceanPalette
    val colorScheme = if (useDark) {
        darkColorScheme(
            primary = palette.blue,
            onPrimary = Color.White,
            background = palette.bg,
            onBackground = palette.ink,
            surface = palette.paper,
            onSurface = palette.ink,
            surfaceVariant = palette.segmentBg,
            onSurfaceVariant = palette.muted,
            outline = palette.line,
            error = palette.dangerInk,
        )
    } else {
        lightColorScheme(
            primary = palette.blue,
            onPrimary = Color.White,
            background = palette.bg,
            onBackground = palette.ink,
            surface = palette.paper,
            onSurface = palette.ink,
            surfaceVariant = palette.segmentBg,
            onSurfaceVariant = palette.muted,
            outline = palette.line,
            error = palette.dangerInk,
        )
    }

    val view = LocalView.current
    val context = LocalContext.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = context.findActivity()
            if (activity != null) {
                val window = activity.window
                @Suppress("DEPRECATION")
                window.statusBarColor = palette.bg.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = palette.paper.toArgb()
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !useDark
                controller.isAppearanceLightNavigationBars = !useDark
            }
        }
    }

    CompositionLocalProvider(LocalOceanPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun OceanIcon(
    @DrawableRes resId: Int,
    contentDescription: String? = null,
    tint: Color = LocalOceanPalette.current.muted,
    size: Dp = 20.dp,
    modifier: Modifier = Modifier,
) {
    Icon(
        painter = painterResource(resId),
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.size(size),
    )
}

@Composable
fun OceanGpuChip(
    accelerator: String,
    size: Dp = 37.dp,
    modifier: Modifier = Modifier,
) {
    val palette = LocalOceanPalette.current
    val chipRes = OceanFormatters.chipDrawableOrNull(accelerator)
    if (chipRes != null) {
        Icon(
            painter = painterResource(chipRes),
            contentDescription = accelerator,
            tint = Color.Unspecified,
            modifier = modifier.size(size),
        )
    } else {
        Box(
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(11.dp))
                .background(palette.tint),
            contentAlignment = Alignment.Center,
        ) {
            OceanIcon(
                resId = R.drawable.ic_layers,
                tint = palette.blue,
                size = size * 0.58f,
            )
        }
    }
}

@Composable
fun Modifier.pressScale(enabled: Boolean = true): Modifier {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && pressed) 0.975f else 1f,
        animationSpec = tween(120),
        label = "press_scale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
fun OceanCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(18.dp),
    color: Color = LocalOceanPalette.current.paper,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = color,
        border = border,
        shadowElevation = if (LocalOceanPalette.current.isDark) 0.dp else 1.5.dp,
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

@Composable
fun OceanPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
    @DrawableRes iconRes: Int? = null,
    leadingText: String? = null,
) {
    val palette = LocalOceanPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && pressed) 0.975f else 1f,
        animationSpec = tween(120),
        label = "primary_btn_scale",
    )

    val containerModifier = if (danger) {
        Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clip(RoundedCornerShape(17.dp))
            .background(if (enabled) palette.dangerBg else palette.segmentBg)
    } else {
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(17.dp))
            .background(
                brush = Brush.linearGradient(
                    colors = if (enabled) {
                        listOf(palette.blueGradStart, palette.blueGradEnd)
                    } else {
                        listOf(palette.switchOff, palette.switchOff)
                    }
                )
            )
    }

    val textColor = when {
        !enabled -> palette.muted
        danger -> palette.dangerInk
        else -> Color.White
    }

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .then(containerModifier)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 18.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            if (leadingText != null) {
                Text(
                    text = leadingText,
                    color = textColor,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
            } else if (iconRes != null) {
                OceanIcon(resId = iconRes, tint = textColor, size = 20.dp)
            }
            Text(
                text = text,
                color = textColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.3.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun OceanSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
    @DrawableRes iconRes: Int? = null,
) {
    val palette = LocalOceanPalette.current
    val bg = when {
        !enabled -> palette.segmentBg
        danger -> palette.dangerBg
        else -> palette.tint
    }
    val fg = when {
        !enabled -> palette.muted
        danger -> palette.dangerInk
        else -> palette.blue
    }
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 49.dp),
        shape = RoundedCornerShape(15.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = bg,
            contentColor = fg,
            disabledContainerColor = palette.segmentBg,
            disabledContentColor = palette.muted,
        ),
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        if (iconRes != null) {
            OceanIcon(resId = iconRes, tint = fg, size = 18.dp)
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = text,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun OceanActionRow(
    @DrawableRes iconRes: Int,
    label: String,
    value: String? = null,
    valueColor: Color? = null,
    onClick: () -> Unit,
    showDividerAbove: Boolean = false,
) {
    val palette = LocalOceanPalette.current
    if (showDividerAbove) {
        HorizontalDivider(color = palette.line, thickness = 1.dp)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 57.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OceanIcon(resId = iconRes, tint = palette.subtle, size = 20.dp)
        Spacer(Modifier.width(11.dp))
        Text(
            text = label,
            color = palette.ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        if (!value.isNullOrBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = value,
                color = valueColor ?: palette.muted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(5.dp))
        OceanIcon(resId = R.drawable.ic_arrow, tint = palette.muted, size = 16.dp)
    }
}

@Composable
fun OceanToggleRow(
    @DrawableRes iconRes: Int,
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    showDividerAbove: Boolean = false,
    subtitle: String? = null,
) {
    val palette = LocalOceanPalette.current
    if (showDividerAbove) {
        HorizontalDivider(color = palette.line, thickness = 1.dp)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 57.dp)
            .clickable(role = Role.Switch) { onCheckedChange(!checked) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OceanIcon(resId = iconRes, tint = palette.subtle, size = 20.dp)
        Spacer(Modifier.width(11.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = palette.ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = palette.muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        OceanSwitch(checked = checked)
    }
}

@Composable
fun OceanSwitch(checked: Boolean) {
    val palette = LocalOceanPalette.current
    val trackColor by animateColorAsState(
        targetValue = if (checked) palette.blue else palette.switchOff,
        animationSpec = tween(180),
        label = "switch_track",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 21.dp else 3.dp,
        animationSpec = tween(180),
        label = "switch_thumb",
    )
    Box(
        modifier = Modifier
            .size(width = 43.dp, height = 25.dp)
            .clip(CircleShape)
            .background(trackColor),
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset, y = 3.dp)
                .size(19.dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

@Composable
fun OceanSummaryRow(
    key: String,
    value: String,
    valueColor: Color? = null,
    showDividerAbove: Boolean = false,
) {
    val palette = LocalOceanPalette.current
    if (showDividerAbove) {
        HorizontalDivider(color = palette.line, thickness = 1.dp)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = key,
            color = palette.muted,
            fontSize = 13.5.sp,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = value,
            color = valueColor ?: palette.ink,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
fun OceanNoticeBox(
    text: String,
    modifier: Modifier = Modifier,
    @DrawableRes iconRes: Int = R.drawable.ic_info,
) {
    val palette = LocalOceanPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(palette.noticeBg)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp),
        verticalAlignment = Alignment.Top,
    ) {
        OceanIcon(
            resId = iconRes,
            tint = palette.noticeInk,
            size = 18.dp,
            modifier = Modifier.padding(top = 2.dp),
        )
        Text(
            text = text,
            color = palette.noticeInk,
            fontSize = 13.sp,
            lineHeight = 20.sp,
        )
    }
}

@Composable
fun OceanSheetOverlay(
    visible: Boolean,
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalOceanPalette.current
    if (visible) {
        BackHandler(onBack = onDismiss)
    }
    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(160)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.scrim)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }
        AnimatedVisibility(
            visible = visible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(220)) { it } + fadeIn(tween(160)),
            exit = slideOutVertically(tween(180)) { it } + fadeOut(tween(140)),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val sheetMaxHeight = maxHeight * 0.88f
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = sheetMaxHeight)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                    shape = RoundedCornerShape(topStart = 27.dp, topEnd = 27.dp),
                    color = palette.paper,
                    shadowElevation = 16.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .imePadding()
                            .verticalScroll(rememberScrollState())
                            .padding(start = 23.dp, end = 23.dp, top = 12.dp, bottom = 26.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .size(width = 38.dp, height = 4.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(palette.handle),
                        )
                        Spacer(Modifier.height(19.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = title,
                                color = palette.ink,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f),
                            )
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(palette.bg)
                                    .clickable(role = Role.Button, onClick = onDismiss),
                                contentAlignment = Alignment.Center,
                            ) {
                                OceanIcon(
                                    resId = R.drawable.ic_close,
                                    contentDescription = "关闭",
                                    tint = palette.muted,
                                    size = 17.dp,
                                )
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                        content()
                    }
                }
            }
        }
    }
}

@Composable
fun OceanCancelTextButton(
    text: String,
    onClick: () -> Unit,
    color: Color = LocalOceanPalette.current.muted,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
fun OceanOutlinedCompactButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val palette = LocalOceanPalette.current
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, if (enabled) palette.line else palette.line.copy(alpha = 0.5f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = palette.ink),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(text = text, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
    }
}
