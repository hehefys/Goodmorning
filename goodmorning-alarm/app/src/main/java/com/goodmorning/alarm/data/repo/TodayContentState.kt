package com.goodmorning.alarm.data.repo

import com.goodmorning.alarm.data.db.VideoEntity
import com.goodmorning.alarm.util.TimeUtils
import java.io.File

/**
 * 主页 / 设置页「今日内容是否就绪」状态：
 * - ready=true：本地有可播的「内容日期 == 今天」的视频（响铃会播它）；
 * - ready=false：响铃会走「30 秒空音频 + 仅副音频」分支；
 *   [latestLabel] 给出当前缓存里最新一期是什么（可能还是昨天的）。
 */
data class TodayContentState(
    val ready: Boolean = false,
    /** 今日内容文件名（如 12月22日.mp4）；未就绪为空串 */
    val todayLabel: String = "",
    /** 缓存里最新一期文件名（可能不是今天的内容）；无缓存为空串 */
    val latestLabel: String = "",
    /** 本地可播缓存条数 */
    val playableCount: Int = 0
)

object TodayContentEvaluator {

    /**
     * 由 Room 里的全部缓存记录计算状态（只统计本地文件确实存在的可播条目）。
     * @param today 响铃/展示当天，本地时区自然日 yyyy-MM-dd
     */
    fun of(videos: List<VideoEntity>, today: String = TimeUtils.localDate()): TodayContentState {
        val playable = videos.filter { e -> e.localPath?.let { File(it).isFile } == true }
        val latest = playable.maxByOrNull { it.publishTimeMillis }
        val todayVideo = playable
            .filter { TimeUtils.contentDate(it.publishTimeMillis) == today }
            .maxByOrNull { it.publishTimeMillis }
        return TodayContentState(
            ready = todayVideo != null,
            todayLabel = todayVideo?.let(::labelOf) ?: "",
            latestLabel = latest?.let(::labelOf) ?: "",
            playableCount = playable.size
        )
    }

    private fun labelOf(entity: VideoEntity): String {
        val label = TimeUtils.contentDateLabel(entity.publishTimeMillis)
        return when {
            label.isNotEmpty() -> "$label.mp4"
            else -> entity.localPath?.let { File(it).name } ?: ""
        }
    }
}
