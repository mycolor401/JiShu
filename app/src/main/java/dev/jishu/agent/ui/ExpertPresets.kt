package dev.jishu.agent.ui

import android.content.Context
import java.io.File

/**
 * 专家预设库：把 assets/experts/ 下的 md（YAML frontmatter + 正文）解析成角色卡。
 * 与内置 CHARACTER_PRESETS 合并灌入，用户可在角色页停用/编辑/委派。
 */
object ExpertPresets {

    private const val DIR = "experts"

    /** 释放 assets/experts 到 files 目录（每次启动覆盖，保持与 APK 同步）。 */
    fun release(ctx: Context) {
        runCatching {
            val out = File(ctx.filesDir, DIR).apply { mkdirs() }
            ctx.assets.list(DIR)?.forEach { name ->
                if (!name.endsWith(".md")) return@forEach
                val dst = File(out, name)
                ctx.assets.open("$DIR/$name").use { inp ->
                    dst.outputStream().use { o -> inp.copyTo(o) }
                }
            }
        }
    }

    /** 解析全部专家 md → CharacterCard（按文件名排序，结果稳定）。 */
    fun loadAll(ctx: Context): List<CharacterCard> {
        release(ctx)
        val dir = File(ctx.filesDir, DIR)
        return (dir.listFiles { f -> f.extension == "md" } ?: emptyArray())
            .sortedBy { it.name }
            .mapNotNull { parse(it) }
    }

    private fun parse(f: File): CharacterCard? {
        val text = runCatching { f.readText() }.getOrNull() ?: return null
        if (!text.startsWith("---")) return null
        val end = text.indexOf("\n---", 3)
        if (end < 0) return null
        val fm = text.substring(3, end).trim()
        val body = text.substring(end + 4).trim()
        if (body.isBlank()) return null

        val kv = mutableMapOf<String, String>()
        fm.lines().forEach { line ->
            val i = line.indexOf(':')
            if (i > 0) kv[line.substring(0, i).trim()] = line.substring(i + 1).trim()
        }
        val name = kv["name"]?.takeIf { it.isNotBlank() } ?: f.nameWithoutExtension
        val display = kv["displayName"]?.takeIf { it.isNotBlank() } ?: name
        val desc = kv["description"]?.takeIf { it.isNotBlank() } ?: ""
        val category = kv["category"]?.takeIf { it.isNotBlank() } ?: "通用"
        val skills = kv["skills"]?.parseList() ?: emptyList()
        return CharacterCard(
            id = "expert_$name",
            name = display,
            avatar = avatarFor(category),
            description = desc,
            personality = "",
            scenario = "专家预设（$category）",
            systemPrompt = body,
            tags = (listOf(category) + skills).distinct(),
            creatorNotes = "来自机枢专家预设库",
            delegatable = true,
            enabled = true,
        )
    }

    private fun String.parseList(): List<String> =
        trim().removePrefix("[").removeSuffix("]")
            .split(",")
            .map { it.trim().trim('"', '\'') }
            .filter { it.isNotBlank() }

    private fun avatarFor(category: String): String = when (category) {
        "dev" -> "💻"
        "design" -> "🎨"
        "data" -> "📊"
        "write" -> "✍️"
        "life" -> "🌿"
        "health" -> "💪"
        "team" -> "👥"
        else -> "🎓"
    }
}
