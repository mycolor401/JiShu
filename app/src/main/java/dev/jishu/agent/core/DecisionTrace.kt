package dev.jishu.agent.core

/**
 * 决策依据结构化（纯 JVM，无依赖）。
 *
 * 为什么需要：机枢每天要做三类自动决策——「这次工具调用要不要弹审批」、
 * 「这一轮上下文要不要压」、「要不要拦截这条命令」。判定本身都已经有纯逻辑实现
 * （ApprovalPolicy / CompactPolicy / LeastPrivilege），但**为什么得出这个结论**
 * 只活在代码注释里：日志里要么什么都没有，要么只有 `decision=DENY` 这种结果，
 * 事后复盘时看到「高危工具被自动放行」无法判断是白名单命中，还是判定写错了。
 *
 * 本文件定义统一的一行式决策记录，格式：
 * ```
 * decision kind=APPROVAL subject=sh verdict=ask reason=HIGH_NOT_WHITELISTED
 * ```
 * 刻意全部用 `k=v` 且值不含空格——这样 AgentMetrics 的解析器能直接读回，
 * 报表里就能统计「审批弹了多少次、其中多少次是白名单豁免」，而不是只有一句散文。
 *
 * 硬约束：reason 用稳定的大写下划线 token，不要写中文句子。
 * 理由：这是给机器分组统计的字段，中文会让人想改字眼，一改就断掉历史对比。
 */

/** 决策类别。 */
enum class DecisionKind { APPROVAL, COMPACT, TOOL_GATE }

/**
 * 一条决策记录。
 * @param subject 决策对象：工具名 / 压缩 / 命令摘要
 * @param verdict 结论 token：ask / allow / deny / fire / skip
 * @param reason  依据 token（大写下划线，不含空格）
 */
data class Decision(
    val kind: DecisionKind,
    val subject: String,
    val verdict: String,
    val reason: String,
) {
    /** 一行式输出，供 EngineLog 落盘（也是评测器解析的输入）。 */
    fun format(): String =
        "kind=${kind.name} subject=${subject.ifBlank { "?" }} verdict=$verdict reason=$reason"
}

object DecisionTrace {

    /**
     * 审批决策依据。
     *
     * 判定顺序与 [ApprovalPolicy.needApproval] 严格一致——这里只是把同一条判定
     * 逐分支重述一遍并给出理由 token。两处必须同步改：改了一处忘了另一处，
     * 日志就会和真实行为对不上，比不记更糟。单测里专门钉了这条一致性。
     */
    fun approval(
        toolName: String,
        risk: Risk,
        autoApproveLevel: Int,
        alwaysAllowed: Boolean,
        sessionAllowed: Boolean,
    ): Decision {
        val (verdict, reason) = when {
            // 只读工具从不打扰用户
            risk == Risk.LOW -> "allow" to "LOW_READONLY"
            // 中风险按档位放行
            risk == Risk.MEDIUM && autoApproveLevel >= 1 -> "allow" to "MEDIUM_AUTO_LEVEL"
            // HIGH 永不因档位放行，只有显式白名单能豁免
            alwaysAllowed -> "allow" to "ALWAYS_WHITELIST"
            sessionAllowed -> "allow" to "SESSION_ALLOWED"
            risk == Risk.HIGH -> "ask" to "HIGH_NOT_WHITELISTED"
            else -> "ask" to "MEDIUM_NOT_WHITELISTED"
        }
        return Decision(DecisionKind.APPROVAL, toolName, verdict, reason)
    }

    /**
     * 压缩触发决策依据。
     *
     * @param realPromptTokens 上次端点回报的真实 prompt tokens；>0 说明这是最可信的一手证据
     */
    fun compact(
        fire: Boolean,
        chars: Long,
        threshold: Long,
        tokenBudget: Int,
        realPromptTokens: Int,
        forceTarget: Int,
        cut: Int = 0,
        targetChars: Long = 0,
    ): Decision {
        val overBudget = tokenBudget > 0 && realPromptTokens >= tokenBudget
        val reason = when {
            forceTarget > 0 -> "FORCED_BY_400"
            chars >= threshold && overBudget -> "CHARS_AND_BUDGET"
            chars >= threshold -> "CHARS_ONLY"
            overBudget -> "BUDGET_ONLY"
            else -> "UNDER_THRESHOLD"
        }
        return Decision(
            DecisionKind.COMPACT,
            subject = "history",
            verdict = if (fire) "fire" else "skip",
            reason = if (fire) "$reason/cut=$cut/target=$targetChars" else reason,
        )
    }

    /** shell 命令拦截决策依据（LowRisk 放行 / Medium 提示 / High 拦截）。 */
    fun toolGate(command: String, risk: CommandRisk): Decision {
        val subject = command.trim().replace(Regex("\\s+"), "_").take(40).ifBlank { "?" }
        val (verdict, reason) = when (risk) {
            CommandRisk.LOW -> "allow" to "LOW_RISK"
            CommandRisk.MEDIUM -> "ask" to "MEDIUM_RISK"
            CommandRisk.HIGH -> "deny" to "HIGH_RISK"
        }
        return Decision(DecisionKind.TOOL_GATE, subject, verdict, reason)
    }
}
