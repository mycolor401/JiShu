package dev.jishu.agent.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Safe

/**
 * 定时任务到点 —— 优先交给前台服务 [RunnerService] 执行。
 *
 * 注意：onReceive 只有 10 秒预算，直接用 goAsync + 线程跑长命令会被系统掐断，
 * 所以主路径是 startForegroundService；万一服务起不来（后台启动限制），
 * 再退回 goAsync 线程，至少还有一次机会跑完。
 */
class ScheduleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        // 自动化规则与每日简报共用本 Receiver（闹钟骨架一套），action 区分
        when (intent.action) {
            RuleEngine.ACTION_RULE -> {
                val rid = intent.getStringExtra(RuleEngine.EXTRA_RULE_ID) ?: return
                val r = Prefs(app).autoRules.firstOrNull { it.id == rid } ?: return
                if (!r.enabled || r.target.isBlank()) return
                // 先排下一次：本次执行被系统杀掉也不断链
                runCatching { RuleEngine.apply(app, r) }
                RuleEngine.fireAsync(app, rid)
                return
            }
            RuleEngine.ACTION_BRIEFING -> {
                val prefs = Prefs(app)
                if (!prefs.briefingEnabled) return
                runCatching { RuleEngine.applyBriefing(app, prefs) }
                val ok = runCatching { RunnerService.runBriefing(app) }.isSuccess
                if (!ok) {
                    val pending = goAsync()
                    Thread {
                        try { BriefingRunner.generate(app, notifyUser = true) }
                        finally { runCatching { pending.finish() } }
                    }.start()
                }
                return
            }
        }
        val id = intent.getStringExtra(Scheduler.EXTRA_ID) ?: return
        val prefs = Prefs(app)
        val s = prefs.schedules.firstOrNull { it.id == id } ?: return
        if (!s.enabled || s.command.isBlank()) return

        // 先排下一次：即使本次执行被系统杀掉，闹钟链也不会断
        runCatching { Scheduler.apply(app, s) }
            .onFailure { Safe.warn("schedule.reapply#${s.id}", it) }

        // 服务起不来是「任务从此再也不跑」的静默故障，必须留痕，否则用户只会觉得定时任务失灵
        val started = runCatching { RunnerService.runSchedule(app, id) }
            .onFailure { Safe.warn("schedule.startService#${s.id}", it) }
            .isSuccess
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
            .onFailure { Safe.warn("schedule.bootReschedule", it) }
        runCatching { RuleEngine.rescheduleAll(context.applicationContext) }
            .onFailure { Safe.warn("rule.bootReschedule", it) }
    }
}
