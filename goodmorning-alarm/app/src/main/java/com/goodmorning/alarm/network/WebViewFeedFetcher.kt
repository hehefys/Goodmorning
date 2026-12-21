package com.goodmorning.alarm.network

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.goodmorning.alarm.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 本机直抓（方案 B2）：在 App 进程内用系统 WebView（Chromium）打开抖音博主主页，
 * 拦截页面自己发出的 `/aweme/v1/web/aweme/post/` 请求，用 WebView 自己的 Cookie 重放拿到原始 JSON。
 *
 * 与 dyproxy 的浏览器抓取同原理：签名与设备指纹由 WebView 自己完成，不逆向任何算法。
 * 登录态保存在 App 的 WebView Cookie 存储（与「设置→关于→WebView 抓取测试」页面共用同一 CookieManager，
 * 在那边登录一次即可；失效后同样在那边重新登录）。
 */
object WebViewFeedFetcher {

    private const val TAG = "GMA/WebFetcher"
    private const val FEED_PATH = "/aweme/v1/web/aweme/post/"
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Safari/537.36"
    private const val FETCH_TIMEOUT_MS = 30_000L

    /** 抓取失败（超时 / 未登录 / 重放异常 / 响应异常） */
    class FetchException(message: String) : Exception(message)

    private val http: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    private val lock = Mutex()
    private val main = Handler(Looper.getMainLooper())

    private var webView: WebView? = null
    private var pending: Pending? = null

    private class Pending(
        val onSuccess: (String) -> Unit,
        val onError: (String) -> Unit
    )

    /**
     * 抓取指定博主主页的 feed 原始 JSON（含 aweme_list）。
     * 内部切主线程创建/驱动 WebView，结果回到调用协程所在线程；同一时刻只跑一个抓取。
     */
    suspend fun fetchFeedJson(
        context: Context,
        secUid: String,
        timeoutMs: Long = FETCH_TIMEOUT_MS
    ): String = lock.withLock {
        val appContext = context.applicationContext
        val result = withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<String> { cont ->
                    ensureWebView(appContext)
                    val p = Pending(
                        onSuccess = { if (cont.isActive) cont.resume(it) },
                        onError = { if (cont.isActive) cont.resumeWithException(FetchException(it)) }
                    )
                    pending = p
                    cont.invokeOnCancellation {
                        main.post { if (pending === p) pending = null }
                    }
                    AppLogger.i(TAG, "加载博主主页：${secUid.take(16)}…")
                    webView?.loadUrl("https://www.douyin.com/user/$secUid")
                }
            }
        }
        if (result == null) {
            pending = null
            throw FetchException(
                "WebView 抓取超时（${timeoutMs}ms）：可能未登录或登录态失效，请到「设置→关于→WebView 抓取测试」重新登录"
            )
        }
        result
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebView(ctx: Context) {
        if (webView != null) return
        val wv = WebView(ctx)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.useWideViewPort = true
        wv.settings.loadWithOverviewMode = true
        wv.settings.userAgentString = DESKTOP_UA
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?, request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                if (!url.contains(FEED_PATH)) return null
                return interceptFeed(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                AppLogger.i(TAG, "主页加载完成：${view?.title ?: ""}")
            }
        }
        webView = wv
    }

    /**
     * 在 WebView 的 IO 线程里同步重放 feed 请求：拿到原始 JSON 就交给等待中的协程，
     * 同时把响应原样回给 WebView 让页面正常渲染（不打断页面自己的后续逻辑）。
     */
    private fun interceptFeed(url: String): WebResourceResponse? {
        val p = pending ?: return null
        val t0 = System.currentTimeMillis()
        return try {
            val cookie = CookieManager.getInstance().getCookie(url).orEmpty()
            val rb = Request.Builder().url(url).get()
                .header("User-Agent", DESKTOP_UA)
                .header("Referer", "https://www.douyin.com/")
                .header("Accept", "application/json, text/plain, */*")
            if (cookie.isNotEmpty()) rb.header("Cookie", cookie)
            http.newCall(rb.build()).execute().use { resp ->
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                val text = String(bytes, Charsets.UTF_8)
                val ms = System.currentTimeMillis() - t0
                AppLogger.i(TAG, "feed 重放 HTTP=${resp.code} bytes=${bytes.size} ms=$ms")
                if (resp.code == 200 && bytes.isNotEmpty()) {
                    main.post {
                        if (pending === p) {
                            pending = null
                            p.onSuccess(text)
                        }
                    }
                } else {
                    val reason = if (resp.code != 200) "HTTP ${resp.code}" else "空响应"
                    main.post {
                        if (pending === p) {
                            pending = null
                            p.onError("feed $reason（bytes=${bytes.size}，可能登录态失效）")
                        }
                    }
                }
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
            AppLogger.w(TAG, "feed 重放异常", e)
            main.post {
                if (pending === p) {
                    pending = null
                    p.onError("feed 重放失败：${e.javaClass.simpleName}: ${e.message}")
                }
            }
            null
        }
    }
}
