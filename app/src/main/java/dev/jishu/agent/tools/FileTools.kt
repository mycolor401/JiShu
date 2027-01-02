package dev.jishu.agent.tools

import android.os.Build
import android.os.Environment
import dev.jishu.agent.core.LeastPrivilege
import dev.jishu.agent.core.PathVerdict
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.core.safe
import dev.jishu.agent.core.safeOrNull
import org.json.JSONObject
import java.io.File
import java.nio.file.FileSystems

/**
 * 文件工具组。路径规则：
 *   "~/x"   → App 私有 files 目录
 *   "/x"    → 绝对路径
 *   "x/y"   → 相对 files 目录
 * 非本 App 目录若无权限，请改用 sh + root=true。
 */
/**
 * 读时记指纹（mtime+size），写/改前校验：
 * 文件被其他会话或外部进程改过就拒绝写入，要求先重读，避免静默覆盖别人的改动。
 *
 * **键必须带会话 id**（[StampKey]）：旧实现只按绝对路径建键，于是两个会话并行时
 * A 读完文件、B 写同一个文件（B 会 mark，刷新了全局时间戳），A 再写时 `check` 比对的是
 * B 写后的值 —— 看起来「仍是最新」，A 就把 B 刚写的内容覆盖了，跨会话保护形同虚设。
 * 按 (sessionId, path) 分键后，每个会话只看得见自己的观测值：B 的写不会让 A 的指纹变新，
 * A 的 check 仍然发现文件变了，于是要求 A 重新 read（这本来就是想要的行为）。
 *
 * 线程安全：并行只读批次（引擎在「整批只读」时会并发跑工具）会同时 mark，
 * 旧实现用的 `mutableMapOf` 并发写会破坏内部结构 —— 改用 [ConcurrentHashMap]。
 */
internal object FileStamps {

    private data class StampKey(val sessionId: Long, val path: String)

    private val stamps = java.util.concurrent.ConcurrentHashMap<StampKey, Pair<Long, Long>>()

    fun mark(sessionId: Long, f: File) {
        stamps[StampKey(sessionId, f.absolutePath)] = f.lastModified() to f.length()
    }

    /** 返回 null 表示可以写；非 null 是拒绝原因。 */
    fun check(sessionId: Long, f: File): String? {
        val seen = stamps[StampKey(sessionId, f.absolutePath)] ?: return null
        val now = f.lastModified() to f.length()
        if (now != seen) {
            return "STALE_FILE：${f.absolutePath} 在你读取后被其他会话/进程改过" +
                "（读取时 ${seen.first}/${seen.second}，当前 ${now.first}/${now.second}）。" +
                "为避免覆盖别人的改动，请先重新 read 该文件再写。"
        }
        return null
    }

    /** 清掉某个会话的全部指纹（会话删除时调用，避免表无限长）。 */
    fun clearSession(sessionId: Long) {
        stamps.keys.removeIf { it.sessionId == sessionId }
    }
}

internal fun resolvePath(rt: ToolRuntime, raw: String): File {
    val p = raw.trim()
    if (p.isEmpty()) throw ToolError("path 不能为空")
    return when {
        p == "~" -> rt.filesDir
        p.startsWith("~/") -> File(rt.filesDir, p.substring(2))
        p.startsWith("/") -> File(p)
        else -> File(rt.filesDir, p)
    }
}

/**
 * 外部存储上「没有权限」会被 java.io.File 伪装成「不存在」：
 * exists() 返回 false，紧接着就报「文件不存在」，根因完全看不出来。
 * 报错前先判一次，直接把该去开什么权限说清楚。
 */
internal fun missingMsg(f: File): String {
    val p = f.absolutePath
    val external = p.startsWith("/sdcard") || p.startsWith("/storage/") || p.startsWith("/mnt/user")
    val denied = external && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        !Environment.isExternalStorageManager()
    return if (denied)
        "读不到 ${f.absolutePath}：本应用没有外部存储访问权限（不是文件不存在）。" +
            "请到系统设置给「机枢」开启「所有文件访问权限」，或改用 sh + root=true 查看"
    else "文件不存在：${f.absolutePath}"
}

private fun humanSize(bytes: Long): String = when {
    bytes < 1024 -> "${bytes}B"
    bytes < 1024 * 1024 -> "${bytes / 1024}K"
    else -> String.format("%.1fM", bytes / 1048576.0)
}

class ReadTool : Tool {
    override val spec = ToolSpec(
        "read",
        "读取文本文件，返回带行号的内容。",
        objectSchema(
            mapOf(
                "path" to prop("string", "文件路径"),
                "offset" to prop("integer", "起始行号，从 1 开始，默认 1"),
                "limit" to prop("integer", "最多读取行数，默认 400，上限 2000"),
            ),
            listOf("path"),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val f = resolvePath(rt, args.optString("path"))
        if (!f.exists()) throw ToolError(missingMsg(f))
        if (f.isDirectory) throw ToolError("${f.absolutePath} 是目录，请用 ls")
        if (f.length() > 4L * 1024 * 1024) throw ToolError("文件过大（${humanSize(f.length())}），请用 sh 的 head/sed 截取")
        val offset = args.optInt("offset", 1).coerceAtLeast(1)
        val limit = args.optInt("limit", 400).coerceIn(1, 2000)
        val lines = f.readLines()
        if (offset > lines.size) return "（文件共 ${lines.size} 行，offset=$offset 超出范围）"
        val end = minOf(lines.size, offset - 1 + limit)
        val sb = StringBuilder()
        for (i in offset - 1 until end) {
            sb.append(i + 1).append('\t').append(lines[i]).append('\n')
        }
        if (end < lines.size) sb.append("…（还有 ${lines.size - end} 行，用 offset=${end + 1} 继续）\n")
        FileStamps.mark(rt.sessionId, f)
        return sb.toString()
    }
}

class WriteTool : Tool {
    override val spec = ToolSpec(
        "write",
        "写入文件（覆盖）。",
        objectSchema(
            mapOf(
                "path" to prop("string", "文件路径"),
                "content" to prop("string", "完整文件内容"),
            ),
            listOf("path", "content"),
        ),
        Risk.MEDIUM,
    )

    /** 路径级 DENY 接进 write（复审补遗 8）：系统关键路径按 HIGH，run 里直接拒绝 */
    override fun riskFor(args: JSONObject): Risk {
        val p = args.optString("path").trim()
        return if (p.startsWith("/") && LeastPrivilege.checkPath(p, write = true) == PathVerdict.DENY) {
            Risk.HIGH
        } else {
            Risk.MEDIUM
        }
    }

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val f = resolvePath(rt, args.optString("path"))
        if (LeastPrivilege.checkPath(f.absolutePath, write = true) == PathVerdict.DENY) {
            throw ToolError("最小权限拒绝：不能写入系统关键路径 ${'$'}{f.absolutePath}")
        }
        val content = args.optString("content")
        if (f.exists() && f.isDirectory) throw ToolError("${f.absolutePath} 是目录")
        FileStamps.check(rt.sessionId, f)?.let { throw ToolError(it) }
        f.parentFile?.mkdirs()
        val existed = f.exists()
        if (existed) rt.saveCheckpoint(f.absolutePath)
        f.writeText(content)
        FileStamps.mark(rt.sessionId, f)
        return "已写入 ${f.absolutePath}（${content.length} 字符${if (existed) "，覆盖前已建检查点" else ""}）"
    }
}

class EditTool : Tool {
    override val spec = ToolSpec(
        "edit",
        """对文件做精确字符串替换。old 必须在文件中唯一出现（否则报错，请带更多上下文），
除非 replace_all=true。修改前会自动建 checkpoint。""",
        objectSchema(
            mapOf(
                "path" to prop("string", "文件路径"),
                "old" to prop("string", "要被替换的原文（含缩进，必须唯一）"),
                "new" to prop("string", "替换后的内容"),
                "replace_all" to prop("boolean", "是否替换全部出现，默认 false"),
            ),
            listOf("path", "old", "new"),
        ),
        Risk.MEDIUM,
    )

    /** 同 write：路径级 DENY 接进 edit（复审补遗 8） */
    override fun riskFor(args: JSONObject): Risk {
        val p = args.optString("path").trim()
        return if (p.startsWith("/") && LeastPrivilege.checkPath(p, write = true) == PathVerdict.DENY) {
            Risk.HIGH
        } else {
            Risk.MEDIUM
        }
    }

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val f = resolvePath(rt, args.optString("path"))
        if (LeastPrivilege.checkPath(f.absolutePath, write = true) == PathVerdict.DENY) {
            throw ToolError("最小权限拒绝：不能修改系统关键路径 ${'$'}{f.absolutePath}")
        }
        if (!f.exists()) throw ToolError(missingMsg(f))
        val old = args.optString("old")
        val new = args.optString("new")
        if (old.isEmpty()) throw ToolError("old 不能为空")
        val text = f.readText()
        val count = run {
            var c = 0
            var i = text.indexOf(old)
            while (i >= 0) { c++; i = text.indexOf(old, i + old.length) }
            c
        }
        if (count == 0) throw ToolError("文件中找不到该片段。请先 read 确认原文（注意缩进与空白）")
        val all = args.optBoolean("replace_all", false)
        if (count > 1 && !all) throw ToolError("该片段出现 $count 次，不唯一。请补充上下文，或设 replace_all=true")
        FileStamps.check(rt.sessionId, f)?.let { throw ToolError(it) }
        rt.saveCheckpoint(f.absolutePath)
        val out = if (all) text.replace(old, new) else text.replaceFirst(old, new)
        f.writeText(out)
        FileStamps.mark(rt.sessionId, f)
        return "已修改 ${f.name}：替换 $count 处（${text.length}→${out.length} 字符）"
    }
}

class LsTool : Tool {
    override val spec = ToolSpec(
        "ls",
        "列出目录内容（名称/类型/大小）。最多 400 项。",
        objectSchema(
            mapOf("path" to prop("string", "目录路径，默认 ~")),
            emptyList(),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val f = resolvePath(rt, args.optString("path").ifBlank { "~" })
        if (!f.exists()) throw ToolError(missingMsg(f))
        if (!f.isDirectory) return "${f.absolutePath} 是文件，${humanSize(f.length())}"
        val entries = f.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            ?: throw ToolError("无法读取目录（权限不足？）: ${f.absolutePath}")
        if (entries.isEmpty()) return "（空目录）${f.absolutePath}"
        val sb = StringBuilder("${f.absolutePath}\n")
        entries.take(400).forEach { e ->
            sb.append(if (e.isDirectory) "d " else "- ").append(e.name)
            if (e.isFile) sb.append("  ").append(humanSize(e.length()))
            sb.append('\n')
        }
        if (entries.size > 400) sb.append("…（共 ${entries.size} 项，已截断）\n")
        return sb.toString()
    }
}

class GlobTool : Tool {
    override val spec = ToolSpec(
        "glob",
        """按 glob 模式查找文件，例如 "**/*.kt"、"*.md"。返回匹配的相对路径。""",
        objectSchema(
            mapOf(
                "pattern" to prop("string", "glob 模式，支持 ** 递归"),
                "base" to prop("string", "搜索根目录，默认 ~"),
            ),
            listOf("pattern"),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val base = resolvePath(rt, args.optString("base").ifBlank { "~" })
        if (!base.isDirectory) throw ToolError("base 不是目录：${base.absolutePath}")
        val pattern = args.optString("pattern")
        val matcher = FileSystems.getDefault().getPathMatcher("glob:$pattern")
        val hits = mutableListOf<String>()
        base.walkTopDown().maxDepth(12).forEach { f ->
            if (hits.size >= 400) return@forEach
            if (f == base) return@forEach
            val rel = base.toPath().relativize(f.toPath())
            if (matcher.matches(rel) || matcher.matches(f.toPath())) {
                hits += rel.toString() + if (f.isDirectory) "/" else ""
            }
        }
        if (hits.isEmpty()) return "（无匹配：$pattern @ ${base.absolutePath}）"
        return "匹配 ${hits.size} 项（base=${base.absolutePath}）：\n" + hits.joinToString("\n")
    }
}

class GrepTool : Tool {
    override val spec = ToolSpec(
        "grep",
        "在目录内按正则搜内容，返回 文件:行号: 内容。",
        objectSchema(
            mapOf(
                "pattern" to prop("string", "正则表达式"),
                "base" to prop("string", "搜索根目录，默认 ~"),
                "include" to prop("string", "只搜匹配该 glob 的文件，如 *.kt（可选）"),
                "ignore_case" to prop("boolean", "是否忽略大小写，默认 true"),
            ),
            listOf("pattern"),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val base = resolvePath(rt, args.optString("base").ifBlank { "~" })
        if (!base.exists()) throw ToolError(missingMsg(base))
        val flags = if (args.optBoolean("ignore_case", true)) RegexOption.IGNORE_CASE else null
        val re = runCatching { Regex(args.optString("pattern"), setOfNotNull(flags)) }
            .getOrElse { throw ToolError("正则非法：${it.message}") }
        val include = args.optString("include").takeIf { it.isNotBlank() }
        val incMatcher = include?.let {
            FileSystems.getDefault().getPathMatcher("glob:$it")
        }
        val sb = StringBuilder()
        var hits = 0
        val files = if (base.isFile) listOf(base) else base.walkTopDown().maxDepth(12).filter { it.isFile }.toList()
        for (f in files) {
            if (hits >= 200) break
            if (incMatcher != null && !incMatcher.matches(f.name.let { java.nio.file.Paths.get(it) })) continue
            if (f.length() > 2L * 1024 * 1024) continue
            val lines = safeOrNull("file.grep.read:${f.absolutePath}") { f.readLines() } ?: continue
            lines.forEachIndexed { i, line ->
                if (hits < 200 && re.containsMatchIn(line)) {
                    sb.append(f.absolutePath).append(':').append(i + 1).append(": ")
                        .append(line.trim().take(240)).append('\n')
                    hits++
                }
            }
        }
        if (hits == 0) return "（无命中：${args.optString("pattern")}）"
        return "命中 $hits 条：\n$sb"
    }
}

/**
 * 目录树：一次看清项目/相册/下载目录的结构，省掉十几轮 ls。
 */
class DirectoryTreeTool : Tool {
    override val spec = ToolSpec(
        "directory_tree",
        """树形列目录，一次看清层级。只看一层用 ls。""",
        objectSchema(
            mapOf(
                "path" to prop("string", "目录路径"),
                "max_depth" to prop("integer", "递归深度，默认 3"),
                "show_hidden" to prop("boolean", "含隐藏文件，默认 false"),
                "max_entries" to prop("integer", "最多项数，默认 400"),
            ),
            listOf("path"),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val dir = resolvePath(rt, args.optString("path"))
        if (!dir.exists()) throw ToolError(missingMsg(dir))
        if (!dir.isDirectory) throw ToolError("不是目录：${dir.absolutePath}（用 read 读文件）")
        val maxDepth = args.optInt("max_depth", 3).coerceIn(1, 8)
        val showHidden = args.optBoolean("show_hidden", false)
        val maxEntries = args.optInt("max_entries", 400).coerceIn(20, 3000)

        val sb = StringBuilder()
        sb.append(dir.absolutePath).append('/').append('\n')
        var count = 0
        var truncated = false

        fun walk(d: java.io.File, depth: Int) {
            if (depth > maxDepth || truncated) return
            val kids = safeOrNull("dir.list:${d.absolutePath}") { d.listFiles() } ?: return
            val list = kids
                .filter { showHidden || !it.name.startsWith(".") }
                .sortedWith(compareByDescending<java.io.File> { it.isDirectory }.thenBy { it.name.lowercase() })
            for (f in list) {
                if (count >= maxEntries) { truncated = true; return }
                count++
                sb.append("  ".repeat(depth - 1))
                sb.append(if (f.isDirectory) "📁 " else "📄 ")
                sb.append(f.name)
                if (f.isDirectory) {
                    val n = safe("dir.count:${f.name}", 0) { f.list()?.size ?: 0 }
                    sb.append("/ (").append(n).append(')')
                } else {
                    sb.append(" (").append(humanSize(f.length())).append(')')
                }
                sb.append('\n')
                if (f.isDirectory) walk(f, depth + 1)
            }
        }
        walk(dir, 1)
        if (count == 0) sb.append("（空目录）\n")
        if (truncated) sb.append("…（已达 $maxEntries 项上限，可缩小 max_depth 或指定子目录）\n")
        return sb.toString().trimEnd()
    }
}

/**
 * 批量读文件：一次把多个文件内容取回来，处理一个模块时少跑十几轮。
 */
class ReadMultipleTool : Tool {
    override val spec = ToolSpec(
        "read_multiple_files",
        """一次读多个文件，各带文件名分隔。单文件大用 read 分段。""",
        objectSchema(
            mapOf(
                "paths" to JSONObject().apply {
                    put("type", "array")
                    put("description", "文件路径数组")
                    put("items", JSONObject().put("type", "string"))
                },
                "max_lines" to prop("integer", "每文件行数上限，默认 200"),
            ),
            listOf("paths"),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val arr = args.optJSONArray("paths") ?: throw ToolError("需要 paths 数组")
        if (arr.length() == 0) throw ToolError("paths 不能为空")
        if (arr.length() > 20) throw ToolError("一次最多读 20 个文件（收到 ${arr.length()} 个），请分批")
        val maxLines = args.optInt("max_lines", 200).coerceIn(10, 2000)
        val sb = StringBuilder()
        var okCount = 0
        for (i in 0 until arr.length()) {
            val raw = arr.optString(i)
            val f = safeOrNull("path.resolve:$raw") { resolvePath(rt, raw) }
            if (f == null) {
                sb.append("===== $raw =====\n读取失败：路径无效\n\n")
                continue
            }
            sb.append("===== ").append(f.absolutePath).append(" =====\n")
            if (!f.exists()) { sb.append(missingMsg(f)).append("\n\n"); continue }
            if (f.isDirectory) { sb.append("这是目录，用 ls 或 directory_tree\n\n"); continue }
            if (f.length() > 3_000_000) { sb.append("文件过大（${humanSize(f.length())}），请用 read + offset/limit 分段读\n\n"); continue }
            val lines = safe("read.lines:${f.absolutePath}", null as List<String>?) { f.readLines() }
            if (lines == null) { sb.append("读取失败：见 engine.log 的 read.lines 记录\n\n"); continue }
            okCount++
            lines.take(maxLines).forEachIndexed { idx, line -> sb.append(idx + 1).append('\t').append(line).append('\n') }
            if (lines.size > maxLines) sb.append("…（共 ${lines.size} 行，已截断到 $maxLines 行）\n")
            sb.append('\n')
        }
        if (okCount == 0) return sb.toString().trimEnd() + "\n\n（没有成功读到任何文件）"
        return sb.toString().trimEnd()
    }
}
