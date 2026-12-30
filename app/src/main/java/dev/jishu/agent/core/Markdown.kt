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

    /**
     * 块级元素。text 里已剥掉标记符号，spans 是相对 text 的区间。
     *
     * [offset] 是这块在**归一化源文本**（\r\n → \n）里的起始字符偏移，也就是块的
     * 「源码身份」（借鉴 Eta 的块级复用口径）：流式追加时前面的块偏移不变、内容不变，
     * Compose 里按 offset 做 key 就能整块跳过重组；只有尾部还在长的那块会重画。
     * 手写的默认 0 只在不关心身份的场合（单测直接构造）出现。
     */
    sealed class MdBlock {
        abstract val offset: Int

        data class Para(
            val text: String,
            val spans: List<MdSpan> = emptyList(),
            override val offset: Int = 0,
        ) : MdBlock()

        data class Heading(
            val level: Int,
            val text: String,
            val spans: List<MdSpan> = emptyList(),
            override val offset: Int = 0,
        ) : MdBlock()

        /** marker 是无序列表的「•」或有序列表的「3.」 */
        data class Item(
            val marker: String,
            val text: String,
            val spans: List<MdSpan> = emptyList(),
            val depth: Int = 0,
            override val offset: Int = 0,
        ) : MdBlock()

        data class Quote(
            val text: String,
            val spans: List<MdSpan> = emptyList(),
            override val offset: Int = 0,
        ) : MdBlock()

        data class Code(
            val lang: String,
            val code: String,
            override val offset: Int = 0,
        ) : MdBlock()

        /** 表格原样保留每行（模型输出通常已用空格对齐），渲染时用等宽字体才真对齐 */
        data class Table(
            val lines: List<String>,
            override val offset: Int = 0,
        ) : MdBlock()

        data class Rule(override val offset: Int = 0) : MdBlock()
    }

    /**
     * @param base 偏移基准：Incremental 解析稳定前缀的切片时传切片起点，
     *        让块 offset 仍是「相对整篇」的绝对位置（否则每段切片的 offset 都从 0 开始，
     *        不同块的 key 会撞车）。
     */
    fun parse(src: String, base: Int = 0): List<MdBlock> {
        if (src.isBlank()) return emptyList()
        val lines = src.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        // 每行在归一化文本里的起点偏移：块的 offset 取它起始那一行的位置
        val lineAt = IntArray(lines.size)
        var acc = 0
        for (k in lines.indices) {
            lineAt[k] = acc
            acc += lines[k].length + 1
        }
        val out = ArrayList<MdBlock>()
        // 段缓冲：普通行连续累积，遇到空行或其它块元素就收口
        val buf = StringBuilder()
        // 段落起始行下标（-1 = 还没开始）：flushPara 要用它算段落 offset
        var paraLine = -1
        var i = 0

        fun flushPara() {
            if (buf.isEmpty()) return
            val raw = buf.toString().trim('\n')
            buf.setLength(0)
            val at = base + lineAt.getOrElse(paraLine) { 0 }
            paraLine = -1
            if (raw.isNotBlank()) {
                val (t, s) = inline(raw)
                out.add(MdBlock.Para(t, s, at))
            }
        }

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            val at = base + lineAt[i]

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
                out.add(MdBlock.Code(lang, code.toString().trimEnd(), at))
                continue
            }

            when {
                // 空行：段落收口
                trimmed.isEmpty() -> flushPara()

                // 分隔线：--- / *** / ___（3 个以上，且不含其它字符）
                isRule(trimmed) -> { flushPara(); out.add(MdBlock.Rule(at)) }

                // 标题：# 后必须有空格，避免把 "#话题" 误判成标题
                headingLevel(trimmed) > 0 -> {
                    flushPara()
                    val lv = headingLevel(trimmed)
                    val (t, s) = inline(trimmed.drop(lv).trim())
                    out.add(MdBlock.Heading(lv, t, s, at))
                }

                // 表格：以 | 开头，且连续多行都是
                trimmed.startsWith("|") -> {
                    flushPara()
                    val rows = ArrayList<String>()
                    while (i < lines.size && lines[i].trim().startsWith("|")) {
                        rows.add(lines[i].trim())
                        i++
                    }
                    out.add(MdBlock.Table(rows, at))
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
                    out.add(MdBlock.Quote(t, s, at))
                    continue
                }

                else -> {
                    val item = listItem(line)
                    if (item != null) {
                        flushPara()
                        val (marker, depth, rest) = item
                        val (t, s) = inline(rest)
                        out.add(MdBlock.Item(marker, t, s, depth, at))
                    } else {
                        if (buf.isEmpty()) paraLine = i
                        else buf.append('\n')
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

    /**
     * 流式增量解析器。
     *
     * 为什么需要：流式输出每 40ms（TurnState.STREAM_FLUSH_MS）刷一次正文，而
     * MdText 里是 `remember(text) { Markdown.parse(text) }` —— text 每次都是新的
     * String 对象，remember 的 key 必然失效，于是**每 40ms 就把已经吐出来的全部
     * 内容完整重解析一遍**。一轮 3000 字、60 秒输出＝1500 次 flush，累计解析量
     * 超过两百万字符，实测主线程因此常驻 18.7% 单核。
     *
     * 做法：把「围栏代码块之外的空行」之前的部分认定为已稳定，解析一次后缓存；
     * 每次 flush 只解析最后一个还没收口的段落。长文本时解析量从 O(n) 降到 O(1) 摊销。
     *
     * 切点为什么必须是空行、而且必须在围栏之外：
     *  - 段落是跨行累积的（连续几行属于同一个 Para）。在行中间切，同一段会被拆成
     *    两个 Para，渲染时每行之间多出 7dp 的段间距，肉眼一眼能看出来；
     *  - 代码围栏里的空行不是段落边界。在围栏内切，代码块会被劈成两半。
     *
     * 代价：正在流的那个代码块（未闭合）无法缓存，每次 flush 仍按当前长度重解析。
     * 单块代码通常几十行，量级可接受；换来的是前面所有已完成块不再重复解析。
     *
     * 调用方须保证 text 是「只追加」的（流式的真实形态）。一旦发现不是
     * （切会话、重新生成、编辑重发），[parse] 会自行丢弃全部缓存从头开始。
     */
    class Incremental {

        /** 上一版全文。用来判定这次 text 是不是它的延长。 */
        private var prev: String = ""

        /** 已确认稳定的前缀长度，始终落在「围栏外空行之后」。 */
        private var cut: Int = 0

        /** 稳定前缀解析出来的块，跨 flush 复用，不再重算。 */
        private val done = ArrayList<MdBlock>()

        fun parse(src: String): List<MdBlock> {
            // 只追加检查：不是上一版的延长就整段作废。必须做，否则切会话时
            // 旧会话缓存的块会拼进新文本里，渲染出一堆幽灵气泡。
            if (!src.startsWith(prev)) {
                done.clear()
                cut = 0
            }
            prev = src

            if (src.isBlank()) {
                done.clear()
                cut = 0
                return emptyList()
            }

            val stable = lastStableCut(src, cut)
            if (stable > cut) {
                // 这一段以围栏外空行收尾，是自洽的 markdown 片段，可以独立解析后并入缓存。
                // base=cut 把切片内的相对位置换算成「相对整篇」的绝对偏移——
                // 块的 offset 是界面里做 key 用的身份，每段都从 0 起会撞车。
                done.addAll(Markdown.parse(src.substring(cut, stable), base = cut))
                cut = stable
            }

            if (cut >= src.length) return done

            // 尾段：最后一个尚未收口的段落/代码块，每次 flush 都得重解析
            val tail = Markdown.parse(src.substring(cut), base = cut)
            if (tail.isEmpty()) return done
            return done + tail
        }

        /**
         * 从 [from] 起扫描，返回最后一个「围栏之外的空行行尾」偏移。
         * 没有这样的空行就原样返回 [from]。
         *
         * 纯字符扫描，不 split、不建对象：30k 文本在 25Hz 下也只有每秒 75 万次
         * 字符比较，相对解析本身的开销可以忽略。
         */
        private fun lastStableCut(src: String, from: Int): Int {
            var cut = from
            var fence: String? = null
            var i = from
            while (i < src.length) {
                var j = i
                while (j < src.length && src[j] != '\n') j++
                val complete = j < src.length // 只有真正被换行收尾的行才算完整行

                var a = i
                var b = j
                while (a < b && src[a].isWhitespace()) a++
                while (b > a && src[b - 1].isWhitespace()) b--
                val len = b - a

                if (len >= 3) {
                    val marker = when {
                        src.startsWith("```", a) -> "```"
                        src.startsWith("~~~", a) -> "~~~"
                        else -> null
                    }
                    if (marker != null) {
                        val cur = fence
                        if (cur == null) {
                            fence = marker
                        } else if (src.startsWith(cur, a)) {
                            fence = null
                        }
                    }
                } else if (fence == null && len == 0 && complete) {
                    cut = j + 1
                }
                i = j + 1
            }
            return cut
        }
    }
}
