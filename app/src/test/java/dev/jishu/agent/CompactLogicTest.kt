package dev.jishu.agent

import dev.jishu.agent.core.COMPACT_NO_SAFE_CUT
import dev.jishu.agent.core.COMPACT_TOO_FEW
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.compactCutIndex
import dev.jishu.agent.core.effectiveCompactThreshold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 压缩切点单测。
 *
 * 为什么这个函数值得单独测：切点落错会把 assistant.tool_calls 和紧随的 tool 消息拆散，
 * 下一轮请求直接 400，整段历史不可用 —— 这是「静默毁数据」级别的 bug，
 * 而它又是个纯函数，边界用例可以完全覆盖。
 */
class CompactLogicTest {

    @Test
    fun `消息太少时拒绝压缩`() {
        assertEquals(COMPACT_TOO_FEW, compactCutIndex(emptyList()))
        assertEquals(COMPACT_TOO_FEW, compactCutIndex(List(8) { Role.USER }))
    }

    @Test
    fun `切点必须落在 USER 上`() {
        // 9 条：初始 cut = 9 - max(6, 3) = 3，而 roles[3] 是 TOOL，
        // 必须向后找到第一个 USER 才能切，否则把 tool_calls 和 tool 拆散
        val roles = listOf(
            Role.USER, Role.ASSISTANT, Role.TOOL, Role.TOOL,
            Role.ASSISTANT, Role.USER, Role.ASSISTANT, Role.TOOL, Role.USER,
        )
        val cut = compactCutIndex(roles)
        assertTrue("切点应 >= 0，实际 $cut", cut >= 0)
        assertEquals("切点必须落在 USER 上", Role.USER, roles[cut])
    }

    @Test
    fun `切点之后全是 assistant 或 tool 时拒绝硬切`() {
        // 12 条，只有首条是 USER：cut 从 6 起向后找不到任何 USER，必须报无安全切点
        val roles = List(12) { if (it == 0) Role.USER else Role.ASSISTANT }
        assertEquals(COMPACT_NO_SAFE_CUT, compactCutIndex(roles))
    }

    @Test
    fun `压缩后至少保留 6 条`() {
        val roles = List(9) { Role.USER }
        val cut = compactCutIndex(roles)
        val kept = roles.size - cut
        assertTrue("应保留至少 6 条，实际 $kept", kept >= 6)
    }

    @Test
    fun `长会话保留约三分之一`() {
        // 30 条：cut = 30 - max(6, 10) = 20，保留 10 条（正好 1/3）
        val roles = List(30) { Role.USER }
        val cut = compactCutIndex(roles)
        assertEquals(20, cut)
        assertEquals(10, roles.size - cut)
    }

    @Test
    fun `切点之后不会把 tool 消息落在保留区开头`() {
        // 模拟真实形态：USER / ASSISTANT(tool_calls) / TOOL 成组出现。
        // 切点落在 USER 上时，保留区的第一条必须是 USER，不能是 TOOL。
        val roles = buildList {
            repeat(5) { add(Role.USER); add(Role.ASSISTANT); add(Role.TOOL) }
            add(Role.USER); add(Role.ASSISTANT); add(Role.TOOL)
        } // 18 条
        val cut = compactCutIndex(roles)
        assertTrue("切点应有效", cut >= 0)
        assertEquals(Role.USER, roles[cut])
        // 保留区里 TOOL 必须紧跟在其 ASSISTANT 之后，不会成为首条
        assertTrue("保留区首条不能是 TOOL", roles[cut] != Role.TOOL)
    }

    @Test
    fun `阈值小于目标量时触发线被抬高`() {
        // 用户在设置里把阈值填到 8000（下限），但目标量保底 24000：
        // 若仍按 8000 触发，压完还剩 24000 > 8000，下一轮必再压一次，
        // 每轮只挤掉一两条 → 摘要被反复重写而历史不动（实测 cut=1 before=98）。
        // 触发线必须抬到目标量之上，并留 20% 余量。
        val t = effectiveCompactThreshold(8000, 24_000L)
        assertEquals(28_800L, t)
        assertTrue("触发线必须在目标量之上", t > 24_000L)
    }

    @Test
    fun `阈值大于目标量时原样使用`() {
        // 常见配置：阈值 128000、目标 70400 → 用户填的阈值更晚触发，尊重它
        val t = effectiveCompactThreshold(128_000, 70_400L)
        assertEquals(128_000L, t)
    }
}
