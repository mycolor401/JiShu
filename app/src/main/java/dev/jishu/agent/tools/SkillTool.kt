package dev.jishu.agent.tools

import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import org.json.JSONObject
import java.io.File

/**
 * 技能：渐进披露（progressive disclosure）。
 * 系统提示只放技能索引（名字 + 一句话），用到时再 skill_read 拉全文 —— 这样上下文不被撑爆。
 * 这是 Claude Skills / TaiXu capability 生态的轻量同构实现。
 */
object Skills {
    fun dir(rt: ToolRuntime): File = File(rt.filesDir, "skills").apply { mkdirs() }

    fun list(rt: ToolRuntime): List<Triple<String, String, File>> =
        dir(rt).listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.mapNotNull { d ->
            val md = File(d, "SKILL.md").takeIf { it.isFile } ?: return@mapNotNull null
            val head = runCatching {
                md.useLines { lines ->
                    val arr = lines.take(6).toList()
                    val title = arr.firstOrNull { it.startsWith("# ") }?.removePrefix("# ")?.trim() ?: d.name
                    val desc = arr.firstOrNull {
                        it.isNotBlank() && !it.startsWith("#")
                    }?.trim() ?: ""
                    title to desc
                }
            }.getOrDefault(d.name to "")
            Triple(d.name, head.second.ifBlank { head.first }, md)
        } ?: emptyList()

    /** 给 system prompt 用的紧凑索引 */
    fun indexForPrompt(rt: ToolRuntime): String {
        val items = list(rt)
        if (items.isEmpty()) return ""
        return items.joinToString("\n") { (name, desc, _) -> "- $name：${desc.take(100)}" }
    }
}

class SkillListTool : Tool {
    override val spec = ToolSpec(
        "skill_list",
        "列出可用技能（本地 SKILL.md 技能包）。技能是预先写好的操作手册，遇到对应场景先读它。",
        objectSchema(emptyMap(), emptyList()),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val items = Skills.list(rt)
        if (items.isEmpty()) return "（暂无技能。在「能力」页 → 技能与记忆 → 导入技能，可以装 .md 或 .zip 技能包）"
        val sb = StringBuilder("可用技能 ${items.size} 个：\n")
        items.forEach { (name, desc, _) -> sb.append("- ").append(name).append("：").append(desc).append('\n') }
        return sb.toString()
    }
}

class SkillReadTool : Tool {
    override val spec = ToolSpec(
        "skill_read",
        "读取技能全文（SKILL.md）。按里面的步骤执行，不要凭记忆猜。",
        objectSchema(
            mapOf("name" to prop("string", "技能名（skill_list 返回的名字）")),
            listOf("name"),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val name = args.optString("name").trim()
        val md = File(File(Skills.dir(rt), name), "SKILL.md")
        if (!md.isFile) throw ToolError("技能不存在：$name。可用：${Skills.list(rt).joinToString { it.first }}")
        val text = md.readText()
        return if (text.length > 24000) text.take(24000) + "\n…（技能过长已截断）" else text
    }
}

/** 会话便签：长任务的草稿纸，跨轮次不丢 */
class NoteTool : Tool {
    override val spec = ToolSpec(
        "note",
        """会话便签（草稿纸）。长任务里先把计划 / 中间结论 / 待办写下来，避免上下文被压缩后遗忘。
mode: append（追加，默认）/ replace（覆盖）/ get（读取）""",
        objectSchema(
            mapOf(
                "mode" to prop("string", "append / replace / get", listOf("append", "replace", "get")),
                "content" to prop("string", "要写入的内容（get 时可省略）"),
            ),
            listOf("mode"),
        ),
        Risk.LOW,
    )

    private fun file(rt: ToolRuntime) =
        File(rt.filesDir, "sessions/${rt.sessionId}/notes.md").apply { parentFile?.mkdirs() }

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val f = file(rt)
        return when (args.optString("mode", "append")) {
            "get" -> if (f.isFile) f.readText().ifBlank { "（便签为空）" } else "（便签为空）"
            "replace" -> { f.writeText(args.optString("content")); "便签已覆盖（${f.length()} 字节）" }
            else -> {
                f.appendText(args.optString("content") + "\n")
                "便签已追加（当前 ${f.length()} 字节）"
            }
        }
    }
}
