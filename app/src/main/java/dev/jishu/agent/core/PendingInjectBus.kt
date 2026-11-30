package dev.jishu.agent.core

import java.util.concurrent.ConcurrentLinkedQueue

/**
 * 用户「插话」的跨层传递通道（UI 线程 → 引擎协程）。
 *
 * 为什么需要独立的 bus，而不是靠 AppState 在回合结束时 drain：
 *
 * 插话的语义是「**下一步生效**」——用户希望它在本轮任务的下一个决策点就被看到。
 * 但 AgentEngine.run() 内部是一个 iterations 大循环（跑工具、再请求模型、再跑工具…），
 * 可能要几十轮、几分钟才 return。而 AppState 原有的 drainPending() 挂在
 * launchTurn 的 finally 里，只有 run() 返回、flow.collect 结束时才执行 ——
 * 于是任务跑多久，插话就在气泡里挂多久，用户看到的就是「下一步生效根本没生效」。
 *
 * 正确做法是把通道下沉到引擎内部：引擎每进入新一轮（iteration 边界）就 poll 一次，
 * 取到插话就 append 成一条真正的 USER 消息进历史，下一轮请求模型时它就在上下文里。
 *
 * 为什么选「轮次边界」而不是「工具调用中间」：
 * 工具执行到一半往 history 里插消息，会打乱 assistant(tool_calls) → tool(result)
 * 的配对结构，OpenAI 兼容端点会直接 400。轮次边界是唯一安全且语义清晰的注入点。
 *
 * 队列容量上限：插话是人工输入的，正常不会堆积；但用户连点几十次也不该把内存拖爆，
 * 超过上限丢弃最旧的（并让调用方知道）。
 */
object PendingInjectBus {

    /** 最多缓存多少条待注入插话。 */
    private const val MAX_QUEUE = 20

    private val queue = ConcurrentLinkedQueue<String>()

    /** UI 侧：把一条插话放进待注入队列。返回 false 表示队列已满被丢弃。 */
    fun push(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return true
        if (queue.size >= MAX_QUEUE) {
            queue.poll()
            queue.offer(t)
            return false
        }
        queue.offer(t)
        return true
    }

    /**
     * 引擎侧：取一条待注入插话；没有就返回 null。
     *
     * 一次只取一条：多条插话应该分多轮注入，让模型逐条回应，
     * 一次全塞进去会变成一大段混在一起的指令，模型容易只回应最后一句。
     */
    fun poll(): String? = queue.poll()

    /** 当前排队数量（UI 可用来显示「还有 N 条插话等待生效」）。 */
    fun size(): Int = queue.size

    /** 清空（用户停止任务 / 切换会话时调用，避免把上一条会话的插话带到新会话）。 */
    fun clear() = queue.clear()

    /**
     * 按文本移除队列里的第一条同类插话。
     *
     * 用途：处理「总线与 AppState 待发队列双轨」带来的竞态。
     * 某轮结束时如果引擎还没来得及 poll，AppState.drainPending 会把它当成新回合发出去；
     * 此时总线里那条还在，下一次轮次边界又会被注入一遍 —— 同一句话发两次。
     * 所以 drainPending 取走一条时，必须同步把它从总线里摘掉。
     */
    fun removeFirst(text: String): Boolean {
        val t = text.trim()
        for (e in queue) {
            if (e == t && queue.remove(e)) return true
        }
        return false
    }
}
