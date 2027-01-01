package dev.jishu.agent.core

/**
 * 子引擎审批转发总线。
 *
 * 团队子任务（TeamRunner 独立引擎）与委派子角色（runSubAgent）不在主对话
 * 事件流上，它们的 ApprovalNeeded 若被 collect 吞掉，引擎只能干等超时
 * （旧实现 600s 自动拒绝、现在无独立硬超时会挂满任务时限）。
 * 子引擎把审批经这里转发到主审批队列，裁决经 resolver 回到发起引擎。
 * 没注册 handler（无 UI）时调用方立即按 TIMEOUT 处理，不挂死。
 */
object ApprovalBus {

    /** 主队列入队口：请求 + 裁决回填（token, decision）。UI 层注册。 */
    @Volatile
    var handler: ((ApprovalRequest, (Long, ApprovalDecision) -> Unit) -> Unit)? = null

    /** 子任务结束/取消时清掉它在主队列里的待审批（按临时会话 id）。 */
    @Volatile
    var cancelSessionHandler: ((Long) -> Unit)? = null

    /** 转发一条审批到主队列；无 handler 返回 false，调用方应立即超时处理。 */
    fun forward(req: ApprovalRequest, resolver: (Long, ApprovalDecision) -> Unit): Boolean {
        val h = handler ?: return false
        h(req, resolver)
        return true
    }

    fun cancelSession(sessionId: Long) {
        cancelSessionHandler?.invoke(sessionId)
    }
}
