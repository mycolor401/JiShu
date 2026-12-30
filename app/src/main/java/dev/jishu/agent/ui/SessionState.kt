package dev.jishu.agent.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.ChatMessage
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.StepState
import dev.jishu.agent.core.TaskItem
import dev.jishu.agent.core.TaskLogic
import dev.jishu.agent.runtime.AndroidToolRuntime
import dev.jishu.agent.store.SessionRepo
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 会话内容领域（AppState 拆分第 9 块）：当前会话的消息、压缩水位线、任务清单。
 *
 * 这是拆分里最需要小心的一块——`messages` 被 30 处读写，`sessionId` 被 51 处引用。
 * 所以这里**只搬「会话内容本身」**，不含：
 * - 加载协程与防串台逻辑（留在 AppState，需要 repo + 会话切换顺序）
 * - 会话列表元数据（sessionMetas 及其刷新 Job，属于列表页而非当前会话）
 *
 * 字段都用 `private set` + 显式方法，避免外部随意整体替换列表把水位线搞乱。
 *
 * 拆分第二轮第 10 步：runtime 工厂、reload 加载与任务清单逻辑自 AppState 搬入；
 * shell/job/turn.busy/send 以 lambda 延迟求值桥接（声明顺序在 session 之后），
 * AppState 留同名转发，调用点零改动。
 */
class SessionState(
    private val ctx: Context,
    private val prefs: Prefs,
    private val repo: SessionRepo,
    private val scope: CoroutineScope,
    private val shellProvider: () -> UiShellState,
    private val jobProvider: () -> Job?,
    private val turnBusyProvider: () -> Boolean,
    private val sendMessage: (String) -> Unit,
) {
    /**
     * 会话内容正在加载（冷启动 / 切会话）。
     *
     * 存在的唯一目的：加载完成前不要显示「空会话」引导。此时 messages 还是空的，
     * EmptyState 一旦露出来、紧接着消息又涌进来，就是一次明显的闪烁。
     */
    var loading by mutableStateOf(false)
        private set

    /** 会话切换/新建时由 SessionManager 置位（原 AppState 直写 loading 的等价入口） */
    fun updateLoading(v: Boolean) { loading = v }

    /** 会话加载任务：切会话时取消上一个，避免旧会话的消息晚一步写进新会话 */
    private var reloadJob: Job? = null

    /** 任务面板刷新任务：同上，切换会话时丢弃过期结果 */
    private var tasksJob: Job? = null


    /** 当前会话 id；0 表示尚未打开任何会话 */
    var sessionId by mutableStateOf(0L)
        private set

    /**
     * 当前会话的界面消息列表。
     *
     * 用 mutableStateList 而不是普通 list：聊天页逐条 append，整体替换会让
     * LazyColumn 认为所有 item 都变了，滚动位置与动画全丢。
     */
    val messages = mutableStateListOf<UiMessage>()

    /**
     * 当前会话的归档摘要（模型侧只看得到它 + 之后的消息，原文仍在 messages 里）。
     *
     * 为什么不塞进 messages：压缩改成「水位线归档」后，摘要不再是落库的 SYSTEM 消息，
     * 它只是 sessions 表上的一个字段，界面读出来画成顶部一张卡片即可。
     */
    var compactDigest by mutableStateOf("")
        private set

    /** 已归档的最后一条消息 id；0 表示这条会话从未压缩过。界面用它标出摘要分界线 */
    var compactUpto by mutableStateOf(0L)
        private set

    /** 已归档的消息条数（仅用于摘要卡上显示「前 N 条已归档」） */
    var compactArchivedCount by mutableStateOf(0)
        private set

    /** 当前会话的任务清单（按创建顺序）。模型用 task_plan 建、task_update 改，这里只负责显示 */
    val tasks = mutableStateListOf<TaskItem>()

    /**
     * 多版回答的位置：userOrdinal → (当前第几版 0 起, 总版数)。
     *
     * 只有总版数 > 1 的提问才在表里——单版不提，免得每轮都去查库。
     * 界面据此决定要不要画「上一版 / 下一版」，以及现在显示的是第几版。
     */
    var variantPos by mutableStateOf<Map<Int, Pair<Int, Int>>>(emptyMap())
        private set

    /** 更新版本位置表（方法名不能叫 setVariantPos：与 `var variantPos` 的 setter 撞 JVM 签名） */
    fun updateVariantPos(map: Map<Int, Pair<Int, Int>>) {
        variantPos = map
    }

    /**
     * 切到另一个会话。
     *
     * 归档摘要三件套必须在这里清：摘要卡只看 compactDigest 是否为空（见 ChatMessageList），
     * 不清的话新建/切换会话会带着上一个会话的「前 N 条已归档摘要」串台——
     * 新会话明明是空的，欢迎区上方却挂着旧会话的摘要卡。加载会话时 reload() 会重新 setCompact，
     * 所以这里放心清零，不会丢真正属于该会话的摘要。
     */
    fun open(id: Long) {
        sessionId = id
        compactUpto = 0L
        compactDigest = ""
        compactArchivedCount = 0
        // 多版位置同属「这个会话的内容」：不清的话切到新会话会带着上一条会话的
        // 「1/2」版本条（reload 会重新算，所以清零不会丢属于该会话的真实位置）
        variantPos = emptyMap()
    }

    /** 整体替换消息（加载完成、撤回重载时用） */
    fun replaceMessages(list: List<UiMessage>) {
        messages.clear()
        messages.addAll(list)
    }

    /** 设置压缩状态三件套 */
    fun setCompact(upto: Long, digest: String, archived: Int) {
        compactUpto = upto
        compactDigest = digest
        compactArchivedCount = archived
    }

    fun runtime(): AndroidToolRuntime = AndroidToolRuntime(
        File(ctx.filesDir.absolutePath), File(ctx.cacheDir.absolutePath), sessionId, ctx, prefs, repo
    )

    /**
     * 把当前会话的消息加载进界面。
     *
     * 异步化的原因：loadMessages 是全表读 + 逐条构造 UiMessage，大会话上要几十毫秒。
     * 它原先跑在主线程，于是 init 里拖住冷启动首帧、switchSession 里卡住切会话。
     *
     * 两道防串台：先 cancel 上一个任务，写回前再校验一次 sessionId。
     * 只靠 cancel 不够——协程取消是协作式的，withContext(IO) 里的查库不会被中断，
     * 快速切换时旧查询仍会跑完，所以必须靠 sessionId 比对把过期结果丢掉。
     *
     * [afterLoad] 在消息写回之后、loading 置回 false 之前执行。需要「加载完再补一条消息」
     * 的调用方（重答）必须走这个回调：直接在外面同步 add 会被这里的 clear() 抹掉。
     */
    fun reload(afterLoad: (() -> Unit)? = null) {
        reloadJob?.cancel()
        val target = sessionId
        loading = true
        reloadJob = scope.launch {
            // 查库和 UiMessage 构造都放 IO：构造是纯计算但量大，没必要占主线程
            val loaded = withContext(Dispatchers.IO) {
                // 原文全量读出来给界面看（一条不删）；摘要与水位线另外读，只用来在顶部画分界卡
                val raw = repo.loadMessages(target)
                val (upto, dg) = repo.compactState(target)
                // 多版回答：按「提问消息主键」查备选版时间，再折算成界面用的提问序号
                val varTimes = repo.variantTimes(target)
                Loaded(
                    ui = raw.mapNotNull { it.toUiMessage() },
                    upto = upto,
                    digest = dg,
                    archived = if (upto <= 0) 0 else raw.count { it.id in 1..upto },
                    variantPos = dev.jishu.agent.core.AnswerVariants.positionsByOrdinal(raw, varTimes),
                )
            }
            withContext(Dispatchers.Main) {
                if (sessionId != target) return@withContext
                replaceMessages(loaded.ui)
                setCompact(loaded.upto, loaded.digest, loaded.archived)
                updateVariantPos(loaded.variantPos)
                loading = false
                afterLoad?.invoke()
            }
            // 会话切换是天然的停顿点：顺手把 WAL 归并回主库并截断。
            // 放 IO 协程尾部、不阻塞上面的界面刷新，失败也不过是 WAL 多留一会儿。
            runCatching { withContext(Dispatchers.IO) { repo.checkpointWal() } }
        }
        reloadTasks()
    }

    /** 只重读任务表：工具改了任务就调它，不必重读整段消息历史 */
    /**
     * 刷新任务面板。
     *
     * 同样异步：它有 6 个调用点，其中 handleEvent 里那个是每次 task_* 工具执行完就调一次，
     * 主线程同步查库会在工具密集的轮次里反复插入卡顿。
     * 与 reload() 一样靠 sessionId 比对丢弃过期结果。
     */
    fun reloadTasks() {
        tasksJob?.cancel()
        val target = sessionId
        tasksJob = scope.launch {
            val ts = withContext(Dispatchers.IO) { repo.listTasks(target) }
            withContext(Dispatchers.Main) {
                if (sessionId != target) return@withContext
                tasks.clear()
                tasks.addAll(ts)
            }
        }
    }

    /**
     * 取消任务：先掐断正在跑的 Agent 协程（busy 由 send 的 finally 复位），
     * 再把「进行中」的步骤标成失败并注明是用户取消 —— 否则用户会看到一步永远卡在 running。
     */
    fun cancelTask(taskId: Long) {
        val task = tasks.firstOrNull { it.id == taskId } ?: return
        jobProvider()?.cancel()
        val now = System.currentTimeMillis()
        val updated = task.steps.map { s ->
            if (s.state == StepState.RUNNING) {
                s.copy(state = StepState.FAILED, finishedAt = now, detail = "用户手动取消")
            } else s
        }
        repo.updateTaskSteps(taskId, updated)
        reloadTasks()
        shellProvider().notice = "已取消任务《${task.title}》"
    }

    /**
     * 重试任务的失败步骤：不是改个状态图标，而是给 Agent 发一条明确指令让它真去重做。
     * Agent 忙的时候发不出去（send 自己会挡），所以只在空闲时可用。
     */
    fun retryTask(taskId: Long) {
        val task = tasks.firstOrNull { it.id == taskId } ?: return
        val failed = task.steps.withIndex().filter { it.value.state == StepState.FAILED }
        if (failed.isEmpty()) { shellProvider().notice = "这个任务没有失败的步骤"; return }
        if (turnBusyProvider()) { shellProvider().notice = "Agent 正在忙，等它停下再重试"; return }
        val list = failed.joinToString("\n") { (i, s) -> "${i + 1}. ${s.title}" }
        sendMessage(
            "重试任务《${task.title}》（#${task.id}）里失败的步骤：\n$list\n" +
                "请重新执行这些步骤，每步做完或失败都用 task_update 更新状态，并写清结果或原因。"
        )
    }

    /** 一键清空历史任务：只清「全部步骤都有结论」的，未完成的待办不动 */
    fun clearFinishedTasks() {
        val target = sessionId
        scope.launch {
            val n = withContext(Dispatchers.IO) { repo.deleteFinishedTasks(target) }
            if (sessionId != target) return@launch
            reloadTasks()
            shellProvider().notice = if (n == 0) "没有可清理的历史任务" else "已清理 $n 个已完成任务"
        }
    }

    /** 删除任务：DB 和内存一起清，UI 立刻少一张卡 */
    fun deleteTask(taskId: Long) {
        val task = tasks.firstOrNull { it.id == taskId }
        repo.deleteTask(taskId)
        reloadTasks()
        shellProvider().notice = task?.let { "已删除任务《${it.title}》" } ?: "已删除任务"
    }

    /**
     * 手动添加「未来任务」：只有标题、没有任何步骤。
     *
     * 借鉴 CodeForge 的任务面板：用户能先把想做的事记下来，不必等 Agent 开工。
     * 因为 TaskItem.finished 要求 total > 0，空步骤的任务会一直待在「未来任务」Tab；
     * 等模型后续用 task_update 补上步骤，它自动流转到「当前任务」。
     */
    fun addFutureTask(title: String) {
        val t = title.trim()
        if (t.isBlank()) { shellProvider().notice = "任务标题不能为空"; return }
        scope.launch {
            withContext(Dispatchers.IO) { repo.createTask(sessionId, t, emptyList()) }
            reloadTasks()
            shellProvider().notice = "已添加未来任务《$t》"
        }
    }

    /**
     * 步骤级手动改状态：模型卡住时用户能自己把这步标完成/失败/重做。
     * 只动本地状态不动 Agent 协程 —— 改状态是用户在纠正记录，不该顺手再发起一轮请求。
     */
    fun setStepState(taskId: Long, index: Int, state: StepState) {
        val task = tasks.firstOrNull { it.id == taskId } ?: return
        val detail = when (state) {
            StepState.DONE -> "用户手动标记完成"
            StepState.FAILED -> "用户手动标记失败"
            else -> null
        }
        // applyStepUpdate 收 1-based 序号，顺手处理好 startedAt/finishedAt
        val updated = TaskLogic.applyStepUpdate(task.steps, index + 1, state, detail) ?: return
        repo.updateTaskSteps(taskId, updated)
        reloadTasks()
        shellProvider().notice = "已把第 ${index + 1} 步标记为${state.label}"
    }
}

/**
 * 持久化消息 → 界面消息。返回 null 表示这条不该显示。
 *
 * 空内容的助手消息要丢掉：工具轮次里经常出现 content 为空的 assistant 占位，
 * 渲染出来就是一个空白气泡。
 */
private fun ChatMessage.toUiMessage(): UiMessage? = when (role) {
    /*
     * 引擎注入的「看图」消息（截图 / 生图产物）不渲染成用户气泡。
     *
     * 这类消息是引擎为了把画面交给视觉模型而自动写进库里的一条 Role.USER：
     * 它没有用户真正说过的话，但重启后 reload → toUiMessage 会把库里每一行都重放，
     * 于是屏幕上冒出一个绿色气泡说「这是刚才截取的屏幕画面」——用户看着就像自己发的。
     * 现场反馈「退出再打开就自动出现一条不是我发的消息」正是这个。
     *
     * 直接丢弃：模型侧的那条消息仍在库里、仍会进上下文，只是不在界面上冒充用户发言。
     * 图本身由工具结果卡里的 MediaArtifact 展示，用户在正好需要的位置还能看到。
     */
    Role.USER -> if (dev.jishu.agent.core.isInjectedImageNote(content)) null
    else UiMessage(Role.USER, content, images = images, files = files, dbId = id, createdAt = createdAt)
    /*
     * 助手消息的取舍：**正文或思考任一非空就留下**。
     *
     * 旧条件是「正文为空就丢」，可调工具的中间轮几乎都是「只有思考 + tool_calls、
     * 正文为空」（库里 2997 条助手消息中 1539 条如此）。它们被整条丢弃后，
     * 重进会话就再也看不到那一轮的思考——用户看到的「有时候没有思考记录」就是它。
     * 两者都空的才算空占位（纯工具轮次），仍然丢掉，否则会渲染成空白行。
     */
    Role.ASSISTANT -> if (content.isBlank() && reasoning.isBlank()) null
    else UiMessage(
        Role.ASSISTANT, content, reasoning = reasoning, reasoningMs = reasoningMs,
        dbId = id, createdAt = createdAt, model = model,
        promptTokens = promptTokens, completionTokens = completionTokens,
        cachedTokens = cachedTokens, genMs = genMs,
    )
    Role.TOOL -> UiMessage(Role.TOOL, content, toolName = toolName, toolOk = toolOk, ms = ms, dbId = id, createdAt = createdAt)
    // 库里可能残留旧版本压缩写入的 SYSTEM 摘要行（v13 及以前是插进消息流的）。
    // 新版本摘要存在 sessions.compact_digest 上、不进消息流，但旧数据不能被当成
    // 「看不见的空白」吞掉——照常渲染成摘要卡片，用户至少知道这里曾经压过一次。
    Role.SYSTEM -> UiMessage(Role.SYSTEM, content)
    else -> null
}

/**
 * 一次会话加载的产物：全量原文（给界面）+ 压缩状态（给顶部摘要卡）。
 *
 * 为什么打成一个类：这两份数据必须来自同一次查库，
 * 否则「界面已刷新、摘要水位还是旧的」会让分界线画错位置。
 */
private data class Loaded(
    val ui: List<UiMessage>,
    val upto: Long,
    val digest: String,
    val archived: Int,
    /** 多版回答位置：userOrdinal → (当前第几版, 总版数)。单版的提问不在表里 */
    val variantPos: Map<Int, Pair<Int, Int>> = emptyMap(),
)
