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
 * 引擎自动注入的「看图」消息的识别标记。
 *
 * 有两类，都是工具跑完后由引擎自己写进会话的 USER 消息：
 *  1. 截图（screenshot / ui_*）：让视觉模型看到画面；
 *  2. 生图 / 生视频（image_gen / video_gen）的产物：让模型看到自己画了什么。
 *
 * 它们和真实用户提问同为 USER 角色，但**都不是用户说的话**。不过滤会出现两种事故：
 *  - 重答：把说明文字当成用户问题再发一遍；
 *  - 渲染：重启后从库里重放，被画成一个绿色用户气泡，用户以为是自己发的。
 */
const val SCREEN_SNAPSHOT_MARK = "截取的屏幕画面"
const val MEDIA_ARTIFACT_MARK = "刚才生成的"

fun isScreenSnapshot(text: String): Boolean = text.contains(SCREEN_SNAPSHOT_MARK)

/** 生图/生视频产物的注入说明。 */
fun isMediaArtifactNote(text: String): Boolean = text.contains(MEDIA_ARTIFACT_MARK)

/**
 * 是否是引擎注入的看图消息（截图或媒体产物）。
 *
 * 界面渲染、重答锚点、会话标题三处都必须用它，而不是只看 [isScreenSnapshot]：
 * 漏掉媒体产物那半边的表现就是「生成了图，但会话里多出一条我没发过的绿色消息」。
 */
fun isInjectedImageNote(text: String): Boolean =
    isScreenSnapshot(text) || isMediaArtifactNote(text)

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
    // 从尾部往前数 keep 条，作为退化切点的起点
    var cut = (roles.size - keep).coerceAtLeast(1)
    // 下限：一次压缩最多折掉 2/3，至少留 1/3 原文在模型上下文里。
    // 无下限地往前扫 USER 会退化成「切到会话最早那条 USER」—— 一个 agent 会话往往只在
    // 开头说过一句话，于是切点直接落到 index 1，一次把几十轮干活全部折成摘要；
    // 实测日志里 `cut=120 before=121` 就是这么来的，模型下一轮对整个任务彻底失忆。
    val floor = maxOf(1, roles.size / 3)
    // 优先找 USER（摘要语义更整齐），但只在 [floor, 退化点] 之间找
    for (i in cut downTo floor) {
        if (roles[i] == Role.USER) { cut = i; break }
    }
    val snapped = snapCompactCut(roles, cut, minKeep = 1)
    if (snapped < 0) return snapped
    if (snapped >= floor) return snapped
    // 配对校验把切点一路推到了 floor 之前（说明尾部全是 TOOL）：从 floor 之后重新找落点
    val safe = snapCompactCut(roles, maxOf(floor, roles.size - keep), minKeep = 1)
    return if (safe > 0) safe else snapped
}

/**
 * 把「按体积算出来的切点」修正成 API 能接受的位置。
 *
 * 只有一条硬约束：**保留区首条不能是 TOOL**。
 * TOOL 消息必须紧跟在带 tool_calls 的 assistant 之后，保留区以 TOOL 开头就是孤儿结果，
 * 端点会直接 400；而归档段整体被摘要替换、不再发送，所以它末尾是什么都无所谓。
 *
 * 历史实现把「切点必须落在 USER 上」当成硬约束，遇到 agent 连续干活的会话
 * （user 只在开头说过一句话，之后全是 assistant→tool 交替）时一路回退到 index 1，
 * 再被摘要头挡住 → 每轮都打 FIRE 日志但 history 一条不减，压缩彻底失效，
 * 历史涨到端点报 400 为止。现在只保配对、不苛求 USER。
 *
 * @param cut 期望切点（按体积算出来的）
 * @param minKeep 尾部至少保留多少条，防止一次压空
 * @return 可用切点；无法给出安全切点时返回 -1
 */
fun snapCompactCut(roles: List<Role>, cut: Int, minKeep: Int = 4): Int {
    if (roles.isEmpty()) return -1
    val maxCut = roles.size - minKeep.coerceAtLeast(1)
    if (maxCut < 1) return -1
    var c = cut.coerceIn(1, maxCut)
    // 优先往前挪（多留几条原文）：保留区以 USER / ASSISTANT / SYSTEM 开头都合法
    while (c >= 1 && roles[c] == Role.TOOL) c--
    if (c >= 1) return c
    // 前面全是 TOOL（会话一开头就是工具结果，极少见）：只能往后推
    c = cut.coerceIn(1, maxCut)
    while (c < maxCut && roles[c] == Role.TOOL) c++
    return if (c in 1..maxCut && roles[c] != Role.TOOL) c else -1
}

/**
 * 自动压缩的真实触发阈值。
 *
 * 为什么不能直接用用户填的「压缩阈值」触发：目标量有下限 [targetChars]（见
 * MIN_COMPACT_TARGET_CHARS），压完要留够上下文，所以目标量可能**大于**阈值本身
 * （用户把阈值填成 8000、上下文窗口却开到 256k 时必然如此）。
 * 这种情况下「超阈值就压」会变成：压完还剩 24000 字 > 8000，下一轮又超，
 * 于是每轮都压一次、每轮只挤掉一两条消息，摘要被反复重写，历史纹丝不动，
 * 日志表现为连续几十行 `FIRE ... cut=1 before=98`。
 *
 * 修法是把触发线抬到「目标量 + 20% 余量」之上：阈值只决定**最早**什么时候开始压，
 * 不能早到压完之后仍然越线。
 *
 * @param threshold 用户设置的字符阈值（设置页「压缩阈值」）
 * @param targetChars 本次压缩的目标保留量（已含下限）
 * @return 实际用于判定的阈值，恒 ≥ [threshold]
 */
fun effectiveCompactThreshold(threshold: Int, targetChars: Long): Long {
    val floor = threshold.toLong()
    val withMargin = targetChars + targetChars / 5
    return if (floor > withMargin) floor else withMargin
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
