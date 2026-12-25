package dev.jishu.agent.core

/**
 * 会话历史检索的纯逻辑（可 JVM 单测）。
 *
 * 背景：压缩只推进「模型侧水位线」，原文一行不删，但模型看不见被归档的部分。
 * 压缩是有损的（摘要抽掉了细节），长任务里模型经常要回头核对「之前那句原话是
 * 怎么说的」「那次报错的确切内容」——这就是 conversation_history 工具存在的理由。
 *
 * 这里放纯函数：片段截取、分段读取。DB 查询在 SessionRepo 里。
 */

/** 一条命中：会话内序号（1 基）+ 角色 + 片段。 */
data class HistoryHit(
    val index: Int,
    val role: String,
    val toolName: String?,
    val snippet: String,
    val length: Int,
)

/**
 * 围绕 query 命中位置截一段片段（忽略大小写）。
 * 找不到查询词时退化为取开头一段（避免返回空串让模型以为「没内容」）。
 */
fun hitSnippet(content: String, query: String, radius: Int = 80): String {
    val text = content.replace(Regex("\\s+"), " ").trim()
    if (text.isEmpty()) return ""
    val i = if (query.isBlank()) -1 else text.indexOf(query, ignoreCase = true)
    if (i < 0) return if (text.length <= radius * 2) text else text.take(radius * 2) + "…"
    val from = (i - radius).coerceAtLeast(0)
    val to = (i + query.length + radius).coerceAtMost(text.length)
    return (if (from > 0) "…" else "") + text.substring(from, to) + (if (to < text.length) "…" else "")
}

/**
 * 分段读取长消息：按 offset 取一段，返回 (本段, 下一offset 或 null)。
 * 段长上限防止一条超长消息把整轮上下文顶爆。
 */
fun historySlice(content: String, offset: Int, maxLen: Int = 4000): Pair<String, Int?> {
    val start = offset.coerceAtLeast(0).coerceAtMost(content.length)
    val end = (start + maxLen).coerceAtMost(content.length)
    val part = content.substring(start, end)
    return part to if (end < content.length) end else null
}

/** 角色标签：让模型一眼看出这条是谁说的（tool 消息带上工具名）。 */
fun roleLabel(role: String, toolName: String?): String = when (role.uppercase()) {
    "USER" -> "用户"
    "ASSISTANT" -> "助手"
    "TOOL" -> "工具" + (toolName?.takeIf { it.isNotBlank() }?.let { "·$it" } ?: "")
    "SYSTEM" -> "系统"
    else -> role.lowercase()
}
