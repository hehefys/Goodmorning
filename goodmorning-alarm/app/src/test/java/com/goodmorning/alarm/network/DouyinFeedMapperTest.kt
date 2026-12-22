package com.goodmorning.alarm.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * DouyinFeedMapper 单元测试：映射规则需与 dyproxy.cjs 的 mapFeedCheck / mapFeed 等价。
 */
class DouyinFeedMapperTest {

    private val secUid =
        "MS4wLjABAAAAkme-Sn9GBLHkPFE6TSfhhmHbEfphTt7ZNL9BD14NWAneay8H7OxJQ05-CP9VgmSJ"

    private fun item(
        id: String = "7720967819371009128",
        desc: String = "命里有时终须有",
        createTime: Long? = 1797770357L,
        author: String = secUid,
        urls: List<String> = listOf(
            "https://www.douyin.com/aweme/v1/play/?video_id=x",
            "https://v3-web.douyinvod.com/abc/video.mp4?sign=1"
        )
    ): String {
        val ct = if (createTime != null) "\"create_time\":$createTime," else ""
        val urlJson = urls.joinToString(",") { "\"$it\"" }
        return "{\"aweme_id\":\"$id\",\"desc\":\"$desc\",$ct" +
            "\"author\":{\"sec_uid\":\"$author\",\"nickname\":\"每日早安\"}," +
            "\"video\":{\"play_addr\":{\"url_list\":[$urlJson]}}}"
    }

    private fun feed(status: Int = 0, vararg items: String): String =
        "{\"status_code\":$status,\"aweme_list\":[${items.joinToString(",")}]}"

    @Test
    fun mapsAwemeListToVideoItems() {
        val raw = feed(
            0,
            item(),
            item(id = "7720658977164379983", desc = "", createTime = null)
        )
        val items = DouyinFeedMapper.toVideoItems(raw, secUid)
        assertEquals(2, items.size)

        val first = items[0]
        assertEquals("7720967819371009128", first.id)
        assertEquals("命里有时终须有", first.title)
        assertEquals(1797770357L * 1000, first.publishTimeMillis)
        assertEquals("https://www.douyin.com/video/7720967819371009128", first.pageUrl)
        // 跳过 /play 链接，优先非 /play 的直链
        assertEquals("https://v3-web.douyinvod.com/abc/video.mp4?sign=1", first.videoUrl)

        val second = items[1]
        assertEquals("早安 7720658977164379983", second.title)
        assertEquals(0L, second.publishTimeMillis)
    }

    @Test
    fun fallsBackToLastUrlWhenAllArePlayUrls() {
        val raw = feed(
            0,
            item(
                urls = listOf(
                    "https://www.douyin.com/aweme/v1/play/?a=1",
                    "https://www.douyin.com/aweme/v1/play/?a=2"
                )
            )
        )
        val items = DouyinFeedMapper.toVideoItems(raw, secUid)
        assertEquals("https://www.douyin.com/aweme/v1/play/?a=2", items[0].videoUrl)
    }

    @Test
    fun rejectsAccountMismatch() {
        val raw = feed(0, item(author = "MS4wLjABAAAAsomeoneelse"))
        try {
            DouyinFeedMapper.toVideoItems(raw, secUid)
            fail("expected FeedException")
        } catch (e: DouyinFeedMapper.FeedException) {
            assertTrue(e.message!!.contains("其他账号"))
        }
    }

    // ---- 响应过滤（WebView JS 桥跳过前置空/无效响应，避免提前消费 pending） ----

    @Test
    fun usableFeedResponse只有合法且非空的响应才为真() {
        assertTrue(DouyinFeedMapper.isUsableFeedResponse(feed(0, item())))
        // status_code 缺失也接受（只要 aweme_list 非空）
        assertTrue(DouyinFeedMapper.isUsableFeedResponse("{\"aweme_list\":[${item()}]}"))
        // 空列表 / status_code 非 0 / 缺字段 / 空对象 / 非 JSON / 空串 均忽略
        assertFalse(DouyinFeedMapper.isUsableFeedResponse("{\"status_code\":0,\"aweme_list\":[]}"))
        assertFalse(DouyinFeedMapper.isUsableFeedResponse(feed(8, item())))
        assertFalse(DouyinFeedMapper.isUsableFeedResponse("{\"status_code\":0}"))
        assertFalse(DouyinFeedMapper.isUsableFeedResponse("{}"))
        assertFalse(DouyinFeedMapper.isUsableFeedResponse("not json"))
        assertFalse(DouyinFeedMapper.isUsableFeedResponse(""))
    }

    @Test
    fun peekStatusCode给出状态码或占位() {
        assertEquals("0", DouyinFeedMapper.peekStatusCode("{\"status_code\":0,\"aweme_list\":[]}"))
        assertEquals("8", DouyinFeedMapper.peekStatusCode("{\"status_code\":8}"))
        assertEquals("null", DouyinFeedMapper.peekStatusCode("{\"aweme_list\":[]}"))
        assertEquals("unparsable", DouyinFeedMapper.peekStatusCode("oops"))
    }

    @Test
    fun rejectsNonZeroStatus() {
        try {
            DouyinFeedMapper.toVideoItems(feed(8), secUid)
            fail("expected FeedException")
        } catch (e: DouyinFeedMapper.FeedException) {
            assertTrue(e.message!!.contains("status_code=8"))
        }
    }

    @Test
    fun rejectsEmptyListOrInvalidJson() {
        try {
            DouyinFeedMapper.toVideoItems("{\"status_code\":0,\"aweme_list\":[]}", secUid)
            fail("expected FeedException")
        } catch (e: DouyinFeedMapper.FeedException) {
            assertTrue(e.message!!.contains("aweme_list 为空"))
        }
        try {
            DouyinFeedMapper.toVideoItems("not json", secUid)
            fail("expected FeedException")
        } catch (e: DouyinFeedMapper.FeedException) {
            assertTrue(e.message!!.contains("JSON"))
        }
    }
}
