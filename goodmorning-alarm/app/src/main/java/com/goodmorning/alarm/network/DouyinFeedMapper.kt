package com.goodmorning.alarm.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 抖音 `/aweme/v1/web/aweme/post/` 原始 JSON → [VideoItem] 列表。
 *
 * 映射规则与 dyproxy.cjs 的 mapFeedCheck / mapFeed 保持一致（两条数据源产出等价条目）：
 * - status_code 非 0 → 报错；
 * - aweme_list 为空 → 报错；
 * - 账号一致性校验：条目 author.sec_uid 必须包含请求的 sec_uid，否则拒绝（防返回他人数据）；
 * - videoUrl 取 video.play_addr.url_list 中第一个非 `/play`、非 `douyin.com/aweme` 的直链，否则取最后一条；
 * - create_time 缺失 → 0（App 选片按未知日期处理，绝不用当前时间冒充）。
 */
object DouyinFeedMapper {

    /** 响应不可用（非法 JSON / status_code 非 0 / 空列表 / 账号不一致） */
    class FeedException(message: String) : Exception(message)

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * WebView JS 桥收到响应时的轻量可用性判断（不抛异常）：
     * 仅当根为 JSON 对象、status_code 缺失或为 0、且 `aweme_list` 为非空数组时返回 true。
     * 用于跳过页面前置的空/无效响应，避免提前消费掉 pending（真正解析仍在 [toVideoItems]）。
     */
    fun isUsableFeedResponse(raw: String): Boolean {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            ?: return false
        val status = root.str("status_code")
        if (status != null && status != "0") return false
        val list = root["aweme_list"] as? JsonArray ?: return false
        return list.isNotEmpty()
    }

    /** 取响应里的 status_code（无效 JSON 返回 "unparsable"，缺省返回 "null"）—— 仅用于安全日志 */
    fun peekStatusCode(raw: String): String {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            ?: return "unparsable"
        return root.str("status_code") ?: "null"
    }

    fun toVideoItems(raw: String, expectedSecUid: String): List<VideoItem> {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            ?: throw FeedException("响应根节点不是 JSON 对象")
        val statusCode = root.str("status_code")
        if (statusCode != null && statusCode != "0") {
            throw FeedException("status_code=$statusCode（可能登录态失效/被风控）")
        }
        val list = root["aweme_list"] as? JsonArray
        if (list == null || list.isEmpty()) {
            throw FeedException("aweme_list 为空（可能登录态失效/被风控）")
        }

        val authors = list.asSequence()
            .mapNotNull { (it as? JsonObject)?.get("author") as? JsonObject }
            .mapNotNull { it.str("sec_uid") }
            .toList()
        if (authors.isNotEmpty() && authors.none { it == expectedSecUid }) {
            throw FeedException(
                "返回数据属于其他账号（${authors.first().take(16)}…），非请求的 ${expectedSecUid.take(16)}…"
            )
        }

        return list.mapNotNull { el ->
            val v = el as? JsonObject ?: return@mapNotNull null
            val id = v.str("aweme_id") ?: return@mapNotNull null
            val desc = v.str("desc")?.trim().orEmpty()
            val ts = v.str("create_time")?.toLongOrNull() ?: 0L
            VideoItem(
                id = id,
                title = desc.ifEmpty { "早安 $id" },
                publishTimeMillis = if (ts > 0) ts * 1000 else 0L,
                pageUrl = "https://www.douyin.com/video/$id",
                videoUrl = pickPlayUrl(v["video"] as? JsonObject)
            )
        }
    }

    private fun pickPlayUrl(video: JsonObject?): String? {
        val list = ((video?.get("play_addr") as? JsonObject)?.get("url_list") as? JsonArray)
            ?.mapNotNull { it.strOrNull() }
            ?.filter { it.isNotEmpty() }
            ?: return null
        for (u in list) {
            if (!u.contains("douyin.com/aweme") && !u.substringBefore('?').contains("/play")) return u
        }
        return list.lastOrNull()
    }

    private fun JsonObject.str(key: String): String? = this[key].strOrNull()

    private fun JsonElement?.strOrNull(): String? {
        val p = this as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        return p.content
    }
}
