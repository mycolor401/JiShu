package dev.jishu.agent.tools

import dev.jishu.agent.core.MemoryRecall
import dev.jishu.agent.core.MemoryStore
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 跨会话长期记忆单入口：save / query / list / delete。
 *
 * 全部 LOW 风险：只读写本 App 自己的记忆文件，不触碰系统和他应用数据。
 * 这里只记长期事实（偏好、稳定信息、可复用结论）；任务进度用 task，临时草稿用 note。
 */
class MemoryTool(private val store: MemoryStore) : Tool {

    override val spec = ToolSpec(
        "memory",
        """跨会话长期记忆。action：
save 记住一条事实（key + value；同名 key 覆盖，value 一句话说清）
query 按关键词检索（匹配记忆名/内容/类别，留空返回全部）
list 列出全部记忆（最多 60 条）
delete 删除一条（key）
不要用它记临时任务进度（那用 task）或本会话草稿（那用 note）。""",
        objectSchema(
            mapOf(
                "action" to prop("string", "操作", listOf("save", "query", "list", "delete")),
                "key" to prop("string", "记忆名，短而有辨识度（save/delete 用）"),
                "value" to prop("string", "内容，一句话说清（save 用）"),
                "kind" to prop("string", "类别，默认 fact（save 用）", listOf("preference", "fact", "project", "other")),
                "query" to prop("string", "关键词，留空返回全部（query 用）"),
            ),
            listOf("action"),
        ),
        Risk.LOW,
    )

    private val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val action = args.optString("action").trim().lowercase()
        return when (action) {
            "save" -> save(args)
            "query" -> query(args)
            "list" -> list()
            "delete" -> delete(args)
            else -> throw ToolError("action 只支持 save/query/list/delete，收到「$action」")
        }
    }

    private fun save(args: JSONObject): String {
        val key = args.optString("key").trim()
        val value = args.optString("value").trim()
        if (key.isEmpty()) throw ToolError("key 不能为空")
        if (value.isEmpty()) throw ToolError("value 不能为空")
        if (key.length > 60) throw ToolError("key 太长（>60 字），请起个短名字")
        if (value.length > 600) throw ToolError("value 太长（>600 字），请精简成一句结论")
        val kind = args.optString("kind", "fact").ifBlank { "fact" }
        // 写失败必须报错：旧实现无视写盘结果，磁盘满/无权限时照样回「已记住」
        val saved = store.save(key, value, kind)
            ?: throw ToolError("保存失败：写不了 ${"memory.json"}（可能是存储空间满或权限问题），这条记忆没有存下来")
        return "已记住：[$kind] ${saved.key} = ${saved.value}"
    }

    private fun query(args: JSONObject): String {
        val q = args.optString("query").trim()
        val all = store.all()
        if (all.isEmpty()) return "还没有任何长期记忆"
        // 走统一的相关性排序（中文 2-gram 分词 + key/value 加权 + 时间衰减 + 同 key 去重）；
        // 空查询按最近更新优先，不再按文件顺序返回最旧的 40 条。
        val hits = MemoryRecall.recallEntries(q, all, limit = Int.MAX_VALUE)
        if (hits.isEmpty()) {
            return if (q.isBlank()) "还没有任何长期记忆" else "没有匹配「$q」的记忆"
        }
        return buildString {
            append("匹配到 ${hits.size} 条记忆：")
            hits.take(40).forEach { e ->
                append("\n- [${e.kind}] ${e.key}：${e.value}（${fmt.format(Date(e.ts))}）")
            }
            if (hits.size > 40) append("\n… 还有 ${hits.size - 40} 条")
        }
    }

    private fun list(): String {
        val all = store.all()
        if (all.isEmpty()) return "还没有任何长期记忆"
        return buildString {
            append("共 ${all.size} 条长期记忆：")
            all.takeLast(60).forEach { e ->
                append("\n- [${e.kind}] ${e.key}：${e.value}（${fmt.format(Date(e.ts))}）")
            }
            if (all.size > 60) append("\n… 只显示最近 60 条")
        }
    }

    private fun delete(args: JSONObject): String {
        val key = args.optString("key").trim()
        if (key.isEmpty()) throw ToolError("key 不能为空")
        return if (store.delete(key)) "已删除记忆「$key」" else "没有名为「$key」的记忆"
    }
}
