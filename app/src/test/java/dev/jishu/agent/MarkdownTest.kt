package dev.jishu.agent

import dev.jishu.agent.core.Markdown
import dev.jishu.agent.core.Markdown.Inline
import dev.jishu.agent.core.Markdown.MdBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 解析器是聊天气泡的唯一格式化入口，出错就是全屏乱码，
 * 所以这里重点盖「常见输出」和「模型抽风输出」两类。
 */
class MarkdownTest {

    private fun para(src: String): MdBlock.Para {
        val blocks = Markdown.parse(src)
        assertEquals(1, blocks.size)
        return blocks[0] as MdBlock.Para
    }

    @Test
    fun boldStripsMarkersAndKeepsRange() {
        val p = para("整体**健康报告**如下")
        assertEquals("整体健康报告如下", p.text)
        assertEquals(1, p.spans.size)
        val s = p.spans[0]
        assertEquals(Inline.Bold, s.inline)
        assertEquals("健康报告", p.text.substring(s.start, s.end))
    }

    @Test
    fun inlineCodeAndItalic() {
        val p = para("用 `pm install` 装，*注意* 别覆盖")
        assertEquals("用 pm install 装，注意 别覆盖", p.text)
        assertEquals(Inline.Code, p.spans[0].inline)
        assertEquals("pm install", p.text.substring(p.spans[0].start, p.spans[0].end))
        assertEquals(Inline.Italic, p.spans[1].inline)
        assertEquals("注意", p.text.substring(p.spans[1].start, p.spans[1].end))
    }

    @Test
    fun nestedBoldInsideList() {
        val blocks = Markdown.parse("- 电量 **23%**\n- 温度 41.1°C")
        assertEquals(2, blocks.size)
        val first = blocks[0] as MdBlock.Item
        assertEquals("•", first.marker)
        assertEquals("电量 23%", first.text)
        assertEquals(Inline.Bold, first.spans[0].inline)
        val second = blocks[1] as MdBlock.Item
        assertEquals("温度 41.1°C", second.text)
    }

    @Test
    fun orderedListKeepsNumber() {
        val blocks = Markdown.parse("1. 打开设置\n2. 关掉动画")
        assertEquals(2, blocks.size)
        assertEquals("1.", (blocks[0] as MdBlock.Item).marker)
        assertEquals("2.", (blocks[1] as MdBlock.Item).marker)
    }

    @Test
    fun nestedListDepth() {
        val blocks = Markdown.parse("- 一级\n  - 二级\n    - 三级")
        assertEquals(3, blocks.size)
        assertEquals(0, (blocks[0] as MdBlock.Item).depth)
        assertEquals(1, (blocks[1] as MdBlock.Item).depth)
        assertEquals(2, (blocks[2] as MdBlock.Item).depth)
    }

    @Test
    fun headingNeedsSpaceSoHashtagStaysText() {
        val h = Markdown.parse("## 结论")[0] as MdBlock.Heading
        assertEquals(2, h.level)
        assertEquals("结论", h.text)
        // #话题 不是标题
        assertTrue(Markdown.parse("#话题 不是标题")[0] is MdBlock.Para)
    }

    @Test
    fun fencedCodeKeepsBodyAndLang() {
        val blocks = Markdown.parse("说明：\n```kotlin\nval a = 1\nprintln(a)\n```\n结束")
        assertEquals(3, blocks.size)
        val code = blocks[1] as MdBlock.Code
        assertEquals("kotlin", code.lang)
        assertEquals("val a = 1\nprintln(a)", code.code)
        // 代码块里的 ** 不该被当粗体剥掉
        val star = Markdown.parse("```\n**raw**\n```")[0] as MdBlock.Code
        assertEquals("**raw**", star.code)
    }

    @Test
    fun unclosedFenceDoesNotThrow() {
        val blocks = Markdown.parse("```\nabc\ndef")
        val code = blocks[0] as MdBlock.Code
        assertEquals("abc\ndef", code.code)
    }

    @Test
    fun tableRowsCollected() {
        val blocks = Markdown.parse("| 项 | 值 |\n|---|---|\n| 电量 | 23% |")
        assertEquals(1, blocks.size)
        val t = blocks[0] as MdBlock.Table
        assertEquals(3, t.lines.size)
    }

    @Test
    fun blankLineSplitsParagraphs() {
        val blocks = Markdown.parse("第一段\n\n第二段")
        assertEquals(2, blocks.size)
        assertEquals("第一段", (blocks[0] as MdBlock.Para).text)
        assertEquals("第二段", (blocks[1] as MdBlock.Para).text)
    }

    @Test
    fun singleLineBreakStaysInSameParagraph() {
        val p = para("第一行\n第二行")
        assertEquals("第一行\n第二行", p.text)
    }

    @Test
    fun strayMarkersSurvive() {
        // 算术式里的单个星号、落单的反引号不该丢字符
        val p = para("2*3 = 6，还有个 ` 落单")
        assertEquals("2*3 = 6，还有个 ` 落单", p.text)
        assertTrue(p.spans.isEmpty())
    }

    @Test
    fun escapedStarIsLiteral() {
        val p = para("\\*不是斜体\\*")
        assertEquals("*不是斜体*", p.text)
    }

    @Test
    fun ruleAndQuote() {
        val blocks = Markdown.parse("---\n> 注意别断电")
        assertEquals(2, blocks.size)
        assertTrue(blocks[0] is MdBlock.Rule)
        assertEquals("注意别断电", (blocks[1] as MdBlock.Quote).text)
    }

    @Test
    fun emptyInputYieldsNothing() {
        assertTrue(Markdown.parse("").isEmpty())
        assertTrue(Markdown.parse("   \n\n  ").isEmpty())
    }

    /* ---------------- 增量解析：必须与全量解析逐块等价 ---------------- */

    /**
     * 流式场景的本质：每次只多几个字符。这里把样例文本按 1 字符递增喂进去，
     * 每一版都要求增量结果与全量解析**完全一致**。
     *
     * 这是整个优化正确性的核心断言：省 CPU 不能以渲染出错为代价。
     */
    private fun assertStreamingMatchesFull(src: String) {
        val inc = Markdown.Incremental()
        for (n in 1..src.length) {
            val prefix = src.substring(0, n)
            assertEquals(
                "前缀长度 $n 与全量解析不一致：${prefix.replace("\n", "\\n")}",
                Markdown.parse(prefix),
                inc.parse(prefix),
            )
        }
    }

    @Test
    fun incrementalMatchesFullOnMixedDoc() {
        assertStreamingMatchesFull(
            """
            第一段有 **粗体** 和 `行内代码`。

            第二段普通文字，*斜体* 与 ~~删除~~ 混排。

            ## 小标题

            - 列表一
            - 列表二
              - 嵌套项

            > 引用一行

            ```kotlin
            val a = 1

            val b = 2
            ```

            | 项 | 值 |
            |---|---|
            | 电量 | 23% |

            ---

            最后一段。
            """.trimIndent(),
        )
    }

    @Test
    fun incrementalMatchesFullOnCodeOnly() {
        assertStreamingMatchesFull("```\nline1\n\nline2\n```")
    }

    @Test
    fun incrementalMatchesFullOnNoBlankLines() {
        // 全篇没有空行：增量解析拿不到任何稳定切点，必须退化成每次全量，结果仍要对
        assertStreamingMatchesFull("- a\n- b\n- c\n- d")
    }

    /**
     * 非追加（切会话 / 重新生成）：新文本不是旧文本的延长，缓存必须整段作废。
     * 漏了这条会渲染出上一个会话残留的幽灵气泡。
     */
    @Test
    fun incrementalResetsWhenNotAppend() {
        val inc = Markdown.Incremental()
        inc.parse("A 会话第一段\n\nA 会话第二段\n\nA 会话第三段")
        val fresh = "B 完全不同"
        assertEquals(Markdown.parse(fresh), inc.parse(fresh))
    }

    // ---- 块级复用：块的源码偏移身份 ----

    @Test
    fun blockOffsetsAreSourcePositions() {
        val src = "第一段\n\n## 标题\n\n- 列表项\n\n```kotlin\ncode\n```"
        val blocks = Markdown.parse(src)
        assertTrue(blocks.isNotEmpty())
        // 每个块的 offset 必须能在源文本里找到它的开头（或至少单调递增、互不相同）
        val offsets = blocks.map { it.offset }
        assertEquals("偏移应严格递增", offsets.sorted(), offsets)
        assertEquals("偏移不应重复", offsets.size, offsets.distinct().size)
        // 标题的偏移应指向「## 标题」这一行
        val heading = blocks.filterIsInstance<MdBlock.Heading>().first()
        assertTrue(src.startsWith("## 标题", heading.offset))
        // 代码块的偏移应指向围栏起点
        val code = blocks.filterIsInstance<MdBlock.Code>().first()
        assertTrue(src.startsWith("```kotlin", code.offset))
    }

    @Test
    fun incrementalOffsetsStayAbsolute() {
        // 两段文本（中间空行）：第二段的块 offset 必须接着第一段往上涨，不能又从 0 开始
        val inc = Markdown.Incremental()
        val a = "第一段\n\n"
        val b = a + "第二段"
        inc.parse(a)
        val blocks = inc.parse(b)
        assertEquals(2, blocks.size)
        assertEquals(0, blocks[0].offset)
        assertTrue("第二段 offset 应 > 0，否则与第一段 key 撞车", blocks[1].offset > 0)
        assertTrue(b.startsWith("第二段", blocks[1].offset))
    }

    @Test
    fun parseBaseShiftsOffsets() {
        val plain = Markdown.parse("正文")
        val shifted = Markdown.parse("正文", base = 100)
        assertEquals(plain[0].offset + 100, shifted[0].offset)
    }

    @Test
    fun incrementalHandlesBlankAndEmpty() {
        val inc = Markdown.Incremental()
        assertTrue(inc.parse("").isEmpty())
        assertTrue(inc.parse("   \n\n  ").isEmpty())
        assertEquals(Markdown.parse("恢复正文"), inc.parse("恢复正文"))
    }

    @Test
    fun spanRangesAlwaysInBounds() {
        // 各种脏输入下区间都不能越界，否则 AnnotatedString 会崩
        val samples = listOf(
            "**未闭合",
            "`code",
            "**a**b**c**",
            "***三层***",
            "~~删除~~",
            "** 空格 **",
            "# ".repeat(3),
        )
        samples.forEach { src ->
            Markdown.parse(src).forEach { b ->
                val (t, spans) = when (b) {
                    is MdBlock.Para -> b.text to b.spans
                    is MdBlock.Heading -> b.text to b.spans
                    is MdBlock.Item -> b.text to b.spans
                    is MdBlock.Quote -> b.text to b.spans
                    else -> return@forEach
                }
                spans.forEach { s ->
                    assertTrue("start<end for $src", s.start < s.end)
                    assertTrue("end<=len for $src", s.end <= t.length)
                }
            }
        }
    }
}
