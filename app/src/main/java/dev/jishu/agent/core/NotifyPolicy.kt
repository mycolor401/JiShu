package dev.jishu.agent.core

/**
 * 通知策略与文案（纯逻辑，无 Android 依赖，可 JVM 单测）。
 *
 * 规则（设计方案 4.2）：
 *  - 前台不推（审批有根级弹窗、提问会切回会话、回合结束有界面更新），后台/锁屏才推；
 *  - 类别开关关闭只更新角标，不发系统通知；
 *  - 回合结束通知要求后台回合运行 ≥ 10 秒（出错不受时长限制）；
 *  - 锁屏 public 文案永远是通用文案，命令/对话正文不进锁屏。
 */

data class NotifyPrefs(
    val needsYou: Boolean = true,
    val done: Boolean = true,
    val team: Boolean = true,
)

enum class NotifyCategory { NEEDS_YOU, DONE, TEAM }

object NotifyPolicy {

    const val CHANNEL_NEEDS_YOU = "agent_needs_you"
    const val CHANNEL_DONE = "agent_done"

    /** 回合结束通知的最小运行时长（毫秒） */
    const val TURN_NOTIFY_MIN_MS = 10_000L

    /** 锁屏可见的通用文案（不含任何命令/对话正文） */
    const val PUBLIC_NEEDS_YOU = "机枢有任务需要你处理 · 点开查看"
    const val PUBLIC_DONE = "机枢有任务已结束 · 点开查看"

    fun shouldNotify(foreground: Boolean, enabled: Boolean): Boolean = !foreground && enabled

    fun shouldNotify(cat: NotifyCategory, prefs: NotifyPrefs, foreground: Boolean): Boolean =
        shouldNotify(foreground, enabledFor(cat, prefs))

    fun enabledFor(cat: NotifyCategory, prefs: NotifyPrefs): Boolean = when (cat) {
        NotifyCategory.NEEDS_YOU -> prefs.needsYou
        NotifyCategory.DONE -> prefs.done
        NotifyCategory.TEAM -> prefs.team
    }

    /**
     * 回合结束是否推通知。
     * 成功回合要求运行满 [TURN_NOTIFY_MIN_MS]（太短的问答不打扰）；
     * 出错回合不受时长限制——出问题比顺利完成更值得知道。
     */
    fun shouldNotifyTurnDone(foreground: Boolean, enabled: Boolean, durationMs: Long, failed: Boolean): Boolean {
        if (!shouldNotify(foreground, enabled)) return false
        if (!failed && durationMs < TURN_NOTIFY_MIN_MS) return false
        return true
    }

    fun publicText(channel: String): String =
        if (channel == CHANNEL_NEEDS_YOU) PUBLIC_NEEDS_YOU else PUBLIC_DONE

    /* ---------------- 通知 tag / 去重 ---------------- */

    fun approvalTag(token: Long): String = "approval-$token"
    fun askTag(id: Long): String = "ask-$id"
    fun turnTag(sid: Long, startedAt: Long): String = "turn-$sid-$startedAt"
    fun teamTag(taskId: String, status: String): String = "team-$taskId-$status"

    /* ---------------- 文本处理 ---------------- */

    /** 压成单行并截断：换行/连续空白归一为一个空格，超长补省略号。 */
    fun oneLine(text: String, max: Int = 60): String {
        val flat = text.replace(Regex("\\s+"), " ").trim()
        if (max <= 0) return ""
        if (flat.length <= max) return flat
        if (max == 1) return "…"
        return flat.take(max - 1).trimEnd() + "…"
    }

    fun riskLabel(risk: Risk): String = when (risk) {
        Risk.HIGH -> "高危"
        Risk.MEDIUM -> "需确认"
        Risk.LOW -> "只读"
    }

    /* ---------------- 文案 ---------------- */

    fun approvalTitle(toolLabel: String): String = "需要你批准：$toolLabel"

    /**
     * 审批通知正文：只带会话名与超时说明，**不带参数/命令**。
     * 命令可能含 token/路径/输入文本，通知栏与锁屏都不是放它的地方；
     * 全文只在审批弹窗/中枢卡内存里看。remainSec 是后台未处理额度，
     * 回到前台查看时倒计时暂停，所以文案写「后台…未处理将跳过」。
     */
    fun approvalBody(sessionTitle: String, remainSec: Int): String {
        val parts = ArrayList<String>()
        parts.add(sessionTitle.ifBlank { "未命名会话" })
        parts.add("点开查看完整参数再批准")
        if (remainSec > 0) parts.add("后台 ${remainSec}s 未处理将跳过")
        return parts.joinToString(" · ")
    }

    fun askTitle(): String = "机枢想问你"

    fun askBody(sessionTitle: String, prompt: String, remainSec: Int): String {
        val parts = ArrayList<String>()
        parts.add(sessionTitle.ifBlank { "未命名会话" })
        val p = oneLine(prompt, 60)
        if (p.isNotBlank()) parts.add(p)
        if (remainSec > 0) parts.add("${remainSec}s 后自动跳过")
        return parts.joinToString(" · ")
    }

    fun turnTitle(ok: Boolean): String = if (ok) "任务完成" else "任务出错"

    fun turnBody(sessionTitle: String, ok: Boolean, summary: String): String {
        val s = oneLine(summary, 60).ifBlank { if (ok) "已完成" else "出错了" }
        return "${sessionTitle.ifBlank { "未命名会话" }} · $s"
    }

    fun teamReviewTitle(taskTitle: String): String = "任务待审查：$taskTitle"

    fun teamReviewBody(projectName: String): String =
        "${projectName.ifBlank { "项目" }} · 子 Agent 已跑完，点开审查合并"

    fun teamFailedTitle(taskTitle: String): String = "任务失败：$taskTitle"

    fun teamFailedBody(projectName: String, result: String): String {
        val r = oneLine(result, 60)
        return listOf(projectName.ifBlank { "项目" }, r.ifBlank { "子 Agent 未能完成" }).joinToString(" · ")
    }
}
