package dev.jishu.agent.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

/**
 * 模型 → 用户的「提问闸门」。
 *
 * 审批弹窗只能回答「行 / 不行」，但真实任务里模型经常需要具体信息：
 * 发给谁、用哪个账号、要不要覆盖、选哪个文件。以前它只能猜，猜错就白跑一趟。
 *
 * 这里让工具挂起，等用户在 UI 上选/填完再继续 —— 和审批是同一个思路，
 * 只是把「布尔决策」换成「文本回答」。
 */
object AskBus {

    data class Ask(
        val id: Long,
        val prompt: String,
        val options: List<String>,
        val allowCustom: Boolean,
        val timeoutSec: Int,
    )

    private val seq = AtomicLong(0)
    private var gate: CompletableDeferred<String>? = null

    /** 当前待回答的问题；非 null 时 UI 应弹出提问框。 */
    @Volatile
    var current: Ask? = null
        private set

    /** UI 订阅：问题出现/结束时回调（ 表示关闭）。 */
    @Volatile
    var listener: ((Ask?) -> Unit)? = null

    /** 正在等待回答。 */
    fun isWaiting(): Boolean = current != null

    /**
     * 向用户提问并挂起等待回答。
     * 超时或被取消时返回一句说明，让模型知道「没拿到答案」而不是空字符串。
     */
    suspend fun ask(
        prompt: String,
        options: List<String>,
        allowCustom: Boolean,
        timeoutSec: Int = 300,
    ): String {
        val id = seq.incrementAndGet()
        val d = CompletableDeferred<String>()
        gate = d
        current = Ask(id, prompt, options, allowCustom, timeoutSec)
        listener?.invoke(current)
        return try {
            val ans = withTimeoutOrNull(timeoutSec.coerceIn(10, 1800) * 1000L) { d.await() }
            ans ?: "（用户 ${timeoutSec} 秒内没有回答，视为放弃。可以换个问法，或先用合理默认值继续并把假设说清楚。）"
        } finally {
            if (current?.id == id) {
                current = null
                listener?.invoke(null)
            }
            if (gate === d) gate = null
        }
    }

    /** UI 侧回填回答。 */
    fun answer(text: String) {
        gate?.complete(text)
    }

    /** UI 侧取消（用户点了「跳过」/关闭）。 */
    fun cancel() {
        gate?.complete("（用户跳过了这个问题，请用合理默认值继续，并说明你的假设。）")
    }

    /** 中止等待（用户停止任务时调用，避免永久挂起）。 */
    fun abort() {
        gate?.complete("（任务已中止，问题未回答。）")
    }
}
