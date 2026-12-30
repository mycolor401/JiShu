package dev.jishu.agent.core

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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
        /** 本次下载内容的 sha256（算不出来为空串）。TOFU 记账用：首次下载后存下来当基准。 */
        val sha256: String = "",
    )

    private val cancelled = AtomicBoolean(false)

    /**
     * 当前在跑的下载连接。
     *
     * 光置标志不够：线程可能正阻塞在 `input.read(buf)` 上（readTimeout 60 秒），
     * 那一整段时间里「取消」按钮点了也不会有任何反应。cancel() 里顺手
     * `call.cancel()` 能立刻把连接掐掉，read 马上抛 IOException 返回。
     */
    @Volatile
    private var currentCall: okhttp3.Call? = null

    /** 取消正在进行的下载；无下载时调用也安全。 */
    fun cancel() {
        cancelled.set(true)
        runCatching { currentCall?.cancel() }
    }

    /** 共享连接池的大文件下载客户端：callTimeout=0，736MB 不会被整体超时打断。 */
    private val client: OkHttpClient get() = Http.download

    /**
     * 下载 [url] 到 [dest]。阻塞直到完成 / 失败 / 取消。
     *
     * Eta 式多镜像 fallback：GitHub release 裸连国内常只有几十 KB/s，
     * 对 github.com / raw.githubusercontent.com 源自动加 gh-proxy.com 代理前缀优先试，
     * 失败再回退原始地址，最大化国内下载速度。
     *
     * 完整性：传了 [expectedSha256] 就在 .part 上先算 sha256，不符直接删包拒绝 ——
     * 旧实现只看 Content-Length，镜像被劫持/地址填错时无法分辨「换了个 rootfs」。
     * 内置环境（[dev.jishu.agent.ui.LinuxEnv.sha256]）配了值就会传进来；
     * 用户自填地址可留空（这时仍受「必须 https」约束）。
     *
     * @param expectedSha256 期望的 sha256（小写十六进制）；空 = 不做内容校验
     * @param onProgress 百分比 0..99 + 人类可读细节
     * @param onLog      关键节点日志
     */
    fun download(
        url: String,
        dest: File,
        expectedSha256: String? = null,
        onProgress: (percent: Int, detail: String) -> Unit = { _, _ -> },
        onLog: (String) -> Unit = {},
    ): Outcome {
        // 取消标志只在一次下载开始时复位。
        // 旧代码把它放在 downloadOnce 里，于是「用户点取消」之后，
        // 多镜像循环切到下一个地址时又把标志清回 false，取消被无声吃掉、继续下。
        cancelled.set(false)
        // HTTP 只允许本地源（自己搭的局域网/本机服务）；公网必须 https。
        // 远程 HTTP 意味着 rootfs 可以被中间人整体替换 —— 那是有 root 的环境包。
        if (!isAllowedUrl(url)) {
            return Outcome(false, "下载地址被拒绝：公网地址必须用 https（http 只允许本机/局域网源）")
        }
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
            if (cancelled.get()) return Outcome(false, "下载已取消")
            if (candidates.size > 1) onLog("尝试镜像 ${idx + 1}/${candidates.size}：$u")
            val r = downloadOnce(u, dest, expectedSha256, onProgress, onLog)
            if (r.ok) return r
            if (cancelled.get()) return r
            lastMsg = r.message
            if (idx < candidates.size - 1) onLog("镜像失败（${r.message}），切换下一个")
        }
        return Outcome(false, lastMsg.ifBlank { "下载失败：所有镜像均无法连接" })
    }

    /**
     * URL 白名单：https 一律允许；http 只允许本机/局域网地址。
     *
     * 判据看 host 字面量，不做 DNS 解析（解析结果可能是内网穿透/公网混合，
     * 解析一次也挡不住重绑定）。够用的口径：`localhost`、`127.*`、`10.*`、
     * `192.168.*`、`172.16-31.*`、`[::1]`，以及没有点号的纯主机名（局域网 mDNS 名字）。
     */
    internal fun isAllowedUrl(url: String): Boolean {
        val u = url.toHttpUrlOrNull() ?: return false
        if (u.scheme.equals("https", ignoreCase = true)) return true
        if (!u.scheme.equals("http", ignoreCase = true)) return false
        val host = u.host.lowercase()
        if (host == "localhost" || host == "::1" || host == "[::1]") return true
        if (host.startsWith("127.")) return true
        if (host.startsWith("10.")) return true
        if (host.startsWith("192.168.")) return true
        if (host.startsWith("172.")) {
            val second = host.split('.').getOrNull(1)?.toIntOrNull() ?: return false
            return second in 16..31
        }
        // 纯主机名（没有点号）= 局域网/内网名，如 mynas、buildbox
        return !host.contains('.')
    }

    /** 单地址下载（被 [download] 的多镜像循环调用）。 */
    private fun downloadOnce(
        url: String,
        dest: File,
        expectedSha256: String?,
        onProgress: (percent: Int, detail: String) -> Unit,
        onLog: (String) -> Unit,
    ): Outcome {
        val t0 = System.currentTimeMillis()
        // 基本校验：地址必须形如 http(s)://，避免把奇怪字符串丢给 OkHttp
        if (url.isBlank()) return Outcome(false, "未配置下载地址")
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return Outcome(false, "下载地址必须以 http:// 或 https:// 开头")
        }

        val parent = dest.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        // 临时文件与目标同目录，rename 才是同分区原子操作
        val tmp = File(dest.parentFile, dest.name + ".part")

        return try {
            val req = Request.Builder().url(url).build()
            val call = client.newCall(req)
            // 挂上当前连接：cancel() 靠它把阻塞中的 read 立刻掐断（否则要等 60s 读超时）
            currentCall = call
            call.execute().use { resp ->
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
                /*
                 * 内容校验：期望值给了就必须一致，不一致直接删包拒绝。
                 *
                 * 为什么必须有：Content-Length 只保证「收够了字节数」，挡不住
                 * 「换了一个同样大小的恶意 rootfs」。这是要解压成可执行环境的包，
                 * 校验不过就绝不能落地 —— 也不能退回给用户「你自己判断」。
                 * 在 .part 上算，算完通过才 rename，失败时 .part 一删，旧包不受影响。
                 *
                 * **无论是否传了期望值都算一遍**：调用方（EnvInstallState）要靠这个值做
                 * TOFU 记账（首次下载记下指纹，以后每次都要求一致）。
                 * 1434 时内置环境的 sha256 全是空串 ⇒ 整段校验从没跑过，
                 * 「sha256 校验」只是代码里的一句话。
                 */
                onProgress(99, "校验 sha256")
                val got = sha256Of(tmp)
                if (!expectedSha256.isNullOrBlank() && !got.equals(expectedSha256.trim(), ignoreCase = true)) {
                    tmp.delete()
                    return Outcome(
                        false,
                        "校验失败：下载内容与期望的 sha256 不一致" +
                            "（期望 ${expectedSha256.take(16)}…，实际 ${got.take(16)}…）。" +
                            "可能下载源被改动或不是同一个版本，已丢弃未落地。",
                        read, (System.currentTimeMillis() - t0) / 1000,
                    )
                }
                if (!expectedSha256.isNullOrBlank()) onLog("sha256 校验通过")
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
                // 把内容指纹带出去：调用方要做 TOFU 记账（首次记下，以后必须一致）
                Outcome(true, "下载完成 ${read / 1024 / 1024}MB（用时 ${secs}s）", read, secs, got)
            }
        } catch (e: Exception) {
            // 任何网络 / IO 异常都吞掉并转成失败结论，临时文件清掉
            tmp.delete()
            // 用户点取消时连接被掐断，read 抛出的是 IOException("Canceled")——
            // 那不是「下载异常」，得报回「下载已取消」，否则界面显示一句看不懂的英文。
            if (cancelled.get()) {
                Outcome(false, "下载已取消", 0, (System.currentTimeMillis() - t0) / 1000)
            } else {
                Outcome(false, "下载异常：${e.message ?: e.javaClass.simpleName}", 0, (System.currentTimeMillis() - t0) / 1000)
            }
        } finally {
            // 连接用完就摘掉：留着旧 Call 会让下一次 cancel() 去掐一条早就结束的连接。
            currentCall = null
        }
    }

    /**
     * 流式算 sha256（128K 缓冲，736MB 的包也不会进内存）。
     * 出错返回空串 —— 调用方比对时必然不相等，等于校验失败，不会误放行。
     */
    internal fun sha256Of(f: File): String = runCatching {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault("")
}
