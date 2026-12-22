package com.goodmorning.alarm.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Constants 契约测试：固化 PRD / ARCHITECTURE.md 中约定的关键参数，
 * 防止后续改动无意偏离产品口径（贪睡 1~30 默认 10、渐强 30%→100% 时长 5~60s 默认 20s、
 * 同步时刻 00:10/03:00（±5 分钟抖动）、缓存保留 1 条、RSSHub 路由模板）。
 */
class ConstantsTest {

    @Test
    fun `RSSHub路由模板拼接结果符合设计`() {
        val url = Constants.RSSHUB_ROUTE_TEMPLATE.format(
            Constants.DEFAULT_RSSHUB_BASE, Constants.SEC_UID
        )
        assertEquals(
            "https://rsshub.app/douyin/user/${Constants.SEC_UID}?embed=1&format=json",
            url
        )
        // 自建实例：Base URL 带尾斜杠由 SettingsRepository 归一化，模板本身只做拼接
        val custom = Constants.RSSHUB_ROUTE_TEMPLATE.format("http://192.168.1.10:1200", Constants.SEC_UID)
        assertTrue(custom.startsWith("http://192.168.1.10:1200/douyin/user/"))
        assertTrue(custom.endsWith("?embed=1&format=json"))
    }

    @Test
    fun `同步时刻为0010与0300两档`() {
        assertEquals(0, Constants.SYNC_HOUR_DAWN)
        assertEquals(10, Constants.SYNC_MINUTE_DAWN)
        assertEquals(3, Constants.SYNC_HOUR_CHECK)
        assertEquals(0, Constants.SYNC_MINUTE_CHECK)
    }

    @Test
    fun `内容日期分界为凌晨5点且空音频为30秒`() {
        assertEquals(5, Constants.CONTENT_DATE_CUTOFF_HOUR)
        assertEquals(30, Constants.EMPTY_AUDIO_DURATION_S)
    }

    @Test
    fun `同步时刻抖动为正负5分钟`() {
        assertEquals(5, Constants.SYNC_JITTER_MINUTES)
    }

    @Test
    fun `贪睡默认值必须在可调范围内`() {
        assertEquals(10, Constants.SNOOZE_DEFAULT)
        assertTrue(Constants.SNOOZE_DEFAULT in Constants.SNOOZE_MIN..Constants.SNOOZE_MAX)
        assertTrue(Constants.SNOOZE_MIN < Constants.SNOOZE_MAX)
    }

    @Test
    fun `音量渐强参数符合PRD_30percent起且时长默认在范围内`() {
        assertEquals(0.3f, Constants.FADE_START, 0.0001f)
        assertEquals(500L, Constants.FADE_STEP_MS)
        assertEquals(20, Constants.FADE_DEFAULT_SECONDS)
        assertTrue(Constants.FADE_DEFAULT_SECONDS in Constants.FADE_MIN_SECONDS..Constants.FADE_MAX_SECONDS)
    }

    @Test
    fun `副音频裁剪哨兵为0且最小间隔不小于5秒`() {
        assertEquals(0L, Constants.AMBIENT_CLIP_UNSET)
        assertTrue(Constants.AMBIENT_CLIP_MIN_GAP_S >= 5)
        // 衬托时长最小值为 0（0 = 不衬托，直接起播主音频）
        assertEquals(0, Constants.AMBIENT_LEAD_MIN)
        assertTrue(Constants.AMBIENT_LEAD_MIN < Constants.AMBIENT_LEAD_MAX)
        assertTrue(
            Constants.AMBIENT_LEAD_DEFAULT in Constants.AMBIENT_LEAD_MIN..Constants.AMBIENT_LEAD_MAX
        )
    }

    @Test
    fun `缓存保留条数为1_每次只同步最新一条`() {
        assertEquals(1, Constants.CACHE_KEEP_COUNT)
    }

    @Test
    fun `每日与贪睡闹钟PendingIntent请求码不冲突`() {
        assertTrue(Constants.REQUEST_CODE_DAILY != Constants.REQUEST_CODE_SNOOZE)
    }
}
