package dev.jishu.agent.core

/**
 * 上下文压缩保真检查（纯 JVM，无依赖）。
 *
 * 为什么需要：CompactPolicy 决定「切在哪」，但压缩后模型会不会丢失关键约束，
 * 一直没有量化口径。实测里最常见的失忆有三类：
 *  - 用户最初的目标/约束被归档进摘要，再也不在可见上下文里；
 *  - 已经确认的关键事实（路径、模型名、决定）被切掉，模型反复重做；
 *  - 摘要头没续写，老摘要和新摘要断成两截。
 *
 * 本文件不修改压缩行为，只提供**事后检查**：给定压缩前的历史、切点、压缩后的
 * 可见历史 + 摘要文本，判断关键信息是否还在。可用于单测钉住口径，也可供
 * 上层在压缩后注入提醒（「以下约束仍然有效：…」）。
 */

/** 一条必须保留的关键信息。 */
data class CriticalFact(
    val label: String,
    /** 判定命中的关键词；任一命中即算这条事实还在。 */
    val keywords: List<String>,
    /** 是否必须逐字出现（默认否：摘要里同义改述也算保留）。 */
    val exact: Boolean = false,
)

/** 保真检查结果。 */
data class FidelityReport(
    val total: Int,
    val preserved: Int,
    val missing: List<String>,
    val preservedRatio: Double,
    val digestHasHeader: Boolean,
    val visibleChars: Int,
    val digestChars: Int,
) {
    val ok: Boolean get() = missing.isEmpty() && digestHasHeader
}

/** 从消息里提取待检查文本（content + reasoning，工具消息带输出）。 */
private fun visibleText(m: ChatMessage): String = buildString {
    append(m.content).append(' ').append(m.reasoning)
    if (m.role == Role.TOOL) append(' ').append(m.toolName).append(' ').append(m.toolCallId.orEmpty())
}

/**
 * 检查关键信息在「可见历史 + 摘要」里是否还在。
 *
 * @param visible 压缩后仍然发给模型的消息（[cut, size) 段）
 * @param digest  归档段生成的摘要文本（可能为空）
 * @param facts   必须保留的关键信息集合
 */
fun checkCompactFidelity(
    visible: List<ChatMessage>,
    digest: String,
    facts: List<CriticalFact>,
): FidelityReport {
    val haystack = buildString {
        visible.forEach { append(visibleText(it)).append('\n') }
        append(digest)
    }
    val lower = haystack.lowercase()
    val missing = mutableListOf<String>()
    var preserved = 0
    for (f in facts) {
        val hit = f.keywords.any { kw ->
            if (kw.isBlank()) false
            else if (f.exact) haystack.contains(kw) else lower.contains(kw.lowercase())
        }
        if (hit) preserved++ else missing += f.label
    }
    return FidelityReport(
        total = facts.size,
        preserved = preserved,
        missing = missing,
        preservedRatio = if (facts.isEmpty()) 1.0 else preserved.toDouble() / facts.size,
        // 摘要头必须带「摘要」这类标记，否则新旧摘要会断成两截（约定：以 # 或「摘要」开头）
        digestHasHeader = digest.isBlank() ||
            digest.trimStart().let { it.startsWith("#") || it.startsWith("摘要") },
        visibleChars = visible.sumOf { msgChars(it) },
        digestChars = digest.length,
    )
}

/**
 * 从压缩前历史里自动提取"值得保留"的关键事实：最后一条 USER 的目标句、
 * 带路径/决定语义的消息。纯启发式，宁可多提（多检查不亏），漏提才是风险。
 *
 * 关键词命中用大小写不敏感子串；返回的项目可直接喂给 [checkCompactFidelity]。
 */
fun autoCriticalFacts(history: List<ChatMessage>): List<CriticalFact> {
    val out = mutableListOf<CriticalFact>()
    // 1) 最后一条 USER 消息：它的前若干词是"目标"，压缩后必须还在
    history.lastOrNull { it.role == Role.USER && it.content.isNotBlank() }?.let { u ->
        val tokens = u.content.trim().split(Regex("\\s+")).take(6)
            .map { it.trim(',', '。', '，', '.', '!', '？', '?') }.filter { it.length >= 2 }
        if (tokens.isNotEmpty()) {
            out += CriticalFact("用户目标", tokens.map { it.lowercase() })
        }
    }
    // 2) 出现过的绝对路径：路径被切掉，模型会重新读一遍甚至改错文件
    val pathRe = Regex("""(/[\w./_-]{4,})""")
    val paths = history.asSequence()
        .flatMap { (it.content + " " + it.reasoning).lineSequence() }
        .mapNotNull { pathRe.find(it)?.value }
        .distinct().take(8).toList()
    if (paths.isNotEmpty()) out += CriticalFact("关键路径", paths)
    // 3) 明确决定句：含「决定/使用/不要/禁止」的消息关键词
    val decisions = history.asSequence()
        .filter { it.role == Role.ASSISTANT || it.role == Role.USER }
        .flatMap { (it.content + " " + it.reasoning).lineSequence() }
        .filter { line -> listOf("决定", "不要", "禁止", "必须用", "使用 ").any { line.contains(it) } }
        .map { it.trim().take(40).lowercase() }
        .distinct().take(6).toList()
    if (decisions.isNotEmpty()) out += CriticalFact("明确决定", decisions)
    return out
}

/** 便捷入口：从压缩前历史自动提事实，检查压缩后是否保真。 */
fun checkCompactFidelityAuto(
    before: List<ChatMessage>,
    visible: List<ChatMessage>,
    digest: String,
): FidelityReport = checkCompactFidelity(visible, digest, autoCriticalFacts(before))
