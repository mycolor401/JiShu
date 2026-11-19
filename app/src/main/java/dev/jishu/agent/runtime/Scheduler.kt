package dev.jishu.agent.runtime

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Safe
import dev.jishu.agent.core.Schedule
import java.util.Calendar

/**
 * 定时任务的闹钟层。
 *
 * 用 AlarmManager 而不是 Handler/协程计时 —— 后者在进程死后就没了，
 * 而 AlarmManager 的闹钟由系统托管，只要任务还开着，App 被杀也能再被拉起来。
 * 每次触发在 [ScheduleReceiver] 里重新排下一次，形成循环。
 */
object Scheduler {

    const val EXTRA_ID = "schedule_id"

    fun nextTriggerAt(s: Schedule, now: Long = System.currentTimeMillis()): Long {
        if (s.mode == "interval") {
            return now + s.everyMin.coerceAtLeast(1) * 60_000L
        }
        val h = s.time.substringBefore(':').toIntOrNull() ?: 8
        val m = s.time.substringAfter(':', "0").toIntOrNull() ?: 0
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, h.coerceIn(0, 23))
            set(Calendar.MINUTE, m.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= now + 1000) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }

    /** 排一次（不管之前有没有排，都是覆盖） */
    fun apply(ctx: Context, s: Schedule) {
        if (!s.enabled || s.command.isBlank()) {
            cancel(ctx, s.id)
            return
        }
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val at = nextTriggerAt(s)
        val pi = pending(ctx, s.id)
        runCatching {
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                // 没有精确闹钟权限时退化为不精确唤醒：可能晚几分钟，但不会失败
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }.onFailure { primary ->
            // 精确闹钟被系统拒绝是常态（国产 ROM 权限收紧），静默退化会让用户以为任务没排上
            runCatching { am.set(AlarmManager.RTC_WAKEUP, at, pi) }
                .onFailure { Safe.warn("scheduler.apply#${s.id}", primary) }
        }
    }

    fun cancel(ctx: Context, id: String) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        runCatching { am.cancel(pending(ctx, id)) }
    }

    fun rescheduleAll(ctx: Context) {
        val list = Prefs(ctx).schedules
        list.forEach { apply(ctx, it) }
    }

    private fun pending(ctx: Context, id: String): PendingIntent {
        val i = Intent(ctx, ScheduleReceiver::class.java)
            .setAction("dev.jishu.agent.SCHEDULE")
            .putExtra(EXTRA_ID, id)
        return PendingIntent.getBroadcast(
            ctx,
            id.hashCode(),
            i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
