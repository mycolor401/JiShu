package dev.jishu.agent.core

import java.util.Calendar

/**
 * 总览页的纯逻辑（无 Android 依赖，可 JVM 单测）。
 *
 * 只放「有判断」的两段：定时任务下次触发的人话描述、跨会话任务的筛选排序。
 * 取数（查库/读系统状态）在 OverviewScreen 的 IO 协程里，渲染在 UI。
 */

/**
 * 定时任务的下次触发提示。
 *
 * 口径：
 *  - 停用 → 「已停用」（enabled=false 的任务列出来但不给时间，避免误导）；
 *  - interval：上次跑过 → lastRun + everyMin；从没跑过 → 视为随时可跑（「即将」）；
 *  - daily：今天的时刻还没到 → 今天，已过 → 明天。
 *
 * 不做跨时区/夏令时的精细处理：Schedule 本身就是本地时刻语义，
 * 用设备默认时区的 Calendar 与用户看到的时间一致。
 */
fun nextTriggerText(s: Schedule, now: Long): String {
    if (!s.enabled) return "已停用"
    if (s.mode == "interval") {
        if (s.lastRun <= 0L) return "即将"
        val next = s.lastRun + s.everyMin.coerceAtLeast(1) * 60_000L
        val mins = (next - now + 59_999L) / 60_000L
        return if (mins <= 0L) "即将" else "约 $mins 分钟后"
    }
    val parts = s.time.split(":")
    val h = parts.getOrNull(0)?.toIntOrNull()?.takeIf { it in 0..23 } ?: return s.human()
    val m = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..59 } ?: 0
    val target = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, h)
        set(Calendar.MINUTE, m)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    return if (target.timeInMillis > now) "今天 ${s.time}" else "明天 ${s.time}"
}

/** 进行中任务：有步骤且未全部收尾，按最近更新倒序（正在动的排最前）。 */
fun unfinishedTasks(tasks: List<TaskItem>): List<TaskItem> =
    tasks.filter { it.total > 0 && !it.finished }.sortedByDescending { it.updatedAt }