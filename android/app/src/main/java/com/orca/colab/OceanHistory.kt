package com.orca.colab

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orca.colab.data.WatcherState

@Composable
fun OceanHistoryScreen(
    ui: UiSnapshot,
    watcher: WatcherState?,
) {
    val palette = LocalOceanPalette.current
    val haptic = LocalHapticFeedback.current
    var selectedCategory by remember { mutableStateOf(OceanRecordCategory.ALL) }
    val expandedIds = remember { mutableStateMapOf<String, Boolean>() }

    val mergedEvents = remember(ui.events, watcher?.logs) {
        OceanFormatters.mergeEvents(ui.events, watcher?.logs.orEmpty())
    }

    val allRecords = remember(mergedEvents) {
        mergedEvents.mapIndexed { idx, entry ->
            OceanFormatters.toRecordItem(entry, idx)
        }
    }

    val filteredRecords = remember(allRecords, selectedCategory) {
        when (selectedCategory) {
            OceanRecordCategory.ALL -> allRecords
            else -> allRecords.filter { it.category == selectedCategory }
        }
    }

    val grouped = remember(filteredRecords) {
        filteredRecords.groupBy { it.dayGroup }.entries.toList()
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        OceanSegmentedFilter(
            selected = selectedCategory,
            onSelect = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                selectedCategory = it
            },
        )

        if (grouped.isEmpty()) {
            Spacer(Modifier.height(24.dp))
            OceanCard(contentPadding = PaddingValues(vertical = 56.dp, horizontal = 20.dp)) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(palette.tint),
                        contentAlignment = Alignment.Center,
                    ) {
                        OceanIcon(resId = R.drawable.ic_history, tint = palette.blue, size = 24.dp)
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "暂时没有相关记录",
                        color = palette.muted,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            grouped.forEachIndexed { groupIdx, (dayLabel, items) ->
                if (groupIdx > 0) Spacer(Modifier.height(18.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = dayLabel,
                        color = palette.ink,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.4).sp,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${items.size} 条记录",
                        color = palette.muted,
                        fontSize = 13.sp,
                    )
                }

                OceanCard(contentPadding = PaddingValues(horizontal = 16.dp)) {
                    items.forEachIndexed { itemIdx, item ->
                        if (itemIdx > 0) {
                            HorizontalDivider(color = palette.line, thickness = 1.dp)
                        }
                        val expanded = expandedIds[item.id] == true
                        OceanRecordRow(
                            item = item,
                            expanded = expanded,
                            onToggleExpand = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                expandedIds[item.id] = !expanded
                            },
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Text(
                text = "点击任意记录可展开或折叠已脱敏的技术原文",
                color = palette.muted,
                fontSize = 11.5.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun OceanSegmentedFilter(
    selected: OceanRecordCategory,
    onSelect: (OceanRecordCategory) -> Unit,
) {
    val palette = LocalOceanPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 16.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(palette.segmentBg)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        OceanRecordCategory.entries.forEach { category ->
            val active = category == selected
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Tab) { onSelect(category) },
                shape = RoundedCornerShape(10.dp),
                color = if (active) palette.paper else androidx.compose.ui.graphics.Color.Transparent,
                shadowElevation = if (active && !palette.isDark) 1.dp else 0.dp,
            ) {
                Text(
                    text = category.label,
                    color = if (active) palette.ink else palette.muted,
                    fontSize = 13.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(vertical = 9.dp, horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun OceanRecordRow(
    item: OceanRecordItem,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    val palette = LocalOceanPalette.current
    val (iconBg, iconTint) = when (item.tone) {
        OceanRecordTone.SUCCESS -> palette.badgeBg to palette.badgeInk
        OceanRecordTone.WARN -> palette.noticeBg to palette.noticeInk
        OceanRecordTone.ERROR -> palette.dangerBg to palette.dangerInk
        OceanRecordTone.INFO -> palette.tint to palette.blue
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onToggleExpand)
            .padding(vertical = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(35.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(iconBg),
                contentAlignment = Alignment.Center,
            ) {
                OceanIcon(resId = item.iconRes, tint = iconTint, size = 18.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item.title,
                        color = palette.ink,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = item.timeText,
                        color = palette.muted,
                        fontSize = 11.sp,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = item.summary,
                    color = palette.muted,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = if (expanded) "收起技术原文" else "查看技术原文（已脱敏）",
                        color = palette.blue,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    OceanIcon(
                        resId = R.drawable.ic_down,
                        tint = palette.blue,
                        size = 12.dp,
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 47.dp, top = 10.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(palette.bg)
                    .padding(12.dp),
            ) {
                Text(
                    text = "时间：${item.fullTimeText}",
                    color = palette.muted,
                    fontSize = 11.sp,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = item.technicalDetail,
                    color = palette.ink,
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}
