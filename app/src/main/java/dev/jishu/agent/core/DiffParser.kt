package dev.jishu.agent.core

/**
 * unified diff 解析（纯逻辑，可 JVM 单测）。
 *
 * 输入来自 git diff（`git diff main...branch`）或审批请求里的 write/edit diff；
 * 输出结构给 DiffView 渲染用，不依赖任何 Android 类型。
 */
enum class DiffLineType { ADD, DEL, CTX, META }

data class DiffLine(
    val type: DiffLineType,
    val oldNo: Int? = null,
    val newNo: Int? = null,
    val text: String = "",
)

data class Hunk(
    val oldStart: Int,
    val oldCount: Int,
    val newStart: Int,
    val newCount: Int,
    val lines: List<DiffLine> = emptyList(),
    /** 合成 hunk（审批预览没有 @@ 头）：不显示「@@ -0,0 +0,0 @@」头行 */
    val synthetic: Boolean = false,
)

data class FileDiff(
    val oldPath: String = "",
    val newPath: String = "",
    val isBinary: Boolean = false,
    val isRename: Boolean = false,
    val hunks: List<Hunk> = emptyList(),
) {
    val path: String get() = newPath.ifBlank { oldPath }
    val added: Int get() = hunks.sumOf { h -> h.lines.count { it.type == DiffLineType.ADD } }
    val removed: Int get() = hunks.sumOf { h -> h.lines.count { it.type == DiffLineType.DEL } }
    val isEmpty: Boolean get() = hunks.isEmpty() && !isBinary && !isRename
}

object DiffParser {

    private val HUNK_RE = Regex("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@(.*)$")

    fun parse(text: String): List<FileDiff> {
        if (text.isBlank()) return emptyList()
        val strict = parseStrict(text)
        if (strict.isNotEmpty()) return strict
        return parsePreview(text)
    }

    private fun parseStrict(text: String): List<FileDiff> {
        if (text.isBlank()) return emptyList()
        val rawLines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        val lines = if (rawLines.isNotEmpty() && rawLines.last().isEmpty()) rawLines.dropLast(1) else rawLines

        val out = ArrayList<FileDiff>()
        var oldPath = ""
        var newPath = ""
        var isBinary = false
        var isRename = false
        var hunks = ArrayList<Hunk>()
        var started = false

        var curHunk: Hunk? = null
        var hunkLines = ArrayList<DiffLine>()
        var oldNo = 0
        var newNo = 0
        var oldRem = 0
        var newRem = 0

        fun flushHunk() {
            val h = curHunk
            if (h != null) {
                hunks.add(h.copy(lines = hunkLines.toList()))
            }
            curHunk = null
            hunkLines = ArrayList()
            oldRem = 0
            newRem = 0
        }

        fun flushFile() {
            flushHunk()
            if (started) {
                out.add(FileDiff(oldPath, newPath, isBinary, isRename, hunks.toList()))
            }
            oldPath = ""
            newPath = ""
            isBinary = false
            isRename = false
            hunks = ArrayList()
            started = false
        }

        fun startFile() {
            flushFile()
            started = true
        }

        for (line in lines) {
            // 1) 正在 hunk 内且还有未消费的行：优先按内容解析（避免把 "---内容" 误当文件头）
            if (curHunk != null && (oldRem > 0 || newRem > 0)) {
                when {
                    line.startsWith("\\") -> {
                        hunkLines.add(DiffLine(DiffLineType.META, text = line.removePrefix("\\").trim()))
                        continue
                    }
                    line.startsWith("+") -> {
                        hunkLines.add(DiffLine(DiffLineType.ADD, newNo = newNo, text = line.drop(1)))
                        newNo += 1
                        newRem = (newRem - 1).coerceAtLeast(0)
                        continue
                    }
                    line.startsWith("-") -> {
                        hunkLines.add(DiffLine(DiffLineType.DEL, oldNo = oldNo, text = line.drop(1)))
                        oldNo += 1
                        oldRem = (oldRem - 1).coerceAtLeast(0)
                        continue
                    }
                    line.startsWith(" ") -> {
                        hunkLines.add(DiffLine(DiffLineType.CTX, oldNo = oldNo, newNo = newNo, text = line.drop(1)))
                        oldNo += 1; newNo += 1
                        oldRem = (oldRem - 1).coerceAtLeast(0)
                        newRem = (newRem - 1).coerceAtLeast(0)
                        continue
                    }
                    line.isEmpty() -> {
                        hunkLines.add(DiffLine(DiffLineType.CTX, oldNo = oldNo, newNo = newNo, text = ""))
                        oldNo += 1; newNo += 1
                        oldRem = (oldRem - 1).coerceAtLeast(0)
                        newRem = (newRem - 1).coerceAtLeast(0)
                        continue
                    }
                }
            }

            // 2) hunk 头（也兼容剩余计数已为 0 后紧跟下一个 hunk）
            val hm = HUNK_RE.matchEntire(line)
            if (hm != null) {
                if (!started) startFile()
                flushHunk()
                val os = hm.groupValues[1].toIntOrNull() ?: 0
                val oc = hm.groupValues[2].toIntOrNull() ?: 1
                val ns = hm.groupValues[3].toIntOrNull() ?: 0
                val nc = hm.groupValues[4].toIntOrNull() ?: 1
                curHunk = Hunk(os, oc, ns, nc)
                oldNo = os
                newNo = ns
                oldRem = oc
                newRem = nc
                continue
            }

            // 3) 文件级头
            when {
                line.startsWith("diff --git ") -> {
                    startFile()
                    val rest = line.removePrefix("diff --git ").trim()
                    val parts = splitGitTokens(rest)
                    if (parts.size >= 2) {
                        oldPath = normalizePath(parts[0])
                        newPath = normalizePath(parts[1])
                    } else if (parts.size == 1) {
                        oldPath = normalizePath(parts[0])
                        newPath = oldPath
                    }
                }
                line.startsWith("--- ") -> {
                    if (!started || curHunk == null && (hunks.isNotEmpty())) {
                        // 上一个文件还没 flush 就遇到新的 ---：视为新文件
                        if (started && hunks.isNotEmpty()) startFile()
                    }
                    if (!started) startFile()
                    oldPath = normalizePath(line.removePrefix("--- "))
                }
                line.startsWith("+++ ") -> {
                    if (!started) startFile()
                    newPath = normalizePath(line.removePrefix("+++ "))
                }
                line.startsWith("rename from ") -> {
                    if (!started) startFile()
                    isRename = true
                    oldPath = normalizePath(line.removePrefix("rename from "))
                }
                line.startsWith("rename to ") -> {
                    if (!started) startFile()
                    isRename = true
                    newPath = normalizePath(line.removePrefix("rename to "))
                }
                line.startsWith("Binary files ") || line == "GIT binary patch" -> {
                    if (!started) startFile()
                    isBinary = true
                }
                // 其他头部（index/new file mode/deleted file mode/similarity index 等）忽略
                else -> {
                    // hunk 剩余计数为 0 后可能还有 "\ No newline at end of file"
                    if (curHunk != null && line.startsWith("\\")) {
                        hunkLines.add(DiffLine(DiffLineType.META, text = line.removePrefix("\\").trim()))
                    }
                }
            }
        }
        flushFile()
        // 过滤既没 hunk 又没二进制/改名信息的空壳
        return out.filterNot { it.isEmpty }
    }

    /**
     * 审批弹窗的 diff 来自 DiffUtil.preview：没有 @@ / diff --git 头，
     * 只有「共 N 行新增、M 行删除」摘要和带「+ 」「- 」「  」前缀的逐行预览。
     * 标准解析结果为空时回退到这里，合成一个 hunk 交给 DiffView 渲染，
     * 避免审批弹窗显示「没有可显示的改动」。
     */
    private fun parsePreview(text: String): List<FileDiff> {
        val rawLines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        val lines = if (rawLines.isNotEmpty() && rawLines.last().isEmpty()) rawLines.dropLast(1) else rawLines
        val hasDiffLine = lines.any { it.startsWith("+ ") || it.startsWith("- ") || it.startsWith("  ") }
        if (!hasDiffLine) return emptyList()
        val outLines = ArrayList<DiffLine>()
        var oldNo = 1
        var newNo = 1
        for (line in lines) {
            when {
                line.startsWith("+ ") ->
                    outLines.add(DiffLine(DiffLineType.ADD, newNo = newNo++, text = line.drop(2)))
                line.startsWith("- ") ->
                    outLines.add(DiffLine(DiffLineType.DEL, oldNo = oldNo++, text = line.drop(2)))
                line.startsWith("  ") ->
                    outLines.add(DiffLine(DiffLineType.CTX, oldNo = oldNo++, newNo = newNo++, text = line.drop(2)))
                else -> outLines.add(DiffLine(DiffLineType.META, text = line))
            }
        }
        return listOf(
            FileDiff(
                oldPath = "",
                newPath = "",
                hunks = listOf(Hunk(0, 0, 0, 0, outLines, synthetic = true)),
            )
        )
    }

    /** 解析 `diff --git "a/foo bar" "b/foo bar"` 这类带引号的路径对（支持反斜杠转义）。 */
    private fun splitGitTokens(rest: String): List<String> {
        val s = rest.trim()
        if (!s.startsWith("\"")) return s.split(" ").filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == ' ' || c == '\t') {
                i++
                continue
            }
            if (c == '"') {
                val sb = StringBuilder()
                i++
                while (i < s.length && s[i] != '"') {
                    if (s[i] == '\\' && i + 1 < s.length) {
                        sb.append(s[i + 1])
                        i += 2
                    } else {
                        sb.append(s[i])
                        i++
                    }
                }
                if (i < s.length) i++
                out.add(sb.toString())
            } else {
                val start = i
                while (i < s.length && s[i] != ' ' && s[i] != '\t') i++
                out.add(s.substring(start, i))
            }
        }
        return out
    }

    private fun normalizePath(raw: String): String {
        var s = raw.trim()
        // 去掉 "--- a/file	2024-01-01" 里的制表符时间戳
        val tab = s.indexOf('\t')
        if (tab >= 0) s = s.substring(0, tab).trim()
        if (s.length >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length - 1)
        }
        if (s == "/dev/null") return ""
        if (s.startsWith("a/") || s.startsWith("b/")) s = s.substring(2)
        return s
    }
}
