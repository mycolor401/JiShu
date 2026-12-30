package dev.jishu.agent

import dev.jishu.agent.core.Role
import dev.jishu.agent.core.stepRanges
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 过程折叠的步切分单测。
 *
 * 为什么值得测：`TurnBlock` 靠它决定「哪些步折进折叠卡、哪一步平铺」。
 * 切错的表现是步骤被漏掉（用户看不见跑过的工具）或重复渲染（同一步出现两遍），
 * 而这两件事在界面上都不容易一眼分辨。
 */
class StepRangesTest {

    @Test
    fun `空输入返回空表`() {
        assertTrue(stepRanges(emptyList()).isEmpty())
    }

    @Test
    fun `单条助手加工具结果算一步`() {
        // 一步 = 一条助手消息 + 它调的一批工具（并行批次会有多条）
        val roles = listOf(Role.ASSISTANT, Role.TOOL, Role.TOOL)
        assertEquals(listOf(0 until 3), stepRanges(roles))
    }

    @Test
    fun `多步按助手消息切分且不重叠`() {
        val roles = listOf(
            Role.ASSISTANT, Role.TOOL,          // 第 1 步
            Role.ASSISTANT, Role.TOOL, Role.TOOL, // 第 2 步
            Role.ASSISTANT,                     // 第 3 步（还没调工具）
        )
        val ranges = stepRanges(roles)
        assertEquals(listOf(0 until 2, 2 until 5, 5 until 6), ranges)
        // 不变量：并集覆盖全部，且首尾相接
        assertEquals(0, ranges.first().first)
        assertEquals(roles.size - 1, ranges.last().last)
        ranges.zipWithNext { a, b -> assertEquals(a.last + 1, b.first) }
    }

    @Test
    fun `开头就是工具结果也自成一步`() {
        // 没有 USER 的续写轮、或答案被摘出去后可能以 TOOL 开头
        val roles = listOf(Role.TOOL, Role.ASSISTANT, Role.TOOL)
        val ranges = stepRanges(roles)
        assertEquals(listOf(0 until 1, 1 until 3), ranges)
    }

    @Test
    fun `十六步的一轮折叠后只剩最后一步`() {
        // 用户截图里的形态：16 步，每步一条思考 + 一个工具
        val roles = List(16) { listOf(Role.ASSISTANT, Role.TOOL) }.flatten()
        val ranges = stepRanges(roles)
        assertEquals(16, ranges.size)
        // 折叠前 15 步，最后 1 步平铺：两者正好覆盖全部下标且不重叠
        val folded = ranges.dropLast(1)
        val foldedEnd = folded.last().last + 1
        assertEquals(30, foldedEnd)
        assertEquals(roles.size, foldedEnd + ranges.last().count())
    }
}
