package dev.jishu.agent.runtime

import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.ShellOutcome
import dev.jishu.agent.core.ToolRuntime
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

        val spill = File(cacheDir, "shell_${System.currentTimeMillis()}.log")
        val out = Collector(cap = 12000, spill = spill)
        val err = Collector(cap = 6000, spill = null)

        val t1 = Thread { collect(proc.inputStream, out) }.apply { isDaemon = true; start() }
        val t2 = Thread { collect(proc.errorStream, err) }.apply { isDaemon = true; start() }

        val finished = proc.waitFor(timeoutSec.toLong(), TimeUnit.SECONDS)
        val timedOut = !finished
        if (timedOut) {
            runCatching { proc.destroyForcibly() }
            runCatching { proc.waitFor(2, TimeUnit.SECONDS) }
        }
        t1.join(1500); t2.join(1500)

        val code = if (timedOut) -1 else runCatching { proc.exitValue() }.getOrDefault(-1)
        var stdout = out.text()
        if (out.truncated) {
            stdout += "\n…（stdout 已截断，完整输出见 ${spill.absolutePath}，可用 read/sh 查看）"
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
        } finally {
            runCatching { sink.close() }
        }
    }

    private class Collector(val cap: Int, val spill: File?) {
        private val sb = StringBuilder()
        private var writer: java.io.BufferedWriter? = null
        var truncated = false
            private set

        init {
            spill?.let { s ->
                runCatching {
                    s.parentFile?.mkdirs()
                    writer = s.bufferedWriter()
                }
            }
        }

        @Synchronized
        fun accept(line: String) {
            runCatching { writer?.write(line); writer?.write("\n") }
            if (sb.length < cap) {
                sb.append(line).append('\n')
                if (sb.length >= cap) truncated = true
            } else {
                truncated = true
            }
        }

        @Synchronized
        fun text(): String = sb.toString()

        @Synchronized
        fun close() {
            runCatching { writer?.flush(); writer?.close() }
            writer = null
        }
    }

    override fun saveCheckpoint(path: String) {
        val f = File(path)
        if (!f.isFile || f.length() > 8L * 1024 * 1024) return
        val dir = File(filesDir, "checkpoints/$sessionId").apply { mkdirs() }
        val backup = File(dir, "${System.currentTimeMillis()}_${f.name}.bak")
        runCatching { f.copyTo(backup, overwrite = true) }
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
