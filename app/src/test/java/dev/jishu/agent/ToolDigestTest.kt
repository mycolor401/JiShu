package dev.jishu.agent

import dev.jishu.agent.core.groupConsecutiveTools
import dev.jishu.agent.core.isSlowTool
import dev.jishu.agent.core.toolConclusion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 工具折叠行「一行结论」的纯逻辑单测。 */
class ToolDigestTest {

    @Test
    fun `成功_终端取最后一行`() {
        val out = "exit=0\n--- stdout ---\nBuilding...\nBUILD SUCCESSFUL in 12s"
        assertEquals("BUILD SUCCESSFUL in 12s", toolConclusion(true, out))
    }

    @Test
    fun `成功_跳过 exit 与分隔头`() {
        val out = "exit=0\n--- stdout ---\n一切都好"
        assertEquals("一切都好", toolConclusion(true, out))
    }

    @Test
    fun `失败_取第一条非头部行作为原因`() {
        val out = "exit=1\n--- stderr ---\nBUILD FAILED in 3s\n> Task :app:compile failed"
        assertEquals("BUILD FAILED in 3s", toolConclusion(false, out))
    }

    @Test
    fun `失败_没有头部行时取第一行`() {
        assertEquals("Error: file not found", toolConclusion(false, "Error: file not found"))
    }

    @Test
    fun `空输出返回空串_不占行`() {
        assertEquals("", toolConclusion(true, ""))
        assertEquals("", toolConclusion(true, "   \n  \n"))
        // 只有头部行：取兜底（最后一行），不丢信息
        assertEquals("exit=0", toolConclusion(true, "exit=0"))
    }

    @Test
    fun `超长截断加省略号`() {
        val long = "a".repeat(120)
        val got = toolConclusion(true, long, maxChars = 20)
        assertEquals(21, got.length)   // 20 + 「…」
        assertTrue(got.endsWith("…"))
    }

    @Test
    fun `多空白折叠成单空格`() {
        // 行内多空白（含 tab）折成单空格；多行时成功取最后一行
        assertEquals("hello world", toolConclusion(true, "hello    \t  world"))
        assertEquals("world", toolConclusion(true, "hello\n\n   world"))
    }

    @Test
    fun `慢工具阈值3秒`() {
        assertFalse(isSlowTool(2999))
        assertFalse(isSlowTool(0))
        assertTrue(isSlowTool(3000))
        assertTrue(isSlowTool(12_000))
    }

    // ---- 连续同工具分组 ----

    @Test
    fun `连续同工具_合成一个区间`() {
        val runs = groupConsecutiveTools(listOf("grep", "grep", "grep"))
        assertEquals(1, runs.size)
        assertEquals(0, runs[0].start)
        assertEquals(3, runs[0].end)
        assertEquals(3, runs[0].count)
        assertEquals("grep", runs[0].name)
    }

    @Test
    fun `交替工具_各自成组不合并`() {
        val runs = groupConsecutiveTools(listOf("grep", "read", "grep"))
        assertEquals(3, runs.size)
        assertEquals(listOf(1, 1, 1), runs.map { it.count })
        assertEquals(listOf("grep", "read", "grep"), runs.map { it.name })
    }

    @Test
    fun `混合_相邻同名的才合并`() {
        val runs = groupConsecutiveTools(listOf("grep", "grep", "read", "read", "read", "sh"))
        assertEquals(3, runs.size)
        assertEquals(0 to 2, runs[0].start to runs[0].end)
        assertEquals(2 to 5, runs[1].start to runs[1].end)
        assertEquals(5 to 6, runs[2].start to runs[2].end)
    }

    @Test
    fun `空名字不合并_每个各自成组`() {
        val runs = groupConsecutiveTools(listOf(null, null, "grep"))
        assertEquals(3, runs.size)
        assertEquals(listOf(1, 1, 1), runs.map { it.count })
        assertEquals("工具", runs[0].name)
    }

    @Test
    fun `空列表返回空`() {
        assertTrue(groupConsecutiveTools(emptyList()).isEmpty())
    }

    @Test
    fun `分组结果覆盖全部且不重叠`() {
        val names = listOf("a", "b", "b", "c", null, "a")
        val runs = groupConsecutiveTools(names)
        var expect = 0
        for (r in runs) {
            assertEquals(expect, r.start)
            assertTrue(r.end > r.start)
            expect = r.end
        }
        assertEquals(names.size, expect)
    }
}