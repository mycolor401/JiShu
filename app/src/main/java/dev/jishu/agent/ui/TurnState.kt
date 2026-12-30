package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 回合执行领域（AppState 拆分第 2 步，也是最大的一块：17 个字段）。
 *
 * 它承载「一轮对话正在怎么跑」的全部瞬时状态：流式文本、正在执行的工具、
 * 轮次进度、耗时时钟。共同特征——**每轮开始重置、每轮结束清空**，
 * 与会话内容、角色、设置这些长期状态没有任何交叠，所以边界是干净的。
 *
 * 拆分方式与 [BalanceState] 不同：这里**不做转发**，UI 直接读 `state.turn.xxx`。
 *
 * 为什么换：BalanceState 那套转发每个字段要写 3 行 get/set，17 个字段就是 50 行
 * 纯样板，而且在 AppState 里留两处真相（字段读写到底落在哪）反而更难查。
 * 直接暴露 `turn` 属性，调用点改一次 `state.streamingText` → `state.turn.streamingText`，
 * 之后每次扩展领域都不用再动 AppState 一行。
 *
 * 重组收益：流式气泡现在只依赖 `turn` 这一个对象里的字段，与 messages、notice、
 * balance 等状态彻底脱钩，流式刷新的失效范围进一步收窄。
 */
class TurnState(private val scope: CoroutineScope) {

    /* ---------------- 流式输出 ---------------- */

    var streamingText by mutableStateOf("")
        private set
    var streamingReasoning by mutableStateOf("")
        private set

    // 流式增量先攒在缓冲里，按 STREAM_FLUSH_MS 刷一次 Compose 状态。
    // 每个 token 直接写 state 会让长回答整段重新排版（Text measure 是 O(n)），
    // 跟随滚动时每帧都在排版几万字，于是掉帧；攒批后 measure 次数直接降一个量级。
    private val streamBuf = StringBuilder()
    private val reasonBuf = StringBuilder()
    private var streamFlushJob: Job? = null

    /** 整个回合是否在跑（发请求 + 工具执行都算）。 */
    var busy by mutableStateOf(false)

    /* ---------------- 正在执行的工具 ---------------- */

    var runningTool by mutableStateOf("")
    /** 正在执行的工具的参数摘要：执行中占位卡片要显示它 */
    var runningToolArgs by mutableStateOf("")

    /**
     * 本批已宣告、尚未回报完成的工具数（0 = 没有工具在跑）。
     *
     * 为什么需要它：并行只读工具是「先把 N 个 ToolStarted 连发出来，全部跑完再逐个 ToolFinished」。
     * 只留 runningTool 一个单值时，卡片永远只剩最后一个工具的名字和参数，前面几个等于没显示，
     * 看起来就像整批都卡在那一个工具上。串行批次天然恒为 1，收到第一个 ToolFinished 就归零。
     */
    var runningToolCount by mutableStateOf(0)

    /** 当前工具开始时间（0 表示没有工具在跑）：执行中卡片算实时耗时用 */
    var toolStartedAt by mutableStateOf(0L)

    /**
     * 本回合已产出正文/思考的**估算 token 数**，悬浮胶囊底栏用它显示「8.3k tok」。
     *
     * 为什么不直接用引擎回来的 usage：那是整轮结束才有的真值，中途拿不到；
     * 而胶囊要「实时进展」，中途一个数字都不给等于这一步没做。
     * 这里按 [estimateTokens] 逐段累加：单段估算再求和，与整段估算结果只差取整误差，
     * 不会越跑越漂（不像「按字符数乘系数」那种会随中英比例变化越漂越远）。
     */
    var estTokens by mutableStateOf(0)
        private set

    /**
     * 当前这条助手消息（流式段）的实时估算输出 token 与速度，只给流式气泡下的统计行用。
     *
     * 为什么另开一份而不是复用 [estTokens]：estTokens 是整个回合的累计（胶囊底栏用），
     * 跨多次迭代不清零；而「这条回复生成得有多快」必须按段算，段结束（AssistantDone）
     * 就归零，否则第二轮的 tok/s 会被第一轮的 token 数抬得虚高。
     */
    var genOutTokens by mutableStateOf(0)
        private set
    var genSpeed by mutableStateOf(0)
        private set
    /** 本条回复首个增量到达的时刻（0 = 这段还没开始吐字） */
    private var genStartedAt = 0L
    /** 还没被刷新节拍取走的估算 token 数（见 flushStream） */
    private var genPendingTokens = 0
    /** 还没被刷新节拍取走的回合累计 token 数（见 flushStream，与 genPendingTokens 同源不同账） */
    private var estPendingTokens = 0

    /**
     * 累加产出。思考也算产出——模型在想就是在干活，胶囊上该看到数字在动。
     *
     * 只进待刷账，不直接写 [estTokens] 状态、也不推胶囊：每个 delta 都写会让
     * 读 estTokens 的界面和胶囊监听以网络包频率重组/重画，与文本 40ms 批量刷
     * 的设计不一致。flushStream 取账时同频落状态并推胶囊。
     */
    fun addOutput(text: String) {
        if (text.isNotEmpty()) {
            val n = dev.jishu.agent.core.estimateTokens(text)
            estPendingTokens += n
            if (genStartedAt == 0L) genStartedAt = System.currentTimeMillis()
            genPendingTokens += n
        }
    }

    /** 把待刷的回合累计 token 落进状态并推胶囊（flushStream / resetStream 共用）。 */
    private fun flushEstTokens() {
        if (estPendingTokens <= 0) return
        estTokens += estPendingTokens
        estPendingTokens = 0
        dev.jishu.agent.core.CapsuleBus.setCounters(tokens = estTokens)
    }

    /* ---------------- 轮次进度 ---------------- */

    /** 长任务进度：当前轮次 / 轮次上限（0 表示未在跑）。用于顶部细进度条与文案 */
    var progressIteration by mutableStateOf(0)
    var progressMax by mutableStateOf(0)

    /**
     * 本轮内的步级进度：已完成步数 / 本轮预计总步数。
     *
     * 轮次粒度太粗——一轮里跑 5 个工具，UI 的「第 3 轮」几秒不动，用户以为卡住了。
     * 引擎在模型回复后与每个工具结束时都推一次（见 AgentEvent.Progress），这里存下来给副标题用。
     * stepTotal=0 表示还没进入工具阶段（流式产出中），界面不显示步数。
     */
    var progressStep by mutableStateOf(0)
    var progressStepTotal by mutableStateOf(0)
    /** 最近一步在跑什么工具（空 = 模型回复阶段） */
    var progressStepLabel by mutableStateOf("")

    /** 本回合开始时间（0 表示没有回合在跑）：等待条算「已用时」用 */
    var turnStartedAt by mutableStateOf(0L)

    /**
     * 一秒一跳的时钟刻度（毫秒时间戳）。
     *
     * 为什么单独开一个变量：耗时文案不能靠「每次重组时读一次 System.currentTimeMillis()」——
     * 那样数字只会在别的状态变化时顺带刷新，长工具静默跑几分钟，界面就一直停在「0s」。
     * 只有这个 tick 在变，读到它的那一个 Composable 才会每秒重算一次，代价可控。
     */
    var clockTick by mutableStateOf(0L)
        private set

    /** 每秒推进 [clockTick] 的协程；只在回合进行中活着，避免空转耗电 */
    private var clockJob: Job? = null

    /** 本轮最后一次助手正文：通知摘要 / 中枢「最近完成」用；beginTurn / finishRound 清空 */
    var lastReply by mutableStateOf("")
        private set

    /** 本轮是否出过错（AgentEvent.Error 或协程兜底 catch）：收尾时决定通知/完成卡的文案与颜色 */
    var lastFailed by mutableStateOf(false)

    fun noteReply(text: String) {
        if (text.isNotBlank()) lastReply = text
    }

    /* ---------------- 单步 / 截断标记 ---------------- */

    /** 单步模式下正在等用户点「继续」 */
    var stepPaused by mutableStateOf(false)

    /** 正在压缩上下文：防止连点重复压缩（每次都要读全量消息再重写，代价不低） */
    var compacting by mutableStateOf(false)

    /** 上一轮被轮次上限截断：给「继续」入口用。不挂在 notice 上，因为 notice 会自己消失 */
    var turnLimitHit by mutableStateOf(false)

    /** 上一轮是否被长度上限截断（显示「继续」入口用，下一轮开始时清掉）。 */
    var lastTruncated by mutableStateOf(false)

    /** 上一轮是否因连接中断提前结束：对话区出「继续」按钮用，下一轮开始时清掉。 */
    var streamBroken by mutableStateOf(false)

    /* ---------------- 流式缓冲 ---------------- */

    /**
     * 追加流式增量并按固定间隔批量刷新。
     * 高频 delta 只进缓冲，不直接写 Compose 状态，避免"每 token 一次重排"。
     */
    fun appendStream(text: String, reasoning: Boolean) {
        if (reasoning) reasonBuf.append(text) else streamBuf.append(text)
        if (streamFlushJob?.isActive == true) return
        streamFlushJob = scope.launch {
            delay(STREAM_FLUSH_MS)
            flushStream()
        }
    }

    /** 把缓冲里的增量刷进 Compose 状态。streamingText 始终是全量文本，这里做的是追加。 */
    fun flushStream() {
        if (streamBuf.isNotEmpty()) {
            streamingText = streamingText + streamBuf
            streamBuf.setLength(0)
        }
        if (reasonBuf.isNotEmpty()) {
            streamingReasoning = streamingReasoning + reasonBuf
            reasonBuf.setLength(0)
        }
        // 回合累计 token 与文本同频落账（见 addOutput）
        flushEstTokens()
        // 实时速度按 40ms 的刷新节拍更新（与文本刷新同频），不跟着每个 delta 写状态：
        // 每个 delta 都写会让下面的统计行以网络包频率重组。前 200ms 不出数——
        // 刚开头一两个 token 除出来是几千 tok/s，纯属噪声。
        if (genPendingTokens > 0 && genStartedAt > 0L) {
            genOutTokens += genPendingTokens
            genPendingTokens = 0
            val el = System.currentTimeMillis() - genStartedAt
            if (el >= 200) genSpeed = (genOutTokens * 1000L / el).toInt()
        }
    }

    /** 清空流式状态：必须连缓冲和待刷任务一起清，否则旧内容会在下一轮被刷出来 */
    fun resetStream() {
        // 回合累计账先落袋再清段：AssistantDone 是直接 reset 不经 flush 的，
        // 不刷的话最后不到 40ms 的增量 token 就丢了，胶囊数字会少一截。
        flushEstTokens()
        streamFlushJob?.cancel()
        streamFlushJob = null
        streamBuf.setLength(0)
        reasonBuf.setLength(0)
        streamingText = ""
        streamingReasoning = ""
        genOutTokens = 0
        genSpeed = 0
        genStartedAt = 0L
        genPendingTokens = 0
    }

    /* ---------------- 时钟 ---------------- */

    fun startClock() {
        clockJob?.cancel()
        clockTick = System.currentTimeMillis()
        clockJob = scope.launch {
            while (isActive) {
                delay(1000)
                clockTick = System.currentTimeMillis()
            }
        }
    }

    fun stopClock() {
        clockJob?.cancel()
        clockJob = null
    }

    /** 一轮开始时调用：重置全部轮内状态，避免上一轮的残留串到这一轮。 */
    fun beginTurn(now: Long) {
        resetStream()
        estTokens = 0
        turnStartedAt = now
        runningToolCount = 0
        toolStartedAt = 0L
        progressIteration = 0
        progressMax = 0
        progressStep = 0
        progressStepTotal = 0
        progressStepLabel = ""
        turnLimitHit = false
        lastTruncated = false
        streamBroken = false
        stepPaused = false
        lastReply = ""
        lastFailed = false
        startClock()
    }

    /**
     * 一个回合跑完了：清掉「正在进行的痕迹」，保留流式文本与「继续」入口用的标记。
     *
     * 与旧版 finally 里那十几行赋值等价，但作用在**本会话的** TurnState 上。
     * 从前只对「当前正在看的会话」清，后台会话的 busy/runningTool 永远停在最后状态；
     * 现在按会话分桶后，谁的回合结束就清谁自己那份。
     */
    fun finishRound() {
        busy = false
        runningTool = ""
        runningToolArgs = ""
        runningToolCount = 0
        toolStartedAt = 0L
        progressIteration = 0
        progressMax = 0
        progressStep = 0
        progressStepTotal = 0
        progressStepLabel = ""
        stepPaused = false
        turnStartedAt = 0L
        lastReply = ""
        lastFailed = false
        stopClock()
    }

    /** 一轮结束时调用：把进度与时钟归零（保留 streamingText，由调用方决定何时 resetStream）。 */
    fun endTurn() {
        runningToolCount = 0
        estTokens = 0
        estPendingTokens = 0
        progressIteration = 0
        progressMax = 0
        progressStep = 0
        progressStepTotal = 0
        progressStepLabel = ""
        toolStartedAt = 0L
        turnStartedAt = 0L
        stopClock()
    }
}

/** 流式文本的批量刷新间隔，见 [TurnState.appendStream] 的注释。 */
private const val STREAM_FLUSH_MS = 40L
