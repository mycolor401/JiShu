package dev.jishu.agent.tools

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * 技能安装器：把用户给的一个 .md 或 .zip 变成 skills/<技能名>/SKILL.md。
 *
 * 为什么要有这一层：技能目录在 filesDir 私有区，手机自带的文件管理器根本进不去，
 * 「自己放进去」对普通用户等于不可用。所以只能由 App 主动把文件搬进来。
 *
 * 四条硬约束：
 * 1. 只认 SKILL.md。没有 SKILL.md 的包什么都不装 —— 否则技能列表会被杂物塞满。
 * 2. 解压防路径穿越。zip entry 写 "../" 是常见攻击面，落在缓存目录里同样能越界写。
 * 3. 大小和条目数封顶。技能是给人看的文字，2MB/300 条远远够；不封顶会被大包卡死主线程。
 * 4. 名字必须合法化。技能名直接做目录名，带斜杠会写到 skills/ 外面去。
 */
object SkillImporter {

    /** 单个 SKILL.md 上限 */
    private const val MAX_MD = 2 * 1024 * 1024
    /** 一次导入的解压总量上限 */
    private const val MAX_TOTAL = 8L * 1024 * 1024
    /** zip 条目数上限 */
    private const val MAX_ENTRIES = 300

    data class Installed(val name: String, val overwrote: Boolean)

    fun skillsDir(ctx: Context): File = File(ctx.filesDir, "skills").apply { mkdirs() }

    /**
     * 技能名合法化：路径分隔符与保留字符换成短横，去掉首尾空白和点。
     * 必须以「目录里能存在、且不会跑到 skills 外面」为准。
     */
    fun sanitize(raw: String): String {
        val s = raw.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]+"), "-")
            .replace(Regex("-{2,}"), "-")
            .trim(' ', '-', '.')
            .take(40)
        return if (s.isBlank()) "skill-${System.currentTimeMillis() % 100000}" else s
    }

    /** 从 SAF 给的文件导入：按内容魔数自动识别 zip / markdown */
    fun import(ctx: Context, uri: Uri, displayName: String? = null): Installed {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytesLimited(MAX_TOTAL) }
            ?: throw IllegalStateException("读不到文件（权限被拒，或文件已被移走）")
        if (bytes.isEmpty()) throw IllegalStateException("文件是空的")
        val isZip = bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()
        return if (isZip) importZip(ctx, bytes, displayName) else importMarkdown(ctx, bytes, displayName)
    }

    /** App 内新建 / 改写技能 */
    fun create(ctx: Context, rawName: String, markdown: String): Installed {
        val text = markdown.trim()
        if (text.isEmpty()) throw IllegalStateException("内容不能为空")
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_MD) throw IllegalStateException("内容太大（超过 ${MAX_MD / 1024 / 1024} MB）")
        val name = sanitize(rawName.ifBlank { titleOf(text) ?: "skill" })
        return installDir(ctx, name, mapOf("SKILL.md" to bytes))
    }

    fun read(ctx: Context, name: String): String {
        val md = File(skillsDir(ctx), sanitize(name)).let { File(it, "SKILL.md") }
        if (!md.isFile) throw IllegalStateException("技能不存在：$name")
        return md.readText()
    }

    fun delete(ctx: Context, name: String): Boolean {
        val dir = File(skillsDir(ctx), sanitize(name))
        // 二次确认：目标必须在 skills/ 之内，否则宁可不删
        val base = skillsDir(ctx).canonicalPath + File.separator
        if (!dir.canonicalPath.startsWith(base)) return false
        return dir.deleteRecursively()
    }

    // ---------------- 内部实现 ----------------

    private fun importMarkdown(ctx: Context, bytes: ByteArray, displayName: String?): Installed {
        var text = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
        if (text.isBlank()) throw IllegalStateException("文件内容为空")
        val name = sanitize(
            titleOf(text) ?: displayName?.substringBeforeLast('.') ?: "skill"
        )
        return installDir(ctx, name, mapOf("SKILL.md" to text.toByteArray(Charsets.UTF_8)))
    }

    private fun importZip(ctx: Context, bytes: ByteArray, displayName: String?): Installed {
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0L
        var count = 0
        ZipInputStream(bytes.inputStream()).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                count++
                if (count > MAX_ENTRIES) throw IllegalStateException("包内文件太多（上限 $MAX_ENTRIES 个）")
                val raw = e.name.replace('\\', '/')
                // 跳过目录项和 macOS 打包垃圾
                if (e.isDirectory) continue
                if (raw.startsWith("__MACOSX/") || raw.endsWith(".DS_Store")) continue
                val rel = safeRelPath(raw)
                    ?: throw IllegalStateException("包内路径非法，已拒绝：${e.name}")
                val data = zin.readBytesLimited(MAX_TOTAL - total)
                total += data.size
                entries[rel] = data
            }
        }
        if (entries.isEmpty()) throw IllegalStateException("压缩包里没有文件")

        // SKILL.md 可以在根目录，也可以在一层子目录里（多数人压缩时多套了一层文件夹）
        val mdKey = entries.keys.firstOrNull { it.equals("SKILL.md", ignoreCase = true) }
            ?: entries.keys
                .filter { it.endsWith("/SKILL.md", true) && it.count { c -> c == '/' } == 1 }
                .minByOrNull { it.length }
            ?: throw IllegalStateException("没找到 SKILL.md。技能包根目录（或一层子目录）里要有 SKILL.md")

        val prefix = mdKey.substringBeforeLast('/', "")
        val files = if (prefix.isEmpty()) {
            entries
        } else {
            entries.filterKeys { it.startsWith("$prefix/") }
                .mapKeys { (k, _) -> k.removePrefix("$prefix/") }
        }

        val mdRel = if (prefix.isEmpty()) mdKey else mdKey.removePrefix("$prefix/")
        val hint = if (prefix.isNotEmpty()) prefix.substringAfterLast('/') else displayName?.substringBeforeLast('.')
        val title = titleOf(String(files.getValue(mdRel), Charsets.UTF_8))
        val name = sanitize(hint?.takeIf { it.isNotBlank() } ?: title ?: "skill")
        return installDir(ctx, name, files)
    }

    /** 把一组相对路径文件写进 skills/<name>/；已存在则整目录替换（语义上等于「更新技能」） */
    private fun installDir(ctx: Context, name: String, files: Map<String, ByteArray>): Installed {
        val dst = File(skillsDir(ctx), name)
        val existed = dst.exists()
        if (existed) dst.deleteRecursively()
        dst.mkdirs()
        val base = dst.canonicalPath + File.separator
        try {
            files.forEach { (rel, data) ->
                val f = File(dst, rel)
                if (!f.canonicalPath.startsWith(base)) throw IllegalStateException("包内路径非法：$rel")
                f.parentFile?.mkdirs()
                f.writeBytes(data)
            }
        } catch (e: Throwable) {
            // 写一半失败就整个撤掉，不留残缺技能
            dst.deleteRecursively()
            throw e
        }
        return Installed(name, existed)
    }

    private fun titleOf(text: String): String? = text.lineSequence()
        .take(6)
        .map { it.trim() }
        .firstOrNull { it.startsWith("# ") }
        ?.removePrefix("# ")
        ?.trim()
        ?.take(40)
        ?.takeIf { it.isNotBlank() }

    /**
     * 规范化 zip 内部路径：返回 null 表示必须拒绝。
     * 判据是分段比对，"foo..bar" 这类正常文件名不该被误杀。
     */
    private fun safeRelPath(raw: String): String? {
        val p = raw.replace('\\', '/')
        if (p.isBlank() || p.startsWith("/") || p.contains(':')) return null
        val parts = p.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty() || parts.any { it == ".." || it == "." }) return null
        return parts.joinToString("/")
    }

    private fun InputStream.readBytesLimited(limit: Long): ByteArray {
        if (limit <= 0) throw IllegalStateException("内容超出大小上限")
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = read(buf)
            if (n < 0) break
            total += n
            if (total > limit) throw IllegalStateException("内容太大（上限 ${MAX_TOTAL / 1024 / 1024} MB）")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
