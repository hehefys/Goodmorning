package com.goodmorning.alarm.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.goodmorning.alarm.playback.AlarmService
import com.goodmorning.alarm.sync.SyncEngine
import com.goodmorning.alarm.sync.SyncNotifier
import com.goodmorning.alarm.sync.SyncScheduler
import com.goodmorning.alarm.util.AppLogger
import com.goodmorning.alarm.util.Constants
import com.goodmorning.alarm.util.TimeUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 到点接收器：精确闹钟触发后启动响铃前台服务。
 *
 * 息屏可靠性要点：
 * 1. 先持 PARTIAL_WAKE_LOCK —— 覆盖「到点 → 服务出声」这段空档，避免设备再次浅睡导致哑火；
 *    锁不在这里主动释放，交给服务的 onCreate 接管（后者会同时释放本把锁，无缝交棒）；
 * 2. 先补发高优先级兜底通知（服务起来后由同一 ID 无缝接管）；
 * 3. 启动前台服务，并把「计划触发时刻」带给服务，同时置
 *    [Constants.EXTRA_DEDUPE_PASSED] 表明本场已判过重——服务据此不再二次判重；
 * 4. 精确闹钟不受 Android 12+ 后台启动前台服务限制，
 *    但厂商 ROM 可能在瞬时状态拒绝，故失败后用 goAsync 保活并延迟重试一次。
 *
 * 另承接**起播看门狗**（[Constants.ACTION_RING_WATCHDOG]）：它由 AlarmManager 在到点后
 * 8s 送达，用于在 CPU 睡眠把协程 delay 拖住时仍能准时兜底出声（见 2026-09-19 事故）。
 * 它**不是**闹钟到点，因此走独立分支、不参与到点判重。
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Constants.ACTION_RING -> handleRing(context.applicationContext, intent)
            Constants.ACTION_RING_WATCHDOG -> handleWatchdog(context.applicationContext, intent)
            Constants.ACTION_SYNC -> handleSync(context.applicationContext, intent)
        }
    }

    /**
     * 定时同步到点（00:10 直接抓 / 03:00 比对再抓）。
     *
     * 用 goAsync + IO 协程执行（抓取/下载远超广播 10s 时限）；
     * 不论成功与否都续期下一档精确闹钟（失败等下一档/次日兜底，绝不让调度链断掉）。
     */
    private fun handleSync(appContext: Context, intent: Intent) {
        val slot = intent.getIntExtra(Constants.EXTRA_SYNC_SLOT, Constants.SYNC_SLOT_DAWN)
        val slotName = if (slot == Constants.SYNC_SLOT_DAWN) "00:10 清缓存直接抓" else "03:00 比对再抓"
        AppLogger.i(TAG, "定时同步到点（$slotName）")
        // 先续期下一档（00:10 到点即排上 03:00）再去干活：万一本次抓取/下载拖得太久
        // 被系统按广播超时掐掉，下一档闹钟也已经牢牢排上了（结束时的 finally 再覆盖一次，幂等）。
        // 传 now + 60s 作基准：即使系统提前数秒投递本次，也不会把刚触发的当前档又排回来导致双跑。
        runCatching { SyncScheduler.scheduleNext(appContext, after = System.currentTimeMillis() + EARLY_FIRE_BUFFER_MS) }
            .onFailure { AppLogger.e(TAG, "到点即续期下一档同步失败（结束时还会再试）", it) }
        val pendingResult = goAsync()
        // 抓取+下载可能持续数秒到几十秒（WebView 抓取约 6s、只下载 1 条最新视频）：
        // 持 PARTIAL_WAKE_LOCK 防止息屏后 CPU 休眠把网络/WebView 冻住（上限 3 分钟自动释放）
        val wakeLock = runCatching {
            (appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gma:sync")
                ?.apply { acquire(SYNC_WAKELOCK_TIMEOUT_MS) }
        }.onFailure { AppLogger.w(TAG, "定时同步持锁失败（继续执行）", it) }.getOrNull()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                // 任务总时限 50s：留出余量在系统后台广播 60s 时限内 finish（下载已改可取消 + callTimeout）
                val outcome = withTimeoutOrNull(SYNC_TASK_TIMEOUT_MS) {
                    val engine = SyncEngine(appContext)
                    val result = if (slot == Constants.SYNC_SLOT_DAWN) {
                        engine.sync(clearBefore = true)
                    } else {
                        engine.syncIfNoTodayContent()
                    }
                    Pair(engine, result)
                }
                if (outcome == null) {
                    AppLogger.e(
                        TAG,
                        "定时同步超时（>${SYNC_TASK_TIMEOUT_MS / 1000}s），放弃本轮，等下一档/次日"
                    )
                    SyncNotifier.notifyFailure(
                        appContext, triggerLabel(slot),
                        "同步超时（>${SYNC_TASK_TIMEOUT_MS / 1000}s）"
                    )
                } else {
                    handleSyncOutcome(appContext, slot, outcome.first, outcome.second)
                }
            } catch (e: Exception) {
                AppLogger.e(TAG, "定时同步执行异常", e)
                SyncNotifier.notifyFailure(
                    appContext, triggerLabel(slot),
                    "执行异常: ${e.message ?: e.javaClass.simpleName}"
                )
            } finally {
                runCatching { SyncScheduler.scheduleNext(appContext) }
                    .onFailure { AppLogger.e(TAG, "续期下一档定时同步失败", it) }
                runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
                pendingResult.finish()
            }
        }
    }

    /** 档位短标签（日志/通知文案用） */
    private fun triggerLabel(slot: Int): String =
        if (slot == Constants.SYNC_SLOT_DAWN) "00:10" else "03:00"

    /**
     * 定时同步结果提醒（只在失败/缺当天内容时打扰，见 [SyncNotifier]）：
     * - 同步失败（网络 / 登录态失效 / 解析为空）→ 失败通知，点开直达 WebView 抓取测试页；
     * - 03:00 档跑完仍没有今天的内容 → 「今日内容尚未就绪」通知；
     * - 今天内容已就绪（含 03:00 比对后跳过）→ 清掉旧提醒；
     * - 00:10 成功但博主还没发当天内容（正常，03:00 再比对）→ 不打扰。
     */
    private suspend fun handleSyncOutcome(
        appContext: Context,
        slot: Int,
        engine: SyncEngine,
        result: SyncEngine.SyncResult?
    ) {
        runCatching {
            val label = triggerLabel(slot)
            when {
                result == null -> SyncNotifier.clear(appContext)
                !result.ok -> SyncNotifier.notifyFailure(appContext, label, result.msg)
                engine.hasTodayContent() -> SyncNotifier.clear(appContext)
                slot == Constants.SYNC_SLOT_CHECK ->
                    SyncNotifier.notifyNoToday(appContext, label, TimeUtils.localDate())
            }
        }.onFailure { AppLogger.w(TAG, "同步结果提醒处理失败", it) }
    }

    private fun handleRing(appContext: Context, intent: Intent) {
        AppLogger.i(TAG, "闹钟到点，启动响铃服务")

        // ① 到点去重（主判重点）：同一场闹钟的重复/延迟投递直接丢弃，
        //    根本不启动服务，自然也不会出现重复或叠加播放
        val triggerAt = intent.getLongExtra(Constants.EXTRA_TRIGGER_AT, Long.MIN_VALUE)
        if (triggerAt != Long.MIN_VALUE && !RingGuard.shouldHandle(appContext, triggerAt)) {
            AppLogger.w(TAG, "重复到点已忽略（不启动服务，避免重复/叠加播放）")
            return
        }
        if (triggerAt != Long.MIN_VALUE) RingGuard.markHandled(appContext, triggerAt)

        // ② 持锁：保证启动空档 CPU 不睡
        RingWakeLock.acquire(appContext, "receiver")

        // ③ 兜底通知：即使前台服务被拦截，用户仍可见可控（停止/贪睡）
        AlarmService.notifyFallback(appContext)

        // ④ 启动前台服务（失败则延迟重试一次）
        if (tryStartService(appContext, triggerAt)) {
            // 服务起来后会在 onCreate 自行持锁并接管（会同时释放本把锁），
            // 此处不主动释放——先放锁再让服务拿会留出一段无人持锁的空档。
            // 万一服务始终没起来，锁有 10 分钟超时兜底释放。
            return
        }
        val pendingResult = goAsync()
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                if (!tryStartService(appContext, triggerAt)) {
                    AppLogger.e(TAG, "二次启动仍失败，已依赖兜底通知")
                    // 服务没起来 → 必须自己放锁，不等超时
                    RingWakeLock.release()
                }
            } finally {
                pendingResult.finish()
            }
        }, RETRY_DELAY_MS)
    }

    /**
     * 起播看门狗送达：只负责把 CPU 唤醒并把场次代号转给服务，**由服务做全部让位判据**
     * （是否已出声 / 是否已被新一场接管 / 是否已停止），接收器不自作判断。
     */
    private fun handleWatchdog(appContext: Context, intent: Intent) {
        val gen = intent.getIntExtra(Constants.EXTRA_SESSION_GEN, -1)
        AppLogger.i(TAG, "起播看门狗闹钟送达（gen=$gen），交服务裁决")
        // 送达即唤醒 CPU；本把锁由服务 onCreate 接管（同一时刻只保留最新一把）
        RingWakeLock.acquire(appContext, "watchdog")
        runCatching {
            AlarmService.start(appContext, Constants.ACTION_RING_WATCHDOG, sessionGen = gen)
        }.onFailure {
            AppLogger.e(TAG, "看门狗启动服务失败，释放锁", it)
            RingWakeLock.release()
        }
    }

    /** 尝试启动响铃服务；返回是否调用成功（不代表音频已出声） */
    private fun tryStartService(context: Context, triggerAt: Long): Boolean =
        runCatching {
            AlarmService.start(context, Constants.ACTION_RING, triggerAt = triggerAt)
            true
        }.onFailure { AppLogger.e(TAG, "启动响铃前台服务失败", it) }.getOrDefault(false)

    private companion object {
        const val TAG = Constants.TAG_PREFIX + "AlarmRecv"

        /** 启动失败后的重试间隔：给系统一点时间解除瞬时限制 */
        const val RETRY_DELAY_MS = 800L

        /** 定时同步持锁上限（防止极端情况永不释放） */
        const val SYNC_WAKELOCK_TIMEOUT_MS = 3 * 60_000L

        /** 到点续期下一档时的基准缓冲：跳过「刚触发的当前档」，防系统提前投递造成双跑 */
        const val EARLY_FIRE_BUFFER_MS = 60_000L

        /**
         * 单次定时同步任务总时限 50s：系统对后台广播（含 goAsync）约 60s 超时，
         * 留 10s 余量保证 finally 里的续期/放锁/finish 一定执行。
         * 配合 WebView 抓取 30s 超时 + 下载可取消（callTimeout 45s）一起收口。
         */
        const val SYNC_TASK_TIMEOUT_MS = 50_000L
    }
}
