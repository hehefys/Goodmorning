package com.goodmorning.alarm.sync

import android.content.Context
import com.goodmorning.alarm.data.db.AppDatabase
import com.goodmorning.alarm.data.db.VideoEntity
import com.goodmorning.alarm.data.prefs.Settings
import com.goodmorning.alarm.data.prefs.SettingsRepository
import com.goodmorning.alarm.data.repo.CacheCleaner
import com.goodmorning.alarm.network.DouyinFeedMapper
import com.goodmorning.alarm.network.Http
import com.goodmorning.alarm.network.RssFeedParser
import com.goodmorning.alarm.network.VideoDownloader
import com.goodmorning.alarm.network.VideoItem
import com.goodmorning.alarm.network.WebViewFeedFetcher
import com.goodmorning.alarm.util.AppLogger
import com.goodmorning.alarm.util.Constants
import com.goodmorning.alarm.util.TimeUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * 同步错误分类（ARCHITECTURE.md §7 错误码的强类型化，替代“文案 contains”的脆弱判断）：
 * - [Network]：IO/超时 → 结果前缀 NETWORK:
 * - [Parse]：JSON 结构/字段缺失 → 结果前缀 PARSE:
 * - [Empty]：条目为空（可能被 WAF 拦截）→ 结果前缀 EMPTY:
 *
 * 继承 [Exception] 以复用异常控制流：由 [SyncEngine.fetchAndParse] 抛出、[SyncEngine.sync] 统一捕获归类。
 */
sealed class SyncError(message: String) : Exception(message) {
    data class Network(val msg: String) : SyncError(msg)
    data class Parse(val msg: String) : SyncError(msg)
    data class Empty(val msg: String) : SyncError(msg)
}

/**
 * 核心同步编排（ARCHITECTURE.md §1.4 数据流）：
 * 拉取 RSSHub → 解析 → upsert Room → 下载最新 N 条 → 清缓存 → 写同步状态。
 *
 * 错误分类（SyncResult.msg 前缀，共享约定 §7）：
 * - NETWORK: IO/超时
 * - PARSE:   JSON 结构/字段缺失
 * - EMPTY:   条目为空（可能被 WAF 拦截）
 * - DOWNLOAD: 单条下载失败（不致命，有 1 条成功即算部分成功）
 */
class SyncEngine(context: Context) {

    private val appContext = context.applicationContext
    private val settingsRepository = SettingsRepository(appContext)
    private val videoDao = AppDatabase.get(appContext).videoDao()
    private val parser = RssFeedParser()
    private val downloader = VideoDownloader()
    private val cacheCleaner = CacheCleaner(appContext)

    /** 同步结果（写入 DataStore 供主页/设置页展示） */
    data class SyncResult(
        /** 是否成功（部分成功也算成功） */
        val ok: Boolean,
        /** 同步后本地可播放条数 */
        val availableCount: Int,
        /** 结果描述（成功为“同步成功”或降级说明；失败为“错误码: 详情”） */
        val msg: String
    )

    /**
     * 执行一次完整同步（拉 feed → upsert → 下载最新 [Constants.CACHE_KEEP_COUNT] 条 → 清缓存 → 落结果）。
     * 任何异常都在内部消化并转化为 [SyncResult]，绝不向上抛。
     *
     * @param clearBefore true = 先把旧缓存（DB 记录 + 文件）清空再抓（00:10 档）：
     *        抓取失败时本地就是空的，早上响铃只会走「空音频 + 副音频」分支；
     *        false = 正常同步（手工立即同步 / 03:00 比对发现无当天内容才抓）。
     */
    suspend fun sync(clearBefore: Boolean = false): SyncResult =
        syncMutex.withLock { syncLocked(clearBefore) }

    /**
     * 本地是否已有「内容日期 == 今天」的可播视频（记录存在且本地文件存在）。
     * 03:00 比对判据 / 定时同步结果提醒共用。
     */
    suspend fun hasTodayContent(): Boolean = withContext(Dispatchers.IO) {
        val today = TimeUtils.localDate()
        videoDao.getAll().any { e ->
            val path = e.localPath
            !path.isNullOrBlank() && File(path).isFile &&
                TimeUtils.contentDate(e.publishTimeMillis) == today
        }
    }

    /**
     * 03:00 档专用：本地已有「内容日期 == 今天」的可播视频则直接跳过（返回 null，不联网）；
     * 没有才执行一次完整同步（不清缓存）。返回同步结果，跳过时返回 null。
     */
    suspend fun syncIfNoTodayContent(): SyncResult? = syncMutex.withLock {
        val today = TimeUtils.localDate()
        if (hasTodayContent()) {
            AppLogger.i(TAG, "03:00 档：本地已有今天（$today）的内容，跳过抓取")
            return@withLock null
        }
        AppLogger.i(TAG, "03:00 档：本地没有今天（$today）的内容，开始抓取")
        syncLocked(clearBefore = false)
    }

    private suspend fun syncLocked(clearBefore: Boolean): SyncResult = withContext(Dispatchers.IO) {
        // 00:10 档：按约定先删旧缓存再抓（删完抓取失败 → 早上本地为空 → 只播副音频）
        if (clearBefore) {
            val deleted = runCatching { cacheCleaner.clearAll() }
                .onFailure { AppLogger.e(TAG, "00:10 档清空旧缓存失败", it as? Exception) }
                .getOrDefault(0)
            AppLogger.i(TAG, "00:10 档：已先清空旧缓存（删除 $deleted 个文件）再抓取")
        }

        val settings = settingsRepository.current()
        val baseUrl = settings.rsshubBaseUrl.trimEnd('/')

        // 换博主检测（V2 功能 A）：上一次同步的博主与当前不同 → 先清空旧缓存（DB + 文件），
        // 防止旧博主视频被继续播放/选中；首次同步（last 为空）不清。
        val lastSecUid = settingsRepository.lastBloggerSecUid()
        if (lastSecUid.isNotEmpty() && lastSecUid != settings.bloggerSecUid) {
            val deleted = runCatching { cacheCleaner.clearAll() }
                .onFailure { AppLogger.e(TAG, "换博主清缓存失败", it as? Exception) }
                .getOrDefault(0)
            AppLogger.i(TAG, "检测到更换博主（$lastSecUid → ${settings.bloggerSecUid}），已清空旧缓存 $deleted 个文件")
        }
        settingsRepository.setLastBloggerSecUid(settings.bloggerSecUid)

        // feedUrl 使用当前设置的博主 secUid（V2：替代旧 Constants.SEC_UID 硬编码）
        val feedUrl = Constants.RSSHUB_ROUTE_TEMPLATE.format(baseUrl, settings.bloggerSecUid)
        if (settings.localWebViewFetch) {
            AppLogger.i(TAG, "开始同步（本机直抓 WebView）：secUid=${settings.bloggerSecUid.take(16)}…")
        } else {
            AppLogger.i(TAG, "开始同步：$feedUrl")
        }

        val items: List<VideoItem> = try {
            fetchItems(settings, feedUrl)
        } catch (e: SyncError) {
            val code = when (e) {
                is SyncError.Network -> "NETWORK"
                is SyncError.Parse -> "PARSE"
                is SyncError.Empty -> "EMPTY"
            }
            return@withContext finish(false, playableCount(), "$code:${e.message}")
        }

        if (items.none { !it.videoUrl.isNullOrBlank() }) {
            return@withContext finish(
                false, playableCount(),
                "PARSE:条目缺少视频直链（请确认 RSSHub 实例支持 embed=1 或更换自建实例）"
            )
        }

        // ① 元数据 upsert（按 aweme_id 去重；保留已下载文件的 localPath 等字段）。
        // 注意：Room upsert 语义是「存在则全量替换」，直接 upsertAll 会抹掉 localPath/
        // fileSize/downloadedAt——必须用 mergeExisting 合并旧值（ARCHITECTURE.md §3.1）。
        val existingById = videoDao.getAll().associateBy { it.id }
        val entities = items.mapNotNull { item ->
            val fresh = toEntity(item)
            if (fresh.videoUrl.isNullOrBlank()) {
                AppLogger.w(TAG, "解析条目缺少视频直链，已跳过：${item.id}")
                null
            } else {
                mergeExisting(fresh, existingById[fresh.id])
            }
        }
        if (entities.isEmpty()) {
            return@withContext finish(
                false, playableCount(),
                "PARSE:本次同步无有效视频直链（请确认博主已发布作品）"
            )
        }

        // 防脏数据护栏（实测服务器地雷）：dyproxy 对无效/拉取失败的账号会兜底返回
        // 另一账号的旧缓存（无效 sec_uid 返回 2023~2025 年游戏视频，HTTP 200）。
        // 若拉到的最新发布时间比本地缓存最新还旧超过容忍度 → 判定错误数据，
        // 拒绝写入并保留现有缓存；待上游恢复（出现更新的视频）后自动自愈。
        val localNewest = existingById.values.maxOfOrNull { it.publishTimeMillis } ?: 0L
        val incomingNewest = entities.maxOfOrNull { it.publishTimeMillis } ?: 0L
        if (localNewest > 0 &&
            incomingNewest < localNewest - Constants.SYNC_STALE_FEED_TOLERANCE_MS
        ) {
            AppLogger.e(
                TAG,
                "上游返回可疑数据，已拒绝写入：拉取最新=${TimeUtils.formatShort(incomingNewest)} " +
                    "早于本地最新=${TimeUtils.formatShort(localNewest)}"
            )
            return@withContext finish(
                false, playableCount(),
                "PARSE:上游返回异常数据（最新发布时间早于本地缓存），已保留现有缓存"
            )
        }

        videoDao.upsertAll(entities)
        val newestEntity = entities.maxByOrNull { it.publishTimeMillis }
        AppLogger.i(
            TAG,
            "解析到 ${entities.size} 条有效视频元数据（最新：「" +
                "${newestEntity?.title?.take(24)}」${TimeUtils.formatShort(newestEntity?.publishTimeMillis ?: 0L)}）"
        )

        // ② 下载最新的 N 条（直链有时效，同步后立即下载）
        val targets = entities
            .sortedByDescending { it.publishTimeMillis }
            .take(Constants.CACHE_KEEP_COUNT)
        var successCount = 0
        val failures = mutableListOf<String>()
        val claimedFiles = mutableSetOf<String>()
        for (entity in targets) {
            val url = entity.videoUrl
            if (url.isNullOrBlank()) {
                failures.add("${entity.id}:无直链")
                continue
            }
            // 已有可用本地文件则跳过重复下载
            val existing = entity.localPath
            if (!existing.isNullOrBlank() && File(existing).isFile) {
                successCount++
                continue
            }
            try {
                val dest = downloadTarget(entity, claimedFiles)
                val file = downloader.download(url, dest)
                videoDao.upsertAll(
                    listOf(
                        entity.copy(
                            localPath = file.absolutePath,
                            fileSize = file.length(),
                            downloadedAt = System.currentTimeMillis()
                        )
                    )
                )
                successCount++
            } catch (e: Exception) {
                AppLogger.e(TAG, "下载失败 ${entity.id}", e)
                failures.add("${entity.id}:${e.message}")
            }
        }

        // ③ 清理超出保留数的旧缓存
        runCatching { cacheCleaner.clean() }
            .onFailure { AppLogger.e(TAG, "缓存清理失败", it as? Exception) }

        // ④ 统计可用条数并落结果
        val available = videoDao.getAll().count { !it.localPath.isNullOrBlank() && File(it.localPath!!).isFile }
        val result = when {
            successCount == 0 && targets.isNotEmpty() ->
                SyncResult(false, available, "DOWNLOAD:全部下载失败（${failures.joinToString("；")}）")
            failures.isNotEmpty() ->
                SyncResult(true, available, "同步成功，${successCount}/${targets.size} 条下载完成")
            else ->
                SyncResult(true, available, "同步成功，新增/保有 $successCount 条缓存")
        }
        return@withContext finish(result.ok, result.availableCount, result.msg)
    }

    // ---- 内部实现 ----

    /**
     * 下载目标文件：以「内容日期」命名（如 `12月22日.mp4`）。
     * 同一内容日期已有别的视频占用该文件名（或文件名被历史文件占用）时，
     * 追加 aweme_id 尾号避让，避免互相覆盖导致 DB 指向错文件。
     * 发布时间未知的条目退回 `{id}.mp4`。
     */
    private fun downloadTarget(entity: VideoEntity, claimed: MutableSet<String>): File {
        val dir = File(appContext.filesDir, Constants.VIDEO_DIR)
        val label = TimeUtils.contentDateLabel(entity.publishTimeMillis)
        val base = if (label.isEmpty()) entity.id else label
        val own = entity.localPath
        var dest = File(dir, "$base.mp4")
        val taken = dest.absolutePath in claimed ||
            (dest.exists() && dest.absolutePath != own)
        if (taken) {
            dest = File(dir, "${base}_${entity.id.takeLast(4)}.mp4")
        }
        claimed.add(dest.absolutePath)
        return dest
    }

    /**
     * 按当前数据源设置取 feed：
     * - 默认：HTTP 拉取 RSSHub / 自建 dyproxy（[fetchAndParse]）；
     * - localWebViewFetch=true：App 内 WebView 直抓抖音（方案 B2，无服务器），
     *   原始 JSON 经 [DouyinFeedMapper] 映射为与 dyproxy 等价的 [VideoItem] 列表。
     */
    private suspend fun fetchItems(settings: Settings, feedUrl: String): List<VideoItem> {
        if (!settings.localWebViewFetch) return fetchAndParse(feedUrl)
        val raw = try {
            WebViewFeedFetcher.fetchFeedJson(appContext, settings.bloggerSecUid)
        } catch (e: WebViewFeedFetcher.FetchException) {
            throw SyncError.Network(e.message ?: "WebView 抓取失败")
        }
        val mapped = try {
            DouyinFeedMapper.toVideoItems(raw, settings.bloggerSecUid)
        } catch (e: DouyinFeedMapper.FeedException) {
            throw SyncError.Parse(e.message ?: "feed 解析失败")
        }
        if (mapped.isEmpty()) throw SyncError.Empty("条目为空（可能登录态失效或博主未更新）")
        return mapped
    }

    /**
     * 拉取并解析 RSS Feed。
     * 失败以 [SyncError] 抛出：网络/IO → [SyncError.Network]；结构非法 → [SyncError.Parse]；
     * 条目为空（数组为空或全部过滤掉）→ [SyncError.Empty]。
     */
    private fun fetchAndParse(feedUrl: String): List<VideoItem> {
        val request = okhttp3.Request.Builder().url(feedUrl).get().build()
        try {
            Http.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw SyncError.Network("HTTP ${response.code}：${response.message}")
                }
                val body = response.body?.string() ?: throw SyncError.Network("响应体为空")
                val items = parser.parse(body)
                if (items.isEmpty()) {
                    throw SyncError.Empty("条目为空（可能被 WAF 拦截或用户未更新）")
                }
                return items
            }
        } catch (e: SyncError) {
            throw e
        } catch (e: RssFeedParser.EmptyFeedException) {
            // 条目数组为空：类型化归入 EMPTY（不再依赖 message 文案）
            throw SyncError.Empty(e.message ?: "条目为空")
        } catch (e: RssFeedParser.RssParseException) {
            throw SyncError.Parse(e.message ?: "解析失败")
        } catch (e: IOException) {
            throw SyncError.Network(e.message ?: "网络错误")
        } catch (e: Exception) {
            throw SyncError.Network("${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun toEntity(item: VideoItem): VideoEntity = VideoEntity(
        id = item.id,
        title = item.title,
        publishTimeMillis = item.publishTimeMillis,
        // pubDate 无法解析（0）时置空串，选片时按规则②处理
        publishDate = if (item.publishTimeMillis > 0) TimeUtils.localDate(item.publishTimeMillis) else "",
        pageUrl = item.pageUrl,
        videoUrl = item.videoUrl,
        localPath = null,
        fileSize = 0,
        downloadedAt = null
    )

    /** 合并旧记录：同一条视频已成功下载过则保留 localPath/fileSize/downloadedAt，避免 upsert 抹掉 */
    private fun mergeExisting(
        fresh: VideoEntity,
        existing: VideoEntity?
    ): VideoEntity {
        if (existing == null) return fresh
        val path = existing.localPath
        return if (!path.isNullOrBlank() && File(path).isFile) {
            fresh.copy(
                localPath = path,
                fileSize = existing.fileSize,
                downloadedAt = existing.downloadedAt
            )
        } else {
            fresh
        }
    }

    /**
     * 写入 DataStore 同步状态并返回结果（展示值规则见 [TimeUtils.syncDisplayValue]）：
     * - 成功：绿色徽章后显示最新可播缓存的内容日期文件名（如 `12月22日.mp4`），无缓存退回当前时间；
     * - 失败：显示失败时间（如 `12-23 03:00`），不显示旧文件名以免「失败 12月21日.mp4」误导。
     */
    private suspend fun finish(ok: Boolean, availableCount: Int, msg: String): SyncResult {
        val display = TimeUtils.syncDisplayValue(
            ok,
            if (ok) newestContentLabel() else null
        )
        settingsRepository.setSyncResult(ok, msg, display)
        AppLogger.i(TAG, "同步结束 ok=$ok 可用=$availableCount 显示=$display msg=$msg")
        return SyncResult(ok, availableCount, msg)
    }

    /** 当前本地可播（记录存在且文件存在）的视频条数——失败分支也如实回传，不再写死 0 */
    private suspend fun playableCount(): Int = videoDao.getAll()
        .count { !it.localPath.isNullOrBlank() && File(it.localPath!!).isFile }

    /** 最新可播缓存对应的「内容日期.mp4」展示值 */
    private suspend fun newestContentLabel(): String {
        val newest = videoDao.getAll()
            .filter { !it.localPath.isNullOrBlank() && File(it.localPath!!).isFile }
            .maxByOrNull { it.publishTimeMillis }
        if (newest != null) {
            val label = TimeUtils.contentDateLabel(newest.publishTimeMillis)
            if (label.isNotEmpty()) return "$label.mp4"
            return File(newest.localPath!!).name
        }
        return TimeUtils.formatShort()
    }

    private companion object {
        const val TAG = Constants.TAG_PREFIX + "Sync"

        /**
         * 同步互斥：00:10 / 03:00 定时同步（精确闹钟到点）与设置页「立即同步」（WorkManager）
         * 可能同时触发（例如用户恰好在凌晨点立即同步）。串行化后不会互相踩缓存清理与写入
         * （2026-12-22 事故：定时全量同步与响铃现场同步并发，导致选出旧一期）。
         */
        private val syncMutex = Mutex()
    }
}
