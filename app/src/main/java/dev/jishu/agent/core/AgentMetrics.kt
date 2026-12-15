package dev.jishu.agent.core

/**
 * Agent 评测核心（纯 JVM，无 Android / org.json 依赖，可直接单测）。
 *
 * 为什么需要它：机枢有 28 个单测覆盖纯逻辑，但「这一版 Agent 到底跑得怎么样」
 * 一直没有量化口径——工具成功率、任务完成率、平均轮次、token 效率、压缩率，
 * 全靠翻 engine.log 肉眼数。评测核心把这些做成可重复计算的指标：
 *
 *   1) 从 engine.log 解析（事后复盘，不侵入运行主流程）；
 *   2) 从会话数据直接算（单测里构造 ChatMessage / TaskItem 验证口径）。
 *
 * 设计约束：
 *  - 不碰 Android、不碰 org.json（JVM 单测里 org.json 是 Stub，一调用就崩）；
 *  - 解析失败一律返回 null，绝不抛异常——engine.log 是给人看的文件，
 *    可能被人手工编辑、被截断、混入别的行，评测器不能因此崩掉；
 *  - 所有比率 0..1，分母为 0 时返回 0，不做 NaN/Infinity。
 */

/** 一条从 engine.log 解析出的结构化事件。raw 保留原始行，便于报表里追溯。 */
data class EvalEvent(
    var kind: Kind,
    var iteration: Int = 0,
    var session: String = "",
    var tool: String = "",
    var ok: Boolean = true,
    var ms: Long = 0,
    var outLen: Int = 0,
    var promptTokens: Int = 0,
    var cachedTokens: Int = 0,
    var historyBefore: Int = 0,
    var historyAfter: Int = 0,
    var contentLen: Int = 0,
    var reason: String = "",
    var raw: String = "",
) {
    enum class Kind {
        RUN_START, RUN_END, ITER_START,
        TOOL_START, TOOL_END, TOOL_BLOCKED,
        COMPACT, STREAM_USAGE, STREAM_END, STREAM_FAILURE,
        BREAK, OTHER,
    }
}

/** engine.log 行格式：`HH:mm:ss.SSS [tag][thread] msg` */
private val LOG_LINE = Regex("""^\d{2}:\d{2}:\d{2}\.\d{3} \[([^\]]+)\]\[[^\]]+\] (.*)$""")

/** 从 `k=v` 里取整数；取不到返回默认。 */
private fun intOf(s: String, key: String, def: Int = 0): Int {
    val needle = "$key="
    val i = s.indexOf(needle)
    if (i < 0) return def
    val start = i + needle.length
    var end = start
    while (end < s.length && (s[end].isDigit() || (s[end] == '-' && end == start))) end++
    return if (end == start) def else s.substring(start, end).toIntOrNull() ?: def
}

private fun longOf(s: String, key: String, def: Long = 0L): Long {
    val needle = "$key="
    val i = s.indexOf(needle)
    if (i < 0) return def
    val start = i + needle.length
    var end = start
    while (end < s.length && s[end].isDigit()) end++
    return if (end == start) def else s.substring(start, end).toLongOrNull() ?: def
}

/** 取 `key=VALUE` 的字符串值，到空格为止。 */
private fun strOf(s: String, key: String): String {
    val needle = "$key="
    val i = s.indexOf(needle)
    if (i < 0) return ""
    val start = i + needle.length
    val end = s.indexOf(' ', start).let { if (it < 0) s.length else it }
    return s.substring(start, end)
}

/**
 * 解析一行 engine.log。不是 engine.log 行、或内容不认识 → 返回 null。
 * 注意 ALLOW 的日志也可能带 `ok=true` 这类字段，解析只认 tag + 前缀，
 * 不会把无关行误判成工具事件。
 */
fun parseEngineLogLine(line: String): EvalEvent? {
    val m = LOG_LINE.matchEntire(line) ?: return null
    val tag = m.groupValues[1]
    val msg = m.groupValues[2]
    val iter = intOf(msg, "iter")
    fun ev(kind: EvalEvent.Kind, b: EvalEvent.() -> Unit = {}) =
        EvalEvent(kind = kind, iteration = iter, raw = line).apply(b)

    return when {
        tag == "run" && msg.startsWith("start ") ->
            ev(EvalEvent.Kind.RUN_START) { session = strOf(msg, "session") }

        tag == "run" && msg.startsWith("end ") ->
            ev(EvalEvent.Kind.RUN_END) {
                session = strOf(msg, "session")
                iteration = intOf(msg, "iterations")
            }

        tag == "run" && msg.contains(" start") && msg.startsWith("iter=") ->
            ev(EvalEvent.Kind.ITER_START)

        tag == "run" && msg.startsWith("break ") ->
            ev(EvalEvent.Kind.BREAK) { reason = msg.removePrefix("break ").substringBefore(" iter=") }

        tag == "run" && msg.contains("history ") && msg.contains("->") ->
            ev(EvalEvent.Kind.COMPACT) {
                // `history 123->45`：箭头后的数字单独取
                val hist = msg.substringAfter("history ").trimStart()
                val arrow = hist.indexOf("->")
                if (arrow > 0) {
                    historyBefore = hist.substring(0, arrow).trim().toIntOrNull() ?: 0
                    historyAfter = hist.substring(arrow + 2).takeWhile { it.isDigit() }.toIntOrNull() ?: 0
                }
            }

        tag == "tool" && msg.contains(" start ") ->
            ev(EvalEvent.Kind.TOOL_START) { tool = msg.substringAfter(" start ").substringBefore(" (") }

        tag == "tool" && msg.contains(" end ") ->
            ev(EvalEvent.Kind.TOOL_END) {
                val tail = msg.substringAfter(" end ")
                tool = tail.substringBefore(' ')
                ok = msg.contains("ok=true")
                ms = longOf(msg, "ms")
                outLen = intOf(msg, "outLen")
            }

        tag == "tool" && msg.contains(" blocked ") ->
            ev(EvalEvent.Kind.TOOL_BLOCKED) {
                tool = msg.substringAfter(" blocked ").substringBefore(" (")
                reason = if (msg.contains("repeat-fail")) "repeat-fail" else "other"
            }

        tag == "stream" && msg.contains(" usage ") ->
            ev(EvalEvent.Kind.STREAM_USAGE) {
                promptTokens = intOf(msg, "prompt")
                cachedTokens = intOf(msg, "cached")
            }

        tag == "stream" && msg.contains(" FAILURE") ->
            ev(EvalEvent.Kind.STREAM_FAILURE) { reason = msg.substringAfter("FAILURE").trim() }

        tag == "stream" && msg.contains(" end ") ->
            ev(EvalEvent.Kind.STREAM_END) {
                ok = !msg.contains("failure=true")
                contentLen = intOf(msg, "contentLen")
            }

        else -> null
    }
}

/** 解析整个 engine.log 文本，跳过所有非事件行。 */
fun parseEngineLog(text: String): List<EvalEvent> =
    text.lineSequence().mapNotNull { parseEngineLogLine(it) }.toList()

/** 汇总指标。所有比率 0..1。 */
data class MetricsReport(
    val runs: Int = 0,
    val finishedRuns: Int = 0,
    val iterations: Int = 0,
    val toolCalls: Int = 0,
    val toolSuccess: Int = 0,
    val toolBlocked: Int = 0,
    val streamFailures: Int = 0,
    val promptTokens: Int = 0,
    val cachedTokens: Int = 0,
    val compacts: Int = 0,
    val charsBeforeCompact: Int = 0,
    val charsAfterCompact: Int = 0,
    val breakReasons: Map<String, Int> = emptyMap(),
    val taskTotal: Int = 0,
    val taskFinished: Int = 0,
    val taskFailed: Int = 0,
) {
    val toolSuccessRate: Double get() = ratio(toolSuccess, toolCalls)
    val cacheHitRate: Double get() = ratio(cachedTokens, promptTokens)
    val taskFinishRate: Double get() = ratio(taskFinished, taskTotal)
    val avgIterationsPerRun: Double get() = ratio(iterations, finishedRuns)
    /** 压缩率 = 压掉的字符 / 压缩前字符。0 表示没有压缩数据。 */
    val compactRate: Double get() = ratio(charsBeforeCompact - charsAfterCompact, charsBeforeCompact)

    /** 给人看的报表，可直接贴进评审或日志。 */
    fun format(): String = buildString {
        appendLine("Agent 评测报告")
        appendLine("  运行: $runs 次（正常结束 $finishedRuns）")
        if (finishedRuns > 0) appendLine("  平均轮次: %.2f".format(avgIterationsPerRun))
        appendLine("  工具: $toolCalls 次，成功 $toolSuccess（%.1f%%），拦截 $toolBlocked".format(toolSuccessRate * 100))
        appendLine("  流式失败: $streamFailures 次")
        if (promptTokens > 0) appendLine("  Token: prompt $promptTokens，缓存命中 %.1f%%".format(cacheHitRate * 100))
        if (compacts > 0) appendLine("  压缩: $compacts 次，%.1f%% 字符被归档".format(compactRate * 100))
        if (taskTotal > 0) {
            appendLine("  任务: $taskTotal 个，完成 $taskFinished（%.1f%%），含失败 $taskFailed".format(taskFinishRate * 100))
        }
        if (breakReasons.isNotEmpty()) {
            appendLine("  退出原因: " + breakReasons.entries.sortedByDescending { it.value }
                .joinToString(", ") { "${it.key}=${it.value}" })
        }
    }
}

private fun ratio(num: Int, den: Int): Double = if (den <= 0) 0.0 else num.toDouble() / den

/** 从 engine.log 事件聚合指标。 */
fun evaluateLogEvents(events: List<EvalEvent>): MetricsReport {
    var runs = 0
    var finished = 0
    var iterations = 0
    var toolCalls = 0
    var toolSuccess = 0
    var toolBlocked = 0
    var streamFailures = 0
    var prompt = 0
    var cached = 0
    var compacts = 0
    var before = 0
    var after = 0
    val breaks = mutableMapOf<String, Int>()
    for (e in events) {
        when (e.kind) {
            EvalEvent.Kind.RUN_START -> runs++
            EvalEvent.Kind.RUN_END -> { finished++; iterations += e.iteration }
            EvalEvent.Kind.TOOL_END -> { toolCalls++; if (e.ok) toolSuccess++ }
            EvalEvent.Kind.TOOL_BLOCKED -> toolBlocked++
            EvalEvent.Kind.STREAM_FAILURE -> streamFailures++
            EvalEvent.Kind.STREAM_USAGE -> { prompt += e.promptTokens; cached += e.cachedTokens }
            EvalEvent.Kind.COMPACT -> { compacts++; before += e.historyBefore; after += e.historyAfter }
            EvalEvent.Kind.BREAK -> breaks[e.reason] = (breaks[e.reason] ?: 0) + 1
            else -> {}
        }
    }
    return MetricsReport(
        runs = runs, finishedRuns = finished, iterations = iterations,
        toolCalls = toolCalls, toolSuccess = toolSuccess, toolBlocked = toolBlocked,
        streamFailures = streamFailures, promptTokens = prompt, cachedTokens = cached,
        compacts = compacts, charsBeforeCompact = before, charsAfterCompact = after,
        breakReasons = breaks,
    )
}

/** 便捷入口：直接吃 engine.log 全文。 */
fun evaluateEngineLog(text: String): MetricsReport = evaluateLogEvents(parseEngineLog(text))

/**
 * 从会话数据直接算指标（不依赖日志）。
 *
 * 口径说明：
 *  - 一轮 = 一条带 toolCalls 的 ASSISTANT 消息（模型发起工具调用即算一轮）；
 *  - 工具成功率取 TOOL 消息的 toolOk 字段（持久化过，重开会话也不丢）；
 *  - token 用 UsageSnapshot 的累计值；
 *  - 审批 / 压缩的时序细节日志里才有，这里只合并任务维度。
 */
fun evaluateSession(
    messages: List<ChatMessage>,
    tasks: List<TaskItem>,
    usage: UsageSnapshot,
): MetricsReport {
    val toolMsgs = messages.filter { it.role == Role.TOOL }
    return MetricsReport(
        runs = 0,
        finishedRuns = 0,
        iterations = messages.count { it.role == Role.ASSISTANT && it.toolCalls.isNotEmpty() },
        toolCalls = toolMsgs.size,
        toolSuccess = toolMsgs.count { it.toolOk },
        promptTokens = usage.promptTokens.toInt(),
        cachedTokens = usage.cachedTokens.toInt(),
        taskTotal = tasks.size,
        taskFinished = tasks.count { it.finished && it.failedCount == 0 },
        taskFailed = tasks.count { it.finished && it.failedCount > 0 },
    )
}
