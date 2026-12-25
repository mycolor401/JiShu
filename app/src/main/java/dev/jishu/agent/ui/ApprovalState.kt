package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.ApprovalPolicy
import dev.jishu.agent.core.ApprovalRequest
import dev.jishu.agent.core.AskBus
import dev.jishu.agent.core.Risk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 审批与追问领域（AppState 拆分第 7 块）。
 *
 * 这块的难点在于**每条审批都有自己的倒计时**：收到请求时起、用户点按钮或超时时停。
 * 所以倒计时 Job 跟着请求一起放进 [Entry]，由这里成对管理，
 * 外部只能通过 show / take / clear 操作，避免「Job 在 A 处取消、字段在 B 处重置」。
 *
 * 超时后的动作（engine.resolveApproval + notice）留在 AppState：
 * 那是业务副作用，不属于状态机。
 *
 * **为什么是队列而不是单个 approval 字段**：
 * 两个会话并行跑时可能同时各要一次审批。旧实现只有一个 slot，
 * 后到的把先到的直接顶掉——被顶掉那条的引擎还卡在 CompletableDeferred.await() 上，
 * 弹窗却再也不会出现，只能干等 10 分钟硬超时（看着就是「任务突然没动静了」）。
 * 改成队列之后：弹窗先显示队首，答完自动弹下一条，谁也不会被顶掉。
 */
class ApprovalState(private val scope: CoroutineScope) {

    /**
     * 一条待审批：请求本体 + 自己的剩余秒数 + 自己的超时回调。
     *
     * [remain] 用 Compose 状态单独存：弹窗上那个「N 秒后自动拒绝」每秒都要刷新，
     * 但队列里其它请求不该跟着一起重组。
     */
    class Entry(
        val req: ApprovalRequest,
        remainSec: Int,
        internal val onTimeout: (ApprovalRequest) -> Unit,
    ) {
        var remain by mutableStateOf(remainSec)
            internal set
        internal var timer: Job? = null

        /**
         * 到期时间戳（非 Compose 状态）。
         *
         * 中枢列表只需要「现在还剩几秒」，用它按当前时间反算，
         * 读取时不订阅 [remain] 那个每秒变化的 State——否则中枢整页每秒重组一次。
         */
        val expiresAt: Long = System.currentTimeMillis() + remainSec.coerceAtLeast(0) * 1000L
    }

    /**
     * 审批队列的无副作用快照（中枢卡片 / 通知用）。
     *
     * 不暴露 Entry 与内部计时器：调用方只能读，不能偷偷改队列状态。
     */
    data class Snap(
        val token: Long,
        val toolName: String,
        val risk: Risk,
        val argsPreview: String,
        val sessionId: Long,
        val remainSec: Int,
        val canAlways: Boolean,
    )

    private val queue = mutableStateListOf<Entry>()

    /**
     * 队列并发保护锁。
     *
     * 超时协程跑在 scope 的调度器上（生产是主线程，单测/异常场景可能是 Default），
     * 会和「入队 / 回答 / clear」同时改同一个 SnapshotStateList。
     * SnapshotStateList 不是线程安全的：并发 remove + add 会抛 IndexOutOfBoundsException，
     * 单测 timeoutOnlyRemovesItself 就因此偶发失败。所有读写统一走这把锁。
     */
    private val lock = Any()

    /** 队首待审批；非 null 时界面必须弹窗，否则对应引擎会一直挂起 */
    val approval: ApprovalRequest? get() = synchronized(lock) { queue.firstOrNull()?.req }

    /** 队首还剩多少秒自动拒绝 */
    val approvalRemainSec: Int get() = synchronized(lock) { queue.firstOrNull()?.remain ?: 0 }

    /** 排队中的审批总数（弹窗可显示「还有 N 条」） */
    val pendingCount: Int get() = synchronized(lock) { queue.size }

    /** 模型中途提问（ask_user 工具）。非 null 时必须画出提问卡片。 */
    var ask by mutableStateOf<AskBus.Ask?>(null)

    /** 追问框里的自定义回答 */
    var askCustom by mutableStateOf("")

    /**
     * 提问还剩多少秒自动跳过。
     *
     * 为什么不能直接用 `ask.timeoutSec`：那是**初始值**，画在界面上永远不动
     * （旧 AskDialog 就是这么写的，永远显示「300s 后自动跳过」）。
     * 这里和审批的 [Entry.remain] 一样开一个独立 Job 每秒刷新一个独立状态，
     * 既让倒计时是真的，也不把 ask 本体拖进每秒一次的失效。
     */
    var askRemainSec by mutableStateOf(0)
        private set

    private var askTimer: Job? = null

    /**
     * 入队一条审批并起它自己的倒计时。
     * [onTimeout] 在倒计时归零且请求仍在队列里时回调（当前实现是自动拒绝并提示）。
     */
    fun show(req: ApprovalRequest, timeoutSec: Int, onTimeout: (ApprovalRequest) -> Unit) {
        val e = Entry(req, timeoutSec, onTimeout)
        synchronized(lock) {
            // 同一个 token 重复上报（并发重发/工具重放）不重复入队，否则会弹两次同样的框
            if (queue.any { it.req.token == req.token }) return
            queue.add(e)
        }
        e.timer = scope.launch {
            while (e.remain > 0) {
                delay(1000)
                // 已被答掉 / 被 clear() 清掉：这个协程使命结束
                if (synchronized(lock) { queue.none { it === e } }) return@launch
                e.remain -= 1
            }
            // 只有「到期时自己还在队里」才回调：已被答掉/被清掉的不重复处理
            if (synchronized(lock) { queue.remove(e) }) onTimeout(req)
        }
    }

    /** 关闭全部弹窗并停掉所有倒计时（仅全局动作，例如退出时兜底） */
    fun clear() {
        synchronized(lock) {
            queue.forEach { it.timer?.cancel() }
            queue.clear()
        }
    }

    /**
     * 只清掉**某个会话**的待审批（用户按「停止」、撤回重发时调用）。
     *
     * 不能整队 clear()：另一个并行会话可能正在等它的审批，
     * 清了那条它的引擎就只能干等到超时（看着像任务突然不动了）。
     */
    fun clearForSession(sessionId: Long) {
        synchronized(lock) {
            val hit = queue.filter { it.req.sessionId == sessionId || it.req.sessionId == 0L }
            hit.forEach { it.timer?.cancel() }
            queue.removeAll(hit)
        }
    }

    /** 取下队首那条审批并复位它的倒计时（回答审批时调用） */
    fun take(): ApprovalRequest? {
        synchronized(lock) {
            val e = queue.firstOrNull() ?: return null
            e.timer?.cancel()
            queue.remove(e)
            return e.req
        }
    }

    /**
     * 按 token 取走指定的一条审批（中枢卡片直接处理「非队首」那条时用）。
     *
     * 只取消它自己的计时器、只移除它自己——队首和其它排队中的条目原样保留。
     * 找不到返回 null（可能刚被超时或另一处答掉了）。
     */
    fun take(token: Long): ApprovalRequest? {
        synchronized(lock) {
            val e = queue.firstOrNull { it.req.token == token } ?: return null
            e.timer?.cancel()
            queue.remove(e)
            return e.req
        }
    }

    /** 当前队列快照：按入队顺序返回，剩余秒数按 [now] 反算。 */
    fun pending(now: Long = System.currentTimeMillis()): List<Snap> = synchronized(lock) {
        queue.map { e ->
        val rem = ((e.expiresAt - now + 999L) / 1000L).toInt().coerceAtLeast(0)
        Snap(
            token = e.req.token,
            toolName = e.req.toolName,
            risk = e.req.risk,
            argsPreview = e.req.argsPreview,
            sessionId = e.req.sessionId,
            remainSec = rem,
            canAlways = canAlways(e.req),
        )
        }
    }

    companion object {
        /**
         * 这条审批是否有「总是允许」粒度。
         *
         * 与 ApprovalDialog 同一套判据：命令前缀 → 逐字命令 → 工具级（高危 shell 不给工具级）。
         * 抽到一处，弹窗和中枢卡片的按钮才不会一条显示一条不显示。
         */
        fun canAlways(req: ApprovalRequest): Boolean {
            val prefix = req.cmdPrefix?.takeIf { it.isNotBlank() }
            val exact = req.cmdExact?.takeIf { it.isNotBlank() }
            return prefix != null || exact != null || ApprovalPolicy.allowToolLevelGrant(req.toolName, req.risk)
        }
    }

    /**
     * 装/卸当前这条提问，并起停它自己的倒计时。
     *
     * 唯一入口：AppState 的 AskBus.listener 端、answerAsk、skipAsk 都走这里，
     * 避免「ask 置 null 了但计时器还在跑」这种成对散落的状态不一致。
     */
    fun applyAsk(q: AskBus.Ask?) {
        askTimer?.cancel()
        askTimer = null
        ask = q
        askCustom = ""
        if (q == null) {
            askRemainSec = 0
            return
        }
        // 必须走 AskBus 的同一个夹取函数：AskBus.ask 内部把 timeoutSec 夹到
        // 10~1800 秒才真正等待，这里若直接用原始值，模型传 3600 时卡片会从
        // 3600 开始倒计时、实际 1800 秒就超时消失——倒计时和真实超时对不上。
        askRemainSec = AskBus.clampTimeoutSec(q.timeoutSec)
        if (askRemainSec <= 0) return
        askTimer = scope.launch {
            // 每秒减一，减到 0 就退出；超时后 AskBus 自己会回一句「没等到」，
            // 到时候 listener 收到 null 会再走一次 applyAsk(null)，这里不用再管收尾。
            while (askRemainSec > 0 && ask?.id == q.id) {
                delay(1000)
                if (ask?.id != q.id) break
                askRemainSec -= 1
            }
        }
    }
}
