package dev.jishu.agent.tools

import dev.jishu.agent.core.MemoryStore
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 跨会话长期记忆的四个操作。共用一个 [MemoryStore]，只是 spec/行为不同。
 * 全部 LOW 风险：只读写本 App 自己的记忆文件，不触碰系统和他应用数据。
 */
class MemoryTool(
    private val store: MemoryStore,
    private val mode: Mode,
) : Tool {

    enum class Mode { SAVE, QUERY, LIST, DELETE }

    override val spec: ToolSpec = when (mode) {
        Mode.SAVE -> ToolSpec(
            name = "memory_save",
            description = """把一条事实长期记住（跨会话、重启后仍在）。
什么时候用：用户明确说了偏好（「以后都简短点」）、告诉你稳定信息（「我的手机是 X」）、
或你在多次任务中总结出可复用的结论时。不要用它记录临时的任务进度（那用 note）。
同名 key 会被覆盖，所以 key 要起得有意义，例如 "输出风格"、"家庭WiFi名称"。""",
            schema = objectSchema(
                props = mapOf(
                    "key" to prop("string", "记忆名，简短有辨识度，如「输出风格」「常用服务器」"),
                    "value" to prop("string", "要记住的内容，一句话说清"),
                    "kind" to prop("string", "类别", listOf("preference", "fact", "project", "other")),
                ),
                required = listOf("key", "value"),
            ),
            risk = Risk.LOW,
        )

        Mode.QUERY -> ToolSpec(
            name = "memory_query",
            description = """按关键词检索长期记忆（匹配记忆名、内容、类别）。
用户提到「之前说过的」「还记得吗」时先查一下，别凭空猜。""",
            schema = objectSchema(
                props = mapOf("query" to prop("string", "关键词；留空则返回全部")),
                required = emptyList(),
            ),
            risk = Risk.LOW,
        )

        Mode.LIST -> ToolSpec(
            name = "memory_list",
            description = "列出全部长期记忆（最多 60 条），用于总览当前记住了什么。",
            schema = objectSchema(props = emptyMap(), required = emptyList()),
            risk = Risk.LOW,
        )

        Mode.DELETE -> ToolSpec(
            name = "memory_delete",
            description = "删除一条长期记忆。用户说「忘掉这个」时使用。",
            schema = objectSchema(
                props = mapOf("key" to prop("string", "要删除的记忆名")),
                required = listOf("key"),
            ),
            risk = Risk.LOW,
        )
    }

    private val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = when (mode) {
        Mode.SAVE -> {
            val key = args.optString("key").trim()
            val value = args.optString("value").trim()
            if (key.isEmpty()) throw ToolError("key 不能为空")
            if (value.isEmpty()) throw ToolError("value 不能为空")
            if (key.length > 60) throw ToolError("key 太长（>60 字），请起个短名字")
            if (value.length > 600) throw ToolError("value 太长（>600 字），请精简成一句结论")
            val kind = args.optString("kind", "fact").ifBlank { "fact" }
            store.save(key, value, kind)
            "已记住：[$kind] $key = $value"
        }

        Mode.QUERY -> {
            val q = args.optString("query")
            val hits = store.query(q)
            if (hits.isEmpty()) {
                if (q.isBlank()) "还没有任何长期记忆" else "没有匹配「$q」的记忆"
            } else {
                buildString {
                    append("匹配到 ${hits.size} 条记忆：")
                    hits.take(40).forEach { e ->
                        append("\n- [${e.kind}] ${e.key}：${e.value}（${fmt.format(Date(e.ts))}）")
                    }
                    if (hits.size > 40) append("\n… 还有 ${hits.size - 40} 条")
                }
            }
        }

        Mode.LIST -> {
            val all = store.all()
            if (all.isEmpty()) "还没有任何长期记忆"
            else buildString {
                append("共 ${all.size} 条长期记忆：")
                all.takeLast(60).forEach { e ->
                    append("\n- [${e.kind}] ${e.key}：${e.value}（${fmt.format(Date(e.ts))}）")
                }
                if (all.size > 60) append("\n… 只显示最近 60 条")
            }
        }

        Mode.DELETE -> {
            val key = args.optString("key").trim()
            if (key.isEmpty()) throw ToolError("key 不能为空")
            if (store.delete(key)) "已删除记忆「$key」" else "没有名为「$key」的记忆"
        }
    }
}
