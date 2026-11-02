package dev.jishu.agent.core

/**
 * 极简 markdown 解析，只服务一件事：把模型回答里最常见的那几种标记
 * 变成排版，而不是把 `**`、`- `、``` 原样丢给用户看。
 *
 * 为什么不用现成库：离线构建、无网下载，且模型输出 95% 只用到
 * 粗体 / 行内代码 / 列表 / 代码块 / 表格这几种；自己解析几十行就能覆盖，
 * 还能把解析结果做成纯数据（不依赖 Compose），顺手写单测。
 *
 * 解析是「宽容」的：标记没闭合、层级乱、表格少竖线，都不抛异常，
 * 退化成普通文字即可——聊天气泡里绝对不能因为格式错就白屏。
 */
object Markdown {

    /** 行内样式。区间用 [MdSpan.start, MdSpan.end) 半开区间。 */
    enum class Inline { Bold, Italic, Code, Strike }

    data class MdSpan(val start: Int, val end: Int, val inline: Inline)

    /** 块级元素。text 里已剥掉标记符号，spans 是相对 text 的区间。 */
    sealed class MdBlock {
        data class Para(val text: String, val spans: List<MdSpan> = emptyList()) : MdBlock()
        data class Heading(val level: Int, val text: String, val spans: List<MdSpan> = emptyList()) : MdBlock()
        /** marker 是无序列表的「•」或有序列表的「3.」 */
        data class Item(val marker: String, val text: String, val spans: List<MdSpan> = emptyList(), val depth: Int = 0) : MdBlock()
        data class Quote(val text: String, val spans: List<MdSpan> = emptyList()) : MdBlock()
        data class Code(val lang: String, val code: String) : MdBlock()
        /** 表格原样保留每行（模型输出通常已用空格对齐），渲染时用等宽字体才真对齐 */
        data class Table(val lines: List<String>) : MdBlock()
        object Rule : MdBlock()
    }

    fun parse(src: String): List<MdBlock> {
        if (src.isBlank()) return emptyList()
        val lines = src.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = ArrayList<MdBlock>()
        // 段缓冲：普通行连续累积，遇到空行或其它块元素就收口
        val buf = StringBuilder()
        var i = 0

        fun flushPara() {
            if (buf.isEmpty()) return
            val raw = buf.toString().trim('\n')
            buf.setLength(0)
            if (raw.isNotBlank()) {
                val (t, s) = inline(raw)
                out.add(MdBlock.Para(t, s))
            }
        }

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            // 围栏代码块：``` 或 ~~~ 开头，吃到同种围栏为止；没闭合就把剩下的全当代码
            val fence = when {
                trimmed.startsWith("```") -> "```"
                trimmed.startsWith("~~~") -> "~~~"
                else -> null
            }
            if (fence != null) {
                flushPara()
                val lang = trimmed.removePrefix(fence).trim()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith(fence)) {
                    if (code.isNotEmpty()) code.append('\n')
                    code.append(lines[i])
                    i++
                }
                if (i < lines.size) i++ // 跳过收尾围栏
                out.add(MdBlock.Code(lang, code.toString().trimEnd()))
                continue
            }

            when {
                // 空行：段落收口
                trimmed.isEmpty() -> flushPara()

                // 分隔线：--- / *** / ___（3 个以上，且不含其它字符）
                isRule(trimmed) -> { flushPara(); out.add(MdBlock.Rule) }

                // 标题：# 后必须有空格，避免把 "#话题" 误判成标题
                headingLevel(trimmed) > 0 -> {
                    flushPara()
                    val lv = headingLevel(trimmed)
                    val (t, s) = inline(trimmed.drop(lv).trim())
                    out.add(MdBlock.Heading(lv, t, s))
                }

                // 表格：以 | 开头，且连续多行都是
                trimmed.startsWith("|") -> {
                    flushPara()
                    val rows = ArrayList<String>()
                    while (i < lines.size && lines[i].trim().startsWith("|")) {
                        rows.add(lines[i].trim())
                        i++
                    }
                    out.add(MdBlock.Table(rows))
                    continue
                }

                // 引用：> 开头
                trimmed.startsWith(">") -> {
                    flushPara()
                    // 连续引用行合并成一段
                    val q = StringBuilder()
                    while (i < lines.size && lines[i].trim().startsWith(">")) {
                        if (q.isNotEmpty()) q.append('\n')
                        q.append(lines[i].trim().removePrefix(">").trim())
                        i++
                    }
                    val (t, s) = inline(q.toString())
                    out.add(MdBlock.Quote(t, s))
                    continue
                }

                else -> {
                    val item = listItem(line)
                    if (item != null) {
                        flushPara()
                        val (marker, depth, rest) = item
                        val (t, s) = inline(rest)
                        out.add(MdBlock.Item(marker, t, s, depth))
                    } else {
                        if (buf.isNotEmpty()) buf.append('\n')
                        buf.append(line.trimEnd())
                    }
                }
            }
            i++
        }
        flushPara()
        return out
    }

    private fun isRule(t: String): Boolean {
        if (t.length < 3) return false
        val c = t[0]
        if (c != '-' && c != '*' && c != '_') return false
        return t.all { it == c || it == ' ' } && t.count { it == c } >= 3
    }

    private fun headingLevel(t: String): Int {
        var n = 0
        while (n < t.length && t[n] == '#') n++
        if (n == 0 || n > 6) return 0
        // 必须跟空格或直接结束
        if (n < t.length && t[n] != ' ') return 0
        return n
    }

    /** 返回 (marker, depth, 正文)；不是列表行返回 null */
    private fun listItem(line: String): Triple<String, Int, String>? {
        val indent = line.takeWhile { it == ' ' || it == '\t' }.length
        // 两个空格算一层，最多认 3 层，够用且不会把普通缩进当嵌套
        val depth = (indent / 2).coerceAtMost(3)
        val t = line.trim()
        if (t.length >= 2 && (t[0] == '-' || t[0] == '*' || t[0] == '+') && t[1] == ' ') {
            return Triple("•", depth, t.drop(2).trim())
        }
        // 有序：1. / 12) 之类
        val m = Regex("^(\\d{1,2})[.)]\\s+(.*)$").find(t)
        if (m != null) {
            return Triple(m.groupValues[1] + ".", depth, m.groupValues[2].trim())
        }
        return null
    }

    /**
     * 行内标记 -> (纯文本, spans)。
     * 只认成对出现的标记；落单的 * 或 ` 原样留在文本里（比如算术式 2*3）。
     */
    fun inline(raw: String): Pair<String, List<MdSpan>> {
        if (raw.isEmpty()) return "" to emptyList()
        val sb = StringBuilder(raw.length)
        val spans = ArrayList<MdSpan>()
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            // 反斜杠转义：\* \$ 之类，吃掉反斜杠保留字符
            if (c == '\\' && i + 1 < raw.length) {
                sb.append(raw[i + 1]); i += 2; continue
            }
            if (c == '`') {
                val end = raw.indexOf('`', i + 1)
                if (end > i + 1) {
                    val start = sb.length
                    sb.append(raw, i + 1, end)
                    spans.add(MdSpan(start, sb.length, Inline.Code))
                    i = end + 1; continue
                }
            }
            if (c == '*' && i + 1 < raw.length && raw[i + 1] == '*') {
                val end = raw.indexOf("**", i + 2)
                if (end > i + 2) {
                    val start = sb.length
                    sb.append(raw, i + 2, end)
                    spans.add(MdSpan(start, sb.length, Inline.Bold))
                    i = end + 2; continue
                }
            }
            if (c == '_' && i + 1 < raw.length && raw[i + 1] == '_') {
                val end = raw.indexOf("__", i + 2)
                if (end > i + 2) {
                    val start = sb.length
                    sb.append(raw, i + 2, end)
                    spans.add(MdSpan(start, sb.length, Inline.Bold))
                    i = end + 2; continue
                }
            }
            if (c == '~' && i + 1 < raw.length && raw[i + 1] == '~') {
                val end = raw.indexOf("~~", i + 2)
                if (end > i + 2) {
                    val start = sb.length
                    sb.append(raw, i + 2, end)
                    spans.add(MdSpan(start, sb.length, Inline.Strike))
                    i = end + 2; continue
                }
            }
            if (c == '*') {
                val end = raw.indexOf('*', i + 1)
                if (end > i + 1) {
                    val start = sb.length
                    sb.append(raw, i + 1, end)
                    spans.add(MdSpan(start, sb.length, Inline.Italic))
                    i = end + 1; continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString() to spans
    }
}
