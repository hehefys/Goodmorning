package com.goodmorning.alarm.network

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.goodmorning.alarm.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 本机直抓（方案 B2）：在 App 进程内用系统 WebView（Chromium）打开抖音博主主页，
 * 由浏览器自己发出 `/aweme/v1/web/aweme/post/` 请求；页面里注入的 JS hook（文档起始脚本优先，
 * 不支持时退回 onPageStarted 注入）读到响应文本后经 JavascriptInterface 回传 Native。
 *
 * 与早期"shouldInterceptRequest + OkHttp 重放"版本的区别：请求完全由 Chromium 发出（TLS/HTTP2
 * 指纹与正常浏览一致），风控视角就是一次普通的网页浏览。
 * 登录态保存在 App 的 WebView Cookie 存储（与「设置→关于→WebView 抓取测试」页面共用同一
 * CookieManager，在那边登录一次即可；失效后同样在那边重新登录）。
 */
object WebViewFeedFetcher {

    private const val TAG = "GMA/WebFetcher"
    private const val FETCH_TIMEOUT_MS = 30_000L

    /** 抓取失败（超时 / 未登录 / 响应异常） */
    class FetchException(message: String) : Exception(message)

    private val lock = Mutex()
    private val main = Handler(Looper.getMainLooper())

    private var webView: WebView? = null

    /** 当前等待中的抓取；JavaBridge 线程/主线程/协程都会读写 → @Volatile */
    @Volatile
    private var pending: Pending? = null

    private class Pending(
        val onSuccess: (String) -> Unit,
        val onError: (String) -> Unit
    )

    /** 页面 JS 调用的桥：把 feed 响应文本送回 Native（在 WebView 的 JavaBridge 线程回调） */
    private class FeedBridge(private val onFeed: (String) -> Unit) {
        @JavascriptInterface
        fun onFeedResponse(json: String?) {
            if (!json.isNullOrEmpty()) onFeed(json)
        }
    }

    /**
     * 注入到页面（document start / onPageStarted，幂等）：
     * hook XHR.open/send 与 fetch，命中 feed 路径就把响应文本交给 window.__gmBridge.onFeedResponse。
     */
    private val HOOK_JS = """
        (function () {
          if (window.__gmHook) return;
          window.__gmHook = true;
          function send(t) {
            try { if (t && t.length > 2 && window.__gmBridge) window.__gmBridge.onFeedResponse(t); } catch (e) {}
          }
          try {
            var XO = XMLHttpRequest.prototype.open, XS = XMLHttpRequest.prototype.send;
            XMLHttpRequest.prototype.open = function (m, u) { this.__gmUrl = String(u); return XO.apply(this, arguments); };
            XMLHttpRequest.prototype.send = function () {
              var x = this;
              x.addEventListener('load', function () {
                try {
                  if (x.__gmUrl && x.__gmUrl.indexOf('/aweme/v1/web/aweme/post/') >= 0) {
                    var t = '';
                    if (x.responseType === '' || x.responseType === 'text') t = x.responseText;
                    else if (x.responseType === 'json') t = JSON.stringify(x.response);
                    send(t);
                  }
                } catch (e) {}
              });
              return XS.apply(this, arguments);
            };
          } catch (e) {}
          try {
            var OF = window.fetch;
            if (OF) {
              window.fetch = function (input, init) {
                var u = (typeof input === 'string') ? input : (input && input.url) || '';
                var p = OF.apply(this, arguments);
                if (u.indexOf('/aweme/v1/web/aweme/post/') >= 0) {
                  p.then(function (r) {
                    try { r.clone().text().then(function (t) { send(t); }); } catch (e) {}
                  }).catch(function () {});
                }
                return p;
              };
            }
          } catch (e) {}
        })();
    """.trimIndent()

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
                        main.post {
                            if (pending === p) pending = null
                            runCatching { webView?.stopLoading() }
                        }
                    }
                    AppLogger.i(TAG, "加载博主主页（JS 抓取）：${secUid.take(16)}…")
                    webView?.loadUrl("https://www.douyin.com/user/$secUid")
                }
            }
        }
        if (result == null) {
            // 超时：置空 pending 并停止页面加载（统一在主线程收尾，避免桥回调继续消费）
            pending = null
            main.post { runCatching { webView?.stopLoading() } }
            AppLogger.w(TAG, "抓取超时（${timeoutMs}ms），已停止页面加载")
            throw FetchException(
                "WebView 抓取超时（${timeoutMs}ms）：可能未登录或登录态失效，请到「设置→关于→WebView 抓取测试」重新登录"
            )
        }
        // 抓完停掉页面加载（降低后台占用）；下一次抓取会重新 loadUrl
        main.post { runCatching { webView?.stopLoading() } }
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
        wv.addJavascriptInterface(FeedBridge { json -> onBridgeFeed(json) }, "__gmBridge")

        // 1) 首选 document-start 脚本：在页面任何脚本之前注入（需要 WebView 支持）
        val docStartInstalled = runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(
                    wv, HOOK_JS, setOf("https://www.douyin.com", "https://*.douyin.com")
                )
                true
            } else false
        }.getOrElse {
            AppLogger.w(TAG, "document-start 注入不可用：${it.message}")
            false
        }
        AppLogger.i(TAG, "document-start 注入=${if (docStartInstalled) "ok" else "fallback(onPageStarted)"}")

        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                injectHook(view)
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                injectHook(view)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectHook(view)
                AppLogger.i(TAG, "主页加载完成：${view?.title ?: ""}")
            }

            // 主文档加载失败（断网/DNS/连接失败）：立即失败返回，不再傻等 30s 超时
            override fun onReceivedError(
                view: WebView?, request: WebResourceRequest?, error: WebResourceError?
            ) {
                if (request?.isForMainFrame != true) return
                failPending("主页加载失败（${error?.errorCode}：${error?.description}）")
                main.post { runCatching { view?.stopLoading() } }
            }

            // 渲染进程崩溃/被杀：销毁并置空单例 WebView（下次抓取自动重建），返回 true 避免整 App 闪退
            override fun onRenderProcessGone(
                view: WebView?, detail: RenderProcessGoneDetail?
            ): Boolean {
                AppLogger.e(
                    TAG,
                    "WebView 渲染进程异常退出（didCrash=${detail?.didCrash()}），销毁并重建"
                )
                if (webView === view) webView = null
                runCatching { view?.destroy() }
                failPending("WebView 渲染进程异常退出，已自动重置，请重试同步")
                return true
            }
        }
        webView = wv
    }

    /** 失败回调（WebViewClient 回调在主线程）：仅当仍是当前请求时消费 pending */
    private fun failPending(reason: String) {
        val p = pending ?: return
        pending = null
        AppLogger.w(TAG, "抓取失败：$reason")
        p.onError(reason)
    }

    private fun injectHook(view: WebView?) {
        runCatching { view?.evaluateJavascript(HOOK_JS, null) }
    }

    /** FeedBridge 回调（JavaBridge 线程）：把响应文本交给等待中的协程 */
    private fun onBridgeFeed(json: String) {
        val p = pending ?: return
        if (!DouyinFeedMapper.isUsableFeedResponse(json)) {
            // 页面可能先发空/无效的同路径请求（前置请求/空列表/status_code 非 0）：
            // 直接忽略、继续等真正的作品列表响应，避免提前消费 pending
            AppLogger.w(
                TAG,
                "忽略无效/空 feed 响应（chars=${json.length}，" +
                    "status_code=${DouyinFeedMapper.peekStatusCode(json)}），继续等待"
            )
            return
        }
        val bytes = json.length // 近似字符数，足够判断规模
        main.post {
            if (pending === p) {
                pending = null
                AppLogger.i(TAG, "feed 响应（JS 桥）：chars=$bytes")
                p.onSuccess(json)
            }
        }
    }

    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Safari/537.36"
}
