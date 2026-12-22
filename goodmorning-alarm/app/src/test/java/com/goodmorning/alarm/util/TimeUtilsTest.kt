package com.goodmorning.alarm.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * TimeUtils 时间口径单元测试（PRD §5.1 本地时区自然日；ARCHITECTURE.md §1.5 自续期/同步时刻）。
 *
 * 所有期望值用 java.time 按系统默认时区推导，测试在任意时区环境下均可通过。
 */
class TimeUtilsTest {

    private fun at(
        year: Int, month: Int, day: Int,
        hour: Int, minute: Int, second: Int = 0, millis: Int = 0
    ): Long = ZonedDateTime.of(year, month, day, hour, minute, second, millis * 1_000_000, ZoneId.systemDefault())
        .toInstant().toEpochMilli()

    // ---- localDate（本地时区自然日 yyyy-MM-dd）----

    @Test
    fun `localDate返回本地时区yyyy-MM-dd格式`() {
        val t = at(2026, 8, 27, 12, 0)
        assertEquals("2026-08-27", TimeUtils.localDate(t))
    }

    @Test
    fun `startOfDayMillis返回当地零点`() {
        val start = TimeUtils.startOfDayMillis("2026-08-27")
        assertEquals(at(2026, 8, 27, 0, 0), start)
    }

    @Test
    fun `startOfDayMillis解析失败返回0`() {
        assertEquals(0L, TimeUtils.startOfDayMillis("not-a-date"))
        assertEquals(0L, TimeUtils.startOfDayMillis(""))
    }

    @Test
    fun `localDate零点与2359属于同一天`() {
        val start = at(2026, 1, 5, 0, 0, 0, 0)
        val end = at(2026, 1, 5, 23, 59, 59, 999)
        assertEquals(TimeUtils.localDate(start), TimeUtils.localDate(end))
    }

    @Test
    fun `localDate对不同时间戳与java_time结果一致`() {
        // 避免测试对 UTC 的隐性依赖：与 LocalDate 按系统时区换算结果对比
        val samples = listOf(0L, 1_756_000_000_000L, 951_782_400_000L, 4_102_444_800_000L)
        for (t in samples) {
            val expected = java.time.LocalDate.ofInstant(Instant.ofEpochMilli(t), ZoneId.systemDefault()).toString()
            assertEquals("timestamp=$t", expected, TimeUtils.localDate(t))
        }
    }

    // ---- nextDailyAt（每日闹钟自续期核心：严格未来的最近一次）----

    @Test
    fun `时刻未到返回今天`() {
        val now = at(2026, 8, 27, 9, 0)
        assertEquals(at(2026, 8, 27, 10, 0), TimeUtils.nextDailyAt(10, 0, now))
    }

    @Test
    fun `差一毫秒未到仍返回今天`() {
        val now = at(2026, 8, 27, 9, 59, 59, 999)
        assertEquals(at(2026, 8, 27, 10, 0), TimeUtils.nextDailyAt(10, 0, now))
    }

    @Test
    fun `恰好到点视为已过返回明天`() {
        // 严格未来：等于当前时刻也要推到明天，防止响铃瞬间重注册导致当天二次响铃
        val now = at(2026, 8, 27, 10, 0)
        assertEquals(at(2026, 8, 28, 10, 0), TimeUtils.nextDailyAt(10, 0, now))
    }

    @Test
    fun `已过一毫秒返回明天`() {
        val now = at(2026, 8, 27, 10, 0, 0, 1)
        assertEquals(at(2026, 8, 28, 10, 0), TimeUtils.nextDailyAt(10, 0, now))
    }

    @Test
    fun `晚间时刻注册次日早间闹钟`() {
        val now = at(2026, 8, 27, 23, 30)
        assertEquals(at(2026, 8, 28, 7, 0), TimeUtils.nextDailyAt(7, 0, now))
    }

    @Test
    fun `跨年边界正确滚入下一年`() {
        val now = at(2026, 12, 31, 23, 59, 59, 999)
        assertEquals(at(2027, 1, 1, 0, 0), TimeUtils.nextDailyAt(0, 0, now))
    }

    // ---- nextSyncAt（00:10 / 03:00 两档中较近的未来时刻）----

    @Test
    fun `零点整取当天0010`() {
        assertEquals(
            at(2026, 8, 27, 0, 10),
            TimeUtils.nextSyncAt(at(2026, 8, 27, 0, 0))
        )
    }

    @Test
    fun `恰在0010整点取当天0300`() {
        assertEquals(
            at(2026, 8, 27, 3, 0),
            TimeUtils.nextSyncAt(at(2026, 8, 27, 0, 10))
        )
    }

    @Test
    fun `凌晨两点五十九取当天0300`() {
        assertEquals(
            at(2026, 8, 27, 3, 0),
            TimeUtils.nextSyncAt(at(2026, 8, 27, 2, 59))
        )
    }

    @Test
    fun `恰在0300整点取次日0010`() {
        assertEquals(
            at(2026, 8, 28, 0, 10),
            TimeUtils.nextSyncAt(at(2026, 8, 27, 3, 0))
        )
    }

    @Test
    fun `上午九点取次日0010`() {
        assertEquals(
            at(2026, 8, 28, 0, 10),
            TimeUtils.nextSyncAt(at(2026, 8, 27, 9, 0))
        )
    }

    @Test
    fun `深夜二十三点取次日0010`() {
        assertEquals(
            at(2026, 8, 28, 0, 10),
            TimeUtils.nextSyncAt(at(2026, 8, 27, 23, 0))
        )
    }

    @Test
    fun `跨年边界取次年0010`() {
        assertEquals(
            at(2027, 1, 1, 0, 10),
            TimeUtils.nextSyncAt(at(2026, 12, 31, 23, 59))
        )
    }

    // ---- contentDate / contentDateLabel（内容日期：23 点档 = 次日、凌晨档 = 当天）----

    @Test
    fun `前夜2316发布的内容日期是次日`() {
        assertEquals("2026-08-27", TimeUtils.contentDate(at(2026, 8, 26, 23, 16)))
    }

    @Test
    fun `凌晨0127发布的内容日期是当天`() {
        assertEquals("2026-08-27", TimeUtils.contentDate(at(2026, 8, 27, 1, 27)))
    }

    @Test
    fun `零点整与0459发布的内容日期是当天`() {
        assertEquals("2026-08-27", TimeUtils.contentDate(at(2026, 8, 27, 0, 0)))
        assertEquals("2026-08-27", TimeUtils.contentDate(at(2026, 8, 27, 4, 59)))
    }

    @Test
    fun `0500及之后发布的内容日期是次日`() {
        assertEquals("2026-08-28", TimeUtils.contentDate(at(2026, 8, 27, 5, 0)))
        assertEquals("2026-08-28", TimeUtils.contentDate(at(2026, 8, 27, 12, 0)))
        assertEquals("2026-08-28", TimeUtils.contentDate(at(2026, 8, 27, 22, 59)))
    }

    @Test
    fun `发布时间未知返回空串`() {
        assertEquals("", TimeUtils.contentDate(0L))
        assertEquals("", TimeUtils.contentDate(-1L))
        assertEquals("", TimeUtils.contentDateLabel(0L))
    }

    @Test
    fun `内容日期展示为M月d日`() {
        // 实际样本：12-21 23:28 发布的那一期语音说「今天是 12月22日」
        assertEquals("12月22日", TimeUtils.contentDateLabel(at(2026, 12, 21, 23, 28)))
        assertEquals("8月27日", TimeUtils.contentDateLabel(at(2026, 8, 27, 1, 27)))
    }

    @Test
    fun `内容日期跨月跨年正确进位`() {
        assertEquals("2026-09-01", TimeUtils.contentDate(at(2026, 8, 31, 23, 30)))
        assertEquals("2027-01-01", TimeUtils.contentDate(at(2026, 12, 31, 23, 30)))
        assertEquals("1月1日", TimeUtils.contentDateLabel(at(2026, 12, 31, 23, 30)))
        assertEquals("2026-03-01", TimeUtils.contentDate(at(2026, 2, 28, 23, 30)))
    }

    // ---- nextSyncFire / syncFireAt（两档各带 ±5 分钟确定性抖动）----

    @Test
    fun `两档同步时刻抖动都在正负5分钟内`() {
        val day = "2026-08-27"
        val dayStart = TimeUtils.startOfDayMillis(day)
        val dawn = TimeUtils.syncFireAt(day, Constants.SYNC_SLOT_DAWN)
        val check = TimeUtils.syncFireAt(day, Constants.SYNC_SLOT_CHECK)
        assertTrue(
            "00:10 档应在 00:05~00:15，实际 $dawn",
            dawn in (dayStart + 5 * 60_000L)..(dayStart + 15 * 60_000L)
        )
        assertTrue(
            "03:00 档应在 02:55~03:05，实际 $check",
            check in (dayStart + (2 * 60 + 55) * 60_000L)..(dayStart + (3 * 60 + 5) * 60_000L)
        )
    }

    @Test
    fun `同一日期同一档抖动确定性不变_重复调度不漂移`() {
        val day = "2026-12-22"
        assertEquals(
            TimeUtils.syncFireAt(day, Constants.SYNC_SLOT_DAWN),
            TimeUtils.syncFireAt(day, Constants.SYNC_SLOT_DAWN)
        )
        val now = at(2026, 12, 22, 23, 0)
        val f1 = TimeUtils.nextSyncFire(now)
        val f2 = TimeUtils.nextSyncFire(now + 60_000L)
        assertEquals("同一档触发前多次调度结果应一致", f1, f2)
    }

    @Test
    fun `nextSyncFire严格取下一档并正确跨日`() {
        val f1 = TimeUtils.nextSyncFire(at(2026, 8, 27, 23, 0))
        assertEquals(Constants.SYNC_SLOT_DAWN, f1.slot)
        assertTrue(f1.triggerAt > at(2026, 8, 27, 23, 0))
        assertTrue(f1.triggerAt <= at(2026, 8, 28, 0, 15))

        // 到点即续期：刚触发的这一档（即使只是等于 now）不再重排，直接轮到 03:00 档
        val f2 = TimeUtils.nextSyncFire(f1.triggerAt)
        assertEquals(Constants.SYNC_SLOT_CHECK, f2.slot)
        assertTrue(f2.triggerAt > f1.triggerAt)
        assertEquals(
            TimeUtils.localDate(f1.triggerAt),
            TimeUtils.localDate(f2.triggerAt)
        )

        // 03:00 档之后跳到次日 00:10 档
        val f3 = TimeUtils.nextSyncFire(f2.triggerAt)
        assertEquals(Constants.SYNC_SLOT_DAWN, f3.slot)
        assertTrue(f3.triggerAt > f2.triggerAt)
        assertEquals("2026-08-29", TimeUtils.localDate(f3.triggerAt))
    }

    @Test
    fun `不同日期的抖动偏移有变化避免固定整点`() {
        val offsets = (1..14).map { d ->
            val day = "2026-12-${d.toString().padStart(2, '0')}"
            TimeUtils.syncFireAt(day, Constants.SYNC_SLOT_DAWN) -
                (TimeUtils.startOfDayMillis(day) + 10 * 60_000L)
        }.toSet()
        assertTrue(offsets.all { it in -5 * 60_000L..5 * 60_000L })
        assertTrue("抖动不应为 0（每天都不落在整点基准）", offsets.none { it == 0L })
        assertTrue("不同日期应出现不同抖动偏移，实际 $offsets", offsets.size > 1)
    }

    // ---- 倒计时格式化 ----

    @Test
    fun `formatCountdown零与负数返回000000`() {
        assertEquals("00:00:00", TimeUtils.formatCountdown(0L))
        assertEquals("00:00:00", TimeUtils.formatCountdown(-123L))
    }

    @Test
    fun `formatCountdown不满一天只显示时分秒`() {
        assertEquals("00:01:01", TimeUtils.formatCountdown(61_000L))
        assertEquals("01:01:01", TimeUtils.formatCountdown(3_661_000L))
    }

    @Test
    fun `formatCountdown超过一天带天数前缀`() {
        // 1天 + 1小时1分1秒
        assertEquals("1天 01:01:01", TimeUtils.formatCountdown(90_061_000L))
    }

    @Test
    fun `formatCountdownHm分钟级格式化`() {
        assertEquals("00:00", TimeUtils.formatCountdownHm(0L))
        assertEquals("00:00", TimeUtils.formatCountdownHm(59_000L))
        assertEquals("00:01", TimeUtils.formatCountdownHm(60_000L))
        assertEquals("01:00", TimeUtils.formatCountdownHm(3_600_000L))
        assertEquals("01:30", TimeUtils.formatCountdownHm(5_400_000L))
    }

    // ---- syncDisplayValue（成功=最新内容文件名；失败=失败时间）----

    @Test
    fun `同步成功展示最新内容文件名_失败展示失败时间`() {
        val now = at(2026, 12, 23, 3, 0)
        assertEquals("12月22日.mp4", TimeUtils.syncDisplayValue(true, "12月22日.mp4", now))
        // 成功但无缓存：退回当前时间
        assertEquals("12-23 03:00", TimeUtils.syncDisplayValue(true, "", now))
        assertEquals("12-23 03:00", TimeUtils.syncDisplayValue(true, null, now))
        // 失败：即使有旧内容文件名也不显示，避免「失败 12月21日.mp4」误导
        assertEquals("12-23 03:00", TimeUtils.syncDisplayValue(false, "12月21日.mp4", now))
    }

    @Test
    fun `提前投递加60秒缓冲后跳过当前档_避免双跑`() {
        val f1 = TimeUtils.nextSyncFire(at(2026, 8, 27, 23, 0))
        assertEquals(Constants.SYNC_SLOT_DAWN, f1.slot)

        // 模拟系统提前 5s 投递：以 now 为基准会再次选中刚触发的同一档（双跑根源）
        val earlyNow = f1.triggerAt - 5_000L
        val withoutBuffer = TimeUtils.nextSyncFire(earlyNow)
        assertEquals(Constants.SYNC_SLOT_DAWN, withoutBuffer.slot)
        assertEquals(f1.triggerAt, withoutBuffer.triggerAt)

        // 接收器用 now + 60s 作基准 → 跳过当前档，直接排下一档（03:00）
        val withBuffer = TimeUtils.nextSyncFire(earlyNow + 60_000L)
        assertEquals(Constants.SYNC_SLOT_CHECK, withBuffer.slot)
        assertTrue(withBuffer.triggerAt > f1.triggerAt)
    }
}
