package dev.jishu.agent.ui

import android.content.Context
import dev.jishu.agent.tools.SkillImporter
import java.io.File

/**
 * 技能预设库：把 assets/skills 下的 SKILL.md 释放并装入 filesDir/skills，
 * 让 SkillTool 直接能列出/读取，与用户手动导入的技能同目录。
 */
object SkillPresets {

    private const val DIR = "skills"

    /** 释放 assets/skills 到 filesDir/skills_assets（中转，避免与 skills 目录混淆）。 */
    fun release(ctx: Context) {
        runCatching {
            val out = File(ctx.filesDir, "skills_assets").apply { mkdirs() }
            ctx.assets.list(DIR)?.forEach { skillDir ->
                val src = ctx.assets.open("$DIR/$skillDir/SKILL.md")
                val dstDir = File(out, skillDir).apply { mkdirs() }
                src.use { inp ->
                    File(dstDir, "SKILL.md").outputStream().use { o -> inp.copyTo(o) }
                }
            }
        }
    }

    /** 装入全部预设技能；返回 (新增数, 已存在跳过数)。 */
    fun seed(ctx: Context): Pair<Int, Int> {
        release(ctx)
        val dir = File(ctx.filesDir, "skills_assets")
        var added = 0
        var skipped = 0
        (dir.listFiles { d -> d.isDirectory } ?: emptyArray())
            .sortedBy { it.name }
            .forEach { d ->
                val md = File(d, "SKILL.md")
                if (!md.isFile) return@forEach
                val text = runCatching { md.readText() }.getOrNull() ?: return@forEach
                val name = skillName(text) ?: d.name
                val target = File(SkillImporter.skillsDir(ctx), SkillImporter.sanitize(name))
                if (File(target, "SKILL.md").isFile) {
                    skipped++
                    return@forEach
                }
                val ok = runCatching { SkillImporter.create(ctx, name, text) }.isSuccess
                if (ok) added++ else skipped++
            }
        return added to skipped
    }

    /** 从 frontmatter 取 name；没有 frontmatter 或没有 name 时返回 null。 */
    private fun skillName(text: String): String? {
        if (!text.startsWith("---")) return null
        val end = text.indexOf("\n---", 3)
        if (end < 0) return null
        text.substring(3, end).lines().forEach { line ->
            if (line.startsWith("name:")) {
                return line.substringAfter(':').trim().takeIf { it.isNotBlank() }
            }
        }
        return null
    }
}
