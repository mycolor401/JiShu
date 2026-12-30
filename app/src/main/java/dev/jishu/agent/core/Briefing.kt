package dev.jishu.agent.core

/**
 * 每日简报的纯拼装（无 Android 依赖，可 JVM 单测）。
 *
 * 默认规则版：数据罗列，零模型成本。采集（日历/使用统计/通知/设备）在
 * runtime.BriefingRunner，模型解读是用户显式动作（把简报文本发给对话页），不在这里。
 */
data class BriefingData(
    val dateLabel: String,
    /** 今日日程，每项一行（已格式化）；null 表示没权限，与「没有日程」区分 */
    val events: List<String>? = null,
    /** 昨日应用使用 Top，每项一行；null 表示没权限 */
    val usageTop: List<String>? = null,
    /** 最近通知，每项一行 */
    val notices: List<String> = emptyList(),
    val todayTokens: Long = 0,
    val todayRequests: Long = 0,
    val activeTasks: Int = 0,
    val enabledSchedules: Int = 0,
    val enabledRules: Int = 0,
    val batteryPct: Int = -1,
    val storageFreeGb: Long = -1,
)

/** 拼成完整简报文本（落盘 + 总览卡展示用）。 */
fun buildBriefing(d: BriefingData): String = buildString {
    append("【今日简报】").append(d.dateLabel).append('\n')

    append("\n■ 今日日程\n")
    when {
        d.events == null -> append("  未授权日历读取\n")
        d.events.isEmpty() -> append("  今天没有日程\n")
        else -> d.events.take(8).forEach { append("  · ").append(it).append('\n') }
    }

    append("\n■ 昨日应用使用\n")
    when {
        d.usageTop == null -> append("  未授权使用情况统计\n")
        d.usageTop.isEmpty() -> append("  没有使用记录\n")
        else -> d.usageTop.take(5).forEach { append("  · ").append(it).append('\n') }
    }

    append("\n■ 最近通知\n")
    if (d.notices.isEmpty()) append("  暂无\n")
    else d.notices.take(5).forEach { append("  · ").append(it).append('\n') }

    append("\n■ 机枢\n")
    append("  今日 ${formatTokens(d.todayTokens)} tokens · ${d.todayRequests} 次请求\n")
    append("  进行中任务 ${d.activeTasks} 个 · 定时任务 ${d.enabledSchedules} 个启用 · 自动化规则 ${d.enabledRules} 个启用\n")

    append("\n■ 设备\n")
    // 必须 ${d.batteryPct}：裸 $d.batteryPct 会把整个 data class 的 toString 拼进去
    append("  电量 ").append(if (d.batteryPct < 0) "未知" else "${d.batteryPct}%")
    append(" · 存储可用 ").append(if (d.storageFreeGb < 0) "未知" else "${d.storageFreeGb}G")
    append('\n')
}

/** 通知栏用的一句话摘要。 */
fun briefingSummary(d: BriefingData): String {
    val ev = when {
        d.events == null -> "日程未授权"
        d.events.isEmpty() -> "无日程"
        else -> "日程 ${d.events.size} 项"
    }
    val bat = if (d.batteryPct < 0) "" else " · 电量 ${d.batteryPct}%"
    return "$ev · 昨日 ${d.usageTop?.size ?: 0} 个常用应用$bat"
}