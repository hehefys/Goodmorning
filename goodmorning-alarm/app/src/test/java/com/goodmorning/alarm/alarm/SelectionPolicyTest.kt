package com.goodmorning.alarm.alarm

import com.goodmorning.alarm.data.db.VideoEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * SelectionPolicy 选片规则单元测试（2026-12-22 起按「内容日期」）。
 *
 * 内容日期由发布时间推导：凌晨 00:00–04:59 发布算当天，其它时间算次日
 * （实测博主 23:00–23:28 发次日早安、凌晨 01:27 发当天早安）。
 * 覆盖：当天命中（前夜发布 / 凌晨发布）、多条取最新、无当天内容 → EMPTY、
 * localPath 过滤、时间未知（0）、乱序输入、跨月跨年边界。
 */
class SelectionPolicyTest {

    private val policy = SelectionPolicy()
    private val today = "2026-08-27"

    private fun at(
        year: Int, month: Int, day: Int,
        hour: Int, minute: Int
    ): Long = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, ZoneId.systemDefault())
        .toInstant().toEpochMilli()

    private fun video(
        id: String,
        publishTimeMillis: Long,
        localPath: String? = "/data/user/0/videos/$id.mp4"
    ): VideoEntity = VideoEntity(
        id = id,
        title = "标题$id",
        publishTimeMillis = publishTimeMillis,
        publishDate = "",
        pageUrl = "https://www.douyin.com/video/$id",
        videoUrl = null,
        localPath = localPath,
        fileSize = 1024L,
        downloadedAt = 0L
    )

    // ---- 规则②：没有当天内容 → EMPTY（空音频占位 + 仅副音频）----

    @Test
    fun `空候选集返回EMPTY`() {
        val result = policy.select(emptyList(), today)
        assertNull(result.video)
        assertEquals(SelectionPolicy.Source.EMPTY, result.source)
        assertFalse(result.isToday)
    }

    @Test
    fun `全部 localPath 为 null 返回EMPTY`() {
        val videos = listOf(
            video("a", at(2026, 8, 27, 1, 0), localPath = null),
            video("b", at(2026, 8, 26, 23, 16), localPath = null)
        )
        val result = policy.select(videos, today)
        assertNull(result.video)
        assertEquals(SelectionPolicy.Source.EMPTY, result.source)
    }

    @Test
    fun `localPath 为空白字符串视为不可播放返回EMPTY`() {
        val videos = listOf(video("a", at(2026, 8, 26, 23, 16), localPath = "   "))
        val result = policy.select(videos, today)
        assertNull(result.video)
        assertEquals(SelectionPolicy.Source.EMPTY, result.source)
    }

    // ---- 规则①：内容日期 == 今天 → TODAY ----

    @Test
    fun `前一晚2316发布的内容日期是今天_命中TODAY`() {
        // 真实节奏：8/26 23:16 发布 → 语音说「今天是 8月27日」→ 8/27 早上响铃命中
        val videos = listOf(video("night_post", at(2026, 8, 26, 23, 16)))
        val result = policy.select(videos, today)
        assertEquals("night_post", result.video?.id)
        assertEquals(SelectionPolicy.Source.TODAY, result.source)
        assertTrue(result.isToday)
    }

    @Test
    fun `凌晨0127发布的内容日期是当天_命中TODAY`() {
        // 实测样本：12-18 01:27 发布的那条，语音说「今天是 12月18日」
        val videos = listOf(video("early_morning", at(2026, 8, 27, 1, 27)))
        val result = policy.select(videos, today)
        assertEquals("early_morning", result.video?.id)
        assertEquals(SelectionPolicy.Source.TODAY, result.source)
    }

    @Test
    fun `今天多条内容日期命中时取发布时间最新一条`() {
        val videos = listOf(
            video("today_early", at(2026, 8, 27, 1, 0)),
            video("last_night", at(2026, 8, 26, 23, 30)),
            video("today_late", at(2026, 8, 27, 2, 30))
        )
        val result = policy.select(videos, today)
        assertEquals("today_late", result.video?.id)
        assertEquals(SelectionPolicy.Source.TODAY, result.source)
    }

    @Test
    fun `乱序输入仍按内容日期与发布时间选片`() {
        val videos = listOf(
            video("old", at(2026, 8, 24, 23, 0)),
            video("today", at(2026, 8, 26, 23, 20)),
            video("yesterday", at(2026, 8, 25, 23, 10))
        )
        val result = policy.select(videos, today)
        assertEquals("today", result.video?.id)
        assertEquals(SelectionPolicy.Source.TODAY, result.source)
    }

    @Test
    fun `前晚发布与今早0点发布同时存在_取发布时间最新的今早那条`() {
        val videos = listOf(
            video("last_night", at(2026, 8, 26, 23, 28)),
            video("this_morning", at(2026, 8, 27, 0, 30))
        )
        val result = policy.select(videos, today)
        assertEquals("this_morning", result.video?.id)
        assertEquals(SelectionPolicy.Source.TODAY, result.source)
    }

    @Test
    fun `跨月前夜发布次日命中TODAY`() {
        val videos = listOf(video("month_end", at(2026, 8, 31, 23, 30)))
        val result = policy.select(videos, "2026-09-01")
        assertEquals("month_end", result.video?.id)
        assertEquals(SelectionPolicy.Source.TODAY, result.source)
    }

    // ---- 没有今天的内容 → EMPTY（不播旧一期）----

    @Test
    fun `只有昨天那一期时返回EMPTY不播旧内容`() {
        val videos = listOf(
            video("two_days_ago", at(2026, 8, 25, 23, 16)),
            video("yesterday_content", at(2026, 8, 26, 1, 0))
        )
        val result = policy.select(videos, today)
        assertNull(result.video)
        assertEquals(SelectionPolicy.Source.EMPTY, result.source)
    }

    @Test
    fun `最新一条是今天上午发布的内容日期为明天_不算今天`() {
        // 8/27 12:00 发布 → 内容日期 8/28，8/27 早上响铃不能拿它
        val videos = listOf(video("noon_today", at(2026, 8, 27, 12, 0)))
        val result = policy.select(videos, today)
        assertNull(result.video)
        assertEquals(SelectionPolicy.Source.EMPTY, result.source)
    }

    @Test
    fun `发布时间未知_0_不参与当天命中返回EMPTY`() {
        val videos = listOf(video("unknown", 0L))
        val result = policy.select(videos, today)
        assertNull(result.video)
        assertEquals(SelectionPolicy.Source.EMPTY, result.source)
    }

    @Test
    fun `今天内容未下载但旧内容可播_不拿旧内容顶替返回EMPTY`() {
        val videos = listOf(
            video("today_nofile", at(2026, 8, 26, 23, 20), localPath = null),
            video("old_playable", at(2026, 8, 24, 23, 0))
        )
        val result = policy.select(videos, today)
        assertNull(result.video)
        assertEquals(SelectionPolicy.Source.EMPTY, result.source)
    }
}
