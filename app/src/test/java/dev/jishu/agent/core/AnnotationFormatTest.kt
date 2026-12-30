package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnotationFormatTest {

    @Test
    fun formats_multiple_annotations() {
        val out = AnnotationFormat.format(
            "季度报告",
            listOf(
                Annotation("第一段原文", "这里的数据需要核对"),
                Annotation("第二段原文", "补一个来源"),
            ),
        )
        assertEquals(
            "【文档批注】《季度报告》\n" +
                "1. 原文：“第一段原文”\n" +
                "   批注：这里的数据需要核对\n" +
                "2. 原文：“第二段原文”\n" +
                "   批注：补一个来源",
            out,
        )
    }

    @Test
    fun clips_long_quote_and_flattens_newlines() {
        val raw = "第一行\n" + "长".repeat(200) + "\n第三行"
        val clipped = AnnotationFormat.clipQuote(raw, 30)
        assertTrue(clipped.length <= 30)
        assertTrue(clipped.endsWith("…"))
        assertFalse(clipped.contains("\n"))
    }

    @Test
    fun handles_quotes_and_multiline_note() {
        val out = AnnotationFormat.format(
            "《标题》",
            listOf(Annotation("他说“你好”\n然后离开", "第一行\n第二行")),
        )
        assertTrue(out.contains("原文：“他说“你好” 然后离开”"))
        assertTrue(out.contains("批注：第一行\n      第二行"))
    }

    @Test
    fun empty_annotations_returns_empty_string() {
        assertEquals("", AnnotationFormat.format("标题", emptyList()))
    }

    @Test
    fun fullscreen_offer_threshold() {
        assertFalse(AnnotationFormat.shouldOfferFullscreen("短回复"))
        assertTrue(AnnotationFormat.shouldOfferFullscreen("a".repeat(800)))
        assertTrue(AnnotationFormat.shouldOfferFullscreen("引言\n## 二级标题\n正文"))
        assertFalse(AnnotationFormat.shouldOfferFullscreen("# 只有一级标题\n" + "短".repeat(50)))
    }

    @Test
    fun splits_markdown_blocks() {
        val md = """
            # 标题

            第一段
            继续第一段

            - 列表一
            - 列表二

            > 引用一
            > 引用二

            ```
            val x = 1
            ```
        """.trimIndent()
        val blocks = AnnotationFormat.blocks(md)
        assertEquals(
            listOf(
                DocBlockKind.HEADING,
                DocBlockKind.PARAGRAPH,
                DocBlockKind.LIST,
                DocBlockKind.QUOTE,
                DocBlockKind.CODE,
            ),
            blocks.map { it.kind },
        )
        assertEquals("# 标题", blocks[0].text)
        assertEquals("第一段\n继续第一段", blocks[1].text)
        assertTrue(blocks[4].text.contains("val x = 1"))
    }
}
