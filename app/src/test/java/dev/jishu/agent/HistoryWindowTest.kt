package dev.jishu.agent

import dev.jishu.agent.core.historySlice
import dev.jishu.agent.core.hitSnippet
import dev.jishu.agent.core.roleLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 会话历史检索的纯逻辑单测（片段截取 / 分段读取 / 角色标签）。 */
class HistoryWindowTest {

    @Test
    fun `片段_围绕命中位置前后各取一段`() {
        val content = "前缀".repeat(50) + "关键报错：No space left on device" + "后缀".repeat(50)
        val s = hitSnippet(content, "No space left", radius = 20)
        assertTrue(s.contains("No space left on device"))
        assertTrue(s.startsWith("…"))   // 前后都被截断
        assertTrue(s.endsWith("…"))
    }

    @Test
    fun `片段_命中在开头时不加前省略号`() {
        val s = hitSnippet("No space left on device" + "尾".repeat(100), "No space", radius = 10)
        assertTrue(s.startsWith("No space"))
        assertTrue(s.endsWith("…"))
    }

    @Test
    fun `片段_找不到查询词时退化为开头一段而不是空串`() {
        val s = hitSnippet("一二三四五六七八九十", "不存在的词", radius = 3)
        assertTrue(s.isNotEmpty())
        assertTrue(s.startsWith("一二三"))
    }

    @Test
    fun `片段_忽略大小写与换行折叠`() {
        val s = hitSnippet("line1\nline2\tTARGET line3", "target", radius = 5)
        assertTrue(s.contains("TARGET"))
        assertTrue(!s.contains("\n"))   // 空白折叠成单空格
    }

    @Test
    fun `片段_空内容返回空串`() {
        assertEquals("", hitSnippet("   ", "x"))
    }

    @Test
    fun `分段读取_一次取不完给下一offset`() {
        val content = "字".repeat(100)
        val (part, next) = historySlice(content, 0, maxLen = 40)
        assertEquals(40, part.length)
        assertEquals(40, next)

        val (part2, next2) = historySlice(content, 40, maxLen = 40)
        assertEquals(40, part2.length)
        assertEquals(80, next2)

        val (part3, next3) = historySlice(content, 80, maxLen = 40)
        assertEquals(20, part3.length)
        assertNull(next3)
    }

    @Test
    fun `分段读取_offset越界返回空且不再续`() {
        val (part, next) = historySlice("abc", 999, maxLen = 10)
        assertEquals("", part)
        assertNull(next)
    }

    @Test
    fun `分段读取_负数offset按0处理`() {
        val (part, _) = historySlice("abcdef", -5, maxLen = 3)
        assertEquals("abc", part)
    }

    @Test
    fun `角色标签_tool带工具名`() {
        assertEquals("用户", roleLabel("USER", null))
        assertEquals("助手", roleLabel("ASSISTANT", null))
        assertEquals("工具·sh", roleLabel("TOOL", "sh"))
        assertEquals("工具", roleLabel("TOOL", null))
        assertEquals("工具", roleLabel("TOOL", "  "))
        assertEquals("系统", roleLabel("SYSTEM", null))
    }
}
