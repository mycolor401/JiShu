package dev.jishu.agent.core

import android.os.Handler
import android.os.Looper

/**
 * 悬浮胶囊 / 状态栏进度的状态总线。
 *
 * 为什么不用 Compose / LiveData：胶囊属于「应用不在前台时也要显示」的界面，
 * 它挂在 WindowManager 上、生命周期跟随前台服务，跟 Activity 的组合树没有关系。
 * 用 Compose 就得为一个浮窗再起一套 ComposeView + 生命周期，代价远大于收益。
 *
 * 数据流是单向的：
 *   AgentEngine 的事件（AppState.handleEvent）/ 工具内部进度 → [begin]/[update]/[stepXxx]/[end]
 *     → 监听者（悬浮胶囊视图、前台服务通知）各自渲染
 * 监听者只负责「把当前状态画出来」，不做任何业务判断。
 *
 * 支持多个监听者：胶囊窗和通知栏是两套渲染，都要响应同一份状态。
 *
 * 线程模型：所有回调都切到主线程（WindowManager 与通知都要求），
 * 调用方（工具协程）可能在任意线程，外部不用关心。
 */
object CapsuleBus {

    /**
     * 一条工作步骤：卡片里画成一行「✓ 跑命令  30s」。
     *
     * 为什么要有它：原先 State 里只有一个 detail 字符串，
     * 用户切出去后只能看到「当前在做什么」这一句，看不到「已经做完哪几步、还剩几步」。
     * 步骤流才能表达「实时进展」，一句话不能。
     */
    data class Step(
        /** 步骤名，行首显示；同一批并行工具可能重名，匹配时取最后一个 RUNNING */
        val name: String,
        /** [PENDING] / [RUNNING] / [DONE] / [FAILED] */
        val state: Int = PENDING,
        /** 行尾明细：参数摘要、耗时、百分比 */
        val detail: String = "",
        val startedAt: Long = 0L,
        val endedAt: Long = 0L,
    ) {
        /** 执行耗时；未结束或未开始返回 0 */
        val ms: Long get() = if (startedAt > 0 && endedAt > startedAt) endedAt - startedAt else 0L

        companion object {
            const val PENDING = 0
            const val RUNNING = 1
            const val DONE = 2
            const val FAILED = 3
        }
    }

    /** 胶囊当前要显示的内容。title 空 = 没有任务。 */
    data class State(
        val title: String = "",
        val detail: String = "",
        /** 迭代进度：0..1；<0 表示不确定进度（转圈） */
        val progress: Float = -1f,
        val startedAt: Long = 0L,
        val busy: Boolean = false,
        /** 当前任务的步骤流（只保留最近 [MAX_STEPS] 条） */
        val steps: List<Step> = emptyList(),
        /** 本轮累计 token（估算值）；-1 = 未知 */
        val tokens: Int = -1,
        /** 本轮已完成的工具调用数；-1 = 未知 */
        val tools: Int = -1,
    ) {
        val active: Boolean get() = busy && title.isNotBlank()

        /** 已完成 / 失败的步骤数：卡片底栏「3/5 步」用 */
        val doneSteps: Int get() = steps.count { it.state == Step.DONE || it.state == Step.FAILED }
    }

    /** 渲染侧监听（悬浮胶囊 / 前台服务通知）。 */
    interface Listener {
        fun onState(s: State)
        /** 应用是否在前台：前台时不显示悬浮胶囊（用户在机枢里已经能看到进度条） */
        fun onForeground(fg: Boolean) {}
    }

    /** 步骤流上限：再多卡片也放不下，保留最近若干条即可。 */
    private const val MAX_STEPS = 12

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var state = State()

    /**
     * 读-改-写互斥锁：并行工具在不同线程同时 push/finish/update，
     * 不加锁会互相覆盖（丢步骤），甚至在 end() 之后把已结束的胶囊写活。
     * 所有状态变更入口都走它；监听回调只 post 到主线程、不在锁内执行，不会死锁。
     * synchronized 可重入，ensureStep 内部调 pushStep 没问题。
     */
    private val lock = Any()

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<Listener>()

    @Volatile
    private var foreground = false

    /** 用户开关：设置里关掉后即使有任务也不弹。 */
    @Volatile
    var enabled: Boolean = true

    fun state(): State = state

    fun addListener(l: Listener) {
        if (listeners.none { it === l }) listeners.add(l)
        val s = state
        val fg = foreground
        main.post { l.onState(s); l.onForeground(fg) }
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    /** 兼容旧调用：等价于唯一监听者（先清空再挂）。 */
    fun attach(l: Listener?) {
        listeners.clear()
        if (l != null) addListener(l)
    }

    /**
     * 一轮任务开始：复位进度、计时与步骤流。
     *
     * @param steps 初始步骤（通常是一条「思考中」）；不传就是空列表，等 [pushStep] 往上加
     */
    fun begin(title: String, detail: String = "", steps: List<Step> = emptyList()): Unit = synchronized(lock) {
        publish(
            State(
                title = title,
                detail = detail,
                progress = -1f,
                startedAt = System.currentTimeMillis(),
                busy = true,
                steps = steps.takeLast(MAX_STEPS),
            )
        )
    }

    /**
     * 任务进行中更新。
     *
     * @param progress 0..1 的确定性进度；传 -1 表示不确定（转圈）
     */
    fun update(title: String? = null, detail: String? = null, progress: Float? = null): Unit = synchronized(lock) {
        val cur = state
        if (!cur.busy) return
        publish(
            cur.copy(
                title = title ?: cur.title,
                detail = detail ?: cur.detail,
                progress = progress ?: cur.progress,
            )
        )
    }

    /* ---------------- 步骤流 ---------------- */

    /**
     * 追加一条「进行中」步骤；若最近一条同名步骤仍挂在 RUNNING，则不动。
     *
     * 专给「思考中」这类可重复出现的阶段用：AgentEvent.Progress 在每一轮的循环头
     * 都会推一次，直接 pushStep 会在卡片上堆出一排「思考中」。
     */
    fun ensureStep(name: String, detail: String = ""): Unit = synchronized(lock) {
        val cur = state
        if (!cur.busy) return
        val last = cur.steps.lastOrNull()
        if (last != null && last.name == name && last.state == Step.RUNNING) return
        pushStep(name, detail)
    }

    /** 追加一条「进行中」步骤（如某个工具开始执行）。 */
    fun pushStep(name: String, detail: String = ""): Unit = synchronized(lock) {
        val cur = state
        if (!cur.busy) return
        val step = Step(
            name = name,
            state = Step.RUNNING,
            detail = detail.take(40),
            startedAt = System.currentTimeMillis(),
        )
        publish(cur.copy(steps = (cur.steps + step).takeLast(MAX_STEPS)))
    }

    /**
     * 把最近一条同名 RUNNING 步骤标记为完成/失败。
     *
     * 为什么按名字匹配而不是下标：并行批次会先连发 N 条 pushStep，
     * 再按各自完成顺序回报，用下标会把结果记到别人的行上。
     *
     * 为什么**不做**「找不到同名就退而收最近一条 RUNNING」的兜底：
     * 旧版本有这个 fallback，结果 `finishStep("输出回复")` 在模型还没吐字时
     * 把隔壁的「思考中」误标成完成——卡片上出现「✓ 思考中」但模型其实还在想。
     * 漏收尾由 [publish] 里的 closeRunningSteps 统一兜，那里是回合边界，
     * 语义明确，不会错标名字。
     */
    fun finishStep(name: String, ok: Boolean = true, detail: String? = null): Unit = synchronized(lock) {
        val cur = state
        if (!cur.busy || cur.steps.isEmpty()) return
        val idx = cur.steps.indexOfLast { it.state == Step.RUNNING && it.name == name }
        if (idx < 0) return
        val old = cur.steps[idx]
        val now = System.currentTimeMillis()
        val new = old.copy(
            state = if (ok) Step.DONE else Step.FAILED,
            detail = detail ?: run {
                val sec = ((now - old.startedAt) / 1000).coerceAtLeast(0)
                if (sec >= 60) "${sec / 60}m${sec % 60}s" else "${sec}s"
            },
            endedAt = now,
        )
        val list = cur.steps.toMutableList().also { it[idx] = new }
        publish(
            cur.copy(
                steps = list,
                // 失败/完成都算「这个工具交代清楚了」，计数只认完成
                tools = if (ok) (if (cur.tools < 0) 1 else cur.tools + 1) else cur.tools,
            )
        )
    }

    /**
     * 只改某条 RUNNING 步骤的明细，不动状态/名字/时间。
     *
     * 专给「同一阶段的秒数递增」用（生视频轮询每 3~8 秒报一次「等待生成」）：
     * 走 pushStep 会在卡片上堆几十行，走 update(detail=) 又只能写副标题。
     *
     * @return true 表示找到并改了；false 表示没有这条步骤（调用方自行决定是否 pushStep）
     */
    fun updateStepDetail(name: String, detail: String): Boolean = synchronized(lock) {
        val cur = state
        if (!cur.busy || cur.steps.isEmpty()) return false
        val idx = cur.steps.indexOfLast { it.state == Step.RUNNING && it.name == name }
        if (idx < 0) return false
        val old = cur.steps[idx]
        val d = detail.take(40)
        if (old.detail == d) return true
        val list = cur.steps.toMutableList().also { it[idx] = old.copy(detail = d) }
        publish(cur.copy(steps = list))
        return true
    }

    /**
     * 推进到下一阶段：把当前所有 RUNNING 步骤收成完成，再起一条新的。
     *
     * 只给**串行**阶段流用（生图/生视频的 提交 → 等待 → 下载）。
     * 并行批次（多个工具同时跑）不能用它——那会把别人的进行中一并误标为完成。
     */
    fun advanceStep(name: String, detail: String = ""): Unit = synchronized(lock) {
        val cur = state
        if (!cur.busy) return
        val now = System.currentTimeMillis()
        val closed = cur.steps.map {
            if (it.state == Step.RUNNING) it.copy(state = Step.DONE, endedAt = now) else it
        }
        val step = Step(name = name, state = Step.RUNNING, detail = detail.take(40), startedAt = now)
        publish(cur.copy(steps = (closed + step).takeLast(MAX_STEPS)))
    }

    /** 兜底：把还挂在 RUNNING 的步骤全部收尾（回合结束时防止卡片停在「进行中」）。 */
    private fun closeRunningSteps(cur: State): List<Step> {
        if (cur.steps.none { it.state == Step.RUNNING }) return cur.steps
        val now = System.currentTimeMillis()
        return cur.steps.map {
            if (it.state == Step.RUNNING) it.copy(state = Step.DONE, endedAt = now) else it
        }
    }

    /** 计数器：token 估算值与已执行工具数。任一为 null 表示不更新该项。 */
    fun setCounters(tokens: Int? = null, tools: Int? = null): Unit = synchronized(lock) {
        val cur = state
        if (!cur.busy) return
        if (tokens == cur.tokens && tools == cur.tools) return
        publish(cur.copy(tokens = tokens ?: cur.tokens, tools = tools ?: cur.tools))
    }

    /** 一轮任务结束：立刻通知渲染侧收胶囊 / 复位通知。 */
    fun end(): Unit = synchronized(lock) {
        publish(State())
    }

    /**
     * 「停止」按钮的回调。
     *
     * 为什么用回注册而不是让浮窗直接持有 AppState：胶囊挂在 WindowManager 上、
     * 跟 Activity 的组合树无关，强行引用 AppState 会把 UI 状态机和运行时长任务绑在一起，
     * 进程里 AppState 重建后浮窗拿到的就是悬空引用。注册一个幂等闭包最省事。
     */
    @Volatile
    private var stopHook: (() -> Unit)? = null

    fun onStopRequest(hook: (() -> Unit)?) {
        stopHook = hook
    }

    /** 浮窗「停止」按钮调这里。没有注册回调时静默忽略。 */
    fun requestStop() {
        runCatching { stopHook?.invoke() }
    }

    /** 应用前后台切换：前台时胶囊自动收起（用户已在看界面）。 */
    fun setForeground(fg: Boolean) {
        foreground = fg
        main.post { listeners.forEach { it.onForeground(fg) } }
    }

    fun isForeground(): Boolean = foreground

    /** 只在 [lock] 内调用（各变更入口已加锁）。 */
    private fun publish(s: State) {
        // 回合结束前把挂着的 RUNNING 步骤收掉：卡片上永远不该停在一个永远不会变绿的圈
        val out = if (s.busy) s else s.copy(steps = closeRunningSteps(state))
        state = out
        main.post { listeners.forEach { l -> runCatching { l.onState(out) } } }
    }
}
