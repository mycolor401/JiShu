package dev.jishu.agent.ui

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.store.SessionMeta
import dev.jishu.agent.store.SessionRepo
import dev.jishu.agent.store.TeamRepo
import dev.jishu.agent.store.TeamTask
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 导航 / 任务中枢 / 通知 / 分享领域（AppState 拆分第二轮第 9 步）。
 *
 * 逻辑原样自 AppState 搬入；跨域依赖（切会话、团队任务、回合表、会话列表缓存等）
 * 全部以构造注入的 lambda 延迟求值桥接，AppState 留同名转发，调用点零改动。
 * 临时会话（ephemeralIds/currentEphemeral/leaveEphemeralIfNeeded）与会话管理强耦合，
 * 留待第 11 步随会话域一起搬，本步只注入 isEphemeralId/currentEphemeralProvider 读它。
 */
class HubState(
    private val ctx: Context,
    private val prefs: Prefs,
    private val repo: SessionRepo,
    private val scope: CoroutineScope,
    private val shell: UiShellState,
    private val composer: ComposerState,
    private val approvalState: ApprovalState,
    private val sessionIdProvider: () -> Long,
    private val sessionMetasProvider: () -> List<SessionMeta>,
    private val currentEphemeralProvider: () -> Boolean,
    private val isEphemeralId: (Long) -> Boolean,
    private val switchSession: (Long) -> Unit,
    private val refreshTeamTasks: () -> Unit,
    private val stopSpeaking: () -> Unit,
    private val teamTasksProvider: () -> List<TeamTask>,
    private val teamRepoProvider: () -> TeamRepo,
    private val busySessions: () -> List<Long>,
    private val turnForSid: (Long) -> TurnState?,
    private val toolLabel: (String) -> String,
) {
    /** 最近结束的会话回合（内存环形记录，上限 RunCenter.MAX_FINISHES，供中枢「最近完成」） */
    val recentFinishes = mutableStateListOf<dev.jishu.agent.core.FinishSnap>()

    /** 打开文档全屏阅读浮层（正文 ≥800 字或含二级标题时由消息菜单触发）。 */
    fun openDocReader(text: String, messageIndex: Int = -1) {
        if (text.isBlank()) return
        val heading = text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("#") }
            ?.trimStart('#')?.trim()?.takeIf { it.isNotBlank() }
        val title = (heading ?: (titleOf(sessionIdProvider()) + " · 回复")).take(40)
        shell.docRequest = dev.jishu.agent.core.DocRequest(
            title = title,
            markdown = text,
            sessionId = sessionIdProvider(),
            messageIndex = messageIndex,
        )
    }

    /** DocReader「发给机枢」：把批注拼成【文档批注】草稿注入输入框，切回原会话的对话页。 */
    fun sendDocAnnotations(req: dev.jishu.agent.core.DocRequest, annotations: List<dev.jishu.agent.core.Annotation>) {
        if (annotations.isEmpty()) return
        val draft = dev.jishu.agent.core.AnnotationFormat.format(req.title, annotations)
        shell.docRequest = null
        stopSpeaking()
        var targetMissing = false
        if (req.sessionId > 0L && req.sessionId != sessionIdProvider()) {
            val alive = isEphemeralId(req.sessionId) ||
                runCatching { repo.sessionExists(req.sessionId) }.getOrDefault(false)
            if (alive) {
                switchSession(req.sessionId)
            } else {
                targetMissing = true
            }
        }
        composer.chatInput = if (composer.chatInput.isBlank()) draft else composer.chatInput.trimEnd() + "\n\n" + draft
        shell.navIntent = NavIntent(Screen.Home)
        shell.notice = if (targetMissing) {
            "原会话已删除，已把 " + annotations.size + " 条批注填入当前输入框"
        } else {
            "已把 " + annotations.size + " 条批注填入输入框"
        }
    }

    /** 打开任务审查子页（tab 9）：通知、中枢卡片、能力页团队行都走这里。 */
    fun openTaskReview(taskId: String) {
        if (taskId.isBlank()) return
        refreshTeamTasks()
        shell.reviewTaskId = taskId
        shell.navIntent = NavIntent(Screen.Review(taskId))
    }

    /** 会话标题（列表缓存优先；空 / 找不到回落「未命名会话」）。 */
    fun titleOf(sid: Long): String {
        val id = if (sid > 0L) sid else sessionIdProvider()
        if (id == sessionIdProvider() && currentEphemeralProvider()) return "临时对话"
        val t = sessionMetasProvider().firstOrNull { it.id == id }?.title
        return t?.takeIf { it.isNotBlank() } ?: "未命名会话"
    }

    fun isPinnedSession(sid: Long): Boolean =
        sessionMetasProvider().firstOrNull { it.id == sid }?.pinned == true

    /** 从中枢 / 通知打开某个会话：切会话并回到对话页 */
    fun openSessionFromHub(sid: Long) {
        if (sid > 0L && sid != sessionIdProvider()) switchSession(sid)
        shell.navIntent = NavIntent(Screen.Home)
    }

    /**
     * 团队任务的落点：带 taskId 进任务审查子页（tab 9）；
     * 不带 taskId（如中枢「新建团队」）仍落到能力页的团队看板。
     */
    fun openTeamBoard(taskId: String = "") {
        if (taskId.isNotBlank()) {
            openTaskReview(taskId)
            return
        }
        refreshTeamTasks()
        shell.navIntent = NavIntent(Screen.Tools, "team")
    }

    /** 点击通知的深链入口：teamId → 任务审查子页；sessionId → 对应会话（不存在则只回对话页） */
    fun openFromNotification(sessionId: Long, teamId: String) {
        scope.launch(Dispatchers.Main) {
            if (teamId.isNotBlank()) {
                openTaskReview(teamId)
                return@launch
            }
            if (sessionId > 0L) {
                val exists = withContext(Dispatchers.IO) {
                    runCatching { repo.sessionExists(sessionId) }.getOrDefault(false)
                }
                if (exists) switchSession(sessionId)
            }
            shell.navIntent = NavIntent(Screen.Home)
        }
    }

    /** 组装中枢输入（审批快照 / 提问 / 团队任务 / 运行中回合 / 最近完成） */
    fun hubInput(): dev.jishu.agent.core.HubInput {
        val now = System.currentTimeMillis()
        val approvals = approvalState.pending(now).map { s ->
            dev.jishu.agent.core.ApprovalSnap(
                token = s.token,
                toolLabel = toolLabel(s.toolName),
                riskLabel = dev.jishu.agent.core.NotifyPolicy.riskLabel(s.risk),
                argsPreview = s.argsPreview,
                sessionId = s.sessionId,
                sessionTitle = titleOf(s.sessionId),
                remainSec = s.remainSec,
                canAlways = s.canAlways,
                fullArgs = s.fullArgs,
                fullArgsTotal = s.fullArgsTotal,
                facts = s.facts.map { "${it.label}：${it.value}" },
                grantLabel = s.grantLabel,
                isHead = s.isHead,
                paused = s.paused,
            )
        }
        val q = approvalState.ask
        val ask = q?.let {
            dev.jishu.agent.core.AskSnap(
                id = it.id,
                prompt = it.prompt,
                sessionId = it.sessionId,
                sessionTitle = titleOf(it.sessionId),
                remainSec = approvalState.askRemainSec,
            )
        }
        val teams = teamTasksProvider().map { t ->
            dev.jishu.agent.core.TeamSnap(
                id = t.id,
                title = t.title,
                projectName = File(t.projectDir).name,
                status = t.status,
                result = t.result,
                createdAt = t.createdAt,
                updatedAt = t.updatedAt,
            )
        }
        val busy = busySessions().filterNot { isEphemeralId(it) }.mapNotNull { sid ->
            val t = turnForSid(sid) ?: return@mapNotNull null
            dev.jishu.agent.core.TurnSnap(
                sid = sid,
                title = titleOf(sid),
                iteration = t.progressIteration,
                maxIterations = t.progressMax,
                step = t.progressStep,
                stepTotal = t.progressStepTotal,
                stepLabel = t.progressStepLabel,
                runningTool = t.runningTool,
                startedAt = t.turnStartedAt,
                estTokens = t.estTokens,
                pinned = isPinnedSession(sid),
            )
        }
        return dev.jishu.agent.core.HubInput(
            approvals = approvals,
            ask = ask,
            teamTasks = teams,
            busyTurns = busy,
            finishes = recentFinishes.toList(),
        )
    }

    /** 中枢页取数：纯函数 RunCenter.build 的组合结果 */
    fun hubSnapshot(): dev.jishu.agent.core.HubSnapshot =
        dev.jishu.agent.core.RunCenter.build(hubInput(), System.currentTimeMillis())

    /**
     * 轻量计数（需要你 / 运行中），给抽屉与对话页状态条用。
     *
     * 为什么不用 hubSnapshot()：它组装全部卡片，还读每个忙会话的
     * progressIteration / estTokens / runningTool 等高频状态——调用方组合
     * 因此被订阅，流式期间 token 一更新，整个抽屉/状态条就全量重组一遍，
     * 这正是「工作时左侧栏切会话有点小卡」的主因之一。这里只读低频量：
     * 审批队列、提问、团队任务状态、忙会话集合，计数口径与 RunCenter.build
     * 的 needYouCount / runningCount 一致（团队待审查/失败算需要你，
     * 团队排队/运行 + 非临时会话回合算运行中）。
     * excludeSid 非 0 时排除该会话自己的审批/提问/回合（状态条不重复报当前会话）。
     */
    fun hubCounts(excludeSid: Long = 0L): Pair<Int, Int> {
        var needYou = approvalState.pending().count { excludeSid == 0L || it.sessionId != excludeSid }
        val ask = approvalState.ask
        if (ask != null && (excludeSid == 0L || ask.sessionId != excludeSid)) needYou++
        var running = 0
        teamTasksProvider().forEach { t ->
            when (t.status) {
                TeamTask.STATUS_REVIEWED, TeamTask.STATUS_FAILED -> needYou++
                TeamTask.STATUS_PENDING, TeamTask.STATUS_RUNNING -> running++
            }
        }
        running += busySessions().count {
            !isEphemeralId(it) && turnForSid(it) != null && (excludeSid == 0L || it != excludeSid)
        }
        return needYou to running
    }

    /** 会话抽屉「任务中枢」角标：审批 + 提问 + 待审查团队任务 + 失败待处理 */
    fun hubBadgeCount(): Int {
        var n = approvalState.pendingCount
        if (approvalState.ask != null) n += 1
        n += teamTasksProvider().count {
            it.status == TeamTask.STATUS_REVIEWED || it.status == TeamTask.STATUS_FAILED
        }
        return n
    }

    fun recordFinish(s: dev.jishu.agent.core.FinishSnap) {
        // 同一会话只保留最近一条完成记录：否则中枢「最近完成」会出现两个相同的 key（sid:N），
        // LazyColumn 抛 "Key was already used" 直接崩页。
        recentFinishes.removeAll { it.sid == s.sid }
        if (recentFinishes.size >= dev.jishu.agent.core.RunCenter.MAX_FINISHES) {
            recentFinishes.removeAt(0)
        }
        recentFinishes.add(s)
    }

    /** 团队任务进入 REVIEWED / FAILED 后的通知收口（仅后台且团队通知开关打开时发）。 */
    fun notifyTeamStatus(taskId: String, status: String) {
        val t = teamRepoProvider().get(taskId) ?: return
        if (!dev.jishu.agent.core.NotifyPolicy.shouldNotify(
                dev.jishu.agent.core.CapsuleBus.isForeground(), prefs.notifyTeam)) return
        val project = File(t.projectDir).name
        when (status) {
            TeamTask.STATUS_REVIEWED ->
                dev.jishu.agent.core.AgentNotifier.notifyTeamReview(ctx, t.id, t.title, project)
            TeamTask.STATUS_FAILED ->
                dev.jishu.agent.core.AgentNotifier.notifyTeamFailed(ctx, t.id, t.title, project, t.result)
        }
    }

    fun cancelTeamNotify(taskId: String, status: String) {
        dev.jishu.agent.core.AgentNotifier.cancelTeam(ctx, taskId, status)
    }

    /* ---------------- 系统分享接收 ---------------- */

    /**
     * 别的 App「分享」到机枢的东西先落在这里，由对话页取走并填进输入框。
     *
     * 为什么不用全局草稿：用户分享过来往往只想补一句「总结这个」再发，
     * 所以东西只放到输入框里、绝不自动发送——自动发等于替用户做了决定。
     */

    /** 切页请求：-1 表示无请求。分享进来时要跳到对话页，那个状态在 JiShuApp 内部 */

    fun acceptShare(text: String, uris: List<android.net.Uri>) {
        if (text.isBlank() && uris.isEmpty()) return
        composer.acceptShare(text, uris)
        // 分享进来要跳到对话页：导航状态在 JiShuApp，这里发一个意图
        shell.navIntent = NavIntent(Screen.Home)
    }
}
