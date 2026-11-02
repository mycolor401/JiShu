package dev.jishu.agent.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.jishu.agent.core.Prefs

/**
 * 定时任务到点 —— 优先交给前台服务 [RunnerService] 执行。
 *
 * 注意：onReceive 只有 10 秒预算，直接用 goAsync + 线程跑长命令会被系统掐断，
 * 所以主路径是 startForegroundService；万一服务起不来（后台启动限制），
 * 再退回 goAsync 线程，至少还有一次机会跑完。
 */
class ScheduleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(Scheduler.EXTRA_ID) ?: return
        val app = context.applicationContext
        val prefs = Prefs(app)
        val s = prefs.schedules.firstOrNull { it.id == id } ?: return
        if (!s.enabled || s.command.isBlank()) return

        // 先排下一次：即使本次执行被系统杀掉，闹钟链也不会断
        runCatching { Scheduler.apply(app, s) }

        val started = runCatching { RunnerService.runSchedule(app, id) }.isSuccess
        if (started) return

        val pending = goAsync()
        Thread {
            try {
                ScheduleRunner.run(app, prefs, s)
            } catch (t: Throwable) {
                runCatching { ScheduleRunner.logFile(app, s).appendText("执行异常：${t.message}\n") }
            } finally {
                runCatching { Scheduler.apply(app, s) }
                runCatching { pending.finish() }
            }
        }.start()
    }
}

/** 开机后把已启用的定时任务重新挂上 —— 关机/重启会清空 AlarmManager 里的闹钟。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != "android.intent.action.QUICKBOOT_POWERON"
        ) return
        runCatching { Scheduler.rescheduleAll(context.applicationContext) }
    }
}
