package dev.jishu.agent.core

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 在线下载构建环境包（rootfs.bin）到外部存储，供 [RootfsInstaller] 解压。
 *
 * 为什么单独做下载器：轻量包不内置约 736MB 的 rootfs，以往要用户手动把 rootfs.bin
 * 放到 /sdcard/JiShu-env/，现在改成从一个可配置 URL 自动下载 → 校验 → 落地，
 * 下载完成后直接复用 RootfsInstaller.install（它读 external 文件解压到 /data/jishu/rootfs）。
 *
 * 设计要点：
 *   1. 流式下载（64K 缓冲），不把 736MB 读进内存；
 *   2. 先写 .part 临时文件，校验通过后才 rename，避免半成品被当成完整包；
 *   3. 支持取消（[cancel]），取消即删临时文件，不残留垃圾；
 *   4. 服务器给了 Content-Length 就报真实百分比并校验下满，没有就只报已下载字节；
 *   5. 网络 / HTTP / IO 全容错，任何失败都返回 Outcome(false, 原因)，不抛到调用方。
 */
object RootfsDownloader {

    data class Outcome(
        val ok: Boolean,
        val message: String,
        val bytes: Long = 0,
        val seconds: Long = 0,
    )

    private val cancelled = AtomicBoolean(false)

    /** 取消正在进行的下载；无下载时调用也安全。 */
    fun cancel() {
        cancelled.set(true)
    }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            // 736MB 大文件不该被整体超时打断，关掉 callTimeout
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    /**
     * 下载 [url] 到 [dest]。阻塞直到完成 / 失败 / 取消。
     *
     * Eta 式多镜像 fallback：GitHub release 裸连国内常只有几十 KB/s，
     * 对 github.com / raw.githubusercontent.com 源自动加 gh-proxy.com 代理前缀优先试，
     * 失败再回退原始地址，最大化国内下载速度。
     *
     * @param onProgress 百分比 0..99 + 人类可读细节
     * @param onLog      关键节点日志
     */
    fun download(
        url: String,
        dest: File,
        onProgress: (percent: Int, detail: String) -> Unit = { _, _ -> },
        onLog: (String) -> Unit = {},
    ): Outcome {
        val candidates = buildList {
            if (url.contains("github.com", ignoreCase = true) ||
                url.contains("raw.githubusercontent.com", ignoreCase = true)
            ) {
                add("https://gh-proxy.com/$url")
            }
            add(url)
        }.distinct()
        var lastMsg = ""
        candidates.forEachIndexed { idx, u ->
            if (candidates.size > 1) onLog("尝试镜像 ${idx + 1}/${candidates.size}：$u")
            val r = downloadOnce(u, dest, onProgress, onLog)
            if (r.ok) return r
            lastMsg = r.message
            if (idx < candidates.size - 1) onLog("镜像失败（${r.message}），切换下一个")
        }
        return Outcome(false, lastMsg.ifBlank { "下载失败：所有镜像均无法连接" })
    }

    /** 单地址下载（被 [download] 的多镜像循环调用）。 */
    private fun downloadOnce(
        url: String,
        dest: File,
        onProgress: (percent: Int, detail: String) -> Unit,
        onLog: (String) -> Unit,
    ): Outcome {
        val t0 = System.currentTimeMillis()
        // 基本校验：地址必须形如 http(s)://，避免把奇怪字符串丢给 OkHttp
        if (url.isBlank()) return Outcome(false, "未配置下载地址")
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return Outcome(false, "下载地址必须以 http:// 或 https:// 开头")
        }
        cancelled.set(false)

        val parent = dest.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        // 临时文件与目标同目录，rename 才是同分区原子操作
        val tmp = File(dest.parentFile, dest.name + ".part")

        return try {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return Outcome(false, "下载失败：服务器返回 HTTP ${resp.code}")
                }
                val body = resp.body ?: return Outcome(false, "下载失败：响应为空")
                val total = body.contentLength() // 未知为 -1L
                onLog("开始下载：$url（${if (total > 0) "${total / 1024 / 1024}MB" else "大小未知"}）")

                var read = 0L
                tmp.outputStream().use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (cancelled.get()) {
                                tmp.delete()
                                return Outcome(false, "下载已取消", read, (System.currentTimeMillis() - t0) / 1000)
                            }
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            read += n
                            val pct = if (total > 0) (read * 100 / total).toInt().coerceIn(0, 99) else 0
                            val mb = read / 1024 / 1024
                            val detail = if (total > 0) "已下载 ${mb}MB / ${total / 1024 / 1024}MB"
                            else "已下载 ${mb}MB"
                            onProgress(pct, detail)
                        }
                        out.flush()
                    }
                }

                // 大小校验：服务器给了 Content-Length 就必须下满，否则按失败处理
                if (total > 0 && read != total) {
                    tmp.delete()
                    return Outcome(false, "下载不完整：$read / $total 字节", read, (System.currentTimeMillis() - t0) / 1000)
                }
                if (read <= 0) {
                    tmp.delete()
                    return Outcome(false, "下载失败：文件为空")
                }
                // 落地前确保旧包删掉(没删掉 rename 一定失败)；rename 失败回退流复制
                if (dest.exists() && !dest.delete()) {
                    tmp.delete()
                    return Outcome(false, "落地失败：无法删除旧文件 ${dest.name}", read, (System.currentTimeMillis() - t0) / 1000)
                }
                if (!tmp.renameTo(dest)) {
                    try {
                        tmp.inputStream().use { inp -> dest.outputStream().use { out -> inp.copyTo(out) } }
                        tmp.delete()
                    } catch (e: Exception) {
                        tmp.delete()
                        return Outcome(false, "落地失败：${e.message ?: e.javaClass.simpleName}", read, (System.currentTimeMillis() - t0) / 1000)
                    }
                }
                val secs = (System.currentTimeMillis() - t0) / 1000
                onLog("下载完成：${read / 1024 / 1024}MB，用时 ${secs}s")
                Outcome(true, "下载完成 ${read / 1024 / 1024}MB（用时 ${secs}s）", read, secs)
            }
        } catch (e: Exception) {
            // 任何网络 / IO 异常都吞掉并转成失败结论，临时文件清掉
            tmp.delete()
            Outcome(false, "下载异常：${e.message ?: e.javaClass.simpleName}", 0, (System.currentTimeMillis() - t0) / 1000)
        }
    }
}
