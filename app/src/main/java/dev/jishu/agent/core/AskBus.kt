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
        /**
         * 发起提问的会话 id（0 = 未知，按「当前会话」处理）。
         *
         * 为什么要有：提问卡片现在画在对话页的流内、紧挨输入框（见 AskCard）。
         * 旧版是根级 Dialog，全局显示，哪个会话的提问都无所谓；搬进对话流之后，
         * 用户在会话 B 却看到会话 A 的提问，点一下就把答案喂给了 A ——
         * 卡片必须只画在提问自己那个会话里。
         */
        val sessionId: Long = 0L,
    )

    /**
     * 把一个选项拆成「标题 + 说明」两行。
     *
     * 约定写法是 `标题｜说明`（全角竖线，模型习惯用的那个）；也容忍半角 `|`。
     * 切不开就把整串当标题 —— 旧数据 / 只有一句话的选项照样能显示。
     *
     * 纯函数放这里是为了可单测：UI 只负责按返回的两段画粗体行和灰字行。
     */
    fun splitOption(raw: String): Pair<String, String> {
        val s = raw.trim()
        val idx = s.indexOf('｜').takeIf { it >= 0 } ?: s.indexOf('|').takeIf { it >= 0 } ?: -1
        if (idx < 0) return s to ""
        val title = s.substring(0, idx).trim()
        val desc = s.substring(idx + 1).trim()
        // 标题空（选项写成「｜说明」）时整串当标题，不能返回空标题的按钮
        if (title.isEmpty()) return s to ""
        return title to desc
    }

    /** 等待时长的合法区间。 */
    const val MIN_TIMEOUT_SEC = 10
    const val MAX_TIMEOUT_SEC = 1800

    /**
     * 把 [ask] 的 timeoutSec 夹到合法区间。
     *
     * 必须**只有这一处**夹取：它的两处用法是「真正等多久」（[ask] 里的
     * withTimeoutOrNull）和「卡片上倒计时显示几秒」（ApprovalState.applyAsk）。
     * 两边各写一份 coerce 就会对不上——比如模型传 3600，倒计时从 3600 开始数，
     * 而真正 1800 秒就超时了，卡片会在半路突然消失。
     */
    fun clampTimeoutSec(sec: Int): Int = sec.coerceIn(MIN_TIMEOUT_SEC, MAX_TIMEOUT_SEC)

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
        sessionId: Long = 0L,
    ): String {
        val id = seq.incrementAndGet()
        val d = CompletableDeferred<String>()
        gate = d
        current = Ask(id, prompt, options, allowCustom, timeoutSec, sessionId)
        listener?.invoke(current)
        return try {
            val waitSec = clampTimeoutSec(timeoutSec)
            val ans = withTimeoutOrNull(waitSec * 1000L) { d.await() }
            ans ?: "（用户 ${waitSec} 秒内没有回答，视为放弃。可以换个问法，或先用合理默认值继续并把假设说清楚。）"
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
