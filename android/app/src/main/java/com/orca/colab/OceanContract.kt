package com.orca.colab

import android.content.Context
import androidx.annotation.DrawableRes
import com.orca.colab.data.LogEntry
import com.orca.colab.data.Phase
import com.orca.colab.data.RuntimeInfo
import com.orca.colab.data.RuntimeSpec
import com.orca.colab.data.TargetSpec
import com.orca.colab.data.WatcherConfig
import com.orca.colab.util.Sanitize
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * UI -> Coordinator/ViewModel callback contract for OceanApp.
 * Ocean composables never touch AppGraph, ViewModel, or services directly.
 */
data class OceanActions(
    val onLogin: () -> Unit = {},
    val onLogout: () -> Unit = {},
    val onRefreshSummary: () -> Unit = {},
    val onSaveConfig: (WatcherConfig) -> Unit = {},
    val onStartWatch: (ackUnconfirmed: Boolean) -> Unit = {},
    val onStopWatch: () -> Unit = {},
    val onReleaseRuntime: (RuntimeInfo) -> Unit = {},
    val onAckUnconfirmed: () -> Unit = {},
    val onStopAlarm: () -> Unit = {},
    val onTestNtfy: () -> Unit = {},
    val onClearBanner: () -> Unit = {},
    val onImportClientJson: (String) -> Unit = {},
    val onImportClientFile: () -> Unit = {},
    val onRequestNotificationPermission: () -> Unit = {},
    val onOpenNotificationSettings: () -> Unit = {},
    val onOpenSoundSettings: () -> Unit = {},
    val onRequestIgnoreBatteryOptimization: () -> Unit = {},
    val onOpenUrl: (String) -> Unit = {},
)

object OceanThemeMode {
    const val FOLLOW_SYSTEM = 0
    const val LIGHT = 1
    const val DARK = 2

    fun label(mode: Int): String = when (mode) {
        LIGHT -> "浅色"
        DARK -> "深色"
        else -> "跟随系统"
    }
}

object OceanLinks {
    const val PRIVACY_URL = "https://colab.chunshangdaren.com/privacy"
    const val TERMS_URL = "https://colab.chunshangdaren.com/terms"
}

enum class OceanTab(val label: String, @DrawableRes val iconRes: Int) {
    HOME("首页", R.drawable.ic_home),
    HISTORY("记录", R.drawable.ic_history),
    SETTINGS("设置", R.drawable.ic_settings),
}

object OceanThemeStorage {
    private const val PREFS_NAME = "orca_ocean_ui"
    private const val KEY_THEME_MODE = "theme_mode"

    fun load(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val value = prefs.getInt(KEY_THEME_MODE, OceanThemeMode.FOLLOW_SYSTEM)
        return if (value in OceanThemeMode.FOLLOW_SYSTEM..OceanThemeMode.DARK) {
            value
        } else {
            OceanThemeMode.FOLLOW_SYSTEM
        }
    }

    fun save(context: Context, mode: Int) {
        val normalized = if (mode in OceanThemeMode.FOLLOW_SYSTEM..OceanThemeMode.DARK) {
            mode
        } else {
            OceanThemeMode.FOLLOW_SYSTEM
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_THEME_MODE, normalized)
            .apply()
    }
}

data class EligibleGpuOption(
    val accelerator: String,
    val supportsStandard: Boolean,
    val supportsHighMem: Boolean,
) {
    val canSwitchMemory: Boolean get() = supportsStandard && supportsHighMem

    fun defaultShape(preferred: String? = null): String {
        if (preferred == "SHAPE_STANDARD" && supportsStandard) return "SHAPE_STANDARD"
        if (preferred == "SHAPE_HIGHMEM" && supportsHighMem) return "SHAPE_HIGHMEM"
        return when {
            accelerator == "A100" && supportsHighMem -> "SHAPE_HIGHMEM"
            supportsStandard -> "SHAPE_STANDARD"
            supportsHighMem -> "SHAPE_HIGHMEM"
            else -> "SHAPE_STANDARD"
        }
    }
}

enum class OceanRecordCategory(val label: String) {
    ALL("全部"),
    GPU("GPU"),
    ACCOUNT("账号"),
}

enum class OceanRecordTone {
    INFO,
    SUCCESS,
    WARN,
    ERROR,
}

data class OceanRecordItem(
    val id: String,
    val timeMs: Long,
    val dayGroup: String,
    val timeText: String,
    val fullTimeText: String,
    val category: OceanRecordCategory,
    val title: String,
    val summary: String,
    val technicalDetail: String,
    @DrawableRes val iconRes: Int,
    val tone: OceanRecordTone,
)

object OceanFormatters {
    private val gpuOrder = listOf("G4", "A100", "L4", "T4")
    private val timeShortFmt = DateTimeFormatter.ofPattern("HH:mm")
    private val timeFullFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val dayMonthFmt = DateTimeFormatter.ofPattern("M月d日")
    private val fullDateFmt = DateTimeFormatter.ofPattern("yyyy年M月d日")
    private val runtimeNameRegex = Regex("runtimes/[A-Za-z0-9._~-]+")
    private val opNameRegex = Regex("operations/[A-Za-z0-9._~%-]+")
    private val emailRegex = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")

    fun eligibleGpuOptions(specs: List<RuntimeSpec>): List<EligibleGpuOption> {
        val grouped = specs
            .filter { it.eligible && it.variant.equals("VARIANT_GPU", ignoreCase = true) }
            .groupBy { it.accelerator.trim().uppercase() }
            .filterKeys { it.isNotBlank() }

        val sortedKeys = grouped.keys.sortedWith(
            compareBy<String> {
                val idx = gpuOrder.indexOf(it)
                if (idx >= 0) idx else Int.MAX_VALUE
            }.thenBy { it }
        )

        return sortedKeys.mapNotNull { acc ->
            val items = grouped[acc].orEmpty()
            val std = items.any { it.shape.equals("SHAPE_STANDARD", ignoreCase = true) }
            val high = items.any { it.shape.equals("SHAPE_HIGHMEM", ignoreCase = true) }
            if (!std && !high) null else EligibleGpuOption(acc, std, high)
        }
    }

    @DrawableRes
    fun chipDrawableOrNull(accelerator: String): Int? = when (accelerator.trim().uppercase()) {
        "G4" -> R.drawable.chip_g4
        "A100" -> R.drawable.chip_a100
        "L4" -> R.drawable.chip_l4
        "T4" -> R.drawable.chip_t4
        else -> null
    }

    fun memoryLabel(shape: String?): String = when (shape?.trim()?.uppercase()) {
        "SHAPE_HIGHMEM", "HIGHMEM", "HIGH_MEM", "HIGH" -> "高内存"
        "SHAPE_STANDARD", "STANDARD" -> "标准内存"
        else -> "暂不可用"
    }

    fun tierLabel(tier: String?): String? {
        val raw = tier?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            raw.contains("PRO_PLUS") || raw.contains("PRO+") -> "PRO+"
            raw.contains("PRO") -> "PRO"
            raw.contains("PAYG") || raw.contains("PAY_AS_YOU_GO") -> "PAYG"
            raw.contains("FREE") || raw.contains("NONE") -> "FREE"
            else -> raw.removePrefix("SUBSCRIPTION_TIER_").take(8)
        }
    }

    fun tierText(tier: String?): String = when (tierLabel(tier)) {
        "PRO+" -> "Pro+ 会员"
        "PRO" -> "Pro 会员"
        "PAYG" -> "按量付费"
        "FREE" -> "免费版"
        null -> "会员状态暂不可用"
        else -> "已订阅"
    }

    fun naturalDurationSeconds(sec: Int): String {
        if (sec <= 0) return "不限时间"
        if (sec < 60) return "$sec 秒"
        val minutes = sec / 60
        val remSec = sec % 60
        if (minutes < 60) {
            return if (remSec == 0) "$minutes 分钟" else "$minutes 分 $remSec 秒"
        }
        val hours = minutes / 60
        val remMin = minutes % 60
        return when {
            remMin == 0 -> "$hours 小时"
            hours >= 24 && hours % 24 == 0 && remMin == 0 -> "${hours / 24} 天"
            else -> "$hours 小时 $remMin 分钟"
        }
    }

    fun naturalIntervalSeconds(sec: Int): String {
        if (sec <= 0) return "0 秒"
        return if (sec >= 60 && sec % 60 == 0) "${sec / 60} 分钟" else "$sec 秒"
    }

    fun formatElapsed(totalSeconds: Long): String {
        val s = totalSeconds.coerceAtLeast(0L)
        val h = s / 3600L
        val m = (s % 3600L) / 60L
        val sec = s % 60L
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        } else {
            String.format(Locale.US, "%02d:%02d", m, sec)
        }
    }

    fun formatBalance(value: Double?): String =
        if (value == null) "暂不可用" else String.format(Locale.US, "%.2f", value)

    fun formatRate(value: Double?): String =
        if (value == null) "暂不可用" else String.format(Locale.US, "%.2f CU/h", value)

    fun phaseTitle(phase: Phase): String = when (phase) {
        Phase.IDLE -> "准备就绪"
        Phase.STARTING -> "正在准备守候"
        Phase.CHECKING -> "正在检查账号与实例"
        Phase.PRIMARY -> "正在守候首选 GPU"
        Phase.FALLBACK -> "正在守候备选 GPU"
        Phase.ALLOCATING -> "正在等待分配结果"
        Phase.COOLING_DOWN -> "本轮结束，暂停等待"
        Phase.ACQUIRED -> "已获得 GPU 实例"
        Phase.EXISTING -> "检测到已有运行实例"
        Phase.EXHAUSTED -> "已达到最大守候轮数"
        Phase.INELIGIBLE -> "当前账号无所选规格资格"
        Phase.UNCONFIRMED -> "申请结果待核对"
        Phase.ERROR -> "守候异常停止"
        Phase.STOPPED -> "已停止守候"
        Phase.DEADLINE -> "已达到设定守候时长"
    }

    fun phaseSubtext(phase: Phase): String = when (phase) {
        Phase.STARTING -> "正在校验授权与可用规格"
        Phase.CHECKING -> "检查当前运行实例与资格状态"
        Phase.PRIMARY -> "优先尝试你指定的主目标规格"
        Phase.FALLBACK -> "主目标暂无空闲容量，尝试备选规格"
        Phase.ALLOCATING -> "已提交分配请求，等待平台完成创建"
        Phase.COOLING_DOWN -> "等待下一轮检查，遵循设定冷却间隔"
        Phase.ACQUIRED -> "实例分配成功后会持续消耗 CU，请及时使用或释放"
        Phase.EXISTING -> "为防止重复创建实例，守候已自动停止"
        Phase.EXHAUSTED -> "已完成全部设定轮数，未分配到空闲 GPU"
        Phase.INELIGIBLE -> "请刷新资格后选择当前账号可用的 GPU 规格"
        Phase.UNCONFIRMED -> "请求在未收到明确响应时中断，请先刷新核对实例"
        Phase.ERROR -> "遇到账号限制或网络故障，可在记录中查看详情"
        Phase.STOPPED -> "本次守候已由用户停止"
        Phase.DEADLINE -> "已超过设定的最长守候时间"
        Phase.IDLE -> "选择 GPU 并开始守候"
    }

    fun sanitizeBannerForHome(raw: String): String {
        if (raw.isBlank()) return ""
        var text = Sanitize.message(raw, "")
        text = runtimeNameRegex.replace(text, "当前实例")
        text = opNameRegex.replace(text, "分配操作")
        text = text.replace("SHAPE_HIGHMEM", "高内存")
            .replace("SHAPE_STANDARD", "标准内存")
            .replace("/HIGHMEM", " 高内存")
            .replace("/STANDARD", " 标准内存")
            .replace("VARIANT_GPU", "GPU")
            .replace("AuthorizationClient", "原生授权")
            .replace("PKCE", "安全验证")
            .replace("phase=unconfirmed", "结果待核对")
            .replace("unconfirmed", "待核对")
        return text.trim()
    }

    fun sanitizeTechnicalText(raw: String): String {
        var s = Sanitize.message(raw, "暂无详细信息")
        s = runtimeNameRegex.replace(s, "runtimes/[已脱敏]")
        s = opNameRegex.replace(s, "operations/[已脱敏]")
        s = emailRegex.replace(s, "[邮箱已脱敏]")
        return s
    }

    fun ntfyEventLabel(event: String): String = when (event) {
        "gpu_acquired" -> "获得 GPU 成功"
        "round_failed" -> "单轮无容量汇总"
        "watcher_stopped_error" -> "异常或待核对停止"
        "forward_event" -> "其他状态转发"
        else -> event
    }

    fun runtimeMatch(rt: RuntimeInfo, acquired: RuntimeInfo?): Boolean {
        if (acquired == null) return false
        if (rt.name.isNotBlank() && acquired.name.isNotBlank() && rt.name == acquired.name) return true
        if (rt.endpoint.isNotBlank() && acquired.endpoint.isNotBlank() && rt.endpoint == acquired.endpoint) return true
        return false
    }

    fun targetDisplayLine(spec: TargetSpec): String =
        "${spec.accelerator} · ${memoryLabel(spec.shape)}"

    fun mergeEvents(events: List<LogEntry>, watcherLogs: List<LogEntry>): List<LogEntry> {
        return (events + watcherLogs)
            .distinctBy { Triple(it.timeMs, it.level, it.message) }
            .sortedByDescending { it.timeMs }
    }

    fun toRecordItem(entry: LogEntry, index: Int, zone: ZoneId = ZoneId.systemDefault()): OceanRecordItem {
        val raw = entry.message.trim()
        val lower = raw.lowercase(Locale.ROOT)
        val levelLower = entry.level.lowercase(Locale.ROOT)

        val instant = if (entry.timeMs > 0L) Instant.ofEpochMilli(entry.timeMs) else null
        val zoned = instant?.atZone(zone)
        val today = LocalDate.now(zone)
        val dayGroup = when (val d = zoned?.toLocalDate()) {
            null -> "近期"
            today -> "今天"
            today.minusDays(1) -> "昨天"
            else -> if (d.year == today.year) d.format(dayMonthFmt) else d.format(fullDateFmt)
        }
        val timeText = zoned?.format(timeShortFmt) ?: "--:--"
        val fullTimeText = zoned?.format(timeFullFmt) ?: "时间暂不可用"

        val category = when {
            lower.contains("oauth") ||
                lower.contains("token") ||
                lower.contains("授权") ||
                lower.contains("登录") ||
                lower.contains("退出") ||
                lower.contains("客户端") ||
                lower.contains("订阅") ||
                lower.contains("查询") ||
                lower.contains("配置") ||
                lower.contains("解锁") ||
                lower.contains("ntfy 测试") -> OceanRecordCategory.ACCOUNT

            lower.contains("gpu") ||
                lower.contains("守候") ||
                lower.contains("轮") ||
                lower.contains("容量") ||
                lower.contains("限流") ||
                lower.contains("分配") ||
                lower.contains("释放") ||
                lower.contains("实例") ||
                lower.contains("规格") ||
                lower.contains("runtime") ||
                lower.contains("unconfirmed") ||
                lower.contains("退避") ||
                lower.contains("尝试") -> OceanRecordCategory.GPU

            else -> OceanRecordCategory.ACCOUNT
        }

        val (title, summary, iconRes, tone) = summarizeLog(raw, lower, levelLower)
        return OceanRecordItem(
            id = "${entry.timeMs}_${index}_${raw.hashCode()}",
            timeMs = entry.timeMs,
            dayGroup = dayGroup,
            timeText = timeText,
            fullTimeText = fullTimeText,
            category = category,
            title = title,
            summary = summary,
            technicalDetail = sanitizeTechnicalText(raw),
            iconRes = iconRes,
            tone = tone,
        )
    }

    private data class SummaryMeta(
        val title: String,
        val summary: String,
        @DrawableRes val iconRes: Int,
        val tone: OceanRecordTone,
    )

    private fun summarizeLog(raw: String, lower: String, level: String): SummaryMeta {
        val cleanSummary = sanitizeBannerForHome(raw)
        return when {
            lower.contains("已获得") || (lower.contains("gpu_acquired") && lower.contains("已发送")) ->
                SummaryMeta(
                    title = if (lower.contains("ntfy")) "已发送获得 GPU 推送" else "已成功分配 GPU",
                    summary = cleanSummary,
                    iconRes = R.drawable.ic_check,
                    tone = OceanRecordTone.SUCCESS,
                )
            lower.contains("已有目标实例") || lower.contains("已有活跃实例") ->
                SummaryMeta(
                    title = "检测到已有运行实例",
                    summary = "为避免重复申请并额外计费，已暂停本次自动申请",
                    iconRes = R.drawable.ic_bolt,
                    tone = OceanRecordTone.WARN,
                )
            lower.contains("释放") ->
                SummaryMeta(
                    title = if (lower.contains("失败")) "释放实例失败" else "已释放运行实例",
                    summary = cleanSummary,
                    iconRes = R.drawable.ic_power,
                    tone = if (lower.contains("失败")) OceanRecordTone.ERROR else OceanRecordTone.INFO,
                )
            lower.contains("unconfirmed") || lower.contains("结果不明") || lower.contains("待核对") ->
                SummaryMeta(
                    title = "申请结果待核对",
                    summary = "请求在未确认状态中断，需核对运行实例后再解锁",
                    iconRes = R.drawable.ic_shield,
                    tone = OceanRecordTone.WARN,
                )
            lower.contains("解锁") ->
                SummaryMeta(
                    title = "已人工核对并解锁",
                    summary = "已清除待核对限制，可重新发起守候",
                    iconRes = R.drawable.ic_shield,
                    tone = OceanRecordTone.INFO,
                )
            lower.contains("守候启动") || lower.contains("启动前台守候") || lower.contains("开始第") ->
                SummaryMeta(
                    title = if (lower.contains("开始第")) "执行守候轮次" else "已开始 GPU 守候",
                    summary = cleanSummary,
                    iconRes = R.drawable.ic_clock,
                    tone = OceanRecordTone.INFO,
                )
            lower.contains("停止守候") || lower.contains("手动停止") ->
                SummaryMeta(
                    title = "已停止守候",
                    summary = "守候服务已停止，不会影响已存在的运行实例",
                    iconRes = R.drawable.ic_stop,
                    tone = OceanRecordTone.INFO,
                )
            lower.contains("容量不可用") || lower.contains("无可用容量") ->
                SummaryMeta(
                    title = "当前暂无空闲容量",
                    summary = cleanSummary,
                    iconRes = R.drawable.ic_clock,
                    tone = OceanRecordTone.WARN,
                )
            lower.contains("限流") || lower.contains("退避") ->
                SummaryMeta(
                    title = "触发请求频率限制",
                    summary = "已自动延长等待间隔后重试",
                    iconRes = R.drawable.ic_clock,
                    tone = OceanRecordTone.WARN,
                )
            lower.contains("授权") || lower.contains("登录") || lower.contains("token") ->
                SummaryMeta(
                    title = when {
                        lower.contains("失败") -> "Google 授权失败"
                        lower.contains("清除") || lower.contains("退出") -> "已退出 Google 账号"
                        lower.contains("开始") -> "正在连接 Google 授权"
                        else -> "Google 账号已更新"
                    },
                    summary = cleanSummary,
                    iconRes = R.drawable.ic_user,
                    tone = if (lower.contains("失败")) OceanRecordTone.ERROR else OceanRecordTone.SUCCESS,
                )
            lower.contains("查询成功") || lower.contains("部分查询失败") || lower.contains("查询订阅") ->
                SummaryMeta(
                    title = if (lower.contains("失败")) "刷新账号信息部分失败" else "已刷新账号与算力信息",
                    summary = cleanSummary,
                    iconRes = R.drawable.ic_refresh,
                    tone = if (lower.contains("失败")) OceanRecordTone.WARN else OceanRecordTone.INFO,
                )
            lower.contains("配置已保存") || lower.contains("客户端已保存") ->
                SummaryMeta(
                    title = "已保存设置",
                    summary = "配置已加密保存至本机安全存储",
                    iconRes = R.drawable.ic_sliders,
                    tone = OceanRecordTone.SUCCESS,
                )
            lower.contains("ntfy") ->
                SummaryMeta(
                    title = if (lower.contains("成功")) "ntfy 推送正常" else "ntfy 推送提醒",
                    summary = cleanSummary,
                    iconRes = R.drawable.ic_signal,
                    tone = if (lower.contains("失败") || lower.contains("未发送")) OceanRecordTone.WARN else OceanRecordTone.INFO,
                )
            level == "error" || lower.contains("错误") || lower.contains("失败") ->
                SummaryMeta(
                    title = "运行出现异常",
                    summary = cleanSummary,
                    iconRes = R.drawable.ic_info,
                    tone = OceanRecordTone.ERROR,
                )
            level == "warn" ->
                SummaryMeta(
                    title = "状态提醒",
                    summary = cleanSummary,
                    iconRes = R.drawable.ic_info,
                    tone = OceanRecordTone.WARN,
                )
            else ->
                SummaryMeta(
                    title = "系统记录",
                    summary = cleanSummary,
                    iconRes = R.drawable.ic_info,
                    tone = OceanRecordTone.INFO,
                )
        }
    }
}
