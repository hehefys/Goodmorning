package com.goodmorning.alarm.util

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 时间工具：日期口径一律取设备本地时区自然日 yyyy-MM-dd（PRD §5.1，绝不用 UTC）。
 */
object TimeUtils {

    private val dateOnlyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val hourMinuteFormat = SimpleDateFormat("HH:mm", Locale.US)
    private val dateTimeFormat = SimpleDateFormat("MM-dd HH:mm", Locale.US)
    private val monthDayFormat = SimpleDateFormat("M月d日", Locale.US)

    /** 本地时区自然日 yyyy-MM-dd */
    fun localDate(millis: Long = System.currentTimeMillis()): String =
        synchronized(dateOnlyFormat) { dateOnlyFormat.format(Date(millis)) }

    /**
     * 本地时区自然日 date（yyyy-MM-dd）00:00 的 epoch 毫秒。
     * 供选片规则计算「前一晚傍晚」边界（博主固定在前夜发布次日早安视频）。
     * 解析失败返回 0（调用方须把 0 视为「无法判定」而跳过相关规则）。
     */
    fun startOfDayMillis(date: String): Long = synchronized(dateOnlyFormat) {
        runCatching { dateOnlyFormat.parse(date)?.time }.getOrNull() ?: 0L
    }

    /** HH:mm */
    fun formatHm(millis: Long = System.currentTimeMillis()): String =
        synchronized(hourMinuteFormat) { hourMinuteFormat.format(Date(millis)) }

    /** MM-dd HH:mm（用于同步状态等简短展示） */
    fun formatShort(millis: Long = System.currentTimeMillis()): String =
        synchronized(dateTimeFormat) { dateTimeFormat.format(Date(millis)) }

    /**
     * 同步状态展示值（绿色/红色徽章后面的文字）：
     * - 成功：最新可播内容文件名（如 `12月22日.mp4`）；无缓存时退回当前时间；
     * - 失败：失败发生的时间（如 `12-23 03:00`），避免显示旧文件名造成「失败 12月21日.mp4」的误导。
     */
    fun syncDisplayValue(
        ok: Boolean,
        newestContentLabel: String?,
        now: Long = System.currentTimeMillis()
    ): String = if (ok) {
        newestContentLabel?.takeIf { it.isNotEmpty() } ?: formatShort(now)
    } else {
        formatShort(now)
    }

    /**
     * 计算每日闹钟的下一次触发时刻（严格未来的最近一次）。
     * 若今天的 hour:minute 已过（含当前时刻），则返回明天同一时刻。
     */
    fun nextDailyAt(hour: Int, minute: Int, now: Long = System.currentTimeMillis()): Long {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (calendar.timeInMillis <= now) {
            calendar.add(Calendar.DAY_OF_YEAR, 1)
        }
        return calendar.timeInMillis
    }

    /**
     * 内容日期（yyyy-MM-dd）：视频开头语音所说「今天是 X 月 X 日」对应的自然日。
     *
     * 由发布时间推导（用户 2026-12-22 确认）：
     * - 本地发布时间 00:00–04:59（凌晨档）→ 内容日期 = 发布当天；
     * - 其它时间（博主实测 23:00–23:28 发次日早安）→ 内容日期 = 发布日 + 1 天。
     * 发布时间未知（<=0）返回 ""（无法判定，不参与当天命中）。
     */
    fun contentDate(publishTimeMillis: Long): String {
        val cal = contentDateCalendar(publishTimeMillis) ?: return ""
        return localDate(cal.timeInMillis)
    }

    /**
     * 内容日期的展示/文件名形式，如「12月22日」。
     * 下载文件名用它（`12月22日.mp4`），同步成功状态也显示它。
     * 发布时间未知返回 ""。
     */
    fun contentDateLabel(publishTimeMillis: Long): String {
        val cal = contentDateCalendar(publishTimeMillis) ?: return ""
        return synchronized(monthDayFormat) { monthDayFormat.format(Date(cal.timeInMillis)) }
    }

    /** 按内容日期规则对发布时间做「+1 天（非凌晨档）」偏移后的 Calendar；未知返回 null */
    private fun contentDateCalendar(publishTimeMillis: Long): Calendar? {
        if (publishTimeMillis <= 0L) return null
        val cal = Calendar.getInstance().apply { timeInMillis = publishTimeMillis }
        if (cal.get(Calendar.HOUR_OF_DAY) >= Constants.CONTENT_DATE_CUTOFF_HOUR) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal
    }

    /**
     * 计算下一个同步时刻：00:10（直接抓）、03:00（比对再抓）两档中较近者（严格未来）。
     * 无抖动基准时刻（实际调度请用 [nextSyncFire]）。
     */
    fun nextSyncAt(now: Long = System.currentTimeMillis()): Long {
        val dawn = nextDailyAt(Constants.SYNC_HOUR_DAWN, Constants.SYNC_MINUTE_DAWN, now)
        val check = nextDailyAt(Constants.SYNC_HOUR_CHECK, Constants.SYNC_MINUTE_CHECK, now)
        return minOf(dawn, check)
    }

    /** 下一次定时同步的「实际触发时刻 + 档位」（已叠加确定性抖动） */
    data class SyncFire(val triggerAt: Long, val slot: Int)

    /**
     * 某一天某一档的同步时刻（本地时区），含 ±[Constants.SYNC_JITTER_MINUTES] 分钟确定性抖动。
     * 偏移由「日期 + 档位」哈希取模得到：同一天同一档重复调用结果一致（重复调度不会漂移或重掷），
     * 不同日期偏移不同（避免每天固定同一秒请求）。日期无法解析返回 0。
     */
    fun syncFireAt(date: String, slot: Int): Long {
        val dayStart = startOfDayMillis(date)
        if (dayStart <= 0L) return 0L
        val baseMinute = if (slot == Constants.SYNC_SLOT_DAWN) {
            Constants.SYNC_HOUR_DAWN * 60 + Constants.SYNC_MINUTE_DAWN
        } else {
            Constants.SYNC_HOUR_CHECK * 60 + Constants.SYNC_MINUTE_CHECK
        }
        // 取值 −5..−1、+1..+5（排除 0）：每天都不会正好落在整点基准 00:10 / 03:00 上
        val span = 2 * Constants.SYNC_JITTER_MINUTES
        val hash = "$date#$slot".hashCode()
        val idx = ((hash % span) + span) % span
        val jitterMin = if (idx < Constants.SYNC_JITTER_MINUTES) {
            idx - Constants.SYNC_JITTER_MINUTES
        } else {
            idx - Constants.SYNC_JITTER_MINUTES + 1
        }
        return dayStart + (baseMinute + jitterMin) * 60_000L
    }

    /**
     * 计算下一次定时同步（00:10 / 03:00 两档，各自叠加 ±5 分钟抖动）：
     * 取今天与明天共四个候选时刻中严格晚于 now 的最近一个。
     */
    fun nextSyncFire(now: Long = System.currentTimeMillis()): SyncFire {
        val today = localDate(now)
        val tomorrowCal = Calendar.getInstance().apply {
            timeInMillis = startOfDayMillis(today)
            add(Calendar.DAY_OF_YEAR, 1)
        }
        val tomorrow = localDate(tomorrowCal.timeInMillis)
        var best: SyncFire? = null
        for (date in listOf(today, tomorrow)) {
            for (slot in intArrayOf(Constants.SYNC_SLOT_DAWN, Constants.SYNC_SLOT_CHECK)) {
                val at = syncFireAt(date, slot)
                if (at > now && (best == null || at < best.triggerAt)) {
                    best = SyncFire(at, slot)
                }
            }
        }
        // 理论上去重后必有未来候选（明天 00:05 之后恒大于 now），这里只作兜底
        return best ?: SyncFire(
            tomorrowCal.timeInMillis + Constants.SYNC_MINUTE_DAWN * 60_000L,
            Constants.SYNC_SLOT_DAWN
        )
    }

    /**
     * 倒计时格式化：超过一天显示“N天 HH:mm:ss”，否则“HH:mm:ss”。
     */
    fun formatCountdown(remainMillis: Long): String {
        if (remainMillis <= 0) return "00:00:00"
        val totalSeconds = remainMillis / 1000
        val days = totalSeconds / 86400
        val hours = (totalSeconds % 86400) / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        val hms = String.format(Locale.getDefault(), "%02d:%02d:%02d", hours, minutes, seconds)
        return if (days > 0) "${days}天 $hms" else hms
    }

    /**
     * 把剩余毫秒格式化为 HH:mm（用于“稍后提醒中，HH:mm 再次响铃”）。
     */
    fun formatCountdownHm(remainMillis: Long): String {
        if (remainMillis <= 0) return "00:00"
        val totalMinutes = remainMillis / 60000
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return String.format(Locale.getDefault(), "%02d:%02d", hours, minutes)
    }
}
