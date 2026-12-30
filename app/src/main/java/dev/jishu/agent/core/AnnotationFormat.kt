package dev.jishu.agent.core

/**
 * 文档阅读 / 批注相关纯逻辑：批注拼接格式、长回复判定、Markdown 分块。
 */
data class Annotation(val quote: String, val note: String)

data class DocRequest(
    val title: String,
    val markdown: String,
    val sessionId: Long = 0L,
    val messageIndex: Int = -1,
)

enum class DocBlockKind { HEADING, PARAGRAPH, LIST, CODE, QUOTE }

data class DocBlock(val kind: DocBlockKind, val text: String)

object AnnotationFormat {
    const val MAX_QUOTE = 120

    /** 引用裁剪：换行/制表压成空格、连续空白归一，超长截断加省略号。 */
    fun clipQuote(raw: String, max: Int = MAX_QUOTE): String {
        val flat = raw.replace("\r\n", "\n").replace("\r", "\n")
            .lines().joinToString(" ") { it.trim() }
            .replace(Regex("\\s+"), " ")
            .trim()
        if (flat.length <= max) return flat
        val cut = (max - 1).coerceAtLeast(1)
        return flat.take(cut).trimEnd() + "…"
    }

    fun format(title: String, annotations: List<Annotation>): String {
        if (annotations.isEmpty()) return ""
        val safeTitle = title.trim().ifBlank { "文档" }
        return buildString {
            append("【文档批注】《").append(safeTitle).append("》")
            annotations.forEachIndexed { i, a ->
                append("\n").append(i + 1).append(". 原文：“").append(clipQuote(a.quote)).append("”")
                val note = a.note.trim().ifBlank { "（无批注）" }
                val noteLines = note.replace("\r\n", "\n").replace("\r", "\n").split("\n")
                append("\n   批注：").append(noteLines.first())
                noteLines.drop(1).forEach { append("\n      ").append(it) }
            }
        }
    }

    /** 助手回复是否提供「全屏阅读」：字数 ≥ 800 或含二级标题（## ）。 */
    fun shouldOfferFullscreen(text: String): Boolean =
        text.length >= 800 || text.lineSequence().any { it.trimStart().startsWith("## ") }

    /** Markdown 按块切分：标题 / 段落 / 列表 / 代码块 / 引用。 */
    fun blocks(markdown: String): List<DocBlock> {
        val out = ArrayList<DocBlock>()
        val lines = markdown.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        val para = StringBuilder()

        fun flushPara() {
            val t = para.toString().trim()
            if (t.isNotEmpty()) out.add(DocBlock(DocBlockKind.PARAGRAPH, t))
            para.setLength(0)
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trimStart()
            when {
                trimmed.startsWith("```") -> {
                    flushPara()
                    val sb = StringBuilder()
                    sb.append(line)
                    i += 1
                    while (i < lines.size) {
                        sb.append("\n").append(lines[i])
                        if (lines[i].trimStart().startsWith("```")) {
                            i += 1
                            break
                        }
                        i += 1
                    }
                    out.add(DocBlock(DocBlockKind.CODE, sb.toString()))
                }
                isHeading(trimmed) -> {
                    flushPara()
                    out.add(DocBlock(DocBlockKind.HEADING, trimmed))
                    i += 1
                }
                trimmed.startsWith(">") -> {
                    flushPara()
                    val sb = StringBuilder()
                    while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                        if (sb.isNotEmpty()) sb.append("\n")
                        sb.append(lines[i])
                        i += 1
                    }
                    out.add(DocBlock(DocBlockKind.QUOTE, sb.toString()))
                }
                isListLine(trimmed) -> {
                    flushPara()
                    val sb = StringBuilder()
                    while (i < lines.size && isListLine(lines[i].trimStart())) {
                        if (sb.isNotEmpty()) sb.append("\n")
                        sb.append(lines[i])
                        i += 1
                    }
                    out.add(DocBlock(DocBlockKind.LIST, sb.toString()))
                }
                line.isBlank() -> {
                    flushPara()
                    i += 1
                }
                else -> {
                    if (para.isNotEmpty()) para.append("\n")
                    para.append(line)
                    i += 1
                }
            }
        }
        flushPara()
        return out
    }

    private fun isHeading(trimmed: String): Boolean {
        val n = trimmed.takeWhile { it == '#' }.length
        return n in 1..6 && trimmed.length > n && trimmed[n] == ' '
    }

    private fun isListLine(s: String): Boolean {
        if (s.startsWith("- ") || s.startsWith("* ") || s.startsWith("+ ")) return true
        return Regex("^\\d+[.)]\\s+").containsMatchIn(s)
    }
}
