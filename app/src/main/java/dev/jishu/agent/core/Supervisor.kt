package dev.jishu.agent.core

/**
 * 第一层 · 规则监督器（零成本、确定性、纯本地）。
 *
 * 不调任何模型，只在 AgentEngine 工具循环里观测每次工具调用的
 * 「名字 + 关键参数 + 成败」，用确定性规则识别长任务里最常见的几类跑偏：
 *   - STUCK        同一工具 + 同样关键参数连续失败 N 次（死磕重试）
 *   - BUILD_FAIL    build_apk 连续失败 N 次（构建连败，最烧 token 的一类）
 *   - NO_PROGRESS   连续 N 次工具调用都没更新 task/note（闷头乱撞、不落进度）
 *   - CONTEXT_FULL  上下文估算 token 逼近上限（该先总结落 note 再继续）
 *
 * 命中后由 AgentEngine 按 [actionFor] 决定干预强度：软提醒（注入一条监督消息后继续）
 * 或硬暂停（停下问用户）。第二层「专家精判」只在规则触发疑似跑偏时才介入，
 * 所以这里是整套监督里唯一零成本、也最该优先做的一层。
 *
 * 设计约束：纯逻辑 + 可变观测状态，不碰 Android、不碰协程、不依赖 Message/history
 * 结构（上下文 token 由调用方算好传入），方便单测。每个会话一个实例
 * （AgentEngine.run 内创建），跨轮次累积观测。
 */
class Supervisor(private val cfg: Config = Config()) {

    /** 监督阈值（Prefs 灌入；默认值保守，宁少勿扰）。 */
    data class Config(
        /** 同工具 + 同关键参数连续失败这么多次 → STUCK。 */
        val stuckLimit: Int = 3,
        /** 连续这么多次工具调用没碰 task/note → NO_PROGRESS。 */
        val noProgressLimit: Int = 6,
        /** build_apk 连续失败这么多次 → BUILD_FAIL。 */
        val buildFailLimit: Int = 2,
        /** 上下文估算 token 达上限的这个比例 → CONTEXT_FULL 预警。 */
        val contextWarnRatio: Float = 0.85f,
    )

    /** 命中的跑偏信号。 */
    enum class Signal { STUCK, BUILD_FAIL, NO_PROGRESS, CONTEXT_FULL }

    /** 干预强度：软提醒（注入监督消息后继续）或硬暂停（停下交用户）。 */
    enum class Action { REMIND, PAUSE }

    // ---- 跨轮次观测状态（每个会话累积）----
    private var lastFailKey: String? = null   // 上一次失败的 (工具名#关键参数)
    private var stuckCount = 0                 // 当前连续失败次数
    private var sinceProgress = 0              // 距上次更新 task/note 的调用数
    private var buildFailCount = 0             // build_apk 连续失败次数
    private var contextWarned = false          // 上下文预警已报过一次（降下来才重置）

    /**
     * 记一次工具调用结果，返回本次命中的跑偏信号（无则 null）。
     *
     * 同一信号报一次后重置对应计数，避免每轮刷屏；若跑偏持续，会隔一个阈值周期
     * 再次提醒（死磕 / 构建连败这类会周期性复报，直到用户介入或路线改变）。
     *
     * @param toolName      工具名（如 build_apk / task_update / note）
     * @param keyArg        关键参数（文件路径 / 命令等身份参数，由调用方提取；空串表示该工具无稳定身份）
     * @param ok            本次调用是否成功
     * @param contextTokens 当前上下文估算 token（调用方用 estimateTokens 算好传入）
     * @param contextLimit  上下文 token 上限（prefs.contextLimit）
     */
    fun observe(
        toolName: String,
        keyArg: String,
        ok: Boolean,
        contextTokens: Int,
        contextLimit: Int,
    ): Signal? {
        // 死磕：同工具 + 同关键参数，失败才累计；成功即清零
        val key = "$toolName#$keyArg"
        if (!ok) {
            stuckCount = if (key == lastFailKey) stuckCount + 1 else 1
            lastFailKey = key
        } else {
            stuckCount = 0
            lastFailKey = null
        }
        // 进度：只有 task_* / note 这类「落进度」工具算数，其余都累计
        sinceProgress = if (isProgressTool(toolName)) 0 else sinceProgress + 1
        // 构建连败：仅 build_apk 失败累计，成功即清零
        buildFailCount = if (toolName == BUILD_TOOL && !ok) buildFailCount + 1 else 0
        // 上下文预警：超占比记一次，降下来才允许再报
        val contextHigh = contextLimit > 0 &&
            contextTokens >= (contextLimit * cfg.contextWarnRatio).toInt()
        if (!contextHigh) contextWarned = false

        val sig = when {
            stuckCount >= cfg.stuckLimit -> Signal.STUCK
            buildFailCount >= cfg.buildFailLimit -> Signal.BUILD_FAIL
            sinceProgress >= cfg.noProgressLimit -> Signal.NO_PROGRESS
            contextHigh && !contextWarned -> Signal.CONTEXT_FULL
            else -> null
        }
        // 报一次后重置对应计数 / 标志，避免刷屏
        when (sig) {
            Signal.STUCK -> stuckCount = 0
            Signal.BUILD_FAIL -> buildFailCount = 0
            Signal.NO_PROGRESS -> sinceProgress = 0
            Signal.CONTEXT_FULL -> contextWarned = true
            null -> {}
        }
        return sig
    }

    /** 信号 → 干预强度。死磕 / 构建连败代价高，直接暂停；其余软提醒。 */
    fun actionFor(s: Signal): Action = when (s) {
        Signal.STUCK, Signal.BUILD_FAIL -> Action.PAUSE
        Signal.NO_PROGRESS, Signal.CONTEXT_FULL -> Action.REMIND
    }

    /** 给人看的一句话（软提醒注入 / 暂停原因共用）。 */
    fun messageFor(s: Signal): String = when (s) {
        Signal.STUCK ->
            "你已用同一工具、同样参数连续失败多次，像是在死磕。停下来换一种思路，或直接问用户，别原样无限重试。"
        Signal.BUILD_FAIL ->
            "构建已连续失败多次。别再原样重试，先读报错、定位根因，必要时问用户。"
        Signal.NO_PROGRESS ->
            "已经连续多次工具调用没有更新 task/note 进度了。对照最初目标确认没跑偏，并把当前结论落到 note。"
        Signal.CONTEXT_FULL ->
            "上下文快要满了。先把关键结论落到 note 再继续，避免被压缩后丢失目标。"
    }

    /** 新会话 / 用户手动清空时重置全部观测状态。 */
    fun reset() {
        lastFailKey = null
        stuckCount = 0
        sinceProgress = 0
        buildFailCount = 0
        contextWarned = false
    }

    /** task_* / note 这类「落进度」工具。 */
    private fun isProgressTool(name: String): Boolean =
        name == "note" || name.startsWith("task_")

    companion object {
        /** 构建工具名（与 ToolRegistry 注册名保持一致；如改名只需改这里）。 */
        const val BUILD_TOOL = "build_apk"
    }
}
