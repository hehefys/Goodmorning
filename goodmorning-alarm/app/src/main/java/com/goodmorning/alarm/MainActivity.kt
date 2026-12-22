package com.goodmorning.alarm

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.goodmorning.alarm.ui.navigation.AppNavHost
import com.goodmorning.alarm.ui.theme.AppTheme
import com.goodmorning.alarm.util.Constants

/**
 * 唯一入口 Activity：挂 Compose 导航（主页/设置/权限引导/使用说明/WebView 抓取测试）。
 * 支持从同步失败提醒通知点入后直接跳到「WebView 抓取测试」页（重新登录）。
 */
class MainActivity : ComponentActivity() {

    /** 通知点击「去抓取测试页」请求；导航消费后复位 */
    private val openWebProbeRequest = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        setContent {
            AppTheme {
                AppNavHost(
                    openWebProbeRequest = openWebProbeRequest.value,
                    onWebProbeRequestHandled = { openWebProbeRequest.value = false }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** 同步失败提醒通知携带 [Constants.EXTRA_OPEN_WEB_PROBE] → 标记跳转并移除，避免重建重复跳 */
    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(Constants.EXTRA_OPEN_WEB_PROBE, false) == true) {
            openWebProbeRequest.value = true
            intent.removeExtra(Constants.EXTRA_OPEN_WEB_PROBE)
        }
    }
}
