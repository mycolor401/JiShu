package dev.jishu.agent

import dev.jishu.agent.core.OcrLine
import dev.jishu.agent.core.bestOcrMatch
import dev.jishu.agent.core.sortOcrLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * OCR 行匹配单测。
 *
 * 坐标错一格就是「点歪」，而这块逻辑是纯函数，没有理由不用单测钉住。
 */
class OcrMatchTest {

    @Test
    fun `排序_自上而下_同行内自左而右`() {
        val lines = listOf(
            OcrLine("第三行", 100, 300),
            OcrLine("第二行右", 500, 200),
            OcrLine("第二行左", 100, 202),   // cy 差 2px → 同一行带，按 cx 排
            OcrLine("第一行", 100, 100),
        )
        assertEquals(
            listOf("第一行", "第二行左", "第二行右", "第三行"),
            sortOcrLines(lines).map { it.text },
        )
    }

    @Test
    fun `匹配_完全相同优先于包含`() {
        val lines = listOf(
            OcrLine("确定", 500, 100),
            OcrLine("确定并关闭", 500, 200),
        )
        assertEquals("确定", bestOcrMatch(lines, "确定")?.text)
    }

    @Test
    fun `匹配_包含时取最短那条`() {
        val lines = listOf(
            OcrLine("允许「机枢」使用相机权限", 500, 100),
            OcrLine("允许", 900, 300),
        )
        assertEquals("允许", bestOcrMatch(lines, "允许")?.text)
    }

    @Test
    fun `匹配_忽略大小写与首尾空白`() {
        val lines = listOf(OcrLine("  Allow  ", 100, 100))
        assertEquals("Allow", bestOcrMatch(lines, "allow")?.text)
        assertEquals("Allow", bestOcrMatch(lines, "  ALLOW ")?.text)
    }

    @Test
    fun `匹配_找不到返回null不编坐标`() {
        val lines = listOf(OcrLine("取消", 100, 100))
        assertNull(bestOcrMatch(lines, "确定"))
        assertNull(bestOcrMatch(lines, ""))
        assertNull(bestOcrMatch(lines, "   "))
        assertNull(bestOcrMatch(emptyList(), "任何"))
    }

    @Test
    fun `匹配_返回的坐标就是该行的中心`() {
        val lines = listOf(OcrLine("提交", 720, 1600))
        val hit = bestOcrMatch(lines, "提交")
        assertEquals(720, hit?.cx)
        assertEquals(1600, hit?.cy)
    }
}