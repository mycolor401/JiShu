package dev.jishu.agent.core

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃落盘。
 *
 * 为什么需要：这套 App 的崩溃大多发生在「非主线程 + 长任务」里（proot 构建、无障碍脚本、SSE 流），
 * 系统弹的「应用已停止」一闪而过，logcat 又被 OEM 打得滚掉，用户能反馈的只有「刚才闪退了」。
 * 闪退后重启，界面上什么线索都不剩，等于每次都从零排查。
 *
 * 做法：拦一层 UncaughtExceptionHandler，把时间、线程、机型、完整栈写进 files/crash/，
 * 再交回系统默认处理（不能吞掉，否则进程僵在那儿更糟）。下次启动由 AppState 读出来提示一句，
 * 用户直接把文件内容贴给我就能定位。
 *
 * 注意这里必须「打死也不二次抛异常」：崩溃处理器自己崩掉会把原始栈彻底吞掉。
 */
object CrashGuard {

    private const val KEEP = 5

    private fun dir(ctx: Context): File =
        File(ctx.filesDir, "crash").apply { runCatching { mkdirs() } }

    private fun stamp(ms: Long): String =
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(ms))

    /** 装一次即可，重复调用会被忽略（以 handler 是否已是我们为准）。 */
    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        if (prev is Guard) return
        Thread.setDefaultUncaughtExceptionHandler(Guard(app, prev))
    }

    private class Guard(
        private val ctx: Context,
        private val prev: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            // 全部包在 runCatching 里：写盘失败（存储满 / 权限）绝不能再抛
            runCatching {
                val now = System.currentTimeMillis()
                val body = buildString {
                    append("time=").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(now))).append('\n')
                    append("thread=").append(t.name).append('\n')
                    append("device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                    append(" api=").append(Build.VERSION.SDK_INT).append('\n')
                    append("app=").append(runCatching {
                        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
                    }.getOrNull() ?: "?").append('\n')
                    append("---\n")
                    append(Log.getStackTraceString(e))
                }
                val f = File(dir(ctx), "crash-${stamp(now)}.txt")
                f.writeText(body)
                // 只留最近几份：崩溃若发生在启动路径上，会每次重启都写一份，不裁剪会吃满存储
                dir(ctx).listFiles()?.sortedByDescending { it.name }?.drop(KEEP)
                    ?.forEach { runCatching { it.delete() } }
                // 双写一份到 Download：私有目录用户够不着，出问题时让用户/我直接在
                // 文件管理器里看到 crash-日期.log，不用连 adb 掏 files/。
                // Download 在部分机型/状态下不可写，失败静默即可，绝不影响主流程。
                runCatching {
                    val dl = File("/sdcard/Download", "crash-${stamp(now)}.log")
                    dl.parentFile?.mkdirs()
                    dl.writeText(body)
                }
            }
            prev?.uncaughtException(t, e)
        }
    }

    /** 最近一次崩溃文件（按文件名倒序取第一个）；没有则 null。 */
    fun lastCrash(ctx: Context): File? =
        dir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".txt") }
            ?.maxByOrNull { it.name }

    fun read(f: File, maxChars: Int = 4000): String =
        runCatching { f.readText().take(maxChars) }.getOrDefault("")
}
