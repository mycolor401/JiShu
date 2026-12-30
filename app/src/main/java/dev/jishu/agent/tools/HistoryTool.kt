package dev.jishu.agent.tools

import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.core.historySlice
import dev.jishu.agent.core.hitSnippet
import dev.jishu.agent.core.roleLabel
import dev.jishu.agent.store.SessionRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 会话历史检索（conversation_history）。
 *
 * 为什么需要：上下文压缩只推进「模型侧水位线」，原文一条不删，但模型看不见被归档的
 * 部分；摘要有损，长任务里要回头核对「那句话原话怎么说的」「那次报错的确切内容」时
 * 就没有办法。这个工具让模型按需把原文查回来（借鉴 Eta 的 conversation_history）。
 *
 * 安全边界：
 *  - 只能查**本次会话**（sessionId 来自 rt，模型不能指定别的会话）；
 *  - 不暴露数据库路径，只返回文本；
 *  - 只读，LOW 风险，无需审批。
 */
class HistoryTool(private val repo: SessionRepo) : Tool {

    override val spec = ToolSpec(
        "conversation_history",
        """检索本会话的完整历史原文（上下文压缩后依然可查，摘要没有的细节在这里）。
action：
search 按关键词检索：返回命中的消息序号 + 角色 + 片段（query 必填）
read   按序号展开一条完整消息：message_index（从 1 起）；长消息用 offset 分段读
list   看本会话有多少条消息、压缩水位线在哪（无参数）

用法建议：先 search 定位序号，再 read 展开完整内容；不要一次把整段历史拉进来。""",
        objectSchema(
            mapOf(
                "action" to prop("string", "操作", listOf("search", "read", "list")),
                "query" to prop("string", "检索关键词（search 用）"),
                "message_index" to prop("integer", "消息序号，从 1 起（read 用）"),
                "offset" to prop("integer", "字符偏移，长消息分段读（read 用，默认 0）"),
                "limit" to prop("integer", "最多返回几条命中（search 用，默认 10，最大 40）"),
            ),
            listOf("action"),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val sid = rt.sessionId
        if (sid <= 0L) return@withContext "当前没有会话上下文，无法检索历史。"
        when (args.optString("action").trim().lowercase()) {
            "search" -> search(sid, args)
            "read" -> read(sid, args)
            "list" -> list(sid)
            else -> throw ToolError("action 只支持 search/read/list")
        }
    }

    private fun search(sid: Long, args: JSONObject): String {
        val q = args.optString("query").trim()
        if (q.isEmpty()) throw ToolError("search 需要 query")
        val limit = args.optInt("limit", 10).coerceIn(1, 40)
        val hits = repo.searchMessagesInSession(sid, q, limit)
        if (hits.isEmpty()) return "本会话历史里没有匹配「$q」的消息。"
        val total = repo.countMessages(sid)
        return buildString {
            append("本会话共 $total 条消息，匹配「$q」的有 ${hits.size} 条：\n")
            hits.forEach { (ord, m) ->
                append("#").append(ord).append(" [").append(roleLabel(m.role.name, m.toolName)).append("] ")
                append(hitSnippet(m.content.ifBlank { m.reasoning }, q)).append("\n")
            }
            append("\n要展开某条完整内容：conversation_history action=read message_index=<序号>")
        }
    }

    private fun read(sid: Long, args: JSONObject): String {
        val idx = args.optInt("message_index", 0)
        if (idx <= 0) throw ToolError("read 需要 message_index（从 1 起，可先 search 或 list）")
        val m = repo.messageAtOrdinal(sid, idx)
            ?: return "本会话没有第 $idx 条消息（共 ${repo.countMessages(sid)} 条）。"
        val body = m.content.ifBlank { m.reasoning }
        val off = args.optInt("offset", 0).coerceAtLeast(0)
        val (part, next) = historySlice(body, off)
        val total = repo.countMessages(sid)
        return buildString {
            append("第 $idx / $total 条 · ").append(roleLabel(m.role.name, m.toolName))
            if (m.role.name == "TOOL") append(if (m.toolOk) "（成功）" else "（失败）")
            append(" · 共 ${body.length} 字\n\n")
            append(part)
            if (next != null) {
                append("\n\n…（还有后续，用 offset=").append(next).append(" 继续读）")
            }
        }
    }

    private fun list(sid: Long): String {
        val total = repo.countMessages(sid)
        val (upto, digest) = repo.compactState(sid)
        return buildString {
            append("本会话共 $total 条消息。")
            if (upto > 0L) {
                append("\n模型上下文只从水位线之后开始看（compress 已归档较早部分），")
                append("被归档的原文仍可用 search / read 查回。")
                if (digest.isNotBlank()) append("\n归档摘要约 ${digest.length} 字。")
            } else {
                append("\n尚未压缩过，模型当前看到的就是全部历史。")
            }
        }
    }
}
