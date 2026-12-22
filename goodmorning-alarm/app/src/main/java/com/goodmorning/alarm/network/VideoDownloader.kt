package com.goodmorning.alarm.network

import com.goodmorning.alarm.util.AppLogger
import com.goodmorning.alarm.util.Constants
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 视频下载器：协程可取消实现（OkHttp enqueue + suspendCancellableCoroutine）。
 *
 * 外层 `withTimeoutOrNull` 取消协程时立即 `call.cancel()` 并清理 `.part`，
 * 不再出现「阻塞 execute() 挂死、外层超时也打断不了」的情况；
 * `Http.downloadClient` 的 `callTimeout(45s)` 作为第二道总时长封顶。
 *
 * 流程：OkHttp（移动端 UA + Referer + 自动跟随 302）→ 写 {dest}.part →
 * 校验 Content-Length 与 mp4 魔数 → 原子 rename 为目标文件；任何异常都清掉 `.part`。
 */
class VideoDownloader {

    /**
     * 下载 [url] 到 [dest]（dest 形如 filesDir/videos/12月22日.mp4）。
     * @return 下载成功的本地文件（即 [dest]）
     * @throws IOException 网络/校验/取消失败（由 SyncEngine 归入 DOWNLOAD: 错误码）
     */
    suspend fun download(url: String, dest: File): File {
        if (!url.startsWith("http")) throw IOException("非法下载地址: $url")
        val partFile = File(dest.parentFile, dest.name + ".part")
        dest.parentFile?.let { if (!it.exists()) it.mkdirs() }

        val request = Request.Builder().url(url).get().build()
        val call = Http.downloadClient.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                runCatching { call.cancel() }
                runCatching { if (partFile.exists()) partFile.delete() }
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    runCatching { if (partFile.exists()) partFile.delete() }
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use { resp ->
                            if (!resp.isSuccessful) {
                                throw IOException("HTTP ${resp.code}：${resp.message}")
                            }
                            val body = resp.body ?: throw IOException("响应体为空")
                            val expectedLength = body.contentLength()

                            // 写 .part 中间文件
                            body.byteStream().use { input ->
                                partFile.outputStream().use { output ->
                                    input.copyTo(output, BUFFER_SIZE)
                                }
                            }

                            // 校验一：大小（服务器给定了 Content-Length 时必须一致）
                            val actualLength = partFile.length()
                            if (expectedLength > 0 && actualLength != expectedLength) {
                                partFile.delete()
                                throw IOException("大小校验失败：期望 $expectedLength 实际 $actualLength")
                            }
                            // 校验二：mp4 魔数（第 4-8 字节应为 "ftyp"）
                            if (!isMp4File(partFile)) {
                                partFile.delete()
                                throw IOException("文件魔数校验失败（非 mp4，可能是防盗链错误页）")
                            }

                            // 原子 rename 为最终文件
                            if (dest.exists()) dest.delete()
                            if (!partFile.renameTo(dest)) {
                                partFile.delete()
                                throw IOException("rename 失败：${partFile.path}")
                            }
                            AppLogger.i(TAG, "下载完成 ${dest.name}（${actualLength / 1024}KB）")
                        }
                        if (cont.isActive) cont.resume(dest)
                    } catch (e: Exception) {
                        runCatching { if (partFile.exists()) partFile.delete() }
                        val ioe = e as? IOException ?: IOException("下载失败：${e.message}", e)
                        if (cont.isActive) cont.resumeWithException(ioe)
                    }
                }
            })
        }
    }

    /** 检查文件头是否为 mp4 容器（ftyp box） */
    private fun isMp4File(file: File): Boolean {
        if (file.length() < MIN_VALID_FILE_BYTES) return false
        return file.inputStream().use { input ->
            val header = ByteArray(12)
            val read = input.read(header)
            read >= 12 &&
                header[4] == 'f'.code.toByte() &&
                header[5] == 't'.code.toByte() &&
                header[6] == 'y'.code.toByte() &&
                header[7] == 'p'.code.toByte()
        }
    }

    private companion object {
        const val TAG = Constants.TAG_PREFIX + "Download"
        const val BUFFER_SIZE = 64 * 1024
        const val MIN_VALID_FILE_BYTES = 64 * 1024L
    }
}
