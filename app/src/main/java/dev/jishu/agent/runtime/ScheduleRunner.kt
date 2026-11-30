package dev.jishu.agent.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import dev.jishu.agent.MainActivity
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Safe
import dev.jishu.agent.core.Schedule
import dev.jishu.agent.core.safe
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 定时任务的真正执行体，闹钟（[ScheduleReceiver]）、前台服务（[RunnerService]）
 * 和设置页「立即运行」共用同一段逻辑。
 *
 * 故意不经过 AgentEngine：定时任务要的是「稳定跑一条命令」，
 * 不需要模型参与，省流量也省不确定性。跑完把输出落到日志并发通知。
 */
object ScheduleRunner {

    /** 单条命令的硬超时：手机上的任务都是短活，挂死比失败更糟 */
    const val TIMEOUT_SEC = 180L

    /** 同步执行一条任务：写日志、更新 lastRun、可选发通知。返回本次输出。 */
    fun run(ctx: Context, prefs: Prefs, s: Schedule, notifyUser: Boolean = true): String {
        val started = System.currentTimeMillis()
        var timedOut = false

        val out = runCatching {
            val home = File(ctx.filesDir, "home").apply { mkdirs() }
            if (s.root) {
                val r = runCatching { exec(home, s.command, true) }
                if (r.isSuccess) {
                    val v = r.getOrThrow()
                    timedOut = v.second
                    v.first
                } else {
                    // su 不存在或被拒绝：回退到应用权限，至少把结果/报错记录下来
                    val v = exec(home, s.command, false)
                    timedOut = v.second
                    "（root 执行失败：${r.exceptionOrNull()?.message ?: "未知原因"}，已回退到应用权限）\n" + v.first
                }
            } else {
                val v = exec(home, s.command, false)
                timedOut = v.second
                v.first
            }
        }.getOrElse {
            Safe.warn("schedule.runStart", it)
            "启动失败：${it.message}"
        }

        val cost = (System.currentTimeMillis() - started) / 1000
        appendLog(ctx, s, summarize(out, timedOut, cost))
        runCatching { prefs.markScheduleRun(s.id) }.onFailure { Safe.warn("schedule.markRun#${s.id}", it) }
        if (notifyUser) notify(ctx, s, out.trim(), cost, timedOut)
        return out
    }

    /**
     * 纯函数：把命令输出拼成一条日志文本。
     * 抽出来是为了能单测（超时/空输出/正常输出三种情况）。
     */
    fun summarize(output: String, timedOut: Boolean, costSec: Long): String {
        val body = output.trim().ifBlank { "（无输出）" }
        val tail = if (timedOut) "—— 超时 ${TIMEOUT_SEC}s，已强制结束" else "—— 耗时 ${costSec}s"
        return "$body\n$tail"
    }

    /**
     * 执行命令并收集输出，带硬超时。
     * @return 输出文本 to 是否超时
     */
    private fun exec(home: File, command: String, root: Boolean): Pair<String, Boolean> {
        val pb = if (root) ProcessBuilder("su", "-c", command)
        else ProcessBuilder("/system/bin/sh", "-c", command)
        // 默认工作目录 + HOME 指向应用私有目录：相对路径能写，不用碰 /sdcard 的存储权限
        pb.directory(home)
        pb.environment()["HOME"] = home.absolutePath
        pb.redirectErrorStream(true)

        val p = pb.start()
        val buf = StringBuilder()
        val reader = Thread {
            runCatching {
                p.inputStream.bufferedReader().use { r ->
                    val arr = CharArray(4096)
                    while (true) {
                        val n = r.read(arr)
                        if (n <= 0) break
                        synchronized(buf) { buf.append(arr, 0, n) }
                    }
                }
            }.onFailure { Safe.warn("schedule.readStream", it) }
        }.apply { isDaemon = true; start() }

        val finished = safe("schedule.waitFor", false) { p.waitFor(TIMEOUT_SEC, TimeUnit.SECONDS) }
        if (!finished) runCatching { p.destroyForcibly() }
        runCatching { reader.join(1500) }
        val text = synchronized(buf) { buf.toString() }
        return text to !finished
    }

    fun logFile(ctx: Context, s: Schedule): File =
        File(File(ctx.filesDir, "schedules").apply { mkdirs() }, "${s.id}.log")

    /** 读日志尾部：太多行会拖慢 compose，默认只取最后 [maxLines] 行。 */
    fun readLog(ctx: Context, s: Schedule, maxLines: Int = 300): String {
        val f = logFile(ctx, s)
        if (!f.isFile) return ""
        return try {
            val lines = f.readLines()
            lines.takeLast(maxLines).joinToString("\n")
        } catch (e: Throwable) {
            if (Safe.isCancellation(e)) throw e
            Safe.warn("schedule.readLog#${s.id}", e)
            ""
        }
    }

    fun clearLog(ctx: Context, s: Schedule) {
        safe("schedule.clearLog#${s.id}", Unit) { logFile(ctx, s).writeText("") }
    }

    private fun appendLog(ctx: Context, s: Schedule, text: String) {
        safe("schedule.appendLog#${s.id}", Unit) {
            val f = logFile(ctx, s)
            // 日志限制在 64KB 左右，避免长期运行把磁盘写满
            if (f.isFile && f.length() > 64 * 1024) f.writeText("")
            val ts = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            f.appendText("[$ts] ${s.name}\n$text\n\n")
        }
    }

    private fun notify(ctx: Context, s: Schedule, output: String, cost: Long, timedOut: Boolean) {
        // 通知失败不影响任务本身，但必须留痕：曾出现跑完了却没通知、用户以为没执行
        safe("schedule.notify#${s.id}", Unit) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            val ch = "jishu_schedule"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(ch) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(ch, "定时任务", NotificationManager.IMPORTANCE_DEFAULT).apply {
                        description = "定时任务执行结果"
                    }
                )
            }
            val open = PendingIntent.getActivity(
                ctx, s.id.hashCode(),
                Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(ctx, ch)
            else @Suppress("DEPRECATION") Notification.Builder(ctx)
            val summary = when {
                timedOut -> "超时 ${TIMEOUT_SEC}s，已强制结束"
                else -> output.lineSequence().firstOrNull { it.isNotBlank() }?.take(80) ?: "已完成"
            }
            nm.notify(
                s.id.hashCode(),
                b.setContentTitle("定时任务：${s.name}")
                    .setContentText("${summary}（${cost}s）")
                    .setSmallIcon(android.R.drawable.stat_notify_sync)
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build(),
            )
        }
    }
}
