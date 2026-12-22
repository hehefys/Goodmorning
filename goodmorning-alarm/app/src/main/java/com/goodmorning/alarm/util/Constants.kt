package com.goodmorning.alarm.util

/**
 * 全局常量（ARCHITECTURE.md §7 共享约定的单一来源）。
 */
object Constants {

    // ===== 应用版本 =====
    /** 版本号（设置页「关于」展示；未启用 BuildConfig 时使用此常量）
     *  ⚠️ 改动时须同步 `app/build.gradle.kts` 的 versionName / versionCode，
     *     否则系统「应用信息」与设置页会显示不同版本（历史上曾长期不一致）。 */
    const val APP_VERSION = "2.3.1"

    // ===== 数据源 =====
    /** 抖音用户「每日早安」的 sec_uid */
    const val SEC_UID =
        "MS4wLjABAAAAkme-Sn9GBLHkPFE6TSfhhmHbEfphTt7ZNL9BD14NWAneay8H7OxJQ05-CP9VgmSJ"

    /** RSSHub 默认公共实例 */
    const val DEFAULT_RSSHUB_BASE = "https://rsshub.app"

    /** RSSHub 抖音用户视频路由模板：embed=1 内嵌视频直链，format=json 返回 JSON Feed */
    const val RSSHUB_ROUTE_TEMPLATE = "%s/douyin/user/%s?embed=1&format=json"

    // ===== 同步时刻（两档，2026-12-22 定稿）=====
    /**
     * 00:10 档：直接抓（抓之前先清空旧缓存）。
     * 博主固定在 23 点前后发次日早安，00:10 抓取即可拿到「今天」那一期并落盘。
     */
    const val SYNC_HOUR_DAWN = 0
    const val SYNC_MINUTE_DAWN = 10
    /**
     * 03:00 档：先比对再抓 —— 本地已有「内容日期 == 今天」的可播视频则跳过，没有才抓
     * （00:10 抓取失败/超时/还没发时的兜底补抓，白天闹钟响铃时不再联网）。
     */
    const val SYNC_HOUR_CHECK = 3
    const val SYNC_MINUTE_CHECK = 0

    /**
     * 同步时刻随机抖动（分钟，2026-12-22 加）：每个档位按「日期 + 档位」确定性取
     * −5..+5 分钟偏移（00:10 → 00:05~00:15，03:00 → 02:55~03:05），
     * 避免每天精确同一秒请求抖音，降低机器规律性；同一天同一档位重复调度结果一致。
     */
    const val SYNC_JITTER_MINUTES = 5

    /**
     * 内容日期判定分界（本地小时）：发布时间 < 该值的算「发布当天的早安」，
     * 否则算「次日的早安」（实测博主 23:00–23:28 发次日内容、凌晨 01:27 发当天内容）。
     */
    const val CONTENT_DATE_CUTOFF_HOUR = 5

    /**
     * 脏数据护栏容忍度：上游最新发布时间比本地缓存最新还旧超过此值即拒绝写入。
     * 实测 dyproxy 对无效/拉取失败的账号会兜底返回另一账号的旧缓存（最新 2025-09-10）。
     */
    const val SYNC_STALE_FEED_TOLERANCE_MS = 24 * 60 * 60_000L

    // ===== 无当天内容时的空音频（响铃主音频占位，只留副音频出声） =====
    /** 打包在 assets 下的 30 秒静音文件 */
    const val EMPTY_AUDIO_ASSET = "empty_30s.wav"
    /** 首次使用时释放到私有目录的文件名 */
    const val EMPTY_AUDIO_FILE = "empty_30s.wav"
    /** 静音时长（秒，仅作说明与测试断言用） */
    const val EMPTY_AUDIO_DURATION_S = 30

    // ===== 缓存与贪睡 =====
    /**
     * 本地缓存保留/每次同步下载条数（2026-12-22 改为 1）：
     * 只下载并保留最新一期（当天内容），不再多下旧期——减少对抖音 CDN 的请求量与缓存占用。
     */
    const val CACHE_KEEP_COUNT = 1

    /** 贪睡默认间隔（分钟） */
    const val SNOOZE_DEFAULT = 10

    /** 贪睡间隔可调范围（分钟） */
    const val SNOOZE_MIN = 1
    const val SNOOZE_MAX = 30

    // ===== 音量渐强 =====
    const val FADE_START = 0.3f
    /** 渐强时长默认值（秒） */
    const val FADE_DEFAULT_SECONDS = 20
    /** 渐强时长可调范围（秒） */
    const val FADE_MIN_SECONDS = 5
    const val FADE_MAX_SECONDS = 60
    const val FADE_STEP_MS = 500L

    // ===== 副音频衬托 =====
    /** 衬托时长可调范围下限（秒）；0 = 不衬托，直接起播主音频 */
    const val AMBIENT_LEAD_MIN = 0
    /** 衬托时长可调范围上限（秒） */
    const val AMBIENT_LEAD_MAX = 600
    /** 默认衬托时长（秒） */
    const val AMBIENT_LEAD_DEFAULT = 120
    /** 副音频压低/恢复渐变时长 */
    const val AMBIENT_FADE_MS = 3_000L
    /** 视频音频播完后，副音频恢复续播的收尾时长 */
    const val AMBIENT_WRAP_UP_MS = 30_000L
    /** 副音频裁剪未设置的哨兵值（起点 0 = 从头播，终点 0 = 播到结尾） */
    const val AMBIENT_CLIP_UNSET = 0L
    /** 副音频裁剪起点与终点最小间隔（秒） */
    const val AMBIENT_CLIP_MIN_GAP_S = 5

    // ===== 起播可靠性（2026-09-17 哑响铃事故）=====
    /**
     * 起播看门狗：响铃卫兵置位后，若该时长内**既无主音频也无副音频**，强制走兜底铃声。
     *
     * 事故背景：2026-09-17 10:00 / 11:07 两次到点，日志走到「直接起播」后全程无声，
     * 而 ringingGuard 已置位 → 后续 ACTION_RING 全被当作重复忽略，形成
     * 「界面在响铃、实际没声音」的哑响铃，且无法自愈（只能靠手动测试键打断）。
     * 本看门狗是该场景的最后保险。
     *
     * ⚠️ 判据必须是「完全没声音」：副音频衬托期本来就不播主音频，
     * 只看主音频会误判（2026-09-17 实测：衬托 5s 与看门狗 5s 撞点）。
     * 时长取 8s：覆盖冷启动时「副音频已启动 → 真正出声」的初始化窗口（实测约 5s）。
     */
    const val RING_WATCHDOG_MS = 8_000L

    /**
     * 起播链路内单步（读设置 / 查库）的耗时上限。
     *
     * 主起播与兜底铃声都依赖 `settingsRepository.current()`（DataStore 读盘），
     * 息屏冷启动下该调用若不返回，两条链路会一起哑掉。超过此上限即跳过该步、
     * 用上次成功值或默认值继续出声——绝不因某一步挂起而整场哑火。
     */
    const val RING_STEP_TIMEOUT_MS = 1_500L

    /**
     * 暂停超时自动收尾：媒体卡「暂停」后无任何操作达到此时长，即视作本次响铃结束。
     *
     * 为什么需要：暂停只静音、不结束响铃场（[RING_STEP_TIMEOUT_MS] 那条注释里的
     * 2026-09-17 事故正源于此 —— 暂停场跨夜存活并吞掉后续到点）。场一直挂着意味着
     * 前台服务 + 响铃通知 + 锁屏媒体卡全部驻留，用户暂停后睡着，通知栏会挂一整天。
     *
     * 取 10 分钟：与 [com.goodmorning.alarm.alarm.RingWakeLock] 的兜底超时同量级，
     * 避免出现「唤醒锁已释放、响铃场还挂着」的中间态（那种状态最耗电也最难排查）。
     * 暂停本身耗电极低（播放器已 pause），不存在整夜耗电问题。
     */
    const val PAUSE_TIMEOUT_MS = 10 * 60_000L

    // ===== 第四级兜底：ToneGenerator 蜂鸣（无任何可用铃声 URI 时） =====
    /** ToneGenerator 音量（0-100） */
    const val TONE_VOLUME = 80
    /** 单次蜂鸣时长 */
    const val TONE_BEEP_DURATION_MS = 800
    /** 蜂鸣循环周期 */
    const val TONE_BEEP_PERIOD_MS = 1500L

    // ===== Service / 广播 Action =====
    const val ACTION_RING = "com.goodmorning.alarm.action.RING"
    const val ACTION_STOP = "com.goodmorning.alarm.action.STOP"
    const val ACTION_SNOOZE = "com.goodmorning.alarm.action.SNOOZE"
    const val ACTION_PLAY_PAUSE = "com.goodmorning.alarm.action.PLAY_PAUSE"
    /**
     * 响铃通知被用户划掉 → 停止本次响铃。
     *
     * 历史：v2 起该行为是「重建通知」，避免用户误划后失去停止入口
     * （当时反馈：划掉后只能杀应用才能关闹钟）。
     * 2026-09-17 用户明确改选「划掉即停止」—— 语义更直觉：划掉 = 我不听了。
     * 通知内仍保留显式的「停止 / 贪睡」按钮作为常规操作路径。
     */
    const val ACTION_NOTIF_DISMISSED = "com.goodmorning.alarm.action.NOTIF_DISMISSED"

    /**
     * 起播看门狗到点（Doze 可靠版）。
     *
     * 为什么看门狗必须有一个**独立的 AlarmManager 闹钟**，而不能只靠协程 `delay()`：
     * `delay()` 底层是 Handler 定时，**CPU 睡眠时不会唤醒**。
     * 2026-09-19 实测（gma-2026-09-19.log）：09:00 到点起播后设备重新入睡，
     * 8s 看门狗与 45s 网络总闸双双被拖到 **13m46s** 才执行，铃声晚了 13 分 48 秒。
     * AlarmManager 的 allowWhileIdle 系列在 Doze 下仍会按点送达并唤醒 CPU，
     * 故看门狗改为「闹钟（准点）+ 协程（省权限时兜底）」双保险，两者共用同一套让位判据。
     */
    const val ACTION_RING_WATCHDOG = "com.goodmorning.alarm.action.RING_WATCHDOG"

    /**
     * 定时同步到点（AlarmManager 精确闹钟送达，00:10 / 03:00 两档共用）。
     * 档位由 [EXTRA_SYNC_SLOT] 区分：[SYNC_SLOT_DAWN] = 00:10 清缓存后直接抓；
     * [SYNC_SLOT_CHECK] = 03:00 先比对内容日期再决定是否抓。
     */
    const val ACTION_SYNC = "com.goodmorning.alarm.action.SYNC"

    /** 定时同步档位（[ACTION_SYNC] 携带） */
    const val EXTRA_SYNC_SLOT = "sync_slot"
    const val SYNC_SLOT_DAWN = 0
    const val SYNC_SLOT_CHECK = 1

    /**
     * 通知点击「去 WebView 抓取测试页重新登录」的携带标记（MainActivity 消费后跳转并移除）。
     * 定时同步失败提醒（[com.goodmorning.alarm.sync.SyncNotifier]）使用。
     */
    const val EXTRA_OPEN_WEB_PROBE = "open_web_probe"

    // ===== 通知 =====
    // v2：渠道创建后声音设置不可变；响铃音频由服务经 USAGE_ALARM 播放，
    // 渠道必须静音避免通知音混入闹钟音，故启用新 ID。
    const val CHANNEL_ALARM = "alarm_channel_v2"
    const val CHANNEL_SYNC = "sync_channel"
    const val NOTIF_ID_RINGING = 2001
    /** 贪睡驻留通知（显示下次响铃时刻，可滑动清除；真正响铃时撤掉） */
    const val NOTIF_ID_SNOOZE_STAY = 2003

    // ===== PendingIntent requestCode =====
    const val REQUEST_CODE_DAILY = 1001
    const val REQUEST_CODE_SNOOZE = 1002
    /** setAlarmClock 的「展示/编辑闹钟」意图（状态栏闹钟图标点击用） */
    const val REQUEST_CODE_ALARM_INFO = 1003
    /** 起播看门狗的 AlarmManager 闹钟（与每日/贪睡闹钟分开，互不干扰） */
    const val REQUEST_CODE_WATCHDOG = 1004
    /** 定时同步（00:10 / 03:00）的 AlarmManager 闹钟，与响铃闹钟分开 */
    const val REQUEST_CODE_SYNC = 1005

    // ===== 到点去重（防重复/叠加/延迟重播） =====
    /** 到点意图携带的「计划触发时刻」（epoch ms），用于识别同一场闹钟的重复投递 */
    const val EXTRA_TRIGGER_AT = "trigger_at"
    /** 手动触发（主页测试键）：跳过去重 */
    const val EXTRA_FORCE = "force"
    /**
     * 已由 AlarmReceiver 完成去重的标记。
     * 带上它，Service 就不再二次判重——否则 Receiver 刚记下水位，
     * Service 拿当前时间一比（差值仅几十毫秒）就会把自己判成重复而哑火。
     */
    const val EXTRA_DEDUPE_PASSED = "dedupe_passed"
    /**
     * 会话代号。看门狗闹钟在「安排时」记下场次，送达时比对：
     * 与当前场次不符即说明已被新一场/停止接管，看门狗须让位，不得插手。
     */
    const val EXTRA_SESSION_GEN = "session_gen"
    /**
     * 计划触发时刻差值小于此值即视为同一场闹钟（ms）。
     * 取 15s：系统对同一场闹钟的重复/延迟投递间隔远小于此，
     * 而 60s 会把「刚刚响过 + 用户马上新设的闹钟」也误杀掉。
     */
    const val RING_DEDUPE_WINDOW_MS = 15_000L

    // ===== 目录 =====
    const val VIDEO_DIR = "videos"
    const val LOG_DIR = "logs"

    // ===== 下载请求头（抖音防盗链，调研结论） =====
    const val DOUYIN_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1"
    const val DOUYIN_REFERER = "https://www.douyin.com/"

    // ===== 日志 =====
    /** 统一日志 Tag 前缀，如 GMA/Sync */
    const val TAG_PREFIX = "GMA/"
    /** 本地文件日志保留天数 */
    const val LOG_RETENTION_DAYS = 7

    // ===== 播放来源（PlaybackLog.source 取值） =====
    const val SOURCE_TODAY = "TODAY"
    const val SOURCE_FALLBACK = "FALLBACK"
    /** 无当天内容：主音频为 30s 空音频、仅副音频出声 */
    const val SOURCE_SILENT = "SILENT"
}
