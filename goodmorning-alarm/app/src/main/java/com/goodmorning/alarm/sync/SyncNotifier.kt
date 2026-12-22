package com.goodmorning.alarm.sync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.goodmorning.alarm.MainActivity
import com.goodmorning.alarm.R
import com.goodmorning.alarm.util.AppLogger
import com.goodmorning.alarm.util.Constants

/**
 * 定时同步（00:10 / 03:00）结果提醒：
 *
 * 只在需要用户处理时打扰（低优先级静默通知，点开直达「WebView 抓取测试」页重新登录）：
 * - 同步失败（网络 / 登录态失效 / 解析为空等）→ 「今日视频同步失败」；
 * - 03:00 档补抓后仍没有今天的内容 → 「今日内容尚未就绪」（可能博主还没发 / 登录失效）；
 * - 今日内容已就绪 → 清掉旧提醒。
 *
 * 登录态约 2~3 周过期：以前失败只写进 App 内状态，不打开 App 就发现不了，早上可能只剩副音频。
 */
object SyncNotifier {

    private const val TAG = Constants.TAG_PREFIX + "SyncNotify"
    private const val NOTIF_ID_SYNC_PROBLEM = 2004
    private const val REQUEST_CODE_OPEN_PROBE = 3006

    /** 定时同步失败提醒 */
    fun notifyFailure(context: Context, triggerLabel: String, message: String) {
        val appContext = context.applicationContext
        val text = appContext.getString(
            R.string.notif_sync_failed_text_fmt, triggerLabel, message
        )
        show(
            appContext,
            title = appContext.getString(R.string.notif_sync_failed_title),
            text = text,
            bigText = text + "\n" + appContext.getString(R.string.notif_sync_failed_hint)
        )
    }

    /** 03:00 档比对补抓后仍没有今天的内容 → 提醒（不一定是故障：也可能博主当天没发） */
    fun notifyNoToday(context: Context, triggerLabel: String, today: String) {
        val appContext = context.applicationContext
        val text = appContext.getString(
            R.string.notif_sync_no_today_text_fmt, triggerLabel, today
        )
        show(
            appContext,
            title = appContext.getString(R.string.notif_sync_no_today_title),
            text = text,
            bigText = text + "\n" + appContext.getString(R.string.notif_sync_failed_hint)
        )
    }

    /** 今日内容已就绪：清掉旧的失败/未就绪提醒（幂等） */
    fun clear(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context.applicationContext)
                .cancel(NOTIF_ID_SYNC_PROBLEM)
        }
    }

    private fun show(context: Context, title: String, text: String, bigText: String) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        Constants.CHANNEL_SYNC,
                        context.getString(R.string.notif_channel_sync_name),
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = context.getString(R.string.notif_channel_sync_desc)
                    }
                )
            }
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(
                    context, Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) return

            // 点通知 → 打开主页并跳到「WebView 抓取测试」页（扫码/确认登录态）
            val openProbe = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(Constants.EXTRA_OPEN_WEB_PROBE, true)
            }
            val contentIntent = PendingIntent.getActivity(
                context,
                REQUEST_CODE_OPEN_PROBE,
                openProbe,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, Constants.CHANNEL_SYNC)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .build()
            NotificationManagerCompat.from(context).notify(NOTIF_ID_SYNC_PROBLEM, notification)
            AppLogger.i(TAG, "已发同步提醒通知：$title")
        }.onFailure { AppLogger.w(TAG, "发同步提醒通知失败", it) }
    }
}
