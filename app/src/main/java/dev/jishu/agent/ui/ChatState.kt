package dev.jishu.agent.ui

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import dev.jishu.agent.agent.AgentEngine
import dev.jishu.agent.core.AgentEvent
import dev.jishu.agent.core.GitRepo
import dev.jishu.agent.core.Attachment
import dev.jishu.agent.core.Attachments
import dev.jishu.agent.core.ApprovalDecision
import dev.jishu.agent.core.ApprovalRequest
import dev.jishu.agent.core.CrashGuard
import dev.jishu.agent.core.AskBus
import dev.jishu.agent.core.ChatMessage
import dev.jishu.agent.core.ModelProfile
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.resolveSessionProfile
import dev.jishu.agent.core.COMPACT_NO_SAFE_CUT
import dev.jishu.agent.core.COMPACT_TOO_FEW
import dev.jishu.agent.runtime.Scheduler
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.TaskItem
import dev.jishu.agent.core.TaskLogic
import dev.jishu.agent.core.StepState
import dev.jishu.agent.gui.A11yBootstrap
import dev.jishu.agent.gui.A11yService
import dev.jishu.agent.llm.BalanceClient
import dev.jishu.agent.mcp.McpManager
import dev.jishu.agent.mcp.McpStatus
import dev.jishu.agent.runtime.AndroidToolRuntime
import dev.jishu.agent.store.SessionMeta
import dev.jishu.agent.store.SessionRepo
import dev.jishu.agent.store.SessionUsage
import dev.jishu.agent.store.TeamRepo
import dev.jishu.agent.store.TeamTask
import dev.jishu.agent.tools.DispatchTeamTool
import dev.jishu.agent.tools.TeamTaskSpec
import dev.jishu.agent.tools.*
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import dev.jishu.agent.runtime.RunnerService
import java.io.File
import java.text.SimpleDateFormat

/**
 * 聊天回合领域对 AppState 的窄接口（拆分第二轮第 13 步）。
 *
 * ChatState 不持有 AppState 本体，只通过这里回调组装层/其它域：
 * 当前回合表、生效模型档案、会话列表刷新、自动标题/记忆抽取、
 * 完成记录/标题、用量刷新、临时会话判定、会话重载、runtime 工厂。
 * AppState 以匿名对象实现，方法体只转发到既有成员，行为不变。
 */
interface ChatHost {
    val turn: TurnState
    fun turnFor(sid: Long): TurnState
    fun effectiveProfile(): ModelProfile
    fun refreshSessions(): Unit
    fun autoTitleFromFirstUser(sid: Long): Unit
    fun autoExtractMemory(sid: Long): Unit
    fun recordFinish(s: dev.jishu.agent.core.FinishSnap): Unit
    fun titleOf(sid: Long): String
    fun refreshSessionUsage(): Unit
    fun isEphemeralId(sid: Long): Boolean
    fun reload(afterLoad: (() -> Unit)? = null): Unit
    fun runtime(): AndroidToolRuntime
    fun isPinnedSession(sid: Long): Boolean
    fun switchSession(id: Long): Unit
}

/**
 * 聊天发送/回合执行/审批入口/消息操作领域（拆分第二轮第 13 步）。
 *
 * 原 AppState V 段（send/handleEvent/launchTurn/重新生成/变体）+ W 段
 * （compressNow/审批入口/fork/recall/delete/rewind，原方案 12 步的消息操作
 * 随本步一并落 ChatState）+ refreshMcp/toolLabel/clearAlwaysAllow 整体搬入，
 * 函数体原样移动；AppState 留薄转发，调用点零改动。
 * 依赖：各 *State/引擎/仓库直接构造注入（声明均在本段之前）；
 * 待发队列经 PendingState 访问（runningJobs/job/pendingQueue 等以私有委托保持原写法）；
 * 回 AppState 的回调走 ChatHost 窄接口，不直接持有 AppState。
 */
class ChatState(
    private val ctx: Context,
    private val prefs: Prefs,
    private val repo: SessionRepo,
    private val scope: CoroutineScope,
    private val engine: AgentEngine,
    private val registry: ToolRegistry,
    private val chars: CharacterState,
    private val shell: UiShellState,
    private val session: SessionState,
    private val composer: ComposerState,
    private val approvalState: ApprovalState,
    private val balanceState: BalanceState,
    private val ttsState: TtsState,
    private val pending: PendingState,
    private val git: GitState,
    private val host: ChatHost,
) {
    /*
     * 审批超时秒数唯一来源 ApprovalTiming.TIMEOUT_SEC：只有队首在后台才倒计时，
     * 前台查看不自动拒绝，排队不计时。引擎只等这里的裁决，不再另设秒数。
     */
    private val APPROVAL_TIMEOUT_SEC = dev.jishu.agent.core.ApprovalTiming.TIMEOUT_SEC

    // ---- ChatHost / PendingState / GitState / TtsState 私有委托：保持搬入函数体原写法 ----
    private val turn: TurnState get() = host.turn
    private fun turnFor(sid: Long): TurnState = host.turnFor(sid)
    private fun effectiveProfile(): ModelProfile = host.effectiveProfile()
    private fun refreshSessions(): Unit = host.refreshSessions()
    private fun autoTitleFromFirstUser(sid: Long): Unit = host.autoTitleFromFirstUser(sid)
    private fun autoExtractMemory(sid: Long): Unit = host.autoExtractMemory(sid)
    private fun recordFinish(s: dev.jishu.agent.core.FinishSnap): Unit = host.recordFinish(s)
    private fun titleOf(sid: Long): String = host.titleOf(sid)
    private fun refreshSessionUsage(): Unit = host.refreshSessionUsage()
    private fun isEphemeralId(sid: Long): Boolean = host.isEphemeralId(sid)
    private fun reload(afterLoad: (() -> Unit)? = null): Unit = host.reload(afterLoad)
    private fun runtime(): AndroidToolRuntime = host.runtime()
    private fun isPinnedSession(sid: Long): Boolean = host.isPinnedSession(sid)
    private fun switchSession(id: Long): Unit = host.switchSession(id)
    private fun reloadTasks(): Unit = session.reloadTasks()
    private val runningJobs: MutableMap<Long, Job> get() = pending.runningJobs
    private val job: Job? get() = pending.job
    private val leftThisTurn: java.util.concurrent.ConcurrentHashMap<Long, Boolean>
        get() = pending.leftThisTurn
    private fun leavesForeground(name: String, argsPreview: String): Boolean =
        pending.leavesForeground(name, argsPreview)
    private fun returnToChat(reason: String): Unit = pending.returnToChat(reason)
    private fun clearReturnState(sid: Long): Unit = pending.clearReturnState(sid)
    private fun pendingQueue(sid: Long):
        java.util.concurrent.ConcurrentLinkedQueue<AppState.PendingMsg> = pending.pendingQueue(sid)
    private fun syncPendingUi(sid: Long): Unit = pending.syncPendingUi(sid)
    private fun enqueuePending(m: AppState.PendingMsg): Unit = pending.enqueuePending(m)
    private fun confirmInjected(text: String, sid: Long): Unit = pending.confirmInjected(text, sid)
    private fun syncClearPending(): Unit = pending.syncClearPending()
    private val mcp: McpManager get() = git.mcp
    private var mcpStatuses: List<McpStatus>
        get() = git.mcpStatuses
        set(v) { git.mcpStatuses = v }
    private var speakingText: String
        get() = ttsState.speakingText
        set(v) { ttsState.speakingText = v }
    private fun stopSpeaking(): Unit = ttsState.stopSpeaking()

    fun clearAlwaysAllow() {
        prefs.clearAlwaysAllow()
        shell.notice = "已清除所有「总是允许」授权"
    }

    /**
     * 发送一条用户消息。
     *
     * 忙时（机枢正在工作中）有三种意图，行为必须分开（[SendMode]）：
     *  - **插话**（默认）：入队并推引擎插话总线，当前任务下一轮就把这句当正式用户消息读进去，
     *    不打断正在跑的步骤。适合「顺便看下 X」。
     *  - **排队**：只入队，当前回合完全跑完才作为新回合发出去。适合「等这个弄完再做 Y」。
     *  - **中断并发送**：掐断当前回合，这条立刻生效。适合「方向错了」。
     *
     * 旧实现只有「无脑中断」，导致补一句话就把跑了几分钟的构建/下载全废掉；
     * 中间版本只有插话，想「这轮结束后再做」也没法表达——所以补上第三态。
     */
    fun send(
        text: String,
        atts: List<Attachment> = emptyList(),
        mode: dev.jishu.agent.core.SendMode = dev.jishu.agent.core.SendMode.INTERJECT,
    ) {
        // 消息级指定角色：发 "@pp 你好" 或 "pp你好" 且匹配已建角色名(≥2字)时，当前会话切到该角色。
        // 任意会话里发"pp..."都能让 pp 上场，不必非从"开始对话"进专属会话；同时持久化到会话，重启不丢。
        val t = text.trimStart()
        val roleHit = chars.characters.firstOrNull { c ->
            c.name.length >= 2 && (t.startsWith("@${c.name}") || t.startsWith(c.name))
        }
        val switched = roleHit != null && roleHit.id != engine.currentCharacterId
        if (switched) {
            engine.currentCharacterId = roleHit!!.id
            repo.setSessionCharacter(session.sessionId, roleHit.id)
        }
        val images = atts.filter { it.isImage }.map { it.path } + atRefImages(text)
        val files = atts.filter { !it.isImage }
        val prompt = buildPrompt(text, atts) + atRefText(text)
        if (prompt.isBlank() && images.isEmpty()) return
        // 压缩会整段删了重写、撤回会按锚点向后删，两者执行期间发出的消息都会被连带清掉
        if (turn.compacting) { shell.notice = "正在压缩上下文，稍等一下再发"; return }
        if (shell.rollingBack) { shell.notice = "正在撤回上一条，稍等一下再发"; return }
        if (!prefs.isConfigured()) {
            shell.notice = "请先在「设置」里填写 API 地址、密钥和模型"
            return
        }
        // 按本会话实际生效的档案判断图片能力：会话绑了视觉模型、全局是纯文本时，
        // 读 prefs.activeProfile 会谎报「不支持图片」，让用户白白放弃附图
        if (images.isNotEmpty() && !effectiveProfile().vision) {
            shell.notice = "当前模型未标记为「支持图片」，图片可能被忽略；可在设置里为该模型打开图片开关"
        } else {
            shell.notice = ""
        }
        // 闲时三态等价：下面两个 if 都要求 turn.busy，闲时自然落到「直接发送」。
        // （原来这里还有个 immediate 布尔参数与新 mode 并存，两套接口说同一件事，
        //  已删——待发气泡的「立即发送」现在直接传 SendMode.INTERRUPT。）
        val effMode = mode
        if (turn.busy && effMode != dev.jishu.agent.core.SendMode.INTERRUPT) {
            /*
             * 机枢正在工作中，这条走「入队」：不掐断当前回合。
             *
             * 两种入队语义的区别只在「什么时候生效」：
             *  - 插话 → 同时推引擎插话总线，任务下一轮迭代就读到这句话
             *  - 排队 → 不推总线，等当前回合自然跑完，drainPending() 才当新回合发出去
             * 入队这一步不区分：话都先存进队列，绝不丢。
             */
            enqueuePending(
                AppState.PendingMsg(
                    text = text.ifBlank { if (files.isNotEmpty()) "（见附件）" else "（见附图）" },
                    images = images,
                    files = files,
                    mode = effMode,
                )
            )
            shell.notice = when (effMode) {
                dev.jishu.agent.core.SendMode.QUEUE -> "已排队：这一轮跑完就发"
                else -> "已插话：下一步生效"
            }
            return
        }
        if (turn.busy && effMode == dev.jishu.agent.core.SendMode.INTERRUPT) {
            // 用户明确要求立即发送：掐断当前回合，这条马上生效
            interruptForCorrection()
            shell.notice = if (turn.stepPaused) "已从暂停态中断，改发这条新消息" else "已中断当前任务，改发这条新消息"
        }
        // 角色切换提示放最后，避免被上面的 shell.notice 覆盖
        if (switched) {
            shell.notice = if (shell.notice.isBlank()) "已切换到角色：${roleHit!!.name}"
                     else "${shell.notice}；已切换到角色：${roleHit.name}"
        }
        session.messages.add(
            UiMessage(
                Role.USER,
                text.ifBlank { if (files.isNotEmpty()) "（见附件）" else "（见附图）" },
                images = images, files = files,
                // 时间戳当场就带上：不传的话刚发的气泡要等重进会话才有时间
                createdAt = System.currentTimeMillis(),
            )
        )
        // 消息数实时：用户消息一进列表就刷会话缓存（refreshSessions 内部会取消上一个未完成的查询，天然防抖）
        refreshSessions()
        turn.turnLimitHit = false
        turn.lastTruncated = false
        resetStream()
        launchTurn(engine.run(session.sessionId, prompt.ifBlank { "看这张图片，说明你看到了什么。" }, images, files = files))
    }

    // 流式缓冲的三个方法（appendStream / flushStream / resetStream）已迁到 TurnState，
    // 这里保留同名的私有转发，让下面 30 多处调用点不用改写法。
    private fun appendStream(text: String, reasoning: Boolean, t: TurnState = turn): Unit =
        t.appendStream(text, reasoning)
    private fun flushStream(t: TurnState = turn): Unit = t.flushStream()
    private fun resetStream(t: TurnState = turn): Unit = t.resetStream()

    /**
     * 引擎事件统一处理：send 与 regenerate 共用，避免两条路径行为不一致。
     *
     * [turn] 是「这个回合所属会话」的 TurnState（形参名与类的 turn 属性同名，
     * 在函数体内遮蔽它），[sid] 是该回合的会话 id。两件事必须分开看：
     *  - **回内状态（t.*）永远更新**：哪怕用户已经切到别的会话去看，这个回合的
     *    轮次 / 正在跑的工具 / 流式文本也在长。不更新的话切回来就是「长命令丢了、
     *    副标题不显示第几轮和时长」。
     *  - **界面副作用（往 session.messages 加气泡、弹 notice、弹审批）只在
     *    「这个会话正被看着」时做**：否则就是把 A 的内容写进 B 的界面。
     */
    private fun handleEvent(ev: AgentEvent, turn: TurnState, sid: Long) {
        val visible = sid == session.sessionId
        when (ev) {
            is AgentEvent.AssistantDelta -> {
                appendStream(ev.text, false, turn)
                // 胶囊底栏的 token 计数靠这里推进：引擎的 usage 要整轮结束才回来，
                // 中途不给数就等于「实时进展」缺了一块。思考与正文都算产出。
                // 只进待刷账，40ms 刷新节拍里落状态+推胶囊（见 TurnState.addOutput）。
                turn.addOutput(ev.text)
            }
            is AgentEvent.ReasoningDelta -> {
                appendStream(ev.text, true, turn)
                turn.addOutput(ev.text)
            }
            is AgentEvent.AssistantDone -> {
                // 判据必须是「正文或思考任一非空」，不能只看正文。
                // 调工具的中间轮返回的是 reasoning + tool_calls、content 为空串：
                // 只看 content 会把它整条丢掉，紧接着 resetStream() 又把流式区里
                // 刚显示着的思考清掉——于是思考块"消失"，下一轮重新想时又"出现新的"。
                // 库里本来存了这些思考，只是界面一直没显示。
                // 通知摘要 / 最近完成用：正文无论用户是否正看着这个会话都要记下
                if (ev.message.content.isNotBlank()) turn.noteReply(ev.message.content)
                if (visible && (ev.message.content.isNotBlank() || ev.message.reasoning.isNotBlank()))
                    session.messages.add(
                        UiMessage(
                            Role.ASSISTANT, ev.message.content,
                            reasoning = ev.message.reasoning,
                            reasoningMs = ev.message.reasoningMs,
                            // 时间戳与模型名：不传的话刚落库的这条要等重进会话才显示时间
                            // （reload 从库里读才有），当场看就是空白
                            createdAt = System.currentTimeMillis(),
                            model = ev.message.model,
                            dbId = ev.message.id,
                            promptTokens = ev.message.promptTokens,
                            completionTokens = ev.message.completionTokens,
                            cachedTokens = ev.message.cachedTokens,
                            genMs = ev.message.genMs,
                        )
                    )
                // 版本位置不在这里刷：AssistantDone 在一个任务里会发几十次
                // （主循环每一轮迭代发一条），版本条只需在整轮结束时对一次
                // —— 见 launchTurn 的 finally。
                //
                // 流式缓冲清的是**这个回合**那份；后台会话照清，切回来正好从下一条重新攒
                resetStream(turn)
            }
            /*
             * 引擎已经把一条插话注入进任务（发生在某一轮的开头，而不是任务结束时）。
             *
             * 这里把那条半透明的待发气泡转成正式用户消息并从待发队列移除：
             *  - 用户能立刻确认「我刚补的那句已经被看到了」，而不是一直挂在底部不知道生效没
             *  - 同时把它从队列删掉，否则回合结束时 drainPending 会把同一句话再发一遍
             */
            is AgentEvent.UserInjected -> {
                // 引擎已把这条插话写进 sid 的历史：把它从**该会话**的待发队列摘掉。
                // 只有正看着它时才补一条正式用户气泡（否则会写进别人的消息流）。
                confirmInjected(ev.text, sid)
            }
            is AgentEvent.Progress -> {
                turn.progressIteration = ev.iteration
                turn.progressMax = ev.maxIterations
                // 带 step 的 Progress 才写步级进度；循环头那次（stepTotal=0）必须**清空**步级字段。
                //
                // 原先这里是「stepTotal>0 才覆盖」，想着避免清空时闪一下，但那是错的：
                // 循环头 = 新一轮开始，不清就会把上一轮的残留数带进新轮。
                // 实测场景：第 1 轮跑 3 个工具（终值 3/4），第 2 轮模型直接回答、不调工具，
                // 副标题会显示「第 2 轮 · 步骤 3/4」——一个根本不属于这一轮的进度。
                turn.progressStep = ev.step
                turn.progressStepTotal = ev.stepTotal
                turn.progressStepLabel = ev.label
                // 悬浮胶囊同步轮次进度：用户切出去后靠这一条知道「第几轮/共几轮」
                val stepPart = if (ev.stepTotal > 0) " · 步骤 ${ev.step}/${ev.stepTotal}" else ""
                dev.jishu.agent.core.CapsuleBus.update(
                    title = "机枢工作中",
                    detail = (if (ev.maxIterations > 0) "第 ${ev.iteration}/${ev.maxIterations} 轮" else "") + stepPart,
                    progress = if (ev.maxIterations > 0)
                        (ev.iteration.toFloat() / ev.maxIterations).coerceIn(0f, 1f) else -1f,
                )
                // 循环头 = 新一轮开始：起一条「思考中」步骤。
                // 每一轮都会推一次 Progress，所以用 ensureStep——最近一条已经是
                // 同名的进行中就不重复堆行（否则卡片上会排出一整列「思考中」）。
                if (ev.stepTotal == 0) {
                    dev.jishu.agent.core.CapsuleBus.ensureStep(
                        "思考中",
                        if (ev.iteration > 1) "第 ${ev.iteration} 轮" else "",
                    )
                }
            }
            is AgentEvent.ToolStarted -> {
                // 起点只在批次第一个工具时打一次：并行批次里后面几个 ToolStarted 若跟着重置，
                // 耗时会从最后一个开始算，等于把前面几个的执行时间吞掉
                if (turn.runningToolCount == 0) turn.toolStartedAt = System.currentTimeMillis()
                turn.runningToolCount += 1
                turn.runningTool = ev.name
                turn.runningToolArgs = ev.argsPreview
                // 自动返航记账：机枢本来在前台、这个调用又会把别的 App/页面拉到前台 → 记一次「被带离」。
                // 只在机枢本来就在前台时记：用户自己切走了，不该被硬抢回来。
                if (dev.jishu.agent.core.CapsuleBus.isForeground() &&
                    leavesForeground(ev.name, ev.argsPreview)
                ) {
                    if (leftThisTurn[sid] != true) {
                        leftThisTurn[sid] = true
                        dev.jishu.agent.core.EngineLog.log(
                            "return", "left foreground by ${ev.name} ${ev.argsPreview.take(60)}"
                        )
                    }
                }
                dev.jishu.agent.core.CapsuleBus.update(
                    title = "机枢·${toolLabel(ev.name)}",
                    detail = ev.argsPreview.take(40),
                )
                // 步骤流：每个工具起一行。并行批次会连发 N 个 ToolStarted，
                // 各自回报时按名字收尾（见 finishStep 的匹配规则）。
                dev.jishu.agent.core.CapsuleBus.pushStep(
                    toolLabel(ev.name),
                    ev.argsPreview.take(24),
                )
            }
            is AgentEvent.ToolFinished -> {
                // 收到结果即视为整批结束（并行批次是全部跑完才逐个回报的）
                turn.runningToolCount = 0
                turn.runningTool = ""
        turn.runningToolArgs = ""
                // 任务工具一改完就刷新卡片，用户能在执行过程中看到步骤被逐条勾掉
                if (visible && (ev.result.name == "task" || ev.result.name.startsWith("task_"))) reloadTasks()
                val spent = if (turn.toolStartedAt > 0) System.currentTimeMillis() - turn.toolStartedAt else 0L
                // 步骤流收尾：按工具标签匹配（不是按 name——卡片上写的是「跑命令」这类标签）。
                // 明细留空，让 finishStep 用真实耗时填充，比把参数摘要再挂一遍有用。
                dev.jishu.agent.core.CapsuleBus.finishStep(
                    toolLabel(ev.result.name),
                    ok = ev.result.ok,
                )
                // 工具结果气泡只落到「正看着的会话」的消息流；后台会话的结果已在库里，
                // 切回来 reload 会带上（不落库会丢，落库但不进当前界面才不串台）。
                if (visible) {
                    session.messages.add(
                        UiMessage(
                            Role.TOOL, ev.result.output,
                            toolName = ev.result.name, toolOk = ev.result.ok, ms = spent,
                            toolArgs = turn.runningToolArgs,
                        )
                    )
                }
                turn.runningToolArgs = ""
                /*
                 * 这里刻意不做中途返航（只在回合结束兜底）：
                 * 连续操作同一个 App 时中途把界面拉回来，后面的点击就全落在机枢界面上，
                 * 那一轮白跑，而且用户也看不清它到底在别处做了什么。
                 */
            }
            // 审批一律要弹：它卡着引擎的 await()，不弹就是整轮挂死。
            // 弹窗本身是全局的一个（见 ApprovalState），跨会话并行时怎么排队属于后续改造。
            // 人是被工具带离在外时先回来，否则弹窗画在后台没人看得见、整轮就挂在这。
            // 用户自己切走的不抢：审批有超时，超时会自动拒绝并留一条提示。
            is AgentEvent.ApprovalNeeded -> {
                val fg = dev.jishu.agent.core.CapsuleBus.isForeground()
                // 通知优先且不在前台：只发通知，不把 App 硬拉回来（关掉 notifyFirst 恢复旧行为）
                if (!(prefs.notifyFirst && !fg) && leftThisTurn[sid] == true) {
                    returnToChat("approval needed")
                }
                showApproval(ev.request)
            }
            is AgentEvent.Notice -> {
                // 提示条是给人看的：只对「正看着的会话」弹。
                if (visible) shell.notice = ev.text
                // 轮次上限的「继续」入口要一直留着，不能跟着提示条一起消失
                if (ev.text.contains("已达最大轮次")) turn.turnLimitHit = true
                // 被长度上限截断同样给「继续」入口：提示条几秒就退了，入口不能跟着一起消失
                if (ev.text.contains("点「继续」")) turn.lastTruncated = true
            }
            is AgentEvent.StreamBroken -> {
                // 连接断开：对话区自动出带颜色「继续」小字（走 continueWriting → engine.resume，
                // 真接上干活，不往输入框塞字、不新增用户气泡）。shell.notice 无人渲染，故用 Toast。
                turn.streamBroken = true
                if (visible) toast("连接中断，已保留写出的内容；点对话里的「继续」接着写")
                dev.jishu.agent.core.EngineLog.log("turn", "stream broken: ${ev.reason}")
            }
            is AgentEvent.StepPaused -> {
                turn.runningTool = ""
                turn.runningToolArgs = ""
                turn.runningToolCount = 0
                turn.stepPaused = true
                if (visible) shell.notice = "单步模式：已暂停，点右上角「继续」进入下一轮"
            }
            is AgentEvent.Error -> {
                turn.lastFailed = true
                // 出错前已经收到的内容不能凭空消失：引擎已落盘，界面也要显示出来。
                // 判据带上思考：推理模型常常想完就断线，只有思考没有正文，
                // 只看 streamingText 会把那段思考一并丢掉。
                flushStream(turn)
                if (visible) {
                    if (turn.streamingText.isNotBlank() || turn.streamingReasoning.isNotBlank()) {
                        session.messages.add(UiMessage(Role.ASSISTANT, turn.streamingText, reasoning = turn.streamingReasoning))
                    }
                }
                resetStream(turn)
                if (visible) {
                    session.messages.add(UiMessage(Role.ASSISTANT, "⚠️ 出错了：${ev.message}"))
                    shell.notice = ""
                }
            }
            is AgentEvent.LoopEnd -> {}
        }
    }

    /**
     * 把附件折进用户提示词：
     * - 图片走多模态通道（不进文本），只在正文里留一句占位说明
     * - 文本类文件内联全文（超长自动截断并给出路径）
     * - 二进制只给路径，让模型自己用 read / sh 取
     */
    /** @路径引用：解析用户消息里的 @路径，返回要进多模态的图片路径。 */
    private fun atRefImages(text: String): List<String> {
        val out = mutableListOf<String>()
        Regex("@([^\\s@]+)").findAll(text).forEach { m ->
            val f = resolveAtPath(m.groupValues[1]) ?: return@forEach
            if (f.isFile && f.isImageFile()) out.add(f.absolutePath)
        }
        return out
    }

    /** @路径引用：文本读内容、二进制给路径说明，追加进 prompt。 */
    private fun atRefText(text: String): String {
        val matches = Regex("@([^\\s@]+)").findAll(text).toList()
        if (matches.isEmpty()) return ""
        val sb = StringBuilder("\n\n--- @ 引用文件 ---")
        matches.forEach { m ->
            val raw = m.groupValues[1]
            val f = resolveAtPath(raw)
            if (f == null) {
                sb.append("\n@").append(raw).append(" → 路径不存在")
                return@forEach
            }
            if (f.isDirectory) {
                sb.append("\n@").append(raw).append(" → 目录，含 ").append(f.list()?.size ?: 0).append(" 项")
                return@forEach
            }
            if (f.isImageFile()) {
                sb.append("\n@").append(raw).append(" → 图片已作为图像输入")
                return@forEach
            }
            if (Attachments.isTextName(f.name)) {
                val t = runCatching { f.readText() }.getOrNull()
                if (t == null) {
                    sb.append("\n@").append(raw).append(" → 读取失败")
                    return@forEach
                }
                if (t.length > 96_000) {
                    sb.append("\n@").append(raw).append(" → 文本过大（").append(t.length)
                        .append(" 字符），以下为前 96K，完整文件：").append(f.absolutePath).append("\n")
                        .append(t.take(96_000))
                } else {
                    sb.append("\n@").append(raw).append(" →\n").append(t)
                }
                return@forEach
            }
            sb.append("\n@").append(raw).append(" → 二进制文件 ").append(f.length())
                .append(" 字节，路径 ").append(f.absolutePath).append("（需要时用 read 或 sh 查看）")
        }
        return sb.toString()
    }

    /** 解析 @ 后的路径：绝对路径直接用；相对路径基于项目目录。 */
    private fun resolveAtPath(raw: String): File? {
        val f = if (raw.startsWith("/")) File(raw) else File(prefs.projectDir, raw)
        return f.takeIf { it.exists() }
    }

    private fun File.isImageFile(): Boolean =
        extension.lowercase() in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "gif")

    private fun buildPrompt(text: String, atts: List<Attachment>): String {
        val sb = StringBuilder(text.trim())
        atts.forEach { a ->
            if (a.isImage) return@forEach
            sb.append("\n\n【附件：").append(a.name).append(" · ").append(a.sizeText()).append("】")
            val inline = Attachments.inlineText(a)
            if (inline != null) {
                sb.append("\n```\n").append(inline).append("\n```")
            } else {
                sb.append("\n（二进制或超长文件，已存至 ").append(a.path)
                    .append("；需要时用 read 或 sh 查看）")
            }
        }
        return sb.toString()
    }

    /** 刷新所有 MCP 服务器连通性与工具列表（工具会直接进 registry，模型下一轮就能看到）。 */
    fun refreshMcp() {
        // 先把卡片切成「连接中」，避免用户点完保存看到一片空白以为没生效
        mcpStatuses = prefs.mcpServers.map {
            McpStatus(
                it.id, it.name, false, 0,
                when {
                    !it.enabled -> "已停用"
                    it.url.isBlank() -> "未填地址"
                    else -> "连接中…"
                }
            )
        }
        scope.launch {
            mcpStatuses = try {
                mcp.refreshAll(registry)
            } catch (t: Throwable) {
                android.util.Log.e("JiShuMcp", "MCP 刷新失败", t)
                prefs.mcpServers.map {
                    McpStatus(it.id, it.name, false, 0, "刷新失败：${t.message ?: t.javaClass.simpleName}")
                }
            }
        }
    }

    fun stop() {
        // 是否真的掐掉了一个在跑的回合：没在跑时（例如刚结束、按钮还没消失）
        // 不该往消息流里插「已手动停止」，否则会出现一条莫名的灰字。
        val wasRunning = turn.busy || job?.isActive == true
        engine.continueStep(false)   // 若正卡在单步暂停，先放行再取消，否则协程要等 10 分钟
        val cur = session.sessionId
        val stopAt = System.currentTimeMillis()
        val stopStartedAt = turn.turnStartedAt
        job?.cancel()
        clearReturnState(cur)
        AskBus.abort()          // 正在等用户回答的 ask_user 也要放行，否则协程挂到超时
        // 先摘登记再收尾，收尾必须在这里同步做完：摘掉之后 launchTurn 的 finally
        // 身份检查（runningJobs[sid] === self）必然失败，它那份收尾（finishRound /
        // RunnerService.stop / CapsuleBus.end）不会再跑。旧写法只摘登记不收尾，
        // 胶囊继续计时、前台服务通知与 wakelock 一直挂到下一个回合，
        // clockJob 还以 1Hz 空转。也不改成「保留登记等 finally 收尾」：
        // finally 会再记一条 ok 的完成记录、可能发完成通知甚至自动朗读，
        // 与这里「已手动停止」的语义冲突。同步收尾还有个好处：旧协程若卡在
        // 不响应取消的工具里，胶囊与服务也不用等它。
        runningJobs.remove(cur)
        // finishRound 是回合的统一收尾：busy/工具/进度复位 + stopClock 停 1Hz 时钟。
        // 它不清 runningToolArgs 与 turnLimitHit，这两个仍手动清。
        turn.finishRound()
        turn.runningToolArgs = ""
        turn.turnLimitHit = false
        // 全局资源只在「确实停掉了一个回合、且全机再没有回合在跑」时收：
        // wasRunning 为假时胶囊/服务可能属于别的活（如生图），不能顺手关掉；
        // 还有别的会话在跑时同理，留给那个回合的 finally 收。
        if (wasRunning && runningJobs.isEmpty()) {
            RunnerService.stop(ctx)
            dev.jishu.agent.core.CapsuleBus.end()
        }
        clearApproval()
        // 用户明确喊停了，排队中的消息一并作废——否则续跑逻辑会把它们重新拉起来，
        // 出现「我明明按了停止，它却还在跑」的灵异现象。
        syncClearPending()
        // 在消息流里留一条痕迹：以前只有一条 shell.notice 飘两秒就没，用户过一会儿
        // 回看这一段对话，看不出「它为什么停在这里」，观感像自己卡住了。
        // 这条只在内存里，不落库（不需要污染上下文，也不占历史条数）。
        if (wasRunning) {
            flushStream()
            // 已经吐出来的半截正文先落成一条助手消息，再标记停止——
            // 否则用户只看到「已手动停止」，刚才那几段文字凭空消失。
            // 只有思考没有正文时同样保留（同 AssistantDone 的理由）。
            if (turn.streamingText.isNotBlank() || turn.streamingReasoning.isNotBlank()) {
                session.messages.add(UiMessage(Role.ASSISTANT, turn.streamingText, reasoning = turn.streamingReasoning))
            }
            resetStream()
            session.messages.add(UiMessage(Role.ASSISTANT, "已手动停止这一轮", note = "已手动停止"))
            // 手动停止也记入中枢「最近完成」（弱色标记「已停止」），但不发完成通知
            if (!isEphemeralId(cur)) runCatching {
                recordFinish(
                    dev.jishu.agent.core.FinishSnap(
                        sid = cur,
                        title = titleOf(cur),
                        ok = false,
                        stopped = true,
                        at = stopAt,
                        summary = "已手动停止",
                        pinned = isPinnedSession(cur),
                        durationMs = if (stopStartedAt > 0L) (stopAt - stopStartedAt).coerceAtLeast(0L) else 0L,
                    )
                )
            }
        }
        shell.notice = "已停止"
    }

    /**
     * 停止全部会话的回合（退出 App 前用）。
     *
     * stop() 只停当前正在看的会话；后台会话还在跑时直接 finish，
     * 它们会被 onDestroy 的 scope.cancel 掐掉且没有任何收尾记录。
     * 这里逐个取消登记在册的回合协程并复位各自的 TurnState，
     * 再收全局资源（前台服务/胶囊/审批/提问）。
     */
    fun stopAll() {
        // 当前会话先走 stop()：半截正文落盘 + 「已手动停止」记录与单停一致
        if (turn.busy || job?.isActive == true) stop()
        engine.continueStep(false)
        AskBus.abort()
        val jobs = runningJobs.entries.toList()
        runningJobs.clear()
        jobs.forEach { (sid, j) ->
            j.cancel()
            clearReturnState(sid)
            turnFor(sid).let { t ->
                t.finishRound()
                t.runningToolArgs = ""
                t.turnLimitHit = false
            }
        }
        // 无条件收全局资源：jobs 为空但 turn.busy 的边角（弹窗正是靠它弹的）
        // 也不能把前台服务/胶囊残留到桌面上
        RunnerService.stop(ctx)
        dev.jishu.agent.core.CapsuleBus.end()
        // 全部会话的审批（含通知）与待发队列一起清，不只当前会话
        approvalState.pending().forEach { s ->
            dev.jishu.agent.core.AgentNotifier.cancelApproval(ctx, s.token)
        }
        approvalState.clear()
        pending.clearAllPending()
    }

    /**
     * 纠错中断：安全掐断当前回合，让随后的新消息能立刻发出去。
     *
     * 和 stop() 的区别：不把 job 置 null、不在这里复位状态。那些交给 launchTurn 里
     * 「job === self」的身份检查——旧协程被取消后发现 job 已指向新回合，就安静退出，
     * 不会把新回合刚启动的前台服务停掉，也不会把 busy 提前复位。
     *
     * 必须先放行两个可能卡住的等待点，否则 cancel 要等超时才生效：
     *  continueStep(false) —— 单步模式的 gate.await()
     *  AskBus.abort()      —— ask_user 的 await()
     */
    private fun interruptForCorrection() {
        engine.continueStep(false)
        AskBus.abort()
        job?.cancel()
    }

    /**
     * 统一的「启动一个回合」入口。
     *
     * 把原先散在 send / continueWriting / regenerate 三处重复的
     * busy=true + RunnerService.start + launch + finally 复位 收拢到一处。
     *
     * finally 里按「job === self」身份检查复位状态，避免被取消的旧协程误停新回合的服务。
     */
    private fun launchTurn(flow: kotlinx.coroutines.flow.Flow<AgentEvent>) {
        // 记住这一回合属于哪个会话：切会话后 handleEvent 不该再往当前界面写别人的内容
        val sid = session.sessionId
        // 临时会话标记在回合开始时抓一次：离开即删后 DB 行已不存在，收尾逻辑仍要知道它是临时会话
        val ephemeralTurn = isEphemeralId(sid)
        // 状态写在「这个会话自己的」TurnState 上，不是全局那一份。
        // 这样用户切去别的会话再切回来，busy / 轮次 / 起始时间 / 正在跑的工具都还在。
        val t = turnFor(sid)
        clearReturnState(sid)
        t.busy = true
        // 计时从「用户发出去」这一刻起：等待条上的「已用时」就是这个值
        t.turnStartedAt = System.currentTimeMillis()
        t.startClock()
        // 长任务保活：任务期间前台服务 + wakelock，切后台/锁屏不被打断
        RunnerService.start(ctx)
        // 悬浮胶囊：应用不在前台时把「机枢在干什么」显示在状态栏下方。
        // 起点就给一条「思考中」步骤：卡片一展开就该看得见「它在想」，
        // 而不是等到第一个工具才出现第一行（那段时间往往是最长的等待）。
        dev.jishu.agent.core.CapsuleBus.begin(
            "机枢工作中", "正在思考…",
            steps = listOf(
                dev.jishu.agent.core.CapsuleBus.Step(
                    name = "思考中",
                    state = dev.jishu.agent.core.CapsuleBus.Step.RUNNING,
                    startedAt = System.currentTimeMillis(),
                )
            ),
        )
        val newJob = scope.launch {
            // 抓住自己这个 Job：finally 里靠它判断「我是否还是当前会话的当前回合」。
            // 纠错场景下 send() 会 cancel 旧 job 再起新 job，旧协程的 finally 若照单全收，
            // 会把新回合刚 start 的前台服务停掉，还会把 busy 复位导致状态错乱。
            val self = coroutineContext[Job]
            try {
                dev.jishu.agent.core.EngineLog.log("turn", "collect start sid=$sid")
                /*
                 * 所有事件都交给 handleEvent，由它自己按「这个会话是否正被看着」分流：
                 *  - 回合内状态（轮次 / 工具 / 流式文本 / 截断标记）**总是**写进 t；
                 *  - 界面副作用（往消息流加气泡、notice、toast）只在 visible 时做。
                 *
                 * 旧写法是「不 visible 就整条丢掉」，于是后台会话的轮次与实际进度
                 * 全不更新，用户切回来看到的还是 0 —— 就是那个「切回去第几轮和时长都不显示」。
                 */
                flow.collect { ev -> handleEvent(ev, t, sid) }
            } catch (e: CancellationException) {
                // 协程被取消（用户点「停止」/ 切会话 / 纠错重发）是正常交棒，不当成错误，
                // 必须原样抛出让 finally 跑完，否则取消语义就断了。
                dev.jishu.agent.core.EngineLog.log("turn", "cancelled self==job=${self == job}")
                throw e
            } catch (e: Exception) {
                // 兜底：主循环里 registry.execute、client.stream 都已各自转成 Failure/ToolResult，
                // 但 repo 写库、compressAt 压缩、previewOf/writeDiffFor 读文件等仍可能抛。
                // 旧代码只有 finally 没有 catch，这类异常会静默冲出协程——用户看到的就是
                // 「跑了几步突然自己停了，还没有任何提示」。这里接住并落成一条错误消息，
                // 让「断开」变得可解释，已产出的内容也不会凭空消失。
                dev.jishu.agent.core.EngineLog.log("turn", "caught ${e.javaClass.simpleName}: ${e.message}")
                Log.e("AppState", "回合协程未捕获异常", e)
                t.lastFailed = true
                flushStream(t)
                if (sid == session.sessionId) {
                    if (t.streamingText.isNotBlank() || t.streamingReasoning.isNotBlank()) {
                        session.messages.add(UiMessage(Role.ASSISTANT, t.streamingText, reasoning = t.streamingReasoning))
                    }
                }
                resetStream(t)
                if (sid == session.sessionId) {
                    session.messages.add(
                        UiMessage(
                            Role.ASSISTANT,
                            "⚠️ 机枢意外停止：${e.javaClass.simpleName}" +
                                (e.message?.let { "：$it" } ?: "")
                        )
                    )
                    shell.notice = "机枢意外停止，已产出的内容已保留"
                }
            } finally {
                dev.jishu.agent.core.EngineLog.log("turn", "finally isCurrent=${runningJobs[sid] === self}")
                /*
                 * 身份检查按会话粒度：同一会话里被新回合顶替的旧协程，不该复位状态、
                 * 不该停前台服务；而「别的会话」的回合更不该碰当前会话的界面状态。
                 *
                 * 收尾分三档，别混在一起：
                 *  1) 本会话自己的回合内状态 —— 永远清（t.finishRound()），
                 *     不管用户现在看着哪个会话；不清的话 A 跑完后切回 A，
                 *     副标题还挂着「第 N 轮 · 正在跑 sh」。
                 *  2) 全局资源（前台服务、悬浮胶囊）—— 只有「全机已经没有任何回合在跑」
                 *     才收。旧写法是「当前会话结束就收」，两个会话同时跑时
                 *     A 先结束会把 B 还在用的胶囊和服务一起关掉。
                 *  3) 界面副作用（notice / 刷新用量）—— 只对当前会话做。
                 */
                if (runningJobs[sid] === self) {
                    // 收尾前抓一份快照：finishRound() 会清掉回合内的瞬时字段
                    val endedAt = System.currentTimeMillis()
                    val started = t.turnStartedAt
                    val dur = if (started > 0L) (endedAt - started).coerceAtLeast(0L) else 0L
                    val ok = !t.lastFailed
                    val replyFull = t.lastReply
                    val summary = dev.jishu.agent.core.NotifyPolicy.oneLine(replyFull, 80)
                    runningJobs.remove(sid)
                    t.finishRound()
                    // 临时会话不进中枢「最近完成」，也不发回合完成通知（点通知也找不到会话）
                    if (!ephemeralTurn) runCatching {
                        // 最近完成（内存环形记录，上限 20）
                        recordFinish(
                            dev.jishu.agent.core.FinishSnap(
                                sid = sid,
                                title = titleOf(sid),
                                ok = ok,
                                at = endedAt,
                                summary = summary.ifBlank { if (ok) "已完成" else "出错了" },
                                pinned = isPinnedSession(sid),
                                durationMs = dur,
                            )
                        )
                        // 后台回合结束通知：≥10s 才推（出错不受时长限制）；前台不推
                        if (dev.jishu.agent.core.NotifyPolicy.shouldNotifyTurnDone(
                                dev.jishu.agent.core.CapsuleBus.isForeground(),
                                prefs.notifyDone,
                                dur,
                                failed = !ok,
                            )
                        ) {
                            dev.jishu.agent.core.AgentNotifier.notifyTurnDone(
                                ctx = ctx,
                                sid = sid,
                                sessionTitle = titleOf(sid),
                                ok = ok,
                                summary = summary,
                                startedAt = started,
                            )
                        }
                    }
                    // 自动朗读：整轮正常结束且仍停留在这个会话时，把最终回复交给 TTS
                    if (!ephemeralTurn && ok && sid == session.sessionId && prefs.voiceAutoSpeak && replyFull.isNotBlank()) {
                        stopSpeaking()
                        val plain = replyFull.trim()
                        val startedSpeak = ttsState.speak(plain) {
                            if (speakingText == plain) speakingText = ""
                        }
                        if (startedSpeak) speakingText = plain
                    }
                    // 自动返航兜底：整轮结束时人还留在工具带去的那个 App 里，回对话页。
                    // 只对「正看着的会话」做：后台会话的回合结束不该把用户从当前页面抢走。
                    if (sid == session.sessionId && leftThisTurn[sid] == true) {
                        returnToChat("turn end")
                    }
                    clearReturnState(sid)
                    if (runningJobs.isEmpty()) {
                        RunnerService.stop(ctx)
                        dev.jishu.agent.core.CapsuleBus.end()
                    }
                    // 一轮对话结束余额会变，顺手刷新（refreshBalance 内部有 30 秒节流）
                    runCatching { balanceState.refreshBalance() }
                    // 本会话用量：引擎在流式过程中已经累加进库，这里重读一次让副标题跟上。
                    // 不放在 finally 之外，是因为中断/报错结束时也必须更新——那同样花了 token。
                    runCatching {
                        if (sid == session.sessionId) refreshSessionUsage()
                    }
                    /*
                     * 自动起名：只在标题还是默认「新会话」时才写，写完立刻刷列表。
                     *
                     * 为什么放在回合结束而不是发送时：发送那一刻助手还什么都没答，
                     * 光凭用户一句话起名常常起偏（「帮我看下这个」这种开头毫无信息量）；
                     * 等这一轮跑完，用户问了什么、助手做了什么都在库里，模型才归纳得出主题。
                     *
                     * 为什么交给模型而不是截取第一句话：截取只是把提问原样搬过去，
                     * 「在吗」「这是什么错」「帮我看下这个」这类开头会得到毫无信息量的标题。
                     * 模型读完整轮之后才可能给出「修复构建脚本路径」这种真正的主题。
                     *
                     * 成本控制：素材封顶 2400 字、输出上限 12 字，且只在标题仍是默认值时发请求；
                     * 模型失败/断网时自动退回字符串规则，绝不让会话停在「新会话」。
                     */
                    if (!ephemeralTurn) runCatching { autoTitleFromFirstUser(sid) }
                    // 记忆宫殿·自动沉淀：与起名同一时机（库里已有完整一轮）。
                    // 临时会话跳过：离开即删后 ephemeralIds 已清掉，单靠内部判断会漏。
                    if (!ephemeralTurn) runCatching { autoExtractMemory(sid) }
                    // 消息数实时：助手回复落库后再刷一次，会话列表的条数才是最终值
                    refreshSessions()
                    // 多版位置：整轮结束才对一次（重答会产生新答案，版本条要变成「2 / 2」）。
                    // 放在这里而不是 AssistantDone：那个事件在主循环里每轮迭代都发一次，
                    // 一个几十轮的任务会白跑几十遍查询。
                    if (sid == session.sessionId) refreshVariantPos()
                    /*
                     * 回合正常结束后接力处理**本会话**的插话队列。
                     *
                     * 队列现在按会话分开（见 pendingBySession），所以这里只抽 sid 自己那条；
                     * drainPending(sid) 内部还会再校验一次「sid 是否仍是当前会话」——
                     * 用户可能已经切走了，那时不能把 A 的插话发进 B。
                     *
                     * 只在「这个 job 仍是当前回合」时才续跑——被新回合顶替的旧协程
                     * 不该抢着把队列再抽干一次，否则会出现同一条消息跑两遍。
                     *
                     * 放 finally 的最后、且用独立的 launch 起：drainPending 内部会调 launchTurn
                     * 新建一个 job，直接在 finally 里同步调用会把 runningJobs 的登记顺序搅乱。
                     */
                    if (pendingQueue(sid).isNotEmpty()) {
                        scope.launch { drainPending(sid) }
                    }
                }
            }
        }
        runningJobs[sid] = newJob
    }

    /**
     * 取一条排队消息接着跑。
     *
     * 防御点：
     *  1) 队列空直接返回，不影响正常路径；
     *  2) 用 runCatching 包住，续跑本身出错不能把 finally 之后的调用栈炸掉；
     *  3) 消息补成用户气泡，让用户看到「我刚发的话确实被处理了」，而不是凭空消失。
     */
    fun drainPending(sid: Long) {
        /*
         * 不在「这个会话正被看着」的时候直接不动它。
         *
         * 用户可能已经切走了——这时把 A 的插话发出去，等于把 A 的内容塞进 B 的界面
         * （就是用户报的那个串台）。插话待在该会话自己的队列里，等切回来再发：
         * switchSession 的 reload 回调里有这个触发点。
         *
         * 早先这里写的是「先 poll 再放回队首」，那要重建整条链、还得多推一次总线，
         * 只为了绕开「先判断还是后判断」——把判断提到前面就没有这些事了。
         */
        if (sid != session.sessionId) return
        val next = pendingQueue(sid).poll() ?: return
        syncPendingUi(sid)
        // 双轨防重：这条已经从待发队列取出、要作为新回合发送了，
        // 必须同时把它从引擎的插话总线里摘掉。否则下一次轮次边界引擎又 poll 到它，
        // 同一句话会被发送两遍（一次当新回合、一次当插话注入）。
        dev.jishu.agent.core.PendingInjectBus.removeFirst(sid, next.text)
        runCatching {
            session.messages.add(
                UiMessage(
                    Role.USER,
                    next.text.ifBlank { "（见附图）" },
                    images = next.images,
                    files = next.files,
                )
            )
            resetStream()
            shell.notice = ""
            launchTurn(engine.run(session.sessionId, next.text, next.images, files = next.files))
        }.onFailure {
            // 续跑失败要把状态露出来，不能让用户以为消息还在跑
            shell.notice = "排队的消息启动失败：${it.message ?: it.javaClass.simpleName}"
        }
    }

    /**
     * 接着写：不新增用户消息，直接让模型沿着已有上下文再写一轮。
     *
     * 和「重答」的区别是保留已产出的内容；和「发一条『继续』」的区别是不往历史里多塞
     * 一条用户气泡——那样会把原始提问挤远，也污染检索与压缩的锚点。
     */
    fun continueWriting() {
        if (turn.busy) { shell.notice = "正在运行，先停止再继续"; return }
        if (!prefs.isConfigured()) { shell.notice = "请先在「设置」里填写模型"; return }
        if (session.messages.isEmpty()) { shell.notice = "还没有可续写的内容"; return }
        turn.turnLimitHit = false
        turn.lastTruncated = false
        turn.streamBroken = false
        resetStream()
        launchTurn(engine.resume(session.sessionId))
    }

    /**
     * 重答：把最后一次提问之后的回复全部回滚，用同一条提问重跑一轮。
     * 不改用户原话，也不会插入第二条用户气泡。
     */
    fun regenerate() {
        if (turn.busy) { shell.notice = "正在运行，先停止再重答"; return }
        if (!prefs.isConfigured()) { shell.notice = "请先在「设置」里填写模型"; return }
        // 引擎注入的「看图」消息（截图 / 生图产物）也是 USER 角色，
        // 直接取最后一条会把那句说明当成提问重答。必须用合并后的判定，
        // 只看 isScreenSnapshot 会漏掉生图产物那条。
        val idx = session.messages.indexOfLast {
            it.role == Role.USER && !dev.jishu.agent.core.isInjectedImageNote(it.text)
        }
        if (idx < 0) { shell.notice = "还没有可重答的提问"; return }
        val text = session.messages[idx].text
        val imgs = session.messages[idx].images
        val sid = session.sessionId
        // 提问消息的 DB 主键：备选版按它归档。
        // 不用「第几条提问」序号——删中间一条或裁剪老消息后序号会整体顶偏，版本会挂到别的轮次。
        // 界面里刚发出去那条气泡 dbId=0（只有 reload 从库里读才带主键），
        // 所以取不到时按序号回查一次。
        val dbId = session.messages[idx].dbId
        val ordinal = dev.jishu.agent.core.userOrdinalBefore(session.messages.map { it.role }, idx)
        // 旧答案先存成备选版：重答之后「上一版」还能回头看（借鉴 dsh-Go 的多版回答）。
        //
        // 本轮范围的终止条件必须是「遇到真正的用户提问」——截图/生图注入的消息也是
        // USER 角色，用 takeWhile { role != USER } 会在那一句上提前截断，
        // 一轮里带过截图或生图产物的回答，旧版就直接丢了（版本条也不出现）。
        val tail = session.messages.drop(idx + 1)
        val turnEnd = tail.indexOfFirst {
            it.role == Role.USER && !dev.jishu.agent.core.isInjectedImageNote(it.text)
        }.let { if (it < 0) tail.size else it }
        val oldAns = tail.subList(0, turnEnd)
            .lastOrNull { it.role == Role.ASSISTANT && it.text.isNotBlank() }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val userMsgId = if (dbId > 0) dbId else repo.userMessageIdAt(sid, ordinal)
                    // 找不到提问行就取消重答：下面要用 appendUser=false 续跑，
                    // 库里没有这句提问的话模型看到的上下文是断的，答出来的东西会挂错轮次。
                    // 旧实现这里走 deleteFromLastUserInput（连提问一起删）却仍然 appendUser=false，
                    // 等于把提问删了又不补回去 —— 语义是反的。
                    if (userMsgId <= 0) return@runCatching false
                    if (oldAns != null) {
                        repo.addAnswerVariant(
                            sid, userMsgId, oldAns.text, oldAns.reasoning, oldAns.model, oldAns.createdAt
                        )
                    }
                    // 只删答案、保留提问：模型上下文正好停在这句提问上，
                    // 所以下面重跑要 appendUser=false（提问已在库里，再 append 会重复一条）
                    repo.deleteAfterUserMsg(sid, userMsgId)
                    true
                }.getOrDefault(false)
            }
            if (!ok) { shell.notice = "找不到这条提问，重答已取消"; return@launch }
            reload(afterLoad = {
                resetStream()
                launchTurn(
                    engine.run(
                        sid, text.ifBlank { "继续" }, imgs, appendUser = false
                    )
                )
            })
        }
    }

    /**
     * 切换某条提问的回答版本（上一版 / 下一版）。
     *
     * @param userOrdinal 第几条用户提问（0 起）
     * @param delta -1 上一版 / +1 下一版
     */
    fun switchAnswerVariant(userOrdinal: Int, delta: Int) {
        if (turn.busy) { shell.notice = "运行中不能切版本，先停止"; return }
        val sid = session.sessionId
        if (sid <= 0 || userOrdinal < 0 || delta == 0) return
        // 定位这一轮：提问消息的 DB 主键（备选表按它存）+ 该轮结论消息的下标
        val msgs = session.messages
        var ord = -1
        var ansIdx = -1
        var userMsgId = 0L
        for ((i, m) in msgs.withIndex()) {
            if (m.role == Role.USER && !dev.jishu.agent.core.isInjectedImageNote(m.text)) {
                ord++
                if (ord == userOrdinal) userMsgId = m.dbId
            }
            if (ord == userOrdinal && m.role == Role.ASSISTANT && m.text.isNotBlank()) ansIdx = i
        }
        val ans = msgs.getOrNull(ansIdx) ?: run { shell.notice = "找不到这一轮的答案"; return }
        if (userMsgId <= 0L) { shell.notice = "这一轮还没落库，稍后再试"; return }
        scope.launch {
            val target = withContext(Dispatchers.IO) {
                runCatching {
                    repo.switchVariant(
                        sid, userMsgId, ans.dbId,
                        ans.text, ans.reasoning, ans.model, ans.createdAt, delta,
                    )
                }.getOrNull()
            }
            if (target == null) { shell.notice = "已经到头了"; return@launch }
            // 只替换这一条，不整段 reload（省一次全量读库）
            val i = session.messages.indexOfFirst { it.key == ans.key }
            if (i >= 0) {
                session.messages[i] = ans.copy(
                    text = target.content, reasoning = target.reasoning,
                    model = target.model, createdAt = target.createdAt,
                )
            }
            refreshVariantPos()
            shell.notice = "已切换回答版本"
        }
    }

    /**
     * 重算当前会话的多版位置（切版本 / 删消息后调用）。
     *
     * 先在库里查一遍有没有备选版：没有就一条轻查询直接返回，不读整段历史。
     * 有的话才 loadMessages（约几十 KB）来折算序号——这种情况本身很罕见。
     */
    private fun refreshVariantPos() {
        val sid = session.sessionId
        if (sid <= 0) { session.updateVariantPos(emptyMap()); return }
        scope.launch {
            val map = withContext(Dispatchers.IO) {
                runCatching {
                    val varTimes = repo.variantTimes(sid)
                    if (varTimes.isEmpty()) return@runCatching emptyMap<Int, Pair<Int, Int>>()
                    val raw = repo.loadMessages(sid)
                    dev.jishu.agent.core.AnswerVariants.positionsByOrdinal(raw, varTimes)
                }.getOrDefault(emptyMap())
            }
            if (sid == session.sessionId) session.updateVariantPos(map)
        }
    }

    /**
     * 轻量提示：后台操作的结果要让用户看见。
     *
     * 以前压缩结果写进 shell.notice，但全项目没有任何地方渲染 notice（只赋值不展示），
     * 用户点了压缩完全看不到反馈，误以为没压。这里直接用 Toast 弹出来。
     * 调用点都在主线程（Compose 点击回调 / scope=Dispatchers.Main 的协程 IO 之后自动回主线程），
     * 无需再切线程。
     */
    fun toast(msg: String) {
        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
    }

    /** 一键压缩当前会话上下文：把早期消息折成摘要，立刻省下 token */
    fun compressNow() {
        if (turn.busy) { toast("运行中不能压缩上下文，先停止或等这一轮结束"); return }
        if (turn.compacting) return
        turn.compacting = true
        toast("正在压缩上下文…")
        val target = session.sessionId
        scope.launch {
            // 读全量消息 + 拼摘要 + 删旧写新，几百条时在主线做会明显卡顿，统一挪到 IO
            val res = withContext(Dispatchers.IO) { runCatching { engine.compactNow(target) } }
            turn.compacting = false
            val removed = res.getOrNull()
            if (removed == null) {
                toast("压缩失败，原消息已保留")
                return@launch
            }
            if (removed == COMPACT_TOO_FEW) {
                toast("消息还不多，暂时不用压缩")
                return@launch
            }
            if (removed == COMPACT_NO_SAFE_CUT) {
                // 「消息不多」是另一回事：这里是真的压不动，不能说成没什么可压
                toast("这段历史找不到可安全切分的位置（需要一轮问答整体落在早期区间），本次未改动")
                return@launch
            }
            // 压缩期间用户可能已经切走会话，只有还在同一条会话上才刷新界面
            if (target == session.sessionId) reload()
            // 措辞刻意强调「原文还在」：压缩现在只影响模型看到多少，库里一条没删。
            // 旧版本这里写的是「原文折成摘要」，读起来像原文已经没了。
            toast(if (removed > 0) "已压缩：模型侧减少 $removed 条，原文仍完整保留，可在上方摘要卡查看"
            else "这次没有需要压缩的内容")
        }
    }

    /** 单步模式：继续下一轮 */
    fun continueStep() {
        turn.stepPaused = false
        engine.continueStep(true)
    }

    /** 子引擎（团队/委派）审批转发入口：进同一主队列，裁决回填发起引擎。 */
    fun showExternalApproval(
        req: ApprovalRequest,
        resolver: (Long, ApprovalDecision) -> Unit,
    ) = showApproval(req, resolver)

    /** 子任务结束/取消：清掉它在主队列里的待审批，别堵住队首。 */
    fun clearApprovalForSession(sid: Long) {
        approvalState.pending().forEach { snap ->
            if (snap.sessionId == sid) {
                dev.jishu.agent.core.AgentNotifier.cancelApproval(ctx, snap.token)
            }
        }
        approvalState.clearForSession(sid)
    }

    /** 收到审批请求：入队显示弹窗；超时口径见 ApprovalTiming（队首+后台才计时）。 */
    private fun showApproval(
        req: ApprovalRequest,
        resolver: ((Long, ApprovalDecision) -> Unit)? = null,
    ) {
        // 队首转后台/晋升队首时补发通知（排队不通知，秒数与实际剩余一致）
        approvalState.onHeadNeedsNotify = { headReq, remain -> maybeNotifyApproval(headReq, remain) }
        approvalState.show(req, APPROVAL_TIMEOUT_SEC, resolver) { expired ->
            // TIMEOUT 与 DENY 区分：超时是没处理，不是用户明确拒绝。
            // 子引擎审批经 resolver 回填发起引擎，主引擎走 engine。
            val res = approvalState.consumeResolver(expired.token)
            if (res != null) res(expired.token, ApprovalDecision.TIMEOUT)
            else engine.resolveApproval(expired.token, ApprovalDecision.TIMEOUT)
            shell.notice = "审批超时未处理，已跳过「" + expired.toolName + "」（不是你拒绝的）"
            dev.jishu.agent.core.AgentNotifier.cancelApproval(ctx, expired.token)
        }
    }

    /** 后台队首通知：仅通知优先开启时推；前台有根级弹窗不重复打扰。 */
    private fun maybeNotifyApproval(req: ApprovalRequest, remainSec: Int) {
        val sid = if (req.sessionId > 0L) req.sessionId else session.sessionId
        // 临时会话不推通知：点通知无法回到已删除的会话
        if (isEphemeralId(sid) || !prefs.notifyFirst) return
        if (!dev.jishu.agent.core.NotifyPolicy.shouldNotify(false, prefs.notifyNeedsYou)) return
        dev.jishu.agent.core.AgentNotifier.notifyApproval(
            ctx = ctx,
            token = req.token,
            toolLabel = toolLabel(req.toolName),
            sessionId = sid,
            sessionTitle = titleOf(sid),
            remainSec = remainSec,
        )
    }

    /** 关闭弹窗并停掉倒计时（只清当前会话的；其它会话的审批别动）。 */
    private fun clearApproval() {
        val sid = session.sessionId
        approvalState.pending().forEach { s ->
            if (s.sessionId == sid) {
                dev.jishu.agent.core.AgentNotifier.cancelApproval(ctx, s.token)
            }
        }
        approvalState.clearForSession(sid)
    }

    fun answerApproval(decision: ApprovalDecision, token: Long? = null) {
        val a = (if (token != null) approvalState.take(token) else approvalState.take()) ?: return
        dev.jishu.agent.core.AgentNotifier.cancelApproval(ctx, a.token)
        val res = approvalState.consumeResolver(a.token)
        if (res != null) res(a.token, decision) else engine.resolveApproval(a.token, decision)
        if (decision == ApprovalDecision.ALLOW_ALWAYS) {
            // 范围说明与弹窗/中枢卡同口径（引擎下发的 grantLabel）
            shell.notice = if (!a.grantLabel.isNullOrBlank()) {
                "已永久允许：${a.grantLabel}；可在设置「已授权」里撤销"
            } else {
                "这条没有可记住的授权范围，只放行这一次"
            }
        }
    }

    /**
     * 从第 index 条消息处分叉出新会话（借鉴 Eta 的会话分支）。
     *
     * 与 [recallUser] 的区别：那个是「删掉这段重来」（原会话被破坏），
     * 这个是「另起一条路」（原会话完整保留）。用户想比较两种问法时只能靠后者。
     *
     * 分叉点语义：新会话包含「这条消息之前的一切 + 这条用户提问本身」，
     * 不带它的回答——所以切过去之后可以直接改问法重发。
     */
    fun forkFromMessage(index: Int) {
        if (turn.busy) { shell.notice = "运行中不能分叉，请先停止"; return }
        val msgs = session.messages
        val m = msgs.getOrNull(index) ?: return
        val sid = session.sessionId
        if (sid <= 0L) return
        // 分叉点按「第几条用户消息」定位：界面下标会随本地提示行/占位漂移，不能直接用
        val ordinal = if (m.role == Role.USER) {
            dev.jishu.agent.core.userOrdinalBefore(msgs.map { it.role }, index)
        } else {
            // 在助手消息上点分支：从它那一轮的用户提问处分叉
            dev.jishu.agent.core.userOrdinalBefore(msgs.map { it.role }, index) - 1
        }.coerceAtLeast(-1)
        scope.launch {
            val newId = withContext(Dispatchers.IO) {
                runCatching { repo.forkSession(sid, ordinal, includeAnchor = true) }.getOrDefault(-1L)
            }
            if (newId <= 0L) {
                shell.notice = "分叉失败：没找到分叉点"
                return@launch
            }
            refreshSessions()
            switchSession(newId)
            shell.notice = "已分叉为新会话（原会话完整保留）"
        }
    }

    /**
     * 重新编辑：撤回 index 这条用户消息及其之后的所有内容（没回复、出错、
     * 或只是想改措辞时都能用），文本送回输入框，改完直接重发。
     *
     * 与 [regenerate] 的差别（两个入口看着像同一件事，行为必须说清）：
     *  - **重答**：同一条提问换个回答，旧版存进备选表，可切回来（「‹ 1/2 ›」）。
     *  - **重新编辑**：改的是提问本身，整轮含提问一起删掉重发 —— **旧回答不保留**。
     *
     * 为什么不保留：改完措辞就是另一条提问了，把「另一个问题的答案」挂在它下面当备选版
     * 会误导（模型上下文也会对不上）。要留旧版请用「重答」。
     */
    fun recallUser(index: Int) {
        if (turn.busy) { shell.notice = "运行中不能重新编辑，请先停止"; return }
        val m = session.messages.getOrNull(index) ?: return
        if (m.role != Role.USER) return
        // 尾部逐条删除，直到这条之前为止
        while (session.messages.size > index) session.messages.removeAt(session.messages.size - 1)
        resetStream(); turn.runningTool = ""; turn.runningToolArgs = ""; turn.runningToolCount = 0; clearApproval()
        // 按「第几条用户消息」定位 DB 锚点：界面允许改任意一条历史提问，
        // 只删最后一条会在重发后留下重复的旧问答
        val ordinal = dev.jishu.agent.core.userOrdinalBefore(session.messages.map { it.role }, index)
        shell.rollingBack = true
        scope.launch {
            // 删除失败也必须解锁，否则发送会被永久挡住
            runCatching { withContext(Dispatchers.IO) { repo.deleteFromUserAt(session.sessionId, ordinal) } }
            shell.rollingBack = false
            composer.draftRequest = m.text
            // 文案点明「旧回答不保留」：这一轮连提问一起删掉了，想留旧版得用「重答」
            shell.notice = "已撤回，可改完重发（旧回答不保留；想留旧版请用「重答」）"
        }
    }

    /**
     * 删除单条消息（气泡下「删除」）：内存先移除让界面立即生效，再按主键删 DB 对应行。
     *
     * 定位用消息自带的 dbId 而不是界面下标：下标会随本地提示行、流式占位、出错行漂移，
     * 一旦库与界面的口径对不上，就会变成「删这条、删掉的是隔壁那条」。
     * dbId=0 的是从未落库的本地行（提示/占位），只从内存移除即可。
     */
    fun deleteMessage(index: Int) {
        if (turn.busy) { shell.notice = "正在运行，先停止再删除"; return }
        val m = session.messages.getOrNull(index) ?: return
        val id = m.dbId
        session.messages.removeAt(index)
        resetStream(); turn.runningTool = ""; turn.runningToolArgs = ""; turn.runningToolCount = 0; clearApproval()
        // 删的是提问或答案时，这一轮的「1/2 版本条」必须跟着消掉。
        // 只在库里删完（或本来就没落库）之后算一次就够——早先这里前后各算一次，
        // 前面那次库还没删、算是白算。
        if (id <= 0) { refreshVariantPos(); shell.notice = "已删除"; return }
        scope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { repo.deleteMessageById(session.sessionId, id) } }
            shell.notice = if (r.isFailure) "删除失败：${r.exceptionOrNull()?.message ?: "未知错误"}" else "已删除"
            // 库里删完（连带清掉了该提问的备选版）才算，位置与库一致
            refreshVariantPos()
        }
    }

    fun rewind() {
        if (turn.busy) { shell.notice = "运行中不能回滚"; return }
        scope.launch {
            val report = withContext(Dispatchers.IO) { runtime().rewindLastBatch() }
            shell.notice = report.trim().ifBlank { "无可回滚改动" }
        }
    }


    /**
     * 工具名的中文短标签：悬浮胶囊和通知上要写「机枢·生图」这种人话，
     * 直接漏 `image_gen` 出来用户看不懂。
     */
    fun toolLabel(name: String): String = when (name) {
        "sh", "bash" -> "跑命令"
        "read", "write", "edit", "ls", "glob", "grep", "read_multiple_files" -> "读写文件"
        "ui_dump", "ui_action", "ui_find", "screenshot", "ui_status" -> "操作界面"
        "web_fetch", "http_request", "web_search" -> "上网"
        "image_gen" -> "生图"
        "video_gen" -> "生视频"
        "build_apk" -> "编译"
        "delegate_task", "dispatch_team" -> "派专家"
        "task", "note" -> "记进度"
        else -> name.substringBefore('_').ifBlank { name }
    }


    /** 最近一条发过系统通知的提问 id：提问结束（回答/跳过/超时/中止）时据此撤通知。
     *  启动装配的 AskBus 监听经 AppState 转发读写（拆分第二轮第 14 步随 answerAsk 迁入）。 */
    var lastAskNotifyId = 0L

    /** 用户回答了模型的提问 */
    fun answerAsk(text: String) {
        val q = approvalState.ask ?: return
        dev.jishu.agent.core.AgentNotifier.cancelAsk(ctx, q.id)
        lastAskNotifyId = 0L
        approvalState.applyAsk(null)
        AskBus.answer(text)
    }

    /** 用户跳过提问：让模型用默认假设继续 */
    fun skipAsk() {
        val q = approvalState.ask ?: return
        dev.jishu.agent.core.AgentNotifier.cancelAsk(ctx, q.id)
        lastAskNotifyId = 0L
        approvalState.applyAsk(null)
        AskBus.cancel()
    }

}
