package com.goodmorning.alarm.util

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 时间工具：日期口径一律取设备本地时区自然日 yyyy-MM-dd（PRD §5.1，绝不用 UTC）。
 */
object TimeUtils {

    private val dateOnlyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    private val hourMinuteFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateTimeFormat = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    private val monthDayFormat = SimpleDateFormat("M月d日", Locale.getDefault())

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
     */
    fun nextSyncAt(now: Long = System.currentTimeMillis()): Long {
        val dawn = nextDailyAt(Constants.SYNC_HOUR_DAWN, Constants.SYNC_MINUTE_DAWN, now)
        val check = nextDailyAt(Constants.SYNC_HOUR_CHECK, Constants.SYNC_MINUTE_CHECK, now)
        return minOf(dawn, check)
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
