# 接手文档（HANDOFF）

> 适用版本：**2.3.2**（`versionCode 20302`）｜基线：`v2.3.0` → `v2.3.1` → `v2.3.2`｜标签 `v2.3.2`
> 最后更新：2026-12-23 午间｜包名 `com.goodmorning.alarm`｜测试机 Redmi K80 Pro（HyperOS OS4.0.4.0 / Android 17）

本文写给第一次接手本项目的人：读完这一篇就能构建、装机、排查、改代码。
更早时期（RSSHub / dyproxy 三档同步时代）的 `PRD.md`、`ARCHITECTURE.md`、`MAINTENANCE.md` 仍有参考价值，
但**行为现状以本文和 CHANGELOG 2.3.x 为准**。

---

## 1. 十分钟上手

```bash
git clone https://gitee.com/hehefys/good-morning-every-day.git     # GitHub 镜像：git@github.com:hehefys/Goodmorning.git
cd good-morning-every-day/goodmorning-alarm
# 需要 JDK 17 + Android SDK 35（Windows 用 gradlew.bat，别在 Git Bash 直跑 ./gradlew）
./gradlew testDebugUnitTest      # 106 条单测，全绿再动手
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

装机后首次使用：
1. 按 App 内「权限引导」完成 5 项：通知、精确闹钟、自启动、省电策略「无限制」、全屏显示通知；最近任务里把 App 上锁（防误清后台/强停）。
2. 设置 → 数据源 → 打开 **本机直抓（WebView）**；到 **设置 → 关于 → WebView 抓取测试（PoC）** 用**专用小号**登录一次抖音（手机号验证码）。
3. 页面顶部显示「登录态：已登录（cookie N 字符，含 sessionid_ss）」、点「重载主页」看到 `HTTP=200 bytes≈1.3MB` 即成功。
4. 回设置页点「立即同步」：绿色成功 + 当天日期文件名（如 `12月22日.mp4`）；主页显示「今日内容 已就绪」。

---

## 2. 当前系统行为（2.3.x 定稿，2.3.1 修复）

### 2.1 数据源：App 内 WebView 直抓（无服务器）
- `network/WebViewFeedFetcher.kt`：App 进程内系统 WebView 加载 `https://www.douyin.com/user/{secUid}`，
  通过 `WebViewCompat.addDocumentStartJavaScript` 注入 hook 劫持 XHR/fetch，命中
  `/aweme/v1/web/aweme/post/` 时把响应文本经 `@JavascriptInterface` 回传。**请求由 Chromium 自己发出**（无 OkHttp 重放）。
- `network/DouyinFeedMapper.kt`：校验 `status_code`、`author.sec_uid`、取 play 地址、`create_time` → 毫秒，映射成 `VideoItem`。
- 登录态存在 App 的 WebView Cookie 存储，与「WebView 抓取测试」页共用；有效约 2~3 周。
- 旧方案 `dyproxy/`（Node.js + Playwright 住宅代理）仅作历史保留，App 当前**不依赖**；设置页 RSSHub 地址仅在关闭「本机直抓」时才走。

### 2.2 内容日期（选片与命名口径）
- **内容日期** = 视频开头语音「今天是 X 月 X 日」对应的自然日，由发布时间推导（`TimeUtils.contentDate`）：
  - 本地发布 00:00–04:59 → 内容日期 = 发布当天；
  - 其它时间（博主通常 23:00–23:28 发次日早安）→ 内容日期 = 发布日 + 1 天；未知（≤0）视为不命中。
- 下载文件名 = `M月d日.mp4`（`TimeUtils.contentDateLabel`，如 `12月22日.mp4`）；重名时追加 id 尾号避让。
- 同步状态的显示值（绿色「成功」徽章后）= 最新可播缓存对应的「内容日期.mp4」。

### 2.3 定时同步：两档精确闹钟 + ±5 分钟确定性抖动 + 每次只 1 条
- `SyncScheduler` 用精确闹钟：**首选 `setAlarmClock`**（与每日闹钟同通道，Doze 准点唤醒；2026-12-23 整夜实测 `setExactAndAllowWhileIdle` 的 03:00 档被拖到 08:30 后改）；失败回退 `setExactAndAllowWhileIdle`，无精确权限降级 `setAndAllowWhileIdle`。**不用 WorkManager 定时**（Doze 下曾被拖到 08:30）。
- 两档：
  - **00:10 档（slot=0）**：先清空旧缓存再抓（`SyncEngine.sync(clearBefore = true)`）；抓取失败本地即为空 → 早上走空音频分支；
  - **03:00 档（slot=1）**：`syncIfNoTodayContent()` —— 本地已有「内容日期==今天且文件存在」的视频则跳过不联网，没有才抓。
- 每档实际时刻带 ±5 分钟抖动（`TimeUtils.syncFireAt` / `nextSyncFire`，由 `"日期#slot".hashCode()` 确定性取 −5..−1 / +1..+5 分钟，排除 0）：
  00:10 档落在 00:05–00:15，03:00 档落在 02:55–03:05；同一天同一档重复调度结果一致，不漂移；跨日不同。
- 每次只下载并保留最新 **1 条**（`Constants.CACHE_KEEP_COUNT = 1`；`CacheCleaner.clean()` 保留最新 1 条、清理其余记录与文件）。
- 到点由 `AlarmReceiver.handleSync` 处理：`goAsync` + IO 协程 + 3 分钟 `PARTIAL_WAKE_LOCK`；**到点先 `scheduleNext` 续期下一档**（即使本次被广播超时掐掉，下一档已排上），结束时再覆盖一次（幂等）。
- 进程启动自检（`GoodMorningApp`）、开机/改系统时间（`BootReceiver`）、响铃停止（`AlarmService.handleStop`）都会调用 `scheduleNext` 补排。

### 2.4 响铃：不联网，直接播缓存
- `AlarmService.selectAndPlay()` 只读本地缓存（已删除响铃现场抓取/轻量同步、Doze 判断、`syncTopN`）。
- `SelectionPolicy.select(playable, today)` 只返回两种结果：
  - `TODAY`：内容日期 == 今天 → 播当天视频（副音频衬托 → 主音频 → 可重播，沿用原链路）；
  - `EMPTY`：没有今天内容 → `startSilenceMain()`：
    - 主音频 = `assets/empty_30s.wav`（30 秒静音，首次使用释放到 `filesDir/empty_30s.wav`，`loop = REPEAT_MODE_ONE`）；
    - 副音频按用户设置循环播放（`loop = true`），**用户只听到副音频**；通知标题「今日内容未就绪」，灵动岛/超级岛/锁屏暂停=停止整场沿用原逻辑；
    - 若未启用副音频（或副音频起播失败/中途出错）→ `playFallback()` 系统铃声兜底，绝不哑火。
- 不限时阶段主音频 30s 静音循环永不结束 → 不会触发 `onMainEnded` 重播/收尾；用户停止/贪睡由现有 `handleStop/handleSnooze` 负责。
- 每日 08:30（用户设置时间）闹钟仍走 `AlarmScheduler.setAlarmClock`（状态栏闹钟图标、精确唤醒），看门狗 8s + 四级兜底不变。

### 2.5 提醒与状态
- `SyncNotifier`：
  - 定时同步失败（网络/登录态/解析为空）→ 静默低优先级通知「今日视频同步失败」，正文含档位与错误码，点通知打开 MainActivity 并**自动跳到 WebView 抓取测试页**；
  - 03:00 档跑完仍无今天内容 → 「今日内容尚未就绪」通知（也可能是博主当天还没发）；
  - 今日内容就绪 / 03:00 跳过 → 清除旧提醒；00:10 成功但博主还没发（正常）→ 不打扰，等 03:00。
  - 通知入口链路：`SyncNotifier` 带 `EXTRA_OPEN_WEB_PROBE` → `MainActivity`（onCreate/onNewIntent）→ `AppNavHost(openWebProbeRequest)` → `LaunchedEffect` 跳 `Routes.WEB_PROBE`。
- `TodayContentEvaluator.of(videos, today)` → `TodayContentState(ready, todayLabel, latestLabel, playableCount)`；
  `MainViewModel` / `SettingsViewModel` 订阅 `repository.cachedVideos()` 计算并透出：
  - 主页状态卡、设置页同步状态下方各一行「今日内容」：绿色「已就绪 · 12月22日.mp4」；红色「未就绪 · 缓存为 12月21日.mp4（响铃只播副音频）」或「未就绪 · 暂无缓存（响铃只播副音频）」。
  - 「已缓存 N 条视频」只统计本地文件存在的可播条目。

### 2.6 2.3.1 可靠性修复（2026-12-22 晚，按 `docs/MODIFICATION-PLAN-V2.3.md` 执行）
- **兜底不再被看门狗切蜂鸣**：`playFallback()`/`playToneFallback()` 统一置 `fallbackEngaged` 并 `cancelWatchdog()`；系统铃声已在播时忽略重复兜底；无当天内容分支兜底会刷新通知为「今日内容未就绪」。
- **次日每日闹钟双保险**：`selectAndPlay()` 起播前就 `scheduleNextDaily`（响铃开始即续期，不必等 `handleStop` 渐弱回调）；`handleStop` 用 `readSettingsOrLast()` 带超时读设置。
- **看门狗投递**：`scheduleWatchdog()` 改 `setAlarmClock` 优先（失败回退 `setExactAndAllowWhileIdle` → `setAndAllowWhileIdle`），避免深度 Doze 下看门狗迟到。
- **2.3.2 追加**：两档定时同步 `SyncScheduler` 同样首选 `setAlarmClock`（整夜实测 `setExactAndAllowWhileIdle` 02:55 被拖到 08:30 后拍板）；未加「系统闹钟音量过低」提示。
- **WebView 抓取**：`pending` volatile；主文档 `onReceivedError` 快速失败；`onRenderProcessGone` 销毁 WebView 并自动重建；JS 桥先过 `DouyinFeedMapper.isUsableFeedResponse()`（忽略空/无效响应）；超时与抓完都 `stopLoading`。
- **下载**：`downloadClient.callTimeout(45s)`；`VideoDownloader` 改可取消 `suspend`（取消即 `call.cancel()` + 删 `.part`），所有异常清 `.part`。
- **定时同步执行**：`handleSync` 到点按 `now+60s` 续期下一档（防提前投递双跑）；同步任务 50s 总超时，超时发失败提醒且 `finally` 仍续期/放锁/finish。
- **状态/通知/测试页**：同步失败显示失败时间（`TimeUtils.syncDisplayValue`）而非旧文件名；失败分支 `availableCount` 取真实可播数；手动同步/Worker 成功后清旧提醒；WebProbe 等读出当前博主 `secUid` 再创建并加载 WebView。
- **Lint 清零**：`lintDebug` 0 Error（14 Warning 为依赖/清单/图标等低风险项）；`AlarmService` 通知增加 `POST_NOTIFICATIONS` 检查；`AlarmPlayer` 加 `@OptIn(UnstableApi::class)`。

---

## 3. 代码地图

| 路径（`app/src/main/java/com/goodmorning/alarm/`） | 职责 |
|---|---|
| `GoodMorningApp.kt` / `MainActivity.kt` | Application（通知渠道、启动自检：重排每日闹钟 + 同步闹钟）/ 单 Activity + 通知跳转标记 |
| `alarm/AlarmScheduler.kt` | 每日闹钟 `setAlarmClock`、贪睡、看门狗（`setExactAndAllowWhileIdle`）；`canScheduleExact()` |
| `alarm/AlarmReceiver.kt` | 到点分发：`ACTION_RING`（去重+持锁+启动 AlarmService）、`ACTION_RING_WATCHDOG`、`ACTION_SYNC`（00:10/03:00 定时同步 + 结果提醒） |
| `alarm/BootReceiver.kt` | 开机/QUICKBOOT/TIME_SET → 恢复每日闹钟 + `SyncScheduler.scheduleNext` |
| `alarm/SelectionPolicy.kt` | 按内容日期选片：`TODAY` / `EMPTY` |
| `alarm/RingGuard.kt` / `RingWakeLock.kt` | 到点去重水位 / 响铃唤醒锁 |
| `sync/SyncScheduler.kt` | 两档同步精确闹钟注册（`nextSyncFire` 抖动）、`syncNow`（WorkManager 手动） |
| `sync/SyncEngine.kt` | 全量同步（`sync(clearBefore)`）、`syncIfNoTodayContent()`、`hasTodayContent()`；`syncMutex` 串行；内容日期文件名；换博主清缓存；脏数据护栏；`finish` 写同步状态（显示值=内容日期文件名） |
| `sync/SyncNotifier.kt` | 同步失败/今日未就绪通知（点开跳抓取测试页） |
| `sync/SyncWorker.kt` | WorkManager 手动同步 worker（发结果通知） |
| `network/WebViewFeedFetcher.kt` | WebView JS 注入直抓 feed（`addDocumentStartJavaScript` + `@JavascriptInterface`，30s 超时，Mutex 串行） |
| `network/DouyinFeedMapper.kt` / `FeedModels.kt` | 抖音 JSON → `VideoItem` 映射与校验 |
| `network/VideoDownloader.kt` / `Http.kt` / `RssFeedParser.kt` | 下载（`.part` + Content-Length + `ftyp` 魔数校验 + 原子改名）/ OkHttp / 旧 RSS 解析 |
| `playback/AlarmService.kt` | 响铃前台服务：选片→衬托→主音频/空音频占位→停止/贪睡/暂停→通知与媒体会话→兜底（≈1500 行，改动前先读关键方法注释） |
| `playback/AlarmPlayer.kt` | 主/副双 ExoPlayer（USAGE_ALARM）、渐强、`playFile(loop)`、副音频裁剪/压低/恢复 |
| `data/db/*` | Room（`videos`、`playback_logs`）；`VideoEntity(id,title,publishTimeMillis,publishDate,pageUrl,videoUrl,localPath,fileSize,downloadedAt)` |
| `data/prefs/*` | DataStore `Settings`（含 `localWebViewFetch`）/ `SettingsRepository`（`lastSyncAt` 存内容日期文件名） |
| `data/repo/*` | `VideoRepository`（`playableVideos`/`cachedVideos`/`logPlayback`）、`CacheCleaner`、`TodayContentState.kt`、`BloggerValidator` |
| `ui/main/*` `ui/settings/*` | 主页/设置页 Compose + ViewModel（含今日内容状态） |
| `ui/probe/WebProbeScreen.kt` | 「WebView 抓取测试（PoC）」页：WebView 桌面 UA、登录态、feedSummary、重载/刷新/清除登录态按钮 |
| `ui/navigation/AppNavHost.kt` | 路由：main/settings/permissionGuide/usageGuide/webProbe + `openWebProbeRequest` 自动跳转 |
| `util/Constants.kt` | 所有常量：同步档位/抖动/缓存条数/空音频/ACTION/通知 id/资源版本号等（改动版本号须同步 `app/build.gradle.kts`） |
| `util/TimeUtils.kt` | 本地日期、`nextDailyAt`、`contentDate/contentDateLabel`、`nextSyncAt`（无抖动基准）、`syncFireAt/nextSyncFire` |
| `app/src/main/assets/empty_30s.wav` | 空音频占位（8kHz/16bit/单声道/30s，480,044B；由 Python `wave` 生成；环境无 ffmpeg） |
| `app/src/test/` | 7 个测试类 106 条：SelectionPolicy / TimeUtils / Constants / DouyinFeedMapper / RssFeedParser / BloggerValidator / TodayContentEvaluator |

---

## 4. 真机调试与运维

### 4.1 adb / 日志
- 日志文件：App 私有目录 `files/logs/gma-YYYY-MM-DD.log`（保留 7 天）；设置 → 导出运行日志可多选打包导出。
- adb 读日志（Git Bash）：
  ```bash
  export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'
  adb exec-out run-as com.goodmorning.alarm cat files/logs/gma-2026-12-23.log | tail -n 40
  ```
- 查已注册闹钟：
  ```bash
  adb shell "dumpsys alarm | grep -A 2 'action.SYNC' | head -6"   # 期望 origWhen 在 00:05–00:15 / 02:55–03:05，window=0 exactAllowReason=policy_permission
  ```
- 关键日志关键字：
  - 同步：`已调度下一次同步：…（00:10 直接抓，±5 分钟抖动…）`、`00:10 档：已先清空旧缓存…`、`下载完成 12月23日.mp4`、`同步结束 ok=true … 显示=12月23日.mp4`、`03:00 档：本地已有今天…跳过抓取`
  - 响铃：`选片命中「…」，主音频起播` 或 `无当天内容 → 空音频占位，仅副音频出声`、`停止本次响铃（handleStop，渐弱收尾）`
- 调试注意：本机数据线 USB 偶发掉线（`adb: device not found`），`adb kill-server && adb start-server` 重连即可；`screencap` 用 `/sdcard` 中转；`input tap` 需开发者选项「USB 调试（安全设置）」开启。

### 4.2 登录态过期（最常见运维）
1. 收到「今日视频同步失败」/「今日内容尚未就绪」通知 → 点通知；或手动 设置 → 关于 → **WebView 抓取测试（PoC）**。
2. 顶部「登录态」显示「无 cookie（未登录）」或「cookie N 字符，未见 sessionid_ss」→ 在页面里点抖音右上角「登录」用**专用小号**登录（不要用主号）。
3. 点「重载主页」→ feedSummary 显示 `HTTP=200 bytes≈1.3MB`、日志 `feed 响应（JS 桥）：chars=…`。
4. 页面卡住/不弹登录 → 点「清除登录态」后重新登录。
5. 回设置页「立即同步」验证：成功 + 当天 `M月d日.mp4`；主页今日内容「已就绪」。
- **不需要**手工改 `.env` / Cookie 文件（那些不属于 App 当前链路）。长期未登录再登录即可，2~3 周一次。

### 4.3 常见故障速查
| 现象 | 先看 | 处理 |
|---|---|---|
| 同步失败 `NETWORK: WebView 抓取超时…` | 是否未登录/登录态过期 | 4.2 重登 |
| `EMPTY:` / `PARSE:` | 登录态、博主 sec_uid、抖音返回体 | 重登；确认当前博主正确 |
| 早上只响副音频/系统铃声 | 日志 `无当天内容 → 空音频占位`、`03:00 档` | 看 00:15/02:55 同步日志；重登或等博主发布 |
| 闹钟不响 | `dumpsys alarm` 是否有 RING；最近任务是否被清（强停会清空全部闹钟） | 权限 5 项 + 最近任务上锁；重新打开 App 触发自检重排 |
| 同步时间看起来不整点 | 正常：±5 分钟确定性抖动（12-23 00:15/02:55、12-24 00:05/02:56…） | 无需处理 |
| 设置页不显示已就绪 | 缓存里内容日期不是今天 | 点立即同步或等 00:15/02:55；查看通知 |

---

## 5. 已验证记录（2026-12-22 真机，commit 358b495 前）
- 安装 75.6MB APK；`dumpsys alarm`：SYNC 闹钟 `2026-12-23 00:15:00`（+5 抖动，window=0 exactAllowReason=policy_permission）、每日 RING `08:30`。
- 测试响铃（旧缓存 12-21 23:28 发布 → 内容日期 12-22）命中 `TODAY` 正常播放；停止正常。
- 清缓存后测试响铃：`候选 0 条` → `副音频已启动（循环）` → `开始播放：…/files/empty_30s.wav（渐强=false，循环=true）` → `无当天内容 → 空音频占位，仅副音频出声（…mp3）`；停止正常。
- 手动「立即同步」（WebView 直抓）：下载 `12月22日.mp4`(4.1MB)/`12月21日.mp4`/`12月20日.mp4`；日志 `同步结束 ok=true 可用=3 显示=12月22日.mp4`；主屏显示「成功 12月22日.mp4」「今日内容 已就绪 · 12月22日.mp4」。
- 通知跳转：`adb shell am start -n com.goodmorning.alarm/.MainActivity --ez open_web_probe true` 实测直达 WebView 抓取测试页（已登录，cookie 6241 字符）。
- 单测 102/0/0；版本号 2.3.0 已同步 `Constants.APP_VERSION` 与 `app/build.gradle.kts`。
- **2.3.1（2026-12-22 晚）构建验证**：单测 **106/106**（新增 4 条）；`lintDebug` **0 Error / 14 Warning**；`assembleDebug` 成功（68,096,143B）；版本 `2.3.1 / versionCode 20301`。当晚手机未连接，真机验收见 §6.2。
- **2.3.2（2026-12-23 午间）构建与真机验证**：两档定时同步改 `setAlarmClock` 后重新构建，单测 **106/106**、`lintDebug` **0 Error / 14 Warning**、`assembleDebug` 成功（68,096,143B）；`adb install -r` 成功，`dumpsys package` 显示 `versionName=2.3.2`（versionCode 20302）。启动自检日志：`已调度下一次同步：12-24 00:05（00:10 直接抓，±5 分钟抖动，setAlarmClock）`；`dumpsys alarm` 中 SYNC 闹钟 `origWhen=2026-12-24 00:05:00 window=0 flags=0x3`（即 `setAlarmClock` 通道）。缓存为 `12月23日.mp4`（当日 00:15 档下载）。按用户要求未加「系统闹钟音量过低」提示。

## 6. 尚未验证 / 待办（接手优先看）
1. **整夜 Doze 结果（2026-12-23 实测，手机当时为 2.3.0）**：`00:15` 档准时、成功只下载 `12月23日.mp4`（5769KB、留 1 条）；但 `02:55` 档被深度 Doze 拖到 `08:30:00.508`（已有今日内容 → 跳过，无重复请求）。已据此把两档改 `setAlarmClock`（2.3.2，已装机）。**待 12-24 凌晨确认**：新通道下 `00:05`、`02:56` 是否准点。
2. **2.3.1/2.3.2 真机验收清单**（手机连上后按 `MODIFICATION-PLAN-V2.3.md` §验收标准，2.3.1 后未逐项验）：
   - 清缓存 + 关副音频 → 测试响铃 → 系统铃声持续 >15s，**不再 8s 切蜂鸣**（看门狗日志不再出现「起播看门狗触发」）；
   - 正常响铃开始后立刻强杀进程 → `dumpsys alarm` 仍见次日 `ACTION_RING`；
   - 断网点「立即同步」→ 数秒内快速返回 `NETWORK:`（不再卡满 30s），UI 显示 `失败 MM-dd HH:mm`；
   - 联网恢复同步成功 → 旧「今日视频同步失败」通知自动清除，缓存裁到 1 条；
   - 换博主后打开「WebView 抓取测试」→ 首次直接加载新博主主页。
3. **失败通知实机触发**：逻辑已接通但未真正制造失败验证样式/点击；可清登录态 → 手动同步验证。
4. **手动同步把缓存从 3 条裁成 1 条**：逻辑已由 `CACHE_KEEP_COUNT=1` + `CacheCleaner` 保证；真机 00:15 档已验证「只下载 1 条、保留 1 条」，手动按钮点击未复测。
5. **音量注意（非缺陷）**：2026-12-23 09:30 闹钟实际准时完整播放，只是当时系统闹钟音量仅 4/15（副音频 33% × 渐强 30% 起）没叫醒人；App 按用户要求不加低音量提示，使用前请确保系统闹钟音量调高（建议 12+/15）。
6. 明确暂缓：03:00 失败后再补抓一次；副音频单轮时长 < 主音频时长时主音频被反复打断（已知边界）；`ARCHITECTURE.md`/`PRD.md`/`MAINTENANCE.md` 仍停留在 2.2.x 时代（以本文为准）。

## 7. 安全与仓库卫生
- **绝不提交**：`goodmorning-alarm/dyproxy/.env`（Cookie/密钥）、`douyin_cookie_new.env`、`local.properties`、任何抓包 Cookie 文件、个人 VM 密码。`.gitignore` 已排除前两类与 local.properties；提交前用 `git status` 确认。
- 仓库里**没有**任何线上可用 Cookie；新接手者自备抖音**专用小号**在 App 内登录即可。
- 历史文档/日志中的 IP 已脱敏为 `<旧云服务器IP>` 等；旧 dyproxy VM（本地 VMware）与旧云服务器已到期/不再使用，如需旧方案按 `dyproxy/README.md`、`DEPLOY.md` 重新部署，`.env.example` 有模板。
- 交接附件（含 `app-debug-2.3.1.apk`、手机运行日志样本、界面截图，**不含任何 Cookie/env/密钥**）已随仓库保存在 `docs/handoff/Goodmorning-v2.3.1-交接附件.zip`（约 19MB），同目录 `交接附件说明.md` 为清单；原工作区 `handoff/` 留有同一份解包文件。**当前代码为 2.3.2**（相对 2.3.1 仅 `SyncScheduler` 改 `setAlarmClock` + 版本号/文档），未另打附件包，重跑 `gradlew.bat assembleDebug` 即可得到 2.3.2 APK（手机已装）。`docs/dev-log/` 保留脱敏后的 2026-12-20 / 2026-12-22 开发日志。
- 修复计划与执行记录：`docs/MODIFICATION-PLAN-V2.3.md`（2.3.1 已按计划全部实施，文末附执行结果）。

## 8. 修改记录去哪看
- `git log --oneline`：58+ 提交，最近 12 月提交说明含设计动机；`git show <hash>` 看单次改动。
- `goodmorning-alarm/CHANGELOG.md`：版本级变更（2.3.0 汇总 12-20～12-22 全部改动 + 2.3.1 修复，均附 commit hash）。
- `goodmorning-alarm/docs/dev-log/2026-12-20.md`、`2026-12-22.md`：逐小时调试/事故/验证细节（原 `.workbuddy/memory`，已脱敏归档）。
- `docs/QA-REPORT*.md`：历史上的日志取证与根因分析（R1/R2/R3）。
