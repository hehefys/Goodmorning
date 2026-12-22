package com.goodmorning.alarm.alarm

import com.goodmorning.alarm.data.db.VideoEntity
import com.goodmorning.alarm.util.TimeUtils

/**
 * 选片规则（2026-12-22 改为按「内容日期」）：
 *
 * 内容日期 = 视频开头语音所说「今天是 X 月 X 日」对应的自然日，由发布时间推导
 * （[TimeUtils.contentDate]：凌晨 00:00–04:59 发布算当天，其它时间算次日）。
 *
 * - 规则①：内容日期 == 响铃当天（本地自然日）→ 取其中发布时间最新的一条，标记 [Source.TODAY]；
 * - 规则②：没有任何当天内容 → 标记 [Source.EMPTY]（video = null）：
 *   响铃时主音频用 30 秒空音频占位，只让副音频出声——不再播上一期旧内容，
 *   也不再联网现场补抓（内容由 00:10 / 03:00 两档定时同步提前备好）。
 */
class SelectionPolicy {

    /** 播放来源 */
    enum class Source { TODAY, EMPTY }

    /** 选片结果 */
    data class SelectionResult(
        val video: VideoEntity?,
        val source: Source
    ) {
        val isToday: Boolean get() = source == Source.TODAY
    }

    /**
     * 从“本地文件确实存在”的候选集中选片（调用方 [com.goodmorning.alarm.data.repo.VideoRepository.playableVideos]）。
     * @param today 响铃当天，本地时区自然日 yyyy-MM-dd
     */
    fun select(videos: List<VideoEntity>, today: String): SelectionResult {
        val playable = videos
            .filter { !it.localPath.isNullOrBlank() }
            .sortedByDescending { it.publishTimeMillis }
        if (playable.isEmpty()) return SelectionResult(null, Source.EMPTY)

        val todayVideo = playable.firstOrNull {
            TimeUtils.contentDate(it.publishTimeMillis) == today
        }
        return if (todayVideo != null) {
            SelectionResult(todayVideo, Source.TODAY)
        } else {
            SelectionResult(null, Source.EMPTY)
        }
    }
}
