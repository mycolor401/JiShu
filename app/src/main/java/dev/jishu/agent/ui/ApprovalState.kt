package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.ApprovalFact
import dev.jishu.agent.core.ApprovalRequest
import dev.jishu.agent.core.ApprovalTiming
import dev.jishu.agent.core.AskBus
import dev.jishu.agent.core.CapsuleBus
import dev.jishu.agent.core.Risk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 审批与追问领域（AppState 拆分第 7 块）。
 *
 * 超时口径（ApprovalTiming 唯一来源）：**只有队首、且应用在后台时才倒计时**。
 * 前台看着弹窗时暂停——用户正审着长命令不能被自动拒绝；排队中的不计时，
 * 轮到队首才开始（旧实现每条入队就各自倒计时，没轮到就可能先过期）。
 * 全队列共用一个计时协程，零浪费：队列空时协程不存在。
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
class ApprovalState(
    private val scope: CoroutineScope,
    /** 应用是否在前台；可注入便于单测，生产读 CapsuleBus 的前后台标记。 */
    private val foreground: () -> Boolean = { CapsuleBus.isForeground() },
    /** 计时节拍（毫秒）；单测可调小加速，生产 1 秒。 */
    private val tickMs: Long = 1000L,
) {

    /**
     * 一条待审批：请求本体 + 自己的剩余秒数 + 自己的超时回调。
     *
     * [remain] 用 Compose 状态单独存：弹窗上那个「N 秒后自动拒绝」每秒都要刷新，
     * 但队列里其它请求不该跟着一起重组。
     */
    class Entry(
        val req: ApprovalRequest,
        timeoutSec: Int,
        internal val onTimeout: (ApprovalRequest) -> Unit,
    ) {
        /** 剩余秒数（Compose 状态）：只有成为队首且在后台时才递减。 */
        var remain by mutableStateOf(timeoutSec.coerceAtLeast(0))
            internal set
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
        /** 完整参数文本（与弹窗同口径，中枢卡展开看全文用） */
        val fullArgs: String = "",
        val fullArgsTotal: Int = 0,
        val facts: List<ApprovalFact> = emptyList(),
        /** 「总是允许」实际放开的范围；null = 只能逐次确认 */
        val grantLabel: String? = null,
        /** 是否队首（正在弹窗展示的那条）；排队中的不计时 */
        val isHead: Boolean = false,
        /** 队首且前台查看中：倒计时暂停，不会超时 */
        val paused: Boolean = false,
    )

    private val queue = mutableStateListOf<Entry>()

    /**
     * 子引擎审批的裁决回填（token → 发起引擎的 resolveApproval）。
     * 主引擎审批不登记，ChatState 回落到主引擎。答完/超时/清队列时摘除。
     */
    private val resolvers = HashMap<Long, (Long, dev.jishu.agent.core.ApprovalDecision) -> Unit>()

    /**
     * 队首需要在后台通知用户时回调（转后台瞬间 / 排队晋升队首且在后台）。
     * ChatState 注册：按通知开关决定是否真发。排队中的不通知，
     * 文案秒数与队首实际剩余一致。
     */
    var onHeadNeedsNotify: ((ApprovalRequest, Int) -> Unit)? = null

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

    /** 队首还剩多少秒（后台未处理）自动拒绝 */
    val approvalRemainSec: Int get() = synchronized(lock) { queue.firstOrNull()?.remain ?: 0 }

    /**
     * 队首倒计时是否暂停中（前台查看中）。
     * Compose 状态：计时协程每节拍刷新，弹窗据此把倒计时换成
     * 「前台查看中，不会自动拒绝」，不显示误导秒数。
     */
    var approvalPaused by mutableStateOf(false)
        private set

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
     * 入队一条审批。倒计时不在入队时起：只有队首在后台才走秒，
     * 由全队列共用的计时协程驱动（见 [ensureTicker]）。
     * [onTimeout] 在队首后台倒计时归零时回调（当前实现是超时未处理并提示）。
     */
    fun show(
        req: ApprovalRequest,
        timeoutSec: Int,
        resolver: ((Long, dev.jishu.agent.core.ApprovalDecision) -> Unit)? = null,
        onTimeout: (ApprovalRequest) -> Unit,
    ) {
        synchronized(lock) {
            // 同一个 token 重复上报（并发重发/工具重放）不重复入队，否则会弹两次同样的框
            if (queue.any { it.req.token == req.token }) return
            if (resolver != null) resolvers[req.token] = resolver
            queue.add(Entry(req, timeoutSec, onTimeout))
            // 队首的暂停状态立刻定下来，弹窗第一帧就别显示误导倒计时
            if (queue.size == 1) approvalPaused = foreground()
        }
        ensureTicker()
    }

    private var ticker: Job? = null

    /**
     * 全队列唯一的计时协程：队列非空时存在，空了自停。
     * 每节拍只处理队首：前台暂停（刷新 [approvalPaused] 供弹窗显示），
     * 后台走一秒；归零则摘下队首并回调 onTimeout，下一条自动成为队首
     * 并从满格开始计（排队时间不扣它的额度）。
     */
    private fun ensureTicker() {
        synchronized(lock) {
            if (ticker?.isActive == true) return
            ticker = scope.launch {
                var wasForeground = foreground()
                var lastNotifiedToken = -1L
                while (true) {
                    delay(tickMs)
                    var expired: Entry? = null
                    var notifyHead: Pair<ApprovalRequest, Int>? = null
                    synchronized(lock) {
                        val head = queue.firstOrNull()
                        if (head == null) {
                            approvalPaused = false
                            lastNotifiedToken = -1L
                            // 锁内先摘登记再退出：否则 show() 可能看到「协程还活着」
                            // 而不再启动新计时，队列却已经非空——队首永远不超时
                            ticker = null
                            return@launch
                        }
                        val fg = foreground()
                        approvalPaused = fg
                        if (!fg && (wasForeground || head.req.token != lastNotifiedToken)) {
                            // 前台到达没通知、切后台倒计时在走：补发队首通知；
                            // 排队晋升队首且在后台同样补发（排队期间不通知）
                            notifyHead = head.req to head.remain
                            lastNotifiedToken = head.req.token
                        }
                        wasForeground = fg
                        if (ApprovalTiming.shouldTick(isHead = true, foreground = fg)) {
                            if (head.remain > 0) head.remain -= 1
                            if (head.remain <= 0) {
                                queue.remove(head)
                                expired = head
                            }
                        }
                    }
                    // 回调在锁外：onTimeout/通知都是业务副作用，不能在队列锁里跑
                    notifyHead?.let { (req, remain) -> onHeadNeedsNotify?.invoke(req, remain) }
                    expired?.let { it.onTimeout(it.req) }
                }
            }
        }
    }

    /** 取走某条审批的裁决回填（子引擎用）；没有返回 null（主引擎审批）。 */
    fun consumeResolver(
        token: Long,
    ): ((Long, dev.jishu.agent.core.ApprovalDecision) -> Unit)? =
        synchronized(lock) { resolvers.remove(token) }

    /**
     * 关闭全部弹窗（仅全局动作，例如退出时兜底）。计时协程发现队列空会自停。
     *
     * 被清掉的每条都回填 TIMEOUT（走各自 onTimeout，与后台倒计时归零同口径）：
     * 只摘队列不回填的话，对应引擎还卡在 await() 上干等——子引擎审批
     * 尤其如此（发起方未必被取消）。resolver 不预先摘除，onTimeout 里
     * consumeResolver 才能拿到子引擎回填口；回调后统一清残留。
     */
    fun clear() {
        val removed = synchronized(lock) {
            val copy = queue.toList()
            queue.clear()
            copy
        }
        approvalPaused = false
        try {
            // 逐条 runCatching：一条回调抛异常不能中断其余回填（挂死复现）
            removed.forEach { runCatching { it.onTimeout(it.req) } }
        } finally {
            synchronized(lock) { removed.forEach { resolvers.remove(it.req.token) } }
        }
    }

    /**
     * 只清掉**某个会话**的待审批（用户按「停止」、撤回重发时调用）。
     *
     * 不能整队 clear()：另一个并行会话可能正在等它的审批，
     * 清了那条它的引擎就只能干等到超时（看着像任务突然不动了）。
     */
    fun clearForSession(sessionId: Long) {
        val hit = synchronized(lock) {
            val matched = queue.filter { it.req.sessionId == sessionId }
            queue.removeAll(matched)
            matched
        }
        // 与 clear() 同口径回填 TIMEOUT：清会话不能让等待中的引擎挂死
        try {
            hit.forEach { runCatching { it.onTimeout(it.req) } }
        } finally {
            synchronized(lock) { hit.forEach { resolvers.remove(it.req.token) } }
        }
    }

    /** 取下队首那条审批（回答审批时调用）；下一条成为队首并开始自己的计时 */
    fun take(): ApprovalRequest? = synchronized(lock) {
        if (queue.isEmpty()) null else queue.removeAt(0).req
    }

    /**
     * 按 token 取走指定的一条审批（中枢卡片直接处理「非队首」那条时用）。
     * 只移除它自己——队首和其它排队中的条目原样保留。
     * 找不到返回 null（可能刚被超时或另一处答掉了）。
     */
    fun take(token: Long): ApprovalRequest? = synchronized(lock) {
        val e = queue.firstOrNull { it.req.token == token } ?: return null
        queue.remove(e)
        e.req
    }

    /** 当前队列快照：按入队顺序返回，队首标记与暂停状态一并给出。 */
    fun pending(now: Long = System.currentTimeMillis()): List<Snap> = synchronized(lock) {
        val fg = foreground()
        queue.mapIndexed { index, e ->
            Snap(
                token = e.req.token,
                toolName = e.req.toolName,
                risk = e.req.risk,
                argsPreview = e.req.argsPreview,
                sessionId = e.req.sessionId,
                remainSec = e.remain,
                canAlways = canAlways(e.req),
                fullArgs = e.req.fullArgs,
                fullArgsTotal = e.req.fullArgsTotal,
                facts = e.req.facts,
                grantLabel = e.req.grantLabel,
                isHead = index == 0,
                paused = index == 0 && fg,
            )
        }
    }

    companion object {
        /** 这条审批是否有「总是允许」粒度（引擎下发的 grantLabel 为准）。 */
        fun canAlways(req: ApprovalRequest): Boolean =
            // 引擎算好的授权范围是唯一判据：有范围才有「总是允许/本会话」按钮，
            // 弹窗与中枢卡同口径，不再各算一遍粒度
            !req.grantLabel.isNullOrBlank()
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
