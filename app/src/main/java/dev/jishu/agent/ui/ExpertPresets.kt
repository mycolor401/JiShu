package dev.jishu.agent.ui

import android.content.Context
import java.io.File

/**
 * 专家预设库：把 assets/experts/ 下的 md（YAML frontmatter + 正文）解析成角色卡。
 * 这是内置专业角色的唯一正文来源（早期代码里硬编码的预置角色已并入这里，
 * 映射见 CharacterPresets.LEGACY_PRESET_ALIASES），用户可在角色页停用/编辑/委派。
 */
object ExpertPresets {

    private const val DIR = "experts"

    /** 释放 assets/experts 到 files 目录（每次启动覆盖，保持与 APK 同步）。 */
    fun release(ctx: Context) {
        runCatching {
            val out = File(ctx.filesDir, DIR).apply { mkdirs() }
            val names = ctx.assets.list(DIR)?.filter { it.endsWith(".md") } ?: emptyList()
            names.forEach { name ->
                val dst = File(out, name)
                ctx.assets.open("$DIR/$name").use { inp ->
                    dst.outputStream().use { o -> inp.copyTo(o) }
                }
            }
            // 镜像同步：assets 里已经不存在的 md 必须从释放目录删掉。
            // 只覆盖不删除会留下「改名/下架的旧专家卡」——本机实测就有
            // files/experts/aimini-android-dev.md 从上一个版本一直留着，
            // 角色库的「专家预设」选择器因此会继续列出那张写着旧技术栈的卡，
            // 用户选中后就得到一份与本项目实际代码完全不符的人设。
            // 这个目录纯粹是 assets 的落地副本（用户自己的角色存在角色库 JSON 里），
            // 所以删多余文件不会碰到用户数据。
            val keep = names.toSet()
            out.listFiles { f -> f.isFile && f.extension == "md" }
                ?.filter { it.name !in keep }
                ?.forEach { it.delete() }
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
            // tags 只放分类等「给人看」的标签，技能名单独进 skills 字段——它是要真正
            // 注入人设块、驱动 skill_read 的配置，混在标签里会被当成纯展示信息。
            tags = listOf(category),
            skills = skills,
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
