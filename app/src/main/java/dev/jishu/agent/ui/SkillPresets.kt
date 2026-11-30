package dev.jishu.agent.ui

import android.content.Context
import dev.jishu.agent.tools.SkillImporter
import java.io.File
import java.security.MessageDigest

/**
 * 技能预设库：把 assets/skills 下的 SKILL.md 释放并装入 filesDir/skills，
 * 让 SkillTool 直接能列出/读取，与用户手动导入的技能同目录。
 */
object SkillPresets {

    private const val DIR = "skills"
    private const val PREF = "skills_seed"

    /** 一次 seed 的结果，便于日志/自检观察升级是否发生 */
    data class Result(val added: Int, val upgraded: Int, val unchanged: Int, val kept: Int)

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

    /**
     * 按名同步内置技能，每次启动跑一次。
     *
     * 三种情形分得很清：
     * 1. 设备上没有 → 装上；
     * 2. 有、且和 assets 这版一致 → 什么都不做；
     * 3. 有、但装的是旧版 → 覆盖升级。
     *
     * 第 3 条是这次修的重点。以前是「同名一律跳过」，本意是保住用户手改的技能，
     * 代价却是内置技能一旦出错就永久修不掉 —— 老用户升级 APK 也拿不到修好的手册。
     * 现在用 SharedPreferences 记「上次装进去的那版内容 hash」当基线：
     * - 当前文件 hash == 基线 → 用户没动过，放心覆盖；
     * - 当前文件 hash != 基线 → 用户改过，保住用户的 SKILL.md，
     *   把新版另存为 SKILL.md.new 供对比，绝不悄悄吞掉别人的编辑；
     * - 没有基线（老版本装的，从没记过）→ 视为未改动，升级。
     */
    fun seed(ctx: Context): Result {
        release(ctx)
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val edit = sp.edit()
        val dir = File(ctx.filesDir, "skills_assets")
        var added = 0
        var upgraded = 0
        var unchanged = 0
        var kept = 0

        (dir.listFiles { d -> d.isDirectory } ?: emptyArray())
            .sortedBy { it.name }
            .forEach { d ->
                val md = File(d, "SKILL.md")
                if (!md.isFile) return@forEach
                val text = runCatching { md.readText() }.getOrNull() ?: return@forEach
                val name = SkillImporter.sanitize(skillName(text) ?: d.name)
                val assetHash = hash(text)
                val target = File(SkillImporter.skillsDir(ctx), name)
                val installed = File(target, "SKILL.md")
                val baseline = sp.getString("h_$name", null)

                // 1. 没装过 → 装上
                if (!installed.isFile) {
                    if (runCatching { SkillImporter.create(ctx, name, text) }.isSuccess) {
                        added++
                        edit.putString("h_$name", assetHash)
                    }
                    return@forEach
                }

                val curHash = runCatching { hash(installed.readText()) }.getOrNull()

                // 2. 已经是这版
                if (curHash == assetHash) {
                    unchanged++
                    if (baseline != assetHash) edit.putString("h_$name", assetHash)
                    return@forEach
                }

                // 3a. 用户改过 → 保用户的，新版另存
                if (baseline != null && curHash != baseline) {
                    // 只在这次真有新版时才落 .new，避免每次启动重复写同一个文件
                    if (baseline != assetHash) {
                        runCatching { File(target, "SKILL.md.new").writeText(text) }
                    }
                    kept++
                    edit.putString("h_$name", assetHash)
                    return@forEach
                }

                // 3b. 没动过（或老版本无基线）→ 覆盖升级
                if (runCatching { SkillImporter.create(ctx, name, text) }.isSuccess) upgraded++
                edit.putString("h_$name", assetHash)
            }
        edit.apply()
        return Result(added, upgraded, unchanged, kept)
    }

    /** 内容指纹：用来判断「装的是不是这一版」「用户是否改过」 */
    private fun hash(text: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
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
