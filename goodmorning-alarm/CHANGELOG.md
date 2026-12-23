# 更新日志（CHANGELOG）

本文档记录「每日早安」闹钟 App 各版本变更。版本号遵循 `主版本.次版本.修订`。

---

## 2.3.2 — 2026-12-23 午间 · 两档定时同步改 `setAlarmClock`（整夜 Doze 实测后拍板）

> 2026-12-23 首次整夜真机结果（当时手机装的仍是 2.3.0）：
> - `00:15` 档（00:10±5）**准时触发**，成功清缓存并只下载 `12月23日.mp4`（5769KB，保留 1 条）；
> - 但 `02:55` 的 03:00 档**被深度 Doze 拖到 `08:30:00.508`** 才触发（与每日闹钟同时醒来）——好在判定「已有今天内容」直接跳过，没有重复下载；若 00:15 失败，03:00 兜底就会拖到 8:30 形同虚设。
> - 同日 09:30 闹钟实际准时触发、完整播放并正常停止（问题仅是系统闹钟音量仅 4/15）；不涉及代码缺陷。

### 变更
- 按 `docs/MODIFICATION-PLAN-V2.3.md` §1.3 的决策：`SyncScheduler.scheduleNext` 两档定时同步
  **首选 `setAlarmClock`**（与每日闹钟同系统通道，Doze 下准点唤醒）→ 失败回退 `setExactAndAllowWhileIdle` → `setAndAllowWhileIdle`。
  主每日闹钟本身已是 `setAlarmClock`，状态栏闹钟图标原本常驻，不增加额外可见变化。
- **未加入**「系统闹钟音量过低，建议调高」提示（用户明确不需要）。
- 版本 `2.3.1 → 2.3.2`（`versionCode 20302`）；单测 106/106、`lintDebug` 0 Error / 14 Warning、`assembleDebug` 成功；已装机实测。

### 验证
- 装机 2.3.2 后启动自检：日志 `已调度下一次同步：12-24 00:05（00:10 直接抓，±5 分钟抖动，setAlarmClock）`；
  `dumpsys alarm` 中 SYNC 闹钟 `origWhen=2026-12-24 00:05:00`、`window=0`、`flags=0x3`（与 setAlarmClock 每日闹钟一致）。
- 代码与文档提交：`08fd063`（`SyncScheduler.kt`、`Constants.kt`、`app/build.gradle.kts`、`CHANGELOG.md`、`HANDOFF.md`、`README.md`、`使用说明书.md`）。
- 待 12-24 凌晨真机确认：`00:05`、`02:56`（+ 抖动）两档在深度 Doze 下准点触发（setAlarmClock 通道）。

---

## 2.3.1 — 2026-12-22 晚 · 按《MODIFICATION-PLAN-V2.3》修复响铃保底/同步稳健性/Lint 清零

> 依据 `docs/MODIFICATION-PLAN-V2.3.md`（批次 1 → 3 → 2）实施；版本 `2.3.0 → 2.3.1`（`versionCode 20301`）。
> 单测 **106/106**、`lintDebug` **0 Error**（Warning 22 → 14）、`assembleDebug` 成功。

### 批次 1：响铃保底与自续期
- **看门狗 8 秒误切蜂鸣（1.1）**：`playFallback()` 成功启动系统铃声、`playToneFallback()` 启动蜂鸣时统一置 `fallbackEngaged = true` 并 `cancelWatchdog()`；兜底铃声已在播放时忽略重复兜底（不再二次进入 → 降级 `ToneGenerator`）；无当天内容分支进入兜底时同步把通知刷新为「今日内容未就绪」文案（`fallbackNoToday()`）。
- **次日每日闹钟「响铃开始即续期」（1.2 / R3 P0-3）**：`selectAndPlay()` 读完设置、起播前即调用 `alarmScheduler.scheduleNextDaily(...)`（与 `handleStop` 内续期幂等；`nextDailyAt` 严格未来会排到次日）；`handleStop()` 的收尾读设置改用带超时的 `readSettingsOrLast()`，`fadeOutThen` 不再被读盘挂起拖住。
- **看门狗改 `setAlarmClock`（1.3）**：`AlarmScheduler.scheduleWatchdog()` 优先 `setAlarmClock`（正常起播后立即撤掉，仅短暂闪现图标）→ 失败回退 `setExactAndAllowWhileIdle` → `setAndAllowWhileIdle`；避开 R3 中深度 Doze 迟到 15~28 分钟。
- 定时同步两档（00:10±5 / 03:00±5）**暂保持** `setExactAndAllowWhileIdle`，按计划等 `2026-12-23` 首次整夜真机日志再决定是否升级。

### 批次 2：同步与抓取稳健性
- **WebViewFeedFetcher（2.1）**：`pending` 加 `@Volatile`；补齐 `onReceivedError`（仅主文档 → 立即失败并 `stopLoading`，不再白等 30s）与 `onRenderProcessGone`（销毁并置空单例 WebView、立即失败、返回 `true` 防崩溃，下次自动重建）；`onBridgeFeed` 先经 `DouyinFeedMapper.isUsableFeedResponse()` 过滤（仅当 JSON 对象、`status_code` 为 0/缺失、`aweme_list` 非空才接受），忽略前置空/无效响应，日志带 `status_code`（`peekStatusCode`）；超时与成功后统一 `stopLoading`。
- **下载超时与 `.part` 清理（2.2）**：`Http.downloadClient` 增 `callTimeout(45s)`（`readTimeout` 120→60s）；`VideoDownloader.download()` 改为 `suspend`（OkHttp `enqueue` + `suspendCancellableCoroutine`，协程取消即 `call.cancel()` 并删 `.part`，任何异常都清理 `.part`）。
- **定时同步任务收口（2.3）**：`SyncScheduler.scheduleNext(context, after)` 支持基准时刻，`AlarmReceiver.handleSync` 到点先续期下一档时传 `now + 60s`（系统提前数秒投递也不会把当前档排回来双跑）；同步任务套 `withTimeoutOrNull(50s)` 总时限，超时发失败提醒并继续 `finally` 收尾（50s 而非 90s：系统后台广播约 60s 上限，留 10s 给续期/放锁/finish）。
- `SyncEngine` 下载调用适配 suspend 下载器。

### 批次 3：Lint 清零与体验一致性
- **Lint 10 Error → 0（3.1）**：`AlarmService.notifyRinging()` 统一在 API 33+ 检查 `POST_NOTIFICATIONS` 后 `notify`（清 2 个 `MissingPermission`）；`AlarmPlayer` 类加 `@androidx.annotation.OptIn(UnstableApi::class)`（清 8 个 `UnsafeOptInUsageError`）；顺手清 3 个 `ObsoleteSdkInt`（minSdk 29 下多余的 `SDK_INT >= Q/O` 判断）与 2 个 `ConstantLocale`（`TimeUtils` / `AppLogger` 用 `Locale.US`）。
- **WebProbeScreen 初始竞态（3.2）**：`targetUrl` 初始为空串，等 `LaunchedEffect` 读出当前博主 `secUid` 后才创建并加载 WebView；换博主后首次打开不再先加载默认博主（`刷新当前页/清除登录态` 行为不变）。
- **同步状态与通知（3.3）**：新增 `TimeUtils.syncDisplayValue(ok, newestContentLabel)`——成功显示最新内容文件名、失败显示失败时间（不再出现「失败 12月21日.mp4」）；`SyncEngine` 失败分支 `availableCount` 改为真实可播条数；`SettingsViewModel.syncNow()` 与 `SyncWorker.doWork()` 同步成功且今日内容已就绪时调用 `SyncNotifier.clear()` 清旧提醒。

### 测试与验证
- 新增单测 4 条（共 **106**）：`TimeUtilsTest`（`syncDisplayValue`、提前投递 +60s 缓冲跳过当前档）；`DouyinFeedMapperTest`（`isUsableFeedResponse`、`peekStatusCode`）。
- 真机验收清单（计划书 §验收标准）待手机连接后执行：清缓存+关副音频响铃 15s 不切蜂鸣；响铃开始强杀仍见次日 `ACTION_RING`；断网快速失败；成功清通知；切博主 WebProbe 首载正确；整夜 `00:10±5` / `03:00±5` 真机日志。
- 文档：`docs/MODIFICATION-PLAN-V2.3.md` 随仓库入库（末尾附执行结果）；`docs/HANDOFF.md` 更新到 2.3.1。

---

## 2.3.0 — 2026-12-22 · 无服务器 WebView 直抓 + 两档精确闹钟同步 + 响铃不联网（交接基线）

> 覆盖 2026-12-20 ~ 12-22 全部改动（`b387f55` … `358b495`）；完整决策与验证记录见 `docs/dev-log/2026-12-20.md`、`docs/dev-log/2026-12-22.md`，接手先读 `docs/HANDOFF.md`。
> 版本号 `2.2.2 → 2.3.0`（`versionName 2.3.0` / `versionCode 20300`，`Constants.APP_VERSION` 同步）。

### 新增：App 内 WebView 直抓数据源（不再依赖服务器，用于应对抖音机房 IP 风控）
- `ui/probe/WebProbeScreen.kt`（`05176ac`）：设置 → 关于 →「WebView 抓取测试（PoC）」页，页面内登录、查看登录态/feed 摘要、重载/刷新/清除登录态。
- `network/WebViewFeedFetcher.kt` + `network/DouyinFeedMapper.kt`（`d6855fe`）：App 进程内系统 WebView 加载博主主页并抓 `/aweme/v1/web/aweme/post/`，映射为 `VideoItem`；设置页新增「本机直抓（WebView）」开关（`localWebViewFetch`）。
- 抓取方式改 **JS 注入读响应**（`6178511`）：`WebViewCompat.addDocumentStartJavaScript` 注入 XHR/fetch hook（不支持则回退页面回调注入），响应经 `@JavascriptInterface` 回传；请求完全由 Chromium 自己发出（无 OkHttp 重放），登录态与抓取测试页共用 WebView Cookie。
- `dyproxy` 新增 `USER_DATA_DIR` 持久档案模式（`b387f55`），仅作可选历史方案保留；App 2.3.0 默认不依赖 dyproxy/RSSHub。

### 定时同步：三档 WorkManager → 两档 AlarmManager 精确闹钟（`1e47fb8`）
- 废弃 05:30 / 12:00 / 21:00 三档（`WorkManager` 在 Doze 下会被拖到 08:30，见 12-22 事故）。
- 改为两档精确闹钟（`setExactAndAllowWhileIdle`，无精确权限降级）：
  - **00:10 档**：先清空旧缓存再直接抓（`SyncEngine.sync(clearBefore = true)`）；失败时本地为空 → 响铃走空音频分支；
  - **03:00 档**：`syncIfNoTodayContent()`，本地已有「内容日期 == 今天」的可播视频则跳过（不联网），没有才抓。
- 到点**先续期下一档再执行**（`66276b9`）：即使本次广播任务超时被杀，03:00 那档也已排上；结束时再覆盖一次（幂等）。
- 每次只下载并保留最新 **1 条**（`Constants.CACHE_KEEP_COUNT 3 → 1`，`fa028cc`）：流量/请求降为约 1/3。
- 每档时刻加 **±5 分钟确定性抖动**（`fa028cc`、`ec7880c`）：偏移由「日期 + 档位」哈希取模，取 −5..−1 / +1..+5 分钟（排除 0，每天不落整点；00:10→00:05~00:15，03:00→02:55~03:05）；同一天同一档重复调度结果一致不漂移，跨日不同。
- `AlarmReceiver` 新增 `ACTION_SYNC` 处理（`goAsync` + IO 协程 + 3 分钟 `PARTIAL_WAKE_LOCK`）；`BootReceiver`/启动自检/响铃停止均补排（`scheduleNext`）。
- 同步互斥 `syncMutex` 保留，串行定时同步与手动同步。

### 内容日期与命名（`1e47fb8`）
- 新增 `TimeUtils.contentDate / contentDateLabel`：本地发布 00:00–04:59 → 内容日期 = 发布当天；其它时间 → 发布日 + 1 天（实测博主 23:00–23:28 发次日早安、凌晨 01:27 发当天内容）。
- 下载文件名改为「内容日期」：`M月d日.mp4`（如 `12月22日.mp4`），重名/占用时追加 aweme_id 尾号避让。
- 同步状态显示值（绿色「成功」徽章后）改为最新可播缓存对应的 `内容日期.mp4`。
- `SelectionPolicy` 重写：按内容日期选片，只返回 `TODAY` / `EMPTY`（不再 `CACHED` 播旧一期，也不再 `FALLBACK` 选片）。

### 响铃：不再联网检测；无当天内容走「空音频 + 仅副音频」（`1e47fb8`）
- `AlarmService.selectAndPlay()` 删除响铃现场同步两段（空缓存 8s 限时同步、无当天视频 12s 轻量同步）与 Doze 判断；同时移除 `SyncEngine.syncTopN`。
- 无当天内容（`EMPTY`）→ `startSilenceMain()`：主音频 = `assets/empty_30s.wav`（30 秒静音，循环，不会自然播完）；副音频按设置循环播放，用户只听到副音频；通知标题「今日内容未就绪」。
- 未启用副音频 / 副音频起播失败 / 空音频模式下副音频中断 → 系统铃声兜底，绝不哑火；`AlarmPlayer.playFile(loop = true)` 支持循环。
- 修复（`1d42bc5`）：重播第二轮起先以正常音量衬托 `ambientLeadSeconds` 再起播主音频（之前直接重播跳过衬托）；HyperOS 超级岛/锁屏「暂停」按钮改为停止整场（`MediaSession.onPause → handleStop`；必须保留 PLAY/PAUSE/PLAY_PAUSE/STOP/SEEK_TO actions，否则超级岛无按钮）。
- 修复（`f73bd58`）：08:30 事故——定时同步与响铃现场同步并发，全量同步先写入新片导致现场同步判「无新视频」，旧快照选片播了昨天；现场同步后置为无条件重读候选，并加 `syncMutex`（后续 1e47fb8 已删现场同步）。

### 状态显示与提醒（`358b495`）
- 新增 `data/repo/TodayContentState.kt`（`TodayContentEvaluator`）：主页状态卡与设置页新增「今日内容」行——绿色「已就绪 · 12月22日.mp4」；红色「未就绪 · 缓存为 …（响铃只播副音频）」/「未就绪 · 暂无缓存（响铃只播副音频）」；「已缓存 N 条视频」只计本地文件存在的可播条目。
- 新增 `sync/SyncNotifier.kt`：定时同步失败 → 静默通知「今日视频同步失败」；03:00 跑完仍无当天内容 → 「今日内容尚未就绪」；内容就绪/跳过 → 清旧提醒；00:10 成功但博主未发不打扰。点通知带 `EXTRA_OPEN_WEB_PROBE` → `MainActivity` → `AppNavHost` 直达「WebView 抓取测试」页重新登录。
- 清理：删 `VideoDao.latestDownloaded / latestDownloadedOnDate`、`VideoRepository.latestDownloaded / latestDownloadedOn`、`Constants.SOURCE_CACHED`。
- 文案：使用说明 `usage_s3_p2`、`usage_s5_q2` 等与 2.3.0 行为同步；`README.md`、`docs/使用说明书.md`、`docs/HANDOFF.md`、`docs/dev-log/` 同步更新。

### 测试与验证
- 单元测试：91 → **102 条**（SelectionPolicy 按内容日期重写；新增内容日期/跨月跨年、±5 抖动确定性、今日内容状态、Constants 等用例），全部通过。
- 真机（Redmi K80 Pro / HyperOS OS4.0.4.0，Android 17）验证：
  - `dumpsys alarm`：SYNC 精确闹钟 `2026-12-23 00:15`（+5 抖动，`window=0 exactAllowReason=policy_permission`）、每日 RING `08:30`；
  - 有当天内容测试响铃：命中 `12月22日.mp4` 正常起播/停止；
  - 清缓存后测试响铃：`候选 0 条` → `无当天内容 → 空音频占位，仅副音频出声`，`empty_30s.wav（循环=true）` + 副音频循环，停止正常；
  - 手动立即同步：下载 `12月22日.mp4` / `12月21日.mp4` / `12月20日.mp4`，日志 `同步结束 ok=true 可用=3 显示=12月22日.mp4`，主屏显示「今日内容 已就绪 · 12月22日.mp4」；
  - `am start ... --ez open_web_probe true` 实测直达 WebView 抓取测试页（已登录 cookie 6241 字符）。
- 待首夜验证：`2026-12-23 00:15 / 02:55` 首次真实 Doze 自动同步；失败通知实机触发；缓存从 3 条裁到 1 条真机复测（详见 HANDOFF §6）。
- 交接附件：`docs/handoff/Goodmorning-v2.3.0-交接附件.zip`（`app-debug-2.3.0.apk` + 手机日志样本 + 截图 + 说明，不含任何 Cookie/env/密钥）随文档入库。

---

## 2.2.2 — 2026-09-19 · 看门狗改为 Doze 可靠投递 + 修选片竞态双起播

> 依据 `gma-2026-09-19.log` 两份运行日志定位。2.2.1 的看门狗在**设备正常清醒时**有效，
> 但本轮日志暴露出它在真实使用场景（响铃中设备重新入睡）下形同虚设；
> 另外发现一处只在「暂停中又到点」才触发的双起播竞态。两者都不改变对外行为语义。

### 修复

**1. 起播看门狗迟到 13 分 48 秒 —— 协程 `delay()` 不唤醒 CPU**（`AlarmScheduler.scheduleWatchdog()`）

现象：09:00 闹钟到点，起播链路正常启动（日志有「起播准备完成」），但铃声实际
`09:13:48` 才响，**迟到 13 分 48 秒**。同一份日志里 45s 的网络总闸也被拖到同一时刻才执行
—— 两者的共同点是都挂在 `delay()` 上。

根因：2.2.1 引入的看门狗用协程 `delay(RING_WATCHDOG_MS)` 实现，而 `delay()` 底层是
Handler 定时，**CPU 睡眠时不唤醒**。到点起播后设备随即重新入睡，定时器被连进程一起冻住，
只有等到下一次系统唤醒（本例是 13 分 48 秒后）才补跑 —— 兜底比事故本身还晚，等于没有兜底。

修复：看门狗改由 **AlarmManager 主通道**投递。
- 新增 `AlarmScheduler.scheduleWatchdog(delayMs, gen)`：精确优先
  `setExactAndAllowWhileIdle`（Doze 下按点送达并唤醒 CPU），无精确权限时降级
  `setAndAllowWhileIdle`；返回 `false` 表示未取得精确投递，调用方保留协程兜底。
  刻意**不用 `setAlarmClock`** —— 那会在状态栏挂常驻闹钟图标，而看门狗对外应完全不可见。
- `ACTION_RING_WATCHDOG` 广播经 `AlarmReceiver` → `AlarmService`，与主闹钟共用
  `RingWakeLock` 唤醒链；Receiver 只负责唤醒与转交，**全部让位判据由服务裁决**。
- 协程 `delay` 降级为副通道并保留：设备清醒时它更早更准，且无精确闹钟权限时它是唯一兜底。
- 两条通道最终都进 `handleWatchdogFired(gen)`，靠 `EXTRA_SESSION_GEN` 场次比对天然幂等，
  谁先到谁生效，`fallbackEngaged` 保证兜底只发生一次。

**2. 看门狗不得制造「假闹钟」**

看门狗是**起播补救信号**，不是闹钟到点。若服务是被系统为送达该消息而重新拉起
（`ringingGuard` 为 false，无场在跑），或本场已停止/贪睡，必须干净退出：
- 场次不匹配 / 本场已结束 → `stopForegroundAndSelf()` 撤前台退出（否则留下撤不掉的前台通知）；
- 已出声（`mainStarted`）或副音频在播（衬托期属正常，不该判哑）→ 直接让位；
- 播放器创建失败时不再降级蜂鸣，同样撤前台退出 —— 在没有闹钟的时刻响起就是假闹钟。

**3. 选片竞态致「两次选片、两次起播」**（`AlarmService.selectAndPlay()` / `forceRestartSession()`）

现象：12:36 同一秒内出现两份副音频起播、两次选片、两条「开始播放」日志，声音互相覆盖。

根因：`forceRestartSession()`（测试键打断 / 暂停中又到点）只做了 `sessionSeq++` 让位，
但**选片链路横跨多个挂起点**（读设置、两级现场同步），旧协程醒来后照样会走到
`startMainWith()` 起播一次。

修复：双保险。
- `selectJob` 记录当前选片协程，重开新一场时先 `cancel()` —— 拦在挂起点；
- `startMainWith()` 前比对 `gen != sessionSeq` 并放弃起播 —— 拦「已越过挂起点」的残余。
  两条缺一不可：单靠取消拦不住已过挂起点的同步段，单靠比对则旧链路会白跑完整轮 IO。

### 变更

- 版本号 2.2.1 → 2.2.2（`versionCode` 20201 → 20202），
  `app/build.gradle.kts` 与 `Constants.APP_VERSION` 同步。

---

## 2.2.1 — 2026-09-18 · 响铃链路四修复（哑响铃 / 划掉不停播 / 主音频不播 / 暂停吞到点）

> 本轮 4 个提交全部集中在响铃链路（`playback/AlarmService.kt` + `util/Constants.kt`）。
> 起因是 2026-09-17 用户连续反馈「今天依旧没有响铃」——排查后发现是**三个独立缺陷叠加**，
> 其中最后一个（暂停吞到点）才是早上没响的真正根因，前两个则是防御性加固 + 各自的回归修复。

### 新增

- **暂停 10 分钟无操作自动收尾**：媒体卡「暂停」只静音、不结束响铃场，场一直挂着意味着
  前台服务 + 响铃通知 + 锁屏媒体卡全部驻留 —— 用户暂停后睡着，通知栏会挂一整天。
  现在按下暂停即开始倒计时，`Constants.PAUSE_TIMEOUT_MS`（10 分钟）内无操作则按「停止」
  完整收尾（撤通知、注册明天闹钟、补调度同步）。时长与 `RingWakeLock` 的兜底超时同量级，
  避免出现「唤醒锁已释放、响铃场还挂着」的中间态。
  继续播放 / 本场结束 / 服务销毁都会撤销该倒计时；暂停态下 `AlarmPlayer.stopWithFadeOut`
  走「未在播 → 立即停」分支，不存在渐弱回调不触发导致收尾卡住的风险。

### 修复

**1. 哑响铃 —— 响铃卫兵已置位却始终无声**（`e8890ce`）

现象：到点后日志停在「重复 ACTION_RING 到达，忽略（已在响铃）」，之后近一小时无任何播放日志。
服务自认为在响铃、实际没有任何声音，且后续到点全被当作重复忽略，**无法自愈**（11:11:50 点测试键
打印「测试键打断当前响铃」，反证 `ringingGuard` 一直是 `true`）。

根因：`onStartCommand` 中 `ringingGuard` CAS 置位后才 `launch` 起播协程，而该协程首个挂起点是
`settingsRepository.current()`（DataStore `flow.first()` 读盘）与 `repository.playableVideos()`
（Room，`withContext(Dispatchers.IO)`）。协程若静默挂起或被 `serviceScope.cancel()` 取消
（`CancellationException` 被 rethrow，既不触发 crashHandler 也不留日志），卫兵已置位 → 哑响铃。
放大器：兜底 `playFallback()` 内亦调用同一个 `settingsRepository.current()`，主链路与兜底链路一起哑掉。

修复：
- 新增**起播看门狗** `RING_WATCHDOG_MS`：卫兵置位后超时仍未出声 → 判定哑响铃 → 强制走兜底。
- 新增 `readSettingsOrLast()`：读设置加单步超时 `RING_STEP_TIMEOUT_MS`，超时退回上次成功值，
  无缓存则用默认值 —— 主起播与兜底两条链路都不再被同一个挂起点卡死。
- 补诊断日志：起播准备耗时、settings 是否超时、候选视频数。

**2. 划掉通知即停止响铃**（`c7e99a7`）

旧行为是「划掉后立即重建控制面板」（v2 起的有意设计，避免用户误划后失去停止入口）。
用户 2026-09-17 明确改选 **划掉 = 停止本次响铃**：语义更符合直觉（划掉 = 我不听了），
通知内仍保留显式的「停止 / 贪睡」按钮作为常规操作路径。

改动：`ACTION_REPOST_NOTIF` → `ACTION_NOTIF_DISMISSED`；`handleRepostNotification()` →
`handleNotifDismissed()`，逻辑由「重建通知」改为完整收尾 `handleStop()`（停副音频、主音频渐弱、
撤通知、注册明天闹钟、补调度同步）；顺带补上兜底通知此前缺失的 `setDeleteIntent`。

**3. 看门狗误判致主音频永不播放 + 系统铃声兜底在新系统失效**（`6b76854`）

上一修复（`e8890ce`）引入的回归叠加一个既有缺陷，用户反馈「现在主音频都不播放了」。
涉及三个缺陷：

- **看门狗判据错误**：原判据只认 `mainStarted`，但衬托期内「副音频在播、主音频未起」是
  **正常状态**（用户其实听得到声音）。衬托时长与看门狗同为 5s 时同时触发，看门狗抢跑。
  判据改为「**完全没有声音**」（新增 `isAmbientPlaying()`，副音频在播也算已出声），
  看门狗 5s → 8s（覆盖冷启动时副音频从「已启动」到真正出声的窗口）。
- **`fallbackEngaged` 保护性拦截过宽**：`startMain()` 里的 `if (fallbackEngaged) return`
  会让主音频被永久拦下 —— 整场只剩兜底。改为**不拦截**，而在主音频起播时显式
  `stopToneFallback()`：两者走不同音频通道，显式停掉兜底才是正确做法。
- **第三级兜底（系统默认闹钟铃声）在 Android 15+ 实为失效**：ExoPlayer 禁止直接读
  `content://settings/system/alarm_alert`，必然抛 `ERROR_CODE_IO_FILE_NOT_FOUND`，
  一路无声降到第四级蜂鸣。改用 `android.media.Ringtone`（`RingtoneManager.getRingtone()`
  + `Ringtone.play()`）绕开 ExoPlayer 限制；系统铃声纳入 `stopToneFallback()` 统一停音管理。

**4. 暂停吞掉后续到点 —— 09-17「闹钟没响」的真正根因**（`35d3112`）

现象：用户反馈「播放的时候是暂停的，这次播放的是上次暂停的地方，而且并没有播放，直接就是暂停」。

根因：媒体卡「暂停」（`handlePlayPause`）**只静音、不结束响铃场**，`ringingGuard` 仍为 `true`，
于是此后每一次真实到点都落进 `onStartCommand` 的「重复 ACTION_RING 到达，忽略（已在响铃）」
分支被吞掉。`handleStop` / `handleSnooze` 都会 `ringingGuard.set(false)`，**唯独「暂停」这条路径漏了**。

日志铁证（一个暂停场跨夜吞掉五次到点）：

```
09-16 19:23:04  媒体卡操作：暂停播放
09-16 19:24 / 19:25 / 19:28  到点 → 重复 ACTION_RING，忽略
09-17 10:00  到点 → 重复 ACTION_RING，忽略     ← 早上没响
09-17 11:07  到点 → 重复 ACTION_RING，忽略
09-17 11:11:50  测试键打断当前响铃              ← 手动打断才恢复
```

修复：`onStartCommand` 的 `else` 分支新增
`else if (mediaPaused) → forceRestartSession("上一场暂停中，新到点不得被吞")`。
语义澄清：**按「暂停」= 先静音这一声，不等于放弃后续闹钟。**
顺带 `forceRestartSession()` 增加 `reason` 参数（原日志硬编码「测试键打断当前响铃」，
从暂停路径调用会误报）。

用户感知的「接着上次暂停的位置播」：始终是同一个场，`resume()` 自然从暂停点继续；
新一场走 `forceRestartSession` → `player.stop()`（含 `clearMediaItems()`），位置会复位。

### 验收

2026-09-17 19:52 线上实测（安装新 APK 后，进程重启）：

```
19:51:13.981  媒体卡操作：暂停播放
19:52:00.016  到点已由 Receiver 完成去重，直接起播
19:52:00.017  上一场处于暂停态 → 新到点重开一场（暂停不得吞掉闹钟）    ← 修复生效
19:52:05.050  开始播放：file:///.../7686151774852210664.mp4（渐强）
19:52:05.055  选片命中「愿以后的白天有说有笑…」，主音频起播
```

同一次日志中四项改动均有对应验证点（暂停不吞到点 / 主音频恢复 / 看门狗 8s 判据 /
划掉即停止），用户确认「正常了」。

### 教训

- **看门狗的判据必须等价于「用户耳朵能听到」**，而不是某个内部标志位。
- **添加保护性拦截前须确认它不会把正常路径一并拦掉**（`fallbackEngaged` 回归）。
- 「暂停」在响铃场里是**静音**语义，不是**结束**语义；状态机里任何「只静音不结束」的分支
  都要检查响铃卫兵是否需要复位。

### 变更

- 版本号 2.2.0 → 2.2.1。**版本号判据（自本轮起明确）：小改（缺陷修复 + 小体验补全）升修订号
  `2.2.x`；新增可感知的大功能 / 行为面变化升次版本号 `2.x.0`。**
- `app/build.gradle.kts` 的 `versionName` 由 `1.0.0` 对齐至 `2.2.1`，`versionCode` 由 `1`
  改为 `20201`（规则 `主*10000 + 次*100 + 修订`）。此前该文件长期停留在 `1.0.0`，
  与设置页展示的 `Constants.APP_VERSION` 不一致 —— 系统「应用信息」里看到的是 1.0.0。
- 仓库根目录新增 `LICENSE`（AGPL-3.0）：Gitee 网页端于 2026-08-31 添加的提交 `9b4a116`
  并入本地历史；仓库根 `README.md` 同步补全（简介 / 结构 / 构建 / 许可证）。

---

## 2026-09-16 · 数据源架构变更：dyproxy 迁至住宅出口（绕过机房 IP 风控）

> 本次**不涉及 App 代码**，版本号不变（仍为 2.2.0）。纯服务端 / 部署架构调整。

### 背景

抖音网页端风控插件 `ArgusSecurityPlugin` 对**机房 IP** 追加了签名校验：从腾讯云服务器直连
`aweme/v1/web/aweme/post/` 一律返回 `403 Blocked by ArgusSecurityPlugin Signature Not Found`，
App 端同步因此拿不到新数据（有本地缓存兜底，不影响响铃）。

实测**同一份 `dyproxy.cjs`、同一条请求**，仅更换出口 IP：

| 出口 | 结果 |
|------|------|
| 腾讯云机房 | 403 `Signature Not Found` |
| 家宽（住宅 IP） | **200**，正常返回作品列表 |

### 变更

- **dyproxy 迁至家里的一台 Ubuntu 24.04 虚拟机**运行，出口为家宽 IP（免风控）。
- 腾讯云 `81.70.52.12` 保留为唯一公网入口，只跑 `frps`（frp 隧道服务端），不再运行 dyproxy 容器；
  原容器已 `docker compose down` 移除，1200 端口改由 frps 绑定。
- 隧道：家里 `frpc` 主动连出到服务器 `7000`，把服务器 `1200` 映射到 VM 的 `1200`。
  **家宽无需公网 IP、无需端口转发。**
- **`dyproxy.cjs` 业务逻辑一行未改。** 仅新增一处便利性改动：环境变量缺失时自动读取同目录 `.env`
  （原先只认环境变量，裸 Node 场景必须先导出 `DOUYIN_COOKIE`）。
- **App 端数据源地址 `http://81.70.52.12:1200` 未改动**，App 无需任何变更。
- 两个进程（`dyproxy`、`frpc`）交由 systemd 托管，`Restart=always` + 开机自启。

### 放弃的方案

评估过逆向抖音 `a_bogus` 签名算法（需移植约 300 行 JS）。放弃原因：该算法与抖音的 JS 混淆版本强绑定
（如 `1.0.1.19-fix.01`），平台一改版即失效，属长期维护负债；且公开参考实现多为教学复刻
（作者自述「如存在纰漏请自行修改」），实测其生成的签名**不被服务端接受**
（带签名与不带签名的报错完全相同）。

### 排查过程中值得记录的两个坑

- **Cookie 粘贴被静默截断**：整串约 6500 字符，网页版终端会截断到 1024 字符且不报错，
  导致缺 `ttwid` 等关键字段而全部 502。**改用 scp / VS Code 传文件**解决。
- **拿免检端点做验证会得出错误结论**：一度用 `notice/count`（查未读数）验证签名，
  该端点**根本不校验签名**，导致"签名已可用"的误判。凡验证某签名/参数是否有效，
  **必须配一条故意去掉该签名/参数的对照请求**。

### 运维注意

- **宿主机（Windows）必须设为不休眠、长期开机** —— VM 随宿主走，宿主休眠则隧道断开。
  闹钟场景的关键时刻是清晨，此点尤为关键。
- 换 Cookie 流程简化：改 VM 的 `/opt/dyproxy/.env` → `sudo systemctl restart dyproxy`
  （不再需要重建容器）。

### 文档

- `dyproxy/README.md` 重写为当前架构（含排查顺序、运维铁律、旧方案遗留说明）。
- 新增 `dyproxy/frp/` 部署包：`README.md`、`frps.example.toml`、`docker-compose.yml`、
  `frpc.example.toml`、`setup-linux-vm.sh`。
- 仓库根 `.gitignore` 新增排除：`dyproxy/.env`、`dyproxy/frp/*.local.toml`（隧道 token 与面板密码）。

---

## 2.2.0 — 2026-09-12 · 媒体控制卡（上岛）+ 播放体验修复 + 博主历史

### 新增
- **响铃媒体控制卡**：锁屏/通知栏出现媒体大卡——视频标题 + 渐强进度条（每秒刷新）+ 暂停/继续 + 拖动定位；HyperOS 超级岛同款渲染实测上岛（图标 + 波形）。
- **贪睡驻留通知**：贪睡后通知栏/锁屏驻留「下次响铃时刻」，可滑动清除，对齐小米原生。
- **博主历史管理**：设置页列出最近博主（最多 6 条），一键来回切换（确认对话框防误触），支持单条删除。
- **日志多选导出**：弹窗勾选最近 7 天任意日志（多选自动打包 zip），修复微信不注册 ACTION_SEND_MULTIPLE 导致分享面板没有微信的问题。
- **时间选择器双模式**：表盘 ⇄ 键盘输入一键切换。

### 修复
- 暂停改为**整场暂停**（原只停主音频，背景音乐继续）。
- 媒体卡被划掉后自动重建（deleteIntent），响铃场不再失去控制入口。
- 测试键打断进行中的响铃：直接杀掉旧测试场开新一场（原必须先手动关闭）。
- 停止/贪睡后媒体会话置停止态并失活，修复媒体卡在通知栏常驻。
- 媒体卡进度条 00:00/00:00（时长解析后补写元数据）；旧文案「点击查看响铃页面」更新。
- 同步加中午 12:00 档；调度 REPLACE→KEEP（应用自检不再吞掉到点同步）；拉取加 callTimeout 45s 总闸；上游脏数据 24h 护栏。
- 选片识别「前一晚 18:00 后发布 = 当天视频」（博主固定前夜 ~23:16 发次日早安）。
- 响铃现场轻量同步：缓存无当天视频时后台补 1~2 条，最多等 12 秒，不等就出声。

### 服务器（dyproxy v3.1）
- 账号一致性校验：抖音对无效 sec_uid 会返回 Cookie 所属账号的作品，现在直接 502 拒绝。
- 上游 12s 硬超时 + X-Fetch-At 响应头 + 根节点返回博主昵称（title），App 显示博主真名。
- 同步成功日志记录最新条目标题与发布时间，远程排障一目了然。

### 文档
- App 内使用说明与 docs/使用说明书.md 全面同步至当前功能（媒体卡/衬托/重播/历史/三档同步等）。
- 版本号 2.1.3 → 2.2.0。

---

## 2.1.3 — 2026-09-11 · 同步链路可靠性加固（「早上播的还是昨天」根治）

### 修复
- **RSSHub 拉取加 callTimeout 45s 总闸**：readTimeout 只管单次读间隔，代理半开连接滴字节会让整次同步无限拖延（实测 12:01 同步发起后无「同步结束」日志直到进程被杀），现在任何拉取 45 秒内必有结果。
- **同步调度 REPLACE → KEEP**：应用启动自检 / 开机恢复不再取消「已到点但被 Doze 推迟、尚未执行」的同步（实测 21:00 档被 21:02 的应用启动吞掉造成漏同步）；仅系统时间被手动修改（TIME_SET）时才强制重算。
- **选片识别「前一晚发布」**：博主固定在前夜 ~23:16 发布次日早安视频，publishDate 永远是「昨天」。新增规则①·补：前一晚 18:00 后发布的最新视频视为当天内容（TODAY）——响铃现场补同步不再每天空跑，日志来源判定与实际发布节奏一致；博主漏发时（最新缓存 >18h 龄）仍会触发补同步。
- **脏数据护栏**：服务器探测发现 dyproxy 对无效/拉取失败的账号会兜底返回另一账号的旧缓存（无效 sec_uid 返回游戏视频，HTTP 200）。同步时若上游最新发布时间比本地缓存最新还旧 24 小时以上，拒绝写入并保留现有缓存，日志明确记录。
- 同步成功日志新增「最新条目标题+发布时间」，便于远程判断数据新鲜度与账号正确性。
- 版本号 2.1.2 → 2.1.3。

---

## 2.1.2 — 2026-08-31 · 修复闹钟到点被去重逻辑自杀（息屏实测 100% 哑火）

### 修复
- **到点必哑火（致命）**：`AlarmReceiver` 完成去重并记下水位后启动服务，却没把「计划触发时刻」
  传给服务；服务拿 `System.currentTimeMillis()` 兜底去比对，与刚写入的水位只差几十毫秒，
  于是把自己判成「重复到点」直接退出。真机日志实证：11:00:00.012 到点 → 11:00:00.023 被自己判重
  → 11:00:00.030 释放唤醒锁，**全程没有出声**。
  修复：Receiver 启动服务时带上一并置 `EXTRA_DEDUPE_PASSED`，服务见到该标记即跳过二次判重；
  只有在「未经 Receiver 的异常路径」下才在服务端兜底判一次。
- **手动测试键污染判重基准**：主页测试键（force）在 `reset()` 之后又写入了当前时刻，
  导致紧随其后的真实闹钟被判重拦掉。实测：10:58:28 手动测试 → 31 秒后的 10:59 真实闹钟被误杀。
  修复：force 分支只清水位、不写入，手动测试永远不会影响真实闹钟。
- **判重窗口过宽**：同一场闹钟的重复/延迟投递间隔远小于 60 秒，
  窗口从 60s 收到 15s，既拦得住重复投递，也不会误杀用户新设的闹钟。
- **唤醒锁交棒空档**：Receiver 在启动服务成功后立刻放锁、服务 onCreate 再拿，
  中间有一段无人持锁的空档。改为由服务的 onCreate 接管（拿新锁时会同时释放旧锁），
  服务确实没起来时才由 Receiver 自己放锁。

### 内部
- 修正副音频启动日志缺右括号（日志行显示为截断）。

---

## 2.1.1 — 2026-08-31 · 响铃可靠性：息屏准时 + 异常不卡死

### 修复
- **息屏不响铃**（真机实证：闹钟定 08:01、精确=true，实际延迟到 08:23:53 才补投）：
  调度改为 `setAlarmClock` 优先——官方保证系统永不调整其投递时间、必要时退出低功耗模式；
  降级链 `setExactAndAllowWhileIdle → setWindow → setAndAllowWhileIdle`。
  `canScheduleExact` 兼认 `USE_EXACT_ALARM`（Android 14+ `SCHEDULE_EXACT_ALARM` 默认拒绝）。
- **到点到出声的空档被系统休眠打断**：新增 `RingWakeLock`（`PARTIAL_WAKE_LOCK` 覆盖到点 → 出声）。
- **重复到点叠加播放**：新增 `RingGuard`（设备保护存储记录 triggerAt，60s 内重复到点丢弃，主判重在 Receiver）。
- **Doze 下空等网络**：缓存为空且设备处于 Doze 时跳过现场同步，直走兜底铃声，不再白等 8 秒。

### 加固（QA 观察项 O1）
- 响铃协程新增 `CoroutineExceptionHandler` 兜底：任何逸出的未捕获异常统一降级到兜底铃声，
  每场只降级一次，避免异常循环打转。
- 停止 / 贪睡收尾流程：读设置或续期调度失败也必定撤前台、停服务，
  用户按下的「停止」不会再卡在「通知还在、关不掉」。
- 贪睡注册优先保障：设置读取失败时退回默认间隔，绝不把用户静音丢弃。
- 逐点防护：主音频起播 / 重播 / 副音频起播与重启 / 渐弱收尾 / 蜂鸣循环
  各自 `runCatching` 兜底，单点失败不拖垮整场响铃。
- 副音频起播失败不再拖累主音频——跳过衬托立即起播主音频。
- 服务进前台或播放器创建失败不再让整场响铃崩溃（通知权限被撤等场景）。

### 内部
- 清单补齐 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`，receiver/service 标 `directBootAware`；
  通知渠道加锁屏可见 + 免打扰穿透。
- 服务 `startForeground` 先于 ExoPlayer 创建，避免在 Doze 唤醒短窗口内超时。

---

## 2.1.0 — 2026-08-30 · 播放体验全面可定制

### 新增
- **副音频衬托**：闹钟先循环播放背景音乐温柔唤醒，衬托结束自动起播视频音频并压低背景音，播完恢复续播 30 秒收场；副音频开关 / 文件选择（SAF 持久授权）/ 背景音量 / 压低音量 / 衬托时长（10 秒~10 分钟滑条）均可调。
- **副音频播放区间**：选中文件后可设起点/终点滑条（默认从头播到尾），循环只在选定区间内重复；换文件自动重置区间。
- **贪睡间隔自由调节**：1~30 分钟滑条（原 5/10/15 三档）。
- **音量渐强时长可调**：5~60 秒滑条（原固定 20 秒）。
- **播完自动重播**：整段播完后若未手动停止，自动从头再播，直到手动关闭。
- **时间选择器双模式**：表盘 ⇄ 键盘输入一键切换，直接键入时间更快。

### 内部
- 设置页统一「标签 + 当前值 + 滑条」组件（LabeledSlider）。
- 契约测试同步新参数口径（贪睡范围 / 渐强时长 / 裁剪哨兵）。
- 版本号对齐（APP_VERSION 2.0.0 → 2.1.0，补录 2.0.0 条目）。

---

## 2.0.0 — 2026-08-30 · 通知即响铃面板（ClockYou 模式）

> 补录：去掉独立响铃页，通知即控制面板；修复响铃服务创建即崩（USAGE_ALARM 禁用自动音频焦点）、页面卡死 / 音频不准 / 崩溃无堆栈 / 博主解析截断等链路缺陷；设置页新增导出运行日志（FileProvider 分享最新日志文件）。

---

## 1.2.0 — 2026-08-29 · V2 改版

### 新增
- **博主管理**：设置页可粘贴抖音主页链接 / sec_uid，自动解析并校验，切换音频来源（换博主自动清缓存）。
- **内置使用说明**：设置页新增「使用说明」页，含快速上手 / 权限说明 / 同步与数据源 / 响铃操作 / 常见问题五个板块。
- **UI 全面重设计**（Material 3 Expressive「晨昏」主题）：
  - 主页：大号倒计时数字 + 日出进度环 + 状态卡片 + 精致权限警示卡
  - 响铃页：夜空渐变背景 + 日出光晕（随音量渐强增亮）+ 滑动停止（防误触）
  - 设置页：分组卡片化 + 图标条目 + 同步状态行
- **动效系统**：spring 弹簧动效 token 化（Motion.kt / Shape.kt）。

### 数据源（重大突破）
- 确认抖音作品接口无需 `a_bogus` 签名，**登录 Cookie + UA/Referer 直连**即可获取视频列表。
- 自建轻量代理 `dyproxy`（纯 Node，无浏览器）部署至云服务器，返回 App 兼容的 JSON Feed。
- App 放行明文 HTTP（`network_security_config.xml`）。

### 修复
- 设置页缺失 `setValue` 委托 import 导致的编译错误。
- 图标弃用警告（改用 `AutoMirrored` 版本）。

---

## 1.0.3 — 2026-08-29 · 闹钟可靠性加固 + 兜底

### 修复（F1-F5）
- F1：广播触发补发高优先级兜底通知（服务被拦截也能点进响铃页），启动失败不再静默。
- F2：选片/播放所有异常路径强制进入兜底并设置响铃状态，杜绝页面空白闪退。
- F3：响铃页 3 秒防闪退保护 + 加载占位。
- F4：双路径拉起响铃页（显式 `startActivity` + 全屏通知），不再只依赖 full-screen intent。
- F5：主页权限缺失常驻提醒条（通知 / 全屏显示 / 精确闹钟）。

### 新增
- 响铃页「打开抖音看最新视频」按钮（`ACTION_VIEW` 直达博主主页）。

---

## 1.0.2 — 2026-08-28 · 编译错误修复

- 用户 Android Studio 实跑暴露约 20 处真实编译错误，全部修复（含字符串模板 `${tag}`、`ACTION_TIME_CHANGED`、`onBind`、`setValue`/`Flow` import、`NotificationManager.canUseFullScreenIntent()` 等）。
- 引入**真实编译验证**作为交付门槛。

---

## 1.0.0 — 2026-08-27 · 首个可用版本

- 每日闹钟（精确闹钟 + 重启恢复 + 响完自续期）。
- 到点播放抖音「每日早安」当天最新视频音频（当天未更新则播最近一期并提示）。
- 四级兜底：本地缓存 → 系统闹钟铃声 → 系统铃声 → 蜂鸣，绝不哑火。
- 后台预下载（每天 05:30 / 21:00 同步并缓存最近 2-3 条）。
- 音量渐强（20 秒 30%→100%）、贪睡（5/10/15 分钟，默认 10）。
- 锁屏全屏响铃页（大字时间 + 标题 + 播放/暂停/稍后/停止）。
- HyperOS 权限分步引导（自启动 / 省电无限制 / 精确闹钟 / 通知 / 全屏显示）。
- RSSHub 数据源地址可配置。
- 68 个 JVM 单元测试（选片 / 时间 / 解析 / 常量）。
