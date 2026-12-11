package dev.jishu.agent.core

/**
 * 会话标题：给模型看的素材构造 + 模型输出的清洗。
 *
 * 为什么单独抽成纯函数：这两段是标题功能里唯一「有判断逻辑」的地方
 * （挑哪些消息、怎么截断、模型多写了一句怎么办），必须能进单测。
 * 真正发请求的那一截在 OpenAiClient.generateSessionTitle。
 */

/**
 * 把会话前段压成一段给模型看的素材。
 *
 * 取舍：
 *  - **只要 USER 和 ASSISTANT**。SYSTEM 是十层内置规则 + 运行环境，每条会话都一样，
 *    喂进去只会干扰判断；TOOL 的结果动辄几千字日志，是纯噪音，模型看了会围着日志起名。
 *  - **跳过引擎注入的看图消息**（截图说明 / 生图产物说明）。它们和真实提问同为 USER 角色，
 *    不过滤的话所有截图会话都会被起成「截取的屏幕画面」。
 *  - **总量封顶**。标题只需要「这个会话在干嘛」，给太多反而让模型抓不住重点，
 *    而且每多一个字都是实付的 token。
 *
 * @param perMsg 单条消息最多取多少字符
 * @param maxTotal 素材总长上限
 */
fun buildTitleSource(
    msgs: List<ChatMessage>,
    perMsg: Int = 400,
    maxTotal: Int = 2400,
): String {
    val sb = StringBuilder()
    for (m in msgs) {
        if (sb.length >= maxTotal) break
        when (m.role) {
            Role.USER -> {
                if (m.content.isBlank()) continue
                if (isInjectedImageNote(m.content)) continue
                // 附件占位符「（见附图）」本身不含话题，但同一句里可能还有真话，所以只跳过纯附件
                val t = m.content.trim()
                if (t.isEmpty()) continue
                sb.append("用户：").append(clipOne(t, perMsg)).append('\n')
            }
            Role.ASSISTANT -> {
                val t = m.content.trim()
                if (t.isEmpty()) continue
                sb.append("助手：").append(clipOne(t, perMsg)).append('\n')
            }
            // SYSTEM / TOOL 不进素材，理由见上
            else -> Unit
        }
    }
    return sb.toString().trim().take(maxTotal)
}

private fun clipOne(s: String, cap: Int): String =
    if (s.length <= cap) s else s.take(cap).trimEnd() + "…"

/** 「标题：」「Title:」这类模型爱加的前缀 */
private val TITLE_PREFIX = Regex(
    "^(?:标题|题目|会话标题|title|heading)\\s*[:：]\\s*",
    RegexOption.IGNORE_CASE,
)

/** 包裹型的引号/书名号：模型常把标题整句包起来 */
private const val WRAPPERS = "\"'`“”‘’「」『』《》〈〉【】[]()（）"

/**
 * 把模型输出洗成一行能直接落库的标题。
 *
 * 模型不会老老实实只回四个字，常见的越界有五种，逐个处理：
 *  1. 带「标题：」前缀
 *  2. 整句用引号 / 书名号包着
 *  3. 先说一句「好的，这个会话讲的是…」再给标题 —— 取第一行，且优先取最短的那行
 *  4. 用 markdown（**加粗**、# 标题）
 *  5. 超长
 *
 * 刻意不在这里做「像不像标题」的语义判断：那是模型的活，规则层只负责擦干净。
 */
fun sanitizeGeneratedTitle(raw: String, limit: Int = 20): String {
    if (raw.isBlank()) return ""

    // 1) 先按行找：跳过空行，取第一行有内容的
    var s = raw.replace("\r\n", "\n").replace('\r', '\n')
        .lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() }
        .orEmpty()
    if (s.isEmpty()) return ""

    // 2) 去前缀
    s = TITLE_PREFIX.replace(s, "")

    // 3) 去 markdown 与多余空白
    s = s.replace(Regex("[`*#>]+"), "").replace(Regex("\\s+"), " ").trim()

    // 4) 剥包裹符号（可能有多层，循环剥到不变化为止）
    while (s.length > 1 && s.first() in WRAPPERS && s.last() in WRAPPERS) {
        val next = s.substring(1, s.length - 1).trim()
        if (next.isEmpty()) break
        s = next
    }
    s = s.trim { it in WRAPPERS }

    // 5) 去首尾标点
    s = s.trim(' ', '，', '。', '、', '：', ':', ';', '；', '!', '！', '?', '？', '~', '～', '·', '-', '—')
    if (s.isBlank()) return ""

    // 6) 截断兜底：模型有时不听话，给一句完整的话
    if (s.length > limit) {
        val head = s.substring(0, limit + 1)
        val atSep = head.indexOfLast { it in "，。、；：,.;:!！?？ 　" }
        s = if (atSep >= limit / 3) head.substring(0, atSep).trimEnd()
            else s.take(limit).trimEnd() + "…"
    }
    return s
}

/**
 * 生成标题时给模型的系统提示。
 *
 * 写死了「只输出标题、不加解释、不超过 N 字」三条约束：不是担心模型不会起名，
 * 而是它的默认倾好就是把话说全，多出来的解释会让 [sanitizeGeneratedTitle] 疲于奔命。
 * 示例那句很重要——给一个反面例子（「帮我看看这个」）比抽象要求更有效地避开空话。
 */
fun titleSystemPrompt(limit: Int = 12): String = buildString {
    append("你在给一段对话起标题。读下面的对话，用不超过 ").append(limit).append(" 个汉字概括它到底在做什么。\n")
    append("要求：\n")
    append("- 只输出标题本身，不要引号、不要「标题：」、不要任何解释或标点结尾\n")
    append("- 说清具体对象和动作，例如「修复构建脚本路径」「排查微信通知丢失」\n")
    append("- 禁止空泛表述：「聊天」「提问」「帮助」「会话记录」「帮我看看这个」都不合格\n")
    append("- 用中文。若对话主要在写代码，可以带关键标识符，但不要超过两个\n")
}