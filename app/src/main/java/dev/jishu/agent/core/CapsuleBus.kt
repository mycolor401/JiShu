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
 *   AgentEngine 的事件（AppState.handleEvent）/ 工具内部进度 → [begin]/[update]/[end]
 *     → 监听者（悬浮胶囊视图、前台服务通知）各自渲染
 * 监听者只负责「把当前状态画出来」，不做任何业务判断。
 *
 * 支持多个监听者：胶囊窗和通知栏是两套渲染，都要响应同一份状态。
 *
 * 线程模型：所有回调都切到主线程（WindowManager 与通知都要求），
 * 调用方（工具协程）可能在任意线程，外部不用关心。
 */
object CapsuleBus {

    /** 胶囊当前要显示的内容。title 空 = 没有任务。 */
    data class State(
        val title: String = "",
        val detail: String = "",
        /** 迭代进度：0..1；<0 表示不确定进度（转圈） */
        val progress: Float = -1f,
        val startedAt: Long = 0L,
        val busy: Boolean = false,
    ) {
        val active: Boolean get() = busy && title.isNotBlank()
    }

    /** 渲染侧监听（悬浮胶囊 / 前台服务通知）。 */
    interface Listener {
        fun onState(s: State)
        /** 应用是否在前台：前台时不显示悬浮胶囊（用户在机枢里已经能看到进度条） */
        fun onForeground(fg: Boolean) {}
    }

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var state = State()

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

    /** 一轮任务开始：复位进度与计时。 */
    fun begin(title: String, detail: String = "") {
        publish(State(title = title, detail = detail, progress = -1f, startedAt = System.currentTimeMillis(), busy = true))
    }

    /**
     * 任务进行中更新。
     *
     * @param progress 0..1 的确定性进度；传 -1 表示不确定（转圈）
     */
    fun update(title: String? = null, detail: String? = null, progress: Float? = null) {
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

    /** 一轮任务结束：立刻通知渲染侧收胶囊 / 复位通知。 */
    fun end() {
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

    private fun publish(s: State) {
        state = s
        main.post { listeners.forEach { l -> runCatching { l.onState(s) } } }
    }
}
