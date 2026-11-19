package dev.jishu.agent.runtime

import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Safe
import dev.jishu.agent.core.ShellOutcome
import dev.jishu.agent.core.TOOL_OUTPUT_SOFT_LIMIT
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.safe
import dev.jishu.agent.core.trimToolOutput
import dev.jishu.agent.store.SessionRepo
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * ToolRuntime 的 Android 实现：把工具层的抽象需求落到真机上。
 *
 * shell 三种形态：
 *   1. 普通：sh -c "cmd"        —— App 沙箱身份
 *   2. root：su -c "cmd"        —— uid 0（本宿主特权，TaiXu 需要用户自己折腾 Termux）
 *   3. 容器：prootPrefix + cmd  —— 可选，登录 Linux 发行版后执行
 */
class AndroidToolRuntime(
    override val filesDir: File,
    override val cacheDir: File,
    override val sessionId: Long,
    override val appCtx: android.content.Context,
    private val prefs: Prefs,
    private val repo: SessionRepo,
) : ToolRuntime {

    override val outImages: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    private val envPath = "/system/bin:/system/xbin:/vendor/bin:/sbin:/su/bin:/debug_ramdisk:/product/bin"

    private fun resolveBin(name: String): String {
        for (dir in envPath.split(':')) {
            val f = File(dir, name)
            if (f.isFile && f.canExecute()) return f.absolutePath
        }
        return name
    }

    override fun shell(command: String, useRoot: Boolean, timeoutSec: Int, workdir: String?): ShellOutcome {
        val prefix = prefs.prootPrefix.trim()
        val inner = if (prefix.isNotEmpty() && !useRoot) "$prefix sh -c ${quote(command)}" else command
        // ProcessBuilder 用父进程 PATH 解析可执行文件，App 环境里通常拿不到 su/sh，必须用绝对路径。
        val argv: List<String> = if (useRoot) listOf(resolveBin("su"), "-c", inner)
        else listOf(resolveBin("sh"), "-c", inner)

        val work = (workdir?.let { File(it) } ?: filesDir).takeIf { it.isDirectory } ?: filesDir
        val pb = ProcessBuilder(argv)
            .directory(work)
            .redirectErrorStream(false)
        pb.environment().apply {
            put("PATH", envPath)
            put("HOME", filesDir.absolutePath)
            put("TMPDIR", cacheDir.absolutePath)
            put("TERM", "dumb")
            put("LANG", "en_US.UTF-8")
        }

        val proc = try {
            pb.start()
        } catch (e: Exception) {
            return ShellOutcome(-1, "", "无法启动进程：${e.message}", false)
        }

        // 采集层只做「别把内存撑爆」的硬保护：上限取截断阈值的 4 倍，
        // 让上层 Tool.spill 拿到足够完整的内容再统一落盘 + 截断。
        // 这里不再自己写 shell_*.log：落盘只在一处（filesDir/tool_out）发生，
        // 模型要回看全文只需 read 那一个路径，不必在两份日志间猜。
        val out = Collector(cap = TOOL_OUTPUT_SOFT_LIMIT * 4)
        val err = Collector(cap = TOOL_OUTPUT_SOFT_LIMIT * 4)

        val t1 = Thread { collect(proc.inputStream, out) }.apply { isDaemon = true; start() }
        val t2 = Thread { collect(proc.errorStream, err) }.apply { isDaemon = true; start() }

        val finished = proc.waitFor(timeoutSec.toLong(), TimeUnit.SECONDS)
        val timedOut = !finished
        if (timedOut) {
            runCatching { proc.destroyForcibly() }
            runCatching { proc.waitFor(2, TimeUnit.SECONDS) }
        }
        t1.join(1500); t2.join(1500)

        val code = if (timedOut) -1 else safe("shell.exitValue", -1) { proc.exitValue() }
        var stdout = out.text()
        if (out.truncated) {
            // 用统一的截断标记收尾：上层 Tool.spill 靠它判断「已截过」不再重复裁剪。
            // 采集层超限说明输出已达阈值 4 倍，这里只保留头部即可。
            stdout = trimToolOutput(stdout, TOOL_OUTPUT_SOFT_LIMIT)
        }
        return ShellOutcome(code, stdout, err.text(), timedOut)
    }

    private fun collect(stream: java.io.InputStream, sink: Collector) {
        try {
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { r ->
                var line = r.readLine()
                while (line != null) {
                    sink.accept(line)
                    line = r.readLine()
                }
            }
        } catch (_: Exception) {
        }
    }

    /**
     * 纯内存采集器。
     *
     * 早先它自己还负责把输出写一份 `cacheDir/shell_*.log`，但那份日志没人清理、
     * 路径也不进模型上下文，实际是白占空间；落盘已统一收到 Tool.spill（filesDir/tool_out），
     * 这里只保留「收满 cap 就停止收集」的硬保护。
     */
    private class Collector(val cap: Int) {
        private val sb = StringBuilder()
        var truncated = false
            private set

        @Synchronized
        fun accept(line: String) {
            if (sb.length < cap) {
                sb.append(line).append('\n')
                if (sb.length >= cap) truncated = true
            } else {
                truncated = true
            }
        }

        @Synchronized
        fun text(): String = sb.toString()
    }

    override fun saveCheckpoint(path: String) {
        val f = File(path)
        if (!f.isFile || f.length() > 8L * 1024 * 1024) return
        val dir = File(filesDir, "checkpoints/$sessionId").apply { mkdirs() }
        val backup = File(dir, "${System.currentTimeMillis()}_${f.name}.bak")
        // 备份失败却照旧记 checkpoint，之后「回滚」只会报「备份丢失」，查不出真正原因
        val copied = runCatching { f.copyTo(backup, overwrite = true) }
            .onFailure { Safe.warn("checkpoint.copy:$path", it) }
            .isSuccess
        if (!copied) return
        repo.addCheckpoint(sessionId, path, backup.absolutePath, true)
    }

    /** 回滚最近一批文件改动。返回人类可读报告。 */
    fun rewindLastBatch(): String {
        val batch = repo.lastCheckpointBatch(sessionId)
        if (batch.isEmpty()) return "没有可回滚的改动（本会话尚未写过文件）"
        val sb = StringBuilder()
        batch.forEach { (path, backup, existed) ->
            val target = File(path)
            val bak = File(backup)
            if (bak.isFile) {
                runCatching {
                    target.parentFile?.mkdirs()
                    bak.copyTo(target, overwrite = true)
                    sb.append("✓ 已恢复 ").append(target.name).append('\n')
                }.onFailure { sb.append("✗ 恢复失败 ").append(path).append("：").append(it.message).append('\n') }
            } else if (!existed) {
                runCatching { target.delete() }
                sb.append("✓ 已删除新建文件 ").append(target.name).append('\n')
            } else {
                sb.append("✗ 备份丢失 ").append(path).append('\n')
            }
        }
        repo.deleteCheckpointBatch(sessionId)
        return if (sb.isEmpty()) "回滚未做任何改动" else sb.toString()
    }

    private fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
