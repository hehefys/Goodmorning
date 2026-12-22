package com.goodmorning.alarm.data.repo

import com.goodmorning.alarm.data.db.VideoEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * TodayContentEvaluator 单测：主页「今日内容是否就绪」状态。
 * 覆盖：就绪命中内容日期、缓存只有旧一期未就绪、空缓存、localPath 不存在的脏数据不计入。
 */
class TodayContentEvaluatorTest {

    private val today = "2026-12-22"

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int): Long =
        ZonedDateTime.of(y, m, d, h, min, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun tempVideo(id: String): File = File.createTempFile("gm-test-$id", ".mp4").apply {
        writeBytes(byteArrayOf(1, 2, 3))
        deleteOnExit()
    }

    private fun entity(id: String, publishAt: Long, path: String?): VideoEntity = VideoEntity(
        id = id,
        title = "标题$id",
        publishTimeMillis = publishAt,
        publishDate = "",
        pageUrl = "https://www.douyin.com/video/$id",
        videoUrl = null,
        localPath = path,
        fileSize = 3,
        downloadedAt = 0L
    )

    @Test
    fun `有今天内容且文件存在_状态就绪并显示今日文件名`() {
        val todayFile = tempVideo("today")
        val oldFile = tempVideo("old")
        val videos = listOf(
            entity("old", at(2026, 12, 20, 23, 10), oldFile.absolutePath),
            entity("today", at(2026, 12, 21, 23, 28), todayFile.absolutePath)
        )
        val state = TodayContentEvaluator.of(videos, today)
        assertTrue(state.ready)
        assertEquals("12月22日.mp4", state.todayLabel)
        assertEquals("12月22日.mp4", state.latestLabel)
        assertEquals(2, state.playableCount)
    }

    @Test
    fun `只有昨天那一期_未就绪并给出缓存文件名`() {
        val oldFile = tempVideo("yesterday")
        val videos = listOf(entity("yesterday", at(2026, 12, 20, 23, 10), oldFile.absolutePath))
        val state = TodayContentEvaluator.of(videos, today)
        assertFalse(state.ready)
        assertEquals("", state.todayLabel)
        assertEquals("12月21日.mp4", state.latestLabel)
        assertEquals(1, state.playableCount)
    }

    @Test
    fun `空缓存与文件缺失的脏数据都视为未就绪`() {
        val empty = TodayContentEvaluator.of(emptyList(), today)
        assertFalse(empty.ready)
        assertEquals("", empty.latestLabel)
        assertEquals(0, empty.playableCount)

        val gone = File(System.getProperty("java.io.tmpdir"), "gm-not-exist-${System.nanoTime()}.mp4")
        val dirty = TodayContentEvaluator.of(
            listOf(entity("dirty", at(2026, 12, 21, 23, 28), gone.absolutePath)),
            today
        )
        assertFalse(dirty.ready)
        assertEquals(0, dirty.playableCount)
        assertEquals("", dirty.latestLabel)
    }
}
