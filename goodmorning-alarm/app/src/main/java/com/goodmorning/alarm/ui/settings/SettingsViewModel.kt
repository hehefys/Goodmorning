package com.goodmorning.alarm.ui.settings

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.goodmorning.alarm.R
import com.goodmorning.alarm.data.prefs.BloggerEntry
import com.goodmorning.alarm.data.prefs.Settings
import com.goodmorning.alarm.data.prefs.SettingsRepository
import com.goodmorning.alarm.data.repo.BloggerValidator
import com.goodmorning.alarm.data.repo.TodayContentEvaluator
import com.goodmorning.alarm.data.repo.TodayContentState
import com.goodmorning.alarm.data.repo.VideoRepository
import com.goodmorning.alarm.sync.SyncEngine
import com.goodmorning.alarm.sync.SyncError
import com.goodmorning.alarm.sync.SyncNotifier
import com.goodmorning.alarm.util.Constants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 设置页状态与动作（V2 §2.3 / §3.1）：
 * - RSSHub 地址编辑/恢复默认、贪睡时长、音量渐强、立即同步（结果回显）、缓存占用与清理；
 * - 博主管理：更换博主对话框状态机（Idle/Parsing/Validating/Done/Failed），
 *   调 [BloggerValidator] 校验 → 保存 → 自动重同步（内部换博主清缓存生效）。
 */
class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepository = SettingsRepository(application)
    private val repository = VideoRepository(application)
    private val syncEngine = SyncEngine(application)
    private val bloggerValidator = BloggerValidator(application)

    /** 缓存占用字节数 */
    private val cacheBytes = MutableStateFlow(0L)

    /** 本地缓存状态（可播条数 + 今日内容是否就绪；Room Flow 驱动，同步/清理后自动刷新） */
    private val todayContent: Flow<TodayContentState> =
        repository.cachedVideos().map { TodayContentEvaluator.of(it) }

    /** 是否正在执行手动同步 */
    private val syncing = MutableStateFlow(false)

    /** 一次性提示消息（如“缓存已清理”），消费后置空 */
    val toastMessage = MutableStateFlow<String?>(null)

    /** 博主对话框输入（独立状态，关闭时清空） */
    private val bloggerInput = MutableStateFlow("")
    /** 博主对话框状态机 */
    private val bloggerState = MutableStateFlow<BloggerUiState>(BloggerUiState.Idle)

    /** 博主更换流程 UI 状态（DESIGN-V2 §3.1.3） */
    sealed class BloggerUiState {
        /** 待输入 */
        object Idle : BloggerUiState()
        /** 本地解析中（瞬时） */
        object Parsing : BloggerUiState()
        /** 网络校验中（按钮禁用 + 菊花） */
        object Validating : BloggerUiState()
        /** 成功（对话框已关闭） */
        data class Done(val name: String) : BloggerUiState()
        /** 失败（msg 为可展示原因，留在对话框内联红字） */
        data class Failed(val parseError: Boolean, val msg: String) : BloggerUiState()
    }

    /** 设置页展示状态 */
    data class SettingsUiState(
        val settings: Settings = Settings(),
        /** 地址输入框内容（独立于已保存值，避免每键入一字符就写库） */
        val urlInput: String = "",
        val cacheBytes: Long = 0L,
        val syncing: Boolean = false,
        /** 今日内容是否就绪（false 时响铃只播副音频） */
        val todayReady: Boolean = false,
        /** 今日内容文件名（就绪时非空，如 12月22日.mp4） */
        val todayLabel: String = "",
        /** 缓存里最新一期文件名（可能不是今天；无缓存为空串） */
        val latestLabel: String = ""
    )

    private val urlInput = MutableStateFlow("")

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsRepository.settings, urlInput, cacheBytes, syncing, todayContent
    ) { settings, input, bytes, isSyncing, today ->
        SettingsUiState(
            settings = settings,
            // 输入框尚未初始化（首次加载）时显示已保存值
            urlInput = input.ifEmpty { settings.rsshubBaseUrl },
            cacheBytes = bytes,
            syncing = isSyncing,
            todayReady = today.ready,
            todayLabel = today.todayLabel,
            latestLabel = today.latestLabel
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    /** 博主对话框对外状态（输入 + 流程状态） */
    val bloggerUiState: StateFlow<BloggerUiState> = bloggerState
    val bloggerInputValue: StateFlow<String> = bloggerInput

    /** 博主历史（最近使用过，最新在前），供设置页快速切换 */
    val bloggerHistory: StateFlow<List<BloggerEntry>> = settingsRepository.bloggerHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 删除一条博主历史 */
    fun removeBloggerHistory(secUid: String) {
        viewModelScope.launch { settingsRepository.removeBloggerHistory(secUid) }
    }

    /**
     * 从历史快速切换博主：校验可达性 → 保存（自动记历史）→ toast → 自动重同步。
     * 服务器未返回展示名（回退 secUid 前缀）时沿用历史里已知的名字。
     */
    fun switchToHistoryBlogger(entry: BloggerEntry) {
        if (bloggerState.value is BloggerUiState.Validating) return
        val app = getApplication<Application>()
        viewModelScope.launch {
            bloggerValidator.validate(entry.secUid).fold(
                onSuccess = { info ->
                    val name = if (info.name.endsWith("…") && !entry.name.endsWith("…")) {
                        entry.name
                    } else {
                        info.name
                    }
                    settingsRepository.setBlogger(info.secUid, name)
                    toastMessage.value = app.getString(R.string.blogger_switch_ok_fmt, name)
                    syncNow()
                },
                onFailure = { e ->
                    toastMessage.value =
                        app.getString(R.string.blogger_validate_fail_fmt, describeError(e))
                }
            )
        }
    }

    init {
        refreshCacheBytes()
    }

    // ---- RSSHub 地址（逻辑不变） ----

    /** 地址输入框内容变更 */
    fun onUrlInputChange(value: String) {
        urlInput.value = value
    }

    /** 保存地址（规范化去空白/结尾斜杠）；空输入/无变化则跳过写入，防止意外覆盖为默认值 */
    fun saveRssBaseUrl() {
        viewModelScope.launch {
            val normalized = urlInput.value.trim().trimEnd('/')
            // 空串视为无效输入，不覆盖已保存的自建实例地址
            if (normalized.isEmpty()) return@launch
            val current = settingsRepository.current().rsshubBaseUrl
            if (normalized == current) {
                // 无实际修改，仅同步校验连通性
                syncNow()
                return@launch
            }
            settingsRepository.setRssBaseUrl(normalized)
            syncNow()
        }
    }

    /** 恢复默认 RSSHub 地址并同步 */
    fun restoreDefaultUrl() {
        viewModelScope.launch {
            settingsRepository.setRssBaseUrl(Constants.DEFAULT_RSSHUB_BASE)
            urlInput.value = Constants.DEFAULT_RSSHUB_BASE
            syncNow()
        }
    }

    /** 本机直抓（WebView 直连抖音）开关：切换后立即同步一次验证 */
    fun setLocalWebViewFetch(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setLocalWebViewFetch(enabled)
            syncNow()
        }
    }

    // ---- 播放 ----

    /** 设置贪睡间隔（1~30 分钟自由调节） */
    fun setSnoozeMinutes(minutes: Int) {
        viewModelScope.launch {
            settingsRepository.setSnoozeMinutes(minutes)
        }
    }

    /** 设置音量渐强开关 */
    fun setVolumeFadeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setVolumeFadeEnabled(enabled)
        }
    }

    /** 设置音量渐强时长（5~60 秒） */
    fun setVolumeFadeSeconds(seconds: Int) {
        viewModelScope.launch {
            settingsRepository.setVolumeFadeSeconds(seconds)
        }
    }

    /** 设置播完未关闭自动重播 */
    fun setReplayEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setReplayEnabled(enabled)
        }
    }

    // ---- 副音频衬托 ----

    fun setAmbientEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAmbientEnabled(enabled) }
    }

    /**
     * 用户从 SAF 选中副音频：持久化读权限（重启后仍可访问），
     * 查询文件名与时长一起入库（时长供裁剪滑条定边界）；授权失败则不保存并提示。
     */
    fun onAmbientPicked(uri: Uri) {
        val app = getApplication<Application>()
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }.onFailure {
            toastMessage.value = app.getString(R.string.ambient_pick_failed)
            return
        }
        viewModelScope.launch {
            val name = withContext(Dispatchers.IO) { queryDisplayName(app, uri) }
            val durationMs = withContext(Dispatchers.IO) { probeDurationMs(app, uri) }
            settingsRepository.setAmbientSource(uri.toString(), name, durationMs)
        }
    }

    fun setAmbientVolume(volume: Int) {
        viewModelScope.launch { settingsRepository.setAmbientVolume(volume) }
    }

    fun setAmbientDuckedVolume(volume: Int) {
        viewModelScope.launch { settingsRepository.setAmbientDuckedVolume(volume) }
    }

    fun setAmbientLeadSeconds(seconds: Int) {
        viewModelScope.launch { settingsRepository.setAmbientLeadSeconds(seconds) }
    }

    fun setAmbientStartMs(startMs: Long) {
        viewModelScope.launch { settingsRepository.setAmbientStartMs(startMs) }
    }

    fun setAmbientEndMs(endMs: Long) {
        viewModelScope.launch { settingsRepository.setAmbientEndMs(endMs) }
    }

    /** 查询 content uri 的展示名（失败回退 uri 尾段） */
    private fun queryDisplayName(context: Application, uri: Uri): String {
        return runCatching {
            context.contentResolver.query(
                uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
            }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
    }

    /** 探测音频总时长（毫秒；失败/未知返回 0，裁剪滑条退化为 0~10 分钟档）。
     *  MediaMetadataRetriever 仅 API 29+ 实现 AutoCloseable，手动 release 兼容低版本。 */
    private fun probeDurationMs(context: Application, uri: Uri): Long {
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            runCatching {
                retriever.setDataSource(context, uri)
                retriever.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_DURATION
                )?.toLongOrNull() ?: 0L
            }.getOrDefault(0L)
        } finally {
            runCatching { retriever.release() }
        }
    }

    // ---- 立即同步 / 缓存（逻辑不变） ----

    /** 立即同步（直接跑 SyncEngine，结果写入 DataStore 并回显，P1-4） */
    fun syncNow() {
        if (syncing.value) return
        viewModelScope.launch {
            syncing.value = true
            try {
                val result = withContext(Dispatchers.IO) { syncEngine.sync() }
                // 同步成功且今日内容已就绪 → 顺手清掉之前的「失败/未就绪」提醒通知
                if (result.ok && withContext(Dispatchers.IO) { syncEngine.hasTodayContent() }) {
                    SyncNotifier.clear(getApplication())
                }
                refreshCacheBytes()
            } finally {
                syncing.value = false
            }
        }
    }

    /** 清理缓存（文件 + 记录） */
    fun clearCache() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.clearCache() }
            refreshCacheBytes()
            toastMessage.value = getApplication<Application>()
                .getString(R.string.settings_cache_cleared)
        }
    }

    /** 消费一次性提示 */
    fun consumeToast() {
        toastMessage.value = null
    }

    // ---- 博主管理（V2 功能 A） ----

    /** 打开更换博主对话框（清空上次输入） */
    fun openBloggerDialog() {
        bloggerInput.value = ""
        bloggerState.value = BloggerUiState.Idle
    }

    /** 关闭对话框（校验中不允许关闭时由 UI 层禁用按钮） */
    fun dismissBloggerDialog() {
        bloggerState.value = BloggerUiState.Idle
        bloggerInput.value = ""
    }

    /** 对话框输入变更 */
    fun onBloggerInputChange(value: String) {
        bloggerInput.value = value
        // 重新输入时清除上次的内联错误
        if (bloggerState.value is BloggerUiState.Failed) {
            bloggerState.value = BloggerUiState.Idle
        }
    }

    /**
     * 确认更换：本地解析 → 网络校验 → 保存 → 关闭对话框 → Snackbar → 自动重同步。
     * 解析失败/校验失败均停留对话框并内联红字。
     */
    fun confirmChangeBlogger() {
        if (bloggerState.value is BloggerUiState.Validating) return
        val app = getApplication<Application>()
        viewModelScope.launch {
            bloggerState.value = BloggerUiState.Parsing
            val input = bloggerInput.value
            // 本地解析（不发请求的快速失败路径）
            if (BloggerValidator.parseInput(input) == null) {
                bloggerState.value = BloggerUiState.Failed(
                    parseError = true,
                    msg = app.getString(R.string.blogger_parse_error)
                )
                return@launch
            }
            // 网络校验
            bloggerState.value = BloggerUiState.Validating
            val result = bloggerValidator.validate(input)
            result.fold(
                onSuccess = { info ->
                    settingsRepository.setBlogger(info.secUid, info.name)
                    bloggerState.value = BloggerUiState.Done(info.name)
                    toastMessage.value = app.getString(R.string.blogger_switch_ok_fmt, info.name)
                    // 自动重同步（SyncEngine 内换博主清缓存逻辑生效）
                    syncNow()
                },
                onFailure = { e ->
                    bloggerState.value = BloggerUiState.Failed(
                        parseError = false,
                        msg = app.getString(R.string.blogger_validate_fail_fmt, describeError(e))
                    )
                }
            )
        }
    }

    /** 校验错误 → 展示原因（NETWORK:/EMPTY: 前缀保留供高级用户辨识） */
    private fun describeError(e: Throwable): String = when (e) {
        is SyncError.Network -> "NETWORK: ${e.msg}"
        is SyncError.Empty -> "EMPTY: ${e.msg}"
        is SyncError.Parse -> "PARSE: ${e.msg}"
        else -> e.message ?: Constants.TAG_PREFIX
    }

    private fun refreshCacheBytes() {
        viewModelScope.launch {
            cacheBytes.value = withContext(Dispatchers.IO) { repository.cacheBytes() }
        }
    }
}
