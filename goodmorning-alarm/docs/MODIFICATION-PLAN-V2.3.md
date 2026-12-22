# `goodmorning-alarm` v2.3.0 修改规划

> 基线：commit `f709657`（v2.3.0，`versionCode 20300`）  
> 目标：消除已确认的响铃/同步/抓取可靠性缺陷、清零 Android Lint Error，并补齐关键回归测试与真机验收口径。  
> 编写日期：2026-12-22

---

## 0. 测试基线（规划依据）

- `.\gradlew.bat :app:testDebugUnitTest --rerun --no-daemon`：**102 / 102 通过**（0 失败 / 0 错误 / 0 跳过）
  - `SelectionPolicyTest` 13、`BloggerValidatorTest` 8、`TodayContentEvaluatorTest` 3、`DouyinFeedMapperTest` 5、`RssFeedParserTest` 31、`ConstantsTest` 9、`TimeUtilsTest` 33
- `.\gradlew.bat :app:lintDebug --no-daemon`：**10 个 Error / 22 个 Warning**
  - 2 × `MissingPermission`（`AlarmService.kt:1332, 1342`）
  - 8 × `UnsafeOptInUsageError`（`AlarmPlayer.kt:63-66, 112`）
- 真机 / 模拟器：本轮测试时未连接设备，v2.3.0 的 `00:10±5` 与 `03:00±5` 两档尚未经过整夜 Doze 实测。

> 注：若旧 Gradle 守护进程报 `AAPT2 Daemon startup failed`，命令中加 `--no-daemon` 即可绕过。

---

## 总览与分阶段顺序

建议分 **3 个独立批次（可分别提交、回归与验收）** 执行，避免一次大改难以定位回归：

```mermaid
flowchart LR
    P1["批次 1：响铃保底与自续期（P1）"] --> P2["批次 2：同步与抓取稳健性（P1）"]
    P2 --> P3["批次 3：Lint 清零与 P2 体验修复"]
```

---

## 批次 1：响铃保底与自续期（最高优先级）

目标：确保**不误切蜂鸣、不漏次日闹钟、看门狗可靠**。

### 1.1 修复 `playFallback()` 未置位 `fallbackEngaged` / 未撤看门狗导致的“8 秒后误切蜂鸣”
- **文件**：`app/src/main/java/com/goodmorning/alarm/playback/AlarmService.kt`
- **涉及位置**：`selectAndPlay()` L495、`startSilenceMain()` L558/L563/L578/L596、`onPlayerError()` L792、`playFallback()` L711-L749、`handleWatchdogFired()` L375-L407
- **根因**：`startSilenceMain()` 等路径直接调用 `playFallback()` 时，只置了 `ringtoneAttempted = true`，未置 `fallbackEngaged = true` 也未取消看门狗；此时 `mainStarted` 与 `isAmbientPlaying` 均为 `false`。8 秒后看门狗再次调 `playFallback()`，命中 `ringtoneAttempted == true` 后直接降级到 `playToneFallback()`，停掉正常的系统闹钟铃声并换成刺耳蜂鸣。
- **改法**：
  1. 在 `playFallback(reason)` **成功启动系统铃声**（`systemRingtone = ringtone`）时，统一执行：
     - `fallbackEngaged.set(true)`
     - `cancelWatchdog()`
     - 若是无当天内容路径进入兜底，顺手调 `updateNotificationContent()` 刷新为「今日内容未就绪」文案，避免通知停在“正在响铃…”。
  2. `playToneFallback(reason)` 开头同样补 `fallbackEngaged.set(true)` 与 `cancelWatchdog()`。
  3. 复核 `onMainEnded()` / `forceRestartSession()` / `handleStop()`，确保新场复位 `fallbackEngaged.set(false)`。
- **验证点**：
  - 无当天内容 + 关闭/未配置副音频 → 系统闹钟铃声持续播放，**8 秒后不会**被切为 `ToneGenerator` 蜂鸣；
  - 日志不再出现 `起播看门狗触发：8000ms 内既无主音频也无副音频`。

### 1.2 给“次日每日闹钟续期”增加响铃开始时的必达登记点
- **文件**：`app/src/main/java/com/goodmorning/alarm/playback/AlarmService.kt`
- **涉及位置**：`selectAndPlay()` L450-L498、`handleStop()` L1181-L1196
- **根因**：R3 P0-3 未修复；当前 `scheduleNextDaily` 仍仅在 `handleStop()` 的异步 `fadeOutThen` 回调内执行，若进程在 600ms 渐弱完成前被回收，或读设置挂起（此处无超时），次日闹钟会漏注册（09-26 整天没响根因）。
- **改法**：
  1. 在 `selectAndPlay()` 读取 `settings` 后、进入 `startMainWith()` 之前，若 `settings.alarmEnabled == true` 立即调用一次 `alarmScheduler.scheduleNextDaily(settings.alarmHour, settings.alarmMinute)`（与 `handleStop()` 内重复调用幂等；`nextDailyAt` 严格取未来时刻，响铃瞬间调用会推到次日）。
  2. `handleStop()` 内读取 `settingsRepository.current()` 改为复用 `readSettingsOrLast()`，防止收尾读盘卡死导致续期与 `finishForeground()` 延误；保留 `SyncScheduler.scheduleNext()`。
  3. 复核 `handleSnooze()`：响铃开始已续期次日每日闹钟，即使贪睡后进程被回收，次日每日闹钟也不丢。
- **验证点**：
  - 模拟响铃后立刻强杀进程（不走 `handleStop`），`dumpsys alarm` 中仍应存在次日 `ACTION_RING`。

### 1.3 看门狗与定时同步的 Doze 策略决策
- **文件**：
  - `app/src/main/java/com/goodmorning/alarm/alarm/AlarmScheduler.kt`（`scheduleWatchdog` L108-L133）
  - `app/src/main/java/com/goodmorning/alarm/sync/SyncScheduler.kt`（`scheduleNext` L39-L81）
- **决策建议**：
  - **看门狗（`scheduleWatchdog`）**：建议先改为 `setAlarmClock`（与主闹钟同通道，正常情况下 8s 内即被取消，图标仅闪现极短时间），彻底避开 R3 中 `setExactAndAllowWhileIdle` 迟到 15~28 分钟的问题。
  - **定时同步（`00:10` / `03:00`）**：**先用真机整夜 Doze 数据拍板**——如果实测 `gma-2026-12-23.log` 中 `00:15` / `02:55` 准时触发，则保留 `setExactAndAllowWhileIdle`（避免半夜状态栏亮闹钟图标）；若实测明显推迟到早起才触发，再改为 `setAlarmClock` 或评估更稳策略。

---

## 批次 2：同步与抓取稳健性（P1）

目标：防止 **WebView 卡死/崩溃/误收空包、下载挂死、广播超时、提前投递双跑**。

### 2.1 加固 `WebViewFeedFetcher` 错误处理、线程安全与响应校验
- **文件**：`app/src/main/java/com/goodmorning/alarm/network/WebViewFeedFetcher.kt`
- **涉及位置**：`pending` L45、`fetchFeedJson()` L111-L141、`ensureWebView()` L144-L188、`onBridgeFeed()` L195-L205
- **改法**：
  1. `pending` 增加 `@Volatile`，并统一在 `main` 线程清理（超时分支用 `main.post { if (pending === p) { pending = null; webView?.stopLoading() } }`）。
  2. 在 `WebViewClient` 中补齐：
     - `onReceivedError`（仅 `request?.isForMainFrame == true` 时立即 `fail` 并 `stopLoading()`，避免断网傻等 30s）；
     - `onRenderProcessGone`（销毁并置空 `webView = null`，立即 `fail`，防止单例长期指向已死亡渲染进程，同时返回 `true` 避免整 App 闪退）。
  3. **响应体初步过滤**：在 `onBridgeFeed(json)` 中优先检查是否包含 `"aweme_list"` 且长度非空（或至少跳过明显的空对象/无效响应），避免抖音前置空请求提前消费掉 `pending`；同时记录响应字符数与 `status_code`（截断安全日志）。
  4. （可选）同步结束时在主线程 `stopLoading()` 并加载 `about:blank`（或直接 `destroy()` 置空、下次按需重建），降低后台内存占用并消除 `StaticFieldLeak` 警告。
- **验证点**：断网触发同步应在数秒内快速返回 `NETWORK:` 而非卡满 30s；模拟渲染进程异常后下一次同步可自动重建 WebView 恢复。

### 2.2 视频下载加 `callTimeout` 与异常清理 `.part`
- **文件**：
  - `app/src/main/java/com/goodmorning/alarm/network/Http.kt`（`downloadClient` L32-L41）
  - `app/src/main/java/com/goodmorning/alarm/network/VideoDownloader.kt`（`download()` L22-L63）
- **改法**：
  1. `Http.downloadClient` 增加 `.callTimeout(90, TimeUnit.SECONDS)`（按单条早安视频 4~7MB 估算，90s 足够且不会无限挂死）。
  2. `VideoDownloader.download()` 用 `try { ... } catch (e: Exception) { partFile.delete(); throw e }` 确保 `copyTo` 中途抛 `IOException` 时立即清掉残留 `.part`。
  3. （进阶可选）将 `download()` 改为支持协程取消的 `suspend fun`（`enqueue` + `suspendCancellableCoroutine` + `invokeOnCancellation { call.cancel() }`），这样外层 `withTimeoutOrNull` 能真正打断慢下载。

### 2.3 收敛 `AlarmReceiver.handleSync` 执行时长风险与提前投递双跑
- **文件**：
  - `app/src/main/java/com/goodmorning/alarm/alarm/AlarmReceiver.kt`（`handleSync` L53-L91）
  - `app/src/main/java/com/goodmorning/alarm/util/TimeUtils.kt`（`nextSyncFire` L132-L153）
- **改法**：
  1. **防提前投递双跑**：`handleSync` 开头先调 `TimeUtils.nextSyncFire(now + 60_000L)`（加 1 分钟缓冲，跳过当前刚触发的档位），或在 `AlarmReceiver` 中记录 `lastSlotFireDate` 去重。这样即便系统提前数秒投递，也不会在 1 秒后再次执行 `00:10` 清缓存+抓取。
  2. **限时保护**：在 `handleSync` 协程体给同步流程套 `withTimeoutOrNull(90_000L)`（配合 2.1/2.2 的快速失败与 `callTimeout`），确保远早于 3 分钟 WakeLock 上限结束并调用 `pendingResult.finish()`，降低 `BroadcastReceiver` ANR 风险。
  3. （进阶可选）若后续真机观测到 `goAsync()` 仍偏紧，可改由轻量一次性 `Service` 或 `WorkManager` expedited work 承载，保留 `AlarmManager` 只做准点唤醒触发。

---

## 批次 3：Lint 清零与 P2 体验一致性修复

### 3.1 清零 Android Lint 10 个 Error
- **文件**：
  - `app/src/main/java/com/goodmorning/alarm/playback/AlarmService.kt`（L1328-L1345）：抽取辅助方法 `notifyRinging(title, text)`，在 API ≥ 33 时显式检查 `POST_NOTIFICATIONS` 后再调 `NotificationManagerCompat.from(this).notify(...)`（消除 2 个 `MissingPermission` Error）。
  - `app/src/main/java/com/goodmorning/alarm/playback/AlarmPlayer.kt`（L63-L66, L112）：类或属性加 `@OptIn(UnstableApi::class)`（消除 8 个 `UnsafeOptInUsageError`）。
- **顺手可清的低成本 Warning**：
  - `TimeUtils.kt` / `AppLogger.kt` 的 `SimpleDateFormat` 使用 `Locale.US` 或按调用创建（消除 `ConstantLocale`）；
  - `AlarmService.kt:1317`、`SyncNotifier.kt:75`、`SyncWorker.kt:43` 去掉多余的 `SDK_INT >= O/Q` 判断（`minSdk = 29`）；
  - `MainScreen.kt:405` 将 `mutableStateOf(0f)` 改为 `mutableFloatStateOf(0f)`。

### 3.2 修复 `WebProbeScreen` 初始加载竞态与抓取方式一致性
- **文件**：`app/src/main/java/com/goodmorning/alarm/ui/probe/WebProbeScreen.kt`（L119, L186-L197, L287-L297）
- **改法**：
  1. `targetUrl` 初始为 `null`（或加 `urlLoaded` 状态），**等 `LaunchedEffect` 读出 `bloggerSecUid` 后再创建/加载 `WebView`**，避免换博主后首次打开仍先请求默认博主。
  2. （中长期建议）将 `WebProbeScreen` 也改为与 `WebViewFeedFetcher` 一致的 JS 注入读响应，去掉 `shouldInterceptRequest` + OkHttp 重放，避免登录检查页本身触发风控指纹差异。

### 3.3 修正同步状态展示与通知清理不一致
- **文件**：
  - `app/src/main/java/com/goodmorning/alarm/sync/SyncEngine.kt`（L145, L369-L374）
  - `app/src/main/java/com/goodmorning/alarm/ui/settings/SettingsViewModel.kt`（L299-L310）
  - `app/src/main/java/com/goodmorning/alarm/sync/SyncWorker.kt`（L28-L37）
- **改法**：
  1. `SyncEngine.finish(ok, availableCount, msg)` 中：
     - `ok == true` 时，`display = newestContentLabel()`（保持现状，如 `12月22日.mp4`）；
     - `ok == false` 时，`display = TimeUtils.formatShort()`（显示实际失败时间，如 `12-23 03:00`，避免界面出现误导性的 `失败 12月21日.mp4`）。
  2. `fetchItems` 失败路径（L145）统计实际可播文件数写入 `availableCount`，不再硬编码 `0`。
  3. `SettingsViewModel.syncNow()` 与 `SyncWorker.doWork()` 在同步成功且 `syncEngine.hasTodayContent()` 为 `true` 时，调用 `SyncNotifier.clear(context)` 自动撤掉旧的失败提醒通知。

---

## 建议补充的单元测试

| 测试类 | 新增用例 | 对应修复 |
|---|---|---|
| `TimeUtilsTest` | 提前 5~30s 传给 `nextSyncFire(now + 60_000L)` 时必须跳到下一档，不返回当前档 | 2.3 |
| `SyncResultDisplayTest`（或抽出 `formatSyncDisplay` 纯函数） | `ok=true` 显示内容日期文件名；`ok=false` 显示失败时间；无缓存回退当前时间 | 3.3 |
| `DouyinFeedMapperTest` / 辅助校验函数 | 前置空 JSON / `status_code != 0` 的识别逻辑 | 2.1 |
| `AlarmFallbackStateMachineTest`（可选抽纯状态类） | `playFallback` 直接触发后看门狗到达不会升级到 `ToneGenerator` | 1.1 |

---

## 验收标准与真机检查清单

每批改完后统一跑：

```powershell
.\gradlew.bat :app:testDebugUnitTest --rerun :app:lintDebug :app:assembleDebug --no-daemon --console=plain
```

要求：
1. **单测全绿**（102 + 新增用例，0 失败 / 0 错误）；
2. **Lint 0 Error**；
3. **真机重点验收**：
   - [ ] 清缓存 + 关闭副音频 → 测试响铃 → 系统铃声持续响超过 15s，**不切换蜂鸣声**；
   - [ ] 正常响铃开始后立即强杀进程 → `dumpsys alarm` 仍见次日 `ACTION_RING`；
   - [ ] 断网点「立即同步」→ 数秒内快速返回 `NETWORK:`，不卡满 30s，UI 显示 `失败 MM-dd HH:mm`；
   - [ ] 联网恢复点「立即同步」→ 旧的「今日视频同步失败」通知被自动清除，缓存裁到 1 条；
   - [ ] 切换博主后打开「WebView 抓取测试」→ 首次直接加载新博主主页；
   - [ ] 整夜息屏 Doze 观察次日 `gma-YYYY-MM-DD.log`：`00:10±5` 与 `03:00±5` 是否准点触发（据此决定 1.3 同步档是否升级 `setAlarmClock`）。

---

## 暂不纳入本轮（明确延后）

- 副音频单轮时长 < 主音频时长时主音频被反复打断（`HANDOFF.md` 已注明暂不改）；
- `dyproxy/` 历史代理代码与旧版文档（`ARCHITECTURE.md` / `PRD.md`）同步；
- `03:00` 失败后再增加第三档补抓。

---

## 执行结果（2026-12-22 晚 · v2.3.1，已完成）

按 **批次 1 → 批次 3 → 批次 2** 全部落地，详见 `CHANGELOG.md` 2.3.1 与代码提交：

- **批次 1**：1.1 / 1.2 / 1.3 已修复。看门狗已改 `setAlarmClock`（失败逐级回退）；定时同步两档按决策**保持** `setExactAndAllowWhileIdle`，等 2026-12-23 首次整夜真机日志再定。
- **批次 2**：2.1 / 2.2 / 2.3 已修复。两处参数按广播/超时约束收紧并说明：
  - `handleSync` 任务总时限取 **50s**（系统后台广播约 60s 上限，留 10s 给续期/放锁/finish；原建议 90s 会超出广播时限）；
  - 下载 `callTimeout` 取 **45s**，且 `VideoDownloader` 改为可取消 `suspend`（协程取消即 `call.cancel()` 并清 `.part`），保证外层 50s 超时真正能打断下载。
- **批次 3**：3.1 Lint **10 Error → 0 Error**（14 个 Warning 属依赖/清单/图标等低风险项，本轮未动）；3.2、3.3 已完成。
- **验证**：单测 **106/106**（新增 4 条）；`lintDebug` BUILD SUCCESSFUL；`assembleDebug` 成功；版本号升 **2.3.1 / versionCode 20301**。
- **真机验收**：本轮实施时手机未连接，§验收标准 的真机清单（含整夜 00:10±5 / 03:00±5 Doze 实测）待在设备上执行。
