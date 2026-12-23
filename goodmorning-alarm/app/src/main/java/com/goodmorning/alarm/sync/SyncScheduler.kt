package com.goodmorning.alarm.sync

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.goodmorning.alarm.MainActivity
import com.goodmorning.alarm.alarm.AlarmReceiver
import com.goodmorning.alarm.alarm.AlarmScheduler
import com.goodmorning.alarm.util.AppLogger
import com.goodmorning.alarm.util.Constants
import com.goodmorning.alarm.util.TimeUtils

/**
 * 定时同步调度器：每天两档 —— 00:10（清缓存后直接抓）与 03:00（比对内容日期再抓），
 * 每档实际触发时刻带 ±5 分钟确定性抖动（00:05~00:15 / 02:55~03:05，每天不同）。
 * 每档只下载并保留最新 1 条（见 [Constants.CACHE_KEEP_COUNT]）。
 *
 * 调度通道：**AlarmManager.setAlarmClock**（与每日闹钟同通道），失败再降级
 * setExactAndAllowWhileIdle → setAndAllowWhileIdle。
 * - 2026-12-22 实测 WorkManager 在 Doze 下被推迟到设备醒来才跑（05:30 档拖到 08:30）；
 * - 2026-12-23 整夜实测 `setExactAndAllowWhileIdle` 也不可靠：03:00 档（02:55）被深度 Doze
 *   拖到 08:30 才触发（与每日闹钟同时醒来）——若 00:15 失败，03:00 兜底就形同虚设；
 * - 改用 setAlarmClock 后 Doze 下准点唤醒（主每日闹钟本身已用 setAlarmClock，状态栏闹钟图标
 *   原本就常驻，不增加额外可见变化；每日报时 08:30/09:30 不受影响）。
 *
 * 每次到点执行完，由接收器调用 [scheduleNext] 续期下一档（同一 PendingIntent 覆盖旧闹钟，幂等）。
 * 进程启动自检、开机/改时间（BootReceiver）、响铃收尾都会调用 [scheduleNext] 补调度。
 *
 * 手动「立即同步」仍走 WorkManager（[syncNow]），与定时闹钟互不干扰。
 */
object SyncScheduler {

    private const val WORK_NAME = "daily_video_sync"

    /**
     * 注册下一次定时同步：以 [after] 为基准，取 00:10 / 03:00 两档（各含 ±5 分钟确定性抖动）
     * 中严格晚于 [after] 的最近时刻。
     *
     * @param after 基准时刻（默认当前时间）。到点接收器在任务开始时传 `now + 60s`：
     *        若系统提前数秒投递本次同步，用 now 会把刚触发的当前档又排回来（双跑），
     *        加 60s 缓冲可确保直接排到下一档。
     * @return true = 已用精确闹钟注册；false = 已降级注册（非精确）或注册失败
     */
    fun scheduleNext(
        context: Context,
        after: Long = System.currentTimeMillis()
    ): Boolean {
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        if (manager == null) {
            AppLogger.e(TAG, "AlarmManager 不可用，定时同步未注册")
            return false
        }
        // 两档各带 ±5 分钟确定性抖动（由日期+档位哈希决定，同一天同一档重复调度结果一致、不会漂移；
        // 不同日期偏移不同，避免每天固定整点请求）
        val fire = TimeUtils.nextSyncFire(after)
        val slot = fire.slot
        val nextAt = fire.triggerAt
        val pi = syncPendingIntent(appContext, slot)

        if (AlarmScheduler(appContext).canScheduleExact()) {
            // 首选 setAlarmClock：与每日闹钟同通道，Doze 下准点唤醒（2026-12-23 实测
            // setExactAndAllowWhileIdle 的 03:00 档被拖到 08:30，改用本通道）
            runCatching {
                manager.setAlarmClock(
                    AlarmManager.AlarmClockInfo(nextAt, alarmInfoPendingIntent(appContext)), pi
                )
            }.onSuccess {
                AppLogger.i(
                    TAG,
                    "已调度下一次同步：${TimeUtils.formatShort(nextAt)}" +
                        "（${slotName(slot)}，±${Constants.SYNC_JITTER_MINUTES} 分钟抖动，" +
                        "setAlarmClock）"
                )
                return true
            }.onFailure { e ->
                AppLogger.w(TAG, "定时同步 setAlarmClock 失败，降级 setExactAndAllowWhileIdle", e)
            }
            runCatching {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAt, pi)
            }.onSuccess {
                AppLogger.i(
                    TAG,
                    "已调度下一次同步：${TimeUtils.formatShort(nextAt)}" +
                        "（${slotName(slot)}，±${Constants.SYNC_JITTER_MINUTES} 分钟抖动，" +
                        "setExactAndAllowWhileIdle）"
                )
                return true
            }.onFailure { e ->
                AppLogger.w(TAG, "定时同步 setExactAndAllowWhileIdle 失败，降级", e)
            }
        } else {
            AppLogger.w(TAG, "缺少精确闹钟权限，定时同步降级为非精确闹钟（可能被推迟）")
        }

        return runCatching {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAt, pi)
            AppLogger.w(
                TAG,
                "已调度下一次同步（setAndAllowWhileIdle 非精确）：" +
                    "${TimeUtils.formatShort(nextAt)}（${slotName(slot)}）"
            )
            false
        }.onFailure { AppLogger.e(TAG, "定时同步注册失败", it) }.getOrDefault(false)
    }

    /** 取消定时同步闹钟（一般不需要；保留给测试或将来关闭总开关用） */
    fun cancel(context: Context) {
        val manager = context.applicationContext
            .getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        manager.cancel(syncPendingIntent(context.applicationContext, Constants.SYNC_SLOT_DAWN))
        AppLogger.i(TAG, "已取消定时同步闹钟")
    }

    /**
     * 立即触发一次同步（设置页“立即同步”/保存数据源后校验连通性）。
     * 走 WorkManager，与两档精确闹钟分开；不改变已注册的下一档。
     */
    fun syncNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
        AppLogger.i(TAG, "手动触发立即同步")
    }

    /** setAlarmClock 的「展示闹钟」意图：状态栏闹钟图标点击时打开主页（与每日闹钟同一个） */
    private fun alarmInfoPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            Constants.REQUEST_CODE_ALARM_INFO,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 到点广播意图：档位写入 extra，接收器据此决定「直接抓」还是「比对再抓」 */
    private fun syncPendingIntent(context: Context, slot: Int): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = Constants.ACTION_SYNC
            putExtra(Constants.EXTRA_SYNC_SLOT, slot)
        }
        return PendingIntent.getBroadcast(
            context,
            Constants.REQUEST_CODE_SYNC,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun slotName(slot: Int): String =
        if (slot == Constants.SYNC_SLOT_DAWN) "00:10 直接抓" else "03:00 比对再抓"

    private const val TAG = Constants.TAG_PREFIX + "SyncSched"
}
