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
