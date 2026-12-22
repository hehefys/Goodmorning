package com.goodmorning.alarm.ui.probe

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.goodmorning.alarm.data.prefs.SettingsRepository
import com.goodmorning.alarm.ui.theme.Ink60
import com.goodmorning.alarm.ui.theme.Ink900
import com.goodmorning.alarm.util.AppLogger
import com.goodmorning.alarm.util.Constants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * WebView 抓取 PoC（方案 B2）：在 App 内用系统 WebView（Chromium）打开抖音博主主页，
 * 用 WebView 自己的浏览器指纹/登录态加载页面，再在 [WebViewClient.shouldInterceptRequest]
 * 里拦截 `/aweme/v1/web/aweme/post/` 请求：用同一 URL + Cookie 走一遍 OkHttp 拿响应体，
 * 一边解析摘要展示、一边把原响应回给 WebView 让页面正常渲染。
 *
 * 目的：验证「不依赖服务器 / 不手工粘贴 Cookie」的可行性。通过后再接入 SyncEngine。
 * 登录态保存在 App 的 WebView Cookie 存储里（持久化），失效时在页面内重新登录即可。
 */
private const val TAG = "GMA/WebProbe"
private const val FEED_PATH = "/aweme/v1/web/aweme/post/"
private const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/131.0.0.0 Safari/537.36"

private val probeHttp: OkHttpClient = OkHttpClient.Builder()
    .followRedirects(true)
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(25, TimeUnit.SECONDS)
    .callTimeout(35, TimeUnit.SECONDS)
    .build()

private fun nowText(): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

private fun summarizeFeed(body: String): String {
    return try {
        val j = JSONObject(body)
        val list = j.optJSONArray("aweme_list")
        val statusCode = j.optInt("status_code", -1)
        if (list == null || list.length() == 0) {
            "返回但无 aweme_list（status_code=$statusCode，body=${body.length}B）"
        } else {
            val first = list.optJSONObject(0)
            val ct = first?.optLong("create_time") ?: 0L
            val time = if (ct > 0) {
                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ct * 1000))
            } else "?"
            val nick = first?.optJSONObject("author")?.optString("nickname") ?: "?"
            val desc = (first?.optString("desc") ?: "").replace("\n", " ").take(28)
            "捕获成功 · ${list.length()} 条 · status_code=$statusCode\n最新：$time | $nick | $desc…"
        }
    } catch (e: Exception) {
        "响应解析失败：${e.javaClass.simpleName}: ${e.message}（前 60 字：${body.take(60)}）"
    }
}

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebProbeScreen(onNavigateBack: () -> Unit) {
    val context = LocalContext.current
    val main = remember { Handler(Looper.getMainLooper()) }
    val logs = remember { mutableStateListOf<String>() }
    var feedSummary by remember { mutableStateOf("尚未捕获到作品列表（先在下方页面登录）") }
    var cookieInfo by remember { mutableStateOf("登录态：检查中…") }
    var targetUrl by remember { mutableStateOf("") }
    val webViewRef = remember { mutableStateOf<WebView?>(null) }

    fun addLog(line: String) {
        main.post {
            logs.add("${nowText()}  $line")
            while (logs.size > 20) logs.removeAt(0)
        }
    }

    fun refreshCookieInfo() {
        val url = targetUrl
        if (url.isEmpty()) {
            // 还在读当前博主的 secUid：不查 cookie，避免误报「未登录」
            cookieInfo = "登录态：检查中…"
            return
        }
        val c = CookieManager.getInstance().getCookie(url).orEmpty()
        cookieInfo = when {
            c.isEmpty() -> "登录态：WebView 无 cookie（未登录）"
            c.contains("sessionid_ss=") -> "登录态：已登录（cookie ${c.length} 字符，含 sessionid_ss）"
            else -> "登录态：cookie ${c.length} 字符，未见 sessionid_ss"
        }
    }

    fun clearLogin() {
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
        webViewRef.value?.clearCache(true)
        refreshCookieInfo()
        webViewRef.value?.loadUrl("https://www.douyin.com/")
        addLog("已清除 WebView Cookie / 站点数据，返回首页重新登录")
    }

    fun interceptFeed(url: String): WebResourceResponse? {
        addLog("拦截 feed 请求：${url.take(72)}…")
        return try {
            val cookie = CookieManager.getInstance().getCookie(url).orEmpty()
            val rb = Request.Builder().url(url).get()
                .header("User-Agent", DESKTOP_UA)
                .header("Referer", "https://www.douyin.com/")
                .header("Accept", "application/json, text/plain, */*")
            if (cookie.isNotEmpty()) rb.header("Cookie", cookie)
            val t0 = System.currentTimeMillis()
            probeHttp.newCall(rb.build()).execute().use { resp ->
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                val text = String(bytes, Charsets.UTF_8)
                val ms = System.currentTimeMillis() - t0
                val summary = summarizeFeed(text)
                AppLogger.i(TAG, "feed HTTP=${resp.code} bytes=${bytes.size} ms=$ms")
                main.post { feedSummary = summary }
                addLog("feed 响应 HTTP ${resp.code} · ${bytes.size}B · ${ms}ms")
                val headers = HashMap<String, String>()
                resp.headers.forEach { (k, v) ->
                    val lk = k.lowercase()
                    if (lk != "content-encoding" && lk != "content-length" && lk != "transfer-encoding") {
                        headers[k] = v
                    }
                }
                val mime = resp.header("Content-Type")?.substringBefore(';')?.trim()
                    ?.ifEmpty { null } ?: "application/json"
                WebResourceResponse(
                    mime, "utf-8", resp.code, resp.message.ifEmpty { "OK" },
                    headers, ByteArrayInputStream(bytes)
                )
            }
        } catch (e: Exception) {
            addLog("feed 转发失败：${e.javaClass.simpleName}: ${e.message}")
            AppLogger.w(TAG, "feed 转发失败", e)
            null
        }
    }

    LaunchedEffect(Unit) {
        WebView.setWebContentsDebuggingEnabled(true)
        val uid = withContext(Dispatchers.IO) {
            runCatching {
                SettingsRepository(context.applicationContext).current().bloggerSecUid
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: Constants.SEC_UID
        }
        val url = "https://www.douyin.com/user/$uid"
        targetUrl = url
        addLog("目标：$url")
        refreshCookieInfo()
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef.value?.stopLoading()
                webViewRef.value?.destroy()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("WebView 抓取测试（PoC）") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors()
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 200.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    "① 在下方页面点右上角「登录」→ 手机号验证码登录（一次即可，建议用专用小号，别用主号）",
                    fontSize = 12.sp, color = Ink900
                )
                Text(
                    "② 登录后点「重载主页」，等待拦截到作品列表；结果见下",
                    fontSize = 12.sp, color = Ink60
                )
                Text(feedSummary, fontSize = 13.sp, color = Ink900,
                    modifier = Modifier.padding(top = 4.dp))
                Text(cookieInfo, fontSize = 11.sp, color = Ink60)
                logs.forEach { line ->
                    Text(line, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = Ink60)
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Button(onClick = {
                    refreshCookieInfo()
                    val url = targetUrl
                    if (url.isNotEmpty()) webViewRef.value?.loadUrl(url)
                }) { Text("重载主页") }
                OutlinedButton(onClick = {
                    refreshCookieInfo()
                    webViewRef.value?.reload()
                }) { Text("刷新当前页") }
                OutlinedButton(onClick = { clearLogin() }) { Text("清除登录态") }
            }
            // 等 LaunchedEffect 读出当前博主 secUid 再创建 WebView 并加载：
            // 避免换博主后首次打开先加载默认博主（旧实现 targetUrl 初始写死 Constants.SEC_UID）。
            if (targetUrl.isNotEmpty()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.userAgentString = DESKTOP_UA
                        settings.setSupportZoom(true)
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                addLog("页面完成：${view?.title ?: ""} | ${url?.take(60) ?: ""}")
                                refreshCookieInfo()
                            }

                            override fun onReceivedError(
                                view: WebView?, request: WebResourceRequest?, error: WebResourceError?
                            ) {
                                if (request?.isForMainFrame == true) {
                                    addLog("主文档加载错误：${error?.errorCode} ${error?.description}")
                                }
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?, request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val req = request ?: return null
                                val url = req.url?.toString() ?: return null
                                if (!url.contains(FEED_PATH)) return null
                                return interceptFeed(url)
                            }
                        }
                        webViewRef.value = this
                        loadUrl(targetUrl)
                    }
                }
                )
            }
        }
    }
}
