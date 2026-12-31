package dev.jishu.agent.ui

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import dev.jishu.agent.core.Attachment
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.SendMode
import dev.jishu.agent.runtime.AndroidToolRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 待发队列/回合协程登记/自动返航领域（拆分第二轮第 12 步）。
 *
 * 原 AppState P 段（runningJobs/leftThisTurn/returnToChat/pending 队列）整体搬入，
 * 函数体原样移动；AppState 留薄转发，调用点零改动。
 * PendingMsg 类型仍嵌套在 AppState（外部 ChatComposer/ChatMessageList 以
 * AppState.PendingMsg 引用），此处以 AppState.PendingMsg 使用，避免改调用点。
 * 跨域依赖：session/shell/composer 直接注入（声明在本段之前）；
 * refreshSessions/send/runtime 走 lambda（声明在本段之后或为转发层，延迟求值）。
 */
class PendingState(
    private val ctx: Context,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    private val session: SessionState,
    private val shell: UiShellState,
    private val composer: ComposerState,
    private val runtimeProvider: () -> AndroidToolRuntime,
    private val refreshSessions: () -> Unit,
    private val sendMessage: (String, List<Attachment>, SendMode) -> Unit,
) {
    /**
     * 按会话保存正在跑的回合协程。
     *
     * 旧版只有一个 `job` 字段，切会话时为了「别让旧会话继续写新会话的界面」直接 cancel，
     * 结果用户点一下别的会话就把正在跑的长任务掐了。其实引擎里所有落库调用都带 session.sessionId，
     * 各会话的回合互不干扰 —— 真正需要隔离的只是「界面状态该给谁看」。
     * 所以协程留着继续跑，界面事件按 sid 过滤。
     */
    val runningJobs = mutableStateMapOf<Long, Job>()

    /** 当前会话的回合协程 */
    val job: Job? get() = runningJobs[session.sessionId]

    /**
     * 正在跑回合的会话 id 列表（总览页用）。
     * runningJobs 是 mutableStateMapOf，读 keys 会被 Compose 订阅，回合起止自动重组。
     */
    fun busySessions(): List<Long> = runningJobs.keys.toList()

    /* ---------------- 自动返航（回合结束时，被工具带离机枢就回对话页） ---------------- */

    /**
     * 本回合里机枢被工具带离过前台、且还没回来。
     *
     * 只在回合结束（或弹审批/提问）时用它决定要不要返航，中途一律不动：
     * 连续操作同一个 App（点开微信→找联系人→发消息）中途被拉回来，
     * 后续点击就全落在机枢自己界面上，那一轮白跑。
     */
    val leftThisTurn = java.util.concurrent.ConcurrentHashMap<Long, Boolean>()

    /**
     * 这个工具调用会不会把界面带离机枢。
     *
     * 只认「机枢自己把别的 App / 页面拉到前台」的动作，而且必须在参数里看得见；
     * 用户自己切走、或跑一条根本不碰界面的长命令，都不算——
     * 否则用户正在别处看东西会被硬抢回来。
     */
    fun leavesForeground(name: String, argsPreview: String): Boolean = when (name) {
        "app" -> argsPreview.contains("launch")
        "ui_action" -> listOf("open_app", "home", "recents", "notifications", "lock")
            .any { argsPreview.contains(it) }
        "sh", "sys_ctl" -> argsPreview.contains("am start") || argsPreview.contains("monkey ")
        // 脚本正文 previewOf 看不到（它只给 action=run），run 干的就是界面自动化，按会离开处理
        "script" -> argsPreview.contains("run")
        "ui_guide" -> true
        "vdisplay" -> argsPreview.contains("launch")
        else -> false
    }

    /** 上一次发起返航的时间戳：审批、提问、回合结束连着来时只回一次，别叠着抢前台。 */
    var lastReturnAt = 0L

    /**
     * 回到对话页：机枢不在前台时把它拉回前台，并把 App 内的页面切回对话页。
     *
     * 机枢已经在前台就什么都不做：用户此刻正在看界面，不该被强行切页。
     */
    fun returnToChat(reason: String) {
        if (!prefs.autoReturnToChat) return
        if (dev.jishu.agent.core.CapsuleBus.isForeground()) return
        val now = System.currentTimeMillis()
        if (now - lastReturnAt < 800) return
        lastReturnAt = now
        shell.navIntent = NavIntent(Screen.Home)
        dev.jishu.agent.core.EngineLog.log("return", "auto return to chat: $reason")
        scope.launch {
            // 先用 App 自己的 startActivity：有悬浮窗权限时后台启动是豁免的，不需要 root。
            runCatching {
                ctx.startActivity(
                    android.content.Intent(ctx, dev.jishu.agent.MainActivity::class.java)
                        .addFlags(
                            android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                        )
                )
            }
            delay(500)
            if (dev.jishu.agent.core.CapsuleBus.isForeground()) return@launch
            // 还拉不回来就走 root 的 am start：实测 App 自身 uid 会被后台启动限制拦掉，root 不会。
            val o = withContext(Dispatchers.IO) {
                runCatching {
                    runtimeProvider().shell("am start -n ${ctx.packageName}/.MainActivity", true, 10, null)
                }.getOrNull()
            }
            if (o == null || o.code != 0) {
                dev.jishu.agent.core.EngineLog.log(
                    "return",
                    "bring to front failed: " +
                        (o?.let { (it.stdout + it.stderr).trim().take(200) } ?: "shell 异常")
                )
            }
        }
    }

    /** 清掉某个会话的返航记账（回合开始 / 手动停止时调）。 */
    fun clearReturnState(sid: Long) {
        leftThisTurn.remove(sid)
    }

    /**
     * 忙时排队队列，**按会话分开**。
     *
     * 背景：旧版 send() 在 busy 时直接 return，用户消息被静默丢弃——
     *  Agent 跑一个 5 分钟命令期间发的任何话都凭空消失，连提示都没有。
     * 现在 busy 时入队，当前回合跑完自动取下一条接着跑。
     *
     * 为什么必须按会话：旧版是一条全局队列，A 会话里插的话在切到 B 会话之后
     * 仍挂在 B 的气泡区最底下（用户实测的「切了会话还显示在运行会话的内容」），
     * 而且 A 回合结束时 finally 里那句 drainPending 会把队列抽进**当时正在看的**会话。
     * 每个会话各一条队列之后：谁的话回谁那儿、由谁自己的回合续跑。
     */
    val pendingBySession =
        java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.ConcurrentLinkedQueue<AppState.PendingMsg>>()

    fun pendingQueue(sid: Long): java.util.concurrent.ConcurrentLinkedQueue<AppState.PendingMsg> =
        pendingBySession.getOrPut(sid) { java.util.concurrent.ConcurrentLinkedQueue() }

    /**
     * 待发队列的 UI 镜像（Compose 可观察），同样按会话存。
     *
     * 读的是**当前会话**那一份：切走时自动换成那份（通常为空），
     * 上一个会话的插话气泡不会跟着飘过来。
     */
    val pendingUiBySession = mutableStateMapOf<Long, List<AppState.PendingMsg>>()
    val pendingUi: List<AppState.PendingMsg> get() = pendingUiBySession[session.sessionId] ?: emptyList()

    /** 把某个会话的待发队列镜像进 Compose 状态（改完队列必须调一次）。 */
    fun syncPendingUi(sid: Long) {
        pendingUiBySession[sid] = pendingQueue(sid).toList()
    }

    /**
     * 入队一条待发消息（队列 + UI 镜像 + 按模式决定是否推引擎插话总线）。
     *
     * 只有 [SendMode.INTERJECT] 才推总线：那条通道的语义是「下一步生效」——
     * 引擎每一轮迭代边界 poll 一次，取到就当成正式用户消息写进历史。
     * [SendMode.QUEUE] 刻意不推：它要的是「这轮跑完再发」，
     * 推进总线就等于插进当前任务，语义就变成插话了。
     */
    fun enqueuePending(m: AppState.PendingMsg) {
        val sid = session.sessionId
        pendingQueue(sid).add(m)
        syncPendingUi(sid)
        if (m.mode == dev.jishu.agent.core.SendMode.INTERJECT) {
            /*
             * 同时推进引擎的插话总线。
             *
             * 这一步是「下一步生效」真正生效的关键：AgentEngine.run() 是几十轮的大循环，
             * 只在 AppState 的 finally 里 drain 的话，任务不结束插话就一直不生效。
             * 引擎每进入新一轮会 poll 这个 bus，取到就作为一条正式用户消息写进历史。
             */
            dev.jishu.agent.core.PendingInjectBus.push(sid, m.text)
        }
    }

    /**
     * 引擎已把某条插话注入进任务（收到 AgentEvent.UserInjected）：
     * 把待发队列里那条转成正式用户消息，并从队列移除。
     *
     * 按文本匹配移除而不是按下标：引擎侧只带回了文本，
     * 而待发队列里可能同时有多条，按下标删会删错人。
     */
    fun confirmInjected(text: String, sid: Long) {
        val q = pendingQueue(sid)
        val m = q.firstOrNull { it.text == text } ?: return
        q.remove(m)
        syncPendingUi(sid)
        // 半透明气泡撤掉，换成一条正常的用户气泡：用户能确认「这句话已经被看到」。
        // 写进当前消息流的前提是「这个会话正被看着」——否则那是串台。
        if (sid == session.sessionId) {
            session.messages.add(
                UiMessage(
                    Role.USER, m.text, images = m.images, files = m.files,
                    createdAt = System.currentTimeMillis(),
                )
            )
        }
        refreshSessions()
    }

    /**
     * 让某条排队中的插话「立即发送」：掐断当前回合，这条马上生效。
     *
     * 对应气泡下方那个「立即发送」按钮。语义与「继续排队」相反：
     * 走 [dev.jishu.agent.core.SendMode.INTERRUPT]，所以这一轮已跑的步骤会作废。
     */
    fun sendPendingNow(index: Int) {
        val m = pendingUi.getOrNull(index) ?: return
        removePending(index)
        shell.followBottom = true
        sendMessage(
            m.text,
            m.files + m.images.map { p ->
                dev.jishu.agent.core.Attachment(p, java.io.File(p).name, true, java.io.File(p).length())
            },
            dev.jishu.agent.core.SendMode.INTERRUPT,
        )
    }

    /** 清空当前会话的待发队列（队列 + UI 镜像 + 引擎插话总线三处一起清）。 */
    fun syncClearPending() {
        val sid = session.sessionId
        pendingQueue(sid).clear()
        syncPendingUi(sid)
        // 双轨同步：入队时往 PendingInjectBus 也推了一份，清空必须一起清。
        // 否则引擎下一轮边界还会 poll 到已清空的话，当成正式用户消息注入，
        // 表现就是「界面上清空了，模型却还能看见」。
        dev.jishu.agent.core.PendingInjectBus.clear(sid)
    }

    /** 清掉全部会话的待发队列 + 插话总线（退出 App 前用，防进程未死时旧插话被注入）。 */
    fun clearAllPending() {
        pendingBySession.values.forEach { it.clear() }
        pendingUiBySession.clear()
        dev.jishu.agent.core.PendingInjectBus.clearAll()
    }

    /** 删除当前会话队列里第 [index] 条待发消息（撤回 / 取回 / 立即发送都走这里）。 */
    fun removePending(index: Int) {
        val sid = session.sessionId
        val q = pendingQueue(sid)
        val removed = q.toList().getOrNull(index) ?: return
        q.remove(removed)
        syncPendingUi(sid)
        // 双轨同步：必须把它从引擎插话总线里一起摘掉。
        // 漏了这步时，用户撤回/取回后引擎下一轮仍会 poll 到这条并注入历史，
        // 模型就还能"看见"用户已经撤回了的话（用户实测的 bug）。
        // drainPending 里已有同样的 removeFirst，这里补上撤回/取回/立即发送三条路径。
        dev.jishu.agent.core.PendingInjectBus.removeFirst(sid, removed.text)
    }

    /** 把第 [index] 条待发消息取回输入框继续编辑（从队列移除）。 */
    fun recallPending(index: Int) {
        val m = pendingUi.getOrNull(index) ?: return
        removePending(index)
        composer.draftRequest = m.text
        shell.notice = "已取回待发消息，可继续编辑"
    }

    /** 清空当前会话的待发队列。 */
    fun clearPending() {
        if (pendingUi.isEmpty()) return
        syncClearPending()
        shell.notice = "已清空待发队列"
    }
}
