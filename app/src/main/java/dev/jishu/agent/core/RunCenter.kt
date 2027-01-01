package dev.jishu.agent.core

import dev.jishu.agent.store.TeamTask

/**
 * 任务中枢的统一运行模型（纯 Kotlin，无 Android 依赖，可 JVM 单测）。
 *
 * 中枢页 / 底栏角标 / 通知摘要共用同一份「现在什么在等我、什么在跑、什么刚结束」：
 *  - 输入由 AppState 组装（审批快照、提问、团队任务、运行中回合、最近完成）；
 *  - 本文件只做分组、排序、截断、计数与文案拼装，不读写任何全局状态；
 *  - 输出 [HubSnapshot] 给 Compose 直接渲染。
 *
 * 分组与排序规则（与设计方案 4.1 一致）：
 *  - NEEDS_YOU：审批 → 提问 → 待审查 → 失败待处理；审批/提问按剩余时间升序，团队按更新时间升序；
 *  - RUNNING：置顶在前，其次开始时间升序；
 *  - DONE：按结束时间降序，最多 [DONE_LIMIT] 条；会话正在跑时过滤掉该会话旧的完成记录。
 */

enum class RunBucket { NEEDS_YOU, RUNNING, DONE }

enum class RunKind {
    APPROVAL, ASK, TEAM_REVIEW, TEAM_FAILED,
    TURN_RUNNING, TEAM_RUNNING,
    TURN_DONE, TEAM_DONE,
}

/** 一条待审批的快照（由 ApprovalState.pending() 产出，UI 不接触队列内部 Entry）。 */
data class ApprovalSnap(
    val token: Long,
    val toolLabel: String,
    val riskLabel: String,
    val argsPreview: String,
    val sessionId: Long,
    val sessionTitle: String,
    val remainSec: Int,
    val canAlways: Boolean,
    /** 完整参数（与弹窗同口径，中枢卡展开看全文） */
    val fullArgs: String = "",
    val fullArgsTotal: Int = 0,
    /** 摘要行（已格式化「标签：值」） */
    val facts: List<String> = emptyList(),
    /** 「总是允许」实际放开的范围 */
    val grantLabel: String? = null,
    val isHead: Boolean = false,
    val paused: Boolean = false,
)

data class AskSnap(
    val id: Long,
    val prompt: String,
    val sessionId: Long,
    val sessionTitle: String,
    val remainSec: Int,
)

data class TeamSnap(
    val id: String,
    val title: String,
    val projectName: String,
    val status: String,
    val result: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

data class TurnSnap(
    val sid: Long,
    val title: String,
    val iteration: Int = 0,
    val maxIterations: Int = 0,
    val step: Int = 0,
    val stepTotal: Int = 0,
    val stepLabel: String = "",
    val runningTool: String = "",
    val startedAt: Long = 0L,
    val estTokens: Int = 0,
    val pinned: Boolean = false,
)

/** 最近结束的会话回合（成功 / 出错 / 手动停止）。 */
data class FinishSnap(
    val sid: Long,
    val title: String,
    val ok: Boolean,
    val at: Long,
    val summary: String = "",
    val pinned: Boolean = false,
    val durationMs: Long = 0L,
    val stopped: Boolean = false,
)

data class HubInput(
    val approvals: List<ApprovalSnap> = emptyList(),
    val ask: AskSnap? = null,
    val teamTasks: List<TeamSnap> = emptyList(),
    val busyTurns: List<TurnSnap> = emptyList(),
    val finishes: List<FinishSnap> = emptyList(),
)

data class RunCard(
    val key: String,
    val kind: RunKind,
    val bucket: RunBucket,
    val title: String,
    val subtitle: String = "",
    val source: String = "",
    val sessionId: Long = 0L,
    val taskId: String = "",
    val payload: String = "",
    val progress: Float? = null,
    val progressText: String = "",
    val startedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val pinned: Boolean = false,
    val urgencyMs: Long = Long.MAX_VALUE,
    val remainSec: Int = 0,
    val ok: Boolean = true,
    val stopped: Boolean = false,
    val canAlways: Boolean = false,
    val token: Long = 0L,
    /** 审批卡专用：完整参数 / 摘要行 / 授权范围 / 排队与暂停状态 */
    val detail: String = "",
    val detailTotal: Int = 0,
    val facts: List<String> = emptyList(),
    val grantLabel: String? = null,
    val queued: Boolean = false,
    val paused: Boolean = false,
    val durationMs: Long = 0L,
)

data class HubSnapshot(
    val cards: List<RunCard> = emptyList(),
    val needYouCount: Int = 0,
    val runningCount: Int = 0,
) {
    val needsYou: List<RunCard> get() = cards.filter { it.bucket == RunBucket.NEEDS_YOU }
    val running: List<RunCard> get() = cards.filter { it.bucket == RunBucket.RUNNING }
    val done: List<RunCard> get() = cards.filter { it.bucket == RunBucket.DONE }
}

object RunCenter {

    /** 「最近完成」最多展示的条数 */
    const val DONE_LIMIT = 10

    /** AppState 里内存环形记录的上限 */
    const val MAX_FINISHES = 20

    fun build(input: HubInput, now: Long): HubSnapshot {
        val cards = ArrayList<RunCard>()

        // ---- 需要你：审批 ----
        input.approvals.forEach { a ->
            cards.add(
                RunCard(
                    key = "approval:${a.token}",
                    kind = RunKind.APPROVAL,
                    bucket = RunBucket.NEEDS_YOU,
                    title = "批准：${a.toolLabel}",
                    subtitle = NotifyPolicy.oneLine(a.argsPreview, 60),
                    source = a.sessionTitle,
                    sessionId = a.sessionId,
                    payload = a.argsPreview,
                    updatedAt = now,
                    urgencyMs = a.remainSec.toLong() * 1000L,
                    remainSec = a.remainSec,
                    canAlways = a.canAlways,
                    token = a.token,
                    detail = a.fullArgs,
                    detailTotal = a.fullArgsTotal,
                    facts = a.facts,
                    grantLabel = a.grantLabel,
                    queued = !a.isHead,
                    paused = a.paused,
                )
            )
        }

        // ---- 需要你：提问 ----
        input.ask?.let { q ->
            cards.add(
                RunCard(
                    key = "ask:${q.id}",
                    kind = RunKind.ASK,
                    bucket = RunBucket.NEEDS_YOU,
                    title = "机枢想问你",
                    subtitle = NotifyPolicy.oneLine(q.prompt, 60),
                    source = q.sessionTitle,
                    sessionId = q.sessionId,
                    payload = q.prompt,
                    updatedAt = now,
                    urgencyMs = q.remainSec.toLong() * 1000L,
                    remainSec = q.remainSec,
                )
            )
        }

        // ---- 团队任务：按状态分流 ----
        val busySid = input.busyTurns.map { it.sid }.toSet()
        input.teamTasks.forEach { t ->
            val project = t.projectName.ifBlank { "项目" }
            when (t.status) {
                TeamTask.STATUS_REVIEWED -> cards.add(
                    RunCard(
                        key = "team:${t.id}",
                        kind = RunKind.TEAM_REVIEW,
                        bucket = RunBucket.NEEDS_YOU,
                        title = t.title.ifBlank { "未命名任务" },
                        subtitle = "待审查 · $project",
                        taskId = t.id,
                        payload = t.result,
                        startedAt = t.createdAt,
                        updatedAt = t.updatedAt,
                    )
                )
                TeamTask.STATUS_FAILED -> cards.add(
                    RunCard(
                        key = "team:${t.id}",
                        kind = RunKind.TEAM_FAILED,
                        bucket = RunBucket.NEEDS_YOU,
                        title = t.title.ifBlank { "未命名任务" },
                        subtitle = "失败 · $project",
                        taskId = t.id,
                        payload = t.result.ifBlank { "子 Agent 未能完成" },
                        startedAt = t.createdAt,
                        updatedAt = t.updatedAt,
                        ok = false,
                    )
                )
                TeamTask.STATUS_PENDING, TeamTask.STATUS_RUNNING -> cards.add(
                    RunCard(
                        key = "team:${t.id}",
                        kind = RunKind.TEAM_RUNNING,
                        bucket = RunBucket.RUNNING,
                        title = t.title.ifBlank { "未命名任务" },
                        subtitle = (if (t.status == TeamTask.STATUS_PENDING) "排队中" else "运行中") + " · $project",
                        taskId = t.id,
                        payload = t.result,
                        startedAt = t.createdAt,
                        updatedAt = t.updatedAt,
                    )
                )
                TeamTask.STATUS_MERGED, TeamTask.STATUS_STOPPED -> cards.add(
                    RunCard(
                        key = "team:${t.id}",
                        kind = RunKind.TEAM_DONE,
                        bucket = RunBucket.DONE,
                        title = t.title.ifBlank { "未命名任务" },
                        subtitle = (if (t.status == TeamTask.STATUS_MERGED) "已合并" else "已停止") + " · $project",
                        taskId = t.id,
                        payload = t.result,
                        startedAt = t.createdAt,
                        updatedAt = t.updatedAt,
                        ok = t.status == TeamTask.STATUS_MERGED,
                        stopped = t.status == TeamTask.STATUS_STOPPED,
                    )
                )
            }
        }

        // ---- 运行中：会话回合 ----
        input.busyTurns.forEach { t ->
            val progress = when {
                t.stepTotal > 0 -> (t.step.toFloat() / t.stepTotal).coerceIn(0f, 1f)
                t.iteration > 0 && t.maxIterations > 0 -> (t.iteration.toFloat() / t.maxIterations).coerceIn(0f, 1f)
                else -> null
            }
            val progressText = when {
                t.stepTotal > 0 -> "${t.step}/${t.stepTotal} 步"
                t.iteration > 0 -> "第 ${t.iteration} 轮"
                else -> ""
            }
            val parts = ArrayList<String>()
            if (t.iteration > 0) parts.add("第 ${t.iteration} 轮")
            if (t.stepTotal > 0) parts.add("步骤 ${t.step}/${t.stepTotal}")
            val doing = t.runningTool.ifBlank { t.stepLabel }
            if (doing.isNotBlank()) parts.add("正在跑 $doing")
            cards.add(
                RunCard(
                    key = "sid:${t.sid}",
                    kind = RunKind.TURN_RUNNING,
                    bucket = RunBucket.RUNNING,
                    title = t.title.ifBlank { "未命名会话" },
                    subtitle = if (parts.isEmpty()) "思考中…" else parts.joinToString(" · "),
                    sessionId = t.sid,
                    progress = progress,
                    progressText = progressText,
                    startedAt = t.startedAt,
                    updatedAt = t.startedAt,
                    pinned = t.pinned,
                )
            )
        }

        // ---- 最近完成：会话回合（同一会话正在跑时过滤掉旧记录） ----
        input.finishes.filter { it.sid !in busySid }
            .reversed().distinctBy { it.sid }.reversed()
            .forEach { f ->
            cards.add(
                RunCard(
                    key = "sid:${f.sid}",
                    kind = RunKind.TURN_DONE,
                    bucket = RunBucket.DONE,
                    title = f.title.ifBlank { "未命名会话" },
                    subtitle = f.summary.ifBlank { if (f.ok) "已完成" else if (f.stopped) "已停止" else "出错了" },
                    source = if (f.stopped) "已停止" else if (f.ok) "完成" else "出错",
                    sessionId = f.sid,
                    startedAt = if (f.at > 0L) f.at - f.durationMs.coerceAtLeast(0L) else 0L,
                    updatedAt = f.at,
                    pinned = f.pinned,
                    ok = f.ok,
                    stopped = f.stopped,
                    durationMs = f.durationMs,
                )
            )
        }

        val ordered = order(cards)
        val needYou = ordered.count { it.bucket == RunBucket.NEEDS_YOU }
        val running = ordered.count { it.bucket == RunBucket.RUNNING }
        val limited = ordered.filter { it.bucket != RunBucket.DONE } +
            ordered.filter { it.bucket == RunBucket.DONE }.take(DONE_LIMIT)
        return HubSnapshot(cards = limited, needYouCount = needYou, runningCount = running)
    }

    fun order(cards: List<RunCard>): List<RunCard> {
        val need = cards.filter { it.bucket == RunBucket.NEEDS_YOU }.sortedWith(
            compareBy<RunCard> { needRank(it.kind) }
                .thenBy {
                    if (it.kind == RunKind.APPROVAL || it.kind == RunKind.ASK) it.urgencyMs
                    else it.updatedAt
                }
                .thenBy { it.key }
        )
        val running = cards.filter { it.bucket == RunBucket.RUNNING }.sortedWith(
            compareByDescending<RunCard> { it.pinned }
                .thenBy { it.startedAt }
                .thenBy { it.key }
        )
        val done = cards.filter { it.bucket == RunBucket.DONE }.sortedWith(
            compareByDescending<RunCard> { it.updatedAt }.thenBy { it.key }
        )
        return need + running + done
    }

    fun needYouCount(s: HubSnapshot): Int = s.needYouCount

    /** 底栏角标文字：超过 9 显示 9+ */
    fun badgeText(count: Int): String = if (count > 9) "9+" else count.coerceAtLeast(0).toString()

    /** 已用时文案：59s 以内按秒，1 小时内按分秒，再长按时分 */
    fun formatElapsed(ms: Long): String {
        val sec = ms.coerceAtLeast(0L) / 1000L
        return when {
            sec < 60L -> "${sec}s"
            sec < 3600L -> "${sec / 60L}m${sec % 60L}s"
            else -> "${sec / 3600L}h${(sec % 3600L) / 60L}m"
        }
    }

    private fun needRank(kind: RunKind): Int = when (kind) {
        RunKind.APPROVAL -> 0
        RunKind.ASK -> 1
        RunKind.TEAM_REVIEW -> 2
        RunKind.TEAM_FAILED -> 3
        else -> 9
    }
}
