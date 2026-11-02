package dev.jishu.agent.core

import android.content.Context
import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * 把环境包（APK assets 内置的 rootfs.bin，或 App 私有目录里的 rootfs.bin）
 * 解压到机枢 App 私有目录 ProotEnv.ROOTFS。
 *
 * rootfs 放 App 私有目录，App 进程可直读直写、**无需 root**；
 * 解压用 commons-compress 在 App 内完成，按 magic 自动识别 gzip / xz / 纯 tar，
 * 所以新用户没有 root 也能装上 Linux 环境，卸载 App 即自动清理，不污染系统分区。
 */
object RootfsInstaller {

    data class Outcome(
        val ok: Boolean,
        val message: String,
        val entries: Int = 0,
        val seconds: Long = 0,
    )

    fun suPath(): String? = listOf(
        "/system/bin/su", "/system/xbin/su", "/su/bin/su", "/debug_ramdisk/su",
    ).firstOrNull { runCatching { File(it).canExecute() }.getOrDefault(false) }

    fun assetAvailable(ctx: Context): Boolean =
        runCatching { ctx.assets.open(ProotEnv.ASSET_ROOTFS).close() }.isSuccess ||
            File(ProotEnv.EXTERNAL_ROOTFS).canRead()

    /** 只读探测：已安装且关键组件齐全。rootfs 在 App 私有目录，App 直接读文件即可，无需 root。 */
    fun verify(su: String?, expectedVersion: Int): Pair<Boolean, List<String>> {
        // 老版本 rootfs 在 /data/local/tmp，有 root 就顺手迁到私有目录（一次性，瞬秒，失败无感）。
        if (su != null) migrateLegacyIfNeeded(su)
        val dst = File(ProotEnv.ROOTFS)
        val version = File(dst, ".env-version").takeIf { it.canRead() }?.readText()?.trim()?.toIntOrNull()
        // 放宽校验：就绪状态只看核心组件(bin/bash)；构建组件缺失不阻塞(装完在 install 里提示)
        val missing = ProotEnv.CORE_REQUIRED.filterNot { File(dst, it).exists() }
        val versionOk = version != null && version >= expectedVersion
        return (missing.isEmpty() && versionOk) to missing
    }

    /**
     * 执行安装。阻塞直到结束（736M 解压通常 1–4 分钟，取决于闪存速度）。App 内解压，无需 root。
     * onProgress: 0..100 百分比 + 人类可读细节。
     */
    fun install(
        ctx: Context,
        expectedVersion: Int,
        stripComponents: Int = 0,
        onProgress: (percent: Int, detail: String) -> Unit = { _, _ -> },
        onLog: (String) -> Unit = {},
    ): Outcome {
        val t0 = System.currentTimeMillis()
        if (!assetAvailable(ctx)) {
            return Outcome(
                false,
                "找不到环境包。请把 rootfs.bin 放到 ${ProotEnv.EXTERNAL_ROOTFS}，" +
                    "或安装带离线环境包的完整包。",
            )
        }
        val dst = File(ProotEnv.ROOTFS)
        // 原子落地(Eta 式)：解压到 staging 临时目录，校验通过才 rm 旧 + mv 新。
        // 之前是原地解压(先删旧 rootfs 再解到 dst)，解压中断就留半成品且旧环境已删，
        // 再进容器 dpkg 状态挂掉连锁失败。要么全好要么全坏，不留半成品。
        val staging = File(dst.parentFile, dst.name + ".staging")
        onProgress(0, "清理临时目录")
        runCatching { staging.deleteRecursively() }
        if (!staging.mkdirs() && !staging.isDirectory) {
            return Outcome(false, "无法创建临时目录 ${staging.absolutePath}")
        }

        onProgress(1, "开始解压")
        val external = File(ProotEnv.EXTERNAL_ROOTFS)
        var useExternal = external.canRead()
        var entries = 0
        val busybox = ProotEnv.BUSYBOX
        val bbOk = File(busybox).canExecute()
        try {
            // 源文件路径：优先 external；只有 assets 时先拷到 external(busybox tar 读不了 assets 流)
            var srcPath: String? = null
            if (useExternal) {
                srcPath = external.absolutePath
            } else if (bbOk) {
                onProgress(1, "拷贝内置环境包到私有目录")
                runCatching {
                    ctx.assets.open(ProotEnv.ASSET_ROOTFS).use { inp ->
                        external.outputStream().use { out -> inp.copyTo(out) }
                    }
                }
                useExternal = external.canRead()
                if (useExternal) srcPath = external.absolutePath
            }
            val fmt = detectFormat(if (useExternal) FileInputStream(external) else ctx.assets.open(ProotEnv.ASSET_ROOTFS))
            val tarFlag = when (fmt) { "gz" -> "-z"; "xz" -> "-J"; else -> "" }
            if (bbOk && srcPath != null) {
                // 阶段2b(Eta 式)：busybox tar 解压，避开 Java commons-compress 的 xz 层
                // (SingleXZInputStream bug / 逐条目 Java 解压慢)，C 层解压快而稳。
                val argv = buildList {
                    add(busybox); add("tar"); add("-x")
                    if (tarFlag.isNotEmpty()) add(tarFlag)
                    add("-f"); add(srcPath)
                    add("-C"); add(staging.absolutePath)
                    if (stripComponents > 0) { add("--strip-components"); add(stripComponents.toString()) }
                }
                // 轮询 staging 文件数更新进度(busybox tar 单进程，拿不到流式输出)
                val progThread = Thread {
                    while (!Thread.currentThread().isInterrupted) {
                        val n = runCatching { staging.walkTopDown().count() }.getOrDefault(0)
                        val pct = (n * 97 / ProotEnv.ROOTFS_ENTRIES).coerceIn(1, 97)
                        onProgress(pct, "busybox tar 解压中 $n 文件")
                        runCatching { Thread.sleep(800) }
                    }
                }
                progThread.isDaemon = true
                progThread.start()
                val cap = execCapture(argv, 1800)
                progThread.interrupt()
                if (cap.code != 0) {
                    // busybox tar 失败 → 清半成品，fallback 老链路 Java commons-compress 解压(双保险)
                    onLog("busybox tar 解压失败(exit=${cap.code})，回退 Java 解压")
                    runCatching { staging.deleteRecursively() }
                    staging.mkdirs()
                    FileInputStream(external).use { input ->
                        val buffered = input.buffered()
                        val tar = when (fmt) {
                            "gz" -> TarArchiveInputStream(GzipCompressorInputStream(buffered))
                            "xz" -> TarArchiveInputStream(XZCompressorInputStream(buffered))
                            else -> TarArchiveInputStream(buffered)
                        }
                        entries = tar.use { tis -> extractEntries(tis, staging, stripComponents, onProgress) }
                    }
                } else {
                    entries = runCatching { staging.walkTopDown().count() }.getOrDefault(0)
                }
            } else {
                // fallback：busybox 不可用 → 老链路 Java commons-compress 解压
                val raw = if (useExternal) FileInputStream(external) else ctx.assets.open(ProotEnv.ASSET_ROOTFS)
                raw.use { input ->
                    val buffered = input.buffered()
                    val tar = when (fmt) {
                        "gz" -> TarArchiveInputStream(GzipCompressorInputStream(buffered))
                        "xz" -> TarArchiveInputStream(XZCompressorInputStream(buffered))
                        else -> TarArchiveInputStream(buffered)
                    }
                    entries = tar.use { tis -> extractEntries(tis, staging, stripComponents, onProgress) }
                }
            }
        } catch (e: Exception) {
            runCatching { staging.deleteRecursively() } // 清半成品，保留旧环境不动
            val secs = (System.currentTimeMillis() - t0) / 1000
            return Outcome(false, "解压失败：${e.message ?: e.javaClass.simpleName}", entries, secs)
        }

        onProgress(98, "写入版本标记")
        runCatching { File(staging, ".env-version").writeText(expectedVersion.toString()) }

        onProgress(99, "校验核心组件")
        val missingCore = ProotEnv.CORE_REQUIRED.filterNot { File(staging, it).exists() }
        val secs = (System.currentTimeMillis() - t0) / 1000
        if (missingCore.isNotEmpty()) {
            runCatching { staging.deleteRecursively() } // 校验不过也清半成品，保留旧环境
            return Outcome(false, "解压完成但校验未通过，缺失核心组件：${missingCore.joinToString(", ")}", entries, secs)
        }
        // 注入内置 git（项目版本管理/分支隔离的地基）；失败仅 onLog 不阻塞——git 是增强非核心
        injectGit(ctx, staging, onLog)
        // 原子替换：rm 旧 + mv staging -> dst（同分区 rename，瞬秒且原子，要么全好要么全坏）
        onProgress(99, "原子替换旧环境")
        runCatching { dst.deleteRecursively() }
        if (!staging.renameTo(dst)) {
            // 同分区 rename 理论上必成功；兜底拷贝防极端情况
            runCatching { staging.copyRecursively(dst, overwrite = true) }
            runCatching { staging.deleteRecursively() }
        }
        // 构建组件(JDK/Gradle/SDK)缺失不阻塞：通用 Linux 也能装上，仅把缺的列出来提示按需补装
        val missingBuild = ProotEnv.BUILD_COMPONENTS.filterNot { ProotEnv.buildComponentExists(it) }
        onProgress(100, "安装完成")
        val msg = if (missingBuild.isEmpty()) {
            "环境已安装到 $dst（$entries 个条目，用时 ${secs}s）"
        } else {
            "环境已安装到 $dst（$entries 个条目，用时 ${secs}s）。" +
                "提示：缺少构建组件 ${missingBuild.joinToString(", ")}，编 APK 前需先安装(可用插件套件或 apt 补装)。"
        }
        return Outcome(true, msg, entries, secs)
    }

    /** 把内置 git-bin.tar.gz 解压进 rootfs（/opt/jishu-git），让容器自带 git。
     *  走 busybox tar（与 rootfs.bin 同链路，不起容器）；失败仅 onLog，不阻塞环境安装。 */
    private fun injectGit(ctx: Context, staging: File, onLog: (String) -> Unit) {
        val dst = File(staging, "opt/jishu-git")
        if (File(dst, "bin/git").exists()) return
        val busybox = ProotEnv.BUSYBOX
        if (!File(busybox).canExecute()) { onLog("busybox 不可用，跳过 git 注入"); return }
        val hasAsset = runCatching { ctx.assets.open("git-bin.tar.gz").close() }.isSuccess
        if (!hasAsset) { onLog("未内置 git-bin.tar.gz，跳过 git 注入"); return }
        val tmp = File(staging.parentFile, "git-bin.tar.gz")
        runCatching {
            ctx.assets.open("git-bin.tar.gz").use { inp -> tmp.outputStream().use { out -> inp.copyTo(out) } }
        }.onFailure { onLog("git 包拷贝失败：${it.message}"); return }
        val cap = execCapture(listOf(busybox, "tar", "-xzf", tmp.absolutePath, "-C", staging.absolutePath), 120)
        runCatching { tmp.delete() }
        if (cap.code == 0 && File(dst, "bin/git").exists()) {
            File(dst, "bin/git").setExecutable(true, false)
            onLog("git 已注入 rootfs（/opt/jishu-git）")
        } else {
            onLog("git 注入失败(exit=${cap.code})，项目版本管理功能将不可用")
        }
    }

    /** 读 magic 识别压缩格式：gz(1f 8b) / xz(fd 37 7a 58 5a 00) / tar。 */
    private fun detectFormat(input: java.io.InputStream): String = input.use {
        val buffered = it.buffered()
        buffered.mark(6)
        val magic = ByteArray(6)
        var got = 0
        while (got < 6) { val n = buffered.read(magic, got, 6 - got); if (n <= 0) break; got += n }
        buffered.reset()
        when {
            got >= 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte() -> "gz"
            got >= 6 && magic[0] == 0xfd.toByte() && magic[1] == '7'.code.toByte() &&
                magic[2] == 'z'.code.toByte() && magic[3] == 'X'.code.toByte() &&
                magic[4] == 'Z'.code.toByte() && magic[5] == 0x00.toByte() -> "xz"
            else -> "tar"
        }
    }

    /** 把 tar 流解到 dst，返回条目数。独立成普通函数（非 inline lambda），可自由用 break/continue。 */
    private fun extractEntries(
        tis: TarArchiveInputStream,
        dst: File,
        stripComponents: Int = 0,
        onProgress: (percent: Int, detail: String) -> Unit,
    ): Int {
        var entries = 0
        while (true) {
            val entry = tis.nextTarEntry ?: break
            val raw = entry.name.removePrefix("./")
            // strip-components：去掉前 N 层路径(proot-dist 预构建包带一层前缀目录，Eta 用 strip=1)
            val name = if (stripComponents > 0) {
                raw.split('/').filter { it.isNotEmpty() }.drop(stripComponents).joinToString("/")
            } else raw
            if (name.isBlank()) continue
            entries++
            val target = File(dst, name)
            // 防目录穿越
            if (!target.canonicalPath.startsWith(dst.canonicalPath)) continue
            when {
                entry.isSymbolicLink -> {
                    target.parentFile?.mkdirs()
                    runCatching { target.delete() }
                    runCatching { Os.symlink(entry.linkName, target.absolutePath) }
                }
                entry.isDirectory -> target.mkdirs()
                else -> {
                    target.parentFile?.mkdirs()
                    runCatching { target.delete() }
                    FileOutputStream(target).use { fos -> tis.copyTo(fos) }
                    val m = entry.mode
                    target.setReadable(true, false)
                    target.setWritable((m and 0b010_010_010) != 0, false)
                    target.setExecutable((m and 0b001_001_001) != 0, false)
                }
            }
            if (entries % 300 == 0) {
                val pct = (entries * 100 / ProotEnv.ROOTFS_ENTRIES).coerceIn(1, 97)
                onProgress(pct, "已解压 $entries 个文件")
            }
        }
        return entries
    }

    /**
     * 旧版 rootfs 在 /data/local/tmp 下，迁到机枢 App 私有目录。
     * 仅在有 root 时尝试（App 读不了 /data/local/tmp）；同分区 rename 瞬秒，老用户升级无感。
     */
    private fun migrateLegacyIfNeeded(su: String) {
        val cmd = buildString {
            append("NEW=").append(ProotEnv.sq(ProotEnv.ROOTFS)).append("; ")
            append("OLD=").append(ProotEnv.sq(ProotEnv.LEGACY_ROOTFS)).append("; ")
            append("OLDT=").append(ProotEnv.sq(ProotEnv.LEGACY_TMP_DIR)).append("; ")
            append("[ -d \"\$NEW\" ] && exit 0; ")
            append("[ -d \"\$OLD\" ] || exit 0; ")
            append("mkdir -p \"\$(dirname \"\$NEW\")\"; ")
            append("mv \"\$OLD\" \"\$NEW\" && echo MIGRATED; ")
            append("[ -d \"\$OLDT\" ] && mv \"\$OLDT\" ").append(ProotEnv.sq(ProotEnv.TMP_DIR)).append("; ")
            append("exit 0")
        }
        runCatching { execCapture(listOf(su, "-c", cmd), 180) }
    }

    private data class Cap(val code: Int, val out: String, val err: String)

    private fun execCapture(argv: List<String>, timeoutSec: Int): Cap {
        return try {
            val p = ProcessBuilder(argv).start()
            val out = StringBuilder()
            val err = StringBuilder()
            val t1 = Thread { p.inputStream.bufferedReader().forEachLine { out.appendLine(it) } }
            val t2 = Thread { p.errorStream.bufferedReader().forEachLine { err.appendLine(it) } }
            t1.start(); t2.start()
            val done = p.waitFor(timeoutSec.toLong(), java.util.concurrent.TimeUnit.SECONDS)
            if (!done) {
                p.destroyForcibly()
                return Cap(-1, out.toString(), "超时 ${timeoutSec}s")
            }
            t1.join(2_000); t2.join(2_000)
            Cap(p.exitValue(), out.toString(), err.toString())
        } catch (e: Exception) {
            Cap(-1, "", e.message ?: e.javaClass.simpleName)
        }
    }
}
