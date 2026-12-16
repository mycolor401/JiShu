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

/** 单个任务的最大工具轮次上限（设置页与 Prefs setter 共用这一份，避免两处硬编码分叉）。 */
const val MAX_ITERATIONS_CAP = 500

/** 自动压缩阈值占窗口的比例。85% 是保命线，50% 才是「别把每轮请求拖慢」的舒适线。 */
private const val AUTO_THRESHOLD_PERCENT = 50

/** 有实测水位时，阈值取水位下面这个比例：留足余量，避免下一次直接顶到被拒的量级。 */
private const val CEILING_MARGIN_PERCENT = 80

/**
 * 自动压缩阈值（token）：窗口的 50%，并在有「实测被拒水位」时进一步压低。
 *
 * 为什么不再用窗口 85%：85% 的意思是「只有快到端点拒收才压」，那等于让上下文一路滚到
 * 几十万 token。实测标称 1M 的模型按 85% 算成 85 万，日志里连续 433 次 `compact skip`、
 * 一次 `FIRE` 都没有，prompt 从 40 万涨到 80 万，每轮请求越来越慢、越来越贵。
 * 而 85% 原本想防的「端点 400」有另外两道防线（[planCompact] 的 overBudget 与 400 强压），
 * 不需要靠把阈值抬高来躲。
 *
 * @param window          档案里（或按模型名推断的）上下文窗口
 * @param measuredCeiling 曾经被端点以超窗拒收过的 prompt 量级；0 表示还没有实测数据
 */
fun autoCompactThreshold(window: Int, measuredCeiling: Int = 0): Int {
    val base = (window.toLong() * AUTO_THRESHOLD_PERCENT / 100).toInt()
    if (measuredCeiling <= 0) return base.coerceAtLeast(1_000)
    val capped = (measuredCeiling.toLong() * CEILING_MARGIN_PERCENT / 100).toInt()
    return minOf(base, capped).coerceAtLeast(1_000)
}

/**
 * 400 错误体是不是在说「上下文超窗」。
 *
 * 为什么必须区分：旧实现只要收到 400 就走「历史降级 + 下一轮强制压缩」，
 * 但 400 的原因五花八门——实测 `temperature` 不被 `auto` 模型支持也是 400，
 * 那次被当成超窗强压了一次，白丢一段上下文；反过来真正超窗时又把水位记错。
 * 只有错误体里出现 length/context/token 之类的词，才当成窗口被顶爆。
 */
fun isContextOverflowError(body: String): Boolean {
    val b = body.lowercase()
    // 只认「历史太长」这一类明确措辞。绝不能把 max_tokens / 参数类报错算进来：
    // 实测 `auto does not support parameter(s): temperature` 也是一种 400，
    // 旧逻辑把它当成超窗，白白强制压了一次上下文。
    val keys = listOf(
        "context_length_exceeded", "context_length", "context length",
        "maximum context", "context window", "too many tokens",
        "prompt is too long", "input is too long", "reduce the length",
        "tokens exceed", "token limit",
        "上下文长度", "上下文超出", "超过上下文", "上下文过长",
    )
    return keys.any { b.contains(it) }
}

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
    /** 实际生效的 token 触发线（阈值与预算取小），日志用它核对口径 */
    val tokenTrigger: Int,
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
    /**
     * 强制压缩的目标 token 数；>0 时**无视两条触发线**直接产出压缩计划。
     *
     * 唯一的真实用途是「端点已经明确拒收过」：400 降级证明历史超过了服务端真实窗口，
     * 而此时阈值可能还高高在上（档案 contextWindow 填 1M 时 85% = 85 万，
     * 真实可用只有约 34 万，阈值永远达不到）。这种情况下继续等阈值就是死等，
     * 必须由调用方按「实际体积的一定比例」给出目标，强制压一次。
     */
    forceTargetTokens: Int = 0,
): CompactPlan? {
    val chars = historyChars(history).toLong()
    // 体积基准取「真实回报」与「本地估算」的**较大者**，不能无条件相信真实值。
    //
    // 为什么：端点 400 后客户端会用 sanitizeHistoryStrict 重建请求（剥掉全部 TOOL 消息
    // 与 tool_calls），那次请求成功后回报的 prompt_tokens 只有真实体积的零头
    // （实测 34 万 → 3.4 万）。若拿这个缩水值当基准，判定就是「才 3.4 万，离阈值远」→
    // 永不压缩 → 历史继续涨 → 下一轮照旧 400 → 再降级。压缩被降级数据锁死的死循环。
    // 本地估算虽然粗，但它是在完整历史上算的，不受请求体重建影响，正好补上这个坑。
    val localEstimate = estimateHistoryTokens(history) + fixedTokens
    val estTokens = maxOf(realPromptTokens, localEstimate)
    val overBudget = tokenBudget > 0 && estTokens > tokenBudget

    // 这段历史里「1 token 约等于多少字符」（中文 ≈1.5、英文 ≈4，由这份历史自己给出）。
    // 只在最后把 token 目标量折回字符切点时才用，不参与触发判定。
    val charsPerToken = if (estTokens > 0 && chars > 0) chars.toDouble() / estTokens else 3.0

    // ── 触发判定一律在 token 口径上做 ──
    // compactThreshold（设置页「压缩阈值」）、tokenBudget、estTokens 三者都是 token；
    // chars 是字符数。旧代码把 token 阈值直接和字符数比大小，
    // 64k 窗口的默认阈值 54400 实际等于约 12.5 万字符，
    // 于是历史只有 5.4 万字符（占窗口 36%）就判超线 —— 每轮都压缩、每轮只挤掉几条。
    val targetByThreshold = compactThreshold.toLong() * TARGET_PERCENT_OF_THRESHOLD / 100
    val targetByBudget = if (overBudget && tokenBudget > 0) {
        tokenBudget.toLong() * TARGET_PERCENT_OF_BUDGET / 100
    } else {
        Long.MAX_VALUE
    }
    // 目标量下限沿用字符常量，按本次历史的字/词比折成 token（默认约 8k token）
    val minTargetTokens = (minTargetChars / charsPerToken).toLong()

    // ── 强制压缩：端点已经明确拒收过，不再看任何触发线 ──
    // 走到这里说明上一轮请求 400 并降级成功，即「历史确实超过了服务端真实窗口」。
    // 阈值（档案 contextWindow × 85%）可能远大于真实窗口，等它永远不会触发，
    // 所以按调用方给出的目标量直接压，targetChars 由本次历史的字/词比折回字符切点。
    if (forceTargetTokens > 0) {
        val forcedTokens = forceTargetTokens.toLong().coerceIn(minTargetTokens, Int.MAX_VALUE.toLong())
        val forcedChars = (forcedTokens * charsPerToken).toLong()
        val forcedCut = pickCut(history, forcedChars)
        if (forcedCut < 0) return null
        return CompactPlan(
            cut = forcedCut,
            chars = chars,
            charThreshold = forcedChars,
            targetChars = forcedChars,
            estTokens = estTokens,
            tokenTrigger = forcedTokens.toInt(),
            overBudget = true,
            tooManyChars = chars > forcedChars,
        )
    }
    val targetTokens = minOf(targetByThreshold, targetByBudget)
        .coerceAtLeast(minTargetTokens)
        .coerceAtMost(Int.MAX_VALUE.toLong())

    // 触发线必须高于目标量两成，否则「压完仍越线」→ 下一轮又压
    val tokenTrigger = effectiveCompactThreshold(compactThreshold, targetTokens).toInt()
    val tooManyTokens = estTokens > tokenTrigger
    if (!tooManyTokens && !overBudget) return null

    val targetChars = (targetTokens * charsPerToken).toLong()
    val charThreshold = (tokenTrigger * charsPerToken).toLong()
    val cut = pickCut(history, targetChars)
    if (cut < 0) return null
    return CompactPlan(
        cut = cut,
        chars = chars,
        charThreshold = charThreshold,
        targetChars = targetChars,
        estTokens = estTokens,
        tokenTrigger = tokenTrigger,
        overBudget = overBudget,
        tooManyChars = chars > charThreshold,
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

    // 硬约束二：**最近一条 USER 指令必须留在原文区**。
    //
    // 按体积累加是从尾部往前算的，尾部一长串 assistant/tool（读文件、构建、查日志）时，
    // 切点会直接越过最近那句用户指令。模型侧上下文于是只剩工具结果，
    // 它看得到「read 了哪个文件」，却看不到「用户到底要它干什么」——
    // 表现为答非所问、把已经做完的事重做一遍，或者在上一轮的旧目标上继续加码。
    // 摘要里虽然记着用户需求，但那只是每条 200 字的残片，语气、否定、范围限定全丢了。
    //
    // 让步条件：把最近 USER 保下来之后仍要能折掉至少 1/3 的历史。
    // 用户只在会话开头说过一句话、之后 agent 连续干了几十轮时，最近 USER 早在 index 1 附近，
    // 强保它等于放弃压缩，历史继续涨到端点 400——这种情况交给摘要顶部那句
    // 「最新一条用户指令」兜底（见 AgentEngine.buildDigest），不在这里牺牲压缩能力。
    val lastUser = roles.indexOfLast { it == Role.USER }
    if (lastUser in 1 until history.size && snapped > lastUser) {
        val floorIdx = maxOf(headCount + 1, history.size / 3)
        if (lastUser >= floorIdx) snapped = lastUser
    }
    return snapped
}
