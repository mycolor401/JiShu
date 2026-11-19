package dev.jishu.agent.core

/**
 * 上下文压缩的**纯策略**（无 Android 依赖，可直接 JVM 单测）。
 *
 * 从 AgentEngine 里抽出来的原因：这段逻辑决定「什么时候压、压掉多少、切点落在哪」，
 * 出错的两个极端都很难靠手点发现——
 *  - 压得太狠：一次把几十轮干活折成摘要，模型对整个任务彻底失忆；
 *  - 压得太轻：每轮都打 FIRE 日志却一条不减，历史涨到端点报 400。
 * 之前这些判断散在 `compactIfNeeded` 里，和 IO、日志、prefs 混在一起，写单测要起 Android 环境。
 * 现在只剩纯计算，[AgentEngine] 那边只负责「拿结果去落库」。
 */

/**
 * 压缩目标量的字符下限（约 8k token）。
 *
 * 压缩阈值只决定「什么时候开始压」，不该决定「压到多薄」。
 * 阈值被填成 8000 时，55% 只有 4400 字——一轮工具调用的输出就能把它填满，
 * 于是每轮都在压缩、每轮都在丢刚刚读到的文件内容与结论，
 * 模型表现为反复重做同一件事。给目标量兜个底，压缩频率不变但每次留够上下文。
 */
const val MIN_COMPACT_TARGET_CHARS = 24_000L

/** 目标量 = 用户阈值 × 55%（留余量，避免每轮贴着上限反复压） */
private const val TARGET_PERCENT_OF_THRESHOLD = 55L

/** 超 token 预算时只压到窗口的 60% */
private const val TARGET_PERCENT_OF_BUDGET = 60L

/**
 * 一条消息在「发给模型」这个口径下占多少字符。
 *
 * 口径必须和 [estimateHistoryTokens] 对齐：体积大头经常是工具参数，
 * 一次 read_multiple_files 就能带上万字符的 arguments。旧代码触发量按
 * content+reasoning+arguments 算，切点目标量却只累加 content.length+64，
 * 两个口径不一致 → 工具参数占大头时目标永远达不到，循环不 break，
 * cut 停在末尾再走兜底切点。实测表现就是两个极端：
 * 连续 15 轮全是 cut=1（每轮只压掉第一条），或一次 cut=121 几乎清空。
 */
fun msgChars(m: ChatMessage): Int =
    m.content.length + m.reasoning.length +
        m.toolCalls.sumOf { it.name.length + it.arguments.length + 16 }

fun historyChars(msgs: List<ChatMessage>): Int = msgs.sumOf { msgChars(it) }

/** 摘要头（未落库的 SYSTEM）判定：它不该被「归档」，而要续写进新摘要 */
fun isDigestHeadMessage(m: ChatMessage): Boolean = m.role == Role.SYSTEM && m.id == 0L

/**
 * 一次压缩决策的结果。[cut] 是模型可见上下文的新切点：
 * `[0, cut)` 归档成摘要，`[cut, size)` 作为原文继续发送。
 */
data class CompactPlan(
    val cut: Int,
    val chars: Long,
    val charThreshold: Long,
    val targetChars: Long,
    val estTokens: Int,
    val overBudget: Boolean,
    val tooManyChars: Boolean,
)

/**
 * 判断这一轮要不要压缩，要压的话切在哪。
 *
 * 两条触发线：
 *  1) 字符阈值（老的用户可调口径，保持兼容）；
 *  2) token 预算 —— 把「历史 + 系统提示 + 工具定义」粗估一遍，
 *     超过上下文窗口的 85% 就先压缩，而不是让端点直接回 400 context_length_exceeded。
 *
 * 触发线用 [effectiveCompactThreshold] 抬到目标量之上：目标量有下限，
 * 阈值填得太小时「超阈值就压」会退化成压完仍越线，于是每轮都压、
 * 每轮只挤掉一两条，摘要反复重写而历史纹丝不动。
 *
 * @param fixedTokens 历史之外每轮固定要发的量（系统提示 + 工具定义的 token 估算）
 * @param realPromptTokens 上一次请求端点回报的真实 prompt tokens；>0 时优先用它
 * @return null 表示这轮不用压
 */
fun planCompact(
    history: List<ChatMessage>,
    compactThreshold: Int,
    tokenBudget: Int,
    realPromptTokens: Int = 0,
    fixedTokens: Int = 0,
    minTargetChars: Long = MIN_COMPACT_TARGET_CHARS,
): CompactPlan? {
    val chars = historyChars(history).toLong()
    val estTokens = if (realPromptTokens > 0) {
        realPromptTokens
    } else {
        estimateHistoryTokens(history) + fixedTokens
    }
    val overBudget = tokenBudget > 0 && estTokens > tokenBudget

    // 目标量统一换成字符，与触发量同一量纲。
    val charsPerToken = if (estTokens > 0) chars.toDouble() / estTokens else 3.0
    val targetByChars = compactThreshold.toLong() * TARGET_PERCENT_OF_THRESHOLD / 100
    val targetByTokens = if (overBudget && tokenBudget > 0) {
        (tokenBudget.toLong() * TARGET_PERCENT_OF_BUDGET / 100 * charsPerToken).toLong()
    } else {
        Long.MAX_VALUE
    }
    val targetChars = minOf(targetByChars, targetByTokens).coerceAtLeast(minTargetChars)

    val charThreshold = effectiveCompactThreshold(compactThreshold, targetChars)
    val tooManyChars = chars > charThreshold
    if (!tooManyChars && !overBudget) return null

    val cut = pickCut(history, targetChars)
    if (cut < 0) return null
    return CompactPlan(
        cut = cut,
        chars = chars,
        charThreshold = charThreshold,
        targetChars = targetChars,
        estTokens = estTokens,
        overBudget = overBudget,
        tooManyChars = tooManyChars,
    )
}

/**
 * 切点选择：先按体积从尾部累加到目标量，再修正成 API 能接受的位置。
 *
 * @return 可用切点；历史太短或找不到落点时返回 -1
 */
fun pickCut(history: List<ChatMessage>, targetChars: Long): Int {
    if (history.size < 3) return -1
    // 从尾部往前累加，直到超过目标量：那条之后的全部保留
    var acc = 0L
    var cut = history.size
    for (i in history.indices.reversed()) {
        if (isDigestHeadMessage(history[i])) break
        acc += msgChars(history[i])
        if (acc > targetChars) { cut = i + 1; break }
    }
    // 摘要头不能被归档（它要续写进新摘要），所以切点必须越过它
    val headCount = if (history.firstOrNull()?.let { isDigestHeadMessage(it) } == true) 1 else 0

    // 切点只需要满足一条硬约束：保留区首条不能是 TOOL（否则 tool 结果成了孤儿，端点 400）。
    // 不再要求「必须落在 USER 上」——真实会话绝大多数是「开头一句话 + 之后几十轮工具」，
    // 苛求 USER 会把切点一路推回摘要头后面，压缩每轮打 FIRE 却一条不减，
    // 直到历史涨爆端点。修正逻辑见 [snapCompactCut]。
    val roles = history.map { it.role }
    var snapped = if (cut in (headCount + 1) until history.size) {
        snapCompactCut(roles, cut, minKeep = headCount + 2)
    } else {
        -1
    }
    if (snapped <= headCount) {
        // 按体积算不出合适位置（整段历史都超预算，或尾部找不到配对完整的落点）：
        // 退到「保留最近若干条」的兜底切点，绝不放弃压缩。
        val fallback = autoCompactCut(roles)
        if (fallback <= headCount) return -1 // 历史太短，确实不该压
        snapped = fallback
    }
    if (snapped <= headCount || snapped >= history.size) return -1
    return snapped
}
