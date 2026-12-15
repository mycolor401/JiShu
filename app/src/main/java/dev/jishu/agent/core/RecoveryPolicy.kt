package dev.jishu.agent.core

/**
 * 失败分类与恢复策略决策器（纯 JVM，无依赖）。
 *
 * 为什么需要：AgentEngine 里散着多处重试/降级判断（400 降级剥工具、思考档位降档、
 * streamBroken→continueWriting、构建连败暂停），规则写在注释里靠模型自觉遵守，
 * 没有一张统一的「什么失败该用什么策略、最多试几次」的表。本文件把这张表落成纯逻辑：
 *
 *   classify(错误文本) → 失败类别 → decide(类别, 已试次数, 能否换模型) → 恢复动作
 *
 * 与 Supervisor 的分工：Supervisor 管「模型跑偏」（死磕、没落进度），本文件管
 * 「外部失败」（网络、限流、上下文超限、内容过滤）。两者不重叠。
 *
 * 硬约束：同一策略最多尝试次数有上限，超过就转 ASK_USER / STOP——
 * 呼应 AgentEngine 里「同一失败原因最多换 3 种策略」的纪律，防止无限重试烧光轮次。
 */

/** 外部失败类别。判定顺序敏感：先具体后笼统。 */
enum class FailureKind {
    CONTEXT_LENGTH,   // 上下文超限（400 context_length_exceeded）
    CONTENT_FILTER,   // 内容被渠道/网关拦截
    RATE_LIMIT,       // 限流（429 / too many requests）
    TIMEOUT,          // 超时（首字超时 / read timed out）
    NETWORK,          // 网络连接类
    TOOL_FAIL,        // 工具执行失败
    UNKNOWN,
}

/** 恢复动作，按代价从低到高。 */
enum class RecoveryAction {
    RETRY_SAME,     // 原样重试一次（最强的瞬态失败才配）
    RETRY_BACKOFF,  // 退避后重试
    COMPACT_RETRY,  // 先压缩上下文再重试
    SWITCH_MODEL,   // 换模型/端点
    ASK_USER,       // 停下问用户
    STOP,           // 无法恢复，终止本轮
}

object RecoveryPolicy {

    /** 每类失败允许的同策略最大尝试次数。超过即升级到更重动作。 */
    fun maxAttempts(kind: FailureKind): Int = when (kind) {
        FailureKind.NETWORK, FailureKind.TIMEOUT -> 2
        FailureKind.RATE_LIMIT -> 3
        FailureKind.CONTEXT_LENGTH, FailureKind.CONTENT_FILTER -> 1
        FailureKind.TOOL_FAIL -> 2
        FailureKind.UNKNOWN -> 1
    }

    /**
     * 从错误文本判类别。大小写不敏感；命中顺序即优先级。
     * 不认识的错误归 UNKNOWN——宁可保守停下，不要乱重试。
     */
    fun classify(errorText: String): FailureKind {
        val s = errorText.lowercase()
        return when {
            "context_length" in s || "context length" in s ||
                "maximum context" in s || "token limit" in s ||
                "上下文" in s && "超" in s -> FailureKind.CONTEXT_LENGTH

            "content_filter" in s || "content filter" in s ||
                "safety" in s && "block" in s || "内容过滤" in s ||
                "gateway_content_filter" in s -> FailureKind.CONTENT_FILTER

            "429" in s || "rate limit" in s || "too many requests" in s ||
                "限流" in s -> FailureKind.RATE_LIMIT

            "timeout" in s || "timed out" in s || "超时" in s -> FailureKind.TIMEOUT

            "connection" in s || "network" in s || "unreachable" in s ||
                "dns" in s || "网络" in s || "断线" in s -> FailureKind.NETWORK

            "tool" in s && ("fail" in s || "error" in s) ||
                "工具" in s && ("失败" in s || "错误" in s) -> FailureKind.TOOL_FAIL

            else -> FailureKind.UNKNOWN
        }
    }

    /**
     * 决策：给定失败类别、该策略已尝试次数、能否换模型，返回下一步动作。
     *
     * @param attempts 已经用同一策略尝试的次数（0 = 还没试过）
     */
    fun decide(
        kind: FailureKind,
        attempts: Int,
        canSwitchModel: Boolean = true,
    ): RecoveryAction {
        val cap = maxAttempts(kind)
        if (attempts >= cap) {
            // 超限：能换模型就换（换模型等于换一条独立路径），否则停下问用户
            return if (canSwitchModel && kind != FailureKind.CONTEXT_LENGTH)
                RecoveryAction.SWITCH_MODEL
            else RecoveryAction.ASK_USER
        }
        return when (kind) {
            FailureKind.UNKNOWN -> RecoveryAction.ASK_USER
            FailureKind.CONTENT_FILTER -> RecoveryAction.SWITCH_MODEL
            FailureKind.CONTEXT_LENGTH -> RecoveryAction.COMPACT_RETRY
            FailureKind.TOOL_FAIL -> RecoveryAction.RETRY_BACKOFF
            FailureKind.RATE_LIMIT -> RecoveryAction.RETRY_BACKOFF
            FailureKind.TIMEOUT -> RecoveryAction.RETRY_SAME
            FailureKind.NETWORK -> RecoveryAction.RETRY_BACKOFF
        }
    }

    /** 给模型/用户看的动作说明，避免"silent retry"让人误以为卡死。 */
    fun hint(kind: FailureKind, action: RecoveryAction): String = when (action) {
        RecoveryAction.RETRY_SAME -> "${kind.name}：瞬时失败，原样重试一次。"
        RecoveryAction.RETRY_BACKOFF -> "${kind.name}：退避后重试，不要立刻连发。"
        RecoveryAction.COMPACT_RETRY -> "上下文超限：先压缩历史再重试，别直接重发同一份请求。"
        RecoveryAction.SWITCH_MODEL -> "${kind.name}：当前模型/端点不适用，换一条路径。"
        RecoveryAction.ASK_USER -> "${kind.name}：已多次尝试仍失败，说明卡点并问用户，别无限重试。"
        RecoveryAction.STOP -> "${kind.name}：无法恢复，停止本轮。"
    }

    /** 一次调用就把错误文本转成决策，附带说明。 */
    fun decideFromError(
        errorText: String,
        attempts: Int,
        canSwitchModel: Boolean = true,
    ): Pair<RecoveryAction, String> {
        val kind = classify(errorText)
        val action = decide(kind, attempts, canSwitchModel)
        return action to hint(kind, action)
    }
}
