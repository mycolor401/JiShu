package dev.jishu.agent.core

/**
 * 聊天界面的纯逻辑（无 Android 依赖，可直接 JVM 单测）。
 * 单独拆出来的原因：这些判断决定「重新编辑删哪几条」「快照要不要算提问」，
 * 出错的后果是历史重复或拿截图说明当用户问题重发，光靠手点很难覆盖全。
 */

/** 工具耗时文案：≥10s 只显示整数秒，否则保留一位小数 */
fun formatSpentMs(ms: Long): String =
    if (ms >= 10_000) "${ms / 1000}s" else String.format("%.1fs", ms / 1000.0)

/**
 * 截图注入的「画面快照」消息。
 *
 * 它和真实用户提问同为 USER 角色，但内容固定是这句说明——
 * 重答时若取到它，就会把那句说明当成用户问题再发一遍。
 */
const val SCREEN_SNAPSHOT_MARK = "截取的屏幕画面"

fun isScreenSnapshot(text: String): Boolean = text.contains(SCREEN_SNAPSHOT_MARK)

/**
 * 连续 TOOL 消息的下标区间，用于「一轮里多次工具调用」折叠成一张汇总卡。
 * 被 ASSISTANT/USER 消息隔开就重新起一段，避免把不同轮次合并。
 */
fun toolRunRanges(roles: List<Role>): List<IntRange> {
    val out = ArrayList<IntRange>()
    var start = -1
    roles.forEachIndexed { i, r ->
        if (r == Role.TOOL) {
            if (start < 0) start = i
        } else if (start >= 0) {
            out.add(start until i)
            start = -1
        }
    }
    if (start >= 0) out.add(start until roles.size)
    return out
}

/**
 * 「重新编辑」时这条提问在数据库里是第几条 USER 消息（0 起）。
 * 界面允许改任意一条历史提问，落库必须按同一口径定位锚点，
 * 否则内存删干净了、DB 还留着旧内容，重发后历史会重复。
 *
 * @param index 该消息在界面列表里的下标
 */
fun userOrdinalBefore(roles: List<Role>, index: Int): Int =
    if (index <= 0) 0 else roles.take(index).count { it == Role.USER }

/** 手动压缩的结果码：消息本来就少，没必要压 */
const val COMPACT_TOO_FEW = -1

/** 手动压缩的结果码：尾部这批消息里找不到 USER 起点，硬切会把 tool_calls 与 tool 拆散 */
const val COMPACT_NO_SAFE_CUT = -2

/**
 * 自动压缩的兜底切点：优先 USER 边界，找不到就退到「保留最近 [keep] 条」。
 *
 * 与 [compactCutIndex] 的区别是后者可以返回错误码让调用方放弃，
 * 而自动压缩跑在每轮请求前，放弃压缩等于放任历史涨到端点报 400，
 * 所以这里必须给一个「总能成立」的切点，只是切点质量降一档。
 *
 * 退化切点仍做一次配对校验：若正好落在 assistant(tool_calls) 与它的 tool 消息之间，
 * 就再往前挪一条——宁可多折一条进摘要，也不能让 API 收到失配的历史。
 *
 * @param roles 全量历史角色序列
 * @param keep 退化时保留的尾部条数
 * @return 可用切点；历史太短（≤ keep）时返回 -1 表示不该压
 */
fun autoCompactCut(roles: List<Role>, keep: Int = 6): Int {
    if (roles.size <= keep) return -1
    var cut = roles.size
    // 从尾部往前数 keep 条，作为退化切点的起点
    cut = (roles.size - keep).coerceAtLeast(1)
    // 优先找 USER：从退化点往前扫，找到第一个 USER 就用它（切得更早、摘要更完整）
    for (i in cut downTo 0) {
        if (roles[i] == Role.USER) { cut = i; break }
    }
    // 配对校验：切点不能紧跟在带 tool_calls 的 assistant 之后
    // （roles 里看不出 tool_calls，用「前一条是 assistant 且后一条是 TOOL」近似判断）
    while (cut in 1 until roles.size && roles[cut - 1] == Role.ASSISTANT && roles[cut] == Role.TOOL) cut--
    return cut.coerceIn(1, roles.size - 1)
}

/**
 * 手动压缩的切点：保留最近约 1/3（至少 6 条），切点必须落在 USER 上。
 *
 * 为什么非要落在 USER：assistant.tool_calls 后面必须紧跟对应 tool 消息，
 * 从中间切断会让 API 直接报 400，整段历史就此不可用。
 *
 * @return ≥0 可用切点；[COMPACT_TOO_FEW] 消息太少；[COMPACT_NO_SAFE_CUT] 找不到安全切点
 */
fun compactCutIndex(roles: List<Role>): Int {
    if (roles.size <= 8) return COMPACT_TOO_FEW
    var cut = maxOf(0, roles.size - maxOf(6, roles.size / 3))
    while (cut < roles.size && roles[cut] != Role.USER) cut++
    return if (cut >= roles.size) COMPACT_NO_SAFE_CUT else cut
}
