package dev.jishu.agent.core

import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 在线更新：查 GitHub 最新发布 → 下载 APK → 交给系统安装。
 *
 * 为什么需要它：以前升级只能自己去 GitHub Releases 页面找包、手动下载、手动装，
 * 用户根本不知道「有没有新版本」。这里把它做成「关于」页里一个按钮。
 *
 * 三个设计点：
 *  1. **镜像优先**：GitHub 直连在国内实测只有 200KB/s 左右，gh-proxy 前缀能跑到
 *     1.2MB/s（约 5 倍）。所以下载前先用 Range 探测 128KB 各镜像的首段耗时、
 *     按实测速度排个序再下，而不是写死「永远走代理」——代理本身也会挂。
 *  2. **纯逻辑可单测**：构建号解析 / 笔记解析 / 镜像候选不进 Android 依赖，
 *     单独拿出来做纯函数（见 UpdaterTest）。
 *  3. **下载与校验**：流式写 .part、按 Content-Length 校验下满、GitHub 给了
 *     digest 就核一遍 sha256，全过了才 rename 成正式文件——半截包绝不能拿去装。
 */
data class RemoteAsset(
    val name: String,
    val url: String,
    val size: Long,
    val sha256: String? = null,
)

/** GitHub 上最新的一个发布。 */
data class RemoteRelease(
    val tag: String,
    val code: Int,
    val title: String,
    val apk: RemoteAsset?,
    val notes: List<ReleaseNote.Group>,
    val pageUrl: String,
) {
    /** 给人看的版本：「v1.2.8(1399)」。 */
    val versionLabel: String
        get() {
            val m = Regex("""v?\d+\.\d+(\.\d+)?""").find(tag)?.value
            val name = when {
                m == null -> tag
                m.startsWith("v") || m.startsWith("V") -> m
                else -> "v$m"
            }
            return if (code > 0) "$name($code)" else name
        }

    val sizeText: String get() = apk?.let { Updater.humanSize(it.size) } ?: ""
}

object Updater {

    /** 国内加速前缀：实测比直连快 4~5 倍，失败会自动回退到原始地址。 */
    const val MIRROR = "https://gh-proxy.com/"

    /** GitHub API 的「最新发布」端点（与 AppMeta.REPO_URL 同一个仓库）。 */
    const val API_URL = "https://api.github.com/repos/mycolor401/JiShu/releases/latest"

    data class Outcome(val ok: Boolean, val message: String)

    // ---------------- 纯逻辑（可单测） ----------------

    /**
     * 镜像候选：GitHub 域名前插加速前缀，原始地址永远留在最后兜底。
     * 非 GitHub 地址不插（代理只认 GitHub 路径，乱插只会 404）。
     */
    fun candidates(url: String): List<String> = buildList {
        if (url.contains("github.com", true) ||
            url.contains("githubusercontent.com", true) ||
            url.contains("githubusercontent", true)
        ) {
            add(MIRROR + url)
        }
        add(url)
    }.distinct()

    fun humanSize(bytes: Long): String = when {
        bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / 1024.0 / 1024 / 1024)
        bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024)
        bytes >= 1024L -> "%.0f KB".format(bytes / 1024.0)
        else -> "$bytes B"
    }

    /**
     * 从 tag / 标题 / 文件名里抠出构建号（versionCode）：
     *   v1.2.8-1398 → 1398；机枢 v1.2.8 (1398) → 1398；JiShu-v1.2.8.1398.apk → 1398。
     * 取最后一段 ≥3 位的纯数字——versionName 的段落是 1、2、8，最长 1 位，不会混淆。
     */
    fun parseCode(text: String): Int {
        val nums = Regex("""\d+""").findAll(text).map { it.value }.toList()
        val last = nums.lastOrNull { it.length >= 3 } ?: return 0
        return last.toIntOrNull() ?: 0
    }

    /** 远端是否比本地新：只看构建号（versionCode 单调自增，比 versionName 可靠）。 */
    fun isNewer(remote: RemoteRelease, localCode: Int): Boolean =
        remote.code > 0 && localCode > 0 && remote.code > localCode

    /** 发布信息的缓存有效期（毫秒）。 */
    const val RELEASE_CACHE_TTL_MS: Long = 60_000L

    /**
     * 要不要重新拉一次发布信息。
     *
     * 出过的事故：`UpdateCenter` 把拉到的发布信息**永久**缓存（进程不重启就一直留着），
     * 而「在线更新」按钮调 `check()` 时没传 force。于是装完 1406 后点过一次，
     * 缓存里就钉着「最新 = 1406」；之后 1407 发出来，再点按钮命中缓存直接返回
     * 「已是最新版本」——连网络请求都不发，看着就是「点了啥都没发生」。
     *
     * 所以两条路都不允许再走回老逻辑：
     *  1. 用户手动点（force）→ 必查；
     *  2. 自动/程序化调用 → 缓存只在 [ttlMs] 内算数，过期就重查。
     *
     * @param cacheAgeMs 距上次成功检查的毫秒数；负值（时钟回拨/未检查）按过期处理
     */
    fun shouldRefetch(
        hasCache: Boolean,
        cacheAgeMs: Long,
        force: Boolean = false,
        ttlMs: Long = RELEASE_CACHE_TTL_MS,
    ): Boolean = force || !hasCache || cacheAgeMs < 0 || cacheAgeMs >= ttlMs

    /**
     * 自动检查更新的最小间隔。原来是 6 小时：发布前刚查过一次（没新版），
     * 新版发出来后 6 小时内冷启动都不再查，用户只会觉得「自动更新坏了」
     * （1483→1484 真机实证）。改成 5 分钟只防短时间反复重启连环请求
     * （GitHub 未认证限流 60 次/小时，5 分钟一档最多 12 次），
     * 正常冷启动/回前台基本每次都能查到最新，仍零常驻。
     */
    const val AUTO_CHECK_INTERVAL_MS: Long = 5L * 60 * 1000

    /**
     * 这次冷启动要不要自动查更新。
     *
     * 开关关掉永不查；从没查过（[lastCheckAtMs] ≤ 0）查；
     * 距上次发起检查满 [intervalMs] 才查。时钟回拨（now < last）按到期处理：
     * 查完会把时间戳写成当前时刻，下次启动间隔就恢复正常，不会连环触发。
     */
    fun shouldAutoCheck(
        enabled: Boolean,
        lastCheckAtMs: Long,
        nowMs: Long,
        intervalMs: Long = AUTO_CHECK_INTERVAL_MS,
    ): Boolean = enabled && (lastCheckAtMs <= 0L || nowMs - lastCheckAtMs >= intervalMs || nowMs < lastCheckAtMs)

    /**
     * 自动检查查到新版时要不要弹窗提醒。
     *
     * 必须有安装包、构建号确实比本机新，且比用户点过「稍后」的版本
     * （[dismissedCode]）更新——同一版本关掉不再弹，下一版照常提醒。
     * 手动检查不走这个判据（用户主动点，忽略过也照弹）。
     */
    fun shouldPromptUpdate(
        remoteCode: Int,
        localCode: Int,
        dismissedCode: Int,
        hasApk: Boolean,
    ): Boolean = hasApk && remoteCode > 0 && localCode > 0 &&
        remoteCode > localCode && remoteCode > dismissedCode

    /**
     * 把 GitHub release 的 Markdown 正文解析成分组公告。
     *
     * 只取「## 小节」下的条目，且剔掉「安装包 / 安装 / 校验」这三类元信息小节——
     * 那是给下载页面看的说明，不是「这一版改了什么」。
     */
    fun parseNotes(
        body: String,
        maxGroups: Int = 5,
        maxItems: Int = 4,
        maxLen: Int = 140,
    ): List<ReleaseNote.Group> {
        val skipNames = listOf("安装", "校验", "下载", "文件")
        val groups = ArrayList<ReleaseNote.Group>()
        var name: String? = null
        val items = ArrayList<String>()
        var inCode = false

        fun flush() {
            val n = name?.trim().orEmpty()
            if (n.isNotEmpty() && items.isNotEmpty() && skipNames.none { n.contains(it) }) {
                groups.add(ReleaseNote.Group(n.take(24), items.toList()))
            }
            items.clear()
        }

        for (raw in body.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("```")) { inCode = !inCode; continue }
            if (inCode) continue
            if (line.startsWith("## ")) {
                flush()
                if (groups.size >= maxGroups) break
                name = line.removePrefix("## ").trim()
                continue
            }
            if (name == null || items.size >= maxItems) continue
            if (line.isEmpty()) continue
            // 表格行、引用块、链接行是发布说明的元信息，不是改动条目
            if (line.startsWith("|") || line.startsWith(">")) continue
            val text = line
                .removePrefix("### ").removePrefix("#### ")
                .removePrefix("- ").removePrefix("* ").trim()
            if (text.length < 4) continue
            if (text.startsWith("历史版本") || text.startsWith("完整改动")) continue
            val item = if (text.length > maxLen) text.take(maxLen).trimEnd() + "…" else text
            if (items.none { it == item }) items.add(item)
        }
        flush()
        return groups
    }

    /** 解析 GitHub「最新发布」JSON。草稿/预发布直接当没有。 */
    fun parseRelease(json: String): RemoteRelease? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        if (o.optBoolean("draft", false) || o.optBoolean("prerelease", false)) return null
        val tag = o.optString("tag_name").ifBlank { o.optString("name") }
        val title = o.optString("name").ifBlank { tag }
        val body = o.optString("body")
        val page = o.optString("html_url").ifBlank { AppMeta.RELEASES_URL }

        var apk: RemoteAsset? = null
        val arr = o.optJSONArray("assets")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                val name = a.optString("name")
                val url = a.optString("browser_download_url")
                if (!name.endsWith(".apk", true) || url.isBlank()) continue
                val digest = a.optString("digest")
                val sha = if (digest.startsWith("sha256:")) digest.removePrefix("sha256:") else null
                apk = RemoteAsset(name, url, a.optLong("size"), sha)
                break
            }
        }
        val code = parseCode(tag).let { if (it > 0) it else parseCode(title) }
        return RemoteRelease(tag, code, title, apk, parseNotes(body), page)
    }

    // ---------------- 网络（不做单测） ----------------

    /** 查最新发布：镜像优先、原始地址兜底，两个都不行才抛。 */
    fun fetchLatest(): RemoteRelease {
        var lastMsg = ""
        for (u in candidates(API_URL)) {
            val resp = runCatching {
                Http.shortCall.newCall(
                    Request.Builder().url(u).header("Accept", "application/vnd.github+json").build()
                ).execute()
            }.getOrNull()
            if (resp == null) { lastMsg = "网络不通"; continue }
            resp.use {
                if (!it.isSuccessful) { lastMsg = "服务器返回 HTTP ${it.code}"; return@use }
                // 有上限地读（见 BodyLimit）：body.string() 会把整份响应吃进内存
                val text = BodyLimit.readResponse(it).text
                val rel = parseRelease(text)
                if (rel != null) return rel
                lastMsg = "返回内容里没有发布信息"
            }
        }
        throw IllegalStateException(lastMsg.ifBlank { "检查更新失败" })
    }

    /**
     * 探测用客户端：整次调用硬超时 8 秒。
     *
     * 不能用 Http.download（callTimeout=0）：镜像挂掉时 probe 会一直阻塞在 readTimeout
     * 上，前面还要逐个试，用户看到的就是「点了在线更新半天没反应」。
     */
    private val probeClient by lazy { Http.derived(connectSeconds = 5, readSeconds = 8, writeSeconds = 5, callSeconds = 8) }

    /** 探测一个地址的首段下载耗时（毫秒）；失败返回 Long.MAX_VALUE。 */
    private fun probe(url: String, bytes: Long = 128 * 1024): Long {
        val t0 = System.currentTimeMillis()
        return runCatching {
            val req = Request.Builder().url(url).header("Range", "bytes=0-${bytes - 1}").build()
            val ok = probeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                val input = resp.body?.byteStream() ?: return@use false
                input.use { inp ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (total < bytes) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        total += n
                    }
                    total > 0
                }
            }
            if (ok) System.currentTimeMillis() - t0 else Long.MAX_VALUE
        }.getOrDefault(Long.MAX_VALUE)
    }

    /**
     * 当前在跑的下载连接。
     *
     * 只置 `cancelled` 标记位是不够的：线程可能正阻塞在 `input.read(buf)` 上
     * （Http.download 的 readTimeout 是 60 秒），那一整段时间里「取消下载」点了
     * 也不会有任何反应。把 Call 存下来，[abortDownload] 一 cancel 就能立刻让 read 抛异常。
     */
    @Volatile
    private var currentCall: okhttp3.Call? = null

    /** 立刻掐断正在进行的下载连接。调用方先置自己的 cancelled 标记，再调这个。 */
    fun abortDownload() {
        runCatching { currentCall?.cancel() }
    }

    /**
     * 下载 APK 到 [dest]，带镜像测速、进度回调、大小与 sha256 校验。
     *
     * @param cancelled 由调用方持有：置 true 即中止（删掉 .part，不留垃圾）；
     *                  想「立刻」中止还要配合 [abortDownload]
     * @param onProgress 百分比 0..100 + 人类可读细节（含实时速度）
     */
    fun downloadApk(
        asset: RemoteAsset,
        dest: File,
        cancelled: AtomicBoolean,
        onProgress: (Int, String) -> Unit,
        onLog: (String) -> Unit = {},
    ): Outcome {
        val parent = dest.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")

        // 测速也逐段检查取消：两个候选地址各探 8 秒，用户点了取消不该再等下一个
        val ranked = candidates(asset.url)
            .map {
                if (cancelled.get()) return@map (it to Long.MAX_VALUE)
                it to probe(it)
            }
            .sortedBy { it.second }
            .map { it.first }
        if (cancelled.get()) return Outcome(false, "已取消")

        var lastMsg = ""
        for ((i, u) in ranked.withIndex()) {
            if (cancelled.get()) return Outcome(false, "已取消")
            onLog("第 ${i + 1}/${ranked.size} 个地址：$u")
            val r = downloadOnce(u, tmp, dest, asset, cancelled, onProgress)
            if (r.ok) return r
            lastMsg = r.message
            // 用户点了取消就别再切下一个地址重来一遍（旧代码只查循环头，
            // 但本轮已经因为取消中断、lastMsg 会变成取消文案，语义上要立刻收手）
            if (cancelled.get()) return Outcome(false, "已取消")
        }
        return Outcome(false, lastMsg.ifBlank { "下载失败：所有地址都不通" })
    }

    private fun downloadOnce(
        url: String,
        tmp: File,
        dest: File,
        asset: RemoteAsset,
        cancelled: AtomicBoolean,
        onProgress: (Int, String) -> Unit,
    ): Outcome {
        val t0 = System.currentTimeMillis()
        return try {
            val call = Http.download.newCall(Request.Builder().url(url).build())
            // 挂上当前连接：abortDownload() 靠它把阻塞中的 read 立刻掐断（否则要等 60s 读超时）
            currentCall = call
            call.execute().use { resp ->
                if (!resp.isSuccessful) return Outcome(false, "下载失败：HTTP ${resp.code}")
                val body = resp.body ?: return Outcome(false, "下载失败：响应为空")
                val len = body.contentLength()
                val total = if (len > 0) len else asset.size
                var read = 0L
                var lastTick = 0L
                tmp.outputStream().use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            if (cancelled.get()) {
                                tmp.delete()
                                return Outcome(false, "已取消")
                            }
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            read += n
                            val now = System.currentTimeMillis()
                            // 120ms 刷一次：比每块都刷省，又足够让进度条看起来是连续的
                            if (now - lastTick >= 120 || (total > 0 && read >= total)) {
                                lastTick = now
                                val sec = ((now - t0) / 1000.0).coerceAtLeast(0.001)
                                val kbps = (read / sec / 1024).toLong()
                                val pct = if (total > 0) (read * 100 / total).toInt().coerceIn(0, 100) else 0
                                val detail = buildString {
                                    append("已下载 ").append(humanSize(read))
                                    if (total > 0) append(" / ").append(humanSize(total))
                                    append(" · ")
                                    append(if (kbps >= 1024) "%.1f MB/s".format(kbps / 1024.0) else "$kbps KB/s")
                                }
                                onProgress(pct, detail)
                            }
                        }
                        out.flush()
                    }
                }
                if (total > 0 && read != total) {
                    tmp.delete()
                    return Outcome(false, "下载不完整：$read / $total 字节")
                }
                if (read <= 0) {
                    tmp.delete()
                    return Outcome(false, "下载失败：文件为空")
                }
                // 发布页给了 sha256 就核一遍：镜像返回过被截断/改过的包时能当场发现
                asset.sha256?.let { want ->
                    val got = sha256Of(tmp)
                    if (!got.equals(want, ignoreCase = true)) {
                        tmp.delete()
                        return Outcome(false, "校验失败：文件与发布页的 sha256 不一致")
                    }
                }
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    runCatching {
                        tmp.inputStream().use { inp -> dest.outputStream().use { out -> inp.copyTo(out) } }
                        tmp.delete()
                    }.onFailure {
                        tmp.delete()
                        return Outcome(false, "落地失败：${it.message ?: it.javaClass.simpleName}")
                    }
                }
                val secs = ((System.currentTimeMillis() - t0) / 1000).coerceAtLeast(1)
                Outcome(true, "下载完成 ${humanSize(read)}，用时 ${secs}s")
            }
        } catch (e: Exception) {
            tmp.delete()
            // 用户点取消时连接被掐断，read 抛的是 IOException("Canceled")——
            // 那不是「下载异常」，得报回「已取消」，否则界面显示一句看不懂的英文。
            if (cancelled.get()) Outcome(false, "已取消")
            else Outcome(false, "下载异常：${e.message ?: e.javaClass.simpleName}")
        } finally {
            currentCall = null
        }
    }

    fun sha256Of(f: File): String = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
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
